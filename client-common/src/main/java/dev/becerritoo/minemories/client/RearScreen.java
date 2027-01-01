package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.becerritoo.minemories.client.net.NetworkBridge;
import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.common.ClipName;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Button;
import dev.becerritoo.minemories.common.WideFrame;
import java.util.UUID;
import java.nio.file.Path;
import dev.becerritoo.minemories.common.CaptureSettings;
import dev.becerritoo.minemories.common.DialLimiter;
import dev.becerritoo.minemories.common.FilmStock;
import dev.becerritoo.minemories.common.Protocol.Dial;
import dev.becerritoo.minemories.common.Protocol.RearAction;
import dev.becerritoo.minemories.client.RearLayout.Box;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;

/** 中央区域由世界渲染通道填充。背屏本身只提交边框、按钮和取景辅助。 */
final class RearScreen extends Screen {
    private static final System.Logger LOGGER = System.getLogger("Minemories");
    private static final int BODY = 0xff101418, EDGE = 0xff394149, PANEL = 0xff20272d,
            GOLD = 0xffffc56b, MINT = 0xff66e6c4, WHITE = 0xffedf4f8, DIM = 0xffa3b3bc;
    private final DialLimiter steps = new DialLimiter(5);
    private final RearRequest request = new RearRequest();
    private final int session, slot;
    private final boolean safe = MinemoriesClient.config().photoCaptureMode.safe();
    private static final net.minecraft.resources.Identifier HOUSING =
            net.minecraft.resources.Identifier.fromNamespaceAndPath("minemories", "textures/gui/mira.png");
    private RearLayout layout;
    private int selected = 4;
    private MouseButtonEvent tap;
    private Protocol.RearState state;
    private Protocol.BodyState bodyState;
    private MouseButtonEvent dragPoint;
    private boolean immersive, previousFull, ignoreWarp, immersionKey;
    private HalfPress half;
    private Shot beforeClip;
    private static final net.minecraft.resources.Identifier GHOST = net.minecraft.resources.Identifier.fromNamespaceAndPath("minemories", "revisit");
    private Revisit.Pose reference;
    private int ghostWidth, ghostHeight, generation;
    private boolean ghostLoading;
    private record Ghost(Revisit.Pose pose, com.mojang.blaze3d.platform.NativeImage image) {}

    private void clearGhost() {
        generation++;
        if (reference != null) minecraft.getTextureManager().release(GHOST);
        reference = null;
    }

