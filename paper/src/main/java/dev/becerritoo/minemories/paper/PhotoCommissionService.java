package dev.becerritoo.minemories.paper;

import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import static dev.becerritoo.minemories.paper.CameraPanel.icon;

/** 提供领取、完成和领奖的摄影委托流程。 */
final class PhotoCommissionService {
    private final MinemoriesPlugin plugin;
    private final CameraStore store;

    PhotoCommissionService(MinemoriesPlugin plugin, CameraStore store) {
        this.plugin = plugin;
        this.store = store;
    }

    PhotoCommission current() {
        return PhotoCommission.current(Instant.now());
    }

    void record(Player player, org.bukkit.Location origin, UUID photoId) {
        if (player == null || origin == null || photoId == null || !Access.COMMISSION.allowed(player)) return;
        PhotoCommission commission = current();
        String key = commission.key();
        CameraStore.CommissionState state = store.commissionState(player.getUniqueId(), key);
        if (!state.accepted() || state.completed() || state.claimed()) return;
        long captured = System.currentTimeMillis();
        if (!commission.matches(environment(origin), captured)) return;
        if (store.completeCommission(player.getUniqueId(), key)) {
            player.sendMessage("§a摄影委托已完成：§f" + commission.title()
                    + "§a。使用 §f/minemories commission §a领取报酬。");
        }
    }

    /** 只接收正式快门的服务器记录。委托统计失败不能撤销已交付的照片。 */
    void recordProfessional(UUID id, CameraStore.ShotInfo info) {
        if (id == null || info == null) return;
        Player player = org.bukkit.Bukkit.getPlayer(id);
        if (player == null || !Access.COMMISSION.allowed(player)) return;
        try {
            LocalDate date = Instant.ofEpochMilli(info.captured()).atZone(ZoneId.systemDefault()).toLocalDate();
            if (!date.equals(LocalDate.now())) return;
            var task = ProfessionalCommission.on(date);
            var state = store.commissionState(id, task.key());
            if (!state.accepted() || state.completed()) return;
            String missing = task.brief().missing(info.profile());
            if (!missing.isEmpty()) {
                if (player != null) player.sendMessage("§e专业委托 · 还需调整 §f" + missing);
            } else if (store.completeCommission(id, task.key(), info.captured()) && player != null) {
                player.sendMessage("§a完成专业委托「" + task.brief().title + "」，请到 /minemories commission 领取报酬。");
            }
        } catch (RuntimeException error) {
            plugin.getLogger().warning("专业委托进度未能更新：" + error.getMessage());
        }
    }

    private record Offer(String key, String title, String description, String requirement, int reward,
                         ProfessionalCommission.Brief brief) {
        boolean pro() { return brief != null; }

        static Offer today(boolean pro) {
            if (pro) {
                var task = ProfessionalCommission.on(LocalDate.now());
                return new Offer(task.key(), task.brief().title, task.brief().tip, task.brief().requirement(), 4, task.brief());
            }
            var task = PhotoCommission.current(Instant.now());
            return new Offer(task.key(), task.title(), task.description(), task.requirement(), task.rewardAmount(), null);
        }
    }

    void open(Player player) {
        open(player, false);
    }

    private void open(Player player, boolean pro) {
        if (!Access.COMMISSION.require(player)) return;
        if (!player.isOnline()) return;
        Offer commission = Offer.today(pro);
        CameraStore.CommissionState state = store.commissionState(player.getUniqueId(), commission.key());
        Studio.Menu menu = new Studio.Menu(Access.COMMISSION, 27, (pro ? "专业委托 · " : "摄影委托 · ") + commission.title());
        menu.inventory.setItem(4, icon(Material.WRITABLE_BOOK, "委托：" + commission.title(),
                commission.description(), "要求：" + commission.requirement(),
                "报酬：" + rewardText(commission), "服务器午夜轮换，记得当天领奖"));
        Offer other = Offer.today(!pro);
        menu.button(13, icon(pro ? Material.PAPER : Material.SPYGLASS,
                (pro ? "每日委托 · " : "专业委托 · ") + other.title(),
                other.requirement(), "独立接单与领奖 · " + rewardText(other)), () -> open(player, !pro));
        Material statusMaterial = state.claimed() ? Material.LIME_DYE
                : state.completed() ? Material.EMERALD
                : state.accepted() ? Material.CLOCK : Material.PAPER;
        String status = state.claimed() ? "报酬已领取" : state.completed() ? "已完成，等待领取"
                : state.accepted() ? "进行中，拍摄符合要求的照片" : "尚未领取";
        menu.inventory.setItem(11, icon(statusMaterial, status, "委托编号：" + commission.key()));
        if (pro && !state.completed()) {
            var cameras = plugin.cameras();
            String check = cameras.heldSettings(player).map(commission.brief()::missing)
                    .map(missing -> missing.isEmpty() ? "当前参数已达标" : "还需调整 " + missing)
                    .orElse("主手持已登记的相机再来检查");
            menu.button(20, icon(Material.COMPASS, "拍前检查 · 打开相机面板", check,
                    "只检查参数，不消耗胶片"), () -> cameras.openPanel(player));
        }
        if (!state.accepted()) {
            menu.button(15, icon(Material.PAPER, "领取委托", "接受后拍摄一张符合要求的照片"),
                    () -> respond(player, commission, false));
        } else if (state.completed() && !state.claimed()) {
            menu.button(15, icon(Material.EMERALD, "领取报酬", rewardText(commission)),
                    () -> respond(player, commission, true));
        } else {
            menu.inventory.setItem(15, icon(Material.BARRIER, status, state.claimed() ? "明天再来" : commission.requirement()));
        }
        menu.button(22, icon(Material.ARROW, "返回摄影中心"), () -> plugin.cameras().studio.home(player));
        player.openInventory(menu.inventory);
    }

    private void respond(Player player, Offer offer, boolean claim) {
        if (!Access.COMMISSION.require(player)) return;
        if (!offer.equals(Offer.today(offer.pro()))) {
            player.sendMessage("§e委托已轮换，请查看今天的要求。");
        } else if (!claim) {
            if (store.acceptCommission(player.getUniqueId(), offer.key())) {
                player.sendMessage("§a已领取「" + offer.title() + "」 §f" + offer.requirement());
            } else player.sendMessage("§e这份委托已经领取。");
        } else if (store.claimCommission(player.getUniqueId(), offer.key())) {
            ItemStack reward = new ItemStack(Material.GOLD_INGOT, offer.reward());
            player.getInventory().addItem(reward).values().forEach(item ->
                    player.getWorld().dropItemNaturally(player.getLocation(), item));
            player.sendMessage("§a已领取摄影委托报酬：§f" + rewardText(offer) + "§a。");
            player.playSound(player.getLocation(), org.bukkit.Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.1f);
        } else player.sendMessage("§e委托尚未完成，或报酬已经领取。");
        open(player, offer.pro());
    }

    private static String rewardText(Offer offer) {
        return offer.reward() + " 个金锭";
    }

    private static String environment(org.bukkit.Location origin) {
        var world = origin.getWorld();
        String weather = world == null ? "" : world.isThundering() ? "雷雨" : world.hasStorm() ? "降水" : "晴朗";
        return origin.getBlock().getBiome().getKey().getKey() + " · " + weather;
    }
}
