package de.jawollo07.manhunt.player;

import de.jawollo07.manhunt.ManHuntPlugin;
import de.jawollo07.manhunt.game.Game;
import de.jawollo07.manhunt.game.GamePlayer;
import de.jawollo07.manhunt.game.GameLifecycleService;
import de.jawollo07.manhunt.game.GameManager;
import de.jawollo07.manhunt.game.GameState;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerRespawnEvent;

import java.util.Objects;

/**
 * Keeps in-round respawns inside the disposable arena world. This is
 * especially important for Infection, where a dead survivor becomes infected
 * and must return to the infected team's spawn instead of the server spawn.
 */
public final class PlayerRespawnListener implements Listener {
    private final ManHuntPlugin plugin;
    private final GameManager gameManager;
    private final GameLifecycleService lifecycle;

    public PlayerRespawnListener(ManHuntPlugin plugin, GameManager gameManager, GameLifecycleService lifecycle) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.gameManager = Objects.requireNonNull(gameManager, "gameManager");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onRespawn(PlayerRespawnEvent event) {
        Game game = gameManager.getActiveGame().orElse(null);
        if (game == null || game.getState() != GameState.RUNNING
                || !game.hasPlayer(event.getPlayer().getUniqueId())) return;

        Location arenaSpawn = lifecycle.getRespawnLocation(event.getPlayer().getUniqueId());
        if (arenaSpawn != null) event.setRespawnLocation(arenaSpawn);

        java.util.UUID playerId = event.getPlayer().getUniqueId();
        // Potion effects and other role state applied during PlayerRespawnEvent
        // can be cleared by Bukkit while the player is being recreated. Restore
        // mode-specific state one tick later, but only if this is still the same
        // running game and the participant remains active.
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            Game active = gameManager.getActiveGame().orElse(null);
            if (active != game || active.getState() != GameState.RUNNING) return;
            GamePlayer participant = active.getPlayer(playerId).orElse(null);
            if (participant == null || participant.getStatus() != PlayerStatus.PLAYING) return;
            active.getMode().onPlayerRespawn(active, participant);
        }, 1L);
    }
}
