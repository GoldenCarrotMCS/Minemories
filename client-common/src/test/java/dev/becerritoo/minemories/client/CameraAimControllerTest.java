package dev.becerritoo.minemories.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
