package com.bridge.listener;

import com.bridge.config.BridgeConfig;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.entities.channel.concrete.*;
import net.dv8tion.jda.api.entities.channel.forums.ForumTag;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;
import net.dv8tion.jda.api.entities.channel.middleman.StandardGuildChannel;
import net.dv8tion.jda.api.entities.channel.unions.ChannelUnion;
import net.dv8tion.jda.api.events.channel.ChannelCreateEvent;
import net.dv8tion.jda.api.events.channel.ChannelDeleteEvent;
import net.dv8tion.jda.api.events.channel.update.ChannelUpdateNameEvent;
import net.dv8tion.jda.api.events.channel.update.ChannelUpdateParentEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.dv8tion.jda.api.requests.restaction.ChannelAction;

import java.util.List;

/**
 * Server A のチャンネル変更を Server B に即時反映する。
 *
 * <h3>対応チャンネルタイプ</h3>
 * <ul>
 * <li>TEXT … テキストチャンネル (Webhook)</li>
 * <li>NEWS … アナウンスメントチャンネル (Webhook)</li>
 * <li>VOICE … ボイスチャンネル</li>
 * <li>STAGE_VOICE … ステージチャンネル</li>
 * <li>FORUM … フォーラムチャンネル</li>
 * <li>MEDIA … メディアチャンネル (フォーラムと同構造)</li>
 * <li>スレッド系 … フォーラムポストの作成/削除をマッピング</li>
 * </ul>
 */
public class ChannelSyncListener extends ListenerAdapter {

  private final BridgeConfig config;
  private JDA jdaMain;

  /**
   * コマンド経由で作成中のAサーバーチャンネルIDを一時的に無視するセット。
   * BridgeCommands がチャンネルを作成するとき、onChannelCreate が二重に
   * Bサーバーにチャンネルを作らないよう抑制するために使う。
   */
  private final Set<Long> suppressedChannelIds = ConcurrentHashMap.newKeySet();

  /**
   * 指定IDのチャンネル作成イベントを1回だけ無視するよう登録する。
   * BridgeCommands.handleCreateChannel から呼ばれる。
   */
  public void suppressCreate(long channelId) {
    suppressedChannelIds.add(channelId);
  }

  public ChannelSyncListener(BridgeConfig config) {
    this.config = config;
  }

  public void setJdaMain(JDA jda) {
    this.jdaMain = jda;
  }

  // ================================================================
  // チャンネル作成
  // ================================================================

  @Override
  public void onChannelCreate(ChannelCreateEvent event) {
    if (jdaMain == null || !isServerA(event.getGuild()))
      return;

    long channelId = event.getChannel().getIdLong();

    // コマンド経由で作成中のチャンネルは二重作成を防ぐためスキップ
    if (suppressedChannelIds.remove(channelId)) {
      System.out.printf("[Sync] チャンネル作成をスキップ (コマンド経由): %d%n", channelId);
      return;
    }

    Guild guildB = jdaMain.getGuildById(config.serverBId);
    if (guildB == null)
      return;

    ChannelType type = event.getChannel().getType();

    Thread.ofVirtual().start(() -> {
      try {
        switch (type) {
          case TEXT, NEWS -> createTextLike(event.getChannel().asTextChannel(), guildB, type);
          case VOICE -> createVoiceLike(event.getChannel().asVoiceChannel(), guildB);
          case STAGE -> createStage(event.getChannel().asStageChannel(), guildB);
          case FORUM, MEDIA -> createForum(event.getChannel().asForumChannel(), guildB);
          case GUILD_PUBLIC_THREAD,
              GUILD_NEWS_THREAD,
              GUILD_PRIVATE_THREAD ->
            createThread((ThreadChannel) event.getChannel(), guildB);
          default -> {
          } // CATEGORY等は対象外
        }
      } catch (Exception e) {
        System.err.printf("[Sync] チャンネル作成エラー (%s): %s%n", type, e.getMessage());
      }
    });
  }

  // ----------------------------------------------------------------
  // 各タイプ別作成処理
  // ----------------------------------------------------------------

