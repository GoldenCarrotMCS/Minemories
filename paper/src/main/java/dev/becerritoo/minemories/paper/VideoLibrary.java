package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.common.WideFrame;
import dev.becerritoo.minemories.common.PhotoResize;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** 文件名中的作者和编号均由服务器产生。仅在后台线程读取或写入。 */
final class VideoLibrary {
    static final int PERSONAL = 5, TOTAL = 100;
    private static final int LEGACY = 0x4d4d5601, MAGIC = 0x4d4d5602;
    private final Path folder;
    VideoLibrary(Path folder) { this.folder = folder; }

    record Clip(UUID owner, UUID id) {
        String name() { return owner + "_" + id + ".mmv"; }
    }

    static final class Upload {
        final UUID transfer;
        final int fps;
        final boolean wide;
        final byte[][] frames;
        private int position;

        Upload(UUID transfer, int count, int fps) {
            this(transfer, count, fps, false);
        }

        Upload(UUID transfer, int count, int fps, boolean wide) {
            this.wide = wide;
            if (!Video.validCount(count, fps)) throw new IllegalArgumentException();
            this.fps = fps;
            this.transfer = transfer;
            frames = new byte[count][];
        }

        boolean add(Video part) {
            if (!part.id().equals(transfer) || position >= frames.length || position != part.value()) return false;
            if (part.kind() == Video.REPEAT) {
                int count = part.uploadCount();
                if (position == 0 || count < 1 || count > frames.length - position) return false;
                Arrays.fill(frames, position, position + count, frames[position - 1]);
                position += count;
            } else if (part.kind() == Video.UPLOAD) {
                frames[position++] = part.image();
            } else return false;
            return true;
        }

        int position() { return position; }

        boolean matches(Video begin) {
            return wide == wideBegin(begin) && transfer.equals(begin.id()) && fps == Video.rate(begin.kind()) && frames.length == begin.value();
        }

        boolean complete() { return position == frames.length; }
    }

    static boolean wideBegin(Video begin) {
        return begin.kind() == Video.WIDE_60 || begin.kind() == Video.WIDE_24;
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
        Path second = null;
        boolean installed = false;
        try {
            if (upload.wide) second = Files.createTempFile(folder, "wide-", ".part");
            try (var out = output(temp);
                 var wide = second == null ? null : output(second)) {
                header(out, upload);
                if (wide != null) header(wide, upload);
                byte[] previous = null, clean = null, large = null;
                java.awt.image.BufferedImage base = null;
                for (byte[] frame : upload.frames) {
                    if (frame != previous) {
                        if (wide != null) {
                            base = WideFrame.WIDE.apply(base, frame);
                            large = WideFrame.WIDE.jpeg(base);
                            clean = Video.jpeg(PhotoResize.rgb(base, Video.WIDTH, Video.HEIGHT));
                        } else clean = Video.jpeg(Video.read(frame));
                        previous = frame;
                    }
                    out.writeInt(clean.length);
                    out.write(clean);
                    if (wide != null) {
                        wide.writeInt(large.length);
                        wide.write(large);
                    }
                }
            }
            // 先装可选高清副本，最后原子发布旧端可读的目录入口。
            if (second != null) {
                Files.move(second, sidecar(clip), StandardCopyOption.ATOMIC_MOVE);
                installed = true;
            }
            Files.move(temp, folder.resolve(clip.name()), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException failure) {
            if (installed) Files.deleteIfExists(sidecar(clip));
            throw failure;
        } finally {
            Files.deleteIfExists(temp);
            if (second != null) Files.deleteIfExists(second);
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

    record Copies(Video.Movie standard, byte[][] wide) {}

    Copies copies(Clip clip) throws IOException {
        var standard = load(clip);
        if (Files.isRegularFile(sidecar(clip), LinkOption.NOFOLLOW_LINKS)) {
            try {
                var high = read(sidecar(clip));
                if (high.fps() == standard.fps() && high.frames().length == standard.frames().length)
                    return new Copies(standard, high.frames());
            } catch (IOException ignored) { /* 附加副本损坏不阻断基础放映。 */ }
        }
        return new Copies(standard, null);
    }

    Video.Movie load(Clip clip) throws IOException { return read(folder.resolve(clip.name())); }

    private Video.Movie read(Path path) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(
                Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)))) {
            int magic = in.readInt();
            if (magic != MAGIC && magic != LEGACY) throw new IOException("未知短片格式");
            int fps = magic == LEGACY ? 8 : in.readInt();
            int count = in.readInt();
            if (!Video.validCount(count, fps)) throw new IOException("无效时长");
            var frames = new byte[count][];
            for (int i = 0; i < count; i++) {
                int size = in.readInt();
                if (size < 1 || size > Video.BYTES) throw new IOException("无效帧长度");
                frames[i] = new byte[size];
                in.readFully(frames[i]);
            }
            if (in.read() != -1) throw new IOException("短片尾部异常");
            return new Video.Movie(fps, frames);
        }
    }

    void delete(Clip clip) throws IOException {
        Files.deleteIfExists(sidecar(clip));
        Files.deleteIfExists(folder.resolve(clip.name()));
    }
}
