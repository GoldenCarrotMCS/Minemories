package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.CameraBody;
import dev.becerritoo.minemories.common.CaptureSettings;
import dev.becerritoo.minemories.common.CaptureSettings.Focus;
import dev.becerritoo.minemories.common.CaptureSettings.Meter;
import dev.becerritoo.minemories.common.FilmStock;
import dev.becerritoo.minemories.common.LensSpec;
import dev.becerritoo.minemories.common.Optics;
import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.common.Protocol.RearHint;
import dev.becerritoo.minemories.common.Protocol.Scene;
import dev.becerritoo.minemories.common.PhotoProfile;
import dev.becerritoo.minemories.common.PhotoProfile.Lens;
import dev.becerritoo.minemories.paper.CameraItems.Gear;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 不托管玩家装备。面板内只有展示副本，开拍时重新检查背包和相机。 */
final class CameraPanel implements Listener {
    enum Action { SHOOT, GROUP }
    private final MinemoriesPlugin plugin;
    private final Map<UUID, Dials[]> banks = new HashMap<>();
    private final Map<UUID, Dials> settings = new HashMap<>();

    CameraPanel(MinemoriesPlugin plugin) { this.plugin = plugin; }

    private static final List<Integer> FOCALS = java.util.Arrays.stream(LensSpec.values()).map(lens -> lens.mm).toList();
    private static final List<Integer> RANGES = List.of(2, 3, 5, 10, 20, 50, 100, 200, 0);

    static final class Dials {
        Scene scene = Scene.AUTO;
        Dials copy() {
            var out=new Dials();
            out.scene=scene; out.kelvin=kelvin; out.range=range; out.focus=focus; out.meter=meter;
            out.ev=ev; out.warmth=warmth; out.grain=grain; out.delay=delay; out.iso=iso;
            out.aperture=aperture; out.shutter=shutter; out.mm=mm; out.vignette=vignette;
            out.mode=mode; out.filter=filter;
            return out;
        }

        void preset(int step) {
            // 场景只改曝光、测光、白平衡和对焦；镜头、个人风格与定时保持不变。
            var choices = Scene.values();
            do {
                scene = choices[Math.floorMod(scene.ordinal() + step, choices.length)];
            } while (scene == Scene.CUSTOM);
            aperture = 2; shutter = 2; iso = 0; ev = 0; kelvin = 5500;
            focus = Focus.AFC; meter = Meter.OFF; mode = Optics.Mode.AUTO;
            switch (scene) {
                case LANDSCAPE -> { mode = Optics.Mode.A; aperture = 5; iso = 1; meter = Meter.MATRIX; }
                case PORTRAIT -> { mode = Optics.Mode.A; aperture = 0; meter = Meter.CENTER; kelvin = 6000; }
                case ACTION -> { mode = Optics.Mode.S; shutter = 5; iso = 2; meter = Meter.CENTER; }
                case NIGHT -> { mode = Optics.Mode.S; shutter = 0; meter = Meter.MATRIX; ev = -1; kelvin = 4000; }
                default -> { }
            }
        }

        int kelvin = 5500, range = 50; // 分米，0 为无穷远

        void turnRange(int step) {
            var spec = LensSpec.forMm(mm);
            focus = Focus.MF;
            int first = RANGES.indexOf(spec.nearDm);
            int index = RANGES.indexOf(spec.focusDm(range));
            range = RANGES.get(first + Math.floorMod(index - first + step, RANGES.size() - first));
        }

        Focus focus = Focus.AFC;
        Meter meter = Meter.OFF;
        int ev, warmth, grain, delay, iso;
        int aperture = 2, shutter = 2, mm = 35;
        boolean vignette;
        Optics.Mode mode = Optics.Mode.AUTO;
        Lens filter = Lens.CLEAR;

        boolean turnLens(int step, java.util.function.IntPredicate carries) {
            int previous = mm;
            do {
                mm = FOCALS.get(Math.floorMod(FOCALS.indexOf(mm) + step, FOCALS.size()));
            } while (mm != 35 && !carries.test(mm));
            return mm != previous;
        }

