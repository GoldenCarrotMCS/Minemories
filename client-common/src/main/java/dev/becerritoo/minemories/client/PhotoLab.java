package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.PhotoProfile;
import dev.becerritoo.minemories.common.LinearRgb;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import javax.imageio.ImageIO;

/** 预览只使用缩略图，确认时从未修改的底片重新生成全分辨率照片。 */
final class PhotoLab {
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
    record Proof(BufferedImage original, BufferedImage focused, LinearRgb linear, double correction) {
        BufferedImage render(PhotoProfile profile) {
            if (linear != null) return profile.developLinear(linear, correction);
            var copy = new BufferedImage(focused.getWidth(), focused.getHeight(), BufferedImage.TYPE_INT_RGB);
            copy.setData(focused.getRaster());
            profile.developCapture(copy, correction);
            return copy;
        }
    }

    static Proof proof(PhotoData source) {
        var profile = source.profile();
        var raw = linear(source);
        if (raw != null) {
            double scale = Math.min(1, Math.min(480.0 / raw.width(), 320.0 / raw.height()));
            int w = Math.max(1, (int) (raw.width() * scale)), h = Math.max(1, (int) (raw.height() * scale));
            double correction = profile.settings().correction(raw, source.shot().u(), source.shot().v());
            var small = raw.reduce(w, h);
            var original = PhotoProfile.CLEAR.developLinear(small, 0);
            var optical = optics(source, raw, profile);
            return new Proof(original, null, optical == raw ? small : optical.reduce(w, h), correction);
        }
        var image = decode(source);
        var original = thumbnail(image);
        double correction = prepare(source, image, profile);
        return new Proof(original, source.plane() == null ? original : thumbnail(image), null, correction);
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
        double correction = profile.settings().correction(image, source.shot().u(), source.shot().v());
        if (source.plane() != null && image.getWidth() >= 5 && image.getHeight() >= 5) {
            var field = source.plane().field(image.getWidth(), image.getHeight());
            profile.optics().focus(image, field, profile.settings(), source.shot().u(), source.shot().v());
        }
        return correction;
    }

    private static BufferedImage thumbnail(BufferedImage image) {
        double scale = Math.min(1, Math.min(480.0 / image.getWidth(), 320.0 / image.getHeight()));
        BufferedImage proof = new BufferedImage(Math.max(1, (int) (image.getWidth() * scale)),
                Math.max(1, (int) (image.getHeight() * scale)), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = proof.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(image, 0, 0, proof.getWidth(), proof.getHeight(), null);
        } finally {
            g.dispose();
        }
        return proof;
    }

    static PhotoData develop(PhotoData source, PhotoProfile profile) {
        if (profile.equals(PhotoProfile.CLEAR)) return source;
        var raw = linear(source);
        BufferedImage image;
        if (raw == null) {
            image = decode(source);
            double correction = prepare(source, image, profile);
            profile.developCapture(image, correction);
        } else {
            double correction = profile.settings().correction(raw, source.shot().u(), source.shot().v());
            image = profile.developLinear(optics(source, raw, profile), correction);
        }
        try (var bytes = new ByteArrayOutputStream()) {
            if (!ImageIO.write(image, "png", bytes)) throw new IOException("PNG no disponible");
            return new PhotoData(bytes.toByteArray(), image.getWidth(), image.getHeight(),
                    source.capturedAtEpochMillis(), source.cameraCaptureToken(), null, source.exposure());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
