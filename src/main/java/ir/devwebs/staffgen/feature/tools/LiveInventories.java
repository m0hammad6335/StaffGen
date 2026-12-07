package ir.devwebs.staffgen.feature.tools;

import ir.devwebs.staffgen.StaffGen;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Watches native inventory viewers so they never need to copy back a stale live inventory. */
final class LiveInventories implements Listener {
    private record Session(Player target, String action, InventoryView view) {}

    private final StaffGen plugin;
    private final Map<UUID, Session> sessions = new HashMap<>();

    /** Use plugin permissions and lifecycle for every monitored view. */
    LiveInventories(StaffGen plugin) {
        this.plugin = plugin;
    }

    /** Open the same underlying Bukkit inventory for observers and authorized editors. */
    void open(Player viewer, Player target, String action, Inventory source) {
        if (!canSee(viewer, target, action)) throw new IllegalArgumentException("denied");
        InventoryView view = viewer.openInventory(source);
        if (view == null) return;
        sessions.put(viewer.getUniqueId(), new Session(target, action, view));
    }

    /** React to permission or target rank changes on each attempted transfer. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void click(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player viewer && blocks(viewer, event.getView()))
            event.setCancelled(true);
    }

    /** Apply the same rules to multi-slot drags and swaps. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void drag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player viewer && blocks(viewer, event.getView()))
            event.setCancelled(true);
    }

    /** Remove only the session for the closed native view. */
    @EventHandler
    public void close(InventoryCloseEvent event) {
        UUID viewer = event.getPlayer().getUniqueId();
        Session session = sessions.get(viewer);
        if (session != null && session.view() == event.getView()) sessions.remove(viewer);
    }

    /** Stop exposing inventories immediately when either involved player leaves. */
    @EventHandler
    public void quit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        sessions.remove(player.getUniqueId());
        for (var entry : new ArrayList<>(sessions.entrySet())) {
            if (entry.getValue().target().equals(player)) close(entry.getKey());
        }
    }

    /** Dismiss managed views before plugin shutdown. */
    void shutdown() {
        for (UUID id : new ArrayList<>(sessions.keySet())) close(id);
    }

    /** Keep a stale editor from modifying a target after the policy changes. */
    private boolean blocks(Player viewer, InventoryView view) {
        Session session = sessions.get(viewer.getUniqueId());
        if (session == null || session.view() != view) return false;
        if (!canSee(viewer, session.target(), session.action())) {
            Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                if (sessions.get(viewer.getUniqueId()) == session)
                                    close(viewer.getUniqueId());
                            });
            return true;
        }
        return viewer.equals(session.target())
                || !plugin.allowed(viewer, "invsee.edit")
                || plugin.config().getBoolean("warden-tools.inventory.edit-requires-op", true)
                        && !viewer.isOp();
    }

    /** Guard both the initial view and future interactions. */
    private boolean canSee(Player viewer, Player target, String action) {
        if (!viewer.isOnline()
                || !target.isOnline()
                || !viewer.canSee(target)
                || !plugin.allowed(viewer, action)) return false;
        try {
            plugin.protect(viewer, target);
            return true;
        } catch (IllegalArgumentException denied) {
            return false;
        }
    }

    /** Close the exact view owned by this session. */
    private void close(UUID id) {
        Session session = sessions.remove(id);
        Player viewer = Bukkit.getPlayer(id);
        if (viewer != null && session != null && viewer.getOpenInventory() == session.view())
            viewer.closeInventory();
    }
}
