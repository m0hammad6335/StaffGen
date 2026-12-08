package ir.devwebs.staffgen.feature.tools;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.command.CommandInput;
import ir.devwebs.staffgen.compat.ServerPresentation;
import ir.devwebs.staffgen.gui.StaffMenu;
import ir.devwebs.staffgen.integration.EnderChestProvider;
import ir.devwebs.staffgen.storage.CaseBook;

import org.bukkit.*;
import org.bukkit.command.CommandSender;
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
                    "stafflist",
                    "staffonline",
                    "seen");
    private final StaffGen plugin;
    private final CaseBook book;
    private final LiveInventories inventories;
    private final Set<UUID> hidden = new HashSet<>();
    private final Set<UUID> kicked = new HashSet<>();
    private final Map<UUID, VisibilityState> savedVisibility = new HashMap<>();

    private record VisibilityState(
            boolean sleeping, boolean collisions, boolean silent, boolean pickup) {}

    /** Use the committed case ledger to enforce freeze and duty restrictions. */
    public StaffTools(StaffGen plugin, CaseBook book) {
        this.plugin = plugin;
        this.book = book;
        inventories = new LiveInventories(plugin);
    }

    /** Register native inventory monitoring with the ordinary staff tool listeners. */
    public Listener inventoryListener() {
        return inventories;
    }

    /** Report the last visible presence of a known player without revealing vanished targets. */
    private void seen(CommandInput in) {
        OfflinePlayer target = plugin.target(in.sender(), in.word(1));
        boolean online = target.isOnline();
        plugin.tell(
                in.sender(),
                plugin.tr(
                        online ? "seen-online" : "seen-offline",
                        "player",
                        Objects.toString(target.getName(), in.word(1)),
                        "last",
                        online ? "" : PlayerPresence.date(plugin, target.getLastPlayed()),
                        "location",
                        PlayerPresence.location(target)));
    }

    /** List visible staff with their configured rank label and current position. */
    private void onlineStaff(CommandSender sender) {
        plugin.tell(sender, plugin.tr("staffonline-heading"));
        for (Player staff : Bukkit.getOnlinePlayers()) {
            if (!plugin.isStaff(staff) || sender instanceof Player viewer && !viewer.canSee(staff))
                continue;
            sender.sendMessage(
                    plugin.trStyled(
                            "staffonline-entry",
                            Map.of("rank", plugin.rankLabel(staff)),
                            "player",
                            staff.getName(),
                            "location",
                            PlayerPresence.location(staff)));
        }
    }

    /** Dispatch inventory inspection, staff duty, vanish and movement commands. */
    public void execute(CommandInput in) {
        if (in.action().equals("seen")) {
            seen(in);
            return;
        }
        if (in.action().equals("staffonline")) {
            onlineStaff(in.sender());
            return;
        }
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
        if (in.action().equals("vanish")) {
            vanish(in);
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
                if (in.action().equals("tp") && in.words().length > 2) {
                    if (!plugin.allowed(viewer, "tphere"))
                        throw new IllegalArgumentException("denied");
                    OfflinePlayer destination = plugin.target(viewer, in.word(2));
                    if (target == null || destination.getPlayer() == null)
                        throw new IllegalArgumentException("unknown-online");
                    teleport(target, destination.getPlayer());
                    plugin.audit(viewer, "tp", target.getUniqueId());
                    return;
                }
                if (target == null && in.action().equals("tp")) {
                    Location last = offline.getLocation();
                    if (last == null || last.getWorld() == null)
                        throw new IllegalArgumentException("unknown-online");
                    if (!viewer.teleport(last))
                        throw new IllegalArgumentException("teleport-failed");
                    plugin.audit(viewer, "tp last location", offline.getUniqueId());
                    return;
                }
                if (target == null) throw new IllegalArgumentException("unknown-online");
                switch (in.action()) {
                    case "tp" -> teleport(viewer, target);
                    case "tphere" -> teleport(target, viewer);
                    case "invsee" ->
                            inventories.open(viewer, target, "invsee", target.getInventory());
                    case "endersee" ->
                            inventories.open(
                                    viewer, target, "endersee", EnderChestProvider.resolve(target));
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

    /** Move the player to the destination or report the server's rejection. */
    private void teleport(Player player, Player destination) {
        if (!player.teleport(destination)) throw new IllegalArgumentException("teleport-failed");
    }

    /** Check whether StaffGen currently hides this player. */
    public boolean isVanished(Player player) {
        return hidden.contains(player.getUniqueId());
    }

    /** Dispatch self, target, list, status and bulk vanish operations. */
    private void vanish(CommandInput in) {
        CommandSender sender = in.sender();
        String selection = in.words().length > 1 ? in.word(1).toLowerCase(Locale.ROOT) : "";
        if (selection.equals("list")) {
            String names =
                    String.join(
                            ", ",
                            Bukkit.getOnlinePlayers().stream()
                                    .filter(this::isVanished)
                                    .filter(
                                            target ->
                                                    !(sender instanceof Player p)
                                                            || maySeeVanished(p, target))
                                    .map(Player::getName)
                                    .sorted()
                                    .toList());
            plugin.tell(sender, plugin.tr("vanish-list", "players", names.isEmpty() ? "-" : names));
            return;
        }
        if (selection.equals("check")) {
            Player target = plugin.target(sender, in.word(2)).getPlayer();
            if (target == null) throw new IllegalArgumentException("unknown-online");
            plugin.tell(
                    sender,
                    plugin.tr(
                            "vanish-status",
                            "player",
                            target.getName(),
                            "status",
                            isVanished(target) ? "on" : "off"));
            return;
        }
        if (Set.of("onall", "offall").contains(selection)) {
            if (!plugin.allowed(sender, "vanish.others"))
                throw new IllegalArgumentException("denied");
            for (Player target : Bukkit.getOnlinePlayers()) {
                if (sender instanceof Player viewer && !viewer.canSee(target)) continue;
                if (!canChangeVanish(sender, target)) continue;
                saveVanish(sender, target, selection.equals("onall"));
            }
            return;
        }
        boolean force = Set.of("on", "off").contains(selection);
        boolean self = selection.isEmpty() || force && in.words().length == 2;
        Player target =
                self ? in.player() : plugin.target(sender, in.word(force ? 2 : 1)).getPlayer();
        if (target == null) throw new IllegalArgumentException("unknown-online");
        if (!self && (!plugin.allowed(sender, "vanish.others") || !canChangeVanish(sender, target)))
            throw new IllegalArgumentException("denied");
        saveVanish(sender, target, force ? selection.equals("on") : !isVanished(target));
    }

    /** Check the same rank limit before toggling someone else's vanish. */
    private boolean canChangeVanish(CommandSender sender, Player target) {
        try {
            plugin.protect(sender, target);
            return true;
        } catch (IllegalArgumentException denied) {
            return false;
        }
    }

    /** Commit vanish separately from temporary Staff Mode visibility. */
    private void saveVanish(CommandSender sender, Player target, boolean enabled) {
        plugin.save(
                sender,
                "vanish-state",
                target.getUniqueId(),
                enabled ? "on" : "off",
                0,
                null,
                () -> {
                    if (target.isOnline()) {
                        setVanished(target, enabled);
                        plugin.tell(target, plugin.tr(enabled ? "vanish-on" : "vanish-off"));
                    }
                    plugin.audit(
                            sender, "vanish " + (enabled ? "on" : "off"), target.getUniqueId());
                });
    }

    /** Apply or remove the same visibility state used by normal vanish commands. */
    public void setVanished(Player player, boolean value) {
        UUID id = player.getUniqueId();
        if (value && hidden.add(id)) {
            savedVisibility.put(
                    id,
                    new VisibilityState(
                            player.isSleepingIgnored(),
                            player.isCollidable(),
                            player.isSilent(),
                            player.getCanPickupItems()));
            player.setSleepingIgnored(true);
            player.setCollidable(false);
            player.setSilent(true);
            player.setCanPickupItems(false);
            player.setMetadata(
                    "vanished", new org.bukkit.metadata.FixedMetadataValue(plugin, true));
        } else if (!value && hidden.remove(id)) {
            VisibilityState prior = savedVisibility.remove(id);
            if (prior != null) {
                player.setSleepingIgnored(prior.sleeping());
                player.setCollidable(prior.collisions());
                player.setSilent(prior.silent());
                player.setCanPickupItems(prior.pickup());
            }
            player.removeMetadata("vanished", plugin);
        }
        for (Player observer : Bukkit.getOnlinePlayers()) visibility(observer, player);
    }

    /** Apply the current vanish state for this viewer and target. */
    private void visibility(Player observer, Player target) {
        if (observer.equals(target)) return;
        if (hidden.contains(target.getUniqueId()) && !maySeeVanished(observer, target))
            ServerPresentation.hide(plugin, observer, target);
        else ServerPresentation.show(plugin, observer, target);
    }

    /** A vanish observer must have access and a high enough staff rank. */
    private boolean maySeeVanished(Player viewer, Player target) {
        return viewer.equals(target)
                || plugin.allowed(viewer, "vanish.see")
                        && plugin.rank(viewer) >= plugin.rank(target);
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
        Player viewer = e.getPlayer();
        if (plugin.allowed(viewer, "vanish")
                && book.latest(viewer.getUniqueId(), "vanish-state")
                        .map(state -> state.reason().equals("on"))
                        .orElse(false)) {
            setVanished(viewer, true);
            e.setJoinMessage(null);
        }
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
        boolean removedByServer = kicked.remove(playerId);
        if (!removedByServer
                && !ServerPresentation.isStopping()
                && frozen(leaving)
                && !leaving.hasPermission("staffgen.protected")
                && book.active(playerId, "ban").isEmpty()) {
            freezeQuit(leaving);
        }
        if (isVanished(leaving)) {
            event.setQuitMessage(null);
            setVanished(leaving, false);
        }
    }

    /** A staff kick or orderly server stop must not count as a frozen player leaving. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void kick(PlayerKickEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        kicked.add(id);
        if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> kicked.remove(id));
    }

    /** Apply the configured frozen-quit preset, notice or server integration. */
    private void freezeQuit(Player player) {
        String action = plugin.config().getString("warden-tools.freeze.quit-action", "ban");
        switch (action) {
            case "ban" -> {
                String preset =
                        plugin.config().getString("warden-tools.freeze.quit-preset", "frozen-quit");
                String mode = plugin.config().getString("warden-tools.freeze.quit-mode", "silent");
                plugin.execute(
                        Bukkit.getConsoleSender(), "ban", player.getName(), "@" + preset, mode);
            }
            case "alert" -> {
                for (Player staff : Bukkit.getOnlinePlayers())
                    if (plugin.allowed(staff, "freeze") && staff.canSee(player))
                        plugin.tell(
                                staff, plugin.tr("freeze-quit-alert", "player", player.getName()));
            }
            case "command" -> {
                String command = plugin.config().getString("warden-tools.freeze.quit-command", "");
                if (!command.isBlank())
                    Bukkit.dispatchCommand(
                            Bukkit.getConsoleSender(),
                            command.replace("{player}", player.getName()));
            }
            default -> {}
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
        inventories.shutdown();
        for (UUID id : List.copyOf(hidden)) {
            Player target = Bukkit.getPlayer(id);
            if (target != null) setVanished(target, false);
        }
        hidden.clear();
        savedVisibility.clear();
    }

    /** Prevent mobs from acquiring vanished staff as a target. */
    @EventHandler(ignoreCancelled = true)
    public void target(EntityTargetEvent event) {
        if (event.getTarget() instanceof Player player && isVanished(player))
            event.setCancelled(true);
    }
}
