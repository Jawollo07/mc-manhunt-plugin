package de.jawollo07.manhunt.game;

import de.jawollo07.manhunt.ManHuntPlugin;
import de.jawollo07.manhunt.arena.ArenaBounds;
import de.jawollo07.manhunt.storage.JsonProfileManager;
import org.bukkit.Material;
import org.bukkit.block.Chest;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.LootGenerateEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Applies arena-specific loot profiles only inside the disposable working copy.
 * Existing pre-filled map chests are randomized lazily on their first interaction;
 * loot-table chests are handled through LootGenerateEvent.
 */
public final class RandomLootListener implements Listener {
    private final ManHuntPlugin plugin;
    private final GameManager gameManager;
    private UUID selectedWorldId;
    private final Set<BlockPosition> randomizedChests = new HashSet<>();

    public RandomLootListener(ManHuntPlugin plugin, GameManager gameManager) {
        this.plugin = plugin;
        this.gameManager = gameManager;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLootGenerate(LootGenerateEvent event) {
        Game game = activeGameFor(event.getWorld().getName());
        if (game == null || !(event.getInventoryHolder() instanceof Chest chest)) return;
        if (!isInsideArena(game, chest)) return;

        List<ItemStack> generated = generateLoot(game, chest.getBlock().getX(),
                chest.getBlock().getY(), chest.getBlock().getZ(), event.getWorld().getUID());
        if (generated == null) return;

        event.getLoot().clear();
        event.getLoot().addAll(generated);
        plugin.getLogger().fine("Generated " + generated.size() + " JSON/legacy loot stacks in "
                + event.getWorld().getName());
    }

    /**
     * LootGenerateEvent is not fired for chests that already contain static items
     * in a downloaded map. Replace those contents just before the first opening.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChestOpen(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) return;
        if (!(event.getClickedBlock().getState() instanceof Chest chest)) return;

        Game game = activeGameFor(chest.getWorld().getName());
        if (game == null || !isInsideArena(game, chest)) return;

        List<ItemStack> generated = generateLoot(game, chest.getBlock().getX(),
                chest.getBlock().getY(), chest.getBlock().getZ(), chest.getWorld().getUID());
        if (generated == null) return;

        Inventory inventory = chest.getInventory();
        inventory.clear();
        for (ItemStack item : generated) inventory.addItem(item);
    }

    private Game activeGameFor(String worldName) {
        Game game = gameManager.getActiveGame().orElse(null);
        if (game == null || !game.isRunning()
                || !game.getArena().modeBooleanSetting("general", "random_loot_enabled", false)) return null;
        var mapInstance = game.getMapInstance().orElse(null);
        if (mapInstance == null || !mapInstance.worldName().equals(worldName)) return null;
        return game;
    }

    private boolean isInsideArena(Game game, Chest chest) {
        try {
            ArenaBounds bounds = ArenaBounds.from(game.getArena()).orElse(null);
            if (bounds == null) return true;
            var block = chest.getBlock();
            return bounds.contains(block.getX(), block.getY(), block.getZ());
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().warning("Invalid arena bounds; skipping random loot: " + exception.getMessage());
            return false;
        }
    }

    /**
     * Returns null when this chest should keep its original contents, or a generated
     * list (possibly empty) when the profile has been applied.
     */
    private List<ItemStack> generateLoot(Game game, int x, int y, int z, UUID worldId) {
        if (!worldId.equals(selectedWorldId)) {
            randomizedChests.clear();
            selectedWorldId = worldId;
        }
        BlockPosition position = new BlockPosition(x, y, z);
        if (randomizedChests.contains(position)) return null;

        String profileId = game.getArena().modeSetting("general", "random_loot_profile", "").trim();
        JsonProfileManager.LootProfile profile = profileId.isBlank() ? null
                : plugin.getJsonProfileManager().lootProfile(profileId).orElse(null);

        int chance = profile != null ? profile.chance()
                : clamp(game.getArena().modeIntSetting("general", "random_loot_chance", 20), 0, 100);
        int minDistance = profile != null ? profile.minDistance()
                : clamp(game.getArena().modeIntSetting("general", "random_loot_min_distance", 20), 0, 128);
        if (chance == 0 || ThreadLocalRandom.current().nextInt(100) >= chance) return null;

        long minDistanceSquared = (long) minDistance * minDistance;
        if (minDistance > 0 && randomizedChests.stream().anyMatch(existing -> {
            long dx = (long) existing.x() - x;
            long dy = (long) existing.y() - y;
            long dz = (long) existing.z() - z;
            return dx * dx + dy * dy + dz * dz < minDistanceSquared;
        })) return null;

        List<ItemStack> generated;
        if (profile != null) {
            generated = profile.generate();
        } else {
            Set<Material> pool = RandomLootPool.parse(
                    game.getArena().modeSetting("general", "random_loot_pool", ""));
            if (pool.isEmpty()) return null;
            generated = generateLegacy(pool);
        }
        if (generated.isEmpty()) return null;
        randomizedChests.add(position);
        return generated;
    }

    private List<ItemStack> generateLegacy(Set<Material> pool) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        List<Material> materials = List.copyOf(pool);
        int rolls = random.nextInt(4, 9);
        List<ItemStack> generated = new ArrayList<>(rolls);
        for (int i = 0; i < rolls; i++) {
            Material material = materials.get(random.nextInt(materials.size()));
            int max = material.getMaxStackSize();
            int amount = max <= 1 ? 1 : random.nextInt(1, Math.min(max, 12) + 1);
            generated.add(new ItemStack(material, amount));
        }
        return generated;
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private record BlockPosition(int x, int y, int z) { }
}
