package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.CaptureSettings;
import dev.becerritoo.minemories.common.CaptureSettings.Focus;
import dev.becerritoo.minemories.common.Optics;
import dev.becerritoo.minemories.common.PhotoProfile;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HalfPressTest {
    private static PhotoProfile profile(Focus mode, Optics.Mode exposure) {
        var p = PhotoProfile.CLEAR;
        return new PhotoProfile(p.lens(), 0, 0, 0, false, new Optics(35, exposure, 2, 2, 0), p.stock(),
                new CaptureSettings(CaptureSettings.Meter.SPOT, 5500, mode, 120));
    }

    @Test void delayedAcknowledgementRetainsTemporaryDistanceAndMeterReadingAfterRelease() {
        var initial = Shot.DEFAULT.locked(94);
        var half = new HalfPress(initial, false, Focus.AFS);
        var p = profile(Focus.AFS, Optics.Mode.AUTO);
        var snapshot = new RearRequest.Snapshot(half.apply(p, 3.75, -.5), null);
        assertSame(initial, half.original());
        assertNull(initial.aeLock());
        assertEquals(94, initial.lock());
        assertEquals(38, snapshot.shot().focused(p).settings().distance());
        assertEquals(-.5, snapshot.shot().correction(1.0));
        assertEquals(0, half.apply(p, Double.POSITIVE_INFINITY, null).lock());
        assertEquals(640, HalfPress.distance(90));
    }

    @Test void manualControlsAndUnavailableMeterTakePrecedence() {
        var mf = profile(Focus.MF, Optics.Mode.M);
        var half = new HalfPress(Shot.DEFAULT, true, Focus.MF);
        var shot = half.apply(mf, 4, .75);
        assertSame(Shot.DEFAULT, shot);
        assertEquals(120, shot.focused(mf).settings().distance());
        assertSame(Shot.DEFAULT, half.apply(PhotoProfile.CLEAR, 4, .75));
        var af = profile(Focus.AFC, Optics.Mode.A);
        assertNull(new HalfPress(shot, true, Focus.AFC).apply(af, 4, null).aeLock());
        var locked = shot.exposure(-1.0);
        assertSame(locked, new HalfPress(locked, true, Focus.AFC).apply(af, 4, .75));
    }

    @Test void trackedPointUsesActualCropAndKeepsExposureAcrossLensesAndFormats() {
        for (var format : Shot.Format.values()) for (double aspect : new double[]{.75, 1, 16.0 / 9, 2.4}) {
            var shot = new Shot(format, 2, Shot.Drive.SINGLE, .5, .5, -1, .25);
            for (double fov : new double[]{15, 70, 95}) {
                double halfHeight = 8 * Math.tan(Math.toRadians(fov * .5));
                var next = HalfPress.project(shot, .5 * halfHeight * aspect * shot.spanX(aspect),
                        -.5 * halfHeight * shot.spanY(aspect), 8, fov, aspect);
                assertNotNull(next);
                assertEquals(.25, next.u(), 1e-8);
                assertEquals(.75, next.v(), 1e-8);
                assertEquals(.25, next.correction(0));
                assertNull(HalfPress.project(shot, 1.01 * halfHeight * aspect * shot.spanX(aspect), 0, 8, fov, aspect));
                assertNull(HalfPress.project(shot, 0, -1.01 * halfHeight * shot.spanY(aspect), 8, fov, aspect));
            }
        }
        assertNull(HalfPress.project(Shot.DEFAULT, 0, 0, -1, 60, 1));
        assertNull(HalfPress.project(Shot.DEFAULT, Double.NaN, 0, 5, 60, 1));
    }

    @Test void freeLookFollowsGameSensitivityAndAxisInversionWithoutGuiScaling() {
        var base = RearLayout.relative(12, -6, 35, .5, false, false);
        assertEquals(12, base.horizontal(), 1e-8);
        assertEquals(-6, base.vertical(), 1e-8);
        var tele = RearLayout.relative(12, -6, 200, .5, true, true);
        assertEquals(-2.1, tele.horizontal(), 1e-8);
        assertEquals(1.05, tele.vertical(), 1e-8);
        assertTrue(RearLayout.relative(12, -6, 35, .25, false, false).horizontal() < base.horizontal());
    }
}
