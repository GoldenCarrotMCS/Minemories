package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.client.PlaybackProbe;
import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.common.WideFrame;
import dev.becerritoo.minemories.paper.ProjectionService.Broadcast;
import dev.becerritoo.minemories.paper.ProjectionService.Stream;
import dev.becerritoo.minemories.paper.ProjectionService.Target;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 服务端调度 → 有序延迟队列 → 协议解包、JPEG 解码和模组取帧。无 Minecraft 或 GPU 依赖。 */
class PlaybackLinkTest {
    private static final UUID WALL = new UUID(1, 2);
    private static final int COUNT = 80;

    private static long time(int sample) { return Math.ceilDiv(sample * 1_000_000_000L, 60); }

    private static byte[][] track(int height, int count) throws IOException {
        var image = new BufferedImage(height * 16 / 9, height, BufferedImage.TYPE_INT_RGB);
        var frames = new byte[count][];
        var g = image.createGraphics();
        try {
            for (int i = 0; i < count; i++) {
                int shade = 3 * i + 6;
                g.setColor(new Color(shade, shade, shade));
                g.fillRect(0, 0, image.getWidth(), height);
                frames[i] = switch (height) {
                    case 720 -> WideFrame.HD.jpeg(image);
                    case 360 -> WideFrame.WIDE.jpeg(image);
                    default -> Video.jpeg(image);
                };
            }
        } finally { g.dispose(); }
        return frames;
    }

    private record Packet(int due, byte[] bytes) {}

    private static final class Viewer {
        final PlaybackProbe client = new PlaybackProbe(WALL);
        final Stream stream = new Stream();
        final ArrayDeque<Packet> queue = new ArrayDeque<>();
        final int height, join;
        int bytes, frames, last = -1, previous = -1, longestHold, first = -1;

        Viewer(int height, int join) {
            this.height = height;
            this.join = join;
            stream.modern = true;
            stream.adapt(height, true);
        }

        Target target(int arrival) {
            int due = queue.isEmpty() ? arrival : Math.max(arrival, queue.getLast().due);
            return new Target(stream, true, data -> {
                queue.addLast(new Packet(due, data));
                bytes += data.length;
            });
        }

        void render(int sample) {
            long now = time(sample);
            while (!queue.isEmpty() && queue.getFirst().due <= sample)
                assertFalse(client.receive(queue.removeFirst().bytes, now), "完整有序消息不应请求补帧");
            // 在刷新周期内留 1 ms 给取帧，避免纳秒取整恰好落在帧边界之前。
            var pixels = client.poll(now + 1_000_000L);
            if (pixels == null) return;
            assertEquals(height * 16 / 9 * height, pixels.length);
            int frame = Math.round(((pixels[0] & 255) - 6) / 3f);
            assertTrue(frame >= Math.max(0, join) && frame < COUNT);
            assertTrue(frame > last, "校时导致倒播或重复显示 " + last + " -> " + frame);
            if (first < 0) first = sample;
            else longestHold = Math.max(longestHold, sample - previous - 1);
            last = frame;
            previous = sample;
            frames++;
        }
    }

    @Test void measuredPlaybackUnderOrderedJitter() throws Exception {
        var report = new StringBuilder("tps\theight\tjoin_slot\tbytes\tshown\tskipped\tfirst_delay_ms\tmax_hold_ms\n");
        var low = track(180, COUNT);
        var wide = track(360, COUNT);
        var hd = track(720, COUNT);
        for (int tps : new int[]{20, 12}) {
            var broadcast = new Broadcast();
            var viewers = List.of(new Viewer(720, -60), new Viewer(360, -60), new Viewer(180, 15));
            int total = 0;
            for (int sample = -60; sample < COUNT + 16; sample++) {
                if (sample < COUNT && sample % (60 / tps) == 0) {
                    // 单程基线 2 个刷新周期。在第 0.5 秒校时处引入 8 个周期的排队延迟。
                    int arrival = sample + 2 + (tps == 12 && sample == 30 ? 8 : 0);
                    var targets = new ArrayList<Target>();
                    for (var viewer : viewers) if (sample >= viewer.join) targets.add(viewer.target(arrival));
                    var clock = new Video.Clock(60, COUNT, time(sample), false, false);
                    broadcast.tick(WALL, low, wide, hd, clock, time(sample + 60), targets);
                    assertTrue(broadcast.bytes <= Broadcast.BUDGET);
                    total += broadcast.bytes;
                }
                for (var viewer : viewers) viewer.render(sample);
            }
            assertEquals(total, viewers.stream().mapToInt(v -> v.bytes).sum());
            for (var viewer : viewers) {
                int start = Math.max(0, viewer.join);
                int skipped = COUNT - start - viewer.frames;
                assertTrue(viewer.queue.isEmpty());
                assertEquals(start + 2, viewer.first);
                assertEquals(COUNT - 1, viewer.last);
                assertTrue(skipped >= 0 && skipped <= (tps == 20 ? 0 : 9), "跳帧 " + skipped);
                assertTrue(viewer.longestHold <= (tps == 20 ? 0 : 9), "停顿 " + viewer.longestHold);
                report.append("%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d%n".formatted(tps, viewer.height, viewer.join,
                        viewer.bytes, viewer.frames, skipped, time(viewer.first - start) / 1_000_000,
                        time(viewer.longestHold) / 1_000_000));
            }
        }
        var dir = Files.createDirectories(Path.of("build", "verification"));
        Files.writeString(dir.resolve("playback.tsv"), report);
    }

    @Test void pausedCacheResetRecoversOneExactFrameThenResumes() throws Exception {
        var client = new PlaybackProbe(WALL);
        var broadcast = new Broadcast();
        var frames = track(180, 12);
        var stream = new Stream();
        stream.modern = true;
        var packets = new ArrayList<byte[]>();
        int misses = 0;
        for (int sample : new int[]{0, 30, 60, 63, 66}) {
            if (sample == 30) client.clear();
            if (sample == 66) stream = new Stream(); // 恢复时服务端重建游标
            var clock = new Video.Clock(60, frames.length, time(5), sample < 66, false);
            var targets = List.of(new Target(stream, true, packets::add));
            broadcast.tick(WALL, frames, clock, time(sample), targets);
            for (byte[] data : packets) if (client.receive(data, time(sample))) {
                misses++;
                stream.miss();
            }
            packets.clear();
            var pixels = client.poll(time(sample));
            if (sample == 0 || sample == 63 || sample == 66) assertEquals(21, pixels[0] & 255, 1);
            else assertNull(pixels);
        }
        assertEquals(1, misses);
        assertEquals(24, client.poll(time(67))[0] & 255, 1);
    }
}
