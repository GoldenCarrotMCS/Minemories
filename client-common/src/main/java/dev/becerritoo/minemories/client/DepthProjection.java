package dev.becerritoo.minemories.client;

import org.joml.Matrix4f;

/** 世界帧反向透视深度快照；GPU 预览与异步快门共用，不引用活动相机。 */
record DepthProjection(float scale, float offset) {
    static DepthProjection from(Matrix4f projection, boolean zeroToOne) {
        // ndcZ = m32 / 轴距 - m22。只支持深度不依赖屏幕位置的反向透视投影。
        if (projection.m23() != -1 || projection.m33() != 0 || projection.m02() != 0 || projection.m12() != 0
                || projection.m03() != 0 || projection.m13() != 0 || !(projection.m32() > 0))
            throw new IllegalArgumentException("不支持的取景投影");
        float scale = (zeroToOne ? 1 : 2) / projection.m32();
        float offset = (projection.m22() - (zeroToOne ? 0 : 1)) / projection.m32();
        if (!Float.isFinite(scale) || !Float.isFinite(offset) || scale <= 0)
            throw new IllegalArgumentException("无效的深度变换");
        return new DepthProjection(scale, offset);
    }

    double meters(double raw) {
        if (!Double.isFinite(raw) || raw < 0 || raw > 1) throw new IllegalArgumentException("异常 GPU 深度值: " + raw);
        // 0 是附件清除值，不能按有限远裁剪面参与对焦。
        double diopters = raw * scale + offset;
        return raw > 0 && diopters > 0 ? 1 / diopters : Double.POSITIVE_INFINITY;
    }
}
