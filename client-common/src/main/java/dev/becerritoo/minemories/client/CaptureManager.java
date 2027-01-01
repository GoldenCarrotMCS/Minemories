package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.becerritoo.minemories.common.PhotoProfile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.network.chat.Component;
import org.joml.Matrix4f;

/** 协调截图、隐藏和恢复 HUD，并把原图交给预览界面。 */
public final class CaptureManager {
    private static final System.Logger LOGGER = System.getLogger("Minemories");
    static void trace(String stage) { LOGGER.log(System.Logger.Level.INFO, "相机采集 · " + stage); }

    private static final AtomicBoolean CAPTURING = new AtomicBoolean();
    private static volatile boolean waitingForCleanFrame;
    private static volatile boolean previousHudHidden;
    private static volatile String captureToken = "";
    private static volatile long captureSequence;

    private static volatile Exposure exposure;
    private static Shot armed;
    private static ViewfinderMeter.Reference reference;
    private static int session;
    private static net.minecraft.world.item.ItemStack camera;
    private static int slot;
    static Revisit.Mark captureMark;
    private static net.minecraft.client.multiplayer.ClientLevel world;

    static void arm(int id, RearRequest.Snapshot snapshot) {
        session = id;
        armed = snapshot.shot();
        reference = MinemoriesClient.config().cameraOrientation == CaptureOrientation.AUTO ? snapshot.reference() : null;
    }
    public static void disconnect(Minecraft client) {
        captureMark = null;
        armed = null;
        reference = null;
        cancelWaiting(client);
    }

    static boolean reading(Exposure owner) {
        return waitingForCleanFrame && exposure == owner && owner.reading;
    }

    static Exposure ready() {
        var current = exposure;
        return waitingForCleanFrame && current != null && current.due(System.nanoTime()) ? current : null;
    }
    static void fail(RuntimeException failure) {
        var client = Minecraft.getInstance();
        cancelWaiting(client);
        notifyFailure(client, failure);
    }

    private CaptureManager() {
    }

    static boolean busy() { return CAPTURING.get(); }

    public static boolean start(Minecraft client) {
        return start(client, "");
    }

    public static boolean start(Minecraft client, String cameraCaptureToken) {
        // 匹配的真实令牌可能先于可选 SHOOTING 通知到达，先释放对应背屏再检查 GUI。
        if (cameraCaptureToken != null && !cameraCaptureToken.isEmpty()
                && client.gui.screen() instanceof RearScreen screen && !busy() && CameraAimController.sameCamera(client))
            screen.receiveTrigger(cameraCaptureToken);
        if (client.player == null || client.level == null || client.gui.screen() != null) {
            return false;
        }
        if (!CAPTURING.compareAndSet(false, true)) {
            return true;
        }
        long sequence = ++captureSequence;
        captureToken = cameraCaptureToken == null ? "" : cameraCaptureToken;
        if (!captureToken.isEmpty()) {
            boolean rear = armed != null && RearRequest.matchesTrigger(session, captureToken);
            var mode = MinemoriesClient.config().photoCaptureMode;
            exposure = rear ? new Exposure(armed, GpuViewfinder.orientation(), reference, mode.safe()) : null;
            trace("收到快门 · " + (rear ? "背屏" : "普通") + " · " + mode + " · 兼容=" + mode.safe());
            armed = null;
            reference = null;
            camera = client.player.getMainHandItem().copy();
            slot = client.player.getInventory().getSelectedSlot();
            world = client.level;
            captureMark = Revisit.mark(client, PhotoProfile.fromToken(captureToken).optics().mm());
        }
        if (!captureToken.isEmpty() || CameraAimController.isAimingCamera(client) || MinemoriesClient.config().cleanHud) {
            previousHudHidden = client.gui.hud.isHidden();
            if (!previousHudHidden) {
                client.gui.hud.toggle();
            }
            waitingForCleanFrame = true;
        } else {
            captureFramebuffer(client, sequence, null);
        }
        return true;
    }

    // 面板和定时快门触发时，玩家可能已放下相机。以拍摄令牌确定这一帧的视场。
    public static double renderingLens(Minecraft client) {
        if (waitingForCleanFrame && !captureToken.isEmpty()) return PhotoProfile.fromToken(captureToken).optics().mm();
        if (!client.options.getCameraType().isFirstPerson()) return 35;
        if (client.gui.screen() instanceof RearScreen rear) return rear.projectionMm();
        return CameraAimController.isAimingCamera(client) ? CameraAimController.focalLength() : 35;
    }

