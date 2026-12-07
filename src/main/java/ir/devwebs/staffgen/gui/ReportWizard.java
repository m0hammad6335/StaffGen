package ir.devwebs.staffgen.gui;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.compat.ServerPresentation;

import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.Objects;

/** Collect a report in private and save it only after the reporter confirms. */
final class ReportWizard {
    private final StaffGen plugin;
    private final WardenLayout layout;
    private final ChatPrompts prompts;

    /** Use the same layout and private input handling as moderation screens. */
    ReportWizard(StaffGen plugin, WardenLayout layout, ChatPrompts prompts) {
        this.plugin = plugin;
        this.layout = layout;
        this.prompts = prompts;
    }

    /** Show configured report categories in the original slot order. */
    void open(Player viewer) {
        var view = layout.view("rp-cats", () -> plugin.allowed(viewer, "report"), Map.of());
        var slots = layout.section("menus.rp-cats").getIntegerList("list-slots");
        var categories = plugin.config().getConfigurationSection("report-wizard.categories");
        int index = 0;
        for (String id : categories.getKeys(false)) {
            if (index >= slots.size()) break;
            int slot = slots.get(index++);
            var category = categories.getConfigurationSection(id);
            if (category == null || !canUse(viewer, category)) continue;
            view.button(
                    slot,
                    icon(category, id),
                    "report",
                    () -> {
                        if (!canUse(viewer, category)) throw new IllegalArgumentException("denied");
                        if (category.getBoolean("choose-type")) types(viewer, id);
                        else start(viewer, id, "");
                    });
        }
        layout.bar(viewer, view, "rp-cats", "report", null);
        view.open(viewer);
    }

    /** Ask for a player report type before collecting the subject and report text. */
    private void types(Player viewer, String category) {
        var view = layout.view("rp-types", () -> plugin.allowed(viewer, "report"), Map.of());
        var slots = layout.section("menus.rp-types").getIntegerList("list-slots");
        var types = plugin.config().getConfigurationSection("report-wizard.player-types");
        int index = 0;
        for (String id : types.getKeys(false)) {
            if (index >= slots.size()) break;
            var type = types.getConfigurationSection(id);
            if (type != null)
                view.button(
                        slots.get(index++),
                        icon(type, id),
                        "report",
                        () -> start(viewer, category, id));
        }
        layout.bar(viewer, view, "rp-types", "report", () -> open(viewer));
        view.open(viewer);
    }

    /** Collect the necessary fields without publishing a chat message. */
    private void start(Player viewer, String category, String type) {
        var section = category(category);
        if (!canUse(viewer, section)) throw new IllegalArgumentException("denied");
        if (section.getBoolean("ask-player")) {
            prompts.ask(
                    viewer,
                    "report",
                    "player",
                    name -> {
                        var target = plugin.target(viewer, name);
                        prompts.ask(
                                viewer,
                                "report",
                                "reason",
                                reason -> confirm(viewer, category, type, target, reason));
                    });
        } else {
            prompts.ask(
                    viewer,
                    "report",
                    "reason",
                    reason -> confirm(viewer, category, type, null, reason));
        }
    }

    /** Preview the draft and revalidate the category and target when Send is clicked. */
    private void confirm(
            Player viewer, String category, String type, OfflinePlayer target, String reason) {
        var section = category(category);
        if (!canUse(viewer, section)) throw new IllegalArgumentException("denied");
        String player = target == null ? "-" : Objects.toString(target.getName(), "-");
        var labels =
                Map.of(
                        "category",
                        section.getString("name", category),
                        "type",
                        type.isEmpty()
                                ? "-"
                                : plugin.config()
                                        .getString(
                                                "report-wizard.player-types." + type + ".name",
                                                type));
        var view = layout.view("rp-confirm", () -> plugin.allowed(viewer, "report"), labels);
        view.item(
                layout.slot("rp-confirm", "info", 13),
                layout.item("buttons.rp-info", null, labels, "player", player, "text", reason));
        view.button(
                layout.slot("rp-confirm", "send", 11),
                layout.item("buttons.rp-send", null, Map.of()),
                "report",
                () -> {
                    if (!canUse(viewer, category(category)))
                        throw new IllegalArgumentException("denied");
                    if (target != null
                            && !plugin.target(viewer, player)
                                    .getUniqueId()
                                    .equals(target.getUniqueId()))
                        throw new IllegalArgumentException("unknown-player");
                    plugin.submitReport(
                            viewer,
                            target == null ? null : target.getUniqueId(),
                            category,
                            type,
                            reason);
                });
        view.button(
                layout.slot("rp-confirm", "cancel", 15),
                layout.item("buttons.rp-cancel", null, Map.of()),
                "report",
                viewer::closeInventory);
        view.open(viewer);
    }

    /** Read the current category so reloads take effect even for an open draft. */
    private ConfigurationSection category(String id) {
        return plugin.config().getConfigurationSection("report-wizard.categories." + id);
    }

    /** Apply the category's optional permission at every transition. */
    private boolean canUse(Player viewer, ConfigurationSection option) {
        if (option == null) return false;
        String permission = option.getString("permission", "");
        return permission.isBlank() || viewer.hasPermission(permission);
    }

    /** Render the category using its material and trusted display name. */
    private org.bukkit.inventory.ItemStack icon(ConfigurationSection option, String id) {
        return layout.item(
                "buttons.rp-cat",
                ServerPresentation.icon(option.getString("icon", "PAPER")),
                Map.of("name", option.getString("name", id)));
    }
}
