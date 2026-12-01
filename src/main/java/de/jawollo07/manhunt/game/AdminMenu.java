package de.jawollo07.manhunt.game;

import de.jawollo07.manhunt.ManHuntPlugin;
import de.jawollo07.manhunt.ui.InventoryUi;
import de.jawollo07.manhunt.arena.Arena;
import de.jawollo07.manhunt.arena.ArenaValidation;
import de.jawollo07.manhunt.modes.GameModeFactory;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class AdminMenu implements Listener {
    private static final int SIZE = 54;
    private static final int FIRST_SLOT = 10;
    private static final int LAST_SLOT = 43;
    private final ManHuntPlugin plugin;

    public AdminMenu(ManHuntPlugin plugin) {
        this.plugin = plugin;
    }

    public void open(Player player) {
        if (!player.hasPermission("manhunt.admin")) {
            player.sendMessage("§cDafür hast du keine Berechtigung.");
            return;
        }
        if (plugin.getBedrockMenuService().isBedrock(player)) {
            openBedrock(player);
            return;
        }
        if (plugin.getGameManager().getActiveGame().isPresent()) openOverview(player);
        else openModes(player);
    }

    private void openBedrock(Player player) {
        Game game = plugin.getGameManager().getActiveGame().orElse(null);
        if (game != null) {
            List<String> buttons = new ArrayList<>();
            List<String> actions = new ArrayList<>();
            String content = "Modus: " + game.getMode().getDisplayName()
                    + "\\nArena: " + game.getArena().displayName()
                    + "\\nStatus: " + game.getState()
                    + "\\nSpieler: " + game.getPlayerCount() + "/" + game.getSettings().maxPlayers();
            if (game.getState() == GameState.WAITING || game.getState() == GameState.LOBBY) {
                buttons.add("Countdown starten"); actions.add("start");
                buttons.add("Teams verwalten"); actions.add("teams");
                buttons.add("Start erzwingen"); actions.add("force-start");
            } else if (game.getState() == GameState.COUNTDOWN) {
                buttons.add("Countdown abbrechen"); actions.add("cancel");
                buttons.add("Teams verwalten"); actions.add("teams");
            } else if (game.getState() == GameState.ENDING || game.getState() == GameState.RESETTING) {
                buttons.add("Runde zurücksetzen"); actions.add("reset");
            } else {
                buttons.add("Runde stoppen"); actions.add("stop");
            }
            buttons.add("Spieler verwalten"); actions.add("manageplayers");
            buttons.add("Spielerübersicht"); actions.add("players");
            buttons.add("Arenen verwalten"); actions.add("arenas");
            buttons.add("Aktualisieren"); actions.add("refresh");
            plugin.getBedrockMenuService().show(player, "ManHunt • Admin", content, buttons, selected -> {
                if (selected < 0 || selected >= actions.size()) return;
                switch (actions.get(selected)) {
                    case "start" -> Bukkit.dispatchCommand(player, "manhunt game start");
                    case "force-start" -> Bukkit.dispatchCommand(player, "manhunt game force-start");
                    case "cancel" -> Bukkit.dispatchCommand(player, "manhunt game cancel");
                    case "stop" -> Bukkit.dispatchCommand(player, "manhunt game stop Admin-Steuerung");
                    case "reset" -> Bukkit.dispatchCommand(player, "manhunt game reset");
                    case "teams" -> openBedrockTeams(player);
                    case "manageplayers" -> openBedrockPlayers(player);
                    case "players" -> plugin.getPlayerOverviewMenu().open(player);
                    case "arenas" -> plugin.getArenaManagementMenu().open(player);
                    case "refresh" -> { }
                }
                if (player.isOnline() && !List.of("teams", "manageplayers", "players", "arenas").contains(actions.get(selected))) openBedrock(player);
            });
            return;
        }
        List<GameModeFactory> modes = new ArrayList<>(plugin.getGameModeRegistry().getAll());
        List<String> buttons = modes.stream().map(GameModeFactory::getDisplayName).toList();
        if (buttons.isEmpty()) {
            plugin.getBedrockMenuService().show(player, "ManHunt • Admin", "Keine Spielmodi registriert.",
                    List.of("Arenen verwalten"), selected -> plugin.getArenaManagementMenu().open(player));
            return;
        }
        plugin.getBedrockMenuService().show(player, "ManHunt • Modus wählen",
                "Wähle den Spielmodus für die neue Runde.", buttons, selected -> {
                    if (selected >= 0 && selected < modes.size()) openBedrockArenas(player, modes.get(selected).getId());
                });
    }

    private void openBedrockArenas(Player player, String modeId) {
        try {
            List<Arena> arenas = plugin.getArenaService().findAll().stream()
                    .filter(arena -> arena.supportsMode(modeId))
                    .filter(arena -> {
                        var template = plugin.getMapManager().inspectTemplate(arena.worldName());
                        var mode = plugin.getGameModeRegistry().get(modeId).orElseThrow().createSession();
                        return ArenaValidation.check(arena, mode, template.valid(), template.loaded()).ready();
                    }).toList();
            List<String> buttons = arenas.stream().map(Arena::displayName).toList();
            if (buttons.isEmpty()) {
                plugin.getBedrockMenuService().show(player, "ManHunt • Arena wählen",
                        "Keine startbereite Arena für " + modeId + " gefunden.", List.of("Zurück"),
                        selected -> openBedrock(player));
                return;
            }
            plugin.getBedrockMenuService().show(player, "ManHunt • Arena wählen",
                    "Spielmodus: " + modeId, buttons, selected -> {
                        if (selected >= 0 && selected < arenas.size()) {
                            openBedrockCreateOptions(player, modeId, arenas.get(selected));
                        }
                    });
        } catch (SQLException | IllegalArgumentException exception) {
            player.sendMessage("§cArenen konnten nicht geladen werden: " + exception.getMessage());
        }
    }

    private void openBedrockCreateOptions(Player player, String modeId, Arena arena) {
        List<Integer> limits = List.of(4, 6, 8, 10, 12, 16, 20, 24, 32);
        List<String> buttons = limits.stream().map(value -> "Lobby mit " + value + " Plätzen").toList();
        plugin.getBedrockMenuService().show(player, "ManHunt • Lobby erstellen",
                "Modus: " + modeId + "\\nArena: " + arena.displayName()
                        + "\\nDie Teamverteilung erfolgt automatisch.", buttons, selected -> {
                    if (selected >= 0 && selected < limits.size()) {
                        createGame(player, modeId, arena.id(), limits.get(selected), true);
                    }
                });
    }

    private void openBedrockPlayers(Player player) {
        Game game = plugin.getGameManager().getActiveGame().orElse(null);
        if (game == null) { openBedrock(player); return; }
        List<GamePlayer> participants = new ArrayList<>(game.getPlayers());
        List<String> buttons = participants.stream().map(participant -> {
            String name = Bukkit.getOfflinePlayer(participant.getUniqueId()).getName();
            Player online = Bukkit.getPlayer(participant.getUniqueId());
            return (name == null ? participant.getUniqueId().toString().substring(0, 8) : name)
                    + " • " + (online == null ? "offline" : "online")
                    + " • " + participant.getStatus()
                    + (game.isReady(participant.getUniqueId()) ? " • bereit" : "");
        }).toList();
        if (buttons.isEmpty()) buttons = List.of("Keine Spieler in der Runde");
        List<String> choices = buttons;
        plugin.getBedrockMenuService().show(player, "ManHunt • Spieler verwalten",
                "Wähle einen Teilnehmer für administrative Aktionen.", choices, selected -> {
                    if (selected >= 0 && selected < participants.size()) {
                        openBedrockPlayerActions(player, participants.get(selected).getUniqueId());
                    } else openBedrock(player);
                });
    }

    private void openBedrockPlayerActions(Player admin, UUID targetId) {
        Game game = plugin.getGameManager().getActiveGame().orElse(null);
        if (game == null || !game.hasPlayer(targetId)) { openBedrockPlayers(admin); return; }
        String name = Bukkit.getOfflinePlayer(targetId).getName();
        if (name == null) name = targetId.toString().substring(0, 8);
        List<String> buttons = new ArrayList<>();
        List<String> actions = new ArrayList<>();
        boolean lobby = game.getState() == GameState.WAITING || game.getState() == GameState.LOBBY
                || game.getState() == GameState.COUNTDOWN;
        if (lobby) {
            buttons.add(game.isReady(targetId) ? "Bereitschaft zurücknehmen" : "Als bereit markieren");
            actions.add("ready");
            buttons.add("Aus Lobby entfernen");
            actions.add("kick");
        }
        buttons.add("Spielerübersicht öffnen");
        actions.add("overview");
        buttons.add("Zurück");
        actions.add("back");
        plugin.getBedrockMenuService().show(admin, "ManHunt • " + name,
                "Status: " + game.getPlayer(targetId).map(p -> p.getStatus().name()).orElse("unbekannt")
                        + "\\nRollen-ID: " + game.getRoleManager().getRoleId(targetId).orElse("noch nicht zugewiesen"),
                buttons, selected -> {
                    if (selected < 0 || selected >= actions.size()) return;
                    switch (actions.get(selected)) {
                        case "ready" -> {
                            if (game.isReady(targetId)) game.toggleReady(targetId);
                            else game.toggleReady(targetId);
                            admin.sendMessage("§aBereitschaft aktualisiert.");
                            openBedrockPlayerActions(admin, targetId);
                        }
                        case "kick" -> {
                            Bukkit.dispatchCommand(admin, "manhunt game kick " + targetId);
                            openBedrockPlayers(admin);
                        }
                        case "overview" -> plugin.getPlayerOverviewMenu().open(admin);
                        case "back" -> openBedrockPlayers(admin);
                    }
                });
    }

    private void openBedrockTeams(Player player) {
        Game game = plugin.getGameManager().getActiveGame().orElse(null);
        if (game == null || (game.getState() != GameState.WAITING && game.getState() != GameState.LOBBY
                && game.getState() != GameState.COUNTDOWN)) {
            player.sendMessage("§cDie Teamverwaltung ist nur vor Spielbeginn verfügbar.");
            openBedrock(player);
            return;
        }
        List<GamePlayer> participants = new ArrayList<>(game.getPlayers());
        List<String> buttons = participants.stream().map(participant -> {
            String name = Bukkit.getOfflinePlayer(participant.getUniqueId()).getName();
            return (name == null ? participant.getUniqueId().toString().substring(0, 8) : name)
                    + " • " + teamLabel(game.getLobbyTeamPreference(participant.getUniqueId()).orElse(""));
        }).toList();
        plugin.getBedrockMenuService().show(player, "ManHunt • Teams",
                "Spieler auswählen, um den Teamwunsch zu wechseln. Die Teamgrößen bleiben begrenzt.",
                buttons, selected -> {
                    if (selected < 0 || selected >= participants.size()) return;
                    GamePlayer participant = participants.get(selected);
                    UUID id = participant.getUniqueId();
                    List<String> keys = teamKeys(game.getMode().getId());
                    String current = game.getLobbyTeamPreference(id).orElse("");
                    int index = keys.indexOf(current);
                    String next = index + 1 >= keys.size() ? "" : keys.get(index + 1);
                    if (!next.isEmpty()) {
                        int limit = teamPreferenceLimit(game, next);
                        long assigned = game.getPlayers().stream()
                                .filter(p -> !p.getUniqueId().equals(id))
                                .filter(p -> game.getLobbyTeamPreference(p.getUniqueId()).orElse("").equals(next)).count();
                        if (assigned >= limit) player.sendMessage("§cDieses Team ist bereits vollständig.");
                        else game.setLobbyTeamPreference(id, next);
                    } else game.setLobbyTeamPreference(id, null);
                    openBedrockTeams(player);
                });
    }

    private void openOverview(Player player) {
        Game game = plugin.getGameManager().getActiveGame().orElse(null);
        if (game == null) {
            openModes(player);
            return;
        }
        MenuHolder holder = new MenuHolder(Screen.OVERVIEW, null, null, 0);
        Inventory inventory = Bukkit.createInventory(holder, 27, Component.text("ManHunt • Rundenverwaltung"));
        holder.inventory = inventory;
        inventory.setItem(4, item(Material.COMPASS, "§e" + game.getMode().getDisplayName(),
                "§7Arena: §f" + game.getArena().displayName(),
                "§7Status: §f" + game.getState(),
                "§7Spieler: §f" + game.getPlayerCount() + "/" + game.getSettings().maxPlayers()));
        int slot = 9;
        for (GamePlayer participant : game.getPlayers()) {
            if (slot > 17) break;
            String name = Bukkit.getOfflinePlayer(participant.getUniqueId()).getName();
            inventory.setItem(slot++, item(Material.PLAYER_HEAD, "§a" + (name == null ? participant.getUniqueId().toString().substring(0, 8) : name),
                    "§7Status: §f" + participant.getStatus()));
        }
        inventory.setItem(25, item(Material.PLAYER_HEAD, "§bSpieler verwalten",
                "§7Spielerstatus, Bereitschaft und Lobby-Entfernung."));
        if (game.getState() == GameState.WAITING || game.getState() == GameState.LOBBY) {
            inventory.setItem(23, item(Material.ORANGE_CONCRETE, "§6Start erzwingen",
                    "§7Setzt alle anwesenden Spieler bereit.",
                    "§7Das Mindestlimit bleibt aktiv."));
        }
        inventory.setItem(24, item(Material.MAP, "§aArenen verwalten",
                "§7Arenen, Vorlagen und Spawnpunkte bearbeiten."));
        if (game.getState() == GameState.WAITING || game.getState() == GameState.LOBBY
                || game.getState() == GameState.COUNTDOWN) {
            inventory.setItem(26, item(Material.SHIELD, "§bTeams verwalten",
                    "§7Lobby-Teams ansehen und Spieler zuweisen.", "§eKlicken zum Öffnen"));
        }
        if (game.getState() == GameState.ENDING || game.getState() == GameState.RESETTING) {
            inventory.setItem(20, item(Material.CLOCK, "§eReset / Aufräumen",
                    "§7Stellt Spieler wieder her und entfernt die temporäre Map."));
        } else {
            inventory.setItem(20, item(Material.REDSTONE_BLOCK, "§cRunde stoppen",
                    "§7Beendet die aktuelle Runde und stellt Spieler wieder her."));
        }
        if (game.getState() == GameState.COUNTDOWN) {
            inventory.setItem(22, item(Material.RED_DYE, "§cCountdown abbrechen",
                    "§7Bringt die Lobby zurück in den Wartezustand."));
        } else if (game.getState() == GameState.LOBBY || game.getState() == GameState.WAITING) {
            inventory.setItem(22, item(Material.LIME_DYE, "§aCountdown starten",
                    "§7Startet den Countdown, sofern genug Spieler dabei sind."));
        } else {
            inventory.setItem(22, item(Material.BARRIER, "§cSchließen"));
        }
        InventoryUi.frame(inventory);
        player.openInventory(inventory);
    }

    private void openModes(Player player) {
        MenuHolder holder = new MenuHolder(Screen.MODES, null, null, 0);
        Inventory inventory = Bukkit.createInventory(holder, SIZE, Component.text("ManHunt • Modus wählen"));
        holder.inventory = inventory;
        List<GameModeFactory> modes = new ArrayList<>(plugin.getGameModeRegistry().getAll());
        int slot = FIRST_SLOT;
        for (GameModeFactory mode : modes) {
            if (slot > LAST_SLOT) break;
            holder.entries.put(slot, mode.getId());
            inventory.setItem(slot++, item(Material.NAME_TAG, "§e" + mode.getDisplayName(),
                    "§7ID: §f" + mode.getId(), "§aKlicken, um diesen Modus auszuwählen"));
        }
        if (modes.isEmpty()) inventory.setItem(22, item(Material.BARRIER, "§cKeine Spielmodi registriert"));
        inventory.setItem(45, item(Material.MAP, "§aArenen verwalten", "§7Kartenvorlagen und Spawnpunkte"));
        inventory.setItem(49, item(Material.BARRIER, "§cSchließen"));
        InventoryUi.frame(inventory);
        player.openInventory(inventory);
    }

    private void openArenas(Player player, String modeId) {
        MenuHolder holder = new MenuHolder(Screen.ARENAS, modeId, null, 0);
        Inventory inventory = Bukkit.createInventory(holder, SIZE, Component.text("ManHunt • Arena wählen"));
        holder.inventory = inventory;
        try {
            List<Arena> arenas = plugin.getArenaService().findAll();
            var mode = plugin.getGameModeRegistry().get(modeId)
                    .orElseThrow(() -> new IllegalStateException("Spielmodus ist nicht mehr verfügbar."))
                    .createSession();
            int slot = FIRST_SLOT;
            for (Arena arena : arenas) {
                if (slot > LAST_SLOT) break;
                if (!arena.supportsMode(modeId)) continue;
                holder.entries.put(slot, arena.id());
                var template = plugin.getMapManager().inspectTemplate(arena.worldName());
                ArenaValidation validation = ArenaValidation.check(arena, mode, template.valid(), template.loaded());
                Material icon = !validation.ready() ? Material.BARRIER
                        : validation.warnings().isEmpty() ? Material.MAP : Material.YELLOW_CONCRETE;
                String checkLine = !validation.errors().isEmpty()
                        ? "§cNicht startbereit: " + validation.errors().get(0)
                        : validation.warnings().isEmpty() ? "§aPrüfung: bereit"
                        : "§eOptionale Punkte: " + validation.warnings().stream()
                                .map(message -> message.replace("Optionaler Spawnpunkt fehlt: ", "")
                                        .replace("Kein Standard-Spawnpunkt gesetzt – der natürliche Weltspawn wird verwendet.", "Weltspawn-Fallback"))
                                .collect(java.util.stream.Collectors.joining(", "));
                inventory.setItem(slot++, item(icon, (validation.ready() ? "§a" : "§c") + arena.displayName(),
                        "§7Arena-ID: §f" + arena.id(),
                        "§7Vorlage: §f" + arena.worldName(),
                        "§7Vorlagenstatus: " + template.status(),
                        "§7Spawnpunkte: §f" + arena.spawnPoints().size(),
                        checkLine,
                        validation.ready() ? "§aKlicken für Einstellungen" : "§cVor Start erst Fehler beheben"));
            }
            if (slot == FIRST_SLOT) inventory.setItem(22, item(Material.BARRIER, "§cKeine passende Arena",
                    "§7Es gibt keine Arena, die für diesen Modus freigegeben ist.",
                    "§7Aktiviere den Modus in der Arena-Verwaltung."));
        } catch (SQLException | IllegalArgumentException exception) {
            plugin.getLogger().severe("Could not load arenas for admin menu: " + exception.getMessage());
            inventory.setItem(22, item(Material.BARRIER, "§cArenen konnten nicht geladen werden"));
        }
        inventory.setItem(45, item(Material.ARROW, "§eZurück zur Modusauswahl"));
        inventory.setItem(49, item(Material.BARRIER, "§cSchließen"));
        InventoryUi.frame(inventory);
        player.openInventory(inventory);
    }

    private void openSettings(Player player, String modeId, String arenaId, int maxPlayers) {
        openSettings(player, modeId, arenaId, maxPlayers, true);
    }

    private void openSettings(Player player, String modeId, String arenaId, int maxPlayers, boolean randomTeams) {
        int minimum = minimumFor(modeId);
        MenuHolder holder = new MenuHolder(Screen.SETTINGS, modeId, arenaId, Math.max(minimum, maxPlayers), randomTeams);
        Inventory inventory = Bukkit.createInventory(holder, 27, Component.text("ManHunt • Spielerlimit"));
        holder.inventory = inventory;
        inventory.setItem(11, item(Material.REDSTONE, "§cWeniger Spieler", "§7Maximalspieler verringern"));
        inventory.setItem(13, item(Material.PLAYER_HEAD, "§eMaximalspieler: §f" + holder.maxPlayers,
                "§7Mindestens: §f" + minimum, "§7Höchstens: §f32"));
        inventory.setItem(15, item(Material.EMERALD, "§aMehr Spieler", "§7Maximalspieler erhöhen"));
        inventory.setItem(17, item(holder.randomTeams ? Material.LIME_DYE : Material.GRAY_DYE,
                "§eZufällige Teams: " + (holder.randomTeams ? "§aAN" : "§cAUS"),
                "§7AN: Spieler werden zufällig verteilt.",
                "§7AUS: Reihenfolge des Lobby-Beitritts.", "§eKlicken zum Umschalten"));
        inventory.setItem(18, item(Material.ARROW, "§eZurück zur Arena-Auswahl"));
        inventory.setItem(22, item(Material.LIME_DYE, "§a§lLobby erstellen",
                "§7Modus: §f" + modeId, "§7Arena: §f" + arenaId,
                "§7Spielerlimit: §f" + holder.maxPlayers,
                "§7Zufällige Teams: " + (holder.randomTeams ? "§aJa" : "§cNein")));
        inventory.setItem(26, item(Material.BARRIER, "§cSchließen"));
        InventoryUi.frame(inventory);
        player.openInventory(inventory);
    }

    private void createGame(Player player, String modeId, String arenaId, int maxPlayers, boolean randomTeams) {
        if (!player.hasPermission("manhunt.admin")) {
            player.sendMessage("§cDafür hast du keine Berechtigung.");
            return;
        }
        if (plugin.getGameManager().hasActiveGame()) {
            player.sendMessage("§cEs existiert bereits eine aktive Runde. Beende oder setze sie zuerst zurück.");
            return;
        }
        try {
            GameModeFactory factory = plugin.getGameModeRegistry().get(modeId).orElseThrow(
                    () -> new IllegalStateException("Der Spielmodus ist nicht mehr verfügbar."));
            Arena arena = plugin.getArenaService().find(arenaId).orElseThrow(
                    () -> new IllegalStateException("Die Arena ist nicht mehr verfügbar."));
            var template = plugin.getMapManager().inspectTemplate(arena.worldName());
            var mode = factory.createSession();
            ArenaValidation validation = ArenaValidation.check(arena, mode, template.valid(), template.loaded());
            if (!validation.ready()) {
                throw new IllegalStateException(String.join(" ", validation.errors()));
            }
            for (String warning : validation.warnings()) {
                player.sendMessage("§e[ManHunt] Hinweis: " + warning);
            }
            int minimum = Math.max(plugin.getConfigManager().getInt("game.min-players", 2), mode.getMinimumPlayers());
            GameSettings settings = new GameSettings(
                    minimum,
                    Math.max(minimum, maxPlayers),
                    plugin.getConfigManager().getInt("game.countdown-seconds", 10),
                    plugin.getConfigManager().getInt("game.time-limit-seconds", 2400),
                    plugin.getConfigManager().getBoolean("game.allow-late-join", false),
                    plugin.getConfigManager().getBoolean("game.allow-spectators", true),
                    randomTeams
            );
            Game game = plugin.getGameManager().createGame(mode, arena, settings);
            plugin.getGameManager().transition(GameState.LOBBY);
            player.closeInventory();
            Bukkit.broadcastMessage("§6[ManHunt] §e" + factory.getDisplayName()
                    + " §7auf Arena §e" + arena.displayName() + " §7wurde erstellt.");
            Bukkit.broadcastMessage("§7Spieler können mit §e/manhunt menu §7beitreten.");
            player.sendMessage("§aLobby erstellt. Warte auf Spieler.");
            if (plugin.getBedrockMenuService().isBedrock(player)) plugin.getLobbyMenu().open(player);
        } catch (SQLException | IllegalArgumentException | IllegalStateException exception) {
            player.sendMessage("§cRunde konnte nicht erstellt werden: " + exception.getMessage());
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof MenuHolder holder)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)
                || event.getRawSlot() < 0 || event.getRawSlot() >= event.getView().getTopInventory().getSize()) return;
        if (!player.hasPermission("manhunt.admin")) {
            player.closeInventory();
            player.sendMessage("§cDafür hast du keine Berechtigung.");
            return;
        }
        int slot = event.getRawSlot();
        if ((slot == 49 && holder.screen != Screen.TEAM_ASSIGNMENTS) || (holder.screen == Screen.SETTINGS && slot == 26)
                || (holder.screen == Screen.PLAYER_ACTIONS && slot == 26)) {
            player.closeInventory();
            return;
        }
        if ((holder.screen == Screen.OVERVIEW && slot == 24)
                || (holder.screen == Screen.MODES && slot == 45)) {
            plugin.getArenaManagementMenu().open(player);
            return;
        }
        if (holder.screen == Screen.OVERVIEW && slot == 25) {
            openPlayerManagement(player);
            return;
        }
        if (holder.screen == Screen.PLAYER_MANAGEMENT) {
            if (slot == 49) { openOverview(player); return; }
            String id = holder.entries.get(slot);
            if (id != null) openPlayerActions(player, UUID.fromString(id));
            return;
        }
        if (holder.screen == Screen.PLAYER_ACTIONS) {
            Game active = plugin.getGameManager().getActiveGame().orElse(null);
            UUID targetId = UUID.fromString(holder.arenaId);
            if (active == null || !active.hasPlayer(targetId)) { openPlayerManagement(player); return; }
            boolean lobby = active.getState() == GameState.WAITING || active.getState() == GameState.LOBBY
                    || active.getState() == GameState.COUNTDOWN;
            if (slot == 22) { openPlayerManagement(player); return; }
            if (slot == 11 && lobby) {
                active.toggleReady(targetId);
                openPlayerActions(player, targetId);
                return;
            }
            if (slot == 15 && lobby) {
                Bukkit.dispatchCommand(player, "manhunt game kick " + targetId);
                openPlayerManagement(player);
                return;
            }
        }
        if (holder.screen == Screen.OVERVIEW && slot == 26) {
            openTeamAssignments(player);
            return;
        }
        if (holder.screen == Screen.TEAM_ASSIGNMENTS) {
            Game active = plugin.getGameManager().getActiveGame().orElse(null);
            if (active == null || (active.getState() != GameState.WAITING && active.getState() != GameState.LOBBY
                    && active.getState() != GameState.COUNTDOWN)) {
                player.sendMessage("§cDie Teamverwaltung ist nur vor Spielbeginn verfügbar.");
                open(player);
                return;
            }
            if (slot == 49) { openOverview(player); return; }
            String id = holder.entries.get(slot);
            if (id != null) {
                UUID playerId = UUID.fromString(id);
                List<String> keys = teamKeys(active.getMode().getId());
                String current = active.getLobbyTeamPreference(playerId).orElse("");
                int index = keys.indexOf(current);
                String next = index + 1 >= keys.size() ? "" : keys.get(index + 1);
                if (!next.isEmpty()) {
                    int limit = teamPreferenceLimit(active, next);
                    long assigned = active.getPlayers().stream()
                            .filter(p -> !p.getUniqueId().equals(playerId))
                            .filter(p -> active.getLobbyTeamPreference(p.getUniqueId()).orElse("").equals(next))
                            .count();
                    if (assigned >= limit) {
                        player.sendMessage("§cDieses Team ist bereits vollständig (" + limit + " Spieler).");
                        openTeamAssignments(player);
                        return;
                    }
                }
                active.setLobbyTeamPreference(playerId, next.isEmpty() ? null : next);
                openTeamAssignments(player);
            }
            return;
        }
        if (holder.screen == Screen.OVERVIEW && slot == 23) {
            Bukkit.dispatchCommand(player, "manhunt game force-start");
            open(player);
            return;
        }
        if (holder.screen == Screen.OVERVIEW && slot == 22) {
            Game active = plugin.getGameManager().getActiveGame().orElse(null);
            if (active == null) {
                openModes(player);
            } else if (active.getState() == GameState.COUNTDOWN) {
                Bukkit.dispatchCommand(player, "manhunt game cancel");
                open(player);
            } else if (active.getState() == GameState.LOBBY || active.getState() == GameState.WAITING) {
                Bukkit.dispatchCommand(player, "manhunt game start");
                open(player);
            } else {
                player.closeInventory();
            }
            return;
        }
        if (holder.screen == Screen.OVERVIEW && slot == 20) {
            player.closeInventory();
            Game active = plugin.getGameManager().getActiveGame().orElse(null);
            if (active == null) {
                openModes(player);
            } else if (active.getState() == GameState.ENDING || active.getState() == GameState.RESETTING) {
                Bukkit.dispatchCommand(player, "manhunt game reset");
                open(player);
            } else {
                Bukkit.dispatchCommand(player, "manhunt game stop Admin-Steuerung");
                open(player);
            }
            return;
        }
        if (holder.screen == Screen.ARENAS && slot == 45) {
            openModes(player);
            return;
        }
        if (holder.screen == Screen.SETTINGS) {
            if (slot == 18) {
                openArenas(player, holder.modeId);
                return;
            }
            if (slot == 11 || slot == 15) {
                int minimum = minimumFor(holder.modeId);
                int updated = slot == 11 ? Math.max(minimum, holder.maxPlayers - 1)
                        : Math.min(32, holder.maxPlayers + 1);
                openSettings(player, holder.modeId, holder.arenaId, updated, holder.randomTeams);
                return;
            }
            if (slot == 17) {
                openSettings(player, holder.modeId, holder.arenaId, holder.maxPlayers, !holder.randomTeams);
                return;
            }
            if (slot == 22) {
                createGame(player, holder.modeId, holder.arenaId, holder.maxPlayers, holder.randomTeams);
                return;
            }
        }
        String selected = holder.entries.get(slot);
        if (selected == null) return;
        if (holder.screen == Screen.MODES) {
            openArenas(player, selected);
        } else if (holder.screen == Screen.ARENAS) {
            int defaultMax = plugin.getConfigManager().getInt("game.max-players", 8);
            openSettings(player, holder.modeId, selected, defaultMax);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof MenuHolder) event.setCancelled(true);
    }

    private int minimumFor(String modeId) {
        int configured = plugin.getConfigManager().getInt("game.min-players", 2);
        return plugin.getGameModeRegistry().get(modeId)
                .map(factory -> Math.max(configured, factory.createSession().getMinimumPlayers()))
                .orElse(configured);
    }

    private ItemStack item(Material material, String name, String... lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name);
            meta.setLore(List.of(lore));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private void openPlayerManagement(Player player) {
        Game game = plugin.getGameManager().getActiveGame().orElse(null);
        if (game == null) { openOverview(player); return; }
        MenuHolder holder = new MenuHolder(Screen.PLAYER_MANAGEMENT, null, null, 0);
        Inventory inventory = Bukkit.createInventory(holder, SIZE, Component.text("ManHunt • Spieler verwalten"));
        holder.inventory = inventory;
        inventory.setItem(4, item(Material.PLAYER_HEAD, "§bTeilnehmer",
                "§7Spieler auswählen, um Bereitschaft oder Lobby-Status zu verwalten."));
        int slot = 10;
        for (GamePlayer participant : game.getPlayers()) {
            if (slot > 43) break;
            UUID id = participant.getUniqueId();
            Player online = Bukkit.getPlayer(id);
            String name = Bukkit.getOfflinePlayer(id).getName();
            if (name == null) name = id.toString().substring(0, 8);
            holder.entries.put(slot, id.toString());
            inventory.setItem(slot++, item(Material.PLAYER_HEAD, (online == null ? "§7" : "§a") + name,
                    "§7Verbindung: " + (online == null ? "§cOffline" : "§aOnline"),
                    "§7Status: §f" + participant.getStatus(),
                    "§7Bereit: " + (game.isReady(id) ? "§aJa" : "§cNein"),
                    "§eKlicken für Aktionen"));
        }
        inventory.setItem(49, item(Material.ARROW, "§eZurück"));
        InventoryUi.frame(inventory);
        player.openInventory(inventory);
    }

    private void openPlayerActions(Player player, UUID targetId) {
        Game game = plugin.getGameManager().getActiveGame().orElse(null);
        if (game == null || !game.hasPlayer(targetId)) { openPlayerManagement(player); return; }
        String name = Bukkit.getOfflinePlayer(targetId).getName();
        if (name == null) name = targetId.toString().substring(0, 8);
        boolean lobby = game.getState() == GameState.WAITING || game.getState() == GameState.LOBBY
                || game.getState() == GameState.COUNTDOWN;
        MenuHolder holder = new MenuHolder(Screen.PLAYER_ACTIONS, null, targetId.toString(), 0);
        Inventory inventory = Bukkit.createInventory(holder, 27, Component.text("ManHunt • " + name));
        holder.inventory = inventory;
        inventory.setItem(4, item(Material.PLAYER_HEAD, "§e" + name,
                "§7Status: §f" + game.getPlayer(targetId).map(p -> p.getStatus().name()).orElse("unbekannt"),
                "§7Rolle: §f" + game.getRoleManager().getRoleId(targetId).orElse("noch nicht zugewiesen"),
                "§7Bereit: " + (game.isReady(targetId) ? "§aJa" : "§cNein")));
        if (lobby) {
            inventory.setItem(11, item(game.isReady(targetId) ? Material.RED_DYE : Material.LIME_DYE,
                    game.isReady(targetId) ? "§cBereitschaft zurücknehmen" : "§aAls bereit markieren"));
            inventory.setItem(15, item(Material.BARRIER, "§cAus Lobby entfernen",
                    "§7Stellt den ursprünglichen Spielerzustand wieder her."));
        }
        inventory.setItem(22, item(Material.ARROW, "§eZurück zur Spielerliste"));
        inventory.setItem(26, item(Material.BARRIER, "§cSchließen"));
        InventoryUi.frame(inventory);
        player.openInventory(inventory);
    }

    private void openTeamAssignments(Player player) {
        Game game = plugin.getGameManager().getActiveGame().orElse(null);
        if (game == null) { openModes(player); return; }
        MenuHolder holder = new MenuHolder(Screen.TEAM_ASSIGNMENTS, game.getMode().getId(), null, 0);
        Inventory inventory = Bukkit.createInventory(holder, SIZE, Component.text("ManHunt • Lobby-Teams"));
        holder.inventory = inventory;
        inventory.setItem(4, item(Material.SHIELD, "§bTeamzuweisung",
                "§7Spieler anklicken, um ihre Wunschrolle zu wechseln.",
                "§7Die festen Teamgrößen des Modus bleiben erhalten.",
                "§7Nicht zugewiesene Spieler werden automatisch verteilt."));
        int slot = 9;
        for (GamePlayer participant : game.getPlayers()) {
            if (slot > 44) break;
            UUID id = participant.getUniqueId();
            String name = Bukkit.getOfflinePlayer(id).getName();
            if (name == null) name = id.toString().substring(0, 8);
            String selected = game.getLobbyTeamPreference(id).orElse("");
            holder.entries.put(slot, id.toString());
            inventory.setItem(slot++, item(Material.PLAYER_HEAD, "§e" + name,
                    "§7Zuweisung: §f" + teamLabel(selected),
                    "§eKlicken zum Wechseln"));
        }
        inventory.setItem(49, item(Material.ARROW, "§eZurück", "§7Zur Rundenverwaltung"));
        InventoryUi.frame(inventory);
        player.openInventory(inventory);
    }

    private List<String> teamKeys(String modeId) {
        return switch (modeId.toLowerCase(java.util.Locale.ROOT)) {
            case "hitman" -> List.of("", "hitmen", "survivors");
            case "juggernaut" -> List.of("", "juggernaut", "hunters");
            case "infection" -> List.of("", "infected", "survivors");
            default -> List.of("");
        };
    }

    private int teamPreferenceLimit(Game game, String key) {
        return switch (key) {
            case "juggernaut" -> 1;
            case "hitmen", "infected" -> game.getPlayerCount() >= 7 ? 2 : 1;
            default -> game.getSettings().maxPlayers();
        };
    }

    private String teamLabel(String key) {
        return switch (key) {
            case "hitmen" -> "Hitman";
            case "survivors" -> "Überlebende";
            case "juggernaut" -> "Juggernaut";
            case "hunters" -> "Jäger";
            case "infected" -> "Infizierte";
            default -> "Automatisch";
        };
    }

    private enum Screen { OVERVIEW, MODES, ARENAS, SETTINGS, TEAM_ASSIGNMENTS, PLAYER_MANAGEMENT, PLAYER_ACTIONS }

    private static final class MenuHolder implements InventoryHolder {
        private final Screen screen;
        private final String modeId;
        private final String arenaId;
        private final int maxPlayers;
        private final boolean randomTeams;
        private final Map<Integer, String> entries = new HashMap<>();
        private Inventory inventory;

        private MenuHolder(Screen screen, String modeId, String arenaId, int maxPlayers) {
            this(screen, modeId, arenaId, maxPlayers, true);
        }

        private MenuHolder(Screen screen, String modeId, String arenaId, int maxPlayers, boolean randomTeams) {
            this.screen = screen;
            this.modeId = modeId;
            this.arenaId = arenaId;
            this.maxPlayers = maxPlayers;
            this.randomTeams = randomTeams;
        }

        @Override public Inventory getInventory() { return inventory; }
    }
}
