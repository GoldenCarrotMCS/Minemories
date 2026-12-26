package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.GameRenderer;

/** 仅在快门的世界绘制段重定向帧图入口，不缩放游戏窗口，不递归调用 render。 */
public final class PhotoTarget {
    // Iris 1.12.3 给 RenderTarget 注入此虚方法。它按版本号决定是否换绑深度，
    // 而窗口和新建的 TextureTarget 各自从 0 计数。为每个独立目标保留负数版本，
    // 使来回切换（包括同分辨率）都会重新绑定。没有 Iris 时只是普通 TextureTarget。
    static final class SensorTarget extends TextureTarget {
        private static int nextVersion = Integer.MIN_VALUE;
        private final int version = allocateVersion();

        static int allocateVersion() { return nextVersion++; }

        SensorTarget(int width, int height) {
            super("Minemories sensor", width, height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
        }

        public int iris$getDepthBufferVersion() { return version; }
    }

    private static TextureTarget target;
    private static StripReadback strips;
    private static boolean active, aligning, probing;
    private static GpuTexture probe;
    private static GpuTextureView probeView;

    private static FrameAlignment.Pose pose;

    public static GpuTextureView lightmap() { return active && probing ? probeView : null; }

    public static void recordProjection(GameRenderer renderer, org.joml.Matrix4f rendered) {
        if (!active || !aligning) return;
        var camera = renderer.gameRenderState().levelRenderState.cameraRenderState;
        var eye = camera.pos;
        pose = FrameAlignment.Pose.snapshot(target.width, target.height, eye.x(), eye.y(), eye.z(),
                camera.projectionMatrix, rendered, camera.viewRotationMatrix);
    }

    static FrameAlignment.Pose pose() { return pose; }
    private PhotoTarget() { }
    public static RenderTarget current() { return active ? target : null; }
    public static void release() {
        if (active) return;
        if (strips != null) { strips.close(); strips = null; }
        if (probeView != null) { probeView.close(); probeView = null; }
        if (probe != null) { probe.close(); probe = null; }
        if (target != null) { target.destroyBuffers(); target = null; }
    }

    static void readLarge(Exposure owner, java.util.function.Consumer<com.mojang.blaze3d.platform.NativeImage> done) {
        if (!active || strips != null) throw new IllegalStateException("快门目标不可用");
        strips = new StripReadback(owner, target.getColorTexture(), done);
        strips.advance();
    }

    static String sizeProblem(Shot shot, GameRenderer renderer) {
        if (shot.scale() == 1) return null;
        var device = RenderSystem.tryGetDevice();
        if (device == null) return "渲染设备尚未就绪";
        var runtime = Runtime.getRuntime();
        long heap = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory());
        return sizeProblem(shot, device.getDeviceInfo().limits(), renderer.useImprovedTransparency(), heap);
    }

    static String sizeProblem(Shot shot, com.mojang.renderpearl.api.device.DeviceLimits limits,
                              boolean transparency, long heap) {
        // 增强透明使用同尺寸的 RGBA32F 深度边界附件，比 RGBA8 和 D32 都大。
        int edge = Math.max(shot.width(), shot.height());
        int bound = Math.min(limits.maxTextureSizeForFormat(GpuFormat.RGBA8_UNORM),
                limits.maxTextureSizeForFormat(GpuFormat.D32_FLOAT));
        if (edge > bound) return "设备纹理上限不足，请降低尺寸";
        if (transparency && edge > limits.maxTextureSizeForFormat(GpuFormat.RGBA32_FLOAT))
            return "透明附件过大，请降低尺寸";
        // 全尺寸景深 double[]、解码图、两张光学工作图及 PNG 编码/副本的堆余量估计。
        long perPixel = shot.drive() == Shot.Drive.SINGLE ? 32L : 56L;
        if (shot.drive() == Shot.Drive.STACK) perPixel += 2; // 配准计数与畸变校正后的取样位置
        if (heap < perPixel * shot.width() * shot.height() + (128L << 20)) return "堆内存余量不足，请降低尺寸";
        return null;
    }

    public static void render(GameRenderer renderer) {
        if (strips != null) {
            try {
                // 取消后的旧回调只会改旧对象的 ready，不读取新一轮的快门纹理。
                if (!CaptureManager.reading(strips.owner) || strips.advance()) release();
            } catch (RuntimeException failure) {
                release();
                CaptureManager.fail(failure);
            }
        }
        var run = CaptureManager.ready();
        if (run == null) {
            if (!CaptureManager.busy()) release();
            renderer.renderLevel();
            return;
        }
        if (run.safe) {
            // 沿用原版世界帧，不替换主目标、投影或光照贴图，也不绘制快门回显。
            CaptureManager.trace("兼容模式 · 绘制窗口世界帧");
            var scene = renderer.gameRenderState().levelRenderState;
            boolean outlines = scene.shouldShowEntityOutlines;
            try {
                scene.shouldShowEntityOutlines = false;
                renderer.renderLevel();
            } finally {
                scene.shouldShowEntityOutlines = outlines;
            }
            return;
        }
        var window = renderer.mainRenderTarget();
        var shot = run.shot;
        String problem = run.count == 0 ? sizeProblem(shot, renderer) : null;
        if (problem != null) {
            CaptureManager.fail(new IllegalStateException(problem));
            renderer.renderLevel();
            return;
        }
        boolean bracket = shot.drive() == Shot.Drive.BRACKET;
        int frame = run.count;
        if (frame == 0) CaptureManager.trace("独立目标 · " + shot.width() + "×" + shot.height());
        try {
            if (target != null && (target.width != shot.width() || target.height != shot.height())) release();
            if (target == null) target = new SensorTarget(shot.width(), shot.height());
            if (bracket) {
                if (frame == 0) run.light = new BracketLight(renderer.gameRenderState().lightmapRenderState);
                else uploadProbe(run.light, frame);
            }
        } catch (RuntimeException failure) {
            CaptureManager.fail(failure);
            renderer.renderLevel();
            return;
        }
        var state = renderer.gameRenderState();
        var level = state.levelRenderState;
        var camera = level.cameraRenderState;
        var projection = camera.projectionMatrix;
        boolean outlines = level.shouldShowEntityOutlines;
        try {
            probing = bracket && frame > 0;
            camera.projectionMatrix = shot.projection(projection, window.width / (double) window.height);
            level.shouldShowEntityOutlines = false;
            aligning = shot.drive().align();
            active = true;
            renderer.renderLevel();
        } finally {
            active = aligning = probing = false;
            pose = null;
            level.shouldShowEntityOutlines = outlines;
            camera.projectionMatrix = projection;
        }
        try {
            GpuViewfinder.feedback(target, window, shot);
        } catch (RuntimeException error) {
            System.getLogger("Minemories").log(System.Logger.Level.WARNING, "快门回显失败，保留原片", error);
        }
    }

    private static void uploadProbe(BracketLight light, int frame) {
        var device = RenderSystem.getDevice();
        int size = BracketLight.SIZE;
        if (probe == null) probe = device.createTexture("Minemories bracket light",
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA16_FLOAT, size, size, 1, 1);
        if (probeView == null) probeView = device.createTextureView(probe);
        device.createCommandEncoder().writeToTexture(probe, light.frame(frame), 0, 0, 0, 0, size, size);
    }
}
