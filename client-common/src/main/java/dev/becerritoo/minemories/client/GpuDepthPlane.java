package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.GpuFormat;
import dev.becerritoo.minemories.common.Optics;
import dev.becerritoo.minemories.common.PhotoProfile;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import net.minecraft.client.Camera;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;

/** 从同一主 RenderTarget 异步读取高质量深度，失败时由 CaptureManager 使用同帧射线回退。 */
final class GpuDepthPlane implements DepthPlane {
    private static final int MAX_SAMPLE_WIDTH = 480;
    private static final AtomicBoolean READING = new AtomicBoolean();
    private final int width;
    private final int height;
    private final double[] depth;

    private GpuDepthPlane(int width, int height, double[] depth) {
        this.width = width;
        this.height = height;
        this.depth = depth;
    }

    static boolean capture(RenderTarget source, Camera camera, Consumer<DepthPlane> callback) {
        if (READING.get() || source.getDepthTexture() == null || RenderSystem.tryGetDevice() == null) return false;
        if (!READING.compareAndSet(false, true)) return false;
        final GpuFormat format;
        final int sourceWidth;
        final int sourceHeight;
        final int sampleWidth;
        final int sampleHeight;
        final int bytes;
        final Matrix4f inverse;
        final Vector3fc forward;
        final boolean zeroToOne;
        try {
            format = source.getDepthTexture().getFormat();
            if (!isSupported(format)) {
                READING.set(false);
                return false;
            }
            sourceWidth = source.width;
            sourceHeight = source.height;
            if (sourceWidth < 1 || sourceHeight < 1) {
                READING.set(false);
                return false;
            }
            sampleWidth = Math.min(MAX_SAMPLE_WIDTH, sourceWidth);
            sampleHeight = Math.max(1, Math.min(sourceHeight,
                    (int) Math.round(sourceHeight * sampleWidth / (double) sourceWidth)));
            bytes = Math.multiplyExact(Math.multiplyExact(sourceWidth, sourceHeight), format.blockSize());
            inverse = camera.getViewRotationProjectionMatrix(new Matrix4f()).invert();
            // Camera.forwardVector() is backed by the live camera object. Copy the values
            // before scheduling the asynchronous readback so a later camera move cannot
            // change the projection used for this shutter moment.
            forward = new Vector3f(camera.forwardVector());
            zeroToOne = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
        } catch (RuntimeException failure) {
            READING.set(false);
            System.getLogger("Minemories").log(System.Logger.Level.WARNING,
                    "客户端深度元数据不可用，回退到同帧稀疏射线", failure);
            return false;
        }
        GpuBuffer buffer = null;
        AtomicBoolean bufferClosed = new AtomicBoolean();
        try {
            buffer = RenderSystem.getDevice().createBuffer(
                    () -> "Minemories depth readback", GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_MAP_READ, bytes);
            GpuBuffer submittedBuffer = buffer;
            RenderSystem.getDevice().createCommandEncoder().copyTextureToBuffer(
                    source.getDepthTexture(), submittedBuffer, 0, () -> {
                        DepthPlane plane = null;
                        try (var mapped = submittedBuffer.map(true, false)) {
                            ByteBuffer data = mapped.data().order(ByteOrder.nativeOrder());
                            plane = decode(data, sourceWidth, sourceHeight, sampleWidth, sampleHeight, format,
                                    inverse, forward, zeroToOne);
                        } catch (RuntimeException failure) {
                            System.getLogger("Minemories").log(System.Logger.Level.WARNING,
                                    "无法读取客户端深度，回退到同帧稀疏射线", failure);
                        } finally {
                            try {
                                closeBuffer(submittedBuffer, bufferClosed);
                            } catch (RuntimeException closeFailure) {
                                System.getLogger("Minemories").log(System.Logger.Level.WARNING,
                                        "深度缓冲释放失败，继续使用回退深度", closeFailure);
                            } finally {
                                READING.set(false);
                            }
                        }
                        try {
                            callback.accept(plane);
                        } catch (RuntimeException failure) {
                            System.getLogger("Minemories").log(System.Logger.Level.WARNING,
                                    "深度回调失败，后续拍摄仍保留", failure);
                        }
                    }, 0, 0, 0, sourceWidth, sourceHeight);
            buffer = null;
            return true;
        } catch (RuntimeException failure) {
            if (buffer != null) {
                try {
                    closeBuffer(buffer, bufferClosed);
                } catch (RuntimeException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
            }
            READING.set(false);
            System.getLogger("Minemories").log(System.Logger.Level.WARNING,
                    "客户端深度路径不可用，回退到同帧稀疏射线", failure);
            return false;
        }
    }

    private static void closeBuffer(GpuBuffer buffer, AtomicBoolean closed) {
        if (!closed.compareAndSet(false, true)) return;
        buffer.close();
    }

    private static boolean isSupported(GpuFormat format) {
        return switch (format.name()) {
            case "D32_FLOAT", "R32_FLOAT", "D16_UNORM", "D24_UNORM_S8_UINT" -> true;
            default -> false;
        };
    }

    private static DepthPlane decode(ByteBuffer data, int sourceWidth, int sourceHeight,
                                     int sampleWidth, int sampleHeight, GpuFormat format, Matrix4f inverse,
                                     Vector3fc forward, boolean zeroToOne) {
        int block = format.blockSize();
        long required = (long) sourceWidth * sourceHeight * block;
        if (required > data.capacity()) throw new IllegalArgumentException("深度缓冲区长度不足");
        double[] depth = new double[sampleWidth * sampleHeight];
        int probeX = Math.max(1, (int) Math.ceil(sourceWidth / (double) sampleWidth / 2));
        int probeY = Math.max(1, (int) Math.ceil(sourceHeight / (double) sampleHeight / 2));
        for (int y = 0; y < sampleHeight; y++) for (int x = 0; x < sampleWidth; x++) {
            int centerX = Math.min(sourceWidth - 1, Math.max(0,
                    (int) ((x + 0.5) * sourceWidth / sampleWidth)));
            int centerY = Math.min(sourceHeight - 1, Math.max(0,
                    (int) ((y + 0.5) * sourceHeight / sampleHeight)));
            depth[y * sampleWidth + x] = chooseDepth(
                    project(data, sourceWidth, sourceHeight, centerX, centerY, block, format.name(),
                            inverse, forward, zeroToOne),
                    project(data, sourceWidth, sourceHeight, centerX - probeX, centerY - probeY, block,
                            format.name(), inverse, forward, zeroToOne),
                    project(data, sourceWidth, sourceHeight, centerX + probeX, centerY - probeY, block,
                            format.name(), inverse, forward, zeroToOne),
                    project(data, sourceWidth, sourceHeight, centerX - probeX, centerY + probeY, block,
                            format.name(), inverse, forward, zeroToOne),
                    project(data, sourceWidth, sourceHeight, centerX + probeX, centerY + probeY, block,
                            format.name(), inverse, forward, zeroToOne));
        }
        return new GpuDepthPlane(sampleWidth, sampleHeight, depth);
    }

    private static double project(ByteBuffer data, int sourceWidth, int sourceHeight, int x, int y, int block,
                                  String format, Matrix4f inverse, Vector3fc forward, boolean zeroToOne) {
        x = Math.clamp(x, 0, sourceWidth - 1);
        y = Math.clamp(y, 0, sourceHeight - 1);
        int row = sourceHeight - 1 - y;
        double normalized = readDepth(data, (row * sourceWidth + x) * block, format);
        float ndc = (float) (zeroToOne ? normalized : normalized * 2 - 1);
        Vector4f point = new Vector4f((float) ((x + 0.5) / sourceWidth * 2 - 1),
                (float) (1 - (y + 0.5) / sourceHeight * 2), ndc, 1).mul(inverse);
        if (!Float.isFinite(point.w) || Math.abs(point.w) < 1e-7f) return Double.POSITIVE_INFINITY;
        point.div(point.w);
        double distance = point.x * forward.x() + point.y * forward.y() + point.z * forward.z();
        return Optics.viewDistance(distance, 1);
    }

    static double chooseDepth(double[] values) {
        int finite = 0;
        double nearest = Double.POSITIVE_INFINITY;
        double farthest = 0;
        double sum = 0;
        for (double value : values) {
            if (!Double.isFinite(value) || value <= 0) continue;
            finite++;
            nearest = Math.min(nearest, value);
            farthest = Math.max(farthest, value);
            sum += value;
        }
        if (finite == 0) return Double.POSITIVE_INFINITY;
        if (farthest > nearest * 1.18) return nearest;
        return sum / finite;
    }

    static double chooseDepth(double first, double second, double third, double fourth, double fifth) {
        double nearest = Double.POSITIVE_INFINITY;
        double farthest = 0;
        double sum = 0;
        int finite = 0;
        if (Double.isFinite(first) && first > 0) { finite++; nearest = Math.min(nearest, first); farthest = Math.max(farthest, first); sum += first; }
        if (Double.isFinite(second) && second > 0) { finite++; nearest = Math.min(nearest, second); farthest = Math.max(farthest, second); sum += second; }
        if (Double.isFinite(third) && third > 0) { finite++; nearest = Math.min(nearest, third); farthest = Math.max(farthest, third); sum += third; }
        if (Double.isFinite(fourth) && fourth > 0) { finite++; nearest = Math.min(nearest, fourth); farthest = Math.max(farthest, fourth); sum += fourth; }
        if (Double.isFinite(fifth) && fifth > 0) { finite++; nearest = Math.min(nearest, fifth); farthest = Math.max(farthest, fifth); sum += fifth; }
        if (finite == 0) return Double.POSITIVE_INFINITY;
        if (farthest > nearest * 1.18) return nearest;
        return sum / finite;
    }

    private static double readDepth(ByteBuffer data, int offset, String format) {
        double value = switch (format) {
            case "D32_FLOAT", "R32_FLOAT" -> data.getFloat(offset);
            case "D16_UNORM" -> Short.toUnsignedInt(data.getShort(offset)) / 65535.0;
            case "D24_UNORM_S8_UINT" -> (data.getInt(offset) & 0x00ffffff) / 16777215.0;
            default -> throw new IllegalArgumentException("不支持的 GPU 深度格式: " + format);
        };
        if (!Double.isFinite(value) || value < 0 || value > 1) {
            throw new IllegalArgumentException("异常 GPU 深度值: " + value);
        }
        return value;
    }

    @Override
    public void apply(BufferedImage image, PhotoProfile profile) {
        int w = image.getWidth(), h = image.getHeight();
        if (w < 5 || h < 5) return;
        double[] field = new double[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            field[y * w + x] = reconstruct(x, y, w, h);
        }
        profile.optics().focus(image, field, profile.settings());
    }

    private double reconstruct(int x, int y, int outputWidth, int outputHeight) {
        double gx = (x + 0.5) * width / outputWidth - 0.5;
        double gy = (y + 0.5) * height / outputHeight - 0.5;
        int x0 = Math.clamp((int) Math.floor(gx), 0, width - 1);
        int y0 = Math.clamp((int) Math.floor(gy), 0, height - 1);
        int x1 = Math.min(width - 1, x0 + 1);
        int y1 = Math.min(height - 1, y0 + 1);
        double tx = Math.clamp(gx - x0, 0, 1);
        double ty = Math.clamp(gy - y0, 0, 1);
        double v00 = depth[y0 * width + x0];
        double v10 = depth[y0 * width + x1];
        double v01 = depth[y1 * width + x0];
        double v11 = depth[y1 * width + x1];
        return edgeAwareBlend(v00, (1 - tx) * (1 - ty), v10, tx * (1 - ty),
                v01, (1 - tx) * ty, v11, tx * ty);
    }

    private static double edgeAwareBlend(double v00, double w00, double v10, double w10,
                                         double v01, double w01, double v11, double w11) {
        double nearest = Double.POSITIVE_INFINITY;
        double farthest = 0;
        if (Double.isFinite(v00) && v00 > 0) { nearest = Math.min(nearest, v00); farthest = Math.max(farthest, v00); }
        if (Double.isFinite(v10) && v10 > 0) { nearest = Math.min(nearest, v10); farthest = Math.max(farthest, v10); }
        if (Double.isFinite(v01) && v01 > 0) { nearest = Math.min(nearest, v01); farthest = Math.max(farthest, v01); }
        if (Double.isFinite(v11) && v11 > 0) { nearest = Math.min(nearest, v11); farthest = Math.max(farthest, v11); }
        if (!Double.isFinite(nearest)) return Double.POSITIVE_INFINITY;
        if (farthest > nearest * 1.18) return nearest;
        double sum = 0;
        double total = 0;
        if (Double.isFinite(v00) && v00 > 0) { sum += v00 * w00; total += w00; }
        if (Double.isFinite(v10) && v10 > 0) { sum += v10 * w10; total += w10; }
        if (Double.isFinite(v01) && v01 > 0) { sum += v01 * w01; total += w01; }
        if (Double.isFinite(v11) && v11 > 0) { sum += v11 * w11; total += w11; }
        return total > 0 ? sum / total : nearest;
    }
}

