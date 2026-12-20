package dev.becerritoo.minemories.paper;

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
