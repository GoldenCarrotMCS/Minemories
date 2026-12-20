package dev.becerritoo.minemories.client;

import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.*;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.IIOImage;
import javax.imageio.metadata.IIOMetadataNode;

/** 模拟线性 RGB 底片，不是 Bayer 数据。仅用于真实多帧合成，未应用暗房与镜头效果。 */
final class LinearNegative {
    private LinearNegative() { }
    static void save(Path dir, String stem, int w, int h, Exposure.Result data) throws IOException {
        short[] pixels = data.linear();
        if (pixels.length != 3L * w * h || data.frames() < 2) throw new IOException("底片尺寸或帧数不符");
        for (String suffix : new String[]{"-linear.png", ".dng"}) {
            Path tmp = Files.createTempFile(dir, "negative-", ".tmp");
            try {
                try (var out = new BufferedOutputStream(Files.newOutputStream(tmp))) {
                    if (suffix.equals(".dng")) dng(out, w, h, pixels, data.white());
                    else png(out, w, h, pixels);
                }
                Files.move(tmp, dir.resolve(stem + suffix));
            } finally { Files.deleteIfExists(tmp); }
        }
    }

    private static void png(OutputStream out, int w, int h, short[] pixels) throws IOException {
        var model = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_LINEAR_RGB), false, false,
                Transparency.OPAQUE, DataBuffer.TYPE_USHORT);
        var raster = Raster.createInterleavedRaster(new DataBufferUShort(pixels, pixels.length), w, h, 3*w, 3, new int[]{0,1,2}, null);
        var image = new BufferedImage(model, raster, false, null);
        var writer = ImageIO.getImageWritersByFormatName("png").next();
        try (var output = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(output);
            var param = writer.getDefaultWriteParam();
            var metadata = writer.getDefaultImageMetadata(new ImageTypeSpecifier(image), param);
            var root = new IIOMetadataNode("javax_imageio_png_1.0");
            var gamma = new IIOMetadataNode("gAMA");
            gamma.setAttribute("value", "100000");
            root.appendChild(gamma);
            metadata.mergeTree(root.getNodeName(), root);
            writer.write(null, new IIOImage(image, null, metadata), param);
        } finally { writer.dispose(); }
    }

    private static void tag(ByteBuffer b, int id, int type, int count, int value) {
        b.putShort((short) id).putShort((short) type).putInt(count).putInt(value);
    }

    // TIFF little endian，LinearRaw，单条带交错 RGB，D65 XYZ → linear sRGB。
    private static void dng(OutputStream out, int w, int h, short[] pixels, int unity) throws IOException {
        var b = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort((short) 0x4949).putShort((short) 42).putInt(8).putShort((short) 0);
        byte[] model = "Minemories Virtual RGB\0".getBytes(StandardCharsets.US_ASCII);
        tag(b, 254, 4, 1, 0);
        tag(b, 256, 4, 1, w);
        tag(b, 257, 4, 1, h);
        tag(b, 258, 3, 3, 320);
        tag(b, 259, 3, 1, 1);
        tag(b, 262, 3, 1, 34892);
        tag(b, 272, 2, model.length, 328);
        tag(b, 273, 4, 1, 512);
        tag(b, 274, 3, 1, 1);
        tag(b, 277, 3, 1, 3);
        tag(b, 278, 4, 1, h);
        tag(b, 279, 4, 1, pixels.length * 2);
        tag(b, 284, 3, 1, 1);
        tag(b, 50706, 1, 4, 0x0401);
        tag(b, 50707, 1, 4, 0x0301);
        tag(b, 50708, 2, model.length, 328);
        tag(b, 50714, 3, 3, 352);
        tag(b, 50717, 4, 3, 360);
        tag(b, 50721, 10, 9, 372);
        tag(b, 50728, 5, 3, 444);
        tag(b, 50730, 10, 1, 468);
        tag(b, 50778, 3, 1, 21);
        b.putShort(8, (short) ((b.position() - 10) / 12)).putInt(0);
        b.position(320).putShort((short)16).putShort((short)16).putShort((short)16);
        b.position(328).put(model);
        b.position(360).putInt(65535).putInt(65535).putInt(65535);
        for (int n : new int[]{3240454,-1537139,-498531,-969266,1876011,41556,55643,-204026,1057225}) b.putInt(n).putInt(1000000);
        for (int i = 0; i < 3; i++) b.putInt(1).putInt(1);
        b.putInt((int) Math.round(10000 * Math.log(65535.0 / unity) / Math.log(2))).putInt(10000);
        out.write(b.array());
        var row = ByteBuffer.allocate(w * 6).order(ByteOrder.LITTLE_ENDIAN);
        for (int y = 0; y < h; y++) {
            row.asShortBuffer().put(pixels, y * w * 3, w * 3);
            out.write(row.array());
        }
    }
}
