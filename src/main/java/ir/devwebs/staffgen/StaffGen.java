package ir.devwebs.staffgen;

import ir.devwebs.staffgen.activity.ActivityMonitor;
import ir.devwebs.staffgen.command.CommandInput;
import ir.devwebs.staffgen.config.StaffSettings;
import ir.devwebs.staffgen.feature.chat.StaffChat;
import ir.devwebs.staffgen.feature.invhistory.OfflineInventories;
import ir.devwebs.staffgen.feature.moderation.Moderation;
import ir.devwebs.staffgen.feature.moderation.PresetPolicy;
import ir.devwebs.staffgen.feature.team.TeamExtras;
import ir.devwebs.staffgen.feature.tools.StaffMode;
import ir.devwebs.staffgen.feature.tools.StaffTools;
import ir.devwebs.staffgen.gui.StaffMenu;
import ir.devwebs.staffgen.gui.WardenMenus;
import ir.devwebs.staffgen.integration.StaffPlaceholders;
import ir.devwebs.staffgen.storage.CaseBook;
import ir.devwebs.staffgen.util.TextStyle;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.*;
import java.util.*;
import java.util.stream.Stream;

/**
 * Plugin lifecycle and command entry point. Feature classes own moderation, chat and world events.
 */
public final class StaffGen extends JavaPlugin implements Listener {
    private static final String[] HELP = {
        "invhistory <player> [YYYY-MM-DD] [page]",
        "help [command]",
        "menu",
        "check <player>",
        "management [page]",
        "staffmode",
        "version",
        "reload",
        "doctor",
        "ban <player> <duration|perm|@preset> [public|silent] [reason]",
        "mute <player> <duration|perm|@preset> [public|silent] [reason]",
        "warn <player> [public|silent] <reason>",
        "kick <player> [public|silent] <reason>",
        "unban <player> <reason>",
        "unmute <player> <reason>",
        "unwarn <case-id> <reason>",
        "undo <case-id> <reason>",
        "history <player> [page]",
        "bans [page]",
        "mutes [page]",
        "punish <player>",
        "note <player> <text>",
        "notes <player> [page]",
        "delnote <case-id> <reason>",
        "report [player reason]",
        "appeal <message>",
        "helpop <message>",
        "requests [page]",
        "resolve <case-id> <resolution>",
        "star <staff> <reason>",
        "unstar <case-id> <reason>",
        "staffwarn <staff> <reason>",
        "unstaffwarn <case-id> <reason>",
        "record <player> [page]",
        "setrank <player> <role|none>",
        "promote <player>",
        "demote <player>",
        "profile [player]",
        "stafflist [page]",
        "rankpicker <player>",
        "logmenu",
        "access [page]",
        "settings",
        "stats [player]",
        "top",
        "announce <message>",
        "pin [message|clear]",
        "duty",
        "vanish",
        "tp <player>",
        "tphere <player>",
        "rtp",
        "freeze <player> [reason]",
        "unfreeze <player> [reason]",
        "invsee <player>",
        "endersee <player>",
        "inspect <player>",
        "staffchat [message]",
        "msg <player> <message>",
        "reply <message>",
        "ignore <player>",
        "group <operation> [arguments]",
        "chatlock",
        "slowchat <seconds>",
        "clearchat",
        "broadcast <message>",
        "logs [YYYY-MM-DD]",
        "spy",
        "cmdspy",
        "alts <player>",
        "cps <player>",
        "reach <player>"
    };
    private final Map<String, String> usage = new LinkedHashMap<>();
    private static final java.util.regex.Pattern PLACEHOLDERS =
            java.util.regex.Pattern.compile("\\{([a-zA-Z0-9_-]+)\\}");
    private final Map<UUID, String> lastNames = new HashMap<>();
    private final Map<String, UUID> players = new HashMap<>();
    private volatile StaffSettings settings;
    private CaseBook book;
    private StaffChat chat;
    private Moderation moderation;
    private StaffTools tools;
    private StaffMode staffMode;
    private TeamExtras team;
    private ActivityMonitor activity;
    private OfflineInventories offline;
    private WardenMenus wardenMenus;
    private Runnable removeExpansion = () -> {};

