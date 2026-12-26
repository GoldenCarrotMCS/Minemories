package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.becerritoo.minemories.common.PhotoProfile;
import dev.becerritoo.minemories.common.FilmProcess;
import dev.becerritoo.minemories.common.FilmStock;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** 数码暗房：同一底片的 A/B 对照、亮度分布与半档曝光补偿。 */
final class DarkroomScreen extends Screen {
    private static final Identifier PROOF = Identifier.fromNamespaceAndPath("minemories", "darkroom");
    private static final int GOLD = 0xfff6bd65;
    private final PhotoData initialNegative;
    private PhotoData negative;
    private final PhotoData previous;
    private final String caption;
    private final PhotoProfile initial;
    private final int[] histogram = new int[64];
    private PhotoProfile profile;
    private PhotoLab.Proof proof;
    private FilmProcess process;
    private boolean strip;
    private Button testPrint;
    private final Button[] processes = new Button[3];
    private int left, top, w, h, controls;
    private boolean original, registered, busy, loading;
    private String message = "正在加载…";
    private Button compare, grain, vignette, apply, rotate;

    DarkroomScreen(PhotoData negative, PhotoProfile profile, PhotoData previous, String caption) {
        super(Component.literal("MINEMORIES   /   LAB"));
        this.negative = this.initialNegative = negative;
        this.previous = previous;
        this.caption = caption;
        this.profile = this.initial = profile;
        process = previous == null ? FilmProcess.NORMAL : previous.process();
    }

    @Override protected void init() {
        w = Math.min(1440, width - 12);
        h = Math.min(900, height - 12);
        left = (width - w) / 2;
        top = (height - h) / 2;
        controls = left + w - 134;
        int y = top + 36;
        button("−", left + 8, top + 5, 18, () -> balance(-500));
        button("+", controls - 28, top + 5, 18, () -> balance(500));
        dial(y, step -> change(profile.ev() + step, profile.warmth(), profile.grain(), profile.vignette()));
        dial(y + 25, step -> change(profile.ev(), profile.warmth() + step, profile.grain(), profile.vignette()));
        grain = button("", controls, y + 50, 124, () -> change(profile.ev(), profile.warmth(),
                (profile.grain() + 1) % 3, profile.vignette()));
        vignette = button("", controls, y + 73, 124, () -> change(profile.ev(), profile.warmth(),
                profile.grain(), !profile.vignette()));
        compare = button("", controls, y + 96, 124, () -> { strip = false; original = !original; update(); });
        rotate = button("旋转 180°", controls, y + 119, 68, this::rotate);
        button("重置", controls + 70, y + 119, 54, () -> {
            profile = negative.profile();
            process = FilmProcess.NORMAL;
            strip = false;
            original = false;
            update();
        });
        button(previous == null ? "取消" : "返回", left + 10, top + h - 28, 76, this::onClose);
        if (profile.stock() != FilmStock.INSTANT) {
            testPrint = button("", left + 90, top + h - 28, 75, () -> {
                strip = !strip;
                original = false;
                update();
            });
            int area = controls - left - 28;
            for (var choice : FilmProcess.values()) {
                int i = choice.ordinal();
                processes[i] = button(choice.label, left + 10 + i * area / 3, top + h - 64, area / 3 - 1, () -> {
                    process = choice;
                    strip = false;
                    update();
                });
            }
        }
        apply = button("确认调整", controls, top + h - 28, 124, this::develop);
        update();
        if (proof == null && !loading) {
            loading = true;
            CompletableFuture.supplyAsync(() -> PhotoLab.proof(negative)).whenComplete((image, error) ->
                    minecraft.execute(() -> {
                        if (minecraft.gui.screen() != this) return;
                        loading = false;
                        proof = image;
                        if (error != null) message = "无法生成预览";
                        update();
                    }));
        }
    }

