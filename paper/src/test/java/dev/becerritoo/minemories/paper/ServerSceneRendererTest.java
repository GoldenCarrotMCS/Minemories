package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.PhotoProfile;
import org.bukkit.World;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class ServerSceneRendererTest {
    @Test void snapshotSkipsBehindAndOutsideButKeepsCornersAndOverhead() {
        var north = new ServerSceneRenderer.Vec(0, 0, -1);
        var east = new ServerSceneRenderer.Vec(1, 0, 0);
        var up = new ServerSceneRenderer.Vec(0, 1, 0);
        var cone = new ServerSceneRenderer.ViewCone(8, 8, north, east, up, 48, 0.7);
        assertEquals(true, cone.intersects(0, 0));
        assertEquals(true, cone.intersects(1, -1));
        assertEquals(false, cone.intersects(0, 1));
        assertEquals(false, cone.intersects(3, -3));
        var tele = new ServerSceneRenderer.ViewCone(8, 8, north, east, up, 48, 0.12);
        assertEquals(false, tele.intersects(1, -1));
        assertEquals(true, tele.intersects(0, -3));
        var vertical = new ServerSceneRenderer.ViewCone(8, 8, up, east, north, 48, 0.7);
        assertEquals(true, vertical.intersects(-1, 1));
    }

    @Test
    void createsPersistentInstaxSizedMapWithoutLoadedChunks() {
        ServerSceneRenderer.Scene scene = new ServerSceneRenderer.Scene(
                0.5, 64, 0.5,
                new ServerSceneRenderer.Vec(0, 0, -1),
                new ServerSceneRenderer.Vec(1, 0, 0),
                new ServerSceneRenderer.Vec(0, 1, 0),
                -64, 320, 48, World.Environment.NORMAL, 6_000, false,
                Map.of(), List.of());

        var frame = ServerSceneRenderer.frame(scene, PhotoProfile.CLEAR, List.of());
        assertEquals(496, frame.getWidth());
        assertEquals(448, frame.getHeight());
        // 白昼天空渐变按相纸行计算，同一行左右边缘颜色一致。
        for (int x : new int[]{0, 248, 495}) {
            assertEquals(0x689ed6, frame.getRGB(x, 0) & 0xffffff);
            assertEquals(0x7eb0e3, frame.getRGB(x, 447) & 0xffffff);
        }
        var rendered = ServerSceneRenderer.develop(frame, PhotoProfile.CLEAR);

        assertEquals(128, rendered.image().getWidth());
        assertEquals(128, rendered.image().getHeight());
        assertEquals(128 * 128, rendered.mapPixels().length);
        byte[] mural = ServerSceneRenderer.mural(rendered.mapPixels(), 4);
        assertEquals(512 * 512, mural.length);
        assertEquals(rendered.mapPixels()[2 * 128 + 8], mural[0]);
        assertEquals(rendered.mapPixels()[113 * 128 + 119], mural[mural.length - 1]);
        assertNotEquals(rendered.image().getRGB(0, 0), rendered.image().getRGB(64, 40));
        var silver = ServerSceneRenderer.render(scene, new PhotoProfile(PhotoProfile.Lens.SILVER, -2, 0, 0, false));
        assertEquals(rendered.image().getRGB(0, 0), silver.image().getRGB(0, 0));
        int center = silver.image().getRGB(64, 40);
        assertNotEquals(rendered.image().getRGB(64, 40), center);
        assertEquals((center & 255) * 0x010101, center & 0xffffff);
    }

    @Test void movingSubjectsLeaveTrailsOnlyWithSlowShutters() {
        var zero = new ServerSceneRenderer.Vec(0, 0, 0);
        var east = new ServerSceneRenderer.Vec(1, 0, 0);
        java.util.function.Function<ServerSceneRenderer.Vec, ServerSceneRenderer.Scene> scene = velocity ->
                new ServerSceneRenderer.Scene(0, 64, 0, new ServerSceneRenderer.Vec(0, 0, -1), east,
                        new ServerSceneRenderer.Vec(0, 1, 0), -64, 320, 12, World.Environment.NORMAL, 6000, false,
                        Map.of(), List.of(new ServerSceneRenderer.EntitySnapshot(org.bukkit.entity.EntityType.SHEEP,
                        0, 63, -5, 1, 2, 0xffffff, velocity)));
        for (int shutter : new int[]{0, 6}) {
            var lens = new dev.becerritoo.minemories.common.Optics(35,
                    dev.becerritoo.minemories.common.Optics.Mode.M, 6, shutter, 0);
            var p = new PhotoProfile(PhotoProfile.Lens.CLEAR, 0, 0, 0, false, lens);
            var still = ServerSceneRenderer.frame(scene.apply(zero), p, List.of());
            var moving = ServerSceneRenderer.frame(scene.apply(east), p, List.of());
            int differences = 0;
            for (int y = 0; y < 448; y++) for (int x = 0; x < 496; x++)
                if (still.getRGB(x, y) != moving.getRGB(x, y)) differences++;
            assertEquals(shutter == 0, differences > 0);
        }
    }

    @Test void developmentStartsBlankAndEndsOnTheExactPaletteIndex() {
        byte black = 119;
        assertEquals(Development.color(black, 0), Development.color((byte) 34, 0));
        assertNotEquals(Development.color(black, 0), Development.color(black, 8));
        assertNotEquals(black, Development.color(black, 8));
        assertEquals(black, Development.color(black, 16));
    }

    @Test
    void subpixelDetailSurvivesInShareAndMuralWhileMapIntegratesSamples() {
        var source = new BufferedImage(496, 448, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 448; y++) for (int x = 0; x < 496; x += 2) source.setRGB(x, y, 0xffffff);
        var map = ServerSceneRenderer.develop(source, PhotoProfile.CLEAR);
        assertEquals(128, map.image().getRGB(64, 64) & 255);
        var share = ServerSceneRenderer.share(source, 4);
        assertEquals(512, share.getWidth());
        assertEquals(255, share.getRGB(256, 256) & 255);
        assertEquals(0, share.getRGB(257, 256) & 255);
        byte[] mural = ServerSceneRenderer.mural(source);
        assertEquals(512 * 512, mural.length);
        assertNotEquals(mural[0], mural[1]);
    }
}
