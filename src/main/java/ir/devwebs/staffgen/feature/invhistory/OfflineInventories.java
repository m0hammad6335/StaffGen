package ir.devwebs.staffgen.feature.invhistory;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.command.CommandInput;
import ir.devwebs.staffgen.feature.invhistory.SnapshotFiles.Snapshot;
import ir.devwebs.staffgen.gui.StaffMenu;
import ir.devwebs.staffgen.integration.EnderChestProvider;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.concurrent.*;

/** Last-logout inspection never opens a player's live save file for writing. */
public final class OfflineInventories implements Listener, AutoCloseable {
    private record Options(boolean enabled, int days, int maxBytes) {}

    private final StaffGen plugin;
    private final SnapshotFiles files;
    private final ThreadPoolExecutor disk =
            new ThreadPoolExecutor(
                    1,
                    1,
                    0L,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(64),
                    r -> {
                        Thread t = new Thread(r, "staffgen-snapshots");
                        t.setDaemon(true);
                        return t;
                    });
    private final BukkitTask cleanup;
    private final BukkitTask periodic;
    private final Map<UUID, byte[]> previousContent = new HashMap<>();
    private final Map<UUID, Long> nextCapture = new HashMap<>();
    private volatile Options options;
    private volatile boolean running = true;

    /** Load last-logout options and start periodic capture and retention timers. */
    public OfflineInventories(StaffGen plugin) {
        this.plugin = plugin;
        files = new SnapshotFiles(plugin.getDataFolder().toPath());
        if (!new File(plugin.getDataFolder(), "snapshots.yml").exists())
            plugin.saveResource("snapshots.yml", false);
        prepareReload().run();
        cleanup =
                Bukkit.getScheduler()
                        .runTaskTimer(
                                plugin,
                                () -> {
                                    int days = plugin.config().getInt("history.retention-days");
                                    int latestDays = options.days();
                                    submit(() -> files.prune(days, latestDays));
                                },
                                20,
                                72000);
        periodic = Bukkit.getScheduler().runTaskTimer(plugin, this::captureOnline, 1200, 1200);
    }

    /** Read and validate snapshot settings before preparing their application. */
    public Runnable prepareReload() {
        YamlConfiguration y = new YamlConfiguration();
        try {
            y.load(new File(plugin.getDataFolder(), "snapshots.yml"));
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid snapshots.yml", e);
        }
        int days = y.getInt("retention-days");
        int kib = y.getInt("max-kib");
        if (!y.isBoolean("enabled") || days < 1 || days > 365 || kib < 16 || kib > 2048)
            throw new IllegalArgumentException(
                    "Check enabled, retention-days (1–365) and max-kib (16–2048) in"
                            + " snapshots.yml.");
        Options replacement = new Options(y.getBoolean("enabled"), days, kib * 1024);
        return () -> {
            options = replacement;
            nextCapture.clear();
        };
    }

