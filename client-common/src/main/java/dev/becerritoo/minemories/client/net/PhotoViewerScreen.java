package dev.becerritoo.minemories.client.net;

import com.mojang.blaze3d.platform.NativeImage;
import dev.becerritoo.minemories.common.MapPaletteCodec;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** 只在查看期间持有纹理；裁切原像素而非放大屏幕缩略图。 */
final class PhotoViewerScreen extends Screen {
    private static final Identifier TEXTURE = Identifier.fromNamespaceAndPath("minemories", "photo_view");
    private final byte[] pixels;
    private final int size;
    private int zoom = 1;
    private boolean registered;

    PhotoViewerScreen(byte[] pixels) {
        super(Component.literal("照片查看器"));
        this.pixels = pixels;
        size = pixels.length == MapPaletteCodec.PIXEL_COUNT ? MapPaletteCodec.MAP_SIZE : MapPaletteCodec.MURAL_SIZE;
    }

    @Override protected void init() {
        if (!registered) {
            NativeImage image = new NativeImage(size, size, false);
            for (int i = 0; i < pixels.length; i++) {
                image.setPixel(i % size, i / size, 0xff000000 | MapPaletteCodec.rgb(pixels[i]));
            }
            minecraft.getTextureManager().register(TEXTURE, new DynamicTexture(() -> "Minemories photo", image));
            registered = true;
        }
        for (int i = 0; i < 4; i++) {
            int step = 1 << i;
            addRenderableWidget(Button.builder(Component.literal(step + "×"), b -> zoom = step)
                    .bounds(width / 2 - 113 + 43 * i, height - 23, 40, 18).build());
        }
        addRenderableWidget(Button.builder(Component.literal("关闭"), b -> onClose())
                .bounds(width / 2 + 78, height - 23, 51, 18).build());
    }

    @Override public void extractBackground(GuiGraphicsExtractor g, int mx, int my, float delta) {
        g.fill(0, 0, width, height, 0xf5091016);
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float delta) {
        int side = Math.max(1, Math.min(width - 12, height - 48));
        int left = (width - side) / 2, top = (height - side - 8) / 2;
        int span = size / zoom;
        int u = Math.clamp(mx - left, 0, side) * (size - span) / side;
        int v = Math.clamp(my - top, 0, side) * (size - span) / side;
        String label = (size == 128 ? "地图" : "母图") + "  " + size + " × " + size + "   /   " + zoom + "×"
                + (zoom > 1 ? "   移动鼠标查看局部" : "");
        g.centeredText(font, Component.literal(label), width / 2, 6, 0xfff6bd65);
        g.blit(RenderPipelines.GUI_TEXTURED, TEXTURE, left, top, u, v, side, side, span, span, size, size);
        super.extractRenderState(g, mx, my, delta);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void removed() {
        if (registered) minecraft.getTextureManager().release(TEXTURE);
        registered = false;
    }
}
