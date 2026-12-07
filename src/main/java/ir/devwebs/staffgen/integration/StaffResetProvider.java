package ir.devwebs.staffgen.integration;

import org.bukkit.OfflinePlayer;

/** Allows a progression or quest plugin to implement its own staff reset operations. */
public interface StaffResetProvider {
    /** Return true when this provider owns the named reset operation. */
    boolean supports(String operation);

    /** Apply one configured reset and return whether it was completed. */
    boolean reset(OfflinePlayer player, String operation);
}
