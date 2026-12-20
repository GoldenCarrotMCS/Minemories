package dev.becerritoo.minemories.common;

import java.awt.image.BufferedImage;
import java.util.Arrays;

/** 35 mm 为原始视角。离散整档用来保持拨盘、测光与底片之间一致。 */
public record Optics(int mm, Mode mode, int aperture, int shutter, int iso) {
    public enum Mode { AUTO, A, S, M }
    private static final String[] STOPS = {"2", "2.8", "4", "5.6", "8", "11", "16"};
    private static final int[] SPEEDS = {30, 60, 125, 250, 500, 1000, 2000};
    private static final double SENSOR_WIDTH_METERS = 0.036;
    public static final int MAX_BLUR_RADIUS = 24;
    private static final SampleDirection[][][] SAMPLE_DIRECTIONS = new SampleDirection[17][2][];
    public static final Optics STANDARD = new Optics(35, Mode.AUTO, 2, 2, 0);

    static {
        for (int samples : new int[] {8, 12, 16}) {
            for (int parity = 0; parity < 2; parity++) {
                SampleDirection[] directions = new SampleDirection[samples];
                for (int sample = 0; sample < samples; sample++) {
                    double angle = (sample + parity * 0.5) * Math.PI * 2 / samples;
                    double blade = 0.86 + 0.14 * (0.5 + 0.5 * Math.cos(angle * 6));
                    directions[sample] = new SampleDirection(Math.cos(angle), Math.sin(angle), blade);
                }
                SAMPLE_DIRECTIONS[samples][parity] = directions;
            }
        }
    }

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
    double apertureValue() { return Double.parseDouble(STOPS[aperture]); }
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

    public boolean depthOfField(CaptureSettings settings) {
        return aperture < 5 && !(mm == 35 && mode == Mode.AUTO && settings.focus() == CaptureSettings.Focus.AFC);
    }

