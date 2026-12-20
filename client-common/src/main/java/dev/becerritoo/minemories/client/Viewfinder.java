package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.CaptureSettings;
import dev.becerritoo.minemories.common.MapPaletteCodec;
import dev.becerritoo.minemories.common.Optics;
import dev.becerritoo.minemories.common.PhotoProfile;
import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.common.FilmStock;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/** 所有位置均按 GUI 像素计算，画幅提示不更改实际输出。 */
public final class Viewfinder {
    private static final int GLASS = 0xc309121c, WHITE = 0xffedf7fa, MINT = 0xff62efcf,
            GOLD = 0xffffc36a, DIM = 0xffa9c1cc, LINE = 0x68c3dfec, WARN = 0xffff775e;
    private final GuiGraphicsExtractor g;
    private final Font font;
    private final int w, h, cx, cy;

    private Viewfinder(GuiGraphicsExtractor graphics, Font font) {
        this.g = graphics;
        this.font = font;
        w = g.guiWidth(); h = g.guiHeight(); cx = w / 2; cy = h / 2;
    }

    public static void draw(Minecraft client, GuiGraphicsExtractor graphics) {
        new Viewfinder(graphics, client.font).paint(client);
    }

    private void paint(Minecraft client) {
        int mm = CameraAimController.focalLength();
        int cw = w, ch = h;
        int aspect = CameraAimController.aspect();
        double ratio = switch (aspect) {
            case 0 -> MapPaletteCodec.PHOTO_WIDTH / (double) MapPaletteCodec.PHOTO_HEIGHT;
            case 1 -> 1;
            default -> cw / (double) ch;
        };
        int fw = Math.min(cw, (int) Math.round(ch * ratio));
        int fh = Math.min(ch, (int) Math.round(cw / ratio));
        int x = (w - fw) / 2, y = (h - fh) / 2;
        int display = CameraAimController.display();
        var sample = ViewfinderMeter.sample();
        var status = CameraAimController.status();
        var profile = status == null ? null : status.profile();
        if (display == 1 && sample != null) {
            // 斑马提示只在高亮采样格内显示，不用逐像素绘制。
            for (int i = 0; i < sample.highlights().length; i++) {
                if (!sample.highlights()[i]) continue;
                int px = (w - cw) / 2 + (i % 32) * cw / 32;
                int py = (h - ch) / 2 + (i / 32) * ch / 18;
                for (int k = 0; k < 3; k++) rect(px + k * cw / 96, py + (2 - k) * ch / 54,
                        Math.max(1, cw / 96), 1, 0xbaff653c);
            }
        }
        mask(fw, fh, 0x39030810);
        if (profile != null) drawPreviewTint(profile, sample, x, y, fw, fh);
        if (display != 2) grid(x, y, fw, fh);
        corners(x, y, fw, fh, Math.min(13, fh / 5), GOLD);
        double measured = CameraAimController.distance();
        double target = profile == null || profile.settings().focus() == CaptureSettings.Focus.AFC
                ? measured : profile.settings().meters();
        double near = mm == 100 ? 0.2 : 0.5;
        boolean sharp = measured > 0 && (profile == null || profile.settings().focus() == CaptureSettings.Focus.AFC
                || Math.abs(1 / Math.max(near, target) - 1 / Math.max(near, measured)) < 0.08);
        int size = Math.clamp(fh / 16, 4, 11);
        corners(cx - size, cy - size, size * 2 + 1, size * 2 + 1, size / 2,
                measured == 0 ? WHITE : sharp ? MINT : GOLD);
        rect(cx, cy, 1, 1, WHITE);
        var state = CameraAimController.dialState();
        boolean editing = CameraAimController.editing() && profile != null && state != null;
        if (editing) dialPanel(profile, state);
        if (display == 2 || w < 290 || h < 180) return;

        var camera = client.gameRenderer.mainCamera();
        int heading = Math.floorMod(Math.round(camera.yRot()) + 180, 360);
        if (w >= 350) {
            rect(cx - 47, 5, 94, 20, GLASS);
            for (int i = -42; i <= 42; i++) {
                int angle = heading + i;
                if (angle % 5 == 0) rect(cx + i, 7, 1, angle % 15 == 0 ? 5 : 2, LINE);
            }
            rect(cx - 1, 6, 3, 5, GOLD);
            center(heading + "°", cx, 14, WHITE);
        }
        String mode = profile == null ? "EVF" : profile.optics().mode().name();
        rect(6, 6, 91, 17, GLASS);
        rect(6, 6, 35, 17, GOLD);
        center(mode, 23, 11, 0xff14202a);
        center(mm + " mm", 69, 11, WHITE);
        String format = switch (aspect) { case 0 -> "124:112"; case 1 -> "1:1"; default -> "FULL"; };
        label("B  " + format, 6, 25, DIM);
        if (status != null) {
            String film = profile.stock().title + "  /  " + status.frames();
            int width = Math.max(94, font.width(film) + 14);
            rect(w - width - 6, 6, width, 31, GLASS);
            rect(w - 8, 6, 2, 31, status.frames() <= 3 ? WARN : MINT);
            text(film, w - width, 10, WHITE);
            text("耐久", w - width, 24, DIM);
            int life = (int) Math.ceil(status.durability() * 10.0 / status.maximum());
            for (int i = 0; i < 10; i++) rect(w - 63 + i * 5, 25, 4, 5,
                    i >= life ? LINE : life <= 2 ? WARN : MINT);
            String focusState = CameraAimController.focusLocked() ? "合焦锁定" : sharp ? "合焦" : "对焦中";
            label(profile.settings().focusLabel() + " · " + focusState, 6, cy - 24, sharp ? MINT : GOLD);
            if (profile.settings().focus() != CaptureSettings.Focus.MF) label(distance(target), 6, cy - 9, WHITE);
            label(profile.lens().title, 6, cy + 9, DIM);
            exposure(profile, sample);
        } else label(distance(measured), 6, cy - 7, WHITE);
        if (!editing) pitch(Math.round(-camera.xRot()));
        if (state != null && !editing) {
            String delay = state.delay() == 0 ? "" : "  " + state.delay() + "s";
            label("R  调参 · " + state.scene().label + delay, 6, 41, MINT);
        }
        if (sample != null && status != null) histogram(sample);
        if (editing) {
            label("R  返回", w - 61, h - 37, GOLD);
            label("松手收起", w - 61, h - 21, MINT);
            return;
        }
        String controls = display == 1 ? "V  高光" : "V  显示";
        label(controls, w - 51, h - 37, display == 1 ? GOLD : DIM);
        label("G  构图", w - 51, h - 21, DIM);
    }

