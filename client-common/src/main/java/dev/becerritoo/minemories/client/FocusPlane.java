package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Optics;
import dev.becerritoo.minemories.common.PhotoProfile;
import java.awt.image.BufferedImage;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** 快门瞬间在客户端线程采集稀疏深度；异步冲洗不再访问世界。 */
final class FocusPlane implements DepthPlane {
    private static final int W = 41, H = 25;
    private final double[] depth = new double[W * H];

    private FocusPlane() { }

    static double measure(Minecraft client, Shot shot) {
        var camera = client.gameRenderer.mainCamera();
        var target = client.gameRenderer.mainRenderTarget();
        double aspect = target.width / (double) target.height;
        double t = Math.tan(Math.toRadians(camera.getFov() * .5));
        var eye = camera.position();
        var ray = new Vec3(camera.forwardVector())
                .add(new Vec3(camera.upVector()).scale((1 - 2 * shot.screenY(aspect)) * t))
                .add(new Vec3(camera.leftVector()).scale((1 - 2 * shot.screenX(aspect)) * t * aspect));
        var end = eye.add(ray.normalize().scale(64));
        var player = client.player;
        var hit = client.level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        double range = hit.getType() == HitResult.Type.MISS ? Double.POSITIVE_INFINITY : eye.distanceTo(hit.getLocation());
        for (var entity : client.level.getEntities(player, new net.minecraft.world.phys.AABB(eye, end).inflate(1),
                e -> e.canBeHitByProjectile() && !e.isInvisibleTo(player))) {
            Vec3 point = entity.getBoundingBox().clip(eye, end).orElse(null);
            if (point != null) range = Math.min(range, eye.distanceTo(point));
        }
        return Optics.viewDistance(range, 1 / ray.length());
    }

    static FocusPlane capture(Minecraft client, org.joml.Matrix4f projection) {
        var camera = client.gameRenderer.mainCamera();
        Vec3 eye = camera.position(), forward = new Vec3(camera.forwardVector());
        double vertical = 1.0 / Math.abs(projection.m11());
        Vec3 up = new Vec3(camera.upVector()).scale(vertical);
        Vec3 left = new Vec3(camera.leftVector()).scale(1.0 / Math.abs(projection.m00()));
        var player = client.player;
        var boxes = client.level.getEntities(player, player.getBoundingBox().inflate(64),
                e -> e.canBeHitByProjectile() && !e.isInvisibleTo(player)).stream()
                .map(e -> e.getBoundingBox()).toList();
        FocusPlane plane = new FocusPlane();
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
            Vec3 ray = forward.add(up.scale(1 - (2.0 * y + 1) / H)).add(left.scale(1 - (2.0 * x + 1) / W));
            Vec3 end = eye.add(ray.normalize().scale(64));
            var hit = client.level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
            double range = hit.getType() == HitResult.Type.MISS ? Double.POSITIVE_INFINITY : eye.distanceTo(hit.getLocation());
            for (var box : boxes) {
                Vec3 point = box.clip(eye, end).orElse(null);
                if (point != null) range = Math.min(range, eye.distanceTo(point));
            }
            plane.depth[y * W + x] = Optics.viewDistance(range, 1 / ray.length());
        }
        return plane;
    }

    public void apply(BufferedImage image, PhotoProfile profile) { apply(image, profile, .5, .5); }

    @Override public void apply(BufferedImage image, PhotoProfile profile, double u, double v) {
        int w = image.getWidth(), h = image.getHeight();
        if (w < 5 || h < 5) return;
        double[] field = new double[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            field[y * w + x] = depth[(y * H / h) * W + x * W / w];
        }
        profile.optics().focus(image, field, profile.settings(), u, v);
    }
}
