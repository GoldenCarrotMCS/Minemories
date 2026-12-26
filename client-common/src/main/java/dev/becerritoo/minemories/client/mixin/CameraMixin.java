package dev.becerritoo.minemories.client.mixin;

import dev.becerritoo.minemories.client.CaptureManager;
import dev.becerritoo.minemories.common.Optics;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Camera.class)
abstract class CameraMixin {
    @Inject(method = "calculateFov", at = @At("RETURN"), cancellable = true)
    private void minemories$lensProjection(float partialTick, CallbackInfoReturnable<Float> result) {
        double mm = CaptureManager.renderingLens(Minecraft.getInstance());
        if (mm != 35) result.setReturnValue(Optics.projectedFov(result.getReturnValue(), mm));
    }
}
