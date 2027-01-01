package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.PhotoProfile;
import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.common.Video;
import net.momirealms.craftengine.bukkit.api.CraftEngineItems;
import net.momirealms.craftengine.bukkit.api.event.CraftEngineReloadEvent;
import org.bukkit.Bukkit;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.jetbrains.annotations.NotNull;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Paper 入口，管理插件生命周期、通道分发、票据授权及可选集成。 */
public final class MinemoriesPlugin extends JavaPlugin implements PluginMessageListener, Listener {
    private final Set<UUID> onlinePlayers = ConcurrentHashMap.newKeySet();
    private final TicketService tickets = new TicketService();
    private final UploadRateLimiter rateLimiter = new UploadRateLimiter();
    private final DiscordWebhook webhook = new DiscordWebhook();
    private Settings settings;
    Career.Rules career;
    private CameraItems items;
    private MinecraftUploadService uploadService;
    private PhotoAssetStore assets;
    private DiscordSrvBridge discordSrv;
    private DiscordDelivery discordDelivery;
    private AuthMeBridge authMe;
    private BanStore bans;
    private CameraService cameras;
    ProjectionService projections;
    private ServerCaptureService serverCapture;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        bans = new BanStore(getDataFolder(), getLogger());
        getServer().getMessenger().registerIncomingPluginChannel(this, Protocol.CHANNEL, this);
        getServer().getMessenger().registerOutgoingPluginChannel(this, Protocol.CHANNEL);
        getServer().getPluginManager().registerEvents(this, this);
        onlinePlayers.addAll(Bukkit.getOnlinePlayers().stream().map(Player::getUniqueId).toList());

