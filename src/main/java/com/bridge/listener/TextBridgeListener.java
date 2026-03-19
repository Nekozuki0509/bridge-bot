package com.bridge.listener;

import com.bridge.config.BridgeConfig;
import com.bridge.config.UserMapping;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;

import java.net.URI;
import java.net.http.*;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * テキスト・アナウンスメント・VC内テキスト・スレッド・フォーラムポストの
 * メッセージを双方向にブリッジする。
 *
 * <p>
 * VoiceChannel は {@code IWebhookContainer} を実装しているため、
 * テキストチャンネルと同様に Webhook でユーザー名・アイコンを偽装できる。
 * Webhook が未設定の場合のみ Bot が直接送信するフォールバックを使う。
 * </p>
 */
public class TextBridgeListener extends ListenerAdapter {

  private final BridgeConfig config;
  private final HttpClient http = HttpClient.newHttpClient();
  private JDA jdaMain;

  public TextBridgeListener(BridgeConfig config) {
    this.config = config;
  }

  public void setJdaMain(JDA jda) {
    this.jdaMain = jda;
  }

  // ================================================================
  // イベントハンドラ
  // ================================================================

  @Override
  public void onMessageReceived(MessageReceivedEvent event) {
    if (event.getAuthor().isBot())
      return;
    if (event.getGuild() == null)
      return;

    long guildId = event.getGuild().getIdLong();

    if (guildId == config.serverAId)
      forwardAtoB(event.getMessage());
    else if (guildId == config.serverBId)
      forwardBtoA(event.getMessage());
  }

  // ================================================================
  // A → B 転送
  // ================================================================

  private void forwardAtoB(Message msg) {
    ChannelType type = msg.getChannelType();

    switch (type) {
      case TEXT, NEWS -> {
        // 通常テキスト・アナウンスメント: Webhook でユーザー偽装
        config.getMappedBChannel(msg.getChannel().getIdLong()).ifPresent(bId -> {
          String url = config.getBWebhooks().get(bId);
          if (url != null)
            sendWebhook(url,
                msg.getAuthor().getEffectiveName(),
                msg.getAuthor().getEffectiveAvatarUrl(),
                buildContent(msg));
        });
      }
      case VOICE -> {
        // VCテキスト: VoiceChannel も Webhook 対応なのでアイコン付きで送信可能
        config.getMappedBVoice(msg.getChannel().getIdLong()).ifPresent(bVcId -> {
          String url = config.getBWebhooks().get(bVcId);
          if (url != null) {
            sendWebhook(url,
                msg.getAuthor().getEffectiveName(),
                msg.getAuthor().getEffectiveAvatarUrl(),
                buildContent(msg));
          } else {
            // Webhook 未設定ならフォールバック（Botが直接送信）
            sendDirectToChannel(bVcId, false,
                "[A] **%s**: %s".formatted(
                    msg.getAuthor().getEffectiveName(), buildContent(msg)));
          }
        });
      }
      case GUILD_PUBLIC_THREAD, GUILD_NEWS_THREAD, GUILD_PRIVATE_THREAD -> {
        // A→B: B側スレッドへ Webhook 送信（isBSide=true）
        ThreadChannel thread = (ThreadChannel) msg.getChannel();
        config.getMappedBThread(thread.getIdLong()).ifPresent(bThreadId -> sendToThread(bThreadId, true,
            msg.getAuthor().getEffectiveName(),
            msg.getAuthor().getEffectiveAvatarUrl(),
            buildContent(msg)));
      }
      default -> {
      }
    }
  }

  // ================================================================
  // B → A 転送
  // ================================================================

  private void forwardBtoA(Message msg) {
    ChannelType type = msg.getChannelType();

    Optional<UserMapping> mapping = config.getUserMapping(msg.getAuthor().getIdLong());
    String username = mapping.map(m -> m.targetDisplayName).orElse(config.bridgeUsername);
    String avatarUrl = mapping.map(m -> m.targetAvatarUrl).orElse(config.bridgeAvatarUrl);

    switch (type) {
      case TEXT, NEWS -> {
        config.getMappedAChannel(msg.getChannel().getIdLong()).ifPresent(aId -> {
          String url = config.getAWebhooks().get(aId);
          if (url != null)
            sendWebhook(url, username, avatarUrl, buildContent(msg));
        });
      }
      case VOICE -> {
        // VCテキスト: Webhook 対応なのでマッピング済みユーザー名・アイコンで送信
        config.getMappedAVoice(msg.getChannel().getIdLong()).ifPresent(aVcId -> {
          String url = config.getAWebhooks().get(aVcId);
          if (url != null) {
            sendWebhook(url, username, avatarUrl, buildContent(msg));
          } else {
            sendDirectToChannel(aVcId, true,
                "[B] **%s**: %s".formatted(username, buildContent(msg)));
          }
        });
      }
      case GUILD_PUBLIC_THREAD, GUILD_NEWS_THREAD, GUILD_PRIVATE_THREAD -> {
        // B→A: A側スレッドへ Webhook 送信（isBSide=false）
        ThreadChannel thread = (ThreadChannel) msg.getChannel();
        config.getMappedAThread(thread.getIdLong())
            .ifPresent(aThreadId -> sendToThread(aThreadId, false, username, avatarUrl, buildContent(msg)));
      }
      default -> {
      }
    }
  }

