package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Protocol.RearAction;
import dev.becerritoo.minemories.common.Protocol.RearHint;

/** 每个背屏只允许一个器材或快门请求在途。旧 Paper 不发送 READY，仍按旧流程退出。 */
final class RearRequest {
    private boolean supported;
    private RearAction pending;
    private long started;

    boolean busy() { return pending != null; }
    boolean shooting() { return pending == RearAction.SHOOT; }
    boolean expired(long now) { return busy() && now - started >= 4_000_000_000L; }

    boolean await(RearAction action, long now) {
        if (!supported) return false;
        pending = action;
        started = now;
        return true;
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
