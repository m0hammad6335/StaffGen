package ir.devwebs.staffgen.feature.moderation;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.storage.CaseBook;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** Render the separate original public, staff and player-facing sanction messages. */
public final class SanctionDisplay {
    private final StaffGen plugin;
    private final PresetPolicy policy;

    /** Share the same YAML wording and duration policy used in the menus. */
    public SanctionDisplay(StaffGen plugin) {
        this.plugin = plugin;
        this.policy = new PresetPolicy(plugin);
    }

    /** Display a committed punishment to the target, staff and selected public audience. */
    void announce(
            CommandSender actor,
            OfflinePlayer target,
            CaseBook.Entry entry,
            String mode,
            long occurrence) {
        Player online = target.getPlayer();
        String kind = entry.kind();
        String name = Objects.toString(target.getName(), target.getUniqueId().toString());
        String rank = plugin.rankLabel(actor);
        String visibility = plugin.config().getString("warden-gui.words.mode-" + mode, mode);
        String[] fields = fields(entry, name, actor.getName());
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (plugin.allowed(viewer, "notify")) {
                lines("staff-" + kind, rank, visibility, occurrence, fields)
                        .forEach(viewer::sendMessage);
            } else if (mode.equals("public") && !viewer.equals(online)) {
                lines("public-" + kind, rank, visibility, occurrence, fields)
                        .forEach(viewer::sendMessage);
            }
        }
        if (online == null) return;
        if (kind.equals("ban") || kind.equals("kick")) online.kickPlayer(screen(entry));
        else
            lines("you-" + kind, rank, visibility, occurrence, fields).forEach(online::sendMessage);
    }

    /** Use the same screen for an immediate kick and for a subsequent denied login. */
    public String screen(CaseBook.Entry entry) {
        var text =
                lines(
                        entry.kind() + "-screen",
                        "",
                        "",
                        1,
                        fields(
                                entry,
                                entry.player().toString(),
                                plugin.cachedActorName(entry.actor())));
        return text.isEmpty() ? entry.reason() : String.join("\n", text);
    }

    /** Send a committed reversal to staff and to the affected online player. */
    void reversed(
            CommandSender actor,
            OfflinePlayer target,
            CaseBook.Entry entry,
            String kind,
            String reason) {
        String[] values = {
            "player",
            Objects.toString(target.getName(), "-"),
            "staff",
            actor.getName(),
            "id",
            entry.id().toString(),
            "reason",
            reason
        };
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (plugin.allowed(viewer, "notify"))
                lines("staff-" + kind, "", "", 1, values).forEach(viewer::sendMessage);
            if (viewer.getUniqueId().equals(target.getUniqueId()))
                lines("you-" + kind, "", "", 1, values).forEach(viewer::sendMessage);
        }
    }

    /** Build the plain substitutions shared by displays and login checks. */
    private String[] fields(CaseBook.Entry entry, String player, String actor) {
        return new String[] {
            "player",
            player,
            "staff",
            actor,
            "reason",
            entry.reason(),
            "id",
            entry.id().toString(),
            "time",
            policy.display(
                    entry.expires() == 0
                            ? 0
                            : Math.max(1000, entry.expires() - System.currentTimeMillis())),
            "date",
            Instant.ofEpochMilli(entry.created()).toString()
        };
    }

    /** Format trusted rank and mode before inserting the untrusted player and reason text. */
    private List<String> lines(
            String key, String rank, String mode, long occurrence, String... fields) {
        return plugin.config().getStringList("warden-sanction-messages." + key).stream()
                .map(
                        line ->
                                line.replace("{mprefix}", plugin.title())
                                        .replace("{rank}", rank)
                                        .replace("{mode}", mode)
                                        .replace("{num}", Long.toString(occurrence)))
                .map(line -> plugin.format(line, fields))
                .toList();
    }
}
