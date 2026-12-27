package dev.becerritoo.minemories.common;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** 上传使用整张 JPEG 或 16 像素对齐的变化区域。服务端重建后独立编码每一帧。 */
public final class WideFrame {
    public static final WideFrame WIDE = new WideFrame(640, 360, Video.BYTES);
    public static final WideFrame HD = new WideFrame(1280, 720, 2 * Video.BYTES);
    public final int width, height, limit;
    private static final int HEADER = 9;
    WideFrame(int width, int height, int limit) {
        this.width = width;
        this.height = height;
        this.limit = limit;
    }

    public byte[] jpeg(BufferedImage image) throws IOException {
        check(image, width, height);
        return Video.encode(image, limit, true);
    }

    public BufferedImage read(byte[] data) throws IOException {
        if (data.length > limit) throw new IOException("单帧过大");
        var image = WallPhoto.decode(data, width);
        check(image, width, height);
        return image;
    }

    /** ImageIO 通常返回连续 BGR。直接转换为纹理需要的 ARGB，避开逐像素颜色模型转换。 */
    public int[] pixels(byte[] data) throws IOException {
        var image = read(data);
        var raster = image.getRaster();
        if (image.getType() == BufferedImage.TYPE_3BYTE_BGR
                && raster.getDataBuffer() instanceof java.awt.image.DataBufferByte buffer
                && buffer.getNumBanks() == 1 && buffer.getOffset() == 0
                && buffer.getSize() == 3 * width * height
                && raster.getSampleModel() instanceof java.awt.image.PixelInterleavedSampleModel layout
                && layout.getPixelStride() == 3 && layout.getScanlineStride() == 3 * width
                && Arrays.equals(layout.getBandOffsets(), new int[]{2, 1, 0})) {
            byte[] bytes = buffer.getData();
            int[] pixels = new int[width * height];
            for (int i = 0, at = 0; i < pixels.length; i++, at += 3)
                pixels[i] = 0xff000000 | (bytes[at + 2] & 255) << 16 | (bytes[at + 1] & 255) << 8 | bytes[at] & 255;
            return pixels;
        }
        return image.getRGB(0, 0, width, height, null, 0, width);
    }

    private static void check(BufferedImage image, int w, int h) throws IOException {
        if (image.getWidth() != w || image.getHeight() != h) throw new IOException("无效画面尺寸");
    }

    /** 只比较转换器生成的连续 RGB 栅格。大范围运动直接发整帧，避免依赖链过长。 */
    public byte[] encode(BufferedImage previous, BufferedImage current) throws IOException {
        if (previous == null) return jpeg(current);
        check(previous, width, height);
        check(current, width, height);
        int[] a = ((DataBufferInt) previous.getRaster().getDataBuffer()).getData();
        int[] b = ((DataBufferInt) current.getRaster().getDataBuffer()).getData();
        int left = width, top = height, right = 0, bottom = 0;
        for (int y = 0; y < height; y++) {
            int row = y * width;
            int start = Arrays.mismatch(a, row, row + width, b, row, row + width);
            if (start < 0) continue;
            int end = width;
            while (end > start && a[row + end - 1] == b[row + end - 1]) end--;
            left = Math.min(left, start & ~15);
            top = Math.min(top, y & ~15);
            right = Math.max(right, (end + 15) & ~15);
            bottom = Math.min(height, (y + 16) & ~15);
        }
        if (right == 0) return null;
        int w = right - left, h = bottom - top;
        if (w * h >= width * height / 2) return jpeg(current);
        var part = Video.encode(current.getSubimage(left, top, w, h), limit - HEADER, true);
        return ByteBuffer.allocate(HEADER + part.length).put((byte) 0).putShort((short) left)
                .putShort((short) top).putShort((short) w).putShort((short) h).put(part).array();
    }

    public BufferedImage apply(BufferedImage base, byte[] data) throws IOException {
        if (data.length == 0 || data.length > limit) throw new IOException("无效短片帧");
        if (data[0] != 0) return read(data);
        if (base == null || data.length <= HEADER) throw new IOException("缺少关键帧或区域");
        check(base, width, height);
        var rect = ByteBuffer.wrap(data).position(1);
        int x = rect.getShort(), y = rect.getShort(), w = rect.getShort(), h = rect.getShort();
        if (x < 0 || y < 0 || w <= 0 || h <= 0 || x + w > width || y + h > height)
            throw new IOException("变化区域越界");
        var patch = WallPhoto.decode(Arrays.copyOfRange(data, HEADER, data.length), width);
        check(patch, w, h);
        var graphics = base.createGraphics();
        try { graphics.drawImage(patch, x, y, null); }
        finally { graphics.dispose(); }
        return base;
    }
}
