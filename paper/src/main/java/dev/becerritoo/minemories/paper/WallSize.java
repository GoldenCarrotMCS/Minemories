package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.MapPaletteCodec;
import dev.becerritoo.minemories.common.WallPhoto;

/** 尺寸单位为四分之一格。居中裁切而不拉伸，墙面只显示预览，保留原片供取回和放大。 */
record WallSize(int width, int height) {
    static final WallSize DEFAULT = new WallSize(4, 4);

    static WallSize stored(int[] data) {
        return data != null && data.length == 2 && WallPhoto.validSize(data[0], data[1])
                ? new WallSize(data[0], data[1]) : null;
    }

    /** 以底库实际像素估算适合近看的范围。长边每格约 256–512 像素，至少一个尺寸可选。 */
    record Source(int width, int height) {
        Source {
            if (width < 1 || height < 1 || width > 8192 || height > 8192) throw new IllegalArgumentException();
        }

        int minimum() { return Math.clamp(Math.ceilDiv(Math.max(width, height), 128), 1, maximum()); }
        int maximum() { return Math.clamp(Math.max(width, height) / 64, 1, WallPhoto.MAX_QUARTERS); }

        WallSize fit(int edge) {
            int longest = Math.max(width, height);
            return new WallSize(Math.max(1, Math.round(width * edge / (float) longest)),
                    Math.max(1, Math.round(height * edge / (float) longest)));
        }

        // 最大档优先精确比例。例如 3:2 使用 15.75×10.5，避免把 16×10.75 当作 3:2。
        WallSize largest() {
            for (int edge = WallPhoto.MAX_QUARTERS; edge > WallPhoto.MAX_QUARTERS - 4; edge--) {
                var size = fit(edge);
                if (retained(size) == 1) return size;
            }
            return fit(WallPhoto.MAX_QUARTERS);
        }

        // 手动指定的是可用边界。按底库比例联动，短边取最接近的四分之一格。
        WallSize within(WallSize bounds) {
            var max = largest();
            if (bounds.width >= max.width && bounds.height >= max.height) return max;
            if (width * bounds.height >= height * bounds.width)
                return new WallSize(bounds.width, Math.max(1, Math.round(height * bounds.width / (float) width)));
            return new WallSize(Math.max(1, Math.round(width * bounds.height / (float) height)), bounds.height);
        }

        // 先减少裁切，再优先选择占墙较小的同等比例尺寸。
        WallSize best(int available) {
            int last = Math.min(maximum(), available);
            WallSize best = fit(last >= minimum() ? minimum() : Math.max(1, last - 3));
            for (int edge = best.longest() + 1; edge <= last; edge++) {
                var candidate = fit(edge);
                if (retained(candidate) > retained(best) || last < minimum() && retained(candidate) == retained(best)) best = candidate;
            }
            return best;
        }

        double retained(WallSize size) {
            int a = width * size.height, b = height * size.width;
            return Math.min(a, b) / (double) Math.max(a, b);
        }
    }

    WallSize {
        if (!WallPhoto.validSize(width, height)) throw new IllegalArgumentException("尺寸超出范围");
    }

    static WallSize parse(String width, String height) {
        return new WallSize(quarters(width), quarters(height));
    }

    private static int quarters(String value) {
        if (!value.matches("(?:[0-9]|1[0-6])(?:\\.[0-9]{1,2})?")) throw new IllegalArgumentException("尺寸格式错误");
        double units = Double.parseDouble(value) * 4;
        if (units != (int) units) throw new IllegalArgumentException("尺寸必须是 0.25 格的倍数");
        return (int) units;
    }

    int columns() { return (width + 3) / 4; }
    int longest() { return Math.max(width, height); }
    int rows() { return (height + 3) / 4; }
    String label() { return width / 4.0 + " × " + height / 4.0 + " 格"; }
    int pixelsWide() { return 64 * width / Math.max(width, height); }
    int pixelsHigh() { return 64 * height / Math.max(width, height); }

    /** 对地图色板先还原 RGB 再按面积取平均，避免直接抽样放大抖动噪点。 */
    int[] preview(byte[] source) {
        boolean mural = MapPaletteCodec.validMural(source);
        if (!mural && !MapPaletteCodec.valid(source)) throw new IllegalArgumentException("无效照片");
        int stride = mural ? MapPaletteCodec.MURAL_SIZE : MapPaletteCodec.MAP_SIZE;
        int side = mural ? stride : MapPaletteCodec.PHOTO_HEIGHT;
        int w = side * width / Math.max(width, height), h = side * height / Math.max(width, height);
        int left = (stride - w) / 2, top = (mural ? 0 : MapPaletteCodec.PHOTO_Y) + (side - h) / 2;
        int pw = pixelsWide(), ph = pixelsHigh();
        int[] result = new int[pw * ph];
        for (int y = 0; y < ph; y++) for (int x = 0; x < pw; x++) {
            int r = 0, g = 0, b = 0, n = 0;
            for (int v = y * h / ph; v < (y + 1) * h / ph; v++) {
                for (int u = x * w / pw; u < (x + 1) * w / pw; u++) {
                    int rgb = MapPaletteCodec.rgb(source[(top + v) * stride + left + u]);
                    r += rgb >> 16 & 255;
                    g += rgb >> 8 & 255;
                    b += rgb & 255;
                    n++;
                }
            }
            result[y * pw + x] = (r / n << 16) | (g / n << 8) | (b / n);
        }
        return result;
    }
}
