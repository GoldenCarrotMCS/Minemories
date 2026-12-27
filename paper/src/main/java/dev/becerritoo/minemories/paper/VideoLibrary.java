package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.Video;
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
        final byte[][] frames;
        private int position;

        Upload(UUID transfer, int count, int fps) {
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
            return transfer.equals(begin.id()) && fps == Video.rate(begin.kind()) && frames.length == begin.value();
        }

        boolean complete() { return position == frames.length; }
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
        try {
            try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                out.writeInt(MAGIC);
                out.writeInt(upload.fps);
                out.writeInt(upload.frames.length);
                byte[] previous = null, clean = null;
                for (byte[] frame : upload.frames) {
                    // 重复帧只复用已检查并重新编码的内容，磁盘仍逐帧保存。
                    if (frame != previous) {
                        clean = Video.jpeg(Video.read(frame));
                        previous = frame;
                    }
                    out.writeInt(clean.length);
                    out.write(clean);
                }
            }
            Files.move(temp, folder.resolve(clip.name()), StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(temp); }
    }

    Video.Movie load(Clip clip) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(
                Files.newInputStream(folder.resolve(clip.name()), LinkOption.NOFOLLOW_LINKS)))) {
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

    void delete(Clip clip) throws IOException { Files.deleteIfExists(folder.resolve(clip.name())); }
}
