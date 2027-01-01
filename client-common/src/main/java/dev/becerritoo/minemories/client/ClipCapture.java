package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;

import static dev.becerritoo.minemories.client.MjpegAvi.*;

/** 每次只有一个背屏拥有录制权。仅在游戏线程创建、读回和释放 GPU 资源。 */
final class ClipCapture {
    private static ClipCapture current, finishing;
    private static CompletableFuture<?> saving = CompletableFuture.completedFuture(null);
    private final RearScreen owner;
    private final ClipWriter writer;
    private final ClipTimeline timeline;
    private boolean timedOut, missedTail;
    private final Readback[] buffers = new Readback[3];
    private TextureTarget target;
    private int first, pending, last = -1;

    private static final class Readback {
        final GpuBuffer buffer = RenderSystem.getDevice().createBuffer(() -> "MIRA video frame",
                GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_MAP_READ, 4L * WIDTH * HEIGHT);
        volatile boolean ready;
        int slot;
    }

    private ClipCapture(Minecraft client, RearScreen screen, int limit, int seconds) {
        owner = screen;
        timeline = new ClipTimeline(limit, System.nanoTime(), seconds);
        var folder = client.gameDirectory.toPath().resolve("screenshots/minemories/clips");
        writer = new ClipWriter(folder, GpuViewfinder.orientation(), folder.toFile()::getUsableSpace, screen.framing(),
                client.player.getName().getString());
    }

    static void begin(Minecraft client, RearScreen screen, CameraPan pan) {
        if (!screen.mayRecord()) return;
        if (current != null || finishing != null || !saving.isDone()) { screen.warn("请等待上一段短片保存完成"); return; }
        if (GpuViewfinder.unavailable()) { screen.warn("GPU 取景不可用，无法录制"); return; }
        if (!CameraAimController.sameCamera(client) || CaptureManager.busy()) {
            screen.warn("相机暂不可用，请稍后重试");
            return;
        }
        var clip = new ClipCapture(client, screen, pan == null ? LIMIT : pan.seconds() * FPS, pan == null ? screen.interval() : 0);
        current = clip;
        saving = clip.writer.result;
        screen.clipStarted(pan != null);
        clip.writer.result.whenComplete((result, error) -> client.execute(() -> {
            if (current == clip) stop();
            if (finishing == clip) finishTail(true);
            String message;
            if (error != null) {
                System.getLogger("Minemories").log(System.Logger.Level.WARNING, "短片保存失败", error);
                message = "短片保存失败，请检查磁盘空间和写入权限";
            } else if (result.path() == null) {
                message = result.storageFull() ? "磁盘空间不足，无法保存短片"
                        : clip.timedOut ? "录像准备超时，请检查磁盘"
                        : clip.timeline.frames() == 0 ? "已取消录制" : "未采集到画面，未保存短片";
            } else {
                message = (result.storageFull() ? "空间或文件大小受限，已保存部分短片" : "短片已保存")
                        + " · " + result.frames() + " 帧 · 补帧 " + result.repeated();
                if (clip.missedTail) message += " · 尾帧未读完";
                if (result.allBlack()) message = "画面全黑 · " + message;
                if (client.player != null) client.player.sendSystemMessage(location(result.path()));
                if (client.gui.screen() == screen) screen.recorded(result.path());
            }
            if (client.gui.screen() == screen && current == null && saving == clip.writer.result)
                screen.savedClip(result != null && result.path() != null && !result.storageFull() && !clip.missedTail
                        ? (result.allBlack() ? "画面全黑" : "已保存") + " · F7 改名 · 聊天栏打开目录" : message);
            if (client.player != null) client.player.sendSystemMessage(Component.literal(message));
        }));
    }

    static Component location(Path file) {
        var folder = file.toAbsolutePath().normalize().getParent();
        var label = LocalClip.read(file);
        String text = label == null || !file.getFileName().toString().contains("@") ? file.getFileName().toString()
                : "《" + label.title() + "》 · " + label.author();
        return Component.literal("MIRA · " + text + " · ")
                .append(Component.literal("[打开录像目录]").withStyle(style -> style.withColor(0x65ddba)
                        .withUnderlined(true).withClickEvent(new ClickEvent.OpenFile(folder))));
    }

    static boolean preparing() { return current != null && current.timeline.preparing(); }

    static boolean saving() { return current == null && (finishing != null || !saving.isDone()); }

    static String label(long now, String progress, int width, java.util.function.ToIntFunction<String> measure) {
        return current.timeline.label(now, progress, width, measure);
    }

    static void check(Minecraft client) {
        if (current == null) return;
        boolean expired = current.timeline.expired(System.nanoTime());
        if (expired || client.gui.screen() != current.owner || !CameraAimController.sameCamera(client)) {
            current.timedOut = expired && current.timeline.preparing();
            stop();
        }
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
        long now = System.nanoTime();
        if (timeline.preparing()) {
            if (!timeline.start(now, writer.ready.isDone() && writer.hasSpace())) return;
            if (owner.armingPan()) {
                // 这一帧仍是回到起点之前的世界画面。
                owner.panReady(now);
                return;
            }
        }
        if (timeline.expired(now)) { stop(); return; }
        int slot = timeline.captureSlot(now);
        drain();
        if (slot <= last || pending == buffers.length || !writer.hasSpace()) return;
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
        while (pending > 0 && buffers[first].ready && writer.hasSpace()) {
            var read = buffers[first];
            try (var mapped = read.buffer.map(true, false)) {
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
        clip.timeline.stop(System.nanoTime(), clip.last);
        finishing = clip;
        try {
            clip.owner.clipStopped();
        } finally {
            finishTail(false);
        }
    }

    // 在帧末轮询，不阻塞渲染线程。重载或关游戏时立即释放旧设备上的资源。
    static void finishTail(boolean force) {
        var clip = finishing;
        if (clip == null) return;
        try {
            clip.drain();
            if (!force && !clip.writer.result.isDone() && clip.timeline.awaitTail(System.nanoTime(), clip.pending)) return;
        } catch (RuntimeException error) {
            System.getLogger("Minemories").log(System.Logger.Level.WARNING, "尾帧读回失败", error);
        }
        finishing = null;
        clip.missedTail = clip.pending > 0;
        try {
            clip.writer.stop(clip.timeline.frames());
        } finally {
            for (var read : clip.buffers) if (read != null) read.buffer.close();
            if (clip.target != null) clip.target.destroyBuffers();
        }
    }
}
