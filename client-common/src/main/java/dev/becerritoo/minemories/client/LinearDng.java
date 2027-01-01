package dev.becerritoo.minemories.client;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import javax.imageio.ImageIO;

/** TIFF/EP, DNG 1.4 LinearRaw. 一个连续的 RGB strip，逐行写入，不构造第二份整幅 16 位数组。 */
final class LinearDng {
    private static final int[] LINEAR = new int[256];
    static {
        for (int i = 0; i < 256; i++) LINEAR[i] = Math.round(Exposure.valueOf(i) * 65535);
    }

    private record Field(int tag, int type, int count, byte[] value) {}
    private final List<Field> fields = new ArrayList<>();
    private static ByteBuffer buffer(int size) { return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN); }
    private void text(int tag, String value) {
        byte[] data = (value + "\0").getBytes(StandardCharsets.US_ASCII);
        fields.add(new Field(tag, 2, data.length, data));
    }
    private void shorts(int tag, int... values) {
        var b = buffer(values.length * 2);
        for (int v : values) b.putShort((short) v);
        fields.add(new Field(tag, 3, values.length, b.array()));
    }
    private void number(int tag, int value) {
        fields.add(new Field(tag, 4, 1, buffer(4).putInt(value).array()));
    }
    private void rational(int tag, boolean signed, int scale, int... values) {
        var b = buffer(values.length * 8);
        for (int v : values) b.putInt(v).putInt(scale);
        fields.add(new Field(tag, signed ? 10 : 5, values.length, b.array()));
    }

    private int directory(ByteBuffer out) {
        fields.sort(Comparator.comparingInt(Field::tag));
        out.putShort((short) fields.size());
        int offset = out.position() + fields.size() * 12 + 4;
        for (var f : fields) {
            out.putShort((short) f.tag).putShort((short) f.type).putInt(f.count);
            if (f.value.length <= 4) {
                out.put(Arrays.copyOf(f.value, 4));
            } else {
                out.putInt(offset);
                out.put(offset, f.value);
                offset += (f.value.length + 1) & ~1;
            }
        }
        out.putInt(0);
        fields.clear();
        return offset;
    }

    private byte[] header(PhotoData source, int white) {
        int w = source.width(), h = source.height();
        var optics = source.profile().optics();
        var time = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.ROOT)
                .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(source.capturedAtEpochMillis()));
        var out = buffer(2048);
        out.putShort((short) 0x4949).putShort((short) 42).putInt(8);
        number(256, w); number(257, h);
        shorts(258, 16, 16, 16); shorts(259, 1); shorts(262, 34892);
        text(271, "Minemories"); text(272, "MIRA");
        number(273, out.capacity()); shorts(274, 1); shorts(277, 3);
        number(278, h); number(279, Math.multiplyExact(6, Math.multiplyExact(w, h)));
        shorts(284, 1); text(305, "Minemories"); text(306, time);
        number(34665, 1024);
        fields.add(new Field(50706, 1, 4, new byte[]{1,4,0,0}));
        fields.add(new Field(50707, 1, 4, new byte[]{1,3,0,0}));
        text(50708, "Minemories MIRA");
        shorts(50714, 0, 0, 0);
        number(50717, 65535);
        // XYZ D65 -> 线性 sRGB。保留包围曝光超过参考白点的样本。
        rational(50721, true, 1000000, 3240454,-1537139,-498531,-969266,1876011,41556,55643,-204026,1057225);
        rational(50728, false, 1, 1,1,1);
        rational(50730, true, 10000, (int) Math.round(10000 * Math.log(65535.0 / white) / Math.log(2)));
        shorts(50778, 21);
        if (directory(out) > 1024) throw new IllegalStateException("IFD overflow");
        out.position(1024);
        rational(33434, false, optics.denominator(), 1);
        rational(33437, false, 10, Math.round(Float.parseFloat(optics.fNumber().substring(1)) * 10));
        shorts(34855, 100 << optics.iso());
        text(36867, time);
        rational(37386, false, 1, optics.mm());
        directory(out);
        return out.array();
    }

    static void write(OutputStream output, PhotoData source) throws IOException {
        int w = source.width(), h = source.height();
        var exposure = source.exposure();
        short[] rgb = exposure == null ? null : exposure.linear();
        if (!source.cameraCapture() || w < 1 || h < 1 || (rgb != null &&
                (rgb.length != 3L * w * h || exposure.white() < 1 || exposure.white() > 65535)))
            throw new IOException("无效的相机数据");
        var image = rgb == null ? ImageIO.read(new ByteArrayInputStream(source.pngBytes())) : null;
        if (rgb == null && (image == null || image.getWidth() != w || image.getHeight() != h))
            throw new IOException("原图尺寸不符");
        output.write(new LinearDng().header(source, rgb == null ? 65535 : exposure.white()));
        var row = buffer(w * 6);
        int[] pixels = new int[w];
        for (int y = 0; y < h; y++) {
            row.clear();
            if (rgb != null) row.asShortBuffer().put(rgb, y * w * 3, w * 3);
            else {
                image.getRGB(0, y, w, 1, pixels, 0, w);
                for (int pixel : pixels) {
                    row.putShort((short) LINEAR[pixel >>> 16 & 255]);
                    row.putShort((short) LINEAR[pixel >>> 8 & 255]);
                    row.putShort((short) LINEAR[pixel & 255]);
                }
            }
            output.write(row.array());
        }
    }
}
