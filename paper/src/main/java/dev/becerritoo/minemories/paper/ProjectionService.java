package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.paper.VideoLibrary.Clip;
import dev.becerritoo.minemories.paper.VideoLibrary.Upload;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/** 主线程管理会话与权限，IO 和解码在后台执行。一服一场，所有观众共用同一时钟。 */
final class ProjectionService {
    private final MinemoriesPlugin plugin;
    private final PhotoWall walls;
    private final VideoLibrary library;
    private final BukkitTask timer;
    private final Map<UUID, Clip> clips = new HashMap<>();
    private final Map<UUID, Upload> uploads = new HashMap<>();
    private final Map<UUID, Long> deadlines = new HashMap<>(), viewers = new LinkedHashMap<>(),
            cooldown = new HashMap<>(), checks = new HashMap<>();
    private final Set<UUID> deleting = new HashSet<>(), saving = new HashSet<>();
    private boolean ready, closed;
    private Show show;

    ProjectionService(MinemoriesPlugin plugin, PhotoWall walls) {
        this.plugin = plugin;
        this.walls = walls;
        library = new VideoLibrary(plugin.getDataFolder().toPath().resolve("clips"));
        timer = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
        background(library::scan, found -> {
            if (found != null) { clips.putAll(found); ready = true; }
        });
    }