    private void dialPanel(PhotoProfile profile, Protocol.DialState state) {
        var dial = CameraAimController.dial(0);
        String value = dialValue(dial, profile, state);
        int width = Math.max(96, font.width(value) + 38);
        int x = w - width - 6, y = cy - 42, middle = x + width / 2;
        rect(x, y, width, 84, GLASS);
        rect(w - 8, y, 2, 84, GOLD);
        center("↑  " + CameraAimController.dial(-1).label, middle, y + 6, DIM);
        rect(x + 3, y + 19, width - 8, 32, 0x40448d88);
        center(dial.label, middle, y + 23, MINT);
        center("‹  " + value + "  ›", middle, y + 37, WHITE);
        center("↓  " + CameraAimController.dial(1).label, middle, y + 55, DIM);
        center("← 调节 →", middle, y + 70, GOLD);
    }

    static String dialValue(Protocol.Dial dial, PhotoProfile profile, Protocol.DialState state) {
        var o = profile.optics();
        var s = profile.settings();
        return switch (dial) {
            case EV -> profile.exposure();
            case SCENE -> state.scene().label;
            case LENS -> o.mm() + " mm";
            case MODE -> o.mode().name();
            case APERTURE -> o.fNumber();
            case SHUTTER -> o.speed() + " s";
            case ISO -> o.sensitivity() + (profile.stock() == FilmStock.INSTANT ? "" : " 固定");
            case FOCUS -> s.focusLabel();
            case RANGE -> s.focus() != CaptureSettings.Focus.MF ? "切换 MF" : s.focusLabel();
            case METER -> s.meter().label;
            case WB -> s.kelvin() + " K";
            case FILTER -> profile.lens().title;
            case WARMTH -> Integer.toString(profile.warmth());
            case GRAIN -> Integer.toString(profile.grain());
            case VIGNETTE -> profile.vignette() ? "开" : "关";
            case TIMER -> state.delay() == 0 ? "关闭" : state.delay() + " 秒";
        };
    }

    private void exposure(PhotoProfile p, ViewfinderMeter.Sample sample) {
        var lens = p.optics();
        String settings = lens.fNumber() + "   " + lens.speed() + "   " + lens.sensitivity();
        int half = Math.max(65, font.width(settings) / 2 + 7);
        rect(cx - half, h - 42, 2 * half, 37, GLASS);
        rect(cx - half, h - 42, 2, 37, MINT);
        center(settings, cx, h - 37, WHITE);
        for (int i = -6; i <= 6; i++) rect(cx + i * 6, h - 25, 1, i % 2 == 0 ? 5 : 2, LINE);
        double value = p.ev() / 2.0 + lens.stops();
        if (sample != null && lens.mode() == Optics.Mode.M) value -= sample.correction();
        int pos = cx + Math.clamp(Math.round(value * 12), -36, 36);
        rect(pos - 1, h - 26, 3, 7, Math.abs(value) > 3 ? WARN : GOLD);
        text("-3", cx - 55, h - 27, DIM);
        text("+3", cx + 44, h - 27, DIM);
        center(p.exposure() + "   " + p.settings().kelvin() + "K", cx, h - 15, GOLD);
        if (p.settings().meter() != CaptureSettings.Meter.OFF) {
            String meter = p.settings().meter().label;
            if (sample != null) meter += " " + (sample.correction() > 0 ? "+" : "") + Math.round(sample.correction() * 10) / 10.0;
            label(meter, 6, cy + 25, MINT);
        }
    }

