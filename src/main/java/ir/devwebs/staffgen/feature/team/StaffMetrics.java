package ir.devwebs.staffgen.feature.team;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.storage.CaseBook;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Track staff activity and keep each report review offer associated with its reviewer. */
public final class StaffMetrics implements Listener {
    private final StaffGen plugin;
    private final Map<UUID, Long> lastActivity = new HashMap<>();
    private final Map<UUID, Boolean> afk = new HashMap<>();
    private final Set<UUID> escalatedAfk = new HashSet<>();

    /** Sample player activity on the server thread, storing time through the case writer. */
    public StaffMetrics(StaffGen plugin) {
        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, this::sample, 1200L, 1200L);
    }

    /** Record one minute and alert staff when the configured idle limit is crossed. */
    private void sample() {
        if (!plugin.config().getBoolean("staff-metrics.enabled", true)) return;
        long now = System.currentTimeMillis();
        long warning =
                Duration.ofMinutes(
                                Math.max(1, plugin.config().getInt("staff-metrics.afk-minutes", 8)))
                        .toMillis();
        long limit =
                Duration.ofMinutes(
                                Math.max(
                                        1,
                                        plugin.config()
                                                .getInt("staff-metrics.afk-action-minutes", 10)))
                        .toMillis();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!plugin.isStaff(player)) continue;
            UUID id = player.getUniqueId();
            long since = lastActivity.computeIfAbsent(id, ignored -> now);
            if (now - since >= warning) {
                if (afk.putIfAbsent(id, true) == null) {
                    plugin.tell(player, plugin.tr("staff-afk-self"));
                    for (Player staff : Bukkit.getOnlinePlayers())
                        if (plugin.allowed(staff, "afk.alerts") && staff.canSee(player))
                            plugin.tell(staff, plugin.tr("staff-afk", "player", player.getName()));
                }
                if (now - since >= limit && escalatedAfk.add(id)) {
                    for (String action :
                            plugin.config().getStringList("staff-metrics.afk-commands"))
                        if (!action.isBlank())
                            Bukkit.dispatchCommand(
                                    Bukkit.getConsoleSender(),
                                    action.replace("{player}", player.getName()));
                }
                continue;
            }
            plugin.cases()
                    .append(
                            new CaseBook.Entry(
                                    UUID.randomUUID(),
                                    id,
                                    id.toString(),
                                    "staff-time",
                                    "1",
                                    now,
                                    0,
                                    null));
        }
    }

    /** Refresh the idle clock when a staff member moves. */
    @EventHandler(ignoreCancelled = true)
    public void move(PlayerMoveEvent event) {
        if (event.getTo() != null
                && (event.getFrom().getBlockX() != event.getTo().getBlockX()
                        || event.getFrom().getBlockY() != event.getTo().getBlockY()
                        || event.getFrom().getBlockZ() != event.getTo().getBlockZ()))
            markActive(event.getPlayer());
    }

    /** Treat explicit commands as activity without reading their content. */
    @EventHandler(ignoreCancelled = true)
    public void command(PlayerCommandPreprocessEvent event) {
        markActive(event.getPlayer());
    }

    /** Record time since the most recent movement or command. */
    private void markActive(Player player) {
        if (!plugin.isStaff(player)) return;
        lastActivity.put(player.getUniqueId(), System.currentTimeMillis());
        escalatedAfk.remove(player.getUniqueId());
        if (afk.remove(player.getUniqueId()) != null) {
            for (Player staff : Bukkit.getOnlinePlayers())
                if (plugin.allowed(staff, "afk.alerts") && staff.canSee(player))
                    plugin.tell(staff, plugin.tr("staff-back", "player", player.getName()));
        }
    }

    /** Restore the current review offer when its recipient rejoins. */
    @EventHandler
    public void join(PlayerJoinEvent event) {
        markActive(event.getPlayer());
        Bukkit.getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            Player player = event.getPlayer();
                            if (!player.isOnline()) return;
                            plugin.cases()
                                    .latest(player.getUniqueId(), "rate-offer")
                                    .filter(plugin.cases()::open)
                                    .ifPresent(offer -> plugin.wardenMenus().review(player, offer));
                        },
                        20L);
    }

    /** Keep session-only idle state bounded by the online staff list. */
    @EventHandler
    public void quit(PlayerQuitEvent event) {
        lastActivity.remove(event.getPlayer().getUniqueId());
        afk.remove(event.getPlayer().getUniqueId());
        escalatedAfk.remove(event.getPlayer().getUniqueId());
    }

    /** Offer one rating for the moderator associated with the completed report. */
    public void invite(Player staff, CaseBook.Entry request) {
        if (!request.kind().equals("report")
                || !plugin.config().getBoolean("staff-metrics.reviews", true)) return;
        UUID reporter;
        try {
            reporter = UUID.fromString(request.actor());
        } catch (IllegalArgumentException legacy) {
            return;
        }
        if (reporter.equals(staff.getUniqueId())) return;
        UUID offerId =
                UUID.nameUUIDFromBytes(
                        ("staffgen:rating:" + request.id())
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (plugin.cases().find(offerId) != null) return;
        long created = System.currentTimeMillis();
        CaseBook.Entry offer =
                new CaseBook.Entry(
                        offerId,
                        reporter,
                        staff.getUniqueId().toString(),
                        "rate-offer",
                        request.id().toString(),
                        created,
                        created + Duration.ofDays(7).toMillis(),
                        null);
        plugin.cases()
                .append(offer)
                .whenComplete(
                        (unused, failure) -> {
                            if (failure != null || !plugin.isEnabled()) return;
                            Bukkit.getScheduler()
                                    .runTask(
                                            plugin,
                                            () -> {
                                                Player player = Bukkit.getPlayer(reporter);
                                                if (player != null && plugin.cases().open(offer))
                                                    plugin.wardenMenus().review(player, offer);
                                            });
                        });
    }

    /** Save one rating or skip decision and close its offer in the common ledger. */
    public void rate(Player reporter, CaseBook.Entry offer, int stars, String comment) {
        if (stars < 0
                || stars > 5
                || !offer.player().equals(reporter.getUniqueId())
                || !offer.kind().equals("rate-offer")
                || !plugin.cases().open(offer)
                || comment.length() > 2000) throw new IllegalArgumentException("invalid-input");
        plugin.save(
                reporter,
                stars == 0 ? "rate-skip" : "staff-rating",
                offer.player(),
                offer.actor() + "|" + stars + "|" + comment,
                0,
                offer.id(),
                () -> {
                    if (stars < 1
                            || stars > plugin.config().getInt("staff-metrics.low-review-alert", 2))
                        return;
                    String staff = plugin.cachedActorName(offer.actor());
                    for (Player target : Bukkit.getOnlinePlayers())
                        if (plugin.allowed(target, "review.alerts"))
                            plugin.tell(
                                    target,
                                    plugin.tr(
                                            "staff-rating-alert",
                                            "staff",
                                            staff,
                                            "stars",
                                            Integer.toString(stars),
                                            "comment",
                                            comment));
                });
    }

    /** Resolve the reviewer associated with a persisted offer. */
    public OfflinePlayer reviewer(CaseBook.Entry offer) {
        return Bukkit.getOfflinePlayer(UUID.fromString(offer.actor()));
    }
}
