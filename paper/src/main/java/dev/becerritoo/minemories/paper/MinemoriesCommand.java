package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.CameraBody;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** 处理状态查询、配置重载、封禁管理和已登记物品的发放，并提供命令补全。 */
final class MinemoriesCommand implements CommandExecutor, TabCompleter {
    private static final List<String> PLAYER = List.of("menu", "press", "capsule", "festival", "gift", "camera", "album", "info", "note", "shoot", "capture", "shutter", "studio", "consent", "view", "size", "challenge", "commission");
    private static final List<String> ADMIN = List.of("status", "reload", "ban", "unban", "give", "payout");
    private final MinemoriesPlugin plugin;

    MinemoriesCommand(MinemoriesPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                             @NotNull String label, @NotNull String[] args) {
        String subcommand = args.length == 0 ? (sender instanceof Player ? "menu" : "status")
                : args[0].toLowerCase(Locale.ROOT);
        if (subcommand.equals("video")) {
            if (!(sender instanceof Player player)) sender.sendMessage("请在游戏内管理短片。");
            else if (plugin.projections == null) player.sendMessage("§e放映服务尚未就绪。");
            else plugin.projections.command(player, args);
            return true;
        }
        Access permission = Access.command(subcommand);
        if (permission == null) {
            sender.sendMessage("§6Minemories §7· 摄影服务");
            sender.sendMessage("§f/minemories §7" + String.join(" / ", available(sender)));
            if (Access.SIZE.allowed(sender)) sender.sendMessage("§f/minemories size [auto | 宽 高] §7墙贴尺寸");
            if (Access.NOTE.allowed(sender)) sender.sendMessage("§f/minemories note <留言> §7照片题赠");
            if (!ProjectionService.actions(sender).isEmpty())
                sender.sendMessage("§f/minemories video §7" + String.join(" / ", ProjectionService.actions(sender)));
            return true;
        }
        boolean admin = ADMIN.contains(subcommand);
        if (!permission.require(sender)) return true;
        if (!admin) {
            CameraService cameras = plugin.cameras();
            if (!(sender instanceof Player player)) sender.sendMessage("请在游戏内使用此命令。");
            else if (cameras == null) player.sendMessage("§e摄影服务尚未就绪，请稍后再试。");
            else switch (subcommand) {
                case "press", "capsule", "festival" -> cameras.community.command(player, permission, args);
                case "gift" -> cameras.gift(player, args);
                case "menu" -> cameras.studio.home(player);
                case "camera" -> cameras.openPanel(player);
                case "info" -> cameras.studio.details(player);
                case "size" -> cameras.wall.configure(player, args);
                case "view" -> cameras.viewer.view(player, false);
                case "album" -> cameras.studio.album(player);
                case "studio" -> cameras.studio.workshop(player);
                case "consent" -> cameras.studio.respond(player);
                case "shutter" -> cameras.studio.shutter(player);
                case "challenge" -> cameras.challenges.open(player);
                case "commission" -> {
                    if (args.length == 1) cameras.commissions.open(player);
                    else if (args.length == 2 && args[1].equalsIgnoreCase("recover")) cameras.commissions.payouts.recover(player);
                    else player.sendMessage("§e/minemories commission [recover]");
                }
                case "shoot", "capture" -> cameras.touchShutter(player);
                case "note" -> cameras.dedicate(player, String.join(" ", Arrays.copyOfRange(args, 1, args.length)));
            }
            return true;
        }
        switch (subcommand) {
            case "status" -> status(sender);
            case "reload" -> {
                if (!plugin.reloadAll()) {
                    sender.sendMessage("§c重载失败，请检查服务器日志。");
                    return true;
                }
                sender.sendMessage("§a重载完成。游戏内传输："
                        + (plugin.uploadReady() ? "已启用" : "已停用"));
            }
            case "ban", "unban" -> changeBan(sender, subcommand.equals("ban"), args);
            case "give" -> give(sender, args);
            case "payout" -> {
                if (plugin.cameras() == null) sender.sendMessage("§e摄影服务尚未就绪。");
                else plugin.cameras().commissions.payouts.admin(sender, args);
            }
            default -> sender.sendMessage("§e用法： /minemories <status|reload|ban|unban|give|payout>");
        }
        return true;
    }

