package dev.becerritoo.minemories.common;

/** 游戏镜头参数，不代表实物标定。焦段是协议 6 中已有的器材标识。 */
public enum LensSpec {
    // 焦段、最大光圈档、最近对焦分米、光圈叶片、径向畸变、横向色差、全开暗角系数
    WIDE(24, 1, 5, 6, 0.010, 0.0024, 0.145),
    ZOOM_28(28, 2, 5, 6, 0.009, 0.0028, 0.130),
    BUILT_IN(35, 0, 5, 6, 0, 0, 0.115),
    ZOOM_40(40, 2, 5, 6, 0.003, 0.0020, 0.115),
    STANDARD(50, 0, 5, 7, -0.001, 0.0010, 0.095),
    ZOOM_55(55, 2, 5, 6, -0.003, 0.0020, 0.110),
    ZOOM_70(70, 2, 5, 6, -0.007, 0.0026, 0.120),
    PORTRAIT(85, 0, 10, 9, -0.003, 0.0014, 0.135),
    MACRO(100, 1, 2, 7, -0.0005, 0.0006, 0.085),
    TELE(135, 0, 10, 9, -0.004, 0.0018, 0.115),
    SUPER_TELE(200, 1, 20, 9, -0.006, 0.0022, 0.105);

    private static final LensSpec[] ALL = values();
    public final int mm, widest, nearDm;
    final int blades;
    final double distortion, chromatic, falloff;

    LensSpec(int mm, int widest, int nearDm, int blades, double distortion, double chromatic, double falloff) {
        this.mm = mm;
        this.widest = widest;
        this.nearDm = nearDm;
        this.blades = blades;
        this.distortion = distortion;
        this.chromatic = chromatic;
        this.falloff = falloff;
    }

    public boolean isZoom() {
        return this == ZOOM_28 || this == ZOOM_40 || this == ZOOM_55 || this == ZOOM_70;
    }

    static double zoomFalloff(double mm) {
        LensSpec a = mm <= 40 ? ZOOM_28 : mm <= 55 ? ZOOM_40 : ZOOM_55;
        LensSpec b = mm <= 40 ? ZOOM_40 : mm <= 55 ? ZOOM_55 : ZOOM_70;
        return a.falloff + (b.falloff - a.falloff) * (mm - a.mm) / (b.mm - a.mm);
    }

    static LensSpec find(int mm) {
        for (var spec : ALL) if (spec.mm == mm) return spec;
        return null;
    }

    public static LensSpec forMm(int mm) {
        var lens = find(mm);
        if (lens == null) throw new IllegalArgumentException("未知镜头: " + mm);
        return lens;
    }

    /** 0 是无穷远，不能把它夹到最近对焦距离。 */
    public int focusDm(int distance) { return distance == 0 ? 0 : Math.max(nearDm, distance); }

    public String limits() { return Optics.fNumber(widest) + "–F16 · 最近 " + nearDm / 10.0 + " m"; }
}
