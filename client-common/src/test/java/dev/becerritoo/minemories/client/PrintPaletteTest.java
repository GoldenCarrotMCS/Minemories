package dev.becerritoo.minemories.client;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PrintPaletteTest {
    @Test void detectsInPlaceDevelopmentSectionAndRestorationWithoutRecheckingEveryFrame() {
        var palette = new PrintPalette();
        var map = new byte[128 * 128];
        assertTrue(palette.changed(map, 0));
        for (int step = 1; step <= 16; step++) {
            Arrays.fill(map, (byte) (step + 4));
            assertTrue(palette.changed(map, step * 500));
            assertEquals(Arrays.hashCode(map), palette.hash());
        }
        int complete = palette.hash();
        assertFalse(palette.changed(map, 9000));
        map[412] = 99;
        assertFalse(palette.changed(map, 9001));
        assertTrue(palette.changed(map, 9100));
        assertNotEquals(complete, palette.hash());
        map[412] = 20;
        assertTrue(palette.changed(map, 29100));
        assertEquals(complete, palette.hash());
    }
}
