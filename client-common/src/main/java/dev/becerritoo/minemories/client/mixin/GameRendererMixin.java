package dev.becerritoo.minemories.client.mixin;

import dev.becerritoo.minemories.client.GpuViewfinder;
import dev.becerritoo.minemories.client.CameraAimController;
import dev.becerritoo.minemories.client.CaptureManager;
import dev.becerritoo.minemories.client.WallPhotos;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 先取世界颜色与深度，再让原版处理手部、3D HUD 和普通截图。 */
@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
    @Shadow
    @Final
    private Minecraft minecraft;

    @Inject(method = "render", at = @At("HEAD"))
    private void minemories$wallFrame(CallbackInfo callback) { WallPhotos.frame(minecraft); }

    @Inject(method = "onResourceManagerReload", at = @At("HEAD"))
    private void minemories$reload(CallbackInfo callback) {
        WallPhotos.invalidate();
        CaptureManager.cancelWaiting(minecraft);
        GpuViewfinder.release();
    }

    // render3dHud 可能清空主目标深度；原始快门帧与显示后处理不能同时运行。
    @Inject(method = "render3dHud", at = @At("HEAD"))
    private void minemories$world(CameraRenderState camera, PlayerRenderState player, OptionsRenderState options,
                                  boolean postEffects, CallbackInfo callback) {
        if (!CaptureManager.captureWorld(minecraft, camera.projectionMatrix)) {
            GpuViewfinder.render(minecraft, camera.projectionMatrix);
        }
    }

    @Inject(method = "renderItemInHand", at = @At("HEAD"), cancellable = true)
    private void minemories$rearHands(CallbackInfo callback) {
        if (CameraAimController.rearActive(minecraft)) callback.cancel();
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void minemories$release(CallbackInfo callback) {
        WallPhotos.clear(minecraft);
        CaptureManager.cancelWaiting(minecraft);
        GpuViewfinder.release();
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void minemories$captureCleanFrame(CallbackInfo callback) {
        if (minecraft.level == null) GpuViewfinder.release();
        CaptureManager.afterFrameRendered(minecraft);
    }
}
