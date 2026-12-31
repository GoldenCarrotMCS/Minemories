package dev.becerritoo.minemories.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CinemaRigTest {
    @Test void orbitKeepsRadiusAndLimitsDistance() {
        for (double radius : new double[]{.1, 2, 32}) for (int i = 0; i <= 100; i++) {
            var v = CinemaRig.offset(0, radius, i / 100., true);
            assertEquals(radius, Math.hypot(v.x, radius - v.z), 1e-8);
            assertTrue(v.length() <= 1.50001);
        }
        assertEquals(-1.5, CinemaRig.offset(90, 12, 1, false).z, 1e-8);
    }

    @Test void stationaryRigPreservesKeyframesAndPullsInDiopters() {
        var pan = new CameraPan();
        pan.edit(true, new CameraPan.Angle(0, 0).focused(2));
        pan.edit(false, new CameraPan.Angle(0, 0).focused(10));
        pan.stationary(true);
        pan.begin(true, 0);
        assertEquals(-1, pan.sample(1).diopters());
        pan.stop();
        pan.stationary(false);
        pan.begin(true, 0);
        assertEquals(.3, pan.sample(2_500_000_000L).diopters(), 1e-8);
    }

    @Test void realSecondsMapToIndividualFramesWithoutRoundingEarly() {
        var clock = new ClipTimeline(1800, 0, 10);
        assertTrue(clock.start(0, true));
        assertEquals(0, clock.captureSlot(9_999_999_999L));
        assertEquals(1, clock.captureSlot(10_000_000_000L));
        assertFalse(clock.expired(17_999_999_999_999L));
        assertTrue(clock.expired(18_000_000_000_000L));
        clock.stop(600_000_000_000L, 60);
        assertEquals(61, clock.frames());
    }
}
