package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.PhotoProfile.Lens;
import java.util.Map;
import net.momirealms.craftengine.bukkit.api.CraftEngineItems;
import net.momirealms.craftengine.bukkit.item.BukkitItemManager;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** 只在 CE 就绪后建立模板。签名、修订号等动态字段仍由 CameraService 维护。 */
record CameraItems(ItemStack camera, ItemStack broken, Map<Lens, ItemStack> lenses,
                   Map<Integer, ItemStack> primes, ItemStack tripod,
                   ItemStack negative, ItemStack album, ItemStack remote,
                   ItemStack focusDial, ItemStack meterDial, ItemStack balanceDial, Map<Gear, ItemStack> gear) {
    enum Gear {
        ZOOM("studio_zoom", Material.EMERALD), SOFT("studio_softbox", Material.WHITE_WOOL),
        SPOT("studio_spot", Material.SEA_LANTERN), REFLECT("studio_reflector", Material.IRON_BLOCK),
        FLASH("studio_flash", Material.REDSTONE_LAMP), WALL("studio_wall", Material.ITEM_FRAME),
        BACK("studio_back", null), DRIVE("studio_drive", null);

        final String id;
        final Material ingredient;
        Gear(String id, Material ingredient) { this.id = id; this.ingredient = ingredient; }
    }

    ItemStack gear(Gear key) { return gear.get(key); }
    ItemStack lensFor(int mm) {
        if (mm == 35) return camera;
        return primes.getOrDefault(mm, gear(Gear.ZOOM));
    }

    static CameraItems load() {
        var gear = new java.util.EnumMap<Gear, ItemStack>(Gear.class);
        for (Gear key : Gear.values()) gear.put(key, load(key.id, Material.FLINT));
        return new CameraItems(load("camera", Material.SPYGLASS), load("camera_broken", Material.SPYGLASS),
                Map.of(
                        Lens.AMBER, load("lens_amber", Material.GLASS_PANE),
                        Lens.SILVER, load("lens_silver", Material.GLASS_PANE),
                        Lens.POLAR, load("lens_polar", Material.GLASS_PANE),
                        Lens.FADE, load("lens_fade", Material.GLASS_PANE)),
                Map.of(24, load("prime_24", Material.FLINT), 100, load("prime_100", Material.FLINT),
                        50, load("prime_50", Material.FLINT), 85, load("prime_85", Material.FLINT),
                        135, load("prime_135", Material.FLINT), 200, load("prime_200", Material.FLINT)), load("tripod", Material.FLINT),
                load("studio_negative", Material.FLINT), load("studio_album", Material.FLINT),
                load("studio_remote", Material.FLINT),
                load("studio_focus", Material.FLINT), load("studio_meter", Material.FLINT),
                load("studio_balance", Material.FLINT), Map.copyOf(gear));
    }

    boolean carries(org.bukkit.entity.Player player, ItemStack template) {
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (item != null && matches(item, template)) return true;
        }
        return matches(player.getInventory().getItemInOffHand(), template);
    }

    Lens lens(ItemStack item) {
        if (item == null || item.getType() != Material.GLASS_PANE) return Lens.CLEAR;
        for (var entry : lenses.entrySet()) {
            if (matches(item, entry.getValue())) return entry.getKey();
        }
        return Lens.CLEAR;
    }

    private static ItemStack load(String name, Material material) {
        String id = "minemories:" + name;
        var definition = CraftEngineItems.byId(id);
        if (definition == null) throw new IllegalStateException("Falta " + id + " en CraftEngine/resources/minemories");
        ItemStack item = definition.buildBukkitItem();
        if (item.getType() != material || !id.equals(String.valueOf(item.getItemMeta().getItemModel()))
                || !id.equals(String.valueOf(CraftEngineItems.getCustomItemId(item)))) {
            throw new IllegalStateException("Material, ID o item_model incompatible: " + id);
        }
        return item;
    }

    static boolean matches(ItemStack item, ItemStack template) {
        return item != null && item.getType() == template.getType()
                && CraftEngineItems.getCustomItemId(template).equals(CraftEngineItems.getCustomItemId(item));
    }

    static ItemStack apply(ItemStack template, ItemStack existing) {
        if (existing == null) return template.clone();
        // 迁移旧物品、磨损或修复时保留原物品附魔及其他插件的持久数据。
        ItemStack copy = existing.clone();
        if (copy.getType() != template.getType()) copy.setType(template.getType());
        var wrapped = BukkitItemManager.instance().wrap(copy);
        wrapped.customId(CraftEngineItems.getCustomItemId(template));
        ItemStack item = wrapped.getBukkitItem();
        item.editMeta(meta -> {
            meta.setItemModel(template.getItemMeta().getItemModel());
            meta.setItemName(template.getItemMeta().getItemName());
        });
        return item;
    }
}
