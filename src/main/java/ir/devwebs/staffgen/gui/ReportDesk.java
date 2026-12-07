package ir.devwebs.staffgen.gui;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.compat.ServerPresentation;
import ir.devwebs.staffgen.storage.CaseBook;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Present and review saved player reports, appeals, and help requests. */
final class ReportDesk {
    private static final List<String> FILTERS =
            List.of("open", "progress", "done", "rejected", "all", "pending");
    private static final List<String> STATUSES = List.of("open", "progress", "done", "rejected");
    private static final Pattern CATEGORY =
            Pattern.compile("^\\[([a-z0-9_-]+)(?:/([a-z0-9_-]+))?] (.*)$");

    private final StaffGen plugin;
    private final WardenMenus menus;
    private final WardenLayout layout;
    private final ChatPrompts prompts;

    /** Share permission checks and the configured templates with the other staff screens. */
    ReportDesk(StaffGen plugin, WardenMenus menus, WardenLayout layout, ChatPrompts prompts) {
        this.plugin = plugin;
        this.menus = menus;
        this.layout = layout;
        this.prompts = prompts;
    }

    /** Browse filtered requests and allow reviewers to open an individual report. */
    void open(Player viewer, int page, int filter) {
        if (!plugin.allowed(viewer, "requests")) throw new IllegalArgumentException("denied");
        String selection = FILTERS.get(filter);
        Predicate<CaseBook.Entry> matches =
                e ->
                        CaseBook.REQUEST_KINDS.contains(e.kind())
                                && !e.kind().equals("appeal")
                                && visible(viewer, e)
                                && matches(e, selection);
        int perPage = Math.max(1, layout.size("reports") - 9);
        long count = plugin.cases().count(matches);
        String label = layout.word("report-filter-" + selection, selection);
        var view =
                layout.view(
                        "reports",
                        () -> plugin.allowed(viewer, "requests"),
                        Map.of("filter", label),
                        "count",
                        Long.toString(count));
        int slot = 0;
        for (CaseBook.Entry entry : plugin.cases().page(matches, page, perPage)) {
            var details = details(entry);
            Material override = plugin.cases().open(entry) ? details.icon() : null;
            view.button(
                    slot++,
                    layout.item(
                            "buttons.report-" + details.state().status(),
                            override,
                            details.labels(),
                            details.values()),
                    "requests",
                    () -> detail(viewer, entry, page, filter));
        }
        if (count == 0) view.item(22, layout.item("buttons.empty", null, Map.of()));
        menus.navigation(
                viewer,
                view,
                "reports",
                "requests",
                page,
                count,
                perPage,
                () -> menus.main(viewer),
                next -> open(viewer, next, filter));
        view.button(
                layout.size("reports") - 5,
                layout.item("buttons.report-filter", null, Map.of("filter", label)),
                "requests",
                () -> open(viewer, 1, (filter + 1) % FILTERS.size()));
        view.open(viewer);
    }

    /** Prepare the individual report, its status controls, and safe player shortcuts. */
    private void detail(Player viewer, CaseBook.Entry entry, int page, int filter) {
        var details = details(entry);
        var view =
                layout.view(
                        "report", () -> visible(viewer, entry), details.labels(), details.values());
        view.item(
                layout.slot("report", "info", 4),
                layout.item(
                        "buttons.report-info", details.icon(), details.labels(), details.values()));
        if (plugin.allowed(viewer, "resolve")) {
            int[] defaults = {19, 21, 23, 25};
            for (int i = 0; i < STATUSES.size(); i++) {
                String status = STATUSES.get(i);
                var button = layout.item("buttons.report-set-" + status, null, Map.of());
                view.button(
                        layout.slot("report", status, defaults[i]),
                        button,
                        "resolve",
                        right -> {
                            if (right)
                                prompts.ask(
                                        viewer,
                                        "resolve",
                                        "reason",
                                        note -> review(viewer, entry, status, note, page, filter));
                            else review(viewer, entry, status, "", page, filter);
                        });
            }
        }
        if (plugin.allowed(viewer, "check")) {
            var target = Bukkit.getOfflinePlayer(entry.player());
            view.button(
                    layout.slot("report", "check-target", 40),
                    layout.item(
                            "buttons.report-check-target",
                            null,
                            details.labels(),
                            details.values()),
                    "check",
                    () -> menus.run(viewer, target, "check"));
            if (details.reporter() != null) {
                view.button(
                        layout.slot("report", "check-reporter", 42),
                        layout.item(
                                "buttons.report-check-reporter",
                                null,
                                details.labels(),
                                details.values()),
                        "check",
                        () -> menus.run(viewer, details.reporter(), "check"));
            }
        }
        if (plugin.allowed(viewer, "tp")) {
            Location origin = origin(entry);
            if (origin != null)
                view.button(
                        layout.slot("report", "tp", 38),
                        layout.item("buttons.report-tp", null, Map.of()),
                        "tp",
                        () -> {
                            if (!visible(viewer, entry) || !viewer.teleport(origin))
                                throw new IllegalArgumentException("teleport-failed");
                            plugin.audit(viewer, "tp report", entry.player());
                        });
        }
        layout.bar(viewer, view, "report", "requests", () -> open(viewer, page, filter));
        view.open(viewer);
    }

