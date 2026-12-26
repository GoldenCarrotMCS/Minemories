package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import dev.becerritoo.minemories.client.net.NetworkBridge;
import dev.becerritoo.minemories.common.Video;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** 上传只能从玩家按键启动。播放只保留正在解码的一帧和一张可复用纹理。 */
public final class VideoClient {
    private static final Identifier NAME = Identifier.fromNamespaceAndPath("minemories", "projection");
    private static DynamicTexture texture;
    private static UUID showing, decoding;
    private static CompletableFuture<BufferedImage> next;
    private static long expires, hello;
    private static VideoClient sending;
    private final UUID transfer = UUID.randomUUID();
    private final CompletableFuture<byte[][]> copy;
    private final RearScreen owner;
    private int index;
    private boolean requested, ready;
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

    public static void tick() {
        if (sending != null) sending.advance();
    }

    private void advance() {
        if (System.nanoTime() > deadline || copy.isCompletedExceptionally()) {
            fail(copy.isCompletedExceptionally() ? "短片转换失败，请选择完整的 MIRA 原片" : "上传超时或服务器未支持放映");
            return;
        }
        if (!copy.isDone()) return;
        byte[][] images = copy.join();
        if (!requested) {
            requested = true;
            deadline = System.nanoTime() + 10_000_000_000L;
            if (!NetworkBridge.cameraControl(Video.signal(Video.BEGIN, transfer, images.length))) fail("上传请求发送失败");
        } else if (ready && index < images.length) {
            if (!NetworkBridge.cameraControl(new Video(Video.UPLOAD, transfer, index, images[index]).encode())) {
                fail("短片传输中断");
                return;
            }
            index++;
            if (Minecraft.getInstance().gui.screen() == owner && (index % 20 == 0 || index == images.length))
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
            case Video.READY, Video.RESULT -> {
                if (sending == null || !sending.transfer.equals(packet.id())) return;
                if (packet.kind() == Video.RESULT) {
                    if (Minecraft.getInstance().gui.screen() == sending.owner)
                        sending.owner.warn(packet.value() == 1 ? "短片已保存 · /minemories video list" : "上传失败 · 请查看聊天提示");
                    sending = null;
                } else if (sending.requested && !sending.ready) {
                    sending.ready = true;
                    sending.deadline = System.nanoTime() + 60_000_000_000L;
                }
            }
            case Video.STOP -> {
                if (packet.id().equals(showing)) showing = null;
                if (packet.id().equals(decoding)) next = null;
            }
            case Video.FRAME -> {
                if (next != null || Minecraft.getInstance().level == null) return;
                decoding = packet.id();
                next = CompletableFuture.supplyAsync(() -> {
                    try { return Video.read(packet.image()); }
                    catch (IOException invalid) { return null; }
                });
            }
        }
    }

    public static void disconnect() {
        sending = null;
    }

    static void clear(Minecraft client) {
        next = null;
        showing = null;
        hello = 0;
        if (texture != null) client.getTextureManager().release(NAME);
        texture = null;
    }

    static void frame(Minecraft client, long now) {
        if (now >= expires && texture != null) {
            client.getTextureManager().release(NAME);
            texture = null;
            showing = null;
        }
        if (next == null || !next.isDone()) return;
        var job = next;
        next = null;
        if (job.isCompletedExceptionally()) return;
        var image = job.join();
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
                for (int x = 0; x < Video.WIDTH; x++) pixels.setPixel(x, y, image.getRGB(x, y));
            texture.upload();
            showing = decoding;
            expires = now + 2500;
        } catch (RuntimeException failed) { clear(client); }
    }

    static Identifier visible(UUID wall, long now) {
        if (now >= hello) {
            hello = now + 3000;
            NetworkBridge.cameraControl(Video.signal(Video.HELLO, Video.NONE, 0));
        }
        return wall.equals(showing) ? NAME : null;
    }
}
