package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.CaptureSettings.Focus;
import dev.becerritoo.minemories.common.PhotoProfile;

/** 半按期间独享临时焦点和曝光，松手时用原始快照恢复手动设置。 */
record HalfPress(Shot original, boolean mouse, Focus focus) {
    Shot apply(PhotoProfile profile, double meters, Double stops) {
        Shot next = original;
        if (focus == Focus.AFS) next = next.locked(distance(meters));
        if (next.aeLock() == null && Shot.canLock(profile) && stops != null) next = next.exposure(stops);
        return next;
    }

    static int distance(double meters) {
        return Double.isFinite(meters) ? Math.clamp(Math.round(meters * 10), 1, 640) : 0;
    }

    static Shot project(Shot shot, double left, double up, double depth, double fov, double aspect) {
        double height = 2 * depth * Math.tan(Math.toRadians(.5 * fov));
        if (!(depth > 0 && height > 0 && aspect > 0) || !Double.isFinite(height + aspect)
                || !Double.isFinite(left) || !Double.isFinite(up)) return null;
        Shot next = shot.point(.5 - left / (height * aspect), .5 - up / height, aspect);
        return next == shot ? null : next;
    }
}