        boolean turnFilter(int step, java.util.function.Predicate<Lens> carries) {
            Lens previous = filter;
            var choices = Lens.values();
            do {
                filter = choices[Math.floorMod(filter.ordinal() + step, choices.length)];
            } while (filter != Lens.CLEAR && !carries.test(filter));
            return filter != previous;
        }
    }

    private static final class Panel implements InventoryHolder {
        final Inventory menu = Bukkit.createInventory(this, 45, "§3相机控制 §8/ 拍摄设置");
        final CameraStore.CameraRecord camera;
        final CameraItems items;
        final FilmStock stock;
        final Integer rearSession;
        boolean pending;

        Panel(CameraStore.CameraRecord camera, CameraItems items, FilmStock stock, Integer rearSession) {
            this.rearSession = rearSession;
            this.stock = stock;
            this.camera = camera;
            this.items = items;
        }
        @Override public Inventory getInventory() { return menu; }
    }

    private Dials dials(Player player) {
        return settings.computeIfAbsent(player.getUniqueId(), ignored -> new Dials());
    }

    PhotoProfile profile(Player player, CameraItems items, FilmStock stock) {
        Dials d = dials(player);
        if (d.mm != 35 && !items.carries(player, items.lensFor(d.mm))) d.mm = 35;
        d.range = LensSpec.forMm(d.mm).focusDm(d.range);
        if (d.filter != Lens.CLEAR && !items.carries(player, items.lenses().get(d.filter))) d.filter = Lens.CLEAR;
        Lens hand = items.lens(player.getInventory().getItemInOffHand());
        return new PhotoProfile(hand == Lens.CLEAR ? d.filter : hand, d.ev, d.warmth, d.grain, d.vignette,
                stock.dial(d.mm, d.mode, d.aperture, d.shutter, d.iso), stock,
                new CaptureSettings(d.meter, d.kelvin, d.focus, d.focus == Focus.MF ? d.range : 0));
    }

    Protocol.DialState state(Player player) {
        Dials d = dials(player);
        return new Protocol.DialState(d.scene, d.delay);
    }

    int delay(Player player) { return dials(player).delay; }

    // 菜单使用无签名模板，避免将实体相机的登记数据复制到图标上。
    private static ItemStack cameraIcon(CameraItems items, CameraStore.CameraRecord camera) {
        var icon = (CameraStore.WORN.equals(camera.state()) ? items.broken() : items.camera()).clone();
        icon.editMeta(meta -> CameraService.applyAppearance(meta, camera));
        return icon;
    }

    void open(Player player, CameraItems items, CameraStore.CameraRecord camera, int exposures, FilmStock stock, Integer rearSession) {
        Panel panel = new Panel(camera, items, stock, rearSession);
        int light = player.getEyeLocation().getBlock().getLightLevel();
        var bodyIcon = cameraIcon(items, camera);
        panel.menu.setItem(2, icon(bodyIcon, "机身 · " + camera.body().model().title,
                "可拍 " + exposures + " 张 · 耐久 " + (camera.maxDamage() - camera.damage()),
                plugin.settings().bodyResources() ? camera.body().summary() : "机身消耗关闭",
                "点击查看存储卡与维护机身"));
        panel.menu.setItem(4, icon(items.gear(Gear.BACK), "器材管理", "单击切换，设置保留至离线", "镜头与滤镜只需随身携带"));
        panel.menu.setItem(6, icon(Material.DAYLIGHT_DETECTOR, "环境亮度 · " + light + "/15",
                light < 6 ? "弱光 · 尝试 +1 EV" : light > 13 ? "强光 · 尝试 -0.5 EV" : "柔光 · 尝试 0 EV"));
        panel.menu.setItem(7, icon(Material.MAP, "数码拍摄 · " + exposures + " 张可用",
                "模组端拍后回放，可保存本地或打印", "点机身可充电或更换存储卡"));
        panel.menu.setItem(38, icon(items.remote(), "无线快门", "触发已配对的三脚架 · 仅游戏内交付", "合影前请在工作室邀请好友"));
        panel.menu.setItem(39, icon(Material.REDSTONE, "重置参数"));
        panel.menu.setItem(40, icon(Material.LIME_DYE, "返回取景"));
        panel.menu.setItem(41, icon(items.gear(Gear.DRIVE), "工作室快门", "布光、连拍、合成与合影邀请 · 仅游戏内"));
        panel.menu.setItem(42, icon(bodyIcon, "快门", "沿当前视线拍摄", "倒计时开始后请松开潜行", plugin.settings().serverRendererPublish() ? "普通代拍可能同步至 Discord" : "普通代拍不自动发布"));
        panel.menu.setItem(44, icon(items.tripod(), "好友合影 · 10 秒", "携带三脚架，固定此刻的视角", "工作室邀请 · 仅已同意的好友可入镜", "松开潜行，走到镜头前，保持手持相机", "仅游戏内交付，不发布至 Discord"));
        draw(player, panel);
        player.openInventory(panel.menu);
    }

