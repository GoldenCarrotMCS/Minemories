package dev.becerritoo.minemories.common;

import java.awt.image.BufferedImage;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PhotoProfileTest {
    @Test void profileSurvivesTriggerAndRequestWithoutChangingLegacyTokens() throws Exception {
        var profile = new PhotoProfile(PhotoProfile.Lens.AMBER, -1, 2, 1, true);
        var trigger = new Protocol.CameraTrigger(profile.captureToken("random"), 22, 3);
        String token = Protocol.decodeCameraTrigger(Protocol.encodeCameraTrigger(trigger)).captureToken();
        assertEquals(token, Protocol.decodeRequest(Protocol.encodeCameraRequest(4, token, false)).captureToken());
        assertEquals(profile, PhotoProfile.fromToken(token));
        assertEquals("old", PhotoProfile.CLEAR.captureToken("old"));
        assertEquals(PhotoProfile.CLEAR, PhotoProfile.fromToken("old"));
        assertEquals(PhotoProfile.CLEAR, PhotoProfile.fromToken("lab1.AMBER.99.0.0.0.random"));
    }

    @Test void neutralExposureAndFilters() {
        assertEquals(0x804020, develop(PhotoProfile.CLEAR, 0x804020));
        assertTrue(develop(new PhotoProfile(PhotoProfile.Lens.CLEAR, 2, 0, 0, false), 0x808080) > 0xaaaaaa);
        int mono = develop(new PhotoProfile(PhotoProfile.Lens.SILVER, 0, 0, 0, false), 0x804020);
        assertEquals((mono & 255) * 0x010101, mono);
        var retro = new PhotoProfile(PhotoProfile.Lens.FADE, 0, 0, 2, true);
        assertEquals(develop(retro, 0x606060), develop(retro, 0x606060));
        assertTrue(develop(retro, 0x606060) < develop(new PhotoProfile(PhotoProfile.Lens.FADE, 0, 0, 2, false), 0x606060));
    }

    @Test void filmLocksSensitivityAndSurvivesTheCameraProtocol() throws Exception {
        var colors = new java.util.HashSet<Integer>();
        for (FilmStock stock : FilmStock.values()) {
            var optics = stock.dial(85, Optics.Mode.AUTO, 1, 4, 6);
            assertEquals(stock.iso, optics.iso());
            assertEquals(0, optics.stops());
            var look = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false, optics, stock);
            var trigger = new Protocol.CameraTrigger(look.captureToken("nonce"), 30, 5);
            assertEquals(look, PhotoProfile.fromToken(Protocol.decodeCameraTrigger(Protocol.encodeCameraTrigger(trigger)).captureToken()));
            int rgb = develop(look, 0x904b31);
            if (stock == FilmStock.MONO) assertEquals((rgb & 255) * 0x010101, rgb);
            colors.add(rgb);
        }
        assertEquals(4, colors.size());
    }

    @Test void exposureAndWhiteBalanceHelpersMatchLockedProfile() {
        var optics = new Optics(85, Optics.Mode.M, 3, 4, 2);
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 1, 1, 0, false,
                optics, FilmStock.INSTANT, new CaptureSettings(CaptureSettings.Meter.MATRIX, 6500,
                CaptureSettings.Focus.MF, 40));
        assertEquals(1.0 / 2 + optics.stops(), profile.exposureStops(2.0));
        assertTrue(profile.whiteBalanceRed() > 1);
        assertTrue(profile.whiteBalanceBlue() < 1);
    }

    @Test void lowCostPreviewUsesTheSameExposureAndWhiteBalanceAsDevelopment() {
        var optics = new Optics(85, Optics.Mode.M, 3, 4, 2);
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 1, 2, true,
                optics, FilmStock.INSTANT, new CaptureSettings(CaptureSettings.Meter.OFF, 6500,
                CaptureSettings.Focus.MF, 40));
        var image = new BufferedImage(3, 3, BufferedImage.TYPE_INT_RGB);
        image.setRGB(1, 1, 0x808080);
        profile.developPreview(image, 0);
        int pixel = image.getRGB(1, 1);
        assertTrue(((pixel >> 16) & 255) > (pixel & 255));
        assertTrue(((pixel >> 16) & 255) < 255);
    }

    @Test void previewLeavesFinishingEffectsToTheCapturePath() {
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 2, true,
                new Optics(200, Optics.Mode.M, 2, 2, 0));
        var preview = new BufferedImage(9, 9, BufferedImage.TYPE_INT_RGB);
        var capture = new BufferedImage(9, 9, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 9; y++) for (int x = 0; x < 9; x++) {
            preview.setRGB(x, y, 0x808080);
            capture.setRGB(x, y, 0x808080);
        }
        profile.developPreview(preview, 0);
        profile.developCapture(capture);
        assertNotEquals(preview.getRGB(0, 0), capture.getRGB(0, 0));
    }

    private int develop(PhotoProfile profile, int rgb) {
        var image = new BufferedImage(9, 9, BufferedImage.TYPE_INT_RGB);
        image.setRGB(1, 1, rgb);
        profile.develop(image);
        return image.getRGB(1, 1) & 0xffffff;
    }
}
