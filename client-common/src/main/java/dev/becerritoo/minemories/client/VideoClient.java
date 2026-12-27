package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import dev.becerritoo.minemories.client.net.NetworkBridge;
import dev.becerritoo.minemories.client.net.UploadPacer;
import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.common.WideFrame;
import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** 上传只能从玩家按键启动。播放使用有界预缓冲和一张可复用纹理。 */
public final class VideoClient {
    private static final Identifier NAME = Identifier.fromNamespaceAndPath("minemories", "projection");
    private static DynamicTexture texture;
    private static int textureWidth;
    private final WideFrame format;
    private final String server;
    private static UUID showing;
    private static PlaybackBuffer playback;
    private static long hello, nextMiss, retry = Long.MIN_VALUE, refresh = Long.MIN_VALUE;
    private static int reported;
    private static VideoClient sending;
    private static ClipTransfer.Interrupted interrupted;
    private UUID transfer;
    private final CompletableFuture<ClipTransfer> copy;
    private volatile boolean cancelled;
    private boolean adaptive, paused;
    private int speed = 640;
    private long lastProgress;
    private final RearScreen owner;
    private int index;
    private boolean requested, ready, repeatSupported;
    private byte[] pending, tail;
    private int pendingCount;
    private long deadline = System.nanoTime() + 120_000_000_000L;

    private VideoClient(RearScreen owner, Path path, WideFrame format) {
        this.format = format;
        if (format == WideFrame.HD) deadline = System.nanoTime() + 300_000_000_000L;
        this.owner = owner;
        var current = Minecraft.getInstance().getCurrentServer();
        this.server = current == null ? null : current.ip;
        var resume = interrupted != null && interrupted.sameServer(server) ? interrupted : null;
        copy = CompletableFuture.supplyAsync(() -> {
            try { return new ClipTransfer(ProjectionCopy.convert(path, () -> cancelled, format), resume, System.nanoTime()); }
            catch (IOException e) { throw new java.util.concurrent.CompletionException(e); }
        });
    }

    static void upload(RearScreen screen, Path file, WideFrame format) {
        if (sending != null) { screen.warn("已有短片正在上传"); return; }
        if (!NetworkBridge.serverAvailable()) { screen.warn("当前服务器不支持放映"); return; }
        sending = new VideoClient(screen, file, format);
        screen.warn("正在生成放映副本 · 原片保留在本机");
    }

    public static boolean uploading() { return sending != null; }

    static String progress() {
        if (sending == null) return null;
        if (!sending.requested) return "正在生成放映副本 · Ctrl+Shift+Y 取消";
        if (!sending.ready) return "正在申请上传…";
        var data = sending.copy.join();
        int count = data.movie.frames().length;
        int remaining = data.remaining(sending.index);
        if (remaining == 0) return "短片已发送 · 等待服务器保存";
        if (sending.paused) return "暂停 " + ClipTransfer.pauseSeconds(sending.lastProgress, System.nanoTime())
                + " 秒后继续 · Ctrl+Y 继续 · Ctrl+Shift+Y 取消";
        int seconds = Math.max(Math.ceilDiv(remaining, sending.speed * 1024), Math.ceilDiv(count - sending.index, 60));
        return "上传 " + sending.index * 100 / count + "% · 约 " + seconds + " 秒"
                + (sending.adaptive ? " · Ctrl+Y 暂停" : " · 兼容传输");
    }

    static double fraction() {
        return sending != null && sending.ready ? (double) sending.index / sending.copy.join().movie.frames().length : 0;
    }

    static void control(RearScreen screen, boolean cancel) {
        if (sending == null) { screen.warn("没有短片正在上传"); return; }
        if (sending.ready && sending.copy.join().remaining(sending.index) == 0) {
            screen.warn("已交给服务器保存，无法撤回"); return;
        }
        if (cancel) {
            sending.cancelled = true;
            if (sending.requested) NetworkBridge.cameraControl(Video.signal(Video.CANCEL, sending.transfer, 0));
            sending = null;
            interrupted = null;
            screen.warn("已停止上传 · 本地原片保留");
        } else if (!sending.ready || !sending.adaptive) {
            screen.warn("暂停需要新版插件并等待上传就绪");
        } else {
            int seconds = ClipTransfer.pauseSeconds(sending.lastProgress, System.nanoTime());
            if (!sending.paused && seconds == 0) {
                screen.warn("请等下一段数据发出后再暂停");
                return;
            }
            sending.paused = !sending.paused;
            screen.warn(sending.paused ? "暂停 " + seconds + " 秒后自动继续 · Ctrl+Shift+Y 取消" : "已继续上传");
        }
    }

