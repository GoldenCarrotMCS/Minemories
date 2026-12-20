package dev.becerritoo.minemories.common;

/** 允许短连点和同一游戏刻到达的滚轮事件，持续调节仍每 50 ms 恢复一档。 */
public final class DialLimiter {
    private static final long STEP = 50_000_000L;
    private final long capacity;
    private long credit, last;

    public DialLimiter(int burst) {
        capacity = credit = burst * STEP;
    }

    public boolean take(long now) {
        if (credit < capacity) credit = Math.min(capacity, credit + Math.max(0L, now - last));
        last = now;
        if (credit < STEP) return false;
        credit -= STEP;
        return true;
    }
}
