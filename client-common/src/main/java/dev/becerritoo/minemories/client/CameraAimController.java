package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.client.net.NetworkBridge;
import dev.becerritoo.minemories.common.CaptureSettings;
import dev.becerritoo.minemories.common.Protocol;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.phys.HitResult;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** 在客户端 tick 开始时读取攻击键；一次连续瞄准只发送一次快门请求。 */
public final class CameraAimController {
    private static final Identifier CAMERA_MODEL = Identifier.fromNamespaceAndPath("minemories", "camera");
    private static boolean shutterSent;
    private static int heldSlot = -1, heldTicks, rearSequence, pendingRear;
    private static ItemStack heldCamera;
    private static boolean offered;
    private static Shot panelShot;
    private static long openingUntil;
    private static int focalLength = 35;

    private static volatile Protocol.CameraStatus status;
    private static volatile boolean metering;
    private static int display, grid, aspect;
    private static long nextFocusSample;
    private static FocusSnapshot focus = FocusSnapshot.initial();
    private static volatile Protocol.DialState dialState;
    private static final Protocol.Dial[] DIALS = Protocol.Dial.values();
    // KeyEvent.key() 提供窗口键码，三个加载器的共享源码不直接依赖 GLFW。
    private static final int KEY_RIGHT = 262, KEY_LEFT = 263, KEY_DOWN = 264, KEY_UP = 265;
    private static int selected;
    private static boolean editing;

    public static void setDialState(Protocol.DialState value) { dialState = value; }
    static Protocol.DialState dialState() { return dialState; }
    static boolean editing() { return editing; }
    static Protocol.Dial dial(int offset) { return DIALS[Math.floorMod(selected + offset, DIALS.length)]; }

    public static void setFocalLength(int mm) { focalLength = mm; status = null; }
    public static void setStatus(Protocol.CameraStatus value) {
        status = value;
        focalLength = value.profile().optics().mm();
        focus = FocusSnapshot.initial();
        nextFocusSample = 0;
    }
    static Protocol.CameraStatus status() { return status; }
    static boolean metering() { return metering; }
    static FocusSnapshot focusSnapshot() { return focus; }
    static int display() { return display; }
    static int grid() { return grid; }
    static int aspect() { return aspect; }

    public static boolean rearActive(Minecraft client) {
        return client.gui.screen() instanceof RearScreen;
    }

    public static boolean visible(Minecraft client) {
        if (rearActive(client)) return true;
        return isAimingCamera(client) && client.options.getCameraType().isFirstPerson()
                && client.gui.screen() == null && !client.gui.hud.isHidden();
    }

    public static boolean key(Minecraft client, int key) {
        if (rearActive(client)) return false;
        if (key == 'R' && client.player != null && client.gui.screen() == null && !client.player.isUsingItem()
                && isCamera(client.player.getMainHandItem())) {
            return NetworkBridge.cameraControl(new byte[]{Protocol.VERSION, Protocol.CAMERA_PANEL});
        }
        if (!visible(client)) return false;
        if (key == 'R' && status != null && dialState != null) {
            if (NetworkBridge.cameraControl(Protocol.encodeEdit(!editing))) {
                editing = !editing;
                if (editing && display == 2) display = 0;
            }
            return true;
        }
        if (editing) {
            switch (key) {
                case KEY_UP -> selected = Math.floorMod(selected - 1, DIALS.length);
                case KEY_DOWN -> selected = (selected + 1) % DIALS.length;
                case KEY_LEFT, KEY_RIGHT -> NetworkBridge.cameraControl(
                        Protocol.encodeDial(dial(0), key == KEY_RIGHT ? 1 : -1));
                case 'V' -> display = (display + 1) % 2;
                default -> { return false; }
            }
            return true;
        }
        return aid(key);
    }

    static boolean aid(int key) {
        switch (key) {
            case 'V' -> display = (display + 1) % 3;
            case 'G' -> {
                // 简洁显示隐藏所有辅助。第一次按 G 先恢复可见网格，避免在后台空转。
                if (display == 2) {
                    display = 0;
                    if (grid == 3) grid = 0;
                } else grid = (grid + 1) % 4;
            }
            case 'B' -> aspect = (aspect + 1) % 3;
            default -> { return false; }
        }
        return true;
    }
    public static int focalLength() { return focalLength; }

    private CameraAimController() {
    }

    private static boolean eligible(Minecraft client) {
        return client.level != null && client.player != null && client.player.isAlive() && !client.player.isSpectator()
                && client.options.getCameraType().isFirstPerson() && client.isWindowActive() && client.gui.overlay() == null
                && !client.player.isUsingItem() && isCamera(client.player.getMainHandItem());
    }

    static boolean sameCamera(Minecraft client) {
        return heldCamera != null && eligible(client) && client.player.getInventory().getSelectedSlot() == heldSlot
                && ItemStack.matches(heldCamera, client.player.getMainHandItem());
    }

