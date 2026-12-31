package dev.becerritoo.minemories.paper;

import org.bukkit.permissions.Permissible;

/** 玩家操作保留旧 use 总开关。管理命令独立授权，旧 admin 由 plugin.yml 继承。 */
enum Access {
    USE("use"),
    CAMERA("camera"),
    CRAFT("camera.craft"),
    BODY("camera.body"),
    FILM("camera.film"),
    SHOOT("photo.shoot"),
    STORE("photo.save"),
    VIEW("photo.view"),
    NOTE("photo.note"),
    PRESS("press"),
    EDITOR("admin.press"),
    CAPSULE("capsule"),
    FESTIVAL("festival"),
    GIFT("photo.gift"),
    DEVELOP("darkroom.develop"),
    ENLARGE("darkroom.enlarge"),
    COPY("darkroom.copy"),
    ALBUM("album"),
    SIZE("wall.size"),
    PLACE("wall.place"),
    REMOVE("wall.remove"),
    STUDIO("studio"),
    REMOTE("studio.remote"),
    CHALLENGE("task.challenge"),
    COMMISSION("task.commission"),
    CAREER("task.career"),
    SHARE("share.discord"),
    RECORD("video.record"),
    UPLOAD("video.upload"),
    PLAY("video.play"),
    STATUS("admin.status"),
    RELOAD("admin.reload"),
    BAN("admin.ban"),
    UNBAN("admin.unban"),
    GIVE("admin.give"),
    PAYOUT("admin.payout"),
    WALL_ADMIN("admin.wall"),
    VIDEO_ADMIN("admin.video");

    final String node;

    Access(String suffix) { node = "minemories." + suffix; }

    boolean allowed(Permissible sender) {
        return sender != null && (this == USE || node.startsWith("minemories.admin.") || USE.allowed(sender))
                && sender.hasPermission(node);
    }

    boolean require(org.bukkit.command.CommandSender sender) {
        if (allowed(sender)) return true;
        sender.sendMessage("§c没有操作权限 · " + node);
        return false;
    }

    static boolean photoUpload(Permissible sender, boolean capture, boolean publish) {
        return STORE.allowed(sender) && (!publish || SHARE.allowed(sender))
                && (!capture || CAMERA.allowed(sender) && SHOOT.allowed(sender));
    }

    static boolean videoUpload(Permissible sender) {
        return RECORD.allowed(sender) && UPLOAD.allowed(sender);
    }

    static Access command(String name) {
        return switch (name) {
            case "menu", "consent" -> USE;
            case "camera" -> CAMERA;
            case "info", "view" -> VIEW;
            case "album" -> ALBUM;
            case "note" -> NOTE;
            case "press" -> PRESS;
            case "capsule" -> CAPSULE;
            case "festival" -> FESTIVAL;
            case "gift" -> GIFT;
            case "shoot", "capture" -> SHOOT;
            case "shutter" -> REMOTE;
            case "studio" -> STUDIO;
            case "size" -> SIZE;
            case "challenge" -> CHALLENGE;
            case "commission" -> COMMISSION;
            case "status" -> STATUS;
            case "reload" -> RELOAD;
            case "ban" -> BAN;
            case "unban" -> UNBAN;
            case "give" -> GIVE;
            case "payout" -> PAYOUT;
            default -> null;
        };
    }
}
