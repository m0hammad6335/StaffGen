package ir.devwebs.staffgen.feature.moderation;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.command.CommandInput;

import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/** Shared preset catalog, rank checks and repeat timing for commands and inventory views. */
public final class PresetPolicy {
    private final StaffGen plugin;

    /** Read policy from the currently published settings when a player uses a preset. */
    public PresetPolicy(StaffGen plugin) {
        this.plugin = plugin;
    }

    /** Return the original preset order for each sanction menu. */
    public ConfigurationSection list(String kind) {
        if (plugin.config().getBoolean("warden-policy.enabled", true))
            return plugin.config().getConfigurationSection("warden-policy.presets." + kind);
        return plugin.config().getConfigurationSection("presets." + kind);
    }

    /** Prefer the active catalog, retaining existing custom IDs from previous releases. */
    public ConfigurationSection get(String kind, String id) {
        if (!id.matches("[a-zA-Z0-9_-]+")) throw new IllegalArgumentException("unknown-preset");
        ConfigurationSection catalog = list(kind);
        ConfigurationSection value = catalog == null ? null : catalog.getConfigurationSection(id);
        if (value != null) return value;
        value = plugin.config().getConfigurationSection("presets." + kind + "." + id);
        if (value == null) throw new IllegalArgumentException("unknown-preset");
        return value;
    }

    /** Match the original bare ID, duration or label, as well as an explicit StaffGen ID. */
    public ConfigurationSection resolve(String kind, String token) {
        if (token.startsWith("@")) return get(kind, token.substring(1).toLowerCase(Locale.ROOT));
        ConfigurationSection catalog = list(kind);
        if (catalog == null) return null;
        String key = token.toLowerCase(Locale.ROOT);
        if (key.matches("[a-z0-9_-]+")) {
            var exact = catalog.getConfigurationSection(key);
            if (exact != null) return exact;
        }
        for (String id : catalog.getKeys(false)) {
            var preset = catalog.getConfigurationSection(id);
            if (preset == null) continue;
            if (preset.getString("time", "").equalsIgnoreCase(token)) return preset;
        }
        for (String id : catalog.getKeys(false)) {
            var preset = catalog.getConfigurationSection(id);
            if (preset != null && preset.getString("name", "").equalsIgnoreCase(token))
                return preset;
        }
        return null;
    }

    /** Map an original access rank to a configured StaffGen rank threshold. */
    public boolean allowed(CommandSender sender, ConfigurationSection preset) {
        String rank = preset.getString("rank", "");
        if (rank.isEmpty()) return true;
        int level =
                plugin.roles()
                        .getInt(
                                rank + ".level",
                                plugin.config()
                                        .getInt(
                                                "warden-policy.minimum-preset-levels." + rank,
                                                Integer.MAX_VALUE));
        return plugin.rank(sender) >= level;
    }

    /** Resolve the configured name of a preset, with an optional operator-supplied reason. */
    public String reason(ConfigurationSection preset, String custom) {
        String name = preset.getString("name", preset.getString("reason", "Moderation"));
        if (!preset.getBoolean("ask-reason", false)) return name;
        if (custom.isBlank()) throw new IllegalArgumentException("need-reason");
        String resolved = name.replace("{reason}", custom);
        if (resolved.length() > 2048) throw new IllegalArgumentException("invalid-text");
        return resolved;
    }

    /** Read the original duration value or the previous StaffGen duration key. */
    public long base(String kind, ConfigurationSection preset) {
        return kind.equals("kick")
                ? 0
                : CommandInput.duration(
                        preset.getString("time", preset.getString("duration", "perm")));
    }

    /** Count committed offenses for this preset, excluding explicit revocations. */
    public long repeats(UUID player, String kind, ConfigurationSection preset, String reason) {
        return plugin.cases()
                .count(
                        entry ->
                                entry.player().equals(player)
                                        && entry.kind().equals(kind)
                                        && plugin.cases().visibleSanction(entry)
                                        && Objects.equals(entry.reason(), reason)
                                        && plugin.cases().closure(entry.id()) == null);
    }

    /** Apply explicit steps before using the WardenMc doubling rule and its upper bound. */
    public long duration(String kind, ConfigurationSection preset, long repeats) {
        if (kind.equals("kick")) return 0;
        List<String> steps = preset.getStringList("steps");
        if (!steps.isEmpty())
            return CommandInput.duration(steps.get((int) Math.min(repeats, steps.size() - 1)));
        steps = preset.getStringList("repeat-durations");
        if (!steps.isEmpty() && repeats > 0)
            return CommandInput.duration(steps.get((int) Math.min(repeats - 1, steps.size() - 1)));
        long duration = base(kind, preset);
        if (duration == 0
                || !preset.isSet("time")
                || !preset.getBoolean("double", true)
                || !plugin.config().getBoolean("warden-policy.double-on-repeat", true))
            return duration;
        long cap =
                CommandInput.duration(plugin.config().getString("warden-policy.max-time", "365d"));
        if (cap == 0) cap = Long.MAX_VALUE / 2;
        for (long step = 0; step < repeats && duration < cap; step++)
            duration = duration > cap / 2 ? cap : duration * 2;
        return Math.min(duration, cap);
    }

    /** Display the preset duration in the same time units as the staff menu. */
    public String display(long millis) {
        if (millis == 0)
            return plugin.config().getString("warden-gui.words.permanent", "Permanent");
        Duration time = Duration.ofMillis(millis);
        long seconds = time.getSeconds();
        if (seconds % 86400 == 0) return seconds / 86400 + "d";
        if (seconds % 3600 == 0) return seconds / 3600 + "h";
        if (seconds % 60 == 0) return seconds / 60 + "m";
        return seconds + "s";
    }
}
