package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.CaptureSettings;
import dev.becerritoo.minemories.common.CaptureSettings.Focus;
import dev.becerritoo.minemories.common.CaptureSettings.Meter;
import dev.becerritoo.minemories.common.Optics;
import dev.becerritoo.minemories.common.Optics.Mode;
import dev.becerritoo.minemories.common.PhotoProfile;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.HashSet;

import static dev.becerritoo.minemories.paper.ProfessionalCommission.Brief.*;
import static org.junit.jupiter.api.Assertions.*;

class ProfessionalCommissionTest {
    private static PhotoProfile photo(Mode mode, int aperture, int shutter, Meter meter, Focus focus, int dm) {
        return new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false,
                Optics.dial(35, mode, aperture, shutter, 0),
                dev.becerritoo.minemories.common.FilmStock.INSTANT, new CaptureSettings(meter, 5500, focus, dm));
    }

    @Test void fourDaysIncludeAllBriefsAndUseSeparateDatedKeys() {
        var seen = new HashSet<ProfessionalCommission.Brief>();
        var start = LocalDate.of(2026, 12, 30);
        for (int i = 0; i < 4; i++) {
            var date = start.plusDays(i);
            var task = ProfessionalCommission.on(date);
            assertTrue(seen.add(task.brief()));
            assertEquals(date + "-pro", task.key());
            assertEquals(task.brief(), ProfessionalCommission.on(date.plusDays(4)).brief());
            assertFalse(task.brief().missing(PhotoProfile.CLEAR).isEmpty());
        }
    }

    @Test void builtInLensCanFinishAllBriefsAndHintsOnlyReportMissingSettings() {
        assertEquals("", PORTRAIT.missing(photo(Mode.A, 1, 2, Meter.CENTER, Focus.MF, 30)));
        assertEquals("MF 1–3 m", PORTRAIT.missing(photo(Mode.A, 0, 2, Meter.CENTER, Focus.AFC, 20)));
        assertEquals("", ACTION.missing(photo(Mode.S, 2, 5, Meter.CENTER, Focus.AFC, 10)));
        assertEquals("1/1000 s 或更快", ACTION.missing(photo(Mode.S, 2, 4, Meter.CENTER, Focus.AFC, 0)));
        assertEquals("", MANUAL.missing(photo(Mode.M, 2, 1, Meter.SPOT, Focus.MF, 20)));
        assertEquals("达到安全快门", MANUAL.missing(photo(Mode.M, 2, 0, Meter.SPOT, Focus.MF, 20)));
        assertEquals("", LANDSCAPE.missing(photo(Mode.A, 5, 2, Meter.MATRIX, Focus.MF, 50)));
        for (int dm : new int[] {0, 30}) {
            assertEquals("MF 覆盖远景", LANDSCAPE.missing(photo(Mode.A, 5, 2, Meter.MATRIX, Focus.MF, dm)));
        }
    }
}
