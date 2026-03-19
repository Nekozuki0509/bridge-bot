package com.bridge.audio;

import net.dv8tion.jda.api.audio.AudioReceiveHandler;
import net.dv8tion.jda.api.audio.CombinedAudio;

import java.util.concurrent.LinkedBlockingQueue;

/**
 * JDA の AudioReceiveHandler 実装。
 * サーバーから受信した 20ms の PCM フレームをキューに積む。
 *
 * <p>キューは {@link BridgeAudioSender} が消費することで
 * もう一方のサーバーへ音声が流れる。</p>
 */
public class BridgeAudioReceiver implements AudioReceiveHandler {

    /** 最大バッファ量: 5秒分 (20ms × 250フレーム) */
    private static final int MAX_QUEUE_FRAMES = 250;

    private final LinkedBlockingQueue<byte[]> queue;

    public BridgeAudioReceiver(LinkedBlockingQueue<byte[]> queue) {
        this.queue = queue;
    }

    /** Combined (全ユーザーのミックス) を受信する */
    @Override
    public boolean canReceiveCombined() {
        return true;
    }

    /**
     * JDA から 20ms ごとに呼ばれる。
     * キューが満杯の場合は最古フレームを捨てて新フレームを挿入し、
     * バッファが際限なく膨らまないようにする。
     */
    @Override
    public void handleCombinedAudio(CombinedAudio combined) {
        byte[] pcm = combined.getAudioData(1.0);
        if (queue.size() >= MAX_QUEUE_FRAMES) {
            queue.poll(); // 古いフレームを破棄
        }
        queue.offer(pcm);
    }
}
