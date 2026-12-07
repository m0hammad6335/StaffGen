package ir.devwebs.staffgen.gui;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.compat.ServerPresentation;
import ir.devwebs.staffgen.feature.moderation.PresetPolicy;
import ir.devwebs.staffgen.storage.CaseBook;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Original WardenMc staff inventories connected to StaffGen's command and case services. */
public final class WardenMenus {
    private static final Set<String> SANCTIONS = Set.of("ban", "mute", "warn", "kick");
    private static final Map<String, String> MAIN_ACTIONS =
            Map.ofEntries(
                    Map.entry("alt", "alts"),
                    Map.entry("warnstaff", "staffwarn"),
                    Map.entry("addstaff", "setrank"),
                    Map.entry("reports", "requests"),
                    Map.entry("staffmode", "staffmode"),
                    Map.entry("logs", "logmenu"));
    private static final Set<String> NEED_TARGET =
            Set.of(
                    "ban", "mute", "warn", "kick", "alts", "check", "setrank", "promote", "demote",
                    "inspect", "punish", "history", "freeze", "reset", "notes");

    private final StaffGen plugin;
    private final WardenLayout layout;
    private final ChatPrompts prompts;
    private final PresetPolicy policy;
    private final PlayerScreens players;
    private final ReportWizard reportWizard;
    private final ReportDesk reportDesk;
    private final TeamScreens teamScreens;
    private final AdminScreens adminScreens;

    /** Connect the original layout to the shared permission gate and preset policy. */
    public WardenMenus(StaffGen plugin) {
        this.plugin = plugin;
        layout = new WardenLayout(plugin);
        prompts = new ChatPrompts(plugin);
        policy = new PresetPolicy(plugin);
        players = new PlayerScreens(plugin, this, layout);
        reportWizard = new ReportWizard(plugin, layout, prompts);
        reportDesk = new ReportDesk(plugin, this, layout, prompts);
        teamScreens = new TeamScreens(plugin, this, layout);
        adminScreens = new AdminScreens(plugin, this, layout, prompts);
    }

    /** Register the private chat prompt listener separately from inventory control. */
    public org.bukkit.event.Listener promptListener() {
        return prompts;
    }

    /** Open the six-row staff menu and populate the original button positions. */
    public void main(Player viewer) {
        String[] fields = {
            "player",
            viewer.getName(),
            "shards",
            Long.toString(plugin.cases().shards(viewer.getUniqueId()))
        };
        Map<String, String> trusted = Map.of("rank", plugin.rankLabel(viewer));
        var view = layout.view("main", () -> plugin.allowed(viewer, "menu"), trusted, fields);
        view.button(
                layout.slot("main", "head", 4),
                layout.head("buttons.main-head", viewer, trusted, fields),
                "profile",
                () -> plugin.execute(viewer, "profile"));
        var buttons = layout.section("menus.main.buttons");
        for (String id : buttons.getKeys(false)) {
            var option = buttons.getConfigurationSection(id);
            if (option == null) continue;
            String action = option.getString("staffgen-action", MAIN_ACTIONS.getOrDefault(id, id));
            int slot = option.getInt("slot", -1);
            if (slot < 0 || slot >= layout.size("main")) continue;
            var icon = layout.item("buttons.main-" + id, null, trusted, fields);
            if (plugin.allowedButton(viewer, "main", id, action)) {
                view.button(
                        slot,
                        icon,
                        action,
                        () -> {
                            if (plugin.allowedButton(viewer, "main", id, action))
                                mainAction(viewer, action);
                        });
            } else view.item(slot, layout.locked(icon, option.getString("node", id)));
        }
        layout.bar(viewer, view, "main", "menu", null);
        view.open(viewer);
        sound(viewer, "open");
    }

    /** Route staff menu clicks to the original target prompt or a gated action. */
    private void mainAction(Player viewer, String action) {
        sound(viewer, "click");
        if (NEED_TARGET.contains(action)) {
            prompts.ask(
                    viewer,
                    action,
                    "player",
                    name -> playerAction(viewer, action, plugin.target(viewer, name)));
            return;
        }
        switch (action) {
            case "bans", "mutes" -> active(viewer, action, 1);
            case "staffwarn" -> warnStaff(viewer, 1);
            case "requests" -> reports(viewer, 1);
            case "undo" ->
                    prompts.ask(
                            viewer,
                            "undo",
                            "case-id",
                            id ->
                                    prompts.ask(
                                            viewer,
                                            "undo",
                                            "reason",
                                            reason -> plugin.execute(viewer, "undo", id, reason)));
            default -> plugin.execute(viewer, action);
        }
    }

    /** Gather extra data required by commands whose target came from a chat prompt. */
    private void playerAction(Player viewer, String action, OfflinePlayer target) {
        String name = target.getName();
        switch (action) {
            case "freeze" -> toggleFreeze(viewer, target);
            case "notes" -> run(viewer, target, "notes");
            case "staffwarn" ->
                    prompts.ask(
                            viewer,
                            action,
                            "reason",
                            reason -> run(viewer, target, action, reason));
            case "setrank" -> ranks(viewer, target);
            case "history" -> history(viewer, target, "ban", 1, () -> main(viewer));
            default -> plugin.execute(viewer, action, name);
        }
    }

