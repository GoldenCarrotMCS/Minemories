package dev.becerritoo.minemories.common;

/** 各叶片数、半径的离散光圈。水平弦包含两端，奇数叶片不强制左右对称。 */
record Aperture(int[] left, int[] right, int area) {
    private static final Aperture[] SIX = apertures(6), SEVEN = apertures(7), NINE = apertures(9);

    private static Aperture[] apertures(int blades) {
        var shapes = new Aperture[Optics.MAX_BLUR_RADIUS + 1];
        double sector = 2 * Math.PI / blades;
        for (int r = 1; r < shapes.length; r++) {
            int[] left = new int[2 * r + 1], right = new int[2 * r + 1];
            int area = 0;
            for (int y = -r; y <= r; y++) {
                left[y + r] = r + 1;
                right[y + r] = -r - 1;
                for (int x = -r; x <= r; x++) {
                    double angle = Math.abs(Math.atan2(y, x)) % sector;
                    double edge = r * Math.cos(sector / 2) / Math.cos(angle - sector / 2);
                    if (Math.hypot(x, y) > edge + .5) continue;
                    left[y + r] = Math.min(left[y + r], x);
                    right[y + r] = x;
                }
                area += Math.max(0, right[y + r] - left[y + r] + 1);
            }
            shapes[r] = new Aperture(left, right, area);
        }
        return shapes;
    }

    static Aperture[] forBlades(int blades) {
        return switch (blades) { case 7 -> SEVEN; case 9 -> NINE; default -> SIX; };
    }
}
