package ir.devwebs.staffgen.feature.tools;

import ir.devwebs.staffgen.StaffGen;

import org.bukkit.Location;
import org.bukkit.OfflinePlayer;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Formats timestamps and locations consistently across staff commands and menus. */
public final class PlayerPresence {
    private static final String DEFAULT_DATE_PATTERN = "yyyy-MM-dd HH:mm";

    /** Keep player presence formatting independent of the case ledger. */
    private PlayerPresence() {}

    /** Read the original server-local date format with a fallback for older configurations. */
    public static String date(StaffGen plugin, long time) {
        if (time <= 0) return "-";
        String pattern =
                plugin.config()
                        .getString("warden-tools.presence.date-format", DEFAULT_DATE_PATTERN);
        DateTimeFormatter formatter;
        try {
            formatter = DateTimeFormatter.ofPattern(pattern, Locale.ROOT);
        } catch (IllegalArgumentException invalid) {
            formatter = DateTimeFormatter.ofPattern(DEFAULT_DATE_PATTERN, Locale.ROOT);
        }
        return formatter.withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(time));
    }

    /** Read Bukkit's saved or live location after the caller has checked visibility. */
    public static String location(OfflinePlayer target) {
        Location point = target.getLocation();
        if (point == null || point.getWorld() == null) return "-";
        return "%s %d %d %d"
                .formatted(
                        point.getWorld().getName(),
                        point.getBlockX(),
                        point.getBlockY(),
                        point.getBlockZ());
    }
}