    /** Open the original target inspection screen or its offline check fallback. */
    public void inspect(Player viewer, OfflinePlayer target) {
        players.inspect(viewer, target);
    }

    /** Show the selected staff member's profile. */
    public void profile(Player viewer, OfflinePlayer target) {
        players.profile(viewer, target);
    }

    /** Browse visible online staff and saved offline staff assignments. */
    public void staffList(Player viewer, int page) {
        players.staffList(viewer, page);
    }

    /** Open the public report categories. */
    public void newReport(Player viewer) {
        reportWizard.open(viewer);
    }

    /** Let a report author rate the staff member who handled the request. */
    public void review(Player viewer, CaseBook.Entry offer) {
        var target = plugin.metrics().reviewer(offer);
        var view =
                layout.view(
                        "review",
                        () ->
                                plugin.cases().open(offer)
                                        && offer.player().equals(viewer.getUniqueId()),
                        Map.of(),
                        "staff",
                        Objects.toString(target.getName(), "-"),
                        "id",
                        offer.reason());
        var slots = layout.section("menus.review").getIntegerList("list-slots");
        for (int i = 0; i < Math.min(slots.size(), 5); i++) {
            int stars = i + 1;
            view.button(
                    slots.get(i),
                    layout.item("buttons.review-" + stars, null, Map.of()),
                    "report",
                    right -> {
                        if (!right) plugin.metrics().rate(viewer, offer, stars, "");
                        else
                            prompts.ask(
                                    viewer,
                                    "report",
                                    "review-comment",
                                    comment ->
                                            plugin.metrics().rate(viewer, offer, stars, comment));
                    });
        }
        view.button(
                layout.slot("review", "skip", 22),
                layout.item("buttons.review-skip", null, Map.of()),
                "report",
                () -> plugin.metrics().rate(viewer, offer, 0, ""));
        view.open(viewer);
    }

    /** Open the staff rewards shop. */
    public void shards(Player viewer) {
        teamScreens.shards(viewer);
    }

    /** Open this player's reset options. */
    public void reset(Player viewer, OfflinePlayer target) {
        teamScreens.reset(viewer, target);
    }

    /** Open the frozen-player notice and its rate-limited staff help shortcut. */
    public void frozen(Player player) {
        var view =
                layout.view(
                        "frozen",
                        () -> plugin.cases().active(player.getUniqueId(), "freeze").isPresent(),
                        Map.of(),
                        "player",
                        player.getName());
        var buttons = layout.section("menus.frozen.buttons");
        for (String id : buttons.getKeys(false)) {
            var button = buttons.getConfigurationSection(id);
            if (button == null) continue;
            int slot = button.getInt("slot", -1);
            var icon =
                    layout.item("buttons.frozen-" + id, null, Map.of(), "player", player.getName());
            switch (button.getString("action", "none")) {
                case "talk" ->
                        view.button(
                                slot,
                                icon,
                                "helpop",
                                () ->
                                        plugin.execute(
                                                player,
                                                "helpop",
                                                plugin.config()
                                                        .getString(
                                                                "warden-tools.freeze.help-request",
                                                                "I am frozen and need to talk to a"
                                                                        + " staff member.")));
                case "close" -> view.button(slot, icon, "help", player::closeInventory);
                default -> view.item(slot, icon);
            }
        }
        view.openFrozenNotice(player);
    }

    /** Show roles available for the selected player. */
    public void ranks(Player viewer, OfflinePlayer target) {
        players.ranks(viewer, target);
    }

    /** Open the editable rank and player access list. */
    public void access(Player viewer, int page) {
        adminScreens.access(viewer, page);
    }

    /** Browse editable staff presentation settings. */
    public void settings(Player viewer) {
        adminScreens.settings(viewer, "", 1);
    }

    /** Let staff select a player journal without typing a date or category first. */
    public void logCategories(Player viewer) {
        var view =
                layout.view(
                        "logcats",
                        () -> plugin.allowed(viewer, "logmenu") && plugin.allowed(viewer, "logs"),
                        Map.of());
        var slots = layout.section("menus.logcats").getIntegerList("list-slots");
        var categories = plugin.config().getStringList("warden-gui.journal-categories");
        if (!plugin.allowed(viewer, "logs")) throw new IllegalArgumentException("denied");
        for (int i = 0; i < Math.min(slots.size(), categories.size()); i++) {
            String category = categories.get(i);
            var icon =
                    layout.item(
                            "buttons.logcat",
                            null,
                            Map.of("name", layout.word("log-" + category, category)),
                            "days",
                            "-");
            view.button(
                    slots.get(i),
                    icon,
                    "logs",
                    () ->
                            plugin.activity()
                                    .staffLog(
                                            viewer,
                                            category,
                                            null,
                                            java.time.LocalDate.now(java.time.ZoneOffset.UTC)));
        }
        layout.bar(viewer, view, "logcats", "logmenu", () -> main(viewer));
        view.open(viewer);
    }

