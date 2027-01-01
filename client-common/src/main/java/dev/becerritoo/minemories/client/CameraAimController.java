package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.platform.InputConstants;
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

/** 主手相机优先走背屏，旧版举机才读取攻击键并在每次连续瞄准时只发送一次快门。 */
public final class CameraAimController {
    private static final Identifier CAMERA_MODEL = Identifier.fromNamespaceAndPath("minemories", "camera");
    private static boolean shutterSent;
    private static int heldSlot = -1;
    private static final RearOpening opening = new RearOpening();
    private static ItemStack heldCamera;
    private static RearScreen.PanelState panelShot;
    private static int focalLength = 35;

    private static volatile Protocol.CameraStatus status;
    private static volatile boolean metering;
    private static int display, grid, aspect;
    private static long nextFocusSample;
    private static FocusSnapshot focus = FocusSnapshot.initial();
    private static volatile Protocol.DialState dialState;
    private static final Protocol.Dial[] DIALS = Protocol.Dial.values();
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

    public static boolean rearOwnsInput(Minecraft client) {
        return rearActive(client) || opening.ownsInput() && client.player != null
                && client.options.getCameraType().isFirstPerson() && isCamera(client.player.getMainHandItem());
    }

    public static boolean visible(Minecraft client) {
        if (rearActive(client)) return true;
        return !rearOwnsInput(client) && isAimingCamera(client) && client.options.getCameraType().isFirstPerson()
                && client.gui.screen() == null && !client.gui.hud.isHidden();
    }

    public static boolean key(Minecraft client, int key) {
        if (client.gui.screen() instanceof RearScreen screen) {
            if (screen.editingTitle()) return false;
            if (key != InputConstants.KEY_RETURN && key != InputConstants.KEY_NUMPADENTER) return false;
            if (client.gui.overlay() != null || !client.isWindowActive()) return false;
            screen.pressShutter();
            return true;
        }
        if (key == InputConstants.KEY_R && client.player != null && client.gui.screen() == null && !client.player.isUsingItem()
                && isCamera(client.player.getMainHandItem())) {
            if (!NetworkBridge.cameraControl(new byte[]{Protocol.VERSION, Protocol.CAMERA_PANEL})) return false;
            trackCamera(client);
            cancelOpening();
            return true;
        }
        if (!visible(client)) return false;
        if (key == InputConstants.KEY_R && status != null && dialState != null) {
            if (NetworkBridge.cameraControl(Protocol.encodeEdit(!editing))) {
                editing = !editing;
                if (editing && display == 2) display = 0;
            }
            return true;
        }
        if (editing) {
            switch (key) {
                case InputConstants.KEY_UP -> selected = Math.floorMod(selected - 1, DIALS.length);
                case InputConstants.KEY_DOWN -> selected = (selected + 1) % DIALS.length;
                case InputConstants.KEY_LEFT, InputConstants.KEY_RIGHT -> NetworkBridge.cameraControl(
                        Protocol.encodeDial(dial(0), key == InputConstants.KEY_RIGHT ? 1 : -1));
                case InputConstants.KEY_V -> display = (display + 1) % 2;
                default -> { return false; }
            }
            return true;
        }
        return aid(key);
    }

    static boolean aid(int key) {
        switch (key) {
            case InputConstants.KEY_V -> display = (display + 1) % 3;
            case InputConstants.KEY_G -> {
                // 简洁显示隐藏所有辅助。第一次按 G 先恢复可见网格，避免在后台空转。
                if (display == 2) {
                    display = 0;
                    if (grid == 3) grid = 0;
                } else grid = (grid + 1) % 4;
            }
            case InputConstants.KEY_B -> aspect = (aspect + 1) % 3;
            default -> { return false; }
        }
        return true;
    }
    public static int focalLength() { return focalLength; }

    private CameraAimController() {
    }

    public static void motionFrame(Minecraft client) {
        if (client.gui.screen() instanceof RearScreen screen) screen.motionFrame(System.nanoTime());
    }

    public static boolean immersiveMove(Minecraft client, double dx, double dy) {
        if (!(client.gui.screen() instanceof RearScreen screen) || !screen.immersive()) return false;
        screen.turnRelative(dx, dy);
        return true;
    }

    public static boolean immersiveButton(Minecraft client, int button, int action) {
        if (!(client.gui.screen() instanceof RearScreen screen) || !screen.immersive()) return false;
        screen.immersiveButton(button, action);
        return true;
    }

