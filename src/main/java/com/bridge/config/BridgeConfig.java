package com.bridge.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ブリッジ設定の読み書きを担うクラス。
 * すべての変更は即座に bridge_config.json に永続化される。
 */
public class BridgeConfig {

  private static final Path CONFIG_FILE = Path.of("bridge_config.json");
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

  // ---- 起動時に環境変数から固定される値 ----
  public final long serverAId;
  public final long serverBId;
  public final String bridgeUsername;
  public final String bridgeAvatarUrl;

  // ---- 永続化される設定 ----
  /** テキスト/アナウンスチャンネルマップ: A channel_id → B channel_id */
  private final Map<Long, Long> textChannelMap = new ConcurrentHashMap<>();
  /** A→B Webhook URL: B channel_id → URL */
  private final Map<Long, String> bWebhooks = new ConcurrentHashMap<>();
  /** B→A Webhook URL: A channel_id → URL */
  private final Map<Long, String> aWebhooks = new ConcurrentHashMap<>();
  /** ボイス/ステージチャンネルマップ: A vc_id → B vc_id */
  private final Map<Long, Long> voiceChannelMap = new ConcurrentHashMap<>();
  /** フォーラム/メディアチャンネルマップ: A forum_id → B forum_id */
  private final Map<Long, Long> forumChannelMap = new ConcurrentHashMap<>();
  /** スレッドマップ: A thread_id → B thread_id */
  private final Map<Long, Long> threadChannelMap = new ConcurrentHashMap<>();
  /**
   * スレッドの親チャンネルマップ: thread_id → 親チャンネルID
   * A側・B側どちらのスレッドIDもここに入れる。
   * キャッシュ不要でWebhook URLを引けるようにするために使う。
   */
  private final Map<Long, Long> threadParentMap = new ConcurrentHashMap<>();
  /** ユーザーマッピング: B user_id (β) → UserMapping */
  private final Map<Long, UserMapping> userMappings = new ConcurrentHashMap<>();
  /** VC参加通知チャンネルID */
  private long notifyChannelAId = 0;
  private long notifyChannelBId = 0;

  // ================================================================
  // コンストラクタ
  // ================================================================

  public BridgeConfig(long serverAId, long serverBId,
      String bridgeUsername, String bridgeAvatarUrl) {
    this.serverAId = serverAId;
    this.serverBId = serverBId;
    this.bridgeUsername = bridgeUsername;
    this.bridgeAvatarUrl = bridgeAvatarUrl;
    load();
  }

  // ================================================================
  // 参照系
  // ================================================================

  public Map<Long, Long> getTextChannelMap() {
    return Collections.unmodifiableMap(textChannelMap);
  }

  public Map<Long, String> getBWebhooks() {
    return Collections.unmodifiableMap(bWebhooks);
  }

  public Map<Long, String> getAWebhooks() {
    return Collections.unmodifiableMap(aWebhooks);
  }

  public Map<Long, Long> getVoiceChannelMap() {
    return Collections.unmodifiableMap(voiceChannelMap);
  }

  public Map<Long, Long> getForumChannelMap() {
    return Collections.unmodifiableMap(forumChannelMap);
  }

  public Map<Long, Long> getThreadChannelMap() {
    return Collections.unmodifiableMap(threadChannelMap);
  }

  public Map<Long, UserMapping> getUserMappings() {
    return Collections.unmodifiableMap(userMappings);
  }

  public long getNotifyChannelAId() {
    return notifyChannelAId;
  }

  public long getNotifyChannelBId() {
    return notifyChannelBId;
  }

  public Optional<Long> getMappedBChannel(long aId) {
    return Optional.ofNullable(textChannelMap.get(aId));
  }

  public Optional<Long> getMappedBVoice(long aId) {
    return Optional.ofNullable(voiceChannelMap.get(aId));
  }

  public Optional<Long> getMappedBForum(long aId) {
    return Optional.ofNullable(forumChannelMap.get(aId));
  }

