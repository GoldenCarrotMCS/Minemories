package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.common.WideFrame;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 收包线程只安排解码，渲染线程按时钟取图，不等待未完成的任务。 */
final class PlaybackBuffer {
    private static final int CAPACITY = 40;
    final UUID wall;
    private final LinkedHashMap<Integer, CompletableFuture<int[]>> images = new LinkedHashMap<>();
    private record Cached(byte[] jpeg, WideFrame format) {}
    private DecodeBudget budget = new DecodeBudget();
    private Video prefix;
    private final Cached[] cache = new Cached[Video.MAX];
    private final java.util.BitSet deferred = new java.util.BitSet();
    private Video.Clock clock;
    private long received, serverPosition;
    private long nextMiss = Long.MIN_VALUE;
    private boolean lateClock;
    private int displayed = -1;
    private int presentedSlot = -1;
    private Cached rendered;

    private final java.util.concurrent.Executor executor;

    PlaybackBuffer(UUID wall) { this(wall, java.util.concurrent.ForkJoinPool.commonPool()); }

    PlaybackBuffer(UUID wall, java.util.concurrent.Executor executor) {
        this.wall = wall;
        this.executor = executor;
    }

    /** 返回 true 时请求服务器补帧。先按墙贴过滤，再处理分片和同帧引用。 */
    boolean receive(Video packet, long now) {
        if (!wall.equals(packet.id())) return false;
        switch (packet.kind()) {
            case Video.CLOCK -> {
                Video.Clock update;
                try { update = Video.Clock.decode(packet); }
                catch (IllegalArgumentException invalid) { return false; }
                boolean missing = missingPausedFrame(update);
                sync(update, now);
                return missing && requestFrames(now);
            }
            case Video.HD_FIRST, Video.HD_LAST, Video.HD_FRAME -> hd(packet);
            case Video.WIDE_FRAME, Video.BUFFER -> offer(packet.value(), packet.image(), packet.kind() == Video.WIDE_FRAME);
            case Video.CACHED, Video.COPY -> {
                return !reuse(packet.value(), packet.kind() == Video.COPY ? packet.source() : packet.value())
                        && requestFrames(now);
            }
        }
        return false;
    }

    // 补帧响应的 CLOCK 早于实际画面抵达。与引用失效、资源重载共用一次请求额度。
    boolean requestFrames(long now) {
        if (now < nextMiss) return false;
        nextMiss = now + 500_000_000L;
        return true;
    }

    void sync(Video.Clock update, long now) {
        if (clock != null && (clock.fps() != update.fps() || clock.count() != update.count())) clear();
        // 旧插件在循环中重复执行 resume 时也会把绝对进度折回片内时间。
        boolean reset = clock != null && update.loop() && update.position() < serverPosition;
        serverPosition = update.position();
        if (clock != null && (reset || clock.paused() != update.paused() || clock.loop() != update.loop()
                || update.paused() && clock.position() != update.position())) presentedSlot = -1;
        if (clock != null && clock.paused() && update.paused()) {
            int target = update.frame(0);
            // 预取可能挤出已完成的暂停帧。保留 JPEG 时只需本地重解，不重复请求网络数据。
            if (target >= 0 && target == clock.frame(0) && target != displayed
                    && cache[target] != null && !images.containsKey(target)) deferred.set(target);
        }
        if (!reset && clock != null && !clock.paused() && !update.paused() && clock.loop() == update.loop()) {
            // 小幅网络抖动不应让画面跳回上一帧。大幅偏差、中途加入和控制操作直接校时。
            long predicted = clock.position() + now - received;
            long error = update.position() - predicted;
            if (Math.abs(error) < 100_000_000L) {
                update = new Video.Clock(update.fps(), update.count(),
                        Math.clamp(predicted + error / 8, -1_000_000_000L, 601_000_000_000L), false, update.loop());
                lateClock = false;
            } else if (!lateClock && error <= -100_000_000L && error >= -250_000_000L
                    && predicted >= 0 && predicted < 600_000_000_000L && !expired(now)) {
                // 仅一次校时包排队时沿用本地进度，避免停住后又跳帧。连续迟到则重新锚定。
                update = new Video.Clock(update.fps(), update.count(), predicted, false, update.loop());
                lateClock = true;
            } else lateClock = false;
        } else lateClock = false;
        clock = update;
        received = now;
    }

    boolean expired(long now) { return clock == null || now - received >= 2_500_000_000L; }

    void offer(int index, byte[] jpeg) { offer(index, jpeg, false); }

    int ceiling() { return budget.ceiling(); }

    // 暂停时预取窗口不再移动。连续两次校时仍无目标帧，需要向服务器重新索取。
    boolean missingPausedFrame(Video.Clock update) {
        if (clock == null || !clock.paused() || !update.paused()) return false;
        int index = update.frame(0);
        return index >= 0 && index == clock.frame(0) && cache[index] == null;
    }

