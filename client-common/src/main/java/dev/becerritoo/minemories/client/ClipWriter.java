package dev.becerritoo.minemories.client;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.LongSupplier;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageOutputStream;

import static dev.becerritoo.minemories.client.MjpegAvi.*;

/** 渲染线程只交付已就绪的 RGBA 帧。慢磁盘或编码器最多占用四个帧槽。 */
final class ClipWriter {
    record Result(Path path, int frames, int repeated, boolean storageFull, boolean allBlack) { }
    private record Frame(int slot, Future<Encoded> encoded) { }
    private record Encoded(byte[] source, byte[] jpeg, boolean black) { }
    private static final int SLOTS = 4;
    private final java.util.concurrent.ExecutorService codecs = Executors.newFixedThreadPool(
            Math.min(2, Runtime.getRuntime().availableProcessors()), Thread.ofPlatform().daemon().name("MIRA JPEG ", 0).factory());
    private final CaptureOrientation orientation;
    private final CinemaFrame framing;
    private volatile boolean checkBlack = true;
    private final ArrayBlockingQueue<byte[]> free = new ArrayBlockingQueue<>(SLOTS);
    private final ArrayBlockingQueue<Frame> pending = new ArrayBlockingQueue<>(SLOTS + 1);
    final CompletableFuture<Result> result = new CompletableFuture<>();
    final CompletableFuture<Void> ready = new CompletableFuture<>();
    private boolean stopped;

    ClipWriter(Path folder, CaptureOrientation orientation, LongSupplier available) {
        this(folder, orientation, available, CinemaFrame.WIDE);
    }

    ClipWriter(Path folder, CaptureOrientation orientation, LongSupplier available, CinemaFrame framing) {
        this(folder, orientation, available, framing, null);
    }

    ClipWriter(Path folder, CaptureOrientation orientation, LongSupplier available, CinemaFrame framing, String author) {
        this.orientation = orientation;
        this.framing = framing;
        // 正常退出时让写入线程补完索引。它只接收有界队列，不调用游戏或 GPU 接口。
        Thread.ofPlatform().name("MIRA video").daemon(false).start(() -> {
            try { result.complete(write(folder, available, author)); }
            catch (Throwable error) { result.completeExceptionally(error); }
            finally { codecs.shutdownNow(); ready.complete(null); }
        });
    }

    boolean hasSpace() { return !stopped && !result.isDone() && !free.isEmpty(); }

    boolean offer(int slot, ByteBuffer rgba) {
        if (stopped || result.isDone() || slot < 0 || slot >= LIMIT) return false;
        byte[] bytes = free.poll();
        if (bytes == null) return false;
        rgba.get(0, bytes);
        try {
            pending.add(new Frame(slot, codecs.submit(() -> encode(bytes))));
        } catch (java.util.concurrent.RejectedExecutionException closed) {
            return false;
        }
        return true;
    }

    void stop(int frames) {
        if (stopped) return;
        stopped = true;
        pending.add(new Frame(Math.clamp(frames, 0, LIMIT), null));
    }

    private Encoded encode(byte[] rgba) throws IOException {
        var image = IMAGES.get();
        boolean black = checkBlack && CapturePixels.allBlack(ByteBuffer.wrap(rgba));
        convert(rgba, image, orientation, framing);
        var jpeg = ImageIO.getImageWritersByFormatName("jpeg").next();
        try {
            var options = jpeg.getDefaultWriteParam();
            options.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            options.setCompressionQuality(.90f);
            var encoded = new ByteArrayOutputStream(512 << 10);
            try (var output = new MemoryCacheImageOutputStream(encoded)) {
                jpeg.setOutput(output);
                jpeg.write(null, new IIOImage(image, null, null), options);
            }
            return new Encoded(rgba, encoded.toByteArray(), black);
        } finally { jpeg.dispose(); }
    }

    private static final ThreadLocal<BufferedImage> IMAGES = ThreadLocal.withInitial(
            () -> new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_3BYTE_BGR));

    private Result write(Path folder, LongSupplier available, String author) throws Exception {
        try (var avi = new MjpegAvi(folder, available, author)) {
            if (available.getAsLong() <= RESERVE) return new Result(null, 0, 0, true, false);
            for (int n = 0; n < SLOTS; n++) free.add(new byte[WIDTH * HEIGHT * 4]);
            ready.complete(null);
            int originals = 0;
            boolean full = false;
            byte[] previous = null;
            // 并行转码，按采集顺序写入。写完才还槽位，限制慢盘下的积压。
            while (true) {
                var frame = pending.poll(35, java.util.concurrent.TimeUnit.SECONDS);
                if (frame == null) break;
                while (previous != null && avi.count() < frame.slot) {
                    if (!avi.append(previous)) { full = true; break; }
                }
                if (full || frame.encoded == null) break;
                var encoded = frame.encoded.get();
                free.add(encoded.source);
                if (frame.slot < avi.count()) continue;
                previous = encoded.jpeg;
                int before = avi.count();
                do {
                    if (!avi.append(previous)) { full = true; break; }
                } while (avi.count() <= frame.slot);
                if (avi.count() > before) {
                    checkBlack &= encoded.black;
                    originals++;
                }
                if (full) break;
            }
            return new Result(avi.count() == 0 ? null : avi.finish(), avi.count(), avi.count() - originals,
                    full, avi.count() > 0 && checkBlack);
        }
    }

    /** GPU 读回为自下而上的 RGBA，将行序与相机方向一次合并成 JPEG 的 BGR。 */
    static void convert(byte[] rgba, BufferedImage image, CaptureOrientation orientation) {
        convert(rgba, image, orientation, CinemaFrame.WIDE);
    }

    static void convert(byte[] rgba, BufferedImage image, CaptureOrientation orientation, CinemaFrame framing) {
        int width = image.getWidth(), height = image.getHeight();
        byte[] bgr = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
        boolean rotate = orientation == CaptureOrientation.ROTATE_180;
        boolean flip = !rotate && orientation != CaptureOrientation.FLIP_Y;
        int step = rotate ? -4 : 4;
        int inset = framing.inset(height);
        int out = inset * width * 3;
        if (out > 0) {
            java.util.Arrays.fill(bgr, 0, out, (byte) 0);
            java.util.Arrays.fill(bgr, bgr.length - out, bgr.length, (byte) 0);
        }
        for (int y = inset; y < height - inset; y++) {
            int pos = ((flip ? height - 1 - y : y) * width + (rotate ? width - 1 : 0)) * 4;
            for (int x = 0; x < width; x++, pos += step) {
                bgr[out++] = rgba[pos + 2];
                bgr[out++] = rgba[pos + 1];
                bgr[out++] = rgba[pos];
            }
        }
    }
}
