package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.becerritoo.minemories.client.net.NetworkBridge;
import dev.becerritoo.minemories.common.WallPhoto;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.TextDisplayEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.phys.AABB;

/** 当前世界内保留纹理。磁盘 JPEG 必须按实例重新向服务端确认访问，等尺寸同版照片共用一份纹理。 */
public final class WallPhotos {
    private static final int MEMORY = 64 * 1024 * 1024;
    private static final int SLOTS = 128;
    private static final Map<Object, Panel> PANELS = new HashMap<>();
    private static final LinkedHashMap<Key, Texture> CACHE = new LinkedHashMap<>(16, 0.75f, true);
    private static final BitSet slots = new BitSet(SLOTS);
    private static volatile boolean invalidated;
    private static ClientLevel world;
    private static Pending pending;
    private static int bytes;
    private static long now, nextRequest, sequence;

    private WallPhotos() { }

    private record Part(UUID wall, int index) { }
    private record Key(UUID photo, int width, int height, int limit, int map) { }
    private record Texture(Identifier name, int slot, int bytes, long revision, int width) { }
    public record PrintTexture(Identifier name, int size) { }
    private record Print(MapId map, UUID frame) {
        boolean held() { return frame.equals(WallPhoto.PrintRequest.HAND); }
        boolean alive() {
            if (held()) {
                var player = Minecraft.getInstance().player;
                return player != null && (map.equals(player.getMainHandItem().get(DataComponents.MAP_ID))
                        || map.equals(player.getOffhandItem().get(DataComponents.MAP_ID)));
            }
            return world.getEntity(frame) instanceof ItemFrame entity && !entity.isRemoved()
                    && map.equals(entity.getFramedMapId(entity.getItem()));
        }
    }

    private static final class Panel {
        final WallPhoto.Tag tag;
        final Print print;
        final PrintPalette palette;
        long seen, retry, expires;
        double projected;
        int wanted;
        boolean legacy;
        int tile = -1;
        Panel parent;
        long tilesAfter;
        Key current;
        long revision;
        Panel(WallPhoto.Tag tag) { this.tag = tag; this.print = null; this.palette = null; }
        Panel(Print print) {
            this.tag = null;
            this.print = print;
            palette = new PrintPalette();
            wanted = WallPhoto.PrintRequest.EDGE;
        }

        Key key() {
            return print == null ? new Key(tag.photo(), tag.width(), tag.height(), wanted, -2 - tile)
                    : new Key(null, 0, 0, wanted, print.map.id());
        }

        byte[] request(long id, long known, int limit) {
            if (tile >= 0) return new WallPhoto.Tile(id, tag.wall(), tile, known).encode();
            return print == null ? new WallPhoto.Request(id, tag.wall(), limit, known).encode()
                    : new WallPhoto.PrintRequest(id, print.map.id(), print.frame, palette.hash(), known).encode();
        }
    }

    private static final class Pending {
        final Panel panel;
        final Key key;
        final WallPhoto.Stream stream;
        final long id;
        final CachedMedia media;
        final MediaCache.Key diskKey;
        CompletableFuture<CachedMedia.Wall> reading;
        CachedMedia.Wall local;
        long deadline, readUntil;
        CompletableFuture<BufferedImage> decoding;
        boolean reuse;
        Pending(Panel panel, Key key, long id, CachedMedia media) {
            this.id = id;
            this.media = media;
            diskKey = media.wallKey(key + "/" + (panel.print == null ? 0 : panel.palette.hash()));
            this.panel = panel;
            this.key = key;
            deadline = now + (panel.print == null ? 6000 : 3000);
            stream = new WallPhoto.Stream(id);
        }
    }

    public static void invalidate() { invalidated = true; }

    public static void clear(Minecraft client) {
        VideoClient.clear(client);
        clearPhotos(client);
    }

    private static void clearPhotos(Minecraft client) {
        pending = null;
        VideoShelfScreen.clearCovers();
        PANELS.clear();
        for (Texture texture : CACHE.values()) client.getTextureManager().release(texture.name);
        CACHE.clear();
        slots.clear();
        bytes = 0;
        nextRequest = 0;
        world = null;
    }

