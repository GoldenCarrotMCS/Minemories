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
            for (int edge = 1; edge <= 64; edge++) assertEquals(edge, source.fit(edge).longest());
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
        for (var value : new String[]{"0", "0.2", "16.25", "17", "1e1", "-1", "NaN"}) {
            assertThrows(IllegalArgumentException.class, () -> WallSize.parse(value, "1"));
        }
    }

    @Test void maxAndManualBoundsKeepNativeRatioEvenBeyondTheRecommendedRange() {
        var wide = new WallSize.Source(1920, 1080);
        var square = new WallSize.Source(1080, 1080);
        var tall = new WallSize.Source(1080, 1920);
        assertEquals(new WallSize(16, 9), wide.best(64));
        assertEquals(new WallSize(64, 36), PhotoWall.maximum(wide));
        assertEquals(new WallSize(36, 64), PhotoWall.maximum(tall));
        assertEquals(new WallSize(64, 64), PhotoWall.maximum(square));
        assertEquals(new WallSize(64, 64), PhotoWall.maximum(null));
        assertEquals(new WallSize(63, 42), PhotoWall.maximum(new WallSize.Source(1620, 1080)));
        assertEquals(new WallSize(42, 63), PhotoWall.maximum(new WallSize.Source(1080, 1620)));
        assertEquals(new WallSize(32, 18), wide.within(WallSize.parse("8", "16")));
        assertEquals(new WallSize(18, 32), tall.within(WallSize.parse("16", "8")));
        assertEquals(new WallSize(17, 17), square.within(WallSize.parse("4.25", "15.75")));
        for (var source : new WallSize.Source[]{wide, tall, square, new WallSize.Source(1440, 1080)}) {
            assertEquals(PhotoWall.maximum(source), source.within(WallSize.parse("16.00", "16")));
            for (int w = 1; w <= 64; w++) for (int h = 1; h <= 64; h++) {
                var size = source.within(new WallSize(w, h));
                assertTrue(size.width() <= w && size.height() <= h);
                assertTrue(size.width() == w || size.height() == h);
            }
        }
    }

    @Test void sizeDataRoundTripsOldAndLargePrintsAndRejectsOutOfRangeValues() {
        assertEquals(new WallSize(16, 9), WallSize.stored(new int[]{16, 9}));
        assertEquals(new WallSize(64, 36), WallSize.stored(new int[]{64, 36}));
        assertEquals(new WallSize(1, 64), WallSize.parse("0.25", "16"));
        for (var invalid : new int[][]{null, {}, {0, 4}, {65, 64}, {1, 65}, {1, 2, 3}})
            assertNull(WallSize.stored(invalid));
        byte[] image = new byte[MapPaletteCodec.PIXEL_COUNT];
        Arrays.fill(image, (byte) 4);
        for (var size : new WallSize[]{new WallSize(64, 64), new WallSize(1, 64), new WallSize(64, 1)}) {
            var pixels = size.preview(image);
            assertEquals(size.pixelsWide() * size.pixelsHigh(), pixels.length);
            assertTrue(Arrays.stream(pixels).allMatch(c -> c == MapPaletteCodec.rgb((byte) 4)));
        }
    }

    @Test void allCornersOfLargeWallsAreWithinTheClickAndOverlapSearch() {
        for (var normal : new int[][]{{0,1},{0,-1},{1,0},{-1,0}}) {
            int dx = normal[0], dz = normal[1];
            var wall = new PhotoWall.Area(15, 50, -1, dx, dz, 16, 16);
            assertEquals(wall, PhotoWall.Area.decode(wall.encode()));
            var center = wall.center(null);
            for (int col : new int[]{0, 15}) for (int row : new int[]{0, 15}) {
                var click = new PhotoWall.Area(15 + col * dz, 50 + row, -1 - col * dx, dx, dz, 1, 1);
                var pos = click.center(null);
                assertTrue(Math.abs(pos.getX() - center.getX()) < click.searchX());
                assertTrue(Math.abs(pos.getY() - center.getY()) < click.searchY());
                assertTrue(Math.abs(pos.getZ() - center.getZ()) < click.searchZ());
                assertTrue(wall.overlaps(click) && click.overlaps(wall));
            }
            var corner = new PhotoWall.Area(15 + dz * 15, 65, -1 - dx * 15, dx, dz, 16, 16);
            assertTrue(wall.overlaps(corner) && corner.overlaps(wall));
            assertFalse(wall.overlaps(new PhotoWall.Area(15 + dz * 16, 50, -1 - dx * 16, dx, dz, 16, 16)));
            assertFalse(wall.overlaps(new PhotoWall.Area(15, 66, -1, dx, dz, 16, 16)));
            assertFalse(wall.overlaps(new PhotoWall.Area(15, 50, -1, -dx, -dz, 16, 16)));
        }
        assertNull(PhotoWall.Area.decode(new int[]{0, 0, 0, 0, 1, 17, 16}));
        assertNull(PhotoWall.Area.decode(new int[]{0, 0, 0, 0, 0, 16, 16}));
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
