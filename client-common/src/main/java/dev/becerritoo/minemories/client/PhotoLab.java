package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.PhotoProfile;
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
            var profile = PhotoProfile.fromToken(source.cameraCaptureToken());
            if (source.plane() != null) source.plane().apply(image, profile);
            return image;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    static BufferedImage proof(PhotoData source) {
        BufferedImage image = decode(source);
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
        BufferedImage image = decode(source);
        profile.developCapture(image);
        try (var bytes = new ByteArrayOutputStream()) {
            if (!ImageIO.write(image, "png", bytes)) throw new IOException("PNG no disponible");
            return new PhotoData(bytes.toByteArray(), image.getWidth(), image.getHeight(),
                    source.capturedAtEpochMillis(), source.cameraCaptureToken());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
