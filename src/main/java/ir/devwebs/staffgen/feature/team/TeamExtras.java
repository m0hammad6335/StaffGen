package ir.devwebs.staffgen.feature.team;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.storage.CaseBook;

import org.bukkit.Bukkit;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;

import java.util.*;
import java.util.concurrent.*;

/** Team communication and read-only reports derived from committed moderation records. */
public final class TeamExtras implements Listener, AutoCloseable {
    private static final UUID SERVER = new UUID(0, 0);
    private final StaffGroups groups;
    private final StaffGen plugin;
    private final CaseBook book;
    private final Set<BossBar> bars = new HashSet<>();
    private final ThreadPoolExecutor reports =
            new ThreadPoolExecutor(
                    1,
                    1,
                    0,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(16),
                    runnable -> {
                        Thread t = new Thread(runnable, "staffgen-reports");
                        t.setDaemon(true);
                        return t;
                    });
    private volatile boolean running = true;

    /** Set up team reporting and the session group channel manager. */
    public TeamExtras(StaffGen plugin, CaseBook book) {
        this.plugin = plugin;
        this.book = book;
        groups = new StaffGroups(plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::checkWeek, 6000L, 6000L);
    }

    /** Publish the previous week's configured winners once when an ISO week changes. */
    private void checkWeek() {
        if (!plugin.config().getBoolean("staff-metrics.weekly.enabled", true)) return;
        var monday =
                java.time.LocalDate.now(java.time.ZoneOffset.UTC).with(java.time.DayOfWeek.MONDAY);
        var old = book.latest(SERVER, "weekly-top");
        if (old.filter(entry -> entry.reason().equals(monday.toString())).isPresent()) return;
        var marker =
                new CaseBook.Entry(
                        UUID.randomUUID(),
                        SERVER,
                        "console",
                        "weekly-top",
                        monday.toString(),
                        System.currentTimeMillis(),
                        0,
                        null);
        book.append(marker)
                .whenComplete(
                        (unused, failure) -> {
                            if (failure != null || old.isEmpty() || !running) return;
                            try {
                                reports.execute(() -> weeklyResults(monday));
                            } catch (RejectedExecutionException busy) {
                                plugin.getLogger()
                                        .warning("StaffGen weekly report queue was busy.");
                            }
                        });
    }

