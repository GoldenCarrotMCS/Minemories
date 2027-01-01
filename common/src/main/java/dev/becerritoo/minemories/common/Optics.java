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
    private static final SampleDirection[][][] SIX = directions(6), SEVEN = directions(7), NINE = directions(9);
    public static final Optics STANDARD = new Optics(35, Mode.AUTO, 2, 2, 0);

    /** 多边形光圈的径向边界和亮度权重只在初始化时计算。 */
    private static SampleDirection[][][] directions(int blades) {
        var table = new SampleDirection[17][2][];
        double sector = Math.PI * 2 / blades;
        for (int samples : new int[] {8, 12, 16}) {
            for (int parity = 0; parity < 2; parity++) {
                SampleDirection[] directions = new SampleDirection[samples];
                for (int sample = 0; sample < samples; sample++) {
                    double angle = (sample + parity * 0.5) * Math.PI * 2 / samples;
                    double radius = Math.cos(sector / 2) / Math.cos(angle % sector - sector / 2);
                    double blade = 0.93 + 0.07 * Math.cos(angle * blades);
                    directions[sample] = new SampleDirection(Math.cos(angle) * radius, Math.sin(angle) * radius, blade);
                }
                table[samples][parity] = directions;
            }
        }
        return table;
    }

    public Optics {
        if (!supported(mm) || mode == null
                || aperture < 0 || aperture >= STOPS.length || shutter < 0 || shutter >= SPEEDS.length
                || iso < 0 || iso > 6) throw new IllegalArgumentException("无效镜头或曝光档位");
    }

    public static boolean supported(int mm) { return LensSpec.find(mm) != null; }
    public LensSpec spec() { return LensSpec.forMm(mm); }

    public int nextAperture(int step) {
        int first = spec().widest;
        return first + Math.floorMod(Math.max(first, aperture) - first + step, STOPS.length - first);
    }

    public double zoom() { return mm / 35.0; }
    public int stops() { return iso + 4 - aperture - shutter; }
    static String fNumber(int index) { return "F" + STOPS[index]; }
    public String fNumber() { return fNumber(aperture); }
    double apertureValue() { return Double.parseDouble(STOPS[aperture]); }
    public String speed() { return "1/" + SPEEDS[shutter]; }
    public int denominator() { return SPEEDS[shutter]; }
    /** 全画幅倒数法则，向更快的可用档位取整。 */
    public int handHeldSpeed() { return handHeldSpeed(mm); }
    public int handHeldSpeed(double focalMm) {
        for (int speed : SPEEDS) if (speed >= focalMm) return speed;
        return SPEEDS[SPEEDS.length - 1];
    }

    public record DepthRange(double near, double far, double hyperfocal) {
        public boolean contains(double distance) { return distance >= near && distance <= far; }
    }

    /** 薄透镜，36 mm 画幅，容许弥散圈直径 0.03 mm。仅作拍摄参考。 */
    public DepthRange depthRange(double meters) { return depthRange(meters, mm); }
    public DepthRange depthRange(double meters, double focalMm) {
        double f = focalMm / 1000.0;
        double base = f * f / (apertureValue() * .00003);
        double hyper = base + f;
        if (!Double.isFinite(meters)) return new DepthRange(base, Double.POSITIVE_INFINITY, hyper);
        double subject = Math.max(minimumDistance(), meters);
        return new DepthRange(base * subject / (base + subject - f),
                subject >= hyper ? Double.POSITIVE_INFINITY : base * subject / (hyper - subject), hyper);
    }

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
        // 拨盘和场景预设限制新拍摄；构造器仍能还原原有 0–6 档的协议 6 令牌。
        int first = LensSpec.forMm(mm).widest;
        if ((mode == Mode.A || mode == Mode.M) && aperture < 0) throw new IllegalArgumentException("无效光圈档位");
        aperture = Math.max(first, aperture);
        return switch (mode) {
            case AUTO -> new Optics(mm, mode, 2, 2, 0);
            case A -> new Optics(mm, mode, aperture, Math.clamp(4 + iso - aperture, 0, 6), iso);
            case S -> new Optics(mm, mode, Math.clamp(4 + iso - shutter, first, 6), shutter, iso);
            case M -> new Optics(mm, mode, aperture, shutter, iso);
        };
    }

    /** 直接调整投影，长焦也使用完整帧缓冲。 */
    public static float fieldOfView(float degrees, int mm) {
        return supported(mm) ? projectedFov(degrees, mm) : degrees;
    }

    /** 短片允许两档之间的连续焦距，不把它写回照片档位和器材协议。 */
    public static float projectedFov(float degrees, double mm) {
        if (mm == 35 || !(mm > 0) || !Double.isFinite(mm)) return degrees;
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
        focus(image, depth, settings, .5, .5);
    }

    public void focus(BufferedImage image, double[] depth, CaptureSettings settings, double u, double v) {
        if (!depthOfField(settings)) return;
        int w = image.getWidth(), h = image.getHeight();
        if (w < 3 || h < 3 || depth == null || depth.length < w * h) return;
        var raster = new Packed(image.getRGB(0, 0, w, h, null, 0, w));
        focus(raster, w, h, depth, settings, u, v);
        image.setRGB(0, 0, w, h, raster.out, 0, w);
    }

    public LinearRgb focus(LinearRgb image, double[] depth, CaptureSettings settings, double u, double v) {
        if (!depthOfField(settings) || image.width() < 3 || image.height() < 3) return image;
        if (depth == null || depth.length < image.width() * image.height()) return image;
        var raster = new Linear(image);
        focus(raster, image.width(), image.height(), depth, settings, u, v);
        return raster.out;
    }

    private void focus(Raster raster, int w, int h, double[] depth, CaptureSettings settings, double u, double v) {
        double target = settings.meters();
        if (settings.focus() == CaptureSettings.Focus.AFC) {
            target = pointDepth(depth, w, h, Math.min(w - 1, (int) (w * u)), Math.min(h - 1, (int) (h * v)));
        }
        double focus = Math.max(minimumDistance(), target);
        double scale = blurScale(focus, w);
        var iris = switch (spec().blades) {
            case 7 -> SEVEN;
            case 9 -> NINE;
            default -> SIX;
        };
        double highlight = raster.highlight();
        // 小于半像素的近侧弥散圈仍视为合焦。天空、无效深度不参与轮廓合成。
        double nearLimit = 1 / (1 / focus + .5 / scale);
        int nearRadius = 0;
        boolean background = false;
        BackgroundBlur far = null;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int index = y * w + x;
            double distance = depth[index];
            double blur = scaledRadius(distance, focus, scale);
            if (distance > 0 && distance < nearLimit) nearRadius = Math.max(nearRadius, (int) Math.round(blur));
            else if (distance >= nearLimit && Double.isFinite(distance)) background = true;
            if (blur <= .5) continue;
            int radius = (int) Math.ceil(blur);
            if (distance > focus && radius >= 4) {
                if (far == null) far = new BackgroundBlur(raster, depth, w, h, focus, spec().blades);
                far.apply(x, y, distance, radius);
                continue;
            }
            int samples = radius <= 3 ? 8 : radius <= 8 ? 12 : 16;
            int rings = radius > 8 ? 3 : radius > 3 ? 2 : 1;
            SampleDirection[] directions;
            int r0 = raster.read(index, 0), g0 = raster.read(index, 1), b0 = raster.read(index, 2);
            double red = r0, green = g0, blue = b0;
            double total = 1.0;
            for (int ring = 1; ring <= rings; ring++) {
                double ringRadius = radius * ring / (double) rings;
                directions = iris[samples][ring & 1];
                for (int sample = 0; sample < samples; sample++) {
                    SampleDirection direction = directions[sample];
                    int sx = x + (int) Math.round(direction.x() * ringRadius);
                    int sy = y + (int) Math.round(direction.y() * ringRadius);
                    if (sx < 0 || sx >= w || sy < 0 || sy >= h) continue;
                    int other = sy * w + sx;
                    double neighbor = depth[other];
                    if (!acceptsNeighbor(distance, neighbor, focus)) continue;
                    int r = raster.read(other, 0), g = raster.read(other, 1), b = raster.read(other, 2);
                    double weight = direction.bladeWeight() * (ring == rings ? 1.0 : 0.82);
                    // 在已有深度拒绝边界内平滑降低跨轮廓权重，减少细枝和发丝附近的色边。
                    double separation = Math.abs(neighbor - distance) / (.18 * neighbor);
                    weight *= 1 - separation * separation;
                    if (r * 0.2126 + g * 0.7152 + b * 0.0722 > highlight) weight *= 1.18;
                    red += r * weight;
                    green += g * weight;
                    blue += b * weight;
                    total += weight;
                }
            }
            if (total > 1.0) {
                double mix = Math.min(1, (blur - .5) / 2.5);
                mix = mix * mix * (3 - 2 * mix);
                raster.write(index, (red / total) * mix + r0 * (1 - mix),
                        (green / total) * mix + g0 * (1 - mix), (blue / total) * mix + b0 * (1 - mix));
            }
        }
        if (nearRadius > 0 && background) {
            ForegroundBlur.compose(raster, w, h, depth, nearLimit, focus, scale, nearRadius, spec().blades);
        }
    }

    public double minimumDistance() { return spec().nearDm / 10.0; }

    /** 用户开启暗角才生效；内置镜头沿用原曲线，其余镜头收光圈时衰减。 */
    public double vignetteStrength() { return vignetteStrength(mm); }
    public double vignetteStrength(double focalMm) {
        var lens = spec();
        int closed = Math.max(0, aperture - lens.widest);
        double strength = lens.isZoom() && focalMm != mm ? LensSpec.zoomFalloff(focalMm) : lens.falloff;
        return mm == 35 ? strength : strength / (1 + closed * 0.35);
    }

    /** 弥散圈像素半径 = 此系数 × 物距与焦距平面之间的屈光度差。无穷远对应 0 屈光度。 */
    public double blurScale(double focusDistance, int imageWidth) {
        return blurScale(focusDistance, imageWidth, mm);
    }

    public double blurScale(double focusDistance, int imageWidth, double focalMm) {
        double focal = focalMm / 1000.0;
        double focus = Math.max(minimumDistance(), focusDistance);
        return focal * focal * imageWidth * 2.4 / (SENSOR_WIDTH_METERS * apertureValue() * (1 - focal / focus));
    }

    double blurRadius(double depth, double focusDistance, int imageWidth) {
        if (!Double.isFinite(depth) || depth <= 0 || Double.isNaN(focusDistance)
                || focusDistance <= 0 || imageWidth <= 0) return 0;
        return scaledRadius(depth, Math.max(minimumDistance(), focusDistance), blurScale(focusDistance, imageWidth));
    }

    static double scaledRadius(double depth, double focus, double scale) {
        if (!Double.isFinite(depth) || depth <= 0) return 0;
        // 只能限制镜头的焦平面，不能把更近的实物一起移动到焦平面上。
        return Math.min(MAX_BLUR_RADIUS, scale * Math.abs(1 / depth - 1 / focus));
    }

    /** 对同一张底片应用镜头的轻微畸变和离轴色边，中心像素保持稳定。 */
    public void applyLensEffects(BufferedImage image) {
        if (image == null || image.getWidth() < 2 || image.getHeight() < 2 || mm == 35) return;
        int w = image.getWidth(), h = image.getHeight();
        var raster = new Packed(image.getRGB(0, 0, w, h, null, 0, w));
        warp(raster, w, h);
        image.setRGB(0, 0, w, h, raster.out, 0, w);
    }

    public LinearRgb applyLensEffects(LinearRgb image) {
        if (image.width() < 2 || image.height() < 2 || mm == 35) return image;
        var raster = new Linear(image);
        warp(raster, image.width(), image.height());
        return raster.out;
    }

    /** 有效帧数按绿色通道的畸变坐标取最近邻，缩略图取对应区域的中心。 */
    public byte[] sampleCounts(byte[] counts, int width, int height, int w, int h) {
        if (counts == null) return null;
        if (counts.length != (long) width * height || w < 1 || h < 1 || w > width || h > height)
            throw new IllegalArgumentException("降噪样本尺寸不符");
        double distortion = width < 2 || height < 2 ? 0 : spec().distortion;
        if (distortion == 0 && width == w && height == h) return counts;
        byte[] out = new byte[w * h];
        for (int y = 0; y < h; y++) {
            double ny = (y + .5) * 2 / h - 1;
            for (int x = 0; x < w; x++) {
                double nx = (x + .5) * 2 / w - 1;
                double radial = 1 + distortion * (nx * nx + ny * ny);
                int sx = Math.clamp((int) ((1 + nx * radial) * .5 * width), 0, width - 1);
                int sy = Math.clamp((int) ((1 + ny * radial) * .5 * height), 0, height - 1);
                out[y * w + x] = counts[sy * width + sx];
            }
        }
        return out;
    }

    // 以长边 480 像素时的色边宽度为上限，避免 UHD 和 8K 边缘出现多像素重影。
    double chromaticScale(int w, int h) {
        return spec().chromatic * Math.min(1, 480.0 / Math.max(w, h));
    }

    private void warp(Raster raster, int w, int h) {
        var lens = spec();
        double distortion = lens.distortion;
        double chromatic = chromaticScale(w, h);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            double nx = (x + 0.5) * 2 / w - 1;
            double ny = (y + 0.5) * 2 / h - 1;
            double r2 = nx * nx + ny * ny;
            double radial = 1 + distortion * r2;
            double shift = chromatic * r2;
            raster.write(y * w + x,
                    sampleChannel(raster, w, h, nx * (radial + shift), ny * (radial + shift), 0),
                    sampleChannel(raster, w, h, nx * radial, ny * radial, 1),
                    sampleChannel(raster, w, h, nx * (radial - shift), ny * (radial - shift), 2));
        }
    }

    private static double pointDepth(double[] depth, int w, int h, int cx, int cy) {
        double[] center = new double[25];
        int count = 0;
        for (int y = Math.max(0, cy - 2); y <= Math.min(h - 1, cy + 2); y++) {
            for (int x = Math.max(0, cx - 2); x <= Math.min(w - 1, cx + 2); x++) {
                double value = depth[y * w + x];
                if (Double.isFinite(value) && value > 0) center[count++] = value;
            }
        }
        if (count == 0) return Double.POSITIVE_INFINITY;
        Arrays.sort(center, 0, count);
        return center[count / 2];
    }

    private static boolean acceptsNeighbor(double distance, double neighbor, double focus) {
        if (!Double.isFinite(distance) || distance <= 0 || !Double.isFinite(neighbor) || neighbor <= 0) return false;
        // 与取景着色器一致：屈光度差不超过 18%，且采样不能越过焦平面。
        if (Math.abs(neighbor - distance) > 0.18 * neighbor) return false;
        return !((distance < focus && neighbor > focus) || (distance > focus && neighbor < focus));
    }

    private record SampleDirection(double x, double y, double bladeWeight) { }

    private static double sampleChannel(Raster source, int width, int height, double nx, double ny, int c) {
        double px = Math.clamp((nx + 1) * 0.5 * width - 0.5, 0, width - 1);
        double py = Math.clamp((ny + 1) * 0.5 * height - 0.5, 0, height - 1);
        int x0 = (int) Math.floor(px), y0 = (int) Math.floor(py);
        int x1 = Math.min(width - 1, x0 + 1), y1 = Math.min(height - 1, y0 + 1);
        double tx = px - x0, ty = py - y0;
        double a = source.linear(y0 * width + x0, c) * (1 - tx) + source.linear(y0 * width + x1, c) * tx;
        double b = source.linear(y1 * width + x0, c) * (1 - tx) + source.linear(y1 * width + x1, c) * tx;
        return source.encode(a * (1 - ty) + b * ty);
    }

    // 两种像素格式走同一套光圈、边缘拒绝与色差采样；输入永远只读。
    interface Raster {
        int read(int i, int c);
        // 面积采样和前景覆盖按线性光混合；16 位底片本身已是线性，不能套用显示曲线。
        default int linear(int i, int c) { return read(i, c); }
        int developed(int i, int c);
        default double encode(double value) { return value; }
        void write(int i, double r, double g, double b);
        double highlight();
    }

    private record Packed(int[] src, int[] out) implements Raster {
        Packed(int[] src) { this(src, src.clone()); }
        public int read(int i, int c) { return src[i] >> (16 - 8 * c) & 255; }
        public int linear(int i, int c) { return Transfer.LINEAR[read(i, c)]; }
        public int developed(int i, int c) { return Transfer.LINEAR[out[i] >> (16 - 8 * c) & 255]; }
        public double encode(double value) { return Transfer.SRGB[Math.clamp((int) (value + .5), 0, 65535)] & 255; }
        public double highlight() { return 255 * .82; }
        public void write(int i, double r, double g, double b) {
            out[i] = (src[i] & 0xff000000) | (int) (r + .5) << 16 | (int) (g + .5) << 8 | (int) (b + .5);
        }
    }

    // 仅在普通照片需要线性采样时初始化。单个白点分摊到大光圈后不能按 8 位直接舍入。
    private static final class Transfer {
        static final int[] LINEAR = new int[256];
        static final byte[] SRGB = new byte[65536];
        static {
            for (int i = 0; i < LINEAR.length; i++)
                LINEAR[i] = (int) Math.round(65535 * SensorResponse.linear(i));
            for (int i = 0; i < SRGB.length; i++)
                SRGB[i] = (byte) Math.round(SensorResponse.display(i / 65535.0));
        }
    }

    private record Linear(LinearRgb src, LinearRgb out) implements Raster {
        Linear(LinearRgb src) { this(src, src.copy()); }
        public int read(int i, int c) { return src.sample(i, c); }
        public int developed(int i, int c) { return out.sample(i, c); }
        public double highlight() { return src.unity() * Math.pow((.82 + .055) / 1.055, 2.4); }
        public void write(int i, double r, double g, double b) {
            short[] pixels = out.pixels();
            pixels[3*i] = (short) (r + .5);
            pixels[3*i+1] = (short) (g + .5);
            pixels[3*i+2] = (short) (b + .5);
        }
    }
}
