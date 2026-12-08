package ir.devwebs.staffgen.feature.invhistory;

import ir.devwebs.staffgen.StaffGen;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Present offline native inventories and apply each authorized item transfer before exposing its
 * result.
 */
public final class PaperOfflineInventories implements Listener {
    private final StaffGen plugin;
    private final PaperPlayerData codec;
    private final Map<UUID, Long> loginStarts = new HashMap<>();

    private static final class Editor implements InventoryHolder {
        private final OfflinePlayer target;
        private final boolean ender;
        private final UUID viewer;
        private PaperPlayerData.Snapshot snapshot;
        private Inventory inventory;

        private Editor(
                OfflinePlayer target,
                boolean ender,
                UUID viewer,
                PaperPlayerData.Snapshot snapshot) {
            this.target = target;
            this.ender = ender;
            this.viewer = viewer;
            this.snapshot = snapshot;
        }

        /** Return the native-file inventory projection. */
        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    /** Load optional native support and keep the regular saved snapshot path available. */
    public PaperOfflineInventories(StaffGen plugin) {
        this.plugin = plugin;
        PaperPlayerData nativeCodec;
        try {
            nativeCodec = new PaperPlayerData();
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            nativeCodec = null;
        }
        codec = nativeCodec;
    }

    /** Prevent a staff write from racing the target's next login. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void beginLogin(AsyncPlayerPreLoginEvent event) {
        if (codec == null) return;
        synchronized (loginStarts) {
            long now = System.currentTimeMillis();
            if (loginStarts.size() > 2000) loginStarts.values().removeIf(until -> until < now);
            loginStarts.put(event.getUniqueId(), now + 30_000);
        }
    }

    /** Close stale edit sessions when their target has joined. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void joined(PlayerJoinEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        synchronized (loginStarts) {
            loginStarts.remove(id);
        }
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (viewer.getOpenInventory().getTopInventory().getHolder() instanceof Editor editor
                    && editor.target.getUniqueId().equals(id)) viewer.closeInventory();
        }
    }

    /** Open the live offline file on supported servers; return false for the fallback path. */
    public boolean open(Player viewer, OfflinePlayer target, boolean ender) {
        if (codec == null
                || !plugin.config().getBoolean("warden-tools.inventory.native-offline", true))
            return false;
        assertAccess(viewer, target, ender, false);
        PaperPlayerData.Snapshot snapshot;
        try {
            synchronized (loginStarts) {
                if (joining(target)) return false;
                snapshot = codec.load(target.getUniqueId(), ender);
            }
        } catch (ReflectiveOperationException | IOException failure) {
            return false;
        }
        if (snapshot == null) return false;
        Editor editor = new Editor(target, ender, viewer.getUniqueId(), snapshot);
        editor.inventory =
                Bukkit.createInventory(
                        editor,
                        ender ? 27 : 45,
                        plugin.tr(
                                ender ? "enderchest" : "inventory",
                                "player",
                                Objects.toString(target.getName(), "-")));
        snapshot.items().forEach(editor.inventory::setItem);
        viewer.openInventory(editor.inventory);
        plugin.audit(viewer, ender ? "endersee offline" : "invsee offline", target.getUniqueId());
        return true;
    }

    /** Dismiss editor projections before their click listeners are removed. */
    public void shutdown() {
        for (Player viewer : Bukkit.getOnlinePlayers())
            if (viewer.getOpenInventory().getTopInventory().getHolder() instanceof Editor)
                viewer.closeInventory();
    }

