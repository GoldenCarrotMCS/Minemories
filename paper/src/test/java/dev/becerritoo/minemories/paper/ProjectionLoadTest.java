package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.paper.ProjectionService.Broadcast;
import dev.becerritoo.minemories.paper.ProjectionService.Stream;
import dev.becerritoo.minemories.paper.ProjectionService.Target;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 运行真实调度和协议编码，合成等长载荷，不模拟网络栈、JPEG 解码或客户端绘制。 */
class ProjectionLoadTest {
    private final UUID wall = UUID.randomUUID();

    private static byte[][] frames(int count, int size) {
        byte[][] frames = new byte[count][];
        Arrays.fill(frames, new byte[size]);
        return frames;
    }

    @Test void tenSecondsOfDeliveryUnderDifferentBudgets() throws Exception {
        var report = new StringBuilder("viewers\ttps\tframe_bytes\tmin_frames\tmax_frames\tpeak_bytes_per_tick"
                + "\tlimited_ticks\tmax_clock_gap_ms\n");
        for (int viewers : new int[]{1, 4, 10, 17}) {
            for (int tps : new int[]{20, 12}) {
                for (int size : new int[]{8192, Video.BYTES}) {
                    simulate(report, viewers, tps, size);
                }
            }
        }
        var folder = Files.createDirectories(Path.of("build", "verification"));
        Files.writeString(folder.resolve("projection.tsv"), report);
    }

    private void simulate(StringBuilder report, int viewers, int tps, int size) {
        var broadcast = new Broadcast();
        var frames = frames(600, size);
        var targets = new ArrayList<Target>();
        var stats = new ArrayList<Receiver>();
        for (int i = 0; i < viewers; i++) {
            var receiver = new Receiver();
            stats.add(receiver);
            targets.add(new Target(new Stream(), true, receiver::accept));
        }
        int peak = 0;
        for (int tick = 0; tick < tps * 11; tick++) {
            // 一秒预缓冲，间隔按确定性抖动变化。
            long now = tick * 1_000_000_000L / tps + (tick % 3) * 5_000_000L;
            var clock = new Video.Clock(60, frames.length, now - 1_000_000_000L, false, false);
            for (var r : stats) {
                r.expected = clock;
                r.bytes = 0;
                r.thisTick = 0;
            }
            broadcast.tick(wall, frames, clock, now, targets);
            assertEquals(stats.stream().mapToInt(r -> r.bytes).sum(), broadcast.bytes);
            assertEquals(stats.stream().mapToInt(r -> r.thisTick).sum(), broadcast.sent);
            assertTrue(broadcast.bytes <= 256 * 1024);
            peak = Math.max(peak, broadcast.bytes);
        }
        var distribution = stats.stream().mapToInt(r -> r.frames).summaryStatistics();
        int min = distribution.getMin(), max = distribution.getMax();
        long gap = stats.stream().mapToLong(r -> r.maxGap).max().orElseThrow();
        assertTrue(min > 0 && max <= 600);
        assertTrue(max - min <= 1, distribution::toString);
        assertTrue(gap >= 500_000_000L && gap < 610_000_000L);
        for (var receiver : stats) assertTrue(receiver.lastSync >= 9_390_000_000L);
        if (viewers == 1 || size == 8192 && (viewers <= 4 || viewers == 10 && tps == 20))
            assertEquals(600, min);
        if (viewers >= 10 && size == Video.BYTES) assertTrue(broadcast.limited > 0 && max < 600);
        report.append("%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d%n".formatted(
                viewers, tps, size, min, max, peak, broadcast.limited, gap / 1_000_000L));
    }

    private static final class Receiver {
        Video.Clock expected;
        int bytes, frames, thisTick, previous = -1;
        long lastSync = Long.MIN_VALUE, maxGap;

        void accept(byte[] data) {
            bytes += data.length;
            if (data[1] == Video.CLOCK) {
                var clock = Video.Clock.decode(Video.decode(data));
                assertEquals(expected, clock);
                if (lastSync != Long.MIN_VALUE) maxGap = Math.max(maxGap, clock.position() - lastSync);
                lastSync = clock.position();
                return;
            }
            assertEquals(Video.BUFFER, data[1]);
            assertNotEquals(Long.MIN_VALUE, lastSync);
            int index = Short.toUnsignedInt(ByteBuffer.wrap(data).getShort(18));
            int slot = Video.slot(expected.position(), expected.fps());
            assertTrue(index > previous && index >= slot && index <= slot + 30);
            assertTrue(++thisTick <= 6);
            previous = index;
            frames++;
        }
    }

    @Test void clockPrecedesFramesEvenWhenNotEveryoneFitsAndLateJoinSkipsOldFrames() {
        var broadcast = new Broadcast();
        var frames = frames(600, Video.BYTES);
        var targets = new ArrayList<Target>();
        var order = new ArrayList<Integer>();
        for (int i = 0; i < 17; i++) targets.add(new Target(new Stream(), true, data -> order.add((int) data[1])));
        var clock = new Video.Clock(60, 600, 0, false, false);
        broadcast.tick(wall, frames, clock, 0, targets);
        assertEquals(17, order.indexOf(Video.BUFFER));
        assertEquals(10, broadcast.sent);
        targets.removeFirst();
        var late = new ArrayList<Video>();
        targets.add(new Target(new Stream(), true, data -> late.add(Video.decode(data))));
        clock = new Video.Clock(60, 600, 5_000_000_000L, false, false);
        broadcast.tick(wall, frames, clock, clock.position(), targets);
        assertEquals(clock, Video.Clock.decode(late.getFirst()));
        assertEquals(300, late.get(1).value());
        assertTrue(broadcast.bytes <= Broadcast.BUDGET);
    }

    @Test void pausedShortLoopStopsSendingBufferedFramesAndLegacyClientsStayThrottled() {
        var broadcast = new Broadcast();
        var frames = frames(3, 1024);
        var modern = new ArrayList<Video>();
        var old = new ArrayList<Video>();
        var targets = List.of(new Target(new Stream(), true, data -> modern.add(Video.decode(data))),
                new Target(new Stream(), false, data -> old.add(Video.decode(data))));
        var paused = new Video.Clock(60, 3, 34_000_000L, true, true);
        for (int i = 0; i < 20; i++) broadcast.tick(wall, frames, paused, i * 50_000_000L, targets);
        assertEquals(List.of(2, 0, 1), modern.stream().filter(p -> p.kind() == Video.BUFFER).map(Video::value).toList());
        assertEquals(2, modern.stream().filter(p -> p.kind() == Video.CLOCK).count());
        assertEquals(1, old.size());
        assertEquals(Video.FRAME, old.getFirst().kind());
        assertEquals(2, old.getFirst().value());
        // Show.seek 在控制操作时重建发送进度。实际显示由时钟决定，最后发送的是预取帧。
        targets = targets.stream().map(t -> new Target(new Stream(), t.buffered(), t.send())).toList();
        modern.clear();
        old.clear();
        var resumed = new Video.Clock(60, 3, 51_000_000L, false, true);
        broadcast.tick(wall, frames, resumed, 1_000_000_000L, targets);
        assertEquals(resumed, Video.Clock.decode(modern.getFirst()));
        assertEquals(0, resumed.frame(0));
        assertEquals(List.of(0, 1, 2), modern.stream().filter(p -> p.kind() == Video.BUFFER).map(Video::value).toList());
        assertEquals(1, old.size());
        assertEquals(0, old.getFirst().value());
        broadcast.tick(wall, frames, resumed, 1_050_000_000L, List.of());
        assertEquals(0, broadcast.bytes);
    }
}
