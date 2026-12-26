package dev.becerritoo.minemories.client;

/** 在长焦与灵敏度换算后分配转角。保留拖动总量，按实际帧间隔衰减。 */
final class TurnSmoother {
    static final double DEGREES = .15;
    private static final double RESPONSE_NS = 65_000_000;
    private double x, y;
    private long last;

    boolean pending() { return x != 0 || y != 0; }
    void reset() { x = y = 0; }

    void add(RearLayout.Turn input, double pitch, long now) {
        if (!pending()) last = now;
        x += input.horizontal();
        y = Math.clamp(y + input.vertical(), (-90 - pitch) / DEGREES, (90 - pitch) / DEGREES);
    }

    RearLayout.Turn step(double pitch, long now) {
        y = Math.clamp(y, (-90 - pitch) / DEGREES, (90 - pitch) / DEGREES);
        double fraction = -Math.expm1(-Math.max(0L, now - last) / RESPONSE_NS);
        last = now;
        if (Math.max(Math.abs(x), Math.abs(y)) * (1 - fraction) < .002) fraction = 1;
        double dx = x * fraction, dy = y * fraction;
        x -= dx;
        y -= dy;
        return new RearLayout.Turn(dx, dy);
    }
}
