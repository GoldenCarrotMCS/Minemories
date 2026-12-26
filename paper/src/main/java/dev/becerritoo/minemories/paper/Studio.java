package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.CaptureSettings;
import dev.becerritoo.minemories.common.Optics;
import dev.becerritoo.minemories.paper.CameraItems.Gear;
import net.momirealms.craftengine.bukkit.api.CraftEngineFurniture;
import net.momirealms.craftengine.bukkit.api.event.FurnitureInteractEvent;
import net.momirealms.craftengine.bukkit.entity.furniture.BukkitFurniture;
import net.momirealms.craftengine.core.entity.player.InteractionHand;
import net.momirealms.craftengine.core.world.WorldPosition;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.HashMap;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntConsumer;
import java.util.function.Predicate;

import static dev.becerritoo.minemories.paper.CameraPanel.icon;

/** 原版容器只展示副本；所有点击在下一 tick 重新检查服务、玩家、设备和原槽位。 */
final class Studio implements Listener {
    private final MinemoriesPlugin plugin;
    private final CameraService cameras;
    private final CameraStore store;
    private final NamespacedKey albumKey, negativeKey;
    private final Map<UUID, UUID> pairs = new HashMap<>();

    Studio(MinemoriesPlugin plugin, CameraService cameras, CameraStore store) {
        this.plugin = plugin;
        this.cameras = cameras;
        this.store = store;
        albumKey = new NamespacedKey(plugin, "album_id");
        negativeKey = new NamespacedKey(plugin, "negative_id");
    }

    static final class Menu implements InventoryHolder {
        final Inventory inventory;
        final Map<Integer, Runnable> actions = new HashMap<>();
        boolean pending;

        final Access permission;
        Menu(int size, String title) { this(Access.USE, size, title); }

        Menu(Access permission, int size, String title) {
            this.permission = permission;
            inventory = Bukkit.createInventory(this, size, "§8" + title);
        }

        void button(int slot, ItemStack display, Runnable action) {
            inventory.setItem(slot, display);
            actions.put(slot, action);
        }

        @Override public Inventory getInventory() { return inventory; }
    }

