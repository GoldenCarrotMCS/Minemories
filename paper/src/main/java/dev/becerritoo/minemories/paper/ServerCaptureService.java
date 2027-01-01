package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.PhotoProfile;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Player;

import javax.imageio.ImageIO;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** 串行处理 Paper 代拍请求：主线程采样，后台渲染和投递，主线程发放地图。 */
final class ServerCaptureService implements AutoCloseable {
    private final MinemoriesPlugin plugin;
    private final Settings settings;
    private final PhotoAssetStore assets;
    private final CameraService cameras;
    private final UploadRateLimiter rateLimiter;
    private final DiscordDelivery discord;
    private final ArrayDeque<PendingCapture> queue = new ArrayDeque<>();
    private final Set<UUID> scheduledPlayers = new HashSet<>();
    private boolean active;
    private volatile boolean closed;

    ServerCaptureService(MinemoriesPlugin plugin, Settings settings, CameraService cameras,
                         UploadRateLimiter rateLimiter, DiscordDelivery discord) {
        this.plugin = plugin;
        this.settings = settings;
        this.assets = plugin.assets();
        this.cameras = cameras;
        this.rateLimiter = rateLimiter;
        this.discord = discord;
    }

    void request(Player player, CameraStore.CameraRecord camera, PhotoProfile profile, Location anchor, UUID stand, StudioMode mode, int power) {
        if (closed || !settings.serverRendererEnabled()) {
            player.sendMessage("§e服务端代拍暂不可用。");
            return;
        }
        String denied = policy(player, anchor, mode);
        if (denied != null) {
            player.sendMessage("§c" + denied);
            return;
        }
        if (scheduledPlayers.contains(player.getUniqueId())) {
            player.sendMessage("§e上一张照片仍在处理，请稍后再试。");
            return;
        }
        int waiting = queue.size() + (active ? 1 : 0);
        if (waiting >= settings.serverRendererQueue()) {
            player.sendMessage("§e代拍队列已满，请稍后重试。");
            return;
        }
        scheduledPlayers.add(player.getUniqueId());
        queue.addLast(new PendingCapture(player.getUniqueId(), camera.id(), camera.revision(), profile, anchor, stand, mode, power, player, player.getWorld().getUID()));
        if (active) {
            player.sendMessage("§e已加入代拍队列，当前位置：" + queue.size() + "。");
        }
        drain();
    }

    private void drain() {
        if (closed || active) {
            return;
        }
        PendingCapture pending = queue.pollFirst();
        if (pending == null) {
            return;
        }
        Player player = Bukkit.getPlayer(pending.playerId());
        if (player != pending.session() || !player.isOnline() || !pending.world().equals(player.getWorld().getUID())) {
            scheduledPlayers.remove(pending.playerId());
            drain();
            return;
        }
        String denied = policy(player, pending.anchor(), pending.mode());
        if (denied != null) {
            scheduledPlayers.remove(pending.playerId());
            player.sendMessage("§c" + denied);
            drain();
            return;
        }
        if (pending.anchor() != null && !cameras.validTripod(player, pending.anchor(), pending.stand())) {
            finishFailure(pending, "合影机位或器材已失效，未扣电量或卡位。");
            return;
        }
        if (!cameras.stillHeld(player, pending.cameraId(), pending.cameraRevision())
                || !cameras.equipped(player, pending.profile()) || !cameras.studio.flashReady(player, pending.power())) {
            finishFailure(pending, "器材已更换或闪光灯未回电，未扣电量或卡位。");
            return;
        }
        UploadRateLimiter.Result permission = rateLimiter.acquire(player.getUniqueId(),
                player.hasPermission("minemories.bypass.cooldown"), settings.cooldownSeconds(),
                settings.globalUploadsPerMinute(), pending.mode() == null ? 1 : pending.mode().frames);
        if (!permission.allowed()) {
            scheduledPlayers.remove(pending.playerId());
            player.sendMessage("§e拍摄失败：" + permission.reason() + "。");
            drain();
            return;
        }
        active = true;
        sample(pending, 0, new ArrayList<>(), null, pending.profile(), null);
    }

