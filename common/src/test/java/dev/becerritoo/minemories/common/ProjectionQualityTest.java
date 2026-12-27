package dev.becerritoo.minemories.common;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 同一 720p 参照下的短序列，计入二次编码。共享运行器耗时仅作观察。 */
class ProjectionQualityTest {
    private static final int N = 12;

    private static BufferedImage scene(int motion, int frame) {
        var image = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 720; y++) for (int x = 0; x < 1280; x++) {
            int u = x + (motion == 2 ? 37 * frame : 0);
            int block = (u / 48 * 31 + y / 48 * 17) & 127;
            int detail = ((u / 6 * 13 ^ y / 6 * 9) & 31) + (u % 48 == 0 ? 45 : 0);
            int color = y < 215 ? 0x72abd8 : (block + detail + 25) * 0x010101 + 0x001800;
            if (y > 235 && y < 380 && u % 140 < 2) color = 0xffffff;
            if (motion == 1 && x >= 80 + frame * 9 && x < 136 + frame * 9 && y >= 411 && y < 520)
                color = 0xcc7711;
            image.setRGB(x, y, color);
        }
        return image;
    }

    private static long error(BufferedImage source, BufferedImage decoded) {
        long sum = 0;
        for (int y = 0; y < 720; y++) for (int x = 0; x < 1280; x++) {
            int a = source.getRGB(x, y), b = decoded.getRGB(x, y);
            for (int shift = 0; shift < 24; shift += 8) {
                int d = ((a >> shift) & 255) - ((b >> shift) & 255);
                sum += d * d;
            }
        }
        return sum;
    }

    private static String measure(WideFrame format, int motion) throws IOException {
        BufferedImage previous = null, base = null;
        byte[] clean = null;
        long upload = 0, disk = 12, playback = 0, nanos = 0, squared = 0;
        for (int i = 0; i < N; i++) {
            var source = scene(motion, i);
            var current = format.height == 720 ? source : PhotoResize.rgb(source, 640, 360);
            var part = format.encode(previous, current);
            previous = current;
            if (part != null) {
                upload += wire(part);
                base = format.apply(base, part);
                clean = format.jpeg(base);
            } else if (i == 1) upload += 22;
            assertNotNull(clean);
            assertTrue(clean.length <= format.limit);
            disk += clean.length + 4;
            playback += wire(clean);
            if (i == 0) {
                var reference = format.read(clean);
                assertArrayEquals(reference.getRGB(0, 0, format.width, format.height, null, 0, format.width),
                        format.pixels(clean));
            }
            long start = System.nanoTime();
            int[] pixels = format.pixels(clean);
            nanos += System.nanoTime() - start;
            assertEquals(format.width * format.height, pixels.length);
            var view = new BufferedImage(format.width, format.height, BufferedImage.TYPE_INT_RGB);
            view.setRGB(0, 0, format.width, format.height, pixels, 0, format.width);
            squared += error(source, format.height == 720 ? view : PhotoResize.rgb(view, 1280, 720));
        }
        double psnr = 10 * Math.log10(255.0 * 255 * N * 1280 * 720 * 3 / squared);
        assertTrue(Double.isFinite(psnr) && psnr > 20);
        return String.format(Locale.ROOT, "%d\t%d\t%d\t%.2f\t%.1f", upload, disk, playback, psnr, nanos / 1e6 / N);
    }

    private static int wire(byte[] frame) { return frame.length + 20 * Math.ceilDiv(frame.length, Video.BYTES); }

    @Test void compareStaticLocalAndPan() throws Exception {
        var report = new StringBuilder("scene\theight\tKiB\tup_B\ttrack_B\tplay_B\tPSNR_dB\tdecode_ms\n");
        for (int motion = 0; motion < 3; motion++) {
            for (var format : new WideFrame[]{WideFrame.WIDE, new WideFrame(1280, 720, Video.BYTES), WideFrame.HD}) {
                report.append(new String[]{"still","local","pan"}[motion]).append('\t')
                        .append(format.height).append('\t').append(format.limit / 1024).append('\t');
                try { report.append(measure(format, motion)); }
                catch (IOException failure) {
                    if (format == WideFrame.WIDE || format == WideFrame.HD) throw failure;
                    report.append("unavailable");
                }
                report.append('\n');
            }
        }
        var output = Files.createDirectories(Path.of("build", "verification"));
        Files.writeString(output.resolve("quality.tsv"), report);
    }
}
