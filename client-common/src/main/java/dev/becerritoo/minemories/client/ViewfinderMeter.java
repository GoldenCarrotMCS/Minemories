package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
import dev.becerritoo.minemories.common.FilmProcess;
import dev.becerritoo.minemories.common.SensorResponse;
import dev.becerritoo.minemories.common.PhotoProfile;
import dev.becerritoo.minemories.common.Protocol;
import java.awt.image.BufferedImage;
import net.minecraft.client.Screenshot;

/** 在世界渲染之后、GUI 合成之前缩小画面。最多 5 Hz，只允许一次在途读回。 */
public final class ViewfinderMeter {
    record Sample(int[] bins, int peak, int clipped, double correction, boolean[] highlights) { }
    /** 只描述一次缩略图读回的生命周期，不触碰 Minecraft 或图像对象。 */
    record MeterLifecycle(long generation, long requestId, boolean reading, long nextAttemptNanos,
                          long retryAfterNanos) {
        static MeterLifecycle idle() {
            return new MeterLifecycle(0, 0, false, 0, 0);
        }

        boolean canStart(long now) {
            return !reading && now >= nextAttemptNanos && now >= retryAfterNanos;
        }

        MeterLifecycle start(long now, long intervalNanos) {
            if (!canStart(now)) return this;
            return new MeterLifecycle(generation, requestId + 1, true, now + intervalNanos, retryAfterNanos);
        }

        MeterLifecycle finish(long completedRequestId) {
            if (!reading || requestId != completedRequestId) return this;
            return new MeterLifecycle(generation, requestId, false, nextAttemptNanos, retryAfterNanos);
        }

        MeterLifecycle fail(long failedRequestId, long now, long retryNanos) {
            if (!reading || requestId != failedRequestId) return this;
            return new MeterLifecycle(generation, requestId, false, nextAttemptNanos, now + retryNanos);
        }

        /** 退出会话使当前回调失效，但保留在途读回直到其 finally 完成。 */
        MeterLifecycle exit() {
            return new MeterLifecycle(generation + 1, requestId, reading, 0, 0);
        }
    }

    private static final int W = 160, H = 96;
    private static final long SAMPLE_INTERVAL_NANOS = 200_000_000L;
    private static final long FAILURE_RETRY_NANOS = 1_000_000_000L;
    private static TextureTarget target;
    private static volatile Sample sample;
    private static volatile Reference reference;

    /** 只对照最近一次未调色的取景缩略图。构图变化、对称场景及低反差画面不触发转向。 */
    record Reference(int[] pixels, double aspect, long time) {
        boolean inverted(Shot shot, long now, java.util.function.IntBinaryOperator pixel) {
            return inverted(shot, now, shot.width(), shot.height(), pixel);
        }

        boolean inverted(Shot shot, long now, int width, int height, java.util.function.IntBinaryOperator pixel) {
            if (now < time || now - time > 1_000_000_000L) return false;
            int direct = 0, rotated = 0;
            for (int y = 0; y < 12; y++) for (int x = 0; x < 16; x++) {
                double u = (x + .5) / 16, v = (y + .5) / 12;
                int sx = (int) ((.5 + (u - .5) * shot.spanX(aspect)) * W);
                int sy = (int) ((.5 + (v - .5) * shot.spanY(aspect)) * H);
                int i = sy * W + sx;
                int rgb = pixel.applyAsInt((int) (u * width), (int) (v * height));
                direct += distance(rgb, pixels[i]);
                rotated += distance(rgb, pixels[pixels.length - 1 - i]);
            }
            int channels = 16 * 12 * 3;
            return rotated < channels * 20 && direct - rotated > channels * 30 && direct > 3 * rotated;
        }

        private static int distance(int a, int b) {
            return Math.abs((a >> 16 & 255) - (b >> 16 & 255)) + Math.abs((a >> 8 & 255) - (b >> 8 & 255))
                    + Math.abs((a & 255) - (b & 255));
        }
    }

    static Reference reference() { return sample() == null ? null : reference; }
    private static volatile Protocol.CameraStatus sampledStatus;
    private static volatile MeterLifecycle lifecycle = MeterLifecycle.idle();

    private ViewfinderMeter() { }
    static Sample sample() { return sampledStatus == CameraAimController.status() ? sample : null; }

