package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.common.WallPhoto;
import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;

/** 仅通过当前游戏连接按需发图。主线程拥有会话，后台只接收不可变的墙贴描述。 */
final class WallTransfers {
    private final MinemoriesPlugin plugin;
    private final PhotoWall wall;
    private final CameraStore store;
    private final LinkedHashMap<UUID, Send> active = new LinkedHashMap<>();
    private final Map<UUID, Long> nextRequest = new HashMap<>();
    private long tick;

    WallTransfers(MinemoriesPlugin plugin, PhotoWall wall, CameraStore store) {
        this.plugin = plugin;
        this.wall = wall;
        this.store = store;
    }

    private boolean allowed(Player player) {
        return player.isOnline() && !player.isDead() && player.getGameMode() != GameMode.SPECTATOR
                && Access.VIEW.allowed(player) && !plugin.isBanned(player.getUniqueId())
                && (!plugin.settings().requireAuthMe() || plugin.isAuthenticated(player))
                && player.getListeningPluginChannels().contains(Protocol.CHANNEL);
    }

    void request(Player player, byte[] payload, PhotoAssetStore assets) {
        var id = player.getUniqueId();
        if (active.size() >= 8 || active.containsKey(id) || nextRequest.getOrDefault(id, 0L) > tick) return;
        nextRequest.put(id, tick + 4);
        Send send;
        if (payload[1] == Protocol.PRINT_REQUEST) {
            var request = WallPhoto.PrintRequest.decode(payload);
            if (request == null) return;
            // 先确认手中或可见展示框中的实际地图，再查库。只在首次授权时查询 SQLite。
            var print = allowed(player) && visible(player, request) ? store.print(request.map()).orElse(null) : null;
            if (print == null || java.util.Arrays.hashCode(print.pixels()) != request.palette()) {
                unavailable(player, request.id());
                return;
            }
            send = new Send(request.id(), tick + 200, viewer -> visible(viewer, request),
                    () -> assets.printImage(print, request.knownRevision()));
        } else if (payload.length == 37) {
            var tile = WallPhoto.Tile.decode(payload);
            if (tile == null) return;
            var tag = allowed(player) ? wall.visible(player, tile.wall()) : null;
            if (tag == null) {
                unavailable(player, tile.id());
                return;
            }
            send = new Send(tile.id(), tick + 200, viewer -> tag.equals(wall.visible(viewer, tag.wall())),
                    () -> assets.wallTile(tag, tile));
        } else {
            var request = WallPhoto.Request.decode(payload);
            if (request == null) return;
            var tag = allowed(player) ? wall.visible(player, request.wall()) : null;
            if (tag == null || !tag.accepts(request.limit())) {
                unavailable(player, request.id());
                return;
            }
            send = new Send(request.id(), tick + 200, viewer -> tag.equals(wall.visible(viewer, tag.wall())),
                    () -> assets.wallImage(tag, request.limit(), request.knownRevision()));
        }
        active.put(id, send);
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try { send.image = send.load.read(); }
            catch (IOException | RuntimeException error) { send.image = PhotoAssetStore.WallImage.UNAVAILABLE; }
        });
    }

    private void unavailable(Player player, long id) {
        player.sendPluginMessage(plugin, Protocol.CHANNEL, WallPhoto.part(id, 0, new byte[0], 0));
    }

    private static boolean visible(Player player, WallPhoto.PrintRequest request) {
        if (request.frame().equals(WallPhoto.PrintRequest.HAND)) {
            return matches(player.getInventory().getItemInMainHand(), request.map())
                    || matches(player.getInventory().getItemInOffHand(), request.map());
        }
        if (!(player.getWorld().getEntity(request.frame()) instanceof ItemFrame frame) || !frame.isValid()
                || !player.canSee(frame) || !frame.getTrackedBy().contains(player)
                || !matches(frame.getItem(), request.map())) return false;
        var distance = player.getEyeLocation().toVector().subtract(frame.getLocation().toVector());
        return distance.lengthSquared() <= WallPhoto.RANGE * WallPhoto.RANGE
                && distance.dot(frame.getFacing().getDirection()) > 0 && player.hasLineOfSight(frame);
    }

    private static boolean matches(ItemStack stack, int id) {
        return stack.getType() == Material.FILLED_MAP && stack.getItemMeta() instanceof MapMeta map
                && map.getMapView() != null && map.getMapView().getId() == id;
    }

    void tick() {
        tick++;
        int budget = 4;
        for (int i = active.size(); i > 0 && budget > 0; i--) {
            var entry = active.pollFirstEntry();
            var send = entry.getValue();
            if (tick >= send.deadline) continue;
            var image = send.image;
            if (image != null) {
                Player player = Bukkit.getPlayer(entry.getKey());
                if (player == null || !allowed(player) || !send.visible.test(player)) continue;
                player.sendPluginMessage(plugin, Protocol.CHANNEL,
                        WallPhoto.part(send.id, image.revision(), image.jpeg(), send.offset));
                budget--;
                send.offset += Protocol.CHUNK_BYTES;
                if (send.offset >= image.jpeg().length) continue;
            }
            active.put(entry.getKey(), send);
        }
    }

    void quit(UUID player) { active.remove(player); nextRequest.remove(player); }
    void close() { active.clear(); nextRequest.clear(); }

    private interface Load { PhotoAssetStore.WallImage read() throws IOException; }

    private static final class Send {
        final long id;
        final java.util.function.Predicate<Player> visible;
        final Load load;
        final long deadline;
        volatile PhotoAssetStore.WallImage image;
        int offset;

        Send(long id, long deadline, java.util.function.Predicate<Player> visible, Load load) {
            this.id = id;
            this.deadline = deadline;
            this.visible = visible;
            this.load = load;
        }
    }
}
