package dev.becerritoo.minemories.client.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import dev.becerritoo.minemories.client.CameraAimController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 普通背屏只接管快门，沉浸取景使用相对位移和独立按键。 */
@Mixin(MouseHandler.class)
abstract class RearShutterMixin {
    @Inject(method = "onMove", at = @At("HEAD"), cancellable = true)
    private void minemories$relative(long handle, double x, double y, double dx, double dy, CallbackInfo callback) {
        var client = Minecraft.getInstance();
        if (handle != 0 && handle != client.getWindow().handle()) return;
        if (CameraAimController.immersiveMove(client, dx, dy)) callback.cancel();
    }

    @Inject(method = "onButton", at = @At("HEAD"), cancellable = true)
    private void minemories$rearShutter(long handle, MouseButtonInfo input, int action, CallbackInfo callback) {
        var client = Minecraft.getInstance();
        if (!CameraAimController.rearActive(client) || client.gui.overlay() != null || !client.isWindowActive()) return;
        var window = client.getWindow();
        if (handle != 0 && handle != window.handle()) return;
        if (CameraAimController.immersiveButton(client, input.button(), action)) {
            callback.cancel();
            return;
        }
        if (action != InputConstants.PRESS || input.button() != InputConstants.MOUSE_BUTTON_LEFT) return;
        var mouse = (MouseHandler) (Object) this;
        if (CameraAimController.pressRearShutter(client, input.button(),
                mouse.getScaledXPos(window), mouse.getScaledYPos(window))) callback.cancel();
    }
}
