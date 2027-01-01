package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.MapPaletteCodec;
import dev.becerritoo.minemories.common.Protocol;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.map.MapCanvas;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;

import static dev.becerritoo.minemories.paper.CameraPanel.icon;

/** 从主手照片取母图；查看不会生成地图、写入数据库或占用上传队列。 */
final class PhotoViewer {
    private final MinemoriesPlugin plugin;
    private final CameraService cameras;
    private final CameraStore store;
    private final Map<UUID, Long> lastView = new HashMap<>();
    private final Map<UUID, Preview> previews = new HashMap<>();

    PhotoViewer(MinemoriesPlugin plugin, CameraService cameras, CameraStore store) {
        this.plugin = plugin;
        this.cameras = cameras;
        this.store = store;
    }

    void view(Player player, boolean sections) {
        if (!cameras.allowPanel(player) || !Access.VIEW.require(player)) return;
        var print = cameras.print(player.getInventory().getItemInMainHand()).orElse(null);
        if (print == null || print.gridSize() != 1) {
            player.sendMessage("§e请主手持已登记的单张照片，不支持壁画拼块。");
            return;
        }
        if (!sections && player.getListeningPluginChannels().contains(Protocol.CHANNEL)) {
            send(player, print);
            return;
        }
        Studio.Menu menu = new Studio.Menu(Access.VIEW, 54, "照片细节 · 选择母图区域");
        for (int i = 0; i < 16; i++) {
            int x = i % 4, y = i / 4;
            menu.button(10 + x + y * 9, icon(Material.MAP, "第 " + (y + 1) + " 行 · 第 " + (x + 1) + " 列",
                    "在手中查看该区域 20 秒，只有自己可见"), () -> section(player, print.mapId(), x, y));
        }
        menu.button(16, icon(Material.SPYGLASS, "模组全屏查看", "需要配套 Java 客户端"), () -> {
            var held = cameras.print(player.getInventory().getItemInMainHand()).orElse(null);
            if (held != null && held.mapId() == print.mapId()) send(player, held);
        });
        menu.button(34, icon(Material.ARROW, "恢复完整照片"), () -> restore(player.getUniqueId()));
        player.openInventory(menu.inventory);
    }

    void card(Player player, CameraStore.PrintRecord print) {
        if (!Access.VIEW.require(player) || !cameras.allowPanel(player)) return;
        send(player,print);
    }

    private void send(Player player, CameraStore.PrintRecord print) {
        long now = System.currentTimeMillis();
        if (now - lastView.getOrDefault(player.getUniqueId(), 0L) < 2000) {
            player.sendMessage("§e请稍等两秒再查看。");
            return;
        }
        lastView.put(player.getUniqueId(), now);
        byte[] image = store.render(print.photoId(), 4).filter(MapPaletteCodec::validMural).orElse(print.pixels());
        for (int i = 0; i < image.length / MapPaletteCodec.PIXEL_COUNT; i++) {
            player.sendPluginMessage(plugin, Protocol.CHANNEL, Protocol.photoStrip(print.mapId(), image, i));
        }
        player.sendMessage("§7未打开查看器？可在摄影中心选择「分区放大」。");
    }

    private void section(Player player, int mapId, int x, int y) {
        var print = cameras.print(player.getInventory().getItemInMainHand()).orElse(null);
        var map = Bukkit.getMap(mapId);
        if (print == null || print.mapId() != mapId || map == null) return;
        var source = store.render(print.photoId(), 4).filter(MapPaletteCodec::validMural).orElse(null);
        if (source == null) {
            player.sendMessage("§e此照片只有原地图，没有放大母图。");
            return;
        }
        preview(player, map, CameraService.muralTile(source, 4, x, y));
    }

    boolean community(Player player, byte[] tile) {
        var held = player.getInventory().getItemInMainHand();
        if (held.getType() != Material.FILLED_MAP || !(held.getItemMeta() instanceof org.bukkit.inventory.meta.MapMeta meta)
                || meta.getMapView() == null || !MapPaletteCodec.valid(tile)) return false;
        preview(player, meta.getMapView(), tile);
        return true;
    }

    private void preview(Player player, MapView map, byte[] tile) {
        UUID id = player.getUniqueId();
        restore(id);
        MapRenderer overlay = new MapRenderer(true) {
            private boolean drawn;
            @Override public void render(@NotNull MapView view, @NotNull MapCanvas canvas, @NotNull Player viewer) {
                if (drawn || !viewer.getUniqueId().equals(id)) return;
                for (int i = 0; i < tile.length; i++) canvas.setPixel(i % 128, i / 128, tile[i]);
                drawn = true;
            }
        };
        map.addRenderer(overlay);
        previews.put(id, new Preview(map, overlay, Bukkit.getScheduler().runTaskLater(plugin, () -> restore(id), 400L)));
        player.sendMap(map);
        player.sendMessage("§a正在临时查看照片，20 秒后自动恢复。");
    }

    private void restore(UUID id) {
        Preview preview = previews.remove(id);
        if (preview == null) return;
        preview.expiry.cancel();
        preview.map.removeRenderer(preview.overlay);
        Player player = Bukkit.getPlayer(id);
        if (player != null && player.isOnline()) player.sendMap(preview.map);
    }

    void quit(UUID id) {
        lastView.remove(id);
        restore(id);
    }

    void close() {
        for (UUID id : java.util.List.copyOf(previews.keySet())) restore(id);
        lastView.clear();
    }

    private record Preview(MapView map, MapRenderer overlay, BukkitTask expiry) {}
}
