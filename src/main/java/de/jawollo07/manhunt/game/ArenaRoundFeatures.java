package de.jawollo07.manhunt.game;

import de.jawollo07.manhunt.ManHuntPlugin;
import de.jawollo07.manhunt.arena.ArenaBounds;
import de.jawollo07.manhunt.player.PlayerStatus;
import de.jawollo07.manhunt.teams.Team;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** Per-arena round modifiers: shrinking border, random potion events and compass tracking. */
public final class ArenaRoundFeatures implements Listener {
    private static final String TRACKER_NAME = ChatColor.GOLD + "ManHunt-Tracker";
    private static final Set<String> SUPPORTED_EVENTS = Set.of(
            "speed", "jump", "haste", "night_vision", "slow_falling", "glowing", "slowness", "darkness"
    );

    private final ManHuntPlugin plugin;
    private final GameManager gameManager;
    private final Map<UUID, Long> trackerCooldowns = new HashMap<>();
    private final Set<UUID> trackerInventoryFullNotified = new HashSet<>();
    private final NamespacedKey trackerKey;
    private UUID activeGameId;
    private long lastRandomEventSecond;
    private boolean borderTransitionStarted;

    public ArenaRoundFeatures(ManHuntPlugin plugin, GameManager gameManager) {
        this.plugin = plugin;
        this.gameManager = gameManager;
        this.trackerKey = new NamespacedKey(plugin, "player_tracker");
    }

    public void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    private void tick() {
        Game game = gameManager.getActiveGame().orElse(null);
        if (game == null || !game.isRunning() || game.getMapInstance().isEmpty()) {
            activeGameId = null;
            trackerCooldowns.clear();
            trackerInventoryFullNotified.clear();
            borderTransitionStarted = false;
            return;
        }
        if (!game.getId().equals(activeGameId)) {
            activeGameId = game.getId();
            lastRandomEventSecond = 0L;
            borderTransitionStarted = false;
            trackerCooldowns.clear();
            trackerInventoryFullNotified.clear();
            initializeBorder(game);
        }

        long elapsed = game.getStartedAt()
                .map(start -> Math.max(0L, java.time.Duration.between(start, java.time.Instant.now()).getSeconds()))
                .orElse(0L);
        if (game.getArena().modeBooleanSetting("general", "tracking_enabled", false)) {
            maintainTrackersAndCompass(game);
        }
        updateShrinkingBorder(game, elapsed);
        triggerRandomEvent(game, elapsed);
    }

    private void initializeBorder(Game game) {
        if (!game.getArena().modeBooleanSetting("general", "shrinking_border_enabled", false)) return;
        try {
            World world = plugin.getMapManager().getWorld(game.getMapInstance().orElseThrow());
            org.bukkit.WorldBorder border = world.getWorldBorder();
            if (ArenaBounds.from(game.getArena()).isEmpty()) {
                Location center = game.getArena().spawnPoint("default")
                        .map(point -> point.toLocation(world)).orElseGet(world::getSpawnLocation);
                border.setCenter(center.getX(), center.getZ());
            }
            int configuredStart = clamp(game.getArena().modeIntSetting("general", "shrinking_border_start_size", 0), 0, 10000);
            double startSize = configuredStart > 0 ? configuredStart : border.getSize();
            if (!Double.isFinite(startSize) || startSize > 1000000.0) startSize = 500.0;
            border.setSize(Math.max(16.0, startSize));
        } catch (IllegalStateException exception) {
            plugin.getLogger().warning("Could not initialize shrinking arena border: " + exception.getMessage());
        }
    }

    private void updateShrinkingBorder(Game game, long elapsed) {
        if (!game.getArena().modeBooleanSetting("general", "shrinking_border_enabled", false)
                || borderTransitionStarted) return;
        int delay = clamp(game.getArena().modeIntSetting("general", "shrinking_border_delay_seconds", 300), 0, 7200);
        if (elapsed < delay) return;
        try {
            World world = plugin.getMapManager().getWorld(game.getMapInstance().orElseThrow());
            org.bukkit.WorldBorder border = world.getWorldBorder();
            int configuredStart = clamp(game.getArena().modeIntSetting("general", "shrinking_border_start_size", 0), 0, 10000);
            double currentSize = configuredStart > 0 ? configuredStart : border.getSize();
            if (!Double.isFinite(currentSize) || currentSize > 1000000.0) currentSize = 500.0;
            int finalSize = clamp(game.getArena().modeIntSetting("general", "shrinking_border_end_size", 30), 5, 10000);
            finalSize = (int) Math.min(finalSize, Math.max(16.0, currentSize));
            int duration = clamp(game.getArena().modeIntSetting("general", "shrinking_border_duration_seconds", 600), 1, 14400);
            border.setSize(Math.max(5.0, finalSize), duration);
            borderTransitionStarted = true;
            broadcast(game, "§cDie Arena beginnt zu schrumpfen! Endgröße: " + finalSize + " Blöcke.");
        } catch (IllegalStateException exception) {
            plugin.getLogger().warning("Could not start shrinking arena border: " + exception.getMessage());
        }
    }

