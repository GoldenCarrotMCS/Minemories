package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Video;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ProjectionCopyTest {
    @TempDir Path directory;

    @Test void onlyFinishedMiraMoviesAreSelectableAndConversionLeavesOriginalIntact() throws Exception {
        Path source;
        try (var writer = new MjpegAvi(directory, () -> Long.MAX_VALUE)) {
            byte[] red = frame(Color.RED), blue = frame(Color.BLUE);
            for (int i = 0; i < 60; i++) assertTrue(writer.append(i < 30 ? red : blue));
            assertTrue(ProjectionCopy.choices(directory).isEmpty());
            source = writer.finish();
        }
        Files.writeString(directory.resolve("other.avi"), "unsupported");
        assertEquals(List.of(source), ProjectionCopy.choices(directory));
        byte[] original = Files.readAllBytes(source);
        var movie = ProjectionCopy.convert(source);
        assertEquals(60, movie.fps());
        byte[][] images = movie.frames();
        assertEquals(Video.FPS, images.length);
        for (int i = 0; i < images.length; i++) {
            Color c = new Color(Video.read(images[i]).getRGB(100, 100));
            assertTrue((i < 30 ? c.getRed() : c.getBlue()) > 240);
        }
        assertArrayEquals(original, Files.readAllBytes(source));
        original[132] = 24;
        Files.write(source, original);
        var legacy = ProjectionCopy.convert(source);
        assertEquals(24, legacy.fps());
        assertEquals(60, legacy.frames().length);
        original[216] ^= 1;
        Files.write(source, original);
        assertThrows(IOException.class, () -> ProjectionCopy.convert(source));
    }

    private static byte[] frame(Color color) throws Exception {
        var source = new BufferedImage(MjpegAvi.WIDTH, MjpegAvi.HEIGHT, BufferedImage.TYPE_INT_RGB);
        var g = source.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, source.getWidth(), source.getHeight());
        g.dispose();
        var out = new ByteArrayOutputStream();
        ImageIO.write(source, "JPEG", out);
        return out.toByteArray();
    }
}
