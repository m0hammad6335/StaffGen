package ir.devwebs.staffgen.config;

import ir.devwebs.staffgen.command.CommandInput;
import ir.devwebs.staffgen.compat.ServerPresentation;
import ir.devwebs.staffgen.storage.StorageSettings;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Validated settings shared by commands, GUI and server events. */
public record StaffSettings(YamlConfiguration config, Map<String, String> messages, String title) {
    /** Build the replacement settings without publishing any changes on a validation error. */
    public static StaffSettings read(JavaPlugin plugin, StaffSettings previous) throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.load(new File(plugin.getDataFolder(), "config.yml"));
        try (var in =
                new InputStreamReader(
                        Objects.requireNonNull(plugin.getResource("config.yml")),
                        StandardCharsets.UTF_8)) {
            YamlConfiguration defaults = YamlConfiguration.loadConfiguration(in);
            // Keep an explicit rank ladder and preset list intact on existing installs.
            Set<String> wholeSections = new HashSet<>();
            for (String section : List.of("roles", "presets", "menu"))
                if (config.isSet(section)) wholeSections.add(section);
            for (String path : defaults.getKeys(true)) {
                String root = path.split("\\.", 2)[0];
                if (wholeSections.contains(root) || config.isSet(path)) continue;
                if (defaults.isConfigurationSection(path)) config.createSection(path);
                else config.set(path, defaults.get(path));
            }
        }
        FeatureFiles.load(plugin, config);
        StorageSettings.validate(config);
        if (previous != null && !StorageSettings.same(previous.config(), config))
            throw new IllegalArgumentException("restart-storage");
        ConfigurationSection roles = config.getConfigurationSection("roles");
        if (roles == null
                || !config.isConfigurationSection("menu")
                || !config.isInt("page-size")
                || config.getInt("page-size") < 1
                || config.getInt("page-size") > 100
                || !config.isInt("request-cooldown-seconds")
                || config.getInt("request-cooldown-seconds") < 0
                || !Set.of("silent", "public")
                        .contains(config.getString("punishments.default-mode", "silent")))
            throw new IllegalArgumentException("invalid-config");
        Set<Integer> levels = new HashSet<>();
        for (String role : roles.getKeys(false)) {
            int level = roles.getInt(role + ".level", 0);
            if (role.equals("none")
                    || !role.matches("[a-z0-9_-]+")
                    || level < 1
                    || !levels.add(level)
                    || !roles.isList(role + ".actions"))
                throw new IllegalArgumentException("invalid-role");
        }
        if (!config.isBoolean("history.enabled")
                || !config.isBoolean("history.on-join")
                || !config.isBoolean("history.on-quit")
                || !config.isBoolean("history.skip-unchanged")
                || !bounded(config, "history.retention-days", 1, 365)
                || !bounded(config, "history.max-per-player", 1, 512)
                || !bounded(config, "history.max-kib", 16, 2048)
                || !bounded(config, "history.interval-minutes", 0, 1440)
                || !bounded(config, "reports-per-day", 0, 1000))
            throw new IllegalArgumentException("Invalid feature configuration");
        for (String kind : List.of("ban", "mute")) {
            var presets = config.getConfigurationSection("presets." + kind);
            if (presets != null)
                for (String name : presets.getKeys(false)) {
                    CommandInput.duration(presets.getString(name + ".duration", "perm"));
                    for (String step : presets.getStringList(name + ".repeat-durations"))
                        CommandInput.duration(step);
                    String reason = presets.getString(name + ".reason", "");
                    if (!name.matches("[a-zA-Z0-9_-]+")
                            || reason.isBlank()
                            || reason.length() > 2048)
                        throw new IllegalArgumentException("invalid-preset");
                }
        }
        Map<String, String> messages = new HashMap<>();
        for (String name : List.of("messages.yml", "messages-team.yml")) {
            try (var bundled =
                    new InputStreamReader(
                            Objects.requireNonNull(plugin.getResource(name)),
                            StandardCharsets.UTF_8)) {
                var defaults = YamlConfiguration.loadConfiguration(bundled);
                for (String key : defaults.getKeys(true))
                    if (defaults.isString(key)) messages.put(key, defaults.getString(key));
            }
            File file = new File(plugin.getDataFolder(), name);
            if (!file.isFile()) continue;
            YamlConfiguration translations = new YamlConfiguration();
            translations.load(file);
            for (String key : translations.getKeys(true))
                if (translations.isString(key)) messages.put(key, translations.getString(key));
        }
        // Older deployments customized these basic strings in config.yml.
        ConfigurationSection overrides = config.getConfigurationSection("messages");
        if (overrides != null)
            for (String key : overrides.getKeys(false))
                if (overrides.isString(key)) messages.put(key, overrides.getString(key));
        String title =
                ServerPresentation.color(config.getString("theme.staff"))
                        + "Staff"
                        + ServerPresentation.color(config.getString("theme.gen"))
                        + "Gen "
                        + ServerPresentation.color(config.getString("theme.accent"))
                        + "» §r";
        return new StaffSettings(config, Map.copyOf(messages), title);
    }

    /** Validate a configured integer before it is used as a queue, retention or size limit. */
    private static boolean bounded(YamlConfiguration config, String path, int min, int max) {
        return config.isInt(path) && config.getInt(path) >= min && config.getInt(path) <= max;
    }
}
