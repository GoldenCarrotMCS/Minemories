package dev.becerritoo.minemories.client.net;

import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.client.ClientConfig;
import dev.becerritoo.minemories.client.CameraAimController;
import dev.becerritoo.minemories.client.WallPhotos;
import dev.becerritoo.minemories.client.CaptureManager;
import dev.becerritoo.minemories.client.ImageEncoder;
import dev.becerritoo.minemories.client.InstaxSettings;
import dev.becerritoo.minemories.client.MinemoriesClient;
import dev.becerritoo.minemories.client.PersonalWebhookClient;
import dev.becerritoo.minemories.client.PhotoData;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import dev.becerritoo.minemories.client.VideoClient;
import dev.becerritoo.minemories.common.Video;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** 串行调度照片，关联票据请求与分片传输，汇总服务器和各个人目的地的结果。 */
public final class NetworkBridge {
    private static final int PERSONAL_MAX_BYTES = 500 * 1024;
    private static final long MAX_QUEUED_SOURCE_BYTES = 64L * 1024L * 1024L;
    private static final long CHUNK_FALLBACK_INTERVAL_MILLIS = 100L;
    private static final System.Logger LOGGER = System.getLogger("Minemories");
    private static final AtomicLong REQUEST_IDS = new AtomicLong(System.nanoTime());
    /** 等待服务器授权的请求，键为 requestId，而非拍摄令牌。 */
    private static final Map<Long, QueuedUpload> PENDING = new ConcurrentHashMap<>();
    /** 保护当前任务、待发队列、分片进度和原图占用计数。 */
    private static final Object QUEUE_LOCK = new Object();
    private static final ArrayDeque<QueuedUpload> QUEUE = new ArrayDeque<>();
    private static QueuedUpload activeUpload;
    private static OutgoingTransfer outgoingTransfer;
    private static UploadPacer pacer = new UploadPacer(System.nanoTime());
    private static final Protocol.PhotoStream VIEW = new Protocol.PhotoStream();
    private static long retainedSourceBytes;
    private static long nextUploadAtMillis;
    private static boolean drainScheduled;

    private NetworkBridge() {
    }

    public static boolean serverAvailable() {
        try {
            return Minecraft.getInstance().getConnection() != null
                    && MinemoriesClient.platform().serverAvailable();
        } catch (RuntimeException exception) {
            LOGGER.log(System.Logger.Level.WARNING,
                    "无法发送快门请求。", exception);
            return false;
        }
    }

    public static boolean hasAvailableDestination() {
        ClientConfig config = MinemoriesClient.config();
        boolean server = serverAvailable();
        return config.usesServer(server)
                || (config.usesPersonal(server) && !config.enabledPersonalWebhooks().isEmpty());
    }

    public static boolean requestCameraShutter() {
        return cameraControl(Protocol.encodeCameraShutter());
    }