    private void triggerRandomEvent(Game game, long elapsed) {
        if (!game.getArena().modeBooleanSetting("general", "random_events_enabled", false)) return;
        int interval = clamp(game.getArena().modeIntSetting("general", "random_events_interval_seconds", 180), 15, 7200);
        if (elapsed < interval || elapsed - lastRandomEventSecond < interval) return;
        List<String> pool = parseEventPool(game.getArena().modeSetting("general", "random_events_pool",
                "speed,jump,haste,night_vision,slow_falling,glowing"));
        if (pool.isEmpty()) return;
        lastRandomEventSecond = elapsed;
        String selected = pool.get(ThreadLocalRandom.current().nextInt(pool.size()));
        int duration = clamp(game.getArena().modeIntSetting("general", "random_events_duration_seconds", 30), 5, 600);
        int amplifier = clamp(game.getArena().modeIntSetting("general", "random_events_amplifier", 0), 0, 4);
        PotionEffectType type = effectType(selected);
        if (type == null) return;
        for (GamePlayer participant : game.getPlayers()) {
            if (participant.getStatus() != PlayerStatus.PLAYING) continue;
            Player player = Bukkit.getPlayer(participant.getUniqueId());
            if (player == null || !player.isOnline()) continue;
            player.addPotionEffect(new PotionEffect(type, duration * 20, amplifier, false, true, true));
        }
        broadcast(game, "§dZufälliges Event: §f" + eventLabel(selected) + " §7(" + duration + " Sekunden)");
    }

    private List<String> parseEventPool(String encoded) {
        if (encoded == null || encoded.isBlank()) return List.of();
        List<String> result = new ArrayList<>();
        for (String value : encoded.split(",")) {
            String key = value.trim().toLowerCase(Locale.ROOT);
            if (SUPPORTED_EVENTS.contains(key) && !result.contains(key)) result.add(key);
        }
        return result;
    }

    private PotionEffectType effectType(String key) {
        return switch (key) {
            case "speed" -> PotionEffectType.SPEED;
            case "jump" -> PotionEffectType.JUMP_BOOST;
            case "haste" -> PotionEffectType.HASTE;
            case "night_vision" -> PotionEffectType.NIGHT_VISION;
            case "slow_falling" -> PotionEffectType.SLOW_FALLING;
            case "glowing" -> PotionEffectType.GLOWING;
            case "slowness" -> PotionEffectType.SLOWNESS;
            case "darkness" -> PotionEffectType.DARKNESS;
            default -> null;
        };
    }

    private String eventLabel(String key) {
        return switch (key) {
            case "speed" -> "Schnelligkeit";
            case "jump" -> "Sprungkraft";
            case "haste" -> "Eile";
            case "night_vision" -> "Nachtsicht";
            case "slow_falling" -> "Schwerelosigkeit";
            case "glowing" -> "Leuchten";
            case "slowness" -> "Langsamkeit";
            case "darkness" -> "Dunkelheit";
            default -> key;
        };
    }

    /**
     * Reissues a tracker to late joiners/reconnecting players and keeps its compass
     * target synchronized with the moving opponent. A full inventory is retried
     * without dropping a fresh compass every tick.
     */
    private void maintainTrackersAndCompass(Game game) {
        int range = clamp(game.getArena().modeIntSetting("general", "tracking_range", 128), 8, 2048);
        for (GamePlayer participant : game.getPlayers()) {
            if (participant.getStatus() != PlayerStatus.PLAYING) continue;
            Player player = Bukkit.getPlayer(participant.getUniqueId());
            if (player == null || !player.isOnline()) continue;
            if (!hasTracker(player)) {
                ItemStack tracker = createTracker();
                Map<Integer, ItemStack> leftovers = player.getInventory().addItem(tracker);
                if (!leftovers.isEmpty()) {
                    if (trackerInventoryFullNotified.add(player.getUniqueId())) {
                        player.sendMessage("§eDein Tracker konnte nicht ausgegeben werden: Dein Inventar ist voll. Schaffe einen freien Platz.");
                    }
                    continue;
                }
                trackerInventoryFullNotified.remove(player.getUniqueId());
                player.sendMessage("§6Du hast einen Spieler-Tracker erhalten.");
            }
            Player target = findNearestOpponent(game, player, range);
            if (target != null) {
                player.setCompassTarget(target.getLocation());
            } else {
                // Do not leave the compass pointing at a stale position after a target
                // disconnects, dies, changes dimension, or moves outside the configured range.
                player.setCompassTarget(player.getLocation());
            }
        }
    }