    public static void tick(UploadPacer pacer, boolean photoWaiting) {
        if (sending != null) sending.advance(pacer, photoWaiting);
        int ceiling = playback == null ? 720 : playback.ceiling();
        long now = System.nanoTime();
        if ((reported != ceiling || now >= refresh) && Minecraft.getInstance().level != null && now >= retry) {
            retry = now + 500_000_000L;
            if (NetworkBridge.cameraControl(Video.signal(Video.ADAPT, Video.NONE, ceiling))) {
                reported = ceiling;
                // 插件热重载后，玩家未看向墙贴时也能重新识别录像目录能力。
                refresh = now + 15_000_000_000L;
            }
        }
    }

    private void advance(UploadPacer pacer, boolean photoWaiting) {
        if (System.nanoTime() > deadline || copy.isCompletedExceptionally()) {
            fail(copy.isCompletedExceptionally()
                    ? (format == WideFrame.HD ? "720p 转换失败 · Ctrl+Y 切换较低档位重试"
                    : format != null ? "360p 转换失败 · Ctrl+Y 选择 180p 重试" : "短片转换失败，请选择完整的 MIRA 原片")
                    : "上传超时或服务器未支持放映");
            return;
        }
        if (!copy.isDone()) return;
        if (paused && ClipTransfer.pauseSeconds(lastProgress, System.nanoTime()) > 0) return;
        paused = false;
        speed = pacer.rate();
        var movie = copy.join().movie;
        byte[][] images = movie.frames();
        if (!requested) {
            transfer = copy.join().id;
            requested = true;
            deadline = System.nanoTime() + 10_000_000_000L;
            int begin = format == WideFrame.HD ? (movie.fps() == 60 ? Video.HD_60 : Video.HD_24)
                    : format != null ? (movie.fps() == 60 ? Video.WIDE_60 : Video.WIDE_24)
                    : (movie.fps() == 60 ? Video.BEGIN_60 : Video.BEGIN_24);
            if (!NetworkBridge.cameraControl(Video.signal(begin, transfer, images.length))) fail("上传请求发送失败");
        }
        // 每刻最多三个数据包，等待额度时保留已编码的消息和帧号。
        for (int n = 0; ready && n < 3 && index < images.length; n++) {
            if (pending == null) {
                Video part = format == WideFrame.HD ? movie.repeat(transfer, index, repeatSupported)
                        : movie.upload(transfer, index, repeatSupported);
                if (part != null) {
                    pending = part.encode();
                    pendingCount = part.uploadCount();
                } else {
                    byte[][] parts = Video.hdPackets(transfer, index, images[index]);
                    pending = parts[0];
                    if (parts.length == 2) tail = parts[1];
                    pendingCount = 1;
                }
            }
            if (!pacer.acquireVideo(pending.length, System.nanoTime(), photoWaiting)) return;
            if (!NetworkBridge.cameraControl(pending)) {
                fail("短片传输中断");
                return;
            }
            pending = tail;
            tail = null;
            if (pending == null) index += pendingCount;
            lastProgress = System.nanoTime();
            if (adaptive) deadline = lastProgress + (index == images.length && format == WideFrame.HD
                    ? 300_000_000_000L : 110_000_000_000L);
        }
    }

    private void fail(String message) {
        cancelled = true;
        if (adaptive) NetworkBridge.cameraControl(Video.signal(Video.CANCEL, transfer, 0));
        sending = null;
        var client = Minecraft.getInstance();
        if (client.gui.screen() == owner) owner.warn(message);
        else if (client.player != null) client.player.sendSystemMessage(Component.literal(message));
    }

