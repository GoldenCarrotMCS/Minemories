package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.common.VideoShelf;
import dev.becerritoo.minemories.common.WideFrame;
import dev.becerritoo.minemories.common.PhotoResize;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** 文件名中的作者和编号均由服务器产生。仅在后台线程读取或写入。 */
final class VideoLibrary {
    static final int PERSONAL = VideoShelf.LIMIT, TOTAL = 100;
    private static final int LEGACY = 0x4d4d5601, MAGIC = 0x4d4d5602;
    private final Path folder;
    VideoLibrary(Path folder) { this.folder = folder; }

    record Clip(UUID owner, UUID id) {
        String name() { return owner + "_" + id + ".mmv"; }
    }

    static final class Upload {
        final UUID transfer;
        final int fps;
        final WideFrame format;
        private Video prefix;
        final byte[][] frames;
        private int position;

        Upload(UUID transfer, int count, int fps) {
            this(transfer, count, fps, false);
        }

        Upload(UUID transfer, int count, int fps, boolean wide) {
            this(transfer, count, fps, wide ? WideFrame.WIDE : null);
        }

        Upload(UUID transfer, int count, int fps, WideFrame format) {
            this.format = format;
            if (!Video.validCount(count, fps)) throw new IllegalArgumentException();
            this.fps = fps;
            this.transfer = transfer;
            frames = new byte[count][];
        }

        boolean add(Video part) {
            if (!part.id().equals(transfer) || position >= frames.length || position != part.value()) return false;
            if (format == WideFrame.HD && part.kind() == Video.HD_FIRST && prefix == null) {
                prefix = part;
                return true;
            }
            if (prefix != null && part.kind() != Video.HD_LAST) return false;
            if (part.kind() == Video.REPEAT) {
                int count = part.uploadCount();
                if (position == 0 || count < 1 || count > frames.length - position) return false;
                Arrays.fill(frames, position, position + count, frames[position - 1]);
                position += count;
            } else if (format == WideFrame.HD) {
                try { frames[position] = part.finishHd(prefix); }
                catch (IllegalArgumentException invalid) { return false; }
                position++;
                prefix = null;
            } else if (part.kind() == Video.UPLOAD) {
                frames[position++] = part.image();
            } else return false;
            return true;
        }

        void discardPartial() { prefix = null; }

        int position() { return position; }

        boolean matches(Video begin) {
            return format == formatOf(begin) && transfer.equals(begin.id()) && fps == Video.rate(begin.kind()) && frames.length == begin.value();
        }

        boolean complete() { return position == frames.length; }
    }

    static WideFrame formatOf(Video begin) {
        return switch (begin.kind()) {
            case Video.HD_24, Video.HD_60 -> WideFrame.HD;
            case Video.WIDE_24, Video.WIDE_60 -> WideFrame.WIDE;
            default -> null;
        };
    }