    @EventHandler
    public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        event.setCancelled(true);
        if (menu.pending || !(event.getWhoClicked() instanceof Player player) || !isButtonClick(event)) return;
        Runnable action = menu.actions.get(event.getRawSlot());
        if (action == null) return;
        menu.pending = true;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (plugin.cameras() != cameras || !player.isOnline()
                    || player.getOpenInventory().getTopInventory().getHolder() != menu) return;
            player.closeInventory();
            if (!cameras.allowPanel(player) || !menu.permission.require(player)) return;
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.3f);
            try {
                action.run();
            } catch (IllegalStateException ex) {
                plugin.getLogger().warning("摄影操作失败：" + ex.getMessage());
                player.sendMessage("§c摄影服务暂时无法完成操作，请稍后重试。");
            }
        });
    }

    /** 原版容器在基岩互通下可能产生非 LEFT/RIGHT 的触屏点击，槽位才是可靠输入。 */
    private static boolean isButtonClick(InventoryClickEvent event) {
        int slot = event.getRawSlot();
        return slot >= 0 && slot < event.getView().getTopInventory().getSize() && !event.isShiftClick();
    }

    @EventHandler
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu) event.setCancelled(true);
    }

    void home(Player player) {
        if (!cameras.allowPanel(player)) return;
        var items = cameras.items();
        Menu menu = new Menu(27, "摄影中心");
        menu.button(2, icon(Material.SPYGLASS, "查看照片", "持单张照片，模组可全屏缩放"), () -> cameras.viewer.view(player, false));
        menu.button(4, icon(Material.MAP, "分区放大", "无需模组 · 选择母图局部"), () -> cameras.viewer.view(player, true));
        menu.button(6, icon(Material.PAINTING, "墙贴尺寸", "无需展示框 · 潜行右键实墙", "空手潜行右键取回"),
                () -> cameras.wall.configure(player, new String[]{"size"}));
        menu.button(10, icon(items.camera(), "相机面板", "主手持相机，选择胶卷与拍摄参数"), () -> cameras.openPanel(player));
        menu.button(12, icon(items.album(), "摄影相册", "主手持相册，收藏或取出照片"), () -> album(player));
        menu.button(14, icon(items.darkroom(), "暗房指南", "放置暗房工作台后，与设备交互", "冲洗底片或将照片放大为壁画"),
                () -> player.sendMessage("§7在暗房工作台选择底片，消耗 1 张普通纸冲洗。放大照片需消耗原片与 4、9 或 16 张普通纸。"));
        menu.button(16, icon(items.remote(), "无线快门", "先与已放置的三脚架配对", "携带快门，主手持相机，仅在游戏内交付"), () -> shutter(player));
        menu.button(18, icon(Material.EMERALD, "每周主题", "完成环境主题拍摄领取奖励", "查看进度与领取绿宝石"),
                () -> cameras.challenges.open(player));
        menu.button(26, icon(Material.WRITABLE_BOOK, "摄影委托", "每日取景与专业技法，可分别领取", "完成后领取金锭报酬"),
                () -> cameras.commissions.open(player));
        menu.button(24, icon(items.gear(Gear.DRIVE), "摄影工作室", "布光、多帧快门与好友邀请"), () -> workshop(player));
        menu.button(20, icon(items.focusDial(), "拍摄档案", "主手持照片，查看快门参数与原片编号"), () -> details(player));
        menu.button(22, icon(Material.INK_SAC, "照片题赠", "主手持单张照片，消耗 1 个普通墨囊"),
                () -> player.sendMessage("§7输入 /minemories note <留言> 为照片题赠。签名后无法更改，请先确认内容。"));
        player.openInventory(menu.inventory);
    }

    void details(Player player) {
        if (!Access.VIEW.require(player)) return;
        if (!cameras.allowPanel(player)) return;
        details(player, player.getInventory().getItemInMainHand());
    }

    private void details(Player player, ItemStack item) {
        if (!Access.VIEW.require(player)) return;
        var print = cameras.print(item).orElse(null);
        if (print == null) {
            player.sendMessage("§e请主手持一张已登记的照片。");
            return;
        }
        var data = store.archive(print.photoId()).orElse(null);
        Menu menu = new Menu(Access.VIEW, 27, "拍摄档案 · " + print.photoId().toString().substring(0, 8));
        menu.inventory.setItem(4, item.clone());
        menu.inventory.setItem(10, icon(Material.NAME_TAG, "作品编号", print.photoId().toString(), "地图 #" + print.mapId()));
        if (data == null) {
            menu.inventory.setItem(13, icon(Material.PAPER, "此照片没有快门记录"));
        } else {
            var info = data.info();
            var p = info.profile();
            String time = java.time.Instant.ofEpochMilli(info.captured()).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
            String type = print.gridSize() > 1 ? "壁画拼块" : print.mapId() == data.originalMap() ? "原片" : "加印";
            menu.inventory.setItem(12, icon(Material.CLOCK, "摄影 · " + info.author(), time, info.environment(),
                    type + " · 原片 #" + data.originalMap()));
            menu.inventory.setItem(14, icon(cameras.items().camera(), "快门参数", p.optics().summary(),
                    p.settings().focusLabel() + " · 测光：" + p.settings().meter().label, p.exposure() + " · " + p.settings().kelvin() + " K"));
            menu.inventory.setItem(16, icon(cameras.items().film(p.stock()), p.stock().label(), "滤镜 · " + p.lens().title,
                    "快门记录不包含拍后调整"));
            var lens = p.optics();
            var range = lens.depthRange(p.settings().meters());
            boolean tracking = p.settings().focus() == CaptureSettings.Focus.AFC;
            menu.inventory.setItem(20, icon(Material.SPYGLASS, "景深参考 · 服务器测距",
                    "超焦距约 " + meters(range.hyperfocal()),
                    tracking ? "AF-C 随画面跟焦" : "对焦距离 " + meters(p.settings().meters()),
                    tracking ? "未记录最终焦平面" : "清晰范围约 " + meters(range.near()) + " – " + meters(range.far())));
            menu.inventory.setItem(24, icon(Material.FEATHER, "手持拍摄参考",
                    "安全快门约 1/" + lens.handHeldSpeed() + " s",
                    lens.mode() == Optics.Mode.AUTO ? "AUTO 免手震模拟"
                            : lens.denominator() < lens.handHeldSpeed() ? "慢于参考值，建议固定机位" : "已达到手持参考速度",
                    "要凝固运动主体，可尝试更快的快门"));
        }
        menu.button(22, icon(Material.ARROW, "返回摄影中心"), () -> home(player));
        player.openInventory(menu.inventory);
    }

    private static String meters(double value) {
        return Double.isFinite(value) ? String.format(java.util.Locale.ROOT, "%.2f m", value) : "∞";
    }

    private void select(Player player, Access permission, String title, Predicate<ItemStack> filter, IntConsumer choice) {
        if (!permission.require(player)) return;
        Menu menu = new Menu(permission, 45, title);
        ItemStack[] storage = player.getInventory().getStorageContents();
        int index = 0;
        for (int i = 0; i < storage.length; i++) {
            if (storage[i] == null || storage[i].getAmount() != 1 || !filter.test(storage[i])) continue;
            int slot = i;
            ItemStack expected = storage[i].clone();
            menu.button(index++, expected.clone(), () -> {
                if (expected.equals(player.getInventory().getItem(slot))) choice.accept(slot);
                else player.sendMessage("§e背包内容已变更，请重新选择。");
            });
        }
        if (index == 0) menu.inventory.setItem(13, icon(Material.BARRIER, "背包内没有符合条件的单件物品"));
        menu.button(40, icon(Material.ARROW, "返回摄影中心"), () -> home(player));
        player.openInventory(menu.inventory);
    }

    void selectRoll(Player player, CameraStore.CameraRecord camera) {
        if (!Access.FILM.require(player)) return;
        select(player, Access.FILM, "装卷 · 选择胶卷", cameras::isRoll, slot -> cameras.loadFromSlot(player, camera, slot));
    }

    private static UUID id(ItemStack item, NamespacedKey key) {
        if (item == null || !item.hasItemMeta()) return null;
        String value = item.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.STRING);
        if (value == null) return null;
        try { return UUID.fromString(value); }
        catch (IllegalArgumentException ignored) { return null; }
    }

    @EventHandler
    public void useAlbum(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || (event.getAction() != Action.RIGHT_CLICK_AIR
                && event.getAction() != Action.RIGHT_CLICK_BLOCK) || !CameraItems.matches(event.getItem(), cameras.items().album())) return;
        event.setCancelled(true);
        album(event.getPlayer());
    }

    private boolean holds(Player player, UUID album) {
        ItemStack held = player.getInventory().getItemInMainHand();
        boolean valid = held.getAmount() == 1 && CameraItems.matches(held, cameras.items().album())
                && album.equals(id(held, albumKey));
        if (!valid) player.sendMessage("§e相册已更换，请重新打开。");
        return valid;
    }

    void album(Player player) { album(player, 0); }

    private void album(Player player, int section) {
        if (!Access.ALBUM.require(player)) return;
        if (!cameras.allowPanel(player)) return;
        ItemStack held = player.getInventory().getItemInMainHand();
        if (held.getAmount() != 1 || !CameraItems.matches(held, cameras.items().album())) {
            player.sendMessage("§e请主手持一本摄影相册。");
            return;
        }
        if (id(held, albumKey) == null) {
            held.editMeta(meta -> meta.getPersistentDataContainer().set(albumKey, PersistentDataType.STRING, UUID.randomUUID().toString()));
            player.getInventory().setItemInMainHand(held);
        }
        UUID album = id(held, albumKey);
        List<CameraStore.Page> pages = store.pages(album);
        Menu menu = new Menu(Access.ALBUM, 27, "摄影相册 · " + (section + 1) + "/3 · 已收藏 " + pages.size() + "/27");
        menu.inventory.setItem(4, icon(Material.BOOK, "单击空位收藏，单击照片取出", "相册可转赠，持有者可以取出照片"));
        String[] sections = {"好友合照", "旅行记录", "服务器纪念"};
        for (int step : List.of(-1, 1)) {
            int next = Math.floorMod(section + step, 3);
            menu.button(22 + step * 4, icon(Material.ARROW, (step < 0 ? "上一页 · " : "下一页 · ") + sections[next]), () -> {
                if (holds(player, album)) album(player, next);
            });
        }
        for (int i = section * 9; i < section * 9 + 9; i++) {
            int page = i;
            menu.button(i % 9 + 9, icon(Material.PAPER, sections[i / 9] + " · " + (i % 9 + 1), "选择一张照片收藏"), () -> {
                if (!holds(player, album)) return;
                select(player, Access.ALBUM, "收藏 · " + sections[page / 9], this::original, slot -> {
                    if (!holds(player, album)) return;
                    ItemStack item = player.getInventory().getItem(slot);
                    var print = cameras.print(item).orElse(null);
                    if (print == null || item.getAmount() != 1 || print.gridSize() != 1 || !store.insertPage(album, new CameraStore.Page(page, print.mapId(), item.serializeAsBytes()))) {
                        player.sendMessage("§e此页已占用，或照片已被收藏。请重新打开相册。");
                        return;
                    }
                    player.getInventory().setItem(slot, null);
                    album(player, section);
                });
            });
        }
        for (var page : pages) {
            if (page.slot() / 9 != section) continue;
            ItemStack photo = ItemStack.deserializeBytes(page.item());
            menu.button(9 + page.slot() % 9, photo.clone(), () -> {
                if (!holds(player, album)) return;
                int free = player.getInventory().firstEmpty();
                if (free < 0) {
                    player.sendMessage("§e请先在背包中腾出一个空位。");
                    return;
                }
                if (store.removePage(album, page)) player.getInventory().setItem(free, photo);
                else player.sendMessage("§e该页已变更，请重新选择。");
                album(player, section);
            });
        }
        menu.button(22, icon(Material.ARROW, "返回摄影中心"), () -> home(player));
        player.playSound(player.getLocation(), Sound.ITEM_BOOK_PAGE_TURN, 0.6f, 1.0f);
        player.openInventory(menu.inventory);
    }

    private boolean original(ItemStack item) {
        return cameras.print(item).filter(print -> print.gridSize() == 1).isPresent();
    }

    ItemStack negative(CameraStore.Negative film, CameraStore.ShotInfo info) {
        ItemStack item = icon(cameras.items().negative(), "待冲洗底片 · " + film.stock().title,
                "§f" + film.caption(), "§7摄影：" + film.author(), "§7在暗房工作台使用 1 张普通纸冲洗");
        item.editMeta(meta -> meta.getPersistentDataContainer().set(negativeKey, PersistentDataType.STRING, film.id().toString()));
        store.saveNegative(film, info);
        return item;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void interact(FurnitureInteractEvent event) {
        if (event.hand() != InteractionHand.MAIN_HAND) return;
        BukkitFurniture furniture = event.furniture();
        String type = furniture.id().toString();
        if (!type.equals("minemories:tripod") && !type.equals("minemories:studio_darkroom")
                && lamp(type) == null && !type.equals("minemories:studio_wall")) return;
        event.setCancelled(true);
        Player player = event.player();
        if (!cameras.allowPanel(player) || !near(player, furniture)) return;
        if (type.equals("minemories:tripod")) tripod(player, furniture);
        else if (lamp(type) != null) lighting(player, furniture, lamp(type));
        else if (type.equals("minemories:studio_wall")) wall(player, furniture);
        else darkroom(player, furniture);
    }

    private boolean near(Player player, BukkitFurniture device) {
        if (device.isValid() && device.location().getWorld() == player.getWorld()
                && device.location().distanceSquared(player.getLocation()) <= 36) return true;
        player.sendMessage("§e设备不可用或距离过远，请重新靠近设备。");
        return false;
    }

    private void darkroom(Player player, BukkitFurniture device) {
        Menu menu = new Menu(27, "暗房 · 冲洗与放大");
        menu.button(10, icon(cameras.items().negative(), "冲洗底片", "消耗所选底片与 1 张普通纸"), () -> {
            if (near(player, device)) select(player, Access.DEVELOP, "冲洗 · 选择底片",
                    item -> CameraItems.matches(item, cameras.items().negative()) && id(item, negativeKey) != null,
                    slot -> process(player, device, slot, 1));
        });
        for (int size : List.of(2, 3, 4)) {
            menu.button(11 + size, icon(Material.ITEM_FRAME, "放大 · " + size + " × " + size,
                    "消耗所选照片与 " + size * size + " 张普通纸", "原片不退还，建议先加印"), () -> {
                if (near(player, device)) select(player, Access.ENLARGE, "放大 · 选择将被消耗的照片", this::original, slot -> {
                    ItemStack source = player.getInventory().getItem(slot).clone();
                    Menu confirm = new Menu(Access.ENLARGE, 27, "确认放大 · " + size + " × " + size);
                    confirm.inventory.setItem(13, source.clone());
                    confirm.button(11, icon(Material.RED_DYE, "取消"), () -> {
                        if (near(player, device)) darkroom(player, device);
                    });
                    confirm.button(15, icon(Material.LIME_DYE, "确认消耗原片", "同时消耗 " + size * size + " 张普通纸"), () -> {
                        if (source.equals(player.getInventory().getItem(slot))) process(player, device, slot, size);
                        else player.sendMessage("§e所选照片已变更，请重新选择。");
                    });
                    player.openInventory(confirm.inventory);
                });
            });
        }
        player.openInventory(menu.inventory);
    }

    private void process(Player player, BukkitFurniture device, int slot, int size) {
        if (!(size == 1 ? Access.DEVELOP : Access.ENLARGE).require(player)) return;
        if (!near(player, device)) return;
        var inv = player.getInventory();
        ItemStack source = inv.getItem(slot);
        int cost = size * size;
        Map<Integer, ItemStack> changes = new HashMap<>();
        ItemStack[] storage = inv.getStorageContents();
        for (int i = 0; i < storage.length && cost > 0; i++) {
            ItemStack paper = storage[i];
            if (paper == null || paper.getType() != Material.PAPER || paper.hasItemMeta()) continue;
            int used = Math.min(cost, paper.getAmount());
            cost -= used;
            ItemStack rest = paper.clone();
            rest.setAmount(paper.getAmount() - used);
            changes.put(i, rest.getAmount() == 0 ? null : rest);
        }
        if (cost != 0) {
            player.sendMessage("§e普通纸不足，还需要 " + cost + " 张。");
            return;
        }
        if (size == 1) {
            UUID key = id(source, negativeKey);
            var film = key == null ? null : store.negative(key).orElse(null);
            if (film == null) {
                player.sendMessage("§e底片不存在或已冲洗。");
                return;
            }
            ItemStack photo = cameras.createPrint(player.getWorld(), key, film.pixels(), film.author(), film.caption(), true, null);
            inv.setItem(slot, photo);
            changes.forEach(inv::setItem);
            player.playSound(player.getLocation(), Sound.BLOCK_BREWING_STAND_BREW, 0.6f, 1.1f);
            player.sendMessage("§a冲洗完成。照片已放回底片原位，正在显影。");
        } else {
            cameras.enlarge(player, source, size, () -> {
                inv.setItem(slot, null);
                changes.forEach(inv::setItem);
            });
        }
    }

    private final Map<UUID, Integer> flash = new HashMap<>();
    private final Map<UUID, Long> recharge = new HashMap<>();
    private final GroupInvitations invitations = new GroupInvitations();
    private final Map<UUID, Long> lastInvite = new HashMap<>();

    void workshop(Player player) {
        if (!Access.STUDIO.require(player)) return;
        if (!cameras.allowPanel(player)) return;
        var items = cameras.items();
        UUID id = player.getUniqueId();
        int power = flash.getOrDefault(id, 0);
        Menu menu = new Menu(Access.STUDIO, 36, "工作室快门");
        menu.inventory.setItem(4, icon(items.gear(Gear.BACK), "服务端成像 · 不自动发布",
                "沿当前视线拍摄，请保持手持相机", "12 格内的棚灯自动参与布光 · 闪光仅首帧", "手持拍摄可拍到路人，合影请用三脚架"));
        for (StudioMode mode : StudioMode.values()) {
            String hint = switch (mode) {
                case SINGLE -> "使用棚灯和机顶闪光灯";
                case BURST -> "逐张曝光与交付 · 中途换机即停止";
                case LONG -> "约 1 秒采样 · 稳住视角捕捉运动轨迹";
                case DOUBLE -> "间隔约 2 秒 · 第二次曝光前可重新构图";
                case HDR -> "−2 / 0 / +2 EV · 请保持画面稳定";
            };
            menu.button(11 + mode.ordinal(), icon(items.gear(Gear.DRIVE), mode.label, hint,
                    mode.frames + " 帧 · 消耗 " + mode.prints() + " 张 · 输出 " + mode.prints() + " 张相纸或底片"),
                    () -> cameras.fireStudio(player, mode, power));
        }
        long wait = recharge.getOrDefault(id, 0L) - System.currentTimeMillis();
        menu.button(19, icon(items.gear(Gear.FLASH), "机顶闪光 · " + (power == 0 ? "关闭" : power + "/4"),
                "点击循环：关闭 / ¼ / ½ / 全功率", wait > 0 ? "回电中 · " + (wait + 999) / 1000 + " s" : "已就绪 · 携带闪光灯使用"), () -> {
            flash.put(id, switch (power) { case 0 -> 1; case 1 -> 2; case 2 -> 4; default -> 0; });
            workshop(player);
        });
        menu.button(21, icon(items.tripod(), "邀请附近好友", "仅限下一次三脚架合影 · 60 秒内有效"), () -> invite(player));
        menu.button(23, icon(Material.WRITABLE_BOOK, "合影邀请 · 确认或撤回", "仅固定机位过滤未同意的玩家"), () -> respond(player));
        menu.button(25, icon(items.remote(), "无线合影", "需已配对的三脚架 · 只收录已同意好友"), () -> shutter(player));
        menu.button(31, icon(items.camera(), "返回机背 · 十秒合影"), () -> cameras.openPanel(player));
        player.openInventory(menu.inventory);
    }

    boolean flashReady(Player player, int power) {
        return power == 0 || (cameras.items().carries(player, cameras.items().gear(Gear.FLASH))
                && recharge.getOrDefault(player.getUniqueId(), 0L) <= System.currentTimeMillis());
    }

    private static boolean nearby(Player host, Player guest) {
        return host != null && guest != null && host != guest && host.isOnline() && guest.isOnline()
                && guest.getWorld() == host.getWorld() && guest.getLocation().distanceSquared(host.getLocation()) <= 144
                && host.canSee(guest) && guest.canSee(host) && !guest.isInvisible()
                && guest.getGameMode() != org.bukkit.GameMode.SPECTATOR;
    }

    private void invite(Player host) {
        if (!Access.STUDIO.require(host)) return;
        Menu menu = new Menu(Access.STUDIO, 54, "三脚架合影 · 选择 12 格内的好友");
        int slot = 0;
        for (Player guest : host.getWorld().getPlayers()) {
            if (slot == 54 || !nearby(host, guest)) continue;
            menu.button(slot++, icon(Material.PLAYER_HEAD, guest.getName(), "邀请参与下一次固定机位合影"), () -> {
                if (!nearby(host, guest)) return;
                long now = System.currentTimeMillis();
                if (lastInvite.getOrDefault(host.getUniqueId(), 0L) + 2000 > now
                        || !invitations.invite(host.getUniqueId(), guest.getUniqueId(), now)) {
                    host.sendMessage("§e对方已有邀请或操作过快，请稍后再试。");
                    return;
                }
                lastInvite.put(host.getUniqueId(), now);
                host.sendMessage("§a已邀请 " + guest.getName() + "，请等待确认。");
                guest.sendMessage("§6" + host.getName() + " 邀请你合影。60 秒内使用 /minemories consent 同意或拒绝，默认不入镜。");
            });
        }
        if (slot == 0) menu.inventory.setItem(22, icon(Material.PAPER, "附近暂无可邀请的玩家"));
        host.openInventory(menu.inventory);
    }

    void respond(Player guest) {
        if (!cameras.allowPanel(guest)) return;
        UUID id = guest.getUniqueId();
        var invitation = invitations.current(id, System.currentTimeMillis());
        if (invitation == null) {
            guest.sendMessage("§7没有有效的合影邀请。");
            return;
        }
        var host = Bukkit.getPlayer(invitation.host());
        if (host == null) return;
        Menu menu = new Menu(27, "合影确认 · " + host.getName());
        menu.inventory.setItem(13, icon(Material.PAPER, "仅下一次固定机位合影", "作品交给摄影师，可转赠或公开展示",
                "不会自动发布到 Discord", "不限制普通拍照和游戏截图"));
        menu.button(11, icon(Material.RED_DYE, invitation.accepted() ? "撤回同意" : "拒绝"), () -> {
            if (invitations.decline(id, invitation)) {
                guest.sendMessage("§7已退出本次合影。");
                host.sendMessage("§7" + guest.getName() + " 已退出合影。");
            } else guest.sendMessage("§e邀请已失效或合影已曝光。");
        });
        if (!invitation.accepted()) menu.button(15, icon(Material.LIME_DYE, "同意入镜一次"), () -> {
            if (!nearby(host, guest) || !invitations.accept(id, invitation, System.currentTimeMillis())) {
                guest.sendMessage("§e邀请已失效或距离过远。");
                return;
            }
            guest.sendMessage("§a已同意。曝光前可用 /minemories consent 撤回。");
            host.sendMessage("§a" + guest.getName() + " 已同意合影。");
        });
        guest.openInventory(menu.inventory);
    }

    Set<UUID> consumeGuests(Player host) {
        Set<UUID> guests = invitations.consume(host.getUniqueId(), System.currentTimeMillis());
        guests.removeIf(id -> !nearby(host, Bukkit.getPlayer(id)));
        return guests;
    }

    private static Gear lamp(String id) {
        return switch (id) {
            case "minemories:studio_softbox" -> Gear.SOFT;
            case "minemories:studio_spot" -> Gear.SPOT;
            case "minemories:studio_reflector" -> Gear.REFLECT;
            default -> null;
        };
    }

    private static ServerSceneRenderer.Light light(Location origin, double cone, double power) {
        var dir = origin.getDirection();
        return new ServerSceneRenderer.Light(new ServerSceneRenderer.Vec(origin.getX(), origin.getY(), origin.getZ()),
                new ServerSceneRenderer.Vec(dir.getX(), dir.getY(), dir.getZ()), cone, power);
    }

    List<ServerSceneRenderer.Light> lights(Player player, Location anchor, int power) {
        Location eye = anchor == null ? player.getEyeLocation() : anchor;
        var result = new java.util.ArrayList<ServerSceneRenderer.Light>();
        if (power > 0) {
            result.add(light(eye, 0.1, power * 0.85));
            recharge.put(player.getUniqueId(), System.currentTimeMillis() + power * 1000L);
        }
        for (var entity : eye.getWorld().getNearbyEntities(eye, 12, 12, 12)) {
            if (result.size() >= 12) break;
            var device = CraftEngineFurniture.getLoadedFurnitureByMetaEntity(entity);
            if (device == null || !device.isValid() || device.isMoving()) continue;
            Gear gear = lamp(device.id().toString());
            if (gear == null || device.location().distanceSquared(eye) > 144) continue;
            var origin = device.location().clone().add(0, 1.25, 0);
            if (gear == Gear.SPOT) result.add(light(origin, 0.91, 2.4));
            else if (gear == Gear.SOFT) result.add(light(origin, -0.3, 0.95));
            else result.add(light(origin, 0, 0.65 * origin.getBlock().getLightLevel() / 15.0));
        }
        return List.copyOf(result);
    }

    private void lighting(Player player, BukkitFurniture device, Gear gear) {
        if (!Access.STUDIO.require(player)) return;
        Menu menu = new Menu(Access.STUDIO, 27, "摄影棚 · 调整布光");
        menu.button(10, icon(Material.ARROW, "向左转 15°"), () -> rotate(player, device, -15));
        menu.button(16, icon(Material.ARROW, "向右转 15°"), () -> rotate(player, device, 15));
        menu.button(13, icon(cameras.items().gear(gear), "方向 · " + Math.round(device.location().getYaw()) + "°",
                "工作室快门与三脚架自动使用 12 格内灯具", "反光板随环境光变化 · 点击进入工作室"), () -> workshop(player));
        player.openInventory(menu.inventory);
    }

    /** 墙贴与旧展示框共用只读目录。 */
    private void wall(Player player, BukkitFurniture device) {
        if (!Access.VIEW.require(player)) return;
        Menu menu = new Menu(Access.VIEW, 54, "作品墙 · 展览目录");
        int slot = 0;
        for (var entity : device.location().getWorld().getNearbyEntities(device.location(), 5, 5, 5)) {
            if (slot >= 45) break;
            var displayed = cameras.wall.displayed(entity);
            if (displayed == null || !player.canSee(entity) || !player.hasLineOfSight(entity) || !original(displayed)) continue;
            var item = displayed.clone();
            menu.button(slot++, item.clone(), () -> {
                if (near(player, device) && entity.isValid() && player.canSee(entity) && player.hasLineOfSight(entity)
                        && item.equals(cameras.wall.displayed(entity))) details(player, item);
            });
        }
        menu.inventory.setItem(49, icon(Material.PAINTING, "展出作品 · " + slot,
                "收录展台周围 5 格内的墙贴与展示框", "点击查看档案 · 空手潜行右键墙贴取回"));
        player.openInventory(menu.inventory);
    }

    private void tripod(Player player, BukkitFurniture device) {
        if (!Access.REMOTE.require(player)) return;
        Menu menu = new Menu(Access.REMOTE, 27, "三脚架 · 调整机位");
        menu.button(10, icon(Material.ARROW, "向左转 15°"), () -> rotate(player, device, -15));
        menu.button(16, icon(Material.ARROW, "向右转 15°"), () -> rotate(player, device, 15));
        menu.button(13, icon(cameras.items().remote(), "配对无线快门", "当前朝向：" + Math.round(device.location().getYaw()) + "°",
                "主手持相机，在 12 格内使用快门", "仅在游戏内交付，不发布至 Discord"), () -> {
            if (!near(player, device)) return;
            if (!cameras.items().carries(player, cameras.items().remote())) {
                player.sendMessage("§e请先将无线快门放入背包。");
                return;
            }
            pairs.put(player.getUniqueId(), device.bukkitEntity().getUniqueId());
            player.sendMessage("§a已配对。请主手持相机，使用面板中的无线快门或 /minemories shutter 拍摄。");
        });
        player.openInventory(menu.inventory);
    }

    private void rotate(Player player, BukkitFurniture device, int degrees) {
        if (!near(player, device)) return;
        WorldPosition pos = device.position();
        var target = new WorldPosition(pos.world, pos.x, pos.y, pos.z, pos.xRot, Location.normalizeYaw(pos.yRot + degrees));
        device.moveTo(target).whenComplete((moved, error) -> {
            if (!plugin.isEnabled()) return;
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!player.isOnline() || plugin.cameras() != cameras) return;
                if (error != null || !Boolean.TRUE.equals(moved)) player.sendMessage("§e未能旋转设备，请重新操作。");
                else player.sendActionBar(net.kyori.adventure.text.Component.text("设备方向：" + Math.round(target.yRot) + "°"));
            });
        });
    }

    private Location anchor(Player player, UUID stand) {
        if (stand == null || !stand.equals(pairs.get(player.getUniqueId()))
                || !cameras.items().carries(player, cameras.items().remote())) return null;
        var entity = player.getWorld().getEntity(stand);
        if (entity == null || !entity.isValid()) return null;
        BukkitFurniture tripod = CraftEngineFurniture.getLoadedFurnitureByMetaEntity(entity);
        if (tripod == null || !tripod.isValid() || tripod.isMoving() || !"minemories:tripod".equals(tripod.id().toString())) return null;
        Location origin = tripod.location().clone().add(0, 1.25, 0);
        origin.setPitch(0);
        return origin;
    }

    boolean validRemote(Player player, UUID stand, Location expected) {
        return expected.equals(anchor(player, stand));
    }

    void shutter(Player player) {
        if (!Access.REMOTE.require(player)) return;
        if (!cameras.allowPanel(player)) return;
        UUID stand = pairs.get(player.getUniqueId());
        Location origin = anchor(player, stand);
        if (origin == null) player.sendMessage("§e请携带无线快门，靠近已放置的三脚架并完成配对。");
        else cameras.fireRemote(player, stand, origin);
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        pairs.remove(id);
        flash.remove(id);
        recharge.entrySet().removeIf(entry -> entry.getValue() <= System.currentTimeMillis());
        lastInvite.remove(id);
        invitations.quit(id);
    }

    void close() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu) player.closeInventory();
        }
        HandlerList.unregisterAll(this);
        pairs.clear();
    }
}
