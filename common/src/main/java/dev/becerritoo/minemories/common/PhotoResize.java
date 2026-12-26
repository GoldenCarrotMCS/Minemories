package dev.becerritoo.minemories.common;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

/** 大倍率缩小时先逐级合并相邻像素，避免一次双三次抽样跳过细线。 */
public final class PhotoResize {
    private PhotoResize() { }

    /** 地图、高清相纸与墙照按同一规则向内取整，裁切不超出展示区域。 */
    public static Rectangle centerCrop(int width, int height, int x, int y) {
        if (width < 1 || height < 1 || x < 1 || y < 1) throw new IllegalArgumentException("无效裁切尺寸");
        int w = Math.clamp((long) height * x / y, 1, width);
        int h = Math.clamp((long) width * y / x, 1, height);
        return new Rectangle((width - w) / 2, (height - h) / 2, w, h);
    }

    /** 地图和高清纹理共用相纸尺寸，照片已经按相纸画幅裁好。 */
    public static BufferedImage instax(BufferedImage photo, int scale) {
        int side = MapPaletteCodec.MAP_SIZE * scale;
        var paper = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
        var g = paper.createGraphics();
        try {
            g.setColor(new Color(244, 238, 219));
            g.fillRect(0, 0, side, side);
            g.setColor(new Color(83, 77, 65));
            g.fillRect(scale, scale, photo.getWidth() + 2 * scale, photo.getHeight() + 2 * scale);
            g.drawImage(photo, MapPaletteCodec.PHOTO_X * scale, MapPaletteCodec.PHOTO_Y * scale, null);
            g.setColor(new Color(103, 95, 79));
            g.fillRect(54 * scale, 121 * scale, 20 * scale, scale);
        } finally { g.dispose(); }
        return paper;
    }

    public static BufferedImage rgb(BufferedImage source, int width, int height) {
        if (width < 1 || height < 1) throw new IllegalArgumentException("无效照片尺寸");
        var current = source;
        while (current.getWidth() / 2 >= width && current.getHeight() / 2 >= height) {
            var next = draw(current, current.getWidth() / 2, current.getHeight() / 2,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            if (current != source) current.flush();
            current = next;
        }
        if (current != source && current.getWidth() == width && current.getHeight() == height) return current;
        var result = draw(current, width, height, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        if (current != source) current.flush();
        return result;
    }

    private static BufferedImage draw(BufferedImage source, int width, int height, Object interpolation) {
        var result = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var g = result.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, interpolation);
            g.drawImage(source, 0, 0, width, height, Color.BLACK, null);
        } finally { g.dispose(); }
        return result;
    }
}
