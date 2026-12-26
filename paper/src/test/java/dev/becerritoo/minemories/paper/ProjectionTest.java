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
        assertEquals(0, Video.index(124_999_999, 240, false));
        assertEquals(1, Video.index(125_000_000, 240, false));
        assertEquals(239, Video.index(29_999_999_999L, 240, false));
        assertEquals(-1, Video.index(30_000_000_000L, 240, false));
        assertEquals(3, Video.index(30_375_000_000L, 240, true));
    }

    @Test void onlyOrderedCompleteClipsSurviveRestart(@TempDir Path folder) throws Exception {
        var library = new VideoLibrary(folder);
        var clip = new VideoLibrary.Clip(UUID.randomUUID(), id);
        var upload = new VideoLibrary.Upload(id, 2);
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
        assertEquals(2, restarted.load(clip).length);
        assertEquals(Video.WIDTH, Video.read(restarted.load(clip)[0]).getWidth());
        restarted.delete(clip);
        upload.frames[1] = new byte[]{1, 2, 3};
        assertThrows(IOException.class, () -> library.save(clip, upload));
        assertTrue(library.scan().isEmpty());
    }
}
