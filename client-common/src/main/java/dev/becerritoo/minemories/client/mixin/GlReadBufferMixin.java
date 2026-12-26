package dev.becerritoo.minemories.client.mixin;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.textures.GpuTexture;
import dev.becerritoo.minemories.client.GlReadBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 26.3 的 GL 编码器复用一个 readFbo。深度读回选了 GL_NONE，解绑不会重置该 FBO 的选择。 */
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlCommandEncoder", remap = false)
abstract class GlReadBufferMixin {
    @Inject(method = "copyTextureToBuffer(Lcom/mojang/renderpearl/api/textures/GpuTexture;"
            + "Lcom/mojang/renderpearl/api/buffers/GpuBuffer;JLjava/lang/Runnable;IIIII)V",
            at = @At(value = "INVOKE", shift = At.Shift.AFTER,
                    target = "Lcom/mojang/renderpearl/backend/opengl/GlStateManager;_readPixels(IIIIIIJ)V"))
    private void minemories$restoreColorRead(GpuTexture texture, GpuBuffer buffer, long offset, Runnable done,
                                            int mip, int x, int y, int width, int height, CallbackInfo callback) {
        GlReadBuffer.afterRead(texture.getFormat().hasDepthAspect());
    }
}
