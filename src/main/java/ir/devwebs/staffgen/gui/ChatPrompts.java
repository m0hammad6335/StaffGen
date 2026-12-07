package ir.devwebs.staffgen.gui;

import ir.devwebs.staffgen.StaffGen;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Collect one private answer for a GUI step and execute it on the server thread. */
final class ChatPrompts implements Listener {
    private record Pending(String action, Consumer<String> response) {}

    private final StaffGen plugin;
    private final ConcurrentHashMap<UUID, Pending> pending = new ConcurrentHashMap<>();

    /** Use the shared permission gate and localized prompt templates. */
    ChatPrompts(StaffGen plugin) {
        this.plugin = plugin;
    }

    /** Replace the existing prompt for this player and schedule conditional expiry. */
    void ask(Player viewer, String action, String key, Consumer<String> response) {
        if (!plugin.allowed(viewer, action)) throw new IllegalArgumentException("denied");
        Pending request = new Pending(action, response);
        UUID id = viewer.getUniqueId();
        pending.put(id, request);
        tell(viewer, key);
        int seconds =
                Math.max(
                        5,
                        Math.min(
                                300, plugin.config().getInt("warden-prompts.timeout-seconds", 30)));
        Bukkit.getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (pending.remove(id, request) && viewer.isOnline())
                                tell(viewer, "expired");
                        },
                        20L * seconds);
    }

    /** Suppress answers from public chat before passing validated text back to the menu. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void answer(AsyncPlayerChatEvent event) {
        Player player = event.getPlayer();
        Pending request = pending.remove(player.getUniqueId());
        if (request == null) return;
        event.setCancelled(true);
        String response = event.getMessage().trim();
        Bukkit.getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (!player.isOnline() || !plugin.allowed(player, request.action()))
                                return;
                            if (response.equalsIgnoreCase("cancel")) {
                                tell(player, "cancelled");
                                return;
                            }
                            if (response.isEmpty()
                                    || response.length() > 2048
                                    || response.indexOf('§') >= 0
                                    || response.chars().anyMatch(Character::isISOControl)) {
                                plugin.tell(player, plugin.tr("invalid-text"));
                                return;
                            }
                            try {
                                request.response().accept(response);
                            } catch (IllegalArgumentException rejected) {
                                plugin.tell(player, plugin.tr(rejected.getMessage()));
                            }
                        });
    }

    /** Release the pending answer when the player leaves. */
    @EventHandler
    public void quit(PlayerQuitEvent event) {
        pending.remove(event.getPlayer().getUniqueId());
    }

    /** Apply the configured color and prefix to a prompt. */
    private void tell(Player viewer, String key) {
        plugin.tell(viewer, plugin.format(plugin.config().getString("warden-prompts." + key, key)));
    }
}
