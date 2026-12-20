package dev.becerritoo.minemories.client.mixin;

import dev.becerritoo.minemories.client.CameraAimController;
import dev.becerritoo.minemories.client.Viewfinder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Hud.class)
abstract class InGameHudMixin {
    @Inject(method = "extractRenderState", at = @At("HEAD"), cancellable = true)
    private void minemories$rearHud(CallbackInfo callback) {
        if (CameraAimController.rearActive(Minecraft.getInstance())) callback.cancel();
    }

    @Inject(method = "extractSpyglassOverlay", at = @At("HEAD"), cancellable = true)
    private void minemories$viewfinder(GuiGraphicsExtractor graphics, float scale, CallbackInfo callback) {
        Minecraft client = Minecraft.getInstance();
        if (!CameraAimController.isAimingCamera(client)) return;
        callback.cancel();
        if (CameraAimController.visible(client)) Viewfinder.draw(client, graphics);
    }

    @Inject(method = {"extractCrosshair", "extractHotbarAndDecorations", "extractEffects",
            "extractScoreboardSidebar", "extractBossOverlay"}, at = @At("HEAD"), cancellable = true)
    private void minemories$clearView(CallbackInfo callback) {
        if (CameraAimController.visible(Minecraft.getInstance())) callback.cancel();
    }
}
