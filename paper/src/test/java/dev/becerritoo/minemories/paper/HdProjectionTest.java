package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.Protocol;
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

class HdProjectionTest {
    private final UUID id = UUID.randomUUID();

    @Test void splitOnlyOnFrameBoundaryAndResumeFromFirstPart() {
        byte[] data = new byte[WideFrame.HD.limit];
        new Random(7).nextBytes(data);
        var packets = Video.hdPackets(id, 0, data);
        assertEquals(2, packets.length);
        for (var packet : packets) assertTrue(packet.length <= Protocol.MAX_PACKET_BYTES);
        var a = Video.decode(packets[0]);
        var b = Video.decode(packets[1]);
        var upload = new VideoLibrary.Upload(id, 2, 60, WideFrame.HD);
        assertTrue(upload.matches(Video.decode(Video.signal(Video.HD_60, id, 2))));
        assertFalse(upload.matches(Video.decode(Video.signal(Video.WIDE_60, id, 2))));
        assertFalse(upload.matches(Video.decode(Video.signal(Video.HD_24, id, 2))));
        assertFalse(new VideoLibrary.Upload(id, 2, 60, true).add(a));
        assertFalse(upload.add(b));
        assertTrue(upload.add(a));
        assertEquals(0, upload.position());
        assertFalse(upload.add(a));
        assertFalse(upload.add(new Video(Video.HD_LAST, id, 1, b.image())));
        assertFalse(upload.add(new Video(Video.HD_LAST, UUID.randomUUID(), 0, b.image())));
        upload.discardPartial();
        assertFalse(upload.add(b));
        assertTrue(upload.add(a));
        assertTrue(upload.add(b));
        assertTrue(upload.add(new Video(Video.REPEAT, id, 1, new byte[]{0, 1})));
        assertTrue(upload.complete());
        assertArrayEquals(data, upload.frames[0]);
        assertSame(upload.frames[0], upload.frames[1]);
        assertThrows(IllegalArgumentException.class, () -> Video.hdPackets(id, 0, new byte[data.length + 1]));
        assertThrows(IllegalArgumentException.class, () -> new Video(Video.HD_FIRST, id, 0, new byte[4]));
        assertThrows(IllegalArgumentException.class, () -> Video.signal(Video.HD_24, id, 721));
    }

    @Test void threeTracksAndDisabledOrBrokenHdKeepOldPlayersWorking(@TempDir Path dir) throws Exception {
        var format = WideFrame.HD;
        var before = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        var after = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        for (int y = 700; y < 720; y++) for (int x = 1250; x < 1280; x++) after.setRGB(x, y, 0xffffff);
        var key = format.encode(null, before);
        var patch = format.encode(before, after);
        assertEquals(0, patch[0]);
        var upload = new VideoLibrary.Upload(id, 2, 24, format);
        for (var part : Video.hdPackets(id, 0, key)) assertTrue(upload.add(Video.decode(part)));
        for (var part : Video.hdPackets(id, 1, patch)) assertTrue(upload.add(Video.decode(part)));
        var library = new VideoLibrary(dir);
        var clip = new VideoLibrary.Clip(UUID.randomUUID(), id);
        library.save(clip, upload);
        assertNull(library.copies(clip, false).hd());
        var copies = library.copies(clip, true);
        assertEquals(24, copies.standard().fps());
        assertEquals(320, Video.read(copies.standard().frames()[0]).getWidth());
        assertEquals(640, WideFrame.WIDE.read(copies.wide()[0]).getWidth());
        assertTrue((format.read(copies.hd()[1]).getRGB(1278, 718) & 255) > 220);
        assertEquals(1, library.scan().size());
        Files.write(dir.resolve(clip.name() + ".720"), new byte[]{0});
        assertNull(library.copies(clip, true).hd());
        assertNotNull(library.copies(clip, true).wide());
        library.delete(clip);
        var broken = new VideoLibrary.Upload(id, 1, 24, format);
        assertTrue(broken.add(new Video(Video.HD_FRAME, id, 0, patch)));
        assertThrows(IOException.class, () -> library.save(clip, broken));
        try (var files = Files.list(dir)) { assertEquals(0, files.count()); }
    }

    private static Target viewer(boolean modern, boolean hd, List<Video> packets) {
        var stream = new Stream();
        stream.modern = modern;
        stream.hd = hd;
        return new Target(stream, true, bytes -> packets.add(Video.decode(bytes)));
    }

    private static byte[][] frames(int count, int bytes) {
        var data = new byte[count][];
        Arrays.fill(data, new byte[bytes]);
        return data;
    }

    @Test void worstCaseSingleViewerReceivesSixtyWholeFramesWithinBudget() {
        var broadcast = new Broadcast();
        var received = new ArrayList<Video>();
        var targets = List.of(viewer(true, true, received));
        var low = frames(60, Video.BYTES);
        var hd = frames(60, WideFrame.HD.limit);
        int index = 0;
        for (int tick = -20; tick < 20; tick++) {
            long nanos = tick * 50_000_000L;
            var clock = new Video.Clock(60, 60, nanos, false, false);
            broadcast.tick(id, low, low, hd, clock, nanos + 1_000_000_000L, targets);
            assertTrue(broadcast.bytes <= Broadcast.BUDGET);
            assertEquals(broadcast.bytes, received.stream().mapToInt(v -> v.encode().length).sum());
            var parts = received.stream().filter(v -> v.kind() != Video.CLOCK).toList();
            for (int j = 0; j < parts.size(); j += 2) {
                assertEquals(index++, parts.get(j).value());
                assertEquals(WideFrame.HD.limit, parts.get(j + 1).finishHd(parts.get(j)).length);
            }
            if (tick >= 0) assertTrue(index >= (tick + 1) * 3);
            received.clear();
        }
        assertEquals(60, index);
        assertEquals(0, broadcast.limited);
    }

    @Test void mixedAudienceAndTierChangesNeverReplayWrongCache() {
        var broadcast = new Broadcast();
        var received = new ArrayList<Video>();
        var old = new ArrayList<Video>();
        var legacy = new ArrayList<Video>();
        var hdViewer = viewer(true, true, received);
        var wideViewer = viewer(true, false, old);
        var legacyViewer = viewer(false, false, legacy);
        var low = frames(1, 1000);
        var hd = frames(1, 30 * 1024);
        for (int i = 0; i < 5; i++) {
            long nanos = i * 16_666_667L;
            var clock = new Video.Clock(60, 1, nanos, false, true);
            var targets = i == 0 ? List.of(hdViewer, wideViewer, legacyViewer)
                    : i == 2 ? List.of(hdViewer, viewer(true, true, new ArrayList<>()), viewer(true, true, new ArrayList<>()))
                    : List.of(hdViewer);
            broadcast.tick(id, low, low, hd, clock, nanos, targets);
            assertEquals(i == 2 ? 360 : 720, hdViewer.stream().height);
            assertEquals(360, wideViewer.stream().height);
            assertEquals(180, legacyViewer.stream().height);
            assertEquals(new int[]{Video.HD_LAST, Video.CACHED, Video.WIDE_FRAME, Video.HD_LAST, Video.CACHED}[i],
                    received.getLast().kind());
            received.clear();
        }
        assertEquals(Video.WIDE_FRAME, old.getLast().kind());
        assertEquals(Video.BUFFER, legacy.getLast().kind());
    }
}
