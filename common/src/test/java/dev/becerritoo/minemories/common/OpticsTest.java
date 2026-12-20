package dev.becerritoo.minemories.common;

import java.awt.image.BufferedImage;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OpticsTest {
    @Test void studioLensesKeepFocalLengthsWithoutCroppingOutsideTheFrame() {
        for (int mm : new int[]{24, 28, 35, 40, 55, 70, 100, 200}) {
            var lens = Optics.dial(mm, Optics.Mode.AUTO, 2, 2, 0);
            assertEquals(mm, Protocol.viewfinderMm(Protocol.viewfinder(mm)));
            assertEquals(Math.tan(Math.toRadians(35)) / lens.zoom(),
                    Math.tan(Math.toRadians(Optics.fieldOfView(70, mm) / 2)), 1e-6);
            var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false, lens);
            assertEquals(profile, PhotoProfile.fromToken(profile.captureToken("test")));
        }
    }

    @Test void priorityModesBalanceLightUntilTheOtherDialHitsItsLimit() {
        assertEquals(0, Optics.dial(50, Optics.Mode.A, 1, 2, 1).stops());
        assertEquals(0, Optics.dial(50, Optics.Mode.S, 2, 3, 0).stops());
        assertEquals(-2, Optics.dial(85, Optics.Mode.A, 6, 1, 0).stops());
        assertEquals(Optics.STANDARD, Optics.dial(35, Optics.Mode.AUTO, 6, 0, 4));
        assertEquals(1, Optics.dial(35, Optics.Mode.M, 2, 2, 1).stops());
    }

    @Test void lensLimitsApplyBeforeExposureBalancingWithoutRewritingOldTokens() {
        var wide = Optics.dial(24, Optics.Mode.A, 0, 2, 0);
        assertEquals("F2.8", wide.fNumber());
        assertEquals(3, wide.shutter());
        assertEquals(0, wide.stops());
        assertEquals(6, wide.nextAperture(-1));
        assertEquals(1, Optics.dial(24, Optics.Mode.A, 6, 2, 0).nextAperture(1));
        var zoom = Optics.dial(70, Optics.Mode.S, 0, 5, 0);
        assertEquals("F4", zoom.fNumber());
        assertEquals(-3, zoom.stops()); // 已到最大光圈，不能虚构更多进光量
        assertEquals("F2", Optics.dial(85, Optics.Mode.A, 0, 2, 0).fNumber());
        assertEquals("F2.8", FilmStock.PORTRAIT.dial(200, Optics.Mode.M, 0, 2, 0).fNumber());
        var legacy = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false,
                new Optics(200, Optics.Mode.M, 0, 2, 0));
        assertEquals(legacy, PhotoProfile.fromToken(legacy.captureToken("old")));
    }

    @Test void minimumFocusRestrictsTheLensButDoesNotMoveTheSubject() {
        var macro = Optics.dial(100, Optics.Mode.A, 0, 2, 0);
        var tele = Optics.dial(200, Optics.Mode.A, 0, 2, 0);
        assertEquals(0, macro.blurRadius(0.2, 0.2, 1920));
        assertTrue(tele.blurRadius(0.2, 0.2, 1920) > 0);
        assertEquals(0, tele.blurRadius(2, 0.2, 1920));
        assertEquals(20, tele.spec().focusDm(2));
        assertEquals(0, tele.spec().focusDm(0));
    }

    @Test void stoppingDownReducesOptionalVignetteWithoutChangingCenterExposure() {
        int[] corners = new int[2];
        for (int i = 0; i < 2; i++) {
            var image = new BufferedImage(41, 41, BufferedImage.TYPE_INT_RGB);
            image.setRGB(0, 0, 0x808080);
            image.setRGB(20, 20, 0x808080);
            var lens = Optics.dial(85, Optics.Mode.A, i * 4, 2, 0);
            new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, true, lens).develop(image);
            corners[i] = image.getRGB(0, 0) & 255;
            assertEquals(128, image.getRGB(20, 20) & 255);
        }
        assertTrue(corners[0] < corners[1] && corners[1] < 128);
    }

    @Test void projectionAndExposureSurviveTheExistingTrigger() throws Exception {
        var optical = new Optics(135, Optics.Mode.M, 1, 3, 4);
        var look = new PhotoProfile(PhotoProfile.Lens.FADE, 1, -1, 0, true, optical);
        String token = look.captureToken("random");
        var packet = Protocol.encodeCameraTrigger(new Protocol.CameraTrigger(token, 16, 8));
        assertEquals(look, PhotoProfile.fromToken(Protocol.decodeCameraTrigger(packet).captureToken()));
        assertEquals(135, Protocol.viewfinderMm(Protocol.viewfinder(135)));
        assertEquals(35, Protocol.viewfinderMm(Protocol.viewfinder(90)));
        assertTrue(Optics.fieldOfView(70, optical.mm()) < 25);
        assertEquals(PhotoProfile.CLEAR, PhotoProfile.fromToken(token.replace(".135.", ".0.")));
    }

    @Test void subjectStaysSharpWhileFarDetailIsSoftened() {
        var frame = new BufferedImage(15, 15, BufferedImage.TYPE_INT_RGB);
        double[] depth = new double[225];
        Arrays.fill(depth, 12);
        for (int y = 5; y < 10; y++) for (int x = 5; x < 10; x++) depth[y * 15 + x] = 2;
        frame.setRGB(7, 7, 0xffffff);
        frame.setRGB(1, 1, 0xffffff);
        new Optics(85, Optics.Mode.A, 0, 4, 0).focus(frame, depth);
        assertEquals(0xffffff, frame.getRGB(7, 7) & 0xffffff);
        int far = frame.getRGB(1, 1) & 0xffffff;
        assertTrue(far > 0 && far < 0xffffff);
    }

    @Test void singleAutofocusKeepsFiveMeterSubjectAfterRecomposition() {
        var frame = new BufferedImage(31, 15, BufferedImage.TYPE_INT_RGB);
        double[] depth = new double[31 * 15];
        Arrays.fill(depth, 30);
        for (int y = 0; y < 15; y++) Arrays.fill(depth, y * 31, y * 31 + 8, 5);
        frame.setRGB(4, 7, 0xffffff);
        frame.setRGB(15, 7, 0xffffff);
        var lock = new CaptureSettings(CaptureSettings.Meter.OFF, 5500, CaptureSettings.Focus.AFS, 50);
        var lens = new Optics(85, Optics.Mode.A, 0, 4, 0);
        lens.focus(frame, depth, lock);
        assertEquals(0xffffff, frame.getRGB(4, 7) & 0xffffff);
        assertTrue((frame.getRGB(15, 7) & 0xffffff) < 0xffffff);
        assertEquals(0, lens.blurRadius(64, 64, 1920));
        assertTrue(lens.blurRadius(64, Double.POSITIVE_INFINITY, 1920) > 0);
    }

    @Test void viewDistanceIsSharedByRayAndPaperDepthPaths() {
        assertEquals(12, Optics.viewDistance(12, 1));
        assertEquals(9, Optics.viewDistance(12, 0.75));
        assertEquals(12, Optics.viewDistance(12 / 0.75, 0.75), 1e-9);
        assertTrue(Double.isInfinite(Optics.viewDistance(Double.POSITIVE_INFINITY, 1)));
        assertTrue(Double.isInfinite(Optics.viewDistance(12, 0)));
        assertTrue(Double.isInfinite(Optics.viewDistance(Double.NaN, 1)));
    }

    @Test void infiniteDepthKeepsSkyAsAStableFallback() {
        var frame = new BufferedImage(5, 5, BufferedImage.TYPE_INT_RGB);
        frame.setRGB(0, 0, 0xffffff);
        double[] depth = new double[25];
        java.util.Arrays.fill(depth, Double.POSITIVE_INFINITY);
        depth[12] = 4;
        assertDoesNotThrow(() -> new Optics(85, Optics.Mode.A, 0, 4, 0)
                .focus(frame, depth, CaptureSettings.STANDARD));
        assertEquals(0xffffff, frame.getRGB(0, 0) & 0xffffff);
    }

    @Test void emptyCenterDoesNotRefocusOnClosestCorner() {
        var image = new BufferedImage(41, 21, BufferedImage.TYPE_INT_RGB);
        double[] depth = new double[41 * 21];
        Arrays.fill(depth, Double.POSITIVE_INFINITY);
        for (int y = 0; y < 21; y++) Arrays.fill(depth, y * 41, y * 41 + 10, 2);
        image.setRGB(5, 10, 0xffffff);
        image.setRGB(20, 10, 0xffffff);
        new Optics(200, Optics.Mode.A, 0, 4, 0).focus(image, depth);
        assertTrue((image.getRGB(5, 10) & 255) < 255);
        assertEquals(255, image.getRGB(20, 10) & 255);
    }

    @Test void depthIsOnlyNeededForActiveBlur() {
        assertFalse(Optics.STANDARD.depthOfField(CaptureSettings.STANDARD));
        assertTrue(new Optics(85, Optics.Mode.A, 0, 4, 0).depthOfField(CaptureSettings.STANDARD));
        for (int aperture : new int[]{5, 6})
            assertFalse(new Optics(85, Optics.Mode.A, aperture, 0, 0).depthOfField(CaptureSettings.STANDARD));
    }

    @Test void circleOfConfusionScalesWithOutputResolution() {
        var lens = new Optics(85, Optics.Mode.A, 0, 4, 0);
        double small = lens.blurRadius(2.5, 2, 320);
        double large = lens.blurRadius(2.5, 2, 640);
        assertTrue(small > 0);
        assertEquals(small * 2, large, 1e-9);
        assertEquals(0, lens.blurRadius(Double.POSITIVE_INFINITY, 2, 640));
    }

    @Test void opticalCenterStaysStableWhenLensEffectsAreApplied() {
        var frame = new BufferedImage(17, 17, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 17; y++) for (int x = 0; x < 17; x++) frame.setRGB(x, y, 0x224466);
        frame.setRGB(8, 8, 0xeeddcc);
        new Optics(24, Optics.Mode.AUTO, 2, 2, 0).applyLensEffects(frame);
        assertEquals(0xeeddcc, frame.getRGB(8, 8) & 0xffffff);
    }
}
