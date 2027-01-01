package dev.becerritoo.minemories.client;

import java.util.Locale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

final class CacheSettings extends Screen {
    private final LocalAlbum parent;
    private String usage = "正在统计…";
    private Button limit, clear;
    private boolean busy, confirm;

    CacheSettings(LocalAlbum parent) {
        super(Component.literal("MIRA · 本地媒体缓存"));
        this.parent = parent;
    }

    private Component label() {
        int size = MinemoriesClient.config().mediaCacheMiB;
        return Component.literal(size == 0 ? "磁盘缓存已关闭" : "容量上限  " + size + " MiB");
    }

    @Override protected void init() {
        int x = width / 2, y = height / 2;
        limit = addRenderableWidget(Button.builder(label(), b -> {
            if (busy) return;
            var config = MinemoriesClient.config();
            int size = config.mediaCacheMiB;
            int next = size == 0 ? 128 : size < 256 ? 256 : size < 512 ? 512 : size < 1024 ? 1024
                    : size < 2048 ? 2048 : 0;
            if (next == 0 && !confirm) {
                confirm = true;
                usage = "再次点击容量将关闭并清空磁盘缓存";
                return;
            }
            config.mediaCacheMiB = next;
            config.save();
            apply(false);
        }).bounds(x - 112, y - 7, 224, 20).build());
        clear = addRenderableWidget(Button.builder(Component.literal("清空缓存"), b -> {
            if (!busy) apply(true);
        }).bounds(x - 112, y + 20, 109, 20).build());
        addRenderableWidget(Button.builder(Component.literal("返回相册"), b -> onClose())
                .bounds(x + 3, y + 20, 109, 20).build());
        if (!busy) apply(false);
        else limit.active = clear.active = false;
    }

    private void apply(boolean purge) {
        confirm = false;
        busy = true;
        limit.setMessage(label());
        limit.active = clear.active = false;
        usage = "正在更新…";
        if (purge) VideoShelfScreen.clearCovers();
        ClientMedia.manage(minecraft, MinemoriesClient.config().mediaCacheMiB, purge)
                .whenComplete((stats, error) -> minecraft.execute(() -> {
                    busy = false;
                    limit.active = clear.active = true;
                    usage = error != null ? "无法更新缓存，请检查目录权限" :
                            String.format(Locale.ROOT, "已用 %.1f MiB  ·  %d 项", stats.bytes() / 1048576.0, stats.files());
                }));
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float delta) {
        super.extractRenderState(g, mx, my, delta);
        int x = width / 2, y = height / 2;
        g.centeredText(font, title, x, y - 65, 0xffffffff);
        g.centeredText(font, "相册预览、墙贴、相纸和录像上传副本", x, y - 47, 0xffb6cbd5);
        g.centeredText(font, usage, x, y - 27, 0xff88e3cb);
        g.centeredText(font, "清理全部账号和服务器的缓存，保留原片", x, y + 54, 0xffb6cbd5);
        g.centeredText(font, "缩小容量会优先清理最久未用的文件", x, y + 68, 0xffb6cbd5);
    }

    @Override public void onClose() { minecraft.gui.setScreen(parent); }
    @Override public boolean isPauseScreen() { return false; }
}
