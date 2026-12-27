package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.common.WideFrame;
import dev.becerritoo.minemories.paper.ProjectionService.Broadcast;
import dev.becerritoo.minemories.paper.ProjectionService.Stream;
import dev.becerritoo.minemories.paper.ProjectionService.Target;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class WideProjectionTest {
    private final UUID id = UUID.randomUUID();
    private static BufferedImage scene() {
        var image = new BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 360; y++) for (int x = 0; x < 640; x++)
            image.setRGB(x, y, (x / 16 % 2) * 0x222222 + (y / 8 % 2) * 0x333333);
        return image;
    }

    @Test void boundedChangesReconstructBothTiersAndLoopWithReferences(@TempDir Path dir) throws Exception {
        var before = scene();
        var after = scene();
        assertNull(WideFrame.WIDE.encode(before, after));
        for (int y = 340; y < 360; y++) for (int x = 620; x < 640; x++) after.setRGB(x, y, 0xffffff);
        byte[] key = WideFrame.WIDE.encode(null, before), patch = WideFrame.WIDE.encode(before, after);
        assertEquals(0, patch[0]);
        assertTrue(patch.length < key.length);
        var clip = new VideoLibrary.Clip(UUID.randomUUID(), id);
        var library = new VideoLibrary(dir);
        var upload = new VideoLibrary.Upload(id, 3, 60, true);
        assertTrue(upload.matches(Video.decode(Video.signal(Video.WIDE_60, id, 3))));
        assertFalse(upload.matches(Video.decode(Video.signal(Video.BEGIN_60, id, 3))));
        var movie = new Video.Movie(60, new byte[][]{key, patch, patch});
        for (int i = 0; i < 3; i++) assertTrue(upload.add(Video.decode(movie.upload(id, i, true).encode())));
        library.save(clip, upload);
        var loaded = library.copies(clip);
        byte[][] low = loaded.standard().frames(), high = loaded.wide();
        assertEquals(320, Video.read(low[1]).getWidth());
        assertEquals(640, WideFrame.WIDE.read(high[1]).getWidth());
        assertTrue((WideFrame.WIDE.read(high[1]).getRGB(635, 355) & 255) > 230);
        assertTrue((WideFrame.WIDE.read(high[0]).getRGB(635, 355) & 255) < 120);
        assertArrayEquals(high[1], high[2]);
        var stream = new Stream();
        stream.modern = true;
        var sent = new ArrayList<Video>();
        var old = new ArrayList<Video>();
        var targets = List.of(new Target(stream, true, data -> sent.add(Video.decode(data))),
                new Target(new Stream(), true, data -> old.add(Video.decode(data))));
        var broadcast = new Broadcast();
        broadcast.tick(id, low, high, new Video.Clock(60, 3, 0, false, true), 0, targets);
        assertEquals(Video.CLOCK, sent.getFirst().kind());
        assertEquals(3, sent.stream().filter(v -> v.kind() == Video.WIDE_FRAME).count());
        assertEquals(3, old.stream().filter(v -> v.kind() == Video.BUFFER).count());
        int initial = sent.stream().skip(1).mapToInt(v -> v.encode().length).sum();
        sent.clear();
        broadcast.tick(id, low, high, new Video.Clock(60, 3, 50_000_000L, false, true), 50_000_000L, targets);
        assertEquals(3, sent.size());
        assertTrue(sent.stream().allMatch(v -> v.kind() == Video.CACHED));
        int repeat = sent.stream().mapToInt(v -> v.encode().length).sum();
        assertTrue(repeat < initial);
        var output = Files.createDirectories(Path.of("build", "verification"));
        Files.writeString(output.resolve("wide.tsv"),
                "key_bytes\tpatch_bytes\tfirst_play_bytes\tloop_bytes\n"
                + key.length + "\t" + patch.length + "\t" + initial + "\t" + repeat + "\n");
        Files.write(dir.resolve(clip.name() + ".360"), new byte[]{1});
        assertNull(library.copies(clip).wide());
        library.delete(clip);
        try (var files = Files.list(dir)) { assertEquals(0, files.count()); }
    }

    @Test void neverPublishesBrokenDeltas(@TempDir Path dir) throws Exception {
        var image = scene();
        var changed = scene();
        changed.setRGB(0, 0, 0xffffff);
        var patch = WideFrame.WIDE.encode(image, changed);
        var upload = new VideoLibrary.Upload(id, 1, 24, true);
        assertTrue(upload.add(new Video(Video.UPLOAD, id, 0, patch)));
        var library = new VideoLibrary(dir);
        assertThrows(IOException.class, () -> library.save(new VideoLibrary.Clip(id, id), upload));
        try (var files = Files.list(dir)) { assertEquals(0, files.count()); }
        patch[1] = 127;
        assertThrows(IOException.class, () -> WideFrame.WIDE.apply(image, patch));
        patch[1] = 0;
        patch[6] = 17;
        assertThrows(IOException.class, () -> WideFrame.WIDE.apply(image, patch));
        assertThrows(IOException.class, () -> WideFrame.WIDE.apply(image, new byte[]{0}));
    }

    @Test void crowdedShowKeepsClockAndFallsBackToHalfRate() {
        var low = new byte[60][];
        Arrays.fill(low, new byte[1024]);
        var targets = new ArrayList<Target>();
        var received = new ArrayList<Video>();
        for (int i = 0; i < 9; i++) {
            var stream = new Stream();
            stream.modern = true;
            targets.add(new Target(stream, true, data -> received.add(Video.decode(data))));
        }
        var broadcast = new Broadcast();
        broadcast.tick(id, low, low, new Video.Clock(60, 60, 0, false, false), 0, targets);
        assertTrue(broadcast.bytes <= Broadcast.BUDGET);
        assertEquals(9, received.stream().filter(v -> v.kind() == Video.CLOCK).count());
        assertEquals(54, received.stream().filter(v -> v.kind() == Video.BUFFER && v.value() % 2 == 0).count());
        assertEquals(0, received.stream().filter(v -> v.kind() == Video.WIDE_FRAME).count());
    }
}
