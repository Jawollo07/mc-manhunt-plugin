package de.jawollo07.manhunt.game;

import de.jawollo07.manhunt.ManHuntPlugin;
import de.jawollo07.manhunt.player.PlayerStatus;
import de.jawollo07.manhunt.teams.Team;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.ScoreboardManager;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Small, automatically refreshed in-game sidebar for the active round. */
public final class GameHudService {
    private final ManHuntPlugin plugin;
    private final GameManager gameManager;
    private final Map<UUID, Scoreboard> activeBoards = new HashMap<>();
    private final Map<UUID, Scoreboard> previousBoards = new HashMap<>();
    private int taskId = -1;

    public GameHudService(ManHuntPlugin plugin, GameManager gameManager) {
        this.plugin = plugin;
        this.gameManager = gameManager;
    }

    public void start() {
        if (taskId != -1) return;
        taskId = Bukkit.getScheduler().scheduleSyncRepeatingTask(plugin, this::refresh, 20L, 20L);
    }

    public void shutdown() {
        if (taskId != -1) {
            Bukkit.getScheduler().cancelTask(taskId);
            taskId = -1;
        }
        clear();
    }

    private void refresh() {
        Game game = gameManager.getActiveGame().orElse(null);
        if (game == null || game.getState() != GameState.RUNNING) {
            clear();
            return;
        }

        for (GamePlayer participant : game.getPlayers()) {
            Player player = Bukkit.getPlayer(participant.getUniqueId());
            if (player == null || !player.isOnline()) continue;
            Scoreboard board = activeBoards.computeIfAbsent(player.getUniqueId(), ignored -> createBoard(player));
            if (player.getScoreboard() != board) player.setScoreboard(board);
            updateNameTags(game, board);
            List<String> playerLines = buildLines(game, participant);
            Objective objective = board.getObjective("manhunt");
            if (objective == null) continue;
            for (String entry : new ArrayList<>(board.getEntries())) board.resetScores(entry);
            int score = playerLines.size();
            for (String line : playerLines) objective.getScore(line).setScore(score--);
        }
    }

    private Scoreboard createBoard(Player player) {
        ScoreboardManager manager = Bukkit.getScoreboardManager();
        if (manager == null) throw new IllegalStateException("Scoreboard manager is unavailable");
        previousBoards.put(player.getUniqueId(), player.getScoreboard());
        Scoreboard board = manager.getNewScoreboard();
        Objective objective = board.registerNewObjective(
                "manhunt", "dummy", Component.text("MANHUNT", NamedTextColor.GOLD));
        objective.setDisplaySlot(DisplaySlot.SIDEBAR);
        player.setScoreboard(board);
        return board;
    }

    /**
     * Adds visible team/role prefixes to overhead names and the player list.
     * Each participant has a private scoreboard, so this does not overwrite
     * scoreboard teams owned by other plugins.
     */
    private void updateNameTags(Game game, Scoreboard board) {
        for (org.bukkit.scoreboard.Team existing : new ArrayList<>(board.getTeams())) {
            if (existing.getName().startsWith("mh_")) existing.unregister();
        }

        String mode = game.getMode().getId().toLowerCase(java.util.Locale.ROOT);
        if (!List.of("assassin", "hitman", "juggernaut", "infection").contains(mode)) return;

        for (GamePlayer participant : game.getPlayers()) {
            Player target = Bukkit.getPlayer(participant.getUniqueId());
            if (target == null || !target.isOnline()) continue;

            String role = game.getRoleManager().getRoleId(participant.getUniqueId()).orElse("");
            String key;
            String label;
            ChatColor color;
            switch (mode) {
                case "assassin" -> {
                    key = "assassin";
                    label = "Assassine";
                    color = ChatColor.GOLD;
                }
                case "hitman" -> {
                    boolean hitman = role.equalsIgnoreCase("hitman");
                    key = hitman ? "hitman" : "survivor";
                    label = hitman ? "Hitman" : "Überlebender";
                    color = hitman ? ChatColor.RED : ChatColor.GREEN;
                }
                case "juggernaut" -> {
                    boolean boss = role.equalsIgnoreCase("juggernaut");
                    key = boss ? "juggernaut" : "hunter";
                    label = boss ? "Juggernaut" : "Jäger";
                    color = boss ? ChatColor.DARK_RED : ChatColor.AQUA;
                }
                case "infection" -> {
                    boolean infected = role.equalsIgnoreCase("infected");
                    key = infected ? "infected" : "survivor";
                    label = infected ? "Infiziert" : "Überlebender";
                    color = infected ? ChatColor.DARK_GREEN : ChatColor.GREEN;
                }
                default -> {
                    continue;
                }
            }

            if (participant.getStatus() == PlayerStatus.ELIMINATED
                    || participant.getStatus() == PlayerStatus.SPECTATING) {
                key = "spectator";
                label = "Ausgeschieden";
                color = ChatColor.GRAY;
            }

            String teamName = "mh_" + key;
            org.bukkit.scoreboard.Team displayTeam = board.getTeam(teamName);
            if (displayTeam == null) displayTeam = board.registerNewTeam(teamName);
            displayTeam.setPrefix(color + "[" + label + "] ");
            displayTeam.setColor(color);
            displayTeam.setOption(org.bukkit.scoreboard.Team.Option.NAME_TAG_VISIBILITY,
                    org.bukkit.scoreboard.Team.OptionStatus.ALWAYS);
            displayTeam.addEntry(target.getName());
        }
    }