  /** TEXT / NEWS (アナウンスメント) */
  private void createTextLike(TextChannel chA, Guild guildB, ChannelType type) throws Exception {
    // 既にリンク済みならスキップ
    if (config.getMappedBChannel(chA.getIdLong()).isPresent())
      return;

    Category catB = resolveOrCreateCategory(guildB, chA.getParentCategory());

    TextChannel chB = guildB.getTextChannelsByName(chA.getName(), true)
        .stream().findFirst()
        .orElseGet(() -> {
          // アナウンスメントはNewsChannelとして作成
          ChannelAction<?> action = type == ChannelType.NEWS
              ? guildB.createNewsChannel(chA.getName())
              : guildB.createTextChannel(chA.getName());
          if (catB != null)
            action = action.setParent(catB);
          return (TextChannel) action.complete();
        });

    String wbAtoB = chB.createWebhook("BridgeA→B").complete().getUrl();
    String wbBtoA = chA.createWebhook("BridgeB→A").complete().getUrl();
    config.linkTextChannels(chA.getIdLong(), chB.getIdLong(), wbAtoB, wbBtoA);
    System.out.printf("[Sync] %s作成: %s (カテゴリ: %s)%n",
        type == ChannelType.NEWS ? "アナウンスCh" : "テキストCh",
        chA.getName(), catB != null ? catB.getName() : "なし");
  }

  /** VOICE — Webhook も作成してテキストチャットのアイコン偽装に使う */
  private void createVoiceLike(VoiceChannel vcA, Guild guildB) throws Exception {
    if (config.getMappedBVoice(vcA.getIdLong()).isPresent())
      return;

    Category catB = resolveOrCreateCategory(guildB, vcA.getParentCategory());

    VoiceChannel vcB = guildB.getVoiceChannelsByName(vcA.getName(), true)
        .stream().findFirst()
        .orElseGet(() -> {
          ChannelAction<VoiceChannel> a = guildB.createVoiceChannel(vcA.getName());
          if (catB != null)
            a = a.setParent(catB);
          return a.complete();
        });

    config.linkVoiceChannels(vcA.getIdLong(), vcB.getIdLong());

    // VoiceChannel も IWebhookContainer を実装しているため Webhook 作成可能
    if (!config.getBWebhooks().containsKey(vcB.getIdLong())) {
      String wbAtoB = vcB.createWebhook("BridgeA→B").complete().getUrl();
      String wbBtoA = vcA.createWebhook("BridgeB→A").complete().getUrl();
      config.linkVoiceWebhooks(vcA.getIdLong(), vcB.getIdLong(), wbAtoB, wbBtoA);
    }

    System.out.printf("[Sync] VC作成: %s (カテゴリ: %s)%n",
        vcA.getName(), catB != null ? catB.getName() : "なし");
  }

  /** STAGE */
  private void createStage(StageChannel scA, Guild guildB) throws Exception {
    if (config.getMappedBVoice(scA.getIdLong()).isPresent())
      return;

    Category catB = resolveOrCreateCategory(guildB, scA.getParentCategory());

    StageChannel scB = guildB.getStageChannelsByName(scA.getName(), true)
        .stream().findFirst()
        .orElseGet(() -> {
          ChannelAction<StageChannel> a = guildB.createStageChannel(scA.getName());
          if (catB != null)
            a = a.setParent(catB);
          return a.complete();
        });

    // ステージはvoiceChannelMapで管理（音声ブリッジは現状VC専用）
    config.linkVoiceChannels(scA.getIdLong(), scB.getIdLong());
    System.out.printf("[Sync] ステージ作成: %s%n", scA.getName());
  }

  /** FORUM / MEDIA — Webhook も作成して両方向の URL を保存 */
  private void createForum(ForumChannel fcA, Guild guildB) throws Exception {
    if (config.getMappedBForum(fcA.getIdLong()).isPresent())
      return;

    Category catB = resolveOrCreateCategory(guildB, fcA.getParentCategory());

    ForumChannel fcB = guildB.getForumChannelsByName(fcA.getName(), true)
        .stream().findFirst()
        .orElseGet(() -> {
          ChannelAction<ForumChannel> a = guildB.createForumChannel(fcA.getName());
          if (catB != null)
            a = a.setParent(catB);
          return a.complete();
        });

    config.linkForumChannels(fcA.getIdLong(), fcB.getIdLong());

    // フォーラムCh にも Webhook を作成（スレッド内メッセージのアイコン偽装に使用）
    if (!config.getBWebhooks().containsKey(fcB.getIdLong())) {
      String wbAtoB = fcB.createWebhook("BridgeA→B").complete().getUrl();
      String wbBtoA = fcA.createWebhook("BridgeB→A").complete().getUrl();
      // bWebhooks / aWebhooks に直接登録（linkTextChannels は使わない）
      config.linkForumWebhooks(fcA.getIdLong(), fcB.getIdLong(), wbAtoB, wbBtoA);
    }

    System.out.printf("[Sync] フォーラム作成: %s (カテゴリ: %s)%n",
        fcA.getName(), catB != null ? catB.getName() : "なし");
  }