    void body(Player player, CameraService owner, CameraItems items, CameraStore.CameraRecord camera,
              List<CameraStore.Entry> entries, Integer rearSession) {
        var body = camera.body();
        var menu = new Studio.Menu(Access.BODY, 27, body.model().title + " · 机身");
        var enabled = plugin.settings().bodyResources();
        menu.inventory.setItem(4, icon(cameraIcon(items, camera), body.summary(),
                enabled ? "满电可拍 " + body.model().battery + " 张 · 余电 " + body.charge() + " 张" : "服主已暂停机身消耗",
                "快门 " + camera.shutterCount() + " 次 · 最近五次曝光见下方"));
        if (!entries.isEmpty()) menu.button(8, icon(Material.BOOK, "浏览整张存储卡", "翻页查看曝光，点已打印作品查看地图"),
                () -> owner.cardPage(player,camera,rearSession,0));
        int slot = 11;
        for (var entry : entries) {
            String label = entry.negative() ? "旧片 · 前往摄影中心取回"
                    : entry.mapId() == null ? "仅本地、未打印或原图已消耗" : "原图地图 #" + entry.mapId();
            menu.inventory.setItem(slot++, icon(entry.negative() ? Material.PAPER : Material.MAP,
                    "第 " + entry.slot() + " 张 · " + (entry.negative() ? "旧片" : "MIRA"), label));
        }
        if (entries.isEmpty()) menu.inventory.setItem(13, icon(Material.MAP, "存储卡为空"));
        if (enabled) {
            if (body.charge() < body.model().battery)
                menu.button(20, icon(Material.COPPER_INGOT, "充满电 · 1 铜锭", "不修复机身耐久"),
                        () -> owner.serviceBody(player, camera, CameraBody.Service.CHARGE, rearSession));
            if (body.used() > 0)
                menu.button(22, icon(Material.PAPER, "更换存储卡 · 1 纸", "清空卡内索引，保留照片和历史档案"),
                        () -> owner.serviceBody(player, camera, CameraBody.Service.CARD, rearSession));
        }
        if (body.model() == CameraBody.Model.MIRA_01)
            menu.button(24, icon(Material.DIAMOND, "升级 MIRA 02 · 1 钻石", "增加 48 张电量 · 存储扩至 64 张",
                            "保留照片、历史和耐久 · 点击确认升级"),
                    () -> owner.serviceBody(player, camera, CameraBody.Service.UPGRADE, rearSession));
        menu.button(26, icon(Material.ARROW, "返回相机面板"), () -> owner.openPanel(player, rearSession));
        player.openInventory(menu.inventory);
    }