    /** Present the general category browser with the original date and player controls. */
    public void staffLog(
            Player viewer,
            String category,
            OfflinePlayer target,
            java.time.LocalDate day,
            List<String> lines,
            int page) {
        String permission =
                Set.of("chats", "commands", "logins").contains(category)
                        ? "logs." + category
                        : "logs";
        String name = target == null ? layout.word("everybody", "Everybody") : target.getName();
        var view =
                layout.view(
                        "logs",
                        () ->
                                plugin.allowed(viewer, permission)
                                        && (target == null || visible(viewer, target, permission)),
                        Map.of("type", layout.word("log-" + category, category)),
                        "date",
                        day.toString(),
                        "player",
                        name);
        int size = layout.size("logs") - 9;
        int perPage = Math.max(1, size);
        int start = (page - 1) * perPage;
        for (int i = start; i < Math.min(start + perPage, lines.size()); i++) {
            String[] fields = lines.get(lines.size() - i - 1).split("  ", 4);
            if (fields.length < 4) continue;
            view.item(
                    i - start,
                    layout.item(
                            "buttons.log-line",
                            null,
                            Map.of(),
                            "time",
                            fields[0],
                            "player",
                            plugin.cachedActorName(fields[1]),
                            "text",
                            fields[3]));
        }
        if (lines.isEmpty()) view.item(22, layout.item("buttons.empty", null, Map.of()));
        navigation(
                viewer,
                view,
                "logs",
                permission,
                page,
                lines.size(),
                perPage,
                () -> logCategories(viewer),
                next -> staffLog(viewer, category, target, day, lines, next));
        view.button(
                size + 2,
                layout.item("buttons.log-filter-player", null, Map.of(), "player", name),
                permission,
                () ->
                        prompts.ask(
                                viewer,
                                permission,
                                "player",
                                answer ->
                                        plugin.activity()
                                                .staffLog(
                                                        viewer,
                                                        category,
                                                        answer.equalsIgnoreCase("all")
                                                                ? null
                                                                : plugin.target(viewer, answer),
                                                        day)));
        view.button(
                size + 4,
                layout.item("buttons.log-search", null, Map.of(), "date", day.toString()),
                permission,
                () ->
                        prompts.ask(
                                viewer,
                                permission,
                                "date",
                                answer -> {
                                    try {
                                        plugin.activity()
                                                .staffLog(
                                                        viewer,
                                                        category,
                                                        target,
                                                        java.time.LocalDate.parse(answer));
                                    } catch (java.time.format.DateTimeParseException invalid) {
                                        throw new IllegalArgumentException("history-invalid-date");
                                    }
                                }));
        view.button(
                size + 6,
                layout.item("buttons.log-file", null, Map.of()),
                permission,
                () -> plugin.tell(viewer, plugin.tr("logs-file", "day", day.toString())));
        view.open(viewer);
    }

    /** Open the check dashboard with the original inventory shortcuts and summary. */
    public void check(Player viewer, OfflinePlayer target) {
        String[] fields = targetFields(target, viewer);
        Map<String, String> trust = targetLabels(target);
        var view = layout.view("check", () -> visible(viewer, target, "check"), trust, fields);
        view.item(
                layout.slot("check", "head", 4),
                layout.head("buttons.check-head", target, trust, fields));
        var buttons = layout.section("menus.check.buttons");
        for (String id : buttons.getKeys(false)) {
            var option = buttons.getConfigurationSection(id);
            if (option == null) continue;
            String action =
                    option.getString(
                            "staffgen-action",
                            switch (id) {
                                case "bans", "mutes", "warns", "kicks" -> "check";
                                case "logins", "chats", "commands" -> "logs." + id;
                                default -> id;
                            });
            var icon = layout.item("buttons.check-" + id, null, trust, fields);
            int slot = option.getInt("slot", -1);
            if (plugin.allowedButton(viewer, "check", id, action)) {
                view.button(
                        slot,
                        icon,
                        action,
                        () -> {
                            if (plugin.allowedButton(viewer, "check", id, action))
                                checkAction(viewer, target, id, action);
                        });
            } else view.item(slot, layout.locked(icon, option.getString("node", id)));
        }
        layout.bar(viewer, view, "check", "check", () -> main(viewer));
        view.open(viewer);
    }

    /** Preserve filtered histories and target-specific shortcuts in the check panel. */
    private void checkAction(Player viewer, OfflinePlayer target, String id, String action) {
        sound(viewer, "click");
        switch (id) {
            case "bans", "mutes", "warns", "kicks" ->
                    history(
                            viewer,
                            target,
                            id.substring(0, id.length() - 1),
                            1,
                            () -> check(viewer, target));
            case "logins", "chats", "commands" -> plugin.activity().playerLog(viewer, target, id);
            case "freeze" -> toggleFreeze(viewer, target);
            default -> run(viewer, target, action);
        }
    }