    private ItemStack createTracker() {
        ItemStack tracker = new ItemStack(Material.COMPASS);
        ItemMeta meta = tracker.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(TRACKER_NAME);
            meta.setLore(List.of(ChatColor.GRAY + "Rechtsklick: Gegner-Tracker aktualisieren"));
            meta.getPersistentDataContainer().set(trackerKey, PersistentDataType.BYTE, (byte) 1);
            tracker.setItemMeta(meta);
        }
        return tracker;
    }

    private boolean hasTracker(Player player) {
        return java.util.Arrays.stream(player.getInventory().getContents())
                .anyMatch(item -> item != null && item.getType() == Material.COMPASS && isTracker(item));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTrackerUse(PlayerInteractEvent event) {
        if (event.getHand() != null && event.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) return;
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack item = event.getItem();
        if (item == null || item.getType() != Material.COMPASS || !isTracker(item)) return;
        Game game = gameManager.getActiveGame().orElse(null);
        if (game == null || !game.isRunning()
                || !game.getArena().modeBooleanSetting("general", "tracking_enabled", false)
                || game.getPlayer(event.getPlayer().getUniqueId())
                        .filter(participant -> participant.getStatus() == PlayerStatus.PLAYING).isEmpty()) return;
        event.setCancelled(true);
        Player hunter = event.getPlayer();
        long now = System.currentTimeMillis();
        long readyAt = trackerCooldowns.getOrDefault(hunter.getUniqueId(), 0L);
        if (now < readyAt) {
            hunter.sendActionBar(net.kyori.adventure.text.Component.text("§eTracker bereit in "
                    + Math.max(1L, (readyAt - now + 999L) / 1000L) + "s"));
            return;
        }
        int range = clamp(game.getArena().modeIntSetting("general", "tracking_range", 128), 8, 2048);
        Player target = findNearestOpponent(game, hunter, range);
        if (target == null) {
            hunter.sendMessage("§cKein Gegner in deiner Tracking-Reichweite gefunden.");
            return;
        }
        hunter.setCompassTarget(target.getLocation());
        int cooldown = clamp(game.getArena().modeIntSetting("general", "tracking_cooldown_seconds", 30), 0, 3600);
        trackerCooldowns.put(hunter.getUniqueId(), now + cooldown * 1000L);
        hunter.sendMessage("§6Tracker: §f" + target.getName() + " §7ist ungefähr "
                + Math.round(hunter.getLocation().distance(target.getLocation())) + " Blöcke entfernt.");
    }

    private Player findNearestOpponent(Game game, Player hunter, int range) {
        UUID assignedTarget = game.getMode().getTrackingTarget(hunter.getUniqueId()).orElse(null);
        if (assignedTarget != null) {
            // Modes with a personal target (especially Assassin) must never silently
            // track an unrelated opponent when that assigned target is unavailable.
            if (assignedTarget.equals(hunter.getUniqueId())) return null;
            Player target = Bukkit.getPlayer(assignedTarget);
            if (target == null || !target.isOnline() || !target.getWorld().equals(hunter.getWorld())
                    || game.getPlayer(assignedTarget).filter(p -> p.getStatus() == PlayerStatus.PLAYING).isEmpty()
                    || hunter.getLocation().distanceSquared(target.getLocation()) > (double) range * range) {
                return null;
            }
            return target;
        }
        Team ownTeam = game.getTeamManager().getTeamOf(hunter.getUniqueId()).orElse(null);
        String ownRole = game.getRoleManager().getRoleId(hunter.getUniqueId()).orElse("");
        Player nearest = null;
        double bestDistance = (double) range * range;
        for (GamePlayer participant : game.getPlayers()) {
            if (participant.getUniqueId().equals(hunter.getUniqueId())
                    || participant.getStatus() != PlayerStatus.PLAYING) continue;
            Player candidate = Bukkit.getPlayer(participant.getUniqueId());
            if (candidate == null || !candidate.isOnline() || !candidate.getWorld().equals(hunter.getWorld())) continue;
            Team otherTeam = game.getTeamManager().getTeamOf(candidate.getUniqueId()).orElse(null);
            if (ownTeam != null && otherTeam != null && ownTeam.getId().equals(otherTeam.getId())) continue;
            String otherRole = game.getRoleManager().getRoleId(candidate.getUniqueId()).orElse("");
            if (!ownRole.isBlank() && ownRole.equalsIgnoreCase(otherRole)) continue;
            double distance = hunter.getLocation().distanceSquared(candidate.getLocation());
            if (distance <= bestDistance) {
                bestDistance = distance;
                nearest = candidate;
            }
        }
        return nearest;
    }

    private boolean isTracker(ItemStack item) {
        if (item == null || item.getType() != Material.COMPASS || !item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return false;
        // Persistent data is authoritative; display-name fallback keeps existing
        // trackers from already-running rounds/configurations compatible.
        return meta.getPersistentDataContainer().has(trackerKey, PersistentDataType.BYTE)
                || (meta.hasDisplayName() && TRACKER_NAME.equals(meta.getDisplayName()));
    }

    private void broadcast(Game game, String message) {
        for (GamePlayer participant : game.getPlayers()) {
            Player player = Bukkit.getPlayer(participant.getUniqueId());
            if (player != null && player.isOnline()) player.sendMessage(message);
        }
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