    private void sample(PendingCapture pending, int index, List<BufferedImage> frames,
                        CameraService.CaptureReservation previous, PhotoProfile initial, CameraStore.ShotInfo first) {
        if (closed) return;
        try {
            Player player = pending.session();
            if (!player.isOnline() || player != Bukkit.getPlayer(pending.playerId()) || !player.getWorld().getUID().equals(pending.world())
                    || player.isDead() || player.getGameMode() == org.bukkit.GameMode.SPECTATOR
                    || policy(player, pending.anchor(), pending.mode()) != null || !cameras.equipped(player, initial)) {
                finishFailure(pending, "拍摄条件已变更，已停止拍摄。");
                return;
            }
            boolean burst = pending.mode() == StudioMode.BURST;
            PhotoProfile profile = burst && index > 0 ? cameras.studioProfile(player, pending.cameraId()) : initial;
            CameraService.CaptureReservation shot = previous;
            if (index == 0 || burst) {
                shot = cameras.reserveDirect(player, pending.cameraId(), pending.cameraRevision() + index).orElse(null);
                if (shot == null) {
                    finishFailure(pending, "机身状态已变更，已停止拍摄。");
                    return;
                }
            } else if (!cameras.stillHeld(player, pending.cameraId(), pending.cameraRevision() + 1)) {
                finishFailure(pending, "请在曝光期间保持手持同一台相机。");
                return;
            }
            renderSample(player, pending, index, frames, shot, profile, first);
        } catch (RuntimeException failure) {
            plugin.getLogger().warning("曝光失败：" + safeMessage(failure));
            finishFailure(pending, "无法继续曝光，请稍后重试。");
        }
    }