  public Optional<Long> getMappedBThread(long aId) {
    return Optional.ofNullable(threadChannelMap.get(aId));
  }

  /** thread_id（A/B どちらでも可）→ 親チャンネルID */
  public Optional<Long> getThreadParent(long threadId) {
    return Optional.ofNullable(threadParentMap.get(threadId));
  }

  public Optional<Long> getMappedAChannel(long bId) {
    return textChannelMap.entrySet().stream()
        .filter(e -> e.getValue().equals(bId)).map(Map.Entry::getKey).findFirst();
  }

  public Optional<Long> getMappedAVoice(long bId) {
    return voiceChannelMap.entrySet().stream()
        .filter(e -> e.getValue().equals(bId)).map(Map.Entry::getKey).findFirst();
  }

  public Optional<Long> getMappedAForum(long bId) {
    return forumChannelMap.entrySet().stream()
        .filter(e -> e.getValue().equals(bId)).map(Map.Entry::getKey).findFirst();
  }

  public Optional<Long> getMappedAThread(long bId) {
    return threadChannelMap.entrySet().stream()
        .filter(e -> e.getValue().equals(bId)).map(Map.Entry::getKey).findFirst();
  }

  public Optional<UserMapping> getUserMapping(long betaUserId) {
    return Optional.ofNullable(userMappings.get(betaUserId));
  }

  // ================================================================
  // 更新系
  // ================================================================

  public void linkTextChannels(long aId, long bId, String bWebhookUrl, String aWebhookUrl) {
    textChannelMap.put(aId, bId);
    bWebhooks.put(bId, bWebhookUrl);
    aWebhooks.put(aId, aWebhookUrl);
    save();
  }

  public void unlinkTextChannel(long aId) {
    Long bId = textChannelMap.remove(aId);
    if (bId != null)
      bWebhooks.remove(bId);
    aWebhooks.remove(aId);
    save();
  }

  public void linkVoiceChannels(long aId, long bId) {
    voiceChannelMap.put(aId, bId);
    save();
  }

  /** VCチャンネルに Webhook URL を紐付ける（テキストチャット用） */
  public void linkVoiceWebhooks(long aId, long bId, String bWebhookUrl, String aWebhookUrl) {
    bWebhooks.put(bId, bWebhookUrl);
    aWebhooks.put(aId, aWebhookUrl);
    save();
  }

  public void unlinkVoiceChannel(long aId) {
    Long bId = voiceChannelMap.remove(aId);
    if (bId != null)
      bWebhooks.remove(bId);
    aWebhooks.remove(aId);
    save();
  }

  public void linkForumChannels(long aId, long bId) {
    forumChannelMap.put(aId, bId);
    save();
  }

  /** フォーラムチャンネルに Webhook URL を紐付ける */
  public void linkForumWebhooks(long aId, long bId, String bWebhookUrl, String aWebhookUrl) {
    bWebhooks.put(bId, bWebhookUrl);
    aWebhooks.put(aId, aWebhookUrl);
    save();
  }

  public void unlinkForumChannel(long aId) {
    Long bId = forumChannelMap.remove(aId);
    if (bId != null)
      bWebhooks.remove(bId);
    aWebhooks.remove(aId);
    save();
  }

  /**
   * @param aId       A側スレッドID
   * @param bId       B側スレッドID
   * @param aParentId A側の親チャンネルID（Webhook URL 引き当て用）
   * @param bParentId B側の親チャンネルID（Webhook URL 引き当て用）
   */
  public void linkThreadChannels(long aId, long bId, long aParentId, long bParentId) {
    threadChannelMap.put(aId, bId);
    threadParentMap.put(aId, aParentId);
    threadParentMap.put(bId, bParentId);
    save();
  }

  public void unlinkThreadChannel(long aId) {
    Long bId = threadChannelMap.remove(aId);
    threadParentMap.remove(aId);
    if (bId != null)
      threadParentMap.remove(bId);
    save();
  }

  public void addUserMapping(long betaUserId, long alphaUserId,
      String displayName, String avatarUrl) {
    userMappings.put(betaUserId,
        new UserMapping(betaUserId, alphaUserId, displayName, avatarUrl));
    save();
  }