    static void render(RenderTarget source, Shot shot) {
        if (!CameraAimController.metering()) {
            release();
            return;
        }
        long now = System.nanoTime();
        var status = CameraAimController.status();
        if (status == null) return;
        long requestGeneration, requestId;
        synchronized (ViewfinderMeter.class) {
            var current = lifecycle;
            if (!current.canStart(now)) return;
            lifecycle = current.start(now, SAMPLE_INTERVAL_NANOS);
            requestGeneration = lifecycle.generation();
            requestId = lifecycle.requestId();
        }
        try {
            if (target == null) target = new TextureTarget("Minemories EVF", W, H, GpuFormat.RGBA8_UNORM,
                    source.hasDepth() ? source.getDepthTexture().getFormat() : null);
            source.blitAndBlendToTexture(target.getColorTextureView(), target.getDepthTextureView());
            double aspect = source.width / (double) source.height;
            Screenshot.takeScreenshot(target, image -> {
                try (image) {
                    if (acceptsSample(requestGeneration, lifecycle.generation(), CameraAimController.metering(),
                            status, CameraAimController.status())) {
                        int[] rgb = image.getPixels();
                        Sample measured = measure(rgb, status.profile(), shot, aspect);
                        synchronized (ViewfinderMeter.class) {
                            if (acceptsSample(requestGeneration, lifecycle.generation(), CameraAimController.metering(),
                                    status, CameraAimController.status())) {
                                sample = measured;
                                reference = shot == null ? null : new Reference(rgb, aspect, now);
                                sampledStatus = status;
                            }
                        }
                    }
                } catch (RuntimeException failure) {
                    if (lifecycle.generation() == requestGeneration) {
                        sample = null;
                        fail(requestId, System.nanoTime());
                    }
                    System.getLogger("Minemories").log(System.Logger.Level.WARNING, "无法读取取景亮度", failure);
                } finally {
                    finish(requestId);
                }
            });
        } catch (RuntimeException failure) {
            fail(requestId, now);
            System.getLogger("Minemories").log(System.Logger.Level.WARNING, "取景亮度采样不可用", failure);
        }
    }

    public static void release() {
        synchronized (ViewfinderMeter.class) {
            sample = null;
            reference = null;
            sampledStatus = null;
            lifecycle = lifecycle.exit();
            if (target != null && !lifecycle.reading()) {
                target.destroyBuffers();
                target = null;
            }
        }
    }

    private static void finish(long requestId) {
        synchronized (ViewfinderMeter.class) {
            lifecycle = lifecycle.finish(requestId);
            if (target != null && !lifecycle.reading() && !CameraAimController.metering()) {
                target.destroyBuffers();
                target = null;
            }
        }
    }

    private static void fail(long requestId, long now) {
        synchronized (ViewfinderMeter.class) {
            lifecycle = lifecycle.fail(requestId, now, FAILURE_RETRY_NANOS);
        }
    }

    static Sample measure(int[] rgb, PhotoProfile profile) {
        return measure(rgb, profile, null, W / (double) H);
    }

    static Sample measure(int[] rgb, PhotoProfile profile, Shot shot, double aspect) {
        int w = W, h = H;
        BufferedImage frame = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        frame.setRGB(0, 0, w, h, rgb, 0, W);
        int cw = shot == null ? w : Math.max(1, (int) Math.round(w * shot.spanX(aspect)));
        int ch = shot == null ? h : Math.max(1, (int) Math.round(h * shot.spanY(aspect)));
        int x0 = (w - cw) / 2, y0 = (h - ch) / 2;
        double correction;
        if (shot == null) correction = profile.settings().correction(frame);
        else {
            var crop = frame.getSubimage(x0, y0, cw, ch);
            correction = profile.optics().mode() == dev.becerritoo.minemories.common.Optics.Mode.M
                    ? profile.settings().reading(crop, shot.u(), shot.v())
                    : shot.correction(profile.settings().correction(crop, shot.u(), shot.v()));
        }
        var response = SensorResponse.of(profile, correction, FilmProcess.NORMAL, false);
        profile.developPreview(frame, correction);
        int[] bins = new int[32];
        boolean[] highlights = new boolean[32 * 18];
        int clipped = 0, peak = 1;
        for (int y = y0; y < y0 + ch; y++) for (int x = x0; x < x0 + cw; x++) {
            int pixel = frame.getRGB(x, y);
            int luma = (54 * (pixel >> 16 & 255) + 183 * (pixel >> 8 & 255) + 19 * (pixel & 255)) >> 8;
            peak = Math.max(peak, ++bins[luma >> 3]);
            if (luma >= 250 || response.highlight(rgb[y * w + x])) {
                clipped++;
                highlights[y * 18 / h * 32 + x * 32 / w] = true;
            }
        }
        return new Sample(bins, peak, Math.round(100f * clipped / (cw * ch)), correction, highlights);
    }

    static boolean acceptsSample(long requestGeneration, long currentGeneration, boolean metering,
                                 Protocol.CameraStatus requestedStatus, Protocol.CameraStatus currentStatus) {
        return requestGeneration == currentGeneration && metering && requestedStatus == currentStatus;
    }
}
