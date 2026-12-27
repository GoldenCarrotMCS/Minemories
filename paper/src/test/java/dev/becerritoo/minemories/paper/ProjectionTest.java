package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.common.Video;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ProjectionTest {
    private final UUID id = UUID.randomUUID();

    @Test void resumeOffsetAndRateAreBounded() {
        assertEquals(1024, ProjectionService.share(0, 1));
        assertEquals(512, ProjectionService.share(2, 2));
        var upload = new VideoLibrary.Upload(id, 3, 60);
        assertTrue(upload.add(new Video(Video.UPLOAD, id, 0, new byte[]{1})));
        assertTrue(upload.matches(Video.decode(Video.signal(Video.BEGIN_60, id, 3))));
        assertFalse(upload.matches(Video.decode(Video.signal(Video.BEGIN_24, id, 3))));
        assertFalse(upload.matches(Video.decode(Video.signal(Video.BEGIN_60, id, 2))));
        assertFalse(upload.matches(Video.decode(Video.signal(Video.BEGIN_60, UUID.randomUUID(), 3))));
        assertEquals(1, Video.decode(Video.signal(Video.OFFSET, id, upload.position())).value());
        assertThrows(IllegalArgumentException.class, () -> Video.signal(Video.OFFSET, id, 1800));
        assertThrows(IllegalArgumentException.class, () -> Video.signal(Video.SHARE, id, 1025));
    }

    @Test void payloadsAreBoundedAndOnlyAcceptExpectedFields() throws Exception {
        var packet = new Video(Video.FRAME, id, 239, new byte[Video.BYTES]).encode();
        assertTrue(packet.length <= Protocol.MAX_PACKET_BYTES);
        assertEquals(Video.FRAME, Protocol.opcode(packet));
        assertEquals(id, Video.decode(packet).id());
        assertEquals(239, Video.decode(packet).value());
        packet[1] = Video.STOP;
        assertThrows(IllegalArgumentException.class, () -> Video.decode(packet));
        assertThrows(IllegalArgumentException.class, () -> Video.decode(new byte[19]));
        assertThrows(IllegalArgumentException.class, () -> Video.signal(Video.BEGIN, id, 0));
        assertThrows(IllegalArgumentException.class, () -> Video.signal(Video.BEGIN, id, 241));
        assertThrows(IllegalArgumentException.class, () -> new Video(Video.UPLOAD, id, 1, new byte[Video.BYTES + 1]));
    }

    @Test void realTimeClockSkipsLateFramesAndEndsOrLoopsExactlyAtDuration() {
        for (int fps : new int[]{8, 24, 60}) {
            var clock = new Video.Clock(fps, fps * 30, 0, false, false);
            assertEquals(clock, Video.Clock.decode(Video.decode(clock.encode(id))));
            assertEquals(0, clock.frame(0));
            assertEquals(fps * 30 - 1, clock.frame(29_999_999_999L));
            assertEquals(-1, clock.frame(30_000_000_000L));
            assertEquals(0, new Video.Clock(fps, fps * 30, 600_000_000_000L, false, true).frame(0));
        }
        var clock = new Video.Clock(60, 1800, -1_000_000_000L, false, false);
        assertEquals(-1, clock.frame(999_999_999L));
        assertEquals(0, clock.frame(1_016_666_666L));
        assertEquals(1, clock.frame(1_016_666_667L));
        assertEquals(630, new Video.Clock(60, 1800, 10_500_000_000L, true, false).frame(5_000_000_000L));
        assertEquals(31, ProjectionService.bufferEnd(0, 1800, 60, false));
        assertEquals(1800, ProjectionService.bufferEnd(1799, 1800, 60, false));
        assertEquals(1830, ProjectionService.bufferEnd(1799, 1800, 60, true));
        assertEquals(1800, Video.decode(Video.signal(Video.BEGIN_60, id, 1800)).value());
        assertThrows(IllegalArgumentException.class, () -> Video.signal(Video.BEGIN_60, id, 1801));
        assertThrows(IllegalArgumentException.class, () -> Video.signal(Video.BEGIN_24, id, 721));
        assertThrows(IllegalArgumentException.class, () -> new Video.Clock(8, 241, 0, false, false));
        assertThrows(IllegalArgumentException.class, () -> new Video.Clock(30, 60, 0, false, false));
    }

    @Test void simultaneousViewersReuseOnePacketPerFrameWithinATick() {
        var frames = new byte[1800][];
        frames[1799] = new byte[Video.BYTES];
        frames[0] = new byte[]{7};
        var batch = new ProjectionService.FrameBatch(id, frames);
        var last = batch.frame(1799);
        for (int viewer = 0; viewer < 100; viewer++) assertSame(last, batch.frame(1799));
        assertEquals(1799, Video.decode(last).value());
        assertArrayEquals(frames[0], Video.decode(batch.frame(0)).image());
        assertNotSame(last, new ProjectionService.FrameBatch(id, frames).frame(1799));
    }

    @Test void repeatRunsRoundTripAndStayWithinTheDeclaredMovie(@TempDir Path folder) throws Exception {
        var image = new BufferedImage(Video.WIDTH, Video.HEIGHT, BufferedImage.TYPE_INT_RGB);
        byte[] a = Video.jpeg(image);
        image.setRGB(30, 20, 0xffffff);
        byte[] b = Video.jpeg(image);
        var movie = new Video.Movie(60, new byte[][]{a, a.clone(), a, b, a});
        var upload = new VideoLibrary.Upload(id, 5, 60);
        assertEquals(Video.REPEAT_SUPPORTED, Video.decode(Video.signal(Video.REPEAT_SUPPORTED, id, 0)).kind());
        assertEquals(Video.UPLOAD, movie.upload(id, 1, false).kind());
        var repeat = Video.decode(movie.upload(id, 1, true).encode());
        assertEquals(Video.REPEAT, repeat.kind());
        assertEquals(2, repeat.uploadCount());
        assertFalse(upload.add(repeat));
        assertTrue(upload.add(movie.upload(id, 0, true)));
        assertFalse(upload.add(movie.upload(UUID.randomUUID(), 1, true)));
        assertFalse(upload.add(new Video(Video.REPEAT, id, 1, new byte[]{0, 5})));
        assertTrue(upload.add(repeat));
        assertFalse(upload.add(repeat));
        assertFalse(upload.complete());
        assertEquals(Video.UPLOAD, movie.upload(id, 3, true).kind());
        assertTrue(upload.add(movie.upload(id, 3, true)));
        assertTrue(upload.add(movie.upload(id, 4, true)));
        assertTrue(upload.complete());
        var library = new VideoLibrary(folder);
        var clip = new VideoLibrary.Clip(UUID.randomUUID(), id);
        library.save(clip, upload);
        var restored = library.load(clip);
        assertEquals(60, restored.fps());
        assertEquals(5, restored.frames().length);
        for (int i = 0; i < 5; i++)
            assertArrayEquals(Video.jpeg(Video.read(movie.frames()[i])), restored.frames()[i]);
    }

    @Test void rejectsInvalidRunsAndAcceptsFullThirtySeconds() {
        assertThrows(IllegalArgumentException.class, () -> new Video(Video.REPEAT, id, 0, new byte[]{0, 1}));
        assertThrows(IllegalArgumentException.class, () -> new Video(Video.REPEAT, id, 1, new byte[]{0, 0}));
        assertThrows(IllegalArgumentException.class, () -> new Video(Video.REPEAT, id, 1, new byte[]{1}));
        assertThrows(IllegalArgumentException.class, () -> new Video(Video.REPEAT, id, 1799, new byte[]{0, 2}));
        var frames = new byte[Video.MAX][];
        java.util.Arrays.fill(frames, new byte[]{42});
        var movie = new Video.Movie(60, frames);
        var upload = new VideoLibrary.Upload(id, Video.MAX, 60);
        assertTrue(upload.add(movie.upload(id, 0, true)));
        assertTrue(upload.add(Video.decode(movie.upload(id, 1, true).encode())));
        assertTrue(upload.complete());
        assertSame(frames[0], upload.frames[1799]);
    }

    @Test void oldServerFilesRemainEightFps(@TempDir Path folder) throws Exception {
        var clip = new VideoLibrary.Clip(UUID.randomUUID(), id);
        var jpeg = Video.jpeg(new BufferedImage(Video.WIDTH, Video.HEIGHT, BufferedImage.TYPE_INT_RGB));
        try (var out = new java.io.DataOutputStream(java.nio.file.Files.newOutputStream(folder.resolve(clip.name())))) {
            out.writeInt(0x4d4d5601);
            out.writeInt(1);
            out.writeInt(jpeg.length);
            out.write(jpeg);
        }
        var movie = new VideoLibrary(folder).load(clip);
        assertEquals(8, movie.fps());
        assertArrayEquals(jpeg, movie.frames()[0]);
    }

    @Test void onlyOrderedCompleteClipsSurviveRestart(@TempDir Path folder) throws Exception {
        var library = new VideoLibrary(folder);
        var clip = new VideoLibrary.Clip(UUID.randomUUID(), id);
        var upload = new VideoLibrary.Upload(id, 2, 60);
        byte[] jpeg = Video.jpeg(new BufferedImage(Video.WIDTH, Video.HEIGHT, BufferedImage.TYPE_INT_RGB));
        assertFalse(upload.add(new Video(Video.UPLOAD, UUID.randomUUID(), 0, jpeg)));
        assertFalse(upload.add(new Video(Video.UPLOAD, id, 1, jpeg)));
        assertTrue(upload.add(new Video(Video.UPLOAD, id, 0, jpeg)));
        assertFalse(upload.add(new Video(Video.UPLOAD, id, 0, jpeg)));
        assertThrows(IOException.class, () -> library.save(clip, upload));
        assertTrue(upload.add(new Video(Video.UPLOAD, id, 1, jpeg)));
        library.save(clip, upload);
        var restarted = new VideoLibrary(folder);
        assertEquals(clip, restarted.scan().get(id));
        assertEquals(60, restarted.load(clip).fps());
        assertEquals(2, restarted.load(clip).frames().length);
        assertEquals(Video.WIDTH, Video.read(restarted.load(clip).frames()[0]).getWidth());
        restarted.delete(clip);
        upload.frames[1] = new byte[]{1, 2, 3};
        assertThrows(IOException.class, () -> library.save(clip, upload));
        assertTrue(library.scan().isEmpty());
    }
}
