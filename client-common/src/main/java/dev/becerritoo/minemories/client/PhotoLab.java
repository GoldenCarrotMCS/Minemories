package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.PhotoProfile;
import dev.becerritoo.minemories.common.FilmProcess;
import dev.becerritoo.minemories.common.LinearRgb;
import dev.becerritoo.minemories.common.PhotoResize;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import javax.imageio.ImageIO;

/** 预览只使用缩略图，确认时从未修改的底片重新生成全分辨率照片。 */
final class PhotoLab {
    private static double proofScale(int width, int height) {
        return Math.min(1, 1280.0 / Math.max(width, height));
    }

    private PhotoLab() { }

    private static BufferedImage decode(PhotoData source) {
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(source.pngBytes()));
            if (image == null) throw new IOException("PNG inválido");
            return image;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** A 保留未虚化原片，B 以同一原片的测光值处理；每次调参都从干净副本开始。 */
    record Proof(BufferedImage original, BufferedImage focused, LinearRgb linear, double correction, byte[] samples) {
        BufferedImage render(PhotoProfile profile) {
            return render(profile, FilmProcess.NORMAL);
        }

        BufferedImage render(PhotoProfile profile, FilmProcess process) {
            if (linear != null) return profile.developLinear(linear, correction, process, samples);
            var copy = new BufferedImage(focused.getWidth(), focused.getHeight(), BufferedImage.TYPE_INT_RGB);
            copy.setData(focused.getRaster());
            profile.developOpticalImage(copy, correction, process);
            return copy;
        }

        // 三条试印都取同一中心区域，以便在相同位置比较阴影与高光。
        BufferedImage strip(PhotoProfile profile) {
            int w = original.getWidth(), h = original.getHeight();
            var strip = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            var g = strip.createGraphics();
            try {
                for (var process : FilmProcess.values()) {
                    int x = process.ordinal() * w / 3, end = (process.ordinal() + 1) * w / 3;
                    int start = (w - (end - x)) / 2;
                    var image = render(profile, process);
                    g.drawImage(image, x, 0, end, h, start, 0, start + end - x, h, null);
                }
            } finally { g.dispose(); }
            return strip;
        }
    }

    static Proof proof(PhotoData source) {
        var profile = source.profile();
        var raw = linear(source);
        if (raw != null) {
            double scale = proofScale(raw.width(), raw.height());
            int w = Math.max(1, (int) (raw.width() * scale)), h = Math.max(1, (int) (raw.height() * scale));
            double correction = source.shot().aeLock() != null ? source.shot().aeLock()
                : profile.settings().correction(raw, source.shot().u(), source.shot().v());
            var small = raw.reduce(w, h);
            var original = PhotoProfile.CLEAR.developLinear(small, 0);
            var optical = optics(source, raw, profile);
            return new Proof(original, null, optical == raw ? small : optical.reduce(w, h), correction,
                    profile.optics().sampleCounts(source.exposure().samples(), raw.width(), raw.height(), w, h));
        }
        var image = decode(source);
        var original = thumbnail(image);
        double correction = prepare(source, image, profile);
        boolean motion = source.exposure() != null && source.shot().drive() == Shot.Drive.SINGLE
                && dev.becerritoo.minemories.common.CameraMotion.radius(profile.optics(),
                Math.max(image.getWidth(), image.getHeight()), false) > 0;
        boolean optical = source.plane() != null || motion || profile.optics().mm() != 35;
        return new Proof(original, optical ? thumbnail(image) : original, null, correction, null);
    }

    private static LinearRgb linear(PhotoData source) {
        return source.exposure() == null ? null : source.exposure().negative(source.width(), source.height());
    }

    private static LinearRgb optics(PhotoData source, LinearRgb raw, PhotoProfile profile) {
        var focused = raw;
        if (source.plane() != null && raw.width() >= 5 && raw.height() >= 5) {
            focused = profile.optics().focus(raw, source.plane().field(raw.width(), raw.height()), profile.settings(),
                    source.shot().u(), source.shot().v());
        }
        return profile.optics().applyLensEffects(focused);
    }

    // 单帧保留原始 PNG 路径。曝光在景深、畸变前测量。
    private static double prepare(PhotoData source, BufferedImage image, PhotoProfile profile) {
        double correction = source.shot().aeLock() != null ? source.shot().aeLock()
                : profile.settings().correction(image, source.shot().u(), source.shot().v());
        if (source.plane() != null && image.getWidth() >= 5 && image.getHeight() >= 5) {
            var field = source.plane().field(image.getWidth(), image.getHeight());
            profile.optics().focus(image, field, profile.settings(), source.shot().u(), source.shot().v());
        }
        if (source.exposure() != null && source.shot().drive() == Shot.Drive.SINGLE)
            dev.becerritoo.minemories.common.CameraMotion.handHeld(image, profile.optics(), false);
        profile.optics().applyLensEffects(image);
        return correction;
    }

