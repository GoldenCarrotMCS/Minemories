package dev.becerritoo.minemories.client;

import java.nio.ByteBuffer;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PhotoCaptureModeTest {
    @Test void reportsOnlyPureBlackAndLeavesThePixelBufferIntact() {
        ByteBuffer pixels = ByteBuffer.allocateDirect(8);
        pixels.putInt(0, 0x000000ff);
        assertTrue(CapturePixels.allBlack(pixels));
        for (int channel = 0; channel < 3; channel++) {
            pixels.put(4 + channel, (byte) 1);
            assertFalse(CapturePixels.allBlack(pixels));
            pixels.put(4 + channel, (byte) 0);
        }
        assertEquals(0, pixels.position());
        assertEquals(0x000000ff, pixels.getInt(0));
    }

    @Test void irisDepthCacheRebindsWhenSwitchingBetweenWindowAndSensors() throws Exception {
        var getter = PhotoTarget.SensorTarget.class.getMethod("iris$getDepthBufferVersion");
        assertEquals(int.class, getter.getReturnType());
        assertFalse(java.lang.reflect.Modifier.isStatic(getter.getModifiers()));
        int hd = PhotoTarget.SensorTarget.allocateVersion();
        int uhd = PhotoTarget.SensorTarget.allocateVersion();
        assertTrue(hd < 0 && uhd < 0);
        assertNotEquals(hd, uhd);
        var shot = Shot.DEFAULT.nextSize();
        assertEquals(3840, shot.width());
        assertEquals(2160, shot.height());
    }

    @Test void detectsMobileLaunchersAndGraphicsLibrariesButNotDesktopArmOrAngleAlone() {
        assertTrue(PhotoCaptureMode.detect(Map.of("FCL_VERSION_CODE", "1354")::get, k -> null));
        assertTrue(PhotoCaptureMode.detect(Map.of("POJAV_NATIVEDIR", "lib/arm64")::get, k -> null));
        assertTrue(PhotoCaptureMode.detect(Map.of("LIBGL_EGL", "libmobileglues.so")::get, k -> null));
        assertTrue(PhotoCaptureMode.detect(k -> null, Map.of("org.lwjgl.opengl.libname", "/lib/MobileGlues.so")::get));
        assertFalse(PhotoCaptureMode.detect(Map.of("FCL_NATIVEDIR", " ")::get,
                Map.of("os.arch", "aarch64", "org.lwjgl.opengl.libname", "libGLESv2_angle.so")::get));
        assertTrue(PhotoCaptureMode.AUTO.safe(true));
        assertFalse(PhotoCaptureMode.AUTO.safe(false));
        assertFalse(PhotoCaptureMode.STANDARD.safe(true));
        assertTrue(PhotoCaptureMode.SAFE.safe(false));
    }

    @Test void compatibilityCannotRearmLargeOrMultiFrameCaptures() {
        for (var mode : Shot.Drive.values()) {
            var shot = new Shot(Shot.Format.PORTRAIT, mode == Shot.Drive.SINGLE ? 4 : 2, mode, .3, .7, 35, -.5);
            var normal = new Exposure(shot, CaptureOrientation.AUTO, null, false);
            assertSame(shot, normal.shot);
            var safe = new Exposure(shot, CaptureOrientation.NORMAL, null, true);
            assertEquals(new Shot(shot.format(), 1, Shot.Drive.SINGLE, .3, .7, 35, -.5), safe.shot);
            assertTrue(safe.due(0));
            assertTrue(safe.finalFrame(0));
            safe.reading = true;
            assertFalse(safe.due(1));
        }
    }

    @Test void windowCropMatchesViewfinderAtEveryAspectAndNeverUpscales() {
        for (var format : Shot.Format.values()) {
            var shot = new Shot(format, 1, Shot.Drive.SINGLE, .5, .5, -1);
            for (var size : new int[][]{{2400,1080}, {720,1280}, {853,479}, {3840,2160}, {1,1}}) {
                int w = size[0], h = size[1];
                var crop = PhotoCrop.fit(format, w, h, 1L << 30);
                assertTrue(crop.x() >= 0 && crop.y() >= 0);
                assertTrue(crop.width() > 0 && crop.width() == crop.w());
                assertTrue(crop.height() > 0 && crop.height() == crop.h());
                assertEquals(w * shot.spanX(w / (double) h), crop.w(), .5);
                assertEquals(h * shot.spanY(w / (double) h), crop.h(), .5);
                assertEquals(w, 2 * crop.x() + crop.w(), 1);
                assertEquals(h, 2 * crop.y() + crop.h(), 1);
            }
        }
        assertEquals(new PhotoCrop(240, 0, 1920, 1080, 1920, 1080), PhotoCrop.fit(Shot.Format.WIDE, 2400, 1080));
        assertTrue(PhotoCrop.fit(Shot.Format.WIDE, 1280, 720).unchanged(1280, 720));
        assertThrows(IllegalArgumentException.class, () -> PhotoCrop.fit(Shot.Format.WIDE, 0, 0));
    }

    @Test void copiesOnlyTheCenterPreservingRowOrderAndAveragesWhenShrinking() {
        var src = ByteBuffer.allocateDirect(4 * 2 * 4);
        for (int i = 0; i < 8; i++) src.putInt(i * 4, (i * 20 << 24) | 0x004080ff);
        var out = ByteBuffer.allocateDirect(16);
        PhotoCrop.fit(Shot.Format.SQUARE, 4, 2).copy(src, 4, out);
        for (int i = 0; i < 4; i++) assertEquals(src.getInt((1 + i % 2 + 4 * (i / 2)) * 4), out.getInt(i * 4));
        new PhotoCrop(0, 0, 4, 2, 2, 1).copy(src, 4, out);
        assertEquals(0x324080ff, out.getInt(0));
        assertEquals(0x5a4080ff, out.getInt(4));
    }

    @Test void highResolutionAndroidFramesKeepNativeDetailWithinBudget() {
        long heap = 1L << 30;
        assertEquals(new PhotoCrop(320, 0, 2560, 1440, 2560, 1440),
                PhotoCrop.fit(Shot.Format.WIDE, 3200, 1440, heap));
        assertEquals("1440×1440", PhotoCrop.fit(Shot.Format.SQUARE, 3200, 1440, heap).dimensions());
        assertEquals("810×1440", PhotoCrop.fit(Shot.Format.TALL, 3200, 1440, heap).dimensions());
        var limited = PhotoCrop.fit(Shot.Format.WIDE, 3840, 2160, 170L << 20);
        assertTrue(limited.reduced());
        assertEquals("1920×1080", limited.dimensions());
        assertEquals("2560×1440", PhotoCrop.fit(Shot.Format.WIDE, 3840, 2160, 320L << 20).dimensions());
        assertEquals("2560×1440", PhotoCrop.fit(Shot.Format.WIDE, 3840, 2160, 330L << 20).dimensions());
        assertEquals("3840×2160", PhotoCrop.fit(Shot.Format.WIDE, 7680, 4320, heap).dimensions());
        assertTrue(PhotoCrop.fit(Shot.Format.WIDE, 960, 540, heap).description().contains("启动器"));
    }

    @Test void fractionalReductionSharesThinLinesEquallyBetweenNeighbors() {
        var source = ByteBuffer.allocate(3 * 3 * 4);
        source.putInt(16, 0xffffffff);
        var output = ByteBuffer.allocate(16);
        new PhotoCrop(0, 0, 3, 3, 2, 2).copy(source, 3, output);
        for (int i = 0; i < 4; i++) assertEquals(0x1c1c1cff, output.getInt(i * 4));
    }

    @Test void focusRayFindsThinSubjectsMissedByCoarseGridIncludingEdges() {
        for (double u : new double[]{0, .247, .774, 1}) {
            var plane = new FocusPlane(u, .34, (x, y) -> {
                assertTrue(x >= 0 && x <= 1 && y >= 0 && y <= 1);
                return Math.abs(x - u) < .001 && Math.abs(y - .34) < .001 ? 2 : 40;
            });
            int w = 800, h = 500, cx = Math.min(w - 1, (int) (u * w)), cy = 170;
            var field = plane.field(w, h);
            for (int y = cy - 2; y <= cy + 2; y++)
                for (int x = Math.max(0, cx - 2); x <= Math.min(w - 1, cx + 2); x++)
                    assertEquals(2, field[y * w + x]);
            assertEquals(40, field[(cy + 10) * w + cx]);
        }
    }

    @Test void rotationProbeSamplesTheActualSmallImage() {
        int[] thumbnail = new int[160 * 96];
        for (int i = 0; i < thumbnail.length; i++) thumbnail[i] = i % 160 < 80 ? 0xffffff : 0;
        var reference = new ViewfinderMeter.Reference(thumbnail, 16.0 / 9, 0);
        var run = new Exposure(Shot.DEFAULT, CaptureOrientation.NORMAL, reference, true);
        assertEquals(CaptureOrientation.ROTATE_180, run.orientation(10, 320, 180, (x, y) -> {
            assertTrue(x >= 0 && x < 320 && y >= 0 && y < 180);
            return x < 160 ? 0 : 0xffffff;
        }));
    }
}
