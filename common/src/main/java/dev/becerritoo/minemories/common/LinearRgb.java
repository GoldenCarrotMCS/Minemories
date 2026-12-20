package dev.becerritoo.minemories.common;

/** 交错无符号 16 位线性 RGB。unity 表示场景亮度 1，不一定是最大码值。 */
public record LinearRgb(int width, int height, int unity, short[] pixels) {
    public LinearRgb {
        if (width < 1 || height < 1 || unity < 1 || unity > 65535 || pixels.length != 3L * width * height)
            throw new IllegalArgumentException("线性底片尺寸或白电平无效");
    }

    public int sample(int index, int channel) {
        return Short.toUnsignedInt(pixels[index * 3 + channel]);
    }

    LinearRgb copy() { return new LinearRgb(width, height, unity, pixels.clone()); }

    /** 暗房预览先在线性空间做面积平均，不漏掉小于预览像素的高光。 */
    public LinearRgb reduce(int w, int h) {
        if (w == width && h == height) return this;
        if (w < 1 || h < 1 || w > width || h > height) throw new IllegalArgumentException("缩略图尺寸无效");
        short[] out = new short[w * h * 3];
        for (int y = 0, dst = 0; y < h; y++) {
            int top = y * height / h, bottom = (y + 1) * height / h;
            for (int x = 0; x < w; x++) {
                int left = x * width / w, right = (x + 1) * width / w;
                long r = 0, g = 0, b = 0;
                for (int sy = top; sy < bottom; sy++) for (int sx = left; sx < right; sx++) {
                    int i = sy * width + sx;
                    r += sample(i, 0); g += sample(i, 1); b += sample(i, 2);
                }
                int n = (right - left) * (bottom - top);
                out[dst++] = (short) ((r + n / 2) / n);
                out[dst++] = (short) ((g + n / 2) / n);
                out[dst++] = (short) ((b + n / 2) / n);
            }
        }
        return new LinearRgb(w, h, unity, out);
    }
}
