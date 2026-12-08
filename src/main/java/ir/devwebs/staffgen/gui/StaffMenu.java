package ir.devwebs.staffgen.gui;

import ir.devwebs.staffgen.StaffGen;
import ir.devwebs.staffgen.compat.ServerPresentation;

import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;

import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Only inventories with this holder are managed by StaffGen. Titles are freely customizable. */
public final class StaffMenu implements InventoryHolder {
    private record Button(String permission, boolean specialClicks, Consumer<ClickType> click) {}

    private final Inventory inventory;
    private final Map<Integer, Button> buttons = new HashMap<>();
    private BooleanSupplier canView = () -> true;
    private boolean frozenNotice;

    /** Refreshable read-only view whose owner is rechecked on open and interaction. */
    public static final class View {
        private final StaffMenu menu;

        /** Associate a read-only view with the check that authorizes it. */
        public View(int size, String title, BooleanSupplier canView) {
            menu = new StaffMenu(size, title);
            menu.canView = canView;
        }

        /** Copy an item into the read-only view without sharing the original stack. */
        public void item(int slot, ItemStack item) {
            if (item != null && slot >= 0 && slot < menu.inventory.getSize())
                menu.inventory.setItem(slot, item.clone());
        }

        /** Place an inventory item and associate it with a checked click handler. */
        public void button(
                int slot, String material, String label, String action, Runnable handler) {
            menu.button(slot, material, label, action, handler);
        }

        /** Bind a fully formatted item and its handler to a valid slot. */
        public void button(int slot, ItemStack item, String action, Runnable handler) {
            button(slot, item, action, right -> handler.run());
        }

        /** Bind separate behaviors for left and right clicks. */
        public void button(int slot, ItemStack item, String action, Consumer<Boolean> handler) {
            if (slot < 0 || slot >= menu.inventory.getSize()) return;
            item(slot, item);
            menu.buttons.put(
                    slot, new Button(action, false, click -> handler.accept(click.isRightClick())));
        }

        /** Bind a button that interprets shift-click and drop keys as well as normal clicks. */
        public void clickButton(
                int slot, ItemStack item, String action, Consumer<ClickType> handler) {
            if (slot < 0 || slot >= menu.inventory.getSize()) return;
            item(slot, item);
            menu.buttons.put(slot, new Button(action, true, handler));
        }

        /** Create the main staff menu from the configured buttons. */
        public void open(Player viewer) {
            if (menu.canView.getAsBoolean()) viewer.openInventory(menu.inventory);
        }

        /** Permit this read-only notice while other inventory openings are blocked. */
        public void openFrozenNotice(Player player) {
            menu.frozenNotice = true;
            open(player);
        }
    }

    /** Identify the plugin's own freeze notice without trusting a client-visible title. */
    public static boolean isFrozenNotice(Inventory candidate) {
        return candidate.getHolder() instanceof StaffMenu menu && menu.frozenNotice;
    }

    /** Close every menu before Bukkit unregisters its inventory guards. */
    public static void closeAll() {
        for (Player viewer : Bukkit.getOnlinePlayers())
            if (viewer.getOpenInventory().getTopInventory().getHolder() instanceof StaffMenu)
                viewer.closeInventory();
    }

    /** Create an inventory whose holder identifies it as StaffGen-owned. */
    private StaffMenu(int size, String title) {
        inventory = Bukkit.createInventory(this, size, title);
    }

    /** Expose the inventory represented by this Bukkit holder. */
    @Override
    public Inventory getInventory() {
        return inventory;
    }

    /** Open a read-only inventory view after checking the relevant permissions. */
    public static void inspect(
            Player viewer, Inventory source, String title, BooleanSupplier canView) {
        int size = Math.max(9, Math.min(54, ((source.getSize() + 8) / 9) * 9));
        StaffMenu menu = new StaffMenu(size, title);
        menu.canView = canView;
        if (!canView.getAsBoolean()) return;
        ItemStack[] contents = source.getContents();
        for (int slot = 0; slot < Math.min(contents.length, 54); slot++) {
            if (contents[slot] != null) menu.inventory.setItem(slot, contents[slot].clone());
        }
        viewer.openInventory(menu.inventory);
    }

    /** Create the main staff menu from the configured buttons. */
    public static void open(Player player, StaffGen plugin) {
        StaffMenu menu =
                new StaffMenu(
                        27, plugin.format(plugin.config().getString("gui-title", "StaffGen")));
        for (String name : plugin.menuItems().getKeys(false)) {
            var option = plugin.menuItems().getConfigurationSection(name);
            if (option == null || !plugin.allowed(player, name)) continue;
            int slot = option.getInt("slot", -1);
            if (slot < 0 || slot >= 27) continue;
            menu.button(
                    slot,
                    option.getString("material", "PAPER"),
                    plugin.format(option.getString("label", name)),
                    name,
                    () -> player.performCommand("staffgen:sg " + name));
        }
        player.openInventory(menu.inventory);
    }

    /** Place an inventory item and associate it with a checked click handler. */
    private void button(
            int slot, String material, String label, String permission, Runnable click) {
        Material type = ServerPresentation.icon(material);
        if (type == null || type == Material.AIR) type = Material.PAPER;
        ItemStack button = new ItemStack(type);
        var meta = button.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(label);
            button.setItemMeta(meta);
        }
        inventory.setItem(slot, button);
        buttons.put(slot, new Button(permission, false, ignored -> click.run()));
    }

    public static final class Events implements Listener {
        /** Cancel inventory transfers before dispatching an authorized button. */
        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void click(InventoryClickEvent event) {
            if (!(event.getView().getTopInventory().getHolder() instanceof StaffMenu menu)) return;
            event.setCancelled(true);
            Button button = menu.buttons.get(event.getRawSlot());
            if (!(event.getWhoClicked() instanceof Player viewer)) return;
            if (!menu.canView.getAsBoolean()) {
                Bukkit.getScheduler()
                        .runTask(
                                StaffGen.getPlugin(StaffGen.class),
                                () -> {
                                    if (viewer.getOpenInventory().getTopInventory().getHolder()
                                            == menu) viewer.closeInventory();
                                });
                return;
            }
            if (button == null
                    || !button.specialClicks() && !event.isLeftClick() && !event.isRightClick())
                return;
            StaffGen plugin = StaffGen.getPlugin(StaffGen.class);
            ClickType clicked = event.getClick();
            // Opening or closing an inventory inside InventoryClickEvent can corrupt the client's
            // view.
            Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                if (!viewer.isOnline()
                                        || viewer.getOpenInventory().getTopInventory().getHolder()
                                                != menu
                                        || !menu.canView.getAsBoolean()
                                        || !plugin.allowed(viewer, button.permission())) return;
                                viewer.closeInventory();
                                try {
                                    button.click().accept(clicked);
                                } catch (IllegalArgumentException rejected) {
                                    plugin.tell(viewer, plugin.tr(rejected.getMessage()));
                                }
                            });
        }

        /** Block inventory drag transfers across managed menus. */
        @EventHandler
        public void drag(InventoryDragEvent event) {
            if (event.getView().getTopInventory().getHolder() instanceof StaffMenu)
                event.setCancelled(true);
        }
    }
}
