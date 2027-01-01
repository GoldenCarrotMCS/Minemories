package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.common.VideoShelf;
import dev.becerritoo.minemories.paper.VideoLibrary.Copies;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;

/** 仅后台访问。播放只读共享压缩帧，不保留像素、观众或会话状态。 */
final class PlaybackCache {
    final long budget;
    private long used;
    private final LinkedHashMap<Path, Item> movies = new LinkedHashMap<>(16, .75f, true);
    private final LinkedHashMap<Path, Cover> covers = new LinkedHashMap<>(16, .75f, true);

    PlaybackCache(long budget) { this.budget = budget; }

    record Stamp(Object key, long size, FileTime modified) {
        static Stamp read(Path path) throws IOException {
            var a = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!a.isRegularFile()) throw new IOException("录像文件不可用");
            return new Stamp(a.fileKey(), a.size(), a.lastModifiedTime());
        }

        static Stamp optional(Path path) {
            try { return read(path); } catch (IOException absent) { return null; }
        }
    }

    record Source(Path path, Stamp base, Stamp wide, Stamp hd) {
        static Source inspect(Path path, Path wide, Path hd) throws IOException {
            return new Source(path, Stamp.read(path), Stamp.optional(wide), Stamp.optional(hd));
        }
    }

    private record Item(Source source, Copies copies, long weight) {}
    private record Cover(Source source, VideoShelf.Entry entry) {}

    synchronized Copies lookup(Source source, boolean hd) {
        var item = movies.get(source.path);
        if (item == null) return null;
        if (!item.source.equals(source)) { remove(source.path); return null; }
        var movie = item.copies;
        if (hd && source.hd != null && movie.wide() != null && movie.hd() == null) return null;
        return hd || movie.hd() == null ? movie : new Copies(movie.standard(), movie.wide(), null);
    }

    synchronized void install(Source source, Copies movie) {
        long size = 512;
        var seen = new IdentityHashMap<byte[], Boolean>();
        for (var track : new byte[][][]{movie.standard().frames(), movie.wide(), movie.hd()}) {
            if (track == null) continue;
            size += 32L + track.length * 8L;
            for (var frame : track) {
                if (seen.put(frame, true) == null) size += frame.length + 24L;
                if (size > budget) return;
            }
        }
        var old = movies.remove(source.path);
        if (old != null) used -= old.weight;
        while (used + size > budget) used -= movies.pollFirstEntry().getValue().weight;
        movies.put(source.path, new Item(source, movie, size));
        used += size;
    }

    synchronized VideoShelf.Entry cover(Source source) {
        var cover = covers.get(source.path);
        return cover != null && cover.source.equals(source) ? cover.entry : null;
    }

    synchronized void cover(Source source, VideoShelf.Entry entry) {
        covers.put(source.path, new Cover(source, entry));
        if (covers.size() > VideoLibrary.TOTAL) covers.pollFirstEntry();
    }

    synchronized void remove(Path path) {
        covers.remove(path);
        var old = movies.remove(path);
        if (old != null) used -= old.weight;
    }

    /** 转码时直接建立帧引用表。每路上传最多暂存 16 MiB，超限继续流式落盘。 */
    static final class Builder {
        private final int fps;
        private final byte[][][] tracks = new byte[3][][];
        private final Map<ByteBuffer, byte[]> unique = new HashMap<>();
        private int index;
        private long left;

        Builder(VideoLibrary.Upload upload, long budget) {
            fps = upload.fps;
            left = Math.min(16L << 20, budget);
            tracks[0] = new byte[upload.frames.length][];
        }

        void append(byte[] base, byte[] wide, byte[] hd) {
            if (left <= 0) return;
            store(0, base);
            if (wide != null) store(1, wide);
            if (hd != null) store(2, hd);
            index++;
            if (left <= 0) {
                unique.clear();
                Arrays.fill(tracks, null);
            }
        }

        private void store(int level, byte[] frame) {
            if (tracks[level] == null) tracks[level] = new byte[tracks[0].length][];
            var track = tracks[level];
            if (index == 0 || track[index - 1] != frame) {
                var prior = unique.putIfAbsent(ByteBuffer.wrap(frame), frame);
                if (prior == null) left -= frame.length + 160L;
                else frame = prior;
            }
            track[index] = frame;
        }

        Copies finish() {
            return left <= 0 ? null : new Copies(new Video.Movie(fps, tracks[0]), tracks[1], tracks[2]);
        }
    }
}
