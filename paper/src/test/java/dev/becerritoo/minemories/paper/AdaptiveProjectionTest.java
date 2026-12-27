package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.paper.ProjectionService.Broadcast;
import dev.becerritoo.minemories.paper.ProjectionService.Stream;
import dev.becerritoo.minemories.paper.ProjectionService.Target;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdaptiveProjectionTest {
    @Test void referencesAreBoundedAndNegotiated() {
        assertEquals(5, Video.decode(Video.copy(Video.NONE, 10, 5)).source());
        assertThrows(IllegalArgumentException.class, () -> Video.copy(Video.NONE, 2, 2));
        assertThrows(IllegalArgumentException.class, () -> Video.signal(Video.ADAPT, Video.NONE, 480));
        var stream = new Stream();
        stream.modern = true;
        stream.adapt(720, false);
        assertFalse(stream.hd);
        byte[] frame = new byte[500];
        byte[][] track = {frame, frame, frame};
        assertEquals(-1, stream.reference(track, 1, 360));
        stream.cached.set(0);
        stream.high.set(0);
        assertEquals(0, stream.reference(track, 2, 360));
        assertEquals(-1, stream.reference(track, 1, 180));
        assertEquals(-1, stream.reference(track, 1, 720));
        stream.adapt(null, true);
        assertEquals(-1, stream.reference(track, 1, 360));
    }

    @Test void twoPartReferenceRequiresAnAlreadyDeliveredSourceAfterLateJoin() {
        var stream = new Stream();
        stream.modern = true;
        stream.adapt(720, true);
        var track = new byte[60][];
        Arrays.fill(track, new byte[2 * Video.BYTES]);
        var packets = new ArrayList<Video>();
        var viewer = new Target(stream, true, data -> packets.add(Video.decode(data)));
        new Broadcast().tick(Video.NONE, track, track, track,
                new Video.Clock(60, 60, 500_000_000L, false, false), 0, List.of(viewer));
        assertEquals(Video.CLOCK, packets.getFirst().kind());
        assertEquals(30, packets.get(1).value());
        assertArrayEquals(track[30], packets.get(2).finishHd(packets.get(1)));
        assertEquals(30, packets.get(3).source());
        assertEquals(31, packets.get(3).value());
    }

    @Test void mixedDevicesRespectIndependentLimits() {
        var targets = new ArrayList<Target>();
        for (int limit : new int[]{720, 360, 180}) {
            var stream = new Stream();
            stream.modern = true;
            stream.adapt(limit, true);
            targets.add(new Target(stream, true, data -> {}));
        }
        var track = new byte[][]{new byte[10]};
        new Broadcast().tick(Video.NONE, track, track, track, new Video.Clock(60, 1, 0, false, false), 0, targets);
        assertEquals(List.of(720, 360, 180), targets.stream().map(t -> t.stream().height).toList());
    }

    private int simulate(byte[][] track, boolean enabled) {
        var stream = new Stream();
        stream.modern = true;
        stream.adapt(enabled ? 720 : null, true);
        var broadcast = new Broadcast();
        var decoded = new byte[track.length][];
        var target = new Target(stream, true, data -> {
            var part = Video.decode(data);
            if (part.kind() == Video.COPY) {
                assertTrue(enabled);
                decoded[part.value()] = decoded[part.source()];
            } else if (part.kind() == Video.HD_FRAME) decoded[part.value()] = part.image();
            else assertEquals(Video.CLOCK, part.kind());
        });
        int total = 0;
        for (int tick = -20; tick < 20; tick++) {
            long time = tick * 50_000_000L;
            broadcast.tick(Video.NONE, track, track, track, new Video.Clock(60, track.length, time, false, false),
                    time + 1_000_000_000L, List.of(target));
            total += broadcast.bytes;
            assertTrue(broadcast.bytes <= Broadcast.BUDGET);
        }
        for (int i = 0; i < decoded.length; i++) assertArrayEquals(track[i], decoded[i]);
        return total;
    }

    @Test void optionalPrefetchRotatesWithoutDemotingWideOrHd() {
        for (boolean hd : new boolean[]{false, true}) {
            var broadcast = new Broadcast();
            var streams = new ArrayList<Stream>();
            var targets = new ArrayList<Target>();
            int viewers = hd ? 2 : 3;
            byte[][] frames = new byte[120][];
            Arrays.fill(frames, new byte[hd ? 32 * 1024 : Video.BYTES]);
            for (int i = 0; i < viewers; i++) {
                var stream = new Stream();
                stream.modern = true;
                stream.hd = hd;
                streams.add(stream);
                targets.add(new Target(stream, true, data -> {}));
            }
            for (int tick = 0; tick < viewers; tick++) {
                long time = tick * 50_000_000L;
                broadcast.tick(Video.NONE, frames, frames, hd ? frames : null,
                        new Video.Clock(60, 120, time, false, false), time, targets);
                assertTrue(broadcast.bytes <= Broadcast.BUDGET);
                assertEquals(0, broadcast.limited);
                for (var stream : streams) assertEquals(hd ? 720 : 360, stream.height);
            }
            assertEquals(1, streams.stream().map(s -> s.next).distinct().count());
        }
    }

    @Test void shortLoopReplacesEveryCachedTierBeforeSkippingAlternateFrames() {
        for (int initial : new int[]{360, 720}) {
            var broadcast = new Broadcast();
            var stream = new Stream();
            stream.modern = true;
            stream.adapt(initial, true);
            var packets = new ArrayList<Video>();
            var targets = new ArrayList<Target>();
            targets.add(new Target(stream, true, bytes -> packets.add(Video.decode(bytes))));
            byte[][] low = new byte[6][256], wide = new byte[6][512], hd = new byte[6][1024];
            broadcast.tick(Video.NONE, low, wide, hd, new Video.Clock(60, 6, 0, false, true), 0, targets);
            assertEquals(6, packets.stream().filter(packet ->
                    packet.kind() == (initial == 720 ? Video.HD_FRAME : Video.WIDE_FRAME)).count());

            for (int i = 1; i < 9; i++) {
                var viewer = new Stream();
                viewer.modern = true;
                targets.add(new Target(viewer, true, ignored -> {}));
            }
            // 第九位观众入场。给原观众一轮时间替换所有旧档位，再核对下一轮节流。
            for (int tick = 1; tick <= 4; tick++) {
                if (tick % 2 == 1) packets.clear();
                long now = tick * 50_000_000L;
                broadcast.tick(Video.NONE, low, wide, hd, new Video.Clock(60, 6, now, false, true), now, targets);
                assertTrue(broadcast.bytes <= Broadcast.BUDGET);
                if (tick == 2) {
                    assertEquals(List.of(0, 1, 2, 3, 4, 5), packets.stream()
                            .filter(packet -> packet.kind() == Video.BUFFER).map(Video::value).toList());
                    assertTrue(stream.high.isEmpty() && stream.full.isEmpty());
                }
            }
            assertEquals(3, packets.size());
            for (int i = 0; i < packets.size(); i++) {
                assertEquals(Video.CACHED, packets.get(i).kind());
                assertEquals((packets.getFirst().value() + i * 2) % 6, packets.get(i).value());
            }
        }
    }

    @Test void hdCanCatchUpAtTwelveTicksPerSecondWithinBudget() {
        var stream = new Stream();
        stream.modern = true;
        stream.hd = true;
        var broadcast = new Broadcast();
        byte[][] frames = new byte[120][];
        Arrays.fill(frames, new byte[2 * Video.BYTES]);
        var targets = List.of(new Target(stream, true, ignored -> {}));
        int sent = 0;
        for (int tick = 0; tick < 24; tick++) {
            long time = Math.ceilDiv(tick * 1_000_000_000L, 12);
            broadcast.tick(Video.NONE, frames, frames, frames, new Video.Clock(60, 120, time, false, false),
                    time, targets);
            assertTrue(broadcast.bytes <= Broadcast.BUDGET);
            sent += broadcast.sent;
        }
        assertEquals(120, sent);
    }

    @Test void sustainedSlowTicksWithMultipleViewersReduceWhenBufferRunsOut() {
        var targets = new ArrayList<Target>();
        for (int i = 0; i < 3; i++) {
            var viewer = new Stream();
            viewer.modern = true;
            targets.add(new Target(viewer, true, ignored -> {}));
        }
        var broadcast = new Broadcast();
        byte[][] low = new byte[120][1000], wide = new byte[120][Video.BYTES];
        for (int tick = 0; tick < 3; tick++) {
            long now = Math.ceilDiv(tick * 1_000_000_000L, 12);
            broadcast.tick(Video.NONE, low, wide, new Video.Clock(60, 120, now, false, false), now, targets);
            assertTrue(broadcast.bytes <= Broadcast.BUDGET);
        }
        assertEquals(1, broadcast.limited);
        for (var viewer : targets) assertEquals(180, viewer.stream().height);
    }

    @Test void pausedCacheLossResendsClockAndActualFrameImmediately() {
        var stream = new Stream();
        stream.modern = true;
        var frames = new byte[24][200];
        var broadcast = new Broadcast();
        var packets = new ArrayList<Video>();
        var viewers = List.of(new Target(stream, true, b -> packets.add(Video.decode(b))));
        var clock = new Video.Clock(24, 24, 500_000_000L, true, false);
        broadcast.tick(Video.NONE, frames, frames, clock, 0, viewers);
        stream.miss();
        packets.clear();
        broadcast.tick(Video.NONE, frames, frames, clock, 1, viewers);
        assertEquals(Video.CLOCK, packets.getFirst().kind());
        assertEquals(Video.WIDE_FRAME, packets.get(1).kind());
        assertEquals(12, packets.get(1).value());
    }

    @Test void firstPassTrafficAndExactReconstruction() throws Exception {
        var report = new StringBuilder("frames_per_change\tdev63_bytes\tdev64_bytes\n");
        for (int period : new int[]{60, 3, 1}) {
            byte[][] track = new byte[60][];
            for (int i = 0; i < track.length; i++) {
                if (i % period != 0) track[i] = track[i - 1];
                else {
                    track[i] = new byte[Video.BYTES];
                    new Random(i).nextBytes(track[i]);
                }
            }
            int before = simulate(track, false), after = simulate(track, true);
            if (period == 1) assertEquals(before, after);
            else assertTrue(after < before / 2);
            report.append(period + "\t" + before + "\t" + after + "\n");
        }
        var dir = Files.createDirectories(Path.of("build", "verification"));
        Files.writeString(dir.resolve("adaptive.tsv"), report);
    }
}
