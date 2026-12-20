package dev.becerritoo.minemories.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.becerritoo.minemories.client.WallPhotos;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.DisplayRenderer;
import net.minecraft.client.renderer.entity.state.TextDisplayEntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 只替换成功提交高清四边形的当前实例。保留原版的实体定位、朝向和变换。 */
@Mixin(DisplayRenderer.TextDisplayRenderer.class)
abstract class WallDisplayMixin {
    @Inject(method = "submitInner(Lnet/minecraft/client/renderer/entity/state/TextDisplayEntityRenderState;"
            + "Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;IF)V",
            at = @At("HEAD"), cancellable = true)
    private void minemories$wall(TextDisplayEntityRenderState state, PoseStack pose, SubmitNodeCollector collector,
                                 int light, float progress, CallbackInfo callback) {
        if (WallPhotos.submit(state, pose, collector, light)) callback.cancel();
    }
}