    private <T> void background(Callable<T> work, Consumer<T> done) {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            T result;
            try { result = work.call(); }
            catch (Exception e) {
                plugin.getLogger().warning("短片处理失败 · " + e.getMessage());
                result = null;
            }
            T value = result;
            if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> {
                if (!closed) done.accept(value);
            });
        });
    }

    private boolean active(Player player) {
        return player != null && player.isOnline() && !plugin.isBanned(player.getUniqueId())
                && (!plugin.settings().requireAuthMe() || plugin.isAuthenticated(player));
    }

    private void send(Player player, byte[] data) {
        if (player.isOnline()) player.sendPluginMessage(plugin, Protocol.CHANNEL, data);
    }

    void receive(Player player, byte[] packet) {
        UUID who = player.getUniqueId();
        if (packet[1] == Video.UPLOAD && !uploads.containsKey(who)) return;
        Video part;
        try { part = Video.decode(packet); }
        catch (IllegalArgumentException bad) { return; }
        long now = System.nanoTime();
        switch (part.kind()) {
            case Video.HELLO -> {
                if (part.id().equals(Video.NONE)) viewers.put(who, now + 8_000_000_000L);
                else if (checks.getOrDefault(who, Long.MIN_VALUE) <= now) {
                    checks.put(who, now + 500_000_000L);
                    boolean allow = active(player) && Access.CAMERA.allowed(player) && Access.RECORD.allowed(player)
                            && plugin.cameras().usingRear(player);
                    send(player, Video.signal(Video.ACCESS, part.id(), allow ? 1 : 0));
                }
            }
            case Video.BEGIN -> {
                if (cooldown.getOrDefault(who, Long.MIN_VALUE) > now) return;
                cooldown.put(who, now + 3_000_000_000L);
                if (!active(player) || !Access.videoUpload(player)) {
                    result(player, part.id(), false, "需要录像和上传权限");
                } else if (!ready || uploads.size() + saving.size() >= 2 || saving.contains(who) || uploads.containsKey(who)) {
                    result(player, part.id(), false, "短片库忙，请稍后重试");
                } else if (clips.size() + uploads.size() + saving.size() >= VideoLibrary.TOTAL
                        || clips.values().stream().filter(c -> c.owner().equals(who)).count() >= VideoLibrary.PERSONAL) {
                    result(player, part.id(), false, "短片库已满，请先删除旧片");
                } else {
                    uploads.put(who, new Upload(part.id(), part.value()));
                    deadlines.put(who, now + 45_000_000_000L);
                    send(player, Video.signal(Video.READY, part.id(), 0));
                }
            }
            case Video.UPLOAD -> {
                var upload = uploads.get(who);
                boolean valid = upload.add(part);
                if (valid && !upload.complete()) return;
                uploads.remove(who);
                deadlines.remove(who);
                if (!valid || !active(player) || !Access.videoUpload(player)) {
                    result(player, upload.transfer, false, "上传中止，请检查帧顺序和权限");
                    return;
                }
                var clip = new Clip(who, UUID.randomUUID());
                saving.add(who);
                background(() -> { library.save(clip, upload); return clip; }, stored -> {
                    saving.remove(who);
                    if (stored != null) clips.put(stored.id(), stored);
                    if (player.isOnline()) result(player, upload.transfer, stored != null,
                            stored == null ? "无效画面或短片保存失败" : "短片已保存 · " + stored.id());
                });
            }
        }
    }

    private void result(Player player, UUID transfer, boolean success, String message) {
        send(player, Video.signal(Video.RESULT, transfer, success ? 1 : 0));
        player.sendMessage((success ? "§a" : "§c") + message);
    }

    static List<String> actions(org.bukkit.permissions.Permissible player) {
        var result = new ArrayList<String>();
        if (Access.USE.allowed(player) || Access.VIDEO_ADMIN.allowed(player)) result.addAll(List.of("list", "delete"));
        if (Access.PLAY.allowed(player)) result.addAll(List.of("play", "pause", "resume", "loop", "stop"));
        else if (Access.VIDEO_ADMIN.allowed(player)) result.add("stop");
        return result;
    }

    private boolean owns(Player player, Clip clip) {
        return clip.owner().equals(player.getUniqueId()) || Access.VIDEO_ADMIN.allowed(player);
    }

    List<String> ids(Player player) {
        return clips.values().stream().filter(c -> owns(player, c)).map(c -> c.id().toString()).sorted().toList();
    }

    void command(Player player, String[] args) {
        if (!ready || !active(player)) { player.sendMessage("§e短片服务暂不可用。"); return; }
        String action = args.length < 2 ? "list" : args[1].toLowerCase(Locale.ROOT);
        var allowed = actions(player);
        if (!allowed.contains(action)) {
            player.sendMessage("§c操作未授权或不存在。可用操作 · " + String.join(" / ", allowed));
            return;
        }
        if (action.equals("list")) {
            player.sendMessage("§6短片 · " + String.join(" / ", allowed) + " · 背屏 Y 选片，Shift+Y 上传");
            for (var id : ids(player)) {
                var clip = clips.get(UUID.fromString(id));
                player.sendMessage("§f" + id + (Access.VIDEO_ADMIN.allowed(player) ? " §7作者 " + clip.owner() : ""));
            }
            return;
        }
        if (action.equals("play") || action.equals("delete")) {
            Clip clip = null;
            try { if (args.length == 3) clip = clips.get(UUID.fromString(args[2])); }
            catch (IllegalArgumentException ignored) { }
            if (clip == null || !owns(player, clip) || deleting.contains(clip.id())) {
                player.sendMessage("§e请使用 /minemories video list 中的有效短片编号。");
                return;
            }
            if (action.equals("delete")) remove(player, clip);
            else play(player, clip);
            return;
        }
        if (show == null || !(show.host == player || Access.VIDEO_ADMIN.allowed(player))) {
            player.sendMessage("§e没有你能控制的放映。");
            return;
        }
        long now = System.nanoTime();
        switch (action) {
            case "stop" -> { stop(); player.sendMessage("§a放映已停止。"); }
            case "loop" -> {
                if (show.frames != null) show.seek(now);
                show.loop = !show.loop;
                player.sendMessage(show.loop ? "§a已开启循环。" : "§a本轮结束后停止。");
            }
            case "pause", "resume" -> {
                if (show.frames == null) { player.sendMessage("§e请等待短片加载。"); return; }
                show.seek(now);
                show.paused = action.equals("pause");
                player.sendMessage(show.paused ? "§a已暂停。" : "§a已继续。");
            }
        }
    }

    private void remove(Player player, Clip clip) {
        if (deleting.size() >= 2) { player.sendMessage("§e请等待删除完成。"); return; }
        if (show != null && show.clip.equals(clip)) stop();
        deleting.add(clip.id());
        background(() -> { library.delete(clip); return clip; }, removed -> {
            deleting.remove(clip.id());
            if (removed != null) clips.remove(clip.id());
            if (player.isOnline()) player.sendMessage(removed != null ? "§a已删除放映副本。" : "§c删除失败。");
        });
    }

    private void play(Player host, Clip clip) {
        if (!Access.PLAY.require(host)) return;
        if (show != null) { host.sendMessage("§e已有放映，请等待结束。"); return; }
        UUID wall = walls.target(host);
        if (wall == null) { host.sendMessage("§e请靠近并瞄准自己张贴的照片正面。"); return; }
        var next = new Show(host, clip, wall);
        show = next;
        background(() -> library.load(clip), frames -> {
            if (show != next) return;
            if (frames == null || !permitted(next)) {
                stop();
                if (host.isOnline()) host.sendMessage("§c加载失败或放映权限已失效。");
                return;
            }
            next.frames = frames;
            next.start = System.nanoTime();
            host.sendMessage("§a开始放映 · /minemories video pause | resume | loop | stop");
        });
    }

    private boolean permitted(Show s) {
        return active(s.host) && Access.PLAY.allowed(s.host) && owns(s.host, s.clip)
                && walls.canProject(s.host, s.wall);
    }

    private void tick() {
        long now = System.nanoTime();
        viewers.values().removeIf(until -> until <= now);
        deadlines.entrySet().removeIf(entry -> {
            if (entry.getValue() > now) return false;
            var upload = uploads.remove(entry.getKey());
            var player = Bukkit.getPlayer(entry.getKey());
            if (player != null && upload != null) result(player, upload.transfer, false, "上传超时");
            return true;
        });
        Show s = show;
        if (s == null || s.frames == null) return;
        int frame = Video.index(s.elapsed(now), s.frames.length, s.loop);
        if (frame < 0 || now - s.created > 600_000_000_000L) { stop(); return; }
        if (frame == s.last && now - s.sent < 1_000_000_000L) return;
        if (!permitted(s)) { stop(); return; }
        s.sent = now;
        s.last = frame;
        if (viewers.isEmpty()) return;
        var data = new Video(Video.FRAME, s.wall, frame, s.frames[frame]).encode();
        var ids = List.copyOf(viewers.keySet());
        int remaining = 256 * 1024;
        for (int i = 0; i < ids.size() && remaining >= data.length; i++) {
            s.cursor %= ids.size();
            var viewer = Bukkit.getPlayer(ids.get(s.cursor++));
            // 观看不要求 use、放映或其他权限。仅向已登录、正在追踪墙贴的模组端发帧。
            if (viewer == null || !walls.inRange(viewer, s.wall)
                    || plugin.settings().requireAuthMe() && !plugin.isAuthenticated(viewer)
                    || walls.visible(viewer, s.wall) == null) continue;
            send(viewer, data);
            s.audience.add(viewer.getUniqueId());
            remaining -= data.length;
        }
    }

    private void stop() {
        var s = show;
        show = null;
        if (s == null) return;
        var packet = Video.signal(Video.STOP, s.wall, 0);
        for (UUID id : s.audience) {
            var player = Bukkit.getPlayer(id);
            if (player != null) send(player, packet);
        }
    }

    void quit(Player player) {
        UUID id = player.getUniqueId();
        viewers.remove(id);
        deadlines.remove(id);
        uploads.remove(id);
        cooldown.remove(id);
        checks.remove(id);
        if (show != null && show.host == player) stop();
        if (show != null) show.audience.remove(id);
    }

    boolean busy() { return !saving.isEmpty() || !deleting.isEmpty() || !uploads.isEmpty(); }

    void close() {
        closed = true;
        timer.cancel();
        stop();
        uploads.clear();
    }

    private static final class Show {
        final Player host;
        final Clip clip;
        final UUID wall;
        final Set<UUID> audience = new HashSet<>();
        final long created = System.nanoTime();
        byte[][] frames;
        long start, sent, offset;
        int last = -1, cursor;
        boolean paused, loop;

        Show(Player host, Clip clip, UUID wall) {
            this.host = host;
            this.clip = clip;
            this.wall = wall;
        }

        long elapsed(long now) { return offset + (paused ? 0 : now - start); }
        void seek(long now) {
            offset = elapsed(now) % (frames.length * (1_000_000_000L / Video.FPS));
            start = now;
        }
    }
}
