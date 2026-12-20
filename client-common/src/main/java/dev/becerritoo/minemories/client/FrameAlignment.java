package dev.becerritoo.minemories.client;

import org.joml.Matrix4d;
import org.joml.Matrix4f;

/** 从首帧像素反查后续帧。只在两帧间使用相对位移，避免远离世界原点时损失精度。 */
final class FrameAlignment {
    static final class Failure extends IllegalStateException {
        Failure(String message) { super(message); }
    }

    record Pose(int width, int height, double x, double y, double z, Matrix4d clip, double scale, double offset) {
        static Pose snapshot(int width, int height, double x, double y, double z, Matrix4f projection,
                             Matrix4f rendered, Matrix4f rotation) {
            // rendered 包含走路晃动、受伤等附加变换；深度换算使用附加变换前的投影。
            return new Pose(width, height, x, y, z, new Matrix4d(rendered).mul(new Matrix4d(rotation)),
                    projection.m32(), -projection.m22());
        }
    }

    private final int width, height;
    private final GpuDepthPlane first, next;
    private final Matrix4f map;
    private final float scale, offset;

    FrameAlignment(Pose origin, GpuDepthPlane first, Pose current, GpuDepthPlane next) {
        width = origin.width();
        height = origin.height();
        if (current.width() != width || current.height() != height) throw new IllegalArgumentException("采样画幅变化");
        this.first = first;
        this.next = next;
        scale = (float) origin.scale();
        offset = (float) origin.offset();
        // 首帧 NDC → 首帧相对世界坐标 → 当前相机相对坐标 → 当前裁剪坐标。
        var transform = new Matrix4d(current.clip()).translate(origin.x() - current.x(), origin.y() - current.y(),
                origin.z() - current.z()).mul(new Matrix4d(origin.clip()).invert());
        map = new Matrix4f().set(transform);
    }

    int source(int x, int y) {
        double distance = first.reconstruct(x, y, width, height);
        float u = (2f * x + 1) / width - 1, v = 1 - (2f * y + 1) / height;
        // 天空在无穷远，只跟随转动而不产生平移视差。
        float z = (float) (scale / distance + offset);
        float w = map.m03() * u + map.m13() * v + map.m23() * z + map.m33();
        if (!(w > 0)) return -1;
        float sx = (map.m00() * u + map.m10() * v + map.m20() * z + map.m30()) / w;
        float sy = (map.m01() * u + map.m11() * v + map.m21() * z + map.m31()) / w;
        if (!(sx >= -1 && sx < 1 && sy > -1 && sy <= 1)) return -1;
        int px = (int) ((sx + 1) * .5f * width), py = (int) ((1 - sy) * .5f * height);
        if (px >= width || py >= height) return -1;
        double measured = next.reconstruct(px, py, width, height);
        if (Double.isInfinite(distance) != Double.isInfinite(measured)) return -1;
        // 裁剪 w 是轴距；首帧输入已经除过首帧 w，因此此处是两帧轴距之比。
        double expected = distance * w;
        if (Double.isFinite(expected) && Math.abs(expected - measured) > Math.max(.04, .03 * expected)) return -1;
        return py * width + px;
    }

    static boolean consistent(int base, int sample, float gain) {
        // 动态材质/同深度移动主体：三通道一起拒绝。包围时允许光照在未响应与满档响应间变化。
        for (int shift = 0; shift <= 16; shift += 8) {
            int a = base >> shift & 255, b = sample >> shift & 255;
            float lit = a * gain;
            if (b < Math.min(a, lit) - 16 || b > Math.max(a, lit) + 16) return false;
        }
        return true;
    }
}
