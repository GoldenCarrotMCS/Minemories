package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.MapPaletteCodec;
import dev.becerritoo.minemories.common.WallPhoto;
import java.util.LinkedHashMap;
import java.util.UUID;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

import static dev.becerritoo.minemories.paper.CameraPanel.icon;

/** 每张墙贴只用一个固定朝向的 TextDisplay。原物品随实体存档，不创建第二张地图。 */
final class PhotoWall implements Listener {
    private final CameraService cameras;
    private final CameraStore store;
    private final PhotoAssetStore assets;
    private final NamespacedKey dimensions, original, owner, mount, resourceId;
    private final LinkedHashMap<UUID, TextDisplay> loaded = new LinkedHashMap<>();
    private final BukkitTask check;
    final WallTransfers transfers;

    PhotoWall(MinemoriesPlugin plugin, CameraService cameras, CameraStore store) {
        this.cameras = cameras;
        this.store = store;
        this.assets = plugin.assets();
        dimensions = new NamespacedKey(plugin, "wall_size");
        original = new NamespacedKey(plugin, "wall_original");
        owner = new NamespacedKey(plugin, "wall_owner");
        mount = new NamespacedKey(plugin, "wall_mount");
        resourceId = new NamespacedKey(plugin, "wall_resource_id");
        for (World world : Bukkit.getWorlds()) world.getEntitiesByClass(TextDisplay.class).forEach(this::track);
        transfers = new WallTransfers(plugin, this, store);
        check = Bukkit.getScheduler().runTaskTimer(plugin, this::checkSupports, 1L, 1L);
    }

    private WallSize manualSize(ItemStack item) {
        var data = item.getItemMeta().getPersistentDataContainer().get(dimensions, PersistentDataType.INTEGER_ARRAY);
        return WallSize.stored(data);
    }

    void configure(Player player, String[] args) {
        if (!cameras.allowPanel(player) || !Access.SIZE.require(player)) return;
        var item = player.getInventory().getItemInMainHand().clone();
        var print = cameras.print(item).filter(p -> p.gridSize() == 1).orElse(null);
        if (item.getAmount() != 1 || print == null) {
            player.sendMessage("§e请主手持一张已登记的单格照片。");
            return;
        }
        if (args.length == 2 && args[1].equalsIgnoreCase("auto")) {
            apply(player, item, null);
            return;
        }
        var source = assets.wallSource(print.photoId());
        if (args.length == 1) {
            menu(player, item, source, manualSize(item));
            return;
        }
        if (args.length == 2 && args[1].equalsIgnoreCase("max")) {
            apply(player, item, maximum(source));
            return;
        }
        WallSize bounds;
        try {
            if (args.length != 3) throw new IllegalArgumentException();
            bounds = WallSize.parse(args[1], args[2]);
        } catch (IllegalArgumentException invalid) {
            player.sendMessage("§e/minemories size auto、max 或 <宽> <高> · 每边 0.25–16 格，步长 0.25 格。");
            return;
        }
        apply(player, item, source == null ? bounds : source.within(bounds));
    }

    static WallSize maximum(WallSize.Source source) {
        return (source == null ? new WallSize.Source(1, 1) : source).largest();
    }

