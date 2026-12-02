package de.jawollo07.manhunt.storage;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.jawollo07.manhunt.ManHuntPlugin;
import de.jawollo07.manhunt.arena.Arena;
import de.jawollo07.manhunt.arena.StartInventoryData;
import net.kyori.adventure.text.Component;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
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
        } else {
            // Migrate older generated Hogwarts profiles without overwriting user edits.
            try (InputStream resource = plugin.getResource("profiles/hogwarts.json")) {
                if (resource != null) {
                    JsonObject defaults;
                    try (InputStreamReader reader = new InputStreamReader(resource, StandardCharsets.UTF_8)) {
                        defaults = JsonParser.parseReader(reader).getAsJsonObject();
                    }
                    JsonObject existing = JsonParser.parseString(Files.readString(bundledDefault)).getAsJsonObject();
                    if (!existing.has("startInventories") && defaults.has("startInventories")) {
                        existing.add("startInventories", defaults.get("startInventories").deepCopy());
                        Files.writeString(bundledDefault, new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(existing));
                        plugin.getLogger().info("Added the bundled JSON start inventories to the existing Hogwarts profile.");
                    }
                }
            } catch (RuntimeException exception) {
                plugin.getLogger().warning("Could not migrate the existing Hogwarts profile: " + exception.getMessage());
            }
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
                    if (root.has("startInventories")) {
                        if (!root.get("startInventories").isJsonObject()) {
                            throw new IllegalArgumentException("startInventories must be a JSON object");
                        }
                        parseStartInventories(root.getAsJsonObject("startInventories"));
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
        if (profile.has("startInventories") && profile.get("startInventories").isJsonObject()) {
            // Convert the portable JSON definitions into the existing versioned Bukkit format.
            for (Map.Entry<String, String> loadout :
                    parseStartInventories(profile.getAsJsonObject("startInventories")).entrySet()) {
                updated = updated.withModeSetting("loadouts", loadout.getKey(), loadout.getValue());
            }
        }
        return updated;
    }


    /**
     * Parses portable JSON loadouts and encodes them into the same versioned format
     * used by the in-game arena loadout editor.
     */
    private Map<String, String> parseStartInventories(JsonObject definitions) {
        Map<String, String> encoded = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : definitions.entrySet()) {
            String key = normalize(entry.getKey());
            if (!key.matches("[a-z0-9_-]{1,64}")) {
                throw new IllegalArgumentException("Invalid start inventory key: " + entry.getKey());
            }
            if (!entry.getValue().isJsonObject()) {
                throw new IllegalArgumentException("Start inventory '" + key + "' must be an object");
            }
            JsonObject definition = entry.getValue().getAsJsonObject();
            ItemStack[] contents = new ItemStack[36];
            ItemStack[] armor = new ItemStack[4]; // boots, leggings, chestplate, helmet
            ItemStack[] extra = new ItemStack[1]; // offhand

            JsonArray items = array(definition, "items");
            for (JsonElement element : items) {
                if (!element.isJsonObject()) throw new IllegalArgumentException("Invalid item in loadout '" + key + "'");
                JsonObject item = element.getAsJsonObject();
                int slot = integer(item, "slot", -1);
                if (slot < 0 || slot >= contents.length) {
                    throw new IllegalArgumentException("Slot must be between 0 and 35 in loadout '" + key + "'");
                }
                if (contents[slot] != null) {
                    throw new IllegalArgumentException("Duplicate slot " + slot + " in loadout '" + key + "'");
                }
                contents[slot] = parseProfileItem(item, key);
            }

            JsonObject armorObject = object(definition, "armor");
            String[] armorKeys = {"boots", "leggings", "chestplate", "helmet"};
            for (int i = 0; i < armorKeys.length; i++) {
                JsonElement armorElement = armorObject.get(armorKeys[i]);
                if (armorElement != null && !armorElement.isJsonNull()) {
                    if (!armorElement.isJsonObject()) throw new IllegalArgumentException("armor." + armorKeys[i] + " must be an object");
                    armor[i] = parseProfileItem(armorElement.getAsJsonObject(), key);
                }
            }

            JsonElement offhand = definition.get("offhand");
            if (offhand != null && !offhand.isJsonNull()) {
                if (!offhand.isJsonObject()) throw new IllegalArgumentException("offhand must be an object");
                extra[0] = parseProfileItem(offhand.getAsJsonObject(), key);
            }

            try {
                encoded.put(key, new StartInventoryData(contents, armor, extra).encode());
            } catch (IOException exception) {
                throw new IllegalArgumentException("Could not encode start inventory '" + key + "'", exception);
            }
        }
        return encoded;
    }

    private ItemStack parseProfileItem(JsonObject item, String loadoutKey) {
        String materialName = string(item, "material", "").trim();
        Material material = Material.matchMaterial(materialName);
        if (material == null || !material.isItem() || material.isAir()) {
            throw new IllegalArgumentException("Unknown/non-item material '" + materialName + "' in loadout '" + loadoutKey + "'");
        }
        int amount = integer(item, "amount", 1);
        if (amount < 1 || amount > material.getMaxStackSize()) {
            throw new IllegalArgumentException("Invalid amount for " + materialName + " in loadout '" + loadoutKey + "'");
        }

        ItemStack stack = new ItemStack(material, amount);
        ItemMeta meta = stack.getItemMeta();
        String displayName = string(item, "name", "");
        if (!displayName.isBlank()) meta.displayName(Component.text(displayName));

        JsonArray lore = array(item, "lore");
        if (!lore.isEmpty()) {
            List<Component> lines = new ArrayList<>();
            for (JsonElement line : lore) {
                if (!line.isJsonPrimitive()) throw new IllegalArgumentException("Lore entries must be strings");
                lines.add(Component.text(line.getAsString()));
            }
            meta.lore(lines);
        }

        JsonObject enchantments = object(item, "enchantments");
        for (Map.Entry<String, JsonElement> enchantmentEntry : enchantments.entrySet()) {
            if (!enchantmentEntry.getValue().isJsonPrimitive()) {
                throw new IllegalArgumentException("Enchantment level must be an integer");
            }
            String enchantmentKey = enchantmentEntry.getKey().toLowerCase(Locale.ROOT);
            Enchantment enchantment = Enchantment.getByKey(NamespacedKey.minecraft(enchantmentKey));
            if (enchantment == null) {
                throw new IllegalArgumentException("Unknown enchantment: " + enchantmentKey);
            }
            int level = enchantmentEntry.getValue().getAsInt();
            if (level < 1 || level > 255) throw new IllegalArgumentException("Invalid enchantment level: " + level);
            meta.addEnchant(enchantment, level, true);
        }

        if (!string(item, "potionType", "").isBlank() && meta instanceof PotionMeta potionMeta) {
            String potionType = string(item, "potionType", "").trim().toUpperCase(Locale.ROOT);
            try {
                potionMeta.setBasePotionType(PotionType.valueOf(potionType));
            } catch (IllegalArgumentException exception) {
                throw new IllegalArgumentException("Unknown potionType '" + potionType + "' in loadout '" + loadoutKey + "'");
            }
        }
        stack.setItemMeta(meta);
        return stack;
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
