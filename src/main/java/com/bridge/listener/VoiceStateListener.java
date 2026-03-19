package com.bridge.listener;

import com.bridge.audio.VoiceBridgeManager;
import com.bridge.config.BridgeConfig;
import com.bridge.config.UserMapping;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import net.dv8tion.jda.api.entities.channel.unions.AudioChannelUnion;
import net.dv8tion.jda.api.events.guild.voice.GuildVoiceUpdateEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;

/**
 * ボイスチャンネルの入退室イベントを処理する。
 *
 * <h3>処理順序について</h3>
 * <p>
 * JDA の {@link GuildVoiceUpdateEvent} は、ユーザーが VC を移動した場合に
 * {@code joined} と {@code left} の両方を持つ。
 * このとき <b>left を先に処理し、次に joined を処理する</b>。
 * 逆順（joined→left）だと、ブリッジ開始直後に元のVCが空になったとして
 * ブリッジが即座に停止してしまう競合状態が発生するため。
 * </p>
 *
 * <p>
 * Bot のイベントは完全無視。人間ユーザーの入退室のみをトリガーにする。
 * </p>
 */
public class VoiceStateListener extends ListenerAdapter {

  private final BridgeConfig config;
  private final VoiceBridgeManager voiceManager;

  public VoiceStateListener(BridgeConfig config, VoiceBridgeManager voiceManager) {
    this.config = config;
    this.voiceManager = voiceManager;
  }

  @Override
  public void onGuildVoiceUpdate(GuildVoiceUpdateEvent event) {
    // Bot のイベントは完全無視（JDA内部再接続と競合するため）
    if (event.getMember().getUser().isBot())
      return;

    long guildId = event.getGuild().getIdLong();
    boolean isServerA = (guildId == config.serverAId);
    boolean isServerB = (guildId == config.serverBId);
    if (!isServerA && !isServerB)
      return;

    Member member = event.getMember();
    AudioChannelUnion joinedUnion = event.getChannelJoined();
    AudioChannelUnion leftUnion = event.getChannelLeft();

    VoiceChannel joined = (joinedUnion instanceof VoiceChannel vc) ? vc : null;
    VoiceChannel left = (leftUnion instanceof VoiceChannel vc) ? vc : null;

    // ★ left を先に処理する。
    // ユーザーが VC を移動した場合（joined != null && left != null）、
    // joined を先に処理するとブリッジが起動した直後に
    // 元のVC（left）が空になってブリッジが止まる競合状態が発生する。
    // left を先に処理することで、VoiceBridgeManager 側の
    // 「ブリッジ中のVCかどうか」チェックが正しく機能する。
    if (left != null)
      handleHumanLeave(left, isServerA);
    if (joined != null)
      handleHumanJoin(member, joined, isServerA);
  }

  // ----------------------------------------------------------------

  private void handleHumanJoin(Member member, VoiceChannel vc, boolean isServerA) {
    // A に入った → B の通知チャンネルへ / B に入った → A の通知チャンネルへ
    long notifyId = isServerA
        ? config.getNotifyChannelBId()
        : config.getNotifyChannelAId();

    if (notifyId != 0) {
      if (isServerA) {
        // A サーバーのユーザーは実名をそのまま表示
        voiceManager.sendNotification(notifyId, String.format(
            "🔊 **%s** が **Aサーバー** の `%s` に参加しました",
            member.getEffectiveName(), vc.getName()));
      } else {
        // B サーバーのユーザーは β→α マッピングを適用した名前で表示
        // マッピング未登録のユーザーは bridgeUsername（Bの実名は出さない）
        String maskedName = config.getUserMapping(member.getIdLong())
            .map(m -> m.targetDisplayName)
            .orElse(config.bridgeUsername);
        voiceManager.sendNotification(notifyId, String.format(
            "🔊 **%s** が **Bサーバー** の `%s` に参加しました",
            maskedName, vc.getName()));
      }
    }

    voiceManager.onUserJoinedVoice(vc, isServerA);
  }

  private void handleHumanLeave(VoiceChannel vc, boolean isServerA) {
    long humanCount = vc.getMembers().stream()
        .filter(m -> !m.getUser().isBot())
        .count();

    if (humanCount == 0) {
      // VoiceBridgeManager 側でブリッジ中のVCかどうかを判定する
      voiceManager.onVoiceChannelEmpty(vc, isServerA);
    }
  }
}
