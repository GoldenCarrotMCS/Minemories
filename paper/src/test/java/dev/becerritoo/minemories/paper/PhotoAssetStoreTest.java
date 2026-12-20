package dev.becerritoo.minemories.paper;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PhotoAssetStoreTest {
    @Test
    void persistsStableManifestAndDoesNotUpscaleSmallSource() throws Exception {
        Path root = Files.createTempDirectory("minemories-assets-");
        BufferedImage image = new BufferedImage(64, 32, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, Color.ORANGE.getRGB());
        byte[] bytes;
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            assertTrue(ImageIO.write(image, "jpg", output));
            bytes = output.toByteArray();
        }
        UUID id = UUID.randomUUID();
        var sanitized = new ImageSanitizer.SanitizedImage(bytes, 64, 32, "image/jpeg", "jpg");
        var store = new PhotoAssetStore(root);
        var first = store.persist(id, sanitized);
        var second = store.persist(id, sanitized);
        assertEquals(first, second);
        assertTrue(Files.isRegularFile(root.resolve("photos").resolve(id.toString()).resolve("original.jpg")));
        assertTrue(Files.isRegularFile(root.resolve("photos").resolve(id.toString()).resolve("128.jpg")));
        BufferedImage thumbnail = ImageIO.read(root.resolve("photos").resolve(id.toString()).resolve("128.jpg").toFile());
        assertEquals(64, thumbnail.getWidth());
        assertEquals(32, thumbnail.getHeight());
    }
}
