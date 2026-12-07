package ir.devwebs.staffgen.gui;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.compat.ServerPresentation;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Present the staff rewards shop and the configured player reset controls. */
final class TeamScreens {
    private final StaffGen plugin;
    private final WardenMenus menus;
    private final WardenLayout layout;

    /** Reuse the shared menu layout and guarded command prompts. */
    TeamScreens(StaffGen plugin, WardenMenus menus, WardenLayout layout) {
        this.plugin = plugin;
        this.menus = menus;
        this.layout = layout;
    }

    /** Render the shard balance, rewards and leaderboard at the original positions. */
    void shards(Player viewer) {
        if (!plugin.allowed(viewer, "shards")) throw new IllegalArgumentException("denied");
        long balance = plugin.cases().shards(viewer.getUniqueId());
        var view =
                layout.view(
                        "shards",
                        () -> plugin.allowed(viewer, "shards"),
                        Map.of(),
                        "shards",
                        Long.toString(balance));
        var slots = layout.section("menus.shards").getIntegerList("list-slots");
        var rewards = plugin.config().getConfigurationSection("staff-shards.rewards");
        int index = 0;
        if (rewards != null)
            for (String id : rewards.getKeys(false)) {
                if (index >= slots.size()) break;
                var reward = rewards.getConfigurationSection(id);
                if (reward == null) continue;
                int cost = reward.getInt("cost");
                boolean available = cost > 0 && balance >= cost;
                var icon =
                        layout.item(
                                "buttons.shard-reward" + (available ? "" : "-locked"),
                                available
                                        ? ServerPresentation.icon(reward.getString("icon", "CHEST"))
                                        : null,
                                Map.of("name", reward.getString("name", id)),
                                "cost",
                                Integer.toString(cost),
                                "shards",
                                Long.toString(balance));
                int slot = slots.get(index++);
                if (available)
                    view.button(slot, icon, "shards", () -> plugin.shards().redeem(viewer, id));
                else view.item(slot, icon);
            }
        var labels =
                plugin.cases().shardBalances().entrySet().stream()
                        .filter(
                                row -> {
                                    Player player = Bukkit.getPlayer(row.getKey());
                                    return player == null || viewer.canSee(player);
                                })
                        .sorted(
                                Map.Entry.<java.util.UUID, Long>comparingByValue()
                                        .reversed()
                                        .thenComparing(Map.Entry.comparingByKey()))
                        .limit(10)
                        .map(
                                row ->
                                        Objects.toString(
                                                        Bukkit.getOfflinePlayer(row.getKey())
                                                                .getName(),
                                                        "-")
                                                + " "
                                                + row.getValue())
                        .toList();
        view.item(
                layout.slot("shards", "top", 4),
                layout.item(
                        "buttons.shard-top",
                        null,
                        Map.of(),
                        "lines",
                        String.join(" | ", labels),
                        "shards",
                        Long.toString(balance)));
        layout.bar(viewer, view, "shards", "shards", () -> menus.main(viewer));
        view.open(viewer);
    }

    /** Open the reset choices with explicit confirmation and a fresh hierarchy check. */
    void reset(Player viewer, OfflinePlayer target) {
        if (!menus.visible(viewer, target, "reset")) throw new IllegalArgumentException("denied");
        plugin.protect(viewer, target);
        var view =
                layout.view(
                        "reset",
                        () -> menus.visible(viewer, target, "reset"),
                        Map.of(),
                        "player",
                        target.getName());
        view.item(
                layout.slot("reset", "head", 4),
                layout.head(
                        "buttons.target-head",
                        target,
                        menus.targetLabels(target),
                        menus.targetFields(target, viewer)));
        var options = plugin.config().getConfigurationSection("staff-reset.options");
        var slots = layout.section("menus.reset").getIntegerList("list-slots");
        int index = 0;
        if (options != null)
            for (String id : options.getKeys(false)) {
                if (index >= slots.size()) break;
                var config = options.getConfigurationSection(id);
                if (config == null) continue;
                var item =
                        layout.item(
                                "buttons.reset-entry",
                                ServerPresentation.icon(config.getString("icon", "PAPER")),
                                Map.of("name", config.getString("name", id)),
                                "player",
                                target.getName());
                view.clickButton(
                        slots.get(index++),
                        item,
                        "reset",
                        click -> {
                            if (click.isShiftClick()) runReset(viewer, target, id);
                            else throw new IllegalArgumentException("reset-shift-confirm");
                        });
            }
        layout.bar(viewer, view, "reset", "reset", () -> menus.main(viewer));
        view.open(viewer);
    }

    /** Validate all bridge commands before applying a configured reset. */
    private void runReset(Player viewer, OfflinePlayer target, String id) {
        if (!menus.visible(viewer, target, "reset")) throw new IllegalArgumentException("denied");
        plugin.protect(viewer, target);
        var config = plugin.config().getConfigurationSection("staff-reset.options." + id);
        if (config == null) throw new IllegalArgumentException("invalid-input");
        List<String> commands = new ArrayList<>();
        for (String text : config.getStringList("commands")) {
            String command =
                    text.replace("{player}", target.getName())
                            .replace("{uuid}", target.getUniqueId().toString());
            if (command.isBlank() || Bukkit.getPluginCommand(command.split(" ", 2)[0]) == null)
                throw new IllegalArgumentException("integration-unavailable");
            commands.add(command);
        }
        boolean localSanctions = config.getBoolean("punishments");
        boolean localLogs = config.getBoolean("logs");
        var bridges = config.getStringList("providers");
        var provider =
                bridges.isEmpty()
                        ? null
                        : Bukkit.getServicesManager()
                                .load(ir.devwebs.staffgen.integration.StaffResetProvider.class);
        if (!bridges.isEmpty()
                && (provider == null || !bridges.stream().allMatch(provider::supports)))
            throw new IllegalArgumentException("integration-unavailable");
        if (commands.isEmpty() && bridges.isEmpty() && !localSanctions && !localLogs)
            throw new IllegalArgumentException("integration-unavailable");
        Runnable finish =
                () -> {
                    if (provider != null)
                        for (String bridge : bridges) {
                            if (!provider.reset(target, bridge)) {
                                plugin.tell(viewer, plugin.tr("integration-unavailable"));
                                return;
                            }
                        }
                    for (String command : commands) {
                        if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command)) {
                            plugin.tell(viewer, plugin.tr("integration-unavailable"));
                            return;
                        }
                    }
                    plugin.audit(viewer, "reset " + id, target.getUniqueId());
                    if (viewer.isOnline() && menus.visible(viewer, target, "reset"))
                        reset(viewer, target);
                };
        Runnable logs =
                localLogs
                        ? () ->
                                plugin.save(
                                        viewer,
                                        "reset-logs",
                                        target.getUniqueId(),
                                        "Reset staff logs",
                                        0,
                                        null,
                                        finish)
                        : finish;
        if (localSanctions) plugin.resetPunishments(viewer, target, logs);
        else logs.run();
    }
}
