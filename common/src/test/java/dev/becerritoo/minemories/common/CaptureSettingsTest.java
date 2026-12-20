package dev.becerritoo.minemories.common;

import java.awt.image.BufferedImage;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CaptureSettingsTest {
    private PhotoProfile profile(Optics.Mode mode, CaptureSettings.Meter meter, int kelvin) {
        return new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false, new Optics(200, mode, 2, 2, 0),
                FilmStock.INSTANT, new CaptureSettings(meter, kelvin, CaptureSettings.Focus.MF, 20));
    }

    @Test void displayStateIsIndependentOfTheNonceAndRejectsBadPackets() throws Exception {
        var p = new PhotoProfile(PhotoProfile.Lens.POLAR, 1, 0, 1, true,
                FilmStock.MONO.dial(200, Optics.Mode.AUTO, 2, 2, 0), FilmStock.MONO,
                new CaptureSettings(CaptureSettings.Meter.CENTER, 3500, CaptureSettings.Focus.AFS, 73));
        var status = new Protocol.CameraStatus(p, 14, 98, 100);
        byte[] data = Protocol.encodeStatus(status);
        assertEquals(status, Protocol.decodeStatus(data));
        assertThrows(Protocol.ProtocolException.class, () -> Protocol.decodeStatus(Arrays.copyOf(data, data.length - 1)));
        assertThrows(Protocol.ProtocolException.class, () -> Protocol.decodeCameraTrigger(data));
        assertThrows(IllegalArgumentException.class, () -> new Protocol.CameraStatus(p, 0, 101, 100));
        assertEquals(p, PhotoProfile.fromToken(p.captureToken("nonce")));
        assertEquals(200, Protocol.viewfinderMm(Protocol.viewfinder(200)));
        assertEquals(PhotoProfile.CLEAR, PhotoProfile.fromToken(p.captureToken("nonce").replace("3500", "10001")));
    }

    @Test void centerAndSpotFavorSubjectAndManualIgnoresMeter() {
        var frame = new BufferedImage(60, 60, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 60; y++) for (int x = 0; x < 60; x++)
            frame.setRGB(x, y, x >= 20 && x < 40 && y >= 20 && y < 40 ? 0x404040 : 0xb0b0b0);
        var matrix = profile(Optics.Mode.AUTO, CaptureSettings.Meter.MATRIX, 5500);
        var center = profile(Optics.Mode.AUTO, CaptureSettings.Meter.CENTER, 5500);
        var spot = profile(Optics.Mode.AUTO, CaptureSettings.Meter.SPOT, 5500);
        assertTrue(matrix.settings().correction(frame) < center.settings().correction(frame));
        assertTrue(center.settings().correction(frame) < spot.settings().correction(frame));
        profile(Optics.Mode.M, CaptureSettings.Meter.SPOT, 5500).develop(frame);
        assertEquals(0x404040, frame.getRGB(30, 30) & 0xffffff);
        spot.develop(frame);
        assertTrue((frame.getRGB(30, 30) & 255) > 64);
        profile(Optics.Mode.M, CaptureSettings.Meter.OFF, 8000).develop(frame);
        int rgb = frame.getRGB(30, 30);
        assertTrue((rgb >> 16 & 255) > (rgb & 255));
    }

    @Test void linearMeterAndThumbnailUseSceneWhiteBeforeDisplayCompression() {
        short[] pixels = new short[16 * 3];
        Arrays.fill(pixels, 0, 3, (short) 35392);
        var raw = new LinearRgb(4, 4, 12288, pixels);
        var meter = profile(Optics.Mode.AUTO, CaptureSettings.Meter.MATRIX, 5500).settings();
        assertEquals(0, meter.correction(raw, .5, .5), .001);
        var reduced = raw.reduce(1, 1);
        assertEquals(12288, reduced.unity());
        assertEquals(2212, reduced.sample(0, 0));
        assertEquals(0xff767676, PhotoProfile.CLEAR.developLinear(reduced, 0).getRGB(0, 0));
    }

    @Test void manualFocusOverridesCenterAndKeepsAlpha() {
        var frame = new BufferedImage(15, 15, BufferedImage.TYPE_INT_ARGB);
        var p = profile(Optics.Mode.A, CaptureSettings.Meter.OFF, 5500);
        double[] depth = new double[225];
        Arrays.fill(depth, 15);
        depth[16] = 2;
        frame.setRGB(1, 1, 0xffffffff);
        frame.setRGB(7, 7, 0xffffffff);
        p.optics().focus(frame, depth, p.settings());
        assertEquals(0xffffffff, frame.getRGB(1, 1));
        assertEquals(255, frame.getRGB(7, 7) >>> 24);
        assertTrue((frame.getRGB(7, 7) & 255) < 255);
    }
}
