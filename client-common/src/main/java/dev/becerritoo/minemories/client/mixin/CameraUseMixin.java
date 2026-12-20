package dev.becerritoo.minemories.client.mixin;

import dev.becerritoo.minemories.client.CameraAimController;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 在原版对方块、实体或空气发出使用包及预测望远镜动作之前分流。 */
@Mixin(Minecraft.class)
abstract class CameraUseMixin {
    @Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
    private void minemories$cameraUse(CallbackInfo callback) {
        if (CameraAimController.useCamera((Minecraft) (Object) this)) callback.cancel();
    }
}