    boolean replay(int index) { return reuse(index, index); }

    boolean reuse(int index, int source) {
        if (clock == null || index >= clock.count() || source < 0 || source > index || cache[source] == null) return false;
        var frame = cache[source];
        var decoded = images.get(source);
        if (decoded == null) {
            // 循环播放时源帧可能已淘汰，同一静帧的其他编号仍有可复用的解码结果。
            for (var entry : images.entrySet()) {
                if (cache[entry.getKey()] == frame) {
                    decoded = entry.getValue();
                    break;
                }
            }
        }
        install(index, frame, decoded);
        return true;
    }

    void offer(int index, byte[] jpeg, boolean wide) {
        offer(index, jpeg, wide ? WideFrame.WIDE : null);
    }

    void hd(Video packet) {
        if (clock == null || !wall.equals(packet.id()) || packet.value() >= clock.count()) return;
        if (packet.kind() == Video.HD_FIRST) {
            prefix = packet;
            return;
        }
        try { offer(packet.value(), packet.finishHd(prefix), WideFrame.HD); }
        catch (IllegalArgumentException invalid) { /* 缺失或乱序的分片不能替换已有画面。 */ }
        finally { prefix = null; }
    }

    private void offer(int index, byte[] jpeg, WideFrame format) {
        if (clock == null || index < 0 || index >= clock.count()) return;
        install(index, new Cached(jpeg, format), null);
    }

    private void install(int index, Cached frame, CompletableFuture<int[]> decoded) {
        if (cache[index] != null && cache[index] != frame) {
            var old = images.remove(index);
            if (old != null && !images.containsValue(old)) old.cancel(false);
            if (displayed == index) displayed = -1;
        }
        cache[index] = frame;
        if (images.containsKey(index)) return;
        // 高清预取最多 13 帧，另留 3 帧给显示时钟，避免持有 40 张高清位图。
        int capacity = frame.format == WideFrame.HD ? 16 : CAPACITY;
        while (images.size() >= capacity) {
            var iterator = images.values().iterator();
            int before = images.size();
            while (iterator.hasNext()) {
                if (iterator.next().isDone()) {
                    iterator.remove();
                    break;
                }
            }
            if (images.size() == before) {
                deferred.set(index);
                return;
            }
        }
        deferred.clear(index);
        if (decoded != null && !decoded.isCompletedExceptionally()) {
            // 同一组像素只读。切档淘汰某个编号时不能取消仍被其他帧引用的任务。
            images.put(index, decoded);
            return;
        }
        var measurements = budget;
        int rate = clock.fps();
        images.put(index, CompletableFuture.supplyAsync(() -> {
            long start = System.nanoTime();
            try {
                int[] pixels;
                if (frame.format != null) pixels = frame.format.pixels(frame.jpeg);
                else {
                    var image = Video.read(frame.jpeg);
                    pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
                }
                measurements.sample(frame.format != null ? frame.format.height : Video.HEIGHT, rate, System.nanoTime() - start);
                return pixels;
            } catch (IOException | RuntimeException invalid) { return null; }
        }, executor));
    }

    int[] poll(long now) {
        if (expired(now)) return null;
        long position = clock.position() + (clock.paused() ? 0 : now - received);
        if (position < 0) return null;
        int slot = Video.slot(position, clock.fps());
        if (!clock.loop() && slot >= clock.count() || slot < presentedSlot) return null;
        int target = slot % clock.count();
        if (deferred.get(target)) replay(target);
        // 低帧率显示器可以直接跳过已过期的帧，但绝不提前显示下一帧。
        int window = clock.paused() ? 1 : Math.min(clock.count(), 8);
        for (int lag = 0; lag < window; lag++) {
            // 只回看已经到过的时间槽。首次循环不能取片尾，迟到的校时也不能倒播。
            if (slot - lag < 0 || slot - lag < presentedSlot) break;
            int index = (slot - lag) % clock.count();
            if (index == displayed) {
                presentedSlot = slot - lag;
                break;
            }
            var job = images.get(index);
            if (job == null || !job.isDone() || job.isCompletedExceptionally()) continue;
            var pixels = job.getNow(null);
            if (pixels == null) continue;
            displayed = index;
            presentedSlot = slot - lag;
            // 仍推进时钟，但不把同一静帧重复复制到原生内存和 GPU。
            if (rendered == cache[index]) return null;
            rendered = cache[index];
            return pixels;
        }
        return null;
    }

    void clear() {
        for (var task : images.values()) task.cancel(false);
        images.clear();
        nextMiss = Long.MIN_VALUE;
        deferred.clear();
        java.util.Arrays.fill(cache, null);
        prefix = null;
        budget = new DecodeBudget();
        clock = null;
        rendered = null;
        presentedSlot = displayed = -1;
    }
}
