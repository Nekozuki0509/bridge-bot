package com.bridge.config;

/**
 * Bサーバーのユーザー β を Aサーバーに転送する際に
 * 別のユーザー α として偽装するためのマッピング情報。
 */
public class UserMapping {
    /** β のDiscord ID (Bサーバーで発言する本人) */
    public long sourceUserId;
    /** α のDiscord ID (偽装元。refreshコマンドで再取得に使用) */
    public long targetUserId;
    /** A サーバーに表示する名前 (α のdisplay name) */
    public String targetDisplayName;
    /** A サーバーに表示するアイコンURL (α のavatar) */
    public String targetAvatarUrl;

    // Gson 用デフォルトコンストラクタ
    public UserMapping() {}

    public UserMapping(long sourceUserId, long targetUserId,
                       String targetDisplayName, String targetAvatarUrl) {
        this.sourceUserId      = sourceUserId;
        this.targetUserId      = targetUserId;
        this.targetDisplayName = targetDisplayName;
        this.targetAvatarUrl   = targetAvatarUrl;
    }

    @Override
    public String toString() {
        return "UserMapping{src=" + sourceUserId +
               ", tgt=" + targetUserId +
               ", name='" + targetDisplayName + "'}";
    }
}
