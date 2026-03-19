package com.bridge;

import com.bridge.audio.VoiceBridgeManager;
import com.bridge.commands.BridgeCommands;
import com.bridge.config.BridgeConfig;
import com.bridge.listener.ChannelSyncListener;
import com.bridge.listener.TextBridgeListener;
import com.bridge.listener.VoiceStateListener;
import io.github.cdimascio.dotenv.Dotenv;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.MemberCachePolicy;
import net.dv8tion.jda.api.utils.cache.CacheFlag;

/**
 * 2Bot 構成:
 * jdaMain … テキスト・コマンド・チャンネル同期・Server A のVC接続
 * jdaB … Server B のVC接続専用（音声の片側を担う）
 */
public class Main {
  public static void main(String[] args) throws Exception {
    Dotenv env = Dotenv.configure().ignoreIfMissing().load();

    BridgeConfig config = new BridgeConfig(
        Long.parseLong(env.get("SERVER_A_ID")),
        Long.parseLong(env.get("SERVER_B_ID")),
        env.get("BRIDGE_USERNAME", "📨 Bサーバーより"),
        env.get("BRIDGE_AVATAR_URL", ""));

    VoiceBridgeManager voiceManager = new VoiceBridgeManager(config);
    BridgeCommands commands = new BridgeCommands(config, voiceManager);
    TextBridgeListener textListener = new TextBridgeListener(config);
    VoiceStateListener voiceListener = new VoiceStateListener(config, voiceManager);
    ChannelSyncListener syncListener = new ChannelSyncListener(config);

    // ---- メインBot (A・B 両サーバー参加) ----
    JDA jdaMain = JDABuilder.createDefault(env.get("DISCORD_TOKEN"))
        .enableIntents(
            GatewayIntent.GUILD_MESSAGES,
            GatewayIntent.MESSAGE_CONTENT,
            GatewayIntent.GUILD_VOICE_STATES,
            GatewayIntent.GUILD_MEMBERS)
        .enableCache(CacheFlag.VOICE_STATE, CacheFlag.MEMBER_OVERRIDES)
        .setMemberCachePolicy(MemberCachePolicy.ALL)
        .addEventListeners(textListener, voiceListener, commands, syncListener)
        .build()
        .awaitReady();

    // ---- 音声専用Bot B (Server B のVCに接続する専用Bot) ----
    JDA jdaB = JDABuilder.createDefault(env.get("DISCORD_TOKEN_B"))
        .enableIntents(
            GatewayIntent.GUILD_VOICE_STATES,
            GatewayIntent.GUILD_MEMBERS)
        .enableCache(CacheFlag.VOICE_STATE)
        .setMemberCachePolicy(MemberCachePolicy.VOICE)
        .build()
        .awaitReady();

    // JDA インスタンスと依存オブジェクトを注入
    voiceManager.setJdaMain(jdaMain);
    voiceManager.setJdaB(jdaB);
    syncListener.setJdaMain(jdaMain);
    textListener.setJdaMain(jdaMain); // VC内テキスト直接送信用
    commands.setChannelSync(syncListener); // コマンドによる二重作成抑制

    // スラッシュコマンドを登録（既に登録済みの場合はスキップ）
    commands.registerCommandsIfNeeded(jdaMain);

    System.out.printf("✅ メインBot 起動: %s%n", jdaMain.getSelfUser().getAsTag());
    System.out.printf("✅ 音声Bot B 起動: %s%n", jdaB.getSelfUser().getAsTag());
    System.out.printf("   Server A: %d%n", config.serverAId);
    System.out.printf("   Server B: %d%n", config.serverBId);
  }
}
