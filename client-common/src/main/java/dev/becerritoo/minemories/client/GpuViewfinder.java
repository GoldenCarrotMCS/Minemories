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
import dev.becerritoo.minemories.common.FilmProcess;
import dev.becerritoo.minemories.common.SensorResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;

/** 只写显示颜色。测光在前，正式快门不经过此通道。 */
public final class GpuViewfinder {
    private static final ByteBuffer DATA = ByteBuffer.allocateDirect(96).order(ByteOrder.nativeOrder());
    private static RenderPipeline pipeline;
    private static TextureTarget output;
    private static GpuBuffer uniforms;
    private static boolean unavailable;
    private static boolean probed;
    private static volatile CaptureOrientation detected = CaptureOrientation.NORMAL;

    private GpuViewfinder() { }

    static boolean unavailable() { return unavailable; }

    static CaptureOrientation orientation() {
        var setting = MinemoriesClient.config().cameraOrientation;
        return setting == CaptureOrientation.AUTO ? detected : setting;
    }

    /** 用与快门相同的颜色格式和截图路径标定屏幕四角，不依赖场景内容或后端名称。 */
    private static void calibrate(RenderTarget source, com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline compiled) {
        if (probed) return;
        probed = true;
        TextureTarget probe = null;
        try {
            probe = new TextureTarget("Minemories orientation", 4, 4, GpuFormat.RGBA8_UNORM, null);
            DATA.clear().putFloat(-2).position(DATA.capacity());
            pass(source, probe, compiled);
            var target = probe;
            net.minecraft.client.Screenshot.takeScreenshot(target, image -> {
                try (image) {
                    detected = CaptureOrientation.detect(image.getPixel(0, 0), image.getPixel(3, 0),
                            image.getPixel(0, 3), image.getPixel(3, 3));
                } finally { Minecraft.getInstance().execute(target::destroyBuffers); }
            });
        } catch (RuntimeException failure) {
            if (probe != null) probe.destroyBuffers();
            System.getLogger("Minemories").log(System.Logger.Level.WARNING, "方向标定失败，沿用原版行序", failure);
        }
    }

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
        ClipCapture.check(client);
        var status = CameraAimController.status();
        if (status == null || !CameraAimController.visible(client)) {
            ClipCapture.stop();
            if (output != null || uniforms != null || unavailable) releaseViewfinder();
            return;
        }
        var source = client.gameRenderer.mainRenderTarget();
        RearScreen rear = client.gui.screen() instanceof RearScreen screen ? screen : null;
        Shot shot = rear == null ? null : rear.shot();
        ViewfinderMeter.render(source, shot);
        if (unavailable) return;
        try {
            var sample = ViewfinderMeter.sample();
            var profile = status.profile();
            double live = sample == null ? 0 : sample.correction();
            int mm = profile.optics().mm();
            double focus = CameraAimController.focusSnapshot().target(profile.settings());
            draw(source, projection, profile, rear == null ? mm : rear.frameMm(mm), rear == null ? null : rear.layout(),
                    shot, shot == null ? live : shot.correction(live),
                    rear == null ? focus : rear.movieFocus(focus), CameraAimController.display() == 0);
        } catch (RuntimeException failure) {
            ClipCapture.stop();
            unavailable = true;
            freeBuffers();
            System.getLogger("Minemories").log(System.Logger.Level.WARNING, "GPU 取景不可用，保留原画与测光", failure);
        }
    }

    private static void draw(RenderTarget source, Matrix4f projection, PhotoProfile profile, double focalMm, RearLayout rear,
                             Shot shot, double correction, double focus, boolean peak) {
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
            if (uniforms == null) uniforms = device.createBuffer(() -> "Minemories EVF parameters",
                    GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, DATA.capacity());
        }
        calibrate(source, compiled);
        if (rear != null) ClipCapture.render(target -> {
            // 用同一个世界颜色和深度独立显影。扩大视口以截取中央 16:9，峰值和 GUI 不入片。
            double aspect = source.width / (double) source.height;
            float w = (float) (1 / Shot.DEFAULT.spanX(aspect)), h = (float) (1 / Shot.DEFAULT.spanY(aspect));
            parameters(DATA.clear(), profile, correction, focus, false, source.width, projection,
                    device.getDeviceInfo().isZZeroToOne(), focalMm);
            DATA.putFloat((1 - w) / 2).putFloat((1 - h) / 2).putFloat(w).putFloat(h);
            sensor(DATA, profile, correction, Shot.DEFAULT, aspect, focalMm);
            pass(source, target, compiled, FilterMode.LINEAR);
        });
        parameters(DATA.clear(), profile, correction, focus, peak, source.width, projection,
                device.getDeviceInfo().isZZeroToOne(), focalMm);
        if (rear == null) DATA.putFloat(0).putFloat(0).putFloat(1).putFloat(1);
        else rear.writeViewport(DATA);
        sensor(DATA, profile, correction, shot, source.width / (double) source.height, focalMm);
        pass(source, output, compiled);
        source.copyColorFrom(output);
    }

    static void sensor(ByteBuffer data, PhotoProfile profile, double correction, Shot shot, double aspect) {
        sensor(data, profile, correction, shot, aspect, profile.optics().mm());
    }

    static void sensor(ByteBuffer data, PhotoProfile profile, double correction, Shot shot, double aspect, double focalMm) {
        var response = SensorResponse.of(profile, correction, FilmProcess.NORMAL, false);
        data.putFloat((float) response.shoulder())
                .putFloat(profile.vignette() ? (float) profile.optics().vignetteStrength(focalMm) : 0)
                .putFloat(shot == null ? 1 : (float) shot.spanX(aspect))
                .putFloat(shot == null ? 1 : (float) shot.spanY(aspect));
    }

    static void feedback(RenderTarget source, RenderTarget window, Shot shot) {
        double aspect = window.width / (double) window.height;
        float w = (float) shot.spanX(aspect), h = (float) shot.spanY(aspect);
        if (w == 1 && h == 1) {
            source.blitAndBlendToTexture(window.getColorTextureView(), window.getDepthTextureView());
            return;
        }
        var compiled = RenderSystem.getCompiledPipelineNullable(pipeline());
        if (compiled == null) return;
        if (uniforms == null) uniforms = RenderSystem.getDevice().createBuffer(() -> "Minemories feedback",
                GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, DATA.capacity());
        DATA.clear().putFloat(-1).position(64);
        DATA.putFloat((1-w)/2).putFloat((1-h)/2).putFloat(w).putFloat(h).position(DATA.capacity());
        pass(source, window, compiled);
    }

    private static void pass(RenderTarget source, RenderTarget destination, com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline compiled) {
        pass(source, destination, compiled, FilterMode.NEAREST);
    }

    private static void pass(RenderTarget source, RenderTarget destination,
                             com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline compiled, FilterMode filter) {
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        encoder.writeToBuffer(uniforms.slice(), DATA.flip());
        var nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        try (var pass = encoder.createRenderPass(() -> "Minemories EVF", destination.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(compiled);
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("Scene", source.getColorTextureView(), RenderSystem.getSamplerCache().getClampToEdge(filter));
            pass.setUniform("SceneDepth", source.getDepthTextureView(), nearest);
            pass.setUniform("ViewfinderConfig", uniforms);
            pass.draw(3, 1, 0, 0);
        }
    }

    /** 与 viewfinder.fsh 的前四个 std140 vec4 同序。 */
    static void parameters(ByteBuffer data, PhotoProfile profile, double correction, double target, boolean peak,
                           int width, Matrix4f projection, boolean zeroToOne) {
        parameters(data, profile, correction, target, peak, width, projection, zeroToOne, profile.optics().mm());
    }

    static void parameters(ByteBuffer data, PhotoProfile profile, double correction, double target, boolean peak,
                           int width, Matrix4f projection, boolean zeroToOne, double focalMm) {
        var depth = DepthProjection.from(projection, zeroToOne);
        Optics lens = profile.optics();
        boolean known = target > 0;
        double focus = known ? Math.max(lens.minimumDistance(), target) : Double.POSITIVE_INFINITY;
        data.putFloat((float) profile.exposureGain(correction)).putFloat((float) profile.whiteBalanceRed())
                .putFloat((float) profile.whiteBalanceBlue()).putFloat(peak && known ? 1 : 0);
        data.putFloat(depth.scale()).putFloat(depth.offset())
                .putFloat((float) (1 / lens.minimumDistance())).putFloat((float) (1 / focus));
        data.putFloat((float) lens.blurScale(focus, width, focalMm)).putFloat(known && lens.depthOfField(profile.settings())
                ? Optics.MAX_BLUR_RADIUS : 0).putFloat(profile.lens().ordinal()).putFloat(profile.stock().ordinal());
        data.putFloat(0.08f).putFloat(0.75f).putFloat(0.10f).putFloat(0.24f); // 峰值：屈光度、像素、对比度起止
    }

    public static void finishFrame() {
        ClipCapture.finishTail(false);
    }

    public static void release() {
        ClipCapture.stop();
        ClipCapture.finishTail(true);
        releaseViewfinder();
    }

    private static void releaseViewfinder() {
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