  /**
   * フォーラムポスト / スレッド作成。
   * 作成者のユーザー名・アイコンを Webhook 経由で再現する。
   * フォーラムチャンネルへの Webhook POST は Discord API が対応している:
   * POST {webhook_url}?wait=true body に thread_name を含めると新規ポストを作成できる。
   */
  private void createThread(ThreadChannel threadA, Guild guildB) throws Exception {
    if (config.getMappedBThread(threadA.getIdLong()).isPresent())
      return;

    // 親チャンネルのマッピングを確認
    var parentA = threadA.getParentChannel();
    ChannelType parentType = parentA.getType();

    // 作成者情報を取得（取れなければ "不明" にフォールバック）
    String creatorName = "不明";
    String creatorAvatar = "";
    try {
      // retrieveOwner() は存在しないため、オーナーIDからメンバーを取得する
      var owner = threadA.getGuild().retrieveMemberById(threadA.getOwnerIdLong()).complete();
      if (owner != null) {
        creatorName = owner.getEffectiveName();
        creatorAvatar = owner.getUser().getEffectiveAvatarUrl();
      }
    } catch (Exception ignored) {
    }

    if (parentType == ChannelType.FORUM || parentType == ChannelType.MEDIA) {
      // フォーラムポスト
      var forumBId = config.getMappedBForum(parentA.getIdLong());
      if (forumBId.isEmpty())
        return;

      ForumChannel forumB = guildB.getForumChannelById(forumBId.get());
      if (forumB == null)
        return;

      // Webhook URLを先に確認する
      String webhookUrl = config.getBWebhooks().get(forumBId.get());

      if (webhookUrl != null) {
        // Webhook あり:
        // Webhookで thread_name を指定すると新規フォーラムポストを直接作成できる
        // → Bot による仮投稿が不要なので、最初から Webhook で作成者名・アイコン付きで作る
        long bThreadId = sendForumPostViaWebhook(
            webhookUrl, threadA.getName(), creatorName, creatorAvatar,
            "**" + threadA.getName() + "**");
        if (bThreadId != 0) {
          config.linkThreadChannels(threadA.getIdLong(), bThreadId,
              parentA.getIdLong(), forumBId.get());
          System.out.printf("[Sync] フォーラムポスト作成 (Webhook): %s (作成者: %s)%n",
              threadA.getName(), creatorName);
          return;
        }
        // Webhook 作成失敗時は Bot 経由にフォールバック
      }

      // Webhook なし or 失敗: Bot で作成（メッセージ削除はしない）
      var post = forumB.createForumPost(
          threadA.getName(),
          MessageCreateData.fromContent("_ _")).complete();

      long bThreadId = post.getThreadChannel().getIdLong();
      config.linkThreadChannels(threadA.getIdLong(), bThreadId,
          parentA.getIdLong(), forumBId.get());

      System.out.printf("[Sync] フォーラムポスト作成: %s (作成者: %s)%n",
          threadA.getName(), creatorName);

    } else if (parentType == ChannelType.TEXT || parentType == ChannelType.NEWS) {
      // テキストチャンネル内スレッド
      var textBId = config.getMappedBChannel(parentA.getIdLong());
      if (textBId.isEmpty())
        return;

      TextChannel textB = guildB.getTextChannelById(textBId.get());
      if (textB == null)
        return;

      var threadB = textB.createThreadChannel(threadA.getName()).complete();
      config.linkThreadChannels(threadA.getIdLong(), threadB.getIdLong(),
          parentA.getIdLong(), textBId.get());
      System.out.printf("[Sync] スレッド作成: %s%n", threadA.getName());
    }
  }

  // ================================================================
  // チャンネル削除
  // ================================================================

