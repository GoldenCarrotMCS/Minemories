package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.common.WideFrame;
import javax.imageio.ImageIO;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.List;

final class ProjectionCopy {
    private ProjectionCopy() {}

    static List<Path> choices(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return List.of();
        try (var files = Files.list(directory)) {
            return files.filter(path -> LocalClip.read(path) != null)
                    .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .map(path -> java.util.Map.entry(path, LocalClip.modified(path)))
                    .sorted(java.util.Map.Entry.<Path, java.nio.file.attribute.FileTime>comparingByValue()
                            .thenComparing(java.util.Map.Entry::getKey).reversed())
                    .limit(30).map(java.util.Map.Entry::getKey).toList();
        }
    }

    // 只接受本项目写出的单流 MJPEG，按 idx1 逐帧缩小，保留旧原片的帧率。
    static Video.Movie convert(Path file) throws IOException {
        return convert(file, () -> false, false);
    }

    static Video.Movie convert(Path file, java.util.function.BooleanSupplier cancelled, boolean wide) throws IOException {
        return convert(file, cancelled, wide ? WideFrame.WIDE : null);
    }

    static Video.Movie convert(Path file, java.util.function.BooleanSupplier cancelled, WideFrame format) throws IOException {
        boolean wide = format != null;
        int subsample = format == WideFrame.HD ? 1 : 3;
        try (var channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            var h = read(channel, 0, 224);
            int count = h.getInt(48), fps = h.getInt(132);
            long idx = 220L + h.getInt(216);
            if (h.getInt(0) != 0x46464952 || h.getInt(8) != 0x20495641 || h.getInt(112) != 0x47504a4d
                    || h.getInt(220) != 0x69766f6d || h.getInt(64) != MjpegAvi.WIDTH || h.getInt(68) != MjpegAvi.HEIGHT
                    || h.getInt(128) != 1 || (fps != 24 && fps != MjpegAvi.FPS) || !Video.validCount(count, fps)
                    || idx < 224 || idx + 8 + count * 16 != channel.size()) throw new IOException("无效 MIRA 短片");
            var index = read(channel, idx, 8 + count * 16);
            if (index.getInt() != 0x31786469 || index.getInt() != count * 16) throw new IOException("无效索引");
            var result = new byte[count][];
            byte[] previous = null;
            BufferedImage reference = null;
            for (int i = 0; i < result.length; i++) {
                if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("已取消");
                int entry = 8 + i * 16;
                long pos = 220L + index.getInt(entry + 8);
                int size = index.getInt(entry + 12);
                if (pos < 224 || size <= 0 || size > 8 * 1024 * 1024 || pos + 8 + size > idx)
                    throw new IOException("无效帧索引");
                var chunk = read(channel, pos, 8);
                if (chunk.getInt() != 0x63643030 || chunk.getInt() != size) throw new IOException("无效帧");
                byte[] bytes = read(channel, pos + 8, size).array();
                if ((!wide || i % fps != 0) && java.util.Arrays.equals(previous, bytes)) {
                    result[i] = result[i - 1];
                    continue;
                }
                previous = bytes;
                var source = thumbnail(bytes, subsample);
                if (source.getWidth() != MjpegAvi.WIDTH / subsample || source.getHeight() != MjpegAvi.HEIGHT / subsample)
                    throw new IOException("无效原片尺寸");
                var small = new BufferedImage(wide ? format.width : Video.WIDTH,
                        wide ? format.height : Video.HEIGHT, BufferedImage.TYPE_INT_RGB);
                var g = small.createGraphics();
                try {
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    g.drawImage(source, 0, 0, small.getWidth(), small.getHeight(), null);
                } finally { g.dispose(); }
                if (wide) {
                    byte[] delta = format.encode(i % fps == 0 ? null : reference, small);
                    result[i] = delta == null ? result[i - 1] : delta;
                    reference = small;
                } else result[i] = Video.jpeg(small);
            }
            return new Video.Movie(fps, result);
        }
    }

    // 仅 720p 从完整的 1080p 原帧缩小，其余档位沿用 JPEG 解码降采样。
    private static BufferedImage thumbnail(byte[] bytes, int subsample) throws IOException {
        var reader = ImageIO.getImageReadersByFormatName("JPEG").next();
        try (var input = new javax.imageio.stream.MemoryCacheImageInputStream(new java.io.ByteArrayInputStream(bytes))) {
            reader.setInput(input, true, true);
            if (reader.getWidth(0) != MjpegAvi.WIDTH || reader.getHeight(0) != MjpegAvi.HEIGHT)
                throw new IOException("无效原片尺寸");
            var param = reader.getDefaultReadParam();
            param.setSourceSubsampling(subsample, subsample, 0, 0);
            return reader.read(0, param);
        } finally { reader.dispose(); }
    }

    private static ByteBuffer read(FileChannel file, long pos, int length) throws IOException {
        var bytes = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        file.position(pos);
        while (bytes.hasRemaining()) if (file.read(bytes) < 0) throw new IOException("原片不完整");
        return bytes.flip();
    }
}
