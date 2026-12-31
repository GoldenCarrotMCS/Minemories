package dev.becerritoo.minemories.client;

import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;

/** 每个玩家、服务器与维度保留一个本地参考位。只有合成后的 PNG 会进入原有提交路径。 */
final class Revisit {
    record Pose(double x, double y, double z, float yaw, float pitch, int mm) {
        String guide(Pose current) {
            return String.format(java.util.Locale.ROOT, "Δ XYZ %+.1f %+.1f %+.1f · ↔%+.1f° ↕%+.1f° · %dmm",
                    x - current.x, y - current.y, z - current.z, CameraPan.shortest(yaw - current.yaw),
                    pitch - current.pitch, mm);
        }
    }
    record Mark(Path file, Pose pose) {}
    record Reference(Pose pose, byte[] png) {}

    static Mark mark(Minecraft client, int mm) {
        var server = client.getCurrentServer();
        var player = client.player;
        if (player == null || client.level == null || server == null) return null;
        var key = UUID.nameUUIDFromBytes((player.getUUID() + "/" + server.ip + "/" + client.level.dimension().identifier())
                .getBytes(StandardCharsets.UTF_8));
        return new Mark(client.gameDirectory.toPath().resolve("screenshots/minemories/positions/" + key + ".mira"),
                new Pose(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot(), mm));
    }

    static void save(Mark mark, byte[] png) throws IOException {
        Path target = mark.file, dir = Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(dir, "position", ".tmp");
        try {
            try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                var pos = mark.pose;
                out.writeInt(0x4d495201);
                out.writeDouble(pos.x); out.writeDouble(pos.y); out.writeDouble(pos.z);
                out.writeFloat(pos.yaw); out.writeFloat(pos.pitch); out.writeInt(pos.mm);
                out.writeInt(png.length); out.write(png);
            }
            try { Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException e) { Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
    }

    private record Header(Pose pose, int size) {}
    record Overlay(Pose pose, java.awt.image.BufferedImage image) {}

    private static Header header(DataInputStream in, Path path) throws IOException {
        if (in.readInt() != 0x4d495201) throw new IOException();
        Pose pose = new Pose(in.readDouble(), in.readDouble(), in.readDouble(), in.readFloat(), in.readFloat(), in.readInt());
        int size = in.readInt();
        if (size < 24 || size > 150_000_000 || size != Files.size(path) - 44) throw new IOException();
        in.mark(24);
        if (in.readLong() != 0x89504e470d0a1a0aL || in.readInt() != 13 || in.readInt() != 0x49484452) throw new IOException();
        int width = in.readInt(), height = in.readInt();
        if (width < 1 || height < 1 || width > 8192 || height > 8192 || (long) width * height > 34_000_000L)
            throw new IOException();
        in.reset();
        return new Header(pose, size);
    }

    static Reference read(Path path) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            var header = header(in, path);
            var bytes = in.readNBytes(header.size);
            if (bytes.length != header.size) throw new EOFException();
            return new Reference(header.pose, bytes);
        }
    }

    // 取景只解码有界预览。保留磁盘原片，合成时再读全尺寸。
    static Overlay overlay(Path path) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            var header = header(in, path);
            var reader = ImageIO.getImageReadersByFormatName("png").next();
            try (var stream = new javax.imageio.stream.MemoryCacheImageInputStream(in)) {
                reader.setInput(stream, true, true);
                int sample = Math.ceilDiv(Math.max(reader.getWidth(0), reader.getHeight(0)), 1600);
                var param = reader.getDefaultReadParam();
                param.setSourceSubsampling(sample, sample, 0, 0);
                return new Overlay(header.pose, reader.read(0, param));
            } finally { reader.dispose(); }
        }
    }

    static PhotoData compose(Reference ref, PhotoData current, boolean blend) throws IOException {
        var old = ImageIO.read(new ByteArrayInputStream(ref.png));
        var now = ImageIO.read(new ByteArrayInputStream(current.pngBytes()));
        if (old == null || now == null) throw new IOException();
        int w = now.getWidth(), h = now.getHeight();
        if (Math.abs(old.getWidth() * (double) h / old.getHeight() - w) > 2) throw new IOException("画幅不同");
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            now.getRGB(0, y, w, 1, row, 0, w);
            int oy = (int) ((y + .5) * old.getHeight() / h);
            for (int x = 0; x < (blend ? w : w / 2); x++) {
                int rgb = old.getRGB((int) ((x + .5) * old.getWidth() / w), oy);
                row[x] = blend ? mix(rgb, row[x]) : rgb;
            }
            now.setRGB(0, y, w, 1, row, 0, w);
        }
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(now, "png", bytes);
        return new PhotoData(bytes.toByteArray(), w, h, current.capturedAtEpochMillis(), current.cameraCaptureToken(),
                null, null, current.process());
    }

    private static final int[] LIGHT = new int[256];
    private static final int[] ENCODE = new int[65536];
    static {
        for (int i = 0; i < LIGHT.length; i++) LIGHT[i] = (int) Math.round(65535 * Math.pow(i / 255., 2.2));
        for (int i = 0; i < ENCODE.length; i++) ENCODE[i] = (int) Math.round(255 * Math.pow(i / 65535., 1 / 2.2));
    }
    static int mix(int a, int b) {
        int rgb = 0xff000000;
        for (int i = 0; i < 24; i += 8) rgb |= ENCODE[(LIGHT[(a >> i) & 255] + LIGHT[(b >> i) & 255]) / 2] << i;
        return rgb;
    }
}