    /** Aggregate only completed minutes and moderation actions for the previous week. */
    private void weeklyResults(java.time.LocalDate monday) {
        long from =
                monday.minusDays(7)
                        .atStartOfDay(java.time.ZoneOffset.UTC)
                        .toInstant()
                        .toEpochMilli();
        long until = monday.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli();
        Map<String, Integer> actions = new HashMap<>();
        Map<String, Integer> minutes = new HashMap<>();
        for (CaseBook.Entry entry : book.snapshot()) {
            if (entry.created() < from || entry.created() >= until) continue;
            if (entry.kind().equals("staff-time")) minutes.merge(entry.actor(), 1, Integer::sum);
            else if (Set.of("ban", "mute", "warn", "kick").contains(entry.kind()))
                actions.merge(entry.actor(), 1, Integer::sum);
        }
        if (!running) return;
        Bukkit.getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            for (String metric :
                                    plugin.config().getStringList("staff-metrics.weekly.types")) {
                                var totals = metric.equals("time") ? minutes : actions;
                                totals.entrySet().stream()
                                        .sorted(
                                                Map.Entry.<String, Integer>comparingByValue()
                                                        .reversed()
                                                        .thenComparing(Map.Entry.comparingByKey()))
                                        .findFirst()
                                        .ifPresent(winner -> announceWinner(metric, winner));
                            }
                        });
    }

    /** Broadcast a weekly winner and run optional administrator-supplied rewards. */
    private void announceWinner(String metric, Map.Entry<String, Integer> winner) {
        String player = plugin.cachedActorName(winner.getKey());
        if (!player.matches("[A-Za-z0-9_]{1,16}") || winner.getKey().equals(player)) return;
        for (Player staff : Bukkit.getOnlinePlayers())
            if (plugin.allowed(staff, "notify"))
                plugin.tell(
                        staff,
                        plugin.tr(
                                "staff-weekly-winner",
                                "player",
                                player,
                                "type",
                                metric,
                                "value",
                                winner.getValue().toString()));
        for (String command :
                plugin.config().getStringList("staff-metrics.weekly.rewards." + metric))
            if (!command.isBlank())
                Bukkit.dispatchCommand(
                        Bukkit.getConsoleSender(), command.replace("{player}", player));
    }

    /** Dispatch group, announcement, profile and team reporting commands. */
    public void execute(CommandSender sender, String action, String[] args) {
        switch (action) {
            case "group" -> {
                if (!(sender instanceof Player player))
                    throw new IllegalArgumentException("team-player-required");
                groups.execute(player, args);
            }
            case "pin" -> {
                if (args.length == 1) {
                    showPin(sender);
                    return;
                }
                boolean clear =
                        args.length == 2
                                && Set.of("clear", "off", "remove")
                                        .contains(args[1].toLowerCase(Locale.ROOT));
                plugin.save(
                        sender,
                        clear ? "unpin" : "pin",
                        SERVER,
                        clear ? "Cleared" : text(args),
                        0,
                        null,
                        () -> {
                            if (!clear) announce("[Pinned] " + text(args));
                        });
            }
            case "announce", "alert" -> sendAnnouncement(sender, action, args);
            case "profile", "stats", "top" -> report(sender, action, args);
            default -> throw new IllegalArgumentException("team-unknown-team-operation");
        }
    }

    /** Parse announcement display type and optional minimum rank before the text. */
    private void sendAnnouncement(CommandSender sender, String action, String[] args) {
        boolean everyone = action.equals("alert");
        String mode = everyone ? "title" : "chat";
        int minimum = 0;
        int start = 1;
        while (!everyone && start < args.length) {
            String word = args[start].toLowerCase(Locale.ROOT);
            if (Set.of("chat", "title", "bossbar").contains(word)) mode = word;
            else if (word.startsWith("r:")) {
                String rank = word.substring(2);
                minimum = plugin.roles().getInt(rank + ".level");
                if (minimum == 0) throw new IllegalArgumentException("invalid-role");
            } else break;
            start++;
        }
        String body =
                new ir.devwebs.staffgen.command.CommandInput(sender, action, args).text(start);
        String display = mode;
        int rank = minimum;
        plugin.save(
                sender,
                "announce",
                SERVER,
                body,
                0,
                null,
                () -> deliverAnnouncement(sender, display, rank, body, everyone));
    }

    /** Display chat, title or bossbar while preserving the original staff audience filter. */
    private void deliverAnnouncement(
            CommandSender sender, String mode, int minimum, String text, boolean everyone) {
        BossBar bar =
                mode.equals("bossbar")
                        ? Bukkit.createBossBar(
                                plugin.tr(
                                        "team-announcement",
                                        "staff",
                                        sender.getName(),
                                        "text",
                                        text),
                                BarColor.BLUE,
                                BarStyle.SOLID)
                        : null;
        int count = 0;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!everyone && (!plugin.isStaff(player) || plugin.rank(player) < minimum)) continue;
            count++;
            if (bar != null) bar.addPlayer(player);
            if (mode.equals("title")) player.sendTitle(sender.getName(), text, 5, 65, 10);
            plugin.tell(
                    player,
                    plugin.tr("team-announcement", "staff", sender.getName(), "text", text));
        }
        if (bar != null) {
            bars.add(bar);
            Bukkit.getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                bar.removeAll();
                                bars.remove(bar);
                            },
                            300L);
        }
        plugin.tell(sender, plugin.tr("team-announcement-sent", "count", Integer.toString(count)));
    }

    private record ReportQuery(UUID player, String metric, long since, String range) {}

    /** Read the original metric and calendar range, with optional target permissions. */
    private ReportQuery query(CommandSender sender, String action, String[] args) {
        boolean top = action.equals("top");
        UUID player = !top && sender instanceof Player p ? p.getUniqueId() : null;
        String metric = "actions";
        String range = "week";
        for (int i = 1; i < args.length; i++) {
            String token = args[i].toLowerCase(Locale.ROOT);
            if (Set.of("today", "week", "month", "all", "lastweek").contains(token)) range = token;
            else if (top && Set.of("actions", "time", "reports", "rating").contains(token))
                metric = token;
            else if (!top) {
                if (!plugin.allowed(sender, "stats.others")
                        && (!(sender instanceof Player p)
                                || !p.getName().equalsIgnoreCase(args[i])))
                    throw new IllegalArgumentException("denied");
                player = plugin.target(sender, args[i]).getUniqueId();
            } else throw new IllegalArgumentException("usage");
        }
        if (!top && player == null) throw new IllegalArgumentException("team-specify-a-player");
        var date = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        long since =
                switch (range) {
                    case "today" ->
                            date.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli();
                    case "month" ->
                            date.minusDays(29)
                                    .atStartOfDay(java.time.ZoneOffset.UTC)
                                    .toInstant()
                                    .toEpochMilli();
                    case "lastweek" ->
                            date.minusWeeks(1)
                                    .with(java.time.DayOfWeek.MONDAY)
                                    .atStartOfDay(java.time.ZoneOffset.UTC)
                                    .toInstant()
                                    .toEpochMilli();
                    case "all" -> 0;
                    default ->
                            date.minusDays(6)
                                    .atStartOfDay(java.time.ZoneOffset.UTC)
                                    .toInstant()
                                    .toEpochMilli();
                };
        return new ReportQuery(player, metric, since, range);
    }

    /** Compute staff statistics on the bounded reporting worker. */
    private void report(CommandSender sender, String action, String[] args) {
        ReportQuery query = query(sender, action, args);
        try {
            reports.execute(() -> staffReport(sender, action, query));
        } catch (RejectedExecutionException busy) {
            throw new IllegalArgumentException("team-report-queue-is-full-try-again");
        }
    }

    /** Aggregate original action, time, report and rating metrics from committed records. */
    private void staffReport(CommandSender sender, String action, ReportQuery query) {
        Map<String, Map<String, Integer>> byActor = new HashMap<>();
        Map<String, int[]> ratings = new HashMap<>();
        var ledger = book.snapshot();
        long until =
                query.range().equals("lastweek")
                        ? query.since() + TimeUnit.DAYS.toMillis(7)
                        : Long.MAX_VALUE;
        for (CaseBook.Entry entry : ledger) {
            if (entry.kind().equals("staff-rating")) {
                String[] parts = entry.reason().split("\\|", 3);
                if (parts.length >= 2 && parts[1].matches("[1-5]")) {
                    var record = ratings.computeIfAbsent(parts[0], ignored -> new int[2]);
                    record[0] += Integer.parseInt(parts[1]);
                    record[1]++;
                }
                continue;
            }
            if (entry.created() < query.since() || entry.created() >= until) continue;
            String kind = entry.kind();
            if (kind.equals("request-review")) {
                String[] parts = entry.reason().split("\\|", 3);
                if (parts.length < 2 || !parts[1].equals("done")) continue;
                try {
                    CaseBook.Entry request = book.find(UUID.fromString(parts[0]));
                    if (request == null) continue;
                    kind = request.kind();
                } catch (IllegalArgumentException invalid) {
                    continue;
                }
            }
            if (!Set.of("ban", "mute", "warn", "kick", "report", "appeal", "staff-time")
                    .contains(kind)) continue;
            byActor.computeIfAbsent(entry.actor(), ignored -> new HashMap<>())
                    .merge(kind, 1, Integer::sum);
        }
        if (!running) return;
        Bukkit.getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (sender instanceof Player p && !p.isOnline()
                                    || !plugin.allowed(sender, action)) return;
                            if (query.player() != null)
                                displayStaffReport(sender, query, byActor, ratings);
                            else displayLeaderboard(sender, query, byActor, ratings);
                        });
    }

    /** Show the requested staff totals for one member. */
    private void displayStaffReport(
            CommandSender sender,
            ReportQuery query,
            Map<String, Map<String, Integer>> byActor,
            Map<String, int[]> ratings) {
        String id = query.player().toString();
        var totals = byActor.getOrDefault(id, Map.of());
        var rating = ratings.getOrDefault(id, new int[2]);
        plugin.tell(
                sender,
                plugin.tr(
                        "team-stats",
                        "player",
                        plugin.cachedActorName(id),
                        "range",
                        query.range(),
                        "bans",
                        metric(totals, "ban"),
                        "mutes",
                        metric(totals, "mute"),
                        "warns",
                        metric(totals, "warn"),
                        "kicks",
                        metric(totals, "kick"),
                        "reports",
                        metric(totals, "report"),
                        "appeals",
                        metric(totals, "appeal"),
                        "minutes",
                        metric(totals, "staff-time"),
                        "rating",
                        String.format(Locale.ROOT, "%.1f", score(rating))));
    }

    /** Resolve the selected leaderboard metric before sorting its ten highest results. */
    private void displayLeaderboard(
            CommandSender sender,
            ReportQuery query,
            Map<String, Map<String, Integer>> byActor,
            Map<String, int[]> ratings) {
        var values = new HashMap<String, Double>();
        if (query.metric().equals("rating"))
            ratings.forEach((id, rating) -> values.put(id, score(rating)));
        else
            byActor.forEach(
                    (id, counts) ->
                            values.put(
                                    id,
                                    switch (query.metric()) {
                                        case "time" ->
                                                counts.getOrDefault("staff-time", 0).doubleValue();
                                        case "reports" ->
                                                counts.getOrDefault("report", 0).doubleValue();
                                        default ->
                                                (double)
                                                        List.of(
                                                                        "ban", "mute", "warn",
                                                                        "kick", "report")
                                                                .stream()
                                                                .mapToInt(
                                                                        kind ->
                                                                                counts.getOrDefault(
                                                                                        kind, 0))
                                                                .sum();
                                    }));
        plugin.tell(
                sender,
                plugin.tr("team-leaderboard", "metric", query.metric(), "range", query.range()));
        values.entrySet().stream()
                .filter(row -> row.getValue() > 0)
                .sorted(
                        Map.Entry.<String, Double>comparingByValue()
                                .reversed()
                                .thenComparing(Map.Entry.comparingByKey()))
                .limit(10)
                .forEach(
                        row ->
                                plugin.tell(
                                        sender,
                                        plugin.cachedActorName(row.getKey())
                                                + "  "
                                                + String.format(
                                                        Locale.ROOT, "%.1f", row.getValue())));
    }

    /** Format a count from a possibly empty report. */
    private static String metric(Map<String, Integer> counts, String key) {
        return Integer.toString(counts.getOrDefault(key, 0));
    }

    /** Compute the average without dividing by zero for unrated staff. */
    private static double score(int[] values) {
        return values[1] == 0 ? 0 : (double) values[0] / values[1];
    }

    /** Render the most recent pin for an eligible recipient. */
    private void showPin(CommandSender sender) {
        var records =
                book.recent(
                        e ->
                                e.player().equals(SERVER)
                                        && (e.kind().equals("pin") || e.kind().equals("unpin")));
        if (!records.isEmpty() && records.get(0).kind().equals("pin"))
            plugin.tell(sender, "[Pinned] " + records.get(0).reason());
        else if (!(sender instanceof Player)) plugin.tell(sender, plugin.tr("team-no-pin"));
    }

    /** Check whether the player may receive the selected staff message. */
    private boolean receives(Player player) {
        return plugin.allowed(player, "staffchat")
                || plugin.allowed(player, "announcements.receive");
    }

    /** Deliver a staff announcement to recipients who may receive it. */
    private void announce(String text) {
        for (Player player : Bukkit.getOnlinePlayers())
            if (receives(player)) plugin.tell(player, text);
    }

    /** Read the relevant template or validate the remaining command text. */
    private static String text(String[] args) {
        if (args.length < 2) throw new IllegalArgumentException("team-enter-a-message");
        String message = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
        if (message.length() > 2048) throw new IllegalArgumentException("team-message-is-too-long");
        return message;
    }

    /** Restore event-specific player state when this session starts. */
    @EventHandler
    public void join(PlayerJoinEvent e) {
        if (receives(e.getPlayer())) showPin(e.getPlayer());
    }

    /** Flush or release transient state owned by the departing player. */
    @EventHandler
    public void quit(PlayerQuitEvent e) {
        groups.leave(e.getPlayer().getUniqueId());
    }

    /** Release the resources owned by this component at shutdown. */
    @Override
    public void close() {
        running = false;
        for (BossBar bar : bars) bar.removeAll();
        bars.clear();
        reports.shutdownNow();
    }

    /** Decide whether chat is routed to a group without touching main-thread group state. */
    public boolean groupChat(Player player) {
        return groups.toggled(player.getUniqueId());
    }

    /** Deliver a previously captured group message. */
    public void routeGroupChat(Player player, String message) {
        groups.chat(player, message);
    }
}