    private void menu(Player player, ItemStack item, WallSize.Source source, WallSize manual) {
        var recommended = source == null ? WallSize.DEFAULT : source.best(WallPhoto.MAX_QUARTERS);
        var value = manual == null ? recommended : manual;
        var menu = new Studio.Menu(Access.SIZE, 27, (manual == null ? "自动" : "手动") + " · " + value.label());
        var ratio = source == null ? new WallSize.Source(1, 1) : source;
        String range = source == null ? "无真彩归档 · 默认 1 × 1 格" : "推荐 "
                + source.fit(source.minimum()).label() + " 至 " + source.fit(source.maximum()).label();
        menu.button(4, icon(Material.COMPASS, "恢复自动 · " + recommended.label(),
                source == null ? "使用基础预览" : "底库 " + source.width() + " × " + source.height() + " 像素",
                range, "优先原图比例，墙面不足时缩小", "点击后请在中央保存"), () -> menu(player, item, source, null));
        var largest = maximum(source);
        for (int step : new int[]{-1, 1}) {
            int edge = value.longest() + step;
            if (edge < 1 || edge > largest.longest()) continue;
            var next = ratio.fit(edge);
            menu.button(22 + step * 2, icon(Material.MAP, (step < 0 ? "缩小" : "放大") + " · " + next.label(),
                    "按原图比例取最近的 0.25 格"), () -> menu(player, item, source, next));
        }
        menu.button(12, icon(Material.ITEM_FRAME, "按比例放到最大 · " + largest.label(),
                "每边最多 16 格，放大不会增加原图像素", "点击后请在中央保存"), () -> menu(player, item, source, largest));
        // 快速跨档，不需要从小照片逐次点击 60 次。无底库的旧照片保留手动宽高。
        for (int i = 0; i < 4; i++) {
            int step = i % 2 == 0 ? -1 : 1;
            WallSize next;
            String name;
            if (source == null) {
                int w = value.width() + (i < 2 ? step : 0), h = value.height() + (i >= 2 ? step : 0);
                if (!WallPhoto.validSize(w, h)) continue;
                next = new WallSize(w, h);
                name = (i < 2 ? "宽" : "高") + (step < 0 ? " −" : " +") + "0.25 格";
            } else {
                int blocks = i < 2 ? 1 : 4;
                int edge = Math.clamp(value.longest() + step * blocks * 4, 1, largest.longest());
                if (step < 0 ? edge >= value.longest() : edge <= value.longest()) continue;
                next = source.fit(edge);
                name = (step < 0 ? "缩小" : "放大") + " " + Math.abs(edge - value.longest()) / 4.0 + " 格 · " + next.label();
            }
            menu.button(i < 2 ? 10 + i : 13 + i, icon(Material.PAPER, name), () -> menu(player, item, source, next));
        }
        menu.button(13, icon(Material.PAINTING, "保存 · " + value.label(), range,
                "需要 " + value.columns() + " × " + value.rows() + " 格实墙",
                ratio.retained(value) == 1 ? "保持原比例" : "居中裁切，保留约 " + Math.round(100 * ratio.retained(value)) + "%",
                "主手持照片，潜行右键墙面左下角", "空手潜行右键可取回"), () -> apply(player, item, manual));
        menu.button(22, icon(Material.ARROW, "长边 1 格 · " + ratio.fit(4).label()), () -> menu(player, item, source, ratio.fit(4)));
        player.openInventory(menu.inventory);
    }

