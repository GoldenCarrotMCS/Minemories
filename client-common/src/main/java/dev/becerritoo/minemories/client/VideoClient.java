package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import dev.becerritoo.minemories.client.net.NetworkBridge;
import dev.becerritoo.minemories.client.net.UploadPacer;
import dev.becerritoo.minemories.common.Video;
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
    private static UUID showing;
    private static PlaybackBuffer playback;
    private static long hello;
    private static VideoClient sending;
    private final UUID transfer = UUID.randomUUID();
    private final CompletableFuture<Video.Movie> copy;
    private final RearScreen owner;
    private int index;
    private boolean requested, ready, repeatSupported;
    private byte[] pending;
    private int pendingCount;
    private long deadline = System.nanoTime() + 120_000_000_000L;

    private VideoClient(RearScreen owner, Path path) {
        this.owner = owner;
        copy = CompletableFuture.supplyAsync(() -> {
            try { return ProjectionCopy.convert(path); }
            catch (IOException e) { throw new java.util.concurrent.CompletionException(e); }
        });
    }

    static void upload(RearScreen screen, Path file) {
        if (sending != null) { screen.warn("已有短片正在上传"); return; }
        if (!NetworkBridge.serverAvailable()) { screen.warn("当前服务器不支持放映"); return; }
        sending = new VideoClient(screen, file);
        screen.warn("正在生成放映副本 · 原片保留在本机");
    }

    public static void tick(UploadPacer pacer) {
        if (sending != null) sending.advance(pacer);
    }

    private void advance(UploadPacer pacer) {
        if (System.nanoTime() > deadline || copy.isCompletedExceptionally()) {
            fail(copy.isCompletedExceptionally() ? "短片转换失败，请选择完整的 MIRA 原片" : "上传超时或服务器未支持放映");
            return;
        }
        if (!copy.isDone()) return;
        var movie = copy.join();
        byte[][] images = movie.frames();
        if (!requested) {
            requested = true;
            deadline = System.nanoTime() + 10_000_000_000L;
            if (!NetworkBridge.cameraControl(Video.signal(movie.fps() == 60 ? Video.BEGIN_60 : Video.BEGIN_24, transfer, images.length))) fail("上传请求发送失败");
        }
        // 每刻最多三个数据包，等待额度时保留已编码的消息和帧号。
        for (int n = 0; ready && n < 3 && index < images.length; n++) {
            if (pending == null) {
                Video part = movie.upload(transfer, index, repeatSupported);
                pending = part.encode();
                pendingCount = part.uploadCount();
            }
            if (!pacer.acquire(pending.length, System.nanoTime())) return;
            if (!NetworkBridge.cameraControl(pending)) {
                fail("短片传输中断");
                return;
            }
            pending = null;
            int previous = index;
            index += pendingCount;
            if (Minecraft.getInstance().gui.screen() == owner && (previous / 60 != index / 60 || index == images.length))
                owner.warn("上传放映副本 " + index + " / " + images.length);
        }
    }

    private void fail(String message) {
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
            case Video.ACCESS -> {
                if (Minecraft.getInstance().gui.screen() instanceof RearScreen rear)
                    rear.videoAccess(packet.id(), packet.value() == 1);
            }
            case Video.REPEAT_SUPPORTED -> {
                if (sending != null && sending.requested && !sending.ready && sending.transfer.equals(packet.id()))
                    sending.repeatSupported = true;
            }
            case Video.READY, Video.RESULT -> {
                if (sending == null || !sending.transfer.equals(packet.id())) return;
                if (packet.kind() == Video.RESULT) {
                    if (Minecraft.getInstance().gui.screen() == sending.owner)
                        sending.owner.warn(packet.value() == 1 ? "短片已保存 · /minemories video list" : "上传失败 · 请查看聊天提示");
                    sending = null;
                } else if (sending.requested && !sending.ready) {
                    sending.ready = true;
                    sending.deadline = System.nanoTime() + 110_000_000_000L;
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
                playback.sync(sync, System.nanoTime());
            }
            case Video.BUFFER -> {
                if (playback != null && playback.wall.equals(packet.id())) playback.offer(packet.value(), packet.image());
            }
        }
    }

    public static void disconnect() {
        sending = null;
    }

    static void clear(Minecraft client) {
        if (playback != null) playback.clear();
        playback = null;
        showing = null;
        hello = 0;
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
            if (texture == null) {
                texture = new DynamicTexture("Minemories video", Video.WIDTH, Video.HEIGHT, false) {
                    { sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR); }
                };
                client.getTextureManager().register(NAME, texture);
            }
            NativeImage pixels = texture.getPixels();
            for (int y = 0; y < Video.HEIGHT; y++)
                for (int x = 0; x < Video.WIDTH; x++) pixels.setPixel(x, y, image[y * Video.WIDTH + x]);
            texture.upload();
            showing = playback.wall;
        } catch (RuntimeException failed) { clear(client); }
    }

    static Identifier visible(UUID wall, long now) {
        if (now >= hello) {
            hello = now + 3000;
            NetworkBridge.cameraControl(Video.signal(Video.SUBSCRIBE, Video.NONE, 0));
        }
        return wall.equals(showing) ? NAME : null;
    }
}
