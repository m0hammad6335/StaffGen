package ir.devwebs.staffgen.storage;

import org.bukkit.configuration.ConfigurationSection;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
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
    private static final Comparator<Entry> ORDER =
            Comparator.comparingLong(Entry::created).thenComparing(Entry::id);
    private final Map<Key, Entry> active = new ConcurrentHashMap<>();
    private final Map<Key, Entry> latest = new ConcurrentHashMap<>();
    private final Map<UUID, Entry> entries = new ConcurrentHashMap<>();
    private final Map<UUID, Entry> closures = new ConcurrentHashMap<>();
    private final Map<UUID, Entry> requestReviews = new ConcurrentHashMap<>();
    private final Map<UUID, Queue<Entry>> subjects = new ConcurrentHashMap<>();
    private final Map<String, Queue<Entry>> actors = new ConcurrentHashMap<>();
    private final NavigableSet<Entry> timeline = new ConcurrentSkipListSet<>(ORDER);
    private final CaseStore store;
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
    }

    /** Check whether the case is unexpired and has no closing record. */
    public boolean open(Entry entry) {
        if (REQUEST_KINDS.contains(entry.kind())) {
            String status = requestState(entry).status();
            return entry.current() && (status.equals("open") || status.equals("progress"));
        }
        return entry.current() && !closures.containsKey(entry.id());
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
