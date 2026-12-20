package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import dev.becerritoo.minemories.common.Optics;
import dev.becerritoo.minemories.common.PhotoProfile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;

/** 只写显示颜色。测光在前，正式快门不经过此通道。 */
public final class GpuViewfinder {
    private static final ByteBuffer DATA = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder());
    private static RenderPipeline pipeline;
    private static TextureTarget output;
    private static GpuBuffer uniforms;
    private static boolean unavailable;

    private GpuViewfinder() { }

    static boolean unavailable() { return unavailable; }

    private static RenderPipeline pipeline() {
        if (pipeline == null) {
            pipeline = RenderPipeline.builder(RenderPipelines.POST_PROCESSING_SNIPPET)
                    .withLocation(Identifier.fromNamespaceAndPath("minemories", "pipeline/viewfinder"))
                    .withVertexShader(Identifier.fromNamespaceAndPath("minecraft", "core/screenquad"))
                    .withFragmentShader(Identifier.fromNamespaceAndPath("minemories", "core/viewfinder"))
                    .withBindGroupLayout(BindGroupLayout.builder()
                            .withUniform("Scene", UniformType.COMBINED_IMAGE_SAMPLER)
                            .withUniform("SceneDepth", UniformType.COMBINED_IMAGE_SAMPLER)
                            .withUniform("ViewfinderConfig", UniformType.UNIFORM_BUFFER).build())
                    .withColorTargetState(ColorTargetState.DEFAULT).build();
        }
        return pipeline;
    }

    public static void render(Minecraft client, Matrix4f projection) {
        var status = CameraAimController.status();
        if (status == null || !CameraAimController.visible(client)) {
            if (output != null || unavailable) release();
            return;
        }
        var source = client.gameRenderer.mainRenderTarget();
        ViewfinderMeter.render(source);
        if (unavailable) return;
        try {
            var sample = ViewfinderMeter.sample();
            var profile = status.profile();
            draw(source, projection, profile, sample == null ? 0 : sample.correction(),
                    CameraAimController.focusSnapshot().target(profile.settings()), CameraAimController.display() == 0);
        } catch (RuntimeException failure) {
            unavailable = true;
            freeBuffers();
            System.getLogger("Minemories").log(System.Logger.Level.WARNING, "GPU 取景不可用，保留原画与测光", failure);
        }
    }

    private static void draw(RenderTarget source, Matrix4f projection, PhotoProfile profile, double correction,
                             double focus, boolean peak) {
        if (!source.hasDepth() || source.getDepthTextureView() == null || source.getColorTextureView() == null
                || source.getColorTexture().getFormat() != GpuFormat.RGBA8_UNORM)
            throw new IllegalStateException("不支持的取景附件");
        // 只缓存描述；编译对象归当前资源包的 PipelineCache 所有。
        var compiled = RenderSystem.getCompiledPipelineNullable(pipeline());
        if (compiled == null) throw new IllegalStateException("取景着色器编译失败");
        var device = RenderSystem.getDevice();
        if (output != null && (output.width != source.width || output.height != source.height)) freeBuffers();
        if (output == null) {
            output = new TextureTarget("Minemories EVF color", source.width, source.height, GpuFormat.RGBA8_UNORM, null);
            uniforms = device.createBuffer(() -> "Minemories EVF parameters",
                    GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, DATA.capacity());
        }
        parameters(DATA.clear(), profile, correction, focus, peak, source.width, projection,
                device.getDeviceInfo().isZZeroToOne());
        var encoder = device.createCommandEncoder();
        encoder.writeToBuffer(uniforms.slice(), DATA.flip());
        var nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        try (var pass = encoder.createRenderPass(() -> "Minemories EVF", output.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(compiled);
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("Scene", source.getColorTextureView(), nearest);
            pass.setUniform("SceneDepth", source.getDepthTextureView(), nearest);
            pass.setUniform("ViewfinderConfig", uniforms);
            pass.draw(3, 1, 0, 0);
        }
        source.copyColorFrom(output);
    }

    /** 与 viewfinder.fsh 的四个 std140 vec4 同序。透视投影 ndcZ = m32 / 轴距 - m22。 */
    static void parameters(ByteBuffer data, PhotoProfile profile, double correction, double target, boolean peak,
                           int width, Matrix4f projection, boolean zeroToOne) {
        if (projection.m23() != -1 || projection.m33() != 0 || !(projection.m32() > 0))
            throw new IllegalArgumentException("不支持的取景投影");
        Optics lens = profile.optics();
        boolean known = target > 0;
        double focus = known ? Math.max(lens.minimumDistance(), target) : Double.POSITIVE_INFINITY;
        data.putFloat((float) profile.exposureGain(correction)).putFloat((float) profile.whiteBalanceRed())
                .putFloat((float) profile.whiteBalanceBlue()).putFloat(peak && known ? 1 : 0);
        data.putFloat((zeroToOne ? 1 : 2) / projection.m32())
                .putFloat((projection.m22() - (zeroToOne ? 0 : 1)) / projection.m32())
                .putFloat((float) (1 / lens.minimumDistance())).putFloat((float) (1 / focus));
        data.putFloat((float) lens.blurScale(focus, width)).putFloat(known && lens.depthOfField(profile.settings())
                ? Optics.MAX_BLUR_RADIUS : 0).putFloat(profile.lens().ordinal()).putFloat(profile.stock().ordinal());
        data.putFloat(0.08f).putFloat(0.75f).putFloat(0.10f).putFloat(0.24f); // 峰值：屈光度、像素、对比度起止
    }

    public static void release() {
        unavailable = false;
        freeBuffers();
        ViewfinderMeter.release();
    }

    private static void freeBuffers() {
        if (output != null) {
            output.destroyBuffers();
            output = null;
        }
        if (uniforms != null) {
            uniforms.close();
            uniforms = null;
        }
    }
}
