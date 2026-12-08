package ir.devwebs.staffgen.storage;

import org.bukkit.configuration.file.YamlConfiguration;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CompletionException;

/** Run against an empty, disposable data folder. The config selects the actual storage provider. */
public final class StorageContractCheck {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]).toAbsolutePath();
        YamlConfiguration settings = new YamlConfiguration();
        settings.load(root.resolve("config.yml").toFile());
        UUID player = UUID.randomUUID();
        CaseBook.Entry ban =
                new CaseBook.Entry(
                        UUID.randomUUID(),
                        player,
                        "console",
                        "ban",
                        "Unicode «آزمایش»\nwith a newline",
                        123456789,
                        0,
                        null);
        CaseBook.Entry undo =
                new CaseBook.Entry(
                        UUID.randomUUID(),
                        player,
                        "console",
                        "unban",
                        "Reviewed",
                        123456790,
                        0,
                        ban.id());

        try (CaseBook cases = CaseBook.open(root, settings)) {
            cases.append(ban).join();
            cases.append(ban).join();
            require(cases.count(entry -> entry.id().equals(ban.id())) == 1, "Duplicate insertion");
            require(cases.active(player, "ban").orElseThrow().equals(ban), "Active lookup failed");
            CaseBook.Entry conflict =
                    new CaseBook.Entry(ban.id(), player, "other", "ban", "Conflict", 10, 0, null);
            try {
                cases.append(conflict).join();
                throw new AssertionError("Accepted a conflicting ID");
            } catch (CompletionException expected) {
                require(cases.find(ban.id()).equals(ban), "Conflict changed original record");
            }
        }
        try (CaseBook cases = CaseBook.open(root, settings)) {
            require(
                    cases.active(player, "ban").orElseThrow().equals(ban),
                    "Case did not survive restart");
            cases.append(undo).join();
        }
        try (CaseBook cases = CaseBook.open(root, settings)) {
            require(cases.active(player, "ban").isEmpty(), "Revocation did not survive restart");
            require(undo.equals(cases.closure(ban.id())), "Closure link was lost");
            require(
                    cases.page(entry -> entry.player().equals(player), 2, 1)
                            .equals(Arrays.asList(ban)),
                    "Pagination did not preserve case order");
        }
        checkReportReviews(root, settings, player);
        checkStaffState(root, settings);
        checkStateOrder(root, settings);
        System.out.println(settings.getString("storage", "yaml") + " storage checks passed.");
    }

    /** Adjacent changes use their write order even when their UUIDs sort in the opposite order. */
    private static void checkStateOrder(Path root, YamlConfiguration settings) throws Exception {
        UUID player = UUID.randomUUID();
        long last;
        try (CaseBook cases = CaseBook.open(root, settings)) {
            long first = cases.nextTimestamp();
            last = cases.nextTimestamp();
            require(last > first, "Consecutive live state changes received the same time");
            cases.append(
                            new CaseBook.Entry(
                                    UUID.fromString("7fffffff-0000-0000-0000-000000000001"),
                                    player,
                                    "console",
                                    "vanish-state",
                                    "on",
                                    first,
                                    0,
                                    null))
                    .join();
            cases.append(
                            new CaseBook.Entry(
                                    UUID.fromString("00000000-0000-0000-0000-000000000001"),
                                    player,
                                    "console",
                                    "vanish-state",
                                    "off",
                                    last,
                                    0,
                                    null))
                    .join();
        }
        try (CaseBook cases = CaseBook.open(root, settings)) {
            require(
                    cases.latest(player, "vanish-state").orElseThrow().reason().equals("off"),
                    "The last state change was lost on restart");
            require(cases.nextTimestamp() > last, "The clock did not resume after restart");
        }
    }

    /** Verify resets and staff state survive provider restarts without permitting an overspend. */
    private static void checkStaffState(Path root, YamlConfiguration settings) throws Exception {
        UUID subject = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        long start = System.currentTimeMillis();
        try (CaseBook cases = CaseBook.open(root, settings)) {
            cases.append(entry(subject, actor, "warn", "sample", start)).join();
            cases.append(entry(subject, actor, "reset-punishments", "reset", start + 1)).join();
            cases.append(entry(subject, actor, "shards-adjust", "25", start + 2)).join();
            cases.append(entry(subject, actor, "shards-redeem", "-20|small", start + 3)).join();
            cases.append(entry(subject, actor, "access-override", "reports-bug|true", start + 4))
                    .join();
            cases.append(entry(subject, actor, "ignore-state", "true", start + 5)).join();
            require(cases.shards(subject) == 5, "Shards balance did not reflect the redemption");
            try {
                cases.append(entry(subject, actor, "shards-redeem", "-20|small", start + 6)).join();
                throw new AssertionError("Allowed a reward purchase without enough staff shards");
            } catch (CompletionException expected) {
                require(cases.shards(subject) == 5, "Failed redemption changed the balance");
            }
        }
        try (CaseBook cases = CaseBook.open(root, settings)) {
            require(cases.shards(subject) == 5, "Shard balance did not survive restart");
            require(cases.hasAccessOverride(subject, "reports-bug"), "Access grant was lost");
            require(cases.ignores(actor, subject), "Ignore preference was lost");
            var warning =
                    cases.forTarget(subject).stream()
                            .filter(e -> e.kind().equals("warn"))
                            .findFirst()
                            .orElseThrow();
            require(!cases.open(warning), "Reset warning remained active after restart");
        }
    }

    /** Create an isolated ledger entry for one test scenario. */
    private static CaseBook.Entry entry(
            UUID subject, UUID actor, String kind, String reason, long created) {
        return new CaseBook.Entry(
                UUID.randomUUID(), subject, actor.toString(), kind, reason, created, 0, null);
    }

    /** A reopened report keeps all prior decisions across storage restarts. */
    private static void checkReportReviews(Path root, YamlConfiguration settings, UUID player)
            throws Exception {
        UUID reviewer = UUID.randomUUID();
        long start = System.currentTimeMillis();
        var report =
                new CaseBook.Entry(
                        UUID.randomUUID(),
                        player,
                        player.toString(),
                        "report",
                        "Example report",
                        start,
                        0,
                        null);
        var progress = review(report, reviewer, "progress", "Checking | evidence", start + 1);
        var done = review(report, reviewer, "done", "", start + 2);
        var reopen = review(report, reviewer, "open", "New evidence", start + 3);
        try (CaseBook cases = CaseBook.open(root, settings)) {
            cases.append(report).join();
            cases.append(progress).join();
            require(cases.open(report), "In progress reports should remain pending");
            require(
                    cases.requestState(report).note().equals("Checking | evidence"),
                    "Review lost note");
            cases.append(done).join();
            require(!cases.open(report), "Done report should leave pending queue");
        }
        try (CaseBook cases = CaseBook.open(root, settings)) {
            require(
                    cases.requestState(report).status().equals("done"),
                    "Review did not survive restart");
            cases.append(reopen).join();
            require(cases.open(report), "Staff could not reopen a request");
            require(cases.byActor(reviewer).size() == 3, "Review decisions were lost");
        }
    }

    /** Construct one status update with a deterministic order for the check. */
    private static CaseBook.Entry review(
            CaseBook.Entry report, UUID reviewer, String status, String note, long at) {
        return new CaseBook.Entry(
                UUID.randomUUID(),
                report.player(),
                reviewer.toString(),
                "request-review",
                CaseBook.reviewPayload(report.id(), status, note),
                at,
                0,
                null);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
