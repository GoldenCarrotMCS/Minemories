package dev.becerritoo.minemories.common;

import java.awt.image.BufferedImage;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SensorResponseTest {
    private static final Optics HIGH_ISO = new Optics(35, Optics.Mode.M, 4, 6, 6);

    @Test void neutralRoundTripAndBoostedHighlightStepsKeepTheirOrder() {
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 2, 0, 0, false);
        var image = new BufferedImage(256, 1, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 256; x++) {
            assertEquals(x, Math.round(SensorResponse.display(SensorResponse.linear(x))));
            image.setRGB(x, 0, x * 0x010101);
        }
        profile.developCapture(image, 0);
        int previous = -1;
        for (int x = 0; x < 256; x++) {
            int code = image.getRGB(x, 0) & 255;
            assertTrue(code >= previous);
            previous = code;
        }
        assertEquals(255, previous);
        assertTrue((image.getRGB(192, 0) & 255) < (image.getRGB(220, 0) & 255));
        assertTrue((image.getRGB(220, 0) & 255) < 255);
    }

    @Test void brightColorsRetainLinearRatiosAndBothNegativesUseTheSameWhiteBalance() {
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 2, 1, 0, false, Optics.STANDARD,
                FilmStock.INSTANT, new CaptureSettings(CaptureSettings.Meter.OFF, 6500, CaptureSettings.Focus.AFC, 0));
        var png = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        png.setRGB(0, 0, 0xe09070);
        profile.developCapture(png, 0);
        short[] values = new short[3];
        for (int c = 0; c < 3; c++)
            values[c] = (short) Math.round(65535 * SensorResponse.linear(0xe09070 >> (16 - 8 * c)));
        var film = profile.developLinear(new LinearRgb(1, 1, 65535, values), 0);
        int rgb = png.getRGB(0, 0);
        for (int shift : new int[]{0, 8, 16})
            assertEquals(rgb >> shift & 255, film.getRGB(0, 0) >> shift & 255, 1);
        assertEquals(SensorResponse.linear(0x90) / (SensorResponse.linear(0xe0) * profile.whiteBalanceRed()),
                SensorResponse.linear(rgb >> 8) / SensorResponse.linear(rgb >> 16), .01);
    }

    @Test void registeredSamplesReduceHighIsoShadowNoiseWithoutRemovingGrain() {
        var high = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false, HIGH_ISO);
        var grain = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 2, false);
        var film = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false,
                FilmStock.MONO.dial(35, Optics.Mode.AUTO, 2, 2, 0), FilmStock.MONO);
        var raw = new LinearRgb(128, 64, 65535, new short[128 * 64 * 3]);
        byte[] counts = new byte[128 * 64];
        Arrays.fill(counts, (byte) 4);
        Arrays.fill(raw.pixels(), (short) 1000);
        assertEquals(0, variance(PhotoProfile.CLEAR.developLinear(raw, 0)));
        var noisy = high.developLinear(raw, 0);
        var stacked = high.developLinear(raw, 0, FilmProcess.NORMAL, counts);
        double ratio = variance(stacked) / variance(noisy);
        assertTrue(ratio > .20 && ratio < .30);
        for (var look : new PhotoProfile[]{grain, film}) {
            var single = look.developLinear(raw, 0);
            assertTrue(variance(single) > 0);
            assertArrayEquals(pixels(single), pixels(look.developLinear(raw, 0, FilmProcess.NORMAL, counts)));
        }
        Arrays.fill(counts, (byte) 1);
        assertArrayEquals(pixels(noisy), pixels(high.developLinear(raw, 0, FilmProcess.NORMAL, counts)));
        var silver = new PhotoProfile(PhotoProfile.Lens.SILVER, 0, 0, 0, false, HIGH_ISO);
        for (int rgb : pixels(silver.developLinear(raw, 0))) assertEquals((rgb & 255) * 0x010101, rgb & 0xffffff);
        Arrays.fill(raw.pixels(), (short) 40000);
        assertTrue(variance(noisy) > 4 * variance(high.developLinear(raw, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> high.developLinear(raw, 0, FilmProcess.NORMAL, new byte[1]));
    }

    private static int[] pixels(BufferedImage image) {
        return image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
    }

    private static double variance(BufferedImage image) {
        int[] rgb = pixels(image);
        double sum = 0, squares = 0;
        for (int color : rgb) {
            double green = color >> 8 & 255;
            sum += green;
            squares += green * green;
        }
        return squares / rgb.length - Math.pow(sum / rgb.length, 2);
    }
}
