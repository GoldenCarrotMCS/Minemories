package dev.becerritoo.minemories.common;

import java.awt.image.BufferedImage;

/** 距离以分米保存，0 表示无穷远；旧底片不补偿场景亮度。 */
public record CaptureSettings(Meter meter, int kelvin, Focus focus, int distance) {
    public enum Meter {
        OFF("关闭"), MATRIX("矩阵"), CENTER("中央重点"), SPOT("点测光");
        public final String label;
        Meter(String label) { this.label = label; }
    }
    public enum Focus { AFC, AFS, MF }
    public static final CaptureSettings STANDARD = new CaptureSettings(Meter.OFF, 5500, Focus.AFC, 0);

    public CaptureSettings {
        if (meter == null || focus == null || kelvin < 2000 || kelvin > 10000 || distance < 0 || distance > 640)
            throw new IllegalArgumentException("无效的拍摄参数");
    }

    public double meters() { return distance == 0 ? Double.POSITIVE_INFINITY : distance / 10.0; }
    public String focusLabel() {
        return switch (focus) {
            case AFC -> "AF-C";
            case AFS -> "AF-S";
            case MF -> "MF " + (distance == 0 ? "∞" : meters() + "m");
        };
    }

    /** 对裁切后画面进行稀疏线性亮度测量。限于两档，保留昼夜差别。 */
    public double correction(BufferedImage image) {
        return correction(image, .5, .5);
    }

    public double correction(BufferedImage image, double u, double v) {
        return Math.clamp(reading(image, u, v), -2, 2);
    }

    /** 手动曝光表显示未截断的偏差，自动增益仍限制在两档。 */
    public double reading(BufferedImage image, double u, double v) {
        return reading(image.getWidth(), image.getHeight(), u, v, (x, y) -> {
            int rgb = image.getRGB(x, y);
            return 0.213 * linear(rgb >> 16) + 0.715 * linear(rgb >> 8) + 0.072 * linear(rgb);
        });
    }

    public double correction(LinearRgb image, double u, double v) {
        return Math.clamp(reading(image.width(), image.height(), u, v, (x, y) -> {
            int i = y * image.width() + x;
            return (0.213 * image.sample(i, 0) + 0.715 * image.sample(i, 1) + 0.072 * image.sample(i, 2)) / image.unity();
        }), -2, 2);
    }

    private interface Luminance { double at(int x, int y); }

    private double reading(int w, int h, double u, double v, Luminance luma) {
        if (meter == Meter.OFF) return 0;
        if (meter != Meter.SPOT) { u = .5; v = .5; }
        int sx = Math.max(1, w / 96), sy = Math.max(1, h / 64);
        double sum = 0, weights = 0;
        for (int y = sy / 2; y < h; y += sy) for (int x = sx / 2; x < w; x += sx) {
            double dx = (x + 0.5) / w - u, dy = (y + 0.5) / h - v;
            double r2 = dx * dx + dy * dy;
            if (meter == Meter.SPOT && r2 > 0.01) continue;
            double weight = meter == Meter.CENTER ? 1 + 10 * Math.exp(-32 * r2) : 1;
            sum += weight * luma.at(x, y);
            weights += weight;
        }
        return weights == 0 ? 0 : Math.log(0.18 / Math.max(0.001, sum / weights)) / Math.log(2);
    }

    private static double linear(int channel) {
        double s = (channel & 255) / 255.0;
        return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }
}
