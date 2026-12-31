package dev.becerritoo.minemories.client;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** 渲染相机沿短轨移动，保持玩家位置与服务器朝向不变。 */
public final class CinemaRig {
    enum Mode {
        OFF("关键帧"), SLIDE("横移轨道"), ARC("环绕"), FOLLOW("追踪");
        final String label;
        Mode(String label) { this.label = label; }
    }

    public record Pose(Vec3 eye, float yaw, float pitch) {}
    private Mode mode = Mode.OFF;
    private net.minecraft.world.entity.LivingEntity actor;
    private Vec3 subject;
    private double distance;
    private double progress;
    private boolean active;
    private float bearing;

    String label() { return mode.label; }
    boolean selected() { return mode != Mode.OFF; }
    void reset() {
        active = false;
        actor = null;
        subject = null;
        mode = Mode.OFF;
    }

    String select(Minecraft client, Shot shot, boolean follow) {
        Mode next = follow ? (mode == Mode.FOLLOW ? Mode.OFF : Mode.FOLLOW)
                : mode == Mode.SLIDE ? Mode.ARC : mode == Mode.ARC ? Mode.OFF : Mode.SLIDE;
        reset();
        if (next == Mode.FOLLOW) {
            actor = FocusPlane.read(client, shot).subject();
            if (actor == null) return "请将焦点对准可见的生物或玩家";
        }
        mode = next;
        return mode.label + (selected() ? " · T 时长 · P 预览 · N 录制" : " · J 起点 · K 终点");
    }

    boolean prepare(Minecraft client, Shot shot) {
        var camera = client.gameRenderer.mainCamera();
        if (camera.isDetached() || camera.entity() != client.player) return false;
        if (actor != null && FocusPlane.follow(client, shot, actor) == null) return false;
        bearing = camera.yRot();
        var center = Shot.DEFAULT;
        double range = FocusPlane.measure(client, center);
        distance = Double.isFinite(range) && range > 0 ? range : 8;
        subject = camera.position().add(new Vec3(camera.forwardVector()).scale(distance));
        return true;
    }

    void step(double value) {
        progress = value;
        active = true;
    }
    void stop() { active = false; }
    double focus(double fallback) { return active ? distance : fallback; }

    // 从原位起步。短弧以主体为圆心，最大位移限制在 1.5 格以内。
    static Vec3 offset(double yaw, double radius, double progress, boolean arc) {
        double phase = progress * progress * (3 - 2 * progress);
        double angle = phase * Math.min(.85, 1.5 / Math.max(.1, radius));
        double right = arc ? radius * Math.sin(angle) : phase * 1.5;
        double forward = arc ? radius * (1 - Math.cos(angle)) : 0;
        double a = Math.toRadians(yaw);
        return new Vec3(-right * Math.cos(a) - forward * Math.sin(a), 0,
                -right * Math.sin(a) + forward * Math.cos(a));
    }

    public static Pose pose(Minecraft client, Camera camera) {
        if (!(client.gui.screen() instanceof RearScreen rear) || !rear.rig.active
                || camera != client.gameRenderer.mainCamera() || client.level == null || client.player == null
                || camera.isDetached() || camera.entity() != client.player) return null;
        return rear.rig.sample(client, camera, rear);
    }

    private Pose sample(Minecraft client, Camera camera, RearScreen rear) {
        Vec3 origin = camera.position(), eye = origin;
        if (actor != null) {
            if (!FocusPlane.visible(client, origin, actor)) {
                rear.lostSubject();
                return null;
            }
            subject = actor.getBoundingBox().getCenter();
        } else {
            Vec3 delta = subject.subtract(origin);
            Vec3 move = offset(bearing, Math.hypot(delta.x, delta.z), progress, mode == Mode.ARC);
            double travel = move.length();
            if (travel > .0001) {
                double safe = travel;
                for (int i = 0; i < 9; i++) {
                    Vec3 start = i == 8 ? origin : origin.add((i & 1) == 0 ? -.13 : .13,
                            (i & 2) == 0 ? -.13 : .13, (i & 4) == 0 ? -.13 : .13);
                    var hit = client.level.clip(new ClipContext(start, start.add(move),
                            ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, client.player));
                    if (hit.getType() != HitResult.Type.MISS)
                        safe = Math.min(safe, Math.max(0, start.distanceTo(hit.getLocation()) - .15));
                }
                eye = origin.add(move.scale(safe / travel));
            }
        }
        Vec3 ray = subject.subtract(eye);
        if (mode == Mode.SLIDE) return new Pose(eye, camera.yRot(), camera.xRot());
        distance = ray.length();
        return new Pose(eye, (float) Math.toDegrees(Math.atan2(-ray.x, ray.z)),
                (float) -Math.toDegrees(Math.atan2(ray.y, Math.hypot(ray.x, ray.z))));
    }
}
