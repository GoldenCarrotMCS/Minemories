package dev.becerritoo.minemories.client;

import java.nio.ByteBuffer;

/** 在截图 API 已完成行序转换后校正相机坐标。只在读回边界应用一次。 */
enum CaptureOrientation {
    AUTO("自动"), ROTATE_180("旋转 180°"), NORMAL("原样"), FLIP_Y("上下翻转");

    final String title;
    CaptureOrientation(String title) { this.title = title; }

    // 标定图左上红、右上黄、左下黑、右下绿。忽略透明度和色彩空间舍入。
    static CaptureOrientation detect(int tl, int tr, int bl, int br) {
        int mask = 0x808000;
        if ((tl & mask) == 0 && (tr & mask) == 0x008000 && (bl & mask) == 0x800000 && (br & mask) == mask)
            return FLIP_Y;
        if ((tl & mask) == 0x008000 && (tr & mask) == 0 && (bl & mask) == mask && (br & mask) == 0x800000)
            return ROTATE_180;
        return NORMAL;
    }

    void correct(ByteBuffer pixels, int width, int height) {
        if (this == ROTATE_180) {
            for (int i = 0, j = (width * height - 1) * 4; i < j; i += 4, j -= 4) {
                int a = pixels.getInt(i);
                pixels.putInt(i, pixels.getInt(j));
                pixels.putInt(j, a);
            }
        } else if (this == FLIP_Y) {
            int stride = width * 4;
            byte[] row = new byte[stride];
            var source = pixels.duplicate();
            for (int i = 0, j = (height - 1) * stride; i < j; i += stride, j -= stride) {
                pixels.get(i, row);
                pixels.put(i, source, j, stride);
                pixels.put(j, row);
            }
        }
    }

    void correct(double[] depth, int width, int height) {
        if (this != FLIP_Y && this != ROTATE_180) return;
        int length = this == FLIP_Y ? height / 2 * width : depth.length / 2;
        for (int i = 0; i < length; i++) {
            int j = this == FLIP_Y ? (height - 1 - i / width) * width + i % width : depth.length - 1 - i;
            double a = depth[i];
            depth[i] = depth[j];
            depth[j] = a;
        }
    }
}
