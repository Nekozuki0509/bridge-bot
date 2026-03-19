package com.bridge.audio;

import com.bridge.config.BridgeConfig;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import net.dv8tion.jda.api.managers.AudioManager;

import java.util.Optional;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 2Bot 構成による音声ブリッジ管理。
 *
 * <h3>設計方針</h3>
 * <ul>
 * <li>jdaMain が Server A の VC に接続する</li>
 * <li>jdaB が Server B の VC に接続する</li>
 * <li>JDA の AudioWebSocket 再接続は JDA に完全に委ねる（setAutoReconnect はデフォルト true
 * のまま）</li>
 * <li>ブリッジの開始/停止は「人間ユーザーの入退室」のみをトリガーにする</li>
 * <li>Bot の VC 入退室イベントには一切干渉しない</li>
 * </ul>
 *
 * <h3>停止条件</h3>
 * <p>
 * ブリッジ中の A側または B側 VC の人間ユーザーが 0 人になった場合のみ停止する。
 * 関係のない他の VC が空になっても停止しない。
 * </p>
 */
public class VoiceBridgeManager {

  private final BridgeConfig config;
  private JDA jdaMain;
  private JDA jdaB;

  private final AtomicBoolean bridgeActive = new AtomicBoolean(false);
  /** false のとき onUserJoinedVoice を無視して音声ブリッジを起動しない */
  private final AtomicBoolean voiceEnabled = new AtomicBoolean(true);

  /** ブリッジ中の A側VC ID（0=未設定） */
  private final AtomicLong bridgedVcAId = new AtomicLong(0);
  /** ブリッジ中の B側VC ID（0=未設定） */
  private final AtomicLong bridgedVcBId = new AtomicLong(0);

  private LinkedBlockingQueue<byte[]> queueAtoB;
  private LinkedBlockingQueue<byte[]> queueBtoA;

  public VoiceBridgeManager(BridgeConfig config) {
    this.config = config;
  }

  public void setJdaMain(JDA jda) {
    this.jdaMain = jda;
  }

  public void setJdaB(JDA jda) {
    this.jdaB = jda;
  }

  // ================================================================
  // 公開 API
  // ================================================================

  /** 人間ユーザーが VC に参加 → ブリッジ開始 */
  public synchronized void onUserJoinedVoice(VoiceChannel vc, boolean fromServerA) {
    if (!voiceEnabled.get())
      return; // 音声ブリッジが無効化されている
    if (bridgeActive.get())
      return;
    if (jdaMain == null || jdaB == null)
      return;

    VoiceChannel vcA = fromServerA ? vc : resolveVcA(vc);
    VoiceChannel vcB = fromServerA ? resolveVcB(vc) : vc;

    if (vcA == null || vcB == null) {
      System.out.printf("[VoiceBridge] 対応VCが見つかりません: %s%n", vc.getName());
      return;
    }

    config.linkVoiceChannels(vcA.getIdLong(), vcB.getIdLong());
    startBridge(vcA, vcB);
  }

  /**
   * 人間ユーザーが退出したVCを受け取り、そのVCがブリッジ中のVCであれば停止する。
   *
   * <p>
   * <b>重要:</b> ブリッジ中のVCかどうかを必ずチェックすること。
   * ユーザーが別のVCから移動してきた場合、元のVCの退出イベントも同時に発火するため、
   * 関係のないVCが空になってもブリッジを停止しないようにする。
   * </p>
   */
  public synchronized void onVoiceChannelEmpty(VoiceChannel vc, boolean fromServerA) {
    if (!bridgeActive.get())
      return;

    long vcId = vc.getIdLong();
    long aId = bridgedVcAId.get();
    long bId = bridgedVcBId.get();

    // ブリッジ中のVCでなければ無視
    if (vcId != aId && vcId != bId) {
      System.out.printf("[VoiceBridge] 無関係のVCが空になりました（無視）: %s%n", vc.getName());
      return;
    }

    System.out.printf("[VoiceBridge] ブリッジ中のVCが空 (%s) → ブリッジ停止%n", vc.getName());
    stopBridge();
  }

  public boolean isBridgeActive() {
    return bridgeActive.get();
  }

  public boolean isVoiceEnabled() {
    return voiceEnabled.get();
  }