  // ================================================================
  // 送信ユーティリティ
  // ================================================================

  /**
   * スレッド/フォーラムポストへのWebhook送信。
   * スレッドへの Webhook 送信は {@code ?thread_id=} パラメータで可能。
   */

  /** VCテキスト等 Webhook が使えないチャンネルへ Bot が直接送信 */
  private void sendDirectToChannel(long channelId, boolean isServerA, String content) {
    if (jdaMain == null)
      return;
    String trimmed = content.length() > 2000 ? content.substring(0, 2000) : content;

    // VoiceChannel への送信
    var vc = jdaMain.getVoiceChannelById(channelId);
    if (vc != null) {
      vc.sendMessage(trimmed).queue();
      return;
    }

    // TextChannel への送信（フォールバック）
    var tc = jdaMain.getTextChannelById(channelId);
    if (tc != null)
      tc.sendMessage(trimmed).queue();
  }

  /**
   * スレッド/フォーラムポストへの Webhook 送信。
   * Discord Webhook API は {@code ?thread_id=XXX} で既存スレッドへ投稿できる。
   * 親チャンネルの Webhook URL は JDA キャッシュ不要で BridgeConfig から引く。
   *
   * @param threadId 転送先スレッドID
   * @param isBSide  true = B側スレッド（bWebhooks を参照）/ false = A側（aWebhooks を参照）
   */
  private void sendToThread(long threadId, boolean isBSide,
      String username, String avatarUrl, String content) {
    if (content.isEmpty())
      return;

    long parentId = config.getThreadParent(threadId).orElse(0L);

    String webhookUrl = null;
    if (parentId != 0) {
      webhookUrl = isBSide
          ? config.getBWebhooks().get(parentId)
          : config.getAWebhooks().get(parentId);
    }

    if (webhookUrl == null) {
      // Webhook が取れない場合は Bot が直接送信（アイコンなし）
      if (jdaMain != null) {
        var thread = jdaMain.getThreadChannelById(threadId);
        if (thread != null) {
          String msg = "**%s**: %s".formatted(username,
              content.length() > 1990 ? content.substring(0, 1990) + "..." : content);
          thread.sendMessage(msg).queue();
        }
      }
      return;
    }

    sendWebhook(webhookUrl + "?thread_id=" + threadId, username, avatarUrl, content);
  }

  /** 通常テキストチャンネル向け Webhook 送信 */
  private void sendWebhook(String url, String username, String avatarUrl, String content) {
    if (content.isEmpty())
      return;
    String json = "{\"username\":\"%s\",\"avatar_url\":\"%s\",\"content\":\"%s\"}".formatted(
        escapeJson(username.length() > 80 ? username.substring(0, 80) : username),
        escapeJson(avatarUrl),
        escapeJson(content.length() > 1900 ? content.substring(0, 1897) + "..." : content));

    http.sendAsync(
        HttpRequest.newBuilder().uri(URI.create(url))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json)).build(),
        HttpResponse.BodyHandlers.discarding()).exceptionally(e -> {
          System.err.println("[Webhook] エラー: " + e.getMessage());
          return null;
        });
  }

  /** 添付ファイルURLを本文末尾に付与 */
  private String buildContent(Message msg) {
    StringBuilder sb = new StringBuilder(msg.getContentRaw());
    if (!msg.getAttachments().isEmpty()) {
      if (!sb.isEmpty())
        sb.append('\n');
      sb.append(msg.getAttachments().stream()
          .map(Message.Attachment::getUrl)
          .collect(Collectors.joining("\n")));
    }
    return sb.toString().trim();
  }

  private static String escapeJson(String s) {
    return s.replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
        .replace("\t", "\\t");
  }
}
