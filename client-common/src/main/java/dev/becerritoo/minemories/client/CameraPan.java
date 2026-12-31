package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.LensSpec;
import java.util.ArrayList;
import java.util.List;

/** 只在当前背屏保存路径。预览和录制共用单调时钟与同一条曲线。 */
final class CameraPan {
    enum Drive {
        FREE("手动"), SMOOTH("平滑"), LINEAR("匀速"), SETTLE("停靠");
        final String title;
        Drive(String title) { this.title = title; }
        Drive step(int delta) { return values()[Math.floorMod(ordinal() + delta, values().length)]; }
    }

    private boolean stationary;
    void stationary(boolean enabled) { if (!active()) stationary = enabled; }
    private Drive drive = Drive.SMOOTH;
    private enum State { IDLE, PREVIEW, ARMING, RECORDING }

    // zoomMm 为零时只转向，保留玩家当前选择的定焦镜头。
    record Angle(double yaw, double pitch, double zoomMm, double diopters) {
        Angle(double yaw, double pitch, double zoomMm) { this(yaw, pitch, zoomMm, -1); }
        Angle focused(double distance) {
            return new Angle(yaw, pitch, zoomMm, distance > 0 ? 1 / Math.max(.1, distance) : 0);
        }
        Angle(double yaw, double pitch) { this(yaw, pitch, 0); }

        Angle {
            pitch = Math.clamp(pitch, -90, 90);
        }

        static Angle mark(double yaw, double pitch, LensSpec lens) {
            return new Angle(yaw, pitch, lens.isZoom() ? lens.mm : 0);
        }

        boolean zoom() { return zoomMm != 0; }
    }

    private static final long HOLD = 250_000_000L;
    private static final int MAX_MIDDLE = 6;
    private final List<Angle> middle = new ArrayList<>(MAX_MIDDLE);
    private Angle from, to;
    private Angle[] path;
    private int seconds = 5;
    private State state = State.IDLE;
    private long start;

    boolean active() { return state != State.IDLE; }
    boolean preview() { return state == State.PREVIEW; }
    boolean arming() { return state == State.ARMING; }
    int seconds() { return seconds; }
    long duration() { return seconds * 1_000_000_000L; }
    int segments() { return stationary ? 1 : middle.size() + 1; }
    boolean marked() { return from != null || to != null; }
    boolean zoom() { return !stationary && marked() && (from != null ? from : to).zoom(); }

    private String check(Angle angle) {
        if (active()) return "请先停止运镜";
        if (marked() && angle.zoom() != zoom())
            return zoom() ? "请切回变焦镜头 · X 清除重设" : "已用定焦标点 · X 清除后可改用变焦";
        return null;
    }

    String edit(boolean first, Angle angle) {
        String error = check(angle);
        if (error != null) return error;
        if (first) from = angle;
        else to = angle;
        return (first ? "已设起点" : "已设终点") + focalLabel(angle) + " · " + controls();
    }

    String insert(Angle angle) {
        if (from == null) return "先按 J 设置起点";
        String error = check(angle);
        if (error != null) return error;
        if (middle.size() == MAX_MIDDLE) return "中间点已满 · U 撤销末点";
        middle.add(angle);
        return "中间点 " + middle.size() + "/6" + focalLabel(angle) + " · M 添加 · U 撤销 · K 终点";
    }

    private static String focalLabel(Angle angle) {
        return angle.zoom() ? " " + Math.round(angle.zoomMm) + "mm" : "";
    }

    String undo() {
        if (active()) return "请先停止运镜";
        if (middle.isEmpty()) return "没有可撤销的中间点";
        middle.removeLast();
        return "已撤销 · 剩余 " + middle.size() + " 个中间点";
    }

    String controls() {
        if (from == null) return "J 起点 · M 中间点 · K 终点";
        if (to == null) return "M 加点 " + middle.size() + "/6 · U 撤销 · K 终点";
        return segments() + " 段 · T " + seconds + " 秒 · P 预览 · N 录制 · X 清除";
    }

    String problem() {
        if (stationary) return null;
        if (from == null) return "按 J 设置起点";
        if (to == null) return "按 K 设置终点";
        if (different(to)) return null;
        for (Angle angle : middle) if (different(angle)) return null;
        return "请拉开角度或改变变焦焦段";
    }

