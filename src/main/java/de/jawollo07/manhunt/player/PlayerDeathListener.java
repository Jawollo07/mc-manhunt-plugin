package de.jawollo07.manhunt.player;

import de.jawollo07.manhunt.game.Game;
import de.jawollo07.manhunt.game.GamePlayer;
import de.jawollo07.manhunt.game.GameLifecycleService;
import de.jawollo07.manhunt.game.GameManager;
import de.jawollo07.manhunt.game.GameState;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;

import java.util.Objects;

/** Routes in-round deaths to the active mode without allowing vanilla item loss. */
public final class PlayerDeathListener implements Listener {
    private final GameManager gameManager;
    private final GameLifecycleService lifecycle;

    public PlayerDeathListener(GameManager gameManager, GameLifecycleService lifecycle) {
        this.gameManager = Objects.requireNonNull(gameManager, "gameManager");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerDeath(PlayerDeathEvent event) {
        Player victim = event.getEntity();
        Game game = gameManager.getActiveGame().orElse(null);
        if (game == null || game.getState() != GameState.RUNNING || !game.hasPlayer(victim.getUniqueId())) return;

        event.setKeepInventory(true);
        event.setKeepLevel(true);
        event.getDrops().clear();
        // Player#getKiller() can retain an earlier attacker even when the
        // final cause of death is fall damage, lava, drowning, etc. Attribute a
        // kill only when the fatal damage event itself came from a player.
        Player killer = null;
        EntityDamageEvent finalDamage = victim.getLastDamageCause();
        if (finalDamage instanceof EntityDamageByEntityEvent byEntity) {
            if (byEntity.getDamager() instanceof Player directAttacker) {
                killer = directAttacker;
            } else if (byEntity.getDamager() instanceof Projectile projectile
                    && projectile.getShooter() instanceof Player projectileShooter) {
                killer = projectileShooter;
            }
        }
        String previousRole = game.getRoleManager().getRoleId(victim.getUniqueId()).orElse("");
        lifecycle.playerDied(victim.getUniqueId(), killer == null ? null : killer.getUniqueId());
        String currentRole = game.getRoleManager().getRoleId(victim.getUniqueId()).orElse("");
        boolean converted = !previousRole.equals("infected") && currentRole.equals("infected");
        GamePlayer participant = game.getPlayer(victim.getUniqueId()).orElse(null);
        boolean remainsInRound = participant != null && participant.getStatus() == PlayerStatus.PLAYING;
        String message;
        if (converted) {
            message = "☣ " + victim.getName() + " wurde von einem Infizierten angesteckt!";
        } else if (remainsInRound) {
            String roleLabel = currentRole.equalsIgnoreCase("infected") ? "Infizierter" : "Überlebender";
            message = "☠ " + victim.getName() + " ist gestorben und bleibt " + roleLabel + ".";
        } else {
            message = "☠ " + victim.getName() + " ist ausgeschieden.";
        }
        if (killer != null) message += " (Killer: " + killer.getName() + ")";
        event.deathMessage(Component.text(message));
        if (!converted && !remainsInRound && victim.isOnline()) {
            victim.sendMessage("§7Du bist ausgeschieden. §eDu kannst als Spectator mit Rechtsklick auf einen Spieler wechseln.");
        }
    }
}