    public static boolean safeWorld() {
        var run = exposure;
        return waitingForCleanFrame && run != null && run.safe;
    }

    /** 相机令牌只从世界帧采集。等待普通干净 F2 时也跳过 EVF，但保留帧尾截图时机。 */
    public static boolean captureWorld(Minecraft client, Matrix4f projection) {
        if (!waitingForCleanFrame) return false;
        if (!captureToken.isEmpty() && (exposure == null || PhotoTarget.current() != null
                || safeWorld() && ready() != null)) finishWaiting(client, projection);
        return true;
    }

    public static void afterFrameRendered(Minecraft client) {
        if (!waitingForCleanFrame) return;
        if (captureToken.isEmpty()) finishWaiting(client, null);
        else if (!valid(client)) cancelWaiting(client);
    }

    private static boolean valid(Minecraft client) {
        return client.level == world && client.player != null && client.player.isAlive() && client.gui.screen() == null
                && client.isWindowActive() && (exposure == null || !exposure.expired(System.nanoTime()))
                && client.player.getInventory().getSelectedSlot() == slot
                && net.minecraft.world.item.ItemStack.matches(camera, client.player.getMainHandItem());
    }

    private static void finishWaiting(Minecraft client, Matrix4f projection) {
        if (client.level == null || client.player == null || client.gui.screen() != null) {
            cancelWaiting(client);
            return;
        }
        if (projection != null && !valid(client)) { cancelWaiting(client); return; }
        if (exposure == null) restoreHud(client);
        captureFramebuffer(client, captureSequence, projection);
    }

    public static void cancelWaiting(Minecraft client) {
        if (!waitingForCleanFrame) return;
        ++captureSequence;
        restoreHud(client);
        captureToken = "";
        CAPTURING.set(false);
    }

    private static void restoreHud(Minecraft client) {
        waitingForCleanFrame = false;
        exposure = null;
        world = null;
        camera = null;
        if (client.gui.hud.isHidden() != previousHudHidden) client.gui.hud.toggle();
    }

