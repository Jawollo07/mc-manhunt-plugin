package de.jawollo07.manhunt.arena;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SpawnAssignmentsTest {
    private Arena arena() {
        return new Arena("test", "Test", "world", Map.of(
                "spawn:north", new ArenaSpawnPoint("spawn:north", 1, 64, 1, 0, 0),
                "spawn:south", new ArenaSpawnPoint("spawn:south", 2, 64, 2, 0, 0),
                "team:hitmen:1", new ArenaSpawnPoint("team:hitmen:1", 3, 64, 3, 0, 0)));
    }

    @Test
    void legacyTeamSpawnsRemainAssignedByDefault() {
        assertEquals(Set.of("team:hitmen:1"), SpawnAssignments.assignedNames(arena(), "hitmen"));
    }

    @Test
    void oneSpawnCanBeAssignedToMultipleTeams() {
        Arena configured = SpawnAssignments.assign(arena(), "hitmen", "spawn:north", true);
        configured = SpawnAssignments.assign(configured, "survivors", "spawn:north", true);
        assertTrue(SpawnAssignments.assignedNames(configured, "hitmen").contains("spawn:north"));
        assertTrue(SpawnAssignments.assignedNames(configured, "survivors").contains("spawn:north"));
    }

    @Test
    void teamCanUseMultipleNamedSpawnPointsAndRemoveAssignments() {
        Arena configured = SpawnAssignments.assign(arena(), "survivors", "spawn:north", true);
        configured = SpawnAssignments.assign(configured, "survivors", "spawn:south", true);
        assertEquals(Set.of("spawn:north", "spawn:south"), SpawnAssignments.assignedNames(configured, "survivors"));
        configured = SpawnAssignments.assign(configured, "survivors", "spawn:north", false);
        assertEquals(Set.of("spawn:south"), SpawnAssignments.assignedNames(configured, "survivors"));
    }

    @Test
    void explicitEmptyAssignmentOverridesLegacyFallback() {
        Arena configured = SpawnAssignments.assign(arena(), "hitmen", "team:hitmen:1", false);
        assertTrue(SpawnAssignments.assignedNames(configured, "hitmen").isEmpty());
    }
}
