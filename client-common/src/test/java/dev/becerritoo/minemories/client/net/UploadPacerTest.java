package dev.becerritoo.minemories.client.net;

import dev.becerritoo.minemories.client.ImageEncoder;
import dev.becerritoo.minemories.client.PhotoData;
import dev.becerritoo.minemories.common.MapPaletteCodec;
import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.common.Video;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class UploadPacerTest {
    private static final UUID ID = new UUID(1, 2);

    @Test void pressureSlowsImmediatelyRecoveryRequiresThreeGoodSamples() {
        var pacer = new UploadPacer(0);
        long second = 1_000_000_000L;
        for (int n = 0; n < 3; n++) {
            var request = pacer.probe(n * second);
            pacer.sample(ID, 64, n * second);
            assertEquals(640, pacer.rate());
            pacer.sample(request, 1024, n * second + 50_000_000L);
        }
        assertEquals(1024, pacer.rate());
        pacer.sample(pacer.probe(3 * second), 1024, 3 * second + 200_000_000L);
        assertEquals(256, pacer.rate());
        pacer.sample(pacer.probe(4 * second), 1024, 4 * second + 400_000_000L);
        assertEquals(64, pacer.rate());
        for (int n = 5; n < 8; n++)
            pacer.sample(pacer.probe(n * second), 1024, n * second + 50_000_000L);
        assertEquals(256, pacer.rate());
        pacer.sample(pacer.probe(8 * second), 128, 8 * second + 50_000_000L);
        assertEquals(128, pacer.rate());
        pacer.probe(9 * second);
        assertNull(pacer.probe(10 * second));
        pacer.probe(11 * second);
        assertEquals(64, pacer.rate());
        pacer.probe(42 * second);
        assertEquals(640, pacer.rate());
        var legacy = new UploadPacer(0);
        legacy.probe(0);
        legacy.probe(3 * second);
        assertEquals(640, legacy.rate());
    }

    @Test void callbacksCannotDoubleSpendOrCatchUpAfterAStall() {
        var budget = new UploadPacer(0);
        for (long now : new long[]{0, 10_000_000_000L}) {
            assertTrue(budget.acquire(32768, now));
            assertTrue(budget.acquire(UploadPacer.CAPACITY - 32768, now));
            assertFalse(budget.acquire(1, now));
        }
        assertFalse(budget.acquire(16385, 10_025_000_000L));
        assertTrue(budget.acquire(16384, 10_025_000_000L));
        assertFalse(budget.acquire(1, 10_025_000_000L));
    }

    @Test void weakConnectionCanAccumulatePhotoCreditAlongsideTinyVideoPackets() {
        var pacer = new UploadPacer(0);
        pacer.sample(pacer.probe(0), 64, 0);
        assertEquals(64, pacer.rate());
        assertTrue(pacer.acquire(32768, 0));
        assertTrue(pacer.acquire(UploadPacer.CAPACITY - 32768, 0));
        int photo = Protocol.encodeUploadChunk(1, 0, new byte[Protocol.CHUNK_BYTES]).length;
        int sent = 0;
        for (int tick = 1; tick <= 80; tick++) {
            long now = tick * 50_000_000L;
            if (sent < 10 && pacer.acquire(photo, now)) sent++;
            if (sent < 10) {
                for (int i = 0; i < 3; i++) assertFalse(pacer.acquireVideo(1024, now, true));
            }
        }
        assertEquals(10, sent);
        assertTrue(pacer.acquireVideo(1024, 4_000_000_000L, false));
    }

    @Test void comparePayloadsAndSimulateConcurrentMaximumUploads() throws Exception {
        var photo = scene(1280, 720);
        var png = new ByteArrayOutputStream();
        ImageIO.write(photo, "png", png);
        var encoded = ImageEncoder.prepare(new PhotoData(png.toByteArray(), 1280, 720, 0, "camera"),
                new ImageEncoder.Limits(512000, 204800, 1920, 1080, .95f));
        byte[] oldPhoto = baseline(photo, .95f), newPhoto = encoded.bytes();
        samePixels(oldPhoto, newPhoto);
        var frame = scene(Video.WIDTH, Video.HEIGHT);
        byte[] oldFrame = baseline(frame, .82f), newFrame = Video.jpeg(frame);
        samePixels(oldFrame, newFrame);

        var frames = new byte[60][];
        Arrays.fill(frames, newFrame);
        var movie = new Video.Movie(60, frames);
        int legacy = 0, compact = 0;
        for (int i = 0; i < frames.length; i++) legacy += movie.upload(ID, i, false).encode().length;
        for (int i = 0; i < frames.length;) {
            var part = movie.upload(ID, i, true);
            compact += part.encode().length;
            i += part.uploadCount();
        }
        assertTrue(compact < legacy / 30);

        int photoPacket = Protocol.encodeUploadChunk(1, 0, new byte[Protocol.CHUNK_BYTES]).length;
        int videoPacket = new Video(Video.UPLOAD, ID, 0, new byte[Video.BYTES]).encode().length;
        int oldPeak = 4 * photoPacket + 3 * videoPacket;
        int remaining = 512000 + MapPaletteCodec.MURAL_PIXEL_COUNT;
        int count = (remaining + Protocol.CHUNK_BYTES - 1) / Protocol.CHUNK_BYTES;
        int begin = Protocol.encodeUploadBegin(new Protocol.UploadBegin(1, "ticket", 512000, count, "",
                false, encoded.instaxPixels(), MapPaletteCodec.MURAL_PIXEL_COUNT)).length;
        var budget = new UploadPacer(0);
        int peak = 0, photoMs = -1, framesLeft = Video.MAX, ms = 0;
        assertTrue(budget.acquire(begin, 0));
        for (; ms < 90000 && (remaining > 0 || framesLeft > 0); ms += 50) {
            long now = ms * 1_000_000L;
            int sent = ms == 0 ? begin : 0;
            while (remaining > 0) {
                int payload = Math.min(remaining, Protocol.CHUNK_BYTES);
                int size = photoPacket - Protocol.CHUNK_BYTES + payload;
                if (!budget.acquire(size, now)) break;
                sent += size;
                remaining -= payload;
                if (remaining == 0) photoMs = ms;
            }
            for (int n = 0; n < 3 && framesLeft > 0 && budget.acquireVideo(videoPacket, now, remaining > 0); n++) {
                sent += videoPacket;
                framesLeft--;
            }
            peak = Math.max(peak, sent);
        }
        assertTrue(photoMs >= 0 && photoMs < 5000);
        assertEquals(0, framesLeft);
        assertTrue(ms < 80000);
        assertTrue(peak <= UploadPacer.CAPACITY && peak < oldPeak / 2);
        var report = Path.of("build/verification/upload.tsv");
        Files.createDirectories(report.getParent());
        Files.writeString(report, "metric\tdev59\tdev60\n"
                + "photo_jpeg_bytes\t" + oldPhoto.length + "\t" + newPhoto.length
                + "\nframe_jpeg_bytes\t" + oldFrame.length + "\t" + newFrame.length
                + "\nidentical_60_frames_bytes_same_jpeg\t" + legacy + "\t" + compact
                + "\npeak_data_bytes_per_tick\t" + oldPeak + "\t" + peak
                + "\nmax_photo_done_ms\t-\t" + photoMs + "\ncombined_done_ms\t-\t" + ms + "\n");
    }

    private static BufferedImage scene(int w, int h) {
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++)
            image.setRGB(x, y, (x / 16 * 7 % 256 << 16) | (y / 16 * 5 % 256 << 8) | (x + y) / 16);
        return image;
    }

    private static byte[] baseline(BufferedImage image, float quality) throws Exception {
        var writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        var bytes = new ByteArrayOutputStream();
        try (var stream = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(stream);
            var param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally { writer.dispose(); }
        return bytes.toByteArray();
    }

    private static void samePixels(byte[] old, byte[] optimized) throws Exception {
        assertTrue(optimized.length < old.length);
        var a = ImageIO.read(new ByteArrayInputStream(old));
        var b = ImageIO.read(new ByteArrayInputStream(optimized));
        assertEquals(a.getWidth(), b.getWidth());
        assertEquals(a.getHeight(), b.getHeight());
        int w = a.getWidth(), h = a.getHeight();
        assertArrayEquals(a.getRGB(0, 0, w, h, null, 0, w), b.getRGB(0, 0, w, h, null, 0, w));
    }
}