    private record Choice(String kind, String key, ConfigurationSection preset) {}

    /** Display all original presets together and keep draft evidence through navigation. */
    public void punish(Player viewer, OfflinePlayer target) {
        punish(viewer, target, 1, "");
    }

    /** Place available and locked presets in the same list order as WardenMC. */
    private void punish(Player viewer, OfflinePlayer target, int page, String evidence) {
        if (!visible(viewer, target, "punish")) throw new IllegalArgumentException("denied");
        plugin.protect(viewer, target);
        var view =
                layout.view(
                        "punish",
                        () -> visible(viewer, target, "punish"),
                        Map.of(),
                        "player",
                        target.getName());
        int bar = layout.size("punish") - 9;
        var choices = new ArrayList<Choice>();
        for (String kind : List.of("ban", "mute", "warn", "kick")) {
            var group = policy.list(kind);
            if (group == null) continue;
            for (String key : group.getKeys(false)) {
                var preset = group.getConfigurationSection(key);
                if (preset != null) choices.add(new Choice(kind, key, preset));
            }
        }
        var slots = layout.section("menus.punish").getIntegerList("list-slots");
        if (slots.isEmpty()) slots = java.util.stream.IntStream.range(0, bar).boxed().toList();
        int perPage = Math.max(1, slots.size());
        int start = (page - 1) * perPage;
        for (int i = start; i < Math.min(start + slots.size(), choices.size()); i++) {
            Choice choice = choices.get(i);
            String kind = choice.kind();
            var preset = choice.preset();
            boolean allowed = plugin.allowed(viewer, kind) && policy.allowed(viewer, preset);
            String label = preset.getString("name", preset.getString("reason", choice.key()));
            long repeats = policy.repeats(target.getUniqueId(), kind, preset, label);
            String rank =
                    preset.getString(
                            "rank",
                            plugin.config().getString("warden-gui.access." + kind, "owner"));
            var icon =
                    layout.item(
                            allowed ? "buttons.punish-entry" : "buttons.punish-entry-locked",
                            allowed
                                    ? ServerPresentation.icon(preset.getString("icon", "PAPER"))
                                    : null,
                            Map.of(
                                    "name",
                                    label.replace(
                                            "{reason}",
                                            layout.word("own-reason", "Your own reason")),
                                    "kind",
                                    kind(kind),
                                    "rank",
                                    plugin.roleLabel(rank)),
                            "real",
                            duration(kind, policy.duration(kind, preset, repeats)),
                            "num",
                            Long.toString(repeats + 1),
                            "before",
                            Long.toString(repeats),
                            "note",
                            preset.getString("staff-note", ""));
            int slot = slots.get(i - start);
            if (allowed)
                view.button(
                        slot,
                        icon,
                        kind,
                        () ->
                                choose(
                                        viewer,
                                        target,
                                        kind,
                                        choice.key(),
                                        evidence,
                                        () -> punish(viewer, target, page, evidence)));
            else view.item(slot, icon);
        }
        navigation(
                viewer,
                view,
                "punish",
                "punish",
                page,
                choices.size(),
                perPage,
                () -> main(viewer),
                next -> punish(viewer, target, next, evidence));
        var controls = layout.section("menus.punish.bar");
        view.item(
                bar + controls.getInt("head", 4),
                layout.head(
                        "buttons.target-head",
                        target,
                        targetLabels(target),
                        targetFields(target, viewer)));
        view.button(
                bar + controls.getInt("history", 7),
                layout.item("buttons.punish-history", null, Map.of(), "player", target.getName()),
                "history",
                () ->
                        history(
                                viewer,
                                target,
                                "ban",
                                1,
                                () -> punish(viewer, target, page, evidence)));
        view.button(
                bar + controls.getInt("evidence", 1),
                layout.item(
                        "buttons.punish-evidence",
                        null,
                        Map.of(),
                        "evidence",
                        evidence.isEmpty() ? "-" : evidence),
                "punish",
                () ->
                        prompts.ask(
                                viewer,
                                "punish",
                                "evidence",
                                answer -> punish(viewer, target, page, answer)));
        view.open(viewer);
    }

