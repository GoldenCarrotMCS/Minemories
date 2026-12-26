package dev.becerritoo.minemories.common;

/** 机身按一次实际曝光结算。电量以可拍张数计，存储卡记录本轮曝光索引。 */
public record CameraBody(Model model, int charge, int used) {
    public enum Model {
        MIRA_01("MIRA 01", 48, 24), MIRA_02("MIRA 02", 96, 64), MIRA_C("MIRA C", 96, 64);

        public final String title;
        public final int battery, slots;
        Model(String title, int battery, int slots) {
            this.title = title;
            this.battery = battery;
            this.slots = slots;
        }
    }

    public static final CameraBody STANDARD = new CameraBody(Model.MIRA_01, Model.MIRA_01.battery, 0);

    public CameraBody {
        if (model == null || charge < 0 || charge > model.battery || used < 0 || used > model.slots)
            throw new IllegalArgumentException("机身状态无效");
    }

    public int free() { return model.slots - used; }
    public int percent() { return (charge * 100 + model.battery - 1) / model.battery; }
    public String summary() { return "电量 " + percent() + "% · 存储 " + used + "/" + model.slots; }

    public String problem(int count) {
        if (charge < count) return "电量不足 · 机身菜单用铜锭充电";
        if (free() < count) return "存储空间不足 · 机身菜单用纸换卡";
        return null;
    }

    public enum Service { CHARGE, CARD, UPGRADE }

    public CameraBody service(Service action) {
        return switch (action) {
            case CHARGE -> new CameraBody(model, model.battery, used);
            case CARD -> new CameraBody(model, charge, 0);
            case UPGRADE -> model != Model.MIRA_01 ? this : new CameraBody(Model.MIRA_02,
                    charge + Model.MIRA_02.battery - model.battery, used);
        };
    }
}
