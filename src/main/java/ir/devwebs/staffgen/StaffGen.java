package ir.devwebs.staffgen;

import ir.devwebs.staffgen.activity.ActivityMonitor;
import ir.devwebs.staffgen.activity.AltDirectory;
import ir.devwebs.staffgen.command.CommandInput;
import ir.devwebs.staffgen.config.StaffSettings;
import ir.devwebs.staffgen.config.WardenConfigEditor;
import ir.devwebs.staffgen.feature.chat.StaffChat;
import ir.devwebs.staffgen.feature.invhistory.OfflineInventories;
import ir.devwebs.staffgen.feature.invhistory.PaperOfflineInventories;
import ir.devwebs.staffgen.feature.moderation.Moderation;
import ir.devwebs.staffgen.feature.moderation.PresetPolicy;
import ir.devwebs.staffgen.feature.moderation.SanctionDisplay;
import ir.devwebs.staffgen.feature.team.StaffMetrics;
import ir.devwebs.staffgen.feature.team.StaffShards;
import ir.devwebs.staffgen.feature.team.TeamExtras;
import ir.devwebs.staffgen.feature.tools.StaffMode;
import ir.devwebs.staffgen.feature.tools.StaffTools;
import ir.devwebs.staffgen.gui.StaffMenu;
import ir.devwebs.staffgen.gui.WardenMenus;
import ir.devwebs.staffgen.integration.StaffLuckPerms;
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
        "unban <player> [reason]",
        "unmute <player> [reason]",
        "unwarn <player|case-id> [case-id] [reason]",
        "undo <player|case-id> [kind] [case-id] [reason]",
        "history <player> [page]",
        "bans [page]",
        "mutes [page]",
        "punish <player>",
        "note <player> <text>",
        "notes <player> [page]",
        "delnote <case-id> <reason>",
        "report [player reason]",
        "appeal <message>",
        "appeals [page|accept|deny] [case-id] [note]",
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
        "staffonline [page]",
        "seen <player>",
        "rankpicker <player>",
        "logmenu",
        "access [page]",
        "reset <player>",
        "shards [player amount]",
        "settings",
        "config <path> [value]",
        "setup-lp",
        "stats [player]",
        "top",
        "announce [chat|title|bossbar] [r:<rank>] <message>",
        "alert <message>",
        "pin [message|clear]",
        "duty",
        "vanish [on|off|list|check|onall|offall|player] [player]",
        "tp <player> [destination]",
        "tphere <player>",
        "rtp",
        "freeze <player|all|world|region> [name or reason]",
        "unfreeze <player|all|world|region> [name or reason]",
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
        "logs [category] [player] [YYYY-MM-DD]",
        "chats <player> [YYYY-MM-DD]",
        "commands <player> [YYYY-MM-DD]",
        "logins <player> [YYYY-MM-DD]",
        "spy",
        "cmdspy",
        "alts <player>",
        "cps <player>",
        "reach <player>"
    };
    private final Map<String, String> usage = new LinkedHashMap<>();
    private static final java.util.regex.Pattern PLACEHOLDERS =
            java.util.regex.Pattern.compile("\\{([a-zA-Z0-9_-]+)\\}");
    private final Map<UUID, String> lastNames = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, UUID> players = new HashMap<>();
    private volatile StaffSettings settings;
    private CaseBook book;
    private StaffChat chat;
    private Moderation moderation;
    private SanctionDisplay sanctionDisplay;
    private StaffTools tools;
    private StaffMode staffMode;
    private TeamExtras team;
    private StaffShards shards;
    private StaffMetrics metrics;
    private ActivityMonitor activity;
    private AltDirectory alts;
    private OfflineInventories offline;
    private PaperOfflineInventories nativeOffline;
    private WardenMenus wardenMenus;
    private WardenConfigEditor configEditor;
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
            shards = new StaffShards(this);
            metrics = new StaffMetrics(this);
            for (String command : HELP) usage.put(command.split(" ")[0], "/sg " + command);
            for (OfflinePlayer player : Bukkit.getOfflinePlayers()) {
                if (player.getName() != null) remember(player);
            }
            activity = new ActivityMonitor(this, this::allowed);
            alts = new AltDirectory(this);
            offline = new OfflineInventories(this);
            nativeOffline = new PaperOfflineInventories(this);
            if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI"))
                removeExpansion = StaffPlaceholders.install(this, book);
            chat = new StaffChat(this);
            sanctionDisplay = new SanctionDisplay(this);
            moderation = new Moderation(this, book);
            wardenMenus = new WardenMenus(this);
            configEditor = new WardenConfigEditor(this);
            tools = new StaffTools(this, book);
            staffMode = new StaffMode(this, tools);
            team = new TeamExtras(this, book);
            for (Listener listener :
                    List.of(
                            this,
                            activity,
                            alts,
                            offline,
                            nativeOffline,
                            chat,
                            tools,
                            tools.inventoryListener(),
                            team,
                            metrics,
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
            StaffMenu.closeAll();
            if (nativeOffline != null) nativeOffline.shutdown();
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
            if (action.equals("profile")
                    && args.length > 1
                    && (!(sender instanceof Player p) || !p.getName().equalsIgnoreCase(args[1]))
                    && !allowed(sender, action + ".others"))
                throw new IllegalArgumentException("denied");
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
                    && Set.of("stafflist", "staffonline").contains(action)) {
                wardenMenus.staffList(p, input.page(1), action);
            } else if (sender instanceof Player p
                    && action.equals("logs")
                    && (args.length == 1 || !args[1].matches("\\d{4}-\\d{2}-\\d{2}"))) {
                if (args.length == 1) wardenMenus.logCategories(p);
                else {
                    OfflinePlayer target =
                            args.length < 3 || Set.of("all", "*", "-").contains(args[2])
                                    ? null
                                    : target(sender, args[2]);
                    java.time.LocalDate date;
                    try {
                        date =
                                args.length < 4
                                        ? java.time.LocalDate.now(java.time.ZoneOffset.UTC)
                                        : java.time.LocalDate.parse(args[3]);
                    } catch (java.time.format.DateTimeParseException invalid) {
                        throw new IllegalArgumentException("history-invalid-date");
                    }
                    activity.staffLog(p, args[1], target, date);
                }
            } else if (ActivityMonitor.COMMANDS.contains(action))
                activity.execute(sender, action, args);
            else if (StaffChat.COMMANDS.contains(action)) chat.execute(input);
            else if (StaffTools.COMMANDS.contains(action)) tools.execute(input);
            else if (Set.of("group", "profile", "stats", "top", "announce", "pin", "alert")
                    .contains(action)) team.execute(sender, action, args);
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
                    case "chats", "commands", "logins" -> {
                        Player viewer = input.player();
                        OfflinePlayer subject = target(viewer, input.word(1));
                        if (args.length < 3) activity.playerLog(viewer, subject, action);
                        else {
                            try {
                                activity.playerLog(
                                        viewer,
                                        subject,
                                        action,
                                        java.time.LocalDate.parse(args[2]));
                            } catch (java.time.format.DateTimeParseException invalid) {
                                throw new IllegalArgumentException("history-invalid-date");
                            }
                        }
                    }
                    case "access" -> wardenMenus.access(input.player(), input.page(1));
                    case "setup-lp" -> new StaffLuckPerms(this).setup(sender);
                    case "reset" ->
                            wardenMenus.reset(input.player(), target(sender, input.word(1)));
                    case "shards" -> shards.execute(input);
                    case "settings" -> wardenMenus.settings(input.player());
                    case "config" -> {
                        String path = input.word(1);
                        if (args.length > 2) {
                            configEditor.edit(sender, path, input.text(2));
                            tell(sender, tr("reloaded"));
                        } else {
                            Object value = configEditor.read(path);
                            if (!(value instanceof String
                                    || value instanceof Number
                                    || value instanceof Boolean
                                    || value instanceof List<?>))
                                throw new IllegalArgumentException("invalid-input");
                            tell(
                                    sender,
                                    tr("config-value", "key", path, "value", value.toString()));
                        }
                    }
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
                            reloadStaffSettings();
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

    /** Validate every changed file before publishing replacements to live features. */
    public void reloadStaffSettings() throws Exception {
        StaffSettings replacement = StaffSettings.read(this, settings);
        Runnable inventorySettings = offline.prepareReload();
        Runnable activitySettings = activity.prepareReload();
        settings = replacement;
        inventorySettings.run();
        activitySettings.run();
    }

    /**
     * Restrict permission threshold editing to ranks strictly above the current and new threshold.
     */
    public boolean mayChangeThreshold(CommandSender sender, String node, String rank) {
        if (!node.matches("[a-z0-9-]+") || !config().isSet("warden-gui.access." + node))
            return false;
        int next = config().getInt("warden-gui.ranks." + rank + ".level");
        if (next < 1 || !config().getBoolean("warden-gui.ranks." + rank + ".staff", true))
            return false;
        if (sender instanceof ConsoleCommandSender) return true;
        if (!(sender instanceof Player player)) return false;
        int level = sourceLevel(player);
        String current = config().getString("warden-gui.access." + node, "owner");
        int required = config().getInt("warden-gui.ranks." + current + ".level", 15);
        return level == 15 || level > Math.max(required, next);
    }

    /** Resolve canonical WardenMC rank independent of legacy server-specific numeric levels. */
    private int sourceLevel(Player player) {
        String assigned = role(player.getUniqueId());
        return roles().getKeys(false).stream()
                .filter(role -> memberOf(player, role, assigned))
                .mapToInt(
                        role ->
                                config().getInt(
                                                "warden-gui.ranks."
                                                        + (role.equals("moderator") ? "mod" : role)
                                                        + ".level"))
                .max()
                .orElse(0);
    }

    /** Compare configured source rank requirements for actor-specific permissions. */
    public boolean hasSourceRank(CommandSender sender, String role) {
        return sender instanceof ConsoleCommandSender
                || sender instanceof Player player
                        && sourceLevel(player)
                                >= config().getInt(
                                                "warden-gui.ranks." + role + ".level",
                                                Integer.MAX_VALUE);
    }

    /** Combine a menu button's configured minimum with its underlying command permission. */
    public boolean allowedButton(Player player, String menu, String button, String action) {
        if (!allowed(player, action)) return false;
        String minimum =
                config().getString("warden-gui.menus." + menu + ".buttons." + button + ".min-rank");
        return minimum == null
                || sourceLevel(player)
                        >= config().getInt(
                                        "warden-gui.ranks." + minimum + ".level",
                                        Integer.MAX_VALUE);
    }

    /** Expose the staff presentation editor to the configured admin menus. */
    public WardenConfigEditor configEditor() {
        return configEditor;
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

    /** Render configured labels alongside player data that must remain plain text. */
    public String trStyled(String key, Map<String, String> labels, String... pairs) {
        String template = settings.messages().getOrDefault(key, key);
        for (var label : labels.entrySet()) {
            template = template.replace("{" + label.getKey() + "}", label.getValue());
        }
        return format(template, pairs);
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
        if (!nativeOffline.open(viewer, target, ender)) offline.inspect(viewer, target, ender);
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

    /** Check whether this player's ordinary chat is currently routed to a group. */
    public boolean privateGroupChat(Player player) {
        return team.groupChat(player);
    }

    /** Deliver group text after returning to the server thread. */
    public void sendGroupChat(Player player, String text) {
        team.routeGroupChat(player, text);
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
        String assigned = book.latest(id, "rank").map(CaseBook.Entry::reason).orElse("none");
        if (assigned.equals("moderator")
                && !roles().isConfigurationSection("moderator")
                && roles().isConfigurationSection("mod")) return "mod";
        return assigned;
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

    /** Expose staff-only connection correlation to check screens and commands. */
    public AltDirectory alts() {
        return alts;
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

    /** Apply report category and appeal access at every staff view. */
    public boolean mayReview(CommandSender sender, CaseBook.Entry entry) {
        return moderation.mayReview(sender, entry);
    }

    /** Forward a history click with the case ID that was present in the menu. */
    public void revokeFromHistory(Player viewer, UUID id, String action) {
        moderation.revokeFromHistory(viewer, id, action);
    }

    /** Reuse one presentation service for live sanctions and connection screens. */
    public SanctionDisplay sanctionDisplay() {
        return sanctionDisplay;
    }

    /** Resolve cached names without calling the Bukkit player API during an async login check. */
    public String cachedActorName(String actor) {
        try {
            return lastNames.getOrDefault(UUID.fromString(actor), actor);
        } catch (IllegalArgumentException notUuid) {
            return actor;
        }
    }

    /** Expose the durable staff points service to staff menus. */
    public StaffShards shards() {
        return shards;
    }

    /** Expose rating and activity services to staff and report screens. */
    public StaffMetrics metrics() {
        return metrics;
    }

    /** Apply the confirmed punishment reset through the moderation service. */
    public void resetPunishments(Player viewer, OfflinePlayer target, Runnable success) {
        moderation.resetPunishments(viewer, target, success);
    }

    /** Submit a GUI sanction with its optional evidence attached to the committed case. */
    public void executePreset(
            Player viewer,
            OfflinePlayer target,
            String kind,
            String preset,
            String mode,
            String reason,
            String evidence) {
        moderation.applyPreset(viewer, target, kind, preset, mode, reason, evidence);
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
        String source = sourceAccessNode(action);
        if (s instanceof Player viewer
                && source != null
                && book.hasAccessOverride(viewer.getUniqueId(), source)) return true;
        String assigned = s instanceof Player p ? role(p.getUniqueId()) : "none";
        for (String role : roles().getKeys(false)) {
            if (memberOf(s, role, assigned)
                    && (roles().getStringList(role + ".actions").contains(action)
                            || sourceRoleAllows(role, action))) return true;
        }
        // Unknown permissions default to OP on some servers; only declared defaults are relevant.
        return Bukkit.getPluginManager().getPermission(node) != null && s.hasPermission(node);
    }

    /** Resolve the source access node for this command or sub-action. */
    private String sourceAccessNode(String action) {
        return config().getBoolean("warden-access.enabled", true)
                ? config().getString("warden-access.nodes." + action.replace('.', '-'))
                : null;
    }

    /** Let a senior reviewer grant or revoke an explicitly selected source node. */
    public void editAccessOverride(
            Player actor, String node, String name, boolean grant, Runnable success) {
        String threshold = config().getString("warden-gui.access." + node, "owner");
        if (!allowed(actor, "access") || !mayChangeThreshold(actor, node, threshold))
            throw new IllegalArgumentException("denied");
        OfflinePlayer subject = target(actor, name);
        protect(actor, subject);
        if (subject.getUniqueId().equals(actor.getUniqueId()))
            throw new IllegalArgumentException("protected");
        save(actor, "access-override", subject.getUniqueId(), node + "|" + grant, 0, null, success);
    }

    /** Apply the original rank thresholds using canonical role IDs, including the legacy mod ID. */
    private boolean sourceRoleAllows(String role, String action) {
        String node = sourceAccessNode(action);
        if (node == null) return false;
        String required = config().getString("warden-gui.access." + node, "owner");
        if (required.isBlank()) required = "owner";
        String canonical = role.equals("moderator") ? "mod" : role;
        int level = config().getInt("warden-gui.ranks." + canonical + ".level");
        int minimum = config().getInt("warden-gui.ranks." + required + ".level", Integer.MAX_VALUE);
        return level >= minimum;
    }

    /** Identify the roles listed as staff in the original ladder. */
    public boolean isStaff(Player player) {
        String assigned = role(player.getUniqueId());
        return roles().getKeys(false).stream()
                .anyMatch(
                        role ->
                                roles().getBoolean(role + ".staff", true)
                                        && memberOf(player, role, assigned));
    }

    /** Identify offline special ranks that are outside the staff protection hierarchy. */
    public boolean isStaff(OfflinePlayer player) {
        Player online = player.getPlayer();
        return online == null
                ? roles().getBoolean(role(player.getUniqueId()) + ".staff", targetRank(player) > 0)
                : isStaff(online);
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

    /** Enforce the rank limit for online and previously known offline targets. */
    public void protect(CommandSender sender, OfflinePlayer target) {
        if (sender instanceof ConsoleCommandSender) return;
        Player player = target.getPlayer();
        if (player != null && player.hasPermission("staffgen.protected"))
            throw new IllegalArgumentException("protected");
        if (sender instanceof Player actor && actor.getUniqueId().equals(target.getUniqueId()))
            return;
        int level = targetRank(target);
        if (isStaff(target) && level > 0 && level >= rank(sender))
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
        saveCase(
                s,
                kind,
                target,
                reason,
                expires,
                parent,
                entry -> {
                    if (success != null) success.run();
                },
                onFailure);
    }

    /** Deliver the committed case to features that need its identity for follow-up actions. */
    public void saveCase(
            CommandSender s,
            String kind,
            UUID target,
            String reason,
            long expires,
            UUID parent,
            java.util.function.Consumer<CaseBook.Entry> success,
            Runnable onFailure) {
        var e =
                new CaseBook.Entry(
                        UUID.randomUUID(),
                        target,
                        s instanceof Player p ? p.getUniqueId().toString() : s.getName(),
                        kind,
                        reason,
                        book.nextTimestamp(),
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
                                                if (Set.of(
                                                                "ban",
                                                                "mute",
                                                                "warn",
                                                                "kick",
                                                                "unban",
                                                                "unmute",
                                                                "unwarn",
                                                                "freeze",
                                                                "unfreeze",
                                                                "rank",
                                                                "note",
                                                                "staffwarn",
                                                                "report",
                                                                "appeal",
                                                                "shards-adjust",
                                                                "announce")
                                                        .contains(kind)) audit(s, kind, target);
                                                shards.onCommitted(s, e);
                                                success.accept(e);
                                            });
                        });
    }

    /** Remove an obsolete name without scanning the entire player directory on every login. */
    private void remember(OfflinePlayer player) {
        String name = player.getName();
        if (name == null) return;
        String normalized = name.toLowerCase(Locale.ROOT);
        UUID id = player.getUniqueId();
        String previous = lastNames.put(id, name);
        if (previous != null) players.remove(previous.toLowerCase(Locale.ROOT), id);
        players.put(normalized, id);
    }

    /** Restore event-specific player state when this session starts. */
    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        remember(p);
        if (config().getBoolean("warden-policy.notes.join-alert", true)) {
            long notes =
                    book.forTarget(p.getUniqueId()).stream()
                            .filter(row -> row.kind().equals("note") && book.open(row))
                            .count();
            if (notes > 0)
                for (Player staff : Bukkit.getOnlinePlayers())
                    if (staff.canSee(p) && allowed(staff, "notes"))
                        tell(
                                staff,
                                tr(
                                        "notes-join",
                                        "player",
                                        p.getName(),
                                        "count",
                                        Long.toString(notes)));
        }
    }

    /** Reject a login while the player has an active ban. */
    @EventHandler
    public void login(AsyncPlayerPreLoginEvent event) {
        book.active(event.getUniqueId(), "ban")
                .ifPresent(
                        entry ->
                                event.disallow(
                                        AsyncPlayerPreLoginEvent.Result.KICK_BANNED,
                                        sanctionDisplay.screen(entry)));
    }
}