    private static List<String> available(CommandSender sender) {
        var names = new java.util.ArrayList<String>();
        for (String name : PLAYER) if (Access.command(name).allowed(sender)) names.add(name);
        for (String name : ADMIN) if (Access.command(name).allowed(sender)) names.add(name);
        if (!ProjectionService.actions(sender).isEmpty()) names.add("video");
        return names;
    }

    private void status(CommandSender sender) {
        sender.sendMessage("§6Minemories §7v" + plugin.getPluginMeta().getVersion());
        sender.sendMessage("§7游戏内传输：" + (plugin.uploadReady() ? "§a已启用" : "§c已停用")
                + "§7 · 传输任务：§f" + plugin.activeTransfers());
        if (plugin.projections != null) sender.sendMessage("§7放映：§f" + plugin.projections.status());
        Settings settings = plugin.settings();
        if (settings == null) {
            sender.sendMessage("§c请检查 config.yml 后执行 /minemories reload。");
            return;
        }
        sender.sendMessage("§7图像：§f" + settings.maxWidth() + "×" + settings.maxHeight()
                + "§7 · 目标大小：§f" + humanBytes(settings.targetFileBytes())
                + "§7 · 上限：§f" + humanBytes(settings.maxFileBytes()));
        sender.sendMessage("§7DiscordSRV: " + (plugin.discordSrvAvailable() ? "§a可用" : "§e不可用")
                + "§7 · 强制绑定：§f" + settings.requireDiscordLink());
        sender.sendMessage("§7Discord 目标：§f" + plugin.discordDeliveryDescription());
        sender.sendMessage("§7拍摄模式：§f" + settings.cameraCaptureMode()
                + "§7 · 服务端代拍：§f" + settings.serverRendererEnabled());
        sender.sendMessage("§7已封禁玩家：§f" + plugin.bans().size());
        if (plugin.cameras() != null) {
            CameraStore.Stats stats = plugin.cameras().stats();
            sender.sendMessage("§7相机服务：§a已启用§7 · 相机：§f" + stats.cameras()
                    + "§7 · 胶卷：§f" + stats.rolls() + "§7 · 照片：§f" + stats.photos());
        } else {
            sender.sendMessage("§7相机服务：§c已停用");
        }
    }

