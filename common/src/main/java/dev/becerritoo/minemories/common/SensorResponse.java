package dev.becerritoo.minemories.common;

/** 单张、线性底片和实时取景共用的线性增益与高光曲线。 */
public record SensorResponse(double red, double green, double blue, double shoulder) {
    private static final double KNEE = .65;
    private static final double[] LINEAR = new double[256];
    private static final double[] DISPLAY = new double[65536];

    static {
        for (int i = 0; i < LINEAR.length; i++) {
            double s = i / 255.0;
            LINEAR[i] = s <= .04045 ? s / 12.92 : Math.pow((s + .055) / 1.055, 2.4);
        }
        for (int i = 0; i < DISPLAY.length; i++) {
            double x = i / 65535.0;
            DISPLAY[i] = 255 * (x <= .0031308 ? 12.92 * x : 1.055 * Math.pow(x, 1 / 2.4) - .055);
        }
    }

    public static SensorResponse of(PhotoProfile profile, double correction, FilmProcess process, boolean bracket) {
        double g = Math.scalb(profile.exposureGain(correction), process.forStock(profile.stock()).stops);
        double r = g * profile.whiteBalanceRed(), b = g * profile.whiteBalanceBlue();
        double max = Math.max(r, Math.max(g, b));
        // 普通底片把增益后的最大码值映射到白点。包围的扩展高光沿用渐近曲线。
        double shoulder = bracket ? 1 / (1 - KNEE) : max <= 1 ? 0 : (max - 1) / ((1 - KNEE) * (max - KNEE));
        return new SensorResponse(r, g, b, shoulder);
    }

    static double linear(int code) { return LINEAR[code & 255]; }

    static double display(double linear) {
        return DISPLAY[Math.clamp((int) (linear * 65535 + .5), 0, 65535)];
    }

    /** 在压缩之前检查每个通道，避免斑马纹漏掉饱和的纯色光源。 */
    public boolean highlight(int rgb) {
        return linear(rgb >> 16) * red >= 1 || linear(rgb >> 8) * green >= 1 || linear(rgb) * blue >= 1;
    }

    double scale(double peak) {
        if (shoulder == 0 || peak <= KNEE) return 1;
        double over = peak - KNEE;
        return (KNEE + over / (1 + shoulder * over)) / peak;
    }
}
