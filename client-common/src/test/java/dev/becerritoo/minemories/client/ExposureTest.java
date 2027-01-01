package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.CaptureSettings;
import dev.becerritoo.minemories.common.PhotoProfile;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.DeviceLimits;
import java.awt.image.BufferedImage;
import java.nio.*;
import java.nio.file.*;
import javax.imageio.ImageIO;
import net.minecraft.client.renderer.state.LightmapRenderState;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ExposureTest {
    @Test void finalReadbackHasAnIndependentProcessingBudget() {
        var run = new Exposure(new Shot(Shot.Format.WIDE, 1, Shot.Drive.SINGLE, .5, .5, -1));
        assertTrue(run.expired(run.created + 20_000_000_000L));
        long ready = run.created + 19_000_000_000L;
        run.processing(ready);
        assertFalse(run.expired(ready + 59_999_999_999L));
        assertTrue(run.expired(ready + 60_000_000_000L));
    }

    @Test void panUsesTimedFramesAndKeepsStationarySubjectsSharp() {
        var run = new Exposure(new Shot(Shot.Format.WIDE, 1, Shot.Drive.PAN, .5, .5, -1));
        run.add(new int[]{0xffffff, 0}, 1, null, null);
        assertFalse(run.due(20_000_001));
        assertTrue(run.due(125_000_001));
        run.add(new int[]{0xffffff, 0xffffff}, 125_000_001, null, null);
        assertTrue(run.finalFrame(250_000_001));
        run.add(new int[]{0xffffff, 0}, 250_000_001, null, null);
        var result = run.finish(new int[2], 2, 1);
        assertEquals(250, result.millis());
        assertEquals(65535, result.linear()[0] & 65535);
        assertEquals(32768, result.linear()[3] & 65535, 1);
    }

    @Test void bottomControlsCycleBothWaysWithoutMovingTheFocusPoint() {
        for (var format : Shot.Format.values()) {
            for (int scale : new int[]{1, 2}) {
                var start = new Shot(format, scale, Shot.Drive.SINGLE, .25, .75, 35);
                var shot = start;
                for (var mode : Shot.Drive.values()) {
                    assertEquals(new Shot(format, scale, mode, .25, .75, 35), shot);
                    assertEquals(shot, shot.driveStep(1).driveStep(-1));
                    assertEquals(shot, shot.sizeStep(-1).sizeStep(1));
                    if (mode != Shot.Drive.SINGLE) assertFalse(shot.sizeStep(-1).large());
                    shot = shot.driveStep(1);
                }
                assertEquals(start, shot);
            }
            var large = new Shot(format, 4, Shot.Drive.SINGLE, .25, .75, 35);
            assertSame(large, large.driveStep(1));
            assertSame(large, large.driveStep(-1));
            assertEquals(2, large.sizeStep(-1).scale());
            assertEquals(1, large.sizeStep(1).scale());
        }
    }

    @Test void sensorProjectionMatchesPreviewAndFocusPoint() {
        assertEquals(1920, Shot.DEFAULT.width());
        assertEquals(1080, Shot.DEFAULT.height());
        for (var format : Shot.Format.values()) {
            var shot = new Shot(format, 2, Shot.Drive.SINGLE, .25, .8, -1);
            assertEquals(2160, Math.min(shot.width(), shot.height()));
            double aspect = 1280.0 / 720;
            var source = new Matrix4f().perspective(1, (float) aspect, .1f, 128);
            var capture = shot.projection(source, aspect);
            assertEquals(shot.ratio(), capture.m11() / capture.m00(), 1e-5);
            assertEquals(source.m22(), capture.m22());
            assertEquals(source.m32(), capture.m32());
            var selected = shot.point(shot.screenX(aspect), shot.screenY(aspect), aspect);
            assertEquals(.25, selected.u(), 1e-6);
            assertEquals(.8, selected.v(), 1e-6);
        }
    }

    @Test void singleShot4320KeepsFramingAndFocusAcrossAllFormats() {
        var projection = new Matrix4f().perspective(1, 16f / 9, .1f, 128);
        for (var format : Shot.Format.values()) {
            var hd = new Shot(format, 1, Shot.Drive.SINGLE, .2, .75, 35);
            var uhd = hd.nextSize();
            var large = uhd.nextSize();
            assertEquals(2, uhd.scale());
            assertEquals(4320, Math.min(large.width(), large.height()));
            assertEquals(hd.width() * 4, large.width());
            assertEquals(hd.height() * 4, large.height());
            assertEquals(hd.projection(projection, 16.0 / 9), large.projection(projection, 16.0 / 9));
            assertEquals(hd, large.nextSize());
            int rows = StripReadback.rowsPerStrip(large.width());
            assertTrue(rows > 0 && rows * large.width() * 4L <= (16 << 20));
        }
        assertEquals(7680, Shot.DEFAULT.nextSize().nextSize().width());
        var stack = new Shot(Shot.Format.WIDE, 1, Shot.Drive.STACK, .5, .5, -1);
        assertEquals(stack, stack.nextSize().nextSize());
        assertThrows(IllegalArgumentException.class, () -> new Shot(Shot.Format.WIDE, 4, Shot.Drive.STACK, .5, .5, -1));
    }

    @Test void largeCaptureChecksTextureTransparencyAndHeapLimits() {
        var large = Shot.DEFAULT.nextSize().nextSize();
        var small = new DeviceLimits(1, 1, 4096, 2L << 30, 1, 8, 1);
        var limited = new DeviceLimits(1, 1, 8192, 512L << 20, 1, 8, 1);
        assertNotNull(PhotoTarget.sizeProblem(large, small, false, 2L << 30));
        assertNull(PhotoTarget.sizeProblem(large, limited, false, 2L << 30));
        assertNotNull(PhotoTarget.sizeProblem(large, limited, true, 2L << 30));
        assertNotNull(PhotoTarget.sizeProblem(large, limited, false, 512L << 20));
        var uhd = Shot.DEFAULT.nextSize();
        assertNull(PhotoTarget.sizeProblem(uhd, small, false, 512L << 20));
        assertNotNull(PhotoTarget.sizeProblem(uhd, small, false, 256L << 20));
        assertNotNull(PhotoTarget.sizeProblem(uhd.driveStep(1), small, false, 512L << 20));
    }

    @Test void stripsFlipOnceAndKeepRgbAcrossTheShortLastStrip() {
        var src = ByteBuffer.allocateDirect(16);
        var dst = ByteBuffer.allocateDirect(24);
        src.putInt(0x01020304).putInt(0x05060708).putInt(0x11121314).putInt(0x15161718);
        StripReadback.copyRows(src, dst, 2, 3, 0, 2);
        src.clear().putInt(0x21222324).putInt(0x25262728);
        StripReadback.copyRows(src, dst, 2, 3, 2, 1);
        StripReadback.opaque(dst);
        int[] actual = new int[6];
        dst.asIntBuffer().get(actual);
        assertArrayEquals(new int[]{0x212223ff, 0x252627ff, 0x111213ff, 0x151617ff, 0x010203ff, 0x050607ff}, actual);
    }

    @Test void spotFollowsFocusWhileCenterMeterStaysFixed() {
        var image = new BufferedImage(100, 60, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 60; y++) for (int x = 50; x < 100; x++) image.setRGB(x, y, 0xffffff);
        var spot = new CaptureSettings(CaptureSettings.Meter.SPOT, 5500, CaptureSettings.Focus.AFC, 0);
        assertEquals(2, spot.correction(image, .2, .5), .001);
        assertEquals(-2, spot.correction(image, .8, .5), .001);
        var center = new CaptureSettings(CaptureSettings.Meter.CENTER, 5500, CaptureSettings.Focus.AFC, 0);
        assertEquals(center.correction(image, .2, .5), center.correction(image, .8, .5));
    }

    private static Exposure exposure(Shot.Drive mode) {
        return new Exposure(new Shot(Shot.Format.WIDE, 1, mode, .5, .5, -1));
    }

    private static FrameAlignment.Pose pose(int width, double x) {
        var projection = new Matrix4f().setPerspective((float) Math.PI / 2, width, 256, .05f, true);
        // 一行测试像素：让焦距为 width / 2 像素，10 m 处每个像素对应 20 / width 米。
        projection.m00(1);
        return FrameAlignment.Pose.snapshot(width, 1, x, 0, 0, projection, projection, new Matrix4f());
    }

    private static GpuDepthPlane plane(double meters) {
        var bytes = ByteBuffer.allocate(4).putFloat((float) (1 / meters)).flip();
        return GpuDepthPlane.decode(bytes, 1, 1, 1, 1, GpuFormat.D32_FLOAT, new DepthProjection(1, 0));
    }

    @Test void registrationAccountsForParallaxSkyAndOcclusionAtLargeWorldCoordinates() {
        var a = pose(20, 20_000_000);
        var b = pose(20, 20_000_001);
        var near = plane(5);
        var far = plane(10);
        var sky = plane(Double.POSITIVE_INFINITY);
        assertEquals(8, new FrameAlignment(a, near, b, near).source(10, 0));
        assertEquals(9, new FrameAlignment(a, far, b, far).source(10, 0));
        assertEquals(10, new FrameAlignment(a, sky, b, sky).source(10, 0));
        assertEquals(-1, new FrameAlignment(a, far, b, near).source(10, 0));
        assertEquals(-1, new FrameAlignment(a, sky, b, near).source(10, 0));
        assertEquals(-1, new FrameAlignment(a, far, b, far).source(0, 0));
    }

    @Test void rotationUsesTheRenderedProjectionSnapshot() {
        var projection = new Matrix4f().setPerspective((float) Math.PI / 2, 1, 256, .05f, true);
        var rendered = new Matrix4f(projection).scale(1, 2, 1);
        var rotation = new Matrix4f().rotationX((float) Math.atan(.1));
        var a = FrameAlignment.Pose.snapshot(11, 11, 0, 0, 0, projection, projection, new Matrix4f());
        var b = FrameAlignment.Pose.snapshot(11, 11, 0, 0, 0, projection, rendered, rotation);
        rendered.identity();
        rotation.identity();
        var sky = plane(Double.POSITIVE_INFINITY);
        assertEquals(4 * 11 + 5, new FrameAlignment(a, sky, b, sky).source(5, 5));
    }

    @Test void stackAveragesAlignedSamplesInLinearLightAndRetainsMovingEdges() {
        var e = exposure(Shot.Drive.STACK);
        var surface = plane(10);
        int[] origin = {0x111111, 0x555555, 0xeeeeee, 0x404040, 0x808080};
        e.add(origin, 1, pose(5, 0), surface);
        for (int i = 2; i <= 4; i++) {
            // 相机右移 4 米，静物左移 1 像素；第二个场景采样点被移动人物覆盖。
            e.add(new int[]{0x555555, 0xff0000, 0x404040, 0x8c8c8c, 0}, i, pose(5, 4), plane(10));
        }
        int[] output = new int[5];
        var result = e.finish(output, 5, 1);
        assertSame(surface, e.reference());
        assertArrayEquals(new byte[]{1, 4, 1, 4, 4}, result.samples());
        for (int x = 0; x < 4; x++) assertEquals(origin[x], output[x] & 0xffffff);
        double expected = (.2158605 + 3 * .2622507) / 4;
        assertEquals(expected, Short.toUnsignedInt(result.linear()[12]) / 65535.0, .00002);
    }

    @Test void insufficientOverlapOrMissingDepthCannotProduceAComposite() {
        var e = exposure(Shot.Drive.BRACKET);
        assertThrows(FrameAlignment.Failure.class, () -> e.add(new int[5], 1, pose(5, 0), null));
        e.add(new int[5], 1, pose(5, 0), plane(10));
        assertThrows(FrameAlignment.Failure.class, () -> e.add(new int[5], 2, pose(5, 14), plane(10)));
    }

    @Test void slowShutterIntegratesActualIntervalsNotFrameCount() {
        var e = exposure(Shot.Drive.SLOW);
        e.add(new int[]{0xffffff}, 0, null, null);
        assertFalse(e.due(1));
        e.add(new int[]{0}, 200_000_000, null, null);
        assertTrue(e.finalFrame(1_000_000_000));
        e.add(new int[]{0}, 1_000_000_000, null, null);
        var result = e.finish(new int[1], 1, 1);
        assertEquals(3, result.frames());
        assertEquals(1000, result.millis());
        assertEquals(6554, Short.toUnsignedInt(result.linear()[0]), 1);
    }

    @Test void onlyTrailKeepsPeakAndDoubleUsesLinearLightWithoutRegistration() {
        for (var mode : new Shot.Drive[]{Shot.Drive.DOUBLE, Shot.Drive.TRAIL}) {
            var e = exposure(mode);
            e.add(new int[]{0xff0000}, 1, null, null);
            e.add(new int[]{0x00ff00}, 2, null, null);
            int[] rgb = new int[1];
            e.finish(rgb, 1, 1);
            assertEquals(mode == Shot.Drive.TRAIL ? 0xffffff00 : 0xffbcbc00, rgb[0]);
        }
    }

    private static float probe(BracketLight map, int frame, int block, int sky, int channel) {
        var data = map.frame(frame);
        return Float.float16ToFloat(data.getShort((sky * 16 + block) * 8 + channel * 2));
    }

    @Test void pairedProbesIsolatePreClampLightEvenWithBrightnessLift() {
        var state = new LightmapRenderState();
        state.ambientColor = new Vector3f();
        state.brightness = 1;
        state.skyFactor = .5f;
        state.skyLightColor = new Vector3f(1, .5f, 0);
        state.blockFactor = 1;
        state.blockLightTint = new Vector3f(1);
        var map = new BracketLight(state);
        state.skyFactor = 0; // 后续游戏帧的光照变化不得污染两次对照。
        assertEquals(.46875f, probe(map, 1, 0, 15, 0)); // 原版提亮 .5 → .9375，再减半。
        assertEquals(probe(map, 1, 0, 15, 0), probe(map, 2, 0, 15, 0));
        assertEquals(.5f, probe(map, 1, 15, 15, 0));
        assertEquals(.75f, probe(map, 2, 15, 15, 0));
        assertEquals(.625f, probe(map, 2, 15, 15, 1));
        assertEquals(.5f, probe(map, 2, 15, 15, 2));
        assertEquals(1f, probe(map, 3, 15, 15, 0));
        assertEquals(1f, probe(map, 2, 0, 0, 3));
        assertEquals(0f, probe(map, 1, 0, 0, 0));
    }

    @Test void onlyMatchedProbeDifferencesAddLightAndUnresponsiveChannelsStayUnchanged() {
        var e = exposure(Shot.Drive.BRACKET);
        int[] normal = {0xffffff, 0xffffff, 0xffffff, 0xffffff, 0x808080};
        var camera = pose(5, 0);
        var surface = plane(10);
        e.add(normal, 1, camera, surface);
        e.add(new int[]{0xbababa, 0xffffff, 0, 0x808080, 0x404040}, 2, camera, surface);
        e.add(new int[]{0xbababa, 0xffffff, 0xbababa, 0, 0x604040}, 3, camera, surface);
        assertThrows(IllegalStateException.class, () -> e.finish(new int[5], 5, 1));
        e.add(normal, 4, camera, surface);
        var data = e.finish(new int[5], 5, 1);
        assertEquals(4, data.frames());
        var raw = data.negative(5, 1);
        for (int i = 0; i < 4; i++) assertEquals(raw.unity(), raw.sample(i, 0));
        // 暗色材质也会随截断前的光照变化；只恢复实测变化的通道。
        assertEquals(.527115, raw.sample(4, 0) / (double) raw.unity(), .0001);
        assertEquals(.215861, raw.sample(4, 1) / (double) raw.unity(), .0001);
    }

    @Test void inconsistentProbeColorCannotCreateSingleChannelHighlights() {
        var e = exposure(Shot.Drive.BRACKET);
        var camera = pose(2, 0);
        var surface = plane(10);
        e.add(new int[]{0xffffff, 0xffffff}, 1, camera, surface);
        e.add(new int[]{0x80b080, 0x808080}, 2, camera, surface);
        e.add(new int[]{0xc08080, 0xc08080}, 3, camera, surface);
        e.add(new int[]{0xffffff, 0xffffff}, 4, camera, surface);
        var raw = e.finish(new int[2], 2, 1).negative(2, 1);
        assertEquals(raw.unity(), raw.sample(0, 0));
        assertTrue(raw.sample(1, 0) > raw.unity());
        assertEquals(raw.unity(), raw.sample(1, 1));
    }

    @Test void darkroomSeparatesHighlightsThatQuantizedToTheSamePreviewValue() throws Exception {
        var e = exposure(Shot.Drive.BRACKET);
        int[] clipped = {0xfefefe, 0xfefefe};
        e.add(clipped, 1, pose(2, 0), plane(10));
        e.add(new int[]{0x7f7f7f, 0x7f7f7f}, 2, pose(2, 0), plane(10));
        e.add(new int[]{0xb4b4b4, 0xbbbbbb}, 3, pose(2, 0), plane(10));
        e.add(clipped, 4, pose(2, 0), plane(10));
        int[] preview = new int[2];
        var data = e.finish(preview, 2, 1);
        assertEquals(0xfff8f8f8, preview[0]);
        assertEquals(preview[0], preview[1]);
        var image = new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 2, 1, preview, 0, 2);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        var source = new PhotoData(bytes.toByteArray(), 2, 1, 42, "session", null, data);
        var proof = PhotoLab.proof(source);
        var lower = new PhotoProfile(PhotoProfile.Lens.CLEAR, -4, 0, 0, false);
        var adjusted = proof.render(lower);
        var result = PhotoLab.develop(source, lower);
        var output = ImageIO.read(new ByteArrayInputStream(result.pngBytes()));
        assertEquals(0xffc4c4c4, adjusted.getRGB(0, 0));
        assertEquals(0xffcccccc, adjusted.getRGB(1, 0));
        for (int x = 0; x < 2; x++) {
            assertEquals(preview[x], proof.original().getRGB(x, 0));
            assertEquals(adjusted.getRGB(x, 0), output.getRGB(x, 0));
        }
        assertSame(data, result.exposure());
        assertEquals("session", result.cameraCaptureToken());
    }

    @Test void bracketPreservesHeadroomAndWritesLinearRgb(@TempDir Path dir) throws Exception {
        var e = exposure(Shot.Drive.BRACKET);
        assertEquals(.5f, e.shot.drive().gain(1));
        assertEquals(.5f, e.shot.drive().gain(2));
        assertEquals(2f, e.shot.drive().gain(3));
        e.add(new int[]{0xffffff,0xff0000}, 1, pose(2, 0), plane(10));
        e.add(new int[]{0x800000,0}, 2, pose(2, 10), plane(10));
        e.add(new int[]{0xba0000,0}, 3, pose(2, 10), plane(10));
        e.add(new int[]{0xffffff,0xff0000}, 4, pose(2, 0), plane(10));
        var data = e.finish(new int[2], 2, 1);
        assertEquals(data.white(), Short.toUnsignedInt(data.linear()[0]));
        assertTrue(Short.toUnsignedInt(data.linear()[3]) > data.white());
        LinearNegative.save(dir, "test", 2, 1, data);
        var png = ImageIO.read(dir.resolve("test-linear.png").toFile());
        assertEquals(16, png.getSampleModel().getSampleSize(0));
        assertEquals(Short.toUnsignedInt(data.linear()[3]), png.getRaster().getSample(1, 0, 0));
        var dng = ByteBuffer.wrap(Files.readAllBytes(dir.resolve("test.dng"))).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(42, dng.getShort(2));
        assertEquals(22, dng.getShort(8));
        assertEquals(34892, dng.getInt(10 + 5 * 12 + 8));
        assertEquals(65535, dng.getInt(360));
        assertEquals(data.linear()[3], dng.getShort(518));
        assertEquals(524, dng.capacity());
    }
}