    private void apply(Player player, ItemStack expected, WallSize value) {
        if (!Access.SIZE.require(player)) return;
        var item = player.getInventory().getItemInMainHand();
        if (!expected.equals(item) || cameras.print(item).filter(p -> p.gridSize() == 1).isEmpty()) {
            player.sendMessage("§e手中的照片已更换，请重新设置。");
            return;
        }
        item.editMeta(meta -> {
            var data = meta.getPersistentDataContainer();
            if (value == null) data.remove(dimensions);
            else data.set(dimensions, PersistentDataType.INTEGER_ARRAY, new int[] {value.width(), value.height()});
        });
        player.getInventory().setItemInMainHand(item);
        player.sendMessage("§a墙贴尺寸：" + (value == null ? "自动适配" : value.label()) + "。潜行右键墙面左下角贴上照片。");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void interact(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND
                || event.getClickedBlock() == null || !event.getPlayer().isSneaking()) return;
        var face = event.getBlockFace();
        if (face.getModY() != 0 || Math.abs(face.getModX()) + Math.abs(face.getModZ()) != 1) return;
        var player = event.getPlayer();
        var block = event.getClickedBlock();
        ItemStack held = player.getInventory().getItemInMainHand();
        if (held.getType().isAir()) {
            var display = find(block, face);
            if (display == null || !cameras.allowPanel(player) || !Access.REMOVE.require(player)) return;
            event.setCancelled(true);
            var data = display.getPersistentDataContainer();
            if (!player.getUniqueId().toString().equals(data.get(owner, PersistentDataType.STRING))
                    && !Access.WALL_ADMIN.allowed(player)) {
                player.sendMessage("§e只有张贴者或管理员可取回照片。");
                return;
            }
            var photo = displayed(display);
            if (photo == null || !player.getInventory().getItemInMainHand().getType().isAir()) return;
            loaded.remove(display.getUniqueId());
            display.remove();
            player.getInventory().setItemInMainHand(photo);
            player.sendMessage("§a已取回原照片。");
            return;
        }
        if (held.getType() != Material.FILLED_MAP || player.getGameMode() == GameMode.ADVENTURE) return;
        var print = cameras.print(held).filter(p -> p.gridSize() == 1).orElse(null);
        if (print == null || !cameras.allowPanel(player) || !Access.PLACE.require(player)) return;
        event.setCancelled(true);
        if (held.getAmount() != 1) {
            player.sendMessage("§e请单独拿出一张照片。");
            return;
        }
        var manual = manualSize(held);
        var size = manual != null ? manual : automaticSize(block, face, assets.wallSource(print.photoId()));
        var area = new Area(block.getX(), block.getY(), block.getZ(), face.getModX(), face.getModZ(), size.columns(), size.rows());
        World world = block.getWorld();
        if (support(area, world, true) != Support.READY) {
            player.sendMessage("§e请从左下角选取 " + area.w + " × " + area.h + " 格完整实墙，前方需空出一格且不能重叠。用 /minemories size 调整。");
            return;
        }
        ItemStack photo = held.clone();
        var pixels = store.render(print.photoId(), 4).filter(MapPaletteCodec::validMural).orElse(print.pixels());
        Component preview = picture(size, pixels);
        var display = world.spawn(area.center(world), TextDisplay.class, entity -> {
            var data = entity.getPersistentDataContainer();
            data.set(original, PersistentDataType.BYTE_ARRAY, photo.serializeAsBytes());
            data.set(owner, PersistentDataType.STRING, player.getUniqueId().toString());
            data.set(mount, PersistentDataType.INTEGER_ARRAY, area.encode());
            data.set(resourceId, PersistentDataType.STRING, print.photoId().toString());
            data.set(dimensions, PersistentDataType.INTEGER_ARRAY, new int[]{size.width(), size.height()});
            entity.setPersistent(true);
            entity.setInvulnerable(true);
            entity.setBillboard(Display.Billboard.FIXED);
            entity.setBrightness(new Display.Brightness(15, 15));
            entity.setViewRange(0.5f);
            entity.setLineWidth(1024);
            entity.setBackgroundColor(Color.fromARGB(0));
            entity.setShadowed(false);
            var transform = entity.getTransformation();
            // TextDisplay 每字体单位 0.025 格，字形及行高均为 10，恰好对应尺寸的 1/4 格单位。
            transform.getScale().set((float) size.width() / size.pixelsWide(), (float) size.height() / size.pixelsHigh(), 1);
            transform.getTranslation().set(0, -size.height() / 8f, 0);
            entity.setTransformation(transform);
            var tag = new WallPhoto.Tag(entity.getUniqueId(), print.photoId(), size.width(), size.height());
            entity.text(preview.insertion(tag.marker()));
        });
        if (!display.isValid() || !photo.equals(player.getInventory().getItemInMainHand())) {
            display.remove();
            player.sendMessage("§e无法张贴，未消耗照片。");
            return;
        }
        player.getInventory().setItemInMainHand(null);
        track(display);
        player.sendMessage("§a已张贴 " + size.label() + " 的照片。空手潜行右键墙面取回。");
    }

    private WallSize automaticSize(Block block, BlockFace face, WallSize.Source source) {
        if (source == null) return WallSize.DEFAULT;
        var size = source.best(WallPhoto.MAX_QUARTERS);
        while (size.longest() > 4) {
            var area = new Area(block.getX(), block.getY(), block.getZ(), face.getModX(), face.getModZ(), size.columns(), size.rows());
            if (support(area, block.getWorld(), true) == Support.READY) break;
            // 只在需要的整数墙面发生变化时重新检查方块和重叠。
            do { size = source.best(size.longest() - 1); }
            while (size.columns() == area.w && size.rows() == area.h);
        }
        return size;
    }

    int heldMap(Player host) {
        var item = host.getInventory().getItemInMainHand();
        if (item.getType() == org.bukkit.Material.FILLED_MAP && item.getItemMeta() instanceof org.bukkit.inventory.meta.MapMeta meta
                && meta.getMapView() != null) return meta.getMapView().getId();
        return -1;
    }

    CameraStore.Exhibit exhibit(int map, UUID who, String name) throws java.sql.SQLException {
        return store.exhibit(map, who, name).orElse(null);
    }

    VideoLibrary.Copies slide(CameraStore.Exhibit photo, UUID who, String name, boolean hd) throws Exception {
        if (!photo.equals(exhibit(photo.map(), who, name))) return null;
        return Gallery.slide(assets.exhibit(photo), hd);
    }

