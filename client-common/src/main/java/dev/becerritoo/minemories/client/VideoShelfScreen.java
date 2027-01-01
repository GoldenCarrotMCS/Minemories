package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.client.net.NetworkBridge;
import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.common.ClipName;
import net.minecraft.client.gui.components.EditBox;
import dev.becerritoo.minemories.common.VideoShelf;
import java.io.IOException;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

final class VideoShelfScreen extends Screen {
    private static final Identifier IMAGE = Identifier.fromNamespaceAndPath("minemories", "clip_cover");
    private final VideoShelf shelf;
    private final boolean canPlay, names;
    private EditBox titleBox;
    private String error;
    private int index, top;
    private Button previous, next;
    private final java.awt.image.BufferedImage[] thumbnails = new java.awt.image.BufferedImage[VideoShelf.LIMIT];
    private DynamicTexture texture;
    private int displayed = -1;

    static void open(Video packet) {
        var client = Minecraft.getInstance();
        if (client.player == null) return;
        if (client.gui.screen() != null) {
            client.player.sendSystemMessage(Component.literal("请关闭当前界面，再输入 /minemories video library"));
            return;
        }
        try {
            var shelf = VideoShelf.read(packet);
            if (!shelf.entries().isEmpty()) client.gui.setScreen(new VideoShelfScreen(shelf, packet.value() == 1, packet.kind() == Video.NAMED_SHELF));
        } catch (IOException invalid) {
            client.player.sendSystemMessage(Component.literal("录像目录无效，可用 /minemories video list"));
        }
    }

    private VideoShelfScreen(VideoShelf shelf, boolean canPlay, boolean names) {
        super(Component.literal("我的录像"));
        this.shelf = shelf;
        this.canPlay = canPlay;
        this.names = names;
    }

    @Override protected void init() {
        top = (height - 232) / 2;
        int x = width / 2;
        previous = button("上一部", x - 136, 60, 50, () -> move(-1));
        next = button("下一部", x + 86, 60, 50, () -> move(1));
        if (names) {
            titleBox = addRenderableWidget(new EditBox(font, x - 128, top + 138, 193, 20, Component.literal("服务器片名")));
            titleBox.setMaxLength(ClipName.LIMIT);
            button("改名", x + 70, 138, 58, this::rename);
        }
        button("公开播放", x - 128, 202, 82, () -> select(0)).active = canPlay;
        button("加入展厅", x - 41, 202, 82, () -> select(1)).active = canPlay;
        button("关闭", x + 46, 202, 82, this::onClose);
        move(0);
    }

    private Button button(String text, int x, int y, int w, Runnable task) {
        return addRenderableWidget(Button.builder(Component.literal(text), b -> task.run())
                .bounds(x, top + y, w, 20).build());
    }

    private void rename() {
        String title = titleBox.getValue().strip();
        var entry = shelf.entries().get(index);
        if (!ClipName.valid(title)) { error = "请输入 1–24 字片名，避免特殊符号"; return; }
        if (title.equals(entry.name().title())) { error = "请先编辑左侧片名"; return; }
        if (NetworkBridge.cameraControl(ClipName.packet(Video.RENAME, entry.id(), title))) onClose();
        else error = "未发送，请重新连接服务器";
    }

    private void select(int action) {
        if (!canPlay || minecraft.player == null) return;
        if (NetworkBridge.cameraControl(Video.signal(Video.SELECT, shelf.entries().get(index).id(), action))) onClose();
        else minecraft.player.sendSystemMessage(Component.literal("录像操作未发送，请重新连接服务器"));
    }

    private void move(int by) {
        index = Math.clamp(index + by, 0, shelf.entries().size() - 1);
        error = null;
        if (names) titleBox.setValue(shelf.entries().get(index).name().title());
        previous.active = index > 0;
        next.active = index + 1 < shelf.entries().size();
        if (displayed == index) return;
        displayed = -1;
        try {
            if (thumbnails[index] == null) thumbnails[index] = shelf.entries().get(index).thumbnail();
            var picture = thumbnails[index];
            if (texture == null) {
                var created = new DynamicTexture("Minemories clip", 160, 90, false);
                try {
                    minecraft.getTextureManager().register(IMAGE, created);
                    texture = created;
                } finally {
                    if (texture == null) created.close();
                }
            }
            var pixels = texture.getPixels();
            for (int y = 0; y < 90; y++) for (int x = 0; x < 160; x++)
                pixels.setPixel(x, y, picture.getRGB(x, y));
            texture.upload();
            displayed = index;
        } catch (IOException invalid) {
            // 封面无效时只显示占位文字，不沿用上一部的画面。
        } catch (RuntimeException failed) { release(); }
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float delta) {
        int x = width / 2;
        var entry = shelf.entries().get(index);
        g.fill(x - 144, top, x + 144, top + 232, 0xf010151b);
        line(g, "我的录像   " + (index + 1) + " / " + shelf.entries().size(), 9, 0xffffff);
        if (displayed == index) g.blit(RenderPipelines.GUI_TEXTURED, IMAGE, x - 80, top + 25, 0, 0, 160, 90, 160, 90, 160, 90);
        else line(g, "无封面", 65, 0xaaaaaa);
        line(g, String.format(Locale.ROOT, "%.2f 秒   ·   %d FPS   ·   %.2f MiB",
                (double) entry.count() / entry.fps(), entry.fps(), entry.bytes() / 1048576.0), 123, 0xffffff);
        if (!names) line(g, "升级服务器插件至 dev.74 可改名", 144, 0x9bb4c4);
        line(g, font.plainSubstrByWidth("编号 " + entry.id().toString().substring(0, 8)
                + (names ? " · 作者 " + entry.name().author() : " · 服务器副本合计"), 268), 166, 0x9bb4c4);
        line(g, error != null ? error : canPlay ? "请先瞄准自己的墙贴，附近玩家可观看" : "需要放映权限才能播放或加入展厅", 182, 0xffda91);
        super.extractRenderState(g, mx, my, delta);
    }

    private void line(GuiGraphicsExtractor g, String text, int y, int color) {
        g.centeredText(font, Component.literal(text), width / 2, top + y, 0xff000000 | color);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void removed() { release(); }

    private void release() {
        displayed = -1;
        if (texture != null) minecraft.getTextureManager().release(IMAGE);
        texture = null;
    }
}
