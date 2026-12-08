package ir.devwebs.staffgen.feature.team;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.command.CommandInput;
import ir.devwebs.staffgen.storage.CaseBook;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;

/** Persistent staff points earned by moderation and spent on configured rewards. */
public final class StaffShards {
    private static final Set<String> SANCTIONS = Set.of("ban", "mute", "warn", "kick");
    private final StaffGen plugin;

    /** Use the common case ledger for points, adjustments and serialized redemption. */
    public StaffShards(StaffGen plugin) {
        this.plugin = plugin;
    }

    /** Open the shop or adjust a named player's balance. */
    public void execute(CommandInput input) {
        if (input.words().length == 1) {
            plugin.wardenMenus().shards(input.player());
            return;
        }
        var target = plugin.target(input.sender(), input.word(1));
        plugin.protect(input.sender(), target);
        long amount;
        try {
            amount = Long.parseLong(input.word(2));
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("invalid-input");
        }
        if (amount == 0 || amount < -1_000_000_000L || amount > 1_000_000_000L)
            throw new IllegalArgumentException("invalid-input");
        plugin.save(
                input.sender(),
                "shards-adjust",
                target.getUniqueId(),
                Long.toString(amount),
                0,
                null,
                () ->
                        plugin.tell(
                                input.sender(),
                                plugin.tr(
                                        "shards-balance",
                                        "player",
                                        target.getName(),
                                        "balance",
                                        Long.toString(
                                                plugin.cases().shards(target.getUniqueId())))));
    }

    /** Award committed sanctions or deduct points for an internal warning. */
    public void onCommitted(CommandSender actor, CaseBook.Entry committed) {
        if (SANCTIONS.contains(committed.kind()) && actor instanceof Player player)
            award(player.getUniqueId(), committed, committed.kind(), false);
        else if (committed.kind().equals("staffwarn"))
            award(committed.player(), committed, "staff-warned", true);
    }

    /** Award only one credit per reviewed request, even if it is reopened later. */
    public void reviewed(CommandSender actor, CaseBook.Entry request) {
        if (actor instanceof Player player && Set.of("report", "appeal").contains(request.kind()))
            award(player.getUniqueId(), request, request.kind(), false);
    }

    /** Write an idempotent adjustment with the originating case's stable identifier. */
    private void award(UUID player, CaseBook.Entry origin, String category, boolean debit) {
        int points = plugin.config().getInt("staff-shards.awards." + category);
        if (points <= 0) return;
        UUID id =
                UUID.nameUUIDFromBytes(
                        ("staffgen:shards:" + origin.id() + ":" + category)
                                .getBytes(StandardCharsets.UTF_8));
        if (plugin.cases().find(id) != null) return;
        plugin.cases()
                .append(
                        new CaseBook.Entry(
                                id,
                                player,
                                origin.actor(),
                                "shards-adjust",
                                Integer.toString(debit ? -points : points),
                                plugin.cases().nextTimestamp(),
                                0,
                                null))
                .whenComplete(
                        (unused, failure) -> {
                            if (failure != null && plugin.cases().find(id) == null)
                                plugin.getLogger()
                                        .warning("Could not award shards for case " + origin.id());
                        });
    }

    /** Atomically reserve the reward price, then deliver through the configured economy command. */
    public void redeem(Player buyer, String id) {
        if (!plugin.allowed(buyer, "shards")) throw new IllegalArgumentException("denied");
        var reward = plugin.config().getConfigurationSection("staff-shards.rewards." + id);
        if (reward == null) throw new IllegalArgumentException("invalid-input");
        int cost = reward.getInt("cost");
        String command = reward.getString("command", "").replace("{player}", buyer.getName());
        if (cost < 1
                || command.isBlank()
                || Bukkit.getPluginCommand(command.split(" ", 2)[0]) == null)
            throw new IllegalArgumentException("integration-unavailable");
        if (plugin.cases().shards(buyer.getUniqueId()) < cost)
            throw new IllegalArgumentException("shards-insufficient");
        plugin.save(
                buyer,
                "shards-redeem",
                buyer.getUniqueId(),
                "-" + cost + "|" + id,
                0,
                null,
                () -> {
                    if (deliver(command)) {
                        if (buyer.isOnline() && plugin.allowed(buyer, "shards"))
                            plugin.wardenMenus().shards(buyer);
                        return;
                    }
                    plugin.save(
                            Bukkit.getConsoleSender(),
                            "shards-adjust",
                            buyer.getUniqueId(),
                            Integer.toString(cost),
                            0,
                            null,
                            () -> plugin.tell(buyer, plugin.tr("integration-unavailable")));
                });
    }

    /** Handle the economy provider rejecting a reward without leaving an unhandled callback. */
    private boolean deliver(String command) {
        try {
            return Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
        } catch (org.bukkit.command.CommandException failure) {
            return false;
        }
    }
}
