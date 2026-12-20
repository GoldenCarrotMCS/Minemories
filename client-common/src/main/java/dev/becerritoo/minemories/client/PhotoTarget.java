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
    private static TextureTarget target;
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
        if (probeView != null) { probeView.close(); probeView = null; }
        if (probe != null) { probe.close(); probe = null; }
        if (target != null) { target.destroyBuffers(); target = null; }
    }
    public static void render(GameRenderer renderer) {
        var run = CaptureManager.ready();
        if (run == null) {
            if (!CaptureManager.busy()) release();
            renderer.renderLevel();
            return;
        }
        var window = renderer.mainRenderTarget();
        var shot = run.shot;
        boolean bracket = shot.drive() == Shot.Drive.BRACKET;
        int frame = run.count;
        try {
            if (target != null && (target.width != shot.width() || target.height != shot.height())) release();
            if (target == null) target = new TextureTarget("Minemories sensor", shot.width(), shot.height(),
                    GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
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