    private static BufferedImage thumbnail(BufferedImage image) {
        double scale = proofScale(image.getWidth(), image.getHeight());
        return PhotoResize.rgb(image, Math.max(1, (int) (image.getWidth() * scale)),
                Math.max(1, (int) (image.getHeight() * scale)));
    }

    /** 暗房手动转正时，原始 PNG、线性 RGB、深度和选焦点一起旋转，取消仍能返回旧片。 */
    static PhotoData rotate180(PhotoData source) {
        var image = decode(source);
        int w = image.getWidth(), h = image.getHeight();
        int[] top = new int[w], bottom = new int[w];
        for (int y = 0; y < (h + 1) / 2; y++) {
            image.getRGB(0, y, w, 1, top, 0, w);
            image.getRGB(0, h - 1 - y, w, 1, bottom, 0, w);
            for (int x = 0; x < w; x++) {
                int pixel = top[x];
                top[x] = bottom[w - 1 - x];
                bottom[w - 1 - x] = pixel;
            }
            image.setRGB(0, y, w, 1, top, 0, w);
            image.setRGB(0, h - 1 - y, w, 1, bottom, 0, w);
        }
        var data = source.exposure();
        if (data != null) {
            var s = data.shot();
            var shot = new Shot(s.format(), s.scale(), s.drive(), 1 - s.u(), 1 - s.v(), s.lock(), s.aeLock());
            short[] raw = data.linear(), rotated = null;
            if (raw != null) {
                rotated = new short[raw.length];
                for (int i = 0; i < raw.length; i += 3) System.arraycopy(raw, i, rotated, raw.length - 3 - i, 3);
            }
            byte[] counts = data.samples(), reversed = null;
            if (counts != null) {
                reversed = new byte[counts.length];
                for (int i = 0; i < counts.length; i++) reversed[counts.length - 1 - i] = counts[i];
            }
            data = new Exposure.Result(shot, data.frames(), data.millis(), rotated, data.white(), reversed);
        }
        var plane = source.plane();
        DepthPlane rotatedPlane = plane == null ? null : (width, height) -> {
            var field = plane.field(width, height);
            CaptureOrientation.ROTATE_180.correct(field, width, height);
            return field;
        };
        return encode(image, source, rotatedPlane, data, source.process());
    }

    static PhotoData develop(PhotoData source, PhotoProfile profile) {
        return develop(source, profile, FilmProcess.NORMAL);
    }

    static PhotoData develop(PhotoData source, PhotoProfile profile, FilmProcess process) {
        return render(source, profile, process, false);
    }

    static PhotoData capture(PhotoData source, boolean enhance) {
        if (!source.cameraCapture()) return source;
        return render(source, source.profile(), FilmProcess.NORMAL, enhance);
    }

    private static PhotoData render(PhotoData source, PhotoProfile profile, FilmProcess process, boolean enhance) {
        if (!enhance && profile.equals(PhotoProfile.CLEAR)) return source;
        process = process.forStock(profile.stock());
        var raw = linear(source);
        BufferedImage image;
        if (raw == null) {
            image = decode(source);
            double correction = prepare(source, image, profile);
            profile.developOpticalImage(image, correction, process);
        } else {
            double correction = source.shot().aeLock() != null ? source.shot().aeLock()
                : profile.settings().correction(raw, source.shot().u(), source.shot().v());
            int w = raw.width(), h = raw.height();
            image = profile.developLinear(optics(source, raw, profile), correction, process,
                    profile.optics().sampleCounts(source.exposure().samples(), w, h, w, h));
        }
        if (enhance) NaturalFinish.apply(image, profile);
        return encode(image, source, null, source.exposure(), process);
    }

    private static PhotoData encode(BufferedImage image, PhotoData source, DepthPlane plane, Exposure.Result data, FilmProcess process) {
        try (var bytes = new ByteArrayOutputStream()) {
            if (!ImageIO.write(image, "png", bytes)) throw new IOException("PNG no disponible");
            return new PhotoData(bytes.toByteArray(), image.getWidth(), image.getHeight(),
                    source.capturedAtEpochMillis(), source.cameraCaptureToken(), plane, data, process);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
