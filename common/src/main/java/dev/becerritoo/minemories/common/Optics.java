package dev.becerritoo.minemories.common;

import java.awt.image.BufferedImage;

/** 35 mm 为原始视角。离散整档用来保持拨盘、测光与底片之间一致。 */
public record Optics(int mm, Mode mode, int aperture, int shutter, int iso) {
    public enum Mode { AUTO, A, S, M }
    private static final String[] STOPS = {"2", "2.8", "4", "5.6", "8", "11", "16"};
    private static final int[] SPEEDS = {30, 60, 125, 250, 500, 1000, 2000};
    public static final Optics STANDARD = new Optics(35, Mode.AUTO, 2, 2, 0);

    public Optics {
        if (!supported(mm) || mode == null
                || aperture < 0 || aperture >= STOPS.length || shutter < 0 || shutter >= SPEEDS.length
                || iso < 0 || iso > 6) throw new IllegalArgumentException("无效镜头或曝光档位");
    }

    public static boolean supported(int mm) {
        return switch (mm) {
            case 24, 28, 35, 40, 50, 55, 70, 85, 100, 135, 200 -> true;
            default -> false;
        };
    }

    public double zoom() { return mm / 35.0; }
    public int stops() { return iso + 4 - aperture - shutter; }
    public String fNumber() { return "F" + STOPS[aperture]; }
    public String speed() { return "1/" + SPEEDS[shutter]; }
    public String sensitivity() { return "ISO " + (100 << iso); }
    public String summary() {
        return mode + "   " + mm + "mm   " + fNumber() + "   " + speed() + "   " + sensitivity();
    }

    /** 将沿射线的距离换算为相机视空间的正距离，供客户端和 Paper 共用。 */
    public static double viewDistance(double rayDistance, double forwardComponent) {
        if (!Double.isFinite(rayDistance) || rayDistance <= 0
                || !Double.isFinite(forwardComponent) || forwardComponent <= 0) {
            return Double.POSITIVE_INFINITY;
        }
        return rayDistance * forwardComponent;
    }

    // MC 已有场景曝光，以 F4、1/125、ISO 100 为中性点。AUTO 不改变原版亮度。
    public static Optics dial(int mm, Mode mode, int aperture, int shutter, int iso) {
        return switch (mode) {
            case AUTO -> new Optics(mm, mode, 2, 2, 0);
            case A -> new Optics(mm, mode, aperture, Math.clamp(4 + iso - aperture, 0, 6), iso);
            case S -> new Optics(mm, mode, Math.clamp(4 + iso - shutter, 0, 6), shutter, iso);
            case M -> new Optics(mm, mode, aperture, shutter, iso);
        };
    }

    /** 直接调整投影，长焦也使用完整帧缓冲。 */
    public static float fieldOfView(float degrees, int mm) {
        if (mm == 35 || !supported(mm)) return degrees;
        return (float) Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(degrees / 2.0)) * 35 / mm));
    }

    /** 代拍具有真实射线深度；取中心 5×5 的中值对焦，避免单像素跳焦。 */
    public void focus(BufferedImage image, double[] depth) {
        focus(image, depth, CaptureSettings.STANDARD);
    }

    public void focus(BufferedImage image, double[] depth, CaptureSettings settings) {
        if (aperture >= 5 || (mm == 35 && mode == Mode.AUTO && settings.focus() == CaptureSettings.Focus.AFC)) return;
        int w = image.getWidth(), h = image.getHeight();
        double[] center = new double[25];
        for (int n = 0; n < 25; n++) {
            double sample = depth[(h / 2 - 2 + n / 5) * w + w / 2 - 2 + n % 5];
            center[n] = Double.isNaN(sample) || sample <= 0 ? Double.POSITIVE_INFINITY : sample;
        }
        java.util.Arrays.sort(center);
        double target = settings.focus() == CaptureSettings.Focus.AFC ? center[12] : settings.meters();
        double nearest = mm == 100 ? 0.2 : 0.5;
        double focus = 1 / Math.max(nearest, target);
        double strength = 10 * zoom() / Math.pow(2, aperture / 2.0);
        int[] src = image.getRGB(0, 0, w, h, null, 0, w);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int index = y * w + x;
            double distance = depth[index];
            if (!Double.isFinite(distance) || distance <= 0) continue;
            int radius = Math.min(4, (int) Math.round(strength * Math.abs(1 / Math.max(nearest, distance) - focus)));
            if (radius == 0) continue;
            int r = 0, g = 0, b = 0, count = 0;
            for (int j = -radius; j <= radius; j++) for (int i = -radius; i <= radius; i++) {
                if (i * i + j * j > radius * radius || x + i < 0 || x + i >= w || y + j < 0 || y + j >= h) continue;
                int other = index + j * w + i;
                if (!Double.isFinite(depth[other]) || depth[other] < distance * 0.8) continue;
                int pixel = src[other];
                r += (pixel >> 16) & 255;
                g += (pixel >> 8) & 255;
                b += pixel & 255;
                count++;
            }
            if (count == 0) continue;
            image.setRGB(x, y, (src[index] & 0xff000000) | (r / count << 16) | (g / count << 8) | b / count);
        }
    }
}
