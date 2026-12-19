package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.MapPaletteCodec;

/** 尺寸单位为四分之一格。居中裁切而不拉伸，墙面只显示预览，保留原片供取回和放大。 */
record WallSize(int width, int height) {
    static final WallSize DEFAULT = new WallSize(4, 4);

    WallSize {
        if (width < 1 || width > 16 || height < 1 || height > 16) throw new IllegalArgumentException("尺寸超出范围");
    }

    static WallSize parse(String width, String height) {
        return new WallSize(quarters(width), quarters(height));
    }

    private static int quarters(String value) {
        if (!value.matches("[0-4](?:\\.[0-9]{1,2})?")) throw new IllegalArgumentException("尺寸格式错误");
        double units = Double.parseDouble(value) * 4;
        if (units != (int) units) throw new IllegalArgumentException("尺寸必须是 0.25 格的倍数");
        return (int) units;
    }

    int columns() { return (width + 3) / 4; }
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