    /** Open the original four-row preset menu, including custom reasons and ranked presets. */
    public void presets(Player viewer, OfflinePlayer target, String kind) {
        if (!visible(viewer, target, kind)) throw new IllegalArgumentException("denied");
        plugin.protect(viewer, target);
        String targetName = target.getName();
        Map<String, String> trust = Map.of("kind", kind(kind));
        var view =
                layout.view(
                        "presets",
                        () -> visible(viewer, target, kind),
                        trust,
                        "player",
                        targetName);
        var catalog = policy.list(kind);
        var slots = layout.section("menus.presets").getIntegerList("list-slots");
        int index = 0;
        if (catalog != null) {
            for (String key : catalog.getKeys(false)) {
                if (index >= slots.size()) break;
                ConfigurationSection preset = catalog.getConfigurationSection(key);
                if (preset == null) continue;
                String label = preset.getString("name", preset.getString("reason", key));
                String note = preset.getString("staff-note", "");
                long repeats = policy.repeats(target.getUniqueId(), kind, preset, label);
                String display =
                        label.equals("{reason}")
                                ? layout.word("own-reason", "Your own reason")
                                : label;
                String[] fields = {
                    "before",
                    Long.toString(repeats),
                    "num",
                    Long.toString(repeats + 1),
                    "note",
                    note
                };
                var icon =
                        layout.item(
                                note.isBlank() ? "buttons.preset" : "buttons.preset-note",
                                ServerPresentation.icon(preset.getString("icon", "PAPER")),
                                Map.of(
                                        "name",
                                        display,
                                        "time",
                                        duration(kind, policy.base(kind, preset)),
                                        "real",
                                        duration(kind, policy.duration(kind, preset, repeats))),
                                fields);
                int slot = slots.get(index++);
                if (policy.allowed(viewer, preset))
                    view.button(slot, icon, kind, () -> choose(viewer, target, kind, key));
                else view.item(slot, layout.locked(icon, kind));
            }
        }
        view.item(
                layout.slot("presets", "head", 4),
                layout.head(
                        "buttons.target-head",
                        target,
                        targetLabels(target),
                        targetFields(target, viewer)));
        layout.bar(
                viewer,
                view,
                "presets",
                kind,
                () -> {
                    if (plugin.allowed(viewer, "punish")) punish(viewer, target);
                    else main(viewer);
                });
        view.open(viewer);
    }

    /** Ask for custom text before opening the original Silent/Public selector. */
    private void choose(Player viewer, OfflinePlayer target, String kind, String key) {
        choose(viewer, target, kind, key, "", () -> presets(viewer, target, kind));
    }

    /** Carry the draft back to its originating preset screen. */
    private void choose(
            Player viewer,
            OfflinePlayer target,
            String kind,
            String key,
            String evidence,
            Runnable back) {
        var preset = policy.get(kind, key);
        if (!policy.allowed(viewer, preset)) throw new IllegalArgumentException("denied");
        if (preset.getBoolean("ask-reason")) {
            prompts.ask(
                    viewer,
                    kind,
                    "reason",
                    text -> mode(viewer, target, kind, key, text, evidence, back));
        } else mode(viewer, target, kind, key, "", evidence, back);
    }

    /** Submit the preset only after the moderator chooses its visibility. */
    private void mode(
            Player viewer,
            OfflinePlayer target,
            String kind,
            String key,
            String custom,
            String evidence,
            Runnable back) {
        if (!visible(viewer, target, kind)) throw new IllegalArgumentException("denied");
        var preset = policy.get(kind, key);
        if (!policy.allowed(viewer, preset)) throw new IllegalArgumentException("denied");
        String reason = policy.reason(preset, custom);
        Map<String, String> trusted = Map.of("kind", kind(kind));
        String[] fields = {"player", target.getName(), "reason", reason};
        var view = layout.view("mode", () -> visible(viewer, target, kind), trusted, fields);
        for (String visibility : List.of("silent", "public")) {
            view.button(
                    layout.slot("mode", visibility, visibility.equals("silent") ? 11 : 15),
                    layout.item("buttons.mode-" + visibility, null, trusted, fields),
                    kind,
                    () ->
                            plugin.executePreset(
                                    viewer, target, kind, key, visibility, custom, evidence));
        }
        view.item(
                layout.slot("mode", "head", 13),
                layout.head("buttons.mode-head", target, trusted, fields));
        layout.bar(viewer, view, "mode", kind, back);
        view.open(viewer);
    }

    /** List active sanctions, excluding targets hidden from the viewer. */
    public void active(Player viewer, String action, int page) {
        String kind = action.substring(0, action.length() - 1);
        listCases(
                viewer,
                "active",
                action,
                page,
                "active-entry",
                null,
                kind,
                entry -> entry.kind().equals(kind) && plugin.cases().open(entry),
                () -> main(viewer),
                next -> active(viewer, action, next));
    }

    /** Open the filtered punishment history visible from the original check screen. */
    public void history(Player viewer, OfflinePlayer target, String kind, int page, Runnable back) {
        String permission = plugin.allowed(viewer, "history") ? "history" : "check";
        if (!visible(viewer, target, permission) || !SANCTIONS.contains(kind))
            throw new IllegalArgumentException("denied");
        listCases(
                viewer,
                "hist",
                permission,
                page,
                "hist-over",
                target,
                kind,
                entry ->
                        entry.player().equals(target.getUniqueId())
                                && entry.kind().equals(kind)
                                && plugin.cases().visibleSanction(entry),
                back,
                next -> history(viewer, target, kind, next, back));
    }

    /** Open the staff report queue as an inventory of open cases. */
    public void reports(Player viewer, int page) {
        reportDesk.open(viewer, page, 0);
    }

