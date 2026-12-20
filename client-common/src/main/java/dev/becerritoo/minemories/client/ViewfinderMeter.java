package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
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
                        Sample measured = measure(image.getPixels(), status.profile(), shot, aspect);
                        synchronized (ViewfinderMeter.class) {
                            if (acceptsSample(requestGeneration, lifecycle.generation(), CameraAimController.metering(),
                                    status, CameraAimController.status())) {
                                sample = measured;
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
        double correction = shot == null ? profile.settings().correction(frame)
                : profile.settings().correction(frame.getSubimage(x0, y0, cw, ch), shot.u(), shot.v());
        profile.developPreview(frame, correction);
        int[] bins = new int[32];
        boolean[] highlights = new boolean[32 * 18];
        int clipped = 0, peak = 1;
        for (int y = y0; y < y0 + ch; y++) for (int x = x0; x < x0 + cw; x++) {
            int pixel = frame.getRGB(x, y);
            int luma = (54 * (pixel >> 16 & 255) + 183 * (pixel >> 8 & 255) + 19 * (pixel & 255)) >> 8;
            peak = Math.max(peak, ++bins[luma >> 3]);
            if (luma >= 250) {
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
