package dev.becerritoo.minemories.client;

/** 固定 1920×1080 容器内的对称遮幅。取景和编码按相同的整数行数计算。 */
enum CinemaFrame {
    WIDE("16:9", 0), FLAT("1.85", 20), SCOPE("2.39", 138);

    final String title;
    final int rows;

    CinemaFrame(String title, int rows) {
        this.title = title;
        this.rows = rows;
    }

    CinemaFrame next() { return values()[(ordinal() + 1) % values().length]; }
    int inset(int height) { return Math.round(height * (rows / (float) MjpegAvi.HEIGHT)); }
    boolean visible(double v) {
        double edge = rows / (double) MjpegAvi.HEIGHT;
        return v >= edge && v <= 1 - edge;
    }
}
