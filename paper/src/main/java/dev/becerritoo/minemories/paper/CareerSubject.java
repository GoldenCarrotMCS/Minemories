package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.PhotoProfile;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.*;
import org.bukkit.util.Vector;

/** 在快门主线程检查中央和四个三分交点。只保留得分，不记录主体身份或坐标。 */
final class CareerSubject {
    private CareerSubject() {}

    static Career.Grade sample(Player player, Location eye, PhotoProfile profile, Career.Subject subject, int distance) {
        var forward = eye.getDirection().normalize();
        return sample(profile, subject, forward, ray -> {
            int range = loadedRange(eye, ray, distance);
            if (range == 0) return null;
            // 先取最近的遮挡物，再判断类别。前景的其他生物同样遮挡主体。
            var hit = eye.getWorld().rayTrace(eye, ray, range, FluidCollisionMode.NEVER, true, 0,
                    e -> e != player && e instanceof LivingEntity living && !living.isInvisible() && !living.isDead()
                            && player.canSee(e) && (!(e instanceof Player other)
                            || other.getGameMode() != org.bukkit.GameMode.SPECTATOR));
            if (hit == null || !(hit.getHitEntity() instanceof Mob mob)) return null;
            double depth = hit.getHitPosition().subtract(eye.toVector()).dot(forward);
            return new Target(mob.getClass(), depth, mob.getBoundingBox().getHeight());
        });
    }

    record Target(Class<?> type, double depth, double height) {}

    static Career.Grade sample(PhotoProfile profile, Career.Subject subject, Vector forward,
                               java.util.function.Function<Vector, Target> trace) {
        var right = forward.clone().crossProduct(new Vector(0, 1, 0));
        if (right.lengthSquared() < .0001) right = new Vector(1, 0, 0);
        else right.normalize();
        var up = right.clone().crossProduct(forward).normalize();
        double vertical = ServerSceneRenderer.verticalSlope(profile);
        Career.Grade best = null;
        for (int point = 0; point < 5; point++) {
            var ray = forward.clone();
            if (point > 0) {
                ray.add(right.clone().multiply((point % 2 == 0 ? 1 : -1) * vertical * 124 / 112 / 3))
                        .add(up.clone().multiply((point <= 2 ? 1 : -1) * vertical / 3)).normalize();
            }
            var hit = trace.apply(ray);
            if (hit == null || hit.depth() <= .25 || hit.height() <= 0) continue;
            boolean match = switch (subject) {
                case ANIMAL -> Animals.class.isAssignableFrom(hit.type());
                case VILLAGER -> Villager.class.isAssignableFrom(hit.type());
                case MONSTER -> Monster.class.isAssignableFrom(hit.type());
                case MOB -> Mob.class.isAssignableFrom(hit.type());
            };
            if (!match) continue;
            double depth = hit.depth();
            double size = hit.height() / (2 * vertical * depth);
            var grade = Career.grade(profile, size, depth);
            if (best == null || grade.total() > best.total()) best = grade;
            if (best.total() == 100) break;
        }
        return best;
    }

    // 对每段射线的水平包围盒检查区块，含斜穿区块角落的情况。
    private static int loadedRange(Location eye, Vector direction, int limit) {
        World world = eye.getWorld();
        int x = eye.getBlockX() >> 4, z = eye.getBlockZ() >> 4;
        for (int i = 1; i <= limit; i++) {
            int nx = (int) Math.floor(eye.getX() + direction.getX() * i) >> 4;
            int nz = (int) Math.floor(eye.getZ() + direction.getZ() * i) >> 4;
            if ((nx != x || nz != z) && (!world.isChunkLoaded(nx, nz)
                    || !world.isChunkLoaded(nx, z) || !world.isChunkLoaded(x, nz))) return i - 1;
            x = nx;
            z = nz;
        }
        return limit;
    }
}
