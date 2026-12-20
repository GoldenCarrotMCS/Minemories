package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.PhotoProfile;
import dev.becerritoo.minemories.common.Optics;
import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.common.FilmStock;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PhotoLabTest {
    @Test void dialUsesConfirmedSceneTimerAndFilmSensitivity() {
        var state = new Protocol.DialState(Protocol.Scene.PORTRAIT, 10);
        var film = FilmStock.PORTRAIT;
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false,
                film.dial(85, Optics.Mode.A, 0, 2, 0), film);
        assertEquals("人像", Viewfinder.dialValue(Protocol.Dial.SCENE, profile, state));
        assertEquals("10 秒", Viewfinder.dialValue(Protocol.Dial.TIMER, profile, state));
        assertEquals("ISO 400 固定", Viewfinder.dialValue(Protocol.Dial.ISO, profile, state));
        assertEquals("F2", Viewfinder.dialValue(Protocol.Dial.APERTURE, profile, state));
    }

    @Test void telephotoMetersTheEntireProjectedImageIncludingTheEdges() {
        int[] pixels = new int[160 * 96];
        pixels[0] = 0xffffffff;
        var lens = Optics.dial(200, Optics.Mode.AUTO, 2, 2, 0);
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false, lens);
        var full = ViewfinderMeter.measure(pixels, profile);
        assertEquals(160 * 96 - 1, full.bins()[0]);
        assertEquals(1, full.bins()[31]);
        assertTrue(full.highlights()[0]);
    }

    @Test void telephotoKeepsNativeResolutionForProofAndExport() throws Exception {
        var image = new BufferedImage(170, 136, BufferedImage.TYPE_INT_RGB);
        image.setRGB(85, 68, 0xff884422);
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false,
                Optics.dial(85, Optics.Mode.AUTO, 2, 2, 0));
        var source = new PhotoData(out.toByteArray(), 170, 136, 1L, profile.captureToken("nonce"));
        assertEquals(170, PhotoLab.proof(source).getWidth());
        var developed = PhotoLab.develop(source, profile);
        assertEquals(170, developed.width());
        assertEquals(136, developed.height());
        var result = ImageIO.read(new ByteArrayInputStream(developed.pngBytes()));
        assertEquals(0xff884422, result.getRGB(85, 68));
    }

    @Test void developFromOriginalWithoutChangingSession() throws Exception {
        var image = new BufferedImage(640, 320, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(1, 1, 0xffccaabb);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        var original = new PhotoData(bytes.toByteArray(), 640, 320, 123L, "session");
        assertEquals(480, PhotoLab.proof(original).getWidth());
        var result = PhotoLab.develop(original, new PhotoProfile(PhotoProfile.Lens.SILVER, 0, 0, 0, false));
        assertEquals("session", result.cameraCaptureToken());
        assertEquals(123L, result.capturedAtEpochMillis());
        BufferedImage developed = ImageIO.read(new ByteArrayInputStream(result.pngBytes()));
        assertEquals(640, developed.getWidth());
        int pixel = developed.getRGB(1, 1);
        assertEquals((pixel >> 16) & 255, pixel & 255);
        assertArrayEquals(bytes.toByteArray(), original.pngBytes());
        assertSame(original, PhotoLab.develop(original, PhotoProfile.CLEAR));
    }

    @Test void viewfinderTintUsesSharedWhiteBalanceGains() {
        var warm = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 1, 0, false,
                Optics.STANDARD, FilmStock.INSTANT,
                new dev.becerritoo.minemories.common.CaptureSettings(
                        dev.becerritoo.minemories.common.CaptureSettings.Meter.OFF, 6500,
                        dev.becerritoo.minemories.common.CaptureSettings.Focus.AFC, 0));
        var cool = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, -1, 0, false,
                Optics.STANDARD, FilmStock.INSTANT,
                new dev.becerritoo.minemories.common.CaptureSettings(
                        dev.becerritoo.minemories.common.CaptureSettings.Meter.OFF, 4500,
                        dev.becerritoo.minemories.common.CaptureSettings.Focus.AFC, 0));
        var warmTint = Viewfinder.previewTint(warm, 0);
        var coolTint = Viewfinder.previewTint(cool, 0);
        assertEquals(0xff9b38, warmTint.balanceColor());
        assertEquals(0x38b8ff, coolTint.balanceColor());
        assertTrue(warmTint.balanceAlpha() > 0);
        assertTrue(coolTint.balanceAlpha() > 0);
    }

    @Test void meterPreviewUsesTheProductionPreviewPathForExposure() {
        int[] pixels = new int[160 * 96];
        java.util.Arrays.fill(pixels, 0xc0c0c0);
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 2, 0, 0, false);
        var sample = ViewfinderMeter.measure(pixels, profile);
        assertTrue(sample.bins()[31] > 0);
        assertTrue(sample.clipped() > 0);
    }

    @Test void staleMeterCallbacksCannotRestoreExitedPreviewState() {
        var status = new Protocol.CameraStatus(PhotoProfile.CLEAR, 1, 1, 1);
        assertTrue(ViewfinderMeter.acceptsSample(4, 4, true, status, status));
        assertFalse(ViewfinderMeter.acceptsSample(3, 4, true, status, status));
        assertFalse(ViewfinderMeter.acceptsSample(4, 4, false, status, status));
        assertFalse(ViewfinderMeter.acceptsSample(4, 4, true, status,
                new Protocol.CameraStatus(PhotoProfile.CLEAR, 1, 1, 1)));
    }
}
