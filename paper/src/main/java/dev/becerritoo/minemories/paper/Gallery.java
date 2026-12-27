package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.PhotoResize;
import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.common.WideFrame;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.*;

/** 只保存作品标识。开幕时取快照，后台一次只载入当前作品。 */
final class Gallery {
    static final int LIMIT = 8;

    record Work(UUID id, CameraStore.Exhibit photo) {
        static Work movie(UUID id) { return new Work(id, null); }
        static Work slide(CameraStore.Exhibit photo) { return new Work(photo.id(), photo); }
        String label() { return (photo == null ? "短片 " : "照片 ") + id.toString().substring(0, 8); }
    }

    private final List<Work> works = new ArrayList<>();
    private int pendingMap = -1;

    boolean checking() { return pendingMap >= 0; }

    void check(int map) { pendingMap = map; }

    boolean finish(int map) {
        if (pendingMap != map) return false;
        pendingMap = -1;
        return true;
    }

    static boolean uses(List<Work> program, int map) {
        return program.stream().anyMatch(work -> work.photo != null && work.photo.map() == map);
    }

    void invalidate(int map) {
        finish(map);
        works.removeIf(work -> work.photo != null && work.photo.map() == map);
    }

    boolean add(Work work) {
        if (checking() || works.size() >= LIMIT || works.stream().anyMatch(w -> w.id.equals(work.id))) return false;
        return works.add(work);
    }

    void remove(UUID id) { works.removeIf(w -> w.id.equals(id)); }

    List<Work> program() { return List.copyOf(works); }

    static int next(int index, int size, boolean loop) {
        if (index + 1 < size) return index + 1;
        return loop ? 0 : -1;
    }

    static VideoLibrary.Copies slide(BufferedImage source, boolean hd) throws IOException {
        var small = Video.jpeg(fit(source, Video.WIDTH, Video.HEIGHT));
        var medium = WideFrame.WIDE.jpeg(fit(source, 640, 360));
        var large = hd ? WideFrame.HD.jpeg(fit(source, 1280, 720)) : null;
        return new VideoLibrary.Copies(new Video.Movie(8, repeat(small)), repeat(medium), hd ? repeat(large) : null);
    }

    private static byte[][] repeat(byte[] image) {
        byte[][] frames = new byte[6 * 8][];
        Arrays.fill(frames, image);
        return frames;
    }

    static BufferedImage fit(BufferedImage source, int w, int h) {
        double scale = Math.min((double) w / source.getWidth(), (double) h / source.getHeight());
        int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(source.getHeight() * scale));
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try { g.drawImage(PhotoResize.rgb(source, width, height), (w - width) / 2, (h - height) / 2, null); }
        finally { g.dispose(); }
        return image;
    }
}
