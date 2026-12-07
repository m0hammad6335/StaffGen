package ir.devwebs.staffgen.integration;

import org.bukkit.entity.Player;

/** Allows a region plugin to expose its region IDs for staff operations. */
public interface StaffRegionProvider {
    /** Return true if the player is currently inside the named region. */
    boolean contains(Player player, String region);
}
