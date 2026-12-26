package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.CaptureSettings;
import dev.becerritoo.minemories.common.FilmStock;
import dev.becerritoo.minemories.common.Optics;
import dev.becerritoo.minemories.common.PhotoProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import static org.junit.jupiter.api.Assertions.*;

class PhotoStorageTest {
    @Test void simultaneousPhotosAreNeverOverwritten(@TempDir Path directory) throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> PhotoStorage.writeUnique(directory, "same", new byte[]{1}));
            var b = pool.submit(() -> PhotoStorage.writeUnique(directory, "same", new byte[]{2}));
            assertNotEquals(a.get(), b.get());
            assertArrayEquals(new byte[]{1}, Files.readAllBytes(a.get()));
            assertArrayEquals(new byte[]{2}, Files.readAllBytes(b.get()));
            assertTrue(Files.exists(directory.resolve("same_2.png")));
        }
    }

    @Test void metadataKeepsReadableSettingsAndDistinguishesTrackingFromInfinity() {
        var lens = Optics.dial(35, Optics.Mode.M, 3, 4, 2);
        var profile = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false, lens, FilmStock.PORTRAIT,
                new CaptureSettings(CaptureSettings.Meter.SPOT, 5500, CaptureSettings.Focus.MF, 0));
        var photo = new PhotoData(new byte[]{1}, 1, 1, 1L, profile.captureToken("test"));
        String metadata = PhotoStorage.metadataJson(photo, PhotoProfile.CLEAR);
        assertTrue(metadata.contains("\"stock\":\"PORTRAIT\",\"meter\":\"SPOT\""));
        assertTrue(metadata.contains("\"fNumber\":\"F5.6\",\"shutterDenominator\":500"));
        assertTrue(metadata.contains("\"isoValue\":400,\"handHeldSpeed\":60"));
        assertTrue(metadata.contains("\"hyperfocalMeters\":7."));
        assertTrue(metadata.contains("\"focusDm\":0,\"focus\":\"MF\""));
        assertTrue(metadata.contains("\"focusDm\":null,\"focus\":\"AFC\""));
        assertFalse(metadata.contains("Infinity"));
        assertFalse(metadata.contains("NaN"));
    }

    @Test void metadataSeparatesCaptureAndDevelopmentWithoutTokenOrLocation() {
        var photo = new PhotoData(new byte[] {1, 2}, 2, 1, 1234L, "secret-token");
        var selected = new PhotoProfile(PhotoProfile.Lens.CLEAR, -3, 0, 0, false, Optics.STANDARD, FilmStock.INSTANT,
                new CaptureSettings(CaptureSettings.Meter.OFF, 7000, CaptureSettings.Focus.AFC, 0));
        String metadata = PhotoStorage.metadataJson(photo, selected);
        int split = metadata.indexOf("\"developed\":");
        assertTrue(metadata.indexOf("\"profile\":") >= 0 && split > metadata.indexOf("\"profile\":"));
        assertTrue(metadata.substring(0, split).contains("\"kelvin\":5500,\"evStops\":0.0"));
        assertTrue(metadata.substring(split).contains("\"kelvin\":7000,\"evStops\":-1.5"));
        assertTrue(metadata.contains("\"width\": 2"));
        assertTrue(metadata.contains("\"cameraCapture\": true"));
        assertFalse(metadata.contains("secret-token"));
        assertFalse(metadata.contains("location"));
    }
}