    public static void frame(Minecraft client) {
        if (invalidated || client.level != world) {
            if (invalidated && world != null && client.level == world) VideoClient.reload(client);
            else VideoClient.clear(client);
            invalidated = false;
            clearPhotos(client);
            world = client.level;
        }
        now = System.nanoTime() / 1_000_000;
        VideoClient.frame(client);
        if (world == null || (PANELS.isEmpty() && pending == null)) return;
        PANELS.values().removeIf(panel -> now - panel.seen > 2000 || (panel.print != null
                ? !panel.print.alive() : world.getEntity(panel.tag.wall()) == null));
        if (pending != null) {
            Pending job = pending;
            if (now > job.deadline || now - job.panel.seen > 1000 || !alive(job.panel)) {
                job.panel.retry = now + 2000;
                if (job.panel.parent != null) job.panel.parent.tilesAfter = now + 30000;
                pending = null;
            } else if (job.reading != null) {
                if (job.reading.isDone() || now >= job.readUntil) {
                    job.local = job.reading.getNow(null);
                    job.reading = null;
                    send(job, job.local == null ? 0 : job.local.revision());
                }
            } else if (job.reuse || (job.decoding != null && job.decoding.isDone())) {
                pending = null;
                finish(client, job);
            }
        }
        if (pending != null || now < nextRequest) return;
        Panel best = null;
        for (Panel panel : PANELS.values()) {
            if (now - panel.seen > 400 || now < panel.retry) continue;
            if (panel.parent != null && (panel.parent.revision != panel.revision && panel.current != null || panel.parent.tilesAfter > now || panel.parent.expires <= now
                    || panel.parent.current == null || !CACHE.containsKey(panel.parent.current))) continue;
            if (panel.current != null && panel.expires > now + 3000 && panel.current.limit >= panel.wanted
                    && CACHE.containsKey(panel.current)) continue;
            if ((best == null || panel.projected > best.projected) && alive(panel)) best = panel;
        }
        if (best == null) return;
        var key = best.key();
        Texture known = CACHE.get(key);
        var job = new Pending(best, key, ++sequence, ClientMedia.current(client));
        pending = job;
        if (known == null && job.diskKey != null) {
            job.readUntil = now + 150;
            job.reading = CompletableFuture.supplyAsync(() -> job.media.wall(job.diskKey), ClientMedia.IO)
                    .exceptionally(error -> null);
        } else send(job, known == null ? 0 : known.revision);
    }

    private static void send(Pending job, long revision) {
        nextRequest = now + 250;
        job.deadline = now + (job.panel.print == null ? 6000 : 3000);
        if (!NetworkBridge.cameraControl(job.panel.request(job.id, revision, job.key.limit))) {
            job.panel.retry = now + 5000;
            pending = null;
        }
    }

    private static boolean alive(Panel panel) {
        if (panel.print != null) return panel.print.alive();
        return world.getEntity(panel.tag.wall()) instanceof Display.TextDisplay entity && !entity.isRemoved()
                && entity.textRenderState() != null
                && panel.tag.marker().equals(entity.textRenderState().text().getStyle().getInsertion());
    }

    public static void receive(byte[] data) {
        Pending job = pending;
        if (job == null || invalidated || job.reading != null || job.decoding != null || job.reuse) return;
        byte[] jpeg = job.stream.accept(data);
        if (jpeg == null) return;
        long revision = job.stream.revision();
        boolean fromDisk = jpeg.length == 0 && job.local != null && job.local.approved(revision);
        if (jpeg.length == 0 && !fromDisk) {
            job.reuse = true;
            return;
        }
        job.deadline = now + 3000;
        job.decoding = CompletableFuture.supplyAsync(() -> {
            try {
                var image = WallPhoto.decode(fromDisk ? job.local.jpeg() : jpeg, job.key.limit);
                if (job.panel.print != null && image.getWidth() != image.getHeight()) throw new IOException();
                if (!fromDisk && job.diskKey != null)
                    ClientMedia.IO.execute(() -> job.media.remember(job.diskKey, revision, jpeg));
                return image;
            } catch (IOException | RuntimeException failed) {
                if (fromDisk) ClientMedia.IO.execute(() -> job.media.store().discard(job.diskKey));
                return null;
            }
        });
    }

