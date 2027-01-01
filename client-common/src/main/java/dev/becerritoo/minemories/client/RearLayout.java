package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.becerritoo.minemories.common.Protocol.Dial;
import net.minecraft.client.input.MouseButtonEvent;

/** 机背显示、GPU 取景区域与鼠标命中共用 GUI 坐标。 */
record RearLayout(int width, int height, int side, Box live, int page) {
    private static final Dial[][] PAGES = {
            {Dial.MODE, Dial.FOCUS, Dial.WB, Dial.LENS, Dial.SHUTTER, Dial.APERTURE, Dial.EV, Dial.ISO},
            {Dial.SCENE, Dial.RANGE, Dial.METER, Dial.TIMER, Dial.FILTER, Dial.WARMTH, Dial.GRAIN, Dial.VIGNETTE}
    };
    record Box(int x, int y, int w, int h) {
        boolean contains(double mx, double my) { return mx >= x && mx < x + w && my >= y && my < y + h; }
    }

    static RearLayout fit(int w, int h) {
        int side = Math.round(w * .06f);
        int lw = Math.round((w - side * 2) * .68f);
        int lh = Math.round(h * lw / (float) w);
        return new RearLayout(w, h, side,
                new Box(side + Math.round((w - side * 2) * .03f), Math.round(h * 62f / 240), lw, lh), 0);
    }

    RearLayout fullScreen() {
        return new RearLayout(width, height, side, new Box(0, 0, width, height), page);
    }

    RearLayout nextPage() { return new RearLayout(width, height, side, live, 1 - page); }

    // 机身贴图坐标。相邻按钮共用舍入后的边界，避免缩放时交叠。
    Box frame() { return new Box(side, 0, width - side * 2, height); }
    private int x(int u) { return side + Math.round((width - 2 * side) * u / 400f); }
    private int y(int v) { return Math.round(height * v / 240f); }
    private Box box(int l, int t, int r, int b) { return new Box(x(l), y(t), x(r) - x(l), y(b) - y(t)); }

    boolean full() { return live.w == width; }

    // 屏幕与纹理的纵坐标方向相反。
    void writeViewport(java.nio.ByteBuffer data) {
        data.putFloat((float) live.x / width).putFloat((float) (height - live.y - live.h) / height)
                .putFloat((float) live.w / width).putFloat((float) live.h / height);
    }

    Box dial(int i) {
        int l = 12 + (i % 4) * 68;
        return i < 4 ? box(l, 48, l + 68, 61) : box(l, 207, l + 68, 220);
    }

    Dial parameter(int index) { return PAGES[page][index]; }
    int indexAt(double x, double y) {
        if (!full()) for (int i = 0; i < 8; i++) if (dial(i).contains(x, y)) return i;
        return -1;
    }
    Dial at(double x, double y) {
        int i = indexAt(x, y);
        return i < 0 ? null : parameter(i);
    }

    Box viewSwitch() { return full() ? new Box(6, 4, 56, 16) : box(12, 28, 78, 44); }
    Box shutter() { return full() ? new Box(width / 2 - 32, height - 22, 64, 18) : box(302, 39, 384, 59); }
    boolean shutterPress(int button, double x, double y) {
        return press(button, x, y) == Button.SHUTTER;
    }
    Box drive() { return box(164, 223, 224, 238); }
    Box size() { return box(226, 223, 285, 238); }
    Box gear() { return box(302, 205, 384, 220); }
    Box exit() { return full() ? new Box(width - 62, height - 22, 56, 18) : box(302, 223, 384, 238); }
    Box aid(int i) { return box(12 + 51 * i, 223, 61 + 51 * i, 238); }
    Box wheel() { return box(302, 65, 384, 82); }
    Box file() { return box(302, 184, 384, 200); }
    Box pad(int i) {
        int l = 304 + (i == 1 ? 0 : i == 3 ? 52 : 26);
        int t = i == 0 ? 106 : i == 4 ? 154 : 130;
        return box(l, t, l + 26, t + 24);
    }

    enum Button { VIEW, SHUTTER, EXIT, GEAR, DRIVE, SIZE, DISPLAY, GRID, FORMAT, LIVE, FOCUS, AE_LOCK,
                  WHEEL, FILE, UP, LEFT, OK, RIGHT, DOWN, NONE }
    private static final Button[] PAD = {Button.UP, Button.LEFT, Button.OK, Button.RIGHT, Button.DOWN};

    // 26.3 使用 SDL 的鼠标键码。提前拦截的快门和普通 GUI 点击共用同一套判定。
    Button press(int button, double x, double y) {
        Button target = buttonAt(x, y);
        return switch (button) {
            case InputConstants.MOUSE_BUTTON_LEFT -> target;
            case InputConstants.MOUSE_BUTTON_RIGHT -> switch (target) {
                case LIVE -> Button.FOCUS;
                case DRIVE, SIZE, WHEEL -> target;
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
            if (wheel().contains(x, y)) return Button.WHEEL;
            if (file().contains(x, y)) return Button.FILE;
            for (int i = 0; i < PAD.length; i++) if (pad(i).contains(x, y)) return PAD[i];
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
