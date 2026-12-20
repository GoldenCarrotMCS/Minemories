package dev.becerritoo.minemories.client;

/** 自动举机与使用键共用一个打开请求。只有连接能力跨换槽保留。 */
final class RearOpening {
    private static final long TIMEOUT = 3_000_000_000L;
    private static final int SLOT_SYNC_TICKS = 5, CHANNEL_GRACE_TICKS = 20;
    private int ticks, sequence, pending;
    private long deadline;
    private enum Intent { AUTO, MANUAL, IDLE, LEGACY }
    private Intent intent = Intent.AUTO;
    private boolean useHeld, supported;

    int session() { return sequence; }
    int pending() { return pending; }
    boolean requested() { return pending != 0 || intent == Intent.MANUAL; }
    boolean ownsInput() { return supported || requested(); }

    void changeHand() {
        ticks = pending = 0;
        useHeld = false;
        intent = Intent.AUTO;
    }

    void disconnect() {
        changeHand();
        supported = false;
    }

    void released() { useHeld = false; }

    boolean use(boolean channel, boolean sneaking) {
        // 按住使用键时原版会反复调用 startUseItem。超时也不能让同一次按键变成松手快门。
        if (useHeld) return true;
        if (sneaking) return false;
        if (intent == Intent.LEGACY || !channel && !ownsInput() && ticks >= CHANNEL_GRACE_TICKS) return false;
        useHeld = true;
        if (pending == 0) intent = Intent.MANUAL;
        return true;
    }

    void resume() {
        if (pending == 0) {
            intent = Intent.AUTO;
            ticks = 0;
        }
    }

    void cancel() {
        // 应答和超时都只结束请求，按键须等 released() 才能再次触发。
        pending = 0;
        if (intent != Intent.LEGACY) intent = Intent.IDLE;
    }

    boolean needsChannel() { return intent == Intent.AUTO || intent == Intent.MANUAL; }

    boolean channelMissing() { return intent == Intent.MANUAL && ticks >= CHANNEL_GRACE_TICKS; }

    int tick(boolean channel, long now) {
        if (ticks < CHANNEL_GRACE_TICKS) ticks++;
        if (!needsChannel() || ticks < SLOT_SYNC_TICKS || !channel) return 0;
        intent = Intent.IDLE;
        if (++sequence == 0) sequence++;
        deadline = now + TIMEOUT;
        pending = sequence;
        return pending;
    }

    boolean expired(long now) { return pending != 0 && now >= deadline; }

    void timeout() {
        cancel();
        if (!supported) intent = Intent.LEGACY;
    }

    boolean acknowledge(int id, long now) {
        if (pending == 0 || pending != id || expired(now)) return false;
        supported = true;
        cancel();
        return true;
    }
}
