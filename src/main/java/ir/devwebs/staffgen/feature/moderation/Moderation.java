package ir.devwebs.staffgen.feature.moderation;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.command.CommandInput;
import ir.devwebs.staffgen.integration.StaffRegionProvider;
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
    private static final Set<String> STAFF_RECORDS = Set.of("staffwarn", "star");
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
    private final Map<UUID, Integer> pendingAppeals = new HashMap<>();
    private final Set<UUID> reviewingAppeals = new HashSet<>();

    /** Bind moderation decisions to the shared permission gate and case ledger. */
    public Moderation(StaffGen plugin, CaseBook book) {
        this.plugin = plugin;
        this.book = book;
        this.presets = new PresetPolicy(plugin);
    }

    /** Dispatch case listings, sanctions, requests and rank operations. */
    public void execute(CommandInput in) {
        if (Set.of("freeze", "unfreeze").contains(in.action())
                && in.words().length > 1
                && Set.of("all", "world", "region")
                        .contains(in.words()[1].toLowerCase(Locale.ROOT))) {
            bulkFreeze(in);
            return;
        }
        switch (in.action()) {
            case "bans", "mutes" -> {
                String kind = in.action().substring(0, in.action().length() - 1);
                list(in, entry -> entry.kind().equals(kind) && book.open(entry), 1);
            }
            case "requests" ->
                    list(
                            in,
                            entry ->
                                    REQUESTS.contains(entry.kind())
                                            && book.open(entry)
                                            && mayReview(in.sender(), entry),
                            1);
            case "appeals" -> appeals(in);
            case "unwarn", "undo", "unstar", "unstaffwarn" -> revoke(in);
            case "delnote", "resolve" -> close(in, book.find(in.id(1)), in.text(2));
            case "appeal", "helpop", "report" -> request(in);
            default -> target(in, plugin.target(in.sender(), in.word(1)));
        }
    }

    /** Apply the same checked freeze action to a world, region or server-wide selection. */
    private void bulkFreeze(CommandInput in) {
        if (!plugin.allowed(in.sender(), "freeze.bulk"))
            throw new IllegalArgumentException("denied");
        String scope = in.word(1).toLowerCase(Locale.ROOT);
        String location = scope.equals("all") ? "" : in.word(2);
        StaffRegionProvider region =
                scope.equals("region")
                        ? Bukkit.getServicesManager().load(StaffRegionProvider.class)
                        : null;
        if (scope.equals("region") && region == null)
            throw new IllegalArgumentException("integration-unavailable");
        for (Player target : Bukkit.getOnlinePlayers()) {
            if (plugin.allowed(target, "freeze")
                    || in.sender() instanceof Player viewer && !viewer.canSee(target)) continue;
            boolean included =
                    switch (scope) {
                        case "world" -> target.getWorld().getName().equalsIgnoreCase(location);
                        case "region" -> region.contains(target, location);
                        default -> true;
                    };
            boolean frozen = book.active(target.getUniqueId(), "freeze").isPresent();
            if (included && frozen != in.action().equals("freeze")) {
                try {
                    plugin.protect(in.sender(), target);
                    target(
                            new CommandInput(
                                    in.sender(),
                                    in.action(),
                                    new String[] {in.action(), target.getName()}),
                            target);
                } catch (IllegalArgumentException rejected) {
                    // A bulk operation skips protected targets, as the direct operation would.
                }
            }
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
                    close(
                            in,
                            book.active(id, action.substring(2)).orElse(null),
                            reasonOrDefault(in, 2));
            case "unfreeze" -> close(in, book.active(id, "freeze").orElse(null), freezeReason(in));
            case "record" -> staffRecord(in, target);
            case "history" ->
                    list(
                            in,
                            e ->
                                    e.player().equals(id)
                                            && book.visibleSanction(e)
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
            case "note" -> note(in, target);
            case "star", "staffwarn" -> {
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

    /** List, tag, add or delete a target's notes through the original player-first action. */
    private void note(CommandInput input, OfflinePlayer target) {
        UUID id = target.getUniqueId();
        if (input.words().length == 2) {
            list(input, e -> e.player().equals(id) && e.kind().equals("note") && book.open(e), 2);
            return;
        }
        String verb = input.word(2);
        if (Set.of("del", "delete", "remove").contains(verb)) {
            if (!plugin.allowed(input.sender(), "delnote"))
                throw new IllegalArgumentException("denied");
            CaseBook.Entry row = book.find(input.id(3));
            if (row == null || !row.player().equals(id))
                throw new IllegalArgumentException("no-case");
            close(
                    new CommandInput(input.sender(), "delnote", input.words()),
                    row,
                    reasonOrDefault(input, 4));
            return;
        }
        plugin.protect(input.sender(), target);
        var tags = plugin.config().getConfigurationSection("warden-policy.notes.tags");
        boolean hasTag = tags != null && tags.isString(verb);
        String tag =
                hasTag
                        ? verb
                        : plugin.config().getString("warden-policy.notes.default-tag", "info");
        String text = SanctionInput.validate("[" + tag + "] " + input.text(hasTag ? 3 : 2));
        plugin.save(input.sender(), "note", id, text, 0, null, null);
    }

    /** Support both a precise case ID and the original player-first undo workflow. */
    private void revoke(CommandInput input) {
        String selection = input.word(1);
        UUID caseId = uuid(selection);
        if (caseId != null) {
            close(input, book.find(caseId), reasonOrDefault(input, 2));
            return;
        }
        OfflinePlayer target = plugin.target(input.sender(), selection);
        int reasonAt = 2;
        String kind =
                switch (input.action()) {
                    case "unwarn" -> "warn";
                    case "unstaffwarn" -> "staffwarn";
                    case "unstar" -> "star";
                    default -> "";
                };
        if (kind.isEmpty()
                && input.words().length > reasonAt
                && Set.of("ban", "mute", "warn").contains(input.words()[reasonAt]))
            kind = input.words()[reasonAt++];
        String chosenKind = kind;
        var matches =
                book.forTarget(target.getUniqueId()).stream()
                        .filter(
                                row ->
                                        chosenKind.isEmpty()
                                                ? Set.of("ban", "mute", "warn").contains(row.kind())
                                                : row.kind().equals(chosenKind))
                        .filter(book::visibleSanction)
                        .sorted(
                                Comparator.comparingLong(CaseBook.Entry::created)
                                        .thenComparing(CaseBook.Entry::id))
                        .toList();
        CaseBook.Entry row = null;
        if (!kind.isEmpty() && input.words().length > reasonAt) {
            String next = input.words()[reasonAt];
            UUID explicit = uuid(next);
            if (explicit != null) {
                row =
                        matches.stream()
                                .filter(value -> value.id().equals(explicit))
                                .findFirst()
                                .orElse(null);
                reasonAt++;
                if (row == null) throw new IllegalArgumentException("no-case");
            } else if (next.matches("[0-9]{1,8}")) {
                int ordinal = Integer.parseInt(next);
                if (ordinal < 1 || ordinal > matches.size())
                    throw new IllegalArgumentException("no-case");
                row = matches.get(ordinal - 1);
                reasonAt++;
            }
        }
        if (row == null) {
            for (int i = matches.size() - 1; i >= 0; i--) {
                if (book.open(matches.get(i))) {
                    row = matches.get(i);
                    break;
                }
            }
        }
        close(input, row, reasonOrDefault(input, reasonAt));
    }

    /** Treat only a valid UUID as a direct case selection. */
    private static UUID uuid(String text) {
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException notUuid) {
            return null;
        }
    }

    /** Use the installed undo reason when the operator omits a custom explanation. */
    private String reasonOrDefault(CommandInput input, int index) {
        return input.words().length > index
                ? input.text(index)
                : plugin.config().getString("warden-policy.undo.default-reason", "Undone");
    }

    /** Reset a target's effective punishments with a durable audit checkpoint. */
    public void resetPunishments(Player viewer, OfflinePlayer target, Runnable success) {
        if (!plugin.allowed(viewer, "reset")) throw new IllegalArgumentException("denied");
        plugin.protect(viewer, target);
        plugin.save(
                viewer,
                "reset-punishments",
                target.getUniqueId(),
                "Reset sanctions",
                0,
                null,
                success);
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
        if (action.equals("appeal")) {
            CaseBook.Entry sanction =
                    currentAppealable(target)
                            .orElseThrow(() -> new IllegalArgumentException("appeal-nothing"));
            reason = "[case:" + sanction.id() + "] " + reason;
            SanctionInput.validate(reason);
        }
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
        boolean appeal = action.equals("appeal");
        long now = System.currentTimeMillis();
        long interval = plugin.config().getLong("request-cooldown-seconds") * 1000L;
        UUID reporterId = reporter.getUniqueId();
        Map<String, Long> cooldowns =
                lastRequest.computeIfAbsent(reporterId, key -> new HashMap<>());
        if (now - cooldowns.getOrDefault(action, 0L) < interval)
            throw new IllegalArgumentException("request-cooldown");
        Map<UUID, Integer> pending = report ? pendingReports : pendingAppeals;
        if (report || appeal) {
            int cap =
                    plugin.config()
                            .getInt(report ? "reports-per-day" : "warden-policy.appeals-per-day");
            long today =
                    java.time.LocalDate.now(java.time.ZoneOffset.UTC)
                            .atStartOfDay(java.time.ZoneOffset.UTC)
                            .toInstant()
                            .toEpochMilli();
            long count =
                    book.byActor(reporterId).stream()
                            .filter(
                                    entry ->
                                            entry.kind().equals(action)
                                                    && entry.created() >= today
                                                    && (!report || book.open(entry)))
                            .count();
            if (cap > 0 && count + pending.getOrDefault(reporterId, 0) >= cap)
                throw new IllegalArgumentException(report ? "report-limit" : "appeal-limit");
            pending.merge(reporterId, 1, Integer::sum);
        }
        cooldowns.put(action, now);
        // Keep only recent request senders in memory and leave daily totals in the ledger.
        if (lastRequest.size() > 8192) lastRequest.remove(lastRequest.keySet().iterator().next());
        Location origin = report ? reporter.getLocation() : null;
        plugin.saveCase(
                reporter,
                action,
                target,
                reason,
                0,
                null,
                committed -> {
                    if (report || appeal) releaseRequest(pending, reporterId);
                    if (report && origin != null) reportLocation(committed, origin);
                    for (Player staff : Bukkit.getOnlinePlayers())
                        if (canReadRequest(staff, action, reason))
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
                    if (report || appeal) releaseRequest(pending, reporterId);
                });
    }

    /** Retain the report origin for authorized staff who need to inspect the location. */
    private void reportLocation(CaseBook.Entry report, Location location) {
        if (location.getWorld() == null) return;
        String reason =
                String.join(
                        "|",
                        report.id().toString(),
                        location.getWorld().getUID().toString(),
                        Double.toString(location.getX()),
                        Double.toString(location.getY()),
                        Double.toString(location.getZ()));
        book.append(
                new CaseBook.Entry(
                        UUID.randomUUID(),
                        report.player(),
                        report.actor(),
                        "request-location",
                        reason,
                        report.created(),
                        0,
                        null));
    }

    /** Release the pending report reservation once its write completes. */
    private void releaseRequest(Map<UUID, Integer> pending, UUID reporter) {
        pending.computeIfPresent(reporter, (id, count) -> count == 1 ? null : count - 1);
    }

    /** Keep sensitive report categories and appeals behind their original separate gates. */
    public boolean mayReview(CommandSender sender, CaseBook.Entry entry) {
        return canReadRequest(sender, entry.kind(), entry.reason());
    }

    /** Revoke the exact case represented by a history icon, never a later replacement. */
    public void revokeFromHistory(Player viewer, UUID id, String action) {
        if (!Set.of("unban", "unmute", "unwarn").contains(action)
                || !plugin.allowed(viewer, action)) throw new IllegalArgumentException("denied");
        close(new CommandInput(viewer, action, new String[] {action}), book.find(id), "menu");
    }

    /** Recheck category access for notifications, staff lists and resolution. */
    private boolean canReadRequest(CommandSender sender, String kind, String reason) {
        if (kind.equals("appeal")) return plugin.allowed(sender, "appeals");
        if (!plugin.allowed(sender, "requests")) return false;
        if (!kind.equals("report") || !reason.startsWith("[")) return true;
        var type = reason.substring(1).split("[/\\]]", 2)[0];
        return !Set.of("store", "bug", "staff").contains(type)
                || plugin.allowed(sender, "reports." + type);
    }

    /** Validate the sanction, write its case and apply the result after commit. */
    private void punish(CommandInput in, OfflinePlayer target) {
        punish(in, target, "");
    }

    /** Feed a selected preset through the same parser and permission checks as typed sanctions. */
    public void applyPreset(
            Player viewer,
            OfflinePlayer target,
            String kind,
            String preset,
            String mode,
            String reason,
            String evidence) {
        if (!Set.of("ban", "mute", "warn", "kick").contains(kind) || !plugin.allowed(viewer, kind))
            throw new IllegalArgumentException("denied");
        String name = target.getName();
        if (name == null || !plugin.target(viewer, name).getUniqueId().equals(target.getUniqueId()))
            throw new IllegalArgumentException("unknown-player");
        String[] args =
                reason.isEmpty()
                        ? new String[] {kind, name, "@" + preset, mode}
                        : new String[] {kind, name, "@" + preset, mode, reason};
        if (!evidence.isEmpty() && SanctionInput.validate(evidence).length() > 2000)
            throw new IllegalArgumentException("invalid-text");
        punish(new CommandInput(viewer, kind, args), target, evidence);
    }

    /** Process and persist one command or GUI sanction. */
    private void punish(CommandInput in, OfflinePlayer target, String evidence) {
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
        String mode = plugin.config().getString("punishments.default-mode", "silent");
        long duration = 0;
        String reason;
        if (!presetAction) {
            reason = freezeReason(in);
        } else {
            SanctionInput args = SanctionInput.read(in, mode);
            mode = args.mode();
            var preset = presets.resolve(action, args.selector());
            String custom = args.reason();
            if (preset == null && args.allowsCustomText(action)) {
                var catalog = presets.list(action);
                preset = catalog == null ? null : catalog.getConfigurationSection("custom");
                custom = (args.selector() + " " + args.reason()).stripTrailing();
            }
            if (preset == null) {
                if (timed) duration = CommandInput.duration(args.selector());
                reason = SanctionInput.validate(custom);
            } else {
                if (!presets.allowed(in.sender(), preset))
                    throw new IllegalArgumentException("denied");
                reason = presets.reason(preset, custom);
                duration =
                        presets.duration(
                                action,
                                preset,
                                presets.repeats(target.getUniqueId(), action, preset, reason));
            }
        }
        long expires;
        try {
            expires =
                    action.equals("kick")
                            ? System.currentTimeMillis()
                            : duration == 0
                                    ? 0
                                    : Math.addExact(System.currentTimeMillis(), duration);
        } catch (ArithmeticException invalid) {
            throw new IllegalArgumentException("invalid-duration");
        }
        String visibility = mode;
        plugin.saveCase(
                in.sender(),
                action,
                target.getUniqueId(),
                reason,
                expires,
                null,
                committed -> {
                    if (!evidence.isEmpty())
                        plugin.save(
                                in.sender(),
                                "evidence",
                                target.getUniqueId(),
                                committed.id() + "|" + evidence,
                                0,
                                null,
                                null);
                    Player online = target.getPlayer();
                    if (online != null && action.equals("freeze")) plugin.showFreeze(online);
                    if (presetAction)
                        plugin.sanctionDisplay()
                                .announce(
                                        in.sender(),
                                        target,
                                        committed,
                                        visibility,
                                        Math.max(1, book.activeWarningsAt(committed)));
                    if (action.equals("warn")) applyWarningStep(committed, target);
                },
                () -> {});
    }

    /** Dispatch the configured escalation for the active warning count at commit time. */
    private void applyWarningStep(CaseBook.Entry warning, OfflinePlayer target) {
        int count = book.activeWarningsAt(warning);
        String path = "warden-policy.warn-actions." + count;
        String kind = plugin.config().getString(path + ".kind", "");
        String preset = plugin.config().getString(path + ".preset", "");
        String name = target.getName();
        if (!Set.of("ban", "mute").contains(kind)
                || name == null
                || !preset.matches("[a-zA-Z0-9_-]+")
                || book.active(target.getUniqueId(), kind).isPresent()) return;
        plugin.execute(Bukkit.getConsoleSender(), kind, name, "@" + preset, "silent");
    }

    /** Use the configured freeze reason when staff supply only a player name. */
    private String freezeReason(CommandInput in) {
        if (in.words().length > 2) return in.text(2);
        return plugin.config().getString("warden-tools.freeze.default-reason", "Staff check");
    }

    /** Validate and persist a reversal or request resolution. */
    private void close(CommandInput in, CaseBook.Entry original, String reason) {
        if (original == null || !book.open(original)) throw new IllegalArgumentException("no-case");
        if (REQUESTS.contains(original.kind()) && !mayReview(in.sender(), original))
            throw new IllegalArgumentException("denied");
        if (original.kind().equals("appeal") && in.action().equals("resolve")) {
            resolveAppeal(in.sender(), original, true, reason);
            return;
        }
        String closing =
                REQUESTS.contains(original.kind()) ? "resolve" : REVERSALS.get(original.kind());
        if (closing == null
                || !(in.action().equals(closing)
                        || in.action().equals("undo") && !closing.equals("resolve")))
            throw new IllegalArgumentException("no-case");
        if (!plugin.allowed(in.sender(), closing)) throw new IllegalArgumentException("denied");
        if (in.action().equals("undo")
                && in.sender() instanceof Player reviewer
                && !original.actor().equals(reviewer.getUniqueId().toString())) {
            String others = plugin.config().getString("warden-policy.undo.others-rank", "sr-mod");
            if (!others.isBlank() && !plugin.hasSourceRank(in.sender(), others))
                throw new IllegalArgumentException("denied");
        }
        if (in.sender() instanceof Player viewer) {
            Player online = Bukkit.getPlayer(original.player());
            if (online != null && !viewer.canSee(online))
                throw new IllegalArgumentException("unknown-player");
        }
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
                    if (Set.of("unban", "unmute", "unwarn").contains(closing))
                        plugin.sanctionDisplay()
                                .reversed(
                                        in.sender(),
                                        Bukkit.getOfflinePlayer(original.player()),
                                        original,
                                        closing,
                                        reason);
                    if (closing.equals("resolve")) {
                        plugin.shards().reviewed(in.sender(), original);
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

    /** List open appeals or accept and deny the specified attached sanction appeal. */
    private void appeals(CommandInput in) {
        if (in.words().length >= 2 && Set.of("accept", "deny").contains(in.words()[1])) {
            CaseBook.Entry request = book.find(in.id(2));
            String note = in.words().length > 3 ? in.text(3) : "";
            resolveAppeal(in.sender(), request, in.words()[1].equals("accept"), note);
        } else {
            list(in, e -> e.kind().equals("appeal") && book.open(e), 1);
        }
    }

    /** Choose the original appeal subject, prioritizing an active mute over a warning. */
    private Optional<CaseBook.Entry> currentAppealable(UUID player) {
        return book.active(player, "mute")
                .or(
                        () ->
                                book.forTarget(player).stream()
                                        .filter(e -> e.kind().equals("warn") && book.open(e))
                                        .max(Comparator.comparingLong(CaseBook.Entry::created)));
    }

    /** Verify the attached sanction and revoke it before accepting the appeal. */
    private void resolveAppeal(
            CommandSender sender, CaseBook.Entry request, boolean accept, String note) {
        if (!plugin.allowed(sender, "appeals")) throw new IllegalArgumentException("denied");
        if (request == null || !request.kind().equals("appeal") || !book.open(request))
            throw new IllegalArgumentException("no-case");
        CaseBook.reviewPayload(request.id(), accept ? "done" : "rejected", note);
        CaseBook.Entry sanction = accept ? appealedCase(request) : null;
        if (sanction != null && book.open(sanction)) {
            String reversal = REVERSALS.get(sanction.kind());
            if (reversal == null || !plugin.allowed(sender, reversal))
                throw new IllegalArgumentException("denied");
            plugin.protect(sender, Bukkit.getOfflinePlayer(request.player()));
            if (!reviewingAppeals.add(request.id())) throw new IllegalArgumentException("no-case");
            plugin.save(
                    sender,
                    reversal,
                    request.player(),
                    "Appeal " + request.id(),
                    0,
                    sanction.id(),
                    () -> finishAppeal(sender, request, true, note),
                    () -> reviewingAppeals.remove(request.id()));
        } else {
            if (!reviewingAppeals.add(request.id())) throw new IllegalArgumentException("no-case");
            finishAppeal(sender, request, accept, note);
        }
    }

    /** Resolve imported appeals without allowing a new appeal to revoke an unrelated later case. */
    private CaseBook.Entry appealedCase(CaseBook.Entry request) {
        String text = request.reason();
        if (!text.startsWith("[case:")) {
            // Older appeals have no link. Only consider sanctions that were active on submission.
            return book.forTarget(request.player()).stream()
                    .filter(
                            entry ->
                                    entry.created() <= request.created()
                                            && (entry.expires() == 0
                                                    || entry.expires() > request.created())
                                            && Set.of("mute", "warn").contains(entry.kind())
                                            && book.open(entry))
                    .max(
                            Comparator.<CaseBook.Entry, Boolean>comparing(
                                            entry -> entry.kind().equals("mute"))
                                    .thenComparingLong(CaseBook.Entry::created))
                    .orElse(null);
        }
        int end = text.indexOf(']');
        if (end < 0) return null;
        try {
            CaseBook.Entry sanction = book.find(UUID.fromString(text.substring(6, end)));
            return sanction != null
                            && sanction.player().equals(request.player())
                            && Set.of("mute", "warn").contains(sanction.kind())
                    ? sanction
                    : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    /** Store and notify the appeal decision using the common request status format. */
    private void finishAppeal(
            CommandSender sender, CaseBook.Entry request, boolean accept, String note) {
        String status = accept ? "done" : "rejected";
        String payload = CaseBook.reviewPayload(request.id(), status, note);
        plugin.save(
                sender,
                "request-review",
                request.player(),
                payload,
                0,
                null,
                () -> {
                    reviewingAppeals.remove(request.id());
                    if (accept) plugin.shards().reviewed(sender, request);
                    Player player = Bukkit.getPlayer(request.player());
                    if (player != null)
                        plugin.tell(
                                player,
                                plugin.tr(
                                        accept ? "appeal-accepted" : "appeal-denied",
                                        "id",
                                        request.id().toString()));
                },
                () -> reviewingAppeals.remove(request.id()));
    }

    /**
     * Show active warnings and stars without mixing rank, duty, or reversal events into the list.
     */
    private void staffRecord(CommandInput in, OfflinePlayer target) {
        int page = in.page(2);
        plugin.tell(
                in.sender(),
                plugin.tr("staff-record-heading", "player", name(target.getUniqueId())));
        for (CaseBook.Entry entry :
                book.page(
                        e ->
                                e.player().equals(target.getUniqueId())
                                        && STAFF_RECORDS.contains(e.kind())
                                        && book.open(e),
                        page,
                        plugin.config().getInt("page-size", 10))) {
            in.sender()
                    .sendMessage(
                            plugin.tr(
                                    "staff-record-" + entry.kind(),
                                    "id",
                                    entry.id().toString(),
                                    "reason",
                                    entry.reason(),
                                    "actor",
                                    actor(entry.actor())));
        }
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
        if (in.action().equals("setrank")) {
            next = in.word(2).toLowerCase(Locale.ROOT);
            if (next.equals("remove")) next = "none";
        } else {
            ladder.removeIf(role -> !plugin.roles().getBoolean(role + ".track", true));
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
                    || plugin.targetRank(target) >= plugin.rank(in.sender())
                    || plugin.roles().getInt(next + ".level") >= plugin.rank(in.sender())
                    || plugin.roles().getStringList(next + ".actions").stream()
                            .anyMatch(node -> !plugin.allowed(in.sender(), node)))
                throw new IllegalArgumentException("protected");
        }
        plugin.save(in.sender(), "rank", target.getUniqueId(), next, 0, null, null);
    }
}
