package dev.becerritoo.minemories.client.net;

import dev.becerritoo.minemories.common.Protocol;

/** 客户端主线程共用。按插件消息实际长度计费，停顿时最多积攒一个刻度和一个分片。 */
public final class UploadPacer {
    static final int BYTES_PER_SECOND = 640 * 1024;
    static final int CAPACITY = BYTES_PER_SECOND / 20 + Protocol.CHUNK_BYTES + 20;
    private static final long SECOND = 1_000_000_000L;
    private long credit = CAPACITY * SECOND;
    private long last;
    private long best = Long.MAX_VALUE, nextProbe, started, lastSample;
    private java.util.UUID probe;
    private int speed = 640, share = 1024, stable;

    public int rate() { return Math.min(speed, share); }

    // 仅在传输或准备传输期间检测，旧插件不响应时保留原速率。
    java.util.UUID probe(long now) {
        if (now < nextProbe) return null;
        if (now - started > 30 * SECOND) {
            best = Long.MAX_VALUE;
            stable = 0;
            speed = 640;
            share = 1024;
        }
        if (probe != null && now - started < 2 * SECOND) return null;
        if (probe != null && best != Long.MAX_VALUE) {
            speed = 64;
            stable = 0;
        }
        started = now;
        nextProbe = now + SECOND / 2;
        return probe = java.util.UUID.randomUUID();
    }

    void sample(java.util.UUID id, int limit, long now) {
        if (!id.equals(probe)) return;
        probe = null;
        share = limit;
        long rtt = Math.max(0, now - started);
        if (now - lastSample > 30 * SECOND) best = Long.MAX_VALUE;
        lastSample = now;
        best = Math.min(best, rtt);
        long extra = (rtt - best) / 1_000_000L;
        int target = extra >= 250 || rtt >= SECOND ? 64 : extra >= 120 ? 256 : extra >= 60 ? 640 : 1024;
        if (target <= speed) {
            speed = target;
            stable = 0;
        } else if (++stable >= 3) {
            speed = Math.min(target, speed == 64 ? 256 : speed == 256 ? 640 : 1024);
            stable = 0;
        }
    }

    public UploadPacer(long now) {
        last = nextProbe = now;
    }

    // 照片分片需攒足约 24 KiB，小视频包不能在每刻抢走这笔额度。
    public boolean acquireVideo(int bytes, long now, boolean photoWaiting) {
        return !photoWaiting && acquire(bytes, now);
    }

    public boolean acquire(int bytes, long now) {
        if (bytes < 1 || bytes > Protocol.MAX_PACKET_BYTES) throw new IllegalArgumentException();
        long elapsed = Math.clamp(now - last, 0L, SECOND);
        last = now;
        credit = Math.min(CAPACITY * SECOND, credit + elapsed * rate() * 1024);
        long cost = bytes * SECOND;
        if (cost > credit) return false;
        credit -= cost;
        return true;
    }
}
