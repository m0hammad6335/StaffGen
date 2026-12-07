package ir.devwebs.staffgen.integration;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;

/** Bukkit service for an installed custom ender chest plugin or its adapter. */
@FunctionalInterface
public interface EnderChestProvider {
    /** Return the loaded custom view for the player, or null to use vanilla. */
    Inventory enderChest(Player player);

    /** Resolve the registered provider when its inventory fits a chest GUI. */
    static Inventory resolve(Player player) {
        EnderChestProvider provider = Bukkit.getServicesManager().load(EnderChestProvider.class);
        if (provider != null) {
            Inventory custom = provider.enderChest(player);
            if (custom != null
                    && custom.getSize() >= 9
                    && custom.getSize() <= 54
                    && custom.getSize() % 9 == 0) return custom;
        }
        return player.getEnderChest();
    }
}
