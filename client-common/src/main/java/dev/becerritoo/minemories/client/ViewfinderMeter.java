package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
import dev.becerritoo.minemories.common.PhotoProfile;
import java.awt.image.BufferedImage;
import net.minecraft.client.Screenshot;

/** 在世界渲染之后、GUI 合成之前缩小画面。最多 5 Hz，只允许一次在途读回。 */
public final class ViewfinderMeter {
    record Sample(int[] bins, int peak, int clipped, double correction, boolean[] highlights) { }
    private static final int W = 160, H = 96;
    private static TextureTarget target;
    private static volatile Sample sample;
    private static volatile boolean reading;
    private static long next;
    private static boolean failed;

    private ViewfinderMeter() { }
    static Sample sample() { return sample; }

    public static void render(RenderTarget source) {
        if (!CameraAimController.metering()) {
            release();
            return;
        }
        long now = System.nanoTime();
        if (failed || reading || now < next) return;
        next = now + 200_000_000L;
        var status = CameraAimController.status();
        if (status == null) return;
        try {
            if (target == null) target = new TextureTarget("Minemories EVF", W, H, GpuFormat.RGBA8_UNORM,
                    source.hasDepth() ? source.getDepthTexture().getFormat() : null);
            source.blitAndBlendToTexture(target.getColorTextureView(), target.getDepthTextureView());
            reading = true;
            Screenshot.takeScreenshot(target, image -> {
                try (image) {
                    if (status == CameraAimController.status()) {
                        sample = measure(image.getPixels(), status.profile());
                        failed = false;
                    }
                } catch (RuntimeException failure) {
                    failed = true;
                    sample = null;
                    System.getLogger("Minemories").log(System.Logger.Level.WARNING, "无法读取取景亮度", failure);
                } finally {
                    reading = false;
                }
            });
        } catch (RuntimeException failure) {
            reading = false;
            failed = true;
            System.getLogger("Minemories").log(System.Logger.Level.WARNING, "取景亮度采样不可用", failure);
        }
    }

    public static void release() {
        sample = null;
        failed = false;
        if (target != null && !reading) {
            next = 0;
            target.destroyBuffers();
            target = null;
        }
    }

    static Sample measure(int[] rgb, PhotoProfile profile) {
        int w = W, h = H;
        BufferedImage frame = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        frame.setRGB(0, 0, w, h, rgb, 0, W);
        double correction = profile.settings().correction(frame);
        profile.develop(frame);
        int[] bins = new int[32];
        boolean[] highlights = new boolean[32 * 18];
        int clipped = 0, peak = 1;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int pixel = frame.getRGB(x, y);
            int luma = (54 * (pixel >> 16 & 255) + 183 * (pixel >> 8 & 255) + 19 * (pixel & 255)) >> 8;
            peak = Math.max(peak, ++bins[luma >> 3]);
            if (luma >= 250) {
                clipped++;
                highlights[y * 18 / h * 32 + x * 32 / w] = true;
            }
        }
        return new Sample(bins, peak, Math.round(100f * clipped / (w * h)), correction, highlights);
    }
}
