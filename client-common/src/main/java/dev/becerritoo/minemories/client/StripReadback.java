package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.textures.GpuTexture;
import java.nio.ByteBuffer;
import java.util.function.Consumer;

/** 从同一次世界渲染的 RGBA8 纹理分段读回。仅渲染线程映射缓冲、推进或取消。 */
final class StripReadback implements AutoCloseable {
    final Exposure owner;
    private final GpuTexture source;
    private final Consumer<NativeImage> done;
    private final int width, height, rows;
    private final GpuBuffer buffer;
    private NativeImage image;
    private int first, pending;
    private volatile boolean ready;

    StripReadback(Exposure owner, GpuTexture source, Consumer<NativeImage> done) {
        this.owner = owner;
        this.source = source;
        this.done = done;
        width = owner.shot.width();
        height = owner.shot.height();
        if (source.getFormat() != GpuFormat.RGBA8_UNORM || source.getWidth(0) != width || source.getHeight(0) != height)
            throw new IllegalStateException("快门纹理格式或尺寸不匹配");
        rows = Math.min(height, rowsPerStrip(width));
        buffer = RenderSystem.getDevice().createBuffer(() -> "Minemories sensor rows",
                GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_MAP_READ, 4L * width * rows);
    }

    static int rowsPerStrip(int width) { return (16 << 20) / (4 * width); }

    static void copyRows(ByteBuffer src, ByteBuffer dst, int width, int height, int first, int rows) {
        int stride = width * 4;
        for (int y = 0; y < rows; y++) {
            dst.put((height - 1 - first - y) * stride, src, y * stride, stride);
        }
    }

    // 与原版截图的强制不透明一致，在 PNG 编码线程执行。
    static void opaque(ByteBuffer rgba) {
        for (int i = 3; i < rgba.limit(); i += 4) rgba.put(i, (byte) 255);
    }

    /** 返回 true 表示图像所有权已移交，快门目标可以释放。 */
    boolean advance() {
        if (pending != 0) {
            if (!ready) return false;
            try (var mapped = buffer.map(true, false)) {
                copyRows(mapped.data(), image.getPixelBytes(), width, height, first, pending);
            }
            first += pending;
            if (first == height) {
                var result = image;
                image = null;
                done.accept(result);
                return true;
            }
        } else {
            image = new NativeImage(width, height, false);
        }
        pending = Math.min(rows, height - first);
        ready = false;
        RenderSystem.getDevice().createCommandEncoder().copyTextureToBuffer(source, buffer, 0,
                () -> ready = true, 0, 0, first, width, pending);
        return false;
    }

    @Override public void close() {
        if (image != null) image.close();
        buffer.close();
    }
}