    /** Read one page and present the stored records without exposing vanished players. */
    private void listCases(
            Player viewer,
            String id,
            String permission,
            int page,
            String button,
            OfflinePlayer target,
            String kind,
            Predicate<CaseBook.Entry> filter,
            Runnable back,
            Consumer<Integer> movePage) {
        if (!plugin.allowed(viewer, permission)) throw new IllegalArgumentException("denied");
        Predicate<CaseBook.Entry> visibleCases =
                filter.and(
                        e -> {
                            Player online = Bukkit.getPlayer(e.player());
                            return online == null || viewer.canSee(online);
                        });
        int perPage = Math.max(1, layout.size(id) - 9);
        long count = plugin.cases().count(visibleCases);
        Map<String, String> trusted = Map.of("kind", kind(kind));
        var view =
                layout.view(
                        id,
                        () ->
                                target == null
                                        ? plugin.allowed(viewer, permission)
                                        : visible(viewer, target, permission),
                        trusted,
                        "player",
                        target == null ? viewer.getName() : target.getName(),
                        "count",
                        Long.toString(count),
                        "filter",
                        "Open");
        int slot = 0;
        for (var entry : plugin.cases().page(visibleCases, page, perPage)) {
            OfflinePlayer owner = Bukkit.getOfflinePlayer(entry.player());
            String name = Objects.toString(owner.getName(), entry.player().toString());
            String style = id.equals("hist") && plugin.cases().open(entry) ? "hist-active" : button;
            var icon =
                    layout.head(
                            "buttons." + style,
                            owner,
                            trusted,
                            "player",
                            name,
                            "cause",
                            entry.reason(),
                            "reason",
                            entry.reason(),
                            "lines",
                            entry.reason(),
                            "id",
                            entry.id().toString(),
                            "time",
                            Instant.ofEpochMilli(entry.created()).toString());
            if (id.equals("hist") && !kind.equals("kick") && plugin.cases().open(entry)) {
                String action = "un" + kind;
                view.clickButton(
                        slot++,
                        icon,
                        action,
                        click -> {
                            if (!click.isShiftClick())
                                throw new IllegalArgumentException("history-shift-revoke");
                            if (kind.equals("warn"))
                                plugin.execute(viewer, action, entry.id().toString(), "menu");
                            else run(viewer, owner, action, "menu");
                        });
            } else if (id.equals("active") && plugin.allowed(viewer, "check"))
                view.button(slot++, icon, "check", () -> check(viewer, owner));
            else view.item(slot++, icon);
        }
        if (slot == 0) view.item(22, layout.item("buttons.empty", null, Map.of()));
        navigation(viewer, view, id, permission, page, count, perPage, back, movePage);
        view.open(viewer);
    }

    /** List ranked staff and open their management panel. */
    public void management(Player viewer, int page) {
        if (!plugin.allowed(viewer, "management")) throw new IllegalArgumentException("denied");
        var members = players.staffMembers(viewer);
        var view =
                layout.view(
                        "management",
                        () -> plugin.allowed(viewer, "management"),
                        Map.of(),
                        "count",
                        Integer.toString(members.size()));
        int perPage = Math.max(1, layout.size("management") - 9);
        int offset = (page - 1) * perPage;
        for (int i = offset; i < Math.min(offset + perPage, members.size()); i++) {
            OfflinePlayer target = members.get(i);
            view.button(
                    i - offset,
                    layout.head(
                            "buttons.staff-entry",
                            target,
                            targetLabels(target),
                            players.staffFields(target, viewer)),
                    "management",
                    () -> panel(viewer, target));
        }
        if (members.isEmpty()) view.item(22, layout.item("buttons.empty", null, Map.of()));
        navigation(
                viewer,
                view,
                "management",
                "management",
                page,
                members.size(),
                perPage,
                () -> main(viewer),
                next -> management(viewer, next));
        if (plugin.allowed(viewer, "setrank"))
            view.button(
                    layout.size("management") - 5,
                    layout.item("buttons.add-staff", null, Map.of()),
                    "setrank",
                    () ->
                            prompts.ask(
                                    viewer,
                                    "setrank",
                                    "player",
                                    name -> ranks(viewer, plugin.target(viewer, name))));
        view.open(viewer);
    }

    /** Choose a staff member for an internal warning, using the original rank restrictions. */
    private void warnStaff(Player viewer, int page) {
        var members = players.staffMembers(viewer);
        var view =
                layout.view(
                        "warnstaff",
                        () -> plugin.allowed(viewer, "staffwarn"),
                        Map.of(),
                        "count",
                        Integer.toString(members.size()));
        int size = Math.max(1, layout.size("warnstaff") - 9);
        int first = (page - 1) * size;
        for (int i = first; i < Math.min(first + size, members.size()); i++) {
            OfflinePlayer target = members.get(i);
            boolean eligible =
                    !viewer.getUniqueId().equals(target.getUniqueId())
                            && plugin.targetRank(target) < plugin.rank(viewer);
            var icon =
                    layout.head(
                            eligible ? "buttons.staff-entry" : "buttons.staff-entry-higher",
                            target,
                            targetLabels(target),
                            players.staffFields(target, viewer));
            if (eligible)
                view.button(
                        i - first,
                        icon,
                        "staffwarn",
                        () -> playerAction(viewer, "staffwarn", target));
            else view.item(i - first, icon);
        }
        navigation(
                viewer,
                view,
                "warnstaff",
                "staffwarn",
                page,
                members.size(),
                size,
                () -> main(viewer),
                next -> warnStaff(viewer, next));
        view.open(viewer);
    }

