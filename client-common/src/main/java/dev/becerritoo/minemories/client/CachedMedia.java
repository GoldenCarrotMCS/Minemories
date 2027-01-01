package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.common.WallPhoto;
import dev.becerritoo.minemories.common.WideFrame;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

/** 在游戏线程固定账号、服务器和清理代次。后台读取时不再查询当前连接。 */
record CachedMedia(MediaCache store, long epoch, String scope) {
    private static final int PREVIEW = 4 << 20;

    private MediaCache.Key local(Path file, String type) throws IOException {
        var attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile()) throw new IOException("原文件不可用");
        return store.key(epoch, scope, type + "/" + file.toAbsolutePath().normalize() + "/" + attrs.fileKey()
                + "/" + attrs.size() + "/" + attrs.lastModifiedTime());
    }

    record Wall(long revision, byte[] jpeg) {
        boolean approved(long confirmed) { return confirmed != 0 && confirmed == revision; }
    }

    MediaCache.Key wallKey(String id) { return store.key(epoch, scope, "wall-v1/" + id); }

    Wall wall(MediaCache.Key key) {
        return store.read(key, WallPhoto.MAX_BYTES + 12, in -> {
            long revision = in.readLong();
            if (revision == 0) throw new IOException();
            return new Wall(revision, MediaCache.bytes(in, WallPhoto.MAX_BYTES));
        });
    }

    void remember(MediaCache.Key key, long revision, byte[] jpeg) {
        if (revision == 0 || jpeg.length == 0 || jpeg.length > WallPhoto.MAX_BYTES) return;
        store.write(key, 12 + jpeg.length, out -> {
            out.writeLong(revision);
            out.writeInt(jpeg.length);
            out.write(jpeg);
        });
    }

    PhotoData preview(Path path) throws IOException {
        var key = local(path, "album-960-v1");
        PhotoData cached = store.read(key, PREVIEW + 4, in -> {
            byte[] png = MediaCache.bytes(in, PREVIEW);
            var header = ByteBuffer.wrap(png);
            if (header.getLong() != 0x89504e470d0a1a0aL || header.getInt() != 13 || header.getInt() != 0x49484452)
                throw new IOException();
            int w = header.getInt(), h = header.getInt();
            if (w < 1 || h < 1 || w > 960 || h > 960) throw new IOException();
            return new PhotoData(png, w, h, 0);
        });
        if (cached != null) return cached;
        if (Files.size(path) > 160L * 1024 * 1024) throw new IOException("原图过大");
        var image = PhotoEdit.read(Files.readAllBytes(path), 960);
        var bytes = PhotoEdit.png(image);
        if (key != null && bytes.length <= PREVIEW && key.equals(local(path, "album-960-v1")))
            store.write(key, bytes.length + 4, out -> { out.writeInt(bytes.length); out.write(bytes); });
        return new PhotoData(bytes, image.getWidth(), image.getHeight(), 0);
    }

    Video.Movie movie(Path file, BooleanSupplier cancelled, WideFrame format) throws IOException {
        String type = "movie-v1/" + (format == null ? Video.HEIGHT : format.height);
        var key = local(file, type);
        int limit = format == null ? Video.BYTES : format.limit;
        if (cancelled.getAsBoolean()) throw new IOException("已取消");
        var movie = store.read(key, 8L + (limit + 4L) * Video.MAX, in -> readMovie(in, limit));
        if (movie == null) {
            movie = ProjectionCopy.convert(file, cancelled, format);
            if (key != null && !cancelled.getAsBoolean() && key.equals(local(file, type)))
                rememberMovie(key, movie, cancelled);
        }
        if (cancelled.getAsBoolean() || (key != null && !key.equals(local(file, type)) && epoch == store.generation()))
            throw new IOException("已取消或文件已变化");
        return movie;
    }

    private static Video.Movie readMovie(DataInputStream in, int limit) throws IOException {
        int fps = in.readInt(), count = in.readInt();
        if (!Video.validCount(count, fps)) throw new IOException();
        var frames = new byte[count][];
        for (int i = 0; i < count; i++) {
            int size = in.readInt();
            if (size == 0 && i > 0) frames[i] = frames[i - 1];
            else {
                if (size < 1 || size > limit) throw new IOException();
                frames[i] = new byte[size];
                in.readFully(frames[i]);
            }
        }
        return new Video.Movie(fps, frames);
    }

    private void rememberMovie(MediaCache.Key key, Video.Movie movie, BooleanSupplier cancelled) {
        var frames = movie.frames();
        long size = 8L + frames.length * 4L;
        var repeat = new boolean[frames.length];
        for (int i = 0; i < frames.length; i++) {
            repeat[i] = i > 0 && Arrays.equals(frames[i - 1], frames[i]);
            if (!repeat[i]) size += frames[i].length;
        }
        store.write(key, size, out -> {
            out.writeInt(movie.fps());
            out.writeInt(frames.length);
            for (int i = 0; i < frames.length; i++) {
                if (cancelled.getAsBoolean()) throw new IOException("已取消");
                out.writeInt(repeat[i] ? 0 : frames[i].length);
                if (!repeat[i]) out.write(frames[i]);
            }
        });
    }
}