  /**
   * 音声ブリッジの有効/無効を切り替える。
   * false にすると以降の onUserJoinedVoice が無視される。
   * 既に接続中の場合は即座に停止する。
   */
  public synchronized void setVoiceEnabled(boolean enabled) {
    voiceEnabled.set(enabled);
    if (!enabled && bridgeActive.get()) {
      System.out.println("[VoiceBridge] 音声ブリッジを無効化しました → 停止");
      stopBridge();
    }
  }

  public void sendNotification(long channelId, String message) {
    if (jdaMain == null || channelId == 0)
      return;
    TextChannel ch = jdaMain.getTextChannelById(channelId);
    if (ch != null)
      ch.sendMessage(message).queue();
  }

  // ================================================================
  // 内部処理
  // ================================================================

  private void startBridge(VoiceChannel vcA, VoiceChannel vcB) {
    queueAtoB = new LinkedBlockingQueue<>(250);
    queueBtoA = new LinkedBlockingQueue<>(250);

    bridgedVcAId.set(vcA.getIdLong());
    bridgedVcBId.set(vcB.getIdLong());

    // jdaMain → Server A の VC
    AudioManager amA = getAudioManager(jdaMain, config.serverAId);
    if (amA == null) {
      System.err.println("[VoiceBridge] Server A の AudioManager 取得失敗");
      bridgedVcAId.set(0);
      bridgedVcBId.set(0);
      return;
    }
    amA.setSelfDeafened(false);
    amA.setSelfMuted(false);
    amA.setReceivingHandler(new BridgeAudioReceiver(queueAtoB));
    amA.setSendingHandler(new BridgeAudioSender(queueBtoA));
    amA.openAudioConnection(vcA);

    // jdaB → Server B の VC
    AudioManager amB = getAudioManager(jdaB, config.serverBId);
    if (amB == null) {
      System.err.println("[VoiceBridge] Server B の AudioManager 取得失敗");
      amA.closeAudioConnection();
      bridgedVcAId.set(0);
      bridgedVcBId.set(0);
      return;
    }
    amB.setSelfDeafened(false);
    amB.setSelfMuted(false);
    amB.setReceivingHandler(new BridgeAudioReceiver(queueBtoA));
    amB.setSendingHandler(new BridgeAudioSender(queueAtoB));
    amB.openAudioConnection(vcB);

    bridgeActive.set(true);
    System.out.printf("🔊 音声ブリッジ開始: [A] %s (id=%d) ↔ [B] %s (id=%d)%n",
        vcA.getName(), vcA.getIdLong(), vcB.getName(), vcB.getIdLong());
  }

  private synchronized void stopBridge() {
    bridgeActive.set(false);

    AudioManager amA = getAudioManager(jdaMain, config.serverAId);
    AudioManager amB = getAudioManager(jdaB, config.serverBId);
    if (amA != null)
      amA.closeAudioConnection();
    if (amB != null)
      amB.closeAudioConnection();

    queueAtoB = null;
    queueBtoA = null;
    bridgedVcAId.set(0);
    bridgedVcBId.set(0);
    System.out.println("🔇 音声ブリッジ停止");
  }

  // ----------------------------------------------------------------

  private VoiceChannel resolveVcB(VoiceChannel vcA) {
    Optional<Long> mapped = config.getMappedBVoice(vcA.getIdLong());
    if (mapped.isPresent()) {
      Guild g = jdaB.getGuildById(config.serverBId);
      return g != null ? g.getVoiceChannelById(mapped.get()) : null;
    }
    return findVcByName(jdaB, config.serverBId, vcA.getName());
  }

  private VoiceChannel resolveVcA(VoiceChannel vcB) {
    Optional<Long> mapped = config.getMappedAVoice(vcB.getIdLong());
    if (mapped.isPresent()) {
      Guild g = jdaMain.getGuildById(config.serverAId);
      return g != null ? g.getVoiceChannelById(mapped.get()) : null;
    }
    return findVcByName(jdaMain, config.serverAId, vcB.getName());
  }

  private VoiceChannel findVcByName(JDA jda, long guildId, String name) {
    Guild g = jda.getGuildById(guildId);
    if (g == null)
      return null;
    return g.getVoiceChannelsByName(name, true).stream().findFirst().orElse(null);
  }

  private AudioManager getAudioManager(JDA jda, long guildId) {
    if (jda == null)
      return null;
    Guild g = jda.getGuildById(guildId);
    return g != null ? g.getAudioManager() : null;
  }
}
