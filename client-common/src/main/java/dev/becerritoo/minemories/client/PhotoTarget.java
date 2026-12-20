package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.state.LightmapRenderState;
import org.joml.Vector3f;

/** 仅在快门的世界绘制段重定向帧图入口，不缩放游戏窗口，不递归调用 render。 */
public final class PhotoTarget {
    private static TextureTarget target;
    private static boolean active, aligning;
    private static FrameAlignment.Pose pose;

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
        if (!active && target != null) { target.destroyBuffers(); target = null; }
    }
    public static void render(GameRenderer renderer, Lightmap lightmap) {
        var run = CaptureManager.ready();
        if (run == null) {
            if (!CaptureManager.busy()) release();
            renderer.renderLevel();
            return;
        }
        var window = renderer.mainRenderTarget();
        var shot = run.shot;
        try {
            if (target != null && (target.width != shot.width() || target.height != shot.height())) release();
            if (target == null) target = new TextureTarget("Minemories sensor", shot.width(), shot.height(),
                    GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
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
        var light = state.lightmapRenderState;
        float gain = shot.drive().gain(run.count);
        try {
            if (gain != 1) relight(lightmap, light, gain);
            camera.projectionMatrix = shot.projection(projection, window.width / (double) window.height);
            level.shouldShowEntityOutlines = false;
            aligning = shot.drive().align();
            active = true;
            renderer.renderLevel();
        } finally {
            active = aligning = false;
            pose = null;
            level.shouldShowEntityOutlines = outlines;
            camera.projectionMatrix = projection;
            if (gain != 1) relight(lightmap, light, 1);
        }
        try {
            GpuViewfinder.feedback(target, window, shot);
        } catch (RuntimeException error) {
            System.getLogger("Minemories").log(System.Logger.Level.WARNING, "快门回显失败，保留原片", error);
        }
    }
    private static void relight(Lightmap map, LightmapRenderState light, float gain) {
        float block = light.blockFactor, sky = light.skyFactor;
        var ambient = light.ambientColor;
        boolean dirty = light.needsUpdate;
        try {
            light.blockFactor *= gain;
            light.skyFactor *= gain;
            light.ambientColor = new Vector3f(ambient).mul(gain);
            light.needsUpdate = true;
            map.render(light);
        } finally {
            light.blockFactor = block;
            light.skyFactor = sky;
            light.ambientColor = ambient;
            light.needsUpdate = dirty;
        }
    }
}
