package com.bridge.audio;

import net.dv8tion.jda.api.audio.AudioSendHandler;

import java.nio.ByteBuffer;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * JDA の AudioSendHandler 実装。
 * {@link BridgeAudioReceiver} がキューに積んだ PCM フレームを
 * JDA に渡す。JDA 側で Opus エンコードして Discord に送信される。
 */
public class BridgeAudioSender implements AudioSendHandler {

    private final LinkedBlockingQueue<byte[]> queue;
    private byte[] currentFrame;

    public BridgeAudioSender(LinkedBlockingQueue<byte[]> queue) {
        this.queue = queue;
    }

    /** キューにフレームがあれば送信可能 */
    @Override
    public boolean canProvide() {
        currentFrame = queue.poll();
        return currentFrame != null;
    }

    /** 20ms 分の PCM データを ByteBuffer で返す */
    @Override
    public ByteBuffer provide20MsAudio() {
        return ByteBuffer.wrap(currentFrame);
    }

    /**
     * false を返すことで「PCM を提供する」と JDA に伝える。
     * JDA がここで受け取った PCM を Opus にエンコードして送信する。
     */
    @Override
    public boolean isOpus() {
        return false;
    }
}