  public boolean removeUserMapping(long betaUserId) {
    boolean removed = userMappings.remove(betaUserId) != null;
    if (removed)
      save();
    return removed;
  }

  public void setNotifyChannels(long aId, long bId) {
    notifyChannelAId = aId;
    notifyChannelBId = bId;
    save();
  }

  // ================================================================
  // 永続化
  // ================================================================

  private static class ConfigData {
    Map<String, String> textChannelMap = new HashMap<>();
    Map<String, String> bWebhooks = new HashMap<>();
    Map<String, String> aWebhooks = new HashMap<>();
    Map<String, String> voiceChannelMap = new HashMap<>();
    Map<String, String> forumChannelMap = new HashMap<>();
    Map<String, String> threadChannelMap = new HashMap<>();
    Map<String, String> threadParentMap = new HashMap<>();
    Map<String, UserMapping> userMappings = new HashMap<>();
    long notifyChannelA = 0;
    long notifyChannelB = 0;
  }

  private synchronized void save() {
    ConfigData d = new ConfigData();
    textChannelMap.forEach((k, v) -> d.textChannelMap.put(k.toString(), v.toString()));
    bWebhooks.forEach((k, v) -> d.bWebhooks.put(k.toString(), v));
    aWebhooks.forEach((k, v) -> d.aWebhooks.put(k.toString(), v));
    voiceChannelMap.forEach((k, v) -> d.voiceChannelMap.put(k.toString(), v.toString()));
    forumChannelMap.forEach((k, v) -> d.forumChannelMap.put(k.toString(), v.toString()));
    threadChannelMap.forEach((k, v) -> d.threadChannelMap.put(k.toString(), v.toString()));
    threadParentMap.forEach((k, v) -> d.threadParentMap.put(k.toString(), v.toString()));
    userMappings.forEach((k, v) -> d.userMappings.put(k.toString(), v));
    d.notifyChannelA = notifyChannelAId;
    d.notifyChannelB = notifyChannelBId;
    try (Writer w = Files.newBufferedWriter(CONFIG_FILE)) {
      GSON.toJson(d, w);
    } catch (IOException e) {
      System.err.println("[BridgeConfig] 保存エラー: " + e.getMessage());
    }
  }

  private synchronized void load() {
    if (!Files.exists(CONFIG_FILE))
      return;
    try (Reader r = Files.newBufferedReader(CONFIG_FILE)) {
      ConfigData d = GSON.fromJson(r, ConfigData.class);
      if (d == null)
        return;
      d.textChannelMap.forEach((k, v) -> textChannelMap.put(Long.parseLong(k), Long.parseLong(v)));
      d.bWebhooks.forEach((k, v) -> bWebhooks.put(Long.parseLong(k), v));
      d.aWebhooks.forEach((k, v) -> aWebhooks.put(Long.parseLong(k), v));
      d.voiceChannelMap.forEach((k, v) -> voiceChannelMap.put(Long.parseLong(k), Long.parseLong(v)));
      if (d.forumChannelMap != null)
        d.forumChannelMap.forEach((k, v) -> forumChannelMap.put(Long.parseLong(k), Long.parseLong(v)));
      if (d.threadChannelMap != null)
        d.threadChannelMap.forEach((k, v) -> threadChannelMap.put(Long.parseLong(k), Long.parseLong(v)));
      if (d.threadParentMap != null)
        d.threadParentMap.forEach((k, v) -> threadParentMap.put(Long.parseLong(k), Long.parseLong(v)));
      d.userMappings.forEach((k, v) -> userMappings.put(Long.parseLong(k), v));
      notifyChannelAId = d.notifyChannelA;
      notifyChannelBId = d.notifyChannelB;
      System.out.println("[BridgeConfig] 設定を読み込みました");
    } catch (IOException | NumberFormatException e) {
      System.err.println("[BridgeConfig] 読み込みエラー: " + e.getMessage());
    }
  }
}