        PluginCommand command = getCommand("minemories");
        if (command != null) {
            var handler = new MinemoriesCommand(this);
            command.setExecutor(handler);
            command.setTabCompleter(handler);
        }
        reloadAll();
        // 若 CE 在本插件之前已完成加载，不必等管理员再次重载资源包。
        Bukkit.getScheduler().runTask(this, () -> {
            if (items == null) refreshCraftEngineItems(false);
        });
    }

    @EventHandler
    public void onCraftEngineReady(CraftEngineReloadEvent event) {
        refreshCraftEngineItems(true);
    }

    private void refreshCraftEngineItems(boolean reloaded) {
        try {
            if (!reloaded && CraftEngineItems.byId("minemories:camera") == null) return;
            CameraItems candidate = CameraItems.load();
            items = candidate;
            if (cameras != null) cameras.refreshItems(candidate);
            else if (uploadReady()) startCameraService();
        } catch (RuntimeException | LinkageError error) {
            getLogger().severe("CraftEngine: " + error.getMessage() + ". Revisa el paquete y usa /ce reload all.");
        }
    }

    @Override
    public void onDisable() {
        stopUploadService();
        if (assets != null) { assets.close(); assets = null; }
        stopCameraService();
        tickets.clear();
        onlinePlayers.clear();
        getServer().getMessenger().unregisterIncomingPluginChannel(this);
        getServer().getMessenger().unregisterOutgoingPluginChannel(this);
    }

    boolean reloadAll() {
        YamlConfiguration config = new YamlConfiguration();
        try {
            config.load(new java.io.File(getDataFolder(), "config.yml"));
        } catch (java.io.IOException | InvalidConfigurationException error) {
            getLogger().severe("No se pudo leer config.yml: " + error.getMessage());
            return false;
        }
        Career.Rules rules;
        try { rules = Career.Rules.load(config); }
        catch (IllegalArgumentException error) {
            getLogger().warning(error.getMessage());
            return false;
        }
        Settings candidate = Settings.load(config);
        if (candidate.validationError() != null) {
            getLogger().warning("Revisa config.yml: " + candidate.validationError());
            return false;
        }
        if (activeTransfers() > 0 || (serverCapture != null && serverCapture.busy())
                || (cameras != null && (cameras.commissions.payouts.busy() || cameras.community.busy()))
                || (projections != null && projections.busy())) {
            getLogger().warning("仍有照片、短片或委托报酬在处理，请稍后再重载。");
            return false;
        }
        stopUploadService();
        if (assets != null) { assets.close(); assets = null; }
        stopCameraService();
        tickets.clear();
        career = rules;
        settings = candidate;
        reloadServices();
        if (items != null) startCameraService();
        return true;
    }

    private void reloadServices() {
        discordSrv = new DiscordSrvBridge(getServer().getPluginManager(), getLogger(),
                settings.discordSrvChannelId());
        authMe = new AuthMeBridge(getServer().getPluginManager(), getLogger());
        if (discordSrv.detected()) {
            if (!discordSrv.deliveryAvailable()) {
                getLogger().warning("Minemories no está listo: " + discordSrv.deliveryError()
                        + ". Revisa discordsrv.channel-id y los permisos del bot.");
                getLogger().warning("Las Instax aún podrán imprimirse, pero no publicarse en Discord.");
            } else {
                discordDelivery = discordSrv;
            }
        } else if (settings.webhookAvailable()) {
            discordDelivery = webhook;
        } else {
            getLogger().warning("No hay destino Discord; las cámaras sólo imprimirán las Instax.");
        }
        if (settings.requireDiscordLink() && !discordSrv.available()) {
            getLogger().warning("Se exige vinculación con DiscordSRV, pero DiscordSRV no está disponible; no se emitirán tickets.");
        }
        if (assets == null) assets = new PhotoAssetStore(getDataFolder().toPath());
        uploadService = new MinecraftUploadService(this, settings, tickets, rateLimiter, discordDelivery, assets);
        getLogger().info("Transporte de fotografías activo mediante la conexión de Minecraft; destino: "
                + (discordDelivery == null ? "solo impresiones Instax" : discordDelivery.description()) + ".");
    }

    private void startCameraService() {
        if (!settings.cameraEnabled()) {
            return;
        }
        try {
            // 驱动在部分插件类加载器里不会被 DriverManager 自动发现。
            Class.forName("org.sqlite.JDBC");
            cameras = new CameraService(this, items);
            projections = new ProjectionService(this, cameras.wall);
            getServer().getPluginManager().registerEvents(cameras, this);
            if (settings.serverRendererEnabled()) {
                serverCapture = new ServerCaptureService(this, settings, cameras, rateLimiter, discordDelivery);
            }
            getLogger().info("Cámaras físicas activas: " + settings.cameraDurability()
                    + " disparos base, batería, tarjeta y protección contra duplicados; captura="
                    + settings.cameraCaptureMode() + ".");
        } catch (ClassNotFoundException | LinkageError error) {
            stopCameraService();
            getLogger().severe("Comprueba SQLite JDBC y CraftEngine 26.11: " + error);
        } catch (RuntimeException exception) {
            stopCameraService();
            getLogger().severe("No se pudo iniciar el sistema de cámaras: " + exception.getMessage());
        }
    }

    private void stopCameraService() {
        if (projections != null) { projections.close(); projections = null; }
        if (serverCapture != null) {
            serverCapture.close();
            serverCapture = null;
        }
        if (cameras != null) {
            HandlerList.unregisterAll(cameras);
            cameras.close();
            cameras = null;
        }
    }

    private void stopUploadService() {
        if (uploadService != null) {
            uploadService.close();
            uploadService = null;
        }
        discordDelivery = null;
    }

    @Override
    public void onPluginMessageReceived(@NotNull String channel, @NotNull Player player, byte @NotNull [] payload) {
        if (!Protocol.CHANNEL.equals(channel) || payload.length > Protocol.MAX_PACKET_BYTES) {
            return;
        }
        int opcode;
        try {
            opcode = Protocol.opcode(payload);
        } catch (Protocol.ProtocolException ignored) {
            return;
        }
        if (opcode >= Video.HELLO && opcode <= Video.SELECT) {
            if (projections != null) projections.receive(player, payload);
        } else if (opcode == Protocol.WALL_REQUEST || opcode == Protocol.PRINT_REQUEST) {
            if (cameras != null && assets != null) cameras.wall.transfers.request(player, payload, assets);
        } else if (opcode == Protocol.LOCAL_SAVE) {
            if (cameras == null) return;
            try {
                var shot = cameras.authorize(player, Protocol.decodeLocalSave(payload))
                        .flatMap(session -> cameras.reserveDirect(player, session.cameraId(), session.cameraRevision()));
                if (shot.isEmpty()) player.sendMessage("§e本地文件已保存，拍摄会话失效，未登记卡位。");
            } catch (Protocol.ProtocolException ignored) { }
        } else if (opcode == Protocol.REQUEST_TICKET) {
            Protocol.TicketRequest request;
            try {
                request = Protocol.decodeRequest(payload);
            } catch (Protocol.ProtocolException ignored) {
                return;
            }
            Protocol.TicketResponse response = issueTicket(player, request);
            player.sendPluginMessage(this, Protocol.CHANNEL, Protocol.encodeResponse(response));
        } else if (opcode == Protocol.REAR_CONTROL) {
            if (cameras == null) return;
            try {
                cameras.rearControl(player, Protocol.decodeRearControl(payload));
            } catch (Protocol.ProtocolException ignored) {
                return;
            }
        } else if (opcode == Protocol.CAMERA_PANEL) {
            if (cameras != null && payload.length == 2) cameras.requestPanel(player);
        } else if (opcode == Protocol.DIAL_EDIT || opcode == Protocol.CAMERA_DIAL) {
            if (cameras == null) return;
            try {
                if (opcode == Protocol.DIAL_EDIT) cameras.editDials(player, Protocol.decodeEdit(payload));
                else cameras.adjust(player, Protocol.decodeDial(payload));
            } catch (Protocol.ProtocolException ignored) {
                return;
            }
        } else if (opcode == Protocol.CAMERA_SHUTTER) {
            try {
                Protocol.decodeCameraShutter(payload);
            } catch (Protocol.ProtocolException ignored) {
                return;
            }
            if (cameras != null) {
                cameras.fireShutter(player);
            }
        } else if (uploadService != null) {
            uploadService.handle(player, payload);
        }
    }

    /** 核对玩家状态；票据仅绑定会话，传输获准后才结算曝光。 */
    private Protocol.TicketResponse issueTicket(Player player, Protocol.TicketRequest request) {
        long requestId = request.requestId();
        if (uploadService == null) {
            return Protocol.TicketResponse.denied(requestId, "服务器尚未完成摄影服务配置。");
        }
        if (!Access.photoUpload(player, request.cameraCapture(), request.publishToDiscord())) {
            return Protocol.TicketResponse.denied(requestId, "你没有发布照片的权限。");
        }
        if (bans.contains(player.getUniqueId())) {
            return Protocol.TicketResponse.denied(requestId, "当前账号已被限制使用摄影服务。");
        }
        if (settings.requireAuthMe() && !authMe.isAuthenticated(player)) {
            return Protocol.TicketResponse.denied(requestId, "请先登录再发布。");
        }
        String discordId = discordSrv.discordId(player.getUniqueId());
        if (request.publishToDiscord() && settings.requireDiscordLink() && discordId == null) {
            String reason = discordSrv.available()
                    ? "请先通过 DiscordSRV 绑定账号再发布。"
                    : "Discord 绑定服务暂不可用。";
            return Protocol.TicketResponse.denied(requestId, reason);
        }
        if (request.publishToDiscord() && discordDelivery == null) {
            return Protocol.TicketResponse.denied(requestId, "暂无可用的 Discord 发布目标。");
        }
        CameraService.CaptureSession capture = null;
        if (request.cameraCapture()) {
            if (cameras == null) {
                return Protocol.TicketResponse.denied(requestId, "相机服务暂不可用。");
            }
            var authorized = cameras.authorize(player, request.captureToken());
            if (authorized.isEmpty()) {
                return Protocol.TicketResponse.denied(requestId,
                        "拍摄会话已过期或相机已失效。");
            }
            capture = authorized.get();
        } else if (settings.requireCameraForServer()) {
            return Protocol.TicketResponse.denied(requestId,
                    "请使用已登记的 Minemories 相机拍摄。");
        }
        TicketService.IssuedTicket issued = tickets.issue(player, settings.ticketLifetimeSeconds(), discordId,
                request.publishToDiscord(), capture);
        return new Protocol.TicketResponse(
                requestId,
                true,
                "已授权",
                issued.token(),
                issued.ticket().expiresAtEpochMillis(),
                settings.uploadBytes(request.cameraCapture()),
                settings.targetFileBytes(),
                settings.maxWidth(),
                settings.maxHeight(),
                settings.jpegQuality(),
                settings.cooldownSeconds(),
                settings.maxCaptionCharacters(),
                settings.allowCoordinates(),
                settings.serverName()
        );
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        onlinePlayers.add(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        onlinePlayers.remove(playerId);
        if (projections != null) projections.quit(event.getPlayer());
        if (cameras != null) cameras.wall.transfers.quit(playerId);
        tickets.invalidate(playerId);
        if (uploadService != null) {
            uploadService.invalidate(playerId);
        }
    }

    boolean isPlayerOnline(UUID playerId) {
        return onlinePlayers.contains(playerId);
    }

    boolean isBanned(UUID playerId) {
        return bans.contains(playerId);
    }

    void messagePlayer(UUID playerId, String message) {
        Player player = Bukkit.getPlayer(playerId);
        if (player != null && player.isOnline()) {
            player.sendMessage(message);
        }
    }

    PhotoAssetStore assets() { return assets; }

    Settings settings() {
        return settings;
    }

    BanStore bans() {
        return bans;
    }

    boolean uploadReady() {
        return uploadService != null;
    }

    int activeTransfers() {
        return uploadService == null ? 0 : uploadService.activeTransfers();
    }

    boolean discordSrvAvailable() {
        return discordSrv != null && discordSrv.available();
    }

    String discordDeliveryDescription() {
        return discordDelivery == null ? "不可用" : discordDelivery.description();
    }

    CameraService cameras() {
        return cameras;
    }

    void requestServerCapture(Player player, CameraStore.CameraRecord camera, PhotoProfile profile, org.bukkit.Location anchor, UUID stand) {
        if (serverCapture == null) {
            player.sendMessage("§e服务端代拍暂不可用。");
            return;
        }
        serverCapture.request(player, camera, profile, anchor, stand, null, 0);
    }

    void requestStudio(Player player, CameraStore.CameraRecord camera, PhotoProfile profile, StudioMode mode, int power) {
        if (serverCapture == null) player.sendMessage("§e服务端代拍暂不可用。");
        else serverCapture.request(player, camera, profile, null, null, mode, power);
    }

    boolean isAuthenticated(Player player) {
        return authMe == null || authMe.isAuthenticated(player);
    }

    String discordId(Player player) {
        return discordSrv == null ? null : discordSrv.discordId(player.getUniqueId());
    }
}

