package ir.devwebs.staffgen.gui;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.storage.CaseBook;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.OfflinePlayer;
import org.bukkit.Statistic;
import org.bukkit.entity.Player;
import org.bukkit.inventory.PlayerInventory;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Player inspection, staff profiles and role browsers built from the configured layout. */
final class PlayerScreens {
    private final StaffGen plugin;
    private final WardenMenus menus;
    private final WardenLayout layout;

    /** Share navigation and target validation with the main staff screens. */
    PlayerScreens(StaffGen plugin, WardenMenus menus, WardenLayout layout) {
        this.plugin = plugin;
        this.menus = menus;
        this.layout = layout;
    }

    /** Present the original live inventory layout or the check screen for a logged-out player. */
    void inspect(Player viewer, OfflinePlayer target) {
        Player player = target.getPlayer();
        if (player == null) {
            if (!plugin.allowed(viewer, "check")) throw new IllegalArgumentException("denied");
            menus.check(viewer, target);
            return;
        }
        var fields = new ArrayList<>(Arrays.asList(menus.targetFields(target, viewer)));
        fields.addAll(
                List.of(
                        "playtime", playtime(target),
                        "health", Long.toString(Math.round(player.getHealth())),
                        "maxhealth", Long.toString(Math.round(player.getMaxHealth())),
                        "food", Integer.toString(player.getFoodLevel()),
                        "xp", Integer.toString(player.getLevel()),
                        "gamemode", player.getGameMode().name(),
                        "ping", Integer.toString(player.getPing()),
                        "money", "-"));
        String[] data = fields.toArray(String[]::new);
        var labels = menus.targetLabels(target);
        var view = layout.view("inspect", () -> canInspect(viewer, player), labels, data);
        fillInventory(view, player.getInventory());
        view.button(
                layout.slot("inspect", "head", 41),
                layout.head("buttons.insp-head", target, labels, data),
                "inspect",
                () -> menus.run(viewer, target, "inspect"));
        var buttons = layout.section("menus.inspect.buttons");
        for (String id : buttons.getKeys(false)) {
            var button = buttons.getConfigurationSection(id);
            if (button == null) continue;
            String action = button.getString("action", id);
            String permission =
                    switch (action) {
                        case "location", "spectate" -> "tp";
                        default -> action;
                    };
            int slot = button.getInt("slot", -1);
            var icon = layout.item("buttons.insp-" + id, null, labels, data);
            if (plugin.allowed(viewer, permission))
                view.button(slot, icon, permission, () -> inspectClick(viewer, player, action));
            else view.item(slot, layout.locked(icon, button.getString("node", permission)));
        }
        layout.bar(viewer, view, "inspect", "inspect", () -> menus.main(viewer));
        view.open(viewer);
    }

    /** Recheck protection and visibility while a staff member views live items. */
    private boolean canInspect(Player viewer, Player target) {
        return target.isOnline()
                && menus.visible(viewer, target, "inspect")
                && !target.hasPermission("staffgen.protected")
                && plugin.rank(viewer) >= plugin.rank(target);
    }

    /** Display storage, hotbar, armor and offhand in the same order as the Skript. */
    private void fillInventory(StaffMenu.View view, PlayerInventory items) {
        int storage = layout.slot("inspect", "storage", 0);
        int hotbar = layout.slot("inspect", "hotbar", 27);
        for (int i = 9; i < 36; i++) view.item(storage + i - 9, items.getItem(i));
        for (int i = 0; i < 9; i++) view.item(hotbar + i, items.getItem(i));
        view.item(layout.slot("inspect", "helmet", 36), items.getHelmet());
        view.item(layout.slot("inspect", "chestplate", 37), items.getChestplate());
        view.item(layout.slot("inspect", "leggings", 38), items.getLeggings());
        view.item(layout.slot("inspect", "boots", 39), items.getBoots());
        view.item(layout.slot("inspect", "offhand", 40), items.getItemInOffHand());
    }

    /** Dispatch inspection buttons using the existing moderation and protection checks. */
    private void inspectClick(Player viewer, Player target, String action) {
        switch (action) {
            case "location" -> menus.run(viewer, target, "tp");
            case "spectate" -> {
                plugin.protect(viewer, target);
                if (viewer.equals(target)) throw new IllegalArgumentException("invalid-input");
                if (!viewer.teleport(target)) throw new IllegalArgumentException("teleport-failed");
                viewer.setGameMode(GameMode.SPECTATOR);
                if (viewer.getGameMode() == GameMode.SPECTATOR) viewer.setSpectatorTarget(target);
                plugin.audit(viewer, "spectate", target.getUniqueId());
            }
            case "freeze" -> menus.toggleFreeze(viewer, target);
            case "history" ->
                    menus.history(viewer, target, "ban", 1, () -> inspect(viewer, target));
            default -> menus.run(viewer, target, action);
        }
    }

