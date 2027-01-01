package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.becerritoo.minemories.client.net.NetworkBridge;
import dev.becerritoo.minemories.common.PhotoProfile;
import java.nio.file.Path;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** 管理原图与 Instax 预览、标题和保存选项，并将确认后的任务提交到队列。 */
public final class PreviewScreen extends Screen {
    private static final Identifier PREVIEW_ID = Identifier.fromNamespaceAndPath("minemories", "preview");
    private static final Identifier INSTAX_PREVIEW_ID = Identifier.fromNamespaceAndPath("minemories", "preview_instax");
    private static final int MAX_PANEL_WIDTH = 1280;
    private static final int MAX_PANEL_HEIGHT = 900;
    private static final int PANEL_MARGIN = 8;
    private static final int PANEL_PADDING = 12;
    private static final int CONTROLS_HEIGHT = 118;
    private final PhotoData photo;
    private final PhotoData negative;
    private final PhotoData editBase;
    private final PhotoEdit edit;
    private final PhotoProfile profile;
    private final NativeImage image;
    private EditBox caption;
    private Checkbox coordinates;
    private Checkbox saveLocal;
    private Checkbox cleanHud;
    private Button sendButton;
    private Button previewModeButton;
    private NativeImage instaxImage;
    private byte[] renderedInstaxPixels;
    private boolean instaxTextureRegistered;
    private boolean showInstax;
    private boolean instaxGenerating;
    private boolean disposed;
    private long instaxGeneration;
    private InstaxSettings renderedInstaxSettings;
    private Component status = Component.literal("请检查照片和发布选项。");
    private boolean textureRegistered;
    private boolean saved;
    private boolean saving;
    private boolean uploading;
    private final Revisit.Mark mark = CaptureManager.captureMark;
    private boolean confirmMark;
    private boolean composing;
    private boolean preserveForChild;
    private String captionDraft = "";
    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;
    private int controlsTop;
    private int zoom = 1;
    private int imageX, imageY, imageW, imageH;
    private double zoomX = .5, zoomY = .5;

    @Override public boolean mouseScrolled(double x, double y, double dx, double dy) {
        if (!photo.cameraCapture() || showInstax || dy == 0 || x < imageX || x >= imageX + imageW
                || y < imageY || y >= imageY + imageH) return super.mouseScrolled(x, y, dx, dy);
        int next = Math.clamp(dy > 0 ? zoom * 2 : zoom / 2, 1, 16);
        double shift = 1.0 / zoom - 1.0 / next;
        zoomX = Math.clamp(zoomX + ((x - imageX) / imageW - .5) * shift, .5 / next, 1 - .5 / next);
        zoomY = Math.clamp(zoomY + ((y - imageY) / imageH - .5) * shift, .5 / next, 1 - .5 / next);
        zoom = next;
        return true;
    }

    public PreviewScreen(PhotoData photo, NativeImage image) {
        this(photo, image, photo, PhotoProfile.CLEAR, "");
    }

    PreviewScreen(PhotoData photo, NativeImage image, PhotoData negative, PhotoProfile profile, String caption) {
        this(photo, image, negative, profile, caption, photo, PhotoEdit.NONE);
    }

    PreviewScreen(PhotoData photo, NativeImage image, PhotoData negative, PhotoProfile profile, String caption,
                  PhotoData editBase, PhotoEdit edit) {
        super(Component.literal("Minemories"));
        this.editBase = editBase;
        this.edit = edit;
        this.negative = negative;
        this.profile = profile;
        this.captionDraft = caption;
        this.photo = photo;
        if (photo.exposure() != null) {
            var data = photo.exposure();
            String size = photo.width() + "×" + photo.height();
            boolean small = (long) photo.width() * photo.height() < 1280 * 720
                    && MinemoriesClient.config().photoCaptureMode.safe();
            status = Component.literal(size + (small ? " · 可提高启动器分辨率或换画幅"
                    : " · " + data.shot().drive().title + " · " + data.frames() + " 帧 / " + data.millis() + " ms · 滚轮放大"));
        }
        this.image = image;
    }

    @Override
    public void added() {
        preserveForChild = false;
        disposed = false;
        if (!textureRegistered) {
            minecraft.getTextureManager().register(PREVIEW_ID,
                    new DynamicTexture(() -> "Minemories preview", image));
            textureRegistered = true;
        }
        if (showInstax && !MinemoriesClient.config().instaxSettings().equals(renderedInstaxSettings)) {
            requestInstaxPreview();
        }
    }