    /** Load configuration, open storage and register feature listeners. */
    @Override
    public void onEnable() {
        try {
            saveDefaultConfig();
            install("messages.yml");
            install("messages-team.yml");
            settings = StaffSettings.read(this, null);
            book = CaseBook.open(getDataFolder().toPath(), settings.config());
            for (String command : HELP) usage.put(command.split(" ")[0], "/sg " + command);
            for (OfflinePlayer player : Bukkit.getOfflinePlayers()) {
                if (player.getName() != null) remember(player);
            }
            activity = new ActivityMonitor(this, this::allowed);
            offline = new OfflineInventories(this);
            if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI"))
                removeExpansion = StaffPlaceholders.install(this, book);
            chat = new StaffChat(this);
            moderation = new Moderation(this, book);
            wardenMenus = new WardenMenus(this);
            tools = new StaffTools(this, book);
            staffMode = new StaffMode(this, tools);
            team = new TeamExtras(this, book);
            for (Listener listener :
                    List.of(
                            this,
                            activity,
                            offline,
                            chat,
                            tools,
                            team,
                            staffMode,
                            wardenMenus.promptListener(),
                            new StaffMenu.Events()))
                Bukkit.getPluginManager().registerEvents(listener, this);
        } catch (Exception failure) {
            getLogger()
                    .severe(
                            "StaffGen could not start ("
                                    + failure.getClass().getSimpleName()
                                    + "). Check config.yml, messages.yml and the selected storage"
                                    + " provider.");
            Bukkit.getPluginManager().disablePlugin(this);
        }
    }

    /** Install the bundled resource or optional integration once. */
    private void install(String name) throws IOException {
        try (InputStream bundled = getResource(name)) {
            if (bundled != null && !new File(getDataFolder(), name).exists())
                saveResource(name, false);
        }
    }

    /** Stop feature workers and close storage in shutdown order. */
    @Override
    public void onDisable() {
        try {
            removeExpansion.run();
            if (offline != null) offline.close();
            if (staffMode != null) staffMode.close();
            if (tools != null) tools.close();
            if (team != null) team.close();
        } finally {
            try {
                if (activity != null) activity.close();
            } finally {
                if (book != null) book.close();
            }
        }
    }

