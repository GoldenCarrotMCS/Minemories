package dev.becerritoo.minemories.client;

/** 单个在途帧，固定大小的线性 RGB 累积器。慢门使用实际采样间隔的梯形积分。 */
final class Exposure {
    private static final float[] LINEAR = new float[256];
    static {
        for (int i = 0; i < 256; i++) {
            double x = i / 255.0;
            LINEAR[i] = (float) (x <= .04045 ? x / 12.92 : Math.pow((x + .055) / 1.055, 2.4));
        }
    }
    final Shot shot;
    final long created = System.nanoTime();
    volatile boolean reading;
    int count;
    long first, last;
    private float[] sum;
    private int[] previous;
    private float weight;
    Exposure(Shot shot) { this.shot = shot; }

    boolean due(long now) {
        if (reading) return false;
        var drive = shot.drive();
        if (count == 0 || drive.millis == 0) return true;
        long interval = drive.millis * 1_000_000L / (drive.count - 1);
        return now - last >= interval || now - first >= drive.millis * 1_000_000L;
    }
    boolean finalFrame(long now) {
        var drive = shot.drive();
        return count + 1 >= drive.count || count > 0 && drive.millis > 0 && now - first >= drive.millis * 1_000_000L;
    }
    void add(int[] pixels, long now) {
        if (count == 0) { first = now; sum = new float[pixels.length * 3]; }
        if (sum.length != pixels.length * 3 || count > 0 && now <= last) throw new IllegalArgumentException("帧序列无效");
        var mode = shot.drive();
        float dt = count == 0 ? 0 : (now - last) / 1_000_000f;
        float gain = mode.gain(count);
        for (int i = 0, j = 0; i < pixels.length; i++) {
            for (int shift = 16; shift >= 0; shift -= 8, j++) {
                int code = pixels[i] >> shift & 255;
                float value = LINEAR[code];
                switch (mode) {
                    case SLOW -> { if (count > 0) sum[j] += dt * .5f * (value + LINEAR[previous[i] >> shift & 255]); }
                    case TRAIL -> sum[j] = Math.max(sum[j], value);
                    case BRACKET -> {
                        // 光照贴图在 sRGB 纹理相乘之前改变；不对未响应光照档的天空/发光像素外推。
                        if (count == 0) sum[j] = value;
                        else {
                            int base = previous[i] >> shift & 255;
                            if (gain < 1 && base >= 245 && code < base - 2 && code >= base * .45f)
                                sum[j] = Math.max(valueOf(code / gain), sum[j]);
                            if (gain > 1 && base < 80 && code > base && code <= base * 2 + 3)
                                sum[j] = (sum[j] + valueOf(code / gain)) * .5f;
                        }
                    }
                    default -> sum[j] += value;
                }
            }
        }
        if (mode == Shot.Drive.SLOW || mode == Shot.Drive.BRACKET && count == 0) previous = pixels;
        weight = switch (mode) { case SLOW -> weight + dt; case TRAIL, BRACKET -> 1; default -> count + 1; };
        last = now;
        count++;
    }
    private static float valueOf(float code) {
        return code <= 10.31475f ? code / (255 * 12.92f) : (float) Math.pow((code / 255.0 + .055) / 1.055, 2.4);
    }
    record Result(Shot shot, int frames, long millis, short[] linear, int white) { }
    Result finish(int[] pixels) {
        if (count < 2 || weight <= 0) throw new IllegalStateException("有效采样不足");
        int white = shot.drive() == Shot.Drive.BRACKET ? 12288 : 65535;
        short[] linear = new short[sum.length];
        for (int i = 0, j = 0; i < pixels.length; i++) {
            int rgb = 255;
            for (int k = 0; k < 3; k++, j++) {
                double x = sum[j] / weight;
                linear[j] = (short) Math.min(65535, Math.round(x * white));
                if (white != 65535 && x > .65) x = .65 + .35 * (x - .65) / (x - .30);
                rgb = rgb << 8 | Math.clamp(Math.round(255 * (x <= .0031308 ? x * 12.92 : 1.055 * Math.pow(x, 1/2.4) - .055)), 0, 255);
            }
            pixels[i] = rgb;
        }
        sum = null;
        previous = null;
        return new Result(shot, count, (last - first) / 1_000_000L, linear, white);
    }
}
