package dev.becerritoo.minemories.common;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ClipNameTest {
    @Test void titlePacketsAreBoundedAndNeverRouteLocalSaveAsVideo() {
        var id = UUID.randomUUID();
        assertFalse(Video.opcode(Protocol.LOCAL_SAVE));
        for (int kind : List.of(Video.UPLOAD_TITLE, Video.RENAME)) {
            assertTrue(Video.opcode(kind));
            var packet = Video.decode(ClipName.packet(kind, id, "落日 · 第一次"));
            assertEquals(id, packet.id());
            assertEquals("落日 · 第一次", ClipName.decode(packet.image()));
            assertThrows(IllegalArgumentException.class, () -> new Video(kind, id, 0, new byte[]{(byte) 0xff}));
        }
        for (String invalid : List.of("", " ", "a/1", "a\\1", "a:b", "§4", "a\nb", "\u202E", "a@b", "太".repeat(25)))
            assertFalse(ClipName.valid(invalid));
    }

    @Test void fiveMaximalLabelsAndThumbnailsFitOneMessageAndOldShelfStillReads() throws Exception {
        var id = UUID.randomUUID();
        var name = new ClipName("片".repeat(24), "人".repeat(24));
        var entry = new VideoShelf.Entry(id, 60, 60, 9000, new byte[VideoShelf.THUMB], name);
        var shelf = new VideoShelf(Collections.nCopies(VideoShelf.LIMIT, entry));
        var packet = Video.decode(shelf.packet(true, true));
        assertEquals(Video.NAMED_SHELF, packet.kind());
        assertEquals(name, VideoShelf.read(packet).entries().getLast().name());
        var old = Video.decode(shelf.packet(false));
        assertEquals(Video.SHELF, old.kind());
        assertEquals(ClipName.legacy(id), VideoShelf.read(old).entries().getFirst().name());
    }
}