    @Override
    protected void init() {
        panelWidth = Math.min(MAX_PANEL_WIDTH, Math.max(1, width - PANEL_MARGIN * 2));
        panelHeight = Math.min(MAX_PANEL_HEIGHT, Math.max(1, height - PANEL_MARGIN * 2));
        panelLeft = (width - panelWidth) / 2;
        panelTop = (height - panelHeight) / 2;
        controlsTop = panelTop + panelHeight - CONTROLS_HEIGHT;

        int contentLeft = panelLeft + PANEL_PADDING;
        int contentWidth = panelWidth - PANEL_PADDING * 2;
        caption = new EditBox(font, contentLeft, controlsTop + 17,
                contentWidth, 20, Component.literal("照片说明"));
        caption.setMaxLength(1000);
        caption.setHint(Component.literal("添加照片说明（可选）"));
        caption.setValue(captionDraft);
        addRenderableWidget(caption);

        addRenderableWidget(Button.builder(Component.literal("⚙"), button -> openSettings())
                .bounds(panelLeft + panelWidth - 25, panelTop + 4, 20, 20).build());

        if (photo.cameraCapture()) {
            var settings = MinemoriesClient.config();
            addRenderableWidget(Button.builder(Component.literal(settings.localFormat.label), button -> {
                if (!uploading && !saving) button.setMessage(Component.literal(settings.cycleFormat().label));
            }).bounds(panelLeft + 87, panelTop + 4, panelWidth - 196, 20).build());
            previewModeButton = addRenderableWidget(Button.builder(previewModeText(), button -> {
                showInstax = !showInstax;
                button.setMessage(previewModeText());
                if (showInstax && (!instaxTextureRegistered
                        || !MinemoriesClient.config().instaxSettings().equals(renderedInstaxSettings))) {
                    requestInstaxPreview();
                }
            }).bounds(panelLeft + 5, panelTop + 4, 80, 20).build());

            addRenderableWidget(Button.builder(Component.literal("相纸设置"), button -> openInstaxEditor())
                    .bounds(panelLeft + panelWidth - 107, panelTop + 4, 80, 20).build());
        }

        ClientConfig config = MinemoriesClient.config();
        coordinates = addRenderableWidget(Checkbox.builder(Component.literal("附带坐标"), font)
                .pos(contentLeft, controlsTop + 43).selected(config.includeCoordinates)
                .onValueChange((widget, checked) -> config.includeCoordinates = checked).build());
        saveLocal = addRenderableWidget(Checkbox.builder(Component.literal("保存到本地"), font)
                .pos(panelLeft + panelWidth / 2, controlsTop + 43).selected(config.saveLocalCopy)
                .onValueChange((widget, checked) -> config.saveLocalCopy = checked).build());
        cleanHud = addRenderableWidget(Checkbox.builder(Component.literal("普通截图隐藏界面"), font)
                .pos(contentLeft, controlsTop + 63).selected(config.cleanHud)
                .onValueChange((widget, checked) -> config.cleanHud = checked).build());

        if (photo.cameraCapture()) {
            cleanHud.visible = false;
            addRenderableWidget(Button.builder(Component.literal("原片 / 修图"), b -> {
                if (saving || uploading || composing) return;
                savePreferences();
                preserveForChild = true;
                minecraft.gui.setScreen(new EditScreen(this, editBase, negative, edit, result -> {
                    try {
                        var pixels = NativeImage.read(result.photo().pngBytes());
                        preserveForChild = false;
                        removed();
                        minecraft.gui.setScreen(new PreviewScreen(result.photo(), pixels, negative, profile,
                                captionDraft, editBase, result.edit()));
                    } catch (java.io.IOException ex) {
                        status = Component.literal("无法显示修图结果");
                        minecraft.gui.setScreen(this);
                    }
                }));
            }).bounds(contentLeft + contentWidth - 86, controlsTop - 3, 86, 18).build());
            addRenderableWidget(Button.builder(Component.literal("仅保存本地"), button -> {
                if (uploading || saving || composing) return;
                savePreferences();
                saveInBackground(true);
            }).bounds(contentLeft, controlsTop + 62, contentWidth / 2 - 4, 19).build());
        }
        if (photo.cameraCapture() && mark != null) {
            String[] titles = {"记机位", "今昔", "双曝"};
            int size = Math.min(62, (contentWidth / 2 - 4) / 3);
            for (int i = 0; i < titles.length; i++) {
                int action = i;
                addRenderableWidget(Button.builder(Component.literal(titles[i]), button -> revisit(action))
                        .bounds(contentLeft + contentWidth - (3 - i) * size, controlsTop + 62, size - 1, 19).build());
            }
        }
        int buttonY = controlsTop + 83;
        int gap = 4;
        int available = contentWidth - gap * 2;
        int sendWidth = Math.max(1, available * 45 / 100);
        int saveWidth = Math.max(1, available * 30 / 100);
        int cancelWidth = Math.max(1, available - sendWidth - saveWidth);
        sendButton = addRenderableWidget(Button.builder(Component.literal("发布至 Discord"), button -> publish())
                .bounds(contentLeft, buttonY, sendWidth, 20).build());
        addRenderableWidget(Button.builder(Component.literal(!photo.cameraCapture() ? "仅保存" :
                "打印相纸"),
                        button -> saveOnly())
                .bounds(contentLeft + sendWidth + gap, buttonY, saveWidth, 20).build());
        addRenderableWidget(Button.builder(Component.literal("取消"), button -> onClose())
                .bounds(contentLeft + sendWidth + gap + saveWidth + gap, buttonY, cancelWidth, 20).build());
        setInitialFocus(caption);
    }