    private void overlay() {
        if (reference != null) { clearGhost(); return; }
        var here = Revisit.mark(minecraft, CameraAimController.focalLength());
        if (here == null || beforeClip != null) { warn("请连接服务器后在拍照模式加载机位"); return; }
        if (ghostLoading) { warn("正在读取机位，请稍等"); return; }
        ghostLoading = true;
        int ticket = ++generation;
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                var ref = Revisit.overlay(here.file());
                var src = ref.image();
                var image = new com.mojang.blaze3d.platform.NativeImage(src.getWidth(), src.getHeight(), false);
                try {
                    for (int y = 0; y < src.getHeight(); y++) for (int x = 0; x < src.getWidth(); x++)
                        image.setPixel(x, y, src.getRGB(x, y));
                    return new Ghost(ref.pose(), image);
                } catch (RuntimeException | Error e) { image.close(); throw e; }
            } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
        }, net.minecraft.util.Util.ioPool()).whenComplete((ref, error) -> minecraft.execute(() -> {
            ghostLoading = false;
            if (generation != ticket || minecraft.gui.screen() != this || beforeClip != null) {
                if (ref != null) ref.image().close();
                return;
            }
            if (error != null) { warn("未找到可用参考图，请先在成片预览记机位"); return; }
            ghostWidth = ref.image().getWidth(); ghostHeight = ref.image().getHeight();
            minecraft.getTextureManager().register(GHOST, new net.minecraft.client.renderer.texture.DynamicTexture(
                    () -> "MIRA reference", ref.image()));
            reference = ref.pose();
        }));
    }

    private void ghost(GuiGraphicsExtractor g, Box live) {
        if (reference == null || beforeClip != null || minecraft.player == null) return;
        var pl = minecraft.player;
        double scale = Math.min(live.w() / (double) ghostWidth, live.h() / (double) ghostHeight);
        int w = (int) Math.round(ghostWidth * scale), h = (int) Math.round(ghostHeight * scale);
        g.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, GHOST,
                live.x() + (live.w() - w) / 2, live.y() + (live.h() - h) / 2, 0, 0, w, h,
                ghostWidth, ghostHeight, ghostWidth, ghostHeight, 0x70ffffff);
        String guide = reference.guide(new Revisit.Pose(pl.getX(), pl.getY(), pl.getZ(), pl.getYRot(), pl.getXRot(), CameraAimController.focalLength()));
        g.centeredText(font, font.plainSubstrByWidth(guide, live.w()), live.x() + live.w() / 2, live.y() + live.h() / 2 + 16, GOLD);
    }
    private Shot photoSettings;
    private boolean startInMovieMode = true;
    record PanelState(Shot photo, boolean movie, CinemaFrame matte, CameraPan.Drive drive) {}

    void restorePanel(PanelState panel) {
        startInMovieMode = panel.movie();
        matte = panel.matte();
        drive = panel.drive();
        configure(panel.photo());
    }
    private CinemaFrame matte = CinemaFrame.WIDE;
    private CameraPan.Drive drive = CameraPan.Drive.FREE;
    final CinemaRig rig = new CinemaRig();
    private int interval;
    private double pull = -1;
    int interval() { return interval; }
    double movieFocus(double fallback) {
        return rig.focus(pull < 0 ? fallback : pull == 0 ? Double.POSITIVE_INFINITY : 1 / pull);
    }
    void lostSubject() {
        stopClip();
        rig.reset();
        pan.stationary(false);
        warn("主体已离开或被遮挡，追踪结束");
    }
    private final CameraPan pan = new CameraPan();
    private double zoomMm;
    private double projectedMm;
    private final TurnSmoother smoother = new TurnSmoother();
    private final java.util.Set<Integer> motionKeys = new java.util.HashSet<>();
    private net.minecraft.world.entity.LivingEntity subject;
    private RearRequest.Snapshot requestedShot;
    private ViewfinderMeter.Reference halfReference;
    private boolean turned, finished, preferencesChanged;
    private long lastReply, nextRefresh, waitingSince;
    private Shot shot = Shot.DEFAULT;
    private String notice;
    private long noticeUntil;
    void warn(String message) {
        notice = message;
        noticeUntil = System.nanoTime() + 3_000_000_000L;
    }
    Shot shot() { return shot; }
    boolean filming() { return beforeClip != null; }

    void configure(Shot value) {
        if (safe) value = PhotoCaptureMode.single(value);
        if (value != shot) notice = null;
        shot = value;
        if (state != null) {
            var profile = state.camera().profile();
            if (profile.settings().focus() == CaptureSettings.Focus.AFS) {
                if (shot.lock() < 0 && (shot.u() != .5 || shot.v() != .5)) lockPoint();
            } else if (shot.lock() >= 0) shot = shot.locked(-1);
            CameraAimController.setStatus(new Protocol.CameraStatus(shot.focused(profile), state.camera().frames(),
                    state.camera().durability(), state.camera().maximum()));
        }
    }

    private void lockPoint() {
        double range = FocusPlane.measure(minecraft, shot);
        shot = shot.locked(HalfPress.distance(range));
    }

    private void aid(int key) {
        notice = null;
        if (key != InputConstants.KEY_B) {
            CameraAimController.aid(key);
            if (layout.full()) warn(key == InputConstants.KEY_V ? displayTitle() : gridTitle());
            return;
        }
        if (beforeClip != null) { warn("请先停止短片再切换画幅"); return; }
        if (movieMode()) {
            matte = matte.next();
            warn(matte == CinemaFrame.WIDE ? "16:9 · 无遮幅" : matte.title + ":1 · 黑边写入短片");
            return;
        }
        var formats = Shot.Format.values();
        var next = new Shot(formats[(shot.format().ordinal() + 1) % formats.length],
                shot.scale(), shot.drive(), .5, .5, -1, shot.aeLock());
        if (applyOutput(next) && (safe || layout.full())) warn(shot.format().title + " · " + dimensions());
    }

    private static String displayTitle() {
        return switch (CameraAimController.display()) {
            case 0 -> "峰值"; case 1 -> "高光"; default -> "简洁";
        };
    }

    private static String gridTitle() {
        if (CameraAimController.display() == 2) return "构图关";
        return switch (CameraAimController.grid()) {
            case 0 -> "三分线"; case 1 -> "黄金线"; case 2 -> "对角线"; default -> "构图关";
        };
    }

    RearScreen(int session, int slot) {
        super(Component.literal("MIRA"));
        this.session = session;
        this.slot = slot;
    }

    @Override protected void init() {
        if (layout == null && safe) {
            shot = Shot.DEFAULT;
            warn(dimensions());
        } else if (layout == null) {
            int scale = MinemoriesClient.config().rearScale;
            var candidate = new Shot(Shot.Format.WIDE, scale == 0 ? 2 : scale, Shot.Drive.SINGLE, .5, .5, -1);
            if (PhotoTarget.sizeProblem(candidate, minecraft.gameRenderer) == null) shot = candidate;
            else warn("当前设备或内存余量不足，本次使用 HD");
        }
        var rear = RearLayout.fit(width, height);
        layout = layout != null && layout.full() ? rear.fullScreen() : rear;
        tap = dragPoint = null;
        turned = false;
        boolean open = editingTitle();
        String draft = open ? titleBox.getValue() : "";
        titleBox = addRenderableWidget(new EditBox(font, width / 2 - 115, height / 2 - 10, 230, 20,
                Component.literal("本地录像片名")));
        titleBox.setMaxLength(ClipName.LIMIT);
        titleBox.setValue(draft);
        saveName = addRenderableWidget(Button.builder(Component.literal("保存"), b -> renameLocal())
                .bounds(width / 2 - 115, height / 2 + 19, 110, 20).build());
        cancelName = addRenderableWidget(Button.builder(Component.literal("取消"), b -> showTitle(false))
                .bounds(width / 2 + 5, height / 2 + 19, 110, 20).build());
        showTitle(open);
        if (open && listing) saveName.active = cancelName.active = titleBox.active = false;
    }

    RearLayout layout() { return layout; }

    void bodyState(Protocol.BodyState value) {
        if (value.session() != session) return;
        boolean first = bodyState == null;
        bodyState = value;
        if (first && startInMovieMode && cinema() && !request.busy() && beforeClip == null) switchMode();
    }

    private boolean cinema() {
        return bodyState != null && bodyState.body().model() == dev.becerritoo.minemories.common.CameraBody.Model.MIRA_C;
    }

    private boolean movieMode() { return photoSettings != null; }
    CinemaFrame framing() { return movieMode() ? matte : CinemaFrame.WIDE; }

    private void switchMode() {
        if (!cinema()) return;
        if (beforeClip != null || half != null || waitingSince != 0) {
            warn("请停止录制、松开半按并等待拨盘确认");
            return;
        }
        freezeTurn();
        if (movieMode()) {
            var original = photoSettings;
            photoSettings = null;
            configure(original.afterClip(shot));
            warn("照片 · F 返回电影机");
        } else {
            photoSettings = shot;
            configure(shot.forClip());
            warn("MIRA C · 快门录像 · F 拍照 · B 遮幅");
        }
    }

    private boolean manualMovie() { return !rig.selected() && drive == CameraPan.Drive.FREE; }

    private CameraPan.Drive pacing() {
        return movieMode() && drive != CameraPan.Drive.FREE ? drive : CameraPan.Drive.SMOOTH;
    }

    private boolean maintenance() {
        return !movieMode() && bodyState != null && bodyState.enabled() && bodyState.body().problem(1) != null;
    }

    void confirm(Protocol.RearState value) {
        if (value.session() != session) return;
        var profile = value.camera().profile();
        if (pan.active() && pan.zoom() && !profile.optics().spec().isZoom()) {
            stopClip();
            warn("变焦镜头已移除 · 运镜停止");
        }
        if (half != null && !profile.equals(state.camera().profile())) releaseHalf();
        if (shot.aeLock() != null && (!Shot.canLock(profile) || state == null
                || state.camera().profile().settings().meter() != profile.settings().meter()
                || !state.camera().profile().optics().equals(profile.optics()))) {
            shot = shot.exposure(null);
            warn("曝光参数已变更 · AE-L 已解除");
        }
        state = value;
        waitingSince = 0;
        lastReply = System.nanoTime();
        nextRefresh = lastReply + 30_000_000_000L;
        configure(shot);
        CameraAimController.setDialState(value.dials());
    }

    private boolean send(RearAction action, Protocol.DialStep step) {
        if (NetworkBridge.cameraControl(new Protocol.RearControl(session, slot, action, step).encode())) return true;
        warn("相机指令发送失败，请检查连接");
        return false;
    }

    void notice(Protocol.RearHint hint) {
        boolean shooting = request.shooting();
        if (request.accept(hint)) {
            complete(RearAction.SHOOT);
            return;
        }
        if (shooting && !request.busy()) LOGGER.log(System.Logger.Level.WARNING, "背屏快门被拒绝 · " + hint);
        if (hint == Protocol.RearHint.READY || hint == Protocol.RearHint.SHOOTING) return;
        waitingSince = 0;
        warn(hint.text);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void extractBackground(GuiGraphicsExtractor g, int mx, int my, float partial) { }

    private final UUID videoSession = UUID.randomUUID();
    private long checkVideo, authorizedUntil, chosenUntil;
    private Path chosen;
    private EditBox titleBox;
    private Button saveName, cancelName;
    private String titleHint = "";

    boolean editingTitle() { return titleBox != null && titleBox.visible; }

    private void showTitle(boolean open) {
        titleBox.visible = saveName.visible = cancelName.visible = open;
        if (open) setInitialFocus(titleBox);
        else setFocused(null);
    }

    void recorded(Path path) {
        chosen = path;
        chosenUntil = 0; // 保存后允许直接改名，上传仍需确认选片。
    }

    private void editLocal() {
        if (listing || beforeClip != null || half != null || ClipCapture.saving() || VideoClient.uploading()) {
            warn("请等待录制或上传结束");
            return;
        }
        if (chosen == null) { warn("请先按 Y 选片，再按 F7 改名"); return; }
        if (immersive) toggleImmersion();
        freezeTurn();
        titleBox.setValue(LocalClip.read(chosen).title());
        titleHint = "本地片名 · 最多 24 字 · 不影响已上传副本";
        showTitle(true);
    }

    private void renameLocal() {
        if (listing) return;
        String title = titleBox.getValue().strip();
        if (!ClipName.valid(title)) { titleHint = "请输入有效片名，避免特殊符号"; return; }
        var source = chosen;
        var folder = minecraft.gameDirectory.toPath().resolve("screenshots/minemories/clips");
        listing = true;
        titleHint = "正在保存…";
        saveName.active = cancelName.active = titleBox.active = false;
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try { return LocalClip.rename(folder, source, title); }
            catch (java.io.IOException e) { throw new java.util.concurrent.CompletionException(e); }
        }).whenComplete((path, error) -> minecraft.execute(() -> {
            listing = false;
            saveName.active = cancelName.active = titleBox.active = true;
            if (error != null) {
                titleHint = error.getCause() instanceof java.nio.file.FileAlreadyExistsException
                        ? "已有同名录像，请换一个名字" : "改名失败，请检查文件是否被占用";
                return;
            }
            chosen = path;
            showTitle(false);
            selectedClip();
        }));
    }

    private void selectedClip() {
        var label = LocalClip.read(chosen);
        warn("《" + label.title() + "》 · " + label.author() + " · " + projectionLabel());
        chosenUntil = noticeUntil = System.nanoTime() + 10_000_000_000L;
    }

    private boolean listing, videoChecked, wideAvailable, hdAvailable, economy, hdSelected;

    void videoCapability(UUID key, boolean hd) {
        if (!videoSession.equals(key)) return;
        wideAvailable = true;
        hdAvailable = hd;
    }

    private WideFrame projectionFormat() {
        if (economy || !wideAvailable) return null;
        return hdSelected && hdAvailable ? WideFrame.HD : WideFrame.WIDE;
    }

    private String projectionLabel() {
        var format = projectionFormat();
        return format == null ? "180p" : format.height + "p";
    }

    private void toggleQuality() {
        if (!wideAvailable) { warn("360p 放映需要 dev.62 或更新插件"); return; }
        boolean nextHd = hdAvailable && !hdSelected && !economy;
        economy = !economy && !nextHd;
        hdSelected = nextHd;
        warn((hdSelected ? "高清副本 · 流量较大 " : economy ? "节流副本 " : "标准副本 ")
                + projectionLabel() + " · Ctrl+Y 切换");
        if (chosen != null) chosenUntil = System.nanoTime() + 10_000_000_000L;
    }

    void videoAccess(UUID key, boolean granted) {
        if (videoSession.equals(key)) {
            videoChecked = true;
            if (!granted) wideAvailable = hdAvailable = false;
            if (hdSelected && !hdAvailable) {
                hdSelected = false;
                chosen = null;
                warn("本服当前不提供 720p，请重新选片");
            }
            authorizedUntil = granted ? System.nanoTime() + 6_000_000_000L : 0;
        }
    }

    boolean mayRecord() {
        if (minecraft.hasSingleplayerServer() || (authorizedUntil != 0 && System.nanoTime() < authorizedUntil)) return true;
        warn(!videoChecked ? "等待服务器确认录像权限，请稍后再试" : "未获录像授权 · 需要 video.record");
        return false;
    }

    private void chooseClip(boolean confirm) {
        if (beforeClip != null || listing || !mayRecord()) return;
        if (confirm) {
            if (chosen == null || System.nanoTime() >= chosenUntil) { warn("请先按 Y 选择短片"); return; }
            VideoClient.upload(this, chosen, projectionFormat());
            chosen = null;
            return;
        }
        listing = true;
        boolean first = chosenUntil == 0;
        chosenUntil = 0;
        var directory = minecraft.gameDirectory.toPath().resolve("screenshots/minemories/clips");
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try { return ProjectionCopy.choices(directory); }
            catch (java.io.IOException failed) { return java.util.List.<Path>of(); }
        }).whenComplete((files, error) -> minecraft.execute(() -> {
            listing = false;
            if (minecraft.gui.screen() != this) return;
            if (error != null || files.isEmpty()) { warn("没有可上传的 MIRA 短片"); return; }
            int index = chosen == null || first ? 0 : (files.indexOf(chosen) + 1) % files.size();
            chosen = files.get(index);
            selectedClip();
        }));
    }

    private void toggleClip() {
        if (beforeClip != null) { stopClip(); return; }
        if (clipReady()) ClipCapture.begin(minecraft, this, null);
    }

    private boolean clipReady() {
        if (half != null || waitingSince != 0) { warn("请松开半按，等待拨盘确认"); return false; }
        if (GpuViewfinder.unavailable()) { warn("GPU 取景不可用"); return false; }
        return CameraAimController.sameCamera(minecraft);
    }

    private void motionKey(int key) {
        if (pan.active()) {
            if (key == (pan.preview() ? InputConstants.KEY_P : InputConstants.KEY_N))
                stopClip();
            else warn("运镜中 · C 停止");
            return;
        }
        if (!CameraAimController.sameCamera(minecraft)) return;
        if (key == InputConstants.KEY_H) {
            smoother.reset();
            var config = MinemoriesClient.config();
            config.rearStabilization = !config.rearStabilization;
            preferencesChanged = true;
            warn(config.rearStabilization ? "转向防抖已开启" : "转向防抖已关闭");
            return;
        }
        if (beforeClip != null) { warn("请先按 C 停止录制"); return; }
        if (!clipReady()) return;
        switch (key) {
            case InputConstants.KEY_Z -> {
                interval = switch (interval) { case 0 -> 1; case 1 -> 2; case 2 -> 5; case 5 -> 10; default -> 0; };
                warn(interval == 0 ? "恢复实时录像" : "每 " + interval + " 秒一帧 · C 开始延时摄影");
            }
            case InputConstants.KEY_D, InputConstants.KEY_Q -> {
                freezeTurn();
                warn(rig.select(minecraft, shot, key == InputConstants.KEY_Q));
                pan.stationary(rig.selected());
            }
            case InputConstants.KEY_J, InputConstants.KEY_K, InputConstants.KEY_M -> {
                rig.reset();
                pan.stationary(false);
                freezeTurn();
                var player = minecraft.player;
                var mark = CameraPan.Angle.mark(player.getYRot(), player.getXRot(), state.camera().profile().optics().spec())
                        .focused(FocusPlane.measure(minecraft, shot));
                warn(key == InputConstants.KEY_M ? pan.insert(mark) : pan.edit(key == InputConstants.KEY_J, mark));
            }
            case InputConstants.KEY_U -> warn(pan.undo());
            case InputConstants.KEY_X -> {
                rig.reset();
                pan.stationary(false);
                pan.clear();
                warn("已清除全部运镜点");
            }
            case InputConstants.KEY_T -> {
                pan.cycle();
                warn("整段 " + pan.seconds() + " 秒 · T 切换时长");
            }
            case InputConstants.KEY_P, InputConstants.KEY_N -> {
                if (rig.selected() && !rig.prepare(minecraft, shot)) {
                    warn("请使用第一人称并重新对准主体");
                    return;
                }
                String problem = pan.problem(state.camera().profile().optics().spec());
                if (problem != null) { warn(problem); return; }
                if (key == InputConstants.KEY_N) ClipCapture.begin(minecraft, this, pan);
                else {
                    enterWide();
                    long now = System.nanoTime();
                    pan.begin(true, now, pacing());
                    motionFrame(now);
                }
            }
        }
    }

    private void enterWide() {
        freezeTurn();
        beforeClip = shot;
        configure(shot.forClip());
    }

    void clipStarted(boolean automatic) {
        enterWide();
        if (automatic) pan.begin(false, System.nanoTime(), pacing());
        var source = minecraft.gameRenderer.mainRenderTarget();
        if (!automatic && interval > 0) { warn("延时摄影 · 每 " + interval + " 秒一帧 · C 完成"); return; }
        warn(source.width < MjpegAvi.WIDTH || source.height < MjpegAvi.HEIGHT
                ? "本地无声 · 当前窗口放大至 1080p" : "本地无声短片 · 1080p 60 FPS");
    }

    boolean armingPan() { return pan.arming(); }

    void panReady(long start) {
        pan.writerReady(start);
        motionFrame(start);
    }

    private void stopClip() {
        if (pan.preview()) clipStopped();
        else ClipCapture.stop();
    }

    void clipStopped() {
        if (beforeClip == null) return;
        boolean preview = pan.preview();
        pan.stop();
        rig.stop();
        pull = -1;
        zoomMm = projectedMm = 0;
        smoother.reset();
        if (minecraft.player == null || minecraft.level == null || minecraft.gui.screen() != this) {
            beforeClip = null;
            return;
        }
        endDrag();
        releaseHalf();
        Shot original = beforeClip;
        beforeClip = null;
        configure(original.afterClip(shot));
        if (preview) warn("预览结束 · P 重播 · N 录制");
    }

    void savedClip(String message) {
        if (beforeClip == null && !request.busy() && (notice == null || System.nanoTime() >= noticeUntil))
            warn(message);
    }

    @Override public void removed() {
        clearGhost();
        if (beforeClip != null) stopClip();
        smoother.reset();
        releaseMouse();
        subject = null;
        half = null;
        tap = dragPoint = null;
        if (preferencesChanged) MinemoriesClient.config().save();
        if (!finished) send(RearAction.CLOSE, null);
        CameraAimController.clearAim();
    }

    @Override public void tick() {
        ClipCapture.check(minecraft);
        if (!minecraft.hasSingleplayerServer() && System.nanoTime() >= checkVideo) {
            checkVideo = System.nanoTime() + 2_000_000_000L;
            NetworkBridge.cameraControl(Video.signal(Video.HELLO, videoSession, 0));
        }
        if (beforeClip != null && !pan.preview() && !mayRecord()) stopClip();
        long now = System.nanoTime();
        if (request.busy()) {
            if (request.expired(now)) {
                String action = request.shooting() ? "快门" : "器材面板";
                LOGGER.log(System.Logger.Level.WARNING, "背屏" + action + "等待确认超时");
                onClose();
                if (minecraft.player != null) minecraft.player.sendSystemMessage(Component.literal(
                        action + "未收到确认，请检查连接后重新拿起相机。"));
            }
            return;
        }
        if (subject != null && CameraAimController.sameCamera(minecraft)) followSubject();
        if (waitingSince != 0 && now - waitingSince > 2_000_000_000L) {
            waitingSince = 0;
            warn("拨盘未收到确认，请重新拿起相机");
        }
        if (now - lastReply > 58_000_000_000L) {
            onClose();
            if (minecraft.player != null) minecraft.player.sendSystemMessage(Component.literal("背屏已超时，重新拿起相机即可打开。"));
        } else if (now >= nextRefresh && CameraAimController.sameCamera(minecraft)) {
            nextRefresh = now + 10_000_000_000L;
            send(RearAction.REFRESH, null);
        }
    }

    private void change(Dial dial, int step) {
        if (dial == null || !CameraAimController.sameCamera(minecraft)) return;
        if (dial == Dial.LENS && pan.active()) { warn("请停止运镜后再切换焦段"); return; }
        var stock = state.camera().profile().stock();
        if (dial == Dial.ISO && stock != FilmStock.INSTANT) {
            warn(stock.label() + " · 感光度固定");
            return;
        }
        long now = System.nanoTime();
        if (!steps.take(now)) { warn(Protocol.RearHint.BUSY.text); return; }
        notice = null;
        if (send(RearAction.STEP, new Protocol.DialStep(dial, step)) && waitingSince == 0) waitingSince = now;
    }

    private void equipment() {
        if (beforeClip != null) { warn("请先按 C 停止短片"); return; }
        finish(RearAction.PANEL);
    }

    void pressShutter() {
        if (editingTitle()) return;
        if (beforeClip != null) { stopClip(); return; }
        if (finished || request.busy()) return;
        freezeTurn();
        if (subject != null && CameraAimController.sameCamera(minecraft)) followSubject();
        AbstractWidget.playButtonClickSound(minecraft.getSoundManager());
        if (movieMode()) {
            if (manualMovie()) toggleClip();
            else motionKey(InputConstants.KEY_N);
            return;
        }
        var action = maintenance() ? RearAction.PANEL : RearRequest.shutterAction(state.camera().frames());
        LOGGER.log(System.Logger.Level.INFO, "背屏快门按下 · " + action + " · " + shot.sizeTitle());
        finish(action);
    }

    void receiveTrigger(String token) {
        if (request.acceptTrigger(session, token, System.nanoTime())) complete(RearAction.SHOOT);
    }

    private String dimensions() {
        if (!safe) return shot.width() + "×" + shot.height();
        var source = minecraft.gameRenderer.mainRenderTarget();
        if (source.width <= 0 || source.height <= 0) return "等待窗口就绪";
        var crop = PhotoCrop.fit(shot.format(), source.width, source.height);
        return crop.description();
    }

    private boolean applyOutput(Shot next) {
        String problem = PhotoTarget.sizeProblem(next, minecraft.gameRenderer);
        if (problem != null) { warn(problem); return false; }
        configure(next);
        return true;
    }

    private void output(RearLayout.Button button, int step) {
        if (beforeClip != null) { warn("短片固定为 1080p 60 FPS"); return; }
        if (movieMode()) {
            if (button == RearLayout.Button.DRIVE) {
                drive = (rig.selected() ? pacing() : drive).step(step);
                if (drive == CameraPan.Drive.FREE) {
                    rig.reset();
                    pan.stationary(false);
                }
                warn(drive == CameraPan.Drive.FREE ? "手动录像 · H 防抖"
                        : rig.selected() ? rig.label() + " · " + drive.title + " · T 时长 · P 预览"
                        : drive.title + "运镜 · J 起点 · K 终点 · P 预览");
            } else if (manualMovie()) motionKey(InputConstants.KEY_H);
            else {
                pan.cycle(step);
                warn("整段运镜 " + pan.seconds() + " 秒");
            }
            return;
        }
        if (safe) { warn(button == RearLayout.Button.SIZE ? dimensions() : "兼容拍摄 · 仅单张"); return; }
        if (button == RearLayout.Button.DRIVE && shot.large()) {
            warn("4320p 仅限单张，请先将尺寸切回 HD 或 UHD");
            return;
        }
        boolean size = button == RearLayout.Button.SIZE;
        var next = size ? shot.sizeStep(step) : shot.driveStep(step);
        String skipped = null;
        if (size && shot.drive() == Shot.Drive.SINGLE && shot.scale() != 1 && next.scale() != 1
                && PhotoTarget.sizeProblem(next, minecraft.gameRenderer) != null) {
            // 不支持更大尺寸时，触屏玩家连续点按也能回到 HD。
            skipped = next.sizeTitle();
            next = shot.sizeStep(-step);
        }
        if (!applyOutput(next)) return;
        if (size) {
            MinemoriesClient.config().rearScale = shot.scale();
            preferencesChanged = true;
        }
        if (skipped != null) { warn(skipped + " 不可用 · 已切回 HD"); return; }
        notice = shot.drive().title + " · " + shot.width() + "×" + shot.height() + (shot.large() ? " · 高显存" : "");
        noticeUntil = System.nanoTime() + 1_200_000_000L;
    }

    private void finish(RearAction action) {
        if (finished || request.busy()) return;
        if (!CameraAimController.sameCamera(minecraft)) { warn("相机状态已变化，请重新拿起相机"); return; }
        if (action == RearAction.PANEL) freezeTurn();
        if (action == RearAction.SHOOT) {
            if (minecraft.player.isShiftKeyDown()) { warn("请先松开潜行再拍摄"); return; }
            String problem = PhotoTarget.sizeProblem(shot, minecraft.gameRenderer);
            if (problem != null) { warn(problem); return; }
        }
        // 拍下后松开半按、收到 REFRESH 或服务器延迟确认都不能改写这张照片。
        if (action == RearAction.SHOOT) {
            var reference = ViewfinderMeter.reference();
            requestedShot = new RearRequest.Snapshot(shot, reference == null ? halfReference : reference);
        }
        boolean close = request.closeAfterSend(action, System.nanoTime(), () -> {
            if (!send(action, null)) {
                LOGGER.log(System.Logger.Level.WARNING, "背屏指令发送失败 · " + action);
                return false;
            }
            if (action == RearAction.PANEL) {
                Shot photo = movieMode() ? photoSettings : half == null ? shot : half.original();
                CameraAimController.leavingForPanel(new PanelState(photo.locked(-1).exposure(null), movieMode(), matte, drive));
            }
            return true;
        });
        if (close) complete(action);
    }

    private void complete(RearAction action) {
        if (action == RearAction.SHOOT) CaptureManager.arm(session, requestedShot);
        finished = true;
        onClose();
    }

    private void toggleExposure() {
        if (shot.aeLock() != null) {
            configure(shot.exposure(null));
            warn("已恢复实时测光");
        } else if (!Shot.canLock(state.camera().profile())) {
            warn("请开启测光并使用 AUTO、A 或 S 档");
        } else {
            var sample = ViewfinderMeter.sample();
            if (sample == null || waitingSince != 0) { warn("等待测光稳定后再锁定"); return; }
            configure(shot.exposure(sample.correction()));
            warn("AE-L 已锁定 · 可重新构图 · L 解锁");
        }
    }

    boolean immersive() { return immersive; }

    private void toggleImmersion() {
        freezeTurn();
        releaseHalf();
        var window = minecraft.getWindow();
        if (immersive) {
            releaseMouse();
            layout = RearLayout.fit(width, height);
            if (previousFull) layout = layout.fullScreen();
            notice = null;
        } else {
            previousFull = layout.full();
            layout = layout.fullScreen();
            immersive = true;
            ignoreWarp = true;
            // MouseHandler.grabMouse() 会关闭当前 Screen。这里仅切换 SDL 相对模式。
            InputConstants.grabMouse(window, window.getScreenWidth() * .5, window.getScreenHeight() * .5);
            warn(beforeClip != null ? "右键半按 · C 停止 · Esc 返回" : movieMode()
                    ? "左键录像 · F 拍照 · Esc 返回" : "右键半按 · 左键拍摄 · C 录像 · Esc 返回");
        }
    }

    private void releaseMouse() {
        if (!immersive) return;
        immersive = false;
        var window = minecraft.getWindow();
        InputConstants.releaseMouse(window, window.getScreenWidth() * .5, window.getScreenHeight() * .5);
    }

    void turnRelative(double dx, double dy) {
        if (ignoreWarp) { ignoreWarp = false; return; }
        if (pan.active()) return;
        if (request.busy() || !minecraft.isWindowActive() || minecraft.gui.overlay() != null
                || minecraft.player == null || !Double.isFinite(dx) || !Double.isFinite(dy)) return;
        var options = minecraft.options;
        var turn = RearLayout.relative(dx, dy, state.camera().profile().optics().mm(),
                options.sensitivity().get(), options.invertMouseX().get(), options.invertMouseY().get());
        manualTurn(turn);
    }

    void immersiveButton(int button, int action) {
        if (action == InputConstants.RELEASE && button == InputConstants.MOUSE_BUTTON_RIGHT) {
            if (half != null && half.mouse()) releaseHalf();
            return;
        }
        if (action != InputConstants.PRESS || request.busy() || !CameraAimController.sameCamera(minecraft)) return;
        switch (button) {
            case InputConstants.MOUSE_BUTTON_LEFT -> pressShutter();
            case InputConstants.MOUSE_BUTTON_RIGHT -> beginHalf(true);
            case InputConstants.MOUSE_BUTTON_MIDDLE -> { if (half == null) toggleExposure(); }
        }
    }

    private void beginHalf(boolean mouse) {
        if (half != null || !CameraAimController.sameCamera(minecraft)) return;
        if (waitingSince != 0) { warn("请等拨盘确认后再半按"); return; }
        var profile = state.camera().profile();
        var mode = profile.settings().focus();
        var sample = ViewfinderMeter.sample();
        smoother.reset();
        var reading = FocusPlane.read(minecraft, shot);
        halfReference = ViewfinderMeter.reference();
        half = new HalfPress(shot, mouse, mode);
        subject = mode == CaptureSettings.Focus.AFC ? reading.subject() : null;
        configure(half.apply(profile, reading.distance(), sample == null ? null : sample.correction()));
        notice = null;
        if (Shot.canLock(profile) && shot.aeLock() == null) warn("测光尚未就绪 · 本次使用实时曝光");
    }

    private void releaseHalf() {
        if (half == null) return;
        var original = half.original();
        halfReference = null;
        half = null;
        subject = null;
        configure(original);
    }

    private void followSubject() {
        if (subject == null) return;
        Shot next = FocusPlane.follow(minecraft, shot, subject);
        if (next == null) {
            subject = null;
            shot = half.original().exposure(shot.aeLock());
            warn("主体丢失 · 已回到原焦点");
        } else {
            // 移动选点不重置 AF-C 平滑值或使在途测光缩略图失效。
            shot = next;
        }
    }

    private String halfLabel() {
        String mode = switch (half.focus()) {
            case AFS -> "AF-L";
            case AFC -> subject == null ? "AF-C" : "追焦";
            case MF -> "MF";
        };
        return shot.aeLock() == null ? mode : mode + " · AE-L";
    }

    @Override public boolean keyReleased(KeyEvent event) {
        if (motionKeys.remove(event.key())) return true;
        if (event.key() == InputConstants.KEY_I) { immersionKey = false; return true; }
        if (event.key() == InputConstants.KEY_SPACE) {
            if (half != null && !half.mouse()) releaseHalf();
            return true;
        }
        return super.keyReleased(event);
    }

    @Override public boolean keyPressed(KeyEvent event) {
        if (editingTitle()) {
            if (listing) return true;
            if (event.key() == InputConstants.KEY_ESCAPE) showTitle(false);
            else if (event.key() == InputConstants.KEY_RETURN || event.key() == InputConstants.KEY_NUMPADENTER) renameLocal();
            else super.keyPressed(event);
            return true;
        }
        if (request.busy()) return true;
        switch (event.key()) {
            case InputConstants.KEY_F7 -> {
                if (motionKeys.add(event.key())) editLocal();
                return true;
            }
            case InputConstants.KEY_F6 -> {
                if (beforeClip == null && half == null && !movieMode()) minecraft.gui.setScreen(new LocalAlbum());
                return true;
            }
            case InputConstants.KEY_E -> {
                if (beforeClip == null && half == null && motionKeys.add(event.key())) {
                    var config = MinemoriesClient.config();
                    config.recipe = config.recipe.adjust(0, 1);
                    preferencesChanged = true;
                    warn("成片风格 · " + config.recipe.style().title + " · 拍后可对比和修图");
                }
                return true;
            }
            case InputConstants.KEY_A -> {
                if (motionKeys.add(event.key()) && !event.hasControlDownWithQuirk()) overlay();
                return true;
            }
            case InputConstants.KEY_F -> {
                if (!cinema()) return super.keyPressed(event);
                if (motionKeys.add(event.key()) && !event.hasControlDownWithQuirk()) switchMode();
                return true;
            }
            case InputConstants.KEY_Y -> {
                if (motionKeys.add(event.key())) {
                    if (event.hasControlDownWithQuirk() && !event.hasShiftDown() && !VideoClient.uploading()) toggleQuality();
                    else if (event.hasControlDownWithQuirk()) VideoClient.control(this, event.hasShiftDown());
                    else chooseClip(event.hasShiftDown());
                }
                return true;
            }
            case InputConstants.KEY_Z, InputConstants.KEY_D, InputConstants.KEY_Q,
                    InputConstants.KEY_H, InputConstants.KEY_J, InputConstants.KEY_K, InputConstants.KEY_T,
                    InputConstants.KEY_M, InputConstants.KEY_U,
                    InputConstants.KEY_P, InputConstants.KEY_N, InputConstants.KEY_X, InputConstants.KEY_C -> {
                if (motionKeys.add(event.key()) && !event.hasControlDownWithQuirk()) {
                    if (event.key() == InputConstants.KEY_C) toggleClip();
                    else motionKey(event.key());
                }
                return true;
            }
        }
        if (pan.active() && event.key() == InputConstants.KEY_ESCAPE) { stopClip(); return true; }
        if (event.key() == InputConstants.KEY_I) {
            if (!immersionKey && CameraAimController.sameCamera(minecraft)) toggleImmersion();
            immersionKey = true;
            return true;
        }
        if (immersive && event.key() == InputConstants.KEY_ESCAPE) { toggleImmersion(); return true; }
        if (event.key() == InputConstants.KEY_SPACE) { beginHalf(false); return true; }
        if (half != null && event.key() != InputConstants.KEY_ESCAPE) return true;
        if (event.key() == InputConstants.KEY_L) { toggleExposure(); return true; }
        if (event.key() == InputConstants.KEY_R) { equipment(); return true; }
        if (event.key() == InputConstants.KEY_O) {
            if (beforeClip != null) { warn("请在录制前调整方向"); return true; }
            var config = MinemoriesClient.config();
            var modes = CaptureOrientation.values();
            config.cameraOrientation = modes[(config.cameraOrientation.ordinal() + 1) % modes.length];
            preferencesChanged = true;
            warn("成片方向 · " + config.cameraOrientation.title + "（O 切换）");
            return true;
        }
        if (event.key() == InputConstants.KEY_B || event.key() == InputConstants.KEY_G || event.key() == InputConstants.KEY_V) {
            aid(event.key());
            return true;
        }
        return super.keyPressed(event);
    }

    @Override public boolean mouseClicked(MouseButtonEvent e, boolean twice) {
        if (editingTitle()) return super.mouseClicked(e, twice);
        if (request.busy() || !CameraAimController.sameCamera(minecraft)) return true;
        if (immersive) return true;
        // 窗口外松键可能丢失 release。下一次左键按下必然是一次新操作。
        if (dragPoint != null && e.button() == InputConstants.MOUSE_BUTTON_LEFT) endDrag();
        if (dragPoint != null) return true;
        if (half != null) {
            switch (layout.press(e.button(), e.x(), e.y())) {
                case LIVE -> { tap = null; dragPoint = e; }
                case SHUTTER -> pressShutter();
                case EXIT -> onClose();
                default -> warn("请先松开半按");
            }
            return true;
        }
        double x = e.x(), y = e.y();
        Dial dial = layout.at(x, y);
        int step = RearLayout.step(e.button());
        if (dial != null && step != 0) {
            selected = layout.indexAt(x, y);
            change(dial, step);
            return true;
        }
        if (cinema() && e.button() == InputConstants.MOUSE_BUTTON_RIGHT
                && layout.buttonAt(x, y) == RearLayout.Button.FORMAT) {
            switchMode();
            return true;
        }
        if (e.button() == InputConstants.MOUSE_BUTTON_RIGHT && beforeClip == null && !movieMode()
                && layout.buttonAt(x,y) == RearLayout.Button.FILE) {
            minecraft.gui.setScreen(new LocalAlbum());
            return true;
        }
        var target = layout.press(e.button(), x, y);
        switch (target) {
            case VIEW -> layout = layout.full() ? RearLayout.fit(width, height) : layout.fullScreen();
            case EXIT -> onClose();
            case GEAR -> equipment();
            case DISPLAY -> aid(InputConstants.KEY_V);
            case GRID -> aid(InputConstants.KEY_G);
            case FORMAT -> aid(InputConstants.KEY_B);
            case DRIVE, SIZE -> output(target, step);
            case SHUTTER -> pressShutter();
            case UP, DOWN -> selected = Math.floorMod(selected + (target == RearLayout.Button.UP ? -1 : 1), 8);
            case LEFT, RIGHT -> change(layout.parameter(selected), target == RearLayout.Button.LEFT ? -1 : 1);
            case WHEEL -> change(layout.parameter(selected), step);
            case OK -> {
                layout = layout.nextPage();
                warn(layout.page() == 0 ? "1/2 · 拍摄参数" : "2/2 · 场景与风格");
            }
            case FILE -> warn("本地保存 · " + MinemoriesClient.config().cycleFormat().label);
            case LIVE -> tap = dragPoint = e;
            case FOCUS -> selectFocus(x, y);
            case AE_LOCK -> toggleExposure();
            case NONE -> { return false; }
        }
        return true;
    }

    private void selectFocus(double x, double y) {
        var live = layout.live();
        freezeTurn();
        var point = shot.point((x - live.x()) / live.w(), (y - live.y()) / live.h(), live.w() / (double) live.h());
        if (point == shot || !framing().visible(point.v())) { warn("请在成片画幅内选焦"); return; }
        notice = null;
        shot = point;
        if (state.camera().profile().settings().focus() == CaptureSettings.Focus.AFS) lockPoint();
        configure(shot);
        if (state.camera().profile().settings().focus() == CaptureSettings.Focus.MF) warn("MF 手动距离保持不变");
    }

    @Override public boolean mouseDragged(MouseButtonEvent e, double dx, double dy) {
        if (editingTitle()) return super.mouseDragged(e, dx, dy);
        if (dragPoint == null || e.button() != InputConstants.MOUSE_BUTTON_LEFT) return false;
        turnTo(e);
        return true;
    }

    private void turnTo(MouseButtonEvent e) {
        if (request.busy() || !CameraAimController.sameCamera(minecraft)) return;
        if (tap != null && Math.hypot(e.x() - tap.x(), e.y() - tap.y()) < 1.5) return;
        tap = null;
        var turn = layout.drag(dragPoint, e, state.camera().profile().optics().mm());
        manualTurn(turn);
        dragPoint = e;
    }

    @Override public boolean mouseReleased(MouseButtonEvent e) {
        if (editingTitle()) return super.mouseReleased(e);
        if (dragPoint != null && e.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            // 同一帧内按下、移动、松开时，游戏可能还没派发 mouseDragged。
            turnTo(e);
            boolean click = tap != null && layout.buttonAt(e.x(), e.y()) == RearLayout.Button.LIVE;
            endDrag();
            if (click && !request.busy() && CameraAimController.sameCamera(minecraft)) selectFocus(e.x(), e.y());
        }
        return true;
    }

    private void manualTurn(RearLayout.Turn turn) {
        if (turn.horizontal() == 0 && turn.vertical() == 0) return;
        if (pan.active()) stopClip();
        if (MinemoriesClient.config().rearStabilization)
            smoother.add(turn, minecraft.player.getXRot(), System.nanoTime());
        else turnBy(turn.horizontal(), turn.vertical());
    }

    private void turnBy(double x, double y) {
        if (x == 0 && y == 0) return;
        minecraft.player.turn(x, y);
        turned = true;
    }

    void motionFrame(long now) {
        if (!pan.active() && !smoother.pending()) return;
        if (!CameraAimController.sameCamera(minecraft) || request.busy()) {
            smoother.reset();
            if (pan.active()) stopClip();
            return;
        }
        var player = minecraft.player;
        if (pan.active()) {
            if (GpuViewfinder.unavailable()) { stopClip(); warn("GPU 取景不可用，已停止运镜"); return; }
            var target = pan.sample(now);
            if (target == null) return;
            if (rig.selected()) {
                rig.step(pan.trackPosition(now));
                if (pan.finished(now)) stopClip();
                return;
            }
            pull = target.diopters();
            zoomMm = target.zoomMm();
            turnBy(CameraPan.shortest(target.yaw() - player.getYRot()) / TurnSmoother.DEGREES,
                    (target.pitch() - player.getXRot()) / TurnSmoother.DEGREES);
            if (pan.finished(now)) stopClip();
        } else {
            var delta = smoother.step(player.getXRot(), now);
            turnBy(delta.horizontal(), delta.vertical());
            if (!smoother.pending() && dragPoint == null) endDrag();
        }
    }

    // 世界投影可能早于本帧的转向更新。景深与暗角沿用投影时的焦距。
    double projectionMm() {
        projectedMm = zoomMm;
        return projectedMm > 0 ? projectedMm : CameraAimController.focalLength();
    }

    double frameMm(int original) {
        return projectedMm > 0 ? projectedMm : original;
    }

    private void freezeTurn() {
        // 锁定玩家此刻看到的角度，后续渲染帧不能继续消费防抖余量。
        smoother.reset();
        endDrag();
    }

    private void endDrag() {
        tap = dragPoint = null;
        if (turned && CameraAimController.sameCamera(minecraft)) {
            // 不等下一游戏刻：同一刻的 AF-S 锁焦或快门必须排在最后一次转向之后。
            var player = minecraft.player;
            player.connection.send(new ServerboundMovePlayerPacket.Rot(player.getYRot(), player.getXRot(),
                    player.onGround(), player.horizontalCollision));
        }
        turned = false;
    }

    @Override public boolean mouseScrolled(double x, double y, double dx, double dy) {
        if (editingTitle()) return true;
        if (!immersive && half == null && !request.busy() && dragPoint == null && dy != 0) {
            int step = dy > 0 ? 1 : -1;
            var target = layout.buttonAt(x, y);
            if (target == RearLayout.Button.DRIVE || target == RearLayout.Button.SIZE) output(target, step);
            else if (target == RearLayout.Button.WHEEL) change(layout.parameter(selected), step);
            else if (layout.indexAt(x, y) >= 0) {
                selected = layout.indexAt(x, y);
                change(layout.parameter(selected), step);
            }
        }
        return true;
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float partial) {
        Box live = layout.live();
        int cx = live.x() + live.w() / 2;
        if (!layout.full()) body(g, live, mx, my);
        ghost(g, live);
        Viewfinder.rear(minecraft, g, live);
        if (editingTitle()) {
            int x = width / 2, y = height / 2;
            g.fill(x - 126, y - 40, x + 126, y + 48, 0xfa101418);
            g.centeredText(font, titleHint, x, y - 29, MINT);
            super.extractRenderState(g, mx, my, partial);
            return;
        }
        long now = System.nanoTime();
        if (beforeClip != null) {
            int room = layout.full() && !immersive ? width - 140 : live.w() - 10;
            String progress = pan.active() && !pan.arming() ? pan.segment(now) + "/" + pan.segments() + " 段" : "";
            if (zoomMm > 0) progress += " · " + Math.round(zoomMm) + "mm";
            String rec = pan.preview()
                    ? ClipTimeline.fit("预览", pan.elapsedSeconds(now), pan.seconds(), progress, room, font::width)
                    : ClipCapture.label(now, progress, room, font::width);
            int x = cx - font.width(rec) / 2;
            int y = live.y() + (layout.full() ? 8 : 4);
            g.fill(x - 4, y - 2, x + font.width(rec) + 4, y + 11, pan.preview() ? 0xe01c5957 : ClipCapture.preparing() ? PANEL : 0xe090221d);
            g.text(font, rec, x, y, WHITE, false);
            if (pan.active() && !pan.arming()) {
                int left = cx - Math.min(room, 140) / 2;
                int span = 2 * (cx - left);
                int filled = (int) Math.round(span * pan.progress(now));
                g.fill(left, y + 11, left + span, y + 13, PANEL);
                if (filled > 0) g.fill(left, y + 11, left + filled, y + 13, pan.preview() ? MINT : GOLD);
                for (int i = 1; i < pan.segments(); i++) {
                    int mark = left + span * i / pan.segments();
                    g.fill(mark, y + 11, mark + 1, y + 13, WHITE);
                }
            }
        }
        String feedback = notice != null && now < noticeUntil ? notice
                : waitingSince != 0 && now - waitingSince > 200_000_000L ? "等待拨盘确认…"
                : beforeClip == null && ClipCapture.saving() ? "正在保存短片…" : null;
        boolean uploadBar = feedback == null && beforeClip == null && !request.busy() && VideoClient.uploading();
        if (uploadBar) feedback = VideoClient.progress();
        if (request.busy()) feedback = request.shooting() ? "等待快门确认…" : "正在打开器材面板…";
        if (feedback != null) {
            feedback = font.plainSubstrByWidth(feedback, live.w() - 12);
            int half = font.width(feedback) / 2 + 6, y = live.y() + (layout.full() ? 36 : beforeClip != null ? 26 : 15);
            g.fill(cx - half, y - 8, cx + half, y + 8, 0xe0101418);
            g.centeredText(font, feedback, cx, y - 4, GOLD);
            if (!uploadBar && chosen != null && now < chosenUntil && chosenUntil == noticeUntil) {
                g.fill(cx - 79, y + 9, cx + 79, y + 24, PANEL);
                g.centeredText(font, "F7 改名 · Shift+Y 上传本服", cx, y + 12, MINT);
            }
            if (uploadBar) {
                int x = cx - half;
                g.fill(x, y + 7, x + (int) (2 * half * VideoClient.fraction()), y + 9, MINT);
            }
        }
        if (half != null) {
            String label = halfLabel();
            int x = cx - font.width(label) / 2;
            int y = live.y() + live.h() - (layout.full() ? 57 : 32);
            g.fill(x - 4, y - 3, 2 * cx - x + 4, y + 11, 0xdc101418);
            g.text(font, label, x, y, MINT, false);
        }
        if (immersive) return;
        button(g, layout.viewSwitch(), layout.full() ? "返回机背" : "EVF", mx, my, PANEL);
        String label = ClipCapture.preparing() ? "取消录像" : beforeClip != null ? "■  停止" : request.shooting() ? "等待确认…"
                : movieMode() ? manualMovie() ? interval == 0 ? "● 录像" : "● 延时" : "● 运镜" : maintenance()
                ? bodyState.body().charge() == 0 ? "请充电" : "请换卡"
                : state.camera().frames() == 0 ? "检查机身" : "●  快门";
        button(g, layout.shutter(), label, mx, my, 0xffab4333);
        button(g, layout.exit(), "收起 Esc", mx, my, PANEL);
    }

    private void body(GuiGraphicsExtractor g, Box live, int mx, int my) {
        var frame = layout.frame();
        g.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, HOUSING,
                frame.x(), frame.y(), 0, 0, frame.w(), frame.h(), 400, 240, 400, 240);
        var camera = state.camera();
        var hover = layout.at(mx, my);
        var body = bodyState == null ? null : bodyState.body();
        String model = body == null ? "MIRA" : body.model().title;
        boolean alert = maintenance();
        int top = layout.viewSwitch().y() + (layout.viewSwitch().h() - 8) / 2;
        int room = layout.dial(2).w() + layout.dial(3).w();
        String frames = camera.frames() + " 张";
        if (body != null && bodyState.enabled()) frames = body.percent() + "%  /  " + frames;
        if (movieMode()) frames = "1080p 60";
        int end = live.x() + live.w();
        g.text(font, frames, end - font.width(frames), top, alert ? GOLD : MINT, false);
        if (font.width(model) + font.width(frames) + 8 <= room)
            g.text(font, model, end - room, top, WHITE, false);
        button(g, layout.aid(0), displayTitle(), mx, my, PANEL);
        button(g, layout.aid(1), gridTitle(), mx, my, PANEL);
        button(g, layout.aid(2), movieMode() ? matte.title : shot.format().title, mx, my, PANEL);
        String mode = movieMode() ? (manualMovie() ? drive : pacing()).title : shot.large() ? "仅单张" : shot.drive().title;
        String size = safe ? "兼容尺寸" : shot.sizeTitle();
        if (movieMode()) size = !manualMovie() ? pan.seconds() + " 秒"
                : MinemoriesClient.config().rearStabilization ? "防抖开" : "防抖关";
        button(g, layout.drive(), beforeClip != null ? "60 FPS" : mode, mx, my, PANEL);
        button(g, layout.size(), beforeClip != null ? "1080p" : size, mx, my, PANEL);
        for (int i = 0; i < 8; i++) dial(g, layout.dial(i), layout.parameter(i), hover);
        var wheel = layout.wheel();
        if (wheel.contains(mx, my)) g.fill(wheel.x(), wheel.y(), wheel.x()+wheel.w(), wheel.y()+wheel.h(), 0x55ffc56b);
        String current = layout.parameter(selected).label + "  " + (layout.page() + 1) + "/2";
        g.centeredText(font, font.plainSubstrByWidth(current, wheel.w()), wheel.x() + wheel.w()/2,
                (wheel.y() + wheel.h() + layout.pad(0).y()) / 2 - 4, GOLD);
        for (int i = 0; i < 5; i++) {
            var key = layout.pad(i);
            String glyph = switch (i) { case 0 -> "▲"; case 1 -> "−"; case 2 -> "OK"; case 3 -> "+"; default -> "▼"; };
            g.centeredText(font, glyph, key.x() + key.w()/2, key.y() + (key.h()-8)/2, key.contains(mx,my) ? GOLD : WHITE);
        }
        button(g, layout.file(), MinemoriesClient.config().localFormat.label, mx, my, PANEL);
        String steady = MinemoriesClient.config().rearStabilization ? "H 防抖开" : "H 防抖关";
        String info = ClipCapture.preparing() ? "录像准备中 · C 取消" : pan.active() ? "自动运镜 · C 停止" : beforeClip != null ? steady + " · C 停止"
                : hover != null ? hover.label + "  左＋ 右－ / 滚轮" : switch (layout.buttonAt(mx, my)) {
            case DRIVE -> safe ? "兼容拍摄 · 仅单张" : shot.large() ? "多帧请先降低尺寸" : "拍摄模式  左＋ 右－ / 滚轮";
            case SIZE -> safe ? dimensions() : shot.drive() == Shot.Drive.SINGLE ? "尺寸  HD / UHD / 4320p" : "多帧尺寸  HD / UHD";
            case FILE -> "左键格式 · 右键或 F6 本机相册";
            case WHEEL, LEFT, RIGHT -> "调整 " + layout.parameter(selected).label + " · 左＋ 右－ / 滚轮";
            case UP, DOWN, OK -> "上下选参数 · 左右调值 · OK 翻页";
            case GEAR -> "左键或 R 打开器材面板";
            case SHUTTER -> alert ? body.problem(1) : camera.frames() == 0 ? "打开器材检查机身" : "左键或回车拍摄 · " + shot.drive().title;
            default -> alert ? body.problem(1) : pan.marked() ? pan.controls()
                    : "F6 相册 · E 风格 · 拖动转向 · 点按对焦 · 空格半按 · I 沉浸 · C 录像 · Y 选片 · " + steady + " · J/K 运镜";
        };
        if (cinema() && beforeClip == null && hover == null) {
            var button = layout.buttonAt(mx, my);
            if (button == RearLayout.Button.FORMAT) info = "左键切画幅 · 右键或 F 切换照片和录像";
            else if (movieMode()) info = switch (button) {
                case DRIVE -> "手动 / 平滑 / 匀速 / 停靠";
                case SIZE -> manualMovie() ? "左键或 H 开关转向防抖" : "运镜时长 3–30 秒";
                case GEAR -> "R 器材 · 本地录像";
                default -> drive == CameraPan.Drive.FREE ? "C 录像 · Z 延时 · D 轨道 · Q 追踪" : pan.controls();
            };
        }
        if (beforeClip == null && hover == null && rig.selected())
            info = rig.label() + " · P 预览 · N 录制 · X 清除";
        else if (beforeClip == null && hover == null && interval > 0)
            info = "延时 " + interval + " 秒/帧 · C 录制 · Z 切换";
        if (font.width(info) > live.w()) {
            if (beforeClip != null) info = ClipCapture.preparing() ? "C 取消" : "C 停止";
            else if (pan.problem() == null) info = pan.segments() + "段 T " + pan.seconds() + "s · P 预览 · N 录制";
            else if (pan.marked()) info = "J 起点 · M 加点 · U 撤销 · K 终点";
            else info = movieMode() ? "快门录像 · F 拍照" : "C 录像 · Y 选片 · " + steady + " · J/K 运镜";
        }
        if (beforeClip == null && !pan.active() && !pan.marked() && !alert && !rig.selected() && interval == 0
                && hover == null && layout.buttonAt(mx, my) == RearLayout.Button.LIVE)
            info = "点按对焦 · 拖动转向 · 空格半按 · C 录像";
        if (hover != null) info = hover.label + "  " + Viewfinder.dialValue(hover, camera.profile(), state.dials())
                + "   左＋ 右－ / 滚轮";
        int right = frame.x() + frame.w();
        int space = right - layout.dial(2).x() - 10;
        if (font.width(info) > space && hover == null && !movieMode() && !pan.marked()
                && layout.buttonAt(mx, my) == RearLayout.Button.LIVE && beforeClip == null && !alert)
            info = "点按对焦 · 拖动转向";
        info = font.plainSubstrByWidth(info, space);
        int x = right - font.width(info) - 4;
        g.fill(x - 4, 1, right, 14, 0xd00b0d11);
        g.text(font, info, x, 4, hover == null ? WHITE : GOLD, false);
        button(g, layout.gear(), "器材 R", mx, my, PANEL);
    }

    private void dial(GuiGraphicsExtractor g, Box b, Dial dial, Dial hover) {
        String value = Viewfinder.dialValue(dial, state.camera().profile(), state.dials());
        if (dial == Dial.LENS && zoomMm > 0) value = Math.round(zoomMm) + " mm";
        boolean hot = dial == hover;
        boolean active = layout.parameter(selected) == dial;
        if (dial == Dial.SHUTTER) value = state.camera().profile().optics().speed();
        if (dial == Dial.WB) value = "WB " + state.camera().profile().settings().kelvin();
        if (dial == Dial.ISO && !value.startsWith("ISO")) value = "ISO " + value;
        if (font.width(value) > b.w() - 4) value = value.replace(" ", "");
        int end = b.x() + b.w(), bottom = b.y() + b.h();
        g.fill(b.x(), b.y(), end, bottom, hot ? 0xff354147 : 0xff111619);
        if (active) g.fill(b.x()+2, bottom-1, end-2, bottom, GOLD);
        g.centeredText(font, font.plainSubstrByWidth(value, b.w()-2), b.x()+b.w()/2,
                b.y()+(b.h()-8)/2, active || hot ? GOLD : WHITE);
    }

    private void button(GuiGraphicsExtractor g, Box b, String text, int mx, int my, int color) {
        boolean hot = b.contains(mx, my);
        int right = b.x() + b.w(), bottom = b.y() + b.h();
        text = font.plainSubstrByWidth(text, b.w() - 2);
        g.fill(b.x()+1, b.y(), right-1, bottom, 0xff05070a);
        g.fill(b.x(), b.y()+1, right, bottom-1, hot ? GOLD : color);
        g.fill(b.x()+1, b.y(), right-1, b.y()+1, hot ? WHITE : EDGE);
        g.fill(b.x()+2, bottom-2, right-2, bottom-1, 0x55000000);
        g.centeredText(font, text, b.x() + b.w() / 2, b.y() + (b.h() - 8) / 2, hot ? BODY : WHITE);
    }
}
