package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.common.Video;
import dev.becerritoo.minemories.common.ClipName;
import dev.becerritoo.minemories.common.VideoShelf;
import dev.becerritoo.minemories.common.WideFrame;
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
    private final Map<UUID, Long> probes = new HashMap<>();
    private final Set<UUID> interrupted = new HashSet<>();
    private final Set<UUID> modern = new HashSet<>(), hdViewers = new HashSet<>();
    private final Map<UUID, Integer> ceilings = new HashMap<>();
    private final Set<UUID> buffered = new HashSet<>();
    private final Map<UUID, Gallery> galleries = new HashMap<>();
    private final Set<UUID> pending = new HashSet<>();
    private final Map<UUID, Long> browseAfter = new HashMap<>(), renameAfter = new HashMap<>();
    private final Set<UUID> named = new HashSet<>(), renaming = new HashSet<>();
    private boolean ready, closed, loading;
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
        if (plugin.isEnabled() && player.isOnline()) player.sendPluginMessage(plugin, Protocol.CHANNEL, data);
    }

    void receive(Player player, byte[] packet) {
        UUID who = player.getUniqueId();
        if ((packet[1] == Video.UPLOAD || packet[1] == Video.REPEAT
                || packet[1] >= Video.HD_FIRST && packet[1] <= Video.HD_FRAME) && !uploads.containsKey(who)) return;
        Video part;
        try { part = Video.decode(packet); }
        catch (IllegalArgumentException bad) { return; }
        long now = System.nanoTime();
        switch (part.kind()) {
            case Video.NAMES -> named.add(who);
            case Video.UPLOAD_TITLE -> {
                var upload = uploads.get(who);
                if (upload != null && upload.transfer.equals(part.id()) && !interrupted.contains(who))
                    upload.title = ClipName.decode(part.image());
            }
            case Video.RENAME -> {
                if (active(player)) command(player, new String[]{"video", "rename", part.id().toString(),
                        ClipName.decode(part.image())});
            }
            case Video.SELECT -> {
                var clip = clips.get(part.id());
                if (active(player) && Access.PLAY.allowed(player) && clip != null && who.equals(clip.owner())
                        && !deleting.contains(part.id())) {
                    command(player, new String[]{"video", part.value() == 0 ? "play" : "add", part.id().toString()});
                } else player.sendMessage("§e短片不可用或放映权限已失效。");
            }
            case Video.PROBE -> {
                if (now < probes.getOrDefault(who, Long.MIN_VALUE)) return;
                probes.put(who, now + 200_000_000L);
                send(player, Video.signal(Video.SHARE, part.id(), share(plugin.activeTransfers(), uploads.size())));
            }
            case Video.CANCEL -> {
                var upload = uploads.get(who);
                if (upload != null && upload.transfer.equals(part.id())) forget(who);
            }
            case Video.MISS -> {
                if (show != null && show.wall.equals(part.id())) {
                    Stream stream = show.streams.get(who);
                    if (stream != null) stream.miss();
                }
            }
            case Video.ADAPT -> ceilings.put(who, part.value());
            case Video.WATCH -> modern.add(who);
            case Video.HD_WATCH -> {
                if (plugin.settings().projectionHd()) hdViewers.add(who);
            }
            case Video.SUBSCRIBE -> {
                buffered.add(who);
                viewers.put(who, now + 8_000_000_000L);
            }
            case Video.HELLO -> {
                if (part.id().equals(Video.NONE)) viewers.put(who, now + 8_000_000_000L);
                else if (checks.getOrDefault(who, Long.MIN_VALUE) <= now) {
                    checks.put(who, now + 500_000_000L);
                    boolean allow = active(player) && Access.CAMERA.allowed(player) && Access.RECORD.allowed(player)
                            && plugin.cameras().usingRear(player);
                    if (allow) send(player, Video.signal(Video.CAPABLE, part.id(), 0));
                    if (allow && plugin.settings().projectionHd()) send(player, Video.signal(Video.HD_CAPABLE, part.id(), 0));
                    send(player, Video.signal(Video.ACCESS, part.id(), allow ? 1 : 0));
                }
            }
            case Video.HD_24, Video.HD_60, Video.WIDE_24, Video.WIDE_60, Video.BEGIN, Video.BEGIN_24, Video.BEGIN_60 -> {
                if (cooldown.getOrDefault(who, Long.MIN_VALUE) > now) {
                    send(player, Video.signal(Video.RESULT, part.id(), 0));
                    return;
                }
                cooldown.put(who, now + 3_000_000_000L);
                var format = VideoLibrary.formatOf(part);
                if (format == WideFrame.HD && !plugin.settings().projectionHd()) {
                    result(player, part.id(), false, "本服未开启 720p 放映，请切换至 360p");
                    return;
                }
                var existing = uploads.get(who);
                if (existing != null && interrupted.contains(who) && !existing.matches(part)) {
                    forget(who);
                    existing = null;
                }
                boolean resume = existing != null && interrupted.contains(who) && existing.matches(part)
                        && now < deadlines.get(who);
                if (!active(player) || !Access.videoUpload(player)) {
                    result(player, part.id(), false, "需要录像和上传权限");
                } else if (resume) {
                    interrupted.remove(who);
                    accept(player, existing, now);
                } else if (!ready || uploads.size() + saving.size() >= 2 || saving.contains(who) || uploads.containsKey(who)) {
                    result(player, part.id(), false, "短片库忙，请稍后重试");
                } else if (clips.size() + uploads.size() + saving.size() >= VideoLibrary.TOTAL
                        || clips.values().stream().filter(c -> c.owner().equals(who)).count() >= VideoLibrary.PERSONAL) {
                    result(player, part.id(), false, "短片库已满，请先删除旧片");
                } else {
                    uploads.put(who, new Upload(part.id(), part.value(), Video.rate(part.kind()), format));
                    accept(player, uploads.get(who), now);
                }
            }
            case Video.HD_FIRST, Video.HD_LAST, Video.HD_FRAME, Video.UPLOAD, Video.REPEAT -> {
                var upload = uploads.get(who);
                if (interrupted.contains(who)) return;
                if (!upload.transfer.equals(part.id())) return;
                boolean valid = upload.add(part);
                if (valid && !upload.complete()) {
                    deadlines.put(who, now + 90_000_000_000L);
                    return;
                }
                forget(who);
                if (!valid || !active(player) || !Access.videoUpload(player)) {
                    result(player, upload.transfer, false, "上传中止，请检查帧顺序和权限");
                    return;
                }
                String title = upload.title != null ? upload.title : java.time.LocalDateTime.now()
                        .format(java.time.format.DateTimeFormatter.ofPattern("'短片 'yyyy-MM-dd HH.mm.ss"));
                var clip = new Clip(who, UUID.randomUUID(), new ClipName(title, ClipName.player(player.getName())));
                saving.add(who);
                background(() -> { library.save(clip, upload); return clip; }, stored -> {
                    saving.remove(who);
                    if (stored != null) clips.put(stored.id(), stored);
                    if (player.isOnline()) result(player, upload.transfer, stored != null,
                            stored == null ? "无效画面或短片保存失败" : "短片已保存 · " + describe(stored) + " · " + code(stored)
                                    + " · /minemories video library");
                });
            }
        }
    }

    // 给配套客户端分配持续速率，避免在游戏主线程排队或丢弃已预扣相纸的分片。
    static int share(int photos, int clips) {
        return Math.clamp(2048 / Math.max(1, photos + clips), 64, 1024);
    }

    private void accept(Player player, Upload upload, long now) {
        deadlines.put(player.getUniqueId(), now + 90_000_000_000L);
        upload.discardPartial();
        send(player, Video.signal(Video.OFFSET, upload.transfer, upload.position()));
        send(player, Video.signal(Video.REPEAT_SUPPORTED, upload.transfer, 0));
        if (named.contains(player.getUniqueId())) send(player, Video.signal(Video.NAMES, upload.transfer, 0));
        send(player, Video.signal(Video.READY, upload.transfer, 0));
    }

    private void forget(UUID who) {
        uploads.remove(who);
        deadlines.remove(who);
        interrupted.remove(who);
    }

    private void result(Player player, UUID transfer, boolean success, String message) {
        send(player, Video.signal(Video.RESULT, transfer, success ? 1 : 0));
        player.sendMessage((success ? "§a" : "§c") + message);
    }

    static List<String> actions(org.bukkit.permissions.Permissible player) {
        var result = new ArrayList<String>();
        if (Access.USE.allowed(player) || Access.VIDEO_ADMIN.allowed(player)) result.addAll(List.of("list", "library", "rename", "delete"));
        if (Access.PLAY.allowed(player)) result.addAll(List.of("play", "frame", "pause", "resume", "loop", "stop", "add", "queue", "clear", "gallery", "next", "move", "drop"));
        else if (Access.VIDEO_ADMIN.allowed(player)) result.add("stop");
        return result;
    }

    private boolean owns(Player player, Clip clip) {
        return clip.owner().equals(player.getUniqueId()) || Access.VIDEO_ADMIN.allowed(player);
    }

    private ClipName name(Clip clip) {
        var online = Bukkit.getPlayer(clip.owner());
        return online == null ? clip.label() : new ClipName(clip.label().title(), ClipName.player(online.getName()));
    }

    private String describe(Clip clip) {
        var label = name(clip);
        return "《" + label.title() + "》 · " + label.author();
    }

    private String describe(Gallery.Work work) {
        var clip = clips.get(work.id());
        return work.photo() == null && work.festival() == null && clip != null ? describe(clip) : work.label();
    }

    static UUID resolve(Collection<UUID> ids, String input) {
        String key = input.toLowerCase(Locale.ROOT);
        if (key.length() < 8 || key.length() > 36) return null;
        UUID match = null;
        for (var id : ids) {
            if (!id.toString().startsWith(key)) continue;
            if (match != null) return null;
            match = id;
        }
        return match;
    }

    UUID resolve(String input) { return resolve(clips.keySet(), input); }

    private String code(Clip clip) {
        String id = clip.id().toString();
        String prefix = id.substring(0, 8);
        return resolve(prefix) == null ? id : prefix;
    }

    List<String> ids(Player player) {
        return clips.values().stream().filter(c -> owns(player, c)).map(this::code).sorted().toList();
    }

    void command(Player player, String[] args) {
        if (!ready || !active(player)) { player.sendMessage("§e短片服务暂不可用。"); return; }
        String action = args.length < 2 ? "list" : args[1].toLowerCase(Locale.ROOT);
        var allowed = actions(player);
        if (!allowed.contains(action)) {
            player.sendMessage("§c操作未授权或不存在。可用操作 · " + String.join(" / ", allowed));
            return;
        }
        UUID who = player.getUniqueId();
        if (action.equals("library") && ceilings.containsKey(who)) {
            library(player);
            return;
        }
        if (action.equals("library")) player.sendMessage("§e缩略图需要 dev.64 配套模组，已切换为列表。");
        if (action.equals("library") || action.equals("list")) {
            player.sendMessage("§6短片 · " + String.join(" / ", allowed) + " · 背屏 Y 选片，Shift+Y 上传");
            player.sendMessage("§7/minemories video rename 编号 新片名");
            for (var id : ids(player)) {
                var clip = clips.get(resolve(id));
                player.sendMessage("§f" + describe(clip) + " §7· " + id);
            }
            return;
        }
        if (action.equals("clear")) {
            galleries.remove(who);
            player.sendMessage("§a已清空待展队列，正在进行的展览不变。");
            return;
        }
        var waiting = galleries.get(who);
        if (waiting != null && waiting.checking() && (action.equals("add") || action.equals("gallery") || action.equals("queue"))) {
            player.sendMessage("§e正在核验上一张相纸，请等加入提示后再试。可用 clear 取消。");
            return;
        }
        if (action.equals("move") || action.equals("drop")) {
            boolean move = action.equals("move");
            try {
                if (waiting != null && args.length == (move ? 4 : 3)
                        && (!move || Integer.parseInt(args[3]) > 0)
                        && waiting.arrange(Integer.parseInt(args[2]), move ? Integer.parseInt(args[3]) : 0)) {
                    player.sendMessage("§a已更新待展顺序，当前展览不变。");
                    return;
                }
            } catch (NumberFormatException ignored) { }
            player.sendMessage("§e请用 /minemories video move 原位置 新位置 或 drop 位置，序号从 1 开始。");
            return;
        }
        if (action.equals("queue") || action.equals("gallery")) {
            var gallery = galleries.get(who);
            if (gallery == null || gallery.program().isEmpty()) {
                player.sendMessage("§e主手持自己的相纸输入 /minemories video add，或在 video library 加入录像。");
                return;
            }
            var works = gallery.program();
            if (action.equals("queue"))
                player.sendMessage("§6展厅 · " + String.join(" → ", java.util.stream.IntStream.range(0,works.size())
                        .mapToObj(i -> (i+1)+" · "+describe(works.get(i))).toList()));
            else start(player, works, true);
            return;
        }
        if (action.equals("add") && args.length == 2) {
            addPhoto(player);
            return;
        }
        if (action.equals("play") || action.equals("frame") || action.equals("delete") || action.equals("add") || action.equals("rename")) {
            boolean rename = action.equals("rename");
            if (rename && args.length < 4) { player.sendMessage("§e/minemories video rename 编号 新片名"); return; }
            Clip clip = rename || args.length == 3 ? clips.get(resolve(args[2])) : null;
            if (clip == null || !owns(player, clip) || deleting.contains(clip.id())) {
                player.sendMessage("§e请使用 /minemories video list 中的有效短片编号。");
                return;
            }
            if ((rename || action.equals("delete")) && renaming.contains(clip.id())) {
                player.sendMessage("§e正在保存片名，请稍候。");
                return;
            }
            if (rename) rename(player, clip, String.join(" ", Arrays.copyOfRange(args, 3, args.length)).strip());
            else if (action.equals("delete")) remove(player, clip);
            else if (action.equals("add")) {
                if (!who.equals(clip.owner())) player.sendMessage("§e只能加入自己的作品。");
                else enqueue(player, Gallery.Work.movie(clip.id()));
            } else start(player, List.of(Gallery.Work.movie(clip.id())), false, action.equals("frame"));
            return;
        }
        if (show == null || !(show.host == player || Access.VIDEO_ADMIN.allowed(player))) {
            player.sendMessage("§e没有你能控制的放映。");
            return;
        }
        long now = System.nanoTime();
        switch (action) {
            case "stop" -> { stop(); player.sendMessage("§a放映已停止。"); }
            case "next" -> {
                if (!show.gallery || show.frames == null) player.sendMessage("§e请等待展厅开播。");
                else advance(show);
            }
            case "loop" -> {
                if (show.frames != null) show.seek(now);
                show.loop = !show.loop;
                player.sendMessage(show.loop ? "§a已开启循环。" : "§a本轮结束后停止。");
            }
            case "pause", "resume" -> {
                if (show.frames == null) { player.sendMessage("§e请等待短片加载。"); return; }
                boolean pause = action.equals("pause");
                if (show.paused != pause) {
                    show.seek(now);
                    show.paused = pause;
                }
                player.sendMessage(show.paused ? "§a已暂停。" : "§a已继续。");
            }
        }
    }

    private void rename(Player player, Clip clip, String title) {
        if (!ClipName.valid(title)) { player.sendMessage("§e请输入 1–24 字片名，避免特殊符号。"); return; }
        var who = player.getUniqueId();
        long now = System.nanoTime();
        if (renaming.size() >= 4 || now < renameAfter.getOrDefault(who, Long.MIN_VALUE)) {
            player.sendMessage("§e片库忙，请稍后再试。");
            return;
        }
        var updated = clip.named(new ClipName(title, name(clip).author()));
        renameAfter.put(who, now + 1_000_000_000L);
        renaming.add(clip.id());
        background(() -> { library.rename(updated); return updated; }, saved -> {
            renaming.remove(clip.id());
            if (saved != null) clips.put(saved.id(), saved);
            if (player.isOnline()) player.sendMessage(saved == null ? "§c片名保存失败，原名保留。"
                    : "§a已改名 · " + describe(saved) + " · " + code(saved));
        });
    }

    private void remove(Player player, Clip clip) {
        if (deleting.size() >= 2) { player.sendMessage("§e请等待删除完成。"); return; }
        if (show != null && show.program.contains(Gallery.Work.movie(clip.id()))) stop();
        deleting.add(clip.id());
        background(() -> { library.delete(clip); return clip; }, removed -> {
            deleting.remove(clip.id());
            if (removed != null) {
                clips.remove(clip.id());
                Gallery gallery = galleries.get(clip.owner());
                if (gallery != null) gallery.remove(clip.id());
            }
            if (player.isOnline()) player.sendMessage(removed != null ? "§a已删除放映副本。" : "§c删除失败。");
        });
    }

    private boolean beginBrowse(Player player) {
        UUID who = player.getUniqueId();
        long now = System.nanoTime();
        if (pending.size() >= 4 || now < browseAfter.getOrDefault(who, Long.MIN_VALUE) || !pending.add(who)) {
            player.sendMessage("§e请稍后再试。");
            return false;
        }
        browseAfter.put(who, now + 1_000_000_000L);
        return true;
    }

    private void library(Player player) {
        UUID who = player.getUniqueId();
        var mine = clips.values().stream().filter(c -> who.equals(c.owner()) && !deleting.contains(c.id()))
                .sorted(Comparator.comparing(Clip::id)).limit(VideoShelf.LIMIT).toList();
        if (mine.isEmpty()) { player.sendMessage("§e暂无录像。背屏 Y 选片，Shift+Y 手动上传。"); return; }
        if (!beginBrowse(player)) return;
        background(() -> {
            var entries = new ArrayList<VideoShelf.Entry>();
            for (var clip : mine) {
                try { entries.add(library.preview(clip)); }
                catch (java.io.IOException ignored) { /* 单张损坏的封面不影响其他录像。 */ }
            }
            return entries;
        }, entries -> {
            pending.remove(who);
            if (!active(player) || !actions(player).contains("library")) return;
            if (entries != null) entries.removeIf(e -> !clips.containsKey(e.id()) || deleting.contains(e.id()));
            if (entries == null || entries.isEmpty()) { player.sendMessage("§e封面不可用，请使用 video list。"); return; }
            if (entries.size() < mine.size()) player.sendMessage("§e已略过不可用的录像。");
            entries.replaceAll(entry -> entry.named(name(clips.get(entry.id()))));
            try { send(player, new VideoShelf(entries).packet(Access.PLAY.allowed(player), named.contains(who))); }
            catch (java.io.IOException e) { player.sendMessage("§e目录读取失败。"); }
        });
    }

    private void addPhoto(Player player) {
        if (!Access.VIEW.require(player)) return;
        int map = walls.heldMap(player);
        if (map < 0) { player.sendMessage("§e请在主手拿着自己的单张相纸。"); return; }
        if (!beginBrowse(player)) return;
        var who = player.getUniqueId();
        var name = player.getName();
        var queue = galleries.computeIfAbsent(who, ignored -> new Gallery());
        queue.check(map);
        background(() -> walls.exhibit(map, who, name), photo -> {
            pending.remove(who);
            boolean valid = queue.finish(map);
            if (queue != galleries.get(who) || !active(player)) return;
            if (!valid) {
                player.sendMessage("§e相纸已失效，未加入展厅。");
                return;
            }
            if (!Access.PLAY.require(player) || !Access.VIEW.require(player)) return;
            if (photo == null || walls.heldMap(player) != map) {
                player.sendMessage("§e请保持手持本人拍摄且已登记的单张相纸，旧相纸需要原件。");
                return;
            }
            enqueue(player, Gallery.Work.slide(photo));
        });
    }

    // 在相纸消耗事务提交后同步撤销，覆盖核验中、加载中、暂停和正在播放的场次。
    void invalidatePrint(int map) {
        for (var gallery : galleries.values()) gallery.invalidate(map);
        if (show != null && Gallery.uses(show.program, map)) {
            var host = show.host;
            stop();
            if (host.isOnline()) host.sendMessage("§e展览相纸已失效，放映已停止。");
        }
    }

    private void enqueue(Player player, Gallery.Work work) {
        var gallery = galleries.computeIfAbsent(player.getUniqueId(), ignored -> new Gallery());
        if (gallery.add(work)) player.sendMessage("§a已加入 " + describe(work) + " · " + gallery.program().size()
                + "/" + Gallery.LIMIT + (work.photo() == null ? "" : work.photo().full()
                ? " · 展览将公开完整原画幅，包括相纸裁切外的区域" : " · 旧相纸仅展示裁切范围")
                + "。瞄准墙贴执行 /minemories video gallery 公开展览。");
        else player.sendMessage("§e作品已在队列或已满 8 件。");
    }

    private void start(Player host, List<Gallery.Work> program, boolean gallery) {
        start(host, program, gallery, false);
    }

    boolean available(UUID owner, UUID id) {
        Clip clip = clips.get(id);
        return clip != null && owner.equals(clip.owner()) && !deleting.contains(id);
    }

    void projectCapsule(Player host, CommunityStore.Capsule capsule) {
        if (!Access.CAPSULE.require(host) || !Access.VIEW.require(host)) return;
        if (!available(capsule.owner(), capsule.clip())) { host.sendMessage("§e录像已移除或尚未加载。"); return; }
        start(host, List.of(Gallery.Work.movie(capsule.clip())), false, false, capsule.owner());
    }

    void tour(Player host, List<CommunityStore.Photo> entries) {
        if (entries.isEmpty() || entries.size() > Gallery.LIMIT) { host.sendMessage("§e本页没有可巡展的作品。"); return; }
        start(host, entries.stream().map(Gallery.Work::festival).toList(), true);
    }

    private void start(Player host, List<Gallery.Work> program, boolean gallery, boolean loop) {
        start(host, program, gallery, loop, null);
    }

    private void start(Player host, List<Gallery.Work> program, boolean gallery, boolean loop, UUID capsuleOwner) {
        if (!Access.PLAY.require(host)) return;
        if (show != null || loading) { host.sendMessage("§e已有放映或加载任务，请稍后重试。"); return; }
        if (program.stream().anyMatch(work -> work.photo() != null) && !Access.VIEW.require(host)) return;
        UUID wall = walls.target(host);
        if (wall == null) { host.sendMessage("§e请靠近并瞄准自己张贴的照片正面。"); return; }
        var next = new Show(host, wall, program, 0, gallery, System.nanoTime());
        next.capsuleOwner = capsuleOwner;
        next.loop = loop;
        load(next);
    }

    private void advance(Show current) {
        int index = Gallery.next(current.index, current.program.size(), current.loop);
        stop();
        if (index < 0) { current.host.sendMessage("§a本次展览结束。"); return; }
        var next = new Show(current.host, current.wall, current.program, index, true, current.created);
        next.loop = current.loop;
        load(next);
    }

    private void load(Show next) {
        var host = next.host;
        if (!permitted(next)) { host.sendMessage("§e作品不可用或放映权限已失效。"); return; }
        show = next;
        loading = true;
        var work = next.program.get(next.index);
        var clip = clips.get(work.id());
        var who = host.getUniqueId();
        var name = host.getName();
        boolean hd = plugin.settings().projectionHd();
        background(() -> work.festival() != null ? Gallery.festivalSlide(work.festival(), hd)
                : work.photo() == null ? library.copies(clip, hd) : walls.slide(work.photo(), who, name, hd), copies -> {
            loading = false;
            if (show != next) return;
            if (copies == null || !permitted(next)) {
                stop();
                if (host.isOnline()) host.sendMessage("§c加载失败，请检查作品原片和放映权限。");
                return;
            }
            next.frames = copies.standard().frames();
            next.wide = copies.wide();
            next.hd = copies.hd();
            next.fps = copies.standard().fps();
            next.start = System.nanoTime() + 1_000_000_000L;
            host.sendMessage(next.gallery ? "§a公开展览 " + (next.index + 1) + "/" + next.program.size() + " · "
                    + describe(work) + " · /minemories video next | pause | resume | loop | stop"
                    : (next.loop ? "§a动态相框 · 循环至多 10 分钟 · " : "§a预缓冲 1 秒 · ") + (next.hd != null ? "720p 可用 · " : next.wide != null ? "360p 可用 · " : "180p · ")
                    + next.fps + " FPS · " + describe(work) + " · /minemories video pause | resume | loop | stop");
        });
    }

    private boolean permitted(Show s) {
        if (!active(s.host) || !Access.PLAY.allowed(s.host) || !walls.canProject(s.host, s.wall)) return false;
        var work = s.program.get(s.index);
        if (work.festival() != null) return Access.VIEW.allowed(s.host) && Access.FESTIVAL.allowed(s.host);
        if (s.capsuleOwner != null) return Access.CAPSULE.allowed(s.host) && Access.VIEW.allowed(s.host)
                && available(s.capsuleOwner, work.id());
        if (work.photo() != null) return Access.VIEW.allowed(s.host);
        var clip = clips.get(work.id());
        return clip != null && !deleting.contains(work.id()) && (s.gallery
                ? clip.owner().equals(s.host.getUniqueId()) : owns(s.host, clip));
    }

    private void tick() {
        long now = System.nanoTime();
        viewers.values().removeIf(until -> until <= now);
        deadlines.entrySet().removeIf(entry -> {
            if (entry.getValue() > now) return false;
            interrupted.remove(entry.getKey());
            var upload = uploads.remove(entry.getKey());
            var player = Bukkit.getPlayer(entry.getKey());
            if (player != null && upload != null) result(player, upload.transfer, false, "上传超时");
            return true;
        });
        Show s = show;
        if (s == null || s.frames == null) return;
        long elapsed = s.elapsed(now);
        int slot = Video.slot(elapsed, s.fps);
        if (now - s.created >= 600_000_000_000L || !permitted(s)) {
            stop();
            return;
        }
        if (slot >= s.frames.length && (s.gallery || !s.loop)) {
            if (s.gallery) advance(s);
            else stop();
            return;
        }
        s.streams.keySet().retainAll(viewers.keySet());
        var targets = new ArrayList<Target>();
        for (UUID id : viewers.keySet()) {
            var viewer = Bukkit.getPlayer(id);
            var stream = s.streams.computeIfAbsent(id, ignored -> new Stream());
            if (viewer == null || !walls.inRange(viewer, s.wall)) {
                s.streams.remove(id);
                continue;
            }
            // 登录、追踪和遮挡按观众检查，观看不要求摄影权限。
            if (now >= stream.verify) {
                if (plugin.settings().requireAuthMe() && !plugin.isAuthenticated(viewer)
                        || walls.visible(viewer, s.wall) == null) {
                    s.streams.remove(id);
                    continue;
                }
                stream.verify = now + 200_000_000L;
            }
            stream.modern = modern.contains(id);
            stream.adapt(ceilings.get(id), hdViewers.contains(id) && plugin.settings().projectionHd());
            targets.add(new Target(stream, buffered.contains(id), packet -> send(viewer, packet)));
        }
        // 观众离开或遮挡后立即撤下动态画面，再进入时重新取当前时钟。
        s.audience.removeIf(id -> {
            if (s.streams.containsKey(id)) return false;
            var player = Bukkit.getPlayer(id);
            if (player != null) send(player, Video.signal(Video.STOP, s.wall, 0));
            return true;
        });
        s.audience.addAll(s.streams.keySet());
        var clock = new Video.Clock(s.fps, s.frames.length, elapsed, s.paused, !s.gallery && s.loop);
        s.broadcast.tick(s.wall, s.frames, s.wide, s.hd, clock, now, targets);
    }

    String status() {
        var s = show;
        if (s == null) return "无放映";
        String activity = s.gallery ? "展厅 " + (s.index + 1) + "/" + s.program.size() + " · " : "";
        if (s.frames == null) return activity + "作品加载中";
        long hd = s.streams.values().stream().filter(stream -> stream.height == 720).count();
        long wide = s.streams.values().stream().filter(stream -> stream.height == 360).count();
        long low = s.streams.values().stream().filter(stream -> stream.height == 180).count();
        return activity + (s.program.get(s.index).photo() == null && s.program.get(s.index).festival() == null ? s.fps + " FPS" : "照片") + " · 观众 " + s.audience.size() + " · 最近下发 720p " + hd + " / 360p " + wide
                + " / 180p " + low + " · 上刻发送 " + s.broadcast.sent
                + " 帧 / " + s.broadcast.bytes + " B · 本场预算受限 " + s.broadcast.limited + " 刻";
    }

    record Target(Stream stream, boolean buffered, Consumer<byte[]> send) {}

    /** 与 Paper 解耦的实际发包路径。先校时，再每轮每人一帧，预算不足时下一刻从首个未获帧者开始。 */
    static final class Broadcast {
        static final int BUDGET = 256 * 1024;
        private int cursor, lastSlot = -1;
        private long reduceUntil = Long.MIN_VALUE;
        int sent, bytes, limited;

        void tick(UUID wall, byte[][] frames, Video.Clock clock, long now, List<Target> targets) {
            tick(wall, frames, null, clock, now, targets);
        }

        void tick(UUID wall, byte[][] frames, byte[][] wide, Video.Clock clock, long now, List<Target> targets) {
            tick(wall, frames, wide, null, clock, now, targets);
        }

        private byte[][] measured;
        private int hdPeak;

        void tick(UUID wall, byte[][] frames, byte[][] wide, byte[][] hd, Video.Clock clock, long now, List<Target> targets) {
            bytes = sent = 0;
            int count = targets.size();
            int slot = Video.slot(clock.position(), clock.fps());
            int advanced = lastSlot < 0 ? 0 : Math.clamp(slot - lastSlot, 0, 6);
            lastSlot = slot;
            if (count == 0) return;
            cursor %= count;
            int end = bufferEnd(slot, frames.length, clock.fps(), clock.loop());
            byte[] sync = null;
            for (int i = 0; i < count; i++) {
                int index = (cursor + i) % count;
                Target target = targets.get(index);
                if (!target.buffered) continue;
                Stream stream = target.stream;
                stream.next = Math.max(slot, stream.next);
                if (now < stream.sync) continue;
                if (sync == null) sync = clock.encode(wall);
                if (bytes + sync.length > BUDGET) {
                    limited++;
                    cursor = index;
                    return;
                }
                target.send.accept(sync);
                bytes += sync.length;
                stream.sync = now + 500_000_000L;
            }

            var batch = new FrameBatch(wall, frames);
            var large = wide == null ? null : new FrameBatch(wall, wide, Video.WIDE_FRAME);
            boolean economy = count > 8 || now < reduceUntil;
            // 按最大片段估算每刻的完整帧开销。先降到 360p，避免在大帧之间反复切换纹理。
            if (hd != null && measured != hd) {
                measured = hd;
                hdPeak = 0;
                for (byte[] frame : hd) hdPeak = Math.max(hdPeak, frame.length + 40);
            }
            int cadence = Math.ceilDiv(clock.fps(), 20);
            boolean allowHd = !economy && hd != null;
            if (allowHd) {
                int peak = 0;
                for (var viewer : targets)
                    peak += viewer.buffered && viewer.stream.hd ? hdPeak : Video.BYTES + 20;
                allowHd = peak * cadence + count * 30 <= BUDGET;
            }
            var packets = allowHd ? new HashMap<Integer, byte[][]>() : null;
            byte[] legacy = null;
            // 12 TPS 时每刻已消耗 5 帧。常规轮次之后仅给浅缓冲的现代端补余量，
            // 避免中途加入者每刻只能多攒 1 帧。总字节上限、已有观众的优先级保持不变。
            boolean catchUp = advanced >= 5 && clock.fps() == 60 && !economy && !clock.paused();
            int reserve = catchUp ? 13 : 12;
            for (int round = 0; round < (catchUp ? 8 : 6); round++) {
                int before = sent;
                for (int i = 0; i < count; i++) {
                    int index = (cursor + i) % count;
                    Target target = targets.get(index);
                    Stream stream = target.stream;
                    byte[] data;
                    byte[] prefix = null;
                    int height = 180;
                    if (target.buffered) {
                        if (stream.next >= end) continue;
                        int frame = stream.next % frames.length;
                        boolean preferHd = allowHd && stream.hd;
                        if (round >= 6 && (!stream.modern || stream.next >= slot + reserve)) continue;
                        if (preferHd && stream.next >= slot + reserve) continue;
                        boolean preferWide = stream.modern && stream.ceiling >= 360 && !economy && large != null;
                        height = preferHd ? 720 : preferWide ? 360 : 180;
                        int source = stream.reference(preferHd ? hd : preferWide ? wide : frames, frame, height);
                        if (source == frame) {
                            data = Video.signal(Video.CACHED, wall, frame);
                        } else if (source >= 0) {
                            data = Video.copy(wall, frame, source);
                        } else if (preferHd) {
                            byte[][] parts = packets.computeIfAbsent(frame, n -> Video.hdPackets(wall, n, hd[n]));
                            if (parts.length == 2) prefix = parts[0];
                            data = parts[parts.length - 1];
                        } else {
                            data = preferWide ? large.frame(frame) : batch.frame(frame);
                        }
                    } else {
                        if (round > 0 || clock.position() < 0 || now < stream.sync) continue;
                        int frame = slot % frames.length;
                        if (legacy == null) legacy = new Video(Video.FRAME, wall, frame % 240, frames[frame]).encode();
                        data = legacy;
                    }
                    int size = data.length + (prefix == null ? 0 : prefix.length);
                    if (bytes + size > BUDGET) {
                        // 已发完本刻正常帧时，推迟预取即可。检查整个帧后再发送首片。
                        cursor = index;
                        // 低 TPS 下每刻推进的帧更多，预缓冲耗尽后才需要降档。
                        if (round >= cadence && (round >= advanced || stream.next >= slot + advanced)) return;
                        reduceUntil = now + 2_000_000_000L;
                        limited++;
                        return;
                    }
                    if (prefix != null) target.send.accept(prefix);
                    target.send.accept(data);
                    bytes += size;
                    sent++;
                    stream.height = height;
                    if (target.buffered) {
                        if (stream.modern) {
                            int delivered = stream.next % frames.length;
                            stream.cached.set(delivered);
                            stream.high.set(delivered, stream.height == 360);
                            stream.full.set(delivered, stream.height == 720);
                        }
                        boolean skip = stream.modern && economy && clock.fps() == 60 && !clock.paused();
                        // 循环降档后若跳过仍有高清缓存的帧，旧画面会和 180p 交替显示。
                        int adjacent = (stream.next + 1) % frames.length;
                        stream.next += skip && !stream.high.get(adjacent) && !stream.full.get(adjacent) ? 2 : 1;
                    }
                    else stream.sync = now + (clock.paused() ? 1_000_000_000L : 125_000_000L);
                }
                if (before == sent) break;
            }
            cursor = (cursor + 1) % count;
        }
    }

    static final class FrameBatch {
        private final UUID wall;
        private final byte[][] source;
        private final Map<Integer, byte[]> packets = new HashMap<>();

        private final int kind;

        FrameBatch(UUID wall, byte[][] source) { this(wall, source, Video.BUFFER); }

        FrameBatch(UUID wall, byte[][] source, int kind) {
            this.kind = kind;
            this.wall = wall;
            this.source = source;
        }

        byte[] frame(int index) {
            return packets.computeIfAbsent(index, n -> new Video(kind, wall, n, source[n]).encode());
        }
    }

    static int bufferEnd(int slot, int count, int fps, boolean loop) {
        int end = slot + Math.min(count, fps / 2 + 1);
        return loop ? end : Math.min(count, end);
    }

    static final class Stream {
        boolean modern, hd, references;
        int ceiling = 720;

        void adapt(Integer limit, boolean canHd) {
            references = limit != null;
            ceiling = references ? limit : 720;
            hd = modern && canHd && ceiling == 720;
        }

        void miss() {
            cached.clear();
            high.clear();
            full.clear();
            next = 0;
            sync = Long.MIN_VALUE;
        }

        private boolean has(int frame, int height) {
            return cached.get(frame) && high.get(frame) == (height == 360) && full.get(frame) == (height == 720);
        }

        int reference(byte[][] track, int frame, int height) {
            if (!modern) return -1;
            if (has(frame, height)) return frame;
            if (references) {
                for (int i = frame - 1; i >= Math.max(0, frame - 12); i--)
                    if (track[i] == track[frame] && has(i, height)) return i;
            }
            return -1;
        }

        final BitSet cached = new BitSet(), high = new BitSet(), full = new BitSet();
        long sync = Long.MIN_VALUE, verify = Long.MIN_VALUE;
        int next, height;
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
        buffered.remove(id);
        modern.remove(id);
        hdViewers.remove(id);
        ceilings.remove(id);
        named.remove(id);
        galleries.remove(id);
        browseAfter.remove(id);
        renameAfter.remove(id);
        probes.remove(id);
        if (uploads.containsKey(id) && interrupted.add(id)) {
            deadlines.put(id, System.nanoTime() + 90_000_000_000L);
        }
        cooldown.remove(id);
        checks.remove(id);
        if (show != null && show.host == player) stop();
        if (show != null) { show.audience.remove(id); show.streams.remove(id); }
    }

    boolean busy() { return loading || !renaming.isEmpty() || !pending.isEmpty() || !saving.isEmpty() || !deleting.isEmpty() || !uploads.isEmpty(); }

    void close() {
        closed = true;
        timer.cancel();
        stop();
        uploads.clear();
    }

    private static final class Show {
        final Player host;
        final List<Gallery.Work> program;
        final int index;
        final boolean gallery;
        final UUID wall;
        final Set<UUID> audience = new HashSet<>();
        final long created;
        byte[][] frames, wide, hd;
        final Map<UUID, Stream> streams = new HashMap<>();
        long start, offset;
        final Broadcast broadcast = new Broadcast();
        int fps;
        boolean paused, loop;
        UUID capsuleOwner;

        Show(Player host, UUID wall, List<Gallery.Work> program, int index, boolean gallery, long created) {
            this.host = host;
            this.wall = wall;
            this.program = program;
            this.index = index;
            this.gallery = gallery;
            this.created = created;
        }

        long elapsed(long now) { return offset + (paused ? 0 : now - start); }
        void seek(long now) {
            offset = elapsed(now);
            if (!gallery && loop && offset > 0) offset = Math.ceilDiv(offset * fps % (frames.length * 1_000_000_000L), fps);
            streams.clear();
            start = now;
        }
    }
}
