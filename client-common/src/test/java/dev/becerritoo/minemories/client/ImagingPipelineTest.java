package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.MapPaletteCodec;
import dev.becerritoo.minemories.common.Optics;
import dev.becerritoo.minemories.common.PhotoProfile;
import dev.becerritoo.minemories.common.PhotoResize;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** 仅使用合成色块、灰阶与线对，不依赖玩家照片。 */
class ImagingPipelineTest {
    private static PhotoData source(int w, int h, PhotoProfile profile) throws Exception {
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int color = y < h / 2 ? (x < w / 2 ? 0xd53030 : 0x34bc32)
                    : (x < w / 2 ? 0x2948dc : 0xe6c637);
            if (y < h / 8 || y >= 7 * h / 8) color = (x * 255 / (w - 1)) * 0x010101;
            if (Math.abs(y - h / 2) < h / 10) {
                int period = 1 << (x * 5 / w);
                color = (x / period % 2 == 0) ? 0x101010 : 0xf0f0f0;
            }
            image.setRGB(x, y, color);
        }
        var bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", bytes));
        return new PhotoData(bytes.toByteArray(), w, h, 1, profile.captureToken("chart"));
    }

    @Test void opticalSamplingPrecedesProofReductionInBothOrientations() throws Exception {
        for (int mm : new int[]{28, 100}) {
            var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false,
                    Optics.dial(mm, Optics.Mode.AUTO, 2, 2, 0));
            var data = source(mm == 28 ? 3840 : 720, mm == 28 ? 720 : 3840, profile);
            var proof = PhotoLab.proof(data);
            var export = ImageIO.read(new ByteArrayInputStream(PhotoLab.develop(data, profile).pngBytes()));
            var b = proof.render(profile);
            int w = b.getWidth(), h = b.getHeight();
            var reference = PhotoResize.rgb(export, w, h);
            assertArrayEquals(reference.getRGB(0, 0, w, h, null, 0, w), b.getRGB(0, 0, w, h, null, 0, w));
            var a = proof.original();
            var original = PhotoResize.rgb(ImageIO.read(new ByteArrayInputStream(data.pngBytes())), w, h);
            assertArrayEquals(original.getRGB(0, 0, w, h, null, 0, w), a.getRGB(0, 0, w, h, null, 0, w));
        }
    }

    @Test void equalExposureKeepsMidtonesWhileHighIsoAddsShadowNoise() throws Exception {
        var base = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false,
                Optics.dial(35, Optics.Mode.M, 2, 2, 0));
        var high = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false,
                Optics.dial(35, Optics.Mode.M, 4, 6, 6));
        assertEquals(base.exposureGain(0), high.exposureGain(0));
        var data = source(640, 360, base);
        var low = ImageIO.read(new ByteArrayInputStream(PhotoLab.develop(data, base).pngBytes()));
        var noisy = ImageIO.read(new ByteArrayInputStream(PhotoLab.develop(data, high).pngBytes()));
        long delta = 0, error = 0;
        for (int y = 60; y < 140; y++) for (int x = 40; x < 300; x++) {
            int difference = (noisy.getRGB(x, y) & 255) - (low.getRGB(x, y) & 255);
            delta += difference;
            error += Math.abs(difference);
        }
        int samples = 80 * 260;
        assertTrue(Math.abs(delta) < samples);
        assertTrue(error > samples * 2L);
    }

    @Test void exportAndMapKeepChartOrientationAndFeedPaper() throws Exception {
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, true,
                Optics.dial(28, Optics.Mode.M, 2, 2, 0));
        var data = source(3840, 2160, profile);
        var directory = Files.createDirectories(Path.of("build", "verification", "photos"));
        Files.write(directory.resolve("01-source.png"), data.pngBytes());
        var proof = PhotoLab.proof(data);
        assertTrue(ImageIO.write(proof.render(profile), "png", directory.resolve("02-proof.png").toFile()));
        var export = PhotoLab.develop(data, profile);
        assertEquals(3840, export.width());
        assertEquals(2160, export.height());
        Files.write(directory.resolve("03-export.png"), export.pngBytes());
        var upload = ImageEncoder.prepare(export, new ImageEncoder.Limits(512000, 204800, 1920, 1080, .95f));
        assertEquals(1920, upload.width());
        assertEquals(1080, upload.height());
        Files.write(directory.resolve("04-upload.jpg"), upload.bytes());
        var map = new BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB);
        byte[] pixels = upload.instaxPixels();
        for (int i = 0; i < pixels.length; i++) map.setRGB(i % 128, i / 128, MapPaletteCodec.rgb(pixels[i]));
        assertTrue(ImageIO.write(map, "png", directory.resolve("05-map.png").toFile()));
        assertTrue((map.getRGB(32, 30) >> 16 & 255) > 140);
        assertTrue((map.getRGB(96, 30) >> 8 & 255) > 120);
        assertTrue((map.getRGB(32, 86) & 255) > 130);
        assertTrue(MapPaletteCodec.validMural(upload.muralPixels()));
    }
}
