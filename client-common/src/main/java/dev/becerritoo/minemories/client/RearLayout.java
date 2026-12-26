package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.becerritoo.minemories.common.Protocol.Dial;
import net.minecraft.client.input.MouseButtonEvent;

/** 机背显示、GPU 取景区域与鼠标命中共用 GUI 坐标。 */
record RearLayout(int width, int height, int side, int row, Box live) {
    static final Dial[] LEFT = {Dial.SCENE, Dial.LENS, Dial.MODE, Dial.APERTURE, Dial.SHUTTER, Dial.ISO, Dial.EV, Dial.METER};
    static final Dial[] RIGHT = {Dial.FOCUS, Dial.RANGE, Dial.WB, Dial.FILTER, Dial.WARMTH, Dial.GRAIN, Dial.VIGNETTE, Dial.TIMER};
    record Box(int x, int y, int w, int h) {
        boolean contains(double mx, double my) { return mx >= x && mx < x + w && my >= y && my < y + h; }
    }

    static RearLayout fit(int w, int h) {
        int side = Math.min(124, Math.max(62, w / 5));
        int row = Math.min(35, Math.max(1, (h - 48) / 8));
        double scale = Math.max(0.01, Math.min((w - 2.0 * (side + 13)) / w, (h - 72.0) / h));
        int lw = Math.max(1, (int) Math.round(w * scale)), lh = Math.max(1, (int) Math.round(h * scale));
        return new RearLayout(w, h, side, row, new Box((w - lw) / 2, (h - lh) / 2, lw, lh));
    }

    RearLayout fullScreen() {
        return new RearLayout(width, height, side, row, new Box(0, 0, width, height));
    }

    boolean full() { return live.w == width; }

    // 取景框居中，屏幕与纹理的纵坐标方向相反。
    void writeViewport(java.nio.ByteBuffer data) {
        data.putFloat((float) live.x / width).putFloat((float) (height - live.y - live.h) / height)
                .putFloat((float) live.w / width).putFloat((float) live.h / height);
    }

    Box dial(boolean right, int index) {
        return new Box(right ? width - side - 6 : 6, height / 2 + (index - 4) * row, side, row - 1);
    }

    Dial at(double x, double y) {
        if (full()) return null;
        for (int i = 0; i < 8; i++) {
            if (dial(false, i).contains(x, y)) return LEFT[i];
            if (dial(true, i).contains(x, y)) return RIGHT[i];
        }
        return null;
    }

    Box viewSwitch() { return new Box(6, 4, side, 16); }
    Box shutter() { return new Box(width / 2 - 32, height - 22, 64, 18); }
    boolean shutterPress(int button, double x, double y) {
        return press(button, x, y) == Button.SHUTTER;
    }
    Box drive() { return new Box(side + 9, height - 22, width / 2 - side - 44, 18); }
    Box size() { return new Box(width / 2 + 35, height - 22, width / 2 - side - 44, 18); }
    Box gear() { return new Box(6, height - 22, side, 18); }
    Box exit() { return new Box(width - side - 6, height - 22, side, 18); }
    Box aid(int index) { return new Box(width / 2 - 57 + index * 39, 4, 36, 16); }

    enum Button { VIEW, SHUTTER, EXIT, GEAR, DRIVE, SIZE, DISPLAY, GRID, FORMAT, LIVE, FOCUS, AE_LOCK, NONE }

    // 26.3 使用 SDL 的鼠标键码。提前拦截的快门和普通 GUI 点击共用同一套判定。
    Button press(int button, double x, double y) {
        Button target = buttonAt(x, y);
        return switch (button) {
            case InputConstants.MOUSE_BUTTON_LEFT -> target;
            case InputConstants.MOUSE_BUTTON_RIGHT -> switch (target) {
                case LIVE -> Button.FOCUS;
                case DRIVE, SIZE -> target;
                default -> Button.NONE;
            };
            case InputConstants.MOUSE_BUTTON_MIDDLE -> target == Button.LIVE ? Button.AE_LOCK : Button.NONE;
            default -> Button.NONE;
        };
    }

    static int step(int button) {
        return switch (button) {
            case InputConstants.MOUSE_BUTTON_LEFT -> 1;
            case InputConstants.MOUSE_BUTTON_RIGHT -> -1;
            default -> 0;
        };
    }

    // 全屏时按钮浮在取景画面上方，右键也不应穿透按钮选焦。
    Button buttonAt(double x, double y) {
        if (viewSwitch().contains(x, y)) return Button.VIEW;
        if (shutter().contains(x, y)) return Button.SHUTTER;
        if (exit().contains(x, y)) return Button.EXIT;
        if (!full()) {
            if (gear().contains(x, y)) return Button.GEAR;
            if (drive().contains(x, y)) return Button.DRIVE;
            if (size().contains(x, y)) return Button.SIZE;
            if (aid(0).contains(x, y)) return Button.DISPLAY;
            if (aid(1).contains(x, y)) return Button.GRID;
            if (aid(2).contains(x, y)) return Button.FORMAT;
        }
        return live.contains(x, y) ? Button.LIVE : Button.NONE;
    }

    record Turn(double horizontal, double vertical) { }

    // 按下位置决定本次拖动的归属。以相邻 GUI 坐标计算位移，越过按钮也不触发点击。
    Turn drag(MouseButtonEvent from, MouseButtonEvent to, int mm) {
        return new Turn(turn(to.x() - from.x(), mm), turn(to.y() - from.y(), mm));
    }

    // 26.3 原生鼠标灵敏度曲线，长焦时按焦距降低角速度。
    static Turn relative(double dx, double dy, int mm, double sensitivity, boolean invertX, boolean invertY) {
        double base = sensitivity * .6 + .2;
        double gain = base * base * base * 8 * Math.min(1, 35.0 / mm);
        return new Turn((invertX ? -dx : dx) * gain, (invertY ? -dy : dy) * gain);
    }

    // Entity.turn 每单位转 0.15°。拖过整个屏宽，35 mm 平移约 18°。
    double turn(double delta, int mm) { return delta * 120 / live.w * Math.min(1, 35.0 / mm); }
}
