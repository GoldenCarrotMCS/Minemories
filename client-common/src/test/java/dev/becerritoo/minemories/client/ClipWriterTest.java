package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Video;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static dev.becerritoo.minemories.client.MjpegAvi.*;
import static org.junit.jupiter.api.Assertions.*;

class ClipWriterTest {
    @TempDir Path folder;

    @Test void cinemaMatteMatchesPreviewAndDoesNotLeakIntoTheNextClip() {
        var image = new BufferedImage(16, HEIGHT, BufferedImage.TYPE_3BYTE_BGR);
        byte[] rgba = new byte[16 * HEIGHT * 4];
        java.util.Arrays.fill(rgba, (byte) 255);
        assertEquals(20, CinemaFrame.FLAT.inset(HEIGHT));
        assertEquals(138, CinemaFrame.SCOPE.inset(HEIGHT));
        assertEquals(CinemaFrame.WIDE, CinemaFrame.SCOPE.next());
        for (var orientation : CaptureOrientation.values()) {
            for (var matte : new CinemaFrame[]{CinemaFrame.SCOPE, CinemaFrame.FLAT, CinemaFrame.WIDE}) {
                ClipWriter.convert(rgba, image, orientation, matte);
                for (int row = 0; row < HEIGHT; row++) {
                    int expected = matte.visible((row + .5) / HEIGHT) ? 0xffffff : 0;
                    assertEquals(expected, image.getRGB(7, row) & 0xffffff);
                }
            }
        }
    }

    @Test void pausedLoopDisplaysClockFrameEvenWhenLaterFramesAreAlreadyDecoded() throws Exception {
        var buffer = new PlaybackBuffer(java.util.UUID.randomUUID(), Runnable::run);
        buffer.sync(new Video.Clock(60, 3, 34_000_000L, true, true), 0L);
        for (int index : new int[]{2, 0, 1}) {
            var image = new BufferedImage(Video.WIDTH, Video.HEIGHT, BufferedImage.TYPE_INT_RGB);
            var graphics = image.createGraphics();
            try {
                int gray = 30 + 90 * index;
                graphics.setColor(new java.awt.Color(gray, gray, gray));
                graphics.fillRect(0, 0, Video.WIDTH, Video.HEIGHT);
            } finally { graphics.dispose(); }
            buffer.offer(index, Video.jpeg(image));
        }
        assertEquals(210, buffer.poll(0L)[0] & 255, 2);
        assertNull(buffer.poll(900_000_000L));
        buffer.sync(new Video.Clock(60, 3, 51_000_000L, false, true), 1_000_000_000L);
        assertEquals(30, buffer.poll(1_000_000_000L)[0] & 255, 2);
        assertEquals(120, buffer.poll(1_017_000_000L)[0] & 255, 2);
        assertEquals(210, buffer.poll(1_034_000_000L)[0] & 255, 2);
        assertEquals(30, buffer.poll(1_050_000_000L)[0] & 255, 2);
        buffer.clear();
    }

    @Test void blackRecordingIsKeptAndItsLinkOpensOnlyTheRecordingDirectory() throws Exception {
        var writer = new ClipWriter(folder.resolve("相机 clips"), CaptureOrientation.NORMAL, () -> Long.MAX_VALUE);
        try {
            writer.ready.get(10, TimeUnit.SECONDS);
            assertTrue(writer.offer(0, ByteBuffer.allocate(WIDTH * HEIGHT * 4)));
        } finally {
            writer.stop(3);
        }
        var result = writer.result.get(10, TimeUnit.SECONDS);
        assertTrue(result.allBlack());
        assertTrue(Files.isRegularFile(result.path()));
        var message = ClipCapture.location(result.path());
        assertTrue(message.getString().contains(result.path().getFileName().toString()));
        var link = message.getSiblings().getFirst();
        assertEquals("[打开录像目录]", link.getString());
        var click = assertInstanceOf(net.minecraft.network.chat.ClickEvent.OpenFile.class, link.getStyle().getClickEvent());
        assertEquals(folder.resolve("相机 clips").toAbsolutePath(), click.file().toPath());
    }

    @Test
    void usesWallTimeAndLimitsDurationToThirtySeconds() {
        assertEquals(0, ClipTimeline.elapsedFrames(16_666_666L));
        assertEquals(1, ClipTimeline.elapsedFrames(16_666_667L));
        assertEquals(1, ClipTimeline.durationFrames(1));
        assertEquals(1, ClipTimeline.durationFrames(16_666_666L));
        assertEquals(2, ClipTimeline.durationFrames(16_666_667L));
        assertEquals(60, ClipTimeline.durationFrames(1_000_000_000L));
        assertEquals(1799, ClipTimeline.elapsedFrames(29_999_999_999L));
        assertEquals(1800, ClipTimeline.elapsedFrames(30_000_000_000L));
        assertEquals(1800, ClipTimeline.durationFrames(Long.MAX_VALUE));
    }

