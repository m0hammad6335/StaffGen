package ir.devwebs.staffgen.feature.chat;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.command.CommandInput;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Session chat settings. Only the public chat interval and staff channel flag are read
 * asynchronously.
 */
public final class StaffChat implements Listener {
    public static final Set<String> COMMANDS =
            Set.of(
                    "staffchat",
                    "msg",
                    "reply",
                    "ignore",
                    "chatlock",
                    "slowchat",
                    "broadcast",
                    "clearchat");
    private final StaffGen plugin;
    private final Map<UUID, UUID> lastContact = new HashMap<>();
    private final Set<UUID> channel = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> lastChat = new ConcurrentHashMap<>();
    private volatile boolean locked;
    private volatile long interval;

    /** Bind session chat handling to the shared permission and text services. */
    public StaffChat(StaffGen plugin) {
        this.plugin = plugin;
    }

    /** Dispatch staff chat, private messages and public channel controls. */
    public void execute(CommandInput in) {
        switch (in.action()) {
            case "staffchat" -> {
                if (in.words().length == 1) {
                    UUID id = in.player().getUniqueId();
                    boolean enabled = channel.add(id);
                    if (!enabled) channel.remove(id);
                    plugin.tell(in.sender(), plugin.tr(enabled ? "channel-on" : "channel-off"));
                } else staff(in.sender(), in.text(1));
            }
            case "chatlock" -> {
                locked = !locked;
                plugin.tell(in.sender(), plugin.tr(locked ? "chat-locked" : "chat-unlocked"));
            }
            case "slowchat" -> {
                int seconds;
                try {
                    seconds = Integer.parseInt(in.word(1));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("slow-range");
                }
                if (seconds < 0 || seconds > 3600) throw new IllegalArgumentException("slow-range");
                interval = seconds * 1000L;
                plugin.tell(
                        in.sender(),
                        plugin.tr("chat-interval", "seconds", String.valueOf(seconds)));
            }
            case "broadcast" -> Bukkit.broadcastMessage(plugin.title() + in.text(1));
            case "clearchat" ->
                    Bukkit.broadcastMessage(
                            "\n".repeat(100) + plugin.title() + plugin.tr("cleared"));
            default -> whisper(in);
        }
        if (Set.of("chatlock", "slowchat", "clearchat", "broadcast").contains(in.action()))
            plugin.audit(in.sender(), in.action(), new UUID(0, 0));
    }

    /** Send staff chat to players with the channel permission. */
    private void staff(org.bukkit.command.CommandSender sender, String message) {
        String template = plugin.config().getString("warden-chat.staff");
        String formatted =
                template == null
                        ? layout(
                                "staff",
                                "staff-chat",
                                "player",
                                sender.getName(),
                                "message",
                                message)
                        : plugin.format(
                                template.replace("{rank}", plugin.rankLabel(sender)),
                                "player",
                                sender.getName(),
                                "message",
                                message);
        for (Player p : Bukkit.getOnlinePlayers())
            if (plugin.allowed(p, "staffchat")) p.sendMessage(formatted);
    }

    /** Render a staff chat layout using the shared theme. */
    private String layout(String key, String fallback, String... values) {
        String template =
                plugin.config()
                        .getString(
                                "warden-chat." + key,
                                plugin.config().getString("chat-layout." + key));
        return template == null ? plugin.tr(fallback, values) : plugin.format(template, values);
    }

    /** Resolve the recipient and deliver the message with ignore and mute checks. */
    private void whisper(CommandInput in) {
        Player from = in.player();
        if (in.action().equals("ignore")) {
            ignore(from, in);
            return;
        }
        UUID previous = lastContact.get(from.getUniqueId());
        Player to =
                in.action().equals("reply")
                        ? (previous == null ? null : Bukkit.getPlayer(previous))
                        : Bukkit.getPlayerExact(in.word(1));
        if (to == null || !from.canSee(to)) throw new IllegalArgumentException("unknown-online");
        if (plugin.cases().ignores(to.getUniqueId(), from.getUniqueId()))
            throw new IllegalArgumentException("unknown-online");
        if (plugin.muted(from)) throw new IllegalArgumentException("muted");
        String body = in.text(in.action().equals("reply") ? 1 : 2);
        String[] values = {"from", from.getName(), "to", to.getName(), "message", body};
        from.sendMessage(layout("sent", "private-chat", values));
        if (!from.equals(to)) to.sendMessage(layout("received", "private-chat", values));
        plugin.privateMessage(from, to, body);
        lastContact.put(to.getUniqueId(), from.getUniqueId());
        lastContact.put(from.getUniqueId(), to.getUniqueId());
    }

