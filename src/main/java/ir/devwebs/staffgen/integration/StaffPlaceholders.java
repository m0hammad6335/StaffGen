package ir.devwebs.staffgen.integration;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.storage.CaseBook;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;

import org.bukkit.OfflinePlayer;

import java.util.Locale;

/**
 * Loaded only when PlaceholderAPI is present. Reads the same in-memory case index as login checks.
 */
public final class StaffPlaceholders extends PlaceholderExpansion {
    private final StaffGen plugin;
    private final CaseBook book;

    /** Expose committed staff state through PlaceholderAPI lookups. */
    private StaffPlaceholders(StaffGen plugin, CaseBook book) {
        this.plugin = plugin;
        this.book = book;
    }

    /** Install the bundled resource or optional integration once. */
    public static Runnable install(StaffGen plugin, CaseBook book) {
        StaffPlaceholders expansion = new StaffPlaceholders(plugin, book);
        if (!expansion.register()) {
            plugin.getLogger().warning("Another expansion already owns the staffgen identifier.");
            return () -> {};
        }
        return expansion::unregister;
    }

    /** Return the prefix registered with PlaceholderAPI. */
    @Override
    public String getIdentifier() {
        return "staffgen";
    }

    /** Return the author metadata used by PlaceholderAPI. */
    @Override
    public String getAuthor() {
        return String.join(", ", plugin.getDescription().getAuthors());
    }

    /** Return the plugin version for PlaceholderAPI. */
    @Override
    public String getVersion() {
        return plugin.getDescription().getVersion();
    }

    /** Validate and commit the write before updating shared indexes. */
    @Override
    public boolean persist() {
        return true;
    }

    /** Answer a supported PlaceholderAPI lookup from the committed ledger. */
    @Override
    public String onRequest(OfflinePlayer player, String parameter) {
        return switch (parameter.toLowerCase(Locale.ROOT)) {
            case "version" -> getVersion();
            case "on_duty" ->
                    Boolean.toString(
                            player != null
                                    && book.active(player.getUniqueId(), "duty").isPresent());
            default -> null;
        };
    }
}