    private void draw(Player player, Panel panel) {
        Inventory menu = panel.menu;
        var presets=banks.computeIfAbsent(player.getUniqueId(),id->new Dials[3]);
        for (int i=0;i<3;i++) {
            var saved=presets[i];
            String state=saved==null?"空":saved.mm+" mm · "+saved.mode+" · ISO "+(100<<saved.iso);
            menu.setItem(30+i,icon(Material.BOOK,"拍摄预设 "+(i+1)+" · "+state,
                    "左键读取 · 右键保存当前拨轮","本次在线有效，镜头与滤镜需随身携带"));
        }
        CameraItems items = panel.items;
        Dials d = dials(player);
        PhotoProfile look = profile(player, items, panel.stock);
        Optics o = look.optics();
        menu.setItem(10, icon(items.lensFor(d.mm), "镜头 · " + d.mm + " mm", o.spec().limits(),
                "轻触切换背包镜头 · 内置 35 mm"));
        menu.setItem(11, icon(items.lenses().getOrDefault(look.lens(), new ItemStack(Material.GLASS)),
                "滤镜 · " + look.lens().title, "轻触切换背包滤镜 · 副手优先"));
        menu.setItem(12, icon(Material.COMPASS, "模式 · " + d.mode, "AUTO 自动 / A 光圈优先", "S 快门优先 / M 手动"));
        menu.setItem(13, icon(Material.ENDER_PEARL, "光圈 · " + o.fNumber(), "轻触切换为光圈优先或手动调节"));
        menu.setItem(14, icon(Material.REPEATER, "快门 · " + o.speed() + " 秒", "模拟曝光，不产生运动拖影"));
        menu.setItem(15, icon(Material.GLOWSTONE_DUST, o.sensitivity(), "提高感光度会增加噪点"));
        menu.setItem(16, icon(Material.CLOCK, "定时 · " + d.delay + " 秒", "0 → 3 → 10 · 潜行取消"));
        menu.setItem(19, icon(Material.PAINTING, "场景 · " + d.scene.label, "自动 / 风景 / 人像 / 运动 / 夜景",
                "一键设置曝光、测光、对焦和白平衡", "不更换器材、滤镜或定时"));
        menu.setItem(20, icon(Material.SUNFLOWER, "曝光补偿 · " + look.exposure(), "每次半档 · 首尾循环"));
        menu.setItem(21, icon(Material.BLAZE_POWDER, "冷暖 · " + d.warmth, "冷 -2 → 暖 +2"));
        menu.setItem(22, icon(Material.GUNPOWDER, "颗粒 · " + d.grain));
        menu.setItem(23, icon(Material.BLACK_DYE, "暗角 · " + (d.vignette ? "开" : "关")));
        menu.setItem(28, icon(items.focusDial(), "对焦 · " + look.settings().focusLabel(),
                "AF-C 中心跟焦 / AF-S 举机锁焦", "MF 手动设定距离 · F11 及以上不虚化"));
        menu.setItem(29, icon(Material.STRING, "手动距离 · " + (d.range == 0 ? "∞" : d.range / 10.0 + " m"),
                "调整时切换至 MF · 1 格约为 1 米"));
        menu.setItem(33, icon(items.meterDial(), "测光 · " + d.meter.label,
                "矩阵 / 中央重点 / 点测光 / 关闭", "自动补偿最多两档，M 模式只作参考"));
        menu.setItem(34, icon(items.balanceDial(), "白平衡 · " + d.kelvin + " K",
                "2000–10000 K · 每次 500 K", "低色温偏冷，高色温偏暖，5500 K 为中性"));
        menu.setItem(24, icon(Material.SPYGLASS, "相对曝光 · " + (o.stops() + d.ev / 2.0) + " EV", "参考 F4  1/125  ISO 100", "超出 ±6 EV 按极值成像"));
    }