    /** Resolve report coordinates only in a currently loaded world. */
    private Location origin(CaseBook.Entry report) {
        for (CaseBook.Entry row : plugin.cases().forTarget(report.player())) {
            if (!row.kind().equals("request-location")
                    || !row.reason().startsWith(report.id() + "|")) continue;
            String[] fields = row.reason().split("\\|");
            if (fields.length != 5) continue;
            try {
                var world = Bukkit.getWorld(UUID.fromString(fields[1]));
                if (world == null) continue;
                Location location =
                        new Location(
                                world,
                                Double.parseDouble(fields[2]),
                                Double.parseDouble(fields[3]),
                                Double.parseDouble(fields[4]));
                location.checkFinite();
                return location;
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }
        return null;
    }

    /** Publish the new status only after it has been committed to the selected backend. */
    private void review(
            Player viewer, CaseBook.Entry entry, String status, String note, int page, int filter) {
        if (!plugin.allowed(viewer, "resolve") || !visible(viewer, entry))
            throw new IllegalArgumentException("denied");
        String payload = CaseBook.reviewPayload(entry.id(), status, note);
        plugin.save(
                viewer,
                "request-review",
                entry.player(),
                payload,
                0,
                null,
                () -> {
                    if (status.equals("done")) {
                        plugin.shards().reviewed(viewer, entry);
                        plugin.metrics().invite(viewer, entry);
                    }
                    OfflinePlayer reporter = player(entry.actor());
                    Player online = reporter == null ? null : reporter.getPlayer();
                    if (online != null)
                        plugin.tell(
                                online,
                                plugin.tr(
                                        "report-status",
                                        "id",
                                        entry.id().toString(),
                                        "status",
                                        status,
                                        "note",
                                        note));
                    if (viewer.isOnline() && visible(viewer, entry))
                        detail(viewer, entry, page, filter);
                });
    }

    /** Keep hidden subjects and reporters out of the report browser. */
    private boolean visible(Player viewer, CaseBook.Entry entry) {
        if (!plugin.mayReview(viewer, entry)) return false;
        if (!menus.visible(viewer, Bukkit.getOfflinePlayer(entry.player()), "requests"))
            return false;
        OfflinePlayer reporter = player(entry.actor());
        return reporter == null || menus.visible(viewer, reporter, "requests");
    }

    /** The default pending queue includes both untouched and in-progress requests. */
    private boolean matches(CaseBook.Entry entry, String selection) {
        if (selection.equals("all")) return true;
        if (selection.equals("pending")) return plugin.cases().open(entry);
        return plugin.cases().requestState(entry).status().equals(selection);
    }

    private record Details(
            CaseBook.RequestState state,
            OfflinePlayer reporter,
            Material icon,
            Map<String, String> labels,
            String[] values) {}

    /** Resolve report labels without interpreting any player text as formatting. */
    private Details details(CaseBook.Entry entry) {
        var state = plugin.cases().requestState(entry);
        var reporter = player(entry.actor());
        var reviewer = state.review() == null ? null : player(state.review().actor());
        String category = entry.kind();
        String type = "-";
        String text = entry.reason();
        var match = CATEGORY.matcher(text);
        if (entry.kind().equals("report") && match.matches()) {
            category = match.group(1);
            type = Objects.requireNonNullElse(match.group(2), "-");
            text = match.group(3);
        }
        String path = "report-wizard.categories." + category;
        var labels =
                Map.of(
                        "category",
                        plugin.config().getString(path + ".name", category),
                        "status",
                        layout.word("report-state-" + state.status(), state.status()),
                        "type",
                        plugin.config()
                                .getString("report-wizard.player-types." + type + ".name", type));
        Material icon = ServerPresentation.icon(plugin.config().getString(path + ".icon", "PAPER"));
        return new Details(
                state,
                reporter,
                icon == null ? Material.PAPER : icon,
                labels,
                new String[] {
                    "id",
                    entry.id().toString(),
                    "player",
                    name(Bukkit.getOfflinePlayer(entry.player()), "-"),
                    "reporter",
                    name(reporter, entry.actor()),
                    "staff",
                    name(reviewer, "-"),
                    "date",
                    Instant.ofEpochMilli(entry.created()).toString(),
                    "text",
                    text,
                    "note",
                    state.note()
                });
    }

    /** Accept legacy console actors as display text without interpreting them as UUIDs. */
    private OfflinePlayer player(String actor) {
        try {
            return Bukkit.getOfflinePlayer(UUID.fromString(actor));
        } catch (IllegalArgumentException legacyActor) {
            return null;
        }
    }

    /** Preserve a fallback for players no longer in the local profile cache. */
    private String name(OfflinePlayer player, String fallback) {
        return player == null ? fallback : Objects.toString(player.getName(), fallback);
    }
}