    private void give(CommandSender sender, String[] args) {
        if (plugin.cameras() == null) {
            sender.sendMessage("§e相机服务尚未就绪，无法发放物品。");
            return;
        }
        if (args.length < 3 || args.length > 4) {
            sender.sendMessage("§e用法： /minemories give <玩家> <camera|cinema|roll> [数量]");
            return;
        }
        var player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            sender.sendMessage("§c该玩家当前不在线。");
            return;
        }
        CameraBody.Model model;
        if (args[2].equalsIgnoreCase("camera") || args[2].equalsIgnoreCase("camara")) {
            model = CameraBody.Model.MIRA_01;
        } else if (args[2].equalsIgnoreCase("cinema")) {
            model = CameraBody.Model.MIRA_C;
        } else if (args[2].equalsIgnoreCase("roll") || args[2].equalsIgnoreCase("rollo")) {
            model = null;
        } else {
            sender.sendMessage("§c类型应为 camera、cinema 或 roll。");
            return;
        }
        int amount = 1;
        if (args.length >= 4) {
            try {
                amount = Integer.parseInt(args[3]);
                if (amount < 1 || amount > 64) throw new NumberFormatException();
            } catch (NumberFormatException exception) {
                sender.sendMessage("§c数量必须为 1 至 64 的整数。");
                return;
            }
        }
        plugin.cameras().give(player, model, amount);
        sender.sendMessage("§a已向 " + player.getName() + " 发放 " + amount + (model == null ? " 卷即时相纸。" : " 台 " + model.title + "。"));
    }

    private void changeBan(CommandSender sender, boolean ban, String[] args) {
        if (args.length != 2) {
            sender.sendMessage("§e用法： /minemories " + (ban ? "ban" : "unban") + " <玩家|UUID>");
            return;
        }
        UUID playerId = resolveUuid(args[1]);
        if (playerId == null) {
            sender.sendMessage("§c未找到对应玩家，请检查玩家名或 UUID。");
            return;
        }
        boolean changed = ban ? plugin.bans().add(playerId) : plugin.bans().remove(playerId);
        sender.sendMessage((changed ? "§a" : "§e") + (ban ? "封禁" : "解除封禁")
                + (changed ? "成功：" : "状态未改变：") + playerId + '.');
    }

    private static UUID resolveUuid(String input) {
        try {
            return UUID.fromString(input);
        } catch (IllegalArgumentException ignored) {
            OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(input);
            return cached == null ? null : cached.getUniqueId();
        }
    }

    private static String humanBytes(int bytes) {
        if (bytes % (1024 * 1024) == 0) {
            return (bytes / (1024 * 1024)) + "M";
        }
        if (bytes % 1024 == 0) {
            return (bytes / 1024) + "K";
        }
        return bytes + " B";
    }

    @Override
    public @Nullable List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command,
                                                 @NotNull String alias, @NotNull String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            var choices = new java.util.ArrayList<>(List.of("help"));
            choices.addAll(available(sender));
            return choices.stream()
                    .filter(value -> value.startsWith(prefix)).toList();
        }
        if (args.length < 2) return List.of();
        if (args[0].equalsIgnoreCase("video") && sender instanceof Player player) {
            var actions = ProjectionService.actions(player);
            if (args.length == 2) return actions.stream()
                    .filter(a -> a.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
            String action = args[1].toLowerCase(Locale.ROOT);
            if (args.length == 3 && actions.contains(action) && (action.equals("play") || action.equals("frame") || action.equals("add") || action.equals("delete"))
                    && plugin.projections != null) return plugin.projections.ids(player).stream()
                    .filter(id -> id.startsWith(args[2].toLowerCase(Locale.ROOT))).toList();
            return List.of();
        }
        Access access = Access.command(args[0].toLowerCase(Locale.ROOT));
        if (access == null || !access.allowed(sender)) return List.of();
        if (access == Access.PRESS || access == Access.FESTIVAL || access == Access.CAPSULE) {
            if (args.length == 2) return CommunityService.actions(access, sender).stream()
                    .filter(a -> a.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
            if (access == Access.CAPSULE && args.length == 4 && args[1].equalsIgnoreCase("seal") && sender instanceof Player viewer)
                return Bukkit.getOnlinePlayers().stream().filter(other -> viewer.canSee(other) && Access.CAPSULE.allowed(other))
                        .map(Player::getName).filter(name -> name.regionMatches(true, 0, args[3], 0, args[3].length())).toList();
            return List.of();
        }
        if (args.length == 2 && access == Access.GIFT && sender instanceof Player viewer)
            return Bukkit.getOnlinePlayers().stream().filter(other -> other != viewer && viewer.canSee(other))
                    .map(Player::getName).filter(name -> name.regionMatches(true, 0, args[1], 0, args[1].length())).toList();
        if (args.length == 2 && (access == Access.PAYOUT || access == Access.COMMISSION)) {
            var choices = access == Access.PAYOUT ? List.of("list", "confirm", "release") : List.of("recover");
            return choices.stream().filter(v -> v.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("size")
                && "auto".startsWith(args[1].toLowerCase(Locale.ROOT))) return List.of("auto");
        if (args.length == 2 && (args[0].equalsIgnoreCase("ban") || args[0].equalsIgnoreCase("unban"))) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return Bukkit.getOnlinePlayers().stream().map(player -> player.getName())
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("give")) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return Bukkit.getOnlinePlayers().stream().map(player -> player.getName())
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("give")) {
            String prefix = args[2].toLowerCase(Locale.ROOT);
            return List.of("camera", "cinema", "roll").stream().filter(value -> value.startsWith(prefix)).toList();
        }
        return List.of();
    }
}
