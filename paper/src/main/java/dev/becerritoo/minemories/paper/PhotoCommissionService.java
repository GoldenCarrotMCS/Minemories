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

    private boolean careerEnabled(Player player) {
        return plugin.career.enabled() && Access.COMMISSION.allowed(player) && Access.CAREER.allowed(player);
    }

    Career.Grade sample(Player player, org.bukkit.Location eye, dev.becerritoo.minemories.common.PhotoProfile profile,
                        long captured, boolean server) {
        if (!careerEnabled(player) || server && !plugin.settings().serverRendererEntities()) return null;
        try {
            LocalDate day = day(captured);
            var state = store.commissionState(player.getUniqueId(), Career.key(day));
            if (!state.accepted() || state.completed()) return null;
            int range = plugin.career.distance();
            if (server) range = Math.min(range, plugin.settings().serverRendererDistance());
            return CareerSubject.sample(player, eye, profile, plugin.career.subject(day), range);
        } catch (RuntimeException error) {
            plugin.getLogger().warning("职业取景检查失败：" + error.getMessage());
            return null;
        }
    }

    private static LocalDate day(long millis) {
        return Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate();
    }

    /** 只由正式快门交付回调触发。复印、放大、冲洗、打开相册均不提交。 */
    void delivered(UUID id, UUID photo, CameraStore.ShotInfo info) {
        if (photo == null || info == null || !day(info.captured()).equals(LocalDate.now())) return;
        Player player = org.bukkit.Bukkit.getPlayer(id);
        if (player == null || !Access.COMMISSION.allowed(player) || plugin.isBanned(id)
                || plugin.settings().requireAuthMe() && !plugin.isAuthenticated(player)) return;
        try {
            var daily = PhotoCommission.current(Instant.ofEpochMilli(info.captured()));
            var task = ProfessionalCommission.on(day(info.captured()));
            String career = Career.key(day(info.captured()));
            var pending = store.pendingCommissions(id, info.captured(), daily.key(), task.key(), career);
            if (pending.contains(daily.key()) && daily.matches(info.environment(), info.captured())
                    && store.completeCommission(id, daily.key(), info.captured()))
                player.sendMessage("§a摄影委托已完成 · " + daily.title() + " · /minemories commission 领奖");
            if (pending.contains(task.key())) {
                String missing = task.brief().missing(info.profile());
                if (!missing.isEmpty()) player.sendMessage("§e专业委托 · 还需调整 §f" + missing);
                else if (store.completeCommission(id, task.key(), info.captured()))
                    player.sendMessage("§a完成专业委托「" + task.brief().title + "」，请到 /minemories commission 领取报酬。");
            }
            if (pending.contains(career) && careerEnabled(player)) evaluate(player, photo, info);
        } catch (RuntimeException error) {
            plugin.getLogger().warning("委托进度未能更新：" + error.getMessage());
            player.sendMessage("§e照片已交付，委托统计暂时不可用。");
        }
    }

    private void evaluate(Player player, UUID photo, CameraStore.ShotInfo info) {
        var day = day(info.captured());
        String key = Career.key(day);
        var rules = plugin.career;
        var subject = rules.subject(day);
        var grade = info.grade();
        if (grade == null) {
            player.sendMessage("§e" + subject.title() + " · 未核验到主体。接单后将无遮挡的目标放在中央或三分交点，距离不超过 "
                    + rules.distance() + " 格。代拍需开启实体渲染。");
            return;
        }
        int gold = rules.reward(grade.total());
        player.sendMessage("§6" + subject.title() + " · §f" + grade.summary());
        if (gold == 0) player.sendMessage("§e还差 " + (rules.minimum() - grade.total()) + " 分 · " + grade.hint());
        else if (store.completeCareer(player.getUniqueId(), key, photo, info.captured(), new CameraStore.Award(subject, grade, gold)))
            player.sendMessage("§a职业委托达标 · /minemories commission 领取 " + gold + " 个金锭");
    }

    private void careerButton(Studio.Menu menu, Player player) {
        if (!careerEnabled(player)) return;
        LocalDate today = LocalDate.now();
        var rules = plugin.career;
        String key = Career.key(today);
        var id = player.getUniqueId();
        var state = store.commissionState(id, key);
        var award = state.completed() ? store.award(id, key).orElse(null) : null;
        var subject = award == null ? rules.subject(today) : award.subject();
        String title = "职业委托 · " + subject.title();
        if (award != null) {
            var item = icon(state.claimed() ? Material.LIME_DYE : Material.GOLD_INGOT, title, award.grade().summary(),
                    (state.claimed() ? "已领取 " : "点击领取 ") + award.gold() + " 个金锭", "服务器午夜轮换");
            if (state.claimed()) menu.inventory.setItem(24, item);
            else menu.button(24, item, () -> {
                if (!careerEnabled(player) || !today.equals(LocalDate.now())) {
                    player.sendMessage("§e委托已轮换或权限已变更。");
                    return;
                }
                pay(player, key, award.gold());
                open(player);
            });
            return;
        }
        var item = icon(Material.SPYGLASS, title, state.accepted() ? "进行中 · 首次达标即结算" : "点击接单 · 服务器午夜轮换",
                "目标距离 ≤ " + rules.distance() + " 格 · 中央或四个三分交点",
                "主体高度 25%–70% · 对焦清晰 · 曝光接近 0 EV",
                "合格 " + rules.minimum() + " 分 · " + rules.gold() + " 金锭 · 90 分起另加 " + rules.bonus(),
                "需交付成片 · 玩家不计入主体");
        if (state.accepted()) menu.inventory.setItem(24, item);
        else menu.button(24, item, () -> {
            if (!careerEnabled(player) || !today.equals(LocalDate.now())) {
                player.sendMessage("§e委托已轮换或权限已变更。");
                return;
            }
            if (store.acceptCommission(id, key)) player.sendMessage("§a已接单 · " + title);
            open(player);
        });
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
        careerButton(menu, player);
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
        } else pay(player, offer.key(), offer.reward());
        open(player, offer.pro());
    }

    private void pay(Player player, String key, int gold) {
        var inventory = player.getInventory();
        var reward = new ItemStack(Material.GOLD_INGOT, gold);
        int room = 0;
        for (var slot : inventory.getStorageContents()) {
            if (slot == null || slot.getType().isAir()) room += reward.getMaxStackSize();
            else if (slot.isSimilar(reward)) room += slot.getMaxStackSize() - slot.getAmount();
        }
        if (room < gold) {
            player.sendMessage("§e背包空间不足，请腾出位置后再来领奖。");
            return;
        }
        if (!store.claimCommission(player.getUniqueId(), key)) {
            player.sendMessage("§e委托尚未完成，或报酬已经领取。");
            return;
        }
        inventory.addItem(reward).values().forEach(item -> player.getWorld().dropItemNaturally(player.getLocation(), item));
        player.sendMessage("§a已领取摄影委托报酬 · §f" + gold + " 个金锭");
        player.playSound(player.getLocation(), org.bukkit.Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.1f);
    }

    private static String rewardText(Offer offer) {
        return offer.reward() + " 个金锭";
    }

}
