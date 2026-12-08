package ir.devwebs.staffgen.storage;

import org.bukkit.configuration.ConfigurationSection;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/** Durable case history and the small in-memory indexes used by login, chat and movement events. */
public final class CaseBook implements AutoCloseable {
    public record Entry(
            UUID id,
            UUID player,
            String actor,
            String kind,
            String reason,
            long created,
            long expires,
            UUID closes) {
        /** Validate record identity, attribution and timestamp bounds. */
        public Entry {
            Objects.requireNonNull(id);
            Objects.requireNonNull(player);
            Objects.requireNonNull(reason);
            if (actor == null
                    || actor.isBlank()
                    || actor.length() > 128
                    || kind == null
                    || kind.isBlank()
                    || kind.length() > 20
                    || reason.length() > 2048) {
                throw new IllegalArgumentException("Invalid case metadata.");
            }
            if (created < 0 || expires < 0 || id.equals(closes)) {
                throw new IllegalArgumentException("Invalid case time or parent.");
            }
        }

        /** Check whether the case has reached its expiration time. */
        public boolean current() {
            return expires == 0 || expires > System.currentTimeMillis();
        }
    }

    private record Key(UUID player, String kind) {}

    /** A report status carries the reviewer and optional note that changed it. */
    public record RequestState(String status, Entry review, String note) {}

    public static final Set<String> REQUEST_KINDS = Set.of("report", "helpop", "appeal");
    private static final Set<String> REQUEST_STATUSES =
            Set.of("open", "progress", "done", "rejected");
    private static final String REQUEST_REVIEW = "request-review";
    private static final Set<String> EXCLUSIVE = Set.of("ban", "mute", "freeze", "duty");
    private static final Set<String> RESETTABLE =
            Set.of("ban", "mute", "warn", "kick", "unban", "unmute", "unwarn");
    private static final Comparator<Entry> ORDER =
            Comparator.comparingLong(Entry::created).thenComparing(Entry::id);
    private final Map<Key, Entry> active = new ConcurrentHashMap<>();
    private final Map<Key, Entry> latest = new ConcurrentHashMap<>();
    private final Map<UUID, Entry> entries = new ConcurrentHashMap<>();
    private final Map<UUID, Entry> closures = new ConcurrentHashMap<>();
    private final Map<UUID, Entry> requestReviews = new ConcurrentHashMap<>();
    private final Map<Key, Entry> accessOverrides = new ConcurrentHashMap<>();
    private final Map<String, Map<UUID, Entry>> ignoreStates = new ConcurrentHashMap<>();
    private final Map<UUID, Long> shardBalances = new ConcurrentHashMap<>();
    private final Map<UUID, Queue<Entry>> subjects = new ConcurrentHashMap<>();
    private final Map<String, Queue<Entry>> actors = new ConcurrentHashMap<>();
    private final NavigableSet<Entry> timeline = new ConcurrentSkipListSet<>(ORDER);
    private final CaseStore store;
    private final AtomicLong lastTimestamp = new AtomicLong();
    private final ExecutorService writer =
            new ThreadPoolExecutor(
                    1,
                    1,
                    0,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(1024),
                    task -> new Thread(task, "StaffGen case writer"));

    /** Open the configured backend and load its case indexes. */
    public static CaseBook open(Path root, ConfigurationSection settings) throws Exception {
        return new CaseBook(StorageSettings.connect(root, settings));
    }

    /** Select the compatibility provider for callers migrating the existing case store. */
    CaseBook(Path directory, SqlCases sql) throws Exception {
        this(sql == null ? new YamlCases(directory) : sql);
    }

    /** Load stored cases before accepting new writes. */
    CaseBook(CaseStore store) throws Exception {
        this.store = store;
        try {
            store.load(this::insertIndex);
            // Providers do not promise read order. Build the active index after all revocations.
            for (Entry entry : timeline) {
                indexShards(entry);
                if (EXCLUSIVE.contains(entry.kind()) && open(entry)) {
                    active.put(new Key(entry.player(), entry.kind()), entry);
                }
            }
        } catch (Exception failure) {
            try {
                store.close();
            } catch (Exception closing) {
                failure.addSuppressed(closing);
            }
            throw failure;
        }
    }