    Map<UUID, Clip> scan() throws IOException {
        Files.createDirectories(folder);
        var result = new HashMap<UUID, Clip>();
        try (var files = Files.newDirectoryStream(folder, "*.mmv")) {
            for (var path : files) {
                String name = path.getFileName().toString();
                if (name.length() != 77 || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue;
                try {
                    var clip = new Clip(UUID.fromString(name.substring(0, 36)), UUID.fromString(name.substring(37, 73)));
                    if (name.equals(clip.name())) result.put(clip.id(), clip);
                } catch (IllegalArgumentException ignored) { }
            }
        }
        return result;
    }

    void save(Clip clip, Upload upload) throws IOException {
        if (!upload.complete()) throw new IOException("短片未传完");
        var temp = Files.createTempFile(folder, "upload-", ".part");
        Path second = null, third = null;
        boolean installed = false, installedHd = false;
        try {
            if (upload.format != null) second = Files.createTempFile(folder, "wide-", ".part");
            if (upload.format == WideFrame.HD) third = Files.createTempFile(folder, "hd-", ".part");
            try (var out = output(temp);
                 var wide = second == null ? null : output(second);
                 var hd = third == null ? null : output(third)) {
                header(out, upload);
                if (wide != null) header(wide, upload);
                if (hd != null) header(hd, upload);
                byte[] previous = null, clean = null, large = null, full = null;
                java.awt.image.BufferedImage base = null;
                for (byte[] frame : upload.frames) {
                    if (frame != previous) {
                        if (wide != null) {
                            base = upload.format.apply(base, frame);
                            var medium = base;
                            if (hd != null) {
                                full = WideFrame.HD.jpeg(base);
                                medium = PhotoResize.rgb(base, WideFrame.WIDE.width, WideFrame.WIDE.height);
                            }
                            large = WideFrame.WIDE.jpeg(medium);
                            clean = Video.jpeg(PhotoResize.rgb(medium, Video.WIDTH, Video.HEIGHT));
                        } else clean = Video.jpeg(Video.read(frame));
                        previous = frame;
                    }
                    out.writeInt(clean.length);
                    out.write(clean);
                    if (wide != null) {
                        wide.writeInt(large.length);
                        wide.write(large);
                    }
                    if (hd != null) {
                        hd.writeInt(full.length);
                        hd.write(full);
                    }
                }
            }
            // 先装可选高清副本，最后原子发布旧端可读的目录入口。
            if (second != null) {
                Files.move(second, sidecar(clip), StandardCopyOption.ATOMIC_MOVE);
                installed = true;
            }
            if (third != null) {
                Files.move(third, hdPath(clip), StandardCopyOption.ATOMIC_MOVE);
                installedHd = true;
            }
            Files.move(temp, folder.resolve(clip.name()), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException failure) {
            if (installedHd) Files.deleteIfExists(hdPath(clip));
            if (installed) Files.deleteIfExists(sidecar(clip));
            throw failure;
        } finally {
            Files.deleteIfExists(temp);
            if (second != null) Files.deleteIfExists(second);
            if (third != null) Files.deleteIfExists(third);
        }
    }

    private static DataOutputStream output(Path path) throws IOException {
        return new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path)));
    }

    private static void header(DataOutputStream out, Upload upload) throws IOException {
        out.writeInt(MAGIC);
        out.writeInt(upload.fps);
        out.writeInt(upload.frames.length);
    }

    private Path sidecar(Clip clip) { return folder.resolve(clip.name() + ".360"); }

    private Path hdPath(Clip clip) { return folder.resolve(clip.name() + ".720"); }

    record Copies(Video.Movie standard, byte[][] wide, byte[][] hd) {}

    Copies copies(Clip clip) throws IOException { return copies(clip, false); }

    Copies copies(Clip clip, boolean enableHd) throws IOException {
        var standard = load(clip);
        var wide = optional(sidecar(clip), standard, WideFrame.WIDE);
        var hd = enableHd && wide != null ? optional(hdPath(clip), standard, WideFrame.HD) : null;
        return new Copies(standard, wide, hd);
    }

    private byte[][] optional(Path file, Video.Movie standard, WideFrame format) {
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            try {
                var high = read(file, format);
                if (high.fps() == standard.fps() && high.frames().length == standard.frames().length)
                    return high.frames();
            } catch (IOException ignored) { /* 附加副本缺失或结构损坏不阻断基础放映。 */ }
        }
        return null;
    }

    Video.Movie load(Clip clip) throws IOException { return read(folder.resolve(clip.name()), null); }

    private record Header(int fps, int count) {}

    private Header readHeader(DataInputStream in) throws IOException {
        int magic = in.readInt();
        if (magic != MAGIC && magic != LEGACY) throw new IOException("未知短片格式");
        int fps = magic == LEGACY ? 8 : in.readInt();
        int count = in.readInt();
        if (!Video.validCount(count, fps)) throw new IOException("无效时长");
        return new Header(fps, count);
    }

    VideoShelf.Entry preview(Clip clip) throws IOException {
        Path path = folder.resolve(clip.name());
        try (var in = new DataInputStream(Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS))) {
            var header = readHeader(in);
            int length = in.readInt();
            if (length < 1 || length > Video.BYTES) throw new IOException("无效首帧");
            var frame = new byte[length];
            in.readFully(frame);
            long size = Files.size(path);
            for (var extra : List.of(sidecar(clip), hdPath(clip)))
                if (Files.isRegularFile(extra, LinkOption.NOFOLLOW_LINKS)) size += Files.size(extra);
            return VideoShelf.Entry.make(clip.id(), header.count, header.fps, size, frame);
        }
    }

    private Video.Movie read(Path path, WideFrame format) throws IOException {
        int limit = format == null ? Video.BYTES : format.limit;
        int width = format == null ? Video.WIDTH : format.width;
        int height = format == null ? Video.HEIGHT : format.height;
        var readers = javax.imageio.ImageIO.getImageReadersByFormatName("JPEG");
        if (!readers.hasNext()) throw new IOException("缺少 JPEG 解码器");
        var reader = readers.next();
        try (var in = new DataInputStream(new BufferedInputStream(
                Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)))) {
            var header = readHeader(in);
            int fps = header.fps, count = header.count;
            var frames = new byte[count][];
            // 只在后台按字节精确合并。放映线程不比较 JPEG，也不跨档复用。
            var unique = new HashMap<java.nio.ByteBuffer, byte[]>();
            byte[] scratch = new byte[limit];
            for (int i = 0; i < count; i++) {
                int size = in.readInt();
                if (size < 1 || size > limit) throw new IOException("无效帧长度");
                in.readFully(scratch, 0, size);
                if (i > 0 && size == frames[i - 1].length && Arrays.equals(scratch, 0, size, frames[i - 1], 0, size)) {
                    frames[i] = frames[i - 1];
                    continue;
                }
                frames[i] = unique.get(java.nio.ByteBuffer.wrap(scratch, 0, size));
                if (frames[i] != null) continue;
                // 每个不同的 JPEG 只查一次尺寸，无需为整个片库解码像素。
                try (var input = new javax.imageio.stream.MemoryCacheImageInputStream(new ByteArrayInputStream(scratch, 0, size))) {
                    reader.setInput(input, true, true);
                    if (reader.getWidth(0) != width || reader.getHeight(0) != height)
                        throw new IOException("短片帧尺寸与档位不符");
                }
                frames[i] = Arrays.copyOf(scratch, size);
                unique.put(java.nio.ByteBuffer.wrap(frames[i]), frames[i]);
            }
            if (in.read() != -1) throw new IOException("短片尾部异常");
            return new Video.Movie(fps, frames);
        } finally { reader.dispose(); }
    }

    void delete(Clip clip) throws IOException {
        Files.deleteIfExists(hdPath(clip));
        Files.deleteIfExists(sidecar(clip));
        Files.deleteIfExists(folder.resolve(clip.name()));
    }
}
