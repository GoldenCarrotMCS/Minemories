package dev.becerritoo.minemories.client.mixin;

import dev.becerritoo.minemories.client.ViewfinderMeter;
import dev.becerritoo.minemories.client.CaptureManager;
import dev.becerritoo.minemories.client.WallPhotos;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 在一帧绘制完成后通知截图管理器，以便取得隐藏 HUD 后的画面。 */
@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
    @Shadow
    @Final
    private Minecraft minecraft;

    @Inject(method = "render", at = @At("HEAD"))
    private void minemories$wallFrame(CallbackInfo callback) { WallPhotos.frame(minecraft); }

    @Inject(method = "onResourceManagerReload", at = @At("HEAD"))
    private void minemories$reloadWall(CallbackInfo callback) { WallPhotos.invalidate(); }

    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void minemories$sampleScene(CallbackInfo callback) {
        ViewfinderMeter.render(minecraft.gameRenderer.mainRenderTarget());
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void minemories$release(CallbackInfo callback) {
        WallPhotos.clear(minecraft);
        ViewfinderMeter.release();
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void minemories$captureCleanFrame(CallbackInfo callback) {
        if (minecraft.level == null) ViewfinderMeter.release();
        CaptureManager.afterFrameRendered(minecraft);
    }
}