    /** Route Bukkit commands through the shared action and permission checks. */
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equals("invhistory")) {
            String[] forwarded = new String[args.length + 1];
            forwarded[0] = "invhistory";
            System.arraycopy(args, 0, forwarded, 1, args.length);
            args = forwarded;
        }
        execute(sender, args);
        return true;
    }

    /** Run a canonical StaffGen action through the same gate used by Bukkit commands. */
    public void execute(CommandSender sender, String... args) {
        String action = actionName(args.length == 0 ? "help" : args[0]);
        CommandInput input = new CommandInput(sender, action, args);
        try {
            if (!usage.containsKey(action)) throw new IllegalArgumentException("unknown-command");
            if (!allowed(sender, action)) throw new IllegalArgumentException("denied");
            if (action.equals("invhistory")) offline.history(input);
            else if (action.equals("report") && args.length == 1)
                wardenMenus.newReport(input.player());
            else if (sender instanceof Player p
                    && config().getBoolean("warden-layout", true)
                    && Set.of("bans", "mutes", "requests").contains(action)) {
                if (action.equals("requests")) wardenMenus.reports(p, input.page(1));
                else wardenMenus.active(p, action, input.page(1));
            } else if (sender instanceof Player p
                    && config().getBoolean("warden-layout", true)
                    && action.equals("history")
                    && args.length <= 3
                    && (args.length < 3
                            || Set.of("ban", "mute", "warn", "kick").contains(args[2]))) {
                wardenMenus.history(
                        p,
                        target(p, input.word(1)),
                        args.length < 3 ? "ban" : args[2],
                        1,
                        () -> wardenMenus.main(p));
            } else if (sender instanceof Player p
                    && config().getBoolean("warden-layout", true)
                    && action.equals("profile")) {
                wardenMenus.profile(p, args.length > 1 ? target(p, input.word(1)) : p);
            } else if (sender instanceof Player p
                    && config().getBoolean("warden-layout", true)
                    && action.equals("stafflist")) {
                wardenMenus.staffList(p, input.page(1));
            } else if (ActivityMonitor.COMMANDS.contains(action))
                activity.execute(sender, action, args);
            else if (StaffChat.COMMANDS.contains(action)) chat.execute(input);
            else if (StaffTools.COMMANDS.contains(action)) tools.execute(input);
            else if (Set.of("group", "profile", "stats", "top", "announce", "pin").contains(action))
                team.execute(sender, action, args);
            else
                switch (action) {
                    case "help" -> {
                        if (args.length <= 1)
                            tell(
                                    sender,
                                    "/sg "
                                            + String.join(
                                                    " | ",
                                                    usage.keySet().stream()
                                                            .filter(key -> allowed(sender, key))
                                                            .toList()));
                        else {
                            String sub = actionName(input.word(1));
                            if (!usage.containsKey(sub) || !allowed(sender, sub))
                                throw new IllegalArgumentException("unknown-command");
                            tell(sender, commandUsage(sub));
                        }
                    }
                    case "menu" -> {
                        if (config().getBoolean("warden-layout", true))
                            wardenMenus.main(input.player());
                        else StaffMenu.open(input.player(), this);
                    }
                    case "check" ->
                            wardenMenus.check(input.player(), target(sender, input.word(1)));
                    case "management" -> wardenMenus.management(input.player(), input.page(1));
                    case "rankpicker" ->
                            wardenMenus.ranks(input.player(), target(sender, input.word(1)));
                    case "logmenu" -> wardenMenus.logCategories(input.player());
                    case "access" -> wardenMenus.access(input.player(), input.page(1));
                    case "settings" -> wardenMenus.settings(input.player());
                    case "staffmode" -> staffMode.toggle(input.player());
                    case "version", "doctor" ->
                            tell(
                                    sender,
                                    tr(
                                            "status",
                                            "version",
                                            getDescription().getVersion(),
                                            "storage",
                                            config().getString("storage"),
                                            "platform",
                                            Bukkit.getBukkitVersion()));
                    case "reload" -> {
                        try {
                            StaffSettings replacement = StaffSettings.read(this, settings);
                            Runnable inventorySettings = offline.prepareReload();
                            Runnable activitySettings = activity.prepareReload();
                            settings = replacement;
                            inventorySettings.run();
                            activitySettings.run();
                            tell(sender, tr("reloaded"));
                        } catch (Exception ex) {
                            tell(sender, tr("invalid-config"));
                        }
                    }
                    default -> moderation.execute(input);
                }
        } catch (IllegalArgumentException ex) {
            if ("usage".equals(ex.getMessage())) tell(sender, commandUsage(action));
            else tell(sender, tr(Objects.requireNonNullElse(ex.getMessage(), "invalid-input")));
        }
    }

    /** Offer visible players and permitted actions for the current arguments. */
    @Override
    public List<String> onTabComplete(
            CommandSender s, Command command, String label, String[] args) {
        if (args.length == 0 && !command.getName().equals("invhistory")) return List.of();
        if (command.getName().equals("invhistory")) {
            String[] forwarded = new String[args.length + 1];
            forwarded[0] = "invhistory";
            System.arraycopy(args, 0, forwarded, 1, args.length);
            args = forwarded;
        }
        String action = actionName(args[0]);
        Stream<String> values = Stream.empty();
        if (args.length == 1 || args.length == 2 && action.equals("help"))
            values =
                    Stream.concat(
                                    usage.keySet().stream(),
                                    config().getKeys(true).stream()
                                            .filter(key -> key.startsWith("aliases."))
                                            .map(key -> key.substring("aliases.".length())))
                            .distinct()
                            .filter(key -> allowed(s, actionName(key)));
        else if (allowed(s, action)) {
            if (args.length == 2
                    && usage.getOrDefault(action, "")
                            .matches("/sg [^ ]+ (?:<|\\[)(?:staff|player)(?:>|\\]).*"))
                values =
                        Bukkit.getOnlinePlayers().stream()
                                .filter(p -> !(s instanceof Player viewer) || viewer.canSee(p))
                                .map(Player::getName);
            else if (args.length == 3 && action.equals("setrank"))
                values = Stream.concat(Stream.of("none"), roles().getKeys(false).stream());
            else if (args.length == 3 && Set.of("ban", "mute").contains(action)) {
                var presets = new PresetPolicy(this).list(action);
                values =
                        Stream.concat(
                                Stream.of("1h", "1d", "perm"),
                                presets == null
                                        ? Stream.empty()
                                        : presets.getKeys(false).stream().map(id -> "@" + id));
            }
        }
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        return values.filter(value -> value.toLowerCase(Locale.ROOT).startsWith(prefix))
                .sorted()
                .limit(100)
                .toList();
    }

    /** Render a localized message with plain-text placeholder values. */
    public String tr(String key, String... pairs) {
        return format(settings.messages().getOrDefault(key, key), pairs);
    }

    /** Render configurable text while treating substituted values as plain text. */
    public String format(String template, String... pairs) {
        template =
                TextStyle.format(
                        template.replace(
                                "{accent}", config().getString("theme.accent", "#800020")));
        // Expand the template once so user-provided reasons cannot introduce placeholders.

        Map<String, String> values = new HashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2)
            values.put(pairs[i], TextStyle.plain(pairs[i + 1]));
        return PLACEHOLDERS
                .matcher(template)
                .replaceAll(
                        match ->
                                java.util.regex.Matcher.quoteReplacement(
                                        values.getOrDefault(match.group(1), match.group())));
    }

    /** Send a message with the configured StaffGen prefix. */
    public void tell(CommandSender s, String text) {
        s.sendMessage(title() + text);
    }

    /** Return the styled StaffGen prefix. */
    public String title() {
        return settings.title();
    }

    /** Return the currently published settings snapshot. */
    public YamlConfiguration config() {
        return settings.config();
    }

    /** Expose role definitions used by permissions and rank checks. */
    public ConfigurationSection roles() {
        return config().getConfigurationSection("roles");
    }

    /** Expose the configured GUI buttons indexed by action. */
    public ConfigurationSection menuItems() {
        return config().getConfigurationSection("menu");
    }

    /** Delegate last-logout inspection to the snapshot feature. */
    public void inspectOffline(Player viewer, OfflinePlayer target, boolean ender) {
        offline.inspect(viewer, target, ender);
    }

    /** Read the player's active mute without touching persistent storage. */
    public boolean muted(Player p) {
        return book.active(p.getUniqueId(), "mute").isPresent();
    }

    /** Check whether normal chat from this frozen player must be delivered privately. */
    public boolean privateFreezeChat(Player player) {
        return config().getBoolean("warden-tools.freeze.chat-to-staff", true)
                && book.active(player.getUniqueId(), "freeze").isPresent();
    }

    /** Record who performed an administrative action and on which target. */
    public void audit(CommandSender s, String action, UUID target) {
        activity.audit(s, action, target);
    }

    /** Handle an authorized private message for optional monitoring. */
    public void privateMessage(Player from, Player to, String text) {
        activity.privateMessage(from, to, text);
    }

    /** Find the latest persisted rank assignment. */
    public String role(UUID id) {
        return book.latest(id, "rank").map(CaseBook.Entry::reason).orElse("none");
    }

    /** Provide configured, trusted rank markup for chat and GUI titles. */
    public String rankLabel(CommandSender sender) {
        if (!(sender instanceof Player player))
            return config().getString("warden-chat.console", "CONSOLE");
        String role =
                roles().getKeys(false).stream()
                        .filter(name -> memberOf(sender, name, role(player.getUniqueId())))
                        .max(Comparator.comparingInt(name -> roles().getInt(name + ".level")))
                        .orElse("none");
        return roleLabel(role);
    }

    /** Render the same configured label for both online and stored staff members. */
    public String roleLabel(String role) {
        if (role.equals("owner")) return config().getString("warden-chat.owner", "Owner");
        if (role.equals("none")) return config().getString("warden-chat.member", "Member");
        return config().getString(
                        "warden-chat.roles." + role,
                        config().getString("warden-gui.ranks." + role + ".name", role));
    }

    /** Expose the activity reader used by player check and staff panels. */
    public ActivityMonitor activity() {
        return activity;
    }

    /** Provide case queries to presentation components. */
    public CaseBook cases() {
        return book;
    }

    /** Return the original menus backed by the shared command gate. */
    public WardenMenus wardenMenus() {
        return wardenMenus;
    }

    /** Submit a confirmed report through the shared cooldown and case writer. */
    public void submitReport(
            Player reporter, UUID subject, String category, String type, String reason) {
        moderation.submitReport(reporter, subject, category, type, reason);
    }

    /** Open the frozen-player screen after the case is committed. */
    public void showFreeze(Player target) {
        tools.showFreeze(target);
    }

    /** Remove the freeze notification after a committed reversal. */
    public void clearFreeze(Player target) {
        tools.clearFreeze(target);
    }

    /** Check the stored assignment or an explicitly granted role permission. */
    private boolean memberOf(CommandSender s, String role, String assigned) {
        String node = "staffgen.role." + role;
        return role.equals(assigned) || s.isPermissionSet(node) && s.hasPermission(node);
    }

    /** Format the configured help line for the underlying action. */
    private String commandUsage(String action) {
        return format(
                config().getString("command-usage." + action, usage.getOrDefault(action, "")));
    }

    /** Resolve configured subcommand names before checking permissions or restrictions. */
    public String actionName(String typed) {
        String key = typed.toLowerCase(Locale.ROOT);
        if (usage.containsKey(key)) return key;
        return config().getString("aliases." + key, key);
    }

    /** Apply disabled actions, explicit permission overrides and role grants in order. */
    public boolean allowed(CommandSender s, String action) {
        if (config().getStringList("disabled-actions").contains(action)) return false;
        if (s instanceof ConsoleCommandSender) return true;
        String node = "staffgen." + action;
        if (s.isPermissionSet(node)) return s.hasPermission(node);
        String assigned = s instanceof Player p ? role(p.getUniqueId()) : "none";
        for (String role : roles().getKeys(false)) {
            if (memberOf(s, role, assigned)
                    && roles().getStringList(role + ".actions").contains(action)) return true;
        }
        // Unknown permissions default to OP on some servers; only declared defaults are relevant.
        return Bukkit.getPluginManager().getPermission(node) != null && s.hasPermission(node);
    }

    /** Return the highest matching staff rank level for this sender. */
    public int rank(CommandSender s) {
        if (s instanceof ConsoleCommandSender) return Integer.MAX_VALUE;
        String assigned = s instanceof Player p ? role(p.getUniqueId()) : "none";
        return roles().getKeys(false).stream()
                .filter(r -> memberOf(s, r, assigned))
                .mapToInt(r -> roles().getInt(r + ".level"))
                .max()
                .orElse(0);
    }

    /** Keep saved rank protection active even when the target has logged out. */
    public int targetRank(OfflinePlayer target) {
        Player online = target.getPlayer();
        return online == null
                ? roles().getInt(role(target.getUniqueId()) + ".level")
                : rank(online);
    }

    /** Resolve a known player name without exposing vanished online players. */
    public OfflinePlayer target(CommandSender s, String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null && (!(s instanceof Player viewer) || viewer.canSee(online)))
            return online;
        UUID id = players.get(name.toLowerCase(Locale.ROOT));
        if (id == null || online != null) throw new IllegalArgumentException("unknown-player");
        return Bukkit.getOfflinePlayer(id);
    }

    /**
     * Offline integrations cannot guarantee a current external rank. Console can review offline
     * sanctions.
     */
    public void protect(CommandSender sender, OfflinePlayer target) {
        if (sender instanceof ConsoleCommandSender) return;
        Player player = target.getPlayer();
        if (player == null) throw new IllegalArgumentException("offline-protected");
        if (player.hasPermission("staffgen.protected") || rank(player) > rank(sender))
            throw new IllegalArgumentException("protected");
    }

    /** Store the case and run its side effects after persistence succeeds. */
    public void save(
            CommandSender s,
            String kind,
            UUID target,
            String reason,
            long expires,
            UUID parent,
            Runnable success) {
        save(s, kind, target, reason, expires, parent, success, () -> {});
    }

    /** Dispatch a committed case or report a failed write on the server thread. */
    public void save(
            CommandSender s,
            String kind,
            UUID target,
            String reason,
            long expires,
            UUID parent,
            Runnable success,
            Runnable onFailure) {
        var e =
                new CaseBook.Entry(
                        UUID.randomUUID(),
                        target,
                        s instanceof Player p ? p.getUniqueId().toString() : s.getName(),
                        kind,
                        reason,
                        System.currentTimeMillis(),
                        expires,
                        parent);
        book.append(e)
                .whenComplete(
                        (unused, failure) -> {
                            if (!isEnabled()) return;
                            Bukkit.getScheduler()
                                    .runTask(
                                            this,
                                            () -> {
                                                if (failure != null) {
                                                    onFailure.run();
                                                    tell(s, tr("error"));
                                                    getLogger()
                                                            .warning(
                                                                    "Could not record "
                                                                            + kind
                                                                            + " case "
                                                                            + e.id());
                                                    return;
                                                }
                                                tell(s, tr("saved", "id", e.id().toString()));
                                                if (success != null) success.run();
                                            });
                        });
    }

    /** Remove an obsolete name without scanning the entire player directory on every login. */
    private void remember(OfflinePlayer player) {
        String name = player.getName();
        if (name == null) return;
        String normalized = name.toLowerCase(Locale.ROOT);
        UUID id = player.getUniqueId();
        String previous = lastNames.put(id, normalized);
        if (previous != null) players.remove(previous, id);
        players.put(normalized, id);
    }

    /** Restore event-specific player state when this session starts. */
    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        remember(p);
    }

    /** Reject a login while the player has an active ban. */
    @EventHandler
    public void login(AsyncPlayerPreLoginEvent event) {
        book.active(event.getUniqueId(), "ban")
                .ifPresent(
                        entry ->
                                event.disallow(
                                        AsyncPlayerPreLoginEvent.Result.KICK_BANNED,
                                        entry.reason()));
    }
}