    private boolean different(Angle angle) {
        return Math.abs(angle.diopters - from.diopters) > .001 || angle.zoomMm != from.zoomMm
                || Math.hypot(shortest(angle.yaw - from.yaw), angle.pitch - from.pitch) >= .01;
    }

    String problem(LensSpec lens) {
        if (zoom() && !lens.isZoom()) return "请切回 28–70 mm 变焦镜头";
        return problem();
    }

    void clear() {
        if (active()) return;
        from = to = null;
        middle.clear();
    }

    void cycle() { cycle(1); }

    void cycle(int step) {
        if (active()) return;
        var choices = List.of(3, 5, 10, 15, 20, 30);
        seconds = choices.get(Math.floorMod(choices.indexOf(seconds) + step, choices.size()));
    }

    void begin(boolean preview, long now) {
        begin(preview, now, Drive.SMOOTH);
    }

    void begin(boolean preview, long now, Drive drive) {
        if (active() || problem() != null) throw new IllegalStateException("运镜未就绪");
        this.drive = drive;
        // 逐段展开水平角，跨 ±180° 和连续绕行时都在同一条连续曲线上采样。
        path = new Angle[segments() + 1];
        path[0] = stationary ? new Angle(0, 0) : from;
        for (int i = 1; i < path.length; i++) {
            Angle point = stationary ? path[0] : i == path.length - 1 ? to : middle.get(i - 1);
            double last = path[i - 1].yaw;
            path[i] = new Angle(last + shortest(point.yaw - last), point.pitch, point.zoomMm, point.diopters);
        }
        state = preview ? State.PREVIEW : State.ARMING;
        start = now;
    }

    void writerReady(long now) {
        if (!arming()) return;
        state = State.RECORDING;
        start = now;
    }

    void stop() {
        state = State.IDLE;
        path = null;
    }

    boolean finished(long now) {
        return active() && !arming() && now - start >= duration();
    }

    int elapsedSeconds(long now) {
        return (int) (Math.clamp(now - start, 0L, duration()) / 1_000_000_000L);
    }

    static double shortest(double degrees) {
        double wrapped = degrees % 360;
        return wrapped > 180 ? wrapped - 360 : wrapped < -180 ? wrapped + 360 : wrapped;
    }

    private double position(long now) {
        return Math.clamp((now - start - HOLD) / (double) (duration() - 2 * HOLD), 0, 1) * segments();
    }

    double progress(long now) { return !active() || arming() ? 0 : position(now) / segments(); }

    double trackPosition(long now) {
        return active() && stationary ? curve(0, 0, 1, 1, progress(now)) : 0;
    }

    int segment(long now) { return Math.min(segments(), 1 + (int) position(now)); }

    Angle sample(long now) {
        if (!active() || arming()) return null;
        double pos = position(now);
        int i = Math.min((int) pos, segments() - 1);
        double t = pos - i;
        Angle a = path[i], b = path[i + 1];
        if (t <= 0) return a;
        if (t >= 1) return b;
        Angle prev = i == 0 ? a : path[i - 1];
        Angle next = i + 2 == path.length ? b : path[i + 2];
        return new Angle(curve(prev.yaw, a.yaw, b.yaw, next.yaw, t),
                curve(prev.pitch, a.pitch, b.pitch, next.pitch, t),
                curve(prev.zoomMm, a.zoomMm, b.zoomMm, next.zoomMm, t),
                curve(prev.diopters, a.diopters, b.diopters, next.diopters, t));
    }

    private double curve(double prev, double a, double b, double next, double t) {
        if (a == b) return a;
        if (drive == Drive.LINEAR) return a + (b - a) * t;
        // 每段各留 10% 驻留时间，在中间点停车，再平滑起步。
        if (drive == Drive.SETTLE) t = Math.clamp((t - .1) / .8, 0, 1);
        if (path.length == 2 || drive == Drive.SETTLE)
            return a + (b - a) * t * t * t * (10 + t * (6 * t - 15));
        // 等时分段的单调三次 Hermite 插值。同向经过标点时速度连续，反向先减速到零。
        double delta = b - a;
        double left = tangent(a - prev, delta), right = tangent(delta, next - b);
        double result = a + t * (left + t * (3 * delta - 2 * left - right + t * (left + right - 2 * delta)));
        return Math.clamp(result, Math.min(a, b), Math.max(a, b));
    }

    private static double tangent(double a, double b) {
        return a * b <= 0 ? 0 : 2 * a * b / (a + b);
    }
}
