package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class MediaCacheTest {
    @TempDir Path dir;
    private static final long LIMIT = 64L << 20;

    private CachedMedia open(String scope) {
        var disk = new MediaCache(dir.resolve("cache"), LIMIT);
        return new CachedMedia(disk, disk.generation(), scope);
    }

    @Test void persistsButRequiresFreshAuthorizationAndMatchingScopeAndTier() throws Exception {
        var media = open("Alex/server1");
        var key = media.wallKey("tile/1");
        byte[] jpeg = Video.jpeg(new BufferedImage(320,180,BufferedImage.TYPE_INT_RGB));
        media.remember(key, 97, jpeg);
        var next = open("Alex/server1");
        var wall = next.wall(next.wallKey("tile/1"));
        assertFalse(wall.approved(0));
        assertFalse(wall.approved(98));
        assertTrue(wall.approved(97));
        assertArrayEquals(jpeg, wall.jpeg());
        for (String scope : List.of("Alex/server2", "Bob/server1")) {
            var other = open(scope);
            assertNull(other.wall(other.wallKey("tile/1")));
        }
        assertNull(next.wall(next.wallKey("tile/2")));
        assertNull(open(null).wallKey("photo"));
        var stream = new WallPhoto.Stream(100);
        assertNull(stream.accept(WallPhoto.part(99, 97, new byte[0], 0)));
        assertFalse(wall.approved(stream.revision()));
        assertEquals(0, stream.accept(WallPhoto.part(100, 97, new byte[0], 0)).length);
        assertTrue(wall.approved(stream.revision()));
    }

    @Test void lruCorruptionPurgeAndDelayedWrites() throws Exception {
        var root = dir.resolve("cache");
        var disk = new MediaCache(root, 88);
        var a = disk.key(0,"A","a");
        var b = disk.key(0,"A","b");
        var c = disk.key(0,"A","c");
        disk.write(a, 4, out -> out.writeInt(1));
        disk.write(b, 4, out -> out.writeInt(2));
        assertEquals(Integer.valueOf(1), disk.read(a, 4, DataInputStream::readInt));
        disk.write(c, 4, out -> out.writeInt(3));
        assertNull(disk.read(b, 4, DataInputStream::readInt));
        assertEquals(88, disk.manage(88, false).bytes());
        var bad = root.resolve(a.hash() + ".mrc");
        var content = Files.readAllBytes(bad);
        content[36] ^= 1;
        Files.write(bad, content);
        assertNull(disk.read(a, 4, DataInputStream::readInt));
        assertFalse(Files.exists(bad));
        var original = Files.writeString(root.resolve("MIRA_原片.avi"), "keep");
        assertEquals(0, disk.manage(88, true).files());
        disk.write(c, 4, out -> out.writeInt(4));
        assertNull(disk.read(disk.key(disk.generation(),"A","c"), 4, DataInputStream::readInt));
        assertEquals("keep", Files.readString(original));
        var fresh = disk.key(disk.generation(), "A", "d");
        disk.write(fresh, 50, out -> fail("oversize"));
        disk.write(fresh, 4, out -> out.writeInt(5));
        assertEquals(0, disk.manage(0, false).files());
        assertNull(disk.key(disk.generation(), "A", "d"));
    }

    @Test void albumMissAfterReplacementAndMissingOriginal() throws Exception {
        var media = open("A");
        var file = dir.resolve("test.png");
        var image = new BufferedImage(1920,1080,BufferedImage.TYPE_INT_RGB);
        ImageIO.write(image, "png", file.toFile());
        var first = media.preview(file);
        assertEquals(960, first.width());
        assertArrayEquals(first.pngBytes(), media.preview(file).pngBytes());
        assertEquals(1, media.store().hits());
        ImageIO.write(new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB), "png", file.toFile());
        assertEquals(32, media.preview(file).width());
        assertEquals(1, media.store().hits());
        Files.delete(file);
        assertThrows(IOException.class, () -> media.preview(file));
    }

    @Test void coverDependsOnActualBytesAndResetsOnWorldChange() throws Exception {
        var covers = new ClipCovers();
        var id = UUID.randomUUID();
        var picture = new BufferedImage(320,180,BufferedImage.TYPE_INT_RGB);
        var entry = VideoShelf.Entry.make(id, 60, 60, 100, Video.jpeg(picture));
        var first = covers.get(entry);
        assertSame(first, covers.get(entry.named(new ClipName("新名","Alex"))));
        for (int y=0;y<90;y++) for (int x=0;x<160;x++) picture.setRGB(x,y,0xffffff);
        var other = VideoShelf.Entry.make(id, 60, 60, 100, Video.jpeg(picture));
        assertNotSame(first, covers.get(other));
        var again = covers.get(other);
        covers.clear();
        assertNotSame(again, covers.get(other));
    }

    @Test void compareRepeatedConversionsAndAlbumPreviews() throws Exception {
        var image = new BufferedImage(1920,1080,BufferedImage.TYPE_INT_RGB);
        var file = dir.resolve("photo.png");
        ImageIO.write(image, "png", file.toFile());
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "jpeg", bytes);
        Path avi;
        try (var writer = new MjpegAvi(dir, () -> Long.MAX_VALUE, "Alex")) {
            for (int i=0; i<60; i++) assertTrue(writer.append(bytes.toByteArray()));
            avi = writer.finish();
        }
        var media = open("A");
        var report = new StringBuilder("asset\tloads\thits\tcold_us\tthree_warm_us\n");
        long start = System.nanoTime();
        var photo = media.preview(file);
        long cold = System.nanoTime();
        for (int i=0;i<3;i++) assertArrayEquals(photo.pngBytes(), media.preview(file).pngBytes());
        long end = System.nanoTime();
        assertEquals(3, media.store().hits());
        report.append("png\t4\t3\t"+(cold-start)/1000+"\t"+(end-cold)/1000+"\n");
        for (var format : new WideFrame[]{null, WideFrame.WIDE, WideFrame.HD}) {
            long before = media.store().hits();
            start = System.nanoTime();
            var movie = media.movie(avi, () -> false, format);
            cold = System.nanoTime();
            assertEquals(before, media.store().hits());
            for (int i=0;i<3;i++) {
                var cached = media.movie(avi, () -> false, format);
                assertEquals(60, cached.fps());
                assertTrue(Arrays.deepEquals(movie.frames(), cached.frames()));
                assertSame(cached.frames()[0], cached.frames()[59]);
            }
            end = System.nanoTime();
            assertEquals(before+3, media.store().hits());
            report.append("avi-"+(format == null ? 180 : format.height)+"\t4\t3\t"+(cold-start)/1000+"\t"+(end-cold)/1000+"\n");
        }
        Files.writeString(Files.createDirectories(Path.of("build","verification")).resolve("media-cache.tsv"), report);
        assertThrows(IOException.class, () -> media.movie(avi, () -> true, null));
        Files.writeString(avi, "replaced");
        assertThrows(IOException.class, () -> media.movie(avi, () -> false, null));
    }
}
