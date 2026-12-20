package dev.becerritoo.minemories.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.becerritoo.minemories.common.CaptureSettings;
import org.junit.jupiter.api.Test;

class CameraAimControllerTest {
    @Test
    void continuousFocusUsesAStableLowPassForNearbySamples() {
        assertEquals(12.8, CameraAimController.stabilizeDistance(10, 20,
                CaptureSettings.Focus.AFC, false), 1e-9);
    }

    @Test
    void focusLockKeepsTheFirstValidAfSDistance() {
        assertEquals(8.0, CameraAimController.stabilizeDistance(8, 40,
                CaptureSettings.Focus.AFS, true), 1e-9);
    }

    @Test
    void transientMissKeepsTheLastContinuousFocusDistance() {
        assertEquals(8.0, CameraAimController.stabilizeDistance(8, Double.POSITIVE_INFINITY,
                CaptureSettings.Focus.AFC, false), 1e-9);
    }

    @Test
    void invalidCandidateDoesNotReplaceAValidManualDistance() {
        assertEquals(5.0, CameraAimController.stabilizeDistance(5, Double.NaN,
                CaptureSettings.Focus.MF, false), 1e-9);
    }

    @Test
    void afsFocusSnapshotLocksTheFirstValidDistance() {
        var first = CameraAimController.FocusSnapshot.initial().update(8, CaptureSettings.Focus.AFS);
        assertFalse(first.locked());
        var locked = first.update(40, CaptureSettings.Focus.AFS);
        assertTrue(locked.locked());
        assertEquals(8, locked.distance(), 1e-9);
    }

    @Test
    void afcFocusSnapshotFallsBackAfterRepeatedMisses() {
        var state = CameraAimController.FocusSnapshot.initial().update(8, CaptureSettings.Focus.AFC);
        for (int i = 0; i < 5; i++) {
            state = state.update(Double.POSITIVE_INFINITY, CaptureSettings.Focus.AFC);
        }
        assertTrue(Double.isInfinite(state.distance()));
        assertEquals(5, state.misses());
    }
}
