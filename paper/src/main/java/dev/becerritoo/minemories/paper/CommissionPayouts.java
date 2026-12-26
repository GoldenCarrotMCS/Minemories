package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.paper.PayoutLedger.Outcome;
import dev.becerritoo.minemories.paper.PayoutLedger.Ticket;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Bukkit 与背包只在主线程操作。数据库提交完成后才触碰背包。 */
final class CommissionPayouts {
    private final MinemoriesPlugin plugin;
    private final PayoutLedger ledger;
    private final Set<UUID> active = new HashSet<>();
    private final Set<UUID> players = new HashSet<>();

    CommissionPayouts(MinemoriesPlugin plugin, PayoutLedger ledger) {
        this.plugin = plugin;
        this.ledger = ledger;
    }

    boolean busy() { return !active.isEmpty() || !players.isEmpty(); }

    private <T> void background(CommandSender sender, Supplier<T> work, Consumer<T> done, Runnable failed) {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            T result;
            try {
                result = work.get();
            } catch (RuntimeException error) {
                plugin.getLogger().log(java.util.logging.Level.SEVERE, "委托发奖流水处理失败", error);
                if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> {
                    failed.run();
                    sender.sendMessage("§c发奖记录处理异常，请联系管理员核对 /minemories payout list。");
                });
                return;
            }
            if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> done.accept(result));
        });
    }

    private boolean eligible(Player player, String key) {
        return player.isOnline() && Bukkit.getPlayer(player.getUniqueId()) == player
                && !plugin.isBanned(player.getUniqueId()) && Access.COMMISSION.allowed(player)
                && (!key.endsWith("-career") || plugin.career.enabled() && Access.CAREER.allowed(player))
                && (!plugin.settings().requireAuthMe() || plugin.isAuthenticated(player));
    }

    private static boolean space(Player player, int gold) {
        var reward = new ItemStack(Material.GOLD_INGOT, gold);
        int room = 0;
        for (var slot : player.getInventory().getStorageContents()) {
            if (slot == null || slot.getType().isAir()) room += reward.getMaxStackSize();
            else if (slot.isSimilar(reward)) room += slot.getMaxStackSize() - slot.getAmount();
            if (room >= gold) return true;
        }
        return false;
    }

    void claim(Player player, String key, int gold) {
        if (!players.add(player.getUniqueId())) {
            player.sendMessage("§e正在处理上一笔报酬。");
            return;
        }
        start(player, key, gold, null);
    }

    void remind(Player player) {
        UUID owner = player.getUniqueId();
        background(player, () -> ledger.ready(owner, true), tickets -> {
            if (player.isOnline() && !tickets.isEmpty())
                player.sendMessage("§6你有可补领的委托报酬，请登录后使用 /minemories commission recover。");
        }, () -> {});
    }

    void recover(Player player) {
        UUID owner = player.getUniqueId();
        if (!players.add(owner)) {
            player.sendMessage("§e正在处理上一笔报酬。");
            return;
        }
        boolean career = plugin.career.enabled() && Access.CAREER.allowed(player);
        background(player, () -> ledger.ready(owner, career), tickets -> {
            if (tickets.isEmpty()) {
                players.remove(owner);
                player.sendMessage("§e当前没有可补领的报酬。待核记录请联系管理员，职业委托还需职业权限。");
                return;
            }
            Ticket old = tickets.getFirst();
            start(player, old.key(), old.gold(), old.id());
        }, () -> players.remove(owner));
    }

    private void start(Player player, String key, int gold, UUID previous) {
        UUID owner = player.getUniqueId();
        if (!eligible(player, key)) {
            players.remove(owner);
            player.sendMessage("§e请检查登录状态与委托权限后重试。");
            return;
        }
        if (!space(player, gold)) {
            players.remove(owner);
            player.sendMessage("§e背包空间不足，请腾出位置后再来领取 " + gold + " 个金锭。");
            return;
        }
        var ticket = new Ticket(UUID.randomUUID(), owner, key, gold);
        active.add(ticket.id());
        player.sendMessage("§7正在登记委托报酬…");
        background(player, () -> ledger.reserve(ticket, previous), reserved -> {
            if (!reserved) {
                finish(ticket);
                player.sendMessage("§e委托尚未完成或已登记，请重新查看委托状态。");
                return;
            }
            deliver(player, ticket);
        }, () -> finish(ticket));
    }

    private void finish(Ticket ticket) {
        active.remove(ticket.id());
        players.remove(ticket.player());
    }

    private void deliver(Player player, Ticket ticket) {
        boolean canDeliver;
        try {
            canDeliver = eligible(player, ticket.key()) && space(player, ticket.gold());
            if (canDeliver) {
                var leftovers = player.getInventory().addItem(new ItemStack(Material.GOLD_INGOT, ticket.gold()));
                if (!leftovers.isEmpty()) throw new IllegalStateException("背包未完整接收金锭");
            }
        } catch (RuntimeException error) {
            finish(ticket);
            plugin.getLogger().log(java.util.logging.Level.SEVERE, "待核委托发奖 " + ticket, error);
            player.sendMessage("§e请联系管理员核对发奖流水 " + ticket.id());
            return;
        }
        // 只有确定没调用过 addItem 才能安全地直接开放补领。
        Outcome outcome = canDeliver ? Outcome.PAID : Outcome.READY;
        background(player, () -> ledger.resolve(ticket.id(), outcome, "system"), updated -> {
            finish(ticket);
            if (!updated) {
                plugin.getLogger().severe("委托回执未更新 " + ticket);
                player.sendMessage("§e请联系管理员核对流水 " + ticket.id());
            } else if (canDeliver) {
                player.sendMessage("§a已领取摄影委托报酬 · §f" + ticket.gold() + " 个金锭");
                if (player.isOnline()) player.playSound(player.getLocation(),
                        org.bukkit.Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.1f);
            } else {
                player.sendMessage("§e未发放，请稍后用 /minemories commission recover 补领。");
            }
        }, () -> finish(ticket));
    }

    void admin(CommandSender sender, String[] args) {
        if (!Access.PAYOUT.require(sender)) return;
        String action = args.length < 2 ? "list" : args[1].toLowerCase(java.util.Locale.ROOT);
        try {
            if (action.equals("list") && args.length <= 3) {
                int page = args.length == 3 ? Integer.parseInt(args[2]) : 1;
                if (page <= 0) throw new IllegalArgumentException();
                background(sender, () -> ledger.review(page), tickets -> {
                    if (!Access.PAYOUT.allowed(sender)) return;
                    sender.sendMessage("§6待核流水 · 第 " + page + " 页 · 核实已到账用 confirm，未到账用 release");
                    for (var ticket : tickets) sender.sendMessage("§f" + ticket.id() + " §7玩家 " + ticket.player()
                            + " · " + ticket.key() + " · " + ticket.gold() + " 金锭"
                            + (active.contains(ticket.id()) ? " · 处理中" : ""));
                    if (tickets.isEmpty()) sender.sendMessage("§7本页无记录。");
                }, () -> {});
                return;
            }
            if (args.length != 3 || !(action.equals("confirm") || action.equals("release")))
                throw new IllegalArgumentException();
            UUID id = UUID.fromString(args[2]);
            if (!id.toString().equalsIgnoreCase(args[2])) throw new IllegalArgumentException();
            if (!active.add(id)) {
                sender.sendMessage("§e该笔报酬仍在处理中。");
                return;
            }
            Outcome outcome = action.equals("confirm") ? Outcome.CONFIRMED : Outcome.READY;
            String actor = sender instanceof Player player ? player.getUniqueId().toString() : sender.getName();
            background(sender, () -> ledger.resolve(id, outcome, actor), updated -> {
                active.remove(id);
                if (!updated) sender.sendMessage("§e没有该待核记录，或已处理。");
                else {
                    plugin.getLogger().info("委托流水 " + id + " · " + actor + " · " + outcome);
                    sender.sendMessage(outcome == Outcome.READY
                            ? "§a已放行，请原玩家使用 /minemories commission recover 补领。"
                            : "§a已标记为收到，不再发放。");
                }
            }, () -> active.remove(id));
        } catch (IllegalArgumentException bad) {
            sender.sendMessage("§e/minemories payout list [页码] | confirm <流水UUID> | release <流水UUID>");
        }
    }
}
