package dev.becerritoo.minemories.client.net;

import dev.becerritoo.minemories.common.Protocol;

/** 客户端主线程共用。按插件消息实际长度计费，停顿时最多积攒一个刻度和一个分片。 */
public final class UploadPacer {
    static final int BYTES_PER_SECOND = 640 * 1024;
    static final int CAPACITY = BYTES_PER_SECOND / 20 + Protocol.CHUNK_BYTES + 20;
    private static final long SECOND = 1_000_000_000L;
    private long credit = CAPACITY * SECOND;
    private long last;

    public UploadPacer(long now) {
        last = now;
    }

    public boolean acquire(int bytes, long now) {
        if (bytes < 1 || bytes > Protocol.MAX_PACKET_BYTES) throw new IllegalArgumentException();
        long elapsed = Math.clamp(now - last, 0L, SECOND);
        last = now;
        credit = Math.min(CAPACITY * SECOND, credit + elapsed * BYTES_PER_SECOND);
        long cost = bytes * SECOND;
        if (cost > credit) return false;
        credit -= cost;
        return true;
    }
}