    UUID target(Player host) {
        var hit = host.rayTraceBlocks(6);
        if (hit == null || hit.getHitBlock() == null || hit.getHitBlockFace() == null) return null;
        var display = find(hit.getHitBlock(), hit.getHitBlockFace());
        if (display == null || visible(host, display.getUniqueId()) == null) return null;
        return canProject(host, display.getUniqueId()) ? display.getUniqueId() : null;
    }

    boolean inRange(Player player, UUID id) {
        var display = loaded.get(id);
        return display != null && display.isValid() && display.getWorld() == player.getWorld()
                && display.getLocation().distanceSquared(player.getEyeLocation()) <= WallPhoto.RANGE * WallPhoto.RANGE;
    }

    boolean canProject(Player player, UUID id) {
        return inRange(player, id) && (Access.VIDEO_ADMIN.allowed(player) || player.getUniqueId().toString()
                .equals(loaded.get(id).getPersistentDataContainer().get(owner, PersistentDataType.STRING)));
    }

    // 只认可由本插件张贴、仍在玩家追踪范围内的墙贴。旧墙贴没有尺寸授权标识。
    WallPhoto.Tag visible(Player player, UUID id) {
        TextDisplay display = loaded.get(id);
        if (display == null || !display.isValid() || player.getWorld() != display.getWorld()
                || !player.canSee(display) || !display.getTrackedBy().contains(player)) return null;
        Location eye = player.getEyeLocation(), pos = display.getLocation();
        Area area = area(display);
        if (area == null || !area.inFront(eye.getX() - pos.getX(), eye.getY() - pos.getY(), eye.getZ() - pos.getZ())
                || !player.hasLineOfSight(display)) return null;
        var data = display.getPersistentDataContainer();
        int[] size = data.get(dimensions, PersistentDataType.INTEGER_ARRAY);
        String photo = data.get(resourceId, PersistentDataType.STRING);
        if (size == null || size.length != 2 || photo == null || !data.has(original, PersistentDataType.BYTE_ARRAY))
            return null;
        try { return new WallPhoto.Tag(id, UUID.fromString(photo), size[0], size[1]); }
        catch (IllegalArgumentException invalid) { return null; }
    }

    private static Component picture(WallSize size, byte[] source) {
        int[] pixels = size.preview(source);
        var text = Component.text().font(Key.key("minemories:studio_pixel"));
        int width = size.pixelsWide();
        for (int y = 0; y < size.pixelsHigh(); y++) {
            if (y != 0) text.append(Component.newline());
            for (int x = 0; x < width;) {
                int start = x, rgb = pixels[y * width + x++];
                while (x < width && pixels[y * width + x] == rgb) x++;
                text.append(Component.text("█\u200b".repeat(x - start), TextColor.color(rgb)));
            }
        }
        return text.build();
    }

    ItemStack displayed(Entity entity) {
        if (entity instanceof org.bukkit.entity.ItemFrame frame) return frame.getItem();
        if (!(entity instanceof TextDisplay)) return null;
        var bytes = entity.getPersistentDataContainer().get(original, PersistentDataType.BYTE_ARRAY);
        return bytes == null ? null : ItemStack.deserializeBytes(bytes);
    }

    private TextDisplay find(Block block, BlockFace face) {
        if (face.getModY() != 0 || Math.abs(face.getModX()) + Math.abs(face.getModZ()) != 1) return null;
        return overlapping(block.getWorld(), new Area(block.getX(), block.getY(), block.getZ(),
                face.getModX(), face.getModZ(), 1, 1));
    }

    // 整片墙只查询一次。相交时两中心沿墙面的距离不超过两个半宽之和。
    private TextDisplay overlapping(World world, Area target) {
        for (Entity entity : world.getNearbyEntities(target.center(world), target.searchX(),
                target.searchY(), target.searchZ())) {
            if (!(entity instanceof TextDisplay display) || !display.isValid()) continue;
            Area existing = area(display);
            if (existing != null && target.overlaps(existing)) return display;
        }
        return null;
    }

    private Area area(TextDisplay display) {
        var data = display.getPersistentDataContainer().get(mount, PersistentDataType.INTEGER_ARRAY);
        return Area.decode(data);
    }

    /** 从面对墙面的玩家所见左下角向右、向上铺设。 */
    record Area(int x, int y, int z, int dx, int dz, int w, int h) {
        int[] encode() { return new int[]{x, y, z, dx, dz, w, h}; }