    private static void captureFramebuffer(Minecraft client, long sequence, Matrix4f projection) {
        String token = captureToken;
        PhotoProfile profile = token.isEmpty() ? PhotoProfile.CLEAR : PhotoProfile.fromToken(token);
        PendingCapture pending = null;
        try {
            // 在提交 GPU 回读前保存同一快门时刻的稀疏回退，异步失败时不得读取新的机位或世界。
            var run = exposure;
            long now = System.nanoTime();
            boolean last = run == null || run.finalFrame(now);
            if (run != null) run.reading = true;
            boolean align = run != null && run.shot.drive().align();
            boolean focus = last && projection != null && profile.optics().depthOfField(profile.settings());
            boolean safe = run != null ? run.safe : !token.isEmpty() && MinemoriesClient.config().photoCaptureMode.safe();
            boolean needsDepth = !safe && (align || focus);
            if (safe && focus && run != null) {
                var window = client.gameRenderer.mainRenderTarget();
                projection = run.shot.projection(projection, window.width / (double) window.height);
            }
            // 41×25 的回退射线可用于景深，不足以判断运动遮挡，不能冒充逐帧 GPU 深度。
            DepthPlane fallback = focus && !align ? FocusPlane.capture(client, projection, run == null ? Shot.DEFAULT : run.shot) : null;
            pending = new PendingCapture(client, token, sequence, fallback, run, now, last, focus);
            if (!token.isEmpty() && (run == null || run.count == 0)) {
                var source = client.gameRenderer.mainRenderTarget();
                trace("读回前 · " + source.width + "×" + source.height
                        + (needsDepth ? " · GPU 深度" : focus ? " · 射线景深" : " · 仅颜色"));
            }
            boolean depthScheduled = needsDepth && GpuDepthPlane.capture(client.gameRenderer.mainRenderTarget(),
                    projection, pending::depthReady);
            if (!depthScheduled) {
                pending.depthReady(fallback);
            }
            if (safe) trace("提交窗口颜色截图");
            if (run != null && run.shot.large()) PhotoTarget.readLarge(run, pending::imageReady);
            else Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), pending::imageReady);
        } catch (RuntimeException exception) {
            if (pending != null) pending.cancel();
            if (waitingForCleanFrame) restoreHud(client);
            CAPTURING.set(false);
            if (sequence == captureSequence) captureToken = "";
            notifyFailure(client, exception);
        }
    }

    private static final class PendingCapture {
        private final Minecraft client;
        private final String token;
        private final long sequence;
        private final DepthPlane fallback;
        private NativeImage image;
        private DepthPlane plane;
        private boolean imageReady;
        private boolean depthReady;
        private boolean finished;

        private final Exposure run;
        private final long now;
        private final boolean last, focus;
        private final FrameAlignment.Pose pose;
        private final CaptureOrientation singleOrientation;
        private PendingCapture(Minecraft client, String token, long sequence, DepthPlane fallback, Exposure run,
                               long now, boolean last, boolean focus) {
            this.pose = PhotoTarget.pose();
            this.singleOrientation = token.isEmpty() ? CaptureOrientation.NORMAL : GpuViewfinder.orientation();
            this.focus = focus;
            this.run = run;
            this.now = now;
            this.last = last;
            this.client = client;
            this.token = token;
            this.sequence = sequence;
            this.fallback = fallback;
        }

        private synchronized void imageReady(NativeImage image) {
            if (finished) {
                image.close();
                return;
            }
            if (!token.isEmpty() && (run == null || run.count == 0))
                trace("颜色已返回 · " + image.getWidth() + "×" + image.getHeight());
            this.image = image;
            imageReady = true;
            finishIfReady();
        }

        private synchronized void depthReady(DepthPlane plane) {
            if (finished) return;
            this.plane = plane == null ? fallback : plane;
            depthReady = true;
            finishIfReady();
        }

        private synchronized void cancel() {
            finished = true;
            if (image != null) {
                image.close();
                image = null;
            }
        }

        private void finishIfReady() {
            if (!imageReady || !depthReady || finished) return;
            finished = true;
            NativeImage result = image;
            DepthPlane resultPlane = plane;
            image = null;
            if (sequence != captureSequence) { result.close(); return; }
            if (token.isEmpty()) { onImage(client, result, resultPlane, token, sequence, null); return; }
            if (run != null && last) {
                run.processing(System.nanoTime());
                client.execute(() -> {
                    if (sequence == captureSequence && exposure == run && !previousHudHidden && client.gui.hud.isHidden())
                        client.gui.hud.toggle();
                });
            }
            java.util.concurrent.CompletableFuture.runAsync(() -> process(result, resultPlane));
        }

        private void process(NativeImage result, DepthPlane resultPlane) {
            try {
                if (run != null && run.safe) result = crop(result, run.shot.format());
                var orientation = run == null ? singleOrientation
                        : run.orientation(now, result.getWidth(), result.getHeight(), result::getPixel);
                orientation.correct(result.getPixelBytes(), result.getWidth(), result.getHeight());
                // 射线回退本来就是屏幕坐标，不跟随 GPU 行序转换。
                if (resultPlane instanceof GpuDepthPlane gpu) gpu.orient(orientation);
                if (run == null) { onImage(client, result, resultPlane, token, sequence, null); return; }
                Exposure.Result data = null;
                if (run.shot.drive() != Shot.Drive.SINGLE) {
                    int[] pixels = result.getPixels();
                    run.add(pixels, now, pose, resultPlane instanceof GpuDepthPlane gpu ? gpu : null);
                    if (!last) { result.close(); run.reading = false; return; }
                    data = run.finish(pixels, result.getWidth(), result.getHeight());
                    for (int y = 0, i = 0; y < result.getHeight(); y++)
                        for (int x = 0; x < result.getWidth(); x++) result.setPixel(x, y, pixels[i++]);
                } else {
                    if (run.shot.large()) StripReadback.opaque(result.getPixelBytes());
                    data = new Exposure.Result(run.shot, 1, 0, null, 0);
                }
                DepthPlane output = run.shot.drive().align() ? run.reference() : resultPlane;
                onImage(client, result, focus ? output : null, token, sequence, data);
            } catch (RuntimeException error) {
                result.close();
                client.execute(() -> { if (sequence == captureSequence) fail(error); });
            }
        }
    }

    private static NativeImage crop(NativeImage source, Shot.Format format) {
        var crop = PhotoCrop.fit(format, source.getWidth(), source.getHeight());
        trace("窗口 " + source.getWidth() + "×" + source.getHeight() + " · " + crop.description());
        if (crop.unchanged(source.getWidth(), source.getHeight())) return source;
        var output = new NativeImage(crop.width(), crop.height(), false);
        try {
            crop.copy(source.getPixelBytes(), source.getWidth(), output.getPixelBytes());
        } catch (RuntimeException error) {
            output.close();
            throw error;
        }
        source.close();
        return output;
    }

    /** 通过临时文件取得 PNG 字节；成功打开预览后由界面负责释放原图。 */
    private static void onImage(Minecraft client, NativeImage image, DepthPlane plane, String token, long sequence, Exposure.Result data) {
        if (sequence != captureSequence) {
            image.close();
            return;
        }
        Path temporary = null;
        try {
            boolean black = !token.isEmpty() && CapturePixels.allBlack(image.getPixelBytes());
            if (black) trace("颜色读回全黑 · " + image.getWidth() + "×" + image.getHeight());
            if (!token.isEmpty()) trace("编码 PNG · " + image.getWidth() + "×" + image.getHeight());
            temporary = Files.createTempFile("minemories-preview-", ".png");
            image.writeToFile(temporary);
            byte[] bytes = Files.readAllBytes(temporary);
            PhotoData photo = new PhotoData(bytes, image.getWidth(), image.getHeight(),
                    System.currentTimeMillis(), token, plane, data);
            // 实体相机在后台生成成片，原始数据独立保留给 Linear DNG。
            boolean enhance = MinemoriesClient.config().naturalFinish;
            PhotoData rendered;
            NativeImage preview;
            if (enhance && photo.cameraCapture() && photo.profile().equals(PhotoProfile.CLEAR)) {
                NaturalFinish.applyRgba(image.getPixelBytes(), photo.width(), photo.height());
                image.writeToFile(temporary);
                rendered = new PhotoData(Files.readAllBytes(temporary), photo.width(), photo.height(),
                        photo.capturedAtEpochMillis(), token, null, data);
                preview = image;
            } else {
                rendered = PhotoLab.capture(photo, enhance);
                preview = rendered == photo ? image : NativeImage.read(rendered.pngBytes());
                if (preview != image) image.close();
            }
            var config = MinemoriesClient.config();
            PhotoData base = rendered;
            PhotoEdit recipe = photo.cameraCapture() ? config.recipe : PhotoEdit.NONE;
            PhotoData finished;
            NativeImage shown;
            try {
                finished = recipe.render(base);
                shown = finished == base ? preview : NativeImage.read(finished.pngBytes());
            } catch (IOException | RuntimeException failure) {
                if (preview != image) preview.close();
                throw failure;
            }
            if (shown != preview) preview.close();
            client.execute(() -> {
                if (sequence != captureSequence) {
                    shown.close();
                    return;
                }
                if (data != null && !valid(client)) { shown.close(); cancelWaiting(client); return; }
                if (waitingForCleanFrame) restoreHud(client);
                captureToken = "";
                CAPTURING.set(false);
                if (client.player == null || client.level == null) {
                    shown.close();
                    return;
                }
                if (!token.isEmpty()) trace("打开照片预览");
                if (black) client.player.sendSystemMessage(Component.literal("§e原图全黑，请检查预览后再保存。"));
                client.gui.setScreen(new PreviewScreen(finished, shown, photo, photo.profile(), "", base, recipe));
            });
        } catch (IOException | RuntimeException exception) {
            image.close();
            client.execute(() -> {
                if (sequence != captureSequence) return;
                if (waitingForCleanFrame) cancelWaiting(client);
                else CAPTURING.set(false);
                notifyFailure(client, exception);
            });
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static void notifyFailure(Minecraft client, Exception failure) {
        System.getLogger("Minemories").log(System.Logger.Level.WARNING, "截图失败", failure);
        client.execute(() -> {
            if (client.player != null) {
                client.player.sendSystemMessage(Component.literal(failure instanceof FrameAlignment.Failure
                        ? "§e" + failure.getMessage() : "§c无法拍摄，请稍后重试。"));
            }
        });
    }
}
