package dev.becerritoo.minemories.client;

/** 解码任务可能乱序完成。只统计同档同帧率的连续窗口，降档后忽略在途的高档样本。 */
final class DecodeBudget {
    private volatile int ceiling = 720;
    private int height, fps, samples, fast;
    private long total;

    int ceiling() { return ceiling; }

    synchronized void sample(int actual, int rate, long nanos) {
        if (actual > ceiling || nanos < 0) return;
        if (height != actual || fps != rate) {
            height = actual;
            fps = rate;
            samples = fast = 0;
            total = 0;
        }
        long frame = 1_000_000_000L / fps;
        total += Math.min(nanos, frame * 2);
        if (++samples < 8) return;
        long mean = total / samples;
        total = samples = 0;
        if (mean >= frame * 9 / 10 && height > 180) {
            ceiling = height / 2;
            fast = 0;
        } else if (height == ceiling && ceiling < 720 && mean <= frame / 3) {
            fast += 8;
            if (fast >= 3 * fps) {
                ceiling *= 2;
                fast = 0;
            }
        } else fast = 0;
    }
}