    public static boolean cameraControl(byte[] command) {
        if (!serverAvailable()) {
            return false;
        }
        try {
            MinemoriesClient.platform().sendToServer(command);
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    public static int requestUpload(PhotoData photo, String caption, boolean coordinates, UploadCallback callback) {
        return requestUpload(photo, caption, coordinates, null, false, callback);
    }

    public static int requestUpload(PhotoData photo, String caption, boolean coordinates,
                                    byte[] exactInstaxPixels, UploadCallback callback) {
        return requestUpload(photo, caption, coordinates, exactInstaxPixels, false, callback);
    }

    public static int requestCameraStore(PhotoData photo, String caption, boolean coordinates,
                                         UploadCallback callback) {
        return requestUpload(photo, caption, coordinates, null, true, callback);
    }

    public static int requestCameraStore(PhotoData photo, String caption, boolean coordinates,
                                         byte[] exactInstaxPixels, UploadCallback callback) {
        return requestUpload(photo, caption, coordinates, exactInstaxPixels, true, callback);
    }

    private static int requestUpload(PhotoData photo, String caption, boolean coordinates,
                                     byte[] exactInstaxPixels, boolean storeOnly, UploadCallback callback) {
        ClientConfig config = MinemoriesClient.config();
        boolean available = serverAvailable();
        boolean publishToServer = !storeOnly && config.usesServer(available);
        boolean sendServer = publishToServer || (photo.cameraCapture() && available);
        List<ClientConfig.PersonalWebhook> personal = !storeOnly && config.usesPersonal(available)
                ? config.enabledPersonalWebhooks() : List.of();
        if (!sendServer && personal.isEmpty()) {
            callback.complete(false, "尚未设置 Discord 发布目标。");
            return -1;
        }

        ImageEncoder.Limits personalLimits = new ImageEncoder.Limits(
                PERSONAL_MAX_BYTES,
                config.personalTargetFileBytes,
                config.maxUploadWidth,
                config.maxUploadHeight,
                config.jpegQuality
        );
        QueuedUpload upload = new QueuedUpload(photo.uploadCopy(), caption, coordinates, callback,
                sendServer, publishToServer, personal, personalLimits, config.personalCooldownSeconds,
                personalContext(caption, coordinates), config.instaxSettings(), exactInstaxPixels);
        int position;
        synchronized (QUEUE_LOCK) {
            int queuedPhotos = QUEUE.size() + (activeUpload == null ? 0 : 1);
            long newTotalBytes = retainedSourceBytes + photo.pngBytes().length;
            if (queuedPhotos >= config.maxQueuedPhotos || newTotalBytes > MAX_QUEUED_SOURCE_BYTES) {
                callback.complete(false, "照片队列已满，请稍后再试。");
                return -1;
            }
            QUEUE.addLast(upload);
            retainedSourceBytes = newTotalBytes;
            position = QUEUE.size() + (activeUpload == null ? 0 : 1);
            scheduleDrainLocked(0L);
        }
        callback.progress(position == 1
                ? "正在准备发布…"
                : "已加入队列，当前位置：" + position + "。");
        return position;
    }

    private static void drainQueue() {
        QueuedUpload upload;
        synchronized (QUEUE_LOCK) {
            drainScheduled = false;
            if (activeUpload != null || QUEUE.isEmpty()) {
                return;
            }
            long remaining = nextUploadAtMillis - System.currentTimeMillis();
            if (remaining > 0L) {
                QUEUE.peekFirst().callback.progress(
                        "请等待 " + ((remaining + 999L) / 1000L) + " 秒后发布…");
                scheduleDrainLocked(remaining);
                return;
            }
            upload = QUEUE.removeFirst();
            activeUpload = upload;
        }
        if (upload.sendServer) {
            requestTicket(upload);
        } else {
            prepareAndDispatch(upload, null);
        }
    }

    private static void requestTicket(QueuedUpload upload) {
        if (!serverAvailable()) {
            destinationComplete(upload, "服务器", false,
                    "服务器未启用摄影服务。", 0);
            if (!upload.personalDestinations.isEmpty()) {
                prepareAndDispatch(upload, null);
            }
            return;
        }
        long requestId = REQUEST_IDS.incrementAndGet();
        PENDING.put(requestId, upload);
        try {
            byte[] request = upload.photo.cameraCapture()
                    ? Protocol.encodeCameraRequest(requestId, upload.photo.cameraCaptureToken(), upload.publishToServer)
                    : Protocol.encodeRequest(requestId);
            MinemoriesClient.platform().sendToServer(request);
        } catch (RuntimeException exception) {
            LOGGER.log(System.Logger.Level.WARNING,
                    "无法申请照片发布授权。", exception);
            PENDING.remove(requestId);
            destinationComplete(upload, "服务器", false,
                    "无法连接服务器。", 0);
            if (!upload.personalDestinations.isEmpty()) {
                prepareAndDispatch(upload, null);
            }
            return;
        }
        CompletableFuture.delayedExecutor(12, TimeUnit.SECONDS).execute(() -> {
            QueuedUpload expired = PENDING.remove(requestId);
            if (expired != null) {
                Minecraft.getInstance().execute(() -> {
                    destinationComplete(expired, "服务器", false,
                            "服务器未响应。", 0);
                    if (!expired.personalDestinations.isEmpty()) {
                        prepareAndDispatch(expired, null);
                    }
                });
            }
        });
    }

    public static void receive(byte[] payload) {
        byte[] data = payload.clone();
        Minecraft.getInstance().execute(() -> handleResponse(data));
    }

    public static void endClientTick() {
        if (outgoingTransfer != null || !PENDING.isEmpty() || VideoClient.uploading()) {
            var probe = pacer.probe(System.nanoTime());
            if (probe != null) cameraControl(Video.signal(Video.PROBE, probe, 0));
        }
        // 相纸接收期限较短，先发照片。录像和定时回调只能消费剩余额度。
        sendChunks();
        var transfer = outgoingTransfer;
        VideoClient.tick(pacer, transfer != null && transfer.nextChunk < transfer.chunkCount);
    }

    public static void disconnected() {
        WallPhotos.invalidate();
        VideoClient.disconnect();
        pacer = new UploadPacer(System.nanoTime());
        VIEW.clear();
        CameraAimController.reset();
        CaptureManager.disconnect(Minecraft.getInstance());
        clearQueue("与服务器的连接已断开。");
    }

    private static void handleResponse(byte[] data) {
        int opcode;
        try {
            opcode = Protocol.opcode(data);
        } catch (Protocol.ProtocolException ignored) {
            return;
        }
        if (opcode == Video.SHARE) {
            try {
                var reply = Video.decode(data);
                pacer.sample(reply.id(), reply.value(), System.nanoTime());
            } catch (IllegalArgumentException ignored) { }
        } else if (opcode >= Video.HELLO && opcode <= Video.SELECT) {
            VideoClient.receive(data);
        } else if (opcode == Protocol.TICKET_RESPONSE) {
            handleTicketResponse(data);
        } else if (opcode == Protocol.UPLOAD_RESULT) {
            handleUploadResult(data);
        } else if (opcode == Protocol.REAR_NOTICE) {
            try {
                CameraAimController.receiveNotice(Protocol.decodeRearNotice(data));
            } catch (Protocol.ProtocolException ignored) { }
        } else if (opcode == Protocol.BODY_STATE) {
            try {
                CameraAimController.receiveBody(Protocol.decodeBody(data));
            } catch (Protocol.ProtocolException ignored) { }
        } else if (opcode == Protocol.REAR_STATE) {
            try {
                CameraAimController.receiveRear(Protocol.decodeRearState(data));
            } catch (Protocol.ProtocolException ignored) { }
        } else if ((opcode == Protocol.VIEWFINDER || opcode == Protocol.CAMERA_STATUS || opcode == Protocol.DIAL_STATE)
                && CameraAimController.rearOwnsInput(Minecraft.getInstance())) {
            return; // 旧举机响应不能覆盖背屏会话。
        } else if (opcode == Protocol.VIEWFINDER) {
            CameraAimController.setFocalLength(Protocol.viewfinderMm(data));
        } else if (opcode == Protocol.CAMERA_STATUS) {
            try {
                CameraAimController.setStatus(Protocol.decodeStatus(data));
            } catch (Protocol.ProtocolException ignored) {
                // 保留独立的旧版焦距读数。
            }
        } else if (opcode == Protocol.DIAL_STATE) {
            try {
                CameraAimController.setDialState(Protocol.decodeDialState(data));
            } catch (Protocol.ProtocolException ignored) {
                return;
            }
        } else if (opcode == Protocol.WALL_PART) {
            WallPhotos.receive(data);
        } else if (opcode == Protocol.PHOTO_STRIP) {
            byte[] pixels = VIEW.accept(data);
            var client = Minecraft.getInstance();
            if (pixels != null && client.player != null && client.gui.screen() == null) {
                client.gui.setScreen(new PhotoViewerScreen(VIEW.mapId(), pixels));
            }
        } else if (opcode == Protocol.CAMERA_TRIGGER) {
            handleCameraTrigger(data);
        } else if (opcode == Protocol.ALBUM_BEGIN || opcode == Protocol.ALBUM_CHUNK) {
            AlbumReceiver.receive(data);
        }
    }

    private static void handleCameraTrigger(byte[] data) {
        try {
            Protocol.CameraTrigger trigger = Protocol.decodeCameraTrigger(data);
            Minecraft client = Minecraft.getInstance();
            if (!CaptureManager.start(client, trigger.captureToken()) && client.player != null) {
                client.player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "§e请先关闭当前界面再拍照。"));
            }
        } catch (Protocol.ProtocolException ignored) {
        }
    }