    /** Schedule the player's first periodic capture and optionally record their join. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void join(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        nextCapture.put(player.getUniqueId(), System.currentTimeMillis() + captureInterval());
        if (historyEnabled() && plugin.config().getBoolean("history.on-join"))
            record(player, "join");
    }

    /** Record the final inventory and release the cached comparison data. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void quit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        try {
            if (options.enabled()
                    || historyEnabled() && plugin.config().getBoolean("history.on-quit"))
                record(player, "quit");
        } finally {
            previousContent.remove(player.getUniqueId());
            nextCapture.remove(player.getUniqueId());
        }
    }

    /** Visit players whose own capture interval has elapsed. */
    private void captureOnline() {
        long interval = captureInterval();
        if (!historyEnabled() || interval == 0) return;
        long now = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID id = player.getUniqueId();
            if (now < nextCapture.getOrDefault(id, 0L)) continue;
            nextCapture.put(id, now + interval);
            record(player, "auto");
        }
    }

    /** Convert the configured minute interval to the timestamp unit. */
    private long captureInterval() {
        return TimeUnit.MINUTES.toMillis(plugin.config().getInt("history.interval-minutes"));
    }

    /** Check whether the timeline accepts captures and inspections. */
    private boolean historyEnabled() {
        return plugin.config().getBoolean("history.enabled");
    }

    /** Serialize Bukkit items on the game thread and enqueue the immutable snapshot bytes. */
    private void record(Player player, String kind) {
        var data = new YamlConfiguration();
        capture(data, "inventory", player.getInventory());
        Inventory ender = EnderChestProvider.resolve(player);
        capture(data, "ender", ender);
        data.set("ender-size", ender.getSize());
        byte[] digest;
        try {
            digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(data.saveToString().getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }

        UUID owner = player.getUniqueId();
        if (kind.equals("auto")
                && plugin.config().getBoolean("history.skip-unchanged")
                && Arrays.equals(digest, previousContent.get(owner))) return;

        Instant now = Instant.now();
        data.set("rank", plugin.rank(player));
        data.set("protected", player.hasPermission("staffgen.protected"));
        data.set("captured", now.toString());
        byte[] bytes = data.saveToString().getBytes(StandardCharsets.UTF_8);
        boolean latest = kind.equals("quit") && options.enabled();
        boolean archive =
                historyEnabled()
                        && (!kind.equals("quit") || plugin.config().getBoolean("history.on-quit"));
        int cap = plugin.config().getInt("history.max-per-player");
        int latestMax = options.maxBytes();
        int maxBytes = plugin.config().getInt("history.max-kib") * 1024;
        if (submit(
                () -> {
                    if (latest) {
                        if (bytes.length <= latestMax)
                            SnapshotFiles.write(files.file(owner), bytes);
                        else Files.deleteIfExists(files.file(owner));
                    }
                    if (archive && bytes.length <= maxBytes)
                        files.archive(owner, now, kind, bytes, cap);
                })) previousContent.put(owner, digest);
        else plugin.getLogger().warning("Inventory capture queue is full.");
    }

    /** Validate the command arguments and open the player's timeline. */
    public void history(CommandInput input) {
        Player viewer = input.player();
        OfflinePlayer target = plugin.target(viewer, input.word(1));
        LocalDate day = null;
        if (input.words().length > 2) {
            try {
                day = LocalDate.parse(input.word(2));
            } catch (DateTimeParseException invalid) {
                throw new IllegalArgumentException("history-invalid-date");
            }
        }
        if (day == null) showDays(viewer, target, 1);
        else showHistory(viewer, target, day, input.page(3));
    }

    /** Group snapshot timestamps by UTC day before building the first menu. */
    private void showDays(Player viewer, OfflinePlayer target, int page) {
        if (!canReview(viewer, target)) throw new IllegalArgumentException("denied");
        int retention = plugin.config().getInt("history.retention-days");
        int cap = plugin.config().getInt("history.max-per-player");
        if (!submit(
                () -> {
                    Instant cutoff = Instant.now().minusSeconds(86400L * retention);
                    Map<LocalDate, Integer> dates = new LinkedHashMap<>();
                    files.list(target.getUniqueId()).stream()
                            .limit(cap)
                            .filter(snapshot -> snapshot.time().isAfter(cutoff))
                            .forEach(
                                    snapshot ->
                                            dates.merge(
                                                    snapshot.time()
                                                            .atOffset(ZoneOffset.UTC)
                                                            .toLocalDate(),
                                                    1,
                                                    Integer::sum));
                    var rows = dates.entrySet().stream().skip(45L * (page - 1)).limit(46).toList();
                    onServer(() -> openDays(viewer, target, page, rows));
                })) throw new IllegalArgumentException("history-busy");
    }

    /** Show the available dates before the per-day timeline. */
    private void openDays(
            Player viewer,
            OfflinePlayer target,
            int page,
            List<Map.Entry<LocalDate, Integer>> rows) {
        if (!canReview(viewer, target)) return;
        if (rows.isEmpty()) {
            plugin.tell(viewer, plugin.tr("history-empty"));
            return;
        }
        var view =
                new StaffMenu.View(54, text("days", target, ""), () -> canReview(viewer, target));
        for (int slot = 0; slot < Math.min(rows.size(), 45); slot++) {
            var day = rows.get(slot);
            view.button(
                    slot,
                    option("day-icon", "BOOK"),
                    plugin.tr(
                            "history-day",
                            "date",
                            day.getKey().toString(),
                            "count",
                            day.getValue().toString()),
                    "invhistory",
                    () -> showHistory(viewer, target, day.getKey(), 1));
        }
        if (page > 1)
            view.button(
                    45,
                    "ARROW",
                    option("previous", "Previous page"),
                    "invhistory",
                    () -> showDays(viewer, target, page - 1));
        if (rows.size() > 45)
            view.button(
                    53,
                    "ARROW",
                    option("next", "Next page"),
                    "invhistory",
                    () -> showDays(viewer, target, page + 1));
        view.open(viewer);
    }

    /** Read one page of snapshot descriptors without deserializing items on the disk worker. */
    private void showHistory(Player viewer, OfflinePlayer target, LocalDate day, int page) {
        if (!canReview(viewer, target)) throw new IllegalArgumentException("denied");
        int days = plugin.config().getInt("history.retention-days");
        int cap = plugin.config().getInt("history.max-per-player");
        if (!submit(
                () -> {
                    var snapshots =
                            files.list(target.getUniqueId()).stream()
                                    .limit(cap)
                                    .filter(
                                            file ->
                                                    file.time()
                                                            .isAfter(
                                                                    Instant.now()
                                                                            .minusSeconds(
                                                                                    86400L * days)))
                                    .filter(
                                            file ->
                                                    day == null
                                                            || file.time()
                                                                    .atOffset(ZoneOffset.UTC)
                                                                    .toLocalDate()
                                                                    .equals(day))
                                    .skip(45L * (page - 1))
                                    .limit(46)
                                    .toList();
                    onServer(() -> openTimeline(viewer, target, day, page, snapshots));
                })) throw new IllegalArgumentException("history-busy");
    }

    /** Open the snapshot browser with configurable labels and permission-checked navigation. */
    private void openTimeline(
            Player viewer, OfflinePlayer target, LocalDate day, int page, List<Snapshot> rows) {
        if (!canReview(viewer, target)) return;
        if (rows.isEmpty()) {
            plugin.tell(viewer, plugin.tr("history-empty"));
            return;
        }
        var view =
                new StaffMenu.View(54, text("list", target, ""), () -> canReview(viewer, target));
        for (int i = 0; i < Math.min(rows.size(), 45); i++) {
            Snapshot snapshot = rows.get(i);
            view.button(
                    i,
                    option("snapshot-icon", "CHEST"),
                    plugin.tr(
                            "history-entry",
                            "time",
                            snapshot.time().toString(),
                            "type",
                            snapshot.kind()),
                    "invhistory",
                    () -> readHistory(viewer, target, snapshot));
        }
        if (page > 1)
            view.button(
                    45,
                    "ARROW",
                    option("previous", "Previous page"),
                    "invhistory",
                    () -> showHistory(viewer, target, day, page - 1));
        if (rows.size() > 45)
            view.button(
                    53,
                    "ARROW",
                    option("next", "Next page"),
                    "invhistory",
                    () -> showHistory(viewer, target, day, page + 1));
        view.button(
                49,
                "BOOK",
                option("back", "Back to dates"),
                "invhistory",
                () -> showDays(viewer, target, 1));
        view.open(viewer);
    }

    /** Fetch a single bounded snapshot and deserialize it on the game thread. */
    private void readHistory(Player viewer, OfflinePlayer target, Snapshot snapshot) {
        int maxBytes = plugin.config().getInt("history.max-kib") * 1024;
        int days = plugin.config().getInt("history.retention-days");
        if (!submit(
                () -> {
                    String yaml =
                            snapshot.time().isAfter(Instant.now().minusSeconds(86400L * days))
                                    ? SnapshotFiles.readLimited(snapshot.file(), maxBytes)
                                    : "";
                    onServer(
                            () -> {
                                if (!canReview(viewer, target)) return;
                                var data = new YamlConfiguration();
                                try {
                                    data.loadFromString(yaml);
                                } catch (Exception invalid) {
                                    plugin.tell(viewer, plugin.tr("history-unreadable"));
                                    return;
                                }
                                if (yaml.isEmpty()) plugin.tell(viewer, plugin.tr("history-empty"));
                                else if (canRead(viewer, target, data, "invhistory")) {
                                    plugin.audit(viewer, "invhistory", target.getUniqueId());
                                    viewSnapshot(viewer, target, data, false, "invhistory");
                                } else plugin.tell(viewer, plugin.tr("protected"));
                            });
                })) throw new IllegalArgumentException("history-busy");
    }

    /** Keep historical inventories read-only and use the recorded ender chest size. */
    private void viewSnapshot(
            Player viewer,
            OfflinePlayer target,
            YamlConfiguration data,
            boolean ender,
            String permission) {
        int size = ender ? enderSize(data) : 54;
        var view =
                new StaffMenu.View(
                        size,
                        text(ender ? "ender" : "inventory", target, data.getString("captured", "")),
                        () -> canRead(viewer, target, data, permission));
        if (ender) {
            for (int slot = 0; slot < size; slot++)
                view.item(slot, data.getItemStack("ender." + slot));
        } else {
            for (int slot = 0; slot < 36; slot++)
                view.item((slot + 27) % 36, data.getItemStack("inventory." + slot));
            for (int slot = 36; slot < 40; slot++)
                view.item(75 - slot, data.getItemStack("inventory." + slot));
            view.item(41, data.getItemStack("inventory.40"));
            if (permission.equals("invhistory"))
                view.button(
                        53,
                        option("ender-icon", "ENDER_CHEST"),
                        option("ender-label", "Ender chest"),
                        "invhistory",
                        () -> viewSnapshot(viewer, target, data, true, permission));
        }
        if (permission.equals("invhistory") && plugin.allowed(viewer, "invhistory.copy")) {
            view.button(
                    size - 5,
                    "LIME_DYE",
                    plugin.tr("history-copy"),
                    "invhistory.copy",
                    () -> confirmCopy(viewer, target, data, ender));
        }
        view.open(viewer);
    }

    /** Require a second click and recheck all snapshot permissions before granting items. */
    private void confirmCopy(
            Player viewer, OfflinePlayer target, YamlConfiguration data, boolean ender) {
        var confirmation =
                new StaffMenu.View(
                        27,
                        plugin.tr("history-copy"),
                        () ->
                                canRead(viewer, target, data, "invhistory")
                                        && plugin.allowed(viewer, "invhistory.copy"));
        confirmation.button(
                11,
                "LIME_DYE",
                plugin.tr("history-copy-confirm"),
                "invhistory.copy",
                () -> copySnapshot(viewer, target, data));
        confirmation.button(
                15,
                "BARRIER",
                plugin.tr("history-back"),
                "invhistory",
                () -> viewSnapshot(viewer, target, data, ender, "invhistory"));
        confirmation.open(viewer);
    }

    /** Copy all saved stacks, including the saved ender chest, after explicit confirmation. */
    private void copySnapshot(Player viewer, OfflinePlayer target, YamlConfiguration data) {
        if (!canRead(viewer, target, data, "invhistory")
                || !plugin.allowed(viewer, "invhistory.copy"))
            throw new IllegalArgumentException("denied");
        int count = 0;
        for (String part : List.of("inventory", "ender")) {
            int limit = part.equals("inventory") ? 41 : enderSize(data);
            for (int i = 0; i < limit; i++) {
                ItemStack stack = data.getItemStack(part + "." + i);
                if (stack == null || stack.getType().isAir()) continue;
                viewer.getInventory()
                        .addItem(stack.clone())
                        .values()
                        .forEach(
                                left ->
                                        viewer.getWorld()
                                                .dropItemNaturally(viewer.getLocation(), left));
                count++;
            }
        }
        plugin.audit(viewer, "invhistory copy", target.getUniqueId());
        plugin.tell(
                viewer,
                plugin.tr(
                        "history-copied",
                        "count",
                        Integer.toString(count),
                        "player",
                        Objects.toString(target.getName(), "-")));
    }

    /** Guard live visibility as well as local staff rank before showing any history metadata. */
    private boolean canReview(Player viewer, OfflinePlayer target) {
        return historyEnabled() && maySee(viewer, target, "invhistory");
    }

    /** Validate session, target visibility and current permissions. */
    private boolean maySee(Player viewer, OfflinePlayer target, String permission) {
        if (!viewer.isOnline() || !plugin.allowed(viewer, permission)) return false;
        Player online = target.getPlayer();
        return online == null
                || viewer.canSee(online)
                        && !online.hasPermission("staffgen.protected")
                        && plugin.rank(viewer) >= plugin.rank(online);
    }

    /** Check both the recorded protection level and the current StaffGen role. */
    private boolean canRead(
            Player viewer, OfflinePlayer target, YamlConfiguration data, String permission) {
        if (!maySee(viewer, target, permission)
                || data.getBoolean("protected", true)
                || plugin.rank(viewer)
                        < Math.max(
                                data.getInt("rank", Integer.MAX_VALUE),
                                plugin.roles()
                                        .getInt(plugin.role(target.getUniqueId()) + ".level")))
            return false;
        if (permission.equals("invhistory")) return historyEnabled();
        return options.enabled() && plugin.allowed(viewer, "invsee.offline") && !target.isOnline();
    }

    /** Use a vanilla chest for legacy data and validate custom row counts. */
    private static int enderSize(YamlConfiguration data) {
        int size = data.getInt("ender-size", 27);
        return size >= 9 && size <= 54 && size % 9 == 0 ? size : 27;
    }

    /** Format a title from the configured inventory history GUI. */
    private String text(String key, OfflinePlayer target, String time) {
        return plugin.format(
                option(key, "{player}"),
                "player",
                Objects.toString(target.getName(), target.getUniqueId().toString()),
                "time",
                time);
    }

    /** Read a single inventory history GUI option. */
    private String option(String key, String fallback) {
        return plugin.config().getString("history-gui." + key, fallback);
    }

    /** Return to the game thread for access checks and Bukkit item parsing. */
    private void onServer(Runnable task) {
        if (running) Bukkit.getScheduler().runTask(plugin, task);
    }

    /** Serialize each occupied inventory slot under its original index. */
    private static void capture(YamlConfiguration data, String key, Inventory inventory) {
        ItemStack[] contents = inventory.getContents();
        for (int slot = 0; slot < Math.min(contents.length, 54); slot++) {
            if (contents[slot] != null) data.set(key + "." + slot, contents[slot]);
        }
    }

    /** Open a read-only inventory view after checking the relevant permissions. */
    public void inspect(Player viewer, OfflinePlayer target, boolean ender) {
        String action = ender ? "endersee" : "invsee";
        if (!options.enabled()
                || !plugin.allowed(viewer, "invsee.offline")
                || !plugin.allowed(viewer, action))
            throw new IllegalArgumentException("Offline inspection is restricted.");
        UUID owner = target.getUniqueId();
        plugin.audit(viewer, action + " offline", owner);
        if (!submit(
                () -> {
                    Path source = files.file(owner);
                    String text =
                            files.fresh(source, options.days())
                                    ? SnapshotFiles.readLimited(source, options.maxBytes())
                                    : "";
                    onServer(
                            () -> {
                                if (!maySee(viewer, target, action)
                                        || !plugin.allowed(viewer, "invsee.offline")) return;
                                if (text.isEmpty() || target.isOnline()) {
                                    plugin.tell(viewer, plugin.tr("history-empty"));
                                    return;
                                }
                                var data = new YamlConfiguration();
                                try {
                                    data.loadFromString(text);
                                } catch (Exception invalid) {
                                    plugin.tell(viewer, plugin.tr("history-unreadable"));
                                    return;
                                }
                                if (!canRead(viewer, target, data, action)) {
                                    plugin.tell(viewer, plugin.tr("protected"));
                                    return;
                                }
                                viewSnapshot(viewer, target, data, ender, action);
                            });
                })) throw new IllegalArgumentException("Snapshot queue is busy.");
    }

    private interface Task {
        /** Perform one snapshot operation on the disk worker. */
        void run() throws IOException;
    }

    /** Queue snapshot disk work and report when the queue is full. */
    private boolean submit(Task task) {
        try {
            disk.execute(
                    () -> {
                        try {
                            task.run();
                        } catch (IOException failure) {
                            plugin.getLogger().warning("Inventory snapshot I/O failed.");
                        }
                    });
            return true;
        } catch (RejectedExecutionException busy) {
            return false;
        }
    }

    /** Release the resources owned by this component at shutdown. */
    @Override
    public void close() {
        running = false;
        cleanup.cancel();
        periodic.cancel();
        disk.shutdown();
        try {
            if (!disk.awaitTermination(10, TimeUnit.SECONDS))
                plugin.getLogger().warning("Snapshots are still flushing.");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
