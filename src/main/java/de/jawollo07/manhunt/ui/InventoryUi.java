package de.jawollo07.manhunt.ui;

import org.bukkit.Material;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Shared, non-interactive inventory decoration for ManHunt menus.
 * Existing menu controls are never overwritten.
 */
public final class InventoryUi {
    private InventoryUi() { }

    public static void frame(Inventory inventory) {
        if (inventory == null || inventory.getSize() < 18 || inventory.getSize() % 9 != 0) return;
        int rows = inventory.getSize() / 9;
        ItemStack pane = new ItemStack(Material.BLACK_STAINED_GLASS_PANE);
        ItemMeta meta = pane.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(" ");
            pane.setItemMeta(meta);
        }
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            int row = slot / 9;
            int column = slot % 9;
            boolean edge = row == 0 || row == rows - 1 || column == 0 || column == 8;
            if (edge && inventory.getItem(slot) == null) inventory.setItem(slot, pane);
        }
    }
}