    public static boolean pressRearShutter(Minecraft client, int button, double x, double y) {
        if (!(client.gui.screen() instanceof RearScreen screen) || screen.editingTitle() || screen.layout() == null
                || !screen.layout().shutterPress(button, x, y)) return false;
        screen.pressShutter();
        return true;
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

    private static void trackCamera(Minecraft client) {
        int slot = client.player.getInventory().getSelectedSlot();
        if (heldCamera == null || heldSlot != slot || !ItemStack.matches(heldCamera, client.player.getMainHandItem())) {
            cancelOpening();
            heldCamera = client.player.getMainHandItem().copy();
            panelShot = null;
            heldSlot = slot;
            opening.changeHand();
        }
    }

    private static void closePending() {
        if (opening.pending() != 0) NetworkBridge.cameraControl(new Protocol.RearControl(
                opening.pending(), heldSlot, Protocol.RearAction.CLOSE, null).encode());
    }

    private static void cancelOpening() {
        closePending();
        opening.cancel();
    }

    public static boolean useCamera(Minecraft client) {
        if (rearActive(client)) return true;
        if (client.gui.screen() != null || !eligible(client)) return false;
        // 同一刻可能先用数字键换槽再按使用键，不能依赖 tick 开始时的旧物品。
        trackCamera(client);
        boolean sneaking = client.player.isShiftKeyDown() || client.options.keyShift.isDown();
        if (CaptureManager.busy() || opening.use(NetworkBridge.serverAvailable(), sneaking)) return true;
        // 先潜行再右键才交给 Paper 打开器材或取消倒计时。
        cancelOpening();
        return false;
    }

    private static void watchHand(Minecraft client) {
        if (!client.options.keyUse.isDown()) opening.released();
        if (rearActive(client)) {
            if (!sameCamera(client)) client.gui.setScreen(null);
            return;
        }
        if (client.player == null || !isCamera(client.player.getMainHandItem())) {
            if (heldCamera != null) cancelOpening();
            heldCamera = null;
            panelShot = null;
            return;
        }
        trackCamera(client);
        if (client.gui.screen() != null || !eligible(client) || CaptureManager.busy()) {
            if (opening.requested() || client.player.isUsingItem()) cancelOpening();
            return;
        }
        long now = System.nanoTime();
        if (opening.expired(now)) {
            closePending();
            opening.timeout();
            client.player.sendSystemMessage(net.minecraft.network.chat.Component.literal(opening.ownsInput()
                    ? "§e背屏未响应，请松开后再次右键重试。" : "§e服务器未响应背屏请求，可松开后再次右键使用旧取景。"));
            return;
        }
        if (client.player.isShiftKeyDown() || client.options.keyShift.isDown()) return;
        int id = opening.tick(opening.needsChannel() && NetworkBridge.serverAvailable(), now);
        if (opening.channelMissing()) {
            opening.cancel();
            client.player.sendSystemMessage(net.minecraft.network.chat.Component.literal(opening.ownsInput()
                    ? "§e背屏连接暂不可用，请稍后重新右键。" : "§e未连接背屏服务，可松开后再次右键使用旧取景。"));
            return;
        }
        if (id != 0 && !NetworkBridge.cameraControl(new Protocol.RearControl(id, heldSlot, Protocol.RearAction.OPEN, null).encode())) {
            opening.cancel();
            client.player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§e背屏请求发送失败，请重新右键。"));
        }
    }

    static void leavingForPanel(RearScreen.PanelState state) { panelShot = state; }

    public static void receiveNotice(Protocol.RearNotice notice) {
        var client = Minecraft.getInstance();
        if (notice.session() != opening.session() || !sameCamera(client) || CaptureManager.busy()) return;
        if (notice.hint() == Protocol.RearHint.RESUME) {
            // 只有从背屏进入的器材菜单明确选择“返回取景”才能重新申请。Esc 不触发。
            if (panelShot != null && client.gui.screen() == null) opening.resume();
        } else if (client.gui.screen() instanceof RearScreen screen) screen.notice(notice.hint());
        else if ((notice.hint() == Protocol.RearHint.UNAVAILABLE || notice.hint() == Protocol.RearHint.EXPIRED
                || notice.hint() == Protocol.RearHint.BUSY) && opening.acknowledge(notice.session(), System.nanoTime())) {
            String message = switch (notice.hint()) {
                case BUSY -> "背屏打开过快，请稍后重新右键";
                case UNAVAILABLE -> "暂时无法打开背屏，请检查相机、权限或倒计时后重新右键";
                default -> notice.hint().text;
            };
            client.player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§e" + message + "。"));
        }
    }

    public static void receiveBody(Protocol.BodyState state) {
        var client = Minecraft.getInstance();
        if (sameCamera(client) && client.gui.screen() instanceof RearScreen screen) screen.bodyState(state);
    }

    public static void receiveRear(Protocol.RearState state) {
        var client = Minecraft.getInstance();
        if (!sameCamera(client) || CaptureManager.busy()) return;
        if (client.gui.screen() instanceof RearScreen screen) {
            screen.confirm(state);
        } else if (client.gui.screen() == null && opening.acknowledge(state.session(), System.nanoTime())) {
            clearAim();
            var screen = new RearScreen(state.session(), heldSlot);
            screen.confirm(state);
            client.gui.setScreen(screen);
            if (panelShot != null) {
                screen.restorePanel(panelShot);
                panelShot = null;
            }
        }
    }

    public static void tick(Minecraft client) {
        watchHand(client);
        if (!rearActive(client) && (rearOwnsInput(client) || !isAimingCamera(client))) {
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
        opening.disconnect();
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
