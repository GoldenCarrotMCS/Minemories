package dev.becerritoo.minemories.client.mixin;

import dev.becerritoo.minemories.client.WallPhotos;
import net.minecraft.client.renderer.MapRenderer;
import net.minecraft.client.renderer.state.MapRenderState;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 只替换当前帧的纹理引用。原版地图数据、标记和手持姿势保持不变。 */
@Mixin(MapRenderer.class)
abstract class PhotoMapMixin {
    @Inject(method = "extractRenderState", at = @At("RETURN"))
    private void minemories$heldPhoto(MapId id, MapItemSavedData data, MapRenderState state, CallbackInfo callback) {
        if (!data.locked) return;
        var photo = WallPhotos.held(id);
        if (photo != null) state.texture = photo.name();
    }
}