    /** Intercept the transfer so items are never copied before the offline file is written. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Editor editor)
                || !(event.getWhoClicked() instanceof Player viewer)) return;
        try {
            if (!editor.viewer.equals(viewer.getUniqueId()))
                throw new IllegalArgumentException("denied");
            assertAccess(viewer, editor.target, editor.ender, false);
        } catch (IllegalArgumentException denied) {
            event.setCancelled(true);
            Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                if (viewer.getOpenInventory().getTopInventory().getHolder()
                                        == editor) viewer.closeInventory();
                            });
            return;
        }
        int slot = event.getRawSlot();
        if (slot >= editor.inventory.getSize()
                && canEdit(viewer)
                && (event.getClick() == org.bukkit.event.inventory.ClickType.LEFT
                        || event.getClick() == org.bukkit.event.inventory.ClickType.RIGHT)) return;
        event.setCancelled(true);
        if (!event.isLeftClick() && !event.isRightClick()
                || slot < 0
                || slot >= (editor.ender ? 27 : 41)
                || !canEdit(viewer)) return;
        boolean right = event.isRightClick();
        boolean shift = event.isShiftClick();
        ItemStack before = copyStack(event.getCurrentItem());
        ItemStack cursor = copyStack(event.getCursor());
        Bukkit.getScheduler()
                .runTask(
                        plugin, () -> transfer(viewer, editor, slot, right, shift, before, cursor));
    }

    /**
     * Multi-slot drags would require a multi-slot transaction; keep the editor's slot transactions
     * isolated.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Editor)
            event.setCancelled(true);
    }

    /** Write the input stack before updating the authorized viewer's cursor or inventory. */
    private void transfer(
            Player viewer,
            Editor editor,
            int slot,
            boolean right,
            boolean shift,
            ItemStack expectedSlot,
            ItemStack expectedCursor) {
        if (!viewer.isOnline()
                || !editor.viewer.equals(viewer.getUniqueId())
                || viewer.getOpenInventory().getTopInventory().getHolder() != editor) return;
        try {
            assertAccess(viewer, editor.target, editor.ender, true);
            synchronized (loginStarts) {
                if (joining(editor.target))
                    throw new IllegalArgumentException("offline-edit-stale");
                ItemStack cursor = normalized(viewer.getItemOnCursor());
                ItemStack before = normalized(editor.inventory.getItem(slot));
                if (!Objects.equals(expectedSlot, before)
                        || !Objects.equals(expectedCursor, cursor)) return;
                if (shift) {
                    if (before == null || cursor != null) return;
                    Inventory preview = Bukkit.createInventory(null, 36);
                    preview.setStorageContents(viewer.getInventory().getStorageContents());
                    if (!preview.addItem(before.clone()).isEmpty()) return;
                    codec.replace(editor.snapshot, slot, null);
                    viewer.getInventory().setStorageContents(preview.getStorageContents());
                    editor.inventory.setItem(slot, null);
                } else {
                    Move change = move(before, cursor, right);
                    if (Objects.equals(change.slot(), before)
                            && Objects.equals(change.cursor(), cursor)) return;
                    codec.replace(editor.snapshot, slot, change.slot());
                    editor.inventory.setItem(slot, change.slot());
                    viewer.setItemOnCursor(change.cursor());
                }
                editor.snapshot = codec.load(editor.target.getUniqueId(), editor.ender);
                if (editor.snapshot == null) viewer.closeInventory();
            }
            plugin.audit(viewer, "offline inventory edit", editor.target.getUniqueId());
        } catch (ReflectiveOperationException | IOException | IllegalArgumentException failure) {
            viewer.closeInventory();
            plugin.tell(viewer, plugin.tr("offline-edit-stale"));
        }
    }

    private record Move(ItemStack slot, ItemStack cursor) {}

    /** Calculate pickup, placement, stack merging or swap without changing either inventory. */
    private static Move move(ItemStack stack, ItemStack cursor, boolean right) {
        if (cursor == null) {
            if (stack == null) return new Move(null, null);
            int amount = right ? (stack.getAmount() + 1) / 2 : stack.getAmount();
            return new Move(amount(stack, stack.getAmount() - amount), amount(stack, amount));
        }
        if (stack == null) {
            int amount = right ? 1 : cursor.getAmount();
            return new Move(amount(cursor, amount), amount(cursor, cursor.getAmount() - amount));
        }
        if (!stack.isSimilar(cursor))
            return right ? new Move(stack, cursor) : new Move(cursor, stack);
        int moved =
                Math.min(
                        right ? 1 : cursor.getAmount(),
                        Math.max(0, stack.getMaxStackSize() - stack.getAmount()));
        return new Move(
                amount(stack, stack.getAmount() + moved),
                amount(cursor, cursor.getAmount() - moved));
    }

    /** Copy stacks before changing their count. */
    private static ItemStack amount(ItemStack input, int requested) {
        if (requested <= 0) return null;
        ItemStack copy = input.clone();
        copy.setAmount(requested);
        return copy;
    }

    /** Avoid treating AIR and empty stacks as editable items. */
    private static ItemStack normalized(ItemStack stack) {
        return stack == null || stack.getAmount() <= 0 || stack.getType().isAir() ? null : stack;
    }

    /** Capture the actual stack clicked before Bukkit processes a subsequent inventory action. */
    private static ItemStack copyStack(ItemStack stack) {
        ItemStack normalized = normalized(stack);
        return normalized == null ? null : normalized.clone();
    }

    /** Restrict offline edits to explicitly authorized operators. */
    private boolean canEdit(Player viewer) {
        return plugin.allowed(viewer, "invsee.edit")
                && (!plugin.config().getBoolean("warden-tools.inventory.edit-requires-op", true)
                        || viewer.isOp());
    }

    /** Confirm visibility and hierarchy at the point of an offline inventory write. */
    private void assertAccess(Player viewer, OfflinePlayer target, boolean ender, boolean editing) {
        if (target.isOnline()
                || !viewer.isOnline()
                || !plugin.allowed(viewer, ender ? "endersee" : "invsee")
                || !plugin.allowed(viewer, "invsee.offline")
                || editing && !canEdit(viewer)) throw new IllegalArgumentException("denied");
        plugin.protect(viewer, target);
    }

    /** Check whether the player data is about to be consumed by a joining session. */
    private boolean joining(OfflinePlayer target) {
        return target.isOnline()
                || loginStarts.getOrDefault(target.getUniqueId(), 0L) >= System.currentTimeMillis();
    }
}
