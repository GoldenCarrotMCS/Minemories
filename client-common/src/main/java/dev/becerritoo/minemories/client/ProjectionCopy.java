package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.common.WallPhoto;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.Comparator;
import java.util.List;

final class ProjectionCopy {
    private ProjectionCopy() {}

    static List<Path> choices(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return List.of();
        try (var files = Files.list(directory)) {
            return files.filter(path -> path.getFileName().toString().matches(
                            "MIRA_\\d{4}-\\d\\d-\\d\\d_\\d\\d\\.\\d\\d\\.\\d\\d(_\\d+)?\\.avi"))
                    .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.reverseOrder()).limit(30).toList();
        }
    }

    // 只接受本项目写出的单流 MJPEG，按 idx1 跳读，每三帧取一张。
    static byte[][] convert(Path file) throws IOException {
        try (var channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            var h = read(channel, 0, 224);
            int count = h.getInt(48);
            long idx = 220L + h.getInt(216);
            if (h.getInt(0) != 0x46464952 || h.getInt(8) != 0x20495641 || h.getInt(112) != 0x47504a4d
                    || h.getInt(220) != 0x69766f6d || h.getInt(64) != MjpegAvi.WIDTH || h.getInt(68) != MjpegAvi.HEIGHT
                    || h.getInt(128) != 1 || h.getInt(132) != MjpegAvi.FPS || count < 1 || count > MjpegAvi.LIMIT
                    || idx < 224 || idx + 8 + count * 16 != channel.size()) throw new IOException("无效 MIRA 短片");
            var index = read(channel, idx, 8 + count * 16);
            if (index.getInt() != 0x31786469 || index.getInt() != count * 16) throw new IOException("无效索引");
            int stride = MjpegAvi.FPS / Video.FPS;
            var result = new byte[(count + stride - 1) / stride][];
            for (int i = 0; i < result.length; i++) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("已取消");
                int entry = 8 + i * stride * 16;
                long pos = 220L + index.getInt(entry + 8);
                int size = index.getInt(entry + 12);
                if (pos < 224 || size <= 0 || size > 8 * 1024 * 1024 || pos + 8 + size > idx)
                    throw new IOException("无效帧索引");
                var chunk = read(channel, pos, 8);
                if (chunk.getInt() != 0x63643030 || chunk.getInt() != size) throw new IOException("无效帧");
                var source = WallPhoto.decode(read(channel, pos + 8, size).array(), MjpegAvi.WIDTH, 8 * 1024 * 1024);
                if (source.getWidth() != MjpegAvi.WIDTH || source.getHeight() != MjpegAvi.HEIGHT)
                    throw new IOException("无效原片尺寸");
                var small = new BufferedImage(Video.WIDTH, Video.HEIGHT, BufferedImage.TYPE_INT_RGB);
                var g = small.createGraphics();
                try {
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    g.drawImage(source, 0, 0, Video.WIDTH, Video.HEIGHT, null);
                } finally { g.dispose(); }
                result[i] = Video.jpeg(small);
            }
            return result;
        }
    }

    private static ByteBuffer read(FileChannel file, long pos, int length) throws IOException {
        var bytes = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        file.position(pos);
        while (bytes.hasRemaining()) if (file.read(bytes) < 0) throw new IOException("原片不完整");
        return bytes.flip();
    }
}
