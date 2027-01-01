package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PlaybackCacheTest {
    @TempDir Path folder;
    private final VideoLibrary.Clip clip = new VideoLibrary.Clip(UUID.randomUUID(), UUID.randomUUID(),
            new ClipName("雨夜", "River"));

    private void save(VideoLibrary library, VideoLibrary.Clip item, int frames) throws IOException {
        var id = item.id();
        var upload = new VideoLibrary.Upload(id, frames, 60, WideFrame.HD);
        var picture = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        var first = WideFrame.HD.jpeg(picture);
        for (var part : Video.hdPackets(id, 0, first)) assertTrue(upload.add(Video.decode(part)));
        if (frames > 1) assertTrue(upload.add(new Video(Video.REPEAT, id, 1,
                new byte[]{(byte) ((frames - 1) >>> 8), (byte) (frames - 1)})));
        library.save(item, upload);
    }

    @Test void shortCodesRejectAmbiguityAndAcceptOldIds() {
        var a = UUID.fromString("abcdef01-1000-4000-8100-0123456789ab");
        var b = UUID.fromString("abcdef01-2000-4000-8100-0123456789ab");
        assertNull(ProjectionService.resolve(List.of(a, b), "abcdef01"));
        assertNull(ProjectionService.resolve(List.of(a), "abcdef0"));
        assertEquals(a, ProjectionService.resolve(List.of(a), "ABCDEF01"));
        assertEquals(b, ProjectionService.resolve(List.of(a, b), b.toString()));
    }

    @Test void renameSurvivesRestartPreservesReferencesAndDoesNotInvalidateFrames() throws Exception {
        var library = new VideoLibrary(folder);
        save(library, clip, 2);
        var copies = library.copies(clip, true);
        var preview = library.preview(clip);
        var updated = clip.named(new ClipName("雨过 天晴", "River"));
        library.rename(updated);
        assertEquals(updated, new VideoLibrary(folder).scan().get(clip.id()));
        assertSame(copies, library.copies(updated, true));
        assertSame(preview, library.preview(updated));
        assertNull(library.copies(updated, false).hd());
        var label = folder.resolve(clip.name() + ".name");
        Files.write(label, new byte[]{1, 2, 3});
        assertEquals(ClipName.legacy(clip.id()), library.scan().get(clip.id()).label());
        Files.delete(label);
        assertEquals(clip.owner(), library.scan().get(clip.id()).owner());
        library.delete(updated);
        assertThrows(IOException.class, () -> library.rename(updated));
        assertThrows(IOException.class, () -> library.preview(clip));
        assertThrows(IOException.class, () -> library.copies(clip, true));
    }

    @Test void evictionAndSourceChangesNeverServeStaleCopies() throws Exception {
        var library = new VideoLibrary(folder);
        save(library, clip, 3);
        var first = library.copies(clip, true);
        var cover = library.preview(clip);
        Files.delete(folder.resolve(clip.name() + ".720"));
        assertNull(library.copies(clip, true).hd());
        assertTrue(library.preview(clip).bytes() < cover.bytes());
        Files.write(folder.resolve(clip.name()), new byte[]{0});
        assertThrows(IOException.class, () -> library.copies(clip, true));
        assertThrows(IOException.class, () -> library.preview(clip));
        var cache = new PlaybackCache(1000);
        var source = new PlaybackCache.Source(folder.resolve("a"), null, null, null);
        var other = new PlaybackCache.Source(folder.resolve("b"), null, null, null);
        var small = new VideoLibrary.Copies(new Video.Movie(60, new byte[][]{new byte[100]}), null, null);
        cache.install(source, small);
        cache.install(other, first);
        assertNull(cache.lookup(other, true));
        assertSame(small, cache.lookup(source, false));
        cache.install(other, small);
        assertNull(cache.lookup(source, false));
        assertSame(small, cache.lookup(other, false));
    }

    @Test void compareRepeatedThreeTrackLoads() throws Exception {
        var writer = new VideoLibrary(folder);
        save(writer, clip, Video.MAX);
        var baseline = writer.copies(clip, true);
        assertEquals(0, writer.fullLoads());
        assertSame(baseline.hd()[0], baseline.hd()[Video.MAX - 1]);
        long bytes = writer.preview(clip).bytes();
        var report = new StringBuilder("mode\tplays\tfull_loads\ttrack_bytes_read\telapsed_us\n");
        for (var mode : List.of("no_cache", "after_restart", "after_upload")) {
            var library = switch (mode) {
                case "no_cache" -> new VideoLibrary(folder, 0);
                case "after_restart" -> new VideoLibrary(folder);
                default -> writer;
            };
            long start = System.nanoTime();
            for (int i = 0; i < 10; i++) {
                var movie = library.copies(clip, true);
                assertArrayEquals(baseline.hd()[0], movie.hd()[Video.MAX - 1]);
            }
            long micros = (System.nanoTime() - start) / 1000;
            long loads = library.fullLoads();
            assertEquals(mode.equals("no_cache") ? 10 : mode.equals("after_restart") ? 1 : 0, loads);
            report.append(mode + "\t10\t" + loads + "\t" + (bytes * loads) + "\t" + micros + "\n");
        }
        Files.writeString(Files.createDirectories(Path.of("build", "verification")).resolve("video-cache.tsv"), report);
    }
}