    public static void receive(byte[] data) {
        Video packet;
        try { packet = Video.decode(data); }
        catch (IllegalArgumentException invalid) { return; }
        switch (packet.kind()) {
            case Video.HD_CAPABLE, Video.CAPABLE -> {
                if (Minecraft.getInstance().gui.screen() instanceof RearScreen rear)
                    rear.videoCapability(packet.id(), packet.kind() == Video.HD_CAPABLE);
            }
            case Video.SHELF -> VideoShelfScreen.open(packet);
            case Video.ACCESS -> {
                if (Minecraft.getInstance().gui.screen() instanceof RearScreen rear)
                    rear.videoAccess(packet.id(), packet.value() == 1);
            }
            case Video.OFFSET -> {
                if (sending != null && sending.requested && !sending.ready && packet.id().equals(sending.transfer)
                        && packet.value() < sending.copy.join().movie.frames().length) {
                    sending.adaptive = true;
                    sending.index = packet.value();
                    if (sending.index > 0) sending.owner.warn("从第 " + (sending.index + 1) + " 帧续传");
                }
            }
            case Video.REPEAT_SUPPORTED -> {
                if (sending != null && sending.requested && !sending.ready && sending.transfer.equals(packet.id()))
                    sending.repeatSupported = true;
            }
            case Video.READY, Video.RESULT -> {
                if (sending == null || !sending.requested || !sending.transfer.equals(packet.id())) return;
                if (packet.kind() == Video.RESULT) {
                    if (packet.value() == 1) interrupted = null;
                    if (Minecraft.getInstance().gui.screen() == sending.owner)
                        sending.owner.warn(packet.value() == 1 ? "短片已保存 · /minemories video list" : "上传失败 · 请查看提示或稍后重试");
                    sending = null;
                } else if (sending.requested && !sending.ready) {
                    sending.ready = true;
                    sending.lastProgress = System.nanoTime();
                    sending.deadline = sending.lastProgress + 110_000_000_000L;
                }
            }
            case Video.STOP -> {
                if (playback != null && playback.wall.equals(packet.id())) clear(Minecraft.getInstance());
            }
            case Video.CLOCK -> {
                if (Minecraft.getInstance().level == null) return;
                Video.Clock sync;
                try { sync = Video.Clock.decode(packet); }
                catch (IllegalArgumentException invalid) { return; }
                if (playback == null || !playback.wall.equals(packet.id())) {
                    if (playback != null) playback.clear();
                    showing = null;
                    playback = new PlaybackBuffer(packet.id());
                }
                if (playback.missingPausedFrame(sync)) requestFrames(packet.id());
                playback.sync(sync, System.nanoTime());
            }
            case Video.HD_FIRST, Video.HD_LAST, Video.HD_FRAME -> {
                if (playback != null && playback.wall.equals(packet.id())) playback.hd(packet);
            }
            case Video.WIDE_FRAME, Video.BUFFER -> {
                if (playback != null && playback.wall.equals(packet.id()))
                    playback.offer(packet.value(), packet.image(), packet.kind() == Video.WIDE_FRAME);
            }
            case Video.CACHED, Video.COPY -> {
                int source = packet.kind() == Video.COPY ? packet.source() : packet.value();
                if (playback != null && playback.wall.equals(packet.id()) && !playback.reuse(packet.value(), source))
                    requestFrames(packet.id());
            }
        }
    }

    private static void requestFrames(UUID wall) {
        long now = System.nanoTime();
        if (now < nextMiss) return;
        nextMiss = now + 500_000_000L;
        NetworkBridge.cameraControl(Video.signal(Video.MISS, wall, 0));
    }

    public static void disconnect() {
        reported = 0;
        retry = refresh = Long.MIN_VALUE;
        if (sending != null) {
            sending.cancelled = true;
            if (sending.adaptive && sending.copy.join().remaining(sending.index) > 0)
                interrupted = new ClipTransfer.Interrupted(sending.transfer, sending.copy.join().digest,
                        System.nanoTime() + 90_000_000_000L, sending.server);
        }
        sending = null;
    }

    static void clear(Minecraft client) {
        if (playback != null) playback.clear();
        playback = null;
        showing = null;
        hello = 0;
        nextMiss = Long.MIN_VALUE;
        if (texture != null) client.getTextureManager().release(NAME);
        texture = null;
    }

    static void frame(Minecraft client) {
        if (playback == null) return;
        long nanos = System.nanoTime();
        if (playback.expired(nanos)) { clear(client); return; }
        var image = playback.poll(nanos);
        if (image == null) return;
        try {
            int width = image.length == WideFrame.HD.width * WideFrame.HD.height ? WideFrame.HD.width
                    : image.length == WideFrame.WIDE.width * WideFrame.WIDE.height ? WideFrame.WIDE.width : Video.WIDTH;
            int height = image.length / width;
            if (texture == null || textureWidth != width) {
                if (texture != null) client.getTextureManager().release(NAME);
                textureWidth = width;
                texture = new DynamicTexture("Minemories video", width, height, false) {
                    { sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR); }
                };
                client.getTextureManager().register(NAME, texture);
            }
            NativeImage pixels = texture.getPixels();
            for (int y = 0; y < height; y++)
                for (int x = 0; x < width; x++) pixels.setPixel(x, y, image[y * width + x]);
            texture.upload();
            showing = playback.wall;
        } catch (RuntimeException failed) { clear(client); }
    }

    static Identifier visible(UUID wall, long now) {
        if (now >= hello) {
            hello = now + 3000;
            NetworkBridge.cameraControl(Video.signal(Video.ADAPT, Video.NONE, playback == null ? 720 : playback.ceiling()));
            NetworkBridge.cameraControl(Video.signal(Video.WATCH, Video.NONE, 0));
            NetworkBridge.cameraControl(Video.signal(Video.HD_WATCH, Video.NONE, 0));
            NetworkBridge.cameraControl(Video.signal(Video.SUBSCRIBE, Video.NONE, 0));
        }
        return wall.equals(showing) ? NAME : null;
    }
}
