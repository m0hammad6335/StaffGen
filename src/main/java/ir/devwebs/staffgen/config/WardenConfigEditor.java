package ir.devwebs.staffgen.config;

import ir.devwebs.staffgen.StaffGen;

import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;

/** Edit staff menu settings with rollback on invalid configuration. */
public final class WardenConfigEditor {
    private final StaffGen plugin;

    /** Use the installed menu file, never database credentials or arbitrary paths. */
    public WardenConfigEditor(StaffGen plugin) {
        this.plugin = plugin;
    }

    /** Read a value from the staff presentation document. */
    public Object read(String path) {
        return plugin.config().get(node(path));
    }

    /** Preserve the original value's type and apply the edit only if the configuration reloads. */
    public void edit(CommandSender sender, String path, String input) {
        if (!plugin.allowed(sender, "config") && !plugin.allowed(sender, "settings"))
            throw new IllegalArgumentException("denied");
        if (path.startsWith("ranks.") || path.endsWith(".min-rank"))
            throw new IllegalArgumentException("denied");
        String key = node(path);
        Object before = plugin.config().get(key);
        Object value = convert(before, input);
        if (path.startsWith("access.")) {
            if (!plugin.allowed(sender, "access")
                    || !(value instanceof String rank)
                    || !plugin.mayChangeThreshold(sender, path.substring(7), rank))
                throw new IllegalArgumentException("denied");
        }
        write(key, value);
    }

    /** Apply a guarded rank threshold change from the Access menu. */
    public void editThreshold(CommandSender sender, String key, String rank) {
        if (!plugin.allowed(sender, "access") || !plugin.mayChangeThreshold(sender, key, rank))
            throw new IllegalArgumentException("denied");
        write(node("access." + key), rank);
    }

    /** Store a per-button minimum rank after verifying the authority of the editor. */
    public void editButtonThreshold(
            CommandSender sender, String menu, String button, String source, String rank) {
        if (!plugin.allowed(sender, "access") || !plugin.mayChangeThreshold(sender, source, rank))
            throw new IllegalArgumentException("denied");
        String base = "menus." + menu + ".buttons." + button;
        if (!plugin.config().isConfigurationSection(node(base)))
            throw new IllegalArgumentException("invalid-input");
        write(node(base + ".min-rank"), rank);
    }

    /** Keep visitor input inside the fixed YAML document and simple field names. */
    private static String node(String path) {
        if (!path.matches("[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*") || path.length() > 150)
            throw new IllegalArgumentException("invalid-input");
        return "warden-gui." + path;
    }

    /** Parse only values that already have a plain YAML representation. */
    private static Object convert(Object before, String input) {
        if (before instanceof String) return input;
        if (before instanceof Boolean
                && (input.equalsIgnoreCase("true") || input.equalsIgnoreCase("false")))
            return Boolean.parseBoolean(input);
        if (before instanceof Integer) {
            try {
                return Integer.parseInt(input);
            } catch (NumberFormatException ignored) {
                throw new IllegalArgumentException("invalid-input");
            }
        }
        if (before instanceof List<?> list && list.stream().allMatch(String.class::isInstance))
            return Arrays.stream(input.split("\\|", -1)).map(String::strip).toList();
        throw new IllegalArgumentException("invalid-input");
    }

    /**
     * Atomically replace one fixed file and roll back if settings validation rejects the change.
     */
    private void write(String key, Object value) {
        Path file = plugin.getDataFolder().toPath().resolve("gui/warden.yml");
        try {
            String original = Files.readString(file, StandardCharsets.UTF_8);
            YamlConfiguration changed = new YamlConfiguration();
            changed.loadFromString(original);
            changed.set(key, value);
            replace(file, changed.saveToString());
            try {
                plugin.reloadStaffSettings();
            } catch (Exception invalid) {
                replace(file, original);
                throw invalid;
            }
        } catch (Exception failure) {
            plugin.getLogger()
                    .warning(
                            "Could not edit staff settings: " + failure.getClass().getSimpleName());
            throw new IllegalArgumentException("invalid-config");
        }
    }

    /**
     * Use the same-directory replacement so readers never observe a partially written YAML file.
     */
    private static void replace(Path file, String text) throws IOException {
        Path staging = Files.createTempFile(file.getParent(), "staff-settings-", ".tmp");
        try {
            Files.writeString(staging, text, StandardCharsets.UTF_8);
            Files.move(
                    staging,
                    file,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staging);
        }
    }
}