    private static void finish(Minecraft client, Pending job) {
        var panel = job.panel;
        long revision = job.stream.revision();
        Texture texture = CACHE.get(job.key);
        if (!job.reuse) {
            var image = job.decoding.getNow(null);
            if (image == null || (panel.print != null && image.getWidth() != image.getHeight())
                    || !upload(client, job.key, image, revision)) {
                panel.retry = now + 5000;
                return;
            }
            texture = CACHE.get(job.key);
        }
        if (texture == null || texture.revision != revision || revision == 0) {
            if (panel.parent != null) {
                panel.parent.tilesAfter = now + 30000;
                panel.current = null;
                return;
            }
            if (revision == 0 && panel.tag != null && job.key.limit > panel.tag.legacyLimit()) {
                panel.legacy = true;
                panel.retry = now + 250;
                return;
            }
            panel.current = null;
            panel.retry = now + 30000;
            return;
        }
        panel.current = job.key;
        panel.revision = revision;
        panel.expires = now + 30000;
    }

    private static boolean upload(Minecraft client, Key key, BufferedImage image, long revision) {
        int w = image.getWidth(), h = image.getHeight(), size = w * h * 4;
        var manager = client.getTextureManager();
        Texture old = CACHE.remove(key);
        if (old != null) release(client, old);
        int budget = MinemoriesClient.config().photoCaptureMode.safe() ? MEMORY / 2 : MEMORY;
        while (bytes + size > budget || CACHE.size() >= SLOTS) {
            Key candidate = null;
            for (Key entry : CACHE.keySet()) {
                boolean visible = false;
                for (Panel panel : PANELS.values()) {
                    if (entry.equals(panel.current) && now - panel.seen < 400 && now < panel.expires) {
                        visible = true;
                        break;
                    }
                }
                if (!visible) { candidate = entry; break; }
            }
            if (candidate == null) return false;
            release(client, CACHE.remove(candidate));
        }
        int slot = slots.nextClearBit(0);
        var name = Identifier.fromNamespaceAndPath("minemories", "wall/" + slot);
        NativeImage pixels = null;
        DynamicTexture texture = null;
        try {
            pixels = new NativeImage(w, h, false);
            int[] row = new int[w];
            for (int y = 0; y < h; y++) {
                image.getRGB(0, y, w, 1, row, 0, w);
                for (int x = 0; x < w; x++) pixels.setPixel(x, y, row[x]);
            }
            // 动态纹理默认最近邻且边缘循环，近看会出现方块和对边漏色。
            texture = new DynamicTexture(() -> "Minemories photo", pixels) {
                { sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR); }
            };
            manager.register(name, texture);
        } catch (RuntimeException failed) {
            if (texture != null) texture.close(); else if (pixels != null) pixels.close();
            return false;
        }
        slots.set(slot);
        CACHE.put(key, new Texture(name, slot, size, revision, w));
        bytes += size;
        return true;
    }

    private static void release(Minecraft client, Texture texture) {
        client.getTextureManager().release(texture.name);
        slots.clear(texture.slot);
        bytes -= texture.bytes;
    }

    public static PrintTexture held(MapId map) {
        if (world == null || invalidated || map == null) return null;
        return print(new Print(map, WallPhoto.PrintRequest.HAND), world.getMapData(map), Double.MAX_VALUE);
    }

    public static Identifier framed(ItemFrame frame, MapId map, double distanceSquared) {
        if (world == null || invalidated || map == null || distanceSquared > WallPhoto.RANGE * WallPhoto.RANGE) return null;
        var eye = Minecraft.getInstance().gameRenderer.mainCamera().position();
        var normal = frame.getDirection();
        if ((eye.x - frame.getX()) * normal.getStepX() + (eye.y - frame.getY()) * normal.getStepY()
                + (eye.z - frame.getZ()) * normal.getStepZ() <= 0) return null;
        var image = print(new Print(map, frame.getUUID()), world.getMapData(map), 1000 / Math.max(1, Math.sqrt(distanceSquared)));
        return image == null ? null : image.name;
    }

    private static PrintTexture print(Print print, MapItemSavedData data, double priority) {
        if (data == null || !data.locked || !print.alive()) return null;
        Panel panel = PANELS.get(print);
        if (panel == null) {
            if (PANELS.size() >= 256) return null;
            panel = new Panel(print);
            PANELS.put(print, panel);
        }
        panel.seen = now;
        panel.projected = priority;
        if (panel.palette.changed(data.colors, now)) {
            panel.current = null;
            panel.retry = now + 700;
            if (pending != null && pending.panel == panel) pending = null;
        }
        if (panel.current == null || now >= panel.expires) return null;
        var texture = CACHE.get(panel.current);
        return texture == null || texture.revision != panel.revision ? null : new PrintTexture(texture.name, texture.width);
    }

    public static boolean submit(TextDisplayEntityRenderState state, PoseStack pose, SubmitNodeCollector collector, int light) {
        if (world == null || invalidated || state.textRenderState == null
                || state.distanceToCameraSq > WallPhoto.RANGE * WallPhoto.RANGE) return false;
        String marker = state.textRenderState.text().getStyle().getInsertion();
        if (marker == null || !marker.startsWith(WallPhoto.PREFIX)) return false;
        var renderer = Minecraft.getInstance().gameRenderer;
        var camera = renderer.mainCamera();
        var eye = camera.position();
        double x = state.x - eye.x, z = state.z - eye.z;
        double yaw = Math.toRadians(state.entityYRot);
        if (x * Math.sin(yaw) - z * Math.cos(yaw) <= 0) return false;
        // 大墙贴的中心可能已在身后，但边缘仍然可见。以下方整个墙贴的视锥检查为准。
        Panel panel = PANELS.get(marker);
        if (panel == null) {
            var tag = WallPhoto.Tag.parse(marker);
            if (tag == null || PANELS.size() >= 256) return false;
            panel = new Panel(tag);
            PANELS.put(marker, panel);
        }
        if (!(world.getEntity(panel.tag.wall()) instanceof Display.TextDisplay display)
                || display.textRenderState() != state.textRenderState) return false;
        int w = panel.tag.width(), h = panel.tag.height(), longest = Math.max(w, h);
        double halfWidth = w / 8.0, halfHeight = h / 8.0;
        var frustum = camera.getCullFrustum();
        if (frustum != null && !frustum.isVisible(new AABB(state.x - halfWidth, state.y - halfHeight, state.z - halfWidth,
                state.x + halfWidth, state.y + halfHeight, state.z + halfWidth))) return false;
        double projection = renderer.mainRenderTarget().height / (2 * Math.tan(Math.toRadians(camera.getFov()) / 2));
        panel.projected = projection * longest / (4 * Math.max(0.25, Math.sqrt(state.distanceToCameraSq)));
        panel.wanted = panel.tag.tier(panel.projected * 1.25);
        boolean mobile = MinemoriesClient.config().photoCaptureMode.safe();
        if (mobile) panel.wanted = Math.min(panel.wanted, 1024);
        if (panel.legacy) panel.wanted = Math.min(panel.wanted, panel.tag.legacyLimit());
        panel.seen = now;
        Identifier video = VideoClient.visible(panel.tag.wall(), now);
        Texture texture = panel.current == null ? null : CACHE.get(panel.current);
        if (video == null && (now >= panel.expires || texture == null || texture.revision != panel.revision)) return false;
        // 原实体已按 size / pixels 缩放并下移半幅，局部坐标单位为 1/4 字形。
        float half = (64 * w / longest) / 8f, top = (64 * h / longest) / 4f;
        float width = video == null ? half : Math.min(half, top * 8 / 9);
        float height = video == null ? top : Math.min(top, half * 9 / 8);
        float bottom = (top - height) / 2;
        if (video == null && !panel.legacy && panel.projected > panel.tag.limit() * 1.05
                && now >= panel.tilesAfter) {
            // 先用整图对应的 UV 补齐未到达的块。可见块取近处优先，单连接只有一个在途请求。
            int grid = WallPhoto.GRID;
            double rightX = Math.cos(yaw), rightZ = Math.sin(yaw);
            double[] priority = new double[grid * grid];
            for (int i = 0; i < priority.length; i++) {
                double across = ((i % grid + .5) * 2 / grid - 1) * halfWidth;
                double cx = state.x + across * rightX, cz = state.z + across * rightZ;
                double cy = state.y + (1 - (i / grid + .5) * 2 / grid) * halfHeight;
                double rx = Math.abs(rightX) * halfWidth / grid + .02;
                double rz = Math.abs(rightZ) * halfWidth / grid + .02;
                if (frustum != null && !frustum.isVisible(new AABB(cx-rx, cy-halfHeight/grid, cz-rz,
                        cx+rx, cy+halfHeight/grid, cz+rz))) continue;
                double dist = (cx-eye.x)*(cx-eye.x) + (cy-eye.y)*(cy-eye.y) + (cz-eye.z)*(cz-eye.z);
                priority[i] = 1 / (1 + dist);
            }
            for (int i = 0; i < priority.length; i++) {
                if (priority[i] == 0) continue;
                int rank = 0;
                for (int j = 0; j < priority.length; j++)
                    if (priority[j] > priority[i] || priority[j] == priority[i] && j < i) rank++;
                var part = new Part(panel.tag.wall(), i);
                var block = PANELS.get(part);
                if (rank < (mobile ? 4 : 16)) {
                    if (block == null && PANELS.size() < 256) {
                        block = new Panel(panel.tag);
                        block.parent = panel;
                        block.tile = i;
                        block.wanted = WallPhoto.TILE_EDGE;
                        PANELS.put(part, block);
                    }
                    if (block != null) {
                        block.parent = panel;
                        if (block.revision != panel.revision) block.current = null;
                        block.seen = now;
                        block.projected = Math.min(1200, panel.projected / grid) + priority[i];
                    }
                }
                Texture detail = block == null || rank >= (mobile ? 4 : 16) || block.current == null || block.expires <= now
                        || block.revision != panel.revision ? null : CACHE.get(block.current);
                float u = (i % grid) / (float) grid, v = (i / grid) / (float) grid;
                float step = 1f / grid;
                float left = width * (2 * u - 1), right = width * (2 * (u + step) - 1);
                float upper = height * (1 - v), lower = height * (1 - v - step);
                float u0 = detail == null ? u : 0, v0 = detail == null ? v : 0;
                float u1 = detail == null ? u + step : 1, v1 = detail == null ? v + step : 1;
                collector.submitCustomGeometry(pose, RenderTypes.entitySolid(detail == null ? texture.name : detail.name),
                        (matrix, out) -> {
                    vertex(matrix, out, left, lower, u0, v1, light);
                    vertex(matrix, out, right, lower, u1, v1, light);
                    vertex(matrix, out, right, upper, u1, v0, light);
                    vertex(matrix, out, left, upper, u0, v0, light);
                });
            }
            return true;
        }
        collector.submitCustomGeometry(pose, RenderTypes.entitySolid(video != null ? video : texture.name), (matrix, out) -> {
            vertex(matrix, out, -width, bottom, 0, 1, light);
            vertex(matrix, out, width, bottom, 1, 1, light);
            vertex(matrix, out, width, bottom + height, 1, 0, light);
            vertex(matrix, out, -width, bottom + height, 0, 0, light);
        });
        return true;
    }

    private static void vertex(PoseStack.Pose pose, VertexConsumer out, float x, float y, float u, float v, int light) {
        out.addVertex(pose, x, y, 0).setColor(-1).setUv(u, v).setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(light).setNormal(pose, 0, 0, 1);
    }
}
