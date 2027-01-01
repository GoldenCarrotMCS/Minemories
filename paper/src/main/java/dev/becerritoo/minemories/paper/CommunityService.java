package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.MapPaletteCodec;
import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.paper.CommunityStore.Author;
import dev.becerritoo.minemories.paper.CommunityStore.Photo;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.permissions.Permissible;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** 数据库串行执行。权限、可见性、书本交付和放映会话由主线程处理。 */
final class CommunityService {
    private final MinemoriesPlugin plugin;
    private final CameraService cameras;
    private final CommunityStore store;
    private final ExecutorService io = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("Minemories-community").factory());
    private final Set<UUID> pending = new HashSet<>();
    private final Map<UUID, Long> cooldown = new HashMap<>();
    private volatile boolean closed;

    CommunityService(MinemoriesPlugin plugin, CameraService cameras, CameraStore db) {
        this.plugin = plugin;
        this.cameras = cameras;
        store = new CommunityStore(db, Clock.systemUTC());
    }

    static List<String> actions(Access access, Permissible player) {
        if (!access.allowed(player) || !Access.VIEW.allowed(player)) return List.of();
        var actions = new ArrayList<String>();
        switch (access) {
            case PRESS -> {
                actions.addAll(List.of("submit", "list", "read", "print", "view"));
                if (Access.EDITOR.allowed(player)) actions.addAll(List.of("pending", "review", "publish", "reject"));
            }
            case CAPSULE -> {
                actions.addAll(List.of("seal", "list", "open"));
                if (Access.PLAY.allowed(player)) actions.add("project");
            }
            case FESTIVAL -> {
                actions.addAll(List.of("enter", "list", "view", "vote", "results"));
                if (Access.PLAY.allowed(player)) actions.add("tour");
            }
            default -> { }
        }
        return actions;
    }

    void command(Player player, Access access, String[] args) {
        if (!cameras.allowPanel(player) || !Access.VIEW.require(player)) return;
        var action = args.length < 2 ? "" : args[1].toLowerCase(Locale.ROOT);
        var allowed = actions(access, player);
        if (!allowed.contains(action)) {
            player.sendMessage("§6/minemories " + args[0] + " §f" + String.join(" / ", allowed));
            switch (access) {
                case PRESS -> {
                    player.sendMessage("§7主手持本人相纸 submit 配文 · read 或 print 期号 · view 稿号 · 印制消耗一本普通书");
                    if (allowed.contains("publish")) player.sendMessage("§7pending 待审 · review 或 reject 稿号 · publish 稿号…（每期 1–4 篇）");
                }
                case CAPSULE -> player.sendMessage("§7seal 年-月-日 在线玩家 [本人录像编号] · 照片请持本人相纸 · UTC 到期后 open 编号，录像可授权收件人公开放映");
                case FESTIVAL -> player.sendMessage("§6" + theme() + " §7· 周一至四持本人相纸 enter，周五至日 list、view 编号、vote 编号。下周署名并可公开巡展。");
                default -> { }
            }
            return;
        }
        var author = new Author(player.getUniqueId(), player.getName());
        UUID id = author.id();
        if (pending.size() >= 16 || pending.contains(id) || System.nanoTime() < cooldown.getOrDefault(id, Long.MIN_VALUE)) {
            player.sendMessage("§e正在处理，请稍后再试。"); return;
        }
        int map = cameras.wall.heldMap(player);
        try {
            switch (access) {
                case PRESS -> press(player, author, action, args, map);
                case CAPSULE -> capsule(player, author, action, args, map);
                case FESTIVAL -> festival(player, author, action, args, map);
                default -> { }
            }
        } catch (DateTimeParseException e) {
            player.sendMessage("§e请填写有效的 UTC 日期，例如 " + store.today().plusDays(7));
        } catch (IllegalArgumentException e) {
            player.sendMessage("§e请检查编号、页码或录像编号。/minemories " + args[0] + " 查看用法。");
        }
    }

    private void press(Player player, Author author, String action, String[] args, int map) {
        switch (action) {
            case "submit" -> {
                if (args.length < 3) { player.sendMessage("§e/minemories press submit 配文（同意署名刊登）"); return; }
                String caption = String.join(" ", Arrays.copyOfRange(args, 2, args.length));
                run(player, Access.PRESS, action, () -> store.submit(author, map, caption),
                        id -> player.sendMessage("§a已投稿 #" + id + "，等待编辑审核。"));
            }
            case "pending", "list" -> {
                int page = page(args);
                if (action.equals("pending")) run(player, Access.PRESS, action, () -> store.pending(page),
                        photos -> listing(player, "待审稿 · review 稿号", page, describe(photos)));
                else run(player, Access.PRESS, action, () -> store.issues(page),
                        lines -> listing(player, "摄影报 · read 期号", page, lines));
            }
            case "review", "view" -> {
                int id = number(args);
                run(player, Access.PRESS, action, () -> store.article(id, action.equals("review")), photo -> view(player, photo));
            }
            case "publish" -> {
                var ids = Arrays.stream(args).skip(2).map(Integer::parseInt).toList();
                run(player, Access.PRESS, action, () -> store.publish(ids),
                        issue -> player.sendMessage("§a已发行摄影报 · /minemories press read " + issue));
            }
            case "reject" -> {
                int id = number(args);
                run(player, Access.PRESS, action, () -> { store.reject(id); return id; },
                        rejected -> player.sendMessage("§a已退稿 #" + rejected));
            }
            case "read", "print" -> {
                int issue = number(args);
                run(player, Access.PRESS, action, () -> store.issue(issue),
                        photos -> newspaper(player, issue, photos, action.equals("print")));
            }
        }
    }

    private void capsule(Player player, Author author, String action, String[] args, int map) {
        switch (action) {
            case "list" -> {
                int page = page(args);
                run(player, Access.CAPSULE, action, () -> store.inbox(author.id(), page),
                        lines -> listing(player, "收件箱 · UTC · open 编号", page, lines));
            }
            case "seal" -> {
                if (args.length != 4 && args.length != 5) {
                    player.sendMessage("§e/minemories capsule seal " + store.today().plusDays(7) + " 在线玩家 [录像编号]"); return;
                }
                var date = LocalDate.parse(args[2]);
                var target = Bukkit.getPlayerExact(args[3]);
                if (target == null || !player.canSee(target) || !Access.CAPSULE.allowed(target) || !Access.VIEW.allowed(target)) {
                    player.sendMessage("§e收件人不可用，可填自己或在线好友。"); return;
                }
                var recipient = target.getUniqueId();
                UUID clip = args.length == 5 && plugin.projections != null ? plugin.projections.resolve(args[4]) : null;
                if (args.length == 5 && (clip == null || !plugin.projections.available(author.id(), clip))) {
                    player.sendMessage("§e只能封存自己已上传的录像，使用 video list 查看编号。"); return;
                }
                run(player, Access.CAPSULE, action, () -> store.seal(author, map, clip, recipient, date), id -> {
                    player.sendMessage("§a已封存 #" + id + " · " + date + " UTC" + (clip == null ? "" : " · 删除原录像会失效"));
                    if (target.isOnline() && target != player && Access.CAPSULE.allowed(target))
                        target.sendMessage("§6收到时光胶囊 · /minemories capsule list");
                });
            }
            case "open", "project" -> {
                int id = number(args);
                run(player, Access.CAPSULE, action, () -> store.open(author.id(), id), box -> {
                    if (box.clip() == null) {
                        if (action.equals("project")) player.sendMessage("§e照片胶囊请使用 open 编号私下查看。");
                        else view(player, new Photo(id, box.sender(), "时光胶囊 · " + box.date(), box.pixels()));
                    } else if (plugin.projections == null || !plugin.projections.available(box.owner(), box.clip())) {
                        player.sendMessage("§e原录像已删除或尚未加载。");
                    } else if (action.equals("project")) plugin.projections.projectCapsule(player, box);
                    else player.sendMessage("§a来自 " + box.sender() + " 的录像已解封。" + (Access.PLAY.allowed(player)
                            ? "瞄准自己的墙贴公开放映 · /minemories capsule project " + id : "放映需要 minemories.video.play 权限。"));
                });
            }
        }
    }

    private String theme() {
        var round = store.round();
        return round.theme() + " · " + round.monday() + " UTC · " + (round.voting() ? "匿名投票" : "征稿中");
    }

    private void festival(Player player, Author author, String action, String[] args, int map) {
        switch (action) {
            case "enter" -> {
                if (args.length != 2) throw new IllegalArgumentException();
                run(player, Access.FESTIVAL, action, () -> store.enter(author, map),
                        id -> player.sendMessage("§a已参加「" + theme() + "」 · #" + id + " · 下周署名公布"));
            }
            case "vote" -> {
                int id = number(args);
                run(player, Access.FESTIVAL, action, () -> { store.vote(author.id(), id); return id; },
                        voted -> player.sendMessage("§a已投给 #" + voted));
            }
            case "view" -> {
                int id = number(args);
                run(player, Access.FESTIVAL, action, () -> store.entry(id), photo -> view(player, photo));
            }
            case "list", "results", "tour" -> {
                int page = page(args);
                if (action.equals("list")) run(player, Access.FESTIVAL, action, () -> store.ballot(page),
                        photos -> listing(player, theme() + " · view 编号", page, describe(photos)));
                else run(player, Access.FESTIVAL, action, () -> store.winners(page, action.equals("tour")), photos -> {
                    if (action.equals("tour")) {
                        if (plugin.projections != null) plugin.projections.tour(player, photos);
                        else player.sendMessage("§e放映服务尚未就绪。");
                    } else listing(player, "上周 · " + store.round().previous().theme(), page, describe(photos));
                });
            }
        }
    }

    private static int number(String[] args) {
        if (args.length != 3 || Integer.parseInt(args[2]) <= 0) throw new IllegalArgumentException();
        return Integer.parseInt(args[2]);
    }
    private static int page(String[] args) { return args.length == 2 ? 1 : number(args); }
    private static List<String> describe(List<Photo> photos) {
        return photos.stream().map(photo -> "#" + photo.number() + " · " + photo.byline() + " " + photo.caption()).toList();
    }
    private static void listing(Player player, String title, int page, List<String> lines) {
        player.sendMessage("§6" + title + " · 第 " + page + " 页" + (lines.isEmpty() ? " · 暂无记录" : ""));
        for (var line : lines) player.sendMessage("§f" + line);
        if (lines.size() == CommunityStore.PAGE) player.sendMessage("§7在命令末尾填写页码 " + (page + 1) + " 可查看下一页。");
    }

    private static Component thumbnail(Photo photo) {
        if (!MapPaletteCodec.valid(photo.pixels())) throw new IllegalArgumentException("画面损坏");
        var image = Component.text();
        for (int y = 0; y < 10; y++) {
            for (int x = 0; x < 11; x++) {
                int rgb = MapPaletteCodec.rgb(photo.pixels()[(7 + y * 11) * 128 + 8 + x * 11]);
                image.append(Component.text("█", TextColor.color(rgb & 0xffffff)));
            }
            image.append(Component.newline());
        }
        return image.build();
    }

    private void view(Player player, Photo photo) {
        if (!MapPaletteCodec.valid(photo.pixels())) { player.sendMessage("§e画面已损坏。"); return; }
        player.sendMessage("§6#" + photo.number() + " · " + photo.byline() + " " + photo.caption());
        if (player.getListeningPluginChannels().contains(Protocol.CHANNEL)) {
            // 临时图用负数编号，避免误命中手持相纸真彩缓存或泄露原地图号。
            player.sendPluginMessage(plugin, Protocol.CHANNEL, Protocol.photoStrip(-1, photo.pixels(), 0));
        } else if (!cameras.viewer.community(player, photo.pixels())) {
            player.openBook(Book.book(Component.text("摄影作品"), Component.text(photo.byline()), List.of(thumbnail(photo))));
            player.sendMessage("§7主手持一张已填充地图再查看，可临时显示完整相纸 20 秒。");
        }
    }

    private static void newspaper(Player player, int issue, List<Photo> photos, boolean print) {
        if (photos.isEmpty()) { player.sendMessage("§e没有这一期报纸。"); return; }
        var pages = new ArrayList<Component>();
        for (var photo : photos) {
            String command = "/minemories press view " + photo.number();
            pages.add(thumbnail(photo).append(Component.text("查看 #" + photo.number(), TextColor.color(0x135589))
                    .clickEvent(ClickEvent.runCommand(command))));
            pages.add(Component.text("摄影报 · " + issue + "\n" + photo.byline() + "\n\n" + photo.caption()));
        }
        var title = Component.text("摄影报 第" + issue + "期");
        var editor = Component.text("摄影报社");
        if (!print) { player.openBook(Book.book(title, editor, pages)); return; }
        var inventory = player.getInventory();
        var held = inventory.getItemInMainHand();
        if (!held.isSimilar(new ItemStack(Material.BOOK)) || (held.getAmount() > 1 && inventory.firstEmpty() < 0)) {
            player.sendMessage("§e主手请持普通书，并留出背包空间。每份消耗一本。"); return;
        }
        var item = new ItemStack(Material.WRITTEN_BOOK);
        var meta = (BookMeta) item.getItemMeta();
        meta.title(title);
        meta.author(editor);
        meta.addPages(pages.toArray(Component[]::new));
        meta.setGeneration(BookMeta.Generation.TATTERED);
        if (!item.setItemMeta(meta)) { player.sendMessage("§e无法印制本期。"); return; }
        if (held.getAmount() == 1) inventory.setItemInMainHand(item);
        else {
            int free = inventory.firstEmpty();
            held.setAmount(held.getAmount() - 1);
            inventory.setItem(free, item);
        }
        player.sendMessage("§a已印制第 " + issue + " 期摄影报。");
    }

    private <T> void run(Player player, Access access, String action, Callable<T> work, Consumer<T> done) {
        var id = player.getUniqueId();
        pending.add(id);
        cooldown.put(id, System.nanoTime() + 1_000_000_000L);
        io.execute(() -> {
            Runnable delivery;
            try {
                T value = work.call();
                delivery = () -> done.accept(value);
            } catch (IllegalArgumentException e) {
                delivery = () -> player.sendMessage("§e" + e.getMessage());
            } catch (Exception e) {
                plugin.getLogger().warning("摄影社区操作失败 · " + e.getMessage());
                delivery = () -> player.sendMessage("§c摄影社区暂不可用，请稍后重试。");
            }
            var result = delivery;
            if (!closed && plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> {
                pending.remove(id);
                if (!closed && player.isOnline() && cameras.allowPanel(player) && actions(access, player).contains(action))
                    result.run();
            });
        });
    }

    boolean busy() { return !pending.isEmpty(); }
    void quit(UUID id) { cooldown.remove(id); }
    void close() { closed = true; io.shutdownNow(); }
}
