package ir.devwebs.staffgen.feature.moderation;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.command.CommandInput;
import ir.devwebs.staffgen.storage.CaseBook;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;

import java.util.*;
import java.util.function.Predicate;

/**
 * Case operations share the same target protection and revocation rules across GUI and commands.
 */
public final class Moderation {
    private static final Set<String> REQUESTS = Set.of("report", "helpop", "appeal");
    private static final Set<String> SANCTIONS = Set.of("ban", "mute", "warn", "kick", "freeze");
    private static final Set<String> STAFF_RECORDS =
            Set.of("staffwarn", "star", "rank", "duty", "offduty", "unstar", "unstaffwarn");
    private static final Map<String, String> REVERSALS =
            Map.of(
                    "ban",
                    "unban",
                    "mute",
                    "unmute",
                    "freeze",
                    "unfreeze",
                    "warn",
                    "unwarn",
                    "staffwarn",
                    "unstaffwarn",
                    "star",
                    "unstar",
                    "note",
                    "delnote");
    private final StaffGen plugin;
    private final CaseBook book;
    private final PresetPolicy presets;
    private final Map<UUID, Map<String, Long>> lastRequest = new LinkedHashMap<>();
    private final Map<UUID, Integer> pendingReports = new HashMap<>();

    /** Bind moderation decisions to the shared permission gate and case ledger. */
    public Moderation(StaffGen plugin, CaseBook book) {
        this.plugin = plugin;
        this.book = book;
        this.presets = new PresetPolicy(plugin);
    }

    /** Dispatch case listings, sanctions, requests and rank operations. */
    public void execute(CommandInput in) {
        switch (in.action()) {
            case "bans", "mutes" -> {
                String kind = in.action().substring(0, in.action().length() - 1);
                list(in, entry -> entry.kind().equals(kind) && book.open(entry), 1);
            }
            case "requests" ->
                    list(in, entry -> REQUESTS.contains(entry.kind()) && book.open(entry), 1);
            case "unwarn", "undo", "delnote", "resolve", "unstar", "unstaffwarn" ->
                    close(in, book.find(in.id(1)), in.text(2));
            case "appeal", "helpop", "report" -> request(in);
            default -> target(in, plugin.target(in.sender(), in.word(1)));
        }
    }

    /** Resolve a known player name without exposing vanished online players. */
    private void target(CommandInput in, OfflinePlayer target) {
        UUID id = target.getUniqueId();
        String action = in.action();
        if (SANCTIONS.contains(action)) {
            punish(in, target);
            return;
        }
        switch (action) {
            case "unban", "unmute" ->
                    close(in, book.active(id, action.substring(2)).orElse(null), in.text(2));
            case "unfreeze" -> close(in, book.active(id, "freeze").orElse(null), freezeReason(in));
            case "record" ->
                    list(in, e -> e.player().equals(id) && STAFF_RECORDS.contains(e.kind()), 2);
            case "history" ->
                    list(
                            in,
                            e ->
                                    e.player().equals(id)
                                            && (SANCTIONS.contains(e.kind())
                                                    || Set.of(
                                                                    "unban",
                                                                    "unmute",
                                                                    "unwarn",
                                                                    "unfreeze")
                                                            .contains(e.kind())),
                            2);
            case "notes" ->
                    list(
                            in,
                            e -> e.player().equals(id) && e.kind().equals("note") && book.open(e),
                            2);
            case "note", "star", "staffwarn" -> {
                plugin.protect(in.sender(), target);
                plugin.save(in.sender(), action, id, in.text(2), 0, null, null);
            }
            case "setrank", "promote", "demote" -> setRank(in, target);
            case "punish" -> {
                plugin.protect(in.sender(), target);
                plugin.wardenMenus().punish(in.player(), target);
            }
            default -> throw new IllegalArgumentException("unknown-command");
        }
    }

    /** Apply request cooldowns and persist the report, appeal or help request. */
    private void request(CommandInput in) {
        Player reporter = in.player();
        String action = in.action();
        boolean report = action.equals("report");
        UUID target =
                report
                        ? plugin.target(in.sender(), in.word(1)).getUniqueId()
                        : reporter.getUniqueId();
        String reason = in.text(report ? 2 : 1);
        persistRequest(reporter, action, target, reason);
    }

    /** Persist reports from the category wizard and the same ledger as direct commands. */
    public void submitReport(
            Player reporter, UUID subject, String category, String type, String reason) {
        if (!plugin.allowed(reporter, "report")) throw new IllegalArgumentException("denied");
        String stored = "[" + category + (type.isEmpty() ? "" : "/" + type) + "] " + reason;
        if (stored.length() > 2048) throw new IllegalArgumentException("invalid-text");
        persistRequest(
                reporter, "report", subject == null ? reporter.getUniqueId() : subject, stored);
    }