  @Override
  public void onChannelDelete(ChannelDeleteEvent event) {
    if (jdaMain == null || !isServerA(event.getGuild()))
      return;

    ChannelUnion ch = event.getChannel();
    long aId = ch.getIdLong();
    ChannelType type = ch.getType();
    Guild guildB = jdaMain.getGuildById(config.serverBId);
    if (guildB == null)
      return;

    switch (type) {
      case TEXT, NEWS -> config.getMappedBChannel(aId).ifPresent(bId -> {
        var chB = guildB.getTextChannelById(bId);
        if (chB != null)
          chB.delete().queue();
        config.unlinkTextChannel(aId);
      });
      case VOICE, STAGE -> config.getMappedBVoice(aId).ifPresent(bId -> {
        var vcB = guildB.getVoiceChannelById(bId);
        if (vcB == null) {
          var sb = guildB.getStageChannelById(bId);
          if (sb != null)
            sb.delete().queue();
        } else
          vcB.delete().queue();
        config.unlinkVoiceChannel(aId);
      });
      case FORUM, MEDIA -> config.getMappedBForum(aId).ifPresent(bId -> {
        var fcB = guildB.getForumChannelById(bId);
        if (fcB != null)
          fcB.delete().queue();
        config.unlinkForumChannel(aId);
      });
      case GUILD_PUBLIC_THREAD, GUILD_NEWS_THREAD, GUILD_PRIVATE_THREAD ->
        config.getMappedBThread(aId).ifPresent(bId -> {
          var tB = guildB.getThreadChannelById(bId);
          if (tB != null)
            tB.delete().queue();
          config.unlinkThreadChannel(aId);
        });
      default -> {
      }
    }
  }

  // ================================================================
  // チャンネル名変更
  // ================================================================

  @Override
  public void onChannelUpdateName(ChannelUpdateNameEvent event) {
    if (jdaMain == null || !isServerA(event.getGuild()))
      return;

    ChannelUnion ch = event.getChannel();
    long aId = ch.getIdLong();
    String newName = event.getNewValue();
    Guild guildB = jdaMain.getGuildById(config.serverBId);
    if (guildB == null)
      return;

    switch (ch.getType()) {
      case TEXT, NEWS -> config.getMappedBChannel(aId).ifPresent(bId -> {
        var chB = guildB.getTextChannelById(bId);
        if (chB != null)
          chB.getManager().setName(newName).queue();
      });
      case VOICE, STAGE -> config.getMappedBVoice(aId).ifPresent(bId -> {
        var vcB = guildB.getVoiceChannelById(bId);
        if (vcB != null)
          vcB.getManager().setName(newName).queue();
        else {
          var sb = guildB.getStageChannelById(bId);
          if (sb != null)
            sb.getManager().setName(newName).queue();
        }
      });
      case FORUM, MEDIA -> config.getMappedBForum(aId).ifPresent(bId -> {
        var fcB = guildB.getForumChannelById(bId);
        if (fcB != null)
          fcB.getManager().setName(newName).queue();
      });
      case GUILD_PUBLIC_THREAD, GUILD_NEWS_THREAD -> config.getMappedBThread(aId).ifPresent(bId -> {
        var tB = guildB.getThreadChannelById(bId);
        if (tB != null)
          tB.getManager().setName(newName).queue();
      });
      default -> {
      }
    }
  }

  // ================================================================
  // カテゴリ移動
  // ================================================================

  @Override
  public void onChannelUpdateParent(ChannelUpdateParentEvent event) {
    if (jdaMain == null || !isServerA(event.getGuild()))
      return;

    ChannelUnion ch = event.getChannel();
    long aId = ch.getIdLong();
    Category newCatA = event.getNewValue();
    Guild guildB = jdaMain.getGuildById(config.serverBId);
    if (guildB == null)
      return;

    Thread.ofVirtual().start(() -> {
      Category catB = resolveOrCreateCategory(guildB, newCatA);

      switch (ch.getType()) {
        case TEXT, NEWS -> config.getMappedBChannel(aId).ifPresent(bId -> {
          var chB = guildB.getTextChannelById(bId);
          if (chB != null)
            chB.getManager().setParent(catB).queue();
        });
        case VOICE -> config.getMappedBVoice(aId).ifPresent(bId -> {
          var vcB = guildB.getVoiceChannelById(bId);
          if (vcB != null)
            vcB.getManager().setParent(catB).queue();
        });
        case FORUM, MEDIA -> config.getMappedBForum(aId).ifPresent(bId -> {
          var fcB = guildB.getForumChannelById(bId);
          if (fcB != null)
            fcB.getManager().setParent(catB).queue();
        });
        default -> {
        }
      }
    });
  }