    private static void handleTicketResponse(byte[] data) {
        Protocol.TicketResponse response;
        try {
            response = Protocol.decodeResponse(data);
        } catch (Protocol.ProtocolException ignored) {
            return;
        }
        QueuedUpload pending = PENDING.remove(response.requestId());
        if (pending == null || !isActive(pending)) {
            return;
        }
        if (!response.accepted() || response.expiresAtEpochMillis() <= System.currentTimeMillis()) {
            String reason = response.accepted() ? "拍摄授权已过期。" : response.message();
            destinationComplete(pending, "服务器", false, reason, 0);
            if (!pending.personalDestinations.isEmpty()) {
                prepareAndDispatch(pending, null);
            }
            return;
        }
        pending.callback.progress("正在处理照片…");
        prepareAndDispatch(pending, response);
    }

    /** 合并各目的地的图片限制，异步编码一次，再分别派发。 */
    private static void prepareAndDispatch(QueuedUpload upload, Protocol.TicketResponse ticket) {
        if (!isActive(upload) || upload.preparationStarted) {
            return;
        }
        upload.preparationStarted = true;
        ImageEncoder.Limits limits = upload.personalLimits;
        if (ticket != null) {
            ImageEncoder.Limits serverLimits = new ImageEncoder.Limits(
                    ticket.maxBytes(), ticket.targetBytes(), ticket.maxWidth(), ticket.maxHeight(), ticket.jpegQuality());
            limits = upload.personalDestinations.isEmpty() ? serverLimits : limits.combine(serverLimits);
        }
        ImageEncoder.Limits finalLimits = limits;
        CompletableFuture.supplyAsync(() -> ImageEncoder.prepare(
                        upload.photo, finalLimits, upload.instaxSettings, upload.exactInstaxPixels))
                .whenComplete((image, error) -> Minecraft.getInstance().execute(() -> {
                    if (!isActive(upload)) {
                        return;
                    }
                    if (error != null) {
                        LOGGER.log(System.Logger.Level.WARNING,
                                "无法处理待发布的照片。", error);
                        completeRemainingAsFailure(upload, "无法处理照片，请调整图片尺寸后重试。");
                        return;
                    }
                    if (ticket != null) {
                        startTransfer(ticket, upload, image);
                    }
                    dispatchPersonal(upload, image);
                }));
    }