    @Test
    void combinesGpuRowOrderAndCameraOrientationOnce() {
        var image = new BufferedImage(2, 2, BufferedImage.TYPE_3BYTE_BGR);
        byte[] rgba = {1, 2, 3, 0, 4, 5, 6, 0, 7, 8, 9, 0, 10, 11, 12, 0};
        ClipWriter.convert(rgba, image, CaptureOrientation.NORMAL);
        assertEquals(0xff070809, image.getRGB(0, 0));
        assertEquals(0xff040506, image.getRGB(1, 1));
        ClipWriter.convert(rgba, image, CaptureOrientation.FLIP_Y);
        assertEquals(0xff010203, image.getRGB(0, 0));
        ClipWriter.convert(rgba, image, CaptureOrientation.ROTATE_180);
        assertEquals(0xff040506, image.getRGB(0, 0));
        assertEquals(0xff070809, image.getRGB(1, 1));
    }

    @Test
    void streamsRealJpegsAndPadsMissingFramesWithoutSpeedingUp() throws Exception {
        var writer = new ClipWriter(folder, CaptureOrientation.NORMAL, () -> Long.MAX_VALUE);
        try {
            writer.ready.get(10, TimeUnit.SECONDS);
            var rgba = ByteBuffer.allocate(WIDTH * HEIGHT * 4);
            for (int i = 0; i < rgba.capacity(); i += 4) rgba.put(i, (byte) 255);
            assertTrue(writer.offer(1, rgba));
            for (int i = 0; i < rgba.capacity(); i += 4) rgba.putInt(i, 0x0000ffff);
            assertTrue(writer.offer(30, rgba));
            assertFalse(writer.offer(1800, rgba));
        } finally {
            writer.stop(60);
            writer.stop(61);
        }
        var result = writer.result.get(10, TimeUnit.SECONDS);
        assertEquals(60, result.frames());
        assertEquals(58, result.repeated());
        assertFalse(result.storageFull());
        var video = ByteBuffer.wrap(Files.readAllBytes(result.path())).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals("RIFF", tag(video, 0));
        assertEquals(video.limit() - 8, video.getInt(4));
        assertEquals("AVI ", tag(video, 8));
        assertEquals(60, video.getInt(48));
        assertEquals(1, video.getInt(56));
        assertEquals(WIDTH, video.getInt(64));
        assertEquals(HEIGHT, video.getInt(68));
        assertEquals("MJPG", tag(video, 112));
        assertEquals(1, video.getInt(128));
        assertEquals(FPS, video.getInt(132));
        assertEquals(60, video.getInt(140));
        assertEquals("movi", tag(video, 220));
        int idx = 220 + video.getInt(216);
        assertEquals("idx1", tag(video, idx));
        assertEquals(60 * 16, video.getInt(idx + 4));
        for (int n : new int[]{0, 29, 30, 59}) {
            int entry = idx + 8 + 16 * n;
            int chunk = 220 + video.getInt(entry + 8);
            assertEquals("00dc", tag(video, chunk));
            assertEquals(0, chunk % 2);
            assertEquals(video.getInt(entry + 12), video.getInt(chunk + 4));
            var image = ImageIO.read(new ByteArrayInputStream(video.array(), chunk + 8, video.getInt(chunk + 4)));
            assertEquals(WIDTH, image.getWidth());
            assertEquals(HEIGHT, image.getHeight());
            int rgb = image.getRGB(100, 100);
            assertTrue(n < 30 ? (rgb >> 16 & 255) > 240 : (rgb & 255) > 240);
        }
    }

    @Test void sixtyDistinctFramesStayInOrderThroughRecordingAndProjection() throws Exception {
        var writer = new ClipWriter(folder, CaptureOrientation.NORMAL, () -> Long.MAX_VALUE);
        try {
            writer.ready.get(10, TimeUnit.SECONDS);
            var rgba = ByteBuffer.allocate(WIDTH * HEIGHT * 4);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            for (int i = 0; i < 60; i++) {
                java.util.Arrays.fill(rgba.array(), (byte) (i * 4));
                while (!writer.hasSpace() && System.nanoTime() < deadline && !writer.result.isDone()) Thread.sleep(1);
                assertTrue(writer.offer(i, rgba));
            }
        } finally { writer.stop(60); }
        var result = writer.result.get(10, TimeUnit.SECONDS);
        assertEquals(60, result.frames());
        assertEquals(0, result.repeated());
        var movie = ProjectionCopy.convert(result.path());
        assertEquals(60, movie.fps());
        assertEquals(60, movie.frames().length);
        var buffer = new PlaybackBuffer(java.util.UUID.randomUUID(), Runnable::run);
        buffer.sync(new dev.becerritoo.minemories.common.Video.Clock(60, 60, 0, false, false), 0);
        for (int i = 0; i < 60; i += 3) {
            for (int n = i; n < i + 3; n++) buffer.offer(n, movie.frames()[n]);
            for (int n = i; n < i + 3; n++) {
                long time = (n * 1_000_000_000L + 59) / 60;
                var pixels = buffer.poll(time);
                assertNotNull(pixels);
                assertEquals(n * 4, pixels[0] & 255, 1);
                assertNull(buffer.poll(time));
            }
        }
        assertTrue(buffer.expired(2_500_000_000L));
        // 仅供 CI 使用独立解码器验证，样片不进入发行包。
        var directory = Files.createDirectories(Path.of("build", "verification"));
        Files.copy(result.path(), directory.resolve("mira.avi"), StandardCopyOption.REPLACE_EXISTING);
    }