  // ================================================================
  // ユーティリティ
  // ================================================================

  /**
   * Webhook でフォーラムに新規ポストを作成し、作成されたスレッドIDを返す。
   * Discord Webhook API: POST {url}?wait=true に
   * {"thread_name":"...","username":"...","content":"..."} を送ると
   * 新規フォーラムポストが作成され、レスポンスの channel_id がスレッドIDになる。
   *
   * @return 作成されたスレッドID（失敗時は 0）
   */
  private long sendForumPostViaWebhook(String url, String threadName,
      String username, String avatarUrl, String content) {
    String json = "{\"thread_name\":\"%s\",\"username\":\"%s\",\"avatar_url\":\"%s\",\"content\":\"%s\"}"
        .formatted(
            escapeJson(threadName.length() > 100 ? threadName.substring(0, 100) : threadName),
            escapeJson(username.length() > 80 ? username.substring(0, 80) : username),
            escapeJson(avatarUrl),
            escapeJson(content.length() > 1900 ? content.substring(0, 1897) + "..." : content));
    try {
      var resp = java.net.http.HttpClient.newHttpClient().send(
          java.net.http.HttpRequest.newBuilder()
              .uri(java.net.URI.create(url + "?wait=true"))
              .header("Content-Type", "application/json")
              .POST(java.net.http.HttpRequest.BodyPublishers.ofString(json))
              .build(),
          java.net.http.HttpResponse.BodyHandlers.ofString());
      if (resp.statusCode() == 200) {
        // レスポンスJSON から channel_id を取得
        String body = resp.body();
        int idx = body.indexOf("\"channel_id\":\"");
        if (idx >= 0) {
          int start = idx + "\"channel_id\":\"".length();
          int end = body.indexOf("\"", start);
          return Long.parseLong(body.substring(start, end));
        }
      } else {
        System.err.printf("[Sync] フォーラムポスト Webhook 失敗 (%d): %s%n",
            resp.statusCode(), resp.body());
      }
    } catch (Exception e) {
      System.err.println("[Sync] フォーラムポスト Webhook エラー: " + e.getMessage());
    }
    return 0L;
  }

  /** Webhook に最初のメッセージを送信する（スレッド作成直後用） */
  private void sendFirstMessage(String url, String username, String avatarUrl, String content) {
    String json = "{\"username\":\"%s\",\"avatar_url\":\"%s\",\"content\":\"%s\"}".formatted(
        escapeJson(username.length() > 80 ? username.substring(0, 80) : username),
        escapeJson(avatarUrl),
        escapeJson(content.length() > 1900 ? content.substring(0, 1897) + "..." : content));
    try {
      java.net.http.HttpClient.newHttpClient().send(
          java.net.http.HttpRequest.newBuilder()
              .uri(java.net.URI.create(url))
              .header("Content-Type", "application/json")
              .POST(java.net.http.HttpRequest.BodyPublishers.ofString(json))
              .build(),
          java.net.http.HttpResponse.BodyHandlers.discarding());
    } catch (Exception e) {
      System.err.println("[Sync] 最初のメッセージ送信エラー: " + e.getMessage());
    }
  }

  private static String escapeJson(String s) {
    return s.replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
        .replace("\t", "\\t");
  }

  /**
   * Server B に Server A と同名カテゴリを探し、なければ作成して返す。
   * catA が null の場合は null を返す（トップレベル配置）。
   */
  Category resolveOrCreateCategory(Guild guildB, Category catA) {
    if (catA == null)
      return null;
    return guildB.getCategoriesByName(catA.getName(), true)
        .stream().findFirst()
        .orElseGet(() -> {
          System.out.printf("[Sync] カテゴリ作成: %s%n", catA.getName());
          return guildB.createCategory(catA.getName()).complete();
        });
  }

  private boolean isServerA(Guild guild) {
    return guild.getIdLong() == config.serverAId;
  }
}