        boolean inFront(double xOffset, double yOffset, double zOffset) {
            return xOffset * dx + zOffset * dz > 0 && xOffset * xOffset + yOffset * yOffset + zOffset * zOffset
                    <= WallPhoto.RANGE * WallPhoto.RANGE;
        }

        static Area decode(int[] data) {
            if (data == null || data.length != 7 || data[5] < 1 || data[5] > WallPhoto.MAX_BLOCKS
                    || data[6] < 1 || data[6] > WallPhoto.MAX_BLOCKS
                    || Math.abs((long) data[3]) + Math.abs((long) data[4]) != 1) return null;
            return new Area(data[0], data[1], data[2], data[3], data[4], data[5], data[6]);
        }

        double searchX() { return dx == 0 ? (w + WallPhoto.MAX_BLOCKS) * 0.5 : 1; }
        double searchY() { return (h + WallPhoto.MAX_BLOCKS) * 0.5; }
        double searchZ() { return dz == 0 ? (w + WallPhoto.MAX_BLOCKS) * 0.5 : 1; }

        boolean overlaps(Area other) {
            if (dx != other.dx || dz != other.dz || other.y >= y + h || y >= other.y + other.h) return false;
            int col = (other.x - x) * dz - (other.z - z) * dx;
            return (other.x - x) * dx + (other.z - z) * dz == 0 && col < w && col > -other.w;
        }

        boolean contains(int bx, int by, int bz) {
            return overlaps(new Area(bx, by, bz, dx, dz, 1, 1));
        }

        Location center(World world) {
            var center = new Location(world, x + 0.5 + dx * 0.515 + dz * (w - 1) * 0.5,
                    y + h * 0.5, z + 0.5 + dz * 0.515 - dx * (w - 1) * 0.5);
            return center.setDirection(new org.bukkit.util.Vector(dx, 0, dz));
        }
    }

    private enum Support { READY, UNLOADED, BROKEN }

    private Support support(Area area, World world, boolean placing) {
        if (area.y < world.getMinHeight() || area.y + area.h > world.getMaxHeight()) return Support.BROKEN;
        BlockFace face = area.dx > 0 ? BlockFace.EAST : area.dx < 0 ? BlockFace.WEST
                : area.dz > 0 ? BlockFace.SOUTH : BlockFace.NORTH;
        for (int col = 0; col < area.w; col++) {
            int x = area.x + area.dz * col, z = area.z - area.dx * col;
            if (!world.isChunkLoaded(x >> 4, z >> 4) || !world.isChunkLoaded((x + area.dx) >> 4, (z + area.dz) >> 4))
                return Support.UNLOADED;
            for (int row = 0; row < area.h; row++) {
                var block = world.getBlockAt(x, area.y + row, z);
                if (!block.getType().isOccluding() || !block.getRelative(face).getType().isAir()) return Support.BROKEN;
            }
        }
        return placing && overlapping(world, area) != null ? Support.BROKEN : Support.READY;
    }

    @EventHandler public void load(EntitiesLoadEvent event) { event.getEntities().forEach(this::track); }

    private void track(Entity entity) {
        if (entity instanceof TextDisplay display && area(display) != null) loaded.put(display.getUniqueId(), display);
    }

    /** 轮转检查已加载墙贴，跨区块卸载时等待，不为装饰强载区块。 */
    private void checkSupports() {
        transfers.tick();
        int count = Math.ceilDiv(loaded.size(), 40);
        for (int i = 0; i < count; i++) {
            var entry = loaded.pollFirstEntry();
            if (entry == null) return;
            var display = entry.getValue();
            if (!display.isValid()) continue;
            var area = area(display);
            if (area == null) continue;
            if (support(area, display.getWorld(), false) == Support.BROKEN) {
                var photo = displayed(display);
                if (photo != null) {
                    var author = display.getPersistentDataContainer().get(owner, PersistentDataType.STRING);
                    var drop = display.getWorld().dropItem(display.getLocation(), photo, item -> {
                        if (author != null) item.setOwner(UUID.fromString(author));
                    });
                    if (drop.isValid()) {
                        display.remove();
                        continue;
                    }
                }
            }
            loaded.put(entry.getKey(), display);
        }
    }

    void close() {
        HandlerList.unregisterAll(this);
        check.cancel();
        transfers.close();
        loaded.clear();
    }
}
