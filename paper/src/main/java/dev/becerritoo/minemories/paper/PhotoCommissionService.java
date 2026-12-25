package dev.becerritoo.minemories.paper;

import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.time.Instant;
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
        if (player == null || origin == null || photoId == null) return;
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

    void open(Player player) {
        if (!player.isOnline()) return;
        PhotoCommission commission = current();
        CameraStore.CommissionState state = store.commissionState(player.getUniqueId(), commission.key());
        Studio.Menu menu = new Studio.Menu(27, "摄影委托 · " + commission.title());
        menu.inventory.setItem(4, icon(Material.WRITABLE_BOOK, "委托：" + commission.title(),
                commission.description(), "要求：" + commission.requirement(),
                "报酬：" + rewardText(commission), "委托每天轮换"));
        Material statusMaterial = state.claimed() ? Material.LIME_DYE
                : state.completed() ? Material.EMERALD
                : state.accepted() ? Material.CLOCK : Material.PAPER;
        String status = state.claimed() ? "报酬已领取" : state.completed() ? "已完成，等待领取"
                : state.accepted() ? "进行中，拍摄符合要求的照片" : "尚未领取";
        menu.inventory.setItem(11, icon(statusMaterial, status, "委托编号：" + commission.key()));
        if (!state.accepted()) {
            menu.button(15, icon(Material.PAPER, "领取委托", "接受后拍摄一张符合要求的照片"),
                    () -> accept(player));
        } else if (state.completed() && !state.claimed()) {
            menu.button(15, icon(Material.EMERALD, "领取报酬", rewardText(commission)),
                    () -> claim(player));
        } else {
            menu.inventory.setItem(15, icon(Material.BARRIER, status, "请先完成当前委托"));
        }
        menu.button(22, icon(Material.ARROW, "返回摄影中心"), () -> plugin.cameras().studio.home(player));
        player.openInventory(menu.inventory);
    }

    private void accept(Player player) {
        PhotoCommission commission = current();
        if (!store.acceptCommission(player.getUniqueId(), commission.key())) {
            player.sendMessage("§e这份委托已经领取或已过期。");
        } else {
            player.sendMessage("§a已领取摄影委托：§f" + commission.title()
                    + "§a。要求是：§f" + commission.requirement());
        }
        open(player);
    }

    private void claim(Player player) {
        PhotoCommission commission = current();
        if (!store.claimCommission(player.getUniqueId(), commission.key())) {
            player.sendMessage("§e委托尚未完成，或报酬已经领取。");
            open(player);
            return;
        }
        ItemStack reward = new ItemStack(Material.GOLD_INGOT, commission.rewardAmount());
        player.getInventory().addItem(reward).values().forEach(item ->
                player.getWorld().dropItemNaturally(player.getLocation(), item));
        player.sendMessage("§a已领取摄影委托报酬：§f" + rewardText(commission) + "§a。");
        player.playSound(player.getLocation(), org.bukkit.Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.1f);
        open(player);
    }

    private static String rewardText(PhotoCommission commission) {
        return commission.rewardAmount() + " 个金锭";
    }

    private static String environment(org.bukkit.Location origin) {
        var world = origin.getWorld();
        String weather = world == null ? "" : world.isThundering() ? "雷雨" : world.hasStorm() ? "降水" : "晴朗";
        return origin.getBlock().getBiome().getKey().getKey() + " · " + weather;
    }
}
