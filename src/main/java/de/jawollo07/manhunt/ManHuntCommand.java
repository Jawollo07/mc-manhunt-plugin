package de.jawollo07.manhunt;

import de.jawollo07.manhunt.arena.ArenaCommand;
import de.jawollo07.manhunt.arena.Arena;
import de.jawollo07.manhunt.game.GameCommand;
import de.jawollo07.manhunt.modes.GameModeFactory;
import de.jawollo07.manhunt.stats.StatisticsCommand;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

import java.util.List;
import java.util.Locale;

public final class ManHuntCommand implements CommandExecutor, TabCompleter {
    private final ArenaCommand arenaCommand;
    private final GameCommand gameCommand;
    private final ManHuntPlugin plugin;
    private final StatisticsCommand statisticsCommand;

    public ManHuntCommand(ManHuntPlugin plugin) {
        this.plugin = plugin;
        this.arenaCommand = new ArenaCommand(plugin);
        this.gameCommand = new GameCommand(plugin);
        this.statisticsCommand = new StatisticsCommand(plugin);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            help(sender, label);
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "arena" -> arenaCommand.onCommand(sender, command, label, args);
            case "arenas" -> openArenaManagement(sender);
            case "game" -> gameCommand.onCommand(sender, command, label, args);
            case "modes" -> listModes(sender);
            case "profiles", "profile" -> profiles(sender, args);
            case "menu", "lobby" -> openLobbyMenu(sender);
            case "admin" -> openAdminMenu(sender);
            case "players", "roster" -> openPlayerOverview(sender);
            case "stats", "leaderboard", "top" -> statisticsCommand.onCommand(sender, command, label, args);
            default -> help(sender, label);
        }
        return true;
    }


    private void profiles(CommandSender sender, String[] args) {
        if (!sender.hasPermission("manhunt.admin")) {
            sender.sendMessage("§cDafür hast du keine Berechtigung.");
            return;
        }
        if (args.length < 2) {
            sender.sendMessage("§e/manhunt profiles list");
            sender.sendMessage("§e/manhunt profiles reload");
            sender.sendMessage("§e/manhunt profiles apply <arena> <profile>");
            return;
        }
        try {
            switch (args[1].toLowerCase(Locale.ROOT)) {
                case "list" -> {
                    var ids = plugin.getJsonProfileManager().profileIds();
                    if (ids.isEmpty()) {
                        sender.sendMessage("§eKeine JSON-Profile gefunden.");
                        return;
                    }
                    sender.sendMessage("§6Verfügbare JSON-Profile:");
                    for (String id : ids) {
                        sender.sendMessage("§e" + id + " §7- "
                                + plugin.getJsonProfileManager().displayName(id).orElse(id));
                    }
                }
                case "reload" -> {
                    plugin.getJsonProfileManager().reload();
                    sender.sendMessage("§aJSON-Profile neu geladen: "
                            + plugin.getJsonProfileManager().profileIds().size());
                }
                case "apply" -> {
                    if (args.length < 4) {
                        sender.sendMessage("§cVerwendung: /manhunt profiles apply <arena> <profile>");
                        return;
                    }
                    Arena arena = plugin.getArenaService().find(args[2])
                            .orElseThrow(() -> new IllegalArgumentException("Arena nicht gefunden: " + args[2]));
                    Arena configured = plugin.getJsonProfileManager().applyToArena(arena, args[3]);
                    plugin.getArenaService().save(configured);
                    sender.sendMessage("§aJSON-Profil '" + args[3] + "' wurde auf Arena '"
                            + arena.id() + "' angewendet.");
                    sender.sendMessage("§7Die Einstellungen gelten für die nächste Runde.");
                }
                default -> sender.sendMessage("§cVerwendung: /manhunt profiles list|reload|apply <arena> <profile>");
            }
        } catch (java.io.IOException exception) {
            sender.sendMessage("§cJSON-Profile konnten nicht neu geladen werden: " + exception.getMessage());
        } catch (java.sql.SQLException exception) {
            sender.sendMessage("§cArena-Einstellungen konnten nicht gespeichert werden: " + exception.getMessage());
        } catch (IllegalArgumentException exception) {
            sender.sendMessage("§c" + exception.getMessage());
        }
    }

    private List<String> profileTabComplete(CommandSender sender, String[] args) {
        if (!sender.hasPermission("manhunt.admin")) return List.of();
        if (args.length == 2) return filter(List.of("list", "reload", "apply"), args[1]);
        if (args.length == 3 && args[1].equalsIgnoreCase("apply")) {
            try {
                return filter(plugin.getArenaService().findAll().stream().map(Arena::id).toList(), args[2]);
            } catch (java.sql.SQLException ignored) {
                return List.of();
            }
        }
        if (args.length == 4 && args[1].equalsIgnoreCase("apply")) {
            return filter(plugin.getJsonProfileManager().profileIds(), args[3]);
        }
        return List.of();
    }

    private void openLobbyMenu(CommandSender sender) {
        if (!(sender instanceof org.bukkit.entity.Player player)) {
            sender.sendMessage("§cDieses Menü kann nur ingame geöffnet werden.");
            return;
        }
        plugin.getLobbyMenu().open(player);
    }

    private void openArenaManagement(CommandSender sender) {
        if (!(sender instanceof org.bukkit.entity.Player player)) {
            sender.sendMessage("§cDieses Menü kann nur ingame geöffnet werden.");
            return;
        }
        plugin.getArenaManagementMenu().open(player);
    }

    private void openAdminMenu(CommandSender sender) {
        if (!(sender instanceof org.bukkit.entity.Player player)) {
            sender.sendMessage("§cDieses Menü kann nur ingame geöffnet werden.");
            return;
        }
        plugin.getAdminMenu().open(player);
    }

    private void openPlayerOverview(CommandSender sender) {
        if (!(sender instanceof org.bukkit.entity.Player player)) {
            sender.sendMessage("§cDieses Menü kann nur ingame geöffnet werden.");
            return;
        }
        plugin.getPlayerOverviewMenu().open(player);
    }

    private void listModes(CommandSender sender) {
        var modes = plugin.getGameModeRegistry().getAll();
        if (modes.isEmpty()) {
            sender.sendMessage("§eEs sind noch keine Spielmodi registriert.");
            sender.sendMessage("§7Spielmodi können über die Plugin-API als GameModeFactory registriert werden.");
            return;
        }
        sender.sendMessage("§6Verfügbare Spielmodi:");
        for (GameModeFactory mode : modes) {
            sender.sendMessage("§e" + mode.getId() + " §7- " + mode.getDisplayName());
        }
    }

    private void help(CommandSender sender, String label) {
        sender.sendMessage("§6ManHunt-Befehle:");
        sender.sendMessage("§e/" + label + " modes");
        sender.sendMessage("§e/" + label + " profiles list|reload|apply <arena> <profile>");
        sender.sendMessage("§e/" + label + " menu §7(Lobby-Menü)");
        sender.sendMessage("§e/" + label + " admin §7(Admin-Menü)");
        sender.sendMessage("§e/" + label + " players §7(Spielerübersicht)");
        sender.sendMessage("§e/" + label + " arena");
        sender.sendMessage("§e/" + label + " arenas §7(Arenen und Kartenvorlagen verwalten)");
        sender.sendMessage("§e/" + label + " game");
        sender.sendMessage("§e/" + label + " stats [modus]");
        sender.sendMessage("§e/" + label + " leaderboard [modus]");
    }

    public void shutdown() {
        gameCommand.cancelCountdown();
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return filter(List.of("arena", "arenas", "game", "modes", "menu", "lobby", "admin", "players", "roster", "stats", "leaderboard", "profiles", "profile"), args[0]);
        }
        return switch (args[0].toLowerCase(Locale.ROOT)) {
            case "arena" -> arenaCommand.onTabComplete(sender, command, alias, args);
            case "game" -> gameCommand.onTabComplete(sender, command, alias, args);
            case "profiles", "profile" -> profileTabComplete(sender, args);
            case "stats", "leaderboard" -> statisticsCommand.onTabComplete(sender, command, alias, args);
            default -> List.of();
        };
    }

    private List<String> filter(List<String> values, String input) {
        String prefix = input.toLowerCase(Locale.ROOT);
        return values.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
    }
}