    /** Show the original management shortcuts for one staff member. */
    private void panel(Player viewer, OfflinePlayer target) {
        String[] fields = players.staffFields(target, viewer);
        var trusted = targetLabels(target);
        var view =
                layout.view("panel", () -> visible(viewer, target, "management"), trusted, fields);
        view.item(
                layout.slot("panel", "head", 4),
                layout.head("buttons.profile-head", target, trusted, fields));
        var buttons = layout.section("menus.panel.buttons");
        for (String id : buttons.getKeys(false)) {
            var option = buttons.getConfigurationSection(id);
            if (option == null) continue;
            String action =
                    switch (id) {
                        case "warn" -> "staffwarn";
                        case "remove" -> "setrank";
                        case "commands", "chats", "actions" -> "logs";
                        default -> id;
                    };
            var icon = layout.item("buttons.panel-" + id, null, trusted, fields);
            int slot = option.getInt("slot", -1);
            if (!plugin.allowedButton(viewer, "panel", id, action))
                view.item(slot, layout.locked(icon, option.getString("node", id)));
            else
                view.button(
                        slot,
                        icon,
                        action,
                        () -> {
                            if (!plugin.allowedButton(viewer, "panel", id, action)) return;
                            if (action.equals("logs"))
                                plugin.activity().playerLog(viewer, target, id);
                            else if (id.equals("remove"))
                                prompts.ask(
                                        viewer,
                                        "setrank",
                                        "remove",
                                        answer -> {
                                            if (answer.equalsIgnoreCase("confirm"))
                                                run(viewer, target, "setrank", "none");
                                        });
                            else playerAction(viewer, action, target);
                        });
        }
        layout.bar(viewer, view, "panel", "management", () -> management(viewer, 1));
        view.open(viewer);
    }

    /** Present the journal result in the WardenMc log viewer. */
    public void logView(
            Player viewer,
            OfflinePlayer target,
            String category,
            java.time.LocalDate day,
            List<String> lines) {
        String permission =
                Set.of("chats", "commands", "logins").contains(category)
                        ? "logs." + category
                        : "logs";
        var trusted = Map.of("type", layout.word("log-" + category, category));
        var view =
                layout.view(
                        "logview",
                        () -> visible(viewer, target, permission),
                        trusted,
                        "player",
                        target.getName(),
                        "date",
                        day.toString(),
                        "from",
                        "00:00");
        int slot = 0;
        for (int i = lines.size() - 1; i >= 0; i--) {
            String[] parts = lines.get(i).split("  ", 4);
            if (parts.length < 4) continue;
            view.item(
                    slot++,
                    layout.item(
                            "buttons.log-line",
                            null,
                            Map.of(),
                            "time",
                            parts[0],
                            "player",
                            target.getName(),
                            "text",
                            parts[3]));
        }
        if (slot == 0) view.item(22, layout.item("buttons.empty", null, Map.of()));
        int bar = layout.size("logview") - 9;
        layout.bar(
                viewer,
                view,
                "logview",
                permission,
                () -> {
                    if (plugin.allowed(viewer, "check")) check(viewer, target);
                    else main(viewer);
                });
        view.button(
                bar + 4,
                layout.item("buttons.log-search", null, Map.of(), "date", day.toString()),
                permission,
                () ->
                        prompts.ask(
                                viewer,
                                permission,
                                "date",
                                text -> {
                                    try {
                                        plugin.activity()
                                                .playerLog(
                                                        viewer,
                                                        target,
                                                        category,
                                                        java.time.LocalDate.parse(text));
                                    } catch (java.time.format.DateTimeParseException invalid) {
                                        throw new IllegalArgumentException("history-invalid-date");
                                    }
                                }));
        view.open(viewer);
    }

    /** Bind page arrows to guarded callbacks and leave the original back/close positions. */
    void navigation(
            Player viewer,
            StaffMenu.View view,
            String menu,
            String permission,
            int page,
            long count,
            int perPage,
            Runnable back,
            Consumer<Integer> next) {
        int bar = layout.size(menu) - 9;
        layout.bar(viewer, view, menu, permission, back);
        if (page > 1)
            view.button(
                    bar + 3,
                    layout.item("controls.previous", null, Map.of()),
                    permission,
                    () -> next.accept(page - 1));
        if ((long) page * perPage < count)
            view.button(
                    bar + 5,
                    layout.item("controls.next", null, Map.of()),
                    permission,
                    () -> next.accept(page + 1));
    }

