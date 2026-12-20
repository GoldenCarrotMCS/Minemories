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
    private static int focalLength = 35;

    private static volatile Protocol.CameraStatus status;
    private static volatile boolean metering;
    private static int display, grid, aspect;
    private static double distance;
    private static long nextFocusSample;
    private static boolean hasFocusSample;
    private static boolean focusLocked;
    private static int focusMisses;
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
        hasFocusSample = false;
        focusLocked = false;
        focusMisses = 0;
        distance = 0;
    }
    static Protocol.CameraStatus status() { return status; }
    static boolean metering() { return metering; }
    static double distance() { return distance; }
    static boolean focusLocked() { return focusLocked; }
    static int display() { return display; }
    static int grid() { return grid; }
    static int aspect() { return aspect; }

    public static boolean visible(Minecraft client) {
        return isAimingCamera(client) && client.options.getCameraType().isFirstPerson()
                && client.gui.screen() == null && !client.gui.hud.isHidden();
    }

    public static boolean key(Minecraft client, int key) {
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
        switch (key) {
            case 'V' -> display = (display + 1) % 3;
            case 'G' -> grid = (grid + 1) % 4;
            case 'B' -> aspect = (aspect + 1) % 3;
            default -> { return false; }
        }
        return true;
    }
    public static int focalLength() { return focalLength; }

    private CameraAimController() {
    }

    public static void tick(Minecraft client) {
        if (!isAimingCamera(client)) {
            reset();
            return;
        }
        boolean active = visible(client);
        metering = active && display != 2;
        if (active && System.nanoTime() >= nextFocusSample) {
            nextFocusSample = System.nanoTime() + 100_000_000L;
            var hit = ProjectileUtil.getHitResultOnViewVector(client.player,
                    e -> e.canBeHitByProjectile() && !e.isInvisibleTo(client.player), 64);
            boolean miss = hit == null || hit.getType() == HitResult.Type.MISS;
            double candidate = miss ? Double.POSITIVE_INFINITY
                    : hit.getLocation().distanceTo(client.player.getEyePosition());
            CaptureSettings.Focus focus = status == null ? CaptureSettings.Focus.AFC : status.profile().settings().focus();
            if (miss) focusMisses++; else focusMisses = 0;
            if (focus == CaptureSettings.Focus.AFS && hasFocusSample
                    && Double.isFinite(distance) && distance > 0) {
                focusLocked = true;
            } else {
                distance = stabilizeDistance(distance, candidate, focus, focusLocked);
                if (focus == CaptureSettings.Focus.AFC && focusMisses >= 5) distance = Double.POSITIVE_INFINITY;
                hasFocusSample = true;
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
        metering = false;
        editing = false;
        dialState = null;
        status = null;
        distance = 0;
        nextFocusSample = 0;
        hasFocusSample = false;
        focusLocked = false;
        focusMisses = 0;
        focalLength = 35;
        shutterSent = false;
    }

    static double stabilizeDistance(double previous, double candidate, CaptureSettings.Focus focus, boolean locked) {
        if (locked && Double.isFinite(previous) && previous > 0) return previous;
        if (!Double.isFinite(candidate) || candidate <= 0) {
            return Double.isFinite(previous) && previous > 0 ? previous : Double.POSITIVE_INFINITY;
        }
        if (!Double.isFinite(previous) || previous <= 0) return candidate;
        if (focus == CaptureSettings.Focus.AFS) return candidate;
        double ratio = Math.max(candidate, previous) / Math.min(candidate, previous);
        if (ratio > 3.0) return candidate;
        return previous * 0.72 + candidate * 0.28;
    }
}
