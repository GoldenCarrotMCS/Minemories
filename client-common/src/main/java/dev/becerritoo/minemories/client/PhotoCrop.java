package dev.becerritoo.minemories.client;

import java.nio.ByteBuffer;

/** 从窗口世界帧按取景遮幅居中裁切。优先原生像素，受堆预算和 UHD 上限约束，不插值放大。 */
record PhotoCrop(int x, int y, int w, int h, int width, int height) {
    static PhotoCrop fit(Shot.Format format, int sourceWidth, int sourceHeight) {
        var runtime = Runtime.getRuntime();
        long free = runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory();
        return fit(format, sourceWidth, sourceHeight, free);
    }

    static PhotoCrop fit(Shot.Format format, int sourceWidth, int sourceHeight, long free) {
        if (sourceWidth <= 0 || sourceHeight <= 0) throw new IllegalArgumentException("窗口尺寸无效");
        double scale = Math.min(sourceWidth / (double) format.w, sourceHeight / (double) format.h);
        int w = Math.clamp(Math.round(format.w * scale), 1, sourceWidth);
        int h = Math.clamp(Math.round(format.h * scale), 1, sourceHeight);
        // 仅在旧 HD 路径之上放宽。估计包含原图、深度、成片和编码副本，预留 128 MiB 给游戏。
        long budget = Math.min(3840L * 2160, (free - (128L << 20)) / 48);
        int x = (sourceWidth - w) / 2, y = (sourceHeight - h) / 2;
        if ((long) w * h <= budget && Math.max(w, h) <= 3840)
            return new PhotoCrop(x, y, w, h, w, h);
        // 超出预算时回到稳定的整档尺寸，避免堆占用略变就导致两张同机位照片无法合成。
        for (int step = 6; step > 3; step--) {
            int ow = format.w * step / 3, oh = format.h * step / 3;
            if (ow <= w && oh <= h && (long) ow * oh <= budget)
                return new PhotoCrop(x, y, w, h, ow, oh);
        }
        return new PhotoCrop(x, y, w, h, Math.min(w, format.w), Math.min(h, format.h));
    }

    boolean reduced() { return width != w || height != h; }
    String dimensions() { return width + "×" + height; }
    String description() {
        if (reduced()) return "兼容缩小 · " + w + "×" + h + " → " + dimensions();
        return "原生裁切 · " + dimensions() + (width * height < 1280 * 720 ? " · 可提高启动器分辨率" : "");
    }

    boolean unchanged(int sourceWidth, int sourceHeight) {
        return width == sourceWidth && height == sourceHeight;
    }

    // 输入是原版截图的 RGBA，逐行拷贝或对每个输出像素覆盖的源像素取平均。
    void copy(ByteBuffer src, int stridePixels, ByteBuffer dst) {
        for (int row = 0; row < height; row++) {
            if (width == w && height == h) {
                dst.put(row * width * 4, src, ((y + row) * stridePixels + x) * 4, width * 4);
                continue;
            }
            // 以输出宽高为单位计算两个像素的交叠面积，非整数缩放不会跳过半个像素。
            int top = row * h, bottom = top + h;
            long area = (long) w * h;
            for (int col = 0; col < width; col++) {
                int left = col * w, right = left + w;
                long r = 0, g = 0, b = 0;
                for (int sy = top / height; sy * height < bottom; sy++) {
                    int dy = Math.min(bottom, (sy + 1) * height) - Math.max(top, sy * height);
                    int p = ((y + sy) * stridePixels + x + left / width) * 4;
                    for (int sx = left / width; sx * width < right; sx++, p += 4) {
                        int dx = Math.min(right, (sx + 1) * width) - Math.max(left, sx * width);
                        long weight = (long) dx * dy;
                        r += (src.get(p) & 255) * weight;
                        g += (src.get(p + 1) & 255) * weight;
                        b += (src.get(p + 2) & 255) * weight;
                    }
                }
                int out = (row * width + col) * 4;
                dst.put(out, (byte) ((r + area / 2) / area));
                dst.put(out + 1, (byte) ((g + area / 2) / area));
                dst.put(out + 2, (byte) ((b + area / 2) / area));
                dst.put(out + 3, (byte) 255);
            }
        }
    }
}
