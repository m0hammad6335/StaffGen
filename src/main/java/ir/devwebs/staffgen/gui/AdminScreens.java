package ir.devwebs.staffgen.gui;

import ir.devwebs.staffgen.StaffGen;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Browse and edit the staff permission thresholds and presentation settings. */
final class AdminScreens {
    private final StaffGen plugin;
    private final WardenMenus menus;
    private final WardenLayout layout;
    private final ChatPrompts prompts;

    /** Use the existing permission checks for every editor screen. */
    AdminScreens(StaffGen plugin, WardenMenus menus, WardenLayout layout, ChatPrompts prompts) {
        this.plugin = plugin;
        this.menus = menus;
        this.layout = layout;
        this.prompts = prompts;
    }

    /** Show the original source nodes with rank step and individual player controls. */
    void access(Player viewer, int page) {
        if (!plugin.allowed(viewer, "access")) throw new IllegalArgumentException("denied");
        var view = layout.view("access", () -> plugin.allowed(viewer, "access"), Map.of());
        var access = layout.section("access");
        var nodes = List.copyOf(access.getKeys(false));
        int size = Math.max(1, layout.size("access") - 9);
        int from = (page - 1) * size;
        for (int i = from; i < Math.min(nodes.size(), from + size); i++) {
            String node = nodes.get(i);
            String rank = access.getString(node, "owner");
            if (rank.isBlank()) rank = "owner";
            String description = layout.word("node-desc." + node, "");
            var players =
                    plugin.cases().accessOverridePlayers(node).stream()
                            .filter(
                                    id -> {
                                        Player online = Bukkit.getPlayer(id);
                                        return online == null || viewer.canSee(online);
                                    })
                            .map(id -> plugin.cachedActorName(id.toString()))
                            .sorted(String.CASE_INSENSITIVE_ORDER)
                            .toList();
            String style = rank.equals("owner") ? "access-node-owner" : "access-node";
            view.clickButton(
                    i - from,
                    layout.item(
                            "buttons." + style,
                            null,
                            Map.of("rank", plugin.roleLabel(rank)),
                            "node",
                            node,
                            "desc",
                            description,
                            "players",
                            players.isEmpty() ? "-" : String.join(", ", players)),
                    "access",
                    click -> editNode(viewer, page, node, click));
        }
        menus.navigation(
                viewer,
                view,
                "access",
                "access",
                page,
                nodes.size(),
                size,
                () -> menus.main(viewer),
                next -> access(viewer, next));
        view.button(
                size + 4,
                layout.item("buttons.access-buttons", null, Map.of()),
                "access",
                () -> buttonMenus(viewer));
        view.open(viewer);
    }

    /** Apply the WardenMC mouse and drop-key actions to the selected node. */
    private void editNode(Player viewer, int page, String node, ClickType click) {
        if (click == ClickType.SHIFT_RIGHT
                || click == ClickType.DROP
                || click == ClickType.CONTROL_DROP) {
            prompts.ask(
                    viewer,
                    "access",
                    "player",
                    name ->
                            plugin.editAccessOverride(
                                    viewer,
                                    node,
                                    name,
                                    click == ClickType.SHIFT_RIGHT,
                                    () -> access(viewer, page)));
            return;
        }
        String current = layout.section("access").getString(node, "owner");
        if (click == ClickType.SHIFT_LEFT)
            plugin.configEditor().editThreshold(viewer, node, "owner");
        else if (click == ClickType.LEFT || click == ClickType.RIGHT)
            plugin.configEditor().editThreshold(viewer, node, step(current, click.isLeftClick()));
        access(viewer, page);
    }

    /** List menus that have configurable button thresholds. */
    private void buttonMenus(Player viewer) {
        var view = layout.view("accmenus", () -> plugin.allowed(viewer, "access"), Map.of());
        var slots = layout.section("menus.accmenus").getIntegerList("list-slots");
        int index = 0;
        for (String id : layout.section("menus").getKeys(false)) {
            var buttons = layout.section("menus." + id + ".buttons");
            if (buttons == null || !List.of("main", "check", "inspect", "panel").contains(id))
                continue;
            if (index >= slots.size()) break;
            view.button(
                    slots.get(index++),
                    layout.item(
                            "buttons.access-menu",
                            null,
                            Map.of(),
                            "menu",
                            id,
                            "count",
                            Integer.toString(buttons.getKeys(false).size())),
                    "access",
                    () -> buttons(viewer, id));
        }
        layout.bar(viewer, view, "accmenus", "access", () -> access(viewer, 1));
        view.open(viewer);
    }