    private void renderSample(Player player, PendingCapture pending, int index, List<BufferedImage> frames,
                              CameraService.CaptureReservation shot, PhotoProfile profile, CameraStore.ShotInfo first) {
        Location location = pending.anchor() == null ? player.getLocation() : pending.anchor();
        UUID worldId = player.getWorld().getUID();
        String playerName = player.getName();
        boolean publish = pending.publishable() && Access.SHARE.allowed(player) && settings.serverRendererPublish() && discord != null;
        String discordId = publish ? plugin.discordId(player) : null;
        boolean bypassCooldown = player.hasPermission("minemories.bypass.cooldown");
        TicketService.LocationSnapshot locationSnapshot = publish ? new TicketService.LocationSnapshot(
                location.getWorld().getName(), location.getBlockX(), location.getBlockY(), location.getBlockZ()) : null;
        List<ServerSceneRenderer.Light> lights = pending.mode() != null || pending.anchor() != null
                ? cameras.studio.lights(player, pending.anchor(), index == 0 ? pending.power() : 0) : List.of();
        CameraStore.ShotInfo info;
        ServerSceneRenderer.Scene scene;
        try {
            // 堆栈合成沿用第一帧的时间与核验结果。连拍每张都是独立快门。
            info = first != null ? first : cameras.shotInfo(player,
                    pending.anchor() == null ? player.getEyeLocation() : location, profile, true);
            scene = ServerSceneRenderer.capture(player, settings, pending.anchor(),
                    pending.anchor() == null ? Set.of() : cameras.studio.consumeGuests(player), profile);
        } catch (RuntimeException exception) {
            finishFailure(pending, "无法读取拍摄场景，请稍后重试。");
            return;
        }
        try {
            if (index == 0 || pending.mode() == StudioMode.BURST || pending.mode() == StudioMode.DOUBLE) {
                player.getWorld().playSound(location, Sound.BLOCK_DISPENSER_LAUNCH, 0.9f, 1.7f);
            }
            Location eye = pending.anchor() == null ? player.getEyeLocation() : pending.anchor().clone();
            if (pending.mode() == null || index == 0 && pending.power() > 0) {
                player.getWorld().spawnParticle(Particle.FLASH, eye.add(eye.getDirection().multiply(0.45)), 1, org.bukkit.Color.WHITE);
            }
        } catch (RuntimeException visualFailure) {
            plugin.getLogger().warning("No se pudo mostrar el efecto de cámara: "
                    + safeMessage(visualFailure));
        }
        if (index == 0) player.sendMessage(pending.mode() == StudioMode.DOUBLE
                ? "§6首次曝光完成，请在两秒内重新构图。" : "§e正在处理照片…");
        long sampled = System.nanoTime();

        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            RenderResult result;
            try {
                long started = System.nanoTime();
                frames.add(ServerSceneRenderer.frame(scene, profile, lights));
                StudioMode mode = pending.mode();
                if (mode != null && mode != StudioMode.BURST && index + 1 < mode.frames) {
                    next(pending, index, frames, shot, profile, sampled, info);
                    return;
                }
                BufferedImage photo = mode == null ? frames.getFirst() : mode.merge(frames);
                if (mode == null || mode == StudioMode.SINGLE || mode == StudioMode.BURST)
                    dev.becerritoo.minemories.common.CameraMotion.handHeld(photo, profile.optics(), pending.anchor() != null);
                ServerSceneRenderer.Rendered rendered = ServerSceneRenderer.develop(photo, profile);
                if (closed) return;
                DiscordDelivery.Result delivery = new DiscordDelivery.Result(true, "");
                byte[] pixels = rendered.mapPixels();
                int imageBytes = pixels.length;
                boolean archiveFailed = false;
                if (settings.serverRendererGiveMap()) {
                    byte[] mural = ServerSceneRenderer.mural(photo);
                    if (closed) return;
                    cameras.saveMural(shot.photoId(), mural);
                    archiveFailed = !assets.tryPersistRender(shot.photoId(), photo, plugin.getLogger());
                }
                // 工作室和合影直接交付地图，不受 Discord 图片尺寸或上传限制影响。
                if (publish) {
                    byte[] png = encodePng(ServerSceneRenderer.share(photo, settings.serverRendererUpscale()));
                    var image = ImageSanitizer.sanitize(png, "image/png", settings);
                    imageBytes = image.bytes().length;
                    if (closed) return;
                    delivery = discord.send(settings, new TicketService.PhotoTicket(
                            pending.playerId(), playerName,
                            System.currentTimeMillis() + settings.ticketLifetimeSeconds() * 1000L,
                            locationSnapshot, discordId, bypassCooldown, true, null), image, "", false);
                }
                long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;
                result = new RenderResult(true, pixels, imageBytes,
                        elapsedMillis, publish, delivery, archiveFailed);
            } catch (IOException | RuntimeException exception) {
                result = new RenderResult(false, null, 0, 0, publish,
                        new DiscordDelivery.Result(false, safeMessage(exception)), false);
            }
            if (closed || !plugin.isEnabled()) return;
            RenderResult completed = result;
            Bukkit.getScheduler().runTask(plugin, () -> complete(
                    pending, shot, worldId, location, playerName, completed, info, index, sampled));
        });
    }

    private void next(PendingCapture pending, int index, List<BufferedImage> frames,
                      CameraService.CaptureReservation shot, PhotoProfile profile, long sampled, CameraStore.ShotInfo first) {
        if (closed || !plugin.isEnabled()) return;
        long elapsedTicks = (System.nanoTime() - sampled) / 50_000_000;
        Bukkit.getScheduler().runTaskLater(plugin, () -> sample(pending, index + 1, frames, shot, profile, first),
                Math.max(1, pending.mode().ticks - elapsedTicks));
    }

    private void complete(PendingCapture pending, CameraService.CaptureReservation shot, UUID worldId,
                          Location location, String playerName, RenderResult result, CameraStore.ShotInfo info, int index, long sampled) {
        boolean more = false;
        try {
            if (closed) {
                return;
            }
            Player player = Bukkit.getPlayer(pending.playerId());
            if (!result.rendered()) {
                if (player != null) {
                    player.sendMessage("§c照片处理失败，请联系管理员。");
                }
                plugin.getLogger().warning("Falló el render fotográfico de " + playerName + ": "
                        + result.delivery().reason());
                return;
            }
            boolean print = settings.serverRendererGiveMap();
            World world = Bukkit.getWorld(worldId);
            boolean printed = print && world != null && cameras.deliverPrint(player, location, shot.photoId(),
                    result.mapPixels(), playerName, pending.caption(), shot.stock(), info);
            DeliveryResult status = DeliveryResult.of(print, printed, result.published(), result.delivery(), shot.stock());
            if (printed || result.published() && result.delivery().success())
                cameras.commissions.delivered(pending.playerId(), shot.photoId(), info);
            if (player != null) player.sendMessage((status.success() ? "§a" : "§e") + status.message()
                    + (result.archiveFailed() ? " 真彩副本未保存。" : ""));
            plugin.getLogger().info("Render fotográfico de " + playerName + ": "
                    + result.elapsedMillis() + " ms, " + humanBytes(result.imageBytes())
                    + (result.published() ? ", Discord=" + result.delivery().success() : "") + ".");
            if (printed && pending.mode() == StudioMode.BURST && index + 1 < pending.mode().frames) {
                next(pending, index, new ArrayList<>(), null, pending.profile(), sampled, null);
                more = true;
            }
        } finally {
            if (!more) {
                active = false;
                scheduledPlayers.remove(pending.playerId());
                drain();
            }
        }
    }

    private void finishFailure(PendingCapture pending, String reason) {
        Player player = Bukkit.getPlayer(pending.playerId());
        if (player != null) {
            player.sendMessage("§c" + reason);
        }
        active = false;
        scheduledPlayers.remove(pending.playerId());
        drain();
    }

    private String policy(Player player, Location anchor, StudioMode mode) {
        boolean allowPublish = anchor == null && mode == null;
        if (anchor != null && !Access.REMOTE.allowed(player)) return "缺少三脚架权限。";
        if (mode != null && !Access.STUDIO.allowed(player)) return "缺少工作室权限。";
        if (!Access.CAMERA.allowed(player) || !Access.SHOOT.allowed(player)) {
            return "你没有拍摄权限。";
        }
        if (plugin.isBanned(player.getUniqueId())) {
            return "当前账号已被限制使用摄影服务。";
        }
        if (settings.requireAuthMe() && !plugin.isAuthenticated(player)) {
            return "请先登录再拍摄。";
        }
        if (!settings.serverRendererGiveMap() && !(allowPublish && settings.serverRendererPublish()
                && discord != null && Access.SHARE.allowed(player)))
            return "没有可用的相纸或发布目的地，未扣电量或卡位。";
        if (allowPublish && Access.SHARE.allowed(player) && settings.serverRendererPublish() && discord != null
                && settings.requireDiscordLink() && plugin.discordId(player) == null) {
            return "请先通过 DiscordSRV 绑定账号再发布。";
        }
        return null;
    }

    private static byte[] encodePng(java.awt.image.BufferedImage image) throws IOException {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (!ImageIO.write(image, "png", output)) {
                throw new IOException("no hay codificador PNG disponible");
            }
            return output.toByteArray();
        }
    }

    private static String safeMessage(Throwable throwable) {
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? "error interno de renderizado" : message;
    }

    private static String humanBytes(int bytes) {
        return Math.max(1, Math.round(bytes / 1024.0f)) + "K";
    }

    boolean busy() {
        return active || !queue.isEmpty();
    }

    @Override
    public void close() {
        closed = true;
        queue.clear();
        scheduledPlayers.clear();
    }

    private record PendingCapture(UUID playerId, UUID cameraId, long cameraRevision, PhotoProfile profile,
                                  Location anchor, UUID stand, StudioMode mode, int power, Player session, UUID world) {
        boolean publishable() { return anchor == null && mode == null; }
        String caption() {
            if (anchor != null) return "好友合影";
            return mode == null ? "" : mode.label;
        }
    }

    private record RenderResult(boolean rendered, byte[] mapPixels, int imageBytes, long elapsedMillis,
                                boolean published, DiscordDelivery.Result delivery, boolean archiveFailed) {
        RenderResult {
            mapPixels = mapPixels == null ? null : mapPixels.clone();
        }

        @Override
        public byte[] mapPixels() {
            return mapPixels == null ? null : mapPixels.clone();
        }
    }
}