    private void equipment(Player player, CameraService owner, Integer rearSession) {
        if (!owner.allowPanel(player)) return;
        var menu = new Studio.Menu(Access.CAMERA, 45, "器材管理");
        var items = owner.items();
        int slot = 0;
        for (int mm : FOCALS) {
            ItemStack lens = items.lensFor(mm);
            boolean present = mm == 35 || items.carries(player, lens);
            String type = mm == 35 ? "内置" : mm == 100 ? "微距" : mm == 24 ? "广角"
                    : items.primes().containsKey(mm) ? "定焦" : "28–70 变焦";
            menu.button(slot++, icon(lens, mm + " mm · " + type, LensSpec.forMm(mm).limits(),
                    present ? "点击装配" : "§8未携带"), () -> {
                if (mm == 35 || items.carries(player, lens)) dials(player).mm = mm;
                else player.sendMessage("§e请先携带这支镜头。");
                owner.openPanel(player, rearSession);
            });
        }
        for (Lens filter : Lens.values()) {
            ItemStack glass = items.lenses().getOrDefault(filter, new ItemStack(Material.GLASS));
            menu.button(18 + filter.ordinal(), icon(glass, filter.title,
                    filter == Lens.CLEAR || items.carries(player, glass) ? "点击装配 · 副手优先" : "§8未携带"), () -> {
                if (filter == Lens.CLEAR || items.carries(player, glass)) dials(player).filter = filter;
                else player.sendMessage("§e请先携带这片滤镜。");
                owner.openPanel(player, rearSession);
            });
        }
        menu.button(40, icon(items.gear(Gear.BACK), "返回机背"), () -> owner.openPanel(player, rearSession));
        player.openInventory(menu.inventory);
    }

    static ItemStack icon(Material material, String name, String... lines) {
        return icon(new ItemStack(material), name, lines);
    }

    static ItemStack icon(ItemStack template, String name, String... lines) {
        ItemStack icon = template.clone();
        icon.editMeta(meta -> {
            meta.setDisplayName("§6" + name);
            meta.setLore(List.of(lines));
        });
        return icon;
    }

