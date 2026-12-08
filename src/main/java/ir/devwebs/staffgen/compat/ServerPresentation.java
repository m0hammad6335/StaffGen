package ir.devwebs.staffgen.compat;

import net.md_5.bungee.api.ChatColor;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Bukkit presentation operations used by the modern distribution. Keeping version-sensitive display
 * and visibility calls together makes it possible to substitute a legacy implementation without
 * changing moderation rules.
 */
public final class ServerPresentation {
    private static final java.lang.reflect.Method STOPPING = findStopping();

    /** Prevent instantiation of the Bukkit presentation helpers. */
    private ServerPresentation() {}

    /** Paper exposes shutdown directly; Spigot still has the kick-event guard. */
    public static boolean isStopping() {
        if (STOPPING == null) return false;
        try {
            return Boolean.TRUE.equals(STOPPING.invoke(null));
        } catch (ReflectiveOperationException unavailable) {
            return false;
        }
    }

    /** Resolve the Paper API without making it a load-time requirement on Spigot. */
    private static java.lang.reflect.Method findStopping() {
        try {
            return Bukkit.class.getMethod("isStopping");
        } catch (NoSuchMethodException unavailable) {
            return null;
        }
    }

    /** Convert one validated hexadecimal color to server text formatting. */
    public static String color(String hex) {
        if (hex == null || !hex.matches("#[0-9a-fA-F]{6}")) {
            throw new IllegalArgumentException("Expected a color in #RRGGBB format.");
        }
        return ChatColor.of(hex).toString();
    }

    /** Invalid or non-item material names are omitted by the menu builder. */
    public static Material icon(String materialName) {
        if (materialName == null || materialName.isBlank()) {
            return null;
        }
        Material material = Material.matchMaterial(materialName);
        return material != null && material.isItem() && !material.isAir() ? material : null;
    }

    /** Apply this plugin's visibility restriction for a specific viewer. */
    public static void hide(Plugin owner, Player viewer, Player target) {
        viewer.hidePlayer(owner, target);
    }

    /** Remove the visibility restriction registered by this plugin. */
    public static void show(Plugin owner, Player viewer, Player target) {
        // Remove only this plugin's visibility restriction.
        viewer.showPlayer(owner, target);
    }
}
