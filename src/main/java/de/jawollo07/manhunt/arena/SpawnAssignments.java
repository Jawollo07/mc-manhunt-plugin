package de.jawollo07.manhunt.arena;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Stores flexible many-to-many team-to-spawn assignments in arena settings. */
public final class SpawnAssignments {
    public static final List<String> TEAMS = List.of(
            "assassins", "hitmen", "survivors", "juggernaut", "hunters", "infected");

    private SpawnAssignments() { }

    public static boolean hasExplicitAssignment(Arena arena, String team) {
        return decode(arena.modeSetting("general", "spawn_assignments", "")).containsKey(normalizeTeam(team));
    }

    public static Set<String> assignedNames(Arena arena, String team) {
        String key = normalizeTeam(team);
        Map<String, Set<String>> mappings = decode(arena.modeSetting("general", "spawn_assignments", ""));
        if (mappings.containsKey(key)) return Set.copyOf(mappings.get(key));
        String legacy = "team:" + key;
        Set<String> names = new LinkedHashSet<>();
        arena.spawnPoints().keySet().stream()
                .filter(name -> name.equalsIgnoreCase(legacy)
                        || name.toLowerCase(java.util.Locale.ROOT).startsWith(legacy + ":"))
                .forEach(names::add);
        return Set.copyOf(names);
    }

    public static Arena assign(Arena arena, String team, String spawnName, boolean assigned) {
        String normalizedTeam = normalizeTeam(team);
        String normalizedSpawn = Arena.normalizeSpawnKey(spawnName);
        if (!arena.spawnPoints().containsKey(normalizedSpawn)) {
            throw new IllegalArgumentException("Unbekannter Spawnpunkt: " + normalizedSpawn);
        }
        Map<String, Set<String>> mappings = decode(arena.modeSetting("general", "spawn_assignments", ""));
        if (!mappings.containsKey(normalizedTeam)) {
            mappings.put(normalizedTeam, new LinkedHashSet<>(assignedNames(arena, normalizedTeam)));
        }
        Set<String> names = mappings.get(normalizedTeam);
        if (assigned) names.add(normalizedSpawn); else names.remove(normalizedSpawn);
        return arena.withModeSetting("general", "spawn_assignments", encode(mappings));
    }

    public static List<ArenaSpawnPoint> assignedPoints(Arena arena, String team) {
        return assignedNames(arena, team).stream().map(arena.spawnPoints()::get)
                .filter(java.util.Objects::nonNull)
                .sorted(java.util.Comparator.comparing(ArenaSpawnPoint::name, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    public static String normalizeTeam(String team) {
        String value = team == null ? "" : team.toLowerCase(java.util.Locale.ROOT).trim();
        if (!TEAMS.contains(value)) throw new IllegalArgumentException("Unbekanntes Team: " + team);
        return value;
    }

    private static Map<String, Set<String>> decode(String encoded) {
        Map<String, Set<String>> result = new LinkedHashMap<>();
        if (encoded == null || encoded.isBlank()) return result;
        for (String entry : encoded.split(";")) {
            int separator = entry.indexOf('=');
            if (separator <= 0) continue;
            String team = entry.substring(0, separator);
            if (!TEAMS.contains(team)) continue;
            Set<String> names = new LinkedHashSet<>();
            String list = entry.substring(separator + 1);
            if (!list.isBlank()) for (String name : list.split(",")) {
                try { names.add(Arena.normalizeSpawnKey(name)); }
                catch (IllegalArgumentException ignored) { }
            }
            result.put(team, names);
        }
        return result;
    }

    private static String encode(Map<String, Set<String>> mappings) {
        List<String> entries = new ArrayList<>();
        for (String team : TEAMS) {
            if (!mappings.containsKey(team)) continue;
            entries.add(team + "=" + String.join(",", mappings.get(team).stream().sorted().toList()));
        }
        return String.join(";", entries);
    }
}