    private List<String> buildLines(Game game, GamePlayer participant) {
        List<String> lines = new ArrayList<>();
        lines.add(ChatColor.GRAY + game.getMode().getDisplayName());
        lines.add(ChatColor.DARK_GRAY + "----------------");
        Team ownTeam = game.getTeamManager().getTeamOf(participant.getUniqueId()).orElse(null);
        String role = game.getRoleManager().getRoleId(participant.getUniqueId()).orElse("Spieler");
        lines.add(ChatColor.YELLOW + "Rolle: " + ChatColor.WHITE + roleLabel(role));
        if (ownTeam != null) lines.add(ChatColor.YELLOW + "Team: " + teamColor(ownTeam) + ownTeam.getName());
        for (Team team : game.getTeamManager().getTeams()) {
            long alive = team.getMembers().stream()
                    .filter(id -> game.getPlayer(id)
                            .map(p -> p.getStatus() == PlayerStatus.PLAYING).orElse(false))
                    .count();
            lines.add(teamColor(team) + team.getName() + ChatColor.WHITE + ": " + ChatColor.YELLOW + alive);
        }
        long alive = game.getPlayers().stream()
                .filter(p -> p.getStatus() == PlayerStatus.PLAYING).count();
        long eliminated = game.getPlayers().stream()
                .filter(p -> p.getStatus() == PlayerStatus.ELIMINATED
                        || p.getStatus() == PlayerStatus.SPECTATING).count();
        lines.add(ChatColor.GREEN + "Aktiv: " + ChatColor.WHITE + alive);
        lines.add(ChatColor.RED + "Ausgeschieden: " + ChatColor.WHITE + eliminated);
        lines.add(ChatColor.DARK_GRAY + "----------------");
        long seconds = game.getStartedAt().map(start -> Duration.between(start, java.time.Instant.now()).getSeconds())
                .orElse(0L);
        lines.add(ChatColor.GOLD + "Vergangen: " + ChatColor.WHITE
                + formatTime(seconds));
        int configuredLimit = game.getArena().modeIntSetting(
                game.getMode().getId(), "time_limit_seconds", 0);
        int timeLimit = configuredLimit > 0 ? configuredLimit : game.getSettings().timeLimitSeconds();
        if (timeLimit > 0) {
            long remaining = Math.max(0L, timeLimit - seconds);
            lines.add(ChatColor.YELLOW + "Restzeit: " + ChatColor.WHITE + formatTime(remaining));
        } else {
            lines.add(ChatColor.YELLOW + "Zeitlimit: " + ChatColor.WHITE + "Unbegrenzt");
        }
        addObjectiveLines(game, participant, lines);
        return lines;
    }

