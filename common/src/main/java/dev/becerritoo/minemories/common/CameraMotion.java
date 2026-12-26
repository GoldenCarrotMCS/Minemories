package dev.becerritoo.minemories.common;

import java.awt.image.BufferedImage;

/** 手持微动的横向近似。只模拟低于安全速度的手动拨盘，固定机位和 AUTO 不改变像素。 */
public final class CameraMotion {
    private CameraMotion() { }

    public static int radius(Optics lens, int longEdge, boolean mounted) {
        if (mounted || lens.mode() == Optics.Mode.AUTO || lens.denominator() >= lens.handHeldSpeed()) return 0;
        double excess = (double) lens.mm() / lens.denominator() - 1;
        return Math.clamp(Math.round(excess * longEdge / 1920.0), 1, 10);
    }

    private static final int[] LIGHT = new int[256];
    private static final int[] CODE = new int[65536];
    static {
        for (int i = 0; i < LIGHT.length; i++) {
            double v = i / 255.0;
            LIGHT[i] = (int) Math.round(65535 * (v <= .04045 ? v / 12.92 : Math.pow((v + .055) / 1.055, 2.4)));
        }
        for (int i = 0; i < CODE.length; i++) {
            double v = i / 65535.0;
            CODE[i] = (int) Math.round(255 * (v <= .0031308 ? 12.92 * v : 1.055 * Math.pow(v, 1 / 2.4) - .055));
        }
    }

    // 滑动窗口在线性亮度上积分，仅占两行额外内存。
    public static void handHeld(BufferedImage image, Optics lens, boolean mounted) {
        int w = image.getWidth(), h = image.getHeight();
        int radius = radius(lens, Math.max(w, h), mounted);
        if (radius == 0) return;
        int[] row = new int[w], out = new int[w];
        for (int y = 0; y < h; y++) {
            image.getRGB(0, y, w, 1, row, 0, w);
            int red = 0, green = 0, blue = 0;
            for (int x = -radius; x < w; x++) {
                if (x + radius < w) {
                    int rgb = row[x + radius];
                    red += LIGHT[rgb >> 16 & 255];
                    green += LIGHT[rgb >> 8 & 255];
                    blue += LIGHT[rgb & 255];
                }
                if (x < 0) continue;
                if (x > radius) {
                    int rgb = row[x - radius - 1];
                    red -= LIGHT[rgb >> 16 & 255];
                    green -= LIGHT[rgb >> 8 & 255];
                    blue -= LIGHT[rgb & 255];
                }
                int n = Math.min(w - 1, x + radius) - Math.max(0, x - radius) + 1;
                out[x] = 0xff000000 | CODE[red / n] << 16 | CODE[green / n] << 8 | CODE[blue / n];
            }
            image.setRGB(0, y, w, 1, out, 0, w);
        }
    }
}