    /** Index a committed case for lookup, ordering and reversal checks. */
    private void insertIndex(Entry entry) {
        Entry previous = entries.putIfAbsent(entry.id(), entry);
        if (previous != null) {
            if (!previous.equals(entry)) throw new IllegalStateException("Conflicting case UUID.");
            return;
        }
        lastTimestamp.accumulateAndGet(entry.created(), Math::max);
        timeline.add(entry);
        subjects.computeIfAbsent(entry.player(), id -> new ConcurrentLinkedQueue<>()).add(entry);
        actors.computeIfAbsent(entry.actor(), id -> new ConcurrentLinkedQueue<>()).add(entry);
        latest.merge(
                new Key(entry.player(), entry.kind()),
                entry,
                (left, right) -> ORDER.compare(left, right) >= 0 ? left : right);
        if (entry.closes() != null) closures.merge(entry.closes(), entry, CaseBook::newer);
        if (entry.kind().equals(REQUEST_REVIEW)) {
            UUID parent = reviewParent(entry);
            if (parent != null) requestReviews.merge(parent, entry, CaseBook::newer);
        }
        if (entry.kind().equals("access-override")) {
            String[] fields = entry.reason().split("\\|", 2);
            if (fields.length == 2 && fields[0].matches("[a-z0-9-]+"))
                accessOverrides.merge(new Key(entry.player(), fields[0]), entry, CaseBook::newer);
        }
        if (entry.kind().equals("ignore-state"))
            ignoreStates
                    .computeIfAbsent(entry.actor(), id -> new ConcurrentHashMap<>())
                    .merge(entry.player(), entry, CaseBook::newer);
    }

    /** Give live writes a stable order even when several commands arrive in one millisecond. */
    public long nextTimestamp() {
        long now = System.currentTimeMillis();
        return lastTimestamp.updateAndGet(previous -> Math.max(now, Math.incrementExact(previous)));
    }

    /** Read a single durable access override without scanning the case history. */
    public boolean hasAccessOverride(UUID player, String node) {
        Entry entry = accessOverrides.get(new Key(player, node));
        return entry != null && entry.reason().endsWith("|true");
    }

    /** List players who still have a grant for this source access node. */
    public List<UUID> accessOverridePlayers(String node) {
        return accessOverrides.keySet().stream()
                .filter(key -> key.kind().equals(node) && hasAccessOverride(key.player(), node))
                .map(Key::player)
                .toList();
    }

