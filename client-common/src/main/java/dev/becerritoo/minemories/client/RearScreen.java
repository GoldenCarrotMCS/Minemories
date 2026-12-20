package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.client.net.NetworkBridge;
import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.common.CaptureSettings;
import dev.becerritoo.minemories.common.Protocol.Dial;
import dev.becerritoo.minemories.common.Protocol.RearAction;
import dev.becerritoo.minemories.client.RearLayout.Box;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;

/** 中央区域由世界渲染通道填充。背屏本身只提交边框、按钮和取景辅助。 */
final class RearScreen extends Screen {
    private static final int BODY = 0xff101418, EDGE = 0xff394149, PANEL = 0xff20272d,
            GOLD = 0xffffc56b, MINT = 0xff66e6c4, WHITE = 0xffedf4f8, DIM = 0xffa3b3bc;
    private static final int[] AIDS = {'V', 'G', 'B'};
    private final int session, slot;
    private RearLayout layout;
    private Shot shot = Shot.DEFAULT;
    private String notice;
    private long noticeUntil;
    private void warn(String message) {
        notice = message;
        noticeUntil = System.nanoTime() + 3_000_000_000L;
    }
    Shot shot() { return shot; }

    private void configure(Shot value) {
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
        shot = shot.locked(Double.isFinite(range) ? Math.clamp(Math.round(range * 10), 1, 640) : 0);
    }

    private void aid(int key) {
        if (key != 'B') { CameraAimController.aid(key); return; }
        var formats = Shot.Format.values();
        configure(new Shot(formats[(shot.format().ordinal() + 1) % formats.length], shot.scale(), shot.drive(), .5, .5, -1));
    }
    private Protocol.RearState state;
    private boolean dragging, turned, finished;
    private long nextStep, lastReply, nextRefresh;

    RearScreen(int session, int slot) {
        super(Component.literal("Minemories · 相机背屏"));
        this.session = session;
        this.slot = slot;
    }

    @Override protected void init() {
        var rear = RearLayout.fit(width, height);
        layout = layout != null && layout.full() ? rear.fullScreen() : rear;
        dragging = turned = false;
    }

    RearLayout layout() { return layout; }

    void confirm(Protocol.RearState value) {
        if (value.session() != session) return;
        state = value;
        lastReply = System.nanoTime();
        nextRefresh = lastReply + 30_000_000_000L;
        configure(shot);
        CameraAimController.setDialState(value.dials());
    }

