package de.jawollo07.manhunt.storage;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.jawollo07.manhunt.ManHuntPlugin;
import de.jawollo07.manhunt.arena.Arena;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;

/**
 * Loads data-driven game profiles from the plugin profiles directory, including nested folders.
 *
 * A profile can contain an arenaSettings object and a weighted loot definition.
 * Values are validated when loaded; a malformed profile is skipped without
 * preventing the plugin from starting.
 */
public final class JsonProfileManager {
    private final ManHuntPlugin plugin;
    private final Path directory;
    private final Map<String, JsonObject> profiles = new LinkedHashMap<>();

    public JsonProfileManager(ManHuntPlugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.directory = plugin.getDataFolder().toPath().resolve("profiles");
    }

    public synchronized void reload() throws IOException {
        Files.createDirectories(directory);
        Path bundledDefault = directory.resolve("hogwarts.json");
        if (!Files.exists(bundledDefault)) {
            plugin.saveResource("profiles/hogwarts.json", false);
        }

        Map<String, JsonObject> loaded = new LinkedHashMap<>();
        try (Stream<Path> paths = Files.walk(directory)) {
            for (Path path : paths.filter(Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .sorted().toList()) {
                try {
                    JsonElement parsed = JsonParser.parseString(Files.readString(path));
                    if (!parsed.isJsonObject()) throw new IllegalArgumentException("Root must be a JSON object");
                    JsonObject root = parsed.getAsJsonObject();
                    String id = string(root, "id", stripExtension(path.getFileName().toString()));
                    if (!id.matches("[a-zA-Z0-9_-]{1,48}")) {
                        throw new IllegalArgumentException("Invalid profile id: " + id);
                    }
                    if (root.has("arenaSettings") && !root.get("arenaSettings").isJsonObject()) {
                        throw new IllegalArgumentException("arenaSettings must be a JSON object");
                    }
                    if (root.has("loot")) {
                        if (!root.get("loot").isJsonObject()) throw new IllegalArgumentException("loot must be a JSON object");
                        parseLoot(root.getAsJsonObject("loot"));
                    }
                    loaded.put(id.toLowerCase(Locale.ROOT), root.deepCopy());
                } catch (RuntimeException exception) {
                    plugin.getLogger().warning("Skipping invalid JSON profile " + path + ": " + exception.getMessage());
                }
            }
        }
        profiles.clear();
        profiles.putAll(loaded);
        plugin.getLogger().info("Loaded " + profiles.size() + " JSON profile(s).");
    }

    public synchronized List<String> profileIds() {
        return profiles.keySet().stream().sorted().toList();
    }

    public synchronized Optional<String> displayName(String id) {
        JsonObject profile = profiles.get(normalize(id));
        if (profile == null) return Optional.empty();
        return Optional.of(string(profile, "name", id));
    }

    public synchronized boolean contains(String id) {
        return profiles.containsKey(normalize(id));
    }

    public synchronized Optional<LootProfile> lootProfile(String id) {
        JsonObject profile = profiles.get(normalize(id));
        if (profile == null || !profile.has("loot") || !profile.get("loot").isJsonObject()) return Optional.empty();
        try {
            return Optional.of(parseLoot(profile.getAsJsonObject("loot")));
        } catch (RuntimeException exception) {
            plugin.getLogger().warning("Invalid loot section in profile '" + id + "': " + exception.getMessage());
            return Optional.empty();
        }
    }

    /** Applies all scalar arena settings and links the profile as the arena's loot source. */
    public synchronized Arena applyToArena(Arena arena, String id) {
        Objects.requireNonNull(arena, "arena");
        JsonObject profile = profiles.get(normalize(id));
        if (profile == null) throw new IllegalArgumentException("Unknown JSON profile: " + id);

        Arena updated = arena;
        JsonElement settingsElement = profile.get("arenaSettings");
        if (settingsElement != null && settingsElement.isJsonObject()) {
            for (Map.Entry<String, JsonElement> mode : settingsElement.getAsJsonObject().entrySet()) {
                if (!mode.getValue().isJsonObject()) continue;
                for (Map.Entry<String, JsonElement> setting : mode.getValue().getAsJsonObject().entrySet()) {
                    JsonElement value = setting.getValue();
                    if (value == null || !value.isJsonPrimitive()) {
                        throw new IllegalArgumentException("arenaSettings values must be JSON strings, numbers or booleans: "
                                + mode.getKey() + "." + setting.getKey());
                    }
                    String encoded = value.getAsString();
                    if (encoded.length() > 1_000_000) {
                        throw new IllegalArgumentException("Arena setting is too long: " + setting.getKey());
                    }
                    updated = updated.withModeSetting(mode.getKey(), setting.getKey(), encoded);
                }
            }
        }
        if (profile.has("loot") && profile.get("loot").isJsonObject()) {
            // Validate before persisting the profile reference.
            parseLoot(profile.getAsJsonObject("loot"));
            updated = updated.withModeSetting("general", "random_loot_profile", normalize(id));
            updated = updated.withModeSetting("general", "random_loot_enabled", "true");
        }
        return updated;
    }

    private LootProfile parseLoot(JsonObject loot) {
        int chance = clamp(integer(loot, "chance", 100), 0, 100);
        int minDistance = clamp(integer(loot, "minDistance", 0), 0, 128);
        JsonObject defaultRolls = object(loot, "rolls");
        int minRolls = clamp(integer(defaultRolls, "min", 2), 1, 54);
        int maxRolls = clamp(integer(defaultRolls, "max", 5), minRolls, 54);
        JsonArray tiersJson = array(loot, "tiers");
        List<LootTier> tiers = new ArrayList<>();
        for (JsonElement element : tiersJson) {
            if (!element.isJsonObject()) continue;
            JsonObject tier = element.getAsJsonObject();
            String tierId = string(tier, "id", "tier-" + (tiers.size() + 1));
            int weight = clamp(integer(tier, "weight", 1), 0, 1_000_000);
            JsonObject tierRolls = object(tier, "rolls");
            int tierMin = clamp(integer(tierRolls, "min", minRolls), 1, 54);
            int tierMax = clamp(integer(tierRolls, "max", maxRolls), tierMin, 54);
            JsonArray items = array(tier, "items");
            List<LootEntry> entries = new ArrayList<>();
            for (JsonElement itemElement : items) {
                if (!itemElement.isJsonObject()) continue;
                JsonObject item = itemElement.getAsJsonObject();
                String materialName = string(item, "material", "");
                Material material = Material.matchMaterial(materialName);
                if (material == null || !material.isItem() || material.isAir()) {
                    plugin.getLogger().warning("Unknown/non-item material in loot profile: " + materialName);
                    continue;
                }
                JsonObject amount = object(item, "amount");
                int minimum = clamp(integer(amount, "min", 1), 1, material.getMaxStackSize());
                int maximum = clamp(integer(amount, "max", minimum), minimum, material.getMaxStackSize());
                int itemWeight = clamp(integer(item, "weight", 1), 1, 1_000_000);
                String potionType = string(item, "potionType", "").trim().toUpperCase(Locale.ROOT);
                if (!potionType.isBlank()) {
                    try {
                        PotionType.valueOf(potionType);
                    } catch (IllegalArgumentException exception) {
                        plugin.getLogger().warning("Unknown potionType in loot profile: " + potionType);
                        potionType = "";
                    }
                }
                entries.add(new LootEntry(material, minimum, maximum, itemWeight, potionType));
            }
            if (weight > 0 && !entries.isEmpty()) {
                tiers.add(new LootTier(tierId, weight, tierMin, tierMax, List.copyOf(entries)));
            }
        }
        if (tiers.isEmpty()) throw new IllegalArgumentException("No usable weighted tiers/items were found");
        return new LootProfile(chance, minDistance, minRolls, maxRolls, List.copyOf(tiers));
    }

    private static JsonObject object(JsonObject parent, String key) {
        JsonElement element = parent == null ? null : parent.get(key);
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : new JsonObject();
    }

    private static JsonArray array(JsonObject parent, String key) {
        JsonElement element = parent == null ? null : parent.get(key);
        return element != null && element.isJsonArray() ? element.getAsJsonArray() : new JsonArray();
    }

    private static String string(JsonObject parent, String key, String fallback) {
        JsonElement element = parent == null ? null : parent.get(key);
        return element != null && element.isJsonPrimitive() ? element.getAsString() : fallback;
    }

    private static int integer(JsonObject parent, String key, int fallback) {
        try {
            JsonElement element = parent == null ? null : parent.get(key);
            return element != null && element.isJsonPrimitive() ? element.getAsInt() : fallback;
        } catch (NumberFormatException | UnsupportedOperationException exception) {
            return fallback;
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String normalize(String id) {
        return id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
    }

    private static String stripExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? filename : filename.substring(0, dot);
    }

    public record LootEntry(Material material, int minAmount, int maxAmount, int weight, String potionType) { }

    public record LootTier(String id, int weight, int minRolls, int maxRolls, List<LootEntry> items) { }

    public record LootProfile(int chance, int minDistance, int minRolls, int maxRolls, List<LootTier> tiers) {
        public List<ItemStack> generate() {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            LootTier tier = chooseTier(random);
            if (tier == null) return List.of();
            int rolls = random.nextInt(tier.minRolls(), tier.maxRolls() + 1);
            List<ItemStack> result = new ArrayList<>(rolls);
            for (int i = 0; i < rolls; i++) {
                LootEntry entry = chooseEntry(tier.items(), random);
                if (entry == null) continue;
                int amount = random.nextInt(entry.minAmount(), entry.maxAmount() + 1);
                ItemStack stack = new ItemStack(entry.material(), amount);
                if (!entry.potionType().isBlank() && stack.getItemMeta() instanceof PotionMeta meta) {
                    meta.setBasePotionType(PotionType.valueOf(entry.potionType()));
                    stack.setItemMeta(meta);
                }
                result.add(stack);
            }
            return List.copyOf(result);
        }

        private LootTier chooseTier(ThreadLocalRandom random) {
            int total = tiers.stream().mapToInt(LootTier::weight).sum();
            if (total <= 0) return null;
            int roll = random.nextInt(total);
            for (LootTier tier : tiers) {
                roll -= tier.weight();
                if (roll < 0) return tier;
            }
            return tiers.get(tiers.size() - 1);
        }

        private LootEntry chooseEntry(List<LootEntry> entries, ThreadLocalRandom random) {
            int total = entries.stream().mapToInt(LootEntry::weight).sum();
            if (total <= 0) return null;
            int roll = random.nextInt(total);
            for (LootEntry entry : entries) {
                roll -= entry.weight();
                if (roll < 0) return entry;
            }
            return entries.get(entries.size() - 1);
        }
    }
}
