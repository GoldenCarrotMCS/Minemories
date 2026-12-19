package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.GpuFormat;
import dev.becerritoo.minemories.common.Optics;
import dev.becerritoo.minemories.common.PhotoProfile;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.function.Consumer;
import net.minecraft.client.Camera;
import org.joml.Matrix4f;
import org.joml.Vector3fc;
import org.joml.Vector4f;

/** 从同一主 RenderTarget 异步读取 41×25 深度，失败时由 CaptureManager 保留射线回退。 */
final class GpuDepthPlane implements DepthPlane {
    private static final int W = 41, H = 25;
    private static TextureTarget target;
    private static boolean reading;
    private final double[] depth;

    private GpuDepthPlane(double[] depth) {
        this.depth = depth;
    }

    static boolean capture(RenderTarget source, Camera camera, Consumer<DepthPlane> callback) {
        if (reading || source.getDepthTexture() == null || RenderSystem.tryGetDevice() == null) return false;
        var format = source.getDepthTexture().getFormat();
        if (!format.hasDepthAspect()) return false;
        try {
            if (target == null || target.getDepthTexture() == null
                    || !target.getDepthTexture().getFormat().equals(format)) {
                if (target != null) target.destroyBuffers();
                target = new TextureTarget("Minemories depth", W, H, GpuFormat.RGBA8_UNORM, format);
            }
            source.blitAndBlendToTexture(target.getColorTextureView(), target.getDepthTextureView());
            int bytes = W * H * format.blockSize();
            var buffer = RenderSystem.getDevice().createBuffer(
                    () -> "Minemories depth readback", GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_MAP_READ, bytes);
            Matrix4f inverse = camera.getViewRotationProjectionMatrix(new Matrix4f()).invert();
            Vector3fc forward = camera.forwardVector();
            boolean zeroToOne = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
            reading = true;
            RenderSystem.getDevice().createCommandEncoder().copyTextureToBuffer(target.getDepthTexture(), buffer, 0,
                    () -> {
                        DepthPlane plane = null;
                        try (var mapped = buffer.map(true, false)) {
                            plane = decode(mapped.data(), format, inverse, forward, zeroToOne);
                        } catch (RuntimeException failure) {
                            System.getLogger("Minemories").log(System.Logger.Level.WARNING,
                                    "无法读取客户端深度，回退到稀疏射线", failure);
                        } finally {
                            buffer.close();
                            reading = false;
                        }
                        callback.accept(plane);
                    }, 0);
            return true;
        } catch (RuntimeException failure) {
            reading = false;
            System.getLogger("Minemories").log(System.Logger.Level.WARNING,
                    "客户端深度路径不可用，回退到稀疏射线", failure);
            return false;
        }
    }

    private static DepthPlane decode(ByteBuffer data, GpuFormat format, Matrix4f inverse,
                                     Vector3fc forward, boolean zeroToOne) {
        double[] depth = new double[W * H];
        int block = format.blockSize();
        String name = format.name();
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
            int row = H - 1 - y;
            double normalized = readDepth(data, (row * W + x) * block, name);
            if (!Double.isFinite(normalized) || normalized <= 0 || normalized >= 1) {
                depth[y * W + x] = Double.POSITIVE_INFINITY;
                continue;
            }
            float ndc = (float) (zeroToOne ? normalized : normalized * 2 - 1);
            Vector4f point = new Vector4f((float) ((x + 0.5) / W * 2 - 1),
                    (float) (1 - (y + 0.5) / H * 2), ndc, 1).mul(inverse);
            if (!Float.isFinite(point.w) || point.w == 0) {
                depth[y * W + x] = Double.POSITIVE_INFINITY;
                continue;
            }
            point.div(point.w);
            double distance = point.x * forward.x() + point.y * forward.y() + point.z * forward.z();
            depth[y * W + x] = Optics.viewDistance(distance, 1);
        }
        return new GpuDepthPlane(depth);
    }

    private static double readDepth(ByteBuffer data, int offset, String format) {
        return switch (format) {
            case "D32_FLOAT", "R32_FLOAT" -> data.getFloat(offset);
            case "D16_UNORM" -> Short.toUnsignedInt(data.getShort(offset)) / 65535.0;
            case "D24_UNORM_S8_UINT" -> (data.getInt(offset) & 0x00ffffff) / 16777215.0;
            default -> Double.NaN;
        };
    }

    @Override
    public void apply(BufferedImage image, PhotoProfile profile) {
        int w = image.getWidth(), h = image.getHeight();
        if (w < 5 || h < 5) return;
        double[] field = new double[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            field[y * w + x] = depth[(y * H / h) * W + x * W / w];
        }
        profile.optics().focus(image, field, profile.settings());
    }
}