    @Test
    void preservesPanTimingAndEndpointOrderWhenMostFramesAreMissing() throws Exception {
        var pan = new CameraPan();
        pan.edit(true, new CameraPan.Angle(170, 0, 28));
        pan.insert(new CameraPan.Angle(180, 15, 70));
        pan.edit(false, new CameraPan.Angle(-170, 0, 40));
        pan.begin(false, 0);
        var writer = new ClipWriter(folder, CaptureOrientation.NORMAL, () -> Long.MAX_VALUE);
        long start = 9_000_000_000L;
        var timeline = new ClipTimeline(pan.seconds() * FPS, 0);
        try {
            writer.ready.get(10, TimeUnit.SECONDS);
            assertTrue(timeline.start(start, writer.hasSpace()));
            pan.writerReady(start);
            var rgba = ByteBuffer.allocate(WIDTH * HEIGHT * 4);
            // 三个合成灰阶画面分别代表起点、中点和终点。
            for (long elapsed : new long[]{0, pan.duration() / 2, pan.duration() - 100_000_000L}) {
                var sample = pan.sample(start + elapsed);
                assertEquals(elapsed == 0 ? 28 : elapsed == pan.duration() / 2 ? 70 : 40, sample.zoomMm());
                java.util.Arrays.fill(rgba.array(), (byte) Math.round((sample.yaw() - 170) * 12));
                int slot = timeline.slot(start + elapsed);
                if (slot == 294) {
                    // 模拟按停止时最后一张已提交，下一帧才读回。
                    timeline.stop(start + pan.duration(), slot);
                    assertTrue(timeline.awaitTail(start + pan.duration() + 50_000_000L, 1));
                }
                assertTrue(writer.offer(slot, rgba));
            }
        } finally {
            writer.stop(timeline.frames());
        }
        var result = writer.result.get(10, TimeUnit.SECONDS);
        assertEquals(300, result.frames());
        assertFalse(result.allBlack(), "首帧黑色不代表整段都是黑色");
        assertEquals(297, result.repeated());
        var video = ByteBuffer.wrap(Files.readAllBytes(result.path())).order(ByteOrder.LITTLE_ENDIAN);
        int index = 220 + video.getInt(216);
        for (int slot : new int[]{0, 149, 150, 293, 294, 299}) {
            int entry = index + 8 + 16 * slot;
            int chunk = 220 + video.getInt(entry + 8);
            var image = ImageIO.read(new ByteArrayInputStream(video.array(), chunk + 8, video.getInt(chunk + 4)));
            int gray = image.getRGB(20, 20) & 255;
            assertEquals(slot < 150 ? 0 : slot < 294 ? 120 : 240, gray, 2);
        }
    }

    private static String tag(ByteBuffer bytes, int offset) {
        return new String(bytes.array(), offset, 4, StandardCharsets.US_ASCII);
    }

    @Test
    void keepsCompleteChunksWhenDiskRunsLowAndPadsOddSizes() throws Exception {
        var free = new AtomicLong(Long.MAX_VALUE);
        Path path;
        try (var avi = new MjpegAvi(folder, free::get)) {
            assertTrue(avi.append(new byte[]{1, 2, 3}));
            free.set(RESERVE);
            assertFalse(avi.append(new byte[]{4, 5}));
            path = avi.finish();
        }
        var data = ByteBuffer.wrap(Files.readAllBytes(path)).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(1, data.getInt(48));
        assertEquals(3, data.getInt(228));
        assertEquals(0, data.get(235));
        assertEquals("idx1", tag(data, 236));
        assertEquals(4, data.getInt(252));
        assertEquals(3, data.getInt(256));
    }

    @Test
    void rejectsLowDiskAndDiscardsEmptyOrAbortedClips() throws Exception {
        var denied = new ClipWriter(folder, CaptureOrientation.NORMAL, () -> 0);
        var result = denied.result.get(10, TimeUnit.SECONDS);
        assertTrue(result.storageFull());
        assertNull(result.path());
        var empty = new ClipWriter(folder, CaptureOrientation.NORMAL, () -> Long.MAX_VALUE);
        empty.stop(1);
        assertNull(empty.result.get(10, TimeUnit.SECONDS).path());
        try (var avi = new MjpegAvi(folder, () -> Long.MAX_VALUE)) {
            assertTrue(avi.append(new byte[32]));
        }
        try (var paths = Files.list(folder)) { assertEquals(0, paths.count()); }
    }
}
