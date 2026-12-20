package dev.becerritoo.minemories.client;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CaptureOrientationTest {
    @Test void sensorRotationNeedsStrongRecentViewfinderEvidenceAndIsFixedAcrossTheBurst() {
        int[] pixels = new int[160 * 96];
        for (int i = 0; i < pixels.length; i++) pixels[i] = (i % 160 < 80 ? 0xff0000 : 0) | (i / 160 < 48 ? 0xff : 0);
        var reference = new ViewfinderMeter.Reference(pixels, 16.0 / 9, 100);
        for (var format : Shot.Format.values()) {
            var shot = new Shot(format, 2, Shot.Drive.STACK, .5, .5, -1);
            java.util.function.IntBinaryOperator inverted = (x, y) -> (x < shot.width() / 2 ? 0 : 0xff0000)
                    | (y < shot.height() / 2 ? 0 : 0xff);
            assertTrue(reference.inverted(shot, 200, inverted));
            assertFalse(reference.inverted(shot, 200, (x, y) -> inverted.applyAsInt(x, y) ^ 0xff00ff));
            assertFalse(reference.inverted(shot, 200, (x, y) -> 0));
            assertFalse(reference.inverted(shot, 2_000_000_000L, inverted));
            var run = new Exposure(shot, CaptureOrientation.NORMAL, reference);
            assertEquals(CaptureOrientation.ROTATE_180, run.orientation(200, inverted));
            run.count++;
            assertEquals(CaptureOrientation.ROTATE_180, run.orientation(300, (x, y) -> 0));
        }
    }

    @Test void calibrationDistinguishesRotationFromVerticalFlipAndKeepsDepthAligned() {
        int red = 0xffff0000, yellow = 0xffffff00, black = 0xff000000, green = 0xff00ff00;
        assertEquals(CaptureOrientation.NORMAL, CaptureOrientation.detect(red, yellow, black, green));
        assertEquals(CaptureOrientation.NORMAL, CaptureOrientation.detect(black, black, black, black));
        assertEquals(CaptureOrientation.ROTATE_180, CaptureOrientation.detect(green, black, yellow, red));
        assertEquals(CaptureOrientation.FLIP_Y, CaptureOrientation.detect(black, green, red, yellow));
        for (var mode : CaptureOrientation.values()) {
            var rgba = ByteBuffer.allocateDirect(24);
            double[] depth = {1,2,3,4,5,6};
            for (int i = 0; i < 6; i++) rgba.putInt(4 * i, i + 1);
            mode.correct(rgba, 2, 3);
            mode.correct(depth, 2, 3);
            int[] expected = switch (mode) {
                case ROTATE_180 -> new int[]{6,5,4,3,2,1};
                case FLIP_Y -> new int[]{5,6,3,4,1,2};
                default -> new int[]{1,2,3,4,5,6};
            };
            for (int i = 0; i < 6; i++) {
                assertEquals(expected[i], rgba.getInt(i * 4));
                assertEquals(expected[i], depth[i]);
            }
        }
    }

    @Test void darkroomTurnsTheWholeNegativeWithoutReversingChannelsOrChangingTheOriginal() throws Exception {
        var image = new BufferedImage(3, 3, BufferedImage.TYPE_INT_RGB);
        short[] raw = new short[27];
        for (int i = 0; i < 9; i++) image.setRGB(i % 3, i / 3, 0xff235000 + i);
        for (int i = 0; i < raw.length; i++) raw[i] = (short) i;
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        var shot = new Shot(Shot.Format.SQUARE, 2, Shot.Drive.STACK, .25, .75, 25);
        var source = new PhotoData(bytes.toByteArray(), 3, 3, 42, "camera",
                (w,h) -> new double[]{1,2,3,4,5,6,7,8,9}, new Exposure.Result(shot, 4, 100, raw, 65535));
        var rotated = PhotoLab.rotate180(source);
        var output = ImageIO.read(new ByteArrayInputStream(rotated.uploadCopy().pngBytes()));
        for (int i = 0; i < 9; i++) {
            assertEquals(0xff235008 - i, output.getRGB(i % 3, i / 3));
            for (int k = 0; k < 3; k++) assertEquals(24 - 3 * i + k, rotated.exposure().linear()[3 * i + k]);
        }
        assertArrayEquals(new double[]{9,8,7,6,5,4,3,2,1}, rotated.plane().field(3, 3));
        assertEquals(.75, rotated.shot().u());
        assertEquals(.25, rotated.shot().v());
        assertEquals(25, rotated.shot().lock());
        assertEquals(0, raw[0]);
        assertArrayEquals(bytes.toByteArray(), source.pngBytes());
    }
}