    private static void startTransfer(Protocol.TicketResponse ticket, QueuedUpload upload,
                                      ImageEncoder.EncodedImage image) {
        String caption = limitCodePoints(upload.caption, ticket.maxCaptionCharacters());
        byte[] imageBytes = image.bytes();
        byte[] instaxPixels = image.instaxPixels();
        byte[] muralPixels = image.muralPixels();
        byte[] transferBytes = java.util.Arrays.copyOf(imageBytes, imageBytes.length + muralPixels.length);
        System.arraycopy(muralPixels, 0, transferBytes, imageBytes.length, muralPixels.length);
        int chunkCount = (transferBytes.length + Protocol.CHUNK_BYTES - 1) / Protocol.CHUNK_BYTES;
        var begin = new Protocol.UploadBegin(ticket.requestId(), ticket.token(), imageBytes.length,
                chunkCount, caption, upload.coordinates && ticket.coordinatesAllowed(),
                instaxPixels, muralPixels.length);
        try {
            synchronized (QUEUE_LOCK) {
                if (activeUpload != upload) {
                    return;
                }
                outgoingTransfer = new OutgoingTransfer(ticket, upload, transferBytes, chunkCount,
                        Protocol.encodeUploadBegin(begin));
            }
            scheduleChunkFallback(outgoingTransfer);
        } catch (RuntimeException exception) {
            LOGGER.log(System.Logger.Level.WARNING,
                    "无法开始传输照片。", exception);
            synchronized (QUEUE_LOCK) {
                if (outgoingTransfer != null && outgoingTransfer.upload == upload) {
                    outgoingTransfer = null;
                }
            }
            destinationComplete(upload, "服务器", false,
                    "无法开始上传，请稍后重试。", 0);
            return;
        }
        upload.callback.progress("正在提交照片…");
        sendChunks();
        CompletableFuture.delayedExecutor(45, TimeUnit.SECONDS).execute(() ->
                Minecraft.getInstance().execute(() -> timeoutTransfer(ticket.requestId(), upload)));
    }

