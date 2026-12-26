package dev.becerritoo.minemories.client.mixin;

import dev.becerritoo.minemories.client.GpuViewfinder;
import dev.becerritoo.minemories.client.PhotoTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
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

    @Inject(method = {"lightmap", "levelLightmap"}, at = @At("HEAD"), cancellable = true)
    private void minemories$bracketLight(CallbackInfoReturnable<GpuTextureView> result) {
        var probe = PhotoTarget.lightmap();
        if (probe != null) result.setReturnValue(probe);
    }

    @Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;renderLevel()V"))
    private void minemories$renderSensor(GameRenderer renderer) { PhotoTarget.render(renderer); }

    @ModifyArg(method = "renderLevel", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"), index = 0)
    private Matrix4f minemories$projection(Matrix4f projection) {
        PhotoTarget.recordProjection(minecraft.gameRenderer, projection);
        return projection;
    }

    @Inject(method = "mainRenderTarget", at = @At("HEAD"), cancellable = true)
    private void minemories$target(CallbackInfoReturnable<RenderTarget> result) {
        if (PhotoTarget.current() != null) result.setReturnValue(PhotoTarget.current());
    }

    @Inject(method = "shouldRenderBlockOutline", at = @At("HEAD"), cancellable = true)
    private void minemories$outline(CallbackInfoReturnable<Boolean> result) {
        if (PhotoTarget.current() != null || CaptureManager.safeWorld() || CameraAimController.rearActive(minecraft)) result.setReturnValue(false);
    }

    @Inject(method = "render", at = @At("HEAD"))
    private void minemories$beginFrame(CallbackInfo callback) {
        CameraAimController.motionFrame(minecraft);
        WallPhotos.frame(minecraft);
    }

    @Inject(method = "onResourceManagerReload", at = @At("HEAD"))
    private void minemories$reload(CallbackInfo callback) {
        WallPhotos.invalidate();
        CaptureManager.cancelWaiting(minecraft);
        PhotoTarget.release();
        GpuViewfinder.release();
    }

    // render3dHud 可能清空主目标深度；原始快门帧与显示后处理不能同时运行。
    @Inject(method = "render3dHud", at = @At("HEAD"), cancellable = true)
    private void minemories$world(CameraRenderState camera, PlayerRenderState player, OptionsRenderState options,
                                  boolean postEffects, CallbackInfo callback) {
        if (PhotoTarget.current() != null) callback.cancel();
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
        PhotoTarget.release();
        GpuViewfinder.release();
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void minemories$captureCleanFrame(CallbackInfo callback) {
        if (minecraft.level == null) { GpuViewfinder.release(); PhotoTarget.release(); }
        GpuViewfinder.finishFrame();
        CaptureManager.afterFrameRendered(minecraft);
    }
}
