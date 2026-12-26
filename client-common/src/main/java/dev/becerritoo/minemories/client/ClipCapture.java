package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import static dev.becerritoo.minemories.client.MjpegAvi.*;

/** 每次只有一个背屏拥有录制权。仅在游戏线程创建、读回和释放 GPU 资源。 */
final class ClipCapture {
    private static ClipCapture current;
    private static CompletableFuture<?> saving = CompletableFuture.completedFuture(null);
    private final RearScreen owner;
    private final ClipWriter writer;
    private final int limit;
    private long start;
    private final Readback[] buffers = new Readback[2];
    private TextureTarget target;
    private int first, pending, last = -1;

    private static final class Readback {
        final GpuBuffer buffer = RenderSystem.getDevice().createBuffer(() -> "MIRA video frame",
                GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_MAP_READ, 4L * WIDTH * HEIGHT);
        volatile boolean ready;
        int slot;
    }

    private ClipCapture(Minecraft client, RearScreen screen, int limit) {
        owner = screen;
        this.limit = limit;
        var folder = client.gameDirectory.toPath().resolve("screenshots/minemories/clips");
        writer = new ClipWriter(folder, GpuViewfinder.orientation(), folder.toFile()::getUsableSpace);
        start = System.nanoTime();
    }

    static void begin(Minecraft client, RearScreen screen, CameraPan pan) {
        if (current != null || !saving.isDone()) { screen.warn("请等待上一段短片保存完成"); return; }
        if (GpuViewfinder.unavailable()) { screen.warn("GPU 取景不可用，无法录制"); return; }
        if (!CameraAimController.sameCamera(client) || CaptureManager.busy()) {
            screen.warn("相机暂不可用，请稍后重试");
            return;
        }
        var clip = new ClipCapture(client, screen, pan == null ? LIMIT : pan.seconds() * FPS);
        current = clip;
        saving = clip.writer.result;
        screen.clipStarted(pan != null);
        clip.writer.result.whenComplete((result, error) -> client.execute(() -> {
            if (current == clip) stop();
            String message;
            if (error != null) {
                System.getLogger("Minemories").log(System.Logger.Level.WARNING, "短片保存失败", error);
                message = "短片保存失败，请检查磁盘空间和写入权限";
            } else if (result.path() == null) {
                message = result.storageFull() ? "磁盘空间不足，无法保存短片" : "未采集到画面，未保存短片";
            } else {
                message = (result.storageFull() ? "空间或文件大小受限，已保存部分短片" : "短片已保存")
                        + " · " + result.frames() + " 帧 · 补帧 " + result.repeated();
                if (client.player != null) client.player.sendSystemMessage(Component.literal(
                        "MIRA · " + client.gameDirectory.toPath().relativize(result.path())));
            }
            if (client.gui.screen() == screen && current == null) screen.warn(message);
            if (client.player != null) client.player.sendSystemMessage(Component.literal(message));
        }));
    }

    static int elapsedFrames(long nanos) {
        return (int) (Math.clamp(nanos, 0L, 30_000_000_000L) * FPS / 1_000_000_000L);
    }

    static int durationFrames(long nanos) {
        return (int) ((Math.clamp(nanos, 0L, 30_000_000_000L) * FPS + 999_999_999L) / 1_000_000_000L);
    }

    static String label(long now) {
        if (current.owner.armingPan()) return "运镜准备中 · C 取消";
        int seconds = elapsedFrames(now - current.start) / FPS;
        return "● REC  00:" + (seconds < 10 ? "0" : "") + seconds + " / " + current.limit / FPS + "  C 停止";
    }

    static void check(Minecraft client) {
        if (current != null && (client.gui.screen() != current.owner || !CameraAimController.sameCamera(client)
                || elapsedFrames(System.nanoTime() - current.start) >= LIMIT)) stop();
    }

    static void render(Consumer<TextureTarget> draw) {
        var clip = current;
        if (clip == null) return;
        try {
            clip.frame(draw);
        } catch (RuntimeException error) {
            System.getLogger("Minemories").log(System.Logger.Level.WARNING, "短片采集失败", error);
            stop();
            clip.owner.warn("GPU 采集失败，已停止录制");
        }
    }

    private void frame(Consumer<TextureTarget> draw) {
        if (owner.armingPan()) {
            // 先通过空间检查，再回到起点。当前世界帧仍是之前的朝向，不能写入。
            if (writer.ready.isDone() && writer.hasSpace()) {
                start = System.nanoTime();
                owner.panReady(start);
            }
            return;
        }
        int slot = elapsedFrames(System.nanoTime() - start);
        if (slot >= LIMIT) { stop(); return; }
        drain();
        if (slot >= limit || slot <= last || pending == buffers.length || !writer.hasSpace()) return;
        if (target == null) target = new TextureTarget("MIRA 1080p", WIDTH, HEIGHT, GpuFormat.RGBA8_UNORM, null);
        int next = (first + pending) % buffers.length;
        if (buffers[next] == null) buffers[next] = new Readback();
        var read = buffers[next];
        draw.accept(target);
        read.slot = last = slot;
        read.ready = false;
        RenderSystem.getDevice().createCommandEncoder().copyTextureToBuffer(target.getColorTexture(), read.buffer,
                0, () -> read.ready = true, 0, 0, 0, WIDTH, HEIGHT);
        pending++;
    }

    private void drain() {
        while (pending > 0 && buffers[first].ready) {
            var read = buffers[first];
            if (writer.hasSpace()) try (var mapped = read.buffer.map(true, false)) {
                writer.offer(read.slot, mapped.data());
            }
            first = (first + 1) % buffers.length;
            pending--;
        }
    }

    static void stop() {
        var clip = current;
        if (clip == null) return;
        current = null;
        long elapsed = System.nanoTime() - clip.start;
        try {
            clip.drain();
        } catch (RuntimeException error) {
            System.getLogger("Minemories").log(System.Logger.Level.WARNING, "尾帧读回失败", error);
        } finally {
            clip.writer.stop(Math.min(clip.limit, durationFrames(elapsed)));
            try {
                for (var read : clip.buffers) if (read != null) read.buffer.close();
                if (clip.target != null) clip.target.destroyBuffers();
            } finally {
                clip.owner.clipStopped();
            }
        }
    }
}