    public void focus(BufferedImage image, double[] depth, CaptureSettings settings) {
        if (!depthOfField(settings)) return;
        int w = image.getWidth(), h = image.getHeight();
        if (w < 3 || h < 3 || depth == null || depth.length < w * h) return;
        double target = settings.meters();
        if (settings.focus() == CaptureSettings.Focus.AFC) {
            target = centerDepth(depth, w, h);
            if (!Double.isFinite(target) || target <= 0) target = nearestDepth(depth);
            if (!Double.isFinite(target) || target <= 0) return;
        }
        double focus = Math.max(minimumDistance(), target);
        double scale = blurScale(focus, w);
        int[] src = image.getRGB(0, 0, w, h, null, 0, w);
        int[] dst = src.clone();
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int index = y * w + x;
            double distance = depth[index];
            int radius = (int) Math.ceil(scaledRadius(distance, focus, scale));
            if (radius < 1) continue;
            int samples = radius <= 3 ? 8 : radius <= 8 ? 12 : 16;
            int rings = radius > 8 ? 3 : radius > 3 ? 2 : 1;
            SampleDirection[] directions;
            double red = (src[index] >> 16) & 255;
            double green = (src[index] >> 8) & 255;
            double blue = src[index] & 255;
            double total = 1.0;
            for (int ring = 1; ring <= rings; ring++) {
                double ringRadius = radius * ring / (double) rings;
                directions = SAMPLE_DIRECTIONS[samples][ring & 1];
                for (int sample = 0; sample < samples; sample++) {
                    SampleDirection direction = directions[sample];
                    int sx = x + (int) Math.round(direction.cos() * ringRadius);
                    int sy = y + (int) Math.round(direction.sin() * ringRadius);
                    if (sx < 0 || sx >= w || sy < 0 || sy >= h) continue;
                    int other = sy * w + sx;
                    double neighbor = depth[other];
                    if (!acceptsNeighbor(distance, neighbor, focus)) continue;
                    int pixel = src[other];
                    double weight = direction.bladeWeight() * (ring == rings ? 1.0 : 0.82);
                    double luminance = (((pixel >> 16) & 255) * 0.2126
                            + ((pixel >> 8) & 255) * 0.7152 + (pixel & 255) * 0.0722) / 255.0;
                    if (luminance > 0.82) weight *= 1.18;
                    red += ((pixel >> 16) & 255) * weight;
                    green += ((pixel >> 8) & 255) * weight;
                    blue += (pixel & 255) * weight;
                    total += weight;
                }
            }
            if (total > 1.0) {
                double mix = Math.min(1, radius / 3.0);
                int r = channel((red / total) * mix + ((src[index] >> 16) & 255) * (1 - mix));
                int g = channel((green / total) * mix + ((src[index] >> 8) & 255) * (1 - mix));
                int b = channel((blue / total) * mix + (src[index] & 255) * (1 - mix));
                dst[index] = (src[index] & 0xff000000) | r << 16 | g << 8 | b;
            }
        }
        image.setRGB(0, 0, w, h, dst, 0, w);
    }

    public double minimumDistance() { return mm / 1000.0 * 1.25; }

    /** 弥散圈像素半径 = 此系数 × 物距与焦距平面之间的屈光度差。无穷远对应 0 屈光度。 */
    public double blurScale(double focusDistance, int imageWidth) {
        double focal = mm / 1000.0;
        double focus = Math.max(minimumDistance(), focusDistance);
        return focal * focal * imageWidth * 2.4 / (SENSOR_WIDTH_METERS * apertureValue() * (1 - focal / focus));
    }

    double blurRadius(double depth, double focusDistance, int imageWidth) {
        if (!Double.isFinite(depth) || depth <= 0 || Double.isNaN(focusDistance)
                || focusDistance <= 0 || imageWidth <= 0) return 0;
        return scaledRadius(depth, Math.max(minimumDistance(), focusDistance), blurScale(focusDistance, imageWidth));
    }

    private double scaledRadius(double depth, double focus, double scale) {
        if (!Double.isFinite(depth) || depth <= 0) return 0;
        return Math.min(MAX_BLUR_RADIUS, scale * Math.abs(1 / Math.max(minimumDistance(), depth) - 1 / focus));
    }

    /** 对同一张底片应用镜头的轻微畸变和离轴色边，中心像素保持稳定。 */
    public void applyLensEffects(BufferedImage image) {
        if (image == null || image.getWidth() < 2 || image.getHeight() < 2 || mm == 35) return;
        int w = image.getWidth(), h = image.getHeight();
        double relative = 35.0 / mm - 1.0;
        double distortion = Math.clamp(relative * 0.018, -0.018, 0.018);
        double chromatic = Math.min(0.012, Math.abs(relative) * 0.004);
        if (Math.abs(distortion) < 1e-8 && chromatic < 1e-8) return;
        int[] src = image.getRGB(0, 0, w, h, null, 0, w);
        int[] dst = new int[src.length];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            double nx = (x + 0.5) * 2 / w - 1;
            double ny = (y + 0.5) * 2 / h - 1;
            double r2 = nx * nx + ny * ny;
            double radial = 1 + distortion * r2;
            double shift = chromatic * r2;
            int red = sampleChannel(src, w, h, nx * (radial + shift), ny * (radial + shift), 16);
            int green = sampleChannel(src, w, h, nx * radial, ny * radial, 8);
            int blue = sampleChannel(src, w, h, nx * (radial - shift), ny * (radial - shift), 0);
            dst[y * w + x] = (src[y * w + x] & 0xff000000) | red << 16 | green << 8 | blue;
        }
        image.setRGB(0, 0, w, h, dst, 0, w);
    }

    private static double centerDepth(double[] depth, int w, int h) {
        double[] center = new double[25];
        int count = 0;
        for (int y = Math.max(0, h / 2 - 2); y <= Math.min(h - 1, h / 2 + 2); y++) {
            for (int x = Math.max(0, w / 2 - 2); x <= Math.min(w - 1, w / 2 + 2); x++) {
                double value = depth[y * w + x];
                if (Double.isFinite(value) && value > 0) center[count++] = value;
            }
        }
        if (count == 0) return Double.POSITIVE_INFINITY;
        Arrays.sort(center, 0, count);
        return center[count / 2];
    }

    private static double nearestDepth(double[] depth) {
        double nearest = Double.POSITIVE_INFINITY;
        for (double value : depth) if (Double.isFinite(value) && value > 0) nearest = Math.min(nearest, value);
        return nearest;
    }

    private static boolean acceptsNeighbor(double distance, double neighbor, double focus) {
        if (!Double.isFinite(distance) || distance <= 0 || !Double.isFinite(neighbor) || neighbor <= 0) return false;
        if (distance < focus) return neighbor >= distance * 0.78;
        return !(neighbor < focus && neighbor < distance * 0.90);
    }

    private record SampleDirection(double cos, double sin, double bladeWeight) { }

    private static int sampleChannel(int[] source, int width, int height, double nx, double ny, int shift) {
        double px = Math.clamp((nx + 1) * 0.5 * width - 0.5, 0, width - 1);
        double py = Math.clamp((ny + 1) * 0.5 * height - 0.5, 0, height - 1);
        int x0 = (int) Math.floor(px), y0 = (int) Math.floor(py);
        int x1 = Math.min(width - 1, x0 + 1), y1 = Math.min(height - 1, y0 + 1);
        double tx = px - x0, ty = py - y0;
        double a = ((source[y0 * width + x0] >> shift) & 255) * (1 - tx)
                + ((source[y0 * width + x1] >> shift) & 255) * tx;
        double b = ((source[y1 * width + x0] >> shift) & 255) * (1 - tx)
                + ((source[y1 * width + x1] >> shift) & 255) * tx;
        return channel(a * (1 - ty) + b * ty);
    }

    private static int channel(double value) {
        return Math.max(0, Math.min(255, (int) (value + 0.5)));
    }
}
