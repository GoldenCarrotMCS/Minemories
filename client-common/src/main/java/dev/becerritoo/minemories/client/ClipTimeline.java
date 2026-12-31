package dev.becerritoo.minemories.client;

import java.util.function.ToIntFunction;
import static dev.becerritoo.minemories.client.MjpegAvi.*;

/** 录制与保存分开计时。等待写入器和收尾读回的时间都不进入 AVI。 */
final class ClipTimeline {
    private final int limit;
    private final long interval;
    private final long created;
    private long start, stoppedAt;
    private boolean started, stopped;
    private int frames;

    ClipTimeline(int limit, long now) {
        this(limit, now, 0);
    }

    ClipTimeline(int limit, long now, int seconds) {
        if (seconds < 0 || seconds > 10) throw new IllegalArgumentException("采样间隔");
        interval = seconds * 1_000_000_000L;
        this.limit = limit;
        created = now;
    }

    boolean preparing() { return !started && !stopped; }

    boolean start(long now, boolean ready) {
        if (!preparing() || !ready || expired(now)) return false;
        start = now;
        started = true;
        return true;
    }

    boolean expired(long now) {
        if (!started) return now - created >= 10_000_000_000L;
        if (interval > 0) return now - start >= interval * limit;
        return slot(now) >= limit;
    }

    static int elapsedFrames(long nanos) {
        return (int) (Math.clamp(nanos, 0L, 30_000_000_000L) * FPS / 1_000_000_000L);
    }

    static int durationFrames(long nanos) {
        return (int) ((Math.clamp(nanos, 0L, 30_000_000_000L) * FPS + 999_999_999L) / 1_000_000_000L);
    }

    int slot(long now) {
        if (started && interval > 0)
            return (int) Math.clamp(((stopped ? stoppedAt : now) - start) / interval, 0L, limit);
        return started ? Math.min(limit, elapsedFrames((stopped ? stoppedAt : now) - start)) : 0;
    }

    // 选最近的帧位。60 Hz 垂直同步的小幅提前不会被误判为重复帧。
    int captureSlot(long now) {
        if (interval > 0) return Math.min(limit - 1, slot(now));
        long elapsed = Math.clamp(now - start, 0L, 30_000_000_000L);
        return Math.min(limit - 1, (int) ((elapsed * FPS + 500_000_000L) / 1_000_000_000L));
    }

    void stop(long now, int lastSlot) {
        if (stopped) return;
        stopped = true;
        stoppedAt = now;
        if (started && interval > 0) frames = Math.min(limit, Math.max(lastSlot + 1, slot(now)));
        else if (started) frames = Math.min(limit, Math.max(lastSlot + 1, durationFrames(now - start)));
    }

    int frames() { return frames; }

    boolean awaitTail(long now, int pending) {
        return stopped && pending > 0 && now - stoppedAt < 500_000_000L;
    }

    String label(long now, String progress, int width, ToIntFunction<String> measure) {
        if (preparing()) return measure.applyAsInt("录像准备中 · C 取消") <= width ? "录像准备中 · C 取消" : "准备中";
        if (interval > 0) {
            String status = "延时 " + interval / 1_000_000_000L + "s · " + Math.min(limit, slot(now) + 1) + "/" + limit;
            return measure.applyAsInt(status + " · C 停止") <= width ? status + " · C 停止" : status;
        }
        return fit("REC", slot(now) / FPS, limit / FPS, progress, width, measure);
    }

    static String fit(String mode, int elapsed, int seconds, String progress, int width, ToIntFunction<String> measure) {
        String time = mode + " " + elapsed + "/" + seconds + "s";
        String info = progress.isEmpty() ? time : time + " · " + progress;
        String full = info + " · C 停止";
        if (measure.applyAsInt(full) <= width) return full;
        if (measure.applyAsInt(info) <= width) return info;
        int focal = progress.indexOf(" · ");
        if (focal > 0) {
            String segment = time + " · " + progress.substring(0, focal);
            if (measure.applyAsInt(segment) <= width) return segment;
        }
        return measure.applyAsInt(time) <= width ? time : elapsed + "/" + seconds + "s";
    }
}
