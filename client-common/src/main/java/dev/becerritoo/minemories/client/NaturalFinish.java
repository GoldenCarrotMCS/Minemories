package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Optics;
import dev.becerritoo.minemories.common.PhotoProfile;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** 只处理相机成片的显示 RGB。按行滚动读取未修改的亮度，额外空间随宽度增长。 */
final class NaturalFinish {
    private NaturalFinish() { }

    private static int luma(int rgb) {
        return (54 * (rgb >> 16 & 255) + 183 * (rgb >> 8 & 255) + 19 * (rgb & 255) + 128) >> 8;
    }

    private static int percentile(int[] counts, int rank) {
        for (int i = 0; i < counts.length; i++) if ((rank -= counts[i]) < 0) return i;
        return 255;
    }

    // 忽略极少数灯光与黑点。低反差场景略展宽中间调，暗场提阴影，不拉伸黑白端点。
    private static int[] curve(Rows image, int w, int h) {
        int[] counts = new int[256], offset = new int[256];
        int n = 0;
        int dx = Math.max(1, w / 192), dy = Math.max(1, h / 128);
        int[] row = new int[w];
        for (int y = 0, i = 0; y < h; y += dy, i++) {
            image.read(Math.min(h - 1, y + i * 7 % dy), row);
            for (int x = i * 11 % dx; x < w; x += dx) {
                counts[luma(row[x])]++;
                n++;
            }
        }
        int low = percentile(counts, n / 50), high = percentile(counts, n - 1 - n / 50);
        int median = percentile(counts, n / 2);
        double contrast = .06 + .20 * Math.clamp((210 - (high - low)) / 140.0, 0, 1);
        double dark = Math.clamp((112 - median) / 88.0, 0, 1);
        double lift = dark * 15;
        double pivot = Math.clamp(median, 80, 152);
        for (int i = 1; i < 255; i++) {
            double t = i / 255.0;
            double bell = 4 * t * (1 - t);
            double tone = (i - pivot) * contrast;
            if (tone < 0) tone *= 1 - dark;
            offset[i] = (int) Math.round(bell * (tone + lift * (1 - t)));
        }
        return offset;
    }

    private interface Rows {
        void read(int y, int[] row);
        void write(int y, int[] row);
    }

    // 默认自然档已经在原生缓冲中完成多帧合成。不再解码一张全尺寸 PNG。
    static void applyRgba(ByteBuffer pixels, int w, int h) {
        var rgba = pixels.duplicate().order(ByteOrder.BIG_ENDIAN).asIntBuffer();
        apply(new Rows() {
            public void read(int y, int[] row) {
                rgba.get(y * w, row, 0, w);
                for (int x = 0; x < w; x++) row[x] = Integer.rotateRight(row[x], 8);
            }
            public void write(int y, int[] row) {
                for (int x = 0; x < w; x++) row[x] = Integer.rotateLeft(row[x], 8);
                rgba.put(y * w, row, 0, w);
            }
        }, w, h, PhotoProfile.CLEAR);
    }

    static void apply(BufferedImage image, PhotoProfile profile) {
        int w = image.getWidth(), h = image.getHeight();
        apply(new Rows() {
            public void read(int y, int[] row) { image.getRGB(0, y, w, 1, row, 0, w); }
            public void write(int y, int[] row) { image.setRGB(0, y, w, 1, row, 0, w); }
        }, w, h, profile);
    }

    private static void apply(Rows image, int w, int h, PhotoProfile profile) {
        boolean auto = profile.lens() == PhotoProfile.Lens.CLEAR && profile.optics().mode() == Optics.Mode.AUTO;
        int[] offset = auto ? curve(image, w, h) : new int[256];
        int threshold = 2 + (int) Math.ceil(profile.sensorNoise()) + 3 * profile.grain();
        int[] top = new int[w], middle = new int[w], bottom = new int[w];
        int[] row = new int[w], next = new int[w];
        image.read(0, row);
        for (int x = 0; x < w; x++) middle[x] = top[x] = luma(row[x]);
        for (int y = 0; y < h; y++) {
            if (y + 1 < h) {
                image.read(y + 1, next);
                for (int x = 0; x < w; x++) bottom[x] = luma(next[x]);
            } else System.arraycopy(middle, 0, bottom, 0, w);
            for (int x = 0; x < w; x++) {
                int left = middle[Math.max(0, x - 1)], right = middle[Math.min(w - 1, x + 1)];
                int value = middle[x];
                int detail = 4 * value - left - right - top[x] - bottom[x];
                // 仅增强已有过渡。限制在邻域亮度范围内，抑制高 ISO 噪声与方块轮廓光晕。
                int amount = Math.min(10, Math.max(0, Math.abs(detail) - 4 * threshold + 3) / 7);
                int change = 0;
                if (amount > 0) {
                    int lo = Math.min(Math.min(left, right), Math.min(top[x], bottom[x]));
                    int hi = Math.max(Math.max(left, right), Math.max(top[x], bottom[x]));
                    change = detail > 0 ? Math.clamp(hi - value, 0, amount) : Math.clamp(lo - value, -amount, 0);
                }
                int rgb = row[x], r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255;
                int low = Math.min(r, Math.min(g, b)), high = Math.max(r, Math.max(g, b));
                int delta = Math.clamp(offset[value] + change, -low, 255 - high);
                // 仅为低饱和中间色增加少量色度，三通道共用增益，保留灰阶与已饱和的灯光。
                int gain = auto ? Math.clamp((180 - (high - low)) / 8, 0, 18) : 0;
                gain = Math.min(gain, 256 * Math.min(low + delta, 255 - high - delta) / Math.max(1, high - low));
                r += delta + (((r - value) * gain + 128) >> 8);
                g += delta + (((g - value) * gain + 128) >> 8);
                b += delta + (((b - value) * gain + 128) >> 8);
                row[x] = (rgb & 0xff000000) | (r << 16) | (g << 8) | b;
            }
            image.write(y, row);
            int[] used = row;
            row = next;
            next = used;
            used = top;
            top = middle;
            middle = bottom;
            bottom = used;
        }
    }
}
