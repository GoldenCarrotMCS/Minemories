package dev.becerritoo.minemories.client.mixin;

import dev.becerritoo.minemories.client.WallPhotos;
import net.minecraft.client.renderer.entity.ItemFrameRenderer;
import net.minecraft.client.renderer.entity.state.ItemFrameRenderState;
import net.minecraft.world.entity.decoration.ItemFrame;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemFrameRenderer.class)
abstract class PhotoFrameMixin {
    @Inject(method = "extractRenderState(Lnet/minecraft/world/entity/decoration/ItemFrame;"
            + "Lnet/minecraft/client/renderer/entity/state/ItemFrameRenderState;F)V", at = @At("RETURN"))
    private void minemories$framedPhoto(ItemFrame frame, ItemFrameRenderState state, float delta, CallbackInfo callback) {
        if (state.mapId == null) return;
        var texture = WallPhotos.framed(frame, state.mapId, state.distanceToCameraSq);
        if (texture != null) state.mapRenderState.texture = texture;
    }
}
