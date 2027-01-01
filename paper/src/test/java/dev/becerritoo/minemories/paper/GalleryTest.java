package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class GalleryTest {
    @Test void arrangeOnlyChangesThePrivateQueue() {
        var gallery=new Gallery();
        var a=Gallery.Work.movie(UUID.randomUUID());
        var b=Gallery.Work.movie(UUID.randomUUID());
        gallery.add(a);gallery.add(b);
        var before=gallery.program();
        assertTrue(gallery.arrange(2,1));
        assertEquals(a,before.getFirst());
        assertEquals(b,gallery.program().getFirst());
        assertFalse(gallery.arrange(0,1));
        assertTrue(gallery.arrange(1,0));
        assertEquals(a,gallery.program().getFirst());
        gallery.check(9);
        assertFalse(gallery.arrange(1,0));
    }
    @Test void dialSnapshotsAreIndependent() {
        var original=new CameraPanel.Dials();
        original.mm=50;original.kelvin=3500;original.iso=4;
        var saved=original.copy();
        original.mm=35;original.iso=0;
        assertEquals(50,saved.mm);
        assertEquals(3500,saved.kelvin);
        assertEquals(4,saved.iso);
    }

    @Test void consumptionInvalidatesOnlyThatPrintAndCancelsPendingAdmission() {
        var gallery = new Gallery();
        var work = Gallery.Work.slide(new CameraStore.Exhibit(UUID.randomUUID(), 12, true));
        gallery.check(12);
        assertTrue(gallery.checking());
        assertFalse(gallery.add(Gallery.Work.movie(UUID.randomUUID())));
        gallery.invalidate(12);
        assertFalse(gallery.finish(12));
        assertFalse(gallery.checking());
        gallery.check(12);
        assertTrue(gallery.finish(12));
        assertTrue(gallery.add(work));
        var snapshot = gallery.program();
        gallery.invalidate(13);
        assertEquals(snapshot, gallery.program());
        assertFalse(Gallery.uses(snapshot, 13));
        gallery.invalidate(12);
        assertTrue(gallery.program().isEmpty());
        assertTrue(Gallery.uses(snapshot, 12));
    }

    @Test void stillDurationAspectAndQueueSnapshot() throws Exception {
        var image = new BufferedImage(180, 360, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, 180, 360);
        g.dispose();
        var copies = Gallery.slide(image, true);
        assertEquals(6 * copies.standard().fps(), copies.standard().frames().length);
        assertSame(copies.hd()[0], copies.hd()[47]);
        var output = WideFrame.HD.read(copies.hd()[0]);
        assertTrue((output.getRGB(450, 360) & 255) < 20);
        assertTrue((output.getRGB(470, 360) & 255) > 235);
        assertNull(Gallery.slide(image, false).hd());
        var queue = new Gallery();
        var photo = Gallery.Work.slide(new CameraStore.Exhibit(UUID.randomUUID(), 7, true));
        assertTrue(queue.add(photo));
        assertFalse(queue.add(photo));
        for (int i = 1; i < 8; i++) assertTrue(queue.add(Gallery.Work.movie(UUID.randomUUID())));
        assertFalse(queue.add(Gallery.Work.movie(UUID.randomUUID())));
        var order = queue.program();
        queue.remove(photo.id());
        assertEquals(8, order.size());
        assertEquals(photo, order.getFirst());
        assertEquals(7, queue.program().size());
        assertEquals(1, Gallery.next(0, 8, true));
        assertEquals(-1, Gallery.next(7, 8, false));
        assertEquals(0, Gallery.next(7, 8, true));
    }

    @Test void ownershipSurvivesRenameButLegacyRequiresOriginalAndCrop(@TempDir Path dir) throws Exception {
        UUID owner = UUID.randomUUID(), photo = UUID.randomUUID();
        try (var store = new CameraStore(dir.toFile())) {
            var pixels = new byte[128 * 128];
            var info = new CameraStore.ShotInfo("A", 1, "test", PhotoProfile.CLEAR, null, owner);
            store.savePrint(photo, 7, pixels, 1, 0, 0, info);
            assertEquals(owner, store.archive(photo).orElseThrow().info().authorId());
            assertTrue(store.exhibit(7, owner, "B").orElseThrow().full());
            assertTrue(store.exhibit(7, UUID.randomUUID(), "A").isEmpty());
            store.savePrint(photo, 8, pixels, 2, 0, 0);
            assertTrue(store.exhibit(8, owner, "A").isEmpty());
            UUID old = UUID.randomUUID();
            store.savePrint(old, 9, pixels, 1, 0, 0, new CameraStore.ShotInfo("A", 1, "test", PhotoProfile.CLEAR));
            store.savePrint(old, 10, pixels);
            assertFalse(store.exhibit(9, owner, "A").orElseThrow().full());
            assertTrue(store.exhibit(9, owner, "B").isEmpty());
            assertTrue(store.exhibit(10, owner, "A").isEmpty());
        }
    }

    @Test void legacyExhibitCannotRevealOutsidePrintCrop(@TempDir Path dir) throws Exception {
        var frame = new BufferedImage(960, 360, BufferedImage.TYPE_INT_RGB);
        var g = frame.createGraphics();
        g.setColor(java.awt.Color.RED);
        g.fillRect(0, 0, 180, 360);
        g.dispose();
        var id = UUID.randomUUID();
        try (var assets = new PhotoAssetStore(dir)) {
            assertTrue(assets.tryPersistRender(id, frame, java.util.logging.Logger.getAnonymousLogger()));
            var legacy = assets.exhibit(new CameraStore.Exhibit(id, 7, false));
            var full = assets.exhibit(new CameraStore.Exhibit(id, 7, true));
            assertEquals(PhotoResize.centerCrop(960, 360, MapPaletteCodec.PHOTO_WIDTH,
                    MapPaletteCodec.PHOTO_HEIGHT).width, legacy.getWidth());
            assertEquals(960, full.getWidth());
            assertTrue((legacy.getRGB(20, 20) >> 16 & 255) < 20);
            assertTrue((full.getRGB(20, 20) >> 16 & 255) > 235);
            assertThrows(IOException.class, () -> assets.exhibit(new CameraStore.Exhibit(UUID.randomUUID(), 7, true)));
        }
    }

    @Test void wrongResolutionFallsBackOnlyForOptionalTracks(@TempDir Path dir) throws Exception {
        var library = new VideoLibrary(dir);
        var clip = new VideoLibrary.Clip(UUID.randomUUID(), UUID.randomUUID());
        var upload = new VideoLibrary.Upload(clip.id(), 1, 24, WideFrame.HD);
        var jpeg = WideFrame.HD.jpeg(new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB));
        assertTrue(upload.add(new Video(Video.HD_FRAME, clip.id(), 0, jpeg)));
        library.save(clip, upload);
        Path base = dir.resolve(clip.name()), wide = dir.resolve(clip.name() + ".360"), hd = dir.resolve(clip.name() + ".720");
        Files.copy(wide, hd, StandardCopyOption.REPLACE_EXISTING);
        var copies = library.copies(clip, true);
        assertNull(copies.hd());
        assertNotNull(copies.wide());
        Files.copy(base, wide, StandardCopyOption.REPLACE_EXISTING);
        copies = library.copies(clip, true);
        assertNull(copies.wide());
        assertNotNull(copies.standard());
        Files.copy(hd, base, StandardCopyOption.REPLACE_EXISTING);
        assertThrows(IOException.class, () -> library.load(clip));
    }

    @Test void boundedShelfCountsAllCopiesAndDeduplicatesLoadedFrames(@TempDir Path dir) throws Exception {
        var library = new VideoLibrary(dir);
        var clip = new VideoLibrary.Clip(UUID.randomUUID(), UUID.randomUUID());
        var upload = new VideoLibrary.Upload(clip.id(), 60, 60, WideFrame.HD);
        byte[] jpeg = WideFrame.HD.jpeg(new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB));
        assertTrue(upload.add(new Video(Video.HD_FRAME, clip.id(), 0, jpeg)));
        assertTrue(upload.add(new Video(Video.REPEAT, clip.id(), 1, new byte[]{0,59})));
        library.save(clip, upload);
        var copies = library.copies(clip, true);
        assertSame(copies.hd()[0], copies.hd()[59]);
        assertSame(copies.wide()[0], copies.wide()[59]);
        var preview = library.preview(clip);
        assertEquals(60, preview.count());
        assertEquals(60, preview.fps());
        assertEquals(Files.size(dir.resolve(clip.name())) + Files.size(dir.resolve(clip.name() + ".360"))
                + Files.size(dir.resolve(clip.name() + ".720")), preview.bytes());
        var bytes = new VideoShelf(Collections.nCopies(5, preview)).packet(true);
        assertTrue(bytes.length <= Protocol.MAX_PACKET_BYTES);
        var packet = Video.decode(bytes);
        assertEquals(1, packet.value());
        var shelf = VideoShelf.read(packet);
        assertEquals(5, shelf.entries().size());
        assertEquals(160, shelf.entries().getFirst().thumbnail().getWidth());
        assertThrows(IllegalArgumentException.class, () -> new VideoShelf(Collections.nCopies(6, preview)));
        assertThrows(IOException.class, () -> VideoShelf.read(Video.decode(Arrays.copyOf(bytes, bytes.length - 1))));
        assertThrows(IOException.class, () -> VideoShelf.read(new Video(Video.SHELF, Video.NONE, 0, new byte[]{6})));
    }
}
