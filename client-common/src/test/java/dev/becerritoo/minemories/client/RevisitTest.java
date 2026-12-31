package dev.becerritoo.minemories.client;

import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class RevisitTest {
    static byte[] image(int color) throws Exception {
        var image = new BufferedImage(4, 2, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 4; x++) for (int y = 0; y < 2; y++) image.setRGB(x, y, color);
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    @Test void largeReferenceUsesBoundedOverlayWithoutChangingOriginal(@TempDir Path dir) throws Exception {
        var pose = new Revisit.Pose(0, 0, 0, 179, 0, 35);
        for (int w : new int[]{3840, 2160}) {
            int h = w == 3840 ? 2160 : 3840;
            var src = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            src.setRGB(0, 0, 0x27aeb0);
            var bytes = new ByteArrayOutputStream();
            ImageIO.write(src, "png", bytes);
            var mark = new Revisit.Mark(dir.resolve("large.mira"), pose);
            Revisit.save(mark, bytes.toByteArray());
            var preview = Revisit.overlay(mark.file());
            assertEquals(pose, preview.pose());
            assertEquals(0xff27aeb0, preview.image().getRGB(0, 0));
            assertEquals(1280, Math.max(preview.image().getWidth(), preview.image().getHeight()));
            assertArrayEquals(bytes.toByteArray(), Revisit.read(mark.file()).png());
        }
    }

    @Test void revisitAndBlend(@TempDir Path dir) throws Exception {
        var pose = new Revisit.Pose(1, 2, 3, 179, 0, 35);
        var mark = new Revisit.Mark(dir.resolve("test.mira"), pose);
        Revisit.save(mark, image(0xff0000));
        var ref = Revisit.read(mark.file());
        assertEquals(pose, ref.pose());
        var current = new PhotoData(image(255), 4, 2, 12, "token");
        var split = Revisit.compose(ref, current, false);
        var photo = ImageIO.read(new ByteArrayInputStream(split.pngBytes()));
        assertEquals(0xffff0000, photo.getRGB(1, 0));
        assertEquals(0xff0000ff, photo.getRGB(2, 0));
        var mix = Revisit.compose(ref, current, true);
        assertEquals("token", mix.cameraCaptureToken());
        assertEquals(0xffba00ba, ImageIO.read(new ByteArrayInputStream(mix.pngBytes())).getRGB(2, 0));
        Files.write(mark.file(), new byte[]{1});
        assertThrows(IOException.class, () -> Revisit.read(mark.file()));
    }
}
