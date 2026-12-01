package de.jawollo07.manhunt.game;

import de.jawollo07.manhunt.ManHuntPlugin;
import de.jawollo07.manhunt.arena.Arena;
import de.jawollo07.manhunt.modes.GameMode;
import de.jawollo07.manhunt.modes.GameModeFactory;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public final class GameCommand implements CommandExecutor, TabCompleter {
    private final ManHuntPlugin plugin;
    private BukkitTask countdownTask;
    private BukkitTask gameTickTask;
    private int countdownRemaining = -1;
    private BossBar gameBossBar;

    public GameCommand(ManHuntPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length < 2 || !args[0].equalsIgnoreCase("game")) {
            help(sender, label);
            return true;
        }

        String action = args[1].toLowerCase(Locale.ROOT);
        try {
            switch (action) {
                case "create" -> create(sender, args);
                case "join" -> join(sender);
                case "leave" -> leave(sender);
                case "ready" -> ready(sender);
                case "invite" -> invite(sender, args);
                case "accept" -> acceptInvite(sender);
                case "vote" -> vote(sender, args);
                case "start" -> start(sender);
                case "force-start" -> forceStart(sender);
                case "kick" -> kick(sender, args);
                case "cancel" -> cancelCountdown(sender);
                case "status", "lobby" -> status(sender);
                case "stop" -> stop(sender, args);
                case "reset" -> reset(sender);
                case "rematch" -> rematch(sender);
                default -> help(sender, label);
            }
        } catch (SQLException exception) {
            plugin.getLogger().severe("Game command database operation failed: " + exception.getMessage());
            sender.sendMessage("§cDie Datenbankoperation ist fehlgeschlagen.");
        } catch (IllegalArgumentException | IllegalStateException exception) {
            sender.sendMessage("§c" + exception.getMessage());
        }
        return true;
    }

    private void create(CommandSender sender, String[] args) throws SQLException {
        requireAdmin(sender);
        requireArgs(args, 4, "Verwendung: /manhunt game create <modus> <arena>");
        if (plugin.getGameManager().hasActiveGame()) {
            throw new IllegalStateException("Es läuft bereits eine Runde. Setze sie zuerst zurück.");
        }
        GameModeFactory factory = plugin.getGameModeRegistry().get(args[2]).orElseThrow(
                () -> new IllegalArgumentException("Unbekannter Modus: " + args[2]
                        + ". Verfügbare Modi: " + modeIds()));
        Arena arena = plugin.getArenaService().find(args[3]).orElseThrow(
                () -> new IllegalArgumentException("Arena nicht gefunden: " + args[3]));

        GameMode mode = factory.createSession();
        int minimumPlayers = Math.max(plugin.getConfigManager().getInt("game.min-players", 2),
                mode.getMinimumPlayers());
        GameSettings settings = new GameSettings(
                minimumPlayers,
                Math.max(minimumPlayers, plugin.getConfigManager().getInt("game.max-players", 8)),
                plugin.getConfigManager().getInt("game.countdown-seconds", 10),
                plugin.getConfigManager().getInt("game.time-limit-seconds", 1800),
                plugin.getConfigManager().getBoolean("game.allow-late-join", false),
                plugin.getConfigManager().getBoolean("game.allow-spectators", true)
        );
        Game game = plugin.getGameManager().createGame(mode, arena, settings);
        plugin.getGameManager().transition(GameState.LOBBY);
        Bukkit.broadcastMessage("§6[ManHunt] §e" + factory.getDisplayName()
                + " §7auf Arena §e" + arena.displayName() + " §7wurde erstellt.");
        Bukkit.broadcastMessage("§7Spieler können mit §e/manhunt game join §7beitreten.");
        sender.sendMessage("§aRunde erstellt. UUID: §7" + game.getId());
    }

    private void join(CommandSender sender) {
        Player player = requirePlayer(sender);
        Game game = requireGame();
        if (game.getState() != GameState.WAITING && game.getState() != GameState.LOBBY
                && game.getState() != GameState.COUNTDOWN) {
            throw new IllegalStateException("Der Beitritt ist in diesem Spielstatus nicht möglich.");
        }
        if (game.hasPlayer(player.getUniqueId())) {
            throw new IllegalStateException("Du bist bereits Teil dieser Runde.");
        }
        GamePlayer participant = plugin.getGameManager().addPlayer(player.getUniqueId());
        try {
            game.getMode().onPlayerJoin(game, participant);
        } catch (RuntimeException exception) {
            plugin.getGameManager().removePlayer(player.getUniqueId());
            throw exception;
        }
        Bukkit.broadcastMessage("§a" + player.getName() + " §7ist der Runde beigetreten.");
        broadcastLobbyStatus(game);
        maybeStartCountdown(game);
    }

    private void leave(CommandSender sender) {
        Player player = requirePlayer(sender);
        Game game = requireGame();
        if (game.getState() != GameState.WAITING && game.getState() != GameState.LOBBY
                && game.getState() != GameState.COUNTDOWN) {
            throw new IllegalStateException("Während einer laufenden Runde kannst du nicht austreten.");
        }
        GamePlayer participant = game.getPlayer(player.getUniqueId()).orElseThrow(
                () -> new IllegalArgumentException("Du bist nicht Teil dieser Runde."));
        game.getMode().onPlayerQuit(game, participant);
        plugin.getGameManager().removePlayer(player.getUniqueId());
        Bukkit.broadcastMessage("§e" + player.getName() + " §7hat die Runde verlassen.");
        if (game.getState() == GameState.COUNTDOWN
                && onlinePlayerCount(game) < game.getSettings().minPlayers()) {
            cancelCountdownTask();
            plugin.getGameManager().transition(GameState.LOBBY);
            Bukkit.broadcastMessage("§c[ManHunt] Zu wenige Spieler – der Countdown wurde pausiert.");
        }
        broadcastLobbyStatus(game);
    }

    private void start(CommandSender sender) {
        requireAdmin(sender);
        Game game = requireGame();
        if (countdownTask != null) throw new IllegalStateException("Der Countdown läuft bereits.");
        if (game.getState() != GameState.WAITING && game.getState() != GameState.LOBBY) {
            throw new IllegalStateException("Die Runde kann in diesem Status nicht gestartet werden.");
        }
        if (onlinePlayerCount(game) < game.getSettings().minPlayers()) {
            throw new IllegalStateException("Nicht genügend Spieler online: benötigt werden "
                    + game.getSettings().minPlayers() + ", online sind " + onlinePlayerCount(game) + ".");
        }
        if (!readinessSatisfied(game)) throw new IllegalStateException("Noch nicht alle Spieler sind bereit.");

        beginCountdown(game);
    }

    private void forceStart(CommandSender sender) {
        requireAdmin(sender);
        Game game = requireGame();
        if (game.getState() != GameState.WAITING && game.getState() != GameState.LOBBY) {
            throw new IllegalStateException("Erzwungener Start ist nur in der Lobby möglich.");
        }
        int online = onlinePlayerCount(game);
        if (online < game.getSettings().minPlayers()) {
            throw new IllegalStateException("Zu wenige Spieler online: " + online + "/"
                    + game.getSettings().minPlayers() + ". Das Mindestlimit bleibt auch beim erzwungenen Start aktiv.");
        }
        for (GamePlayer participant : game.getPlayers()) {
            Player player = Bukkit.getPlayer(participant.getUniqueId());
            if (player != null && player.isOnline() && !game.isReady(participant.getUniqueId())) {
                game.toggleReady(participant.getUniqueId());
            }
        }
        Bukkit.broadcastMessage("§e[ManHunt] Der Administrator hat alle anwesenden Spieler bereit gesetzt.");
        start(sender);
    }

    private void kick(CommandSender sender, String[] args) {
        requireAdmin(sender);
        requireArgs(args, 3, "Verwendung: /manhunt game kick <spieler>");
        Game game = requireGame();
        if (game.getState() != GameState.WAITING && game.getState() != GameState.LOBBY
                && game.getState() != GameState.COUNTDOWN) {
            throw new IllegalStateException("Spieler können nur vor Rundenbeginn aus der Lobby entfernt werden.");
        }
        UUID requestedId = null;
        try {
            requestedId = UUID.fromString(args[2]);
        } catch (IllegalArgumentException ignored) {
            // Player names are also accepted for convenient in-game use.
        }
        final UUID lookupId = requestedId;
        Player target = lookupId == null ? Bukkit.getPlayerExact(args[2]) : Bukkit.getPlayer(lookupId);
        GamePlayer participant = game.getPlayers().stream()
                .filter(candidate -> {
                    if (lookupId != null) return candidate.getUniqueId().equals(lookupId);
                    String name = Bukkit.getOfflinePlayer(candidate.getUniqueId()).getName();
                    return name != null && name.equalsIgnoreCase(args[2]);
                }).findFirst().orElseThrow(() ->
                        new IllegalArgumentException("Dieser Spieler ist nicht Teil der Lobby."));
        if (target != null && plugin.getPlayerSnapshotService().hasSnapshot(target.getUniqueId())) {
            plugin.getPlayerSnapshotService().restore(target);
        }
        game.removePlayer(participant.getUniqueId());
        if (game.getState() == GameState.COUNTDOWN
                && onlinePlayerCount(game) < game.getSettings().minPlayers()) {
            cancelCountdownTask();
            plugin.getGameManager().transition(GameState.LOBBY);
            Bukkit.broadcastMessage("§c[ManHunt] Zu wenige Spieler – der Countdown wurde pausiert.");
        }
        String displayName = target != null ? target.getName()
                : Bukkit.getOfflinePlayer(participant.getUniqueId()).getName();
        Bukkit.broadcastMessage("§e[ManHunt] " + (displayName == null ? args[2] : displayName)
                + " wurde vom Administrator aus der Lobby entfernt.");
        if (target != null) target.sendMessage("§cDu wurdest von einem Administrator aus der ManHunt-Lobby entfernt.");
        broadcastLobbyStatus(game);
    }

    private void cancelCountdown(CommandSender sender) {
        requireAdmin(sender);
        Game game = requireGame();
        if (game.getState() != GameState.COUNTDOWN || countdownTask == null) {
            throw new IllegalStateException("Es läuft aktuell kein Countdown.");
        }
        cancelCountdownTask();
        plugin.getGameManager().transition(GameState.LOBBY);
        Bukkit.broadcastMessage("§c[ManHunt] Der Start-Countdown wurde vom Administrator abgebrochen.");
    }

    private void maybeStartCountdown(Game game) {
        if (countdownTask != null || game.getState() == GameState.COUNTDOWN) return;
        if ((game.getState() == GameState.WAITING || game.getState() == GameState.LOBBY)
                && onlinePlayerCount(game) >= game.getSettings().minPlayers() && readinessSatisfied(game)) {
            beginCountdown(game);
        }
    }

    private void beginCountdown(Game game) {
        if (countdownTask != null) return;
        if (onlinePlayerCount(game) < game.getSettings().minPlayers()) {
            throw new IllegalStateException("Es fehlen noch "
                    + (game.getSettings().minPlayers() - onlinePlayerCount(game)) + " Spieler.");
        }
        if (!readinessSatisfied(game)) throw new IllegalStateException("Es sind noch nicht alle Spieler bereit.");
        applyArenaVote(game);
        if (game.getState() != GameState.COUNTDOWN) {
            plugin.getGameManager().transition(GameState.COUNTDOWN);
        }
        countdownRemaining = game.getSettings().countdownSeconds();
        game.setCountdownRemainingSeconds(countdownRemaining);
        Bukkit.broadcastMessage("§6[ManHunt] §e" + game.getMode().getDisplayName() + " startet in "
                + countdownRemaining + " Sekunden auf §f" + game.getArena().displayName() + "§e.");
        announceCountdown(game, countdownRemaining);
        playGameSound(game, Sound.BLOCK_NOTE_BLOCK_PLING, 0.8f, 1.2f);
        if (countdownRemaining <= 0) {
            countdownRemaining = -1;
            game.setCountdownRemainingSeconds(-1);
            launch(game);
            return;
        }
        countdownTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            Game current = plugin.getGameManager().getActiveGame().orElse(null);
            if (current != game || game.getState() != GameState.COUNTDOWN) {
                cancelCountdownTask();
                return;
            }
            if (onlinePlayerCount(game) < game.getSettings().minPlayers() || !readinessSatisfied(game)) {
                cancelCountdownTask();
                plugin.getGameManager().transition(GameState.LOBBY);
                Bukkit.broadcastMessage("§c[ManHunt] Spieler fehlen oder sind nicht bereit – Countdown pausiert.");
                broadcastLobbyStatus(game);
                return;
            }
            countdownRemaining--;
            game.setCountdownRemainingSeconds(countdownRemaining);
            if (countdownRemaining <= 0) {
                cancelCountdownTask();
                launch(game);
            } else if (countdownRemaining <= 5 || countdownRemaining % 5 == 0) {
                Bukkit.broadcastMessage("§6[ManHunt] §e" + game.getMode().getDisplayName()
                        + " startet in " + countdownRemaining + "...");
                announceCountdown(game, countdownRemaining);
                playGameSound(game, Sound.BLOCK_NOTE_BLOCK_HAT, 0.7f, countdownRemaining <= 3 ? 1.6f : 1.2f);
            }
        }, 20L, 20L);
    }

    private void cancelCountdownTask() {
        if (countdownTask != null) {
            countdownTask.cancel();
            countdownTask = null;
        }
        countdownRemaining = -1;
        plugin.getGameManager().getActiveGame().ifPresent(game -> game.setCountdownRemainingSeconds(-1));
    }

    private void broadcastLobbyStatus(Game game) {
        Bukkit.broadcastMessage("§6[ManHunt-Lobby] §7Spieler online: §e" + onlinePlayerCount(game)
                + "§7/§f" + game.getSettings().maxPlayers() + " §8| §7Benötigt: §e"
                + game.getSettings().minPlayers());
        String names = game.getPlayers().stream()
                .map(participant -> {
                    Player online = Bukkit.getPlayer(participant.getUniqueId());
                    if (online == null || !online.isOnline()) return null;
                    return online.getName();
                })
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.joining("§7, §f"));
        Bukkit.broadcastMessage("§7Online dabei: " + (names.isEmpty() ? "§8Noch niemand" : "§f" + names));
        if (plugin.getConfigManager().getBoolean("game.require-ready", false)) {
            Bukkit.broadcastMessage("§7Bereit: §a" + onlineReadyCount(game) + "§7/§f" + onlinePlayerCount(game));
        }
        String distribution = teamDistributionSummary(game);
        if (!distribution.isBlank()) Bukkit.broadcastMessage("§7Teamwünsche: §f" + distribution);
    }

    private boolean readinessSatisfied(Game game) {
        if (!plugin.getConfigManager().getBoolean("game.require-ready", false)) return true;
        return game.areAllPlayersReady(id -> {
            Player player = Bukkit.getPlayer(id);
            return player != null && player.isOnline();
        });
    }

    private int onlineReadyCount(Game game) {
        return (int) game.getPlayers().stream().filter(p -> {
            Player player = Bukkit.getPlayer(p.getUniqueId());
            return player != null && player.isOnline() && game.isReady(p.getUniqueId());
        }).count();
    }

    private void invite(CommandSender sender, String[] args) {
        Player inviter = requirePlayer(sender);
        requireArgs(args, 3, "Verwendung: /manhunt game invite <spieler>");
        Game game = requireGame();
        if (!game.hasPlayer(inviter.getUniqueId())) {
            throw new IllegalStateException("Du musst der Lobby zuerst beitreten.");
        }
        Player invited = Bukkit.getPlayerExact(args[2]);
        if (invited == null || !invited.isOnline()) {
            throw new IllegalArgumentException("Dieser Spieler ist nicht online.");
        }
        game.invitePlayer(inviter.getUniqueId(), invited.getUniqueId());
        inviter.sendMessage("§aEinladung an §e" + invited.getName() + " §agesendet.");
        invited.sendMessage("§6[ManHunt] §e" + inviter.getName()
                + " §7lädt dich in die Lobby für §e" + game.getMode().getDisplayName()
                + " §7ein. §a/manhunt game accept §7zum Beitreten.");
    }

    private void acceptInvite(CommandSender sender) {
        Player player = requirePlayer(sender);
        Game game = requireGame();
        if (!game.consumeInvitation(player.getUniqueId())) {
            throw new IllegalStateException("Du hast keine gültige Einladung für diese Lobby.");
        }
        join(player);
    }

    private void ready(CommandSender sender) {
        Player player = requirePlayer(sender);
        Game game = requireGame();
        boolean ready = game.toggleReady(player.getUniqueId());
        player.sendMessage(ready ? "§aDu bist jetzt bereit." : "§eDu bist nicht mehr bereit.");
        Bukkit.broadcastMessage("§6[ManHunt] §e" + player.getName() + (ready ? " §7ist bereit." : " §7ist nicht mehr bereit.")
                + " §8(" + onlineReadyCount(game) + "/" + onlinePlayerCount(game) + ")");
        if (game.getState() == GameState.COUNTDOWN && !readinessSatisfied(game)) {
            cancelCountdownTask();
            plugin.getGameManager().transition(GameState.LOBBY);
            Bukkit.broadcastMessage("§c[ManHunt] Countdown pausiert – es fehlen Bereitschaften.");
        } else {
            maybeStartCountdown(game);
        }
    }

    private void vote(CommandSender sender, String[] args) throws SQLException {
        Player player = requirePlayer(sender);
        requireArgs(args, 3, "Verwendung: /manhunt game vote <arena>");
        Game game = requireGame();
        if (!plugin.getConfigManager().getBoolean("game.arena-voting", true)) {
            throw new IllegalStateException("Arena-Abstimmungen sind deaktiviert.");
        }
        Arena arena = plugin.getArenaService().find(args[2]).orElseThrow(
                () -> new IllegalArgumentException("Arena nicht gefunden: " + args[2]));
        if (!arena.supportsMode(game.getMode().getId())) {
            throw new IllegalArgumentException("Diese Arena unterstützt den aktuellen Spielmodus nicht.");
        }
        game.castArenaVote(player.getUniqueId(), arena.id());
        Bukkit.broadcastMessage("§6[ManHunt] §e" + player.getName() + " §7hat für §f"
                + arena.displayName() + " §7gestimmt.");
        broadcastArenaVotes(game);
    }

    private void broadcastArenaVotes(Game game) {
        if (game.getArenaVoteCounts().isEmpty()) return;
        String summary = game.getArenaVoteCounts().entrySet().stream()
                .map(entry -> entry.getKey() + ": " + entry.getValue())
                .collect(java.util.stream.Collectors.joining(" §8| §f"));
        Bukkit.broadcastMessage("§7Arena-Abstimmung: §f" + summary);
    }

    private void applyArenaVote(Game game) {
        if (!plugin.getConfigManager().getBoolean("game.arena-voting", true)) return;
        String winner = game.getWinningArenaVote().orElse(null);
        if (winner == null || winner.equalsIgnoreCase(game.getArena().id())) return;
        try {
            Arena selected = plugin.getArenaService().find(winner).orElse(null);
            if (selected == null || !selected.supportsMode(game.getMode().getId())) return;
            game.setArena(selected);
            Bukkit.broadcastMessage("§6[ManHunt] Arena-Abstimmung gewonnen: §e" + selected.displayName());
        } catch (SQLException exception) {
            plugin.getLogger().warning("Could not resolve voted arena: " + exception.getMessage());
        }
    }

    private int onlinePlayerCount(Game game) {
        return (int) game.getPlayers().stream()
                .filter(participant -> {
                    Player player = Bukkit.getPlayer(participant.getUniqueId());
                    return player != null && player.isOnline();
                }).count();
    }

    private String teamDistributionSummary(Game game) {
        List<String> keys = switch (game.getMode().getId().toLowerCase(Locale.ROOT)) {
            case "hitman" -> List.of("hitmen", "survivors");
            case "juggernaut" -> List.of("juggernaut", "hunters");
            case "infection" -> List.of("infected", "survivors");
            default -> List.of();
        };
        if (keys.isEmpty()) return "";
        List<String> parts = new java.util.ArrayList<>();
        for (String key : keys) {
            long count = game.getPlayers().stream()
                    .filter(p -> {
                        Player online = Bukkit.getPlayer(p.getUniqueId());
                        return online != null && online.isOnline()
                                && game.getLobbyTeamPreference(p.getUniqueId()).orElse("").equals(key);
                    }).count();
            parts.add(teamPreferenceLabel(key) + ": " + count);
        }
        long automatic = game.getPlayers().stream()
                .filter(p -> {
                    Player online = Bukkit.getPlayer(p.getUniqueId());
                    return online != null && online.isOnline()
                            && game.getLobbyTeamPreference(p.getUniqueId()).isEmpty();
                }).count();
        parts.add("Automatisch: " + automatic);
        return String.join(" | ", parts);
    }

    private String teamPreferenceLabel(String key) {
        return switch (key) {
            case "hitmen" -> "Hitmen";
            case "survivors" -> "Überlebende";
            case "juggernaut" -> "Juggernaut";
            case "hunters" -> "Jäger";
            case "infected" -> "Infizierte";
            default -> key;
        };
    }

    private void announceCountdown(Game game, int seconds) {
        String title = seconds <= 3 ? "§c" + seconds : "§e" + seconds;
        String subtitle = "§f" + game.getMode().getDisplayName() + " §7• §f" + game.getArena().displayName();
        for (GamePlayer participant : game.getPlayers()) {
            Player online = Bukkit.getPlayer(participant.getUniqueId());
            if (online == null || !online.isOnline()) continue;
            online.sendTitle(title, subtitle, 0, 25, 5);
            online.sendActionBar(net.kyori.adventure.text.Component.text(
                    "§e" + game.getMode().getDisplayName() + " §7| §f" + seconds + "s bis zum Start"));
        }
    }

    private void launch(Game game) {
        try {
            plugin.getGameLifecycleService().prepare();
            plugin.getGameLifecycleService().start();
            Bukkit.broadcastMessage("§a[ManHunt] Die Runde hat begonnen!");
            playGameSound(game, Sound.ENTITY_PLAYER_LEVELUP, 0.9f, 1.0f);
            startGameTicker(game);
        } catch (RuntimeException exception) {
            plugin.getLogger().severe("Could not start game " + game.getId() + ": " + exception.getMessage());
            Bukkit.broadcastMessage("§c[ManHunt] Start fehlgeschlagen: " + exception.getMessage());
            if (game.getState() == GameState.COUNTDOWN) {
                plugin.getGameManager().transition(GameState.LOBBY);
            } else if (game.getState() == GameState.STARTING) {
                finishAndReset(game, GameOutcome.ABORTED, "Start fehlgeschlagen");
            }
        }
    }

    private void stop(CommandSender sender, String[] args) {
        requireAdmin(sender);
        Game game = requireGame();
        if (game.getState() == GameState.ENDING || game.getState() == GameState.RESETTING) {
            throw new IllegalStateException("Die Runde wird bereits beendet oder zurückgesetzt. Nutze /manhunt game reset.");
        }
        cancelCountdown();
        cancelGameTicker();
        String reason = args.length > 2 ? String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length))
                : "Von einem Administrator beendet";
        finishAndReset(game, GameOutcome.CANCELLED, reason);
        Bukkit.broadcastMessage("§c[ManHunt] Die Runde wurde beendet: §7" + reason);
    }

    private void finishAndReset(Game game, GameOutcome outcome, String reason) {
        Instant now = Instant.now();
        Instant started = game.getStartedAt().orElse(now);
        Duration duration = game.getDuration().orElse(Duration.ZERO);
        GameResult result = new GameResult(
                game.getId(), outcome, List.of(),
                game.getPlayers().stream().map(GamePlayer::getUniqueId).toList(),
                started, now, duration, reason
        );
        plugin.getGameLifecycleService().finish(result);
        plugin.getGameLifecycleService().beginReset();
        plugin.getGameLifecycleService().completeReset();
    }

    private void rematch(CommandSender sender) throws SQLException {
        requireAdmin(sender);
        if (plugin.getGameManager().hasActiveGame()) {
            throw new IllegalStateException("Es ist bereits eine Runde aktiv.");
        }
        GameManager.RematchData previous = plugin.getGameManager().getLastGame().orElseThrow(
                () -> new IllegalStateException("Es gibt noch keine abgeschlossene Runde für ein Rematch."));
        GameModeFactory factory = plugin.getGameModeRegistry().get(previous.modeId()).orElseThrow(
                () -> new IllegalStateException("Der vorherige Spielmodus ist nicht mehr registriert."));
        Arena arena = plugin.getArenaService().find(previous.arenaId()).orElseThrow(
                () -> new IllegalStateException("Die vorherige Arena existiert nicht mehr."));
        Game game = plugin.getGameManager().createGame(factory.createSession(), arena, previous.settings());
        plugin.getGameManager().transition(GameState.LOBBY);
        int rejoined = 0;
        for (UUID id : previous.players()) {
            Player online = Bukkit.getPlayer(id);
            if (online == null || !online.isOnline() || game.getAvailableSlots() <= 0) continue;
            GamePlayer participant = plugin.getGameManager().addPlayer(id);
            try {
                game.getMode().onPlayerJoin(game, participant);
                rejoined++;
            } catch (RuntimeException exception) {
                plugin.getGameManager().removePlayer(id);
                plugin.getLogger().warning("Could not rejoin " + id + " to rematch: " + exception.getMessage());
            }
        }
        Bukkit.broadcastMessage("§6[ManHunt] §eRematch gestartet: §f" + factory.getDisplayName()
                + " §7auf §f" + arena.displayName() + "§7. §a" + rejoined + " §7Spieler sind zurück.");
        broadcastLobbyStatus(game);
        maybeStartCountdown(game);
    }

    private void reset(CommandSender sender) {
        requireAdmin(sender);
        Game game = requireGame();
        cancelCountdown();
        cancelGameTicker();
        if (game.getState() == GameState.ENDING) {
            plugin.getGameLifecycleService().beginReset();
        }
        if (game.getState() != GameState.RESETTING) {
            throw new IllegalStateException("Nur eine beendete Runde kann zurückgesetzt werden.");
        }
        plugin.getGameLifecycleService().completeReset();
        sender.sendMessage("§aRunde und temporäre Arena wurden zurückgesetzt.");
    }

    private void status(CommandSender sender) {
        Game game = plugin.getGameManager().getActiveGame().orElse(null);
        if (game == null) {
            sender.sendMessage("§eAktuell ist keine Runde aktiv.");
            return;
        }
        sender.sendMessage("§6ManHunt-Runde");
        sender.sendMessage("§7Modus: §e" + game.getMode().getDisplayName());
        sender.sendMessage("§7Arena: §e" + game.getArena().displayName());
        sender.sendMessage("§7Status: §e" + game.getState());
        sender.sendMessage("§7Spieler: §e" + game.getPlayerCount() + "/" + game.getSettings().maxPlayers()
                + " §8| §7Minimum: §e" + game.getSettings().minPlayers());
        sender.sendMessage("§7Bereit: §a" + onlineReadyCount(game) + "§7/§f" + onlinePlayerCount(game));
        if (!game.getArenaVoteCounts().isEmpty()) broadcastArenaVotes(game);
        String names = game.getPlayers().stream().map(participant -> {
            Player online = Bukkit.getPlayer(participant.getUniqueId());
            if (online != null) return online.getName();
            String name = Bukkit.getOfflinePlayer(participant.getUniqueId()).getName();
            return name == null ? participant.getUniqueId().toString().substring(0, 8) : name;
        }).collect(java.util.stream.Collectors.joining("§7, §f"));
        sender.sendMessage("§7Teilnehmer: " + (names.isEmpty() ? "§8Noch niemand" : "§f" + names));
        if (game.getState() == GameState.LOBBY || game.getState() == GameState.WAITING) {
            sender.sendMessage("§7Lobby: §e/manhunt game join §8| §e/manhunt game leave");
        }
        if (game.getState() == GameState.COUNTDOWN && countdownRemaining >= 0) {
            sender.sendMessage("§7Start in: §e" + countdownRemaining + " Sekunden");
        }
        game.getDuration().ifPresent(duration ->
                sender.sendMessage("§7Dauer: §e" + duration.toSeconds() + " Sekunden"));
    }

    private void requireAdmin(CommandSender sender) {
        if (!sender.hasPermission("manhunt.admin")) {
            throw new IllegalArgumentException("Dafür hast du keine Berechtigung.");
        }
    }

    private Player requirePlayer(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            throw new IllegalArgumentException("Dieser Befehl kann nur von einem Spieler ausgeführt werden.");
        }
        return player;
    }

    private Game requireGame() {
        return plugin.getGameManager().getActiveGame().orElseThrow(
                () -> new IllegalStateException("Es gibt aktuell keine Runde."));
    }

    private List<String> modeIds() {
        return plugin.getGameModeRegistry().getAll().stream().map(GameModeFactory::getId).toList();
    }

    private void requireArgs(String[] args, int count, String usage) {
        if (args.length < count) throw new IllegalArgumentException(usage);
    }

    private void help(CommandSender sender, String label) {
        sender.sendMessage("§6ManHunt-Spielverwaltung:");
        sender.sendMessage("§e/" + label + " game create <modus> <arena> §7(Admin)");
        sender.sendMessage("§e/" + label + " game join");
        sender.sendMessage("§e/" + label + " game leave");
        sender.sendMessage("§e/" + label + " game ready §7(Bereitschaft umschalten)");
        sender.sendMessage("§e/" + label + " game invite <spieler> §7(Spieler einladen)");
        sender.sendMessage("§e/" + label + " game accept §7(Einladung annehmen)");
        sender.sendMessage("§e/" + label + " game vote <arena> §7(Arena-Abstimmung)");
        sender.sendMessage("§e/" + label + " game start §7(Admin)");
        sender.sendMessage("§e/" + label + " game force-start §7(Admin, setzt anwesende Spieler bereit)");
        sender.sendMessage("§e/" + label + " game kick <spieler> §7(Admin, nur Lobby)");
        sender.sendMessage("§e/" + label + " game cancel §7(Countdown abbrechen, Admin)");
        sender.sendMessage("§e/" + label + " game status");
        sender.sendMessage("§e/" + label + " game lobby");
        sender.sendMessage("§e/" + label + " game stop [Grund] §7(Admin)");
        sender.sendMessage("§e/" + label + " game reset §7(Admin)");
        sender.sendMessage("§e/" + label + " game rematch §7(Admin)");
        sender.sendMessage("§e/" + label + " modes");
    }

    private void startGameTicker(Game game) {
        cancelGameTicker();
        final long[] elapsed = {0L};
        gameTickTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (plugin.getGameManager().getActiveGame().orElse(null) != game
                    || game.getState() != GameState.RUNNING) {
                cancelGameTicker();
                return;
            }
            try {
                elapsed[0]++;
                plugin.getGameLifecycleService().tick(elapsed[0]);
                if (game.getState() == GameState.RUNNING) updateGameHud(game, elapsed[0]);
                else cancelGameTicker();
            } catch (RuntimeException exception) {
                plugin.getLogger().severe("Game tick failed for " + game.getId() + ": " + exception.getMessage());
                cancelGameTicker();
            }
        }, 20L, 20L);
    }

    private void cancelGameTicker() {
        if (gameTickTask != null) {
            gameTickTask.cancel();
            gameTickTask = null;
        }
        if (gameBossBar != null) {
            gameBossBar.removeAll();
            gameBossBar = null;
        }
    }

    private void updateGameHud(Game game, long elapsedSeconds) {
        int limit = game.getSettings().timeLimitSeconds();
        long remaining = limit > 0 ? Math.max(0, limit - elapsedSeconds) : -1;
        String elapsedText = formatTime(elapsedSeconds);
        String title = "§6" + game.getMode().getDisplayName() + " §8• §f" + elapsedText
                + (remaining >= 0 ? " §8| §e" + formatTime(remaining) : "");
        if (gameBossBar == null) {
            gameBossBar = Bukkit.createBossBar(title, BarColor.GREEN, BarStyle.SOLID);
        }
        gameBossBar.setTitle(title);
        gameBossBar.setProgress(limit > 0 ? Math.max(0.0, Math.min(1.0, (double) remaining / limit)) : 1.0);
        String actionBar = "§e" + game.getMode().getDisplayName() + " §8• §f" + elapsedText
                + (remaining >= 0 ? " §8• §cNoch " + formatTime(remaining) : "");
        for (GamePlayer participant : game.getPlayers()) {
            Player player = Bukkit.getPlayer(participant.getUniqueId());
            if (player == null || !player.isOnline()) continue;
            if (!gameBossBar.getPlayers().contains(player)) gameBossBar.addPlayer(player);
            player.sendActionBar(LegacyComponentSerializer.legacySection().deserialize(actionBar));
        }
    }

    private String formatTime(long seconds) {
        return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }

    private void playGameSound(Game game, Sound sound, float volume, float pitch) {
        for (GamePlayer participant : game.getPlayers()) {
            Player player = Bukkit.getPlayer(participant.getUniqueId());
            if (player != null && player.isOnline()) player.playSound(player.getLocation(), sound, volume, pitch);
        }
    }

    public void cancelCountdown() {
        cancelCountdownTask();
        cancelGameTicker();
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 2 && args[0].equalsIgnoreCase("game")) {
            List<String> actions = sender.hasPermission("manhunt.admin")
                    ? List.of("create", "join", "leave", "ready", "invite", "accept", "vote", "start", "force-start", "kick", "cancel", "status", "lobby", "stop", "reset", "rematch")
                    : List.of("join", "leave", "ready", "invite", "accept", "vote", "status", "lobby");
            return filter(actions, args[1]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("game") && args[1].equalsIgnoreCase("kick")
                && sender.hasPermission("manhunt.admin")) {
            return filter(plugin.getGameManager().getActiveGame().stream()
                    .flatMap(game -> game.getPlayers().stream())
                    .map(participant -> Bukkit.getOfflinePlayer(participant.getUniqueId()).getName())
                    .filter(java.util.Objects::nonNull).toList(), args[2]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("game") && args[1].equalsIgnoreCase("invite")) {
            return filter(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), args[2]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("game") && args[1].equalsIgnoreCase("vote")) {
            try { return filter(plugin.getArenaService().findAll().stream()
                    .filter(arena -> plugin.getGameManager().getActiveGame().map(game -> arena.supportsMode(game.getMode().getId())).orElse(false))
                    .map(Arena::id).toList(), args[2]); }
            catch (SQLException exception) { return List.of(); }
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("game") && args[1].equalsIgnoreCase("create")
                && sender.hasPermission("manhunt.admin")) {
            return filter(modeIds(), args[2]);
        }
        if (args.length == 4 && args[0].equalsIgnoreCase("game") && args[1].equalsIgnoreCase("create")
                && sender.hasPermission("manhunt.admin")) {
            try {
                return filter(plugin.getArenaService().findAll().stream().map(Arena::id).toList(), args[3]);
            } catch (SQLException exception) {
                return List.of();
            }
        }
        return List.of();
    }

    private List<String> filter(List<String> values, String input) {
        String prefix = input.toLowerCase(Locale.ROOT);
        return values.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
    }
}
