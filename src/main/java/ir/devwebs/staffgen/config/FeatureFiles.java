package ir.devwebs.staffgen.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Loads each feature's settings into the same validated configuration snapshot. */
public final class FeatureFiles {
    private static final Map<String, Set<String>> FILES =
            Map.ofEntries(
                    Map.entry("gui/staff.yml", Set.of("gui-title", "menu", "warden-layout")),
                    Map.entry("gui/warden.yml", Set.of("warden-gui")),
                    Map.entry(
                            "cmd/commands.yml",
                            Set.of("aliases", "command-usage", "disabled-actions")),
                    Map.entry(
                            "features/moderation/config.yml",
                            Set.of(
                                    "presets",
                                    "punishments",
                                    "request-cooldown-seconds",
                                    "reports-per-day")),
                    Map.entry("features/moderation/warden.yml", Set.of("warden-policy")),
                    Map.entry(
                            "features/moderation/messages.yml", Set.of("warden-sanction-messages")),
                    Map.entry("features/moderation/prompts.yml", Set.of("warden-prompts")),
                    Map.entry("features/report/config.yml", Set.of("report-wizard")),
                    Map.entry("features/team/access.yml", Set.of("warden-access")),
                    Map.entry("features/team/shards.yml", Set.of("staff-shards")),
                    Map.entry("features/team/reset.yml", Set.of("staff-reset")),
                    Map.entry("features/team/activity.yml", Set.of("staff-metrics")),
                    Map.entry("features/tools/alts.yml", Set.of("staff-alts")),
                    Map.entry(
                            "features/tools/config.yml",
                            Set.of(
                                    "freeze-allowed-actions",
                                    "freeze-ban-on-quit",
                                    "freeze-quit-reason")),
                    Map.entry("features/tools/warden.yml", Set.of("warden-tools")),
                    Map.entry(
                            "features/chat/config.yml",
                            Set.of("chat-layout", "muted-blocked-commands")),
                    Map.entry("features/chat/warden.yml", Set.of("warden-chat")),
                    Map.entry("features/invhistory/config.yml", Set.of("history")),
                    Map.entry("features/invhistory/gui.yml", Set.of("history-gui")));

    /** Keep feature loading independent of any plugin instance. */
    private FeatureFiles() {}

    /** Install missing files and merge only the keys owned by each feature. */
    public static void load(JavaPlugin plugin, YamlConfiguration merged) throws Exception {
        for (var entry : FILES.entrySet()) {
            String name = entry.getKey();
            File file = new File(plugin.getDataFolder(), name);
            if (!file.isFile()) plugin.saveResource(name, false);
            var feature = new YamlConfiguration();
            feature.load(file);
            try (var reader =
                    new InputStreamReader(
                            Objects.requireNonNull(plugin.getResource(name)),
                            StandardCharsets.UTF_8)) {
                var defaults = YamlConfiguration.loadConfiguration(reader);
                for (String path : defaults.getKeys(true)) {
                    if (!defaults.isConfigurationSection(path) && !merged.isSet(path))
                        merged.set(path, defaults.get(path));
                }
            }
            for (String root : feature.getKeys(false)) {
                if (!entry.getValue().contains(root)) {
                    throw new IllegalArgumentException(
                            "Unexpected option in " + name + ": " + root);
                }
            }
            for (String path : feature.getKeys(true)) {
                if (!feature.isConfigurationSection(path)) merged.set(path, feature.get(path));
            }
        }
        for (String path : List.of("report-wizard.categories", "report-wizard.player-types")) {
            var section = merged.getConfigurationSection(path);
            if (section == null) throw new IllegalArgumentException("Invalid report menu: " + path);
            for (String key : section.getKeys(false)) {
                if (!key.matches("[a-z][a-z0-9_-]{0,31}") || !section.isConfigurationSection(key))
                    throw new IllegalArgumentException("Invalid report option: " + key);
            }
        }
        var aliases = merged.getConfigurationSection("aliases");
        if (aliases != null) {
            for (String key : aliases.getKeys(false)) {
                String action = aliases.getString(key, "");
                if (!List.of(key, action).stream()
                        .allMatch(value -> value.matches("[a-z][a-z0-9_-]{0,31}"))) {
                    throw new IllegalArgumentException("Invalid command alias: " + key);
                }
            }
        }
    }
}
