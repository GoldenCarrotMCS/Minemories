package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.PhotoProfile;
import dev.becerritoo.minemories.common.Protocol;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LinearDngTest {
    @Test void exportsIndependentSamplesForThirdPartyReaders() throws Exception {
        var dir = Files.createDirectories(Path.of("build/verification"));
        var image = new BufferedImage(256, 128, BufferedImage.TYPE_INT_RGB);
        var rgb = new short[256 * 128 * 3];
        for (int y = 0, i = 0; y < 128; y++) for (int x = 0; x < 256; x++) {
            image.setRGB(x, y, x << 16 | (y * 2) << 8 | 255 - x);
            rgb[i++] = (short) (x * 257);
            rgb[i++] = (short) (y * 513);
            rgb[i++] = (short) 12288;
        }
        var buffer = new ByteArrayOutputStream();
        ImageIO.write(image, "png", buffer);
        for (boolean multi : new boolean[]{false, true}) {
            var data = new PhotoData(buffer.toByteArray(), 256, 128, 1760000000000L, "local-token", null,
                    multi ? new Exposure.Result(Shot.DEFAULT, 4, 100, rgb, 12288) : null);
            try (var out = Files.newOutputStream(dir.resolve(multi ? "multi.dng" : "single.dng"))) {
                LinearDng.write(out, data);
            }
            assertNull(data.uploadCopy().exposure());
            assertArrayEquals(buffer.toByteArray(), data.uploadCopy().pngBytes());
        }
    }

    @Test void localFormatAndTokenAreIndependentOfPrint(@TempDir Path dir) throws Exception {
        var config = ClientConfig.load(dir.resolve("settings.json"));
        assertEquals(ClientConfig.LocalFormat.BOTH, config.localFormat);
        config.cycleFormat();
        assertEquals(ClientConfig.LocalFormat.PNG, ClientConfig.load(dir.resolve("settings.json")).localFormat);
        var source = new PhotoData(new byte[]{1}, 1, 1, 0, "local-token", null,
                new Exposure.Result(Shot.DEFAULT, 4, 100, new short[]{1,2,3}, 65535));
        var rendered = new PhotoData(new byte[]{5}, 1, 1, 0, "local-token");
        Files.writeString(dir.resolve("img.dng"), "old");
        PhotoStorage.export(dir, "img", rendered, source, PhotoProfile.CLEAR, ClientConfig.LocalFormat.BOTH);
        assertEquals("old", Files.readString(dir.resolve("img.dng")));
        assertArrayEquals(new byte[]{5}, Files.readAllBytes(dir.resolve("img_2.png")));
        assertEquals(2054, Files.size(dir.resolve("img_2.dng")));
        assertFalse(Files.readString(dir.resolve("img_2.json")).contains("local-token"));
        PhotoStorage.export(dir, "raw", rendered, source, PhotoProfile.CLEAR, ClientConfig.LocalFormat.DNG);
        assertFalse(Files.exists(dir.resolve("raw.png")));
        PhotoStorage.export(dir, "png", rendered, source, PhotoProfile.CLEAR, ClientConfig.LocalFormat.PNG);
        assertFalse(Files.exists(dir.resolve("png.dng")));
        assertThrows(IOException.class, () -> PhotoStorage.export(dir, "bad", rendered, rendered,
                PhotoProfile.CLEAR, ClientConfig.LocalFormat.BOTH));
        try (var files = Files.list(dir)) {
            assertFalse(files.anyMatch(f -> f.toString().endsWith(".tmp") || f.getFileName().toString().startsWith("bad")));
        }
        var packet = Protocol.encodeLocalSave("local-token");
        assertEquals("local-token", Protocol.decodeLocalSave(packet));
        assertThrows(Protocol.ProtocolException.class, () -> Protocol.decodeLocalSave(java.util.Arrays.copyOf(packet, packet.length+1)));
    }
}
