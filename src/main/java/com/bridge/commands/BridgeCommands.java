package com.bridge.commands;

import com.bridge.audio.VoiceBridgeManager;
import com.bridge.listener.ChannelSyncListener;
import com.bridge.config.BridgeConfig;
import com.bridge.config.UserMapping;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import net.dv8tion.jda.api.entities.channel.concrete.ForumChannel;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData;
import net.dv8tion.jda.api.requests.restaction.ChannelAction;

import java.util.Map;

/**
 * スラッシュコマンドの登録・処理。
 *
 * <p>
 * {@link #registerCommandsIfNeeded(JDA)} は既存コマンドを確認し、
 * 未登録のサーバーにのみコマンドを登録する（再起動のたびに登録し直すのを防ぐ）。
 * </p>
 */
public class BridgeCommands extends ListenerAdapter {

  private final BridgeConfig config;
  private final VoiceBridgeManager voiceManager;
  private ChannelSyncListener channelSync;

  public BridgeCommands(BridgeConfig config, VoiceBridgeManager voiceManager) {
    this.config = config;
    this.voiceManager = voiceManager;
  }

  /** Main から ChannelSyncListener を注入する */
  public void setChannelSync(ChannelSyncListener channelSync) {
    this.channelSync = channelSync;
  }

  // ================================================================
  // コマンド登録（初回のみ）
  // ================================================================

  /**
   * A・B 両サーバーを確認し、コマンドが未登録の場合のみ登録する。
   * 既に全コマンドが存在する場合はスキップ。
   */
  public void registerCommandsIfNeeded(JDA jda) {
    var mapCmd = Commands.slash("map", "ユーザーマッピング管理 (β→α 変換)")
        .addSubcommands(
            new SubcommandData("add", "マッピングを追加")
                .addOption(OptionType.USER, "real_user", "本ユーザー β", true)
                .addOption(OptionType.USER, "fake_user", "偽装ユーザー α", true),
            new SubcommandData("remove", "マッピングを削除")
                .addOption(OptionType.USER, "real_user", "削除する β ユーザー", true),
            new SubcommandData("list", "マッピング一覧"),
            new SubcommandData("refresh", "α の最新アバター・名前を再取得")
                .addOption(OptionType.USER, "real_user", "更新する β ユーザー", true));

    var bridgeCmd = Commands.slash("bridge", "ブリッジ全般設定")
        .addSubcommands(
            new SubcommandData("status", "現在の設定状況を表示"),
            new SubcommandData("notify",
                "このサーバーのVC参加通知チャンネルを設定（A鯖で実行→A側を設定、B鯖で実行→B側を設定）")
                .addOption(OptionType.CHANNEL, "channel", "通知を送るテキストチャンネル", true),
            new SubcommandData("link_voice", "ボイスチャンネルを手動でリンク")
                .addOption(OptionType.STRING, "vc_a_id", "Server A VC ID", true)
                .addOption(OptionType.STRING, "vc_b_id", "Server B VC ID", true),
            new SubcommandData("voice_bridge", "音声ブリッジの有効/無効を切り替え")
                .addOption(OptionType.BOOLEAN, "enabled", "true=有効 / false=無効", true),
            new SubcommandData("autosetup",
                "Server A の全テキスト/VCチャンネルを B に自動複製"));

    // チャンネル作成コマンド（Bサーバーから Aサーバーにも反映される）
    var channelCmd = Commands.slash("ch", "チャンネル・カテゴリ作成")
        .addSubcommands(
            new SubcommandData("create_category", "カテゴリを作成")
                .addOption(OptionType.STRING, "name", "カテゴリ名", true),
            new SubcommandData("create", "チャンネルを作成")
                .addOption(OptionType.STRING, "name", "チャンネル名", true)
                .addOption(OptionType.STRING, "type",
                    "チャンネル種別: text / voice / forum / announce", true)
                .addOption(OptionType.STRING, "category",
                    "配置するカテゴリ名（省略するとトップレベル）", false));

    for (long guildId : new long[] { config.serverAId, config.serverBId }) {
      Guild guild = jda.getGuildById(guildId);
      if (guild == null) {
        System.err.println("[Commands] サーバーが見つかりません: " + guildId);
        continue;
      }

      // 毎回 updateCommands で上書き（内容が変わっていれば Discord API 側が差分更新する）
      guild.updateCommands().addCommands(mapCmd, bridgeCmd, channelCmd).queue(
          cmds -> System.out.printf("[Commands] コマンド登録/更新完了: %s (%d件)%n", guild.getName(), cmds.size()),
          err -> System.err.printf("[Commands] 登録失敗 %s: %s%n", guild.getName(), err.getMessage()));
    }
  }

