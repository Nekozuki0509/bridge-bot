# Discord Bridge Bot (Java / JDA 5)

AサーバーとBサーバーを双方向にブリッジするBot。

## 機能

| 機能 | 詳細 |
|------|------|
| **テキスト A→B** | 元のユーザー名・アイコンで転送 (Webhook偽装) |
| **テキスト B→A** | β→α ユーザーマッピングを適用して転送 |
| **VC 参加通知** | 片方のサーバーに入ったことをもう片方に通知 |
| **音声中継** | 2サーバーのVCの音声をリアルタイムにパイプ接続 |
| **スラッシュコマンド** | `/map`, `/bridge` でAB両サーバーから操作可能 |

## セットアップ

### 1. Bot 作成

1. https://discord.com/developers/applications でアプリ作成
2. **Bot** タブ → Token をコピー
3. **Privileged Gateway Intents** を全てON:
   - Server Members Intent
   - Message Content Intent
   - Presence Intent
4. **OAuth2 → URL Generator** で以下を選択:
   - Scopes: `bot`, `applications.commands`
   - Bot Permissions: `Administrator`
5. 生成URLで **AとBの両方のサーバーに招待**

### 2. 環境変数設定

```bash
cp .env.example .env
# .env を編集してトークン・サーバーIDを入力
```

### 3. ビルド＆起動

```bash
./gradlew jar
java -jar build/libs/discord-bridge-1.0.0.jar
```

### 4. 自動セットアップ (推奨)

どちらかのサーバーで管理者が:

```
/bridge autosetup
```

→ Server A の全テキストチャンネルが B に複製され、Webhook も自動設定されます。

---

## スラッシュコマンド

### ユーザーマッピング

```
/map add    real_user:@β  fake_user:@α
```
→ Bサーバーで β が発言すると、Aサーバーには **α の名前・アイコン** で表示される。

```
/map remove real_user:@β       # マッピング削除
/map list                      # 一覧表示
/map refresh real_user:@β      # α の最新アバター・名前を再取得
```

> **前提**: β も α も両方 **Bサーバーのメンバー** である必要があります。

### ブリッジ設定

```
/bridge status                              # 現在の設定を確認
/bridge notify [channel_a:#ch] [channel_b:#ch]  # VC参加通知チャンネルを設定
/bridge link_voice vc_a_id:123 vc_b_id:456  # VCを手動でリンク
/bridge autosetup                           # テキスト全自動セットアップ
```

---

## 音声ブリッジの仕組み

```
Server A VC ──► [Opus decode] ──► PCMキュー A→B ──► [Opus encode] ──► Server B VC
Server B VC ──► [Opus decode] ──► PCMキュー B→A ──► [Opus encode] ──► Server A VC
```

- ユーザーが **Aまたは B の VCに参加** すると自動的に対応チャンネルを検索してブリッジ開始
- チャンネル名が一致すれば自動マッチング (事前に `/bridge link_voice` で手動指定も可)
- 両チャンネルの人間ユーザーが **全員退出** するとブリッジ停止

---

## 注意事項

- JDA の AudioManager は **1ギルドにつき1VCまで同時接続**。複数VCの同時ブリッジは不可。
- 音声受信には Bot の **自己ミュート解除** が必要 (自動で設定済み)。
- `bridge_config.json` に全設定が保存され、再起動後も維持される。
