package dev.becerritoo.minemories.paper;

/** 基岩/触屏互通时，用连续两次点击替代不稳定的使用键松开事件。 */
final class MobileCameraPolicy {
    static final long MIN_SECOND_TAP_MILLIS = 250L;
    static final long MAX_AIM_MILLIS = 60_000L;

    private MobileCameraPolicy() {
    }

    static boolean shouldShootOnSecondTap(long now, long startedAt, boolean sneaking, boolean activeItem) {
        long elapsed = now - startedAt;
        return !sneaking && !activeItem && elapsed >= MIN_SECOND_TAP_MILLIS && elapsed <= MAX_AIM_MILLIS;
    }
}
