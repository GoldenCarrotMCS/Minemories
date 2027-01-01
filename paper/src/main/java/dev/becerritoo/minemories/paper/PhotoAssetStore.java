package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.WallPhoto;
import dev.becerritoo.minemories.common.MapPaletteCodec;
import dev.becerritoo.minemories.common.PhotoResize;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Rectangle;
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
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/** 由服务端管理的摄影底库。资源以稳定照片 ID 命名，写入采用临时文件和幂等清单。 */
final class PhotoAssetStore implements AutoCloseable {
    private static final int[] SIZES = {128, 512, 1024};
    private static final int MAX_CACHE_ENTRIES = 1024;
    private static final Pattern MANIFEST = Pattern.compile(
            "[{]\"photoId\":\"([0-9a-f-]{36})\",\"sha256\":\"([0-9a-f]{64})\","
            + "\"width\":([1-9][0-9]{0,3}),\"height\":([1-9][0-9]{0,3}),\"revision\":\"([0-9a-f]{16})\"[}]");
    private final Path root;
    private final LinkedHashMap<ImageKey, WallImage> images = new LinkedHashMap<>(32, 0.75f, true);
    private final int cacheLimit;
    private long cacheBytes;
    private boolean closed;

    PhotoAssetStore(Path dataFolder) {
        this(dataFolder, 16 * 1024 * 1024);
    }

    PhotoAssetStore(Path dataFolder, int cacheLimit) {
        this.cacheLimit = cacheLimit;
        root = dataFolder.resolve("photos");
    }

    /** 菜单和张贴只取小清单，不在服务器主线程解码原片或等待缩略图写入。 */
    WallSize.Source wallSource(UUID id) {
        var manifest = manifest(id);
        return manifest == null ? null : new WallSize.Source(manifest.width(), manifest.height());
    }

    private AssetManifest manifest(UUID id) {
        Path directory = root.resolve(id.toString());
        Path manifest = directory.resolve("manifest.json");
        if (!Files.isRegularFile(manifest) || !Files.isRegularFile(directory.resolve("original.jpg"))) return null;
        try (var input = Files.newInputStream(manifest)) {
            var match = MANIFEST.matcher(new String(input.readNBytes(1025), StandardCharsets.UTF_8));
            if (!match.matches() || !match.group(1).equals(id.toString()) || !match.group(2).startsWith(match.group(5)))
                return null;
            int width = Integer.parseInt(match.group(3)), height = Integer.parseInt(match.group(4));
            if (width > 8192 || height > 8192 || (long) width * height > 33_554_432L) return null;
            return new AssetManifest(id, match.group(2), width, height);
        } catch (IOException | IllegalArgumentException invalid) { return null; }
    }

    /** 代拍在后台保存已冲洗、未加相纸边框的原尺寸画面，不从地图色板反推。 */
    boolean tryPersistRender(UUID photoId, BufferedImage frame, Logger logger) {
        try {
            byte[] bytes = ImageSanitizer.encodeForTarget(frame, 0.95f, WallPhoto.MAX_BYTES);
            if (bytes == null) throw new IOException("代拍图像超限");
            persist(photoId, new ImageSanitizer.SanitizedImage(bytes, frame.getWidth(), frame.getHeight(), "image/jpeg", "jpg"));
            return true;
        } catch (IOException | RuntimeException error) {
            logger.warning("代拍真彩归档失败，继续基础交付：" + photoId + " (" + error.getMessage() + ")");
            return false;
        }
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
            BufferedImage thumbnail = PhotoResize.rgb(decoded, dimensions[0], dimensions[1]);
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

    private record Original(byte[] bytes, AssetManifest manifest, long revision) {
        Rectangle center(int x, int y) {
            return PhotoResize.centerCrop(manifest.width(), manifest.height(), x, y);
        }

        // 仅在底库中允许大原片。先复核 JPEG 头，再按授权区域限量解码。
        BufferedImage read(Rectangle crop) throws IOException {
            var reader = ImageIO.getImageReadersByFormatName("JPEG").next();
            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                reader.setInput(input, true, true);
                if (reader.getWidth(0) != manifest.width() || reader.getHeight(0) != manifest.height())
                    throw new IOException("原片与清单尺寸不符");
                var param = reader.getDefaultReadParam();
                param.setSourceRegion(crop);
                int step = Math.ceilDiv(Math.max(crop.width, crop.height), 3840);
                param.setSourceSubsampling(step, step, 0, 0);
                return reader.read(0, param);
            } finally { reader.dispose(); }
        }
    }

