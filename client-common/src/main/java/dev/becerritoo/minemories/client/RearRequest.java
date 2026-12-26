package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Protocol.RearAction;
import dev.becerritoo.minemories.common.Protocol.RearHint;
import java.util.function.BooleanSupplier;

/** 每个背屏只允许一个器材或快门请求在途。旧 Paper 不发送 READY，仍按旧流程退出。 */
final class RearRequest {
    record Snapshot(Shot shot, ViewfinderMeter.Reference reference) { }

    private boolean supported;
    private RearAction pending;
    private long started;

    static RearAction shutterAction(int frames) { return frames > 0 ? RearAction.SHOOT : RearAction.PANEL; }

    boolean busy() { return pending != null; }
    boolean shooting() { return pending == RearAction.SHOOT; }
    boolean expired(long now) { return busy() && now - started >= 4_000_000_000L; }

    /** 先占用请求再发包，允许发送过程中收到确认。只有旧服发送成功才需要调用方立即关屏。 */
    boolean closeAfterSend(RearAction action, long now, BooleanSupplier send) {
        if (busy()) return false;
        pending = action;
        started = now;
        if (!send.getAsBoolean()) {
            pending = null;
            return false;
        }
        if (supported || !busy()) return false;
        pending = null;
        return true;
    }

    static boolean matchesTrigger(int session, String token) {
        return token.endsWith(".rear" + session);
    }

    boolean acceptTrigger(int session, String token, long now) {
        return !expired(now) && matchesTrigger(session, token) && accept(RearHint.SHOOTING);
    }

    boolean accept(RearHint hint) {
        if (hint == RearHint.READY) supported = true;
        if (hint == RearHint.SHOOTING && shooting()) {
            pending = null;
            return true;
        }
        if (hint == RearHint.SNEAK || hint == RearHint.UNAVAILABLE || hint == RearHint.EXPIRED) pending = null;
        return false;
    }
}
