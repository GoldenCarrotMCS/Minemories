package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.CaptureSettings;
import dev.becerritoo.minemories.common.PhotoProfile;
import org.joml.Matrix4f;

/** 一个背屏快门的不可变参数。u/v 相对于成片，左上角为原点。 */
record Shot(Format format, int scale, Drive drive, double u, double v, int lock, Double aeLock) {
    Shot(Format format, int scale, Drive drive, double u, double v, int lock) {
        this(format, scale, drive, u, v, lock, null);
    }
    Shot exposure(Double stops) {
        if (stops != null && (!Double.isFinite(stops) || Math.abs(stops) > 2))
            throw new IllegalArgumentException("无效锁定曝光");
        return new Shot(format, scale, drive, u, v, lock, stops);
    }
    double correction(double live) { return aeLock == null ? live : aeLock; }
    static boolean canLock(PhotoProfile profile) {
        return profile.optics().mode() != dev.becerritoo.minemories.common.Optics.Mode.M
                && profile.settings().meter() != CaptureSettings.Meter.OFF;
    }
    enum Format {
        WIDE("16:9", 1920, 1080), STILL("3:2", 1620, 1080), CLASSIC("4:3", 1440, 1080),
        SQUARE("1:1", 1080, 1080), PORTRAIT("2:3", 1080, 1620), VERTICAL("3:4", 1080, 1440), TALL("9:16", 1080, 1920);
        final String title;
        final int w, h;
        Format(String title, int w, int h) { this.title = title; this.w = w; this.h = h; }
    }
    enum Drive {
        SINGLE("单张", 1, 0), SLOW("慢门 1s", 24, 1000), TRAIL("光轨 2s", 48, 2000),
        STACK("降噪 ×4", 4, 0), DOUBLE("双曝 2s", 2, 2000), BRACKET("光照包围", 4, 0), PAN("追随 ¼s", 7, 250);
        final String title;
        final int count, millis;
        Drive(String title, int count, int millis) { this.title = title; this.count = count; this.millis = millis; }
        boolean integrate() { return this == SLOW || this == PAN; }
        boolean align() { return this == STACK || this == BRACKET; }
        float gain(int index) { return this != BRACKET || index == 0 ? 1 : index < 3 ? 0.5f : 2; }
    }
    static final Shot DEFAULT = new Shot(Format.WIDE, 1, Drive.SINGLE, .5, .5, -1);
    Shot {
        if (scale != 1 && scale != 2 && scale != 4) throw new IllegalArgumentException("未知画质档位");
        if (scale == 4 && drive != Drive.SINGLE) throw new IllegalArgumentException("4320p 仅限单张");
    }
    Shot forClip() {
        Shot wide = format == Format.WIDE ? this : DEFAULT;
        return new Shot(Format.WIDE, 1, Drive.SINGLE, wide.u, wide.v, wide.lock, aeLock);
    }

    Shot afterClip(Shot current) {
        // 录制中可能切换光学档位，不能恢复已经无效的曝光锁。
        return exposure(aeLock != null && aeLock.equals(current.aeLock) ? aeLock : null);
    }

    boolean large() { return scale == 4; }
    String sizeTitle() { return large() ? "4320p" : scale == 2 ? "UHD" : "HD"; }
    Shot nextSize() { return sizeStep(1); }
    Shot sizeStep(int step) {
        int count = drive == Drive.SINGLE ? 3 : 2;
        int index = large() ? 2 : scale - 1;
        int next = 1 << Math.floorMod(index + step, count);
        return new Shot(format, next, drive, u, v, lock, aeLock);
    }
    Shot driveStep(int step) {
        if (large()) return this;
        var modes = Drive.values();
        return new Shot(format, scale, modes[Math.floorMod(drive.ordinal() + step, modes.length)], u, v, lock, aeLock);
    }
    int width() { return scale * format.w; }
    int height() { return scale * format.h; }
    double ratio() { return (double) format.w / format.h; }
    double spanX(double aspect) { return Math.min(1, ratio() / aspect); }
    double spanY(double aspect) { return Math.min(1, aspect / ratio()); }
    double screenX(double aspect) { return .5 + (u - .5) * spanX(aspect); }
    double screenY(double aspect) { return .5 + (v - .5) * spanY(aspect); }
    Matrix4f projection(Matrix4f original, double aspect) {
        return new Matrix4f().scaling((float) (1 / spanX(aspect)), (float) (1 / spanY(aspect)), 1).mul(original);
    }
    Shot point(double x, double y, double aspect) {
        double a = .5 + (x - .5) / spanX(aspect), b = .5 + (y - .5) / spanY(aspect);
        return a < 0 || a > 1 || b < 0 || b > 1 ? this : new Shot(format, scale, drive, a, b, -1, aeLock);
    }
    Shot locked(int dm) { return new Shot(format, scale, drive, u, v, dm, aeLock); }
    PhotoProfile focused(PhotoProfile p) {
        var s = p.settings();
        if (lock < 0 || s.focus() != CaptureSettings.Focus.AFS) return p;
        return new PhotoProfile(p.lens(), p.ev(), p.warmth(), p.grain(), p.vignette(), p.optics(), p.stock(),
                new CaptureSettings(s.meter(), s.kelvin(), s.focus(), p.optics().spec().focusDm(lock)));
    }
}
