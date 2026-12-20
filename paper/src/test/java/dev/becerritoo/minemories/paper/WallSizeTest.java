package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.MapPaletteCodec;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WallSizeTest {
    @Test void recommendedSizesRespectNativeAspectAndActualPixels() {
        for (int[] wh : new int[][]{{1920,1080},{1620,1080},{1440,1080},{1080,1080},
                {1080,1620},{1080,1440},{1080,1920}}) {
            var source = new WallSize.Source(wh[0], wh[1]);
            var best = source.best(16);
            assertEquals(1.0, source.retained(best));
            assertTrue(best.longest() >= source.minimum() && best.longest() <= source.maximum());
            for (int edge = 1; edge <= 16; edge++) assertEquals(edge, source.fit(edge).longest());
        }
        assertEquals(new WallSize(16, 9), new WallSize.Source(1920, 1080).best(16));
        assertEquals(new WallSize(9, 16), new WallSize.Source(1080, 1920).best(16));
        assertEquals(new WallSize(4, 2), new WallSize.Source(1920, 1080).best(4));
        assertEquals(new WallSize(7, 4), new WallSize.Source(1920, 1080).best(8));
        assertEquals(new WallSize(3, 2), new WallSize.Source(1620, 1080).best(4));
        assertEquals(8, new WallSize.Source(512, 512).maximum());
        assertEquals(new WallSize(1, 1), new WallSize.Source(32, 32).best(16));
        assertThrows(IllegalArgumentException.class, () -> new WallSize.Source(0, 512));
    }

    @Test void quarterBlocksRoundUpOnlyForSupport() {
        var size = WallSize.parse("2.5", "1.25");
        assertEquals(3, size.columns());
        assertEquals(2, size.rows());
        assertEquals(64, size.pixelsWide());
        assertEquals(32, size.pixelsHigh());
        assertEquals(new WallSize(1, 16), WallSize.parse("0.25", "4"));
        for (var value : new String[]{"0", "0.2", "4.25", "-1", "NaN"}) {
            assertThrows(IllegalArgumentException.class, () -> WallSize.parse(value, "1"));
        }
    }

    @Test void wallStartsAtLowerLeftOnAllFourFaces() {
        for (var normal : new int[][]{{0,1},{0,-1},{1,0},{-1,0}}) {
            int dx = normal[0], dz = normal[1];
            var area = new PhotoWall.Area(-1, 55, 15, dx, dz, 3, 2);
            assertTrue(area.inFront(dx, 0, dz));
            assertFalse(area.inFront(-dx, 0, -dz));
            assertFalse(area.inFront(dx * 33, 0, dz * 33));
            assertTrue(area.contains(-1, 55, 15));
            assertTrue(area.contains(-1 + dz * 2, 56, 15 - dx * 2));
            assertFalse(area.contains(-1 - dz, 55, 15 + dx));
            assertFalse(area.contains(-1 + dx, 55, 15 + dz));
            assertFalse(area.contains(-1, 57, 15));
        }
    }

    @Test void landscapeCropsTopAndBottomAndOldPrintsSkipTheFrame() {
        byte[] image = new byte[MapPaletteCodec.MURAL_PIXEL_COUNT];
        Arrays.fill(image, (byte) 4);
        Arrays.fill(image, 128 * 512, 384 * 512, (byte) 7);
        var pixels = new WallSize(8, 4).preview(image);
        assertEquals(64 * 32, pixels.length);
        assertTrue(Arrays.stream(pixels).allMatch(c -> c == MapPaletteCodec.rgb((byte) 7)));
        byte[] old = new byte[MapPaletteCodec.PIXEL_COUNT];
        Arrays.fill(old, (byte) 4);
        for (int y = 2; y < 114; y++) Arrays.fill(old, 128 * y + 8, 128 * y + 120, (byte) 9);
        assertTrue(Arrays.stream(WallSize.DEFAULT.preview(old)).allMatch(c -> c == MapPaletteCodec.rgb((byte) 9)));
    }
}
