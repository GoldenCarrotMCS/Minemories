package dev.becerritoo.minemories.client;

import java.nio.ByteBuffer;

/** 从窗口世界帧按取景遮幅居中裁切。仅缩小超出 HD 的画面，不插值放大小窗口。 */
record PhotoCrop(int x, int y, int w, int h, int width, int height) {
    static PhotoCrop fit(Shot.Format format, int sourceWidth, int sourceHeight) {
        if (sourceWidth <= 0 || sourceHeight <= 0) throw new IllegalArgumentException("窗口尺寸无效");
        double scale = Math.min(sourceWidth / (double) format.w, sourceHeight / (double) format.h);
        int w = Math.clamp(Math.round(format.w * scale), 1, sourceWidth);
        int h = Math.clamp(Math.round(format.h * scale), 1, sourceHeight);
        return new PhotoCrop((sourceWidth - w) / 2, (sourceHeight - h) / 2, w, h,
                Math.min(w, format.w), Math.min(h, format.h));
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
            int top = y + row * h / height, bottom = y + (row + 1) * h / height;
            for (int col = 0; col < width; col++) {
                int left = x + col * w / width, right = x + (col + 1) * w / width;
                int n = (bottom - top) * (right - left);
                int r = 0, g = 0, b = 0;
                for (int sy = top; sy < bottom; sy++) {
                    int p = (sy * stridePixels + left) * 4;
                    for (int sx = left; sx < right; sx++, p += 4) {
                        r += src.get(p) & 255;
                        g += src.get(p + 1) & 255;
                        b += src.get(p + 2) & 255;
                    }
                }
                int out = (row * width + col) * 4;
                dst.put(out, (byte) ((r + n / 2) / n));
                dst.put(out + 1, (byte) ((g + n / 2) / n));
                dst.put(out + 2, (byte) ((b + n / 2) / n));
                dst.put(out + 3, (byte) 255);
            }
        }
    }
}
