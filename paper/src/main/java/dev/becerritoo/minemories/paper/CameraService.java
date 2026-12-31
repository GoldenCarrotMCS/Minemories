package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.CameraBody;
import dev.becerritoo.minemories.common.CaptureSettings;
import dev.becerritoo.minemories.common.DialLimiter;
import dev.becerritoo.minemories.common.PhotoProfile;
import dev.becerritoo.minemories.common.FilmStock;
import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.common.MapPaletteCodec;
import com.destroystokyo.paper.event.inventory.PrepareResultEvent;
import io.papermc.paper.event.player.CartographyItemEvent;
import io.papermc.paper.event.player.PlayerStopUsingItemEvent;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.ItemDespawnEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemMendEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.CartographyInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.inventory.recipe.CraftingBookCategory;
import org.bukkit.map.MapView;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/** 处理相机与胶卷的物品事件、拍摄会话、地图打印及制图台操作。 */
final class CameraService implements Listener, AutoCloseable {
    private static final String KIND_CAMERA = "camera";
    private static final String KIND_ROLL = "roll";
    private static final String KIND_BROKEN_CAMERA = "broken_camera";
    private static final String KIND_BROKEN_ROLL = "broken_roll";
    private final MinemoriesPlugin plugin;
    private CameraItems items;
    final Studio studio;
    final PhotoWall wall;
    final PhotoViewer viewer;
    final CommunityService community;
    final WeeklyChallengeService challenges;
    final PhotoCommissionService commissions;
    CameraItems items() { return items; }
    private static final Map<FilmStock, Material> EMULSIONS = Map.of(FilmStock.DAYLIGHT, Material.SUNFLOWER,
            FilmStock.PORTRAIT, Material.GOLDEN_CARROT, FilmStock.MONO, Material.AMETHYST_SHARD);
    private static final List<String> STUDIO_RECIPES = java.util.stream.Stream.concat(
            java.util.stream.Stream.of("studio_darkroom", "studio_album", "studio_remote"),
            java.util.Arrays.stream(CameraItems.Gear.values()).filter(g -> g.ingredient != null).map(g -> g.id)).toList();
    private final CameraPanel panel;
    private final Map<UUID, org.bukkit.scheduler.BukkitTask> timers = new java.util.HashMap<>();
    private static final Map<Integer, Material> GLASS = Map.of(24, Material.QUARTZ, 100, Material.ECHO_SHARD,
            50, Material.AMETHYST_SHARD,
            85, Material.GOLDEN_CARROT, 135, Material.DIAMOND, 200, Material.NETHERITE_SCRAP);
    private static final Map<PhotoProfile.Lens, Material> TINTS = Map.of(
            PhotoProfile.Lens.AMBER, Material.HONEYCOMB, PhotoProfile.Lens.SILVER, Material.IRON_INGOT,
            PhotoProfile.Lens.POLAR, Material.PRISMARINE_CRYSTALS, PhotoProfile.Lens.FADE, Material.PINK_DYE);

    private NamespacedKey lensKey(PhotoProfile.Lens lens) {
        return key("lens_" + lens.name().toLowerCase(java.util.Locale.ROOT));
    }

    private final CameraStore store;
    private final ItemSecurity security;
    private final NamespacedKey cameraRecipe, cinemaRecipe;
    private final NamespacedKey rollRecipe;
    private final NamespacedKey kindKey;
    private final NamespacedKey idKey;
    private final NamespacedKey revisionKey;
    private final NamespacedKey stateKey;
    private final NamespacedKey damageKey;
    private final NamespacedKey maximumKey;
    private final NamespacedKey exposuresKey;
    private final NamespacedKey capacityKey;
    private final NamespacedKey keyIdKey;
    private final NamespacedKey signatureKey;
    private final NamespacedKey repairTargetKey;
    private final NamespacedKey enlargementPreviewKey;
    private final NamespacedKey copyPreviewKey;
    private final SecureRandom random = new SecureRandom();
    /** 按拍摄令牌查找会话；反向索引用于替换同一玩家的旧会话。 */
    private final Map<String, CaptureSession> captures = new ConcurrentHashMap<>();
    private final Map<UUID, String> captureByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastControl = new java.util.HashMap<>();
    private final Map<UUID, Long> lastPanel = new java.util.HashMap<>();
    private final Map<UUID, DialLimiter> dialLimits = new java.util.HashMap<>();
    record RearSession(int session, int slot, AimSession aim) {
        boolean accepts(Protocol.RearControl request) {
            return session == request.session() && slot == request.slot();
        }

        boolean ownsUse(int heldSlot, UUID camera, long revision, long now) {
            return slot == heldSlot && aim.matches(camera, revision, now);
        }
    }
    private final Map<UUID, RearSession> rear = new java.util.HashMap<>();
    private final Map<UUID, AimSession> aiming = new ConcurrentHashMap<>();

    CameraService(MinemoriesPlugin plugin, CameraItems items) {
        this.items = items;
        this.panel = new CameraPanel(plugin);
        this.plugin = plugin;
        this.security = ItemSecurity.load(plugin.getDataFolder(), plugin.getLogger());
        this.store = new CameraStore(plugin.getDataFolder());
        this.challenges = new WeeklyChallengeService(plugin, store);
        this.commissions = new PhotoCommissionService(plugin, store);
        this.cameraRecipe = key("camera_recipe");
        this.cinemaRecipe = key("mira_c_recipe");
        this.rollRecipe = key("roll_recipe");
        this.kindKey = key("item_kind");
        this.idKey = key("item_id");
        this.revisionKey = key("revision");
        this.stateKey = key("state");
        this.damageKey = key("damage");
        this.maximumKey = key("maximum");
        this.exposuresKey = key("exposures");
        this.capacityKey = key("capacity");
        this.keyIdKey = key("signature_key");
        this.signatureKey = key("signature");
        this.repairTargetKey = key("repair_target");
        this.enlargementPreviewKey = key("enlargement_preview");
        this.copyPreviewKey = key("copy_preview");
        studio = new Studio(plugin, this, store);
        restorePrints();
        viewer = new PhotoViewer(plugin, this, store);
        wall = new PhotoWall(plugin, this, store);
        community = new CommunityService(plugin, this, store);
        try {
            registerRecipes();
            Bukkit.getPluginManager().registerEvents(panel, plugin);
            Bukkit.getPluginManager().registerEvents(studio, plugin);
            Bukkit.getPluginManager().registerEvents(wall, plugin);
            Bukkit.getOnlinePlayers().forEach(player -> {
                discoverRecipes(player);
                migrateInventory(player);
                deliverPendingTiles(player);
            });
        } catch (RuntimeException | LinkageError error) {
            close();
            throw error;
        }
    }

    private NamespacedKey key(String value) {
        return new NamespacedKey(plugin, value);
    }

    void refreshItems(CameraItems templates) {
        items = templates;
        registerRecipes();
        Bukkit.getOnlinePlayers().forEach(this::discoverRecipes);
    }

    private void registerRecipes() {
        Bukkit.removeRecipe(cameraRecipe);
        Bukkit.removeRecipe(cinemaRecipe);
        Bukkit.removeRecipe(rollRecipe);
        EMULSIONS.keySet().forEach(stock -> Bukkit.removeRecipe(key(stock.id)));
        STUDIO_RECIPES.forEach(name -> Bukkit.removeRecipe(key(name)));
        Bukkit.removeRecipe(key("tripod"));
        GLASS.keySet().forEach(mm -> Bukkit.removeRecipe(key("prime_" + mm)));
        TINTS.keySet().forEach(lens -> Bukkit.removeRecipe(lensKey(lens)));
        Bukkit.removeRecipe(key("instax_enlargement_recipe"));

        ShapedRecipe camera = new ShapedRecipe(cameraRecipe, cameraTemplate(CameraBody.Model.MIRA_01));
        camera.shape("GTG", "CSC", "RDL");
        camera.setIngredient('G', Material.GOLD_INGOT);
        camera.setIngredient('T', Material.TINTED_GLASS);
        camera.setIngredient('C', Material.COPPER_INGOT);
        camera.setIngredient('S', Material.SPYGLASS);
        camera.setIngredient('R', Material.REDSTONE);
        camera.setIngredient('D', Material.DIAMOND);
        camera.setIngredient('L', Material.GLOWSTONE_DUST);
        camera.setGroup("minemories_camera");
        camera.setCategory(CraftingBookCategory.EQUIPMENT);
        Bukkit.addRecipe(camera);

        var cinema = new ShapedRecipe(cinemaRecipe, cameraTemplate(CameraBody.Model.MIRA_C));
        cinema.shape("IOI", "DSD", "CRC");
        cinema.setIngredient('I', Material.IRON_INGOT);
        cinema.setIngredient('O', Material.OBSERVER);
        cinema.setIngredient('D', Material.DIAMOND);
        cinema.setIngredient('S', Material.SPYGLASS);
        cinema.setIngredient('C', Material.COPPER_INGOT);
        cinema.setIngredient('R', Material.REDSTONE_BLOCK);
        cinema.setCategory(CraftingBookCategory.EQUIPMENT);
        Bukkit.addRecipe(cinema);

        ShapedRecipe roll = new ShapedRecipe(rollRecipe, rollTemplate());
        roll.shape("MPM", "IGI", "MRM");
        roll.setIngredient('M', Material.MAP);
        roll.setIngredient('P', Material.PAPER);
        roll.setIngredient('I', Material.INK_SAC);
        roll.setIngredient('G', Material.GLOWSTONE_DUST);
        roll.setIngredient('R', Material.REDSTONE);
        roll.setGroup("minemories_roll");
        roll.setCategory(CraftingBookCategory.MISC);
        Bukkit.addRecipe(roll);
        EMULSIONS.forEach((stock, ingredient) -> {
            ShapedRecipe film = new ShapedRecipe(key(stock.id), items.film(stock).clone());
            film.shape("MPM", "IGI", "MRM");
            film.setIngredient('M', Material.MAP);
            film.setIngredient('P', ingredient);
            film.setIngredient('I', Material.INK_SAC);
            film.setIngredient('G', Material.GLOWSTONE_DUST);
            film.setIngredient('R', Material.REDSTONE);
            Bukkit.addRecipe(film);
        });
        ShapedRecipe album = new ShapedRecipe(key("studio_album"), items.album().clone());
        album.shape("LSL", "PBP", "LSL");
        album.setIngredient('L', Material.LEATHER);
        album.setIngredient('S', Material.STRING);
        album.setIngredient('P', Material.PAPER);
        album.setIngredient('B', Material.BOOK);
        Bukkit.addRecipe(album);
        ShapedRecipe room = new ShapedRecipe(key("studio_darkroom"), items.darkroom().clone());
        room.shape("TRT", "ISI", "CBC");
        room.setIngredient('T', Material.TINTED_GLASS);
        room.setIngredient('R', Material.REDSTONE_TORCH);
        room.setIngredient('I', Material.IRON_INGOT);
        room.setIngredient('S', Material.SPYGLASS);
        room.setIngredient('C', Material.COPPER_INGOT);
        room.setIngredient('B', Material.CAULDRON);
        Bukkit.addRecipe(room);
        ShapedRecipe remote = new ShapedRecipe(key("studio_remote"), items.remote().clone());
        remote.shape(" B ", "CRC", " I ");
        remote.setIngredient('B', Material.STONE_BUTTON);
        remote.setIngredient('C', Material.COPPER_INGOT);
        remote.setIngredient('R', Material.REDSTONE);
        remote.setIngredient('I', Material.IRON_INGOT);
        Bukkit.addRecipe(remote);
        for (var gear : CameraItems.Gear.values()) {
            if (gear.ingredient == null) continue;
            ShapedRecipe kit = new ShapedRecipe(key(gear.id), items.gear(gear).clone());
            kit.shape("CGC", "RAR", " I ");
            kit.setIngredient('C', Material.COPPER_INGOT);
            kit.setIngredient('G', gear == CameraItems.Gear.ZOOM ? Material.SPYGLASS : Material.GLASS);
            kit.setIngredient('R', Material.REDSTONE);
            kit.setIngredient('A', gear.ingredient);
            kit.setIngredient('I', Material.IRON_INGOT);
            Bukkit.addRecipe(kit);
        }
        GLASS.forEach((mm, glass) -> {
            ShapedRecipe prime = new ShapedRecipe(key("prime_" + mm), items.primes().get(mm).clone());
            prime.shape("CGC", "ASA", "CGC");
            prime.setIngredient('C', Material.COPPER_INGOT);
            prime.setIngredient('G', Material.TINTED_GLASS);
            prime.setIngredient('A', glass);
            prime.setIngredient('S', Material.SPYGLASS);
            prime.setCategory(CraftingBookCategory.EQUIPMENT);
            Bukkit.addRecipe(prime);
        });
        ShapedRecipe tripod = new ShapedRecipe(key("tripod"), items.tripod().clone());
        tripod.shape(" R ", "ICI", "S S");
        tripod.setIngredient('R', Material.REDSTONE);
        tripod.setIngredient('I', Material.IRON_INGOT);
        tripod.setIngredient('C', Material.COPPER_INGOT);
        tripod.setIngredient('S', Material.STICK);
        tripod.setCategory(CraftingBookCategory.EQUIPMENT);
        Bukkit.addRecipe(tripod);
        TINTS.forEach((lens, tint) -> {
            ShapedRecipe filter = new ShapedRecipe(lensKey(lens), items.lenses().get(lens).clone());
            filter.shape(" C ", "TGT", " C ");
            filter.setIngredient('C', Material.COPPER_INGOT);
            filter.setIngredient('G', Material.GLASS_PANE);
            filter.setIngredient('T', tint);
            filter.setGroup("minemories_lens");
            filter.setCategory(CraftingBookCategory.EQUIPMENT);
            Bukkit.addRecipe(filter);
        });
    }