    /** Reserve the request's cooldown and daily quota until case persistence finishes. */
    private void persistRequest(Player reporter, String action, UUID target, String reason) {
        boolean report = action.equals("report");
        long now = System.currentTimeMillis();
        long interval = plugin.config().getLong("request-cooldown-seconds") * 1000L;
        UUID reporterId = reporter.getUniqueId();
        Map<String, Long> cooldowns =
                lastRequest.computeIfAbsent(reporterId, key -> new HashMap<>());
        if (now - cooldowns.getOrDefault(action, 0L) < interval)
            throw new IllegalArgumentException("request-cooldown");
        if (report) {
            int cap = plugin.config().getInt("reports-per-day");
            long today =
                    java.time.LocalDate.now(java.time.ZoneOffset.UTC)
                            .atStartOfDay(java.time.ZoneOffset.UTC)
                            .toInstant()
                            .toEpochMilli();
            long count =
                    book.byActor(reporterId).stream()
                            .filter(
                                    entry ->
                                            entry.kind().equals("report")
                                                    && entry.created() >= today)
                            .count();
            if (cap > 0 && count + pendingReports.getOrDefault(reporterId, 0) >= cap)
                throw new IllegalArgumentException("report-limit");
            pendingReports.merge(reporterId, 1, Integer::sum);
        }
        cooldowns.put(action, now);
        // Keep only recent request senders in memory and leave daily totals in the ledger.
        if (lastRequest.size() > 8192) lastRequest.remove(lastRequest.keySet().iterator().next());
        plugin.save(
                reporter,
                action,
                target,
                reason,
                0,
                null,
                () -> {
                    if (report) releaseReport(reporterId);
                    for (Player staff : Bukkit.getOnlinePlayers())
                        if (plugin.allowed(staff, "requests"))
                            plugin.tell(
                                    staff,
                                    plugin.tr(
                                            "new-request",
                                            "type",
                                            action,
                                            "player",
                                            reporter.getName()));
                },
                () -> {
                    cooldowns.remove(action, now);
                    if (report) releaseReport(reporterId);
                });
    }

    /** Release the pending report reservation once its write completes. */
    private void releaseReport(UUID reporter) {
        pendingReports.computeIfPresent(reporter, (id, count) -> count == 1 ? null : count - 1);
    }

    /** Validate the sanction, write its case and apply the result after commit. */
    private void punish(CommandInput in, OfflinePlayer target) {
        plugin.protect(in.sender(), target);
        String action = in.action();
        if (action.equals("kick") && !target.isOnline())
            throw new IllegalArgumentException("unknown-online");
        boolean timed = action.equals("mute") || action.equals("ban");
        boolean presetAction = timed || action.equals("warn") || action.equals("kick");
        if (presetAction && in.words().length == 2 && in.sender() instanceof Player viewer) {
            plugin.wardenMenus().presets(viewer, target, action);
            return;
        }
        int offset = timed ? 3 : 2;
        String mode = plugin.config().getString("punishments.default-mode", "silent");
        if (in.words().length > offset && Set.of("silent", "public").contains(in.words()[offset]))
            mode = in.words()[offset++];
        long duration = 0;
        String reason;
        if (presetAction && in.word(2).startsWith("@")) {
            var preset = presets.get(action, in.word(2).substring(1));
            if (!presets.allowed(in.sender(), preset)) throw new IllegalArgumentException("denied");
            int reasonIndex = 3;
            if (in.words().length > reasonIndex
                    && Set.of("silent", "public").contains(in.words()[reasonIndex]))
                mode = in.words()[reasonIndex++];
            boolean custom = preset.getBoolean("ask-reason");
            if (!custom && in.words().length > reasonIndex)
                throw new IllegalArgumentException("usage");
            reason =
                    presets.reason(
                            preset,
                            custom && in.words().length > reasonIndex ? in.text(reasonIndex) : "");
            duration =
                    presets.duration(
                            action,
                            preset,
                            presets.repeats(target.getUniqueId(), action, preset, reason));
        } else {
            if (timed) duration = CommandInput.duration(in.word(2));
            reason = action.equals("freeze") ? freezeReason(in) : in.text(offset);
        }
        long expires;
        try {
            expires = duration == 0 ? 0 : Math.addExact(System.currentTimeMillis(), duration);
        } catch (ArithmeticException invalid) {
            throw new IllegalArgumentException("invalid-duration");
        }
        boolean announce = "public".equals(mode);
        plugin.save(
                in.sender(),
                action,
                target.getUniqueId(),
                reason,
                expires,
                null,
                () -> {
                    String message =
                            plugin.tr(
                                    "sanction",
                                    "type",
                                    action,
                                    "player",
                                    Objects.toString(
                                            target.getName(), target.getUniqueId().toString()),
                                    "reason",
                                    reason,
                                    "actor",
                                    in.sender().getName());
                    for (Player p : Bukkit.getOnlinePlayers())
                        if (announce
                                || plugin.allowed(p, "history")
                                || p.getUniqueId().equals(target.getUniqueId()))
                            plugin.tell(p, message);
                    Player online = target.getPlayer();
                    if (online != null && action.equals("freeze")) plugin.showFreeze(online);
                    if (online != null
                            && (action.equals("kick")
                                    || action.equals("ban")
                                            && book.active(target.getUniqueId(), "ban")
                                                    .isPresent())) online.kickPlayer(reason);
                });
    }