    private boolean send(RearAction action, Protocol.DialStep step) {
        return NetworkBridge.cameraControl(new Protocol.RearControl(session, slot, action, step).encode());
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void extractBackground(GuiGraphicsExtractor g, int mx, int my, float partial) { }

    @Override public void removed() {
        dragging = false;
        if (!finished) send(RearAction.CLOSE, null);
        CameraAimController.clearAim();
    }

    @Override public void tick() {
        long now = System.nanoTime();
        if (now - lastReply > 58_000_000_000L) {
            onClose();
            if (minecraft.player != null) minecraft.player.sendSystemMessage(Component.literal("背屏已超时，重新拿起相机即可打开。"));
        } else if (now >= nextRefresh && CameraAimController.sameCamera(minecraft)) {
            nextRefresh = now + 10_000_000_000L;
            send(RearAction.REFRESH, null);
        }
    }

    private void change(Dial dial, int step) {
        long now = System.nanoTime();
        if (dial == null || now < nextStep || !CameraAimController.sameCamera(minecraft)) return;
        if (send(RearAction.STEP, new Protocol.DialStep(dial, step))) nextStep = now + 65_000_000L;
    }

    private void equipment() {
        finish(RearAction.PANEL);
    }

    private void finish(RearAction action) {
        if (finished || !CameraAimController.sameCamera(minecraft)) return;
        if (action == RearAction.SHOOT) {
            String problem = PhotoTarget.sizeProblem(shot, minecraft.gameRenderer);
            if (problem != null) { warn(problem); return; }
        }
        if (send(action, null)) {
            if (action == RearAction.SHOOT) CaptureManager.arm(session, shot);
            finished = true;
            onClose(); // 释放 GUI，让快门令牌采集不含机背的世界帧。
        }
    }

    @Override public boolean keyPressed(KeyEvent event) {
        if (event.key() == 'R') { equipment(); return true; }
        if (event.key() == 'B') { aid('B'); return true; }
        return CameraAimController.aid(event.key()) || super.keyPressed(event);
    }

    @Override public boolean mouseClicked(MouseButtonEvent e, boolean twice) {
        if (dragging || !CameraAimController.sameCamera(minecraft)) return true;
        double x = e.x(), y = e.y();
        Dial dial = layout.at(x, y);
        if (dial != null && (e.button() == 0 || e.button() == 1)) {
            change(dial, e.button() == 0 ? 1 : -1);
            return true;
        }
        var live = layout.live();
        if (e.button() == 1 && live.contains(x, y)) {
            var point = shot.point((x - live.x()) / live.w(), (y - live.y()) / live.h(), live.w() / (double) live.h());
            if (point != shot) {
                shot = point;
                if (state.camera().profile().settings().focus() == CaptureSettings.Focus.AFS) lockPoint();
                configure(shot);
            }
            return true;
        }
        if (e.button() != 0) return false;
        if (layout.viewSwitch().contains(x, y)) {
            layout = layout.full() ? RearLayout.fit(width, height) : layout.fullScreen();
        } else if (layout.exit().contains(x, y)) onClose();
        else if (!layout.full() && layout.gear().contains(x, y)) equipment();
        else if (!layout.full() && layout.drive().contains(x, y)) {
            if (shot.large()) { warn("多帧请先切回 HD 或 UHD"); return true; }
            var values = Shot.Drive.values();
            configure(new Shot(shot.format(), shot.scale(), values[(shot.drive().ordinal() + 1) % values.length], shot.u(), shot.v(), shot.lock()));
        } else if (!layout.full() && layout.size().contains(x, y)) {
            configure(shot.nextSize());
            if (shot.large()) {
                String problem = PhotoTarget.sizeProblem(shot, minecraft.gameRenderer);
                warn(problem == null ? shot.width() + "×" + shot.height() + " · 单张 · 高显存" : problem);
            }
        } else if (layout.shutter().contains(x, y)) {
            if (state.camera().frames() == 0) equipment();
            else finish(RearAction.SHOOT);
        } else if (layout.live().contains(x, y)) dragging = true;
        else if (!layout.full()) {
            for (int i = 0; i < AIDS.length; i++) if (layout.aid(i).contains(x, y)) aid(AIDS[i]);
        }
        return true;
    }

    @Override public boolean mouseDragged(MouseButtonEvent e, double dx, double dy) {
        if (!dragging || e.button() != 0) return false;
        if (layout.live().contains(e.x(), e.y()) && CameraAimController.sameCamera(minecraft)) {
            int mm = state.camera().profile().optics().mm();
            minecraft.player.turn(layout.turn(dx, mm), layout.turn(dy, mm));
            turned = true;
        }
        return true;
    }

    @Override public boolean mouseReleased(MouseButtonEvent e) {
        if (e.button() == 0 && dragging) {
            dragging = false;
            if (turned && CameraAimController.sameCamera(minecraft)) {
                // 不等下一游戏刻：同一刻的 AF-S 锁焦或快门必须排在最后一次转向之后。
                var player = minecraft.player;
                player.connection.send(new ServerboundMovePlayerPacket.Rot(player.getYRot(), player.getXRot(),
                        player.onGround(), player.horizontalCollision));
            }
            turned = false;
        }
        return true;
    }

    @Override public boolean mouseScrolled(double x, double y, double dx, double dy) {
        if (!dragging && dy != 0) change(layout.at(x, y), dy > 0 ? 1 : -1);
        return true;
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float partial) {
        Box live = layout.live();
        if (!layout.full()) body(g, live, mx, my);
        Viewfinder.rear(minecraft, g, live);
        if (notice != null && System.nanoTime() < noticeUntil) {
            int half = font.width(notice) / 2 + 6, y = live.y() + live.h() / 2;
            g.fill(width / 2 - half, y - 8, width / 2 + half, y + 8, 0xe0101418);
            g.centeredText(font, notice, width / 2, y - 4, GOLD);
        }
        button(g, layout.viewSwitch(), layout.full() ? "返回机背" : "全屏 EVF", mx, my, PANEL);
        button(g, layout.shutter(), state.camera().frames() == 0 ? "请装卷" : "●  快门", mx, my, 0xffab4333);
        button(g, layout.exit(), "收起  Esc", mx, my, PANEL);
    }

    private void body(GuiGraphicsExtractor g, Box live, int mx, int my) {
        int x = live.x(), y = live.y(), right = x + live.w(), bottom = y + live.h();
        g.fillGradient(0, 0, width, y, PANEL, BODY);
        g.fillGradient(0, bottom, width, height, BODY, PANEL);
        g.fill(0, y, x, bottom, BODY);
        g.fill(right, y, width, bottom, BODY);
        int rail = dragging ? MINT : EDGE;
        g.fill(x - 2, y - 2, right + 2, y, rail);
        g.fill(x - 2, bottom, right + 2, bottom + 2, rail);
        g.fill(x - 2, y, x, bottom, rail);
        g.fill(right, y, right + 2, bottom, rail);
        var camera = state.camera();
        var hover = layout.at(mx, my);
        int led = 12 + layout.side();
        g.fill(led, 9, led + 5, 14, MINT);
        if (led + 65 < layout.aid(0).x()) g.text(font, "GC / LIVE", led + 9, 8, MINT, false);
        String frames = camera.frames() + " 张 · " + camera.durability() + "/" + camera.maximum();
        g.text(font, frames, width - 8 - font.width(frames), 8, WHITE, false);
        button(g, layout.aid(0), switch (CameraAimController.display()) {
            case 0 -> "峰值"; case 1 -> "高光"; default -> "简洁";
        }, mx, my, PANEL);
        button(g, layout.aid(1), "构图", mx, my, PANEL);
        button(g, layout.aid(2), shot.format().title, mx, my, PANEL);
        button(g, layout.drive(), shot.drive().title, mx, my, PANEL);
        button(g, layout.size(), shot.sizeTitle(), mx, my, PANEL);
        for (int i = 0; i < 8; i++) {
            dial(g, layout.dial(false, i), RearLayout.LEFT[i], hover);
            dial(g, layout.dial(true, i), RearLayout.RIGHT[i], hover);
        }
        String info = hover == null ? shot.width() + "×" + shot.height() + " · 右键选焦" : hover.label + "  左＋ 右－ / 滚轮";
        if (y >= 36) g.centeredText(font, info, width / 2, y - 13, hover == null ? DIM : GOLD);
        var optics = camera.profile().optics();
        String summary = optics.summary();
        if (font.width(summary) > live.w()) summary = optics.mm() + " mm   " + optics.fNumber() + "   " + optics.speed();
        if (height - bottom >= 38) g.centeredText(font, summary, width / 2, bottom + 5, WHITE);
        button(g, layout.gear(), "器材 / 装卷", mx, my, PANEL);
    }

    private void dial(GuiGraphicsExtractor g, Box b, Dial dial, Dial hover) {
        String value = Viewfinder.dialValue(dial, state.camera().profile(), state.dials());
        boolean hot = dial == hover;
        g.fill(b.x(), b.y(), b.x() + b.w(), b.y() + b.h(), hot ? 0xff394a50 : PANEL);
        int grip = b.x() < width / 2 ? b.x() : b.x() + b.w() - 3;
        for (int y = b.y() + 3; y < b.y() + b.h() - 2; y += 3) g.fill(grip, y, grip + 3, y + 1, hot ? GOLD : EDGE);
        if (font.width(value) > b.w() - 4 && dial == Dial.ISO) value = state.camera().profile().optics().sensitivity();
        int mid = b.x() + b.w() / 2;
        if (b.h() >= 20) {
            g.centeredText(font, dial.label, mid, b.y() + b.h() / 2 - 9, hot ? GOLD : DIM);
            g.centeredText(font, value, mid, b.y() + b.h() / 2 + 1, WHITE);
        } else {
            g.centeredText(font, hot ? dial.label : value, mid, b.y() + (b.h() - 8) / 2, hot ? GOLD : WHITE);
        }
    }

    private void button(GuiGraphicsExtractor g, Box b, String text, int mx, int my, int color) {
        boolean hot = b.contains(mx, my);
        g.fill(b.x(), b.y(), b.x() + b.w(), b.y() + b.h(), hot ? GOLD : color);
        g.centeredText(font, text, b.x() + b.w() / 2, b.y() + (b.h() - 8) / 2, hot ? BODY : WHITE);
    }
}