    private void discoverRecipes(Player player) {
        player.discoverRecipes(List.of(cameraRecipe, cinemaRecipe, rollRecipe, key("tripod")));
        player.discoverRecipes(EMULSIONS.keySet().stream().map(stock -> key(stock.id)).toList());
        player.discoverRecipes(STUDIO_RECIPES.stream().map(this::key).toList());
        player.discoverRecipes(GLASS.keySet().stream().map(mm -> key("prime_" + mm)).toList());
        player.discoverRecipes(TINTS.keySet().stream().map(this::lensKey).toList());
    }

    private ItemStack cameraTemplate(CameraBody.Model model) {
        ItemStack item = items.camera().clone();
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName("§6" + model.title);
        applyModel(meta, model);
        meta.setLore(List.of(
                model == CameraBody.Model.MIRA_C ? "§7电影机 · 录像需模组与授权" : "§7相机 · 合成预览",
                "§8合成时自动登记",
                "§8主手持相机，使用 /minemories camera 打开面板"
        ));
        meta.setMaxStackSize(1);
        if (meta instanceof Damageable damageable) {
            damageable.setMaxDamage(plugin.settings().cameraDurability());
            damageable.setDamage(0);
        }
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack rollTemplate() {
        ItemStack item = items.film().clone();
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName("§e即时相纸");
        meta.setLore(List.of("§7即时相纸 · 合成预览", "§8合成时自动登记"));
        meta.setMaxStackSize(1);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createCameraItem(CameraBody.Model model) {
        return cameraItem(store.createCamera(plugin.settings().cameraDurability(), model), null);
    }

    ItemStack createRollItem() {
        return rollItem(store.createRoll(plugin.settings().rollCapacity()), null);
    }

    private ItemStack cameraBase(CameraStore.CameraRecord record) {
        return CameraStore.WORN.equals(record.state()) ? items.broken() : items.camera();
    }

    static String cameraName(CameraStore.CameraRecord record) {
        String title = record.body().model().title;
        return CameraStore.WORN.equals(record.state()) ? "§c" + title + " · 已损坏" : "§6" + title;
    }

    static boolean defaultCameraName(String name) {
        return name == null || name.isEmpty() || legacyCameraName(name) || name.equals("§6MIRA 01") || name.equals("§6MIRA 02")
                || name.equals("§6MIRA C") || name.equals("§cMIRA C · 已损坏")
                || name.equals("§cMIRA 01 · 已损坏") || name.equals("§cMIRA 02 · 已损坏");
    }

    static List<String> cameraModelStrings(CameraBody.Model model, List<String> current) {
        var strings = new ArrayList<>(current);
        while (!strings.isEmpty() && ("mira_02".equals(strings.getFirst()) || "mira_c".equals(strings.getFirst())))
            strings.removeFirst();
        if (model == CameraBody.Model.MIRA_C) strings.addFirst("mira_c");
        if (model == CameraBody.Model.MIRA_02) strings.addFirst("mira_02");
        return strings;
    }

    static void applyAppearance(ItemMeta meta, CameraStore.CameraRecord record) {
        String name = cameraName(record);
        meta.setItemName(name);
        if (defaultCameraName(meta.getDisplayName())) meta.setDisplayName(name);
        applyModel(meta, record.body().model());
    }

    private static void applyModel(ItemMeta meta, CameraBody.Model type) {
        // 保留 CE 物品标识和其他组件，只更新资源包读取的型号选择值。
        var model = meta.getCustomModelDataComponent();
        var strings = cameraModelStrings(type, model.getStrings());
        if (!strings.equals(model.getStrings())) {
            model.setStrings(strings);
            meta.setCustomModelDataComponent(model);
        }
    }

    private ItemStack cameraItem(CameraStore.CameraRecord record, ItemStack existing) {
        return cameraItem(record, existing, false);
    }

    private ItemStack cameraItem(CameraStore.CameraRecord record, ItemStack existing, boolean repairPreview) {
        ItemStack item = CameraItems.apply(cameraBase(record), existing);
        item.setAmount(1);
        ItemMeta meta = item.getItemMeta();
        var body = record.body();
        String title = body.model().title;
        applyAppearance(meta, record);
        int remaining = Math.max(0, record.maxDamage() - record.damage());
        // 修订号可能已经提交。即使暂时无法刷新展示数据，也必须写回新签名。
        String exposures;
        try {
            exposures = Integer.toString(store.remainingExposures(record.id()));
        } catch (IllegalStateException error) {
            unavailable(error.getMessage());
            exposures = "?";
        }
        List<String> lore = new ArrayList<>();
        lore.add("§7耐久： §f" + remaining + "§7/§f" + record.maxDamage());
        lore.add("§7剩余曝光： §f" + exposures);
        lore.add("§7快门次数： §f" + record.shutterCount());
        lore.add("§b" + title + " · " + (plugin.settings().bodyResources() ? body.summary() : "机身消耗关闭"));
        if (body.model() == CameraBody.Model.MIRA_C) {
            lore.add("§6电影机 · F 切换照片 · B 宽银幕");
            lore.add("§7录像需 Java 模组与授权 · 1080p60");
        } else lore.add("§8器材面板 → 机身 · " + (plugin.settings().bodyResources() ? "充电 / 换卡 / 升级" : "信息与升级"));
        if (CameraStore.WORN.equals(record.state())) {
            lore.add("§c相机已损坏，请在铁砧上使用金锭修复");
        } else {
            lore.add("§8相机 · 右键背屏 · I 沉浸 · R 器材");
            lore.add("§8旧取景：按住使用键，松开拍摄");
            lore.add("§8潜行使用：设置 / 副手装卷");
            lore.add("§8潜行左键：退卷");
        }
        meta.setLore(lore);
        meta.setMaxStackSize(1);
        if (meta instanceof Damageable damageable) {
            damageable.setMaxDamage(record.maxDamage());
            damageable.setDamage(record.damage());
        }
        PersistentDataContainer data = meta.getPersistentDataContainer();
        clearIdentity(data);
        // 铁砧预览不提前签发新修订号。玩家取出且数据库更新成功后才登记物品。
        if (repairPreview) {
            data.set(repairTargetKey, PersistentDataType.INTEGER, record.damage());
            item.setItemMeta(meta);
            return item;
        }
        data.set(kindKey, PersistentDataType.STRING, KIND_CAMERA);
        data.set(idKey, PersistentDataType.STRING, record.id().toString());
        data.set(revisionKey, PersistentDataType.LONG, record.revision());
        data.set(stateKey, PersistentDataType.STRING, record.state());
        data.set(damageKey, PersistentDataType.INTEGER, record.damage());
        data.set(maximumKey, PersistentDataType.INTEGER, record.maxDamage());
        String keyId = security.currentKeyId();
        data.set(keyIdKey, PersistentDataType.STRING, keyId);
        data.set(signatureKey, PersistentDataType.STRING, security.sign(cameraCanonical(record, keyId)));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack rollItem(CameraStore.RollRecord record, ItemStack existing) {
        ItemStack item = CameraItems.apply(items.film(record.stock()), existing);
        item.setAmount(1);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(record.exposures() >= record.capacity()
                ? "§6已曝光胶卷" : "§e" + record.stock().label());
        meta.setLore(List.of(
                "§7已曝光：§f" + record.exposures() + "§7/§f" + record.capacity(),
                record.exposures() >= record.capacity() ? "§6已用尽" : record.stock() == FilmStock.INSTANT ? "§7拍摄后自动显影" : "§7底片需在暗房冲洗"
        ));
        meta.setMaxStackSize(1);
        PersistentDataContainer data = meta.getPersistentDataContainer();
        clearIdentity(data);
        data.set(kindKey, PersistentDataType.STRING, KIND_ROLL);
        data.set(idKey, PersistentDataType.STRING, record.id().toString());
        data.set(revisionKey, PersistentDataType.LONG, record.revision());
        data.set(stateKey, PersistentDataType.STRING, record.state());
        data.set(exposuresKey, PersistentDataType.INTEGER, record.exposures());
        data.set(capacityKey, PersistentDataType.INTEGER, record.capacity());
        data.set(key("stock"), PersistentDataType.STRING, record.stock().name());
        String keyId = security.currentKeyId();
        data.set(keyIdKey, PersistentDataType.STRING, keyId);
        data.set(signatureKey, PersistentDataType.STRING, security.sign(rollCanonical(record, keyId)));
        item.setItemMeta(meta);
        return item;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAutomaticCraft(org.bukkit.event.block.CrafterCraftEvent event) {
        var id = event.getRecipe().getKey();
        if (id.equals(cameraRecipe) || id.equals(cinemaRecipe) || id.equals(rollRecipe)
                || EMULSIONS.keySet().stream().anyMatch(stock -> id.equals(key(stock.id)))) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCraft(CraftItemEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || !(event.getRecipe() instanceof ShapedRecipe recipe)) {
            return;
        }
        boolean cinema = recipe.getKey().equals(cinemaRecipe);
        boolean camera = cinema || recipe.getKey().equals(cameraRecipe);
        boolean roll = recipe.getKey().equals(rollRecipe);
        FilmStock selected = EMULSIONS.keySet().stream().filter(stock -> recipe.getKey().equals(key(stock.id)))
                .findFirst().orElse(null);
        if (!camera && !roll && selected == null) {
            return;
        }
        if (!canUse(player) || !Access.CRAFT.require(player)) {
            event.setCancelled(true);
            return;
        }
        // 所有机身都以望远镜为载体，不允许配方书误拿已登记的相机作为材料。
        if (camera) {
            for (var ingredient : event.getInventory().getMatrix()) {
                if (ingredient != null && ingredient.getType() == Material.SPYGLASS && !kind(ingredient).isEmpty()) {
                    event.setCancelled(true);
                    player.sendMessage("§e请使用普通望远镜，已登记的机身不能作为合成材料。");
                    return;
                }
            }
        }
        if (!(event.getClick() == org.bukkit.event.inventory.ClickType.LEFT
                || event.getClick() == org.bukkit.event.inventory.ClickType.RIGHT) || !event.getCursor().getType().isAir()) {
            event.setCancelled(true);
            player.sendMessage("§e请逐件合成相机和胶卷，以完成物品登记。");
            return;
        }
        event.setCurrentItem(camera ? createCameraItem(cinema ? CameraBody.Model.MIRA_C : CameraBody.Model.MIRA_01)
                : roll ? createRollItem()
                : rollItem(store.createRoll(selected.frames, selected), null));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareCartography(PrepareResultEvent event) {
        if (!(event.getInventory() instanceof CartographyInventory cartography)) {
            return;
        }
        ItemStack photograph = cartography.getItem(0);
        ItemStack material = cartography.getItem(1);
        Optional<CameraStore.PrintRecord> print = print(photograph);
        if (print.isEmpty() || material == null) {
            return;
        }
        if (material.getType() == Material.MAP && print.get().gridSize() == 1) {
            ItemStack preview = photograph.clone();
            preview.setAmount(1);
            ItemMeta meta = preview.getItemMeta();
            meta.setLore(List.of("§7加印一张独立照片",
                    "§8保留原片，副本共享放大母图"));
            meta.getPersistentDataContainer().set(copyPreviewKey, PersistentDataType.BYTE, (byte) 1);
            preview.setItemMeta(meta);
            event.setResult(preview);
            return;
        }
        if (material.getType() != Material.PAPER) {
            return;
        }
        EnlargementSource source = enlargementSource(photograph, material);
        if (source == null) {
            event.setResult(null);
            return;
        }
        ItemStack preview = photograph.clone();
        preview.setAmount(1);
        ItemMeta meta = preview.getItemMeta();
        meta.setDisplayName("§f放大照片 " + source.gridSize() + "×" + source.gridSize());
        meta.setLore(List.of("§7获得 §f" + source.mapCount() + " 张地图",
                "§7消耗 §f" + source.paperCost() + " 张普通纸",
                "§8拼接为无边框壁画"));
        meta.getPersistentDataContainer().set(enlargementPreviewKey,
                PersistentDataType.INTEGER, source.gridSize());
        preview.setItemMeta(meta);
        event.setResult(preview);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCartographyTake(CartographyItemEvent event) {
        if (event.getRawSlot() != 2 || !(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        ItemStack result = event.getCurrentItem();
        if (result == null || !result.hasItemMeta()) {
            return;
        }
        PersistentDataContainer data = result.getItemMeta().getPersistentDataContainer();
        if (data.has(copyPreviewKey, PersistentDataType.BYTE)) {
            event.setCancelled(true);
            craftCopy(event.getInventory(), player);
            return;
        }
        if (!data.has(enlargementPreviewKey, PersistentDataType.INTEGER)) {
            return;
        }
        event.setCancelled(true);
        craftEnlargement(event.getInventory(), player);
    }

    private void craftCopy(CartographyInventory cartography, Player player) {
        if (!canUse(player) || !Access.COPY.require(player)) return;
        ItemStack photograph = cartography.getItem(0);
        ItemStack emptyMap = cartography.getItem(1);
        Optional<CameraStore.PrintRecord> original = print(photograph);
        if (original.isEmpty() || original.get().gridSize() != 1 || emptyMap == null
                || emptyMap.getType() != Material.MAP || emptyMap.getAmount() < 1) {
            cartography.setResult(null);
            player.sendMessage("§e请放入一张登记照片和一张空地图。");
            return;
        }
        ItemStack copy = createPrintCopy(player.getWorld(), photograph, original.get());
        cartography.setItem(1, decreased(emptyMap, 1));
        cartography.setResult(null);
        Map<Integer, ItemStack> remaining = player.getInventory().addItem(copy);
        remaining.values().forEach(item -> player.getWorld().dropItemNaturally(player.getLocation(), item));
        player.playSound(player.getLocation(), Sound.UI_CARTOGRAPHY_TABLE_TAKE_RESULT, 0.9f, 1.0f);
        player.sendMessage("§a加印完成，原片已保留。");
    }

    private void craftEnlargement(CartographyInventory cartography, Player player) {
        if (!canUse(player) || !Access.ENLARGE.require(player)) return;
        ItemStack photograph = cartography.getItem(0);
        ItemStack paper = cartography.getItem(1);
        EnlargementSource source = enlargementSource(photograph, paper);
        if (source == null) {
            cartography.setResult(null);
            player.sendMessage("§e请放入可放大的照片和 4、9 或 16 张普通纸。");
            return;
        }
        enlarge(player, photograph, source, () -> {
            cartography.setItem(0, decreased(photograph, 1));
            cartography.setItem(1, decreased(paper, source.paperCost()));
            cartography.setResult(null);
        });
    }

    void enlarge(Player player, ItemStack photograph, int grid, Runnable consume) {
        var source = enlargementSource(photograph, new ItemStack(Material.PAPER, grid * grid));
        if (source == null) player.sendMessage("§e该照片无法放大，请重新选择。");
        else enlarge(player, photograph, source, consume);
    }

    private void enlarge(Player player, ItemStack photograph, EnlargementSource source, Runnable consume) {
        if (emptyStorageSlots(player) < source.mapCount()) {
            player.sendMessage("§e请在背包中预留 " + source.mapCount()
                    + " 个空位以接收壁画。");
            return;
        }
        byte[] mural = store.render(source.print().photoId(), source.gridSize())
                .orElseGet(() -> ServerSceneRenderer.mural(source.print().pixels(), source.gridSize()));
        if (!MapPaletteCodec.validRender(mural, source.gridSize())) {
            player.sendMessage("§e照片数据无效，无法放大。");
            return;
        }

        String title = photographTitle(photograph);
        List<CameraStore.PrintRecord> tiles = new ArrayList<>(source.mapCount());
        for (int y = 0; y < source.gridSize(); y++) {
            for (int x = 0; x < source.gridSize(); x++) {
                MapView map = Bukkit.createMap(player.getWorld());
                byte[] pixels = muralTile(mural, source.gridSize(), x, y);
                tiles.add(new CameraStore.PrintRecord(map.getId(), source.print().photoId(), pixels,
                        source.gridSize(), x, y));
                installRenderer(map, pixels);
            }
        }
        CameraStore.OriginalConsumption consumption = store.consumeOriginal(source.print().mapId(), tiles,
                player.getUniqueId(), title);
        if (!consumption.consumed()) {
            player.sendMessage("§e该照片已失效，无法放大。");
            return;
        }
        if (plugin.projections != null) plugin.projections.invalidatePrint(source.print().mapId());
        consume.run();
        if (!deliverPendingTiles(player)) return;
        player.playSound(player.getLocation(), Sound.UI_CARTOGRAPHY_TABLE_TAKE_RESULT, 0.9f, 1.1f);
        player.sendMessage("§a放大完成，已交付 " + source.mapCount()
                + " 张地图，壁画尺寸为 " + source.gridSize() + "×" + source.gridSize() + ".");
    }

    private EnlargementSource enlargementSource(ItemStack photograph, ItemStack paper) {
        if (paper == null || paper.getType() != Material.PAPER || paper.hasItemMeta()) {
            return null;
        }
        int gridSize = switch (paper.getAmount()) {
            case 4 -> 2;
            case 9 -> 3;
            case 16 -> 4;
            default -> 0;
        };
        if (gridSize == 0) {
            return null;
        }
        Optional<CameraStore.PrintRecord> print = print(photograph);
        if (print.isEmpty() || print.get().gridSize() != 1 || !MapPaletteCodec.valid(print.get().pixels())) {
            return null;
        }
        return new EnlargementSource(print.get(), gridSize, paper.getAmount());
    }

    Optional<CameraStore.PrintRecord> print(ItemStack item) {
        if (item == null || item.getType() != Material.FILLED_MAP) {
            return Optional.empty();
        }
        ItemMeta itemMeta = item.getItemMeta();
        if (!(itemMeta instanceof MapMeta mapMeta) || mapMeta.getMapView() == null) {
            return Optional.empty();
        }
        return store.print(mapMeta.getMapView().getId());
    }

    private static int emptyStorageSlots(Player player) {
        int empty = 0;
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (item == null || item.getType().isAir()) {
                empty++;
            }
        }
        return empty;
    }

    private static ItemStack decreased(ItemStack item, int amount) {
        if (item == null || item.getAmount() <= amount) {
            return null;
        }
        ItemStack remaining = item.clone();
        remaining.setAmount(item.getAmount() - amount);
        return remaining;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || event.getItem() == null) {
            return;
        }
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK
                && action != Action.LEFT_CLICK_AIR && action != Action.LEFT_CLICK_BLOCK) {
            return;
        }
        ItemStack item = event.getItem();
        String kind = kind(item);
        if (KIND_BROKEN_CAMERA.equals(kind)) {
            event.setCancelled(true);
            event.getPlayer().sendMessage("§c此相机已被锁定，无法修复。");
            return;
        }
        if (!KIND_CAMERA.equals(kind)) {
            return;
        }
        Player player = event.getPlayer();
        if (!canUse(player) || !Access.CAMERA.require(player)) {
            cancelInteraction(event);
            return;
        }
        CameraValidation validation = validateCamera(item);
        if (!validation.valid()) {
            event.setCancelled(true);
            if (validation.unavailable()) player.sendMessage(validation.message());
            else invalidateCamera(player, item, validation.duplicate(), validation.message());
            return;
        }
        if (item.getType() != Material.SPYGLASS) {
            event.setCancelled(true);
            player.getInventory().setItemInMainHand(cameraItem(validation.record(), item));
            player.sendMessage("§a相机已更新，右键即可取景。");
            return;
        }
        if (timers.containsKey(player.getUniqueId())) {
            cancelInteraction(event);
            if (player.isSneaking()) cancelTimer(player.getUniqueId());
            return;
        }
        if (player.isSneaking() && (action == Action.LEFT_CLICK_AIR || action == Action.LEFT_CLICK_BLOCK)) {
            cancelInteraction(event);
            detachRoll(player, item, validation.record());
            return;
        }
        if (player.isSneaking()) {
            cancelInteraction(event);
            ItemStack offhand = player.getInventory().getItemInOffHand();
            if (KIND_ROLL.equals(kind(offhand))) {
                attachRoll(player, item, validation.record(), offhand, 40);
            } else {
                openPanel(player);
            }
            return;
        }
        if (action == Action.RIGHT_CLICK_AIR || action == Action.RIGHT_CLICK_BLOCK) {
            // Geyser 触屏点击有时不会发送 PlayerStopUsingItemEvent。第二次点击沿用第一次
            // 的对焦距离拍摄，Java 模组仍由自己的快门协议处理，不会进入此分支。
            AimSession pending = aiming.get(player.getUniqueId());
            if (!clientProtocolAvailable(player) && pending != null
                    && MobileCameraPolicy.shouldShootOnSecondTap(System.currentTimeMillis(), pending.startedAt(),
                    player.isSneaking(), player.hasActiveItem())
                    && fireTouchShutter(player)) {
                cancelInteraction(event);
                return;
            }
            // 迟到的原版使用包不能把有效背屏替换成旧举机，更不能留下松手快门。
            var session = rear.get(player.getUniqueId());
            if (session != null && session.ownsUse(player.getInventory().getHeldItemSlot(),
                    validation.record().id(), validation.record().revision(), System.currentTimeMillis())) {
                cancelInteraction(event);
                aiming.remove(player.getUniqueId());
                return;
            }
            if (!cameraReady(player, validation.record())) {
                cancelInteraction(event);
                return;
            }
            event.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
            event.setUseItemInHand(org.bukkit.event.Event.Result.ALLOW);
            var camera = validation.record();
            PhotoProfile look = focus(player, panel.profile(player, items, store.nextStock(camera.id())), player.getEyeLocation(), -1);
            int frames = store.remainingExposures(camera.id());
            int life = camera.maxDamage() - camera.damage();
            if (clientProtocolAvailable(player)) {
                player.sendPluginMessage(plugin, Protocol.CHANNEL, Protocol.viewfinder(look.optics().mm()));
                sendStatus(player, camera, look, frames);
            } else {
                player.sendActionBar(net.kyori.adventure.text.Component.text(look.optics().summary() + " / "
                        + look.settings().focusLabel() + " " + look.settings().kelvin() + "K " + look.exposure()
                        + " / " + look.stock().title + " · " + look.lens().title + "  " + frames + " 张 · 耐久 " + life
                        + " · 再点一次拍摄"));
            }
            rear.remove(player.getUniqueId());
            aiming.put(player.getUniqueId(), new AimSession(camera.id(), camera.revision(),
                    System.currentTimeMillis(), look.settings().distance(), false));
        } else {
            // 未瞄准时，不让相机被当作工具或武器使用。
            cancelInteraction(event);
        }
    }

    /** 在单张实体相纸上题赠，原图像素和其他副本均不变。 */
    void dedicate(Player player, String text) {
        if (!Access.NOTE.require(player)) return;
        if (!allowPanel(player)) return;
        var inventory = player.getInventory();
        ItemStack photo = inventory.getItemInMainHand();
        if (photo.getAmount() != 1 || print(photo).filter(record -> record.gridSize() == 1).isEmpty()) {
            player.sendMessage("§e请主手持一张已登记的照片，不支持拼块和堆叠地图。");
            return;
        }
        String line = cleanTitle(text).replaceAll("\\p{Cf}", "").strip();
        if (line.isEmpty() || text.codePointCount(0, text.length()) > 64) {
            player.sendMessage("§e用法：/minemories note 留言内容（1–64 字）");
            return;
        }
        ItemMeta meta = photo.getItemMeta();
        NamespacedKey seal = key("dedication");
        if (meta.getPersistentDataContainer().has(seal)) {
            player.sendMessage("§e这张相纸已有题赠，不能覆盖。建议先加印再分别留言。");
            return;
        }
        ItemStack[] storage = inventory.getStorageContents();
        for (int slot = 0; slot < storage.length; slot++) {
            ItemStack ink = storage[slot];
            if (ink == null || ink.getType() != Material.INK_SAC || ink.hasItemMeta()) continue;
            List<String> lore = meta.hasLore() ? new ArrayList<>(meta.getLore()) : new ArrayList<>();
            lore.add("§6─ 题赠 ─");
            for (int offset = 0; offset < line.length();) {
                int end = line.offsetByCodePoints(offset, Math.min(16, line.codePointCount(offset, line.length())));
                lore.add("§f" + line.substring(offset, end));
                offset = end;
            }
            lore.add("§7—— " + player.getName());
            meta.setLore(lore);
            meta.getPersistentDataContainer().set(seal, PersistentDataType.STRING, player.getUniqueId().toString());
            if (!photo.setItemMeta(meta)) return;
            inventory.setItemInMainHand(photo);
            inventory.setItem(slot, decreased(ink, 1));
            player.sendMessage("§a已添加题赠与署名。");
            return;
        }
        player.sendMessage("§e题赠需要背包中有一个普通墨囊。");
    }

    private void sendStatus(Player player, CameraStore.CameraRecord camera, PhotoProfile look, int frames) {
        var status = new Protocol.CameraStatus(look, frames, camera.maxDamage() - camera.damage(), camera.maxDamage());
        player.sendPluginMessage(plugin, Protocol.CHANNEL, Protocol.encodeStatus(status));
        var dials = panel.state(player);
        player.sendPluginMessage(plugin, Protocol.CHANNEL, Protocol.encodeDialState(dials.scene(), dials.delay()));
    }

    private static boolean clientProtocolAvailable(Player player) {
        return player.getListeningPluginChannels().contains(Protocol.CHANNEL);
    }

    private static boolean controlReady(Map<UUID, Long> controls, Player player, long interval) {
        long now = System.currentTimeMillis();
        UUID id = player.getUniqueId();
        if (now - controls.getOrDefault(id, 0L) < interval) return false;
        controls.put(id, now);
        return true;
    }

    void requestPanel(Player player) {
        // R 可以在 OPEN 等待期间主动切到器材，两个入口分别限频。
        if (!controlReady(lastPanel, player, 250) || !KIND_CAMERA.equals(kind(player.getInventory().getItemInMainHand()))) return;
        openPanel(player);
    }

    // 开关只改变本次举机的松手行为，不能因为调参限频而漏掉取消快门。
    void editDials(Player player, boolean editing) {
        if (editing && !Access.CAMERA.allowed(player)) return;
        aiming.computeIfPresent(player.getUniqueId(), (id, aim) -> aim.edit(editing));
    }

    // 打开面板不消耗拨盘额度。比客户端多留几档，容纳网络抖动和同刻到达的操作。
    private boolean dialReady(UUID id) {
        return dialLimits.computeIfAbsent(id, ignored -> new DialLimiter(8)).take(System.nanoTime());
    }

    void adjust(Player player, Protocol.DialStep request) {
        UUID id = player.getUniqueId();
        AimSession aim = aiming.get(id);
        if (aim == null || !aim.editing() || !player.hasActiveItem() || player.getActiveItemHand() != EquipmentSlot.HAND
                || !dialReady(id) || !canUse(player) || !Access.CAMERA.allowed(player) || timers.containsKey(id)) return;
        var check = validateCamera(player.getInventory().getItemInMainHand());
        if (!matches(aim, check)) return;
        var camera = check.record();
        var look = adjustProfile(player, camera, aim, request, null);
        if (look == null) return;
        aiming.put(id, new AimSession(camera.id(), camera.revision(), aim.startedAt(), look.settings().distance(), true));
        sendStatus(player, camera, look, store.remainingExposures(camera.id()));
    }

    private PhotoProfile adjustProfile(Player player, CameraStore.CameraRecord camera, AimSession aim,
                                       Protocol.DialStep request, Integer rearSession) {
        var stock = store.nextStock(camera.id());
        var before = panel.profile(player, items, stock);
        if (!panel.turn(player, items, stock, request.dial().id, request.step(), rearSession)) return null;
        int locked = before.settings().focus() == CaptureSettings.Focus.AFS ? aim.distance() : -1;
        return focus(player, panel.profile(player, items, stock), player.getEyeLocation(), locked);
    }

    void rearControl(Player player, Protocol.RearControl request) {
        UUID id = player.getUniqueId();
        var session = rear.get(id);
        var action = request.action();
        boolean opening = action == Protocol.RearAction.OPEN;
        if (!opening && (session == null || !session.accepts(request))) {
            if (action == Protocol.RearAction.SHOOT)
                panel.notice(player, request.session(), Protocol.RearHint.EXPIRED);
            return;
        }
        if (action == Protocol.RearAction.CLOSE) {
            rear.remove(id);
            return;
        }
        boolean terminal = action == Protocol.RearAction.PANEL || action == Protocol.RearAction.SHOOT;
        if (player.getInventory().getHeldItemSlot() != request.slot() || player.hasActiveItem() || timers.containsKey(id)
                || player.getOpenInventory().getTopInventory().getType() != org.bukkit.event.inventory.InventoryType.CRAFTING) {
            if (terminal || opening) panel.notice(player, request.session(), Protocol.RearHint.UNAVAILABLE);
            return;
        }
        // 续期不占拨盘限频；装卷与快门各消费一次会话，不能被前一次调参拦下。
        boolean refresh = action == Protocol.RearAction.REFRESH;
        if (refresh && System.currentTimeMillis() - session.aim().startedAt() < 10_000L) return;
        if (opening && !controlReady(lastControl, player, 150)) {
            panel.notice(player, request.session(), Protocol.RearHint.BUSY);
            return;
        }
        if (action == Protocol.RearAction.STEP && !dialReady(id)) {
            panel.notice(player, request.session(), Protocol.RearHint.BUSY);
            return;
        }
        if (!canUse(player) || !Access.CAMERA.require(player)) {
            panel.notice(player, request.session(), Protocol.RearHint.UNAVAILABLE);
            return;
        }
        var check = validateCamera(player.getInventory().getItemInMainHand());
        if (!check.valid() || !opening && !matches(session.aim(), check)) {
            panel.notice(player, request.session(), Protocol.RearHint.EXPIRED);
            return;
        }
        var camera = check.record();
        if (action == Protocol.RearAction.PANEL) {
            rear.remove(id);
            showPanel(player, camera, request.session());
            return;
        }
        if (action == Protocol.RearAction.SHOOT) {
            if (player.isSneaking()) {
                panel.notice(player, request.session(), Protocol.RearHint.SNEAK);
                return;
            }
            if (!cameraReady(player, camera)) {
                panel.notice(player, request.session(), Protocol.RearHint.UNAVAILABLE);
                return;
            }
            rear.remove(id);
            // 同一连接先通知客户端释放 GUI，再发拍摄令牌。通知本身不能触发拍摄或扣片。
            panel.notice(player, request.session(), Protocol.RearHint.SHOOTING);
            startTimer(player, camera, true, null, false, session.aim().distance(), session.session());
            return;
        }
        PhotoProfile look;
        if (opening) {
            aiming.remove(id);
            look = studioProfile(player, camera.id());
        } else if (refresh) {
            var profile = panel.profile(player, items, store.nextStock(camera.id()));
            look = focus(player, profile, player.getEyeLocation(), session.aim().distance());
        } else {
            look = adjustProfile(player, camera, session.aim(), request.change(), request.session());
            if (look == null) return;
        }
        var aim = new AimSession(camera.id(), camera.revision(), System.currentTimeMillis(), look.settings().distance(), true);
        rear.put(id, new RearSession(request.session(), request.slot(), aim));
        var status = new Protocol.CameraStatus(look, store.remainingExposures(camera.id()),
                camera.maxDamage() - camera.damage(), camera.maxDamage());
        player.sendPluginMessage(plugin, Protocol.CHANNEL, new Protocol.RearState(request.session(), status, panel.state(player)).encode());
        if (opening) {
            player.sendPluginMessage(plugin, Protocol.CHANNEL, new Protocol.BodyState(request.session(),
                    camera.body(), plugin.settings().bodyResources()).encode());
            panel.notice(player, request.session(), Protocol.RearHint.READY);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void leaveRearSlot(org.bukkit.event.player.PlayerItemHeldEvent event) {
        rear.remove(event.getPlayer().getUniqueId());
    }

    void openPanel(Player player) {
        openPanel(player, null);
    }

    void openPanel(Player player, Integer rearSession) {
        if (!Access.CAMERA.require(player)) return;
        if (!allowPanel(player)) return;
        CameraValidation check = validateCamera(player.getInventory().getItemInMainHand());
        if (!check.valid()) {
            player.sendMessage(check.unavailable() ? check.message() : "§e请主手持已登记的摄影相机。");
            return;
        }
        showPanel(player, check.record(), rearSession);
    }

    private void showPanel(Player player, CameraStore.CameraRecord camera, Integer rearSession) {
        panel.open(player, items, camera, store.remainingExposures(camera.id()), store.nextStock(camera.id()), rearSession);
    }

    boolean usingRear(Player player) {
        var session = rear.get(player.getUniqueId());
        return session != null && !player.isDead() && player.getGameMode() != GameMode.SPECTATOR
                && session.slot() == player.getInventory().getHeldItemSlot()
                && KIND_CAMERA.equals(kind(player.getInventory().getItemInMainHand()));
    }

    private boolean canUse(Player player) {
        if (!player.hasPermission("minemories.use") || player.isDead() || player.getGameMode() == GameMode.SPECTATOR
                || plugin.isBanned(player.getUniqueId()) || plugin.settings().requireAuthMe() && !plugin.isAuthenticated(player)) {
            player.sendMessage("§c当前无法操作相机。");
            return false;
        }
        return true;
    }

    boolean allowPanel(Player player) {
        if (!canUse(player)) return false;
        if (timers.containsKey(player.getUniqueId()) || player.hasActiveItem()) {
            player.sendMessage("§e请先结束取景或倒计时。");
            return false;
        }
        return true;
    }

    void openBody(Player player, CameraStore.CameraRecord expected, Integer rearSession) {
        if (!Access.BODY.require(player)) return;
        if (!allowPanel(player)) return;
        if (!stillHeld(player, expected.id(), expected.revision())) {
            player.sendMessage("§e相机已变更，请重新打开面板。");
            return;
        }
        try {
            panel.body(player, this, items, expected, store.recent(expected.id()), rearSession);
        } catch (IllegalStateException error) {
            player.sendMessage(unavailable(error.getMessage()));
        }
    }

    void serviceBody(Player player, CameraStore.CameraRecord expected, CameraBody.Service action, Integer rearSession) {
        if (!Access.BODY.require(player)) return;
        if (!allowPanel(player)) return;
        var inventory = player.getInventory();
        var held = inventory.getItemInMainHand();
        var check = validateCamera(held);
        if (!check.valid() || !expected.equals(check.record()) || held.getAmount() != 1) {
            player.sendMessage("§e相机已变更，请重新打开面板。");
            return;
        }
        if ((!plugin.settings().bodyResources() && action != CameraBody.Service.UPGRADE)
                || expected.body().equals(expected.body().service(action))) {
            player.sendMessage("§e当前机身无需此项操作。");
            return;
        }
        var cost = switch (action) {
            case CHARGE -> Material.COPPER_INGOT;
            case CARD -> Material.PAPER;
            case UPGRADE -> Material.DIAMOND;
        };
        // 仅消耗背包中的普通材料，不匹配胶卷、底片或其他插件的命名物品。
        var storage = inventory.getStorageContents();
        int slot = 0;
        var plain = new ItemStack(cost);
        while (slot < storage.length && !plain.isSimilar(storage[slot])) slot++;
        if (slot == storage.length) {
            String material = switch (action) {
                case CHARGE -> "铜锭";
                case CARD -> "纸";
                case UPGRADE -> "钻石";
            };
            player.sendMessage("§e背包中需要 1 个普通" + material + "，本次未消耗物品。");
            return;
        }
        var result = store.service(expected.id(), expected.revision(), action);
        if (result.isEmpty()) {
            player.sendMessage("§e机身状态已变更，请重新打开面板。");
            return;
        }
        var updated = result.get();
        inventory.setItemInMainHand(cameraItem(updated, held));
        var material = storage[slot].clone();
        if (material.getAmount() == 1) {
            inventory.setItem(slot, null);
        } else {
            material.setAmount(material.getAmount() - 1);
            inventory.setItem(slot, material);
        }
        aiming.remove(player.getUniqueId());
        rear.remove(player.getUniqueId());
        player.sendMessage("§a" + updated.body().model().title + " · " + updated.body().summary());
        showPanel(player, updated, rearSession);
    }

    void panelAction(Player player, CameraStore.CameraRecord expected, CameraPanel.Action action) {
        if (!Access.CAMERA.require(player)) return;
        if (!allowPanel(player)) return;
        ItemStack held = player.getInventory().getItemInMainHand();
        var check = validateCamera(held);
        if (!check.valid() || !expected.equals(check.record())) {
            player.sendMessage("§e相机已更换，请重新打开面板。");
            return;
        }
        switch (action) {
            case LOAD -> studio.selectRoll(player, expected);
            case UNLOAD -> detachRoll(player, held, expected);
            case SHOOT, GROUP -> {
                if (!cameraReady(player, expected)) return;
                boolean group = action == CameraPanel.Action.GROUP;
                if (group && !Access.REMOTE.require(player)) return;
                if (group && (!items.carries(player, items.tripod()) || !groupEnabled())) {
                    player.sendMessage("§e合影需要随身携带三脚架，且服务器允许实体代拍与地图打印。");
                    return;
                }
                aiming.remove(player.getUniqueId());
                startTimer(player, expected, false, group ? player.getEyeLocation() : null, true, -1);
            }
        }
    }

    /** 触屏玩家可用的直接快门入口，不要求先触发使用键松开事件。 */
    void touchShutter(Player player) {
        if (!allowPanel(player)) return;
        if (timers.containsKey(player.getUniqueId())) {
            player.sendMessage("§e请先结束当前倒计时。");
            return;
        }
        var check = validateCamera(player.getInventory().getItemInMainHand());
        if (!check.valid()) {
            player.sendMessage("§e请主手持已登记的摄影相机。");
            return;
        }
        if (!cameraReady(player, check.record())) return;
        AimSession aim = aiming.remove(player.getUniqueId());
        int locked = aim != null && matches(aim, check) ? aim.distance() : -1;
        startTimer(player, check.record(), false, null, true, locked);
    }

    void loadFromSlot(Player player, CameraStore.CameraRecord expected, int slot) {
        ItemStack held = player.getInventory().getItemInMainHand();
        var check = validateCamera(held);
        ItemStack roll = player.getInventory().getItem(slot);
        if (!check.valid() || !check.record().equals(expected) || !isRoll(roll)) {
            player.sendMessage("§e相机或胶卷已变更，请重新选择。");
            return;
        }
        attachRoll(player, held, expected, roll, slot);
    }

    boolean isRoll(ItemStack item) { return KIND_ROLL.equals(kind(item)); }

    Optional<PhotoProfile> heldSettings(Player player) {
        var check = validateCamera(player.getInventory().getItemInMainHand());
        if (!check.valid()) return Optional.empty();
        return Optional.of(panel.profile(player, items, store.nextStock(check.record().id())));
    }

    PhotoProfile studioProfile(Player player, UUID camera) {
        return focus(player, panel.profile(player, items, store.nextStock(camera)), player.getEyeLocation(), -1);
    }

    boolean equipped(Player player, PhotoProfile profile) {
        int mm = profile.optics().mm();
        return (mm == 35 || items.carries(player, items.lensFor(mm)))
                && (profile.lens() == PhotoProfile.Lens.CLEAR || items.carries(player, items.lenses().get(profile.lens())));
    }

    void fireStudio(Player player, StudioMode mode, int power) {
        if (!Access.STUDIO.require(player)) return;
        var settings = plugin.settings();
        var check = validateCamera(player.getInventory().getItemInMainHand());
        if (!check.valid() || !settings.serverRendererEnabled() || !settings.serverRendererGiveMap() || settings.useClientRenderer()) {
            player.sendMessage("§e请主手持已登记的相机。工作室需要服务器允许代拍与地图打印。");
            return;
        }
        var camera = check.record();
        if (!cameraReady(player, camera, mode.prints())) return;
        if (store.remainingExposures(camera.id()) < mode.prints() || camera.maxDamage() - camera.damage() < mode.prints()) {
            player.sendMessage("§e余片或耐久不足，需要至少 " + mode.prints() + " 张与对应耐久。");
            return;
        }
        aiming.remove(player.getUniqueId());
        plugin.requestStudio(player, camera, studioProfile(player, camera.id()), mode, power);
    }

    void fireRemote(Player player, UUID stand, Location anchor) {
        if (!Access.REMOTE.require(player)) return;
        var check = validateCamera(player.getInventory().getItemInMainHand());
        if (!check.valid() || !validTripod(player, anchor, stand)) {
            player.sendMessage("§e请主手持相机，携带无线快门并在已配对机位的 12 格内操作。服务器须允许合影。");
            return;
        }
        if (!cameraReady(player, check.record())) return;
        aiming.remove(player.getUniqueId());
        plugin.requestServerCapture(player, check.record(), focus(player, panel.profile(player, items,
                store.nextStock(check.record().id())), anchor, -1), anchor, stand);
    }

    private boolean groupEnabled() {
        Settings settings = plugin.settings();
        return settings.serverRendererEnabled() && settings.serverRendererEntities()
                && settings.serverRendererGiveMap() && !settings.useClientRenderer();
    }

    boolean validTripod(Player player, Location anchor, UUID stand) {
        return Access.REMOTE.allowed(player) && groupEnabled() && !player.isDead() && player.getGameMode() != GameMode.SPECTATOR
                && anchor.getWorld() == player.getWorld() && anchor.distanceSquared(player.getEyeLocation()) <= 12 * 12
                && player.getWorld().isChunkLoaded(anchor.getBlockX() >> 4, anchor.getBlockZ() >> 4)
                && !anchor.getBlock().getType().isOccluding()
                && (stand == null ? items.carries(player, items.tripod()) : studio.validRemote(player, stand, anchor));
    }

    private static void cancelInteraction(PlayerInteractEvent event) {
        event.setCancelled(true);
        event.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
        event.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
    }

    private boolean cameraReady(Player player, CameraStore.CameraRecord camera) {
        return cameraReady(player, camera, 1);
    }

    private boolean cameraReady(Player player, CameraStore.CameraRecord camera, int count) {
        if (!canUse(player) || !Access.CAMERA.require(player) || !Access.SHOOT.require(player)) return false;
        if (CameraStore.WORN.equals(camera.state()) || camera.damage() >= camera.maxDamage()) {
            player.sendMessage("§c相机已损坏，请在铁砧上使用金锭修复。");
            return false;
        }
        String problem = plugin.settings().bodyResources() ? camera.body().problem(count) : null;
        if (problem != null) {
            player.sendMessage("§e" + problem + " · /minemories camera");
            return false;
        }
        if (store.remainingExposures(camera.id()) < 1) {
            player.sendMessage("§e请先装卷 · 潜行使用相机打开机背，或用模组 R 键。");
            return false;
        }
        return true;
    }

    private void attachRoll(Player player, ItemStack cameraItem, CameraStore.CameraRecord camera,
                            ItemStack rollItem, int slot) {
        if (!Access.FILM.require(player)) return;
        if (rollItem.getAmount() != 1) {
            player.sendMessage("§e请勿堆叠胶卷。");
            return;
        }
        RollValidation roll = validateRoll(rollItem);
        if (!roll.valid()) {
            if (roll.unavailable()) player.sendMessage(roll.message());
            else invalidateRoll(player, rollItem, roll.duplicate(), roll.message(), slot);
            return;
        }
        if (roll.record().exposures() >= roll.record().capacity()) {
            if (store.destroyRoll(roll.record().id(), roll.record().revision())) {
                player.getInventory().setItem(slot, null);
                player.getWorld().playSound(player.getLocation(), Sound.ENTITY_ITEM_BREAK, 0.9f, 0.9f);
                player.sendMessage("§e已移除用尽的胶卷。");
            } else {
                player.sendMessage("§c暂时无法移除用尽的胶卷。");
            }
            return;
        }
        CameraStore.Attachment attachment = store.attach(camera.id(), camera.revision(),
                roll.record().id(), roll.record().revision(), plugin.settings().cameraRollSlots());
        if (!attachment.success()) {
            player.sendMessage("§c" + attachment.message());
            return;
        }
        player.getInventory().setItem(slot, null);
        player.getInventory().setItemInMainHand(cameraItem(attachment.camera(), cameraItem));
        player.playSound(player.getLocation(), Sound.BLOCK_BARREL_CLOSE, 0.8f, 1.4f);
        player.sendMessage("§a装卷完成 · " + attachment.roll().exposures() + "/"
                + attachment.roll().capacity() + " 张已曝光。");
    }

    private void detachRoll(Player player, ItemStack cameraItem, CameraStore.CameraRecord camera) {
        if (!Access.FILM.require(player)) return;
        CameraStore.Attachment attachment = store.detach(camera.id(), camera.revision());
        if (!attachment.success()) {
            player.sendMessage("§e" + attachment.message());
            return;
        }
        player.getInventory().setItemInMainHand(cameraItem(attachment.camera(), cameraItem));
        ItemStack roll = rollItem(attachment.roll(), null);
        Map<Integer, ItemStack> remaining = player.getInventory().addItem(roll);
        remaining.values().forEach(value -> player.getWorld().dropItemNaturally(player.getLocation(), value));
        player.playSound(player.getLocation(), Sound.BLOCK_BARREL_OPEN, 0.8f, 1.4f);
        player.sendMessage("§a胶卷已取出。");
    }

    void fireShutter(Player player) {
        shootFromAim(player, true, true);
    }

    private boolean fireTouchShutter(Player player) {
        return shootFromAim(player, false, false);
    }

    private boolean shootFromAim(Player player, boolean requireActiveItem, boolean clientShutter) {
        AimSession aim = aiming.get(player.getUniqueId());
        if (aim == null || player.isSneaking() || requireActiveItem && (!player.hasActiveItem()
                || player.getActiveItemHand() != EquipmentSlot.HAND)) return false;
        ItemStack held = player.getInventory().getItemInMainHand();
        CameraValidation validation = validateCamera(held);
        if (!matches(aim, validation)) {
            aiming.remove(player.getUniqueId(), aim);
            return false;
        }
        if (!aiming.remove(player.getUniqueId(), aim)) return false;
        // 清除使用状态，避免松开同一次按键时再拍一张。
        player.clearActiveItem();
        startTimer(player, validation.record(), clientShutter, null, false, aim.distance());
        return true;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onStopUsing(PlayerStopUsingItemEvent event) {
        Player player = event.getPlayer();
        AimSession aim = aiming.remove(player.getUniqueId());
        if (aim == null || !aim.shootOnRelease(player.isSneaking())) {
            return;
        }
        ItemStack held = player.getInventory().getItemInMainHand();
        CameraValidation validation = validateCamera(held);
        if (matches(aim, validation)) {
            startTimer(player, validation.record(), false, null, false, aim.distance());
        }
    }

    private static boolean matches(AimSession aim, CameraValidation validation) {
        return validation.valid() && aim.matches(validation.record().id(), validation.record().revision(), System.currentTimeMillis());
    }

    @EventHandler(ignoreCancelled = true)
    public void preventLensPlacement(org.bukkit.event.block.BlockPlaceEvent event) {
        if (items.lens(event.getItemInHand()) != PhotoProfile.Lens.CLEAR) event.setCancelled(true);
    }

    private void cancelTimer(UUID id) {
        var task = timers.remove(id);
        if (task != null) task.cancel();
    }

    /** AF-S 在举机时锁定一次，AF-C 在快门时重测，MF 保留手动距离。 */
    private PhotoProfile focus(Player player, PhotoProfile profile, Location origin, int locked) {
        var settings = profile.settings();
        if (settings.focus() == CaptureSettings.Focus.MF) return profile;
        if (settings.focus() == CaptureSettings.Focus.AFC || locked < 0) {
            var world = origin.getWorld();
            var direction = origin.getDirection();
            int range = 0;
            while (range < 64) {
                var point = origin.clone().add(direction.clone().multiply(range + 1));
                if (!world.isChunkLoaded(point.getBlockX() >> 4, point.getBlockZ() >> 4)) break;
                range++;
            }
            var hit = range == 0 ? null : world.rayTrace(origin, direction, range, org.bukkit.FluidCollisionMode.NEVER,
                    true, 0, entity -> entity != player && player.canSee(entity)
                    && entity instanceof org.bukkit.entity.LivingEntity living && !living.isInvisible()
                    && (!(living instanceof Player other) || other.getGameMode() != org.bukkit.GameMode.SPECTATOR));
            locked = hit == null ? 0 : Math.clamp(Math.round(hit.getHitPosition().distance(origin.toVector()) * 10), 1, 640);
        }
        // AF-S 换镜保留锁定值，但不能越过新镜头的机械近焦限位。
        locked = profile.optics().spec().focusDm(locked);
        return new PhotoProfile(profile.lens(), profile.ev(), profile.warmth(), profile.grain(), profile.vignette(),
                profile.optics(), profile.stock(), new CaptureSettings(settings.meter(), settings.kelvin(), settings.focus(), locked));
    }

    private void startTimer(Player player, CameraStore.CameraRecord camera, boolean clientShutter,
                            Location anchor, boolean fromMenu, int locked) {
        startTimer(player, camera, clientShutter, anchor, fromMenu, locked, 0);
    }

    private void startTimer(Player player, CameraStore.CameraRecord camera, boolean clientShutter,
                            Location anchor, boolean fromMenu, int locked, int rearId) {
        UUID id = player.getUniqueId();
        if (timers.containsKey(id)) return;
        int delay = anchor == null ? panel.delay(player) : 10;
        if (delay == 0) {
            expose(player, camera, clientShutter, locked, rearId);
            return;
        }
        // 倒计时不申请票据或扣片。倒计时结束时校验同一相机，再按当时的视角拍摄。
        timers.put(id, new org.bukkit.scheduler.BukkitRunnable() {
            int ticks = delay * 20;
            // 触屏版可用潜行打开面板；允许松开按键后再用潜行取消。
            boolean armed = !fromMenu || !player.isSneaking();
            @Override public void run() {
                if (!player.isSneaking()) armed = true;
                if (!player.isOnline() || player.isDead() || (armed && player.isSneaking())
                        || (anchor != null && !validTripod(player, anchor, null))
                        || !KIND_CAMERA.equals(kind(player.getInventory().getItemInMainHand()))) {
                    cancelTimer(id);
                    if (player.isOnline()) player.sendMessage("§7倒计时已取消。");
                    return;
                }
                if (ticks == 0) {
                    cancelTimer(id);
                    var check = validateCamera(player.getInventory().getItemInMainHand());
                    if (check.valid() && check.record().id().equals(camera.id())
                            && check.record().revision() == camera.revision()) {
                        if (anchor == null) expose(player, check.record(), clientShutter, locked, rearId);
                        else plugin.requestServerCapture(player, check.record(), focus(player, panel.profile(player, items,
                                store.nextStock(camera.id())), anchor, -1), anchor, null);
                    } else player.sendMessage("§e相机已更换，倒计时取消。");
                    return;
                }
                if (ticks % 20 == 0) {
                    player.sendActionBar(net.kyori.adventure.text.Component.text("[ " + ticks / 20 + " 秒 ]   ·   潜行取消"));
                    if (anchor == null) player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.5f, ticks <= 60 ? 1.9f : 1.2f);
                    else {
                        player.getWorld().playSound(anchor, Sound.UI_BUTTON_CLICK, 0.65f, ticks <= 60 ? 1.9f : 1.2f);
                        player.getWorld().spawnParticle(Particle.END_ROD, anchor, 2, 0.04, 0.04, 0.04, 0.01);
                    }
                }
                ticks--;
            }
        }.runTaskTimer(plugin, 1L, 1L));
    }

    /** 依照拍摄模式和客户端监听的通道，在代拍与客户端取景之间选择。 */
    private void expose(Player player, CameraStore.CameraRecord camera, boolean clientShutter, int locked, int rearId) {
        PhotoProfile profile = focus(player, panel.profile(player, items, store.nextStock(camera.id())), player.getEyeLocation(), locked);
        if (!cameraReady(player, camera)) {
            return;
        }
        int remainingExposures = store.remainingExposures(camera.id());
        // 有效的协议 6 快门本身就说明客户端支持该载荷；松手时仍按监听通道回退。
        boolean clientAvailable = clientShutter || clientProtocolAvailable(player);
        if (plugin.settings().forceServerRenderer()
                || (!clientAvailable && !plugin.settings().useClientRenderer())) {
            if (!plugin.settings().serverRendererEnabled()) {
                player.sendMessage("§e服务器未启用代拍。");
                return;
            }
            plugin.requestServerCapture(player, camera, profile, null, null);
            return;
        }
        if (!clientAvailable) {
            player.sendMessage("§e服务器要求安装 Minemories 客户端模组才能拍摄。");
            return;
        }
        purgeExpiredCaptures();
        String token = profile.captureToken(token() + (rearId == 0 ? "" : ".rear" + rearId));
        CaptureSession session = new CaptureSession(player.getUniqueId(), camera.id(), camera.revision(),
                System.currentTimeMillis() + plugin.settings().cameraCaptureSessionSeconds() * 1_000L, shotInfo(player, player.getEyeLocation(), profile, false));
        String previous = captureByPlayer.put(player.getUniqueId(), token);
        if (previous != null) {
            captures.remove(previous);
        }
        captures.put(token, session);
        player.getWorld().playSound(player.getLocation(), Sound.BLOCK_DISPENSER_LAUNCH, 0.9f, 1.7f);
        player.getWorld().spawnParticle(Particle.FLASH, player.getEyeLocation().add(
                player.getLocation().getDirection().multiply(0.45)), 1, org.bukkit.Color.WHITE);
        int remainingDurability = Math.max(0, camera.maxDamage() - camera.damage());
        player.sendPluginMessage(plugin, Protocol.CHANNEL, Protocol.encodeCameraTrigger(
                new Protocol.CameraTrigger(token, remainingDurability, remainingExposures)));
    }

    Optional<CaptureSession> authorize(Player player, String token) {
        if (!Access.CAMERA.allowed(player) || !Access.SHOOT.allowed(player)) return Optional.empty();
        purgeExpiredCaptures();
        CaptureSession session = captures.get(token);
        if (session == null || !session.playerId().equals(player.getUniqueId())
                || session.expiresAt() < System.currentTimeMillis()) {
            return Optional.empty();
        }
        if (!captures.remove(token, session)) return Optional.empty();
        captureByPlayer.remove(player.getUniqueId(), token);
        CameraValidation check = validateCamera(player.getInventory().getItemInMainHand());
        if (!check.valid() || !check.record().id().equals(session.cameraId())
                || check.record().revision() != session.cameraRevision()) return Optional.empty();
        return Optional.of(session);
    }

    boolean stillHeld(Player player, UUID id, long revision) {
        var check = validateCamera(player.getInventory().getItemInMainHand());
        return check.valid() && check.record().id().equals(id) && check.record().revision() == revision;
    }

    Optional<CaptureReservation> reserveDirect(Player player, UUID cameraId, long cameraRevision) {
        ItemStack held = player.getInventory().getItemInMainHand();
        CameraValidation validation = validateCamera(held);
        if (!validation.valid() || !validation.record().id().equals(cameraId)
                || validation.record().revision() != cameraRevision) {
            // 延迟拍摄只取消，不修改玩家此时所持的物品。
            return Optional.empty();
        }
        return reserveValidated(player, held, cameraId, cameraRevision);
    }

    /** 此处已实际扣减曝光并更新手中物品，并非等待上传完成后才结算。 */
    private Optional<CaptureReservation> reserveValidated(Player player, ItemStack held,
                                                           UUID cameraId, long cameraRevision) {
        if (!canUse(player) || !Access.CAMERA.require(player) || !Access.SHOOT.require(player)) return Optional.empty();
        int unbreaking = held.getEnchantmentLevel(Enchantment.UNBREAKING);
        boolean consumeDurability = unbreaking < 1 || ThreadLocalRandom.current().nextInt(unbreaking + 1) == 0;
        CameraStore.ShotResult shot = store.reserveShot(cameraId, cameraRevision, consumeDurability, plugin.settings().bodyResources());
        if (!shot.success()) {
            player.sendMessage("§c" + shot.message());
            return Optional.empty();
        }
        player.getInventory().setItemInMainHand(cameraItem(shot.camera(), held));
        if (plugin.settings().bodyResources()) {
            var body = shot.camera().body();
            if (body.free() <= 2 || body.charge() <= 2) player.sendMessage("§e" + body.summary() + " · 器材面板 → 机身");
        }
        if (shot.rollConsumed()) {
            player.getWorld().playSound(player.getLocation(), Sound.ENTITY_ITEM_BREAK, 0.9f, 1.15f);
            player.sendMessage("§6当前胶卷已用尽。");
        }
        challenges.record(player, player.getLocation(), shot.photoId());
        return Optional.of(new CaptureReservation(shot.photoId(), shot.camera().id(), shot.roll().id(), shot.roll().stock()));
    }

    CameraStore.ShotInfo shotInfo(Player player, Location origin, PhotoProfile profile, boolean server) {
        var world = origin.getWorld();
        String sky = world.isThundering() ? "雷雨" : world.hasStorm() ? "降水" : "晴朗";
        String biome = origin.getBlock().getBiome().getKey().getKey();
        long captured = System.currentTimeMillis();
        var grade = commissions.sample(player, origin, profile, captured, server);
        return new CameraStore.ShotInfo(player.getName(), captured, biome + " · " + sky, profile, grade, player.getUniqueId());
    }

    boolean deliverPrint(Player player, org.bukkit.Location origin, UUID photoId, byte[] pixels,
                         String playerName, String caption, FilmStock stock, CameraStore.ShotInfo info) {
        boolean online = player != null && player.isOnline();
        org.bukkit.World world = origin.getWorld();
        if (world == null || (!online && !world.isChunkLoaded(origin.getBlockX() >> 4, origin.getBlockZ() >> 4))) {
            return false;
        }
        try {
            ItemStack print;
            if (stock == FilmStock.INSTANT) {
                print = createPrint(world, photoId, pixels, playerName, caption, false, info);
            } else {
                print = studio.negative(new CameraStore.Negative(photoId, pixels, playerName, itemTitle(caption), stock), info);
            }
            if (!online) return world.dropItemNaturally(origin, print).isValid();
            for (ItemStack extra : player.getInventory().addItem(print).values()) {
                if (!player.getWorld().dropItemNaturally(player.getLocation(), extra).isValid()) return false;
            }
            return true;
        } catch (RuntimeException error) {
            plugin.getLogger().warning("No se pudo entregar la Instax: " + error.getMessage());
            return false;
        }
    }

    void gift(Player sender, String[] args) {
        if (!allowPanel(sender) || !Access.GIFT.require(sender)) return;
        Player other = args.length == 2 ? Bukkit.getPlayerExact(args[1]) : null;
        if (other == null || other == sender || !sender.canSee(other) || !other.canSee(sender)
                || !Access.GIFT.allowed(other) || other.getWorld() != sender.getWorld()
                || other.getLocation().distanceSquared(sender.getLocation()) > 16 || !sender.hasLineOfSight(other)) {
            sender.sendMessage("§e/minemories gift <四格内可见且允许收礼的玩家>");
            return;
        }
        var item = sender.getInventory().getItemInMainHand();
        var print = print(item).orElse(null);
        if (print == null || print.gridSize() != 1 || item.getAmount() != 1) {
            sender.sendMessage("§e主手请只拿一张已登记相纸。");
            return;
        }
        int free = other.getInventory().firstEmpty();
        if (free < 0) { sender.sendMessage("§e对方背包已满。"); return; }
        // 交接同一地图，保留显影时钟、署名和题赠。
        other.getInventory().setItem(free, item.clone());
        sender.getInventory().setItemInMainHand(null);
        sender.sendMessage("§a已将相纸交给 " + other.getName());
        other.sendMessage("§6" + sender.getName() + " 送你一张相纸，拿在手里看看吧。");
    }

    ItemStack createPrint(org.bukkit.World world, UUID photoId, byte[] pixels, String playerName,
                          String caption, boolean fromNegative, CameraStore.ShotInfo info) {
        MapView map = Bukkit.createMap(world);
        installRenderer(map, pixels, true);
        ItemStack item = new ItemStack(Material.FILLED_MAP);
        MapMeta meta = (MapMeta) item.getItemMeta();
        meta.setMapView(map);
        meta.setDisplayName("§f" + itemTitle(caption));
        meta.setLore(List.of("§6" + plugin.settings().serverName(), "§7摄影 · §f" + playerName,
                "§8可用制图台和空地图加印赠友", "§7显影时也能用 /minemories gift 玩家名 赠送"));
        item.setItemMeta(meta);
        if (fromNegative) {
            if (!store.develop(photoId, map.getId())) throw new IllegalStateException("底片已冲洗");
        } else store.savePrint(photoId, map.getId(), pixels, 1, 0, 0, info);
        return item;
    }

    /** 保存无边框母图及两种缩小版本，制图台可直接按目标网格取用。 */
    void saveMural(UUID photoId, byte[] pixels) {
        if (!MapPaletteCodec.validMural(pixels)) {
            throw new IllegalArgumentException("La ampliación Instax no es válida");
        }
        store.saveRender(photoId, 4, pixels);
        store.saveRender(photoId, 3, MapPaletteCodec.resize(pixels,
                MapPaletteCodec.MURAL_SIZE, MapPaletteCodec.MAP_SIZE * 3));
        store.saveRender(photoId, 2, MapPaletteCodec.resize(pixels,
                MapPaletteCodec.MURAL_SIZE, MapPaletteCodec.MAP_SIZE * 2));
    }

    private ItemStack createPrintCopy(org.bukkit.World world, ItemStack original,
                                      CameraStore.PrintRecord print) {
        MapView map = Bukkit.createMap(world);
        installRenderer(map, print.pixels());
        store.savePrint(print.photoId(), map.getId(), print.pixels());
        ItemStack item = original.clone();
        item.setAmount(1);
        MapMeta meta = (MapMeta) item.getItemMeta();
        meta.setMapView(map);
        meta.getPersistentDataContainer().remove(copyPreviewKey);
        meta.getPersistentDataContainer().remove(enlargementPreviewKey);
        item.setItemMeta(meta);
        return item;
    }

    /** 加入游戏时恢复已提交但未确认的拼块，不重复发放背包中已有的 mapId。 */
    private boolean deliverPendingTiles(Player player) {
        List<CameraStore.PendingTile> pending = store.pendingTiles(player.getUniqueId());
        if (pending.isEmpty()) return true;
        var held = new java.util.HashSet<Integer>();
        for (ItemStack item : player.getInventory().getContents()) {
            if (item != null && item.getType() == Material.FILLED_MAP && item.getItemMeta() instanceof MapMeta meta
                    && meta.getMapView() != null) held.add(meta.getMapView().getId());
        }
        List<Integer> delivered = new ArrayList<>();
        for (var tile : pending) {
            MapView map = Bukkit.getMap(tile.mapId());
            if (map == null) {
                plugin.getLogger().warning("Falta el mapa pendiente #" + tile.mapId() + "; revisa la copia del mundo.");
                continue;
            }
            if (held.contains(tile.mapId()) || player.getInventory().addItem(createPrintTile(map, tile.gridSize(),
                    tile.tileX(), tile.tileY(), tile.title())).isEmpty()) delivered.add(tile.mapId());
        }
        if (!delivered.isEmpty()) store.acknowledgeTiles(player.getUniqueId(), delivered);
        if (delivered.size() == pending.size()) return true;
        player.sendMessage("§e尚有壁画未领取，请清理背包后重新登录。");
        return false;
    }

    private static ItemStack createPrintTile(MapView map, int gridSize, int tileX, int tileY, String title) {
        ItemStack item = new ItemStack(Material.FILLED_MAP);
        MapMeta meta = (MapMeta) item.getItemMeta();
        meta.setMapView(map);
        int index = tileY * gridSize + tileX + 1;
        int total = gridSize * gridSize;
        meta.setDisplayName("§f" + title + " §7(" + index + "/" + total + ")");
        meta.setLore(List.of("§7行 §f" + (tileY + 1) + "§7，列 §f" + (tileX + 1),
                "§8可在制图台复制"));
        item.setItemMeta(meta);
        return item;
    }

    static byte[] muralTile(byte[] mural, int gridSize, int tileX, int tileY) {
        byte[] tile = new byte[MapPaletteCodec.PIXEL_COUNT];
        int muralSize = MapPaletteCodec.MAP_SIZE * gridSize;
        for (int y = 0; y < MapPaletteCodec.MAP_SIZE; y++) {
            int sourceOffset = (tileY * MapPaletteCodec.MAP_SIZE + y) * muralSize
                    + tileX * MapPaletteCodec.MAP_SIZE;
            System.arraycopy(mural, sourceOffset, tile, y * MapPaletteCodec.MAP_SIZE,
                    MapPaletteCodec.MAP_SIZE);
        }
        return tile;
    }

    private static String photographTitle(ItemStack photograph) {
        if (photograph != null && photograph.hasItemMeta()) {
            ItemMeta meta = photograph.getItemMeta();
            if (meta.hasDisplayName()) {
                String title = cleanTitle(meta.getDisplayName());
                if (!title.isBlank()) {
                    return title;
                }
            }
        }
        return "Minemories 照片";
    }

    static String itemTitle(String caption) {
        String title = cleanTitle(caption);
        return title.isBlank() ? "Minemories 照片" : title;
    }

    private static String cleanTitle(String input) {
        if (input == null) {
            return "";
        }
        StringBuilder clean = new StringBuilder();
        boolean formatting = false;
        for (int offset = 0; offset < input.length();) {
            int codePoint = input.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (formatting) {
                formatting = false;
                continue;
            }
            if (codePoint == '§') {
                formatting = true;
                continue;
            }
            if (Character.isWhitespace(codePoint)) {
                if (!clean.isEmpty() && clean.charAt(clean.length() - 1) != ' ') {
                    clean.append(' ');
                }
            } else if (!Character.isISOControl(codePoint)) {
                clean.appendCodePoint(codePoint);
            }
        }
        String value = clean.toString().strip();
        int count = value.codePointCount(0, value.length());
        if (count <= 64) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, 64)).stripTrailing();
    }

    private void restorePrints() {
        int restored = 0;
        for (CameraStore.PrintRecord print : store.prints()) {
            MapView map = Bukkit.getMap(print.mapId());
            if (map != null) {
                installRenderer(map, print.pixels());
                restored++;
            }
        }
        if (restored > 0) {
            plugin.getLogger().info("Impresiones fotográficas restauradas: " + restored + ".");
        }
    }

    private static void installRenderer(MapView map, byte[] pixels) {
        installRenderer(map, pixels, false);
    }

    private static void installRenderer(MapView map, byte[] pixels, boolean fresh) {
        for (var renderer : List.copyOf(map.getRenderers())) {
            map.removeRenderer(renderer);
        }
        map.setTrackingPosition(false);
        map.setUnlimitedTracking(false);
        map.setLocked(true);
        map.addRenderer(new StaticPhotoMapRenderer(pixels, fresh));
    }


    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareAnvil(PrepareAnvilEvent event) {
        ItemStack first = event.getInventory().getFirstItem();
        ItemStack second = event.getInventory().getSecondItem();
        if (first == null || !KIND_CAMERA.equals(kind(first))) {
            return;
        }
        if (second != null && KIND_CAMERA.equals(kind(second))) {
            event.setResult(null);
            return;
        }
        if (second == null || second.getType() != Material.GOLD_INGOT) {
            return;
        }
        CameraValidation validation = validateCamera(first);
        if (!validation.valid() || validation.record().damage() <= 0) {
            event.setResult(null);
            return;
        }
        int perGold = plugin.settings().repairPerGold();
        int materials = Math.min(second.getAmount(),
                (validation.record().damage() + perGold - 1) / perGold);
        int target = Math.max(0, validation.record().damage() - materials * perGold);
        ItemStack preview = cameraItem(validation.record().repaired(target), first, true);
        event.getView().setRepairItemCountCost(materials);
        event.getView().setRepairCost(1 + materials);
        event.getView().setMaximumRepairCost(1000);
        event.setResult(preview);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAnvilTake(InventoryClickEvent event) {
        if (event.getRawSlot() != 2 || !(event.getView().getTopInventory() instanceof org.bukkit.inventory.AnvilInventory anvil)) {
            return;
        }
        ItemStack result = event.getCurrentItem();
        ItemStack first = anvil.getFirstItem();
        if (result == null || first == null) {
            return;
        }
        Integer target = result.getItemMeta().getPersistentDataContainer()
                .get(repairTargetKey, PersistentDataType.INTEGER);
        if (target == null) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player user) || !Access.BODY.require(user)) {
            event.setCancelled(true);
            return;
        }
        CameraValidation validation = validateCamera(first);
        if (!validation.valid()) {
            event.setCancelled(true);
            return;
        }
        Optional<CameraStore.CameraRecord> repaired = store.repair(
                validation.record().id(), validation.record().revision(), target);
        if (repaired.isEmpty()) {
            event.setCancelled(true);
            if (event.getWhoClicked() instanceof Player player) {
                player.sendMessage("§c相机已变更，修复已取消。");
            }
            return;
        }
        event.setCurrentItem(cameraItem(repaired.get(), first));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMend(PlayerItemMendEvent event) {
        ItemStack item = event.getItem();
        if (!KIND_CAMERA.equals(kind(item))) {
            return;
        }
        if (!Access.BODY.allowed(event.getPlayer())) { event.setCancelled(true); return; }
        CameraValidation validation = validateCamera(item);
        if (!validation.valid()) {
            event.setCancelled(true);
            if (!validation.unavailable()) invalidateCamera(event.getPlayer(), item, validation.duplicate(), validation.message());
            return;
        }
        int target = Math.max(0, validation.record().damage() - event.getRepairAmount());
        Optional<CameraStore.CameraRecord> repaired = store.repair(
                validation.record().id(), validation.record().revision(), target);
        if (repaired.isEmpty()) {
            event.setCancelled(true);
            return;
        }
        ItemStack updated = cameraItem(repaired.get(), item);
        ItemMeta meta = updated.getItemMeta();
        if (meta instanceof Damageable damageable) {
            // 事件返回后，原版逻辑会应用本次修复量。
            damageable.setDamage(validation.record().damage());
        }
        updated.setItemMeta(meta);
        item.setItemMeta(updated.getItemMeta());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        discoverRecipes(event.getPlayer());
        migrateInventory(event.getPlayer());
        deliverPendingTiles(event.getPlayer());
        commissions.payouts.remind(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        cancelTimer(playerId);
        aiming.remove(playerId);
        rear.remove(playerId);
        lastControl.remove(playerId);
        lastPanel.remove(playerId);
        dialLimits.remove(playerId);
        viewer.quit(playerId);
        community.quit(playerId);
        invalidateCapture(playerId);
    }

    // 只迁移曾经发放的默认名称。自定义名字即使含有旧服名也不匹配。
    static boolean legacyCameraName(String name) {
        return "§6金胡萝卜 · 摄影相机".equals(name) || "§c金胡萝卜 · 损坏的相机".equals(name);
    }

    private static boolean hasCameraModel(ItemMeta meta, CameraBody.Model model) {
        var strings = meta.getCustomModelDataComponent().getStrings();
        return strings.equals(cameraModelStrings(model, strings));
    }

    private static boolean hasBodyLore(ItemMeta meta, CameraBody body, boolean enabled) {
        var lore = meta.getLore();
        String status = body.model().title + " · " + (enabled ? body.summary() : "机身消耗关闭");
        return lore != null && lore.stream().anyMatch(line -> status.equals(cleanTitle(line)));
    }

    private void migrateInventory(Player player) {
        for (int slot = 0; slot < player.getInventory().getSize(); slot++) {
            ItemStack item = player.getInventory().getItem(slot);
            String itemKind = kind(item);
            if (KIND_CAMERA.equals(itemKind)) {
                CameraValidation validation = validateCamera(item);
                if (validation.valid() && (!CameraItems.matches(item, cameraBase(validation.record()))
                        || legacyCameraName(item.getItemMeta().getDisplayName())
                        || !cleanTitle(cameraName(validation.record())).equals(cleanTitle(item.getItemMeta().getItemName()))
                        || !hasCameraModel(item.getItemMeta(), validation.record().body().model())
                        || !hasBodyLore(item.getItemMeta(), validation.record().body(), plugin.settings().bodyResources()))) {
                    player.getInventory().setItem(slot, cameraItem(validation.record(), item));
                }
            } else if (KIND_ROLL.equals(itemKind) && !CameraItems.matches(item, items.film())) {
                RollValidation validation = validateRoll(item);
                if (validation.valid()) player.getInventory().setItem(slot, rollItem(validation.record(), item));
            } else if (KIND_BROKEN_CAMERA.equals(itemKind) && !CameraItems.matches(item, items.broken())) {
                player.getInventory().setItem(slot, CameraItems.apply(items.broken(), item));
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDespawn(ItemDespawnEvent event) {
        destroy(event.getEntity().getItemStack());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRemove(EntityRemoveEvent event) {
        if (!(event.getEntity() instanceof Item item)) {
            return;
        }
        EntityRemoveEvent.Cause cause = event.getCause();
        if (cause == EntityRemoveEvent.Cause.DESPAWN || cause == EntityRemoveEvent.Cause.OUT_OF_WORLD
                || cause == EntityRemoveEvent.Cause.DEATH || cause == EntityRemoveEvent.Cause.EXPLODE
                || cause == EntityRemoveEvent.Cause.DISCARD) {
            destroy(item.getItemStack());
        }
    }

    private void destroy(ItemStack item) {
        if (KIND_CAMERA.equals(kind(item))) {
            CameraValidation validation = validateCamera(item);
            if (validation.valid()) {
                store.destroyCamera(validation.record().id(), validation.record().revision());
            }
        } else if (KIND_ROLL.equals(kind(item))) {
            RollValidation validation = validateRoll(item);
            if (validation.valid()) {
                store.destroyRoll(validation.record().id(), validation.record().revision());
            }
        } else {
            Optional<CameraStore.PrintRecord> print = print(item);
            if (print.isPresent() && print.get().gridSize() == 1) {
                int map = print.get().mapId();
                if (store.consumeOriginal(map).consumed() && plugin.projections != null)
                    plugin.projections.invalidatePrint(map);
            }
        }
    }

    private long nextValidationWarning;

    private String unavailable(String reason) {
        long now = System.currentTimeMillis();
        if (now >= nextValidationWarning) {
            plugin.getLogger().warning("Verificación suspendida: " + reason);
            nextValidationWarning = now + 30_000;
        }
        return "§e暂时无法验证物品，请稍后重试。";
    }

    private CameraValidation validateCamera(ItemStack item) {
        try {
            ItemMeta meta = item == null ? null : item.getItemMeta();
            if (meta == null || !KIND_CAMERA.equals(kind(item))) {
                return CameraValidation.failure(false, "相机尚未登记。");
            }
            PersistentDataContainer data = meta.getPersistentDataContainer();
            UUID id = UUID.fromString(required(data, idKey, PersistentDataType.STRING));
            long revision = required(data, revisionKey, PersistentDataType.LONG);
            String state = required(data, stateKey, PersistentDataType.STRING);
            int damage = required(data, damageKey, PersistentDataType.INTEGER);
            int maximum = required(data, maximumKey, PersistentDataType.INTEGER);
            String keyId = required(data, keyIdKey, PersistentDataType.STRING);
            String signature = required(data, signatureKey, PersistentDataType.STRING);
            CameraStore.CameraRecord itemRecord = new CameraStore.CameraRecord(
                    id, revision, state, damage, 0, maximum);
            if (!security.hasKey(keyId)) {
                return new CameraValidation(false, false, true, unavailable("Falta una clave en security.yml"), null);
            }
            if (!security.verify(keyId, cameraCanonical(itemRecord, keyId), signature)) {
                return CameraValidation.failure(false, "相机签名不匹配。");
            }
            Optional<CameraStore.CameraRecord> stored = store.camera(id);
            if (stored.isEmpty()) {
                return CameraValidation.failure(false, "未找到相机登记记录。");
            }
            CameraStore.CameraRecord record = stored.get();
            if (revision != record.revision()) {
                return CameraValidation.failure(revision < record.revision(),
                        revision < record.revision() ? "检测到重复副本。" : "物品版本无效。");
            }
            int actualDamage = meta instanceof Damageable damageable ? damageable.getDamage() : -1;
            if (!state.equals(record.state()) || damage != record.damage() || maximum != record.maxDamage()
                    || actualDamage != damage) {
                return CameraValidation.failure(false, "相机状态与登记记录不符。");
            }
            return CameraValidation.success(record);
        } catch (IllegalStateException exception) {
            return new CameraValidation(false, false, true, unavailable(exception.getMessage()), null);
        } catch (IllegalArgumentException exception) {
            return CameraValidation.failure(false, "相机数据损坏。");
        }
    }

    private RollValidation validateRoll(ItemStack item) {
        try {
            ItemMeta meta = item == null ? null : item.getItemMeta();
            if (meta == null || !KIND_ROLL.equals(kind(item))) {
                return RollValidation.failure(false, "胶卷尚未登记。");
            }
            PersistentDataContainer data = meta.getPersistentDataContainer();
            UUID id = UUID.fromString(required(data, idKey, PersistentDataType.STRING));
            long revision = required(data, revisionKey, PersistentDataType.LONG);
            String state = required(data, stateKey, PersistentDataType.STRING);
            int exposures = required(data, exposuresKey, PersistentDataType.INTEGER);
            int capacity = required(data, capacityKey, PersistentDataType.INTEGER);
            String keyId = required(data, keyIdKey, PersistentDataType.STRING);
            String signature = required(data, signatureKey, PersistentDataType.STRING);
            CameraStore.RollRecord itemRecord = new CameraStore.RollRecord(
                    id, revision, state, exposures, capacity, null, null,
                    FilmStock.valueOf(data.getOrDefault(key("stock"), PersistentDataType.STRING, "INSTANT")));
            if (!security.hasKey(keyId)) {
                return new RollValidation(false, false, true, unavailable("Falta una clave en security.yml"), null);
            }
            if (!security.verify(keyId, rollCanonical(itemRecord, keyId), signature)) {
                return RollValidation.failure(false, "胶卷签名不匹配。");
            }
            Optional<CameraStore.RollRecord> stored = store.roll(id);
            if (stored.isEmpty()) {
                return RollValidation.failure(false, "未找到胶卷登记记录。");
            }
            CameraStore.RollRecord record = stored.get();
            if (record.cameraId() != null) {
                return RollValidation.failure(true, "该胶卷已装入相机。");
            }
            if (revision != record.revision()) {
                return RollValidation.failure(revision < record.revision(), "检测到重复副本。");
            }
            if (!state.equals(record.state()) || exposures != record.exposures() || capacity != record.capacity()
                    || itemRecord.stock() != record.stock()) {
                return RollValidation.failure(false, "胶卷状态与登记记录不符。");
            }
            return RollValidation.success(record);
        } catch (IllegalStateException exception) {
            return new RollValidation(false, false, true, unavailable(exception.getMessage()), null);
        } catch (IllegalArgumentException exception) {
            return RollValidation.failure(false, "胶卷数据损坏。");
        }
    }

    private void invalidateCamera(Player player, ItemStack item, boolean duplicate, String reason) {
        if (!KIND_CAMERA.equals(kind(item))) return;
        ItemMeta meta = CameraItems.apply(items.broken(), item).getItemMeta();
        meta.setDisplayName(duplicate ? "§4重复的相机" : "§4异常相机");
        meta.setLore(List.of("§c物品已永久锁定", "§7" + reason,
                "§8无法修复或使用胶卷"));
        meta.getPersistentDataContainer().set(kindKey, PersistentDataType.STRING, KIND_BROKEN_CAMERA);
        meta.getPersistentDataContainer().remove(signatureKey);
        if (meta instanceof Damageable damageable) {
            damageable.setDamage(Math.max(1, damageable.getMaxDamage()));
        }
        item.setItemMeta(meta);
        player.sendMessage("§c" + reason + "此副本已锁定，原相机不受影响。");
        plugin.getLogger().warning("Cámara inválida detectada en " + player.getName() + " ("
                + player.getUniqueId() + "): " + reason);
    }

    private void invalidateRoll(Player player, ItemStack item, boolean duplicate, String reason, int slot) {
        ItemMeta meta = CameraItems.apply(items.film(), item).getItemMeta();
        meta.setDisplayName(duplicate ? "§4重复的胶卷" : "§4失效的胶卷");
        meta.setLore(List.of("§c胶卷已永久锁定", "§7" + reason));
        meta.getPersistentDataContainer().set(kindKey, PersistentDataType.STRING, KIND_BROKEN_ROLL);
        meta.getPersistentDataContainer().remove(signatureKey);
        item.setItemMeta(meta);
        player.getInventory().setItem(slot, item);
        player.sendMessage("§c" + reason + "此胶卷已锁定。");
        plugin.getLogger().warning("Rollo inválido detectado en " + player.getName() + " ("
                + player.getUniqueId() + "): " + reason);
    }

    private String kind(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return "";
        }
        return item.getItemMeta().getPersistentDataContainer().getOrDefault(
                kindKey, PersistentDataType.STRING, "");
    }

    private void clearIdentity(PersistentDataContainer data) {
        data.remove(kindKey);
        data.remove(idKey);
        data.remove(revisionKey);
        data.remove(stateKey);
        data.remove(damageKey);
        data.remove(maximumKey);
        data.remove(exposuresKey);
        data.remove(capacityKey);
        data.remove(key("stock"));
        data.remove(keyIdKey);
        data.remove(signatureKey);
        data.remove(repairTargetKey);
    }

    private static <P, C> C required(PersistentDataContainer data, NamespacedKey key,
                                     PersistentDataType<P, C> type) {
        C value = data.get(key, type);
        if (value == null) {
            throw new IllegalArgumentException("Falta " + key);
        }
        return value;
    }

    private static String cameraCanonical(CameraStore.CameraRecord record, String keyId) {
        return "1|camera|" + record.id() + '|' + record.revision() + '|' + record.state() + '|'
                + record.damage() + '|' + record.maxDamage() + '|' + keyId;
    }

    private static String rollCanonical(CameraStore.RollRecord record, String keyId) {
        return "1|roll|" + record.id() + '|' + record.revision() + '|' + record.state() + '|'
                + record.exposures() + '|' + record.capacity() + '|' + keyId
                + (record.stock() == FilmStock.INSTANT ? "" : "|" + record.stock().name());
    }

    private String token() {
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private void purgeExpiredCaptures() {
        long now = System.currentTimeMillis();
        captures.entrySet().removeIf(entry -> {
            boolean expired = entry.getValue().expiresAt() < now;
            if (expired) {
                captureByPlayer.remove(entry.getValue().playerId(), entry.getKey());
            }
            return expired;
        });
    }

    private void invalidateCapture(UUID playerId) {
        String token = captureByPlayer.remove(playerId);
        if (token != null) {
            captures.remove(token);
        }
    }

    CameraStore.Stats stats() {
        return store.stats();
    }

    void give(Player player, CameraBody.Model model, int amount) {
        for (int index = 0; index < amount; index++) {
            ItemStack item = model == null ? createRollItem() : createCameraItem(model);
            Map<Integer, ItemStack> remaining = player.getInventory().addItem(item);
            remaining.values().forEach(value -> player.getWorld().dropItemNaturally(player.getLocation(), value));
        }
    }

    @Override
    public void close() {
        captures.clear();
        captureByPlayer.clear();
        aiming.clear();
        rear.clear();
        lastControl.clear();
        lastPanel.clear();
        dialLimits.clear();
        timers.values().forEach(org.bukkit.scheduler.BukkitTask::cancel);
        timers.clear();
        panel.close();
        studio.close();
        wall.close();
        viewer.close();
        community.close();
        Bukkit.removeRecipe(cameraRecipe);
        Bukkit.removeRecipe(cinemaRecipe);
        Bukkit.removeRecipe(rollRecipe);
        EMULSIONS.keySet().forEach(stock -> Bukkit.removeRecipe(key(stock.id)));
        STUDIO_RECIPES.forEach(name -> Bukkit.removeRecipe(key(name)));
        Bukkit.removeRecipe(key("tripod"));
        GLASS.keySet().forEach(mm -> Bukkit.removeRecipe(key("prime_" + mm)));
        TINTS.keySet().forEach(lens -> Bukkit.removeRecipe(lensKey(lens)));
        Bukkit.removeRecipe(key("instax_enlargement_recipe"));
        store.close();
    }

    /** 关联本次曝光和物品身份；与稍后创建的 Minecraft 地图编号不同。 */
    record CaptureReservation(UUID photoId, UUID cameraId, UUID rollId, FilmStock stock) {
    }

    record CaptureSession(UUID playerId, UUID cameraId, long cameraRevision, long expiresAt, CameraStore.ShotInfo info) {
    }

    record AimSession(UUID cameraId, long cameraRevision, long startedAt, int distance, boolean editing) {
        boolean matches(UUID id, long revision, long now) {
            return cameraId.equals(id) && cameraRevision == revision && now - startedAt <= 60_000L;
        }

        AimSession edit(boolean value) {
            return new AimSession(cameraId, cameraRevision, startedAt, distance, value);
        }

        boolean shootOnRelease(boolean sneaking) { return !sneaking && !editing; }
    }

    private record CameraValidation(boolean valid, boolean duplicate, boolean unavailable, String message,
                                    CameraStore.CameraRecord record) {
        static CameraValidation success(CameraStore.CameraRecord record) {
            return new CameraValidation(true, false, false, "", record);
        }

        static CameraValidation failure(boolean duplicate, String message) {
            return new CameraValidation(false, duplicate, false, message, null);
        }
    }

    private record RollValidation(boolean valid, boolean duplicate, boolean unavailable, String message,
                                  CameraStore.RollRecord record) {
        static RollValidation success(CameraStore.RollRecord record) {
            return new RollValidation(true, false, false, "", record);
        }

        static RollValidation failure(boolean duplicate, String message) {
            return new RollValidation(false, duplicate, false, message, null);
        }
    }

    private record EnlargementSource(CameraStore.PrintRecord print, int gridSize, int paperCost) {
        int mapCount() {
            return gridSize * gridSize;
        }
    }
}