    /** Show the same staff statistics cards and head used in WardenMc. */
    void profile(Player viewer, OfflinePlayer target) {
        var labels = menus.targetLabels(target);
        var fields = staffFields(target, viewer);
        var view =
                layout.view(
                        "profile", () -> menus.visible(viewer, target, "profile"), labels, fields);
        view.item(
                layout.slot("profile", "head", 4),
                layout.head("buttons.profile-head", target, labels, fields));
        var stats = layout.section("menus.profile.stats");
        for (String key : stats.getKeys(false)) {
            view.item(
                    stats.getInt(key, -1),
                    layout.item("buttons.stat-" + key, null, labels, fields));
        }
        layout.bar(viewer, view, "profile", "profile", () -> menus.main(viewer));
        view.open(viewer);
    }

    /** Combine external online ranks with saved local assignments and respect vanish. */
    List<OfflinePlayer> staffMembers(Player viewer) {
        Map<UUID, OfflinePlayer> members = new LinkedHashMap<>();
        for (CaseBook.Entry entry : plugin.cases().latestOfKind("rank")) {
            if (entry.reason().equals("none")) continue;
            var target = Bukkit.getOfflinePlayer(entry.player());
            if (target.getPlayer() == null || viewer.canSee(target.getPlayer()))
                members.put(entry.player(), target);
        }
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (plugin.rank(online) > 0 && viewer.canSee(online))
                members.put(online.getUniqueId(), online);
        }
        return members.values().stream()
                .sorted(
                        Comparator.comparing((OfflinePlayer player) -> !player.isOnline())
                                .thenComparing(
                                        player -> Objects.toString(player.getName(), ""),
                                        String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    /** Show staff heads with teleport on left click and profile on right click. */
    void staffList(Player viewer, int page) {
        var members = staffMembers(viewer);
        long online = members.stream().filter(OfflinePlayer::isOnline).count();
        var view =
                layout.view(
                        "stafflist",
                        () -> plugin.allowed(viewer, "stafflist"),
                        Map.of(),
                        "online",
                        Long.toString(online),
                        "count",
                        Integer.toString(members.size()));
        int perPage = Math.max(1, layout.size("stafflist") - 9);
        int start = (page - 1) * perPage;
        for (int i = start; i < Math.min(start + perPage, members.size()); i++) {
            var member = members.get(i);
            var icon =
                    layout.head(
                            member.isOnline() ? "buttons.list-online" : "buttons.list-offline",
                            member,
                            menus.targetLabels(member),
                            staffFields(member, viewer));
            view.button(
                    i - start,
                    icon,
                    "stafflist",
                    right -> menus.run(viewer, member, right ? "profile" : "tp"));
        }
        if (members.isEmpty()) view.item(22, layout.item("buttons.empty", null, Map.of()));
        menus.navigation(
                viewer,
                view,
                "stafflist",
                "stafflist",
                page,
                members.size(),
                perPage,
                () -> menus.main(viewer),
                next -> staffList(viewer, next));
        view.open(viewer);
    }

    /** Expose the stored rank, action totals and current activity for profile templates. */
    String[] staffFields(OfflinePlayer target, Player viewer) {
        var fields = new ArrayList<>(Arrays.asList(menus.targetFields(target, viewer)));
        var totals = new HashMap<String, Long>();
        var today = new HashMap<String, Long>();
        long midnight = Instant.now().truncatedTo(ChronoUnit.DAYS).toEpochMilli();
        var records = plugin.cases().byActor(target.getUniqueId());
        for (CaseBook.Entry record : records) {
            totals.merge(record.kind(), 1L, Long::sum);
            if (record.created() >= midnight) today.merge(record.kind(), 1L, Long::sum);
        }
        for (String kind : List.of("ban", "mute", "warn", "kick", "resolve")) {
            String key = kind.equals("resolve") ? "reports" : kind + "s";
            fields.addAll(
                    List.of(
                            key,
                            Long.toString(totals.getOrDefault(kind, 0L)),
                            key + "-today",
                            Long.toString(today.getOrDefault(kind, 0L))));
        }
        String since =
                plugin.cases()
                        .latest(target.getUniqueId(), "rank")
                        .map(e -> Instant.ofEpochMilli(e.created()).toString())
                        .orElse("-");
        long warnings =
                plugin.cases().forTarget(target.getUniqueId()).stream()
                        .filter(e -> e.kind().equals("staffwarn") && plugin.cases().open(e))
                        .count();
        fields.addAll(
                List.of(
                        "since",
                        since,
                        "staffwarns",
                        Long.toString(warnings),
                        "playtime",
                        playtime(target),
                        "playtoday",
                        "-"));
        return fields.toArray(String[]::new);
    }

    /** Convert the vanilla play-time statistic from ticks to elapsed hours and minutes. */
    private String playtime(OfflinePlayer target) {
        Player online = target.getPlayer();
        if (online == null) return "-";
        long minutes = online.getStatistic(Statistic.PLAY_ONE_MINUTE) / 1200L;
        return minutes / 60 + "h " + minutes % 60 + "m";
    }

    /** Display assignable ranks while keeping all writes behind the setrank command. */
    void ranks(Player viewer, OfflinePlayer target) {
        if (!menus.visible(viewer, target, "setrank")) throw new IllegalArgumentException("denied");
        var view =
                layout.view(
                        "ranks",
                        () -> menus.visible(viewer, target, "setrank"),
                        Map.of(),
                        "player",
                        Objects.toString(target.getName(), "-"));
        var slots = layout.section("menus.ranks").getIntegerList("list-slots");
        var roles = new ArrayList<>(plugin.roles().getKeys(false));
        roles.sort(Comparator.comparingInt(role -> plugin.roles().getInt(role + ".level")));
        roles.add("none");
        String selected = plugin.role(target.getUniqueId());
        for (int i = 0; i < Math.min(slots.size(), roles.size()); i++) {
            String role = roles.get(i);
            boolean permitted =
                    target.getPlayer() != null
                            && !target.getPlayer().hasPermission("staffgen.protected")
                            && !target.getUniqueId().equals(viewer.getUniqueId())
                            && plugin.targetRank(target) < plugin.rank(viewer)
                            && plugin.roles().getInt(role + ".level") < plugin.rank(viewer)
                            && plugin.roles().getStringList(role + ".actions").stream()
                                    .allMatch(action -> plugin.allowed(viewer, action));
            String style =
                    role.equals(selected)
                            ? "rank-entry-now"
                            : !permitted
                                    ? "rank-entry-locked"
                                    : role.equals("none") ? "rank-remove" : "rank-entry";
            var icon =
                    layout.item(
                            "buttons." + style,
                            null,
                            Map.of("rank", plugin.roleLabel(role)),
                            "level",
                            Integer.toString(plugin.roles().getInt(role + ".level")),
                            "team",
                            plugin.roles().getString(role + ".team", "-"),
                            "player",
                            Objects.toString(target.getName(), "-"));
            if (permitted && !role.equals(selected))
                view.button(
                        slots.get(i),
                        icon,
                        "setrank",
                        () -> menus.run(viewer, target, "setrank", role));
            else view.item(slots.get(i), icon);
        }
        layout.bar(viewer, view, "ranks", "setrank", () -> menus.main(viewer));
        view.open(viewer);
    }

    /** Browse live rank-to-action assignments without changing the permission provider. */
    void access(Player viewer, int page) {
        var view = layout.view("access", () -> plugin.allowed(viewer, "access"), Map.of());
        var actions =
                plugin.roles().getKeys(false).stream()
                        .flatMap(role -> plugin.roles().getStringList(role + ".actions").stream())
                        .distinct()
                        .sorted()
                        .toList();
        int size = Math.max(1, layout.size("access") - 9);
        int from = (page - 1) * size;
        for (int i = from; i < Math.min(actions.size(), from + size); i++) {
            String action = actions.get(i);
            String roles =
                    String.join(
                            ", ",
                            plugin.roles().getKeys(false).stream()
                                    .filter(
                                            role ->
                                                    plugin.roles()
                                                            .getStringList(role + ".actions")
                                                            .contains(action))
                                    .toList());
            view.item(
                    i - from,
                    layout.item(
                            "buttons.access-grant",
                            null,
                            Map.of(),
                            "action",
                            action,
                            "ranks",
                            roles));
        }
        menus.navigation(
                viewer,
                view,
                "access",
                "access",
                page,
                actions.size(),
                size,
                () -> menus.main(viewer),
                next -> access(viewer, next));
        view.open(viewer);
    }
}
