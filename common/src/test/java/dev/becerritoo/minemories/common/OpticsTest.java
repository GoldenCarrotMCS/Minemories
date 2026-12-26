package dev.becerritoo.minemories.common;

import java.awt.image.BufferedImage;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OpticsTest {
    @Test void fringeWidthIsBoundedAcrossResolutionsAndSubpixelBlurKeepsFineEdges() {
        var zoom = Optics.dial(28, Optics.Mode.AUTO, 2, 2, 0);
        var macro = Optics.dial(100, Optics.Mode.AUTO, 2, 2, 0);
        double hd = zoom.chromaticScale(1920, 1080) * 1920;
        assertTrue(hd > 0 && hd < 1.5);
        assertEquals(hd, zoom.chromaticScale(4320, 7680) * 7680, 1e-9);
        assertTrue(macro.chromaticScale(1920, 1080) * 1920 < hd);
        assertEquals(0, Optics.STANDARD.chromaticScale(1920, 1080));
        var lens = new Optics(85, Optics.Mode.A, 0, 4, 0);
        var image = new BufferedImage(15, 15, BufferedImage.TYPE_INT_RGB);
        double[] depth = new double[225];
        Arrays.fill(depth, 2);
        depth[16] = 2.1;
        image.setRGB(1, 1, 0xffffff);
        assertTrue(lens.blurRadius(2.1, 2, 15) < .5);
        lens.focus(image, depth);
        assertEquals(0xffffffff, image.getRGB(1, 1));
    }

    @Test void depthAndSafeShutterFollowLensGeometry() {
        var lens = Optics.dial(50, Optics.Mode.A, 2, 2, 0);
        assertEquals(60, lens.handHeldSpeed());
        assertEquals(250, Optics.dial(200, Optics.Mode.AUTO, 2, 2, 0).handHeldSpeed());
        var range = lens.depthRange(3);
        assertEquals(20.8833, range.hyperfocal(), .001);
        assertTrue(range.contains(3));
        assertTrue(range.near() > 2 && range.far() < 4);
        assertTrue(Double.isInfinite(lens.depthRange(range.hyperfocal()).far()));
        assertEquals(range.hyperfocal() - .05, lens.depthRange(Double.POSITIVE_INFINITY).near(), .001);
        assertTrue(lens.depthRange(0).near() > 0);
    }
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

    @Test void onlyDefocusedForegroundSoftensBothSidesOfAnOccludingEdge() {
        int w = 101, h = 53;
        var frame = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        double[] depth = new double[w * h];
        var lens = Optics.dial(85, Optics.Mode.A, 0, 2, 0);
        for (int locked : new int[]{100, 20}) {
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                depth[y * w + x] = x < 50 ? 2 : 10;
                frame.setRGB(x, y, x < 50 ? 0x80ff0000 : 0xff0000ff);
            }
            var settings = new CaptureSettings(CaptureSettings.Meter.OFF, 5500, CaptureSettings.Focus.MF, locked);
            lens.focus(frame, depth, settings);
            if (locked == 20) {
                assertEquals(0x80ff0000, frame.getRGB(49, 26));
                assertEquals(0xff0000ff, frame.getRGB(50, 26));
                continue;
            }
            int radius = (int) Math.round(lens.blurRadius(2, 10, w));
            assertEquals(0x80ff0000, frame.getRGB(49 - radius, 26));
            assertEquals(0xff0000ff, frame.getRGB(50 + radius, 26));
            int inside = frame.getRGB(49, 26), outside = frame.getRGB(50, 26);
            assertEquals(128, inside >>> 24);
            assertEquals(255, outside >>> 24);
            assertTrue((inside & 255) > 0 && (inside & 255) < (outside & 255));
            assertTrue((outside & 255) < (frame.getRGB(55, 26) & 255));
            assertTrue((outside >> 16 & 255) > 0);
            assertEquals(0, outside >> 8 & 255);
            // 两侧接近各半的线性红蓝混合；直接在 8 位 sRGB 上平均会只有约 128。
            assertTrue((outside >> 16 & 255) > 165 && (outside & 255) > 165);
        }
    }

    @Test void farPointFormsAFilledNineBladeSpotWithNoMissingRings() {
        int w = 241, h = 111, center = 55 * w + 120;
        var raw = new LinearRgb(w, h, 12288, new short[3 * w * h]);
        raw.pixels()[center * 3] = (short) 60000;
        double[] depth = new double[w * h];
        Arrays.fill(depth, 10);
        var settings = new CaptureSettings(CaptureSettings.Meter.OFF, 5500, CaptureSettings.Focus.MF, 20);
        var lens = Optics.dial(85, Optics.Mode.A, 0, 2, 0);
        assertEquals(24, lens.blurRadius(10, 2, w));
        var spot = lens.focus(raw, depth, settings, .5, .5);
        int value = spot.sample(center, 0);
        assertTrue(value > 0);
        int lit = 0, sum = 0;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int sample = spot.sample(y * w + x, 0);
            double d = Math.hypot(x - 120, y - 55);
            if (d <= 22) assertEquals(value, sample);
            if (d > 24.5) assertEquals(0, sample);
            if (sample > 0) lit++;
            sum += sample;
        }
        assertEquals(value, spot.sample(center + 24, 0));
        assertEquals(0, spot.sample(center - 24, 0)); // 九边形左侧是边，右侧是顶点。
        assertEquals(60000, sum, lit * .5);
        assertEquals(60000, raw.sample(center, 0));
    }

    @Test void backgroundAverageExcludesTheSubjectOtherSurfacesAndSkyFromColorAndWeight() {
        int w = 101, h = 57;
        var frame = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        var depth = new double[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            // 两层背景在同一 8 像素块相交。有效蓝色层略有深度起伏。
            double z = x < 40 ? 2 : x < 51 ? 10 + (y & 1) : 25;
            if (x == 47) z = Double.POSITIVE_INFINITY;
            depth[y * w + x] = z;
            frame.setRGB(x, y, z == 2 ? 0xff00ff00 : z == 25 ? 0xffff0000 :
                    Double.isInfinite(z) ? 0xffffffff : 0x800000ff);
        }
        var settings = new CaptureSettings(CaptureSettings.Meter.OFF, 5500, CaptureSettings.Focus.MF, 20);
        Optics.dial(85, Optics.Mode.A, 0, 2, 0).focus(frame, depth, settings);
        for (int y : new int[]{0, 28, h - 1}) {
            assertEquals(0xff00ff00, frame.getRGB(39, y));
            assertEquals(0x800000ff, frame.getRGB(40, y));
            assertEquals(0xffffffff, frame.getRGB(47, y));
            assertEquals(0x800000ff, frame.getRGB(50, y));
            assertEquals(0xffff0000, frame.getRGB(51, y));
        }
    }

    @Test void linearForegroundPointSpreadsWithinTheIrisWithoutLosingItsEnergy() {
        int w = 81, h = 45, center = 22 * w + 40;
        var raw = new LinearRgb(w, h, 12288, new short[w * h * 3]);
        raw.pixels()[3 * center] = (short) 60000;
        var depth = new double[w * h];
        Arrays.fill(depth, 10);
        depth[center] = 2;
        var settings = new CaptureSettings(CaptureSettings.Meter.OFF, 5500, CaptureSettings.Focus.MF, 100);
        var lens = Optics.dial(85, Optics.Mode.A, 0, 2, 0);
        int radius = (int) Math.round(lens.blurRadius(2, 10, w));
        var image = lens.focus(raw, depth, settings, .5, .5);
        assertEquals(60000, raw.sample(center, 0));
        assertTrue(image.sample(center + radius, 0) > 0);
        assertEquals(0, image.sample(center + radius + 1, 0));
        assertEquals(0, image.sample(center + radius + w * radius, 0));
        assertEquals(image.sample(center, 0), image.sample(center + 1, 0));
        int total = 0, lit = 0;
        for (int i = 0; i < w * h; i++) {
            total += image.sample(i, 0);
            if (image.sample(i, 0) > 0) lit++;
        }
        assertTrue(lit > radius * radius * 2);
        assertEquals(60000, total, lit * .5); // 每个输出样本至多有半个码值的舍入误差。
        var stopped = Optics.dial(85, Optics.Mode.A, 4, 2, 0).focus(raw, depth, settings, .5, .5);
        assertEquals(0, stopped.sample(center + radius, 0));
        assertTrue(stopped.sample(center, 0) > image.sample(center, 0));
    }

    @Test void wideForegroundPointStaysVisibleWithoutFillingSkyOrMissingDepth() {
        int w = 61, h = 15, center = 7 * w + 30;
        var frame = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        frame.setRGB(30, 7, 0xffffff);
        var depth = new double[w * h];
        Arrays.fill(depth, 10);
        depth[center] = 1;
        depth[center + 1] = Double.POSITIVE_INFINITY;
        depth[center - 1] = Double.NaN;
        var settings = new CaptureSettings(CaptureSettings.Meter.OFF, 5500, CaptureSettings.Focus.MF, 100);
        Optics.dial(85, Optics.Mode.A, 0, 2, 0).focus(frame, depth, settings);
        assertEquals(0xff000000, frame.getRGB(31, 7));
        assertEquals(0xff000000, frame.getRGB(29, 7));
        assertTrue((frame.getRGB(32, 7) & 255) > 0);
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
