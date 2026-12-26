package dev.becerritoo.minemories.common;

import java.awt.image.BufferedImage;

/** 快门时锁定的镜片与冲洗参数。EV 以半档为单位，色温和颗粒为离散档。 */
public record PhotoProfile(Lens lens, int ev, int warmth, int grain, boolean vignette, Optics optics, FilmStock stock,
                           CaptureSettings settings) {
    public PhotoProfile(Lens lens, int ev, int warmth, int grain, boolean vignette, Optics optics, FilmStock stock) {
        this(lens, ev, warmth, grain, vignette, optics, stock, CaptureSettings.STANDARD);
    }

    public PhotoProfile(Lens lens, int ev, int warmth, int grain, boolean vignette, Optics optics) {
        this(lens, ev, warmth, grain, vignette, optics, FilmStock.INSTANT);
    }

    public PhotoProfile(Lens lens, int ev, int warmth, int grain, boolean vignette) {
        this(lens, ev, warmth, grain, vignette, Optics.STANDARD);
    }
    public enum Lens {
        CLEAR("自然"), AMBER("琥珀"), SILVER("银盐"), POLAR("极地"), FADE("复古");

        public final String title;

        Lens(String title) {
            this.title = title;
        }
    }

    public static final PhotoProfile CLEAR = new PhotoProfile(Lens.CLEAR, 0, 0, 0, false);

    public PhotoProfile {
        if (settings == null || stock == null || optics == null || lens == null || ev < -4 || ev > 4 || warmth < -2 || warmth > 2 || grain < 0 || grain > 2) {
            throw new IllegalArgumentException("无效的冲洗参数");
        }
    }

    public String exposure() {
        return (ev > 0 ? "+" : "") + ev / 2.0 + " EV";
    }

    /** 与正式冲洗共用的曝光档位，取景器只传入低频测光结果。 */
    public double exposureStops(double meteringCorrection) {
        double correction = optics.mode() == Optics.Mode.M ? 0 : meteringCorrection;
        return ev / 2.0 + optics.stops() + correction;
    }

    public double exposureGain(double meteringCorrection) {
        double correction = Double.isFinite(meteringCorrection) ? meteringCorrection : 0;
        return Math.pow(2, Math.clamp(exposureStops(correction), -6.0, 6.0));
    }

    public double whiteBalanceRed() {
        return 1 + (settings.kelvin() - 5500) / 10000.0 + warmth * 0.06;
    }

    public double whiteBalanceBlue() {
        return 1 - (settings.kelvin() - 5500) / 10000.0 - warmth * 0.08;
    }

    // 协议 6 的旧客户端会原样回传令牌。随机部分不变，服务端始终按完整令牌查表。
    public String captureToken(String nonce) {
        if (equals(CLEAR)) return nonce;
        String lab = "lab1." + lens.name() + "." + ev + "." + warmth + "." + grain + "." + (vignette ? 1 : 0) + ".";
        if (!settings.equals(CaptureSettings.STANDARD)) nonce = "s1." + settings.meter() + "." + settings.kelvin()
                + "." + settings.focus() + "." + settings.distance() + "." + nonce;
        if (stock != FilmStock.INSTANT) nonce = "f1." + stock.name() + "." + nonce;
        if (optics.equals(Optics.STANDARD)) return lab + nonce;
        return lab + "o1." + optics.mm() + "." + optics.mode() + "." + optics.aperture() + "."
                + optics.shutter() + "." + optics.iso() + "." + nonce;
    }

    public static PhotoProfile fromToken(String token) {
        if (token == null || !token.startsWith("lab1.")) return CLEAR;
        String[] parts = token.split("\\.", 7);
        if (parts.length != 7 || parts[6].isEmpty() || !(parts[5].equals("0") || parts[5].equals("1"))) return CLEAR;
        try {
            Optics optics = Optics.STANDARD;
            if (parts[6].startsWith("o1.")) {
                String[] fields = parts[6].split("\\.", 7);
                if (fields.length != 7 || fields[6].isEmpty()) return CLEAR;
                optics = new Optics(Integer.parseInt(fields[1]), Optics.Mode.valueOf(fields[2]),
                        Integer.parseInt(fields[3]), Integer.parseInt(fields[4]), Integer.parseInt(fields[5]));
                parts[6] = fields[6];
            }
            FilmStock stock = FilmStock.INSTANT;
            if (parts[6].startsWith("f1.")) {
                String[] film = parts[6].split("\\.", 3);
                if (film.length != 3 || film[2].isEmpty()) return CLEAR;
                stock = FilmStock.valueOf(film[1]);
                parts[6] = film[2];
            }
            CaptureSettings settings = CaptureSettings.STANDARD;
            if (parts[6].startsWith("s1.")) {
                String[] fields = parts[6].split("\\.", 6);
                if (fields.length != 6 || fields[5].isEmpty()) return CLEAR;
                settings = new CaptureSettings(CaptureSettings.Meter.valueOf(fields[1]), Integer.parseInt(fields[2]),
                        CaptureSettings.Focus.valueOf(fields[3]), Integer.parseInt(fields[4]));
            }
            return new PhotoProfile(Lens.valueOf(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]),
                    Integer.parseInt(parts[4]), parts[5].equals("1"), optics, stock, settings);
        } catch (IllegalArgumentException ignored) {
            return CLEAR;
        }
    }

    /** 在相纸边框与地图量化前冲洗。仅修改调用方提供的工作副本。 */
    public void develop(BufferedImage image) {
        if (equals(CLEAR)) return;
        develop(image, settings.correction(image), true);
    }

    /**
     * 取景器使用的低成本共享成像路径。它复用正式冲洗的曝光、白平衡、镜片和胶片曲线，
     * 省略颗粒、暗角以及 {@link Optics#applyLensEffects(BufferedImage)} 的畸变/色差取样，
     * 避免在 160×96 的低频取样上制造额外开销。该方法不读取世界，也不会修改正式快门的原始捕获源。
     */
    public void developPreview(BufferedImage image, double meteringCorrection) {
        if (equals(CLEAR)) return;
        develop(image, meteringCorrection, false);
    }

    private void develop(BufferedImage image, double meteringCorrection, boolean finishing) {
        develop(image, meteringCorrection, finishing, FilmProcess.NORMAL);
    }

    private void develop(BufferedImage image, double meteringCorrection, boolean finishing, FilmProcess process) {
        int width = image.getWidth(), height = image.getHeight();
        var response = SensorResponse.of(this, meteringCorrection, process, false);
        double falloff = finishing && vignette ? optics.vignetteStrength() : 0;
        double sensor = finishing ? sensorNoise() : 0;
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            image.getRGB(0, y, width, 1, row, 0, width);
            double dy = (y + 0.5) * 2 / height - 1;
            for (int x = 0; x < width; x++) {
                int pixel = row[x];
                double r = SensorResponse.linear(pixel >> 16) * response.red();
                double g = SensorResponse.linear(pixel >> 8) * response.green();
                double b = SensorResponse.linear(pixel) * response.blue();
                double scale = response.scale(Math.max(r, Math.max(g, b)));
                row[x] = (pixel & 0xff000000) | finish(r * scale, g * scale, b * scale,
                        x, y, width, dy, falloff, finishing, process, sensor);
            }
            image.setRGB(0, y, width, 1, row, 0, width);
        }
    }

    /** 输入是已经过光学处理、尚未压缩高光的线性底片。最后一步才量化为显示 RGB。 */
    public BufferedImage developLinear(LinearRgb image, double correction) {
        return developLinear(image, correction, FilmProcess.NORMAL);
    }

    public BufferedImage developLinear(LinearRgb image, double correction, FilmProcess process) {
        return developLinear(image, correction, process, null);
    }

    /** 四帧降噪只按每个位置实际通过配准的样本数减弱传感器噪声。 */
    public BufferedImage developLinear(LinearRgb image, double correction, FilmProcess process, byte[] samples) {
        if (samples != null && samples.length != image.width() * image.height())
            throw new IllegalArgumentException("降噪样本尺寸不符");
        var result = new BufferedImage(image.width(), image.height(), BufferedImage.TYPE_INT_RGB);
        int[] out = ((java.awt.image.DataBufferInt) result.getRaster().getDataBuffer()).getData();
        renderLinear(image, correction, out, process.forStock(stock), samples);
        return result;
    }

    public void renderLinear(LinearRgb image, double correction, int[] out) {
        renderLinear(image, correction, out, FilmProcess.NORMAL, null);
    }

    private void renderLinear(LinearRgb image, double correction, int[] out, FilmProcess process, byte[] samples) {
        int w = image.width(), h = image.height();
        if (out.length != w * h) throw new IllegalArgumentException("输出尺寸不符");
        var response = SensorResponse.of(this, correction, process, image.unity() < 65535);
        double red = response.red() / image.unity(), green = response.green() / image.unity();
        double blue = response.blue() / image.unity();
        double falloff = vignette ? optics.vignetteStrength() : 0;
        double sensor = sensorNoise();
        for (int y = 0, i = 0; y < h; y++) {
            double dy = (y + .5) * 2 / h - 1;
            for (int x = 0; x < w; x++, i++) {
                double r = image.sample(i, 0) * red, g = image.sample(i, 1) * green, b = image.sample(i, 2) * blue;
                double scale = response.scale(Math.max(r, Math.max(g, b)));
                double noise = samples == null ? sensor : sensor * STACK_GAIN[Math.clamp(samples[i], 1, 4)];
                out[i] = 0xff000000 | finish(r * scale, g * scale, b * scale, x, y, w, dy, falloff, true, process, noise);
            }
        }
    }

    private static final double[] STACK_GAIN = {1, 1, Math.sqrt(.5), Math.sqrt(1.0 / 3), .5};

    /** 即时相纸模拟数码感光。负片使用乳剂颗粒，ISO 100 保留干净基线。 */
    public double sensorNoise() {
        return stock == FilmStock.INSTANT ? (Math.sqrt(1 << optics.iso()) - 1) * 1.25 : 0;
    }

    private int finish(double r, double g, double b, int x, int y, int width, double dy,
                       double falloff, boolean finishing, FilmProcess process, double sensor) {
        r = SensorResponse.display(r);
        g = SensorResponse.display(g);
        b = SensorResponse.display(b);
        if (sensor > 0) {
            // 两个均匀样本的差产生中心集中的亮度噪声，暗部叠加较弱的独立色噪。
            int bits = hash(x, y, 0x73b1);
            double shadow = 1 - (.213 * r + .715 * g + .072 * b) / 255;
            double amplitude = sensor * (.22 + .78 * shadow * shadow);
            double common = ((bits & 255) - (bits >>> 8 & 255)) * amplitude / 128;
            double color = amplitude * .32 * shadow / 127.5;
            r += common + ((bits >>> 16 & 255) - 127.5) * color;
            g += common;
            b += common + ((bits >>> 24) - 127.5) * color;
        }
        double luma = 0.213 * r + 0.715 * g + 0.072 * b;
        switch (lens) {
            case CLEAR -> { }
            case AMBER -> { r = r * 1.06 + 9; g = g * 0.99 + 4; b = b * 0.80 + 6; }
            case SILVER -> r = g = b = (luma - 115) * 1.22 + 115;
            case POLAR -> { r = r * 0.91 - 5; g = g * 1.06; b = b * 1.05 + 9; }
            case FADE -> {
                r = r * 0.61 + luma * 0.20 + 36;
                g = g * 0.62 + luma * 0.18 + 27;
                b = b * 0.56 + luma * 0.15 + 33;
            }
        }
        switch (stock) {
            case INSTANT -> { }
            case DAYLIGHT -> {
                double gray = (r + g + b) / 3;
                r += (r - gray) * 0.14;
                g += (g - gray) * 0.18;
                b += (b - gray) * 0.22 + 4;
            }
            case PORTRAIT -> { r = r * 0.95 + 16; g = g * 0.93 + 12; b = b * 0.88 + 11; }
            case MONO -> r = g = b = (r * 0.28 + g * 0.62 + b * 0.10 - 112) * 1.15 + 112;
        }
        if (process != FilmProcess.NORMAL) {
            r = (r - 118) * process.contrast + 118;
            g = (g - 118) * process.contrast + 118;
            b = (b - 118) * process.contrast + 118;
        }
        double dx = (x + 0.5) * 2 / width - 1;
        double radius = dx * dx + dy * dy;
        double light = 1 - falloff * radius * radius;
        // 同一位置的颗粒固定，不因 A/B 切换或重复冲洗而闪烁。
        double amount = finishing ? Math.max(0, grain + (stock == FilmStock.INSTANT ? 0 : optics.iso() * .38) + process.grain) : 0;
        double noise = amount == 0 ? 0 : amount * ((hash(x, y, 0) >>> 24) - 127.5) / 16;
        return channel(r * light + noise) << 16
                | channel(g * light + noise) << 8 | channel(b * light + noise);
    }

    /**
     * 最终成片入口。正式快门先应用镜头畸变和离轴色差，再执行包含颗粒与暗角的冲洗；
     * 缩略图测光只调用 developPreview，不会重复处理原始捕获源。
     */
    public void developCapture(BufferedImage image) {
        developCapture(image, settings.correction(image));
    }

    /** 客户端暗房与全尺寸导出传入同一原始世界帧的测光补偿。 */
    public void developCapture(BufferedImage image, double meteringCorrection) {
        developCapture(image, meteringCorrection, FilmProcess.NORMAL);
    }

    public void developCapture(BufferedImage image, double meteringCorrection, FilmProcess process) {
        if (equals(CLEAR)) return;
        optics.applyLensEffects(image);
        developOpticalImage(image, meteringCorrection, process);
    }

    /** 用于已应用镜头效果的图像，暗房调参只重算色调、噪声和暗角。 */
    public void developOpticalImage(BufferedImage image, double meteringCorrection, FilmProcess process) {
        if (equals(CLEAR)) return;
        develop(image, meteringCorrection, true, process.forStock(stock));
    }

    private static int hash(int x, int y, int salt) {
        int value = x * 0x1f123bb5 ^ y * 0x5f356495 ^ salt;
        value = (value ^ (value >>> 16)) * 0x45d9f3b;
        return value ^ (value >>> 16);
    }

    private static int channel(double value) {
        return Math.max(0, Math.min(255, (int) (value + 0.5)));
    }
}
