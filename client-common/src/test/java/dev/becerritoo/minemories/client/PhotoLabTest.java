package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.CaptureSettings;
import dev.becerritoo.minemories.common.PhotoProfile;
import dev.becerritoo.minemories.common.Optics;
import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.common.FilmStock;
import dev.becerritoo.minemories.common.FilmProcess;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import javax.imageio.ImageIO;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PhotoLabTest {
    @Test void lockedMeterSurvivesReframingRotationAndDevelopment() throws Exception {
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false, Optics.STANDARD,
                FilmStock.INSTANT, new CaptureSettings(CaptureSettings.Meter.SPOT, 5500, CaptureSettings.Focus.AFC, 0));
        var shot = Shot.DEFAULT.exposure(-1.0).point(.6, .5, 1.6).sizeStep(1).locked(35);
        assertTrue(Shot.canLock(profile));
        assertFalse(Shot.canLock(PhotoProfile.CLEAR));
        assertThrows(IllegalArgumentException.class, () -> shot.exposure(Double.NaN));
        assertEquals(-1, ViewfinderMeter.measure(new int[160 * 96], profile, shot, 1.6).correction());
        var bytes = new ByteArrayOutputStream();
        var image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 64; y++) for (int x = 0; x < 64; x++) image.setRGB(x, y, 0x555555);
        ImageIO.write(image, "png", bytes);
        for (boolean multi : new boolean[]{false, true}) {
            short[] raw = multi ? new short[64 * 64 * 3] : null;
            if (multi) java.util.Arrays.fill(raw, (short) 6000);
            var result = new Exposure.Result(multi ? shot.driveStep(1) : shot, multi ? 2 : 1, 0, raw, 65535);
            var photo = new PhotoData(bytes.toByteArray(), 64, 64, 1, profile.captureToken("test"), null, result);
            var rotated = PhotoLab.rotate180(photo);
            var proof = PhotoLab.proof(rotated);
            assertEquals(-1, proof.correction());
            var export = PhotoLab.develop(rotated, profile);
            assertEquals(proof.render(profile).getRGB(32, 32),
                    ImageIO.read(new ByteArrayInputStream(export.pngBytes())).getRGB(32, 32));
            assertTrue(PhotoStorage.metadataJson(export, profile).contains("\"aeLockEV\": -1.0"));
        }
    }

    @Test void trialStripsCompareTheSameNegativeWithoutChangingIsoOrRawPixels() throws Exception {
        var image = new BufferedImage(90, 60, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 60; y++) for (int x = 0; x < 90; x++) image.setRGB(x, y, x * 0x020202);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false, Optics.STANDARD, FilmStock.DAYLIGHT);
        assertEquals(FilmProcess.NORMAL, FilmProcess.PUSH.forStock(FilmStock.INSTANT));
        for (boolean multi : new boolean[]{false, true}) {
            short[] raw = multi ? new short[90 * 60 * 3] : null;
            if (multi) java.util.Arrays.fill(raw, (short) 6700);
            var data = new Exposure.Result(multi ? Shot.DEFAULT.driveStep(1) : Shot.DEFAULT, multi ? 2 : 1, 0, raw, 65535);
            var source = new PhotoData(bytes.toByteArray(), 90, 60, 1, profile.captureToken("film"), null, data);
            var proof = PhotoLab.proof(source);
            var strip = proof.strip(profile);
            int last = 0;
            for (var process : FilmProcess.values()) {
                var output = PhotoLab.develop(source, profile, process);
                int pixel = ImageIO.read(new ByteArrayInputStream(output.pngBytes())).getRGB(45, 30);
                assertEquals(pixel, strip.getRGB(15 + 30 * process.ordinal(), 30));
                assertTrue((pixel & 255) > last);
                last = pixel & 255;
                assertEquals(profile, output.profile());
                assertEquals(process, output.process());
                assertTrue(PhotoStorage.metadataJson(output, profile).contains("\"filmProcess\": \"" + process + "\""));
            }
            assertArrayEquals(bytes.toByteArray(), source.pngBytes());
            if (multi) assertEquals(6700, raw[0]);
        }
    }

    @Test void proofsUseTheSamePixelBudgetInBothOrientations() throws Exception {
        for (int width : new int[]{720, 1440}) {
            int height = 2160 - width;
            var bytes = new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", bytes);
            var proof = PhotoLab.proof(new PhotoData(bytes.toByteArray(), width, height, 1, "camera"));
            assertEquals(width == 720 ? 640 : 1280, proof.original().getWidth());
            assertEquals(height == 720 ? 640 : 1280, proof.original().getHeight());
        }
    }

    @Test void dialUsesConfirmedSceneTimerAndFilmSensitivity() {
        var state = new Protocol.DialState(Protocol.Scene.PORTRAIT, 10);
        var film = FilmStock.PORTRAIT;
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false,
                film.dial(85, Optics.Mode.A, 0, 2, 0), film);
        assertEquals("人像", Viewfinder.dialValue(Protocol.Dial.SCENE, profile, state));
        assertEquals("10 秒", Viewfinder.dialValue(Protocol.Dial.TIMER, profile, state));
        assertEquals("ISO 400 固定", Viewfinder.dialValue(Protocol.Dial.ISO, profile, state));
        assertEquals("F2", Viewfinder.dialValue(Protocol.Dial.APERTURE, profile, state));
    }

    @Test void telephotoMetersTheEntireProjectedImageIncludingTheEdges() {
        int[] pixels = new int[160 * 96];
        pixels[0] = 0xffffffff;
        var lens = Optics.dial(200, Optics.Mode.AUTO, 2, 2, 0);
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false, lens);
        var full = ViewfinderMeter.measure(pixels, profile);
        assertEquals(160 * 96 - 1, full.bins()[0]);
        assertEquals(1, full.bins()[31]);
        assertTrue(full.highlights()[0]);
    }

    @Test void telephotoKeepsNativeResolutionForProofAndExport() throws Exception {
        var image = new BufferedImage(170, 136, BufferedImage.TYPE_INT_RGB);
        image.setRGB(85, 68, 0xff884422);
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false,
                Optics.dial(85, Optics.Mode.AUTO, 2, 2, 0));
        var source = new PhotoData(out.toByteArray(), 170, 136, 1L, profile.captureToken("nonce"));
        assertEquals(170, PhotoLab.proof(source).original().getWidth());
        var developed = PhotoLab.develop(source, profile);
        assertEquals(170, developed.width());
        assertEquals(136, developed.height());
        var result = ImageIO.read(new ByteArrayInputStream(developed.pngBytes()));
        assertEquals(0xff884422, result.getRGB(85, 68));
    }

    @Test void developFromOriginalWithoutChangingSession() throws Exception {
        var image = new BufferedImage(640, 320, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(1, 1, 0xffccaabb);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        var original = new PhotoData(bytes.toByteArray(), 640, 320, 123L, "session");
        assertEquals(640, PhotoLab.proof(original).original().getWidth());
        var result = PhotoLab.develop(original, new PhotoProfile(PhotoProfile.Lens.SILVER, 0, 0, 0, false));
        assertEquals("session", result.cameraCaptureToken());
        assertEquals(123L, result.capturedAtEpochMillis());
        BufferedImage developed = ImageIO.read(new ByteArrayInputStream(result.pngBytes()));
        assertEquals(640, developed.getWidth());
        int pixel = developed.getRGB(1, 1);
        assertEquals((pixel >> 16) & 255, pixel & 255);
        assertArrayEquals(bytes.toByteArray(), original.pngBytes());
        assertSame(original, PhotoLab.develop(original, PhotoProfile.CLEAR));
    }

    @Test void darkroomAndExportMeterRawNegativeBeforeDepthAndPreserveOriginal() throws Exception {
        var raw = new BufferedImage(101, 101, BufferedImage.TYPE_INT_RGB);
        // 点测光圈内全黑，圈外亮灰。远处同一平面的散景会把亮灰带入测光圈。
        for (int y = 0; y < 101; y++) for (int x = 0; x < 101; x++)
            if (Math.hypot(x - 50, y - 50) > 10.1) raw.setRGB(x, y, 0xc0c0c0);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(raw, "png", bytes);
        var settings = new CaptureSettings(CaptureSettings.Meter.SPOT, 5500, CaptureSettings.Focus.MF, 20);
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false,
                new Optics(85, Optics.Mode.A, 0, 4, 0), FilmStock.INSTANT, settings);
        DepthPlane plane = (w, h) -> {
            double[] field = new double[w * h];
            java.util.Arrays.fill(field, 100);
            return field;
        };
        var source = new PhotoData(bytes.toByteArray(), 101, 101, 42, profile.captureToken("session"), plane);
        var proof = PhotoLab.proof(source);
        assertEquals(2, proof.correction());
        assertTrue(settings.correction(proof.focused()) < proof.correction());
        int preview = proof.render(profile).getRGB(50, 50);
        assertTrue((preview & 255) > 100);
        assertEquals(0xff000000, proof.original().getRGB(50, 50));
        var output = ImageIO.read(new ByteArrayInputStream(PhotoLab.develop(source, profile).pngBytes()));
        assertEquals(preview, output.getRGB(50, 50));
    }

    @Test void depthAndLensSamplingPreserveUnsignedLinearHeadroomAndLeaveTheNegativeAlone() throws Exception {
        var settings = new CaptureSettings(CaptureSettings.Meter.OFF, 6500, CaptureSettings.Focus.MF, 20);
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, -4, 0, 0, false,
                new Optics(85, Optics.Mode.A, 0, 4, 0), FilmStock.INSTANT, settings);
        int center = 50 * 101 + 50;
        short[] values = new short[101 * 101 * 3];
        java.util.Arrays.fill(values, (short) 40000);
        java.util.Arrays.fill(values, center * 3, center * 3 + 3, (short) 0);
        java.util.Arrays.fill(values, 0, 3, (short) 0);
        var original = values.clone();
        var shot = new Shot(Shot.Format.SQUARE, 1, Shot.Drive.BRACKET, .5, .5, -1);
        var data = new Exposure.Result(shot, 3, 100, values, 12288);
        DepthPlane plane = (w, h) -> {
            double[] field = new double[w * h];
            java.util.Arrays.fill(field, 100);
            field[0] = 2; // 角落合焦，只会受离轴重采样影响。
            return field;
        };
        var source = new PhotoData(new byte[0], 101, 101, 42, profile.captureToken("session"), plane, data);
        var proof = PhotoLab.proof(source);
        assertTrue(proof.linear().sample(center, 1) > 32767);
        assertTrue(proof.linear().sample(0, 1) > data.white());
        assertNotEquals(proof.linear().sample(0, 0), proof.linear().sample(0, 2));
        var output = ImageIO.read(new ByteArrayInputStream(PhotoLab.develop(source, profile).pngBytes()));
        int pixel = output.getRGB(50, 50);
        assertEquals(proof.render(profile).getRGB(50, 50), pixel);
        assertTrue((pixel >> 16 & 255) > (pixel & 255));
        assertArrayEquals(original, values);
    }

    @Test void viewfinderUploadsLinearExposureAndRgbInsteadOfHudTint() {
        var warm = new PhotoProfile(PhotoProfile.Lens.AMBER, 2, 1, 0, false, Optics.STANDARD, FilmStock.DAYLIGHT,
                new CaptureSettings(CaptureSettings.Meter.MATRIX, 6500, CaptureSettings.Focus.AFC, 0));
        var data = ByteBuffer.allocate(64);
        var projection = new Matrix4f().setPerspective(1, 1, 256, 0.05f, true);
        GpuViewfinder.parameters(data, warm, 1, 5, true, 1920, projection, true);
        assertEquals(64, data.position());
        assertEquals(4, data.getFloat(0));
        assertEquals(warm.whiteBalanceRed(), data.getFloat(4), 1e-6);
        assertEquals(warm.whiteBalanceBlue(), data.getFloat(8), 1e-6);
        assertEquals(1, data.getFloat(12));
        assertEquals(0, data.getFloat(36)); // 35 mm AUTO + AF-C
        assertEquals(1, data.getFloat(40));
        assertEquals(1, data.getFloat(44));
        var cool = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, -1, 0, false,
                new Optics(85, Optics.Mode.M, 0, 4, 0), FilmStock.INSTANT,
                new CaptureSettings(CaptureSettings.Meter.MATRIX, 4500, CaptureSettings.Focus.MF, 0));
        GpuViewfinder.parameters(data.clear(), cool, 2, cool.settings().meters(), false, 1920, projection, true);
        assertEquals(1, data.getFloat(0)); // M 不应用自动测光补偿
        assertTrue(data.getFloat(4) < 1 && data.getFloat(8) > 1);
        assertEquals(0, data.getFloat(12));
        assertEquals(0, data.getFloat(28)); // MF 无穷远
        assertTrue(Float.isFinite(data.getFloat(32)) && data.getFloat(32) > 0);
    }

    @Test void macroAndTelephotoUseDistinctFocusLimitsInHudAndShaderParameters() {
        var projection = new Matrix4f().setPerspective(1, 1, 256, 0.05f, true);
        var focus = CameraAimController.FocusSnapshot.initial().update(0.2);
        for (int mm : new int[]{100, 200}) {
            var lens = Optics.dial(mm, Optics.Mode.A, 0, 2, 0);
            var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false, lens);
            var data = ByteBuffer.allocate(64);
            GpuViewfinder.parameters(data, profile, 0, focus.target(profile.settings()), true, 1920, projection, true);
            assertEquals(mm == 100, focus.sharp(profile.settings(), lens.minimumDistance()));
            assertEquals(mm == 100 ? 5f : 0.5f, data.getFloat(24));
            assertEquals(data.getFloat(24), data.getFloat(28));
        }
    }

    @Test void fractionalZoomDrivesWorldProjectionBlurAndVignetteWithoutChangingTheDial() {
        var lens = new Optics(28, Optics.Mode.AUTO, 2, 2, 0);
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, true, lens);
        var projection = new Matrix4f().setPerspective(1, 1, 256, .05f, true);
        double previousFov = 180, previousBlur = 0, previousHyper = 0;
        for (double mm = 28; mm <= 70; mm += .25) {
            float fov = Optics.projectedFov(70, mm);
            assertTrue(fov < previousFov);
            previousFov = fov;
            var data = ByteBuffer.allocate(96);
            GpuViewfinder.parameters(data, profile, 0, 5, false, 1920, projection, true, mm);
            GpuViewfinder.sensor(data.position(80), profile, 0, Shot.DEFAULT, 16.0 / 9, mm);
            assertTrue(data.getFloat(32) > previousBlur);
            previousBlur = data.getFloat(32);
            assertTrue(data.getFloat(84) >= .109 && data.getFloat(84) <= .131);
            double hyper = lens.depthRange(5, mm).hyperfocal();
            assertTrue(hyper > previousHyper);
            previousHyper = hyper;
            if (mm == 28 || mm == 40 || mm == 55 || mm == 70) {
                var stop = new Optics((int) mm, Optics.Mode.AUTO, 2, 2, 0);
                assertEquals(Optics.fieldOfView(70, stop.mm()), fov);
                assertEquals(stop.blurScale(5, 1920), previousBlur, 1e-4);
                assertEquals(stop.vignetteStrength(), data.getFloat(84), 1e-6);
            }
        }
        assertEquals(.1125, lens.vignetteStrength(47.5), 1e-8);
        assertEquals(28, profile.optics().mm());
        assertThrows(IllegalArgumentException.class, () -> new Optics(49, Optics.Mode.AUTO, 2, 2, 0));
    }

    @Test void viewfinderReconstructsReversedDepthAndKeepsLockedFocusAcrossRecomposition() {
        var settings = new CaptureSettings(CaptureSettings.Meter.OFF, 5500, CaptureSettings.Focus.AFS, 50);
        var lens = new Optics(85, Optics.Mode.A, 0, 4, 0);
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false, lens, FilmStock.INSTANT, settings);
        var focus = CameraAimController.FocusSnapshot.initial().update(30);
        for (boolean zeroToOne : new boolean[]{false, true}) {
            var projection = new Matrix4f().setPerspective(1, 1, 256, 0.05f, zeroToOne);
            var data = ByteBuffer.allocate(64);
            GpuViewfinder.parameters(data, profile, 0, focus.target(settings), true, 1920, projection, zeroToOne);
            assertEquals(0.2, data.getFloat(28), 1e-6);
            assertEquals(lens.blurScale(5, 1920), data.getFloat(32), 1e-4);
            assertEquals(Optics.MAX_BLUR_RADIUS, data.getFloat(36));
            for (float distance : new float[]{5, 30}) {
                var clip = projection.transform(new org.joml.Vector4f(0, 0, -distance, 1));
                float ndc = clip.z / clip.w;
                float raw = zeroToOne ? ndc : ndc * 0.5f + 0.5f;
                float diopters = raw * data.getFloat(16) + data.getFloat(20);
                assertEquals(1 / distance, diopters, 1e-5);
                float coc = Math.abs(diopters - data.getFloat(28)) * data.getFloat(32);
                assertEquals(distance == 5, coc <= data.getFloat(52));
            }
        }
    }

    @Test void stackedProofAndExportFollowRotatedSampleCounts() throws Exception {
        var high = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false, new Optics(35, Optics.Mode.M, 4, 6, 6));
        var shot = new Shot(Shot.Format.SQUARE, 1, Shot.Drive.STACK, .5, .5, -1);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB), "png", bytes);
        short[] raw = new short[32 * 32 * 3];
        java.util.Arrays.fill(raw, (short) 1024);
        byte[] counts = new byte[32 * 32];
        java.util.Arrays.fill(counts, 0, 512, (byte) 1);
        java.util.Arrays.fill(counts, 512, 1024, (byte) 4);
        var data = new Exposure.Result(shot, 4, 100, raw, 65535, counts);
        var source = new PhotoData(bytes.toByteArray(), 32, 32, 1, high.captureToken("stack"), null, data);
        var rotated = PhotoLab.rotate180(source);
        var proof = PhotoLab.proof(rotated);
        assertEquals(1, counts[0]);
        assertEquals(4, proof.samples()[0]);
        assertEquals(1, proof.samples()[1023]);
        assertArrayEquals(new byte[]{4, 4, 1, 1}, high.optics().sampleCounts(proof.samples(), 32, 32, 2, 2));
        var preview = proof.render(high);
        var single = high.developLinear(proof.linear(), 0);
        var export = ImageIO.read(new ByteArrayInputStream(PhotoLab.develop(rotated, high).pngBytes()));
        int changed = 0;
        for (int y = 0; y < 32; y++) for (int x = 0; x < 32; x++) {
            assertEquals(preview.getRGB(x, y), export.getRGB(x, y));
            if (y >= 16) assertEquals(single.getRGB(x, y), export.getRGB(x, y));
            else if (single.getRGB(x, y) != export.getRGB(x, y)) changed++;
        }
        assertTrue(changed > 0);
    }

    @Test void sensorUniformIncludesCropAndLensFalloff() {
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 2, 0, 0, true);
        var shot = new Shot(Shot.Format.SQUARE, 1, Shot.Drive.SINGLE, .5, .5, -1);
        var data = ByteBuffer.allocate(96).position(80);
        GpuViewfinder.sensor(data, profile, 0, shot, 2);
        assertEquals(96, data.position());
        assertEquals(1 / (.35 * 1.35), data.getFloat(80), 1e-6);
        assertEquals(profile.optics().vignetteStrength(), data.getFloat(84), 1e-6);
        assertEquals(.5f, data.getFloat(88));
        assertEquals(1f, data.getFloat(92));
        GpuViewfinder.sensor(data.position(80), PhotoProfile.CLEAR, 0, null, 2);
        assertEquals(0f, data.getFloat(80));
        assertEquals(0f, data.getFloat(84));
        assertEquals(1f, data.getFloat(88));
    }

    @Test void meterPreviewUsesTheProductionPreviewPathForExposure() {
        int[] pixels = new int[160 * 96];
        java.util.Arrays.fill(pixels, 0xc0c0c0);
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 2, 0, 0, false);
        var sample = ViewfinderMeter.measure(pixels, profile);
        var image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, pixels[0]);
        profile.developPreview(image, 0);
        int code = image.getRGB(0, 0) & 255;
        assertTrue(code > 192 && code < 248);
        assertEquals(pixels.length, sample.bins()[code >> 3]);
        assertEquals(100, sample.clipped());
        java.util.Arrays.fill(pixels, 0xff0000);
        var red = ViewfinderMeter.measure(pixels, PhotoProfile.CLEAR);
        assertEquals(100, red.clipped());
        assertTrue(red.highlights()[0]);
        assertEquals(0, ViewfinderMeter.measure(pixels,
                new PhotoProfile(PhotoProfile.Lens.CLEAR, -2, 0, 0, false)).clipped());
    }

    @Test void staleMeterCallbacksCannotRestoreExitedPreviewState() {
        var status = new Protocol.CameraStatus(PhotoProfile.CLEAR, 1, 1, 1);
        assertTrue(ViewfinderMeter.acceptsSample(4, 4, true, status, status));
        assertFalse(ViewfinderMeter.acceptsSample(3, 4, true, status, status));
        assertFalse(ViewfinderMeter.acceptsSample(4, 4, false, status, status));
        assertFalse(ViewfinderMeter.acceptsSample(4, 4, true, status,
                new Protocol.CameraStatus(PhotoProfile.CLEAR, 1, 1, 1)));
    }
}
