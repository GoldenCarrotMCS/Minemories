package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Optics;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** 快门瞬间在客户端线程采集稀疏深度；异步冲洗不再访问世界。 */
final class FocusPlane implements DepthPlane {
    private static final int W = 41, H = 25;
    private final double[] depth = new double[W * H];

    // 在选焦位置额外取 9×9 条射线。小主体不能由旁边粗网格的背景代替。
    private static final int R = 4;
    private final double[] detail = new double[(2 * R + 1) * (2 * R + 1)];
    private final double u, v;

    @FunctionalInterface
    interface Probe { double depth(double u, double v); }

    FocusPlane(double u, double v, Probe sample) {
        this.u = u;
        this.v = v;
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++)
            depth[y * W + x] = sample.depth((x + .5) / W, (y + .5) / H);
        for (int y = -R, i = 0; y <= R; y++) for (int x = -R; x <= R; x++)
            detail[i++] = sample.depth(Math.clamp(u + x / (double) (R * W), 0, 1),
                    Math.clamp(v + y / (double) (R * H), 0, 1));
    }

    record Reading(double distance, LivingEntity subject) { }

    static double measure(Minecraft client, Shot shot) {
        return read(client, shot).distance();
    }

    static Reading read(Minecraft client, Shot shot) {
        var camera = client.gameRenderer.mainCamera();
        var target = client.gameRenderer.mainRenderTarget();
        double aspect = target.width / (double) target.height;
        double t = Math.tan(Math.toRadians(camera.getFov() * .5));
        var eye = camera.position();
        var ray = new Vec3(camera.forwardVector())
                .add(new Vec3(camera.upVector()).scale((1 - 2 * shot.screenY(aspect)) * t))
                .add(new Vec3(camera.leftVector()).scale((1 - 2 * shot.screenX(aspect)) * t * aspect));
        return trace(client, eye, ray);
    }

    private static Reading trace(Minecraft client, Vec3 eye, Vec3 ray) {
        var end = eye.add(ray.normalize().scale(64));
        var player = client.player;
        var hit = client.level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        double range = hit.getType() == HitResult.Type.MISS ? Double.POSITIVE_INFINITY : eye.distanceTo(hit.getLocation());
        Entity nearest = null;
        for (var entity : client.level.getEntities(player, new net.minecraft.world.phys.AABB(eye, end).inflate(1),
                e -> e.canBeHitByProjectile() && !e.isInvisibleTo(player))) {
            Vec3 point = entity.getBoundingBox().clip(eye, end).orElse(null);
            if (point != null && eye.distanceTo(point) < range) {
                range = eye.distanceTo(point);
                nearest = entity;
            }
        }
        return new Reading(Optics.viewDistance(range, 1 / ray.length()),
                nearest instanceof LivingEntity living && living.isAlive() && !living.isSpectator() ? living : null);
    }

    /** 只移动取景框内的焦点。重新检查最近命中，遮挡时绝不将框画在墙后。 */
    static Shot follow(Minecraft client, Shot shot, LivingEntity subject) {
        if (subject.level() != client.level || !subject.isAlive() || subject.isSpectator()
                || subject.isInvisibleTo(client.player)) return null;
        var camera = client.gameRenderer.mainCamera();
        var target = client.gameRenderer.mainRenderTarget();
        Vec3 eye = camera.position(), delta = subject.getBoundingBox().getCenter().subtract(eye);
        double depth = delta.dot(new Vec3(camera.forwardVector()));
        var next = HalfPress.project(shot, delta.dot(new Vec3(camera.leftVector())),
                delta.dot(new Vec3(camera.upVector())), depth, camera.getFov(), target.width / (double) target.height);
        if (next == null || delta.lengthSqr() > 64 * 64) return null;
        return trace(client, eye, delta.scale(1 / depth)).subject() == subject ? next : null;
    }

    static boolean visible(Minecraft client, Vec3 eye, LivingEntity subject) {
        if (subject.level() != client.level || !subject.isAlive() || subject.isSpectator()
                || subject.isInvisibleTo(client.player)) return false;
        var delta = subject.getBoundingBox().getCenter().subtract(eye);
        return delta.lengthSqr() > .01 && delta.lengthSqr() <= 64 * 64
                && trace(client, eye, delta.normalize()).subject() == subject;
    }

    static FocusPlane capture(Minecraft client, org.joml.Matrix4f projection, Shot shot) {
        var camera = client.gameRenderer.mainCamera();
        Vec3 eye = camera.position(), forward = new Vec3(camera.forwardVector());
        double vertical = 1.0 / Math.abs(projection.m11());
        Vec3 up = new Vec3(camera.upVector()).scale(vertical);
        Vec3 left = new Vec3(camera.leftVector()).scale(1.0 / Math.abs(projection.m00()));
        var player = client.player;
        var boxes = client.level.getEntities(player, player.getBoundingBox().inflate(64),
                e -> e.canBeHitByProjectile() && !e.isInvisibleTo(player)).stream()
                .map(e -> e.getBoundingBox()).toList();
        return new FocusPlane(shot.u(), shot.v(), (u, v) -> {
            Vec3 ray = forward.add(up.scale(1 - 2 * v)).add(left.scale(1 - 2 * u));
            Vec3 end = eye.add(ray.normalize().scale(64));
            var hit = client.level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
            double range = hit.getType() == HitResult.Type.MISS ? Double.POSITIVE_INFINITY : eye.distanceTo(hit.getLocation());
            for (var box : boxes) {
                Vec3 point = box.clip(eye, end).orElse(null);
                if (point != null) range = Math.min(range, eye.distanceTo(point));
            }
            return Optics.viewDistance(range, 1 / ray.length());
        });
    }

    @Override
    public double[] field(int w, int h) {
        double[] field = new double[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            field[y * w + x] = depth[(y * H / h) * W + x * W / w];
        }
        // 只细化焦点附近，不跨越前景与背景线性混合深度。与 Optics 的 5×5 取焦窗口对齐。
        int cx = Math.min(w - 1, (int) (u * w)), cy = Math.min(h - 1, (int) (v * h));
        double dx = w / (double) (R * W), dy = h / (double) (R * H);
        for (int y = Math.max(0, cy - (int) (R * dy)); y <= Math.min(h - 1, cy + R * dy); y++) {
            int row = R + (int) Math.round((y - cy) / dy);
            for (int x = Math.max(0, cx - (int) (R * dx)); x <= Math.min(w - 1, cx + R * dx); x++) {
                int col = R + (int) Math.round((x - cx) / dx);
                field[y * w + x] = detail[row * (2 * R + 1) + col];
            }
        }
        // 小窗口的单个细网格可能不足五像素，固定选点中值以避免跳焦。
        for (int y = Math.max(0, cy - 2); y <= Math.min(h - 1, cy + 2); y++)
            java.util.Arrays.fill(field, y * w + Math.max(0, cx - 2), y * w + Math.min(w, cx + 3), detail[detail.length / 2]);
        return field;
    }
}