    private static void watchHand(Minecraft client) {
        if (rearActive(client)) {
            if (!sameCamera(client)) client.gui.setScreen(null);
            return;
        }
        if (client.player == null || !isCamera(client.player.getMainHandItem())) {
            heldCamera = null;
            panelShot = null;
            pendingRear = 0;
            return;
        }
        int slot = client.player.getInventory().getSelectedSlot();
        if (heldCamera == null || heldSlot != slot || !ItemStack.matches(heldCamera, client.player.getMainHandItem())) {
            heldCamera = client.player.getMainHandItem().copy();
            panelShot = null;
            heldSlot = slot;
            heldTicks = pendingRear = 0;
            offered = false;
        }
        if (client.player.isUsingItem()) offered = true;
        if (client.gui.screen() != null || !eligible(client) || CaptureManager.busy()) {
            pendingRear = 0;
            return;
        }
        // 等待快捷栏变更先同步到 Paper；同一次持有只自动申请一次。
        if (offered || ++heldTicks < 5 || !NetworkBridge.serverAvailable()) return;
        offered = true;
        pendingRear = ++rearSequence;
        openingUntil = System.nanoTime() + 3_000_000_000L;
        NetworkBridge.cameraControl(new Protocol.RearControl(pendingRear, slot, Protocol.RearAction.OPEN, null).encode());
    }

    static void leavingForPanel(Shot shot) { panelShot = shot.locked(-1); }

    public static void receiveNotice(Protocol.RearNotice notice) {
        var client = Minecraft.getInstance();
        if (notice.session() != rearSequence || !sameCamera(client) || CaptureManager.busy()) return;
        if (notice.hint() == Protocol.RearHint.RESUME) {
            // 只有从背屏进入的器材菜单明确选择“返回取景”才能重新申请。Esc 不触发。
            if (panelShot != null && client.gui.screen() == null && offered && pendingRear == 0) {
                offered = false;
                heldTicks = 0;
            }
        } else if (client.gui.screen() instanceof RearScreen screen) screen.notice(notice.hint());
    }

    public static void receiveRear(Protocol.RearState state) {
        var client = Minecraft.getInstance();
        if (!sameCamera(client) || CaptureManager.busy()) return;
        if (client.gui.screen() instanceof RearScreen screen) {
            screen.confirm(state);
        } else if (client.gui.screen() == null && pendingRear != 0 && pendingRear == state.session()
                && System.nanoTime() <= openingUntil) {
            pendingRear = 0;
            clearAim();
            var screen = new RearScreen(state.session(), heldSlot);
            screen.confirm(state);
            client.gui.setScreen(screen);
            if (panelShot != null) {
                screen.configure(panelShot);
                panelShot = null;
            }
        }
    }

    public static void tick(Minecraft client) {
        watchHand(client);
        if (!rearActive(client) && !isAimingCamera(client)) {
            clearAim();
            return;
        }
        boolean active = visible(client);
        metering = active; // 简洁显示只隐藏辅助，不改变自动曝光。
        if (active && System.nanoTime() >= nextFocusSample) {
            nextFocusSample = System.nanoTime() + 100_000_000L;
            if (client.gui.screen() instanceof RearScreen rear) focus = focus.update(FocusPlane.measure(client, rear.shot()));
            else {
                var hit = ProjectileUtil.getHitResultOnViewVector(client.player,
                        e -> e.canBeHitByProjectile() && !e.isInvisibleTo(client.player), 64);
                boolean miss = hit == null || hit.getType() == HitResult.Type.MISS;
                focus = focus.update(miss ? Double.POSITIVE_INFINITY : hit.getLocation().distanceTo(client.player.getEyePosition()));
            }
        }
        if (client.gui.screen() != null) {
            return;
        }

        boolean pressed = false;
        while (client.options.keyAttack.consumeClick()) {
            pressed = true;
        }
        if (pressed && !shutterSent && !client.player.isShiftKeyDown()
                && NetworkBridge.requestCameraShutter()) {
            shutterSent = true;
        }
    }

    public static boolean isAimingCamera(Minecraft client) {
        return client.player != null && client.player.isUsingItem()
                && isCamera(client.player.getUseItem());
    }

    public static boolean isCamera(ItemStack stack) {
        return stack.is(Items.SPYGLASS)
                && CAMERA_MODEL.equals(stack.get(DataComponents.ITEM_MODEL));
    }

    public static void reset() {
        heldCamera = null;
        panelShot = null;
        pendingRear = 0;
        clearAim();
    }

    static void clearAim() {
        metering = false;
        editing = false;
        dialState = null;
        status = null;
        nextFocusSample = 0;
        focus = FocusSnapshot.initial();
        focalLength = 35;
        shutterSent = false;
    }

    /** 分开保留本次射线和 AF-C 低通值；AF-S/MF 的焦点只取 Paper 确认的参数。 */
    record FocusSnapshot(double measured, double tracked, int misses) {
        static FocusSnapshot initial() { return new FocusSnapshot(0, 0, 0); }

        FocusSnapshot update(double candidate) {
            if (!Double.isFinite(candidate) || candidate <= 0) {
                int lost = Math.min(5, misses + 1);
                double held = lost == 5 || tracked == 0 ? Double.POSITIVE_INFINITY : tracked;
                return new FocusSnapshot(Double.POSITIVE_INFINITY, held, lost);
            }
            double next = candidate;
            if (tracked > 0 && Double.isFinite(tracked)
                    && Math.max(candidate, tracked) <= 3 * Math.min(candidate, tracked)) {
                next = tracked * 0.72 + candidate * 0.28;
            }
            return new FocusSnapshot(candidate, next, 0);
        }

        double target(CaptureSettings settings) {
            return settings.focus() == CaptureSettings.Focus.AFC ? tracked : settings.meters();
        }

        boolean sharp(CaptureSettings settings, double near) {
            if (measured < near || misses != 0) return false;
            double target = target(settings);
            if (settings.focus() == CaptureSettings.Focus.AFC && Math.abs(target - measured) > measured * 0.08)
                return false;
            return Math.abs(1 / Math.max(near, target) - 1 / measured) < 0.08;
        }
    }
}