    private void revisit(int action) {
        if (uploading || saving || composing || mark == null) return;
        if (action == 0 && !confirmMark) {
            confirmMark = true;
            status = Component.literal("再按一次记机位，将替换本服当前维度的本地参考图");
            return;
        }
        confirmMark = false;
        composing = true;
        status = Component.literal("正在处理机位…");
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                if (action == 0) { Revisit.save(mark, photo.pngBytes()); return null; }
                return Revisit.compose(Revisit.read(mark.file()), photo, action == 2);
            } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        }, net.minecraft.util.Util.ioPool()).whenComplete((result, error) -> minecraft.execute(() -> {
            composing = false;
            if (disposed || minecraft.gui.screen() != this || uploading) return;
            if (error != null) { status = Component.literal("请检查机位文件、空间和画幅，两张照片需同一比例"); return; }
            if (result == null) { status = Component.literal("已记机位 · 再次打开背屏按 A 叠影"); return; }
            try {
                var next = new PreviewScreen(result, NativeImage.read(result.pngBytes()), negative, profile, caption.getValue());
                next.status = Component.literal((action == 1 ? "左为过去，右为现在" : "双重曝光") + " · 合成仅写入 PNG，DNG 保留本次原图");
                minecraft.gui.setScreen(next);
            } catch (java.io.IOException e) { status = Component.literal("无法打开合成图"); }
        }));
    }

    private void publish() {
        if (composing || saving) return;
        if (uploading || saving) {
            return;
        }
        if (!NetworkBridge.hasAvailableDestination()) {
            status = Component.literal("§e请先设置 Discord 发布目标。");
            openSettings();
            return;
        }
        uploading = true;
        sendButton.active = false;
        savePreferences();
        status = Component.literal("§e正在准备发布…");
        if (saveLocal.selected() && !saved) {
            saveInBackground(false);
        }
        int queuePosition = NetworkBridge.requestUpload(
                photo, caption.getValue(), coordinates.selected(), exactInstaxPixels(),
                new NetworkBridge.UploadCallback() {
            @Override
            public void progress(String message) {
                minecraft.execute(() -> status = Component.literal("§e" + message));
            }

            @Override
            public void complete(boolean success, String message) {
                minecraft.execute(() -> {
                    uploading = false;
                    sendButton.active = true;
                    status = Component.literal((success ? "§a" : "§c") + message);
                    if (minecraft.player != null && minecraft.gui.screen() != PreviewScreen.this) {
                        minecraft.player.sendSystemMessage(Component.literal((success ? "§a" : "§c") + message));
                    }
                });
            }
        });
        if (queuePosition > 0) {
            if (minecraft.player != null) {
                String queued = queuePosition == 1
                        ? "§a照片已加入队列。"
                        : "§e已加入队列，当前位置：" + queuePosition + "。";
                minecraft.player.sendSystemMessage(Component.literal(queued));
            }
            onClose();
        }
    }

    private void saveOnly() {
        if (composing || saving) return;
        savePreferences();
        if (!photo.cameraCapture()) {
            saveInBackground(true);
            return;
        }
        if (uploading || saving) {
            return;
        }
        uploading = true;
        sendButton.active = false;
        if (saveLocal.selected() && !saved) {
            saveInBackground(false);
        }
        int queuePosition = NetworkBridge.requestCameraStore(
                photo, caption.getValue(), coordinates.selected(), exactInstaxPixels(),
                new NetworkBridge.UploadCallback() {
                    @Override
                    public void progress(String message) {
                        minecraft.execute(() -> status = Component.literal("§e" + message));
                    }

                    @Override
                    public void complete(boolean success, String message) {
                        minecraft.execute(() -> {
                            uploading = false;
                            status = Component.literal((success ? "§a" : "§c") + message);
                            if (minecraft.player != null) {
                                minecraft.player.sendSystemMessage(Component.literal((success ? "§a" : "§c") + message));
                            }
                        });
                    }
                });
        if (queuePosition > 0) {
            if (minecraft.player != null) {
                minecraft.player.sendSystemMessage(Component.literal("§a照片已提交，正在等待服务器确认。"));
            }
            onClose();
        } else {
            uploading = false;
            sendButton.active = true;
        }
    }

    private void saveInBackground(boolean closeAfter) {
        if (saved) {
            if (closeAfter) {
                onClose();
            }
            return;
        }
        saving = true;
        var connection = minecraft.getConnection();
        status = Component.literal("§e正在保存照片…");
        PhotoStorage.save(photo, negative, profile).whenComplete((path, error) -> minecraft.execute(() -> {
            saving = false;
            if (error != null) {
                status = Component.literal("§c无法保存照片，请检查存储空间及目录权限。");
                if (minecraft.player != null && minecraft.gui.screen() != this) minecraft.player.sendSystemMessage(status);
                return;
            }
            saved = true;
            status = Component.literal("§a已保存至 " + relative(path));
            if (closeAfter) {
                if (photo.cameraCapture() && connection != null && minecraft.getConnection() == connection)
                    NetworkBridge.cameraControl(dev.becerritoo.minemories.common.Protocol.encodeLocalSave(photo.cameraCaptureToken()));
                if (minecraft.player != null) minecraft.player.sendSystemMessage(status);
                if (minecraft.gui.screen() == this) onClose();
            }
        }));
    }

    private void savePreferences() {
        captionDraft = caption == null ? captionDraft : caption.getValue();
        ClientConfig config = MinemoriesClient.config();
        if (coordinates != null) {
            config.includeCoordinates = coordinates.selected();
        }
        if (saveLocal != null) {
            config.saveLocalCopy = saveLocal.selected();
        }
        if (cleanHud != null) {
            config.cleanHud = cleanHud.selected();
        }
        config.save();
    }

    private void openSettings() {
        if (uploading || saving) {
            return;
        }
        savePreferences();
        preserveForChild = true;
        minecraft.gui.setScreen(new DestinationSettingsScreen(this));
    }

    private void openInstaxEditor() {
        if (uploading || saving || !photo.cameraCapture()) {
            return;
        }
        showInstax = true;
        savePreferences();
        preserveForChild = true;
        minecraft.gui.setScreen(new InstaxSettingsScreen(this, photo));
    }

    PhotoData photo() {
        return photo;
    }

    private Component previewModeText() {
        return Component.literal(showInstax ? "预览：相纸" : "预览：全图");
    }

    private void requestInstaxPreview() {
        long generation = ++instaxGeneration;
        InstaxSettings settings = MinemoriesClient.config().instaxSettings();
        instaxGenerating = true;
        java.util.concurrent.CompletableFuture.supplyAsync(
                        () -> InstaxPreviewGenerator.generate(photo, settings))
                .whenComplete((pixels, error) -> minecraft.execute(() -> {
                    if (disposed || generation != instaxGeneration || minecraft.gui.screen() != this) {
                        return;
                    }
                    instaxGenerating = false;
                    if (error != null) {
                        status = Component.literal("§c无法生成相纸预览。");
                        return;
                    }
                    destroyInstaxTexture();
                    instaxImage = InstaxPreviewGenerator.nativeImage(pixels);
                    renderedInstaxPixels = pixels.clone();
                    minecraft.getTextureManager().register(INSTAX_PREVIEW_ID,
                            new DynamicTexture(() -> "Minemories Instax preview", instaxImage));
                    instaxTextureRegistered = true;
                    renderedInstaxSettings = settings;
                }));
    }

    private byte[] exactInstaxPixels() {
        return renderedInstaxPixels != null
                && MinemoriesClient.config().instaxSettings().equals(renderedInstaxSettings)
                ? renderedInstaxPixels.clone() : null;
    }

    private String relative(Path path) {
        try {
            return minecraft.gameDirectory.toPath().relativize(path).toString();
        } catch (IllegalArgumentException ignored) {
            return path.toString();
        }
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor context, int mouseX, int mouseY, float deltaTicks) {
        context.fill(panelLeft - 3, panelTop - 3,
                panelLeft + panelWidth + 3, panelTop + panelHeight + 3, 0x66000000);
        context.fill(panelLeft, panelTop,
                panelLeft + panelWidth, panelTop + panelHeight, 0xee101014);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor context, int mouseX, int mouseY, float deltaTicks) {
        if (!photo.cameraCapture()) context.centeredText(font, title, width / 2, panelTop + 8, 0xffffff);
        int availableWidth = Math.max(1, panelWidth - PANEL_PADDING * 2);
        int availableHeight = Math.max(1, controlsTop - panelTop - 32);
        if (showInstax) {
            int scale = Math.max(1, Math.min(availableWidth, availableHeight) / 128);
            int drawSize = Math.min(Math.min(availableWidth, availableHeight), 128 * scale);
            int x = (width - drawSize) / 2;
            int y = panelTop + 24 + (availableHeight - drawSize) / 2;
            context.fill(x - 2, y - 2, x + drawSize + 2, y + drawSize + 2, 0xff4c473c);
            if (instaxTextureRegistered) {
                context.blit(RenderPipelines.GUI_TEXTURED, INSTAX_PREVIEW_ID, x, y, 0, 0,
                        drawSize, drawSize, 128, 128, 128, 128);
            } else {
                context.fill(x, y, x + drawSize, y + drawSize, 0xff18181c);
                context.centeredText(font,
                        Component.literal(instaxGenerating ? "正在生成预览…" : "预览暂不可用"),
                        width / 2, y + drawSize / 2 - 4, 0xdddddd);
            }
        } else {
            double scale = Math.min(availableWidth / (double) photo.width(),
                    availableHeight / (double) photo.height());
            int drawWidth = Math.max(1, (int) Math.round(photo.width() * scale));
            int drawHeight = Math.max(1, (int) Math.round(photo.height() * scale));
            int x = (width - drawWidth) / 2;
            int y = panelTop + 24 + (availableHeight - drawHeight) / 2;
            imageX = x; imageY = y; imageW = drawWidth; imageH = drawHeight;
            int sw = Math.max(1, photo.width() / zoom), sh = Math.max(1, photo.height() / zoom);
            int sx = Math.clamp((int) (zoomX * photo.width()) - sw / 2, 0, photo.width() - sw);
            int sy = Math.clamp((int) (zoomY * photo.height()) - sh / 2, 0, photo.height() - sh);
            context.blit(RenderPipelines.GUI_TEXTURED, PREVIEW_ID, x, y, sx, sy,
                    drawWidth, drawHeight, sw, sh, photo.width(), photo.height());
            if (zoom > 1) context.text(font, zoom + "×", x + 3, y + 3, 0xffffffff);
        }
        context.fill(panelLeft, controlsTop - 4, panelLeft + panelWidth, panelTop + panelHeight, 0xf01b1b22);
        context.text(font, Component.literal("照片说明"),
                panelLeft + PANEL_PADDING, controlsTop + 5, 0xdddddd);
        String visibleStatus = font.plainSubstrByWidth(status.getString(), panelWidth - PANEL_PADDING * 2);
        context.text(font, Component.literal(visibleStatus),
                panelLeft + PANEL_PADDING, panelTop + panelHeight - 12, 0xffffff);
        super.extractRenderState(context, mouseX, mouseY, deltaTicks);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return !uploading;
    }

    @Override
    public void removed() {
        savePreferences();
        if (preserveForChild) {
            return;
        }
        disposed = true;
        instaxGeneration++;
        destroyInstaxTexture();
        if (textureRegistered) {
            minecraft.getTextureManager().release(PREVIEW_ID);
            textureRegistered = false;
        } else {
            image.close();
        }
    }

    private void destroyInstaxTexture() {
        if (instaxTextureRegistered) {
            minecraft.getTextureManager().release(INSTAX_PREVIEW_ID);
            instaxTextureRegistered = false;
            instaxImage = null;
        } else if (instaxImage != null) {
            instaxImage.close();
            instaxImage = null;
        }
    }
}