    private static void scheduleChunkFallback(OutgoingTransfer expected) {
        if (expected == null) {
            return;
        }
        CompletableFuture.delayedExecutor(CHUNK_FALLBACK_INTERVAL_MILLIS, TimeUnit.MILLISECONDS)
                .execute(() -> Minecraft.getInstance().execute(() -> {
                    synchronized (QUEUE_LOCK) {
                        if (outgoingTransfer != expected || expected.nextChunk >= expected.chunkCount) {
                            return;
                        }
                    }
                    // 与每刻发送共用额度，定时器不会额外获得一批分片。
                    // 若结束事件暂时中断，定时回调仍会推进同一次传输，
                    // 避免队列卡在尚未发完的照片上。
                    sendChunks();
                    synchronized (QUEUE_LOCK) {
                        if (outgoingTransfer != expected || expected.nextChunk >= expected.chunkCount) {
                            return;
                        }
                    }
                    scheduleChunkFallback(expected);
                }));
    }

    private static void dispatchPersonal(QueuedUpload upload, ImageEncoder.EncodedImage image) {
        for (ClientConfig.PersonalWebhook destination : upload.personalDestinations) {
            PersonalWebhookClient.send(destination, image, upload.personalContext)
                    .whenComplete((result, error) -> Minecraft.getInstance().execute(() -> {
                        if (error != null) {
                            destinationComplete(upload, destination.name, false,
                                    "无法连接 Discord。", 0);
                        } else {
                            destinationComplete(upload, destination.name, result.success(), result.reason(), 0);
                        }
                    }));
        }
    }

    private static void sendChunks() {
        while (true) {
            OutgoingTransfer transfer;
            byte[] packet;
            synchronized (QUEUE_LOCK) {
                transfer = outgoingTransfer;
                if (transfer == null || transfer.nextChunk >= transfer.chunkCount) {
                    return;
                }
                if (transfer.pending == null) {
                    int index = transfer.nextChunk;
                    int offset = index * Protocol.CHUNK_BYTES;
                    int end = Math.min(transfer.bytes.length, offset + Protocol.CHUNK_BYTES);
                    transfer.pending = Protocol.encodeUploadChunk(transfer.ticket.requestId(), index,
                            java.util.Arrays.copyOfRange(transfer.bytes, offset, end));
                }
                packet = transfer.pending;
                if (!pacer.acquire(packet.length, System.nanoTime())) return;
                transfer.pending = null;
                transfer.nextChunk++;
            }
            try {
                MinemoriesClient.platform().sendToServer(packet);
                int sent = transfer.nextChunk;
                if (sent > 0) {
                    int remaining = Math.max(0, transfer.bytes.length - sent * Protocol.CHUNK_BYTES);
                    transfer.upload.callback.progress(remaining == 0 ? "照片已发送 · 等待服务器处理"
                            : "照片 " + sent * 100 / transfer.chunkCount + "% · 约 "
                            + Math.ceilDiv(remaining, pacer.rate() * 1024) + " 秒");
                }
            } catch (RuntimeException exception) {
                LOGGER.log(System.Logger.Level.WARNING,
                        "照片分片传输中断。", exception);
                synchronized (QUEUE_LOCK) {
                    if (outgoingTransfer == transfer) {
                        outgoingTransfer = null;
                    }
                }
                destinationComplete(transfer.upload, "服务器", false,
                        "上传已中断。", 0);
                return;
            }
        }
    }

