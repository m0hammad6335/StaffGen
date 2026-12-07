package ir.devwebs.staffgen.feature.tools;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.compat.ServerPresentation;

import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.persistence.PersistentDataType;

import java.util.*;

/** WardenMc's staff hotbar with recoverable inventory and player state. */
public final class StaffMode implements Listener, AutoCloseable {
    private static final Set<String> TARGET_TOOLS =
            Set.of("freeze", "inspect", "check", "invsee", "punish");
    private static final Set<String> GENERAL_TOOLS =
            Set.of("rtp", "vanish", "stafflist", "menu", "exit");

    private final StaffGen plugin;
    private final StaffTools tools;
    private final NamespacedKey backupKey;
    private final NamespacedKey toolKey;
    private final Set<UUID> sessions = new HashSet<>();

    /** Use plugin-owned markers to distinguish temporary tools from real inventory items. */
    public StaffMode(StaffGen plugin, StaffTools tools) {
        this.plugin = plugin;
        this.tools = tools;
        backupKey = new NamespacedKey(plugin, "staff-mode-backup");
        toolKey = new NamespacedKey(plugin, "staff-mode-tool");
    }

    /** Toggle the hotbar and restore incomplete sessions before allowing a new one. */
    public void toggle(Player player) {
        if (!plugin.allowed(player, "staffmode")) throw new IllegalArgumentException("denied");
        if (hasBackup(player)) {
            restore(player, false);
            return;
        }
        if (!plugin.config().getBoolean("warden-tools.staffmode.enabled", true))
            throw new IllegalArgumentException("staffmode-disabled");
        if (!player.getItemOnCursor().getType().isAir())
            throw new IllegalArgumentException("staffmode-cursor");
        if (player.isDead() || plugin.cases().active(player.getUniqueId(), "freeze").isPresent())
            throw new IllegalArgumentException("frozen");

        GameMode mode;
        try {
            mode = GameMode.valueOf(option("gamemode", "SURVIVAL").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("invalid-config");
        }

        player.closeInventory();
        var data = new YamlConfiguration();
        ItemStack[] contents = player.getInventory().getContents();
        for (int i = 0; i < contents.length; i++) {
            if (contents[i] != null) data.set("items." + i, contents[i].clone());
        }
        data.set("gamemode", player.getGameMode().name());
        data.set("xp", player.getExp());
        data.set("level", player.getLevel());
        data.set("total-experience", player.getTotalExperience());
        data.set("food", player.getFoodLevel());
        data.set("saturation", player.getSaturation());
        data.set("health", player.getHealth());
        data.set("flight", player.getAllowFlight());
        data.set("flying", player.isFlying());
        data.set("location", player.getLocation());
        data.set("vanished", tools.isVanished(player));
        String backup = data.saveToString();
        if (backup.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 512 * 1024)
            throw new IllegalArgumentException("staffmode-inventory-size");
        // Backup and temporary inventory live in the same vanilla player save.
        player.getPersistentDataContainer().set(backupKey, PersistentDataType.STRING, backup);
        player.saveData();
        sessions.add(player.getUniqueId());
        player.getInventory().clear();
        player.setGameMode(mode);
        if (enabled("fly", true)) {
            player.setAllowFlight(true);
            player.setFlying(true);
        }
        giveTools(player);
        if (enabled("auto-vanish", true) && plugin.allowed(player, "vanish"))
            tools.setVanished(player, true);
        player.saveData();
        message(player, "staffmode-on");
        plugin.audit(player, "staffmode on", player.getUniqueId());
    }

    /** Build the original configured tools in their WardenMc hotbar slots. */
    private void giveTools(Player player) {
        var items = plugin.config().getConfigurationSection("warden-tools.staffmode.items");
        if (items == null) return;
        for (String id : items.getKeys(false)) {
            var definition = items.getConfigurationSection(id);
            if (definition == null) continue;
            int slot = definition.getInt("slot", -1);
            String action = definition.getString("action", id);
            if (action.equals("online")) action = "stafflist";
            if (slot < 0
                    || slot > 8
                    || (!TARGET_TOOLS.contains(action) && !GENERAL_TOOLS.contains(action)))
                continue;
            Material material = ServerPresentation.icon(definition.getString("material", "PAPER"));
            if (material == null) continue;
            ItemStack item = new ItemStack(material);
            var meta = item.getItemMeta();
            if (meta == null) continue;
            meta.setDisplayName(plugin.format(definition.getString("name", id)));
            meta.setLore(definition.getStringList("lore").stream().map(plugin::format).toList());
            meta.getPersistentDataContainer().set(toolKey, PersistentDataType.STRING, action);
            item.setItemMeta(meta);
            player.getInventory().setItem(slot, item);
        }
    }

    /** Restore what was saved, preserving real items granted while Staff Mode was active. */
    private void restore(Player player, boolean quiet) {
        var data = new YamlConfiguration();
        String backup =
                player.getPersistentDataContainer().get(backupKey, PersistentDataType.STRING);
        if (backup == null) return;
        try {
            data.loadFromString(backup);
        } catch (Exception invalid) {
            plugin.getLogger().warning("Unreadable Staff Mode backup for " + player.getUniqueId());
            return;
        }
        PlayerInventory inventory = player.getInventory();
        ItemStack[] saved = new ItemStack[inventory.getSize()];
        for (int slot = 0; slot < saved.length; slot++)
            saved[slot] = data.getItemStack("items." + slot);
        var keep = new ArrayList<ItemStack>();
        // Some servers reload an older player save written before tools replaced the inventory.
        ItemStack[] present = inventory.getContents();
        if (!Arrays.equals(saved, present)) {
            for (var item : present)
                if (item != null && !item.getType().isAir() && action(item) == null)
                    keep.add(item.clone());
        }
        inventory.setContents(saved);
        var overflow = inventory.addItem(keep.toArray(ItemStack[]::new));
        player.setGameMode(GameMode.valueOf(data.getString("gamemode", "SURVIVAL")));
        player.setTotalExperience(data.getInt("total-experience"));
        player.setLevel(data.getInt("level"));
        player.setExp((float) data.getDouble("xp"));
        player.setFoodLevel(data.getInt("food", 20));
        player.setSaturation((float) data.getDouble("saturation", 5));
        if (!player.isDead())
            player.setHealth(
                    Math.max(1, Math.min(data.getDouble("health", 20), player.getMaxHealth())));
        boolean flight = data.getBoolean("flight");
        player.setAllowFlight(flight);
        player.setFlying(flight && data.getBoolean("flying"));
        if (enabled("back-to-place", false) && data.getLocation("location") != null)
            player.teleport(data.getLocation("location"));
        if (enabled("auto-vanish", true)) tools.setVanished(player, data.getBoolean("vanished"));
        sessions.remove(player.getUniqueId());
        player.getPersistentDataContainer().remove(backupKey);
        player.saveData();
        for (ItemStack item : overflow.values())
            player.getWorld().dropItemNaturally(player.getLocation(), item);
        if (!quiet) {
            message(player, "staffmode-off");
            plugin.audit(player, "staffmode off", player.getUniqueId());
        }
    }

    /** Recover an unfinished session before the inventory history join capture. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void join(PlayerJoinEvent event) {
        restore(event.getPlayer(), true);
    }

    /** Restore the real inventory before Paper saves the departing player. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void quit(PlayerQuitEvent event) {
        restore(event.getPlayer(), true);
    }

    /** Restore all staff members still online during plugin shutdown. */
    @Override
    public void close() {
        for (Player player : Bukkit.getOnlinePlayers()) restore(player, true);
    }

    /** Dispatch a hotbar tool when the player right-clicks the air or a block. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void interact(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (!active(player)) return;
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND
                || event.getAction() != Action.RIGHT_CLICK_AIR
                        && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        String action = action(event.getItem());
        if (action != null && GENERAL_TOOLS.contains(action)) {
            if (action.equals("exit")) restore(player, false);
            else if (plugin.allowed(player, "staffmode")) plugin.execute(player, action);
        }
    }

    /** Use target tools only with a real, visible player and current permissions. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void entity(PlayerInteractEntityEvent event) {
        Player viewer = event.getPlayer();
        if (!active(viewer)) return;
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND
                || !(event.getRightClicked() instanceof Player target)
                || !viewer.canSee(target)
                || !plugin.allowed(viewer, "staffmode")) return;
        String action = action(viewer.getInventory().getItemInMainHand());
        if (action == null || !TARGET_TOOLS.contains(action)) return;
        if (action.equals("freeze")) {
            action =
                    plugin.cases().active(target.getUniqueId(), "freeze").isPresent()
                            ? "unfreeze"
                            : "freeze";
            plugin.execute(viewer, action, target.getName(), "Staff check");
        } else plugin.execute(viewer, action, target.getName());
    }

    /** Prevent staff tools from moving through auxiliary slots or shared containers. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void click(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || !active(player)) return;
        if (event.getView().getTopInventory().getHolder()
                instanceof ir.devwebs.staffgen.gui.StaffMenu) return;
        event.setCancelled(true);
    }

    /** Prevent staff tools from being dragged into another inventory. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void drag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player && active(player))
            event.setCancelled(true);
    }

    /** Prevent swapping staff tools into the offhand. */
    @EventHandler
    public void swap(PlayerSwapHandItemsEvent event) {
        if (active(event.getPlayer())) event.setCancelled(true);
    }

    /** Keep staff tools out of the world. */
    @EventHandler
    public void drop(PlayerDropItemEvent event) {
        if (active(event.getPlayer()) || action(event.getItemDrop().getItemStack()) != null)
            event.setCancelled(true);
    }

    /** Block pickups while a temporary staff inventory is in use. */
    @EventHandler
    public void pickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && active(player)) event.setCancelled(true);
    }

    /** Block placement while staff tools occupy the hotbar. */
    @EventHandler
    public void place(BlockPlaceEvent event) {
        if (active(event.getPlayer())) event.setCancelled(true);
    }

    /** Apply the configured Staff Mode block breaking rule. */
    @EventHandler
    public void breakBlock(BlockBreakEvent event) {
        if (active(event.getPlayer()) && !enabled("can-break", false)) event.setCancelled(true);
    }

    /** Apply configured invulnerability and prevent attacks from active staff. */
    @EventHandler
    public void damage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && active(player) && enabled("god", true))
            event.setCancelled(true);
        if (event instanceof EntityDamageByEntityEvent hit) {
            if (hit.getDamager() instanceof Player attacker && active(attacker))
                hit.setCancelled(true);
            if (hit.getDamager() instanceof org.bukkit.entity.Projectile projectile
                    && projectile.getShooter() instanceof Player attacker
                    && active(attacker)) hit.setCancelled(true);
        }
    }

    /** Keep hunger unchanged until the original player state is restored. */
    @EventHandler
    public void hunger(FoodLevelChangeEvent event) {
        if (event.getEntity() instanceof Player player && active(player)) event.setCancelled(true);
    }

    /** Remove temporary tools on death and recover the real inventory on respawn. */
    @EventHandler
    public void death(PlayerDeathEvent event) {
        if (active(event.getEntity())) {
            event.setKeepInventory(true);
            event.getDrops().clear();
        } else event.getDrops().removeIf(item -> action(item) != null);
    }

    /** Recover the saved state if staff were killed with god mode disabled. */
    @EventHandler
    public void respawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        if (hasBackup(player)) Bukkit.getScheduler().runTask(plugin, () -> restore(player, true));
    }

    /** Read this plugin's action marker from an item only when it has metadata. */
    private String action(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return item.getItemMeta()
                .getPersistentDataContainer()
                .get(toolKey, PersistentDataType.STRING);
    }

    /** Check whether this session owns a temporary player inventory. */
    private boolean active(Player player) {
        return sessions.contains(player.getUniqueId());
    }

    /** Check for a durable snapshot, including one left by a crash. */
    private boolean hasBackup(Player player) {
        return player.getPersistentDataContainer().has(backupKey, PersistentDataType.STRING);
    }

    /** Read a Staff Mode option from the original feature configuration. */
    private String option(String key, String fallback) {
        return plugin.config().getString("warden-tools.staffmode." + key, fallback);
    }

    /** Read a boolean Staff Mode option from the original feature configuration. */
    private boolean enabled(String key, boolean fallback) {
        return plugin.config().getBoolean("warden-tools.staffmode." + key, fallback);
    }

    /** Send the configured player-facing staff status message. */
    private void message(Player player, String key) {
        plugin.tell(player, plugin.tr(key));
    }
}