    /** Switch between freeze and unfreeze after checking the relevant command permission. */
    void toggleFreeze(Player viewer, OfflinePlayer target) {
        String action =
                plugin.cases().active(target.getUniqueId(), "freeze").isPresent()
                        ? "unfreeze"
                        : "freeze";
        run(
                viewer,
                target,
                action,
                plugin.config().getString("warden-tools.freeze.default-reason", "Staff check"));
    }

    /**
     * Run a target action through current permissions and verify that the name still resolves to
     * this UUID.
     */
    void run(Player viewer, OfflinePlayer target, String action, String... rest) {
        String name = target.getName();
        if (name == null || !plugin.target(viewer, name).getUniqueId().equals(target.getUniqueId()))
            throw new IllegalArgumentException("unknown-player");
        String[] arguments = new String[rest.length + 2];
        arguments[0] = action;
        arguments[1] = name;
        System.arraycopy(rest, 0, arguments, 2, rest.length);
        plugin.execute(viewer, arguments);
    }

    /** Apply visibility rules consistently to a player-bound menu. */
    boolean visible(Player viewer, OfflinePlayer target, String action) {
        Player online = target.getPlayer();
        return viewer.isOnline()
                && plugin.allowed(viewer, action)
                && (online == null || viewer.canSee(online));
    }

    /** Load trusted rank, presence and case-state labels used in the original lore. */
    Map<String, String> targetLabels(OfflinePlayer target) {
        Player online = target.getPlayer();
        String rank = plugin.role(target.getUniqueId());
        return Map.of(
                "rank",
                online != null ? plugin.rankLabel(online) : plugin.roleLabel(rank),
                "status",
                target.isOnline()
                        ? layout.word("online", "Online")
                        : layout.word("offline", "Offline"),
                "banned",
                state(target, "ban"),
                "muted",
                state(target, "mute"));
    }

    /** Populate user-bound fields used by the WardenMc player head and management icons. */
    String[] targetFields(OfflinePlayer target, Player viewer) {
        Player online = target.getPlayer();
        String location =
                online == null
                        ? "-"
                        : online.getWorld().getName()
                                + " "
                                + online.getLocation().getBlockX()
                                + " "
                                + online.getLocation().getBlockY()
                                + " "
                                + online.getLocation().getBlockZ();
        return new String[] {
            "player",
            Objects.toString(target.getName(), target.getUniqueId().toString()),
            "uuid",
            target.getUniqueId().toString(),
            "shards",
            Long.toString(plugin.cases().shards(target.getUniqueId())),
            "level",
            online == null ? "-" : Integer.toString(online.getLevel()),
            "first",
            date(target.getFirstPlayed()),
            "last",
            date(target.getLastPlayed()),
            "location",
            location,
            "ip",
            online != null
                            && online.getAddress() != null
                            && online.getAddress().getAddress() != null
                            && plugin.allowed(viewer, "check.ip")
                    ? online.getAddress().getAddress().getHostAddress()
                    : "-",
            "alts",
            plugin.alts().names(viewer, target).isEmpty()
                    ? "-"
                    : String.join(", ", plugin.alts().names(viewer, target)),
            "bans",
            count(target, "ban"),
            "mutes",
            count(target, "mute"),
            "warns",
            count(target, "warn"),
            "kicks",
            count(target, "kick"),
            "activewarns",
            Long.toString(
                    plugin.cases().forTarget(target.getUniqueId()).stream()
                            .filter(e -> e.kind().equals("warn") && plugin.cases().open(e))
                            .count())
        };
    }

    /** Render a stored epoch timestamp or a placeholder for unknown data. */
    private String date(long time) {
        return time > 0 ? Instant.ofEpochMilli(time).toString() : "-";
    }

    /** Count a single case kind for the target's header. */
    private String count(OfflinePlayer target, String kind) {
        return Long.toString(
                plugin.cases().forTarget(target.getUniqueId()).stream()
                        .filter(e -> e.kind().equals(kind))
                        .count());
    }

    /** Render the case status using the original yes/no vocabulary. */
    private String state(OfflinePlayer target, String kind) {
        return plugin.cases().active(target.getUniqueId(), kind).isPresent()
                ? layout.word("is-yes", "Yes")
                : layout.word("is-no", "No");
    }

    /** Load the configured display name for a sanction kind. */
    private String kind(String kind) {
        return layout.word("kind-" + kind, kind);
    }

    /** Display a dash for kicks, which have no persistent duration. */
    private String duration(String kind, long millis) {
        return kind.equals("kick") ? "-" : policy.display(millis);
    }

    /** Play the configured original feedback sound for this operation. */
    private void sound(Player viewer, String event) {
        String sound = plugin.config().getString("warden-gui.sounds." + event, "");
        if (!sound.isBlank()) viewer.playSound(viewer.getLocation(), sound, 1, 1);
    }
}
