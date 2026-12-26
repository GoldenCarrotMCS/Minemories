package dev.becerritoo.minemories.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.platform.InputConstants;
import dev.becerritoo.minemories.common.CaptureSettings;
import org.junit.jupiter.api.Test;

class CameraAimControllerTest {
    @Test void gridKeyAlwaysRestoresVisibleLinesFromCleanDisplay() {
        int originalDisplay = CameraAimController.display(), originalGrid = CameraAimController.grid();
        try {
            for (int grid = 0; grid < 4; grid++) {
                for (int i = 0; i < 5 && CameraAimController.grid() != grid; i++) CameraAimController.aid(InputConstants.KEY_G);
                for (int i = 0; i < 3 && CameraAimController.display() != 2; i++) CameraAimController.aid(InputConstants.KEY_V);
                assertEquals(grid, CameraAimController.grid());
                assertEquals(2, CameraAimController.display());
                assertTrue(CameraAimController.aid(InputConstants.KEY_G));
                assertEquals(0, CameraAimController.display());
                assertEquals(grid == 3 ? 0 : grid, CameraAimController.grid());
            }
        } finally {
            for (int i = 0; i < 5 && CameraAimController.grid() != originalGrid; i++) CameraAimController.aid(InputConstants.KEY_G);
            for (int i = 0; i < 3 && CameraAimController.display() != originalDisplay; i++) CameraAimController.aid(InputConstants.KEY_V);
        }
    }

    @Test void afcDoesNotReportFocusWhileTrackingOrMissing() {
        var state = CameraAimController.FocusSnapshot.initial().update(10).update(20);
        assertEquals(12.8, state.tracked(), 1e-9);
        assertFalse(state.sharp(CaptureSettings.STANDARD, 0.5));
        for (int i = 0; i < 10; i++) state = state.update(20);
        assertTrue(state.sharp(CaptureSettings.STANDARD, 0.5));
        var lost = state.update(Double.POSITIVE_INFINITY);
        assertEquals(state.tracked(), lost.tracked());
        assertFalse(lost.sharp(CaptureSettings.STANDARD, 0.5));
        for (int i = 1; i < 5; i++) lost = lost.update(Double.POSITIVE_INFINITY);
        assertTrue(Double.isInfinite(lost.tracked()));
        assertFalse(lost.sharp(CaptureSettings.STANDARD, 0.5));
        assertTrue(lost.update(3).sharp(CaptureSettings.STANDARD, 0.5));
    }

    @Test void recompositionDoesNotReplaceServerLockOrManualFocus() {
        var state = CameraAimController.FocusSnapshot.initial().update(5).update(30);
        for (var mode : new CaptureSettings.Focus[]{CaptureSettings.Focus.AFS, CaptureSettings.Focus.MF}) {
            var settings = new CaptureSettings(CaptureSettings.Meter.OFF, 5500, mode, 50);
            assertEquals(5, state.target(settings));
            assertFalse(state.sharp(settings, 0.5));
            assertTrue(state.update(5).sharp(settings, 0.5));
            assertEquals(5, state.update(Double.NaN).target(settings));
        }
    }
}
