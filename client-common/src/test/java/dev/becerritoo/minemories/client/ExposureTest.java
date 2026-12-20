package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.CaptureSettings;
import java.awt.image.BufferedImage;
import java.nio.*;
import java.nio.file.*;
import javax.imageio.ImageIO;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ExposureTest {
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

    @Test void slowShutterIntegratesActualIntervalsNotFrameCount() {
        var e = exposure(Shot.Drive.SLOW);
        e.add(new int[]{0xffffff}, 0);
        assertFalse(e.due(1));
        e.add(new int[]{0}, 200_000_000);
        assertTrue(e.finalFrame(1_000_000_000));
        e.add(new int[]{0}, 1_000_000_000);
        var result = e.finish(new int[1]);
        assertEquals(3, result.frames());
        assertEquals(1000, result.millis());
        assertEquals(6554, Short.toUnsignedInt(result.linear()[0]), 1);
    }

    @Test void onlyTrailKeepsPeakAndStackAndDoubleUseLinearLight() {
        for (var mode : new Shot.Drive[]{Shot.Drive.STACK, Shot.Drive.DOUBLE, Shot.Drive.TRAIL}) {
            var e = exposure(mode);
            e.add(new int[]{0xff0000}, 1);
            e.add(new int[]{0x00ff00}, 2);
            if (mode == Shot.Drive.STACK) { e.add(new int[]{0xff0000}, 3); e.add(new int[]{0x00ff00}, 4); }
            int[] rgb = new int[1];
            e.finish(rgb);
            assertEquals(mode == Shot.Drive.TRAIL ? 0xffffff00 : 0xffbcbc00, rgb[0]);
        }
    }

    @Test void bracketPreservesHeadroomAndWritesLinearRgb(@TempDir Path dir) throws Exception {
        var e = exposure(Shot.Drive.BRACKET);
        assertEquals(.5f, e.shot.drive().gain(1));
        assertEquals(2f, e.shot.drive().gain(2));
        e.add(new int[]{0xffffff,0xff0000}, 1);
        e.add(new int[]{0xffffff,0xba0000}, 2);
        e.add(new int[]{0xffffff,0xff0000}, 3);
        var data = e.finish(new int[2]);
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