    /** Adjust a button's additional minimum rank without granting its underlying command. */
    private void buttons(Player viewer, String menu) {
        var view =
                layout.view(
                        "accbtns", () -> plugin.allowed(viewer, "access"), Map.of(), "menu", menu);
        var section = layout.section("menus." + menu + ".buttons");
        int i = 0;
        for (String id : section.getKeys(false)) {
            if (i >= layout.size("accbtns") - 9) break;
            var button = section.getConfigurationSection(id);
            if (button == null) continue;
            String node = button.getString("node", "menu");
            String rank =
                    button.getString("min-rank", layout.section("access").getString(node, "owner"));
            view.button(
                    i++,
                    layout.item(
                            "buttons.access-button",
                            null,
                            Map.of("rank", plugin.roleLabel(rank)),
                            "button",
                            id,
                            "node",
                            node),
                    "access",
                    right -> {
                        plugin.configEditor()
                                .editButtonThreshold(viewer, menu, id, node, step(rank, !right));
                        buttons(viewer, menu);
                    });
        }
        layout.bar(viewer, view, "accbtns", "access", () -> buttonMenus(viewer));
        view.open(viewer);
    }

    /** Move up or down one staff rank, clamping at the two ends of the source ladder. */
    private String step(String rank, boolean higher) {
        var roles = layout.section("ranks");
        var ordered =
                roles.getKeys(false).stream()
                        .filter(key -> roles.getBoolean(key + ".staff"))
                        .sorted(Comparator.comparingInt(key -> roles.getInt(key + ".level")))
                        .toList();
        int index = ordered.indexOf(rank);
        if (index < 0) index = ordered.size() - 1;
        return ordered.get(Math.max(0, Math.min(ordered.size() - 1, index + (higher ? 1 : -1))));
    }

    /** Browse editable staff YAML and open a private input prompt for scalar values. */
    void settings(Player viewer, String path, int page) {
        if (!plugin.allowed(viewer, "settings")) throw new IllegalArgumentException("denied");
        var view =
                layout.view(
                        "settings",
                        () -> plugin.allowed(viewer, "settings"),
                        Map.of(),
                        "path",
                        path.isEmpty() ? "/" : path);
        ConfigurationSection section = path.isEmpty() ? layout.section("") : layout.section(path);
        if (section == null) throw new IllegalArgumentException("invalid-input");
        var keys = List.copyOf(section.getKeys(false));
        int size = layout.size("settings") - 9;
        int begin = (page - 1) * size;
        for (int i = begin; i < Math.min(keys.size(), begin + size); i++) {
            String key = keys.get(i);
            String property = path.isEmpty() ? key : path + "." + key;
            Object value = section.get(key);
            view.button(
                    i - begin,
                    settingIcon(key, value),
                    "settings",
                    () -> editSetting(viewer, path, page, property));
        }
        int parentIndex = path.lastIndexOf('.');
        Runnable back =
                path.isEmpty()
                        ? () -> menus.main(viewer)
                        : () ->
                                settings(
                                        viewer,
                                        parentIndex < 0 ? "" : path.substring(0, parentIndex),
                                        1);
        menus.navigation(
                viewer,
                view,
                "settings",
                "settings",
                page,
                keys.size(),
                size,
                back,
                next -> settings(viewer, path, next));
        view.open(viewer);
    }

    /** Distinguish sections, Boolean toggles and text values in the settings inventory. */
    private ItemStack settingIcon(String name, Object value) {
        if (value instanceof ConfigurationSection folder)
            return layout.item(
                    "buttons.settings-folder",
                    Material.CHEST,
                    Map.of(),
                    "name",
                    name,
                    "count",
                    Integer.toString(folder.getKeys(false).size()));
        if (value instanceof Boolean enabled)
            return layout.item(
                    "buttons.settings-toggle",
                    enabled ? Material.LIME_DYE : Material.GRAY_DYE,
                    Map.of(
                            "state", layout.word(enabled ? "settings-on" : "settings-off", ""),
                            "next",
                                    layout.word(
                                            enabled ? "settings-turn-off" : "settings-turn-on",
                                            "")),
                    "name",
                    name);
        return layout.item(
                "buttons.settings-file",
                Material.PAPER,
                Map.of(),
                "name",
                name,
                "path",
                String.valueOf(value));
    }

    /** Re-read the value before picking the editor and use the normal guarded YAML write. */
    private void editSetting(Player viewer, String path, int page, String property) {
        Object current = plugin.configEditor().read(property);
        if (current instanceof ConfigurationSection) {
            settings(viewer, property, 1);
        } else if (current instanceof Boolean enabled) {
            plugin.configEditor().edit(viewer, property, Boolean.toString(!enabled));
            settings(viewer, path, page);
        } else {
            prompts.ask(
                    viewer,
                    "settings",
                    "config-value",
                    answer -> {
                        plugin.configEditor().edit(viewer, property, answer);
                        settings(viewer, path, page);
                    });
        }
    }
}