  // ================================================================
  // イベントハンドラ
  // ================================================================

  @Override
  public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
    if (!event.getMember().hasPermission(Permission.ADMINISTRATOR)) {
      event.reply("❌ このコマンドは管理者のみ使用できます").setEphemeral(true).queue();
      return;
    }

    switch (event.getName()) {
      case "map" -> handleMap(event);
      case "bridge" -> handleBridge(event);
      case "ch" -> handleChannel(event);
    }
  }

  // ----------------------------------------------------------------
  // /map
  // ----------------------------------------------------------------

  private void handleMap(SlashCommandInteractionEvent event) {
    switch (event.getSubcommandName()) {
      case "add" -> handleMapAdd(event);
      case "remove" -> handleMapRemove(event);
      case "list" -> handleMapList(event);
      case "refresh" -> handleMapRefresh(event);
    }
  }

  private void handleMapAdd(SlashCommandInteractionEvent event) {
    Member beta = event.getOption("real_user").getAsMember();
    Member alpha = event.getOption("fake_user").getAsMember();

    if (beta == null || alpha == null) {
      event.reply("❌ 両方のユーザーがこのサーバーのメンバーである必要があります")
          .setEphemeral(true).queue();
      return;
    }

    config.addUserMapping(
        beta.getIdLong(), alpha.getIdLong(),
        alpha.getEffectiveName(),
        alpha.getUser().getEffectiveAvatarUrl());

    event.reply(String.format(
        "✅ マッピング追加\n\n" +
            "  本ユーザー β: **%s** (`%d`)\n" +
            "  偽装ユーザー α: **%s** (`%d`)\n\n" +
            "  → Bで **%s** が発言すると Aには **%s** として表示されます",
        beta.getEffectiveName(), beta.getIdLong(),
        alpha.getEffectiveName(), alpha.getIdLong(),
        beta.getEffectiveName(), alpha.getEffectiveName())).queue();
  }

  private void handleMapRemove(SlashCommandInteractionEvent event) {
    User beta = event.getOption("real_user").getAsUser();
    boolean done = config.removeUserMapping(beta.getIdLong());
    event.reply(done
        ? "✅ **" + beta.getEffectiveName() + "** のマッピングを削除しました"
        : "❌ **" + beta.getEffectiveName() + "** のマッピングは存在しません").setEphemeral(!done).queue();
  }

  private void handleMapList(SlashCommandInteractionEvent event) {
    Map<Long, UserMapping> mappings = config.getUserMappings();

    if (mappings.isEmpty()) {
      event.reply("📋 ユーザーマッピングはまだ登録されていません").setEphemeral(true).queue();
      return;
    }

    StringBuilder sb = new StringBuilder("**📋 ユーザーマッピング一覧**\n\n");
    mappings.forEach((betaId, m) -> sb.append(String.format("  <@%d> → **%s** (<@%d>)\n",
        betaId, m.targetDisplayName, m.targetUserId)));

    event.reply(sb.toString()).setEphemeral(true).queue();
  }

  private void handleMapRefresh(SlashCommandInteractionEvent event) {
    Member beta = event.getOption("real_user").getAsMember();
    if (beta == null) {
      event.reply("❌ ユーザーが見つかりません").setEphemeral(true).queue();
      return;
    }

    UserMapping existing = config.getUserMappings().get(beta.getIdLong());
    if (existing == null) {
      event.reply("❌ マッピングが見つかりません").setEphemeral(true).queue();
      return;
    }

    event.getGuild().retrieveMemberById(existing.targetUserId).queue(
        alpha -> {
          config.addUserMapping(beta.getIdLong(), alpha.getIdLong(),
              alpha.getEffectiveName(), alpha.getUser().getEffectiveAvatarUrl());
          event.reply(String.format("♻️ **%s** のマッピングを更新 → 表示名: **%s**",
              beta.getEffectiveName(), alpha.getEffectiveName())).queue();
        },
        err -> event.reply("❌ α ユーザー (`" + existing.targetUserId + "`) がサーバーに見つかりません")
            .setEphemeral(true).queue());
  }

  // ----------------------------------------------------------------
  // /bridge
  // ----------------------------------------------------------------

  private void handleBridge(SlashCommandInteractionEvent event) {
    switch (event.getSubcommandName()) {
      case "status" -> handleBridgeStatus(event);
      case "notify" -> handleBridgeNotify(event);
      case "link_voice" -> handleLinkVoice(event);
      case "voice_bridge" -> handleVoiceBridge(event);
      case "autosetup" -> handleAutosetup(event);
    }
  }

  private void handleBridgeStatus(SlashCommandInteractionEvent event) {
    String notifyA = config.getNotifyChannelAId() != 0 ? "<#" + config.getNotifyChannelAId() + ">" : "未設定";
    String notifyB = config.getNotifyChannelBId() != 0 ? "<#" + config.getNotifyChannelBId() + ">" : "未設定";

    event.reply(String.format("""
        **📊 Bridge Bot ステータス**

        Server A: `%d`  /  Server B: `%d`
        フォールバック転送名: `%s`

        テキストChリンク: %d 件
        VCリンク: %d 件
        フォーラムリンク: %d 件
        スレッドリンク: %d 件
        ユーザーマッピング: %d 件

        VC通知 A: %s  /  B: %s
        音声ブリッジ: %s
        """,
        config.serverAId, config.serverBId,
        config.bridgeUsername,
        config.getTextChannelMap().size(),
        config.getVoiceChannelMap().size(),
        config.getForumChannelMap().size(),
        config.getThreadChannelMap().size(),
        config.getUserMappings().size(),
        notifyA, notifyB,
        voiceManager.isVoiceEnabled()
            ? (voiceManager.isBridgeActive() ? "🔊 稼働中" : "⏸ 有効（待機中）")
            : "🔇 無効（オフ）"))
        .setEphemeral(true).queue();
  }

  private void handleBridgeNotify(SlashCommandInteractionEvent event) {
    long channelId = event.getOption("channel").getAsChannel().getIdLong();
    long guildId = event.getGuild().getIdLong();

    // コマンドを実行したサーバーに応じて A/B どちらの通知チャンネルを設定するか決定
    if (guildId == config.serverAId) {
      config.setNotifyChannels(channelId, config.getNotifyChannelBId());
      event.reply("✅ **Aサーバー**のVC通知チャンネルを <#%d> に設定しました".formatted(channelId)).queue();
    } else if (guildId == config.serverBId) {
      config.setNotifyChannels(config.getNotifyChannelAId(), channelId);
      event.reply("✅ **Bサーバー**のVC通知チャンネルを <#%d> に設定しました".formatted(channelId)).queue();
    } else {
      event.reply("❌ このコマンドはブリッジ対象サーバー内で実行してください").setEphemeral(true).queue();
    }
  }

  private void handleLinkVoice(SlashCommandInteractionEvent event) {
    try {
      long vcAId = Long.parseLong(event.getOption("vc_a_id").getAsString());
      long vcBId = Long.parseLong(event.getOption("vc_b_id").getAsString());
      config.linkVoiceChannels(vcAId, vcBId);
      event.reply(String.format("✅ VC リンク: A `%d` ↔ B `%d`", vcAId, vcBId)).queue();
    } catch (NumberFormatException e) {
      event.reply("❌ チャンネルIDの形式が無効です").setEphemeral(true).queue();
    }
  }

  /** /bridge voice_bridge enabled:true/false */
  private void handleVoiceBridge(SlashCommandInteractionEvent event) {
    boolean enabled = event.getOption("enabled").getAsBoolean();
    voiceManager.setVoiceEnabled(enabled);
    String msg = enabled
        ? "🔊 音声ブリッジを**有効**にしました。次回VC参加時に自動接続します。"
        : "🔇 音声ブリッジを**無効**にしました。VCには接続しません。";
    event.reply(msg).queue();
  }

  // ================================================================
  // /ch コマンド: チャンネル・カテゴリ作成
  // ================================================================

  private void handleChannel(SlashCommandInteractionEvent event) {
    switch (event.getSubcommandName()) {
      case "create_category" -> handleCreateCategory(event);
      case "create" -> handleCreateChannel(event);
    }
  }

  /**
   * /ch create_category name:カテゴリ名
   * AサーバーとBサーバーの両方に同名カテゴリを作成しリンクする。
   */
  private void handleCreateCategory(SlashCommandInteractionEvent event) {
    String name = event.getOption("name").getAsString();
    event.deferReply().queue();

    Thread.ofVirtual().start(() -> {
      JDA jda = event.getJDA();
      Guild guildA = jda.getGuildById(config.serverAId);
      Guild guildB = jda.getGuildById(config.serverBId);

      if (guildA == null || guildB == null) {
        event.getHook().sendMessage("❌ サーバーが見つかりません").queue();
        return;
      }

      try {
        // 既存チェック
        boolean existsA = !guildA.getCategoriesByName(name, true).isEmpty();
        boolean existsB = !guildB.getCategoriesByName(name, true).isEmpty();

        if (!existsA)
          guildA.createCategory(name).complete();
        if (!existsB)
          guildB.createCategory(name).complete();

        event.getHook().sendMessage(String.format(
            "✅ カテゴリ `%s` を作成しました\n  A: %s / B: %s",
            name,
            existsA ? "既存" : "新規作成",
            existsB ? "既存" : "新規作成")).queue();
      } catch (Exception e) {
        event.getHook().sendMessage("❌ カテゴリ作成失敗: " + e.getMessage()).queue();
      }
    });
  }

  /**
   * /ch create name:チャンネル名 type:text|voice|forum|announce [category:カテゴリ名]
   * AサーバーとBサーバーの両方に同名チャンネルを作成し、Webhookを設定してリンクする。
   */
  private void handleCreateChannel(SlashCommandInteractionEvent event) {
    String name = event.getOption("name").getAsString();
    String typeStr = event.getOption("type").getAsString().toLowerCase();
    OptionMapping catOpt = event.getOption("category");
    String catName = catOpt != null ? catOpt.getAsString() : null;
    event.deferReply().queue();

    Thread.ofVirtual().start(() -> {
      JDA jda = event.getJDA();
      Guild guildA = jda.getGuildById(config.serverAId);
      Guild guildB = jda.getGuildById(config.serverBId);

      if (guildA == null || guildB == null) {
        event.getHook().sendMessage("❌ サーバーが見つかりません").queue();
        return;
      }

      // カテゴリを両サーバーで解決（なければ作成）
      Category catA = null, catB = null;
      if (catName != null) {
        catA = guildA.getCategoriesByName(catName, true).stream().findFirst()
            .orElseGet(() -> guildA.createCategory(catName).complete());
        catB = guildB.getCategoriesByName(catName, true).stream().findFirst()
            .orElseGet(() -> guildB.createCategory(catName).complete());
      }
      final Category finalCatA = catA;
      final Category finalCatB = catB;

      try {
        switch (typeStr) {
          case "text" -> {
            ChannelAction<TextChannel> actA = guildA.createTextChannel(name);
            if (finalCatA != null)
              actA = actA.setParent(finalCatA);
            TextChannel chA = actA.complete();
            // A チャンネル作成直後に ChannelSyncListener の二重作成を抑制
            if (channelSync != null)
              channelSync.suppressCreate(chA.getIdLong());

            ChannelAction<TextChannel> actB = guildB.createTextChannel(name);
            if (finalCatB != null)
              actB = actB.setParent(finalCatB);
            TextChannel chB = actB.complete();

            String wbAtoB = chB.createWebhook("BridgeA→B").complete().getUrl();
            String wbBtoA = chA.createWebhook("BridgeB→A").complete().getUrl();
            config.linkTextChannels(chA.getIdLong(), chB.getIdLong(), wbAtoB, wbBtoA);

            event.getHook().sendMessage(String.format(
                "✅ テキストチャンネル `%s` を作成・リンクしました%s",
                name, catName != null ? " (カテゴリ: `" + catName + "`)" : "")).queue();
          }
          case "voice" -> {
            ChannelAction<VoiceChannel> actA = guildA.createVoiceChannel(name);
            if (finalCatA != null)
              actA = actA.setParent(finalCatA);
            VoiceChannel vcA = actA.complete();
            if (channelSync != null)
              channelSync.suppressCreate(vcA.getIdLong());

            ChannelAction<VoiceChannel> actB = guildB.createVoiceChannel(name);
            if (finalCatB != null)
              actB = actB.setParent(finalCatB);
            VoiceChannel vcB = actB.complete();

            config.linkVoiceChannels(vcA.getIdLong(), vcB.getIdLong());

            String wbAtoB = vcB.createWebhook("BridgeA→B").complete().getUrl();
            String wbBtoA = vcA.createWebhook("BridgeB→A").complete().getUrl();
            config.linkVoiceWebhooks(vcA.getIdLong(), vcB.getIdLong(), wbAtoB, wbBtoA);

            event.getHook().sendMessage(String.format(
                "✅ ボイスチャンネル `%s` を作成・リンクしました%s",
                name, catName != null ? " (カテゴリ: `" + catName + "`)" : "")).queue();
          }
          case "forum" -> {
            ChannelAction<ForumChannel> actA = guildA.createForumChannel(name);
            if (finalCatA != null)
              actA = actA.setParent(finalCatA);
            ForumChannel fcA = actA.complete();
            if (channelSync != null)
              channelSync.suppressCreate(fcA.getIdLong());

            ChannelAction<ForumChannel> actB = guildB.createForumChannel(name);
            if (finalCatB != null)
              actB = actB.setParent(finalCatB);
            ForumChannel fcB = actB.complete();

            config.linkForumChannels(fcA.getIdLong(), fcB.getIdLong());
            String wbAtoB = fcB.createWebhook("BridgeA→B").complete().getUrl();
            String wbBtoA = fcA.createWebhook("BridgeB→A").complete().getUrl();
            config.linkForumWebhooks(fcA.getIdLong(), fcB.getIdLong(), wbAtoB, wbBtoA);

            event.getHook().sendMessage(String.format(
                "✅ フォーラムチャンネル `%s` を作成・リンクしました%s",
                name, catName != null ? " (カテゴリ: `" + catName + "`)" : "")).queue();
          }
          case "announce" -> {
            ChannelAction<?> actA = guildA.createNewsChannel(name);
            if (finalCatA != null)
              actA = actA.setParent(finalCatA);
            TextChannel chA = (TextChannel) actA.complete();
            if (channelSync != null)
              channelSync.suppressCreate(chA.getIdLong());

            ChannelAction<?> actB = guildB.createNewsChannel(name);
            if (finalCatB != null)
              actB = actB.setParent(finalCatB);
            TextChannel chB = (TextChannel) actB.complete();

            String wbAtoB = chB.createWebhook("BridgeA→B").complete().getUrl();
            String wbBtoA = chA.createWebhook("BridgeB→A").complete().getUrl();
            config.linkTextChannels(chA.getIdLong(), chB.getIdLong(), wbAtoB, wbBtoA);

            event.getHook().sendMessage(String.format(
                "✅ アナウンスチャンネル `%s` を作成・リンクしました%s",
                name, catName != null ? " (カテゴリ: `" + catName + "`)" : "")).queue();
          }
          default -> event.getHook().sendMessage(
              "❌ 不明なチャンネル種別: `" + typeStr + "`\n"
                  + "使用可能: `text` / `voice` / `forum` / `announce`")
              .queue();
        }
      } catch (Exception e) {
        event.getHook().sendMessage("❌ チャンネル作成失敗: " + e.getMessage()).queue();
      }
    });
  }

  /**
   * Server A の全テキスト/VCチャンネルを Server B に自動複製。
   * カテゴリも含めて同名のものをBに作成する。
   */
  private void handleAutosetup(SlashCommandInteractionEvent event) {
    event.deferReply().queue();

    Thread.ofVirtual().start(() -> {
      JDA jda = event.getJDA();
      Guild guildA = jda.getGuildById(config.serverAId);
      Guild guildB = jda.getGuildById(config.serverBId);

      if (guildA == null || guildB == null) {
        event.getHook().sendMessage("❌ サーバーが見つかりません").queue();
        return;
      }

      int success = 0, failure = 0;

      // ---- テキストチャンネル ----
      for (TextChannel chA : guildA.getTextChannels()) {
        try {
          // 既にリンク済みならスキップ
          if (config.getMappedBChannel(chA.getIdLong()).isPresent()) {
            success++;
            continue;
          }

          Category catA = chA.getParentCategory();
          Category catB = resolveOrCreateCategoryInB(guildB, catA);

          TextChannel chB = guildB.getTextChannelsByName(chA.getName(), true)
              .stream().findFirst()
              .orElseGet(() -> {
                ChannelAction<TextChannel> a = guildB.createTextChannel(chA.getName());
                if (catB != null)
                  a = a.setParent(catB);
                return a.complete();
              });

          String wbAtoB = chB.createWebhook("BridgeA→B").complete().getUrl();
          String wbBtoA = chA.createWebhook("BridgeB→A").complete().getUrl();
          config.linkTextChannels(chA.getIdLong(), chB.getIdLong(), wbAtoB, wbBtoA);
          success++;
          Thread.sleep(600);
        } catch (Exception e) {
          System.err.printf("[autosetup] テキスト %s: %s%n", chA.getName(), e.getMessage());
          failure++;
        }
      }

      // ---- ボイスチャンネル ----
      for (var vcA : guildA.getVoiceChannels()) {
        try {
          Category catA = vcA.getParentCategory();
          Category catB = resolveOrCreateCategoryInB(guildB, catA);

          // B側VCを取得または作成
          net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel vcB;
          var existingBId = config.getMappedBVoice(vcA.getIdLong());
          if (existingBId.isPresent()) {
            vcB = guildB.getVoiceChannelById(existingBId.get());
            if (vcB == null)
              vcB = guildB.createVoiceChannel(vcA.getName())
                  .setParent(catB).complete();
          } else {
            vcB = guildB.getVoiceChannelsByName(vcA.getName(), true)
                .stream().findFirst()
                .orElseGet(() -> {
                  ChannelAction<net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel> a = guildB
                      .createVoiceChannel(vcA.getName());
                  if (catB != null)
                    a = a.setParent(catB);
                  return a.complete();
                });
            config.linkVoiceChannels(vcA.getIdLong(), vcB.getIdLong());
          }

          // Webhook がなければ作成（既存マッピングへの追加にも対応）
          if (!config.getBWebhooks().containsKey(vcB.getIdLong())) {
            String wbAtoB = vcB.createWebhook("BridgeA→B").complete().getUrl();
            String wbBtoA = vcA.createWebhook("BridgeB→A").complete().getUrl();
            config.linkVoiceWebhooks(vcA.getIdLong(), vcB.getIdLong(), wbAtoB, wbBtoA);
            System.out.printf("[autosetup] VC Webhook作成: %s%n", vcA.getName());
          }
          success++;
          Thread.sleep(600);
        } catch (Exception e) {
          System.err.printf("[autosetup] VC %s: %s%n", vcA.getName(), e.getMessage());
          failure++;
        }
      }

      // ---- フォーラムチャンネル ----
      for (ForumChannel fcA : guildA.getForumChannels()) {
        try {
          Category catA = fcA.getParentCategory();
          Category catB = resolveOrCreateCategoryInB(guildB, catA);

          // B側フォーラムを取得または作成
          ForumChannel fcB;
          var existingBId = config.getMappedBForum(fcA.getIdLong());
          if (existingBId.isPresent()) {
            fcB = guildB.getForumChannelById(existingBId.get());
            if (fcB == null) {
              ChannelAction<ForumChannel> a = guildB.createForumChannel(fcA.getName());
              if (catB != null)
                a = a.setParent(catB);
              fcB = a.complete();
            }
          } else {
            fcB = guildB.getForumChannelsByName(fcA.getName(), true)
                .stream().findFirst()
                .orElseGet(() -> {
                  ChannelAction<ForumChannel> a = guildB.createForumChannel(fcA.getName());
                  if (catB != null)
                    a = a.setParent(catB);
                  return a.complete();
                });
            config.linkForumChannels(fcA.getIdLong(), fcB.getIdLong());
          }

          // Webhook がなければ作成（既存マッピングへの追加にも対応）
          if (!config.getBWebhooks().containsKey(fcB.getIdLong())) {
            String wbAtoB = fcB.createWebhook("BridgeA→B").complete().getUrl();
            String wbBtoA = fcA.createWebhook("BridgeB→A").complete().getUrl();
            config.linkForumWebhooks(fcA.getIdLong(), fcB.getIdLong(), wbAtoB, wbBtoA);
            System.out.printf("[autosetup] フォーラム Webhook作成: %s%n", fcA.getName());
          }
          success++;
          Thread.sleep(600);
        } catch (Exception e) {
          System.err.printf("[autosetup] フォーラム %s: %s%n", fcA.getName(), e.getMessage());
          failure++;
        }
      }

      event.getHook().sendMessage(String.format(
          "✅ 自動セットアップ完了\n  テキストCh+フォーラム 成功: %d / 失敗: %d", success, failure)).queue();
    });
  }

  // ================================================================
  // ユーティリティ
  // ================================================================

  private Category resolveOrCreateCategoryInB(Guild guildB, Category catA) {
    if (catA == null)
      return null;
    return guildB.getCategoriesByName(catA.getName(), true)
        .stream().findFirst()
        .orElseGet(() -> guildB.createCategory(catA.getName()).complete());
  }
}