    private Button button(String text, int x, int y, int width, Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(text), b -> {
            if (!busy) action.run();
        }).bounds(x, y, width, 19).build());
    }

    private void dial(int y, java.util.function.IntConsumer turn) {
        button("-", controls, y, 22, () -> turn.accept(-1));
        button("+", controls + 102, y, 22, () -> turn.accept(1));
    }

    private void balance(int step) {
        var s = profile.settings();
        var wb = new dev.becerritoo.minemories.common.CaptureSettings(s.meter(),
                Math.clamp(s.kelvin() + step, 2000, 10000), s.focus(), s.distance());
        profile = new PhotoProfile(profile.lens(), profile.ev(), profile.warmth(), profile.grain(), profile.vignette(),
                profile.optics(), profile.stock(), wb);
        original = false;
        update();
    }

    private void change(int ev, int warmth, int amount, boolean corners) {
        profile = new PhotoProfile(initial.lens(), Math.clamp(ev, -4, 4), Math.clamp(warmth, -2, 2), amount, corners, initial.optics(), initial.stock(), profile.settings());
        original = false;
        update();
    }

    private void update() {
        compare.setMessage(Component.literal(original ? "B  /  调整效果" : "A  /  查看原片"));
        grain.setMessage(Component.literal("颗粒：" + profile.grain()));
        vignette.setMessage(Component.literal("暗角：" + (profile.vignette() ? "开" : "关")));
        if (testPrint != null) {
            testPrint.active = !busy && proof != null;
            testPrint.setMessage(Component.literal(strip ? "退出试印" : "试印 · " + process.label));
            for (var button : processes) button.visible = strip;
        }
        apply.active = !busy && !original && !strip && proof != null;
        rotate.active = !busy && proof != null;
        if (proof == null) return;
        BufferedImage copy = original ? proof.original() : strip ? proof.strip(profile) : proof.render(profile, process);
        int pw = copy.getWidth(), ph = copy.getHeight();
        Arrays.fill(histogram, 0);
        NativeImage pixels = new NativeImage(pw, ph, false);
        for (int y = 0; y < ph; y++) {
            for (int x = 0; x < pw; x++) {
                int rgb = copy.getRGB(x, y);
                pixels.setPixel(x, y, rgb);
                int luma = 54 * ((rgb >> 16) & 255) + 183 * ((rgb >> 8) & 255) + 19 * (rgb & 255);
                histogram[luma >> 10]++;
            }
        }
        releaseProof();
        minecraft.getTextureManager().register(PROOF, new DynamicTexture(() -> "Minemories lab", pixels));
        registered = true;
    }

    private void rotate() {
        busy = true;
        rotate.active = apply.active = false;
        rotate.setMessage(Component.literal("旋转中…"));
        boolean undo = negative != initialNegative;
        CompletableFuture.supplyAsync(() -> undo ? initialNegative : PhotoLab.rotate180(initialNegative))
                .thenApplyAsync(photo -> java.util.Map.entry(photo, PhotoLab.proof(photo)))
                .whenComplete((result, error) -> minecraft.execute(() -> {
                    if (minecraft.gui.screen() != this) return;
                    busy = false;
                    if (error == null) {
                        negative = result.getKey();
                        proof = result.getValue();
                    }
                    rotate.setMessage(Component.literal(error == null ? "旋转 180°" : "旋转重试"));
                    update();
                }));
    }

    private void develop() {
        busy = true;
        rotate.active = false;
        apply.active = false;
        PhotoProfile selected = profile;
        FilmProcess selectedProcess = process;
        CompletableFuture.supplyAsync(() -> PhotoLab.develop(negative, selected, selectedProcess)).whenComplete((result, error) ->
                minecraft.execute(() -> {
                    if (minecraft.gui.screen() != this) return;
                    busy = false;
                    if (error != null) failure();
                    else show(result, selected);
                }));
    }

    private void show(PhotoData result, PhotoProfile selected) {
        try {
            NativeImage image = NativeImage.read(result.pngBytes());
            minecraft.gui.setScreen(new PreviewScreen(result, image, negative, selected, caption));
        } catch (IOException error) {
            failure();
        }
    }

    private void failure() {
        apply.active = true;
        rotate.active = true;
        apply.setMessage(Component.literal("处理失败，点击重试"));
    }

    @Override public void extractBackground(GuiGraphicsExtractor g, int mx, int my, float delta) {
        g.fill(0, 0, width, height, 0xc4070b11);
        g.fill(left, top, left + w, top + h, 0xff11181e);
        g.fill(left, top, left + w, top + 2, GOLD);
        g.fill(controls - 9, top + 26, left + w, top + h - 36, 0xff202a32);
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float delta) {
        int center = controls + 62;
        g.centeredText(font, "白平衡  " + profile.settings().kelvin() + " K", (left + controls) / 2, top + 11, GOLD);
        g.centeredText(font, Component.literal(strip ? "中心试印 · 选下方样张" : original ? "A   /   原片" : "B  /  " + profile.stock().title + " · " + profile.lens().title),
                center, top + 11, 0xffa5dddc);
        g.centeredText(font, Component.literal(profile.exposure()), center, top + 42, GOLD);
        g.centeredText(font, Component.literal("微调  " + (profile.warmth() > 0 ? "+" : "") + profile.warmth()),
                center, top + 67, 0xffb3dcec);
        int area = controls - left - 28;
        int mid = left + 10 + area / 2;
        int base = top + h - 42;
        if (registered) {
            int pw = proof.original().getWidth(), ph = proof.original().getHeight();
            int available = h - 104;
            double ratio = Math.min(area / (double) pw, available / (double) ph);
            int dw = Math.max(1, (int) (pw * ratio)), dh = Math.max(1, (int) (ph * ratio));
            int x = mid - dw / 2, y = top + 28 + (available - dh) / 2;
            g.fill(x - 1, y - 1, x + dw + 1, y + dh + 1, 0xff776950);
            g.blit(RenderPipelines.GUI_TEXTURED, PROOF, x, y, 0, 0, dw, dh, pw, ph, pw, ph);
            if (strip) {
                for (int i = 1; i < 3; i++) g.fill(x + dw * i / 3, y, x + dw * i / 3 + 1, y + dh, GOLD);
            }
            int peak = Arrays.stream(histogram).max().orElse(1);
            for (int i = 0; !strip && i < 64; i++) {
                int bar = (int) (24 * Math.sqrt(histogram[i] / (double) peak));
                int start = left + 10;
                g.fill(start + i * area / 64, base - bar, start + (i + 1) * area / 64, base,
                        i == 0 || i == 63 ? 0xffef785d : 0xff82b6bb);
            }
        } else g.centeredText(font, Component.literal(message), mid, top + h / 2, 0xffeeeeee);
        if (testPrint == null) g.text(font, Component.literal(busy ? "正在处理…" : negative.width() + " × " + negative.height()),
                left + 92, top + h - 22, GOLD);
        super.extractRenderState(g, mx, my, delta);
    }

    @Override public void onClose() {
        if (busy) return;
        if (previous != null) {
            negative = initialNegative;
            show(previous, initial);
        } else super.onClose();
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void removed() { releaseProof(); }

    private void releaseProof() {
        if (registered) minecraft.getTextureManager().release(PROOF);
        registered = false;
    }
}