    private void addObjectiveLines(Game game, GamePlayer participant, List<String> lines) {
        String mode = game.getMode().getId().toLowerCase(java.util.Locale.ROOT);
        String role = game.getRoleManager().getRoleId(participant.getUniqueId()).orElse("");
        switch (mode) {
            case "hitman" -> {
                if (role.equals("hitman")) {
                    lines.add(ChatColor.RED + "Auftrag: " + ChatColor.WHITE + "Alle Überlebenden finden");
                } else {
                    lines.add(ChatColor.GREEN + "Auftrag: " + ChatColor.WHITE + "Überleben / entkommen");
                    addExtractionDistance(game, participant, lines);
                }
            }
            case "infection" -> lines.add(ChatColor.GREEN + "Ziel: " + ChatColor.WHITE
                    + (role.equals("infected") ? "Alle infizieren" : "Zeit überstehen"));
            case "juggernaut" -> {
                GamePlayer bossParticipant = game.getPlayers().stream()
                        .filter(candidate -> game.getRoleManager().getRoleId(candidate.getUniqueId())
                                .orElse("").equals("juggernaut"))
                        .findFirst().orElse(null);
                if (bossParticipant != null) {
                    Player boss = Bukkit.getPlayer(bossParticipant.getUniqueId());
                    if (boss != null && boss.isOnline()) {
                        lines.add(ChatColor.RED + "Boss: " + ChatColor.WHITE
                                + Math.ceil(boss.getHealth()) + "/" + Math.ceil(boss.getMaxHealth()) + " HP");
                    }
                }
                lines.add(ChatColor.YELLOW + "Ziel: " + ChatColor.WHITE
                        + (role.equals("juggernaut") ? "Jäger besiegen" : "Juggernaut besiegen"));
            }
            case "assassin" -> lines.add(ChatColor.RED + "Ziel: " + ChatColor.WHITE + "Geheimes Ziel eliminieren");
            default -> { }
        }
    }

    private void addExtractionDistance(Game game, GamePlayer participant, List<String> lines) {
        if (!game.getArena().modeBooleanSetting("hitman", "extraction_enabled", true)
                || game.getArena().spawnPoint("extraction").isEmpty()
                || game.getMapInstance().isEmpty()) return;
        Player player = Bukkit.getPlayer(participant.getUniqueId());
        if (player == null || !player.isOnline()) return;
        try {
            org.bukkit.World world = plugin.getMapManager().getWorld(game.getMapInstance().orElseThrow());
            if (!player.getWorld().equals(world)) return;
            org.bukkit.Location extraction = game.getArena().spawnPoint("extraction")
                    .orElseThrow().toLocation(world);
            long distance = Math.round(player.getLocation().distance(extraction));
            int radius = Math.max(2, Math.min(12,
                    game.getArena().modeIntSetting("hitman", "extraction_radius", 4)));
            lines.add(ChatColor.AQUA + "Evakuierung: " + ChatColor.WHITE
                    + distance + "m (" + radius + "m nötig)");
        } catch (IllegalStateException ignored) {
            // The HUD must never interrupt a round if its temporary map is being cleaned up.
        }
    }

    private String formatTime(long seconds) {
        return String.format("%02d:%02d", seconds / 60, seconds % 60);
    }

    private String roleLabel(String role) {
        return switch (role.toLowerCase(java.util.Locale.ROOT)) {
            case "assassin" -> "Assassine";
            case "hitman" -> "Hitman";
            case "survivor" -> "Überlebender";
            case "juggernaut" -> "Juggernaut";
            case "hunter" -> "Jäger";
            case "infected" -> "Infiziert";
            default -> role;
        };
    }

    private ChatColor teamColor(Team team) {
        return switch (team.getColor().toUpperCase(java.util.Locale.ROOT)) {
            case "DARK_RED", "RED" -> ChatColor.RED;
            case "GREEN", "DARK_GREEN" -> ChatColor.GREEN;
            case "BLUE", "DARK_BLUE" -> ChatColor.BLUE;
            case "AQUA" -> ChatColor.AQUA;
            case "YELLOW" -> ChatColor.YELLOW;
            case "GOLD" -> ChatColor.GOLD;
            case "DARK_PURPLE", "LIGHT_PURPLE" -> ChatColor.LIGHT_PURPLE;
            default -> ChatColor.WHITE;
        };
    }

    private void clear() {
        for (Map.Entry<UUID, Scoreboard> entry : activeBoards.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player == null || !player.isOnline()) continue;
            Scoreboard previous = previousBoards.get(entry.getKey());
            if (previous != null && player.getScoreboard() == entry.getValue()) {
                player.setScoreboard(previous);
            }
        }
        activeBoards.clear();
        previousBoards.clear();
    }
}
