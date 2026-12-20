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
import org.bukkit.entity.Player;

/** 仅通过当前游戏连接按需发图。主线程拥有会话，后台只接收不可变的墙贴描述。 */
final class WallTransfers {
    private final MinemoriesPlugin plugin;
    private final PhotoWall wall;
    private final LinkedHashMap<UUID, Send> active = new LinkedHashMap<>();
    private final Map<UUID, Long> nextRequest = new HashMap<>();
    private long tick;

    WallTransfers(MinemoriesPlugin plugin, PhotoWall wall) {
        this.plugin = plugin;
        this.wall = wall;
    }

    private boolean allowed(Player player) {
        return player.isOnline() && !player.isDead() && player.getGameMode() != GameMode.SPECTATOR
                && player.hasPermission("minemories.use") && !plugin.isBanned(player.getUniqueId())
                && (!plugin.settings().requireAuthMe() || plugin.isAuthenticated(player))
                && player.getListeningPluginChannels().contains(Protocol.CHANNEL);
    }

    void request(Player player, byte[] payload, PhotoAssetStore assets) {
        var id = player.getUniqueId();
        if (active.size() >= 8 || active.containsKey(id) || nextRequest.getOrDefault(id, 0L) > tick) return;
        nextRequest.put(id, tick + 4);
        var request = WallPhoto.Request.decode(payload);
        if (request == null) return;
        var tag = allowed(player) ? wall.visible(player, request.wall()) : null;
        if (tag == null || tag.tier(request.limit()) != request.limit()) {
            player.sendPluginMessage(plugin, Protocol.CHANNEL, WallPhoto.part(request.id(), 0, new byte[0], 0));
            return;
        }
        var send = new Send(request, tag, tick + 200);
        active.put(id, send);
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try { send.image = assets.wallImage(tag, request.limit(), request.knownRevision()); }
            catch (IOException | RuntimeException error) { send.image = PhotoAssetStore.WallImage.UNAVAILABLE; }
        });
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
                if (player == null || !allowed(player) || !send.tag.equals(wall.visible(player, send.tag.wall()))) continue;
                player.sendPluginMessage(plugin, Protocol.CHANNEL,
                        WallPhoto.part(send.request.id(), image.revision(), image.jpeg(), send.offset));
                budget--;
                send.offset += Protocol.CHUNK_BYTES;
                if (send.offset >= image.jpeg().length) continue;
            }
            active.put(entry.getKey(), send);
        }
    }

    void quit(UUID player) { active.remove(player); nextRequest.remove(player); }
    void close() { active.clear(); nextRequest.clear(); }

    private static final class Send {
        final WallPhoto.Request request;
        final WallPhoto.Tag tag;
        final long deadline;
        volatile PhotoAssetStore.WallImage image;
        int offset;

        Send(WallPhoto.Request request, WallPhoto.Tag tag, long deadline) {
            this.request = request;
            this.tag = tag;
            this.deadline = deadline;
        }
    }
}
