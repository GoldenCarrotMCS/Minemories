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

/** 在通用界面监听器消费点击之前，只接管当前背屏快门的左键按下。 */
@Mixin(MouseHandler.class)
abstract class RearShutterMixin {
    @Inject(method = "onButton", at = @At("HEAD"), cancellable = true)
    private void minemories$rearShutter(long handle, MouseButtonInfo input, int action, CallbackInfo callback) {
        if (action != InputConstants.PRESS || input.button() != InputConstants.MOUSE_BUTTON_LEFT) return;
        var client = Minecraft.getInstance();
        if (!CameraAimController.rearActive(client) || client.gui.overlay() != null || !client.isWindowActive()) return;
        var window = client.getWindow();
        if (handle != window.handle()) return;
        var mouse = (MouseHandler) (Object) this;
        if (CameraAimController.pressRearShutter(client, input.button(),
                mouse.getScaledXPos(window), mouse.getScaledYPos(window))) callback.cancel();
    }
}
