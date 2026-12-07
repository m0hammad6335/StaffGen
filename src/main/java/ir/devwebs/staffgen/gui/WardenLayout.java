package ir.devwebs.staffgen.gui;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.compat.ServerPresentation;

import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.Map;
import java.util.function.BooleanSupplier;

/** Render the WardenMc inventory YML independently of command dispatch. */
final class WardenLayout {
    private final StaffGen plugin;

    /** Read current menu settings so a reload applies to the next inventory opening. */
    WardenLayout(StaffGen plugin) {
        this.plugin = plugin;
    }

    /** Resolve a menu, button or control section from the original layout. */
    ConfigurationSection section(String path) {
        return plugin.config()
                .getConfigurationSection(path.isEmpty() ? "warden-gui" : "warden-gui." + path);
    }

    /** Look up the configured staff vocabulary, with a fallback for older configs. */
    String word(String key, String fallback) {
        return plugin.config().getString("warden-gui.words." + key, fallback);
    }

    /** Read a slot index from the active menu definition. */
    int slot(String menu, String key, int fallback) {
        return plugin.config().getInt("warden-gui.menus." + menu + ".slots." + key, fallback);
    }

    /** Build the inventory using the source menu's row count and filler policy. */
    StaffMenu.View view(
            String id, BooleanSupplier access, Map<String, String> trusted, String... values) {
        var menu = section("menus." + id);
        int size = size(id);
        var view =
                new StaffMenu.View(
                        size, text(menu.getString("title", id), trusted, values), access);
        String fill = menu.getString("fill", "none");
        int start =
                switch (fill) {
                    case "all" -> 0;
                    case "bottom" -> size - 9;
                    default -> size;
                };
        ItemStack filler = item("controls.filler", null, Map.of());
        for (int i = start; i < size; i++) view.item(i, filler);
        return view;
    }

    /** Bound chest inventory sizes to Bukkit's supported number of rows. */
    int size(String menu) {
        return Math.max(1, Math.min(6, section("menus." + menu).getInt("rows", 6))) * 9;
    }

    /** Render a YAML item with its material, display name and lore. */
    ItemStack item(String id, Material override, Map<String, String> trusted, String... values) {
        ConfigurationSection section = section(id);
        return render(section, override, trusted, values);
    }

    /** Build a skull button for the specific player shown in the menu. */
    ItemStack head(String id, OfflinePlayer owner, Map<String, String> trusted, String... values) {
        ItemStack item = item(id, Material.PLAYER_HEAD, trusted, values);
        if (item.getItemMeta() instanceof SkullMeta meta) {
            meta.setOwningPlayer(owner);
            item.setItemMeta(meta);
        }
        return item;
    }

    /** Preserve the original tooltip and append the WardenMc locked lore. */
    ItemStack locked(ItemStack original, String node) {
        String needed = plugin.config().getString("warden-gui.access." + node, "");
        String rank =
                plugin.config()
                        .getString(
                                "warden-gui.ranks." + needed + ".name",
                                word("owner-only", "Owner"));
        ItemStack lock = item("buttons.locked", null, Map.of("rank", rank));
        var meta = lock.getItemMeta();
        var originalMeta = original.getItemMeta();
        if (meta != null && originalMeta != null) {
            var lore = new java.util.ArrayList<String>();
            if (originalMeta.hasLore()) lore.addAll(originalMeta.getLore());
            if (meta.hasLore()) lore.addAll(meta.getLore());
            meta.setDisplayName(originalMeta.getDisplayName());
            meta.setLore(lore);
            lock.setItemMeta(meta);
        }
        return lock;
    }

    /** Render a template containing trusted labels and separate player-controlled fields. */
    String text(String template, Map<String, String> trusted, String... values) {
        for (var entry : trusted.entrySet())
            template = template.replace("{" + entry.getKey() + "}", entry.getValue());
        return plugin.format(template, values);
    }

    /** Turn configured item metadata into a Bukkit item without sharing mutable stacks. */
    private ItemStack render(
            ConfigurationSection source,
            Material material,
            Map<String, String> trusted,
            String... values) {
        if (material == null && source != null)
            material = ServerPresentation.icon(source.getString("material", "PAPER"));
        if (material == null) material = Material.PAPER;
        ItemStack item = new ItemStack(material);
        if (source == null) return item;
        var meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(text(source.getString("name", " "), trusted, values));
            meta.setLore(
                    source.getStringList("lore").stream()
                            .map(line -> text(line, trusted, values))
                            .toList());
            item.setItemMeta(meta);
        }
        return item;
    }

    /** Add the same back and close controls as the script's inventory bar. */
    void bar(Player viewer, StaffMenu.View view, String id, String permission, Runnable back) {
        if (back != null)
            view.button(size(id) - 9, item("controls.back", null, Map.of()), permission, back);
        view.button(
                size(id) - 1,
                item("controls.close", null, Map.of()),
                permission,
                viewer::closeInventory);
    }
}
