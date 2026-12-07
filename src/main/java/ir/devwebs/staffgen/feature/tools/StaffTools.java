package ir.devwebs.staffgen.feature.tools;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.command.CommandInput;
import ir.devwebs.staffgen.compat.ServerPresentation;
import ir.devwebs.staffgen.gui.StaffMenu;
import ir.devwebs.staffgen.integration.EnderChestProvider;
import ir.devwebs.staffgen.storage.CaseBook;

import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.*;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/**
 * World-facing actions are handled on the server thread; event checks only query the in-memory
 * ledger.
 */
public final class StaffTools implements Listener, AutoCloseable {
    public static final Set<String> COMMANDS =
            Set.of(
                    "duty",
                    "vanish",
                    "tp",
                    "tphere",
                    "rtp",
                    "inspect",
                    "invsee",
                    "endersee",
                    "stafflist");
    private final StaffGen plugin;
    private final CaseBook book;
    private final Set<UUID> hidden = new HashSet<>();

    /** Use the committed case ledger to enforce freeze and duty restrictions. */
    public StaffTools(StaffGen plugin, CaseBook book) {
        this.plugin = plugin;
        this.book = book;
    }

    /** Dispatch inventory inspection, staff duty, vanish and movement commands. */
    public void execute(CommandInput in) {
        if (in.action().equals("stafflist")) {
            var names =
                    Bukkit.getOnlinePlayers().stream()
                            .filter(
                                    p ->
                                            plugin.allowed(p, "staffchat")
                                                    && (!(in.sender() instanceof Player viewer)
                                                            || viewer.canSee(p)))
                            .map(Player::getName)
                            .sorted()
                            .toList();
            plugin.tell(
                    in.sender(), names.isEmpty() ? plugin.tr("empty") : String.join(", ", names));
            return;
        }
        Player viewer = in.player();
        switch (in.action()) {
            case "duty" -> {
                var prior = book.active(viewer.getUniqueId(), "duty");
                plugin.save(
                        viewer,
                        prior.isPresent() ? "offduty" : "duty",
                        viewer.getUniqueId(),
                        "Duty status",
                        0,
                        prior.map(CaseBook.Entry::id).orElse(null),
                        () ->
                                plugin.tell(
                                        viewer,
                                        plugin.tr(prior.isPresent() ? "duty-off" : "duty-on")));
            }
            case "vanish" -> {
                boolean enabled = !isVanished(viewer);
                setVanished(viewer, enabled);
                plugin.audit(viewer, in.action(), viewer.getUniqueId());
                plugin.tell(viewer, plugin.tr(enabled ? "vanish-on" : "vanish-off"));
            }
            case "rtp" -> {
                var candidates =
                        Bukkit.getOnlinePlayers().stream()
                                .filter(
                                        p ->
                                                !p.equals(viewer)
                                                        && viewer.canSee(p)
                                                        && !p.hasPermission("staffgen.protected")
                                                        && plugin.rank(p) <= plugin.rank(viewer))
                                .toList();
                if (candidates.isEmpty()) throw new IllegalArgumentException("empty");
                Player selected =
                        candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()));
                teleport(viewer, selected);
                plugin.audit(viewer, "rtp", selected.getUniqueId());
            }
            default -> {
                OfflinePlayer offline = plugin.target(viewer, in.word(1));
                if (in.action().equals("inspect")
                        && plugin.config().getBoolean("warden-layout", true)) {
                    if (offline.isOnline()) plugin.protect(viewer, offline);
                    else if (!plugin.allowed(viewer, "check"))
                        throw new IllegalArgumentException("denied");
                    plugin.wardenMenus().inspect(viewer, offline);
                    plugin.audit(viewer, "inspect", offline.getUniqueId());
                    return;
                }
                if (!offline.isOnline() && Set.of("invsee", "endersee").contains(in.action())) {
                    plugin.inspectOffline(viewer, offline, in.action().equals("endersee"));
                    return;
                }
                plugin.protect(viewer, offline);
                Player target = offline.getPlayer();
                if (target == null) throw new IllegalArgumentException("unknown-online");
                switch (in.action()) {
                    case "tp" -> teleport(viewer, target);
                    case "tphere" -> teleport(target, viewer);
                    case "invsee" ->
                            StaffMenu.inspect(
                                    viewer,
                                    target.getInventory(),
                                    plugin.tr("inventory", "player", target.getName()),
                                    () -> canInspect(viewer, target, "invsee"));
                    case "endersee" ->
                            StaffMenu.inspect(
                                    viewer,
                                    EnderChestProvider.resolve(target),
                                    plugin.tr("enderchest", "player", target.getName()),
                                    () -> canInspect(viewer, target, "endersee"));
                    case "inspect" ->
                            plugin.tell(
                                    viewer,
                                    plugin.tr(
                                            "inspect",
                                            "player",
                                            target.getName(),
                                            "world",
                                            target.getWorld().getName(),
                                            "health",
                                            String.valueOf((int) target.getHealth()),
                                            "mode",
                                            target.getGameMode().name(),
                                            "food",
                                            String.valueOf(target.getFoodLevel())));
                }
                plugin.audit(viewer, in.action(), target.getUniqueId());
            }
        }
    }

    /** Recheck a read-only live inventory view after a rank or visibility change. */
    private boolean canInspect(Player viewer, Player target, String action) {
        return viewer.isOnline()
                && target.isOnline()
                && viewer.canSee(target)
                && plugin.allowed(viewer, action)
                && !target.hasPermission("staffgen.protected")
                && plugin.rank(viewer) >= plugin.rank(target);
    }

    /** Move the player to the destination or report the server's rejection. */
    private void teleport(Player player, Player destination) {
        if (!player.teleport(destination)) throw new IllegalArgumentException("teleport-failed");
    }

    /** Check whether StaffGen currently hides this player. */
    public boolean isVanished(Player player) {
        return hidden.contains(player.getUniqueId());
    }

    /** Apply or remove the same visibility state used by normal vanish commands. */
    public void setVanished(Player player, boolean value) {
        if (value) hidden.add(player.getUniqueId());
        else hidden.remove(player.getUniqueId());
        for (Player observer : Bukkit.getOnlinePlayers()) visibility(observer, player);
    }

    /** Apply the current vanish state for this viewer and target. */
    private void visibility(Player observer, Player target) {
        if (observer.equals(target)) return;
        if (hidden.contains(target.getUniqueId()) && !plugin.allowed(observer, "vanish.see"))
            ServerPresentation.hide(plugin, observer, target);
        else ServerPresentation.show(plugin, observer, target);
    }

    /** Look up the player's current freeze case. */
    private boolean frozen(Player player) {
        return book.active(player.getUniqueId(), "freeze").isPresent();
    }

    /** Check whether freeze or duty limits apply to gameplay. */
    private boolean restricted(Player player) {
        return frozen(player) || book.active(player.getUniqueId(), "duty").isPresent();
    }

    /** Restore event-specific player state when this session starts. */
    @EventHandler
    public void join(PlayerJoinEvent e) {
        for (UUID id : hidden) {
            Player target = Bukkit.getPlayer(id);
            if (target != null) visibility(e.getPlayer(), target);
        }
        if (frozen(e.getPlayer())) {
            Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                if (e.getPlayer().isOnline() && frozen(e.getPlayer()))
                                    showFreeze(e.getPlayer());
                            });
        }
    }

    /** Apply the configured title and read-only notice to a newly frozen player. */
    public void showFreeze(Player target) {
        book.active(target.getUniqueId(), "freeze")
                .ifPresent(entry -> freezeTitle(target, entry.id()));
        if (plugin.config().getBoolean("warden-tools.freeze.menu", true))
            plugin.wardenMenus().frozen(target);
    }

    /** Refresh the title only while this player and freeze case are still active. */
    private void freezeTitle(Player target, UUID caseId) {
        if (!target.isOnline()
                || book.active(target.getUniqueId(), "freeze")
                        .filter(entry -> entry.id().equals(caseId))
                        .isEmpty()) return;
        target.sendTitle(
                plugin.format(plugin.config().getString("warden-tools.freeze.title", "")),
                plugin.format(plugin.config().getString("warden-tools.freeze.subtitle", "")),
                5,
                65,
                10);
        int seconds =
                Math.min(300, plugin.config().getInt("warden-tools.freeze.title-interval", 10));
        if (seconds > 0)
            Bukkit.getScheduler()
                    .runTaskLater(plugin, () -> freezeTitle(target, caseId), 20L * seconds);
    }

    /** Dismiss the freeze notice without closing any unrelated inventory. */
    public void clearFreeze(Player target) {
        if (StaffMenu.isFrozenNotice(target.getOpenInventory().getTopInventory()))
            target.closeInventory();
        target.resetTitle();
    }

    /** Flush or release transient state owned by the departing player. */
    @EventHandler
    public void quit(PlayerQuitEvent event) {
        Player leaving = event.getPlayer();
        UUID playerId = leaving.getUniqueId();
        if (plugin.config().getBoolean("freeze-ban-on-quit")
                && frozen(leaving)
                && !leaving.hasPermission("staffgen.protected")
                && book.active(playerId, "ban").isEmpty()) {
            plugin.save(
                    Bukkit.getConsoleSender(),
                    "ban",
                    playerId,
                    plugin.config().getString("freeze-quit-reason", "Left while frozen"),
                    0,
                    null,
                    null);
        }
        if (hidden.remove(leaving.getUniqueId())) {
            for (Player viewer : Bukkit.getOnlinePlayers())
                ServerPresentation.show(plugin, viewer, leaving);
        }
    }

    /** Reject displacement while allowing a frozen player to look around. */
    @EventHandler(ignoreCancelled = true)
    public void move(PlayerMoveEvent e) {
        Location to = e.getTo();
        if (to != null
                && frozen(e.getPlayer())
                && (to.getX() != e.getFrom().getX()
                        || to.getY() != e.getFrom().getY()
                        || to.getZ() != e.getFrom().getZ())) e.setCancelled(true);
    }

    /** Move the player to the destination or report the server's rejection. */
    @EventHandler(ignoreCancelled = true)
    public void teleport(PlayerTeleportEvent e) {
        if (frozen(e.getPlayer())) e.setCancelled(true);
    }

    /** Inspect the command before dispatch so policy can apply to the root action. */
    @EventHandler(ignoreCancelled = true)
    public void command(PlayerCommandPreprocessEvent e) {
        // Check canonical and namespaced labels. Only explicit freeze exceptions are accepted.
        String raw = e.getMessage().substring(1).trim().toLowerCase(Locale.ROOT);
        String[] words = raw.split("\\s+", 3);
        String root = words[0].replaceFirst("^[^:]+:", "");
        boolean sg = root.equals("sg") || root.equals("staffgen");
        String action = sg && words.length > 1 ? plugin.actionName(words[1]) : root;
        if (frozen(e.getPlayer())
                && !(sg
                        && plugin.config()
                                .getStringList("freeze-allowed-actions")
                                .contains(action))) {
            e.setCancelled(true);
            plugin.tell(e.getPlayer(), plugin.tr("frozen"));
        } else if (plugin.muted(e.getPlayer())
                && plugin.config().getStringList("muted-blocked-commands").contains(action)) {
            e.setCancelled(true);
            plugin.tell(e.getPlayer(), plugin.tr("muted"));
        }
    }

    /** Prevent restricted players from placing blocks. */
    @EventHandler(ignoreCancelled = true)
    public void place(BlockPlaceEvent e) {
        if (restricted(e.getPlayer())) e.setCancelled(true);
    }

    /** Cancel block breaks while duty or freeze restrictions apply. */
    @EventHandler(ignoreCancelled = true)
    public void mine(BlockBreakEvent e) {
        if (restricted(e.getPlayer())) e.setCancelled(true);
    }

    /** Prevent frozen players from interacting with the world. */
    @EventHandler(ignoreCancelled = true)
    public void interact(PlayerInteractEvent e) {
        if (frozen(e.getPlayer())) e.setCancelled(true);
    }

    /** Prevent restricted players from dropping items. */
    @EventHandler(ignoreCancelled = true)
    public void drop(PlayerDropItemEvent e) {
        if (restricted(e.getPlayer())) e.setCancelled(true);
    }

    /** Prevent restricted players from picking up dropped items. */
    @EventHandler(ignoreCancelled = true)
    public void pickup(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p && restricted(p)) e.setCancelled(true);
    }

    /** Prevent inventory interactions while the player is frozen. */
    @EventHandler(ignoreCancelled = true)
    public void open(InventoryOpenEvent e) {
        if (e.getPlayer() instanceof Player p
                && frozen(p)
                && !StaffMenu.isFrozenNotice(e.getInventory())) e.setCancelled(true);
    }

    /** Enforce duty and freeze rules for melee and projectile damage. */
    @EventHandler(ignoreCancelled = true)
    public void damage(EntityDamageByEntityEvent e) {
        Entity damager = e.getDamager();
        Player attacker = damager instanceof Player p ? p : null;
        if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Player p)
            attacker = p;
        if (attacker != null && restricted(attacker)
                || e.getEntity() instanceof Player p && frozen(p)) e.setCancelled(true);
    }

    /** Release the resources owned by this component at shutdown. */
    @Override
    public void close() {
        for (UUID id : hidden) {
            Player target = Bukkit.getPlayer(id);
            if (target != null)
                for (Player viewer : Bukkit.getOnlinePlayers())
                    ServerPresentation.show(plugin, viewer, target);
        }
        hidden.clear();
    }
}
