package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.WallPhoto;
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
import java.util.regex.Pattern;

/** 由服务端管理的摄影底库。资源以稳定照片 ID 命名，写入采用临时文件和幂等清单。 */
final class PhotoAssetStore implements AutoCloseable {
    private static final int[] SIZES = {128, 512, 1024};
    private static final Pattern MANIFEST = Pattern.compile(
            "[{]\"photoId\":\"([0-9a-f-]{36})\",\"sha256\":\"([0-9a-f]{64})\","
            + "\"width\":([1-9][0-9]{0,3}),\"height\":([1-9][0-9]{0,3}),\"revision\":\"([0-9a-f]{16})\"[}]");
    private final Path root;

    PhotoAssetStore(Path dataFolder) {
        root = dataFolder.resolve("photos");
    }

    /** 菜单和张贴只取小清单，不在服务器主线程解码原片或等待缩略图写入。 */
    WallSize.Source wallSource(UUID id) {
        Path directory = root.resolve(id.toString());
        Path manifest = directory.resolve("manifest.json");
        if (!Files.isRegularFile(manifest) || !Files.isRegularFile(directory.resolve("original.jpg"))) return null;
        try (var input = Files.newInputStream(manifest)) {
            var match = MANIFEST.matcher(new String(input.readNBytes(1025), StandardCharsets.UTF_8));
            if (!match.matches() || !match.group(1).equals(id.toString()) || !match.group(2).startsWith(match.group(5)))
                return null;
            return new WallSize.Source(Integer.parseInt(match.group(3)), Integer.parseInt(match.group(4)));
        } catch (IOException | IllegalArgumentException invalid) { return null; }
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

    record WallImage(long revision, byte[] jpeg) {
        static final WallImage UNAVAILABLE = new WallImage(0, new byte[0]);
    }

    /** 仅提供墙面实际展示的中心裁切，不把裁切范围外的私人画面发给旁观者。 */
    WallImage wallImage(WallPhoto.Tag tag, int limit, long knownRevision) throws IOException {
        if (limit < 128 || limit > tag.limit()) return WallImage.UNAVAILABLE;
        byte[] bytes;
        long revision;
        synchronized (this) {
            Path directory = root.resolve(tag.photo().toString());
            Path manifest = directory.resolve("manifest.json"), original = directory.resolve("original.jpg");
            if (!Files.isRegularFile(manifest) || Files.size(manifest) > 1024 || !Files.isRegularFile(original)
                    || Files.size(original) > WallPhoto.MAX_BYTES) return WallImage.UNAVAILABLE;
            bytes = Files.readAllBytes(original);
            String digest = sha256(bytes);
            String json = Files.readString(manifest);
            if (!json.startsWith("{\"photoId\":\"" + tag.photo() + "\",\"sha256\":\"" + digest + "\",")
                    || !json.endsWith("\"revision\":\"" + digest.substring(0, 16) + "\"}")) return WallImage.UNAVAILABLE;
            revision = Long.parseUnsignedLong(digest, 0, 16, 16);
            if (revision == 0) revision = 1;
        }
        if (knownRevision == revision) return new WallImage(revision, new byte[0]);
        var source = WallPhoto.decode(bytes, 1920);
        int w = source.getWidth(), h = source.getHeight();
        int cw = Math.min(w, Math.max(1, h * tag.width() / tag.height()));
        int ch = Math.min(h, Math.max(1, w * tag.height() / tag.width()));
        if (cw == w && ch == h && Math.max(w, h) <= limit) return new WallImage(revision, bytes);
        var crop = source.getSubimage((w - cw) / 2, (h - ch) / 2, cw, ch);
        int[] dimensions = fit(cw, ch, limit);
        var scaled = resize(crop, dimensions[0], dimensions[1]);
        byte[] jpeg = ImageSanitizer.encodeForTarget(scaled, 0.93f, WallPhoto.MAX_BYTES);
        return jpeg == null ? WallImage.UNAVAILABLE : new WallImage(revision, jpeg);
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