    /** Use the configured freeze reason when staff supply only a player name. */
    private String freezeReason(CommandInput in) {
        if (in.words().length > 2) return in.text(2);
        return plugin.config().getString("warden-tools.freeze.default-reason", "Staff check");
    }

    /** Validate and persist a reversal or request resolution. */
    private void close(CommandInput in, CaseBook.Entry original, String reason) {
        if (original == null || !book.open(original)) throw new IllegalArgumentException("no-case");
        String closing =
                REQUESTS.contains(original.kind()) ? "resolve" : REVERSALS.get(original.kind());
        if (closing == null
                || !(in.action().equals(closing)
                        || in.action().equals("undo") && !closing.equals("resolve")))
            throw new IllegalArgumentException("no-case");
        if (!plugin.allowed(in.sender(), closing)) throw new IllegalArgumentException("denied");
        if (!REQUESTS.contains(original.kind()))
            plugin.protect(in.sender(), Bukkit.getOfflinePlayer(original.player()));
        plugin.save(
                in.sender(),
                closing,
                original.player(),
                reason,
                0,
                original.id(),
                () -> {
                    if (closing.equals("unfreeze")) {
                        Player target = Bukkit.getPlayer(original.player());
                        if (target != null) plugin.clearFreeze(target);
                    }
                    if (closing.equals("resolve")) {
                        try {
                            Player reporter = Bukkit.getPlayer(UUID.fromString(original.actor()));
                            if (reporter != null)
                                plugin.tell(
                                        reporter,
                                        plugin.tr(
                                                "resolved",
                                                "id",
                                                original.id().toString(),
                                                "reason",
                                                reason));
                        } catch (IllegalArgumentException legacyName) {
                            // Imported cases may predate UUID attribution.
                        }
                    }
                });
    }

    /** List visible records for the requested page or filter. */
    private void list(CommandInput in, Predicate<CaseBook.Entry> filter, int index) {
        List<CaseBook.Entry> rows =
                book.page(filter, in.page(index), plugin.config().getInt("page-size", 10));
        if (rows.isEmpty()) plugin.tell(in.sender(), plugin.tr("empty"));
        for (var e : rows)
            plugin.tell(
                    in.sender(),
                    plugin.tr(
                            "case",
                            "id",
                            e.id().toString(),
                            "type",
                            e.kind(),
                            "player",
                            name(e.player()),
                            "actor",
                            actor(e.actor()),
                            "reason",
                            e.reason(),
                            "status",
                            book.open(e) ? plugin.tr("open") : plugin.tr("closed")));
    }

    /** Resolve a recorded actor UUID or keep its imported display name. */
    private String actor(String actor) {
        try {
            return name(UUID.fromString(actor));
        } catch (IllegalArgumentException consoleOrOldName) {
            return actor;
        }
    }

    /** Resolve a player UUID to its display name for staff output. */
    private String name(UUID id) {
        return Objects.toString(Bukkit.getOfflinePlayer(id).getName(), id.toString());
    }

    /** Resolve the next role and enforce hierarchy and delegation rules. */
    private void setRank(CommandInput in, OfflinePlayer target) {
        plugin.protect(in.sender(), target);
        List<String> ladder = new ArrayList<>(plugin.roles().getKeys(false));
        ladder.sort(Comparator.comparingInt(role -> plugin.roles().getInt(role + ".level")));
        String old = plugin.role(target.getUniqueId());
        String next;
        if (in.action().equals("setrank")) next = in.word(2).toLowerCase(Locale.ROOT);
        else {
            int index = ladder.indexOf(old) + (in.action().equals("promote") ? 1 : -1);
            if (index < -1 || index >= ladder.size())
                throw new IllegalArgumentException("rank-limit");
            next = index == -1 ? "none" : ladder.get(index);
        }
        if (!next.equals("none") && !ladder.contains(next))
            throw new IllegalArgumentException("invalid-role");
        if (!(in.sender() instanceof ConsoleCommandSender)) {
            // Internal promotions cannot give the actor's own level or grant capabilities the actor
            // lacks.
            if (target.getUniqueId().equals(in.player().getUniqueId())
                    || target.getPlayer() == null
                    || plugin.rank(target.getPlayer()) >= plugin.rank(in.sender())
                    || plugin.roles().getInt(next + ".level") >= plugin.rank(in.sender())
                    || plugin.roles().getStringList(next + ".actions").stream()
                            .anyMatch(node -> !plugin.allowed(in.sender(), node)))
                throw new IllegalArgumentException("protected");
        }
        plugin.save(in.sender(), "rank", target.getUniqueId(), next, 0, null, null);
    }
}
