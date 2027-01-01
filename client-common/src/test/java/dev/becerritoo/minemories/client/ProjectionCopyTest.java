package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.common.WideFrame;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ProjectionCopyTest {
    @TempDir Path directory;

    @Test void readableLocalNamesNeverOverwriteAndRemainConvertible() throws Exception {
        Path source;
        try (var writer = new MjpegAvi(directory, () -> Long.MAX_VALUE, "River")) {
            assertTrue(writer.append(frame(Color.BLUE)));
            source = writer.finish();
        }
        assertEquals("River", LocalClip.read(source).author());
        assertTrue(ClipCapture.location(source).getString().contains("River"));
        byte[] original = Files.readAllBytes(source);
        var target = LocalClip.rename(directory, source, "雨后 车站");
        assertEquals("雨后 车站", LocalClip.read(target).title());
        assertEquals("River", LocalClip.read(target).author());
        assertArrayEquals(original, Files.readAllBytes(target));
        assertEquals(List.of(target), ProjectionCopy.choices(directory));
        assertEquals(1, ProjectionCopy.convert(target).frames().length);
        var duplicate = Files.copy(target, source);
        assertThrows(java.nio.file.FileAlreadyExistsException.class, () -> LocalClip.rename(directory, duplicate, "雨后 车站"));
        assertThrows(IOException.class, () -> LocalClip.rename(directory.resolve("other"), target, "台风"));
        assertThrows(IllegalArgumentException.class, () -> LocalClip.rename(directory, target, "../雨后"));
        assertEquals("未知作者", LocalClip.read(Path.of("MIRA_2024-01-22_01.02.03_2.avi")).author());
        assertNull(LocalClip.read(Path.of("MIRA_@.avi")));
    }

    @Test void onlyFinishedMiraMoviesAreSelectableAndConversionLeavesOriginalIntact() throws Exception {
        Path source;
        try (var writer = new MjpegAvi(directory, () -> Long.MAX_VALUE)) {
            byte[] red = frame(Color.RED), blue = frame(Color.BLUE);
            for (int i = 0; i < 60; i++) assertTrue(writer.append(i < 30 ? red : blue));
            assertTrue(ProjectionCopy.choices(directory).isEmpty());
            source = writer.finish();
        }
        Files.writeString(directory.resolve("other.avi"), "unsupported");
        assertEquals(List.of(source), ProjectionCopy.choices(directory));
        byte[] original = Files.readAllBytes(source);
        var movie = ProjectionCopy.convert(source);
        assertEquals(60, movie.fps());
        byte[][] images = movie.frames();
        assertEquals(Video.FPS, images.length);
        for (int i = 0; i < images.length; i++) {
            Color c = new Color(Video.read(images[i]).getRGB(100, 100));
            assertTrue((i < 30 ? c.getRed() : c.getBlue()) > 240);
        }
        var wide = ProjectionCopy.convert(source, () -> false, true);
        assertEquals(60, wide.fps());
        assertEquals(60, wide.frames().length);
        var first = dev.becerritoo.minemories.common.WideFrame.WIDE.read(wide.frames()[0]);
        assertEquals(640, first.getWidth());
        assertEquals(360, first.getHeight());
        assertTrue(new Color(first.getRGB(100, 100)).getRed() > 240);
        assertSame(wide.frames()[0], wide.frames()[29]);
        assertThrows(IOException.class, () -> ProjectionCopy.convert(source, () -> true, true));
        var hd = ProjectionCopy.convert(source, () -> false, WideFrame.HD);
        assertEquals(60, hd.fps());
        assertEquals(60, hd.frames().length);
        var full = WideFrame.HD.read(hd.frames()[0]);
        assertEquals(1280, full.getWidth());
        assertEquals(720, full.getHeight());
        assertTrue(new Color(full.getRGB(1270, 705)).getRed() > 240);
        assertSame(hd.frames()[0], hd.frames()[29]);
        assertTrue(new Color(WideFrame.HD.read(hd.frames()[30]).getRGB(1270, 705)).getBlue() > 240);
        assertArrayEquals(original, Files.readAllBytes(source));
        original[132] = 24;
        Files.write(source, original);
        assertEquals(24, ProjectionCopy.convert(source, () -> false, WideFrame.HD).fps());
        var legacy = ProjectionCopy.convert(source);
        assertEquals(24, legacy.fps());
        assertEquals(60, legacy.frames().length);
        original[216] ^= 1;
        Files.write(source, original);
        assertThrows(IOException.class, () -> ProjectionCopy.convert(source));
    }

    @Test void replayReusesJpegAfterDecodedFrameEvictionAndClearsWhenLeaving() throws Exception {
        var buffer = new PlaybackBuffer(java.util.UUID.randomUUID(), Runnable::run);
        buffer.sync(new Video.Clock(60, 45, 0, true, false), 0);
        var large = dev.becerritoo.minemories.common.WideFrame.WIDE.jpeg(new BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB));
        var small = Video.jpeg(new BufferedImage(320, 180, BufferedImage.TYPE_INT_RGB));
        buffer.offer(0, large, true);
        for (int i = 1; i < 45; i++) buffer.offer(i, small);
        assertNull(buffer.poll(0));
        assertTrue(buffer.replay(0));
        assertEquals(640 * 360, buffer.poll(0).length);
        buffer.offer(0, small);
        assertEquals(320 * 180, buffer.poll(0).length);
        buffer.clear();
        assertFalse(buffer.replay(0));
    }

    @Test void hdPlaybackWaitsForBothPartsAndReplacesCachedTiers() throws Exception {
        var wall = java.util.UUID.randomUUID();
        var buffer = new PlaybackBuffer(wall, Runnable::run);
        buffer.sync(new Video.Clock(60, 2, 0, true, false), 0);
        var jpeg = WideFrame.HD.jpeg(new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB));
        var packets = Video.hdPackets(wall, 0, java.util.Arrays.copyOf(jpeg, Video.BYTES + 5));
        buffer.hd(Video.decode(packets[1]));
        assertNull(buffer.poll(0));
        buffer.hd(Video.decode(packets[0]));
        assertNull(buffer.poll(0));
        buffer.hd(Video.decode(packets[1]));
        assertEquals(1280 * 720, buffer.poll(0).length);
        buffer.offer(0, WideFrame.WIDE.jpeg(new BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB)), true);
        assertEquals(640 * 360, buffer.poll(0).length);
        buffer.hd(Video.decode(Video.hdPackets(wall, 0, jpeg)[0]));
        assertEquals(1280 * 720, buffer.poll(0).length);
        buffer.clear();
        assertFalse(buffer.replay(0));
    }

    @Test void repeatedPausesRequireNewProgressToExtendTheWindow() {
        long second = 1_000_000_000L;
        assertEquals(60, ClipTransfer.pauseSeconds(0, 0));
        assertEquals(1, ClipTransfer.pauseSeconds(0, 60 * second - 1));
        assertEquals(0, ClipTransfer.pauseSeconds(0, 60 * second));
        assertEquals(0, ClipTransfer.pauseSeconds(0, 85 * second));
        assertEquals(59, ClipTransfer.pauseSeconds(85 * second, 86 * second));
    }

    @Test void resumeRequiresSameFrameBoundariesRateAndUnexpiredContent() {
        var movie = new Video.Movie(60, new byte[][]{{1, 2}, {3}});
        var first = new ClipTransfer(movie, null, 0);
        var interrupted = new ClipTransfer.Interrupted(first.id, first.digest, 100, "server-a");
        assertTrue(interrupted.sameServer("server-a"));
        assertFalse(interrupted.sameServer("server-b"));
        assertFalse(interrupted.sameServer(null));
        var next = new ClipTransfer(movie, interrupted, 99);
        assertEquals(first.id, next.id);
        assertEquals(21, next.remaining(1, false).bytes());
        assertEquals(0, next.remaining(2, false).bytes());
        assertNotEquals(first.id, new ClipTransfer(movie, interrupted, 100).id);
        assertNotEquals(first.id, new ClipTransfer(new Video.Movie(24, movie.frames()), interrupted, 1).id);
        var other = new Video.Movie(60, new byte[][]{{1}, {2, 3}});
        assertNotEquals(first.id, new ClipTransfer(other, interrupted, 1).id);
    }

    @Test void estimatesMatchEncodedPacketsAtEveryResumeOffsetAndAfterEachHdPrefix() {
        byte[] hd = new byte[Video.BYTES + 5], exact = new byte[Video.BYTES], tiny = {1};
        var movie = new Video.Movie(60, new byte[][]{hd, hd.clone(), hd, exact, tiny, tiny, hd, hd});
        var data = new ClipTransfer(movie, null, 0);
        for (boolean repeat : new boolean[]{false, true}) {
            for (int start = 0; start < movie.frames().length; start++) {
                var left = data.remaining(start, repeat);
                for (int i = start; i < movie.frames().length;) {
                    Video run = movie.repeat(data.id, i, repeat);
                    if (run != null) {
                        left = left.sent(run.encode().length);
                        i += run.uploadCount();
                    } else {
                        var parts = Video.hdPackets(data.id, i, movie.frames()[i]);
                        left = left.sent(parts[0].length);
                        if (parts.length == 2) {
                            var next = data.remaining(i + 1, repeat);
                            assertEquals(next.bytes() + parts[1].length, left.bytes());
                            assertEquals(next.packets() + 1, left.packets());
                            left = left.sent(parts[1].length);
                        }
                        i++;
                    }
                    assertEquals(data.remaining(i, repeat), left);
                }
                assertEquals(new ClipTransfer.Payload(0, 0), left);
            }
        }
    }

    @Test void etaUsesNegotiatedCompressionAndPacketBudgetAtCurrentRate() {
        byte[][] frames = new byte[Video.MAX][];
        java.util.Arrays.fill(frames, new byte[1024]);
        var transfer = new ClipTransfer(new Video.Movie(60, frames), null, 0);
        var legacy = transfer.remaining(0, false);
        assertEquals(30, legacy.seconds(1024));
        assertEquals(1, transfer.remaining(0, true).seconds(64));
        assertEquals(new ClipTransfer.Payload(22, 1), transfer.remaining(1200, true));
        assertEquals(0, transfer.remaining(Video.MAX, true).seconds(64));
        java.util.Arrays.fill(frames, new byte[2 * Video.BYTES]);
        transfer = new ClipTransfer(new Video.Movie(60, frames), null, 0);
        assertEquals(3, transfer.remaining(0, true).packets());
        assertEquals(3600, transfer.remaining(0, false).packets());
        assertEquals(2, transfer.remaining(Video.MAX - 2, false).seconds(64));
    }

    private static byte[] frame(Color color) throws Exception {
        var source = new BufferedImage(MjpegAvi.WIDTH, MjpegAvi.HEIGHT, BufferedImage.TYPE_INT_RGB);
        var g = source.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, source.getWidth(), source.getHeight());
        g.dispose();
        var out = new ByteArrayOutputStream();
        ImageIO.write(source, "JPEG", out);
        return out.toByteArray();
    }
}
