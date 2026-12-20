package dev.becerritoo.minemories.paper;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.logging.Logger;

/** 由服务端管理的摄影底库。资源以稳定照片 ID 命名，写入采用临时文件和幂等清单。 */
final class PhotoAssetStore implements AutoCloseable {
    private static final int[] SIZES = {128, 512, 1024};
    private final Path root;

    PhotoAssetStore(Path dataFolder) {
        root = dataFolder.resolve("photos");
    }

    /** 相机已结算。只有高清副本可降级，格式校验与相纸交付仍由上传流程处理。 */
    boolean tryPersist(UUID photoId, ImageSanitizer.SanitizedImage image, Logger logger) {
        try {
            persist(photoId, image);
            return true;
        } catch (IOException | RuntimeException error) {
            logger.warning("高清照片归档失败，继续基础交付：" + photoId + " (" + error.getMessage() + ")");
            return false;
        }
    }

    synchronized AssetManifest persist(UUID photoId, ImageSanitizer.SanitizedImage image) throws IOException {
        if (photoId == null || image == null || image.bytes().length == 0) throw new IOException("摄影底库输入为空");
        String digest = sha256(image.bytes());
        Path directory = root.resolve(photoId.toString());
        Files.createDirectories(directory);
        Path manifest = directory.resolve("manifest.json");
        if (complete(directory, manifest, digest, image.bytes().length))
            return new AssetManifest(photoId, digest, image.width(), image.height());
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(image.bytes()));
        if (decoded == null) throw new IOException("无法解码已清洗的摄影底片");
        // 清单是整组资源的完成标志。修订中断时不能让旧清单指向新旧混合文件。
        Files.deleteIfExists(manifest);
        writeAtomically(directory.resolve("original.jpg"), image.bytes());
        for (int size : SIZES) {
            int[] dimensions = fit(decoded.getWidth(), decoded.getHeight(), size);
            BufferedImage thumbnail = resize(decoded, dimensions[0], dimensions[1]);
            try (var output = new java.io.ByteArrayOutputStream()) {
                if (!ImageIO.write(thumbnail, "jpg", output)) throw new IOException("JPEG 编码不可用");
                writeAtomically(directory.resolve(size + ".jpg"), output.toByteArray());
            } finally { thumbnail.flush(); }
        }
        String json = "{\"photoId\":\"" + photoId + "\",\"sha256\":\"" + digest
                + "\",\"width\":" + decoded.getWidth() + ",\"height\":" + decoded.getHeight()
                + ",\"revision\":\"" + digest.substring(0, 16) + "\"}";
        writeAtomically(manifest, json.getBytes(StandardCharsets.UTF_8));
        return new AssetManifest(photoId, digest, decoded.getWidth(), decoded.getHeight());
    }

    private static boolean complete(Path directory, Path manifest, String digest, int originalBytes) throws IOException {
        Path original = directory.resolve("original.jpg");
        if (!Files.isRegularFile(manifest) || !Files.isRegularFile(original) || Files.size(original) != originalBytes
                || !Files.readString(manifest).contains("\"sha256\":\"" + digest + "\"")) return false;
        for (int size : SIZES) {
            Path thumbnail = directory.resolve(size + ".jpg");
            if (!Files.isRegularFile(thumbnail) || Files.size(thumbnail) == 0) return false;
        }
        return true;
    }

    private static int[] fit(int width, int height, int limit) {
        if (width <= limit && height <= limit) return new int[]{width, height};
        double scale = Math.min(limit / (double) width, limit / (double) height);
        return new int[]{Math.max(1, (int) Math.round(width * scale)), Math.max(1, (int) Math.round(height * scale))};
    }

    private static BufferedImage resize(BufferedImage source, int width, int height) {
        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = result.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally { graphics.dispose(); }
        return result;
    }

    private static void writeAtomically(Path target, byte[] bytes) throws IOException {
        Path temporary = target.resolveSibling(target.getFileName() + ".tmp-" + UUID.randomUUID());
        try {
            Files.write(temporary, bytes);
            try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) { Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary); }
    }

    private static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    @Override public void close() { }
    record AssetManifest(UUID photoId, String sha256, int width, int height) { }
}
