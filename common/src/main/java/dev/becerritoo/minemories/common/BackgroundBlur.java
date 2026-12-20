package dev.becerritoo.minemories.common;

/** 大半径背景按整个光圈做线性平均。仅缓存当前光圈覆盖的行，始终从未散焦的输入取色。 */
final class BackgroundBlur {
    private static final int REACH = Optics.MAX_BLUR_RADIUS;
    private static final int BLOCK = 8;
    private final Optics.Raster image;
    private final double[] depth;
    private final int width, height;
    private final double focus;
    private final Aperture[] shapes;
    private final Row[] rows;
    private int count, red, green, blue;

    BackgroundBlur(Optics.Raster image, double[] depth, int width, int height, double focus, int blades) {
        this.image = image;
        this.depth = depth;
        this.width = width;
        this.height = height;
        this.focus = focus;
        shapes = Aperture.forBlades(blades);
        rows = new Row[Math.min(height, 2 * REACH + 1)];
    }

    void apply(int x, int y, double distance, int radius) {
        count = red = green = blue = 0;
        // |z - distance| <= .18 z，与小半径滤波的屈光度约束相同。
        double low = distance / 1.18, high = distance / .82;
        var shape = shapes[radius];
        for (int sy = Math.max(0, y - radius); sy <= Math.min(height - 1, y + radius); sy++) {
            // 反查可覆盖当前像素的源点，避免奇数叶片的光斑在前、后景左右翻转。
            int line = y - sy + radius;
            int left = Math.max(0, x - shape.right()[line]);
            int end = Math.min(width, x - shape.left()[line] + 1);
            if (left >= end) continue;
            int slot = sy % rows.length;
            Row row = rows[slot];
            if (row == null) rows[slot] = row = new Row();
            if (row.y != sy) row.load(sy);
            row.gather(x / BLOCK, left, end, low, high);
        }
        if (count > 0) {
            double unit = 1.0 / count;
            image.write(y * width + x, image.encode(red * unit), image.encode(green * unit), image.encode(blue * unit));
        }
    }

    private final class Row {
        int y = -1;
        final int[] prefix = new int[4 * (width + 1)];
        final int blocks = (width + BLOCK - 1) / BLOCK;
        final double[] min = new double[blocks], max = new double[blocks];
        final double[] wideMin = new double[blocks], wideMax = new double[blocks];

        void load(int sy) {
            y = sy;
            int n = 0, r = 0, g = 0, b = 0;
            for (int block = 0; block < blocks; block++) {
                double nearest = Double.POSITIVE_INFINITY, farthest = 0;
                int end = Math.min(width, (block + 1) * BLOCK);
                for (int x = block * BLOCK; x < end; x++) {
                    int i = sy * width + x, j = 4 * (x + 1);
                    double z = depth[i];
                    // 焦平面及更近的主体、天空和无效深度既不贡献颜色，也不进入分母。
                    if (z > focus && Double.isFinite(z)) {
                        nearest = Math.min(nearest, z);
                        farthest = Math.max(farthest, z);
                        n++;
                        r += image.linear(i, 0); g += image.linear(i, 1); b += image.linear(i, 2);
                    }
                    prefix[j] = n; prefix[j + 1] = r; prefix[j + 2] = g; prefix[j + 3] = b;
                }
                min[block] = nearest;
                max[block] = farthest;
            }
            // 以每个 8 像素块为中心，包住该块内任何光圈的最大水平跨度。
            int reach = (REACH + BLOCK - 1) / BLOCK;
            for (int block = 0; block < blocks; block++) {
                double nearest = Double.POSITIVE_INFINITY, farthest = 0;
                for (int k = Math.max(0, block - reach); k <= Math.min(blocks - 1, block + reach); k++) {
                    nearest = Math.min(nearest, min[k]);
                    farthest = Math.max(farthest, max[k]);
                }
                wideMin[block] = nearest;
                wideMax[block] = farthest;
            }
        }

        void gather(int block, int left, int end, double low, double high) {
            if (wideMin[block] > high || wideMax[block] < low) return;
            if (wideMin[block] >= low && wideMax[block] <= high) {
                add(left, end);
                return;
            }
            // 深度不连续时细分，只有仍跨界的块需要逐像素检查。
            while (left < end) {
                int k = left / BLOCK, stop = Math.min(end, (k + 1) * BLOCK);
                if (min[k] >= low && max[k] <= high) add(left, stop);
                else if (min[k] <= high && max[k] >= low) {
                    for (int x = left; x < stop; x++) {
                        double z = depth[y * width + x];
                        if (z >= low && z <= high) add(x, x + 1);
                    }
                }
                left = stop;
            }
        }

        void add(int left, int end) {
            int a = left * 4, b = end * 4;
            count += prefix[b] - prefix[a];
            red += prefix[b + 1] - prefix[a + 1];
            green += prefix[b + 2] - prefix[a + 2];
            blue += prefix[b + 3] - prefix[a + 3];
        }
    }
}
