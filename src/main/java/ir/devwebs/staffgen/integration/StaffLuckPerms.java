package ir.devwebs.staffgen.integration;

import ir.devwebs.staffgen.StaffGen;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;

import java.util.Comparator;

/** Provision the public StaffGen role nodes in a server's optional LuckPerms installation. */
public final class StaffLuckPerms {
    private final StaffGen plugin;

    /** Keep the integration optional for servers using StaffGen's own rank ledger. */
    public StaffLuckPerms(StaffGen plugin) {
        this.plugin = plugin;
    }

    /** Create and configure staff groups and the staff promotion track. */
    public void setup(CommandSender actor) {
        if (!plugin.allowed(actor, "setup-lp")) throw new IllegalArgumentException("denied");
        if (!Bukkit.getPluginManager().isPluginEnabled("LuckPerms")
                || Bukkit.getPluginCommand("lp") == null)
            throw new IllegalArgumentException("integration-unavailable");
        var ranks = plugin.config().getConfigurationSection("warden-gui.ranks");
        if (ranks == null) throw new IllegalArgumentException("invalid-config");
        var groups =
                ranks.getKeys(false).stream()
                        .filter(key -> key.matches("[a-z0-9_-]+"))
                        .sorted(Comparator.comparingInt(key -> ranks.getInt(key + ".level")))
                        .toList();
        console("createtrack staff");
        for (String rank : groups) {
            if (!plugin.roles().isConfigurationSection(rank)) continue;
            String group = ranks.getString(rank + ".lp-group", rank);
            if (!group.matches("[a-z0-9_-]+")) continue;
            console("creategroup " + group);
            console("group " + group + " permission set staffgen.role." + rank + " true");
            console("group " + group + " setweight " + ranks.getInt(rank + ".weight"));
            if (ranks.getBoolean(rank + ".in-track", true)) console("track staff append " + group);
            String prefix = ranks.getString(rank + ".prefix", "");
            if (!prefix.isBlank()
                    && prefix.indexOf('"') < 0
                    && prefix.indexOf('\\') < 0
                    && prefix.chars().noneMatch(Character::isISOControl))
                console(
                        "group "
                                + group
                                + " meta setprefix "
                                + ranks.getInt(rank + ".weight")
                                + " \""
                                + prefix
                                + "\"");
        }
        plugin.tell(actor, plugin.tr("luckperms-ready"));
    }

    /** Run only an operation built from installed group metadata. */
    private void console(String action) {
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "lp " + action);
    }
}
