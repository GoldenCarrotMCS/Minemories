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