    /** Read private message ignores from the durable player preference entries. */
    public Set<UUID> ignoredBy(UUID player) {
        return ignoreStates.getOrDefault(player.toString(), Map.of()).entrySet().stream()
                .filter(row -> row.getValue().reason().equals("true"))
                .map(Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /** Check one ignore without building the whole list. */
    public boolean ignores(UUID sender, UUID target) {
        Entry entry = ignoreStates.getOrDefault(sender.toString(), Map.of()).get(target);
        return entry != null && entry.reason().equals("true");
    }

    /** Check whether the case is unexpired and has no closing record. */
    public boolean open(Entry entry) {
        if (REQUEST_KINDS.contains(entry.kind())) {
            String status = requestState(entry).status();
            return entry.current() && (status.equals("open") || status.equals("progress"));
        }
        return entry.current() && !closures.containsKey(entry.id()) && visibleSanction(entry);
    }

    /** Exclude sanctions that precede an authorized reset while retaining their audit records. */
    public boolean visibleSanction(Entry entry) {
        if (!RESETTABLE.contains(entry.kind())) return true;
        Entry reset = latest.get(new Key(entry.player(), "reset-punishments"));
        return reset == null || ORDER.compare(entry, reset) > 0;
    }

    /** Read a staff member's committed shard balance. */
    public long shards(UUID player) {
        return shardBalances.getOrDefault(player, 0L);
    }

    /** Snapshot the balances used by the shard leaderboard. */
    public Map<UUID, Long> shardBalances() {
        return Map.copyOf(shardBalances);
    }

    /** Apply a ledger adjustment in writer order, leaving balances at or above zero. */
    private void indexShards(Entry entry) {
        if (!Set.of("shards-adjust", "shards-redeem").contains(entry.kind())) return;
        long amount = shardAmount(entry);
        shardBalances.compute(
                entry.player(),
                (id, value) -> Math.max(0, Math.addExact(value == null ? 0 : value, amount)));
    }

    /** Read and bound the signed amount stored with an optional reward label. */
    private long shardAmount(Entry entry) {
        long amount = Long.parseLong(entry.reason().split("\\|", 2)[0]);
        if (amount < -1_000_000_000L || amount > 1_000_000_000L)
            throw new IllegalArgumentException("Invalid shard adjustment.");
        return amount;
    }

    /** Choose the latest committed change independent of provider load order. */
    private static Entry newer(Entry left, Entry right) {
        return ORDER.compare(left, right) >= 0 ? left : right;
    }

    /** Read reviews alongside legacy resolve records to preserve upgraded case history. */
    public RequestState requestState(Entry request) {
        Entry closure = closures.get(request.id());
        Entry review = requestReviews.get(request.id());
        if (review != null && (closure == null || newer(review, closure) == review)) {
            String[] fields = review.reason().split("\\|", 3);
            return new RequestState(fields[1], review, fields[2]);
        }
        return closure == null
                ? new RequestState("open", null, "")
                : new RequestState("done", closure, closure.reason());
    }

    /** Record a review in every storage backend using the existing immutable case format. */
    public static String reviewPayload(UUID request, String status, String note) {
        String payload = request + "|" + status + "|" + note;
        if (!REQUEST_STATUSES.contains(status) || payload.length() > 2048)
            throw new IllegalArgumentException("invalid-text");
        return payload;
    }

    /** Validate the parent case identifier encoded in a request review. */
    private static UUID reviewParent(Entry entry) {
        String[] fields = entry.reason().split("\\|", 3);
        if (fields.length != 3 || !REQUEST_STATUSES.contains(fields[1])) return null;
        try {
            return UUID.fromString(fields[0]);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    /** Read the newest committed entry of this kind for the player. */
    public Optional<Entry> latest(UUID player, String kind) {
        return Optional.ofNullable(latest.get(new Key(player, kind)));
    }

    /** Find the current, unrevoked case for this player and action. */
    public Optional<Entry> active(UUID player, String kind) {
        return Optional.ofNullable(active.get(new Key(player, kind))).filter(this::open);
    }

    /** Return a stable view of the committed ledger. */
    public List<Entry> snapshot() {
        return List.copyOf(timeline);
    }

    /** Read records for a single target without walking the whole server ledger. */
    public List<Entry> forTarget(UUID target) {
        var records = subjects.get(target);
        return records == null ? List.of() : List.copyOf(records);
    }

    /** Count warnings through one committed insertion without counting later queued warnings. */
    public int activeWarningsAt(Entry warning) {
        var records = subjects.get(warning.player());
        if (records == null) return 0;
        int active = 0;
        for (Entry entry : records) {
            Entry reversal = closures.get(entry.id());
            if (entry.kind().equals("warn")
                    && visibleSanction(entry)
                    && (entry.expires() == 0 || entry.expires() > warning.created())
                    && (reversal == null || reversal.created() > warning.created())) active++;
            if (entry.id().equals(warning.id())) return active;
        }
        return 0;
    }

    /** Read moderation decisions made by one actor. */
    public List<Entry> byActor(UUID actor) {
        var records = actors.get(actor.toString());
        return records == null ? List.of() : List.copyOf(records);
    }

    /** Return the newest entry of this kind for every player who ever had one. */
    public List<Entry> latestOfKind(String kind) {
        return latest.entrySet().stream()
                .filter(row -> row.getKey().kind().equals(kind))
                .map(Map.Entry::getValue)
                .toList();
    }

    /** Return the most recent matching cases. */
    public List<Entry> recent(Predicate<Entry> filter) {
        /** Validate the page bounds or fetch its ordered records. */
        return page(filter, 1, 20);
    }

    /** Count ledger entries matching the supplied filter. */
    public long count(Predicate<Entry> filter) {
        return entries.values().stream().filter(filter).count();
    }

    /** Validate the page bounds or fetch its ordered records. */
    public List<Entry> page(Predicate<Entry> filter, int page, int size) {
        if (page < 1 || size < 1) throw new IllegalArgumentException("Invalid page bounds.");
        return timeline.descendingSet().stream()
                .filter(filter)
                .skip((long) (page - 1) * size)
                .limit(size)
                .toList();
    }

    /** Find the committed case that revoked or resolved the given case. */
    public Entry closure(UUID id) {
        return closures.get(id);
    }

    /** Look up the case with the supplied persistent ID. */
    public Entry find(UUID id) {
        return entries.get(id);
    }

    /** Queue the case for ordered validation and durable storage. */
    public CompletableFuture<Void> append(Entry entry) {
        try {
            return CompletableFuture.runAsync(() -> persist(entry), writer);
        } catch (RejectedExecutionException busy) {
            return CompletableFuture.failedFuture(busy);
        }
    }

    /** Validate and commit the write before updating shared indexes. */
    private void persist(Entry entry) {
        Entry existing = entries.get(entry.id());
        if (entry.equals(existing)) return;
        if (existing != null) throw new IllegalStateException("Conflicting case UUID.");
        if (entry.kind().equals("shards-redeem")) {
            long amount = shardAmount(entry);
            if (amount >= 0 || shards(entry.player()) < -amount)
                throw new IllegalStateException("Insufficient staff shards.");
        } else if (entry.kind().equals("shards-adjust")) {
            Math.addExact(shards(entry.player()), shardAmount(entry));
        }
        if (entry.kind().equals(REQUEST_REVIEW)) {
            UUID parent = reviewParent(entry);
            Entry request = parent == null ? null : entries.get(parent);
            if (request == null
                    || !REQUEST_KINDS.contains(request.kind())
                    || !request.player().equals(entry.player()))
                throw new IllegalStateException("The request case is unavailable.");
        }
        if (EXCLUSIVE.contains(entry.kind()) && active(entry.player(), entry.kind()).isPresent()) {
            throw new IllegalStateException("An active case already exists.");
        }
        if (entry.closes() != null) {
            Entry parent = entries.get(entry.closes());
            if (parent == null || !parent.player().equals(entry.player()) || !open(parent)) {
                throw new IllegalStateException("The target case is unavailable.");
            }
        }

        try {
            store.insert(entry);
        } catch (Exception failure) {
            // A connection may drop after a successful commit. Reconcile before reporting failure.
            try {
                if (!entry.equals(store.find(entry.id()))) throw new CompletionException(failure);
            } catch (CompletionException confirmedFailure) {
                throw confirmedFailure;
            } catch (Exception lookup) {
                failure.addSuppressed(lookup);
                throw new CompletionException(failure);
            }
        }
        insertIndex(entry);
        indexShards(entry);
        if (EXCLUSIVE.contains(entry.kind()))
            active.put(new Key(entry.player(), entry.kind()), entry);
    }

    /** Release the resources owned by this component at shutdown. */
    @Override
    public void close() {
        writer.shutdown();
        boolean interrupted = false;
        try {
            while (!writer.isTerminated()) {
                try {
                    writer.awaitTermination(5, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    interrupted = true;
                }
            }
            store.close();
        } catch (Exception failure) {
            throw new IllegalStateException("Could not close case storage.", failure);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
