package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.WallPhoto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PhotoAssetStoreTest {
    @Test void archiveKeepsUhdAndDeliversBoundedTiles(@TempDir Path root) throws Exception {
        var yaml=new org.bukkit.configuration.file.YamlConfiguration();
        assertEquals(500*1024,Settings.load(yaml).uploadBytes(true));
        yaml.set("limits.camera-archive-kib",3072);
        yaml.set("limits.max-width",3840);
        yaml.set("limits.max-height",2160);
        yaml.set("limits.max-pixels",8294400);
        var settings=Settings.load(yaml);
        assertEquals(500*1024,settings.uploadBytes(false));
        assertEquals(3072*1024,settings.uploadBytes(true));
        var image=ImageSanitizer.sanitize(chart(3840,2160).bytes(),"image/jpeg",settings,true);
        assertEquals(3840,image.width());
        var tag=new WallPhoto.Tag(UUID.randomUUID(),UUID.randomUUID(),64,36);
        try(var store=new PhotoAssetStore(root)){
            store.persist(tag.photo(),image);
            var request=new WallPhoto.Tile(20,tag.wall(),15,0);
            var tile=store.wallTile(tag,request);
            var decoded=WallPhoto.decode(tile.jpeg(),960);
            assertEquals(960,decoded.getWidth());
            assertEquals(540,decoded.getHeight());
            assertEquals(0,store.wallTile(tag,new WallPhoto.Tile(21,tag.wall(),15,tile.revision())).jpeg().length);
            assertEquals(0,store.wallTile(tag,new WallPhoto.Tile(21,UUID.randomUUID(),15,0)).revision());
            assertTrue(store.wallImage(tag,1920,0).jpeg().length<=WallPhoto.MAX_BYTES);
        }
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "minemories.verifyPhotoTransfer", matches = "true")
    void clientChartSurvivesSanitizingPrintingAndWallTransfer(@TempDir Path root) throws Exception {
        var upload = Files.readAllBytes(Path.of("../fabric/build/verification/photos/04-upload.jpg"));
        var settings = Settings.load(new org.bukkit.configuration.file.YamlConfiguration());
        var image = ImageSanitizer.sanitize(upload, "image/jpeg", settings, true);
        var id = UUID.randomUUID();
        try (var store = new PhotoAssetStore(root)) {
            store.persist(id, image);
            var print = new CameraStore.PrintRecord(42, id, new byte[16384], 1, 0, 0);
            var paper = store.printImage(print, 0).jpeg();
            var size = PhotoWall.maximum(store.wallSource(id));
            assertEquals(new WallSize(64, 36), size);
            var tag = new WallPhoto.Tag(UUID.randomUUID(), id, size.width(), size.height());
            var wall = store.wallImage(WallPhoto.Tag.parse(tag.marker()), 1920, 0).jpeg();
            var directory = Files.createDirectories(Path.of("build", "verification", "photos"));
            Files.write(directory.resolve("06-print.jpg"), paper);
            Files.write(directory.resolve("07-wall.jpg"), wall);
            var hand = WallPhoto.decode(paper, 1024);
            var placed = WallPhoto.decode(wall, 1920);
            assertEquals(1024, hand.getWidth());
            assertEquals(1920, placed.getWidth());
            assertEquals(1080, placed.getHeight());
            for (var frame : new BufferedImage[]{hand, placed}) {
                int w = frame.getWidth(), h = frame.getHeight();
                assertTrue((frame.getRGB(w / 4, h / 4) >> 16 & 255) > 150);
                assertTrue((frame.getRGB(w * 3 / 4, h / 4) >> 8 & 255) > 140);
                assertTrue((frame.getRGB(w / 4, h * 2 / 3) & 255) > 150);
                int transitions = 0;
                for (int x = w / 2; x < w * 3 / 4; x++) {
                    if ((frame.getRGB(x, h / 2) & 255) < 100 && (frame.getRGB(x + 1, h / 2) & 255) >= 100)
                        transitions++;
                }
                assertTrue(transitions > 20, "真彩展示应保留地图无法分辨的线对");
            }
        }
    }

    @Test void serverRenderKeepsTrueColorWithoutBakingInThePaperBorder(@TempDir Path root) throws Exception {
        var frame = new BufferedImage(496, 448, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 448; y++) for (int x = 0; x < 496; x++)
            frame.setRGB(x, y, y < 224 ? 0x1122ee : 0xcc2211);
        var id = UUID.randomUUID();
        var logger = java.util.logging.Logger.getAnonymousLogger();
        try (var store = new PhotoAssetStore(root)) {
            assertTrue(store.tryPersistRender(id, frame, logger));
            assertEquals(new WallSize.Source(496, 448), store.wallSource(id));
            var print = new CameraStore.PrintRecord(42, id, new byte[16384], 1, 0, 0);
            var hand = WallPhoto.decode(store.printImage(print, 0).jpeg(), 1024);
            assertEquals(512, hand.getWidth());
            assertTrue((hand.getRGB(256, 480) & 255) > 160);
            var tag = new WallPhoto.Tag(UUID.randomUUID(), id, 1, 1);
            var wall = WallPhoto.decode(store.wallImage(tag, 512, 0).jpeg(), 512);
            assertEquals(448, wall.getHeight());
            assertTrue((wall.getRGB(0, 0) & 255) > 200);
            assertTrue((wall.getRGB(447, 447) & 255) < 50);
        }
        var blocked = Files.createFile(root.resolve("blocked"));
        try (var store = new PhotoAssetStore(blocked)) {
            assertFalse(store.tryPersistRender(id, frame, logger));
        }
    }

    private static ImageSanitizer.SanitizedImage chart(int w, int h) throws Exception {
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
            g.setColor(Color.MAGENTA);
            g.fillRect(0, 0, w, h);
            int side = Math.min(w, h);
            Color[] colors = { Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW };
            for (int i = 0; i < 4; i++) {
                g.setColor(colors[i]);
                g.fillRect((w - side) / 2 + i % 2 * side / 2, (h - side) / 2 + i / 2 * side / 2, side / 2, side / 2);
            }
            // 单张地图一个像素内的黑白细线，纯色的 128×128 色板无法还原。
            for (int x = w / 2 - 112; x < w / 2 + 112; x += 4) {
                g.setColor(x % 8 == 0 ? Color.WHITE : Color.BLACK);
                g.fillRect(x, h / 2 - 24, 4, 48);
            }
        } finally { g.dispose(); }
        var bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "jpg", bytes));
        return new ImageSanitizer.SanitizedImage(bytes.toByteArray(), w, h, "image/jpeg", "jpg");
    }

    @Test void printsUseRealDetailAndKeepPaperAndCacheIdentity(@TempDir Path root) throws Exception {
        var store = new PhotoAssetStore(root);
        var id = UUID.randomUUID();
        var print = new CameraStore.PrintRecord(9, id, new byte[16384], 1, 0, 0);
        assertEquals(0, store.printImage(print, 0).revision());
        store.persist(id, smallPhoto());
        assertEquals(0, store.printImage(print, 0).revision());
        for (int w : new int[]{1920, 1080}) {
            store.persist(id, chart(w, 3000 - w));
            var first = store.printImage(print, 0);
            assertSame(first, store.printImage(print, 0));
            var image = WallPhoto.decode(first.jpeg(), WallPhoto.PrintRequest.EDGE);
            assertEquals(image.getWidth(), image.getHeight());
            assertTrue(image.getWidth() >= 896);
            assertTrue((image.getRGB(4, 4) & 255) > 190);
            int y = image.getHeight() * 58 / 128;
            int transitions = 0;
            for (int x = image.getWidth() / 2 - 72; x < image.getWidth() / 2 + 72; x++) {
                if ((image.getRGB(x, y) & 255) < 64 && (image.getRGB(x + 2, y) & 255) > 192) transitions++;
            }
            assertTrue(transitions >= 12);
            assertEquals(0, store.printImage(print, first.revision()).jpeg().length);
        }
    }

    @Test void eachTileGetsOnlyItsOwnPartOfTheCenterSquare(@TempDir Path root) throws Exception {
        var store = new PhotoAssetStore(root);
        var id = UUID.randomUUID();
        store.persist(id, chart(1920, 1080));
        Color[] expected = {Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW};
        long revision = 0;
        for (int i = 0; i < 4; i++) {
            var print = new CameraStore.PrintRecord(i, id, new byte[16384], 2, i % 2, i / 2);
            var result = store.printImage(print, revision);
            assertSame(result, store.printImage(print, 0));
            assertNotEquals(revision, result.revision());
            revision = result.revision();
            var image = WallPhoto.decode(result.jpeg(), 1024);
            assertEquals(540, image.getWidth());
            assertEquals(540, image.getHeight());
            for (int x : new int[]{8, 270, 531}) {
                var actual = new Color(image.getRGB(x, 270));
                assertEquals(expected[i].getRed(), actual.getRed(), 10);
                assertEquals(expected[i].getGreen(), actual.getGreen(), 10);
                assertEquals(expected[i].getBlue(), actual.getBlue(), 10);
            }
        }
        var invalid = new CameraStore.PrintRecord(5, id, new byte[16384], 2, 2, 0);
        assertEquals(0, store.printImage(invalid, 0).revision());
    }

    @Test void largerArchivesAreReducedBeforeSendingToTheClient(@TempDir Path root) throws Exception {
        var store = new PhotoAssetStore(root);
        var id = UUID.randomUUID();
        var large = chart(2560, 1440);
        store.persist(id, large);
        assertThrows(java.io.IOException.class, () -> WallPhoto.decode(large.bytes(), 1920));
        var tag = new WallPhoto.Tag(UUID.randomUUID(), id, 16, 9);
        var result = WallPhoto.decode(store.wallImage(tag, 1920, 0).jpeg(), 1920);
        assertEquals(1920, result.getWidth());
        assertEquals(1080, result.getHeight());
    }

    @Test void wallReadsOnlyBoundedMatchingManifestAndFallsBackOnOldPrints(@TempDir Path root) throws Exception {
        var id = UUID.randomUUID();
        var store = new PhotoAssetStore(root);
        assertNull(store.wallSource(id));
        store.persist(id, smallPhoto());
        assertEquals(new WallSize.Source(64, 32), store.wallSource(id));
        var path = root.resolve("photos").resolve(id.toString()).resolve("manifest.json");
        var json = Files.readString(path);
        Files.writeString(path, json.replace(id.toString(), UUID.randomUUID().toString()));
        assertNull(store.wallSource(id));
        Files.writeString(path, json + " ".repeat(1024));
        assertNull(store.wallSource(id));
    }

    @Test void unavailableArchiveDoesNotAbortDeliveryAndCanRecover(@TempDir Path root) throws Exception {
        Path blocked = Files.createFile(root.resolve("photos"));
        var store = new PhotoAssetStore(root);
        var logger = java.util.logging.Logger.getAnonymousLogger();
        var image = smallPhoto();
        var id = UUID.randomUUID();
        assertFalse(store.tryPersist(id, image, logger));
        Files.delete(blocked);
        assertTrue(store.tryPersist(id, image, logger));
        Path directory = root.resolve("photos").resolve(id.toString());
        Files.delete(directory.resolve("512.jpg"));
        store.persist(id, image);
        assertTrue(Files.size(directory.resolve("512.jpg")) > 0);
    }

    @Test void wallOnlySendsTheAuthorizedCropAndRevalidatesIt(@TempDir Path root) throws Exception {
        var store = new PhotoAssetStore(root);
        var id = UUID.randomUUID();
        var tag = new WallPhoto.Tag(UUID.randomUUID(), id, 4, 4);
        assertEquals(0, store.wallImage(tag, 512, 0).revision());
        var source = smallPhoto();
        store.persist(id, source);
        var first = store.wallImage(tag, 512, 0);
        assertNotEquals(0, first.revision());
        assertSame(first, store.wallImage(tag, 512, 0));
        var square = WallPhoto.decode(first.jpeg(), 512);
        assertEquals(32, square.getWidth());
        assertEquals(32, square.getHeight());
        assertThrows(java.io.IOException.class, () -> WallPhoto.decode(first.jpeg(), 16));
        var cached = store.wallImage(tag, 512, first.revision());
        assertEquals(first.revision(), cached.revision());
        assertEquals(0, cached.jpeg().length);
        assertEquals(32, WallPhoto.decode(store.wallImage(tag, 1024, 0).jpeg(), 1024).getWidth());
        assertEquals(0, store.wallImage(tag, 1081, 0).revision());
        byte[] changed = source.bytes().clone();
        changed[changed.length - 1] = 0;
        var file = root.resolve("photos").resolve(id.toString()).resolve("original.jpg");
        var modified = Files.getLastModifiedTime(file);
        Files.write(file, changed);
        Files.setLastModifiedTime(file, modified);
        assertEquals(0, store.wallImage(tag, 512, 0).revision());
        assertEquals(0, store.wallImage(tag, 512, first.revision()).revision());
    }

    @Test void wallCacheSeparatesCropsTiersAndRevisions(@TempDir Path root) throws Exception {
        var store = new PhotoAssetStore(root);
        var id = UUID.randomUUID();
        var square = new WallPhoto.Tag(UUID.randomUUID(), id, 4, 4);
        var wide = new WallPhoto.Tag(UUID.randomUUID(), id, 4, 2);
        store.persist(id, chart(1024, 512));
        var first = store.wallImage(square, 512, 0);
        assertEquals(512, WallPhoto.decode(first.jpeg(), 512).getHeight());
        assertEquals(256, WallPhoto.decode(store.wallImage(wide, 512, 0).jpeg(), 512).getHeight());
        assertEquals(128, WallPhoto.decode(store.wallImage(square, 128, 0).jpeg(), 128).getWidth());
        assertSame(first, store.wallImage(square, 512, 0));
        store.persist(id, smallPhoto());
        var revised = store.wallImage(square, 512, first.revision());
        assertNotEquals(first.revision(), revised.revision());
        assertEquals(32, WallPhoto.decode(revised.jpeg(), 512).getWidth());
    }

    @Test void cacheEvictsLeastRecentlyUsedImagesByByteBudget(@TempDir Path root) throws Exception {
        var source = smallPhoto();
        var tags = new WallPhoto.Tag[3];
        for (int i = 0; i < tags.length; i++) {
            tags[i] = new WallPhoto.Tag(UUID.randomUUID(), UUID.randomUUID(), 1, 1);
        }
        var writer = new PhotoAssetStore(root);
        for (var tag : tags) writer.persist(tag.photo(), source);
        int bytes = writer.wallImage(tags[0], 128, 0).jpeg().length;
        var store = new PhotoAssetStore(root, 2 * bytes);
        var first = store.wallImage(tags[0], 128, 0);
        var second = store.wallImage(tags[1], 128, 0);
        assertSame(first, store.wallImage(tags[0], 128, 0));
        store.wallImage(tags[2], 128, 0);
        assertSame(first, store.wallImage(tags[0], 128, 0));
        assertNotSame(second, store.wallImage(tags[1], 128, 0));
        store.close();
        assertNotSame(first, store.wallImage(tags[0], 128, 0));
    }

    private static ImageSanitizer.SanitizedImage smallPhoto() throws Exception {
        BufferedImage image = new BufferedImage(64, 32, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, Color.ORANGE.getRGB());
        byte[] bytes;
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            assertTrue(ImageIO.write(image, "jpg", output));
            bytes = output.toByteArray();
        }
        return new ImageSanitizer.SanitizedImage(bytes, 64, 32, "image/jpeg", "jpg");
    }

    @Test void persistsStableManifestAndDoesNotUpscaleSmallSource(@TempDir Path root) throws Exception {
        UUID id = UUID.randomUUID();
        var sanitized = smallPhoto();
        byte[] bytes = sanitized.bytes();
        var store = new PhotoAssetStore(root);
        var first = store.persist(id, sanitized);
        var second = store.persist(id, sanitized);
        assertEquals(first, second);
        Path directory = root.resolve("photos").resolve(id.toString());
        assertTrue(Files.isRegularFile(directory.resolve("original.jpg")));
        for (int size : new int[]{128, 512, 1024}) {
            BufferedImage thumbnail = ImageIO.read(directory.resolve(size + ".jpg").toFile());
            assertEquals(64, thumbnail.getWidth());
            assertEquals(32, thumbnail.getHeight());
        }
        String manifest = Files.readString(directory.resolve("manifest.json"), StandardCharsets.UTF_8);
        assertTrue(manifest.contains("\"sha256\":\""));
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        assertTrue(manifest.contains("\"sha256\":\"" + digest + "\""));
        assertTrue(manifest.contains("\"revision\":\"" + digest.substring(0, 16) + "\""));
    }
}