    @EventHandler
    public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Panel panel)) return;
        event.setCancelled(true);
        if (panel.pending || !(event.getWhoClicked() instanceof Player player) || !Access.CAMERA.require(player)
                || !isButtonClick(event)) return;
        int step = event.isRightClick() ? -1 : 1;
        int slot = event.getRawSlot();
        switch (slot) {
            case 2, 4, 38, 40, 41, 42, 44 -> {
                panel.pending = true;
                CameraService owner = plugin.cameras();
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!player.isOnline() || owner == null || plugin.cameras() != owner
                            || player.getOpenInventory().getTopInventory().getHolder() != panel) return;
                    player.closeInventory();
                    if (!Access.CAMERA.require(player)) return;
                    if (slot == 2) owner.openBody(player, panel.camera, panel.rearSession);
                    else if (slot == 4) equipment(player, owner, panel.rearSession);
                    else if (slot == 40) {
                        if (panel.rearSession != null) notice(player, panel.rearSession, RearHint.RESUME);
                    } else if (slot == 41) owner.studio.workshop(player);
                    else if (slot == 38) owner.studio.shutter(player);
                    else owner.panelAction(player, panel.camera, switch (slot) {
                        case 42 -> Action.SHOOT;
                        default -> Action.GROUP;
                    });
                });
                return;
            }
            case 30,31,32 -> {
                var slots=banks.computeIfAbsent(player.getUniqueId(),id->new Dials[3]);
                if (event.isRightClick()) slots[slot-30]=dials(player).copy();
                else if (slots[slot-30]!=null) settings.put(player.getUniqueId(),slots[slot-30].copy());
                else {player.sendMessage("§e请先右键保存一组拍摄参数。");return;}
                draw(player,panel);
            }
            default -> { if (turn(player, panel.items, panel.stock, slot, step, null)) draw(player, panel); }
        }
    }

    /** Geyser 触屏点击不保证映射成 LEFT/RIGHT，按顶层槽位判定即可避免按钮静默失效。 */
    private static boolean isButtonClick(InventoryClickEvent event) {
        int slot = event.getRawSlot();
        return slot >= 0 && slot < event.getView().getTopInventory().getSize() && !event.isShiftClick();
    }

    void notice(Player player, Integer session, RearHint hint) {
        if (session == null) player.sendMessage("§e" + hint.text);
        else player.sendPluginMessage(plugin, Protocol.CHANNEL, new Protocol.RearNotice(session, hint).encode());
    }

    boolean turn(Player player, CameraItems items, FilmStock stock, int slot, int step, Integer rearSession) {
        Dials d = dials(player);
        switch (slot) {
            case 10 -> {
                if (!d.turnLens(step, mm -> items.carries(player, items.lensFor(mm)))) {
                    notice(player, rearSession, RearHint.NO_LENS);
                    return false;
                }
            }
            case 11 -> {
                if (items.lens(player.getInventory().getItemInOffHand()) != Lens.CLEAR) {
                    notice(player, rearSession, RearHint.OFFHAND);
                    return false;
                }
                if (!d.turnFilter(step, filter -> items.carries(player, items.lenses().get(filter)))) {
                    notice(player, rearSession, RearHint.NO_FILTER);
                    return false;
                }
            }
            case 12 -> {
                var current = profile(player, items, stock).optics();
                d.aperture = current.aperture();
                d.shutter = current.shutter();
                if (stock == FilmStock.INSTANT) d.iso = current.iso();
                d.mode = Optics.Mode.values()[Math.floorMod(d.mode.ordinal() + step, Optics.Mode.values().length)];
            }
            case 13 -> {
                d.aperture = profile(player, items, stock).optics().nextAperture(step);
                if (d.mode != Optics.Mode.M) d.mode = Optics.Mode.A;
            }
            case 14 -> {
                d.shutter = Math.floorMod(profile(player, items, stock).optics().shutter() + step, 7);
                if (d.mode != Optics.Mode.M) d.mode = Optics.Mode.S;
            }
            case 15 -> {
                if (d.mode == Optics.Mode.AUTO) {
                    d.mode = Optics.Mode.M;
                    d.aperture = d.shutter = 2;
                    d.iso = 0;
                }
                d.iso = Math.floorMod(d.iso + step, 7);
            }
            case 16 -> d.delay = switch (d.delay) {
                case 0 -> step > 0 ? 3 : 10;
                case 3 -> step > 0 ? 10 : 0;
                default -> step > 0 ? 0 : 3;
            };
            case 19 -> d.preset(step);
            case 20 -> d.ev = Math.floorMod(d.ev + 4 + step, 9) - 4;
            case 21 -> d.warmth = Math.floorMod(d.warmth + 2 + step, 5) - 2;
            case 22 -> d.grain = Math.floorMod(d.grain + step, 3);
            case 23 -> d.vignette = !d.vignette;
            case 28 -> d.focus = Focus.values()[Math.floorMod(d.focus.ordinal() + step, Focus.values().length)];
            case 29 -> d.turnRange(step);
            case 33 -> d.meter = Meter.values()[Math.floorMod(d.meter.ordinal() + step, Meter.values().length)];
            case 34 -> d.kelvin = 2000 + 500 * Math.floorMod((d.kelvin - 2000) / 500 + step, 17);
            case 39 -> settings.put(player.getUniqueId(), new Dials());
            default -> { return false; }
        }
        if (slot >= 12 && slot <= 15 || slot == 20 || slot == 28 || slot == 29 || slot == 33 || slot == 34)
            d.scene = Scene.CUSTOM;
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.35f, 1.6f);
        return true;
    }

    @EventHandler
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Panel) event.setCancelled(true);
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) { settings.remove(event.getPlayer().getUniqueId()); banks.remove(event.getPlayer().getUniqueId()); }

    void close() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof Panel) player.closeInventory();
        }
        org.bukkit.event.HandlerList.unregisterAll(this);
        settings.clear();
        banks.clear();
    }
}
