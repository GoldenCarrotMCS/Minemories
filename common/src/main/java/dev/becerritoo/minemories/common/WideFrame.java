package dev.becerritoo.minemories.common;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** 上传使用整张 JPEG 或 16 像素对齐的变化区域。服务端重建后独立编码每一帧。 */
public final class WideFrame {
    public static final int WIDTH = 640, HEIGHT = 360;
    private static final int HEADER = 9;
    private WideFrame() {}

    public static byte[] jpeg(BufferedImage image) throws IOException {
        check(image, WIDTH, HEIGHT);
        return Video.encode(image, Video.BYTES, true);
    }

    public static BufferedImage read(byte[] data) throws IOException {
        if (data.length > Video.BYTES) throw new IOException("单帧过大");
        var image = WallPhoto.decode(data, WIDTH);
        check(image, WIDTH, HEIGHT);
        return image;
    }

    private static void check(BufferedImage image, int w, int h) throws IOException {
        if (image.getWidth() != w || image.getHeight() != h) throw new IOException("无效画面尺寸");
    }

    /** 只比较转换器生成的连续 RGB 栅格。大范围运动直接发整帧，避免依赖链过长。 */
    public static byte[] encode(BufferedImage previous, BufferedImage current) throws IOException {
        if (previous == null) return jpeg(current);
        check(previous, WIDTH, HEIGHT);
        check(current, WIDTH, HEIGHT);
        int[] a = ((DataBufferInt) previous.getRaster().getDataBuffer()).getData();
        int[] b = ((DataBufferInt) current.getRaster().getDataBuffer()).getData();
        int left = WIDTH, top = HEIGHT, right = 0, bottom = 0;
        for (int y = 0; y < HEIGHT; y++) {
            int row = y * WIDTH;
            int start = Arrays.mismatch(a, row, row + WIDTH, b, row, row + WIDTH);
            if (start < 0) continue;
            int end = WIDTH;
            while (end > start && a[row + end - 1] == b[row + end - 1]) end--;
            left = Math.min(left, start & ~15);
            top = Math.min(top, y & ~15);
            right = Math.max(right, (end + 15) & ~15);
            bottom = Math.min(HEIGHT, (y + 16) & ~15);
        }
        if (right == 0) return null;
        int w = right - left, h = bottom - top;
        if (w * h >= WIDTH * HEIGHT / 2) return jpeg(current);
        var part = Video.encode(current.getSubimage(left, top, w, h), Video.BYTES - HEADER, true);
        return ByteBuffer.allocate(HEADER + part.length).put((byte) 0).putShort((short) left)
                .putShort((short) top).putShort((short) w).putShort((short) h).put(part).array();
    }

    public static BufferedImage apply(BufferedImage base, byte[] data) throws IOException {
        if (data.length == 0 || data.length > Video.BYTES) throw new IOException("无效短片帧");
        if (data[0] != 0) return read(data);
        if (base == null || data.length <= HEADER) throw new IOException("缺少关键帧或区域");
        check(base, WIDTH, HEIGHT);
        var rect = ByteBuffer.wrap(data).position(1);
        int x = rect.getShort(), y = rect.getShort(), w = rect.getShort(), h = rect.getShort();
        if (x < 0 || y < 0 || w <= 0 || h <= 0 || x + w > WIDTH || y + h > HEIGHT)
            throw new IOException("变化区域越界");
        var patch = WallPhoto.decode(Arrays.copyOfRange(data, HEADER, data.length), WIDTH);
        check(patch, w, h);
        var graphics = base.createGraphics();
        try { graphics.drawImage(patch, x, y, null); }
        finally { graphics.dispose(); }
        return base;
    }
}
