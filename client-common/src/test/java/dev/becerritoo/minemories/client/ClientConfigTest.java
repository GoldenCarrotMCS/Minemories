package dev.becerritoo.minemories.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class ClientConfigTest {
    @Test void cacheDefaultsOffAndCapacityClamp(@TempDir Path dir) throws Exception {
        var file = dir.resolve("minemories.json");
        Files.writeString(file, "{}");
        var config = ClientConfig.load(file);
        assertEquals(512, config.mediaCacheMiB);
        config.mediaCacheMiB = 0;
        config.save();
        assertEquals(0, ClientConfig.load(file).mediaCacheMiB);
        config.mediaCacheMiB = 8192;
        config.save();
        assertEquals(2048, ClientConfig.load(file).mediaCacheMiB);
    }

    @Test void cameraDefaultsAndManualChoicesSurviveReload(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("minemories.json");
        Files.writeString(file, "{}");
        var config = ClientConfig.load(file);
        assertEquals(0, config.rearScale);
        assertEquals(PhotoCaptureMode.AUTO, config.photoCaptureMode);
        config.photoCaptureMode = PhotoCaptureMode.SAFE;
        assertEquals(CaptureOrientation.AUTO, config.cameraOrientation);
        assertFalse(config.rearStabilization);
        config.rearStabilization = true;
        config.rearScale = 2;
        config.cameraOrientation = CaptureOrientation.ROTATE_180;
        config.save();
        assertTrue(ClientConfig.load(file).rearStabilization);
        assertEquals(2, ClientConfig.load(file).rearScale);
        assertEquals(PhotoCaptureMode.SAFE, ClientConfig.load(file).photoCaptureMode);
        assertEquals(CaptureOrientation.ROTATE_180, ClientConfig.load(file).cameraOrientation);
    }

    @Test void invalidCaptureModeRestoresDetectionAndKeepsDesktopScale(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("minemories.json");
        Files.writeString(file, "{\"photoCaptureMode\":\"unknown\",\"rearScale\":4}");
        var loaded = ClientConfig.load(file);
        assertEquals(PhotoCaptureMode.AUTO, loaded.photoCaptureMode);
        assertEquals(4, loaded.rearScale);
    }

    @Test void preservesUnreadableConfigEvenAfterSave(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("minemories.json");
        for (String text : new String[]{"{", "null", "{\"configVersion\":5}"}) {
            Files.writeString(file, text);
            ClientConfig.load(file).save();
            assertEquals(text, Files.readString(file));
        }
    }

    @Test void createsAndMigrates(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("minemories.json");
        ClientConfig.load(file);
        assertTrue(Files.isRegularFile(file));
        Files.writeString(file, "{\"configVersion\":3,\"cleanHud\":false}");
        assertFalse(ClientConfig.load(file).cleanHud);
        assertTrue(Files.readString(file).contains("\"configVersion\": 4"));
    }
}