    // 即使命中展示图也复核原片内容，等长替换和时间戳不变都不能跳过校验。
    private synchronized Original original(UUID id) throws IOException {
        var size = manifest(id);
        if (size == null) return null;
        Path directory = root.resolve(id.toString());
        Path file = directory.resolve("original.jpg");
        if (Files.size(file) > WallPhoto.ARCHIVE_BYTES) return null;
        byte[] bytes = Files.readAllBytes(file);
        String digest = sha256(bytes);
        if (!size.sha256().equals(digest)) return null;
        long revision = Long.parseUnsignedLong(digest, 0, 16, 16);
        return new Original(bytes, size, revision == 0 ? 1 : revision);
    }

    BufferedImage exhibit(CameraStore.Exhibit photo) throws IOException {
        var source = original(photo.id());
        if (source == null) throw new IOException("缺少展览原片");
        var crop = photo.full() ? new Rectangle(source.manifest.width(), source.manifest.height())
                : source.center(MapPaletteCodec.PHOTO_WIDTH, MapPaletteCodec.PHOTO_HEIGHT);
        return source.read(crop);
    }

    private synchronized WallImage cached(ImageKey key) {
        return images.get(key);
    }

    // 解码、缩放和编码均在锁外完成。只共享最终输出，按 JPEG 字节数和条目数双重限额。
    private synchronized WallImage cache(ImageKey key, WallImage image) {
        int bytes = image.jpeg().length;
        if (closed || bytes == 0 || bytes > cacheLimit) return image;
        WallImage previous = images.putIfAbsent(key, image);
        if (previous != null) return previous;
        cacheBytes += bytes;
        while (cacheBytes > cacheLimit || images.size() > MAX_CACHE_ENTRIES) {
            cacheBytes -= images.pollFirstEntry().getValue().jpeg().length;
        }
        return image;
    }

    /** 仅提供墙面实际展示的中心裁切，不把裁切范围外的私人画面发给旁观者。 */
    WallImage wallImage(WallPhoto.Tag tag, int limit, long knownRevision) throws IOException {
        if (limit < 128 || limit > tag.limit()) return WallImage.UNAVAILABLE;
        var source = original(tag.photo());
        if (source == null) return WallImage.UNAVAILABLE;
        if (knownRevision == source.revision) return new WallImage(source.revision, new byte[0]);
        var crop = source.center(tag.width(), tag.height());
        if (source.bytes.length <= WallPhoto.MAX_BYTES && crop.width == source.manifest.width() && crop.height == source.manifest.height()
                && Math.max(crop.width, crop.height) <= limit && Math.min(crop.width, crop.height) <= 1080)
            return new WallImage(source.revision, source.bytes);
        var key = new WallKey(source.manifest, tag.width(), tag.height(), limit);
        WallImage cached = cached(key);
        if (cached != null) return cached;
        var region = source.read(crop);
        int[] dimensions = fit(crop.width, crop.height, limit);
        return cache(key, encode(source.revision, PhotoResize.rgb(region, dimensions[0], dimensions[1])));
    }

