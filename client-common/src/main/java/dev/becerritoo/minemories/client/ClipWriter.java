package dev.becerritoo.minemories.client;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageOutputStream;

import static dev.becerritoo.minemories.client.MjpegAvi.*;

/** 渲染线程只交付已就绪的 RGBA 帧。慢磁盘或编码器最多占用三个帧槽。 */
final class ClipWriter {
    record Result(Path path, int frames, int repeated, boolean storageFull, boolean allBlack) { }
    private record Frame(int slot, byte[] rgba) { }
    private final ArrayBlockingQueue<byte[]> free = new ArrayBlockingQueue<>(3);
    private final ArrayBlockingQueue<Frame> pending = new ArrayBlockingQueue<>(4);
    final CompletableFuture<Result> result = new CompletableFuture<>();
    final CompletableFuture<Void> ready = new CompletableFuture<>();
    private boolean stopped;

    ClipWriter(Path folder, CaptureOrientation orientation, LongSupplier available) {
        // 正常退出时让写入线程补完索引。它只接收有界队列，不调用游戏或 GPU 接口。
        Thread.ofPlatform().name("MIRA video").daemon(false).start(() -> {
            try { result.complete(write(folder, orientation, available)); }
            catch (Throwable error) { result.completeExceptionally(error); }
            finally { ready.complete(null); }
        });
    }

    boolean hasSpace() { return !stopped && !result.isDone() && !free.isEmpty(); }

    boolean offer(int slot, ByteBuffer rgba) {
        if (stopped || result.isDone() || slot < 0 || slot >= LIMIT) return false;
        byte[] bytes = free.poll();
        if (bytes == null) return false;
        rgba.get(0, bytes);
        pending.add(new Frame(slot, bytes));
        return true;
    }

    void stop(int frames) {
        if (stopped) return;
        stopped = true;
        pending.add(new Frame(Math.clamp(frames, 0, LIMIT), null));
    }

    private Result write(Path folder, CaptureOrientation orientation, LongSupplier available)
            throws IOException, InterruptedException {
        try (var avi = new MjpegAvi(folder, available)) {
            if (available.getAsLong() <= RESERVE) return new Result(null, 0, 0, true, false);
            var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_3BYTE_BGR);
            var jpeg = ImageIO.getImageWritersByFormatName("jpeg").next();
            try {
                for (int n = 0; n < 3; n++) free.add(new byte[WIDTH * HEIGHT * 4]);
                ready.complete(null);
                var options = jpeg.getDefaultWriteParam();
                options.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                options.setCompressionQuality(.90f);
                var encoded = new ByteArrayOutputStream(512 << 10);
                int originals = 0;
                boolean full = false;
                boolean allBlack = true;
                byte[] previous = null;
                while (true) {
                    var frame = pending.poll(35, java.util.concurrent.TimeUnit.SECONDS);
                    if (frame == null) break;
                    if (frame.rgba != null && frame.slot < avi.count()) {
                        free.add(frame.rgba);
                        continue;
                    }
                    // 用最近的画面补齐缺口，保持实际时长。首帧迟到时向前补齐。
                    while (previous != null && avi.count() < frame.slot) {
                        if (!avi.append(previous)) { full = true; break; }
                    }
                    if (full || frame.rgba == null) break;
                    boolean black = allBlack && CapturePixels.allBlack(ByteBuffer.wrap(frame.rgba));
                    convert(frame.rgba, image, orientation);
                    free.add(frame.rgba);
                    encoded.reset();
                    try (var output = new MemoryCacheImageOutputStream(encoded)) {
                        jpeg.setOutput(output);
                        jpeg.write(null, new IIOImage(image, null, null), options);
                    }
                    previous = encoded.toByteArray();
                    int before = avi.count();
                    do {
                        if (!avi.append(previous)) { full = true; break; }
                    } while (avi.count() <= frame.slot);
                    if (avi.count() > before) {
                        allBlack = black;
                        originals++;
                    }
                    if (full) break;
                }
                return new Result(avi.count() == 0 ? null : avi.finish(), avi.count(), avi.count() - originals,
                        full, avi.count() > 0 && allBlack);
            } finally {
                jpeg.dispose();
            }
        }
    }

    /** GPU 读回为自下而上的 RGBA，将行序与相机方向一次合并成 JPEG 的 BGR。 */
    static void convert(byte[] rgba, BufferedImage image, CaptureOrientation orientation) {
        int width = image.getWidth(), height = image.getHeight();
        byte[] bgr = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
        boolean rotate = orientation == CaptureOrientation.ROTATE_180;
        boolean flip = !rotate && orientation != CaptureOrientation.FLIP_Y;
        int step = rotate ? -4 : 4;
        int out = 0;
        for (int y = 0; y < height; y++) {
            int pos = ((flip ? height - 1 - y : y) * width + (rotate ? width - 1 : 0)) * 4;
            for (int x = 0; x < width; x++, pos += step) {
                bgr[out++] = rgba[pos + 2];
                bgr[out++] = rgba[pos + 1];
                bgr[out++] = rgba[pos];
            }
        }
    }
}
