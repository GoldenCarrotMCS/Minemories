package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.FilmStock;

import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.common.MapPaletteCodec;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;

/** 在主线程接收和重组分片，异步处理图片，再回到主线程交付地图和结果。 */
final class MinecraftUploadService implements AutoCloseable {
    private final MinemoriesPlugin plugin;
    private final Settings settings;
    private final TicketService tickets;
    private final UploadRateLimiter rateLimiter;
    private final DiscordDelivery discord;
    private final PhotoAssetStore assets;
    /** 从接收首包到主线程交付结束期间占用的并发名额。 */
    private final Semaphore activeSlots;
    private final Map<UUID, IncomingUpload> incoming = new HashMap<>();
    private volatile boolean closed;

    MinecraftUploadService(MinemoriesPlugin plugin, Settings settings, TicketService tickets,
                           UploadRateLimiter rateLimiter, DiscordDelivery discord, PhotoAssetStore assets) {
        this.plugin = plugin;
        this.settings = settings;
        this.tickets = tickets;
        this.rateLimiter = rateLimiter;
        this.discord = discord;
        this.assets = assets;
        this.activeSlots = new Semaphore(settings.maxConcurrentUploads());
    }

    void handle(Player player, byte[] payload) {
        if (closed) {
            return;
        }
        int opcode;
        try {
            opcode = Protocol.opcode(payload);
        } catch (Protocol.ProtocolException ignored) {
            return;
        }
        switch (opcode) {
            case Protocol.UPLOAD_BEGIN -> begin(player, payload);
            case Protocol.UPLOAD_CHUNK -> chunk(player, payload);
            default -> {
            }
        }
    }

    private void begin(Player player, byte[] payload) {
        Protocol.UploadBegin begin;
        try {
            begin = Protocol.decodeUploadBegin(payload);
        } catch (Protocol.ProtocolException exception) {
            return;
        }
        if (incoming.containsKey(player.getUniqueId())) {
            sendResult(player, begin.requestId(), false, "上一张照片仍在传输。");
            return;
        }

        Optional<TicketService.PhotoTicket> consumed = tickets.consume(begin.token());
        if (consumed.isEmpty() || !consumed.get().playerId().equals(player.getUniqueId())) {
            sendResult(player, begin.requestId(), false, "拍摄授权无效或已过期。");
            return;
        }
        TicketService.PhotoTicket ticket = consumed.get();
        if (!plugin.isPlayerOnline(ticket.playerId()) || plugin.isBanned(ticket.playerId())
                || !Access.photoUpload(player, ticket.capture() != null, ticket.publishToDiscord())
                || settings.requireAuthMe() && !plugin.isAuthenticated(player)) {
            sendResult(player, begin.requestId(), false, "当前账号无发布权限。");
            return;
        }
        byte[] instaxPixels = begin.instaxPixels();
        int muralBytes = begin.muralBytes();
        boolean cameraCapture = ticket.capture() != null;
        if ((!cameraCapture && instaxPixels.length != 0)
                || (!cameraCapture && muralBytes != 0)
                || (cameraCapture && settings.serverRendererGiveMap()
                && (!MapPaletteCodec.valid(instaxPixels)
                || muralBytes != MapPaletteCodec.MURAL_PIXEL_COUNT))) {
            sendResult(player, begin.requestId(), false, "相纸图像数据无效。");
            return;
        }

        long transferBytes = (long) begin.totalBytes() + muralBytes;
        int expectedChunks = (int) ((transferBytes + Protocol.CHUNK_BYTES - 1L)
                / Protocol.CHUNK_BYTES);
        if (begin.totalBytes() < 1 || begin.totalBytes() > settings.uploadBytes(cameraCapture)
                || transferBytes > settings.uploadBytes(cameraCapture) + (long) MapPaletteCodec.MURAL_PIXEL_COUNT
                || begin.chunkCount() < 1 || begin.chunkCount() != expectedChunks) {
            sendResult(player, begin.requestId(), false, "照片大小不符合要求。");
            return;
        }
        String caption = begin.caption() == null ? "" : begin.caption().strip();
        if (caption.codePointCount(0, caption.length()) > settings.maxCaptionCharacters()) {
            sendResult(player, begin.requestId(), false, "照片说明过长。");
            return;
        }
        if (!activeSlots.tryAcquire()) {
            sendResult(player, begin.requestId(), false, "服务器繁忙，请稍后重试。");
            return;
        }
        UploadRateLimiter.Result permission = rateLimiter.acquire(ticket.playerId(), ticket.bypassCooldown(),
                settings.cooldownSeconds(), settings.globalUploadsPerMinute());
        if (!permission.allowed()) {
            activeSlots.release();
            sendResult(player, begin.requestId(), false, permission.reason());
            return;
        }

        UUID photoId = null;
        FilmStock stock = FilmStock.INSTANT;
        if (cameraCapture) {
            var capture = ticket.capture();
            try {
                var shot = plugin.cameras().reserveDirect(player, capture.cameraId(), capture.cameraRevision());
                if (shot.isEmpty()) {
                    activeSlots.release();
                    sendResult(player, begin.requestId(), false, "传输前相机已更换。");
                    return;
                }
                photoId = shot.get().photoId();
                stock = shot.get().stock();
            } catch (RuntimeException error) {
                activeSlots.release();
                plugin.getLogger().warning("No se pudo reservar la fotografía: " + error.getMessage());
                sendResult(player, begin.requestId(), false, "无法验证相机。");
                return;
            }
        }
        IncomingUpload upload = new IncomingUpload(begin.requestId(), ticket, photoId, stock, caption,
                begin.includeCoordinates() && settings.allowCoordinates(), begin.totalBytes(), begin.chunkCount(),
                instaxPixels, muralBytes);
        incoming.put(player.getUniqueId(), upload);
        long timeoutTicks = Math.max(400L, settings.ticketLifetimeSeconds() * 20L);
        Bukkit.getScheduler().runTaskLater(plugin, () -> timeout(player.getUniqueId(), upload), timeoutTicks);
    }

