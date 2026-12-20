package dev.becerritoo.minemories.common;

import java.util.Arrays;

/** 同表面散焦之后，只在失焦前景和可见后层之间按光圈覆盖率合成。 */
final class ForegroundBlur {
    private ForegroundBlur() { }

    // 与 Optics 的采样环同向。记录每条水平弦的左右端点，奇数叶片不强制左右对称。
    private record Aperture(int[] left, int[] right, int area) { }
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

    static void compose(Optics.Raster image, int w, int h, double[] depth, double limit,
                        double focus, double scale, int radius, int blades) {
        var shapes = switch (blades) { case 7 -> SEVEN; case 9 -> NINE; default -> SIX; };
        // 只保留弥散圈可达的前景行。每个源点累加可见后层的像素数与 RGB 和。
        var rows = new NearRow[Math.min(h, 2 * radius + 1)];
        // 记录各列最近一次出现后层的行号，加载源行时排除整个光圈都落在前景内的点。
        int[] lastBack = new int[w], columns = new int[w + 1];
        Arrays.fill(lastBack, -h - radius);
        int scanned = 0;
        int[] prefix = new int[4 * (w + 1)];
        double[] spread = new double[prefix.length];
        for (int y = -radius; y < h + radius; y++) {
            int enter = y + radius, leave = y - radius;
            if (enter < h) {
                while (scanned < h && scanned <= enter + radius) {
                    for (int x = 0; x < w; x++) {
                        double z = depth[scanned * w + x];
                        if (z >= limit && Double.isFinite(z)) lastBack[x] = scanned;
                    }
                    scanned++;
                }
                for (int x = 0; x < w; x++)
                    columns[x + 1] = columns[x] + (lastBack[x] >= enter - radius ? 1 : 0);
                int slot = enter % rows.length;
                if (rows[slot] == null) rows[slot] = new NearRow(w);
                rows[slot].load(depth, enter * w, limit, focus, scale, columns);
            }
            if (y >= 0 && y < h && background(image, y * w, w, depth, limit, prefix)) {
                Arrays.fill(spread, 0);
                for (int sy = Math.max(0, leave); sy <= Math.min(h - 1, enter); sy++) {
                    rows[sy % rows.length].exchange(image, sy * w, y - sy, shapes, prefix, spread);
                }
                double a = 0, r = 0, g = 0, b = 0;
                for (int x = 0; x < w; x++) {
                    int j = 4 * x;
                    a += spread[j]; r += spread[j + 1]; g += spread[j + 2]; b += spread[j + 3];
                    if (a > 1e-9 && prefix[j + 4] > prefix[j]) blend(image, y * w + x, a, r, g, b, Math.min(1, a));
                }
            }
            if (leave >= 0) rows[leave % rows.length].finish(image, leave * w, shapes);
        }
    }

    // 用已经过同表面散焦的后层填补前景边缘，不把原始锐利的远景灯点重新引入成片。
    private static boolean background(Optics.Raster image, int base, int w, double[] depth, double limit, int[] prefix) {
        int count = 0, r = 0, g = 0, b = 0;
        for (int x = 0; x < w; x++) {
            int i = base + x, j = 4 * (x + 1);
            if (depth[i] >= limit && Double.isFinite(depth[i])) {
                count++;
                r += image.developed(i, 0); g += image.developed(i, 1); b += image.developed(i, 2);
            }
            prefix[j] = count; prefix[j + 1] = r; prefix[j + 2] = g; prefix[j + 3] = b;
        }
        return count > 0;
    }

    private static final class NearRow {
        final int[] xs, radii, sums;
        int size;

        NearRow(int width) {
            xs = new int[width]; radii = new int[width]; sums = new int[4 * width];
        }

        void load(double[] depth, int base, double limit, double focus, double scale, int[] columns) {
            size = 0;
            for (int x = 0; x < xs.length; x++) {
                double z = depth[base + x];
                if (!(z > 0 && z < limit)) continue;
                int radius = (int) Math.round(Optics.scaledRadius(z, focus, scale));
                if (radius == 0 || columns[Math.min(xs.length, x + radius + 1)] == columns[Math.max(0, x - radius)])
                    continue;
                xs[size] = x;
                radii[size++] = radius;
            }
            Arrays.fill(sums, 0, size * 4, 0);
        }

        void exchange(Optics.Raster image, int base, int dy, Aperture[] shapes, int[] prefix, double[] spread) {
            for (int n = 0; n < size; n++) {
                int radius = radii[n];
                if (Math.abs(dy) > radius) continue;
                var shape = shapes[radius];
                int x = xs[n], line = radius + dy;
                int start = 4 * Math.max(0, x + shape.left[line]);
                int end = 4 * Math.min(xs.length, x + shape.right[line] + 1);
                if (end <= start || prefix[end] == prefix[start]) continue;
                // 一条弦只查两次前缀和；反向用差分把前景能量均摊给弦上的后层像素。
                for (int c = 0; c < 4; c++) {
                    sums[4 * n + c] += prefix[end + c] - prefix[start + c];
                    double value = (c == 0 ? 1 : image.foreground(base + x, c - 1)) / (double) shape.area;
                    spread[start + c] += value;
                    spread[end + c] -= value;
                }
            }
        }

        void finish(Optics.Raster image, int base, Aperture[] shapes) {
            for (int n = 0; n < size; n++) {
                int j = 4 * n, count = sums[j];
                if (count > 0) blend(image, base + xs[n], count, sums[j + 1], sums[j + 2], sums[j + 3],
                        (double) count / shapes[radii[n]].area);
            }
        }
    }

    private static void blend(Optics.Raster image, int i, double weight, double r, double g, double b, double alpha) {
        double keep = 1 - alpha, added = alpha / weight;
        image.write(i, image.encode(image.developed(i, 0) * keep + r * added),
                image.encode(image.developed(i, 1) * keep + g * added),
                image.encode(image.developed(i, 2) * keep + b * added));
    }
}
