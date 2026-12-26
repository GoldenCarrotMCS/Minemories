package dev.becerritoo.minemories.client;

/** 关键帧只保存当前背屏的朝向。预览和录制共用单调时钟与同一条曲线。 */
final class CameraPan {
    enum State { IDLE, PREVIEW, ARMING, RECORDING }
    record Angle(double yaw, double pitch) {
        Angle {
            pitch = Math.clamp(pitch, -90, 90);
        }
    }

    private static final long HOLD = 250_000_000L;
    private Angle from, to;
    private int seconds = 5;
    private State state = State.IDLE;
    private long start;

    boolean active() { return state != State.IDLE; }
    boolean preview() { return state == State.PREVIEW; }
    boolean arming() { return state == State.ARMING; }
    int seconds() { return seconds; }
    long duration() { return seconds * 1_000_000_000L; }

    String edit(boolean first, Angle angle) {
        if (active()) return "请先停止运镜";
        if (first) from = angle;
        else to = angle;
        String problem = problem();
        return (first ? "已设起点" : "已设终点") + " · " + (problem == null ? controls() : problem);
    }

    String controls() {
        return "T " + seconds + " 秒 · P 预览 · N 录制 · X 清除";
    }

    String problem() {
        if (from == null) return "按 J 设置起点";
        if (to == null) return "按 K 设置终点";
        if (Math.hypot(shortest(to.yaw - from.yaw), to.pitch - from.pitch) < .01) return "请拉开起止角度";
        return null;
    }

    void clear() {
        if (!active()) from = to = null;
    }

    void cycle() {
        if (!active()) seconds = switch (seconds) {
            case 3 -> 5;
            case 5 -> 10;
            case 10 -> 15;
            default -> 3;
        };
    }

    void begin(boolean preview, long now) {
        if (active() || problem() != null) throw new IllegalStateException("运镜未就绪");
        state = preview ? State.PREVIEW : State.ARMING;
        start = now;
    }

    void writerReady(long now) {
        if (!arming()) return;
        state = State.RECORDING;
        start = now;
    }

    void stop() { state = State.IDLE; }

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

    Angle sample(long now) {
        if (!active() || arming()) return null;
        // 首尾各留六帧，缓入缓出时速度和加速度在端点都为零。
        double t = Math.clamp((now - start - HOLD) / (double) (duration() - 2 * HOLD), 0, 1);
        double ease = t * t * t * (10 + t * (6 * t - 15));
        return new Angle(from.yaw + shortest(to.yaw - from.yaw) * ease,
                from.pitch + (to.pitch - from.pitch) * ease);
    }
}