    private void chunk(Player player, byte[] payload) {
        IncomingUpload upload = incoming.get(player.getUniqueId());
        if (upload == null) {
            return;
        }
        Protocol.UploadChunk chunk;
        try {
            chunk = Protocol.decodeUploadChunk(payload);
        } catch (Protocol.ProtocolException exception) {
            abort(player, upload, "收到无效的图像数据。");
            return;
        }
        if (chunk.requestId() != upload.requestId || !upload.append(chunk.index(), chunk.data())) {
            abort(player, upload, "照片传输顺序异常，请重试。");
            return;
        }
        String progress = upload.progress(System.nanoTime());
        if (progress != null) player.sendActionBar(net.kyori.adventure.text.Component.text(progress));
        if (upload.complete()) {
            incoming.remove(player.getUniqueId(), upload);
            if (!Access.photoUpload(player, upload.ticket.capture() != null, upload.ticket.publishToDiscord())
                    || plugin.isBanned(player.getUniqueId()) || settings.requireAuthMe() && !plugin.isAuthenticated(player)) {
                sendResult(player, upload.requestId, false, "上传授权已失效。");
                return;
            }
            process(upload);
        }
    }

    private void process(IncomingUpload upload) {
        CameraService cameras = plugin.cameras();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            boolean print = upload.photoId != null && settings.serverRendererGiveMap();
            boolean publish = upload.ticket.publishToDiscord();
            boolean archiveFailed;
            DiscordDelivery.Result result;
            try {
                ImageSanitizer.SanitizedImage image = ImageSanitizer.sanitize(
                        upload.imageBytes(), "image/jpeg", settings, upload.ticket.capture() != null);
                if (closed) return;
                archiveFailed = upload.photoId != null && !assets.tryPersist(upload.photoId, image, plugin.getLogger());
                if (closed) return;
                if (print) {
                    byte[] mural = upload.muralPixels();
                    if (MapPaletteCodec.validMural(mural)) cameras.saveMural(upload.photoId, mural);
                }
                if (closed) return;
                result = publish ? discord.send(settings, upload.ticket, image, upload.caption, upload.includeCoordinates)
                        : new DiscordDelivery.Result(true, "");
                if (publish && result.success()) {
                    plugin.getLogger().info("Fotografía de " + upload.ticket.playerName()
                            + " publicada: recibidos " + humanBytes(upload.imageBytes)
                            + ", enviados " + humanBytes(image.bytes().length)
                            + " mediante " + discord.description() + ".");
                }
            } catch (IOException | RuntimeException error) {
                plugin.getLogger().warning("No se pudo procesar una fotografía: " + error.getMessage());
                if (!closed && plugin.isEnabled()) {
                    Bukkit.getScheduler().runTask(plugin, () -> {
                        activeSlots.release();
                        if (!closed) sendResult(upload.ticket.playerId(), upload.requestId, false,
                                "照片处理失败。");
                    });
                }
                return;
            }
            complete(upload, cameras, print, result, archiveFailed);
        });
    }

    private void complete(IncomingUpload upload, CameraService cameras, boolean print, DiscordDelivery.Result result,
                          boolean archiveFailed) {
        if (closed || !plugin.isEnabled()) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            try {
                if (closed || !plugin.isEnabled()) return;
                var ticket = upload.ticket;
                boolean delivered = false;
                if (print) {
                    var at = ticket.location();
                    var world = Bukkit.getWorld(at.world());
                    delivered = world != null && cameras.deliverPrint(Bukkit.getPlayer(ticket.playerId()),
                            new org.bukkit.Location(world, at.x() + 0.5, at.y() + 0.5, at.z() + 0.5),
                            upload.photoId, upload.instaxPixels, ticket.playerName(), upload.caption, upload.stock, ticket.capture().info());
                }
                DeliveryResult status = DeliveryResult.of(print, delivered, ticket.publishToDiscord(), result, upload.stock);
                if (upload.photoId != null && (delivered || ticket.publishToDiscord() && result.success()
                        || !print && !ticket.publishToDiscord() && !archiveFailed)) {
                    cameras.commissions.delivered(ticket.playerId(), upload.photoId, ticket.capture().info());
                }
                String message = archiveFailed ? status.message() + " 高清副本未保存。" : status.message();
                sendResult(ticket.playerId(), upload.requestId, status.success(), message);
            } finally {
                activeSlots.release();
            }
        });
    }

    private void timeout(UUID playerId, IncomingUpload expected) {
        if (incoming.remove(playerId, expected)) {
            activeSlots.release();
            sendResult(playerId, expected.requestId, false, "照片传输超时。");
        }
    }

    private void abort(Player player, IncomingUpload upload, String reason) {
        if (incoming.remove(player.getUniqueId(), upload)) {
            activeSlots.release();
        }
        sendResult(player, upload.requestId, false, reason);
    }

    void invalidate(UUID playerId) {
        IncomingUpload removed = incoming.remove(playerId);
        if (removed != null) {
            activeSlots.release();
        }
    }

    int activeTransfers() {
        return settings.maxConcurrentUploads() - activeSlots.availablePermits();
    }

    private void sendResult(UUID playerId, long requestId, boolean success, String message) {
        Player player = Bukkit.getPlayer(playerId);
        if (player != null && player.isOnline()) {
            sendResult(player, requestId, success, message);
        }
    }

    private void sendResult(Player player, long requestId, boolean success, String message) {
        player.sendPluginMessage(plugin, Protocol.CHANNEL,
                Protocol.encodeUploadResult(new Protocol.UploadResult(requestId, success, message)));
    }

    private static String humanBytes(int bytes) {
        if (bytes >= 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1fM", bytes / (1024.0 * 1024.0));
        }
        return Math.max(1, Math.round(bytes / 1024.0f)) + "K";
    }

    @Override
    public void close() {
        closed = true;
        int abandoned = incoming.size();
        incoming.clear();
        if (abandoned > 0) {
            activeSlots.release(abandoned);
        }
    }

    /** 重组缓冲区依次存放 JPEG 和壁画像素，相纸数据由起始消息单独携带。 */
    private static final class IncomingUpload {
        private final long requestId;
        private final TicketService.PhotoTicket ticket;
        private final UUID photoId;
        private final FilmStock stock;
        private final String caption;
        private final boolean includeCoordinates;
        private final byte[] bytes;
        private final int chunkCount;
        private final byte[] instaxPixels;
        private final int imageBytes;
        private final int muralBytes;
        private int nextChunk;
        private int receivedBytes;
        private final long started = System.nanoTime();
        private long lastUpdate = started;

        private String progress(long now) {
            if (complete()) return lastUpdate == started ? null : "照片已收到 · 正在处理";
            if (now - lastUpdate < 500_000_000L) return null;
            lastUpdate = now;
            long seconds = Math.ceilDiv((now - started) * (bytes.length - receivedBytes),
                    receivedBytes * 1_000_000_000L);
            return "上传照片 " + (receivedBytes * 100 / bytes.length) + "% · 约 " + seconds + " 秒";
        }

        private IncomingUpload(long requestId, TicketService.PhotoTicket ticket, UUID photoId, FilmStock stock, String caption,
                               boolean includeCoordinates, int imageBytes, int chunkCount, byte[] instaxPixels,
                               int muralBytes) {
            this.requestId = requestId;
            this.ticket = ticket;
            this.photoId = photoId;
            this.stock = stock;
            this.caption = caption;
            this.includeCoordinates = includeCoordinates;
            this.bytes = new byte[imageBytes + muralBytes];
            this.chunkCount = chunkCount;
            this.instaxPixels = instaxPixels.clone();
            this.imageBytes = imageBytes;
            this.muralBytes = muralBytes;
        }

        private boolean append(int index, byte[] chunk) {
            int remaining = bytes.length - receivedBytes;
            int expectedLength = Math.min(Protocol.CHUNK_BYTES, remaining);
            if (index != nextChunk || index >= chunkCount || chunk.length != expectedLength) {
                return false;
            }
            System.arraycopy(chunk, 0, bytes, receivedBytes, chunk.length);
            receivedBytes += chunk.length;
            nextChunk++;
            return true;
        }

        private boolean complete() {
            return nextChunk == chunkCount && receivedBytes == bytes.length;
        }

        private byte[] imageBytes() {
            return java.util.Arrays.copyOf(bytes, imageBytes);
        }

        private byte[] muralPixels() {
            return muralBytes == 0 ? new byte[0]
                    : java.util.Arrays.copyOfRange(bytes, imageBytes, imageBytes + muralBytes);
        }
    }
}