    WallImage wallTile(WallPhoto.Tag tag, WallPhoto.Tile request) throws IOException {
        if (!request.wall().equals(tag.wall())) return WallImage.UNAVAILABLE;
        var source = original(tag.photo());
        if (source == null) return WallImage.UNAVAILABLE;
        var crop = source.center(tag.width(), tag.height());
        if (Math.max(crop.width, crop.height) <= tag.limit() || Math.min(crop.width, crop.height) < WallPhoto.GRID)
            return WallImage.UNAVAILABLE;
        if (source.revision == request.knownRevision()) return new WallImage(source.revision, new byte[0]);
        var key = new TileKey(source.manifest, tag.width(), tag.height(), request.index());
        var hit = cached(key);
        if (hit != null) return hit;
        var region = request.region(crop);
        int[] size = fit(region.width, region.height, WallPhoto.TILE_EDGE);
        return cache(key, encode(source.revision, PhotoResize.rgb(source.read(region), size[0], size[1])));
    }

    /** 地图编号、拼块坐标均来自登记记录。单张保留相纸，拼块只发送属于该格的正方形区域。 */
    WallImage printImage(CameraStore.PrintRecord print, long knownRevision) throws IOException {
        int n = print.gridSize(), x = print.tileX(), y = print.tileY();
        if (n < 1 || n > 4 || x < 0 || y < 0 || x >= n || y >= n) return WallImage.UNAVAILABLE;
        var source = original(print.photoId());
        if (source == null) return WallImage.UNAVAILABLE;
        long revision = source.revision ^ ((long) (n * 16 + y * 4 + x) << 48);
        if (revision == 0) revision = 1;
        if (knownRevision == revision) return new WallImage(revision, new byte[0]);
        var key = new PrintKey(source.manifest, n, x, y);
        WallImage cached = cached(key);
        if (cached != null) return cached;
        if (n == 1) {
            var crop = source.center(MapPaletteCodec.PHOTO_WIDTH, MapPaletteCodec.PHOTO_HEIGHT);
            int scale = Math.min(WallPhoto.PrintRequest.EDGE / MapPaletteCodec.MAP_SIZE,
                    Math.min(crop.width / MapPaletteCodec.PHOTO_WIDTH, crop.height / MapPaletteCodec.PHOTO_HEIGHT));
            if (scale < 2) return WallImage.UNAVAILABLE;
            var image = PhotoResize.rgb(source.read(crop), MapPaletteCodec.PHOTO_WIDTH * scale,
                    MapPaletteCodec.PHOTO_HEIGHT * scale);
            return cache(key, encode(revision, PhotoResize.instax(image, scale)));
        }
        var square = source.center(1, 1);
        int side = square.width / n;
        if (side <= 128) return WallImage.UNAVAILABLE;
        int offset = (square.width - side * n) / 2;
        var crop = new Rectangle(square.x + offset + x * side, square.y + offset + y * side, side, side);
        int edge = Math.min(side, WallPhoto.PrintRequest.EDGE);
        return cache(key, encode(revision, PhotoResize.rgb(source.read(crop), edge, edge)));
    }

    private static WallImage encode(long revision, BufferedImage image) throws IOException {
        byte[] jpeg = ImageSanitizer.encodeForTarget(image, 0.95f, WallPhoto.MAX_BYTES);
        if (jpeg == null && Math.max(image.getWidth(), image.getHeight()) > 1024) {
            // 高细节墙照即使降质也超限时，仍提供中档真彩，避免退回 64 像素文字预览。
            int[] size = fit(image.getWidth(), image.getHeight(), 1024);
            jpeg = ImageSanitizer.encodeForTarget(PhotoResize.rgb(image, size[0], size[1]), 0.95f, WallPhoto.MAX_BYTES);
        }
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

    @Override public synchronized void close() {
        closed = true;
        images.clear();
        cacheBytes = 0;
    }

    private sealed interface ImageKey { }
    private record TileKey(AssetManifest source, int width, int height, int index) implements ImageKey { }
    private record WallKey(AssetManifest source, int width, int height, int limit) implements ImageKey { }
    private record PrintKey(AssetManifest source, int grid, int x, int y) implements ImageKey { }
    record AssetManifest(UUID photoId, String sha256, int width, int height) { }
}
