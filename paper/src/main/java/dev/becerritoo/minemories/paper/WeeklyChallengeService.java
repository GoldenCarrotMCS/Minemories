package dev.becerritoo.minemories.paper;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.time.Instant;
import java.util.UUID;

import static dev.becerritoo.minemories.paper.CameraPanel.icon;

/** 管理每周主题、去重进度、领取奖励和摄影中心菜单。 */
final class WeeklyChallengeService {
    private final MinemoriesPlugin plugin;
    private final CameraStore store;

    WeeklyChallengeService(MinemoriesPlugin plugin, CameraStore store) {
        this.plugin = plugin;
        this.store = store;
    }

    WeeklyChallenge current() {
        return WeeklyChallenge.current(Instant.now());
    }

    void record(Player player, org.bukkit.Location origin, UUID photoId) {
        if (player == null || origin == null || photoId == null || !Access.CHALLENGE.allowed(player)) return;
        WeeklyChallenge challenge = current();
        long captured = System.currentTimeMillis();
        String environment = environment(origin);
        if (!challenge.matches(environment, captured)) return;
        CameraStore.ChallengeProgress progress = store.recordChallengePhoto(player.getUniqueId(),
                WeeklyChallenge.weekKey(Instant.ofEpochMilli(captured)), challenge.id(), photoId);
        if (progress.count() == challenge.target() && !progress.claimed()) {
            player.sendMessage("§a每周主题已完成：§f" + challenge.title()
                    + "§a。使用 §f/minemories challenge §a领取奖励。");
        } else if (progress.count() < challenge.target()) {
            player.sendActionBar(Component.text("每周主题 " + challenge.title() + " · "
                    + progress.count() + "/" + challenge.target()));
        }
    }

    void open(Player player) {
        if (!Access.CHALLENGE.require(player)) return;
        if (!player.isOnline()) return;
        WeeklyChallenge challenge = current();
        String week = WeeklyChallenge.weekKey(Instant.now());
        CameraStore.ChallengeProgress progress = store.challengeProgress(player.getUniqueId(), week, challenge.id());
        Studio.Menu menu = new Studio.Menu(Access.CHALLENGE, 27, "每周主题 · " + challenge.title());
        menu.inventory.setItem(4, icon(Material.FILLED_MAP, "每周主题：" + challenge.title(),
                challenge.description(), "进度：" + progress.count() + "/" + challenge.target(),
                "奖励：" + challenge.reward() + " 个绿宝石", "每张照片只计数一次"));
        menu.inventory.setItem(11, icon(Material.CLOCK, "本周有效", "周期：" + week,
                progress.claimed() ? "奖励已领取" : "符合主题的曝光会自动计入"));
        if (progress.count() >= challenge.target() && !progress.claimed()) {
            menu.button(15, icon(Material.EMERALD, "领取奖励", "获得 " + challenge.reward() + " 个绿宝石"),
                    () -> claim(player));
        } else {
            menu.inventory.setItem(15, icon(progress.claimed() ? Material.LIME_DYE : Material.BARRIER,
                    progress.claimed() ? "奖励已领取" : "尚未完成", "完成后可在这里领取"));
        }
        menu.button(22, icon(Material.ARROW, "返回摄影中心"), () -> plugin.cameras().studio.home(player));
        player.openInventory(menu.inventory);
    }

    private void claim(Player player) {
        if (!Access.CHALLENGE.require(player)) return;
        WeeklyChallenge challenge = current();
        String week = WeeklyChallenge.weekKey(Instant.now());
        if (!store.claimChallenge(player.getUniqueId(), week, challenge.id(), challenge.target())) {
            player.sendMessage("§e任务尚未完成，或奖励已经领取。 ");
            open(player);
            return;
        }
        ItemStack reward = new ItemStack(Material.EMERALD, challenge.reward());
        for (ItemStack extra : player.getInventory().addItem(reward).values()) {
            if (player.getWorld().dropItemNaturally(player.getLocation(), extra) == null) {
                player.sendMessage("§c奖励掉落失败，请联系管理员。 ");
                return;
            }
        }
        player.sendMessage("§a已领取每周主题奖励：§f" + challenge.reward() + " 个绿宝石§a。");
        player.playSound(player.getLocation(), org.bukkit.Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.25f);
        open(player);
    }

    private static String environment(org.bukkit.Location origin) {
        var world = origin.getWorld();
        String weather = world == null ? "" : world.isThundering() ? "雷雨" : world.hasStorm() ? "降水" : "晴朗";
        String biome = origin.getBlock().getBiome().getKey().getKey();
        return biome + " · " + weather;
    }
}
