package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.client.RearLayout.Turn;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TurnSmootherTest {
    @Test void distributesTheSameDragByElapsedTimeAndSettlesWithoutDrift() {
        for (int frames : new int[]{1, 3, 6, 12, 24}) {
            var smoother = new TurnSmoother();
            smoother.add(new Turn(80, -40), 0, 0);
            double yaw = 0, pitch = 0;
            for (int i = 1; i <= frames; i++) {
                var delta = smoother.step(pitch * TurnSmoother.DEGREES, i * 100_000_000L / frames);
                assertTrue(delta.horizontal() > 0 && delta.vertical() < 0);
                yaw += delta.horizontal();
                pitch += delta.vertical();
            }
            assertEquals(80 * (1 - Math.exp(-100.0 / 65)), yaw, 1e-8);
            var tail = smoother.step(pitch * TurnSmoother.DEGREES, 2_000_000_000L);
            assertEquals(80, yaw + tail.horizontal(), 1e-8);
            assertEquals(-40, pitch + tail.vertical(), 1e-8);
            assertFalse(smoother.pending());
        }
    }

    @Test void pitchLimitNeverStoresOutwardMotionAndResetDiscardsPendingInput() {
        var smoother = new TurnSmoother();
        smoother.add(new Turn(0, 500), 90, 0);
        assertFalse(smoother.pending());
        smoother.add(new Turn(0, -500), -89, 1);
        assertEquals(-1, smoother.step(-89, 2_000_000_000L).vertical() * TurnSmoother.DEGREES, 1e-8);
        smoother.add(new Turn(20, 20), -90, 2_000_000_001L);
        assertTrue(smoother.step(-90, 2_010_000_000L).vertical() > 0);
        smoother.reset();
        assertFalse(smoother.pending());
        assertEquals(new Turn(0, 0), smoother.step(0, 3_000_000_000L));
    }
}