    private static void handleUploadResult(byte[] data) {
        Protocol.UploadResult result;
        try {
            result = Protocol.decodeUploadResult(data);
        } catch (Protocol.ProtocolException ignored) {
            return;
        }
        OutgoingTransfer transfer;
        synchronized (QUEUE_LOCK) {
            transfer = outgoingTransfer;
            if (transfer == null || transfer.ticket.requestId() != result.requestId()) {
                return;
            }
            outgoingTransfer = null;
        }
        transfer.upload.serverMessage = result.message();
        destinationComplete(transfer.upload, "服务器", result.success(), result.message(),
                transfer.ticket.cooldownSeconds());
    }

    private static void timeoutTransfer(long requestId, QueuedUpload upload) {
        synchronized (QUEUE_LOCK) {
            if (outgoingTransfer == null || outgoingTransfer.ticket.requestId() != requestId) {
                return;
            }
            outgoingTransfer = null;
        }
        destinationComplete(upload, "服务器", false,
                "尚未收到服务器确认。", 0);
    }

    private static void completeRemainingAsFailure(QueuedUpload upload, String reason) {
        while (isActive(upload) && upload.completedDestinations < upload.expectedDestinations) {
            destinationComplete(upload, "Discord", false, reason, 0);
        }
    }

    private static void destinationComplete(QueuedUpload upload, String destination, boolean success,
                                            String reason, int cooldownSeconds) {
        if (!isActive(upload) || upload.completedDestinations >= upload.expectedDestinations) {
            return;
        }
        upload.completedDestinations++;
        if (success) {
            upload.successfulDestinations++;
        } else if (upload.firstFailure == null) {
            String readable = reason == null || reason.isBlank() ? "无法发布照片" : reason;
            upload.firstFailure = destination + ": " + readable;
        }
        upload.cooldownSeconds = Math.max(upload.cooldownSeconds, cooldownSeconds);
        if (upload.completedDestinations == upload.expectedDestinations) {
            finish(upload);
        }
    }

    private static void finish(QueuedUpload upload) {
        boolean completed;
        synchronized (QUEUE_LOCK) {
            completed = activeUpload == upload;
            if (!completed) {
                return;
            }
            activeUpload = null;
            if (outgoingTransfer != null && outgoingTransfer.upload == upload) {
                outgoingTransfer = null;
            }
            retainedSourceBytes = Math.max(0L, retainedSourceBytes - upload.photo.pngBytes().length);
            int cooldown = Math.max(upload.cooldownSeconds,
                    upload.personalDestinations.isEmpty() ? 0 : upload.personalCooldownSeconds);
            if (cooldown > 0) {
                nextUploadAtMillis = Math.max(nextUploadAtMillis,
                        System.currentTimeMillis() + cooldown * 1000L);
            }
            scheduleDrainLocked(0L);
        }

        boolean success = upload.successfulDestinations == upload.expectedDestinations;
        String message;
        if (upload.expectedDestinations == 1 && upload.serverMessage != null && !upload.serverMessage.isBlank()) {
            message = upload.serverMessage;
        } else if (success) {
            message = upload.expectedDestinations == 1 ? "照片已发布至 Discord。"
                    : "照片已发送至 " + upload.expectedDestinations + " 个目标。";
        } else if (upload.successfulDestinations > 0) {
            message = "照片已发送至 " + upload.successfulDestinations + " / "
                    + upload.expectedDestinations + " 个目标。";
        } else {
            message = "照片发布失败"
                    + (upload.firstFailure == null ? "." : ": " + upload.firstFailure);
        }
        if (upload.expectedDestinations > 1 && upload.successfulDestinations > 0 && upload.serverMessage != null) {
            message += " " + upload.serverMessage;
        }
        upload.callback.complete(success, message);
    }

    private static boolean isActive(QueuedUpload upload) {
        synchronized (QUEUE_LOCK) {
            return activeUpload == upload;
        }
    }

    private static void scheduleDrainLocked(long delayMillis) {
        if (drainScheduled) {
            return;
        }
        drainScheduled = true;
        CompletableFuture.delayedExecutor(Math.max(0L, delayMillis), TimeUnit.MILLISECONDS)
                .execute(() -> Minecraft.getInstance().execute(NetworkBridge::drainQueue));
    }

