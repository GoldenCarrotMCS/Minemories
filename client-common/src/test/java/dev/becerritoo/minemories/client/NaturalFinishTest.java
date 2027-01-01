package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Optics;
import dev.becerritoo.minemories.common.PhotoProfile;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class NaturalFinishTest {
    private static final PhotoProfile MANUAL = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false,
            Optics.dial(35, Optics.Mode.M, 2, 2, 0));
    private static final Path OUTPUT = Path.of("build", "verification", "photos");

    private static BufferedImage gray(int... values) {
        var image = new BufferedImage(values.length, 1, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < values.length; x++) image.setRGB(x, 0, 0x010101 * values[x]);
        return image;
    }

    @Test void automaticTonePreservesEndpointsGrayOrderAndNightDetail() {
        var ramp = gray(java.util.stream.IntStream.range(0, 256).toArray());
        NaturalFinish.apply(ramp, PhotoProfile.CLEAR);
        int previous = 0;
        for (int x = 0; x < 256; x++) {
            int rgb = ramp.getRGB(x, 0), level = rgb & 255;
            assertEquals(0x010101 * level, rgb & 0xffffff);
            assertTrue(level >= previous);
            previous = level;
        }
        assertEquals(0, ramp.getRGB(0, 0) & 255);
        assertEquals(255, previous);
        var dark = gray(0, 16, 32, 48, 64);
        NaturalFinish.apply(dark, PhotoProfile.CLEAR);
        assertTrue((dark.getRGB(2, 0) & 255) > 32);
    }

    @Test void detailSteepensSoftEdgesButPreservesIsolatedHighlightsAndFineLines() {
        var edge = gray(48, 48, 68, 184, 204, 204);
        NaturalFinish.apply(edge, MANUAL);
        int left = edge.getRGB(2, 0) & 255, right = edge.getRGB(3, 0) & 255;
        assertTrue(left >= 48 && left < 68 && right > 184 && right <= 204);
        var lines = gray(0, 255, 0, 255, 0, 0, 128, 127, 128, 127, 128);
        int[] before = lines.getRGB(0, 0, 11, 1, null, 0, 11);
        NaturalFinish.apply(lines, MANUAL);
        assertArrayEquals(before, lines.getRGB(0, 0, 11, 1, null, 0, 11));
    }

    @Test void automaticColorProtectsSaturatedLightsAndHonorsManualAndFilteredTones() {
        var image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        for (var profile : new PhotoProfile[]{MANUAL, new PhotoProfile(PhotoProfile.Lens.AMBER, 0, 0, 0, false)}) {
            image.setRGB(0, 0, 0x91807060);
            NaturalFinish.apply(image, profile);
            assertEquals(0x91807060, image.getRGB(0, 0));
        }
        NaturalFinish.apply(image, PhotoProfile.CLEAR);
        int rgb = image.getRGB(0, 0);
        assertTrue((rgb >> 16 & 255) - (rgb & 255) > 32);
        assertEquals(0x91, rgb >>> 24);
        image.setRGB(0, 0, 0xffff3000);
        NaturalFinish.apply(image, PhotoProfile.CLEAR);
        assertEquals(0xffff3000, image.getRGB(0, 0));
    }

    @Test void cameraOutputMatchesNativeRgbaAndFeedsUploadWithoutChangingRawOrF2() throws Exception {
        var image = landscape();
        int w = image.getWidth(), h = image.getHeight();
        var bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", bytes));
        var source = new PhotoData(bytes.toByteArray(), w, h, 1, "chart");
        var f2 = new PhotoData(source.pngBytes(), w, h, 1);
        assertSame(f2, PhotoLab.capture(f2, true));
        assertSame(source, PhotoLab.capture(source, false));
        var export = PhotoLab.capture(source, true);
        assertArrayEquals(bytes.toByteArray(), source.pngBytes());
        var output = ImageIO.read(new ByteArrayInputStream(export.pngBytes()));
        var rgba = ByteBuffer.allocateDirect(w * h * 4);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++)
            rgba.putInt(Integer.rotateLeft(image.getRGB(x, y), 8));
        rgba.flip();
        NaturalFinish.applyRgba(rgba, w, h);
        int changed = 0;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            assertEquals(output.getRGB(x, y), Integer.rotateRight(rgba.getInt(), 8));
            if (image.getRGB(x, y) != output.getRGB(x, y)) changed++;
        }
        assertTrue(changed > w * h / 2);
        var upload = ImageEncoder.prepare(export, new ImageEncoder.Limits(512000, 204800, 1920, 1080, .95f));
        assertEquals(w, upload.width());
        assertEquals(h, upload.height());
        assertTrue(upload.bytes().length <= 512000);
        assertEquals(128 * 128, upload.instaxPixels().length);
        Files.createDirectories(OUTPUT);
        Files.write(OUTPUT.resolve("08-before.png"), source.pngBytes());
        Files.write(OUTPUT.resolve("09-after.png"), export.pngBytes());
    }

    @Test void nativeCropPreservesSinglePixelWindowDetailThatHdCannotResolve() throws Exception {
        var full = PhotoCrop.fit(Shot.Format.WIDE, 3200, 1440, 1L << 30);
        var hd = PhotoCrop.fit(Shot.Format.WIDE, 3200, 1440, 160L << 20);
        var src = ByteBuffer.allocate(3200 * 1440 * 4);
        var scene = landscape();
        int w = 480, h = 272;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int rgb = scene.getRGB(320 + x, 128 + y);
            if (y >= h - 32) rgb = ((x / (1 + x / 120)) % 2 == 0) ? 0xff363c50 : 0xffffdf9c;
            src.putInt(((y + 584) * 3200 + 1360 + x) * 4, Integer.rotateLeft(rgb, 8));
        }
        var pair = new BufferedImage(w * 2, h, BufferedImage.TYPE_INT_RGB);
        var g = pair.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        try {
            for (var crop : new PhotoCrop[]{hd, full}) {
                var pixels = ByteBuffer.allocate(crop.width() * crop.height() * 4);
                crop.copy(src, 3200, pixels);
                int cw = w * crop.width() / 2560, ch = h * crop.height() / 1440;
                var tile = new BufferedImage(cw, ch, BufferedImage.TYPE_INT_RGB);
                for (int y = 0; y < ch; y++) for (int x = 0; x < cw; x++) {
                    int pos = (y + (crop.height() - ch) / 2) * crop.width() + x + (crop.width() - cw) / 2;
                    tile.setRGB(x, y, pixels.getInt(pos * 4) >>> 8);
                }
                g.drawImage(tile, crop == hd ? 0 : w, 0, w, h, null);
            }
        } finally { g.dispose(); }
        int losses = 0;
        for (int x = 0; x < 120; x++) {
            int original = src.getInt(((h - 1 + 584) * 3200 + 1360 + x) * 4) >>> 8;
            assertEquals(original, pair.getRGB(w + x, h - 1) & 0xffffff);
            if ((pair.getRGB(x, h - 1) & 0xffffff) != original) losses++;
        }
        assertTrue(losses > 60);
        Files.createDirectories(OUTPUT);
        assertTrue(ImageIO.write(pair, "png", OUTPUT.resolve("10-mobile.png").toFile()));
    }

    // 合成低反差黄昏场景：渐变天空、层叠远景、屋瓦、逆光细线和水面反射。
    private static BufferedImage landscape() {
        var image = new BufferedImage(960, 540, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        var random = new Random(71);
        try {
            g.setPaint(new GradientPaint(0, 0, new Color(0x526685), 0, 270, new Color(0xffbd78)));
            g.fillRect(0, 0, 960, 540);
            for (int r = 158; r > 40; r -= 3) {
                g.setColor(new Color(255, 193, 101, 5));
                g.fillOval(348 - r, 190 - r, r * 2, r * 2);
            }
            g.setColor(new Color(0xfff2bb));
            g.fillRect(310, 152, 76, 76);
            for (int i = 0; i < 46; i++) {
                g.setColor(new Color(255, 211, 165, 55));
                g.fillRect(random.nextInt(960), 48 + random.nextInt(140), 10 + random.nextInt(120), 2 + random.nextInt(6));
            }
            for (int layer = 0; layer < 3; layer++) {
                g.setColor(new Color(new int[]{0xbe8880, 0x8e7180, 0x585676}[layer]));
                for (int x = 0; x < 960; x += 6) {
                    int y = 185 + layer * 52 + (int) (56 * Math.sin(x * .009 + layer - 1)
                            + 26 * Math.sin(x * .023 + layer * 4)) + random.nextInt(8);
                    g.fillRect(x, y, 6, 370 - y);
                }
            }
            for (int x = 0; x < 960; x += 6) {
                int height = (int) (16 + 88 * Math.pow(Math.abs(x - 360) / 600.0, 1.4));
                tree(g, x, 363, height + random.nextInt(35), 0x414665);
            }
            for (int x : new int[]{34, 96, 151, 508, 561, 794, 841, 915})
                tree(g, x, 372, 130 + random.nextInt(155), 0x283449);
            g.setColor(new Color(0x493846));
            g.fillRect(588, 274, 150, 94);
            for (int y = 282; y < 366; y += 6) {
                g.setColor(new Color(0x865246));
                g.fillRect(588, y, 149, 3);
            }
            g.setColor(new Color(0x372e3a));
            g.fillRect(695, 202, 16, 55);
            for (int j = 0; j < 15; j++) {
                g.setColor(new Color(j % 2 == 0 ? 0x37354a : 0x44394a));
                g.fillRect(640 - 5 * j, 220 + 4 * j, 46 + 10 * j, 5);
            }
            for (int x : new int[]{601, 650, 697}) for (int y : new int[]{300, 318}) {
                g.setColor(new Color(0xffbe62));
                g.fillRect(x, y, 10, 16);
                g.fillRect(x + 12, y, 10, 16);
            }
            g.setColor(new Color(0x263043));
            g.fillRect(0, 360, 960, 12);
            for (int i = 0; i < 14; i++) g.fillRect(450 + 25 * i, 342, 3, 22);
            g.fillRect(450, 345, 328, 2);
            for (int y = 372; y < 540; y++) {
                int shift = random.nextInt(1 + (y - 370) / 8);
                g.drawImage(image, -shift, y, 960 - shift, y + 1, 0, 742 - y, 960, 743 - y, null);
            }
            g.setColor(new Color(28, 48, 89, 105));
            g.fillRect(0, 372, 960, 168);
            for (int i = 0; i < 600; i++) {
                int x = random.nextInt(960);
                g.setColor(new Color(255, 203, 135, Math.abs(x - 340) < 60 ? 148 : 42));
                g.fillRect(x, 378 + random.nextInt(162), 2 + random.nextInt(25), 1);
            }
            g.setColor(new Color(163, 154, 163, 60));
            g.fillRect(0, 0, 960, 540);
        } finally { g.dispose(); }
        return image;
    }

    private static void tree(Graphics2D g, int x, int y, int h, int rgb) {
        g.setColor(new Color(rgb));
        g.fillRect(x - 2, y - h, 5, h);
        for (int j = 1; j < 18; j++) {
            int radius = Math.max(1, (j + j % 4) * h / 88);
            g.fillRect(x - radius, y - h + j * h / 22, radius * 2, h / 22 + 1);
        }
    }
}