    record PreviewTint(int exposureAlpha, int exposureColor, int balanceAlpha, int balanceColor) { }

    /** 由共享 PhotoProfile 参数导出的低成本 HUD 提示，不是 GPU 像素后处理。 */
    static PreviewTint previewTint(PhotoProfile profile, double meteringCorrection) {
        double stops = profile.exposureStops(meteringCorrection);
        int exposureAlpha = Math.clamp((int) Math.round(Math.abs(stops) * 18), 0, 72);
        int exposureColor = stops > 0 ? 0xff6a28 : 0x284bff;
        double red = Math.max(1e-6, profile.whiteBalanceRed());
        double blue = Math.max(1e-6, profile.whiteBalanceBlue());
        double balance = Math.log(red / blue) / Math.log(2);
        int balanceAlpha = Math.clamp((int) Math.round(Math.abs(balance) * 42), 0, 54);
        int balanceColor = balance > 0 ? 0xff9b38 : 0x38b8ff;
        return new PreviewTint(exposureAlpha, exposureColor, balanceAlpha, balanceColor);
    }

    /** 取景专用的低成本提示层。正式快门会隐藏 HUD，因此不会写入成片。 */
    private void drawPreviewTint(PhotoProfile profile, ViewfinderMeter.Sample sample, int x, int y, int width, int height) {
        double correction = sample == null ? 0 : sample.correction();
        PreviewTint tint = previewTint(profile, correction);
        if (tint.exposureAlpha() > 0) {
            g.fill(x, y, x + width, y + height, (tint.exposureAlpha() << 24) | tint.exposureColor());
        }
        if (tint.balanceAlpha() > 0) {
            g.fill(x, y, x + width, y + height, (tint.balanceAlpha() << 24) | tint.balanceColor());
        }
    }

    private void pitch(int angle) {
        rect(w - 24, cy - 38, 18, 77, GLASS);
        for (int i = -6; i <= 6; i++) rect(w - 19, cy + i * 5, i % 3 == 0 ? 10 : 5, 1, LINE);
        int color = Math.abs(angle) <= 1 ? MINT : GOLD;
        rect(w - 23, cy + Math.clamp(angle, -30, 30), 15, 2, color);
        rect(w - 24, cy, 4, 1, WHITE);
        label(angle + "°", w - 57, cy - 7, color);
    }

    private void histogram(ViewfinderMeter.Sample sample) {
        rect(6, h - 48, 70, 43, GLASS);
        text("Y", 10, h - 44, DIM);
        text("HI " + sample.clipped() + "%", 28, h - 44, sample.clipped() > 2 ? WARN : WHITE);
        for (int i = 0; i < 32; i++) {
            int n = (int) Math.round(22 * Math.sqrt(sample.bins()[i] / (double) sample.peak()));
            rect(9 + i * 2, h - 10 - n, 2, n, i >= 30 ? GOLD : MINT);
        }
        rect(9, h - 9, 64, 1, LINE);
    }

    private void grid(int x, int y, int width, int height) {
        int grid = CameraAimController.grid();
        if (grid == 3) return;
        if (grid == 2) {
            for (int i = 0; i < 64; i++) {
                rect(x + width * i / 64, y + height * i / 64, 1, 1, LINE);
                rect(x + width - 1 - width * i / 64, y + height * i / 64, 1, 1, LINE);
            }
            return;
        }
        double f = grid == 0 ? 1.0 / 3 : 0.382;
        for (int i = 0; i < 2; i++, f = 1 - f) {
            rect(x + (int) (width * f), y, 1, height, 0x47ffffff);
            rect(x, y + (int) (height * f), width, 1, 0x47ffffff);
        }
    }

    private void mask(int width, int height, int color) {
        int x = (w - width) / 2, y = (h - height) / 2;
        rect(0, 0, x, h, color);
        rect(x + width, 0, w - x - width, h, color);
        rect(x, 0, width, y, color);
        rect(x, y + height, width, h - y - height, color);
    }

    private void corners(int x, int y, int width, int height, int len, int color) {
        for (int i = 0; i < 2; i++) for (int j = 0; j < 2; j++) {
            rect(x + i * (width - len), y + j * (height - 1), len, 1, color);
            rect(x + i * (width - 1), y + j * (height - len), 1, len, color);
        }
    }

    private String distance(double d) { return d == 0 ? "--" : Double.isInfinite(d) ? "∞" : Math.round(d * 10) / 10.0 + " m"; }
    private void rect(int x, int y, int width, int height, int color) {
        if (width > 0 && height > 0) g.fill(x, y, x + width, y + height, color);
    }
    private void text(String s, int x, int y, int color) { g.text(font, s, x, y, color, false); }
    private void center(String s, int x, int y, int color) { text(s, x - font.width(s) / 2, y, color); }
    private void label(String s, int x, int y, int color) {
        rect(x, y, font.width(s) + 9, 14, GLASS);
        text(s, x + 4, y + 3, color);
    }
}