    private static void clearQueue(String reason) {
        List<QueuedUpload> cancelled = new ArrayList<>();
        synchronized (QUEUE_LOCK) {
            if (activeUpload != null) {
                cancelled.add(activeUpload);
            }
            cancelled.addAll(QUEUE);
            QUEUE.clear();
            activeUpload = null;
            outgoingTransfer = null;
            retainedSourceBytes = 0L;
            nextUploadAtMillis = 0L;
            drainScheduled = false;
            PENDING.clear();
        }
        cancelled.forEach(upload -> upload.callback.complete(false, reason));
    }

    private static String limitCodePoints(String value, int maximum) {
        if (value == null || maximum <= 0) {
            return "";
        }
        String stripped = value.strip();
        int count = stripped.codePointCount(0, stripped.length());
        return count <= maximum ? stripped : stripped.substring(0, stripped.offsetByCodePoints(0, maximum));
    }

    private static PersonalWebhookClient.UploadContext personalContext(String caption, boolean coordinates) {
        Minecraft client = Minecraft.getInstance();
        String playerName = client.player == null ? "玩家" : client.player.getName().getString();
        String serverName = "Minecraft";
        if (client.getCurrentServer() != null) {
            serverName = client.getCurrentServer().name;
        } else if (client.isLocalServer()) {
            serverName = "本地世界";
        }
        String world = client.level == null ? "未知"
                : client.level.dimension().identifier().toString();
        BlockPos position = client.player == null ? BlockPos.ZERO : client.player.blockPosition();
        return new PersonalWebhookClient.UploadContext(playerName, serverName, caption, coordinates,
                world, position.getX(), position.getY(), position.getZ());
    }

    private static final class QueuedUpload {
        private final PhotoData photo;
        private final String caption;
        private final boolean coordinates;
        private final UploadCallback callback;
        private final boolean sendServer;
        private final boolean publishToServer;
        private final List<ClientConfig.PersonalWebhook> personalDestinations;
        private final ImageEncoder.Limits personalLimits;
        private final int personalCooldownSeconds;
        private final PersonalWebhookClient.UploadContext personalContext;
        private final InstaxSettings instaxSettings;
        private final byte[] exactInstaxPixels;
        private final int expectedDestinations;
        private boolean preparationStarted;
        private int completedDestinations;
        private int successfulDestinations;
        private int cooldownSeconds;
        private String firstFailure;
        private String serverMessage;

        private QueuedUpload(PhotoData photo, String caption, boolean coordinates, UploadCallback callback,
                             boolean sendServer, boolean publishToServer,
                             List<ClientConfig.PersonalWebhook> personalDestinations,
                             ImageEncoder.Limits personalLimits, int personalCooldownSeconds,
                             PersonalWebhookClient.UploadContext personalContext,
                             InstaxSettings instaxSettings, byte[] exactInstaxPixels) {
            this.photo = photo;
            this.caption = caption;
            this.coordinates = coordinates;
            this.callback = callback;
            this.sendServer = sendServer;
            this.publishToServer = publishToServer;
            this.personalDestinations = List.copyOf(personalDestinations);
            this.personalLimits = personalLimits;
            this.personalCooldownSeconds = personalCooldownSeconds;
            this.personalContext = personalContext;
            this.instaxSettings = instaxSettings;
            this.exactInstaxPixels = exactInstaxPixels == null ? null : exactInstaxPixels.clone();
            this.expectedDestinations = (sendServer ? 1 : 0) + personalDestinations.size();
        }
    }

    private static final class OutgoingTransfer {
        private final Protocol.TicketResponse ticket;
        private final QueuedUpload upload;
        private final byte[] bytes;
        private final int chunkCount;
        // -1 对应携带相纸色板的首包，正式分片仍从 0 开始。
        private int nextChunk = -1;
        private byte[] pending;

        private OutgoingTransfer(Protocol.TicketResponse ticket, QueuedUpload upload,
                                 byte[] bytes, int chunkCount, byte[] begin) {
            this.pending = begin;
            this.ticket = ticket;
            this.upload = upload;
            this.bytes = bytes;
            this.chunkCount = chunkCount;
        }
    }

    /** 单张照片的进度与最终汇总结果回调。 */
    public interface UploadCallback {
        void progress(String message);

        void complete(boolean success, String message);
    }
}
