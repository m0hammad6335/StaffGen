package ir.devwebs.staffgen.activity;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.storage.CaseBook;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Match historical connections without writing raw network addresses to the case ledger. */
public final class AltDirectory implements Listener {
    private final StaffGen plugin;
    private final Mac signer;
    private final Map<String, Map<UUID, Long>> seen = new HashMap<>();
    private final Map<UUID, Map<String, Long>> players = new HashMap<>();

    /** Load or create the local key before indexing recent connection records. */
    public AltDirectory(StaffGen plugin) throws IOException, GeneralSecurityException {
        this.plugin = plugin;
        Path path = plugin.getDataFolder().toPath().resolve("connection.key");
        if (!Files.isRegularFile(path)) {
            byte[] generated = new byte[32];
            new SecureRandom().nextBytes(generated);
            Files.write(path, generated, java.nio.file.StandardOpenOption.CREATE_NEW);
        }
        byte[] key = Files.readAllBytes(path);
        if (key.length != 32) throw new IOException("Invalid StaffGen connection key.");
        signer = Mac.getInstance("HmacSHA256");
        signer.init(new SecretKeySpec(key, signer.getAlgorithm()));
        for (CaseBook.Entry entry : plugin.cases().snapshot()) {
            if (entry.kind().equals("address-seen")
                    && entry.created() >= cutoff()
                    && entry.reason().length() == 64)
                index(entry.player(), entry.reason(), entry.created());
        }
    }

    /** Remember one connection per account and address per day, then check banned matches. */
    @EventHandler
    public void join(PlayerJoinEvent event) {
        if (!plugin.config().getBoolean("staff-alts.enabled", true)) return;
        Player player = event.getPlayer();
        var address = player.getAddress();
        if (address == null
                || address.getAddress() == null
                || plugin.config()
                        .getStringList("staff-alts.whitelist-ips")
                        .contains(address.getAddress().getHostAddress())) return;
        String signature =
                HexFormat.of().formatHex(signer.doFinal(address.getAddress().getAddress()));
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        Long before = seen.getOrDefault(signature, Map.of()).get(id);
        if (before == null || now - before >= Duration.ofDays(1).toMillis()) {
            index(id, signature, now);
            plugin.cases()
                    .append(
                            new CaseBook.Entry(
                                    UUID.randomUUID(),
                                    id,
                                    "connection",
                                    "address-seen",
                                    signature,
                                    now,
                                    0,
                                    null));
        }
        String action = plugin.config().getString("staff-alts.on-banned-alt", "alert");
        if (action.equals("none") || plugin.allowed(player, "alt.bypass")) return;
        boolean banned =
                matching(id).keySet().stream()
                        .anyMatch(other -> plugin.cases().active(other, "ban").isPresent());
        if (!banned) return;
        if (action.equals("ban"))
            Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                if (player.isOnline())
                                    plugin.execute(
                                            Bukkit.getConsoleSender(),
                                            "ban",
                                            player.getName(),
                                            "@"
                                                    + plugin.config()
                                                            .getString(
                                                                    "staff-alts.ban-preset", "alt"),
                                            "silent");
                            });
        else
            for (Player staff : Bukkit.getOnlinePlayers())
                if (plugin.allowed(staff, "alts") && staff.canSee(player))
                    plugin.tell(staff, plugin.tr("alt-banned-alert", "player", player.getName()));
    }

    /** Find known visible matching accounts for command and check screens. */
    public List<String> names(CommandSender viewer, OfflinePlayer target) {
        if (!plugin.config().getBoolean("staff-alts.enabled", true)
                || !plugin.allowed(viewer, "alts")) return List.of();
        var names = new ArrayList<String>();
        for (UUID id : matching(target.getUniqueId()).keySet()) {
            OfflinePlayer match = Bukkit.getOfflinePlayer(id);
            Player online = match.getPlayer();
            if (online != null && viewer instanceof Player staff && !staff.canSee(online)) continue;
            names.add(Objects.toString(match.getName(), id.toString()));
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    /** Find shared connection signatures within the configured lookup window. */
    private Map<UUID, Long> matching(UUID account) {
        long oldest = cutoff();
        Map<UUID, Long> result = new HashMap<>();
        for (var signature : players.getOrDefault(account, Map.of()).entrySet()) {
            if (signature.getValue() < oldest) continue;
            for (var other : seen.getOrDefault(signature.getKey(), Map.of()).entrySet())
                if (!other.getKey().equals(account) && other.getValue() >= oldest)
                    result.merge(other.getKey(), other.getValue(), Math::max);
        }
        return result;
    }

    /** Keep the newest observation in both lookup directions. */
    private void index(UUID player, String signature, long at) {
        seen.computeIfAbsent(signature, key -> new HashMap<>()).merge(player, at, Math::max);
        players.computeIfAbsent(player, key -> new HashMap<>()).merge(signature, at, Math::max);
    }

    /** Bound how long an old shared connection can influence a staff decision. */
    private long cutoff() {
        int days = Math.max(1, Math.min(365, plugin.config().getInt("staff-alts.lookup-days", 30)));
        return System.currentTimeMillis() - Duration.ofDays(days).toMillis();
    }
}