    /** List or toggle one persisted ignore, retaining the original staff exemption. */
    private void ignore(Player actor, CommandInput input) {
        if (input.words().length == 1) {
            String names =
                    String.join(
                            ", ",
                            plugin.cases().ignoredBy(actor.getUniqueId()).stream()
                                    .map(id -> plugin.cachedActorName(id.toString()))
                                    .sorted()
                                    .toList());
            plugin.tell(actor, plugin.tr("ignore-list", "players", names.isEmpty() ? "-" : names));
            return;
        }
        var target = plugin.target(actor, input.word(1));
        if (target.getUniqueId().equals(actor.getUniqueId()))
            throw new IllegalArgumentException("invalid-input");
        boolean enabled = !plugin.cases().ignores(actor.getUniqueId(), target.getUniqueId());
        if (enabled && plugin.isStaff(target)) throw new IllegalArgumentException("ignore-staff");
        plugin.save(
                actor,
                "ignore-state",
                target.getUniqueId(),
                Boolean.toString(enabled),
                0,
                null,
                () ->
                        plugin.tell(
                                actor,
                                plugin.tr(
                                        enabled ? "ignored" : "unignored",
                                        "player",
                                        Objects.toString(target.getName(), "-"))));
    }

    /** Route chat through mute, staff channel and public chat restrictions. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void chat(AsyncPlayerChatEvent event) {
        Player p = event.getPlayer();
        UUID id = p.getUniqueId();
        if (plugin.privateFreezeChat(p)) {
            event.setCancelled(true);
            String message = event.getMessage();
            Bukkit.getScheduler().runTask(plugin, () -> sendFreezeChat(p, message));
            return;
        }
        if (plugin.muted(p)) {
            deny(event, "muted");
            return;
        }
        if (plugin.privateGroupChat(p)) {
            event.setCancelled(true);
            String message = event.getMessage();
            Bukkit.getScheduler().runTask(plugin, () -> plugin.sendGroupChat(p, message));
            return;
        }
        if (channel.contains(id)) {
            String message = event.getMessage();
            event.setCancelled(true);
            Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                if (p.isOnline() && plugin.allowed(p, "staffchat"))
                                    staff(p, message);
                                else channel.remove(id);
                            });
            return;
        }
        if (p.hasPermission("staffgen.chat.bypass")) return;
        long now = System.currentTimeMillis();
        if (locked || now - lastChat.getOrDefault(id, 0L) < interval)
            deny(event, "chat-restricted");
        else lastChat.put(id, now);
    }

    /** Deliver frozen-player chat privately and recheck the case after switching threads. */
    private void sendFreezeChat(Player sender, String message) {
        if (!sender.isOnline() || !plugin.privateFreezeChat(sender)) return;
        String rendered =
                plugin.tr("freeze-private-chat", "player", sender.getName(), "message", message);
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (viewer.equals(sender)
                    || plugin.allowed(viewer, "freeze") && viewer.canSee(sender)) {
                viewer.sendMessage(rendered);
            }
        }
    }

    /** Cancel the chat event and report the restriction on the server thread. */
    private void deny(AsyncPlayerChatEvent event, String key) {
        event.setCancelled(true);
        Bukkit.getScheduler().runTask(plugin, () -> plugin.tell(event.getPlayer(), plugin.tr(key)));
    }

    /** Flush or release transient state owned by the departing player. */
    @EventHandler
    public void quit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        channel.remove(id);
        lastChat.remove(id);
        lastContact.remove(id);
    }
}
