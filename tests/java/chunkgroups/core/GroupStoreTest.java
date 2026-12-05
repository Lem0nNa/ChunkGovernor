package chunkgroups.core;

import chunkgroups.execution.minecraft.ShiftRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GroupStoreTest {
    @TempDir
    Path directory;

    @AfterEach
    void clearShiftRegistry() {
        ShiftRegistry.clearAll();
    }

    @Test
    void acceptingInviteMovesNameAndRecomputesSourceQuota() {
        Teams.prepareLoad(null, null).apply();
        try {
            Teams.defaultQuotaMs = 2;
            var source = Teams.create("source", 0);
            var target = Teams.create("target", 0);
            UUID player = UUID.randomUUID();
            assertTrue(Teams.addMember(source.name, player, "player"));
            assertTrue(Teams.addMember(source.name, UUID.randomUUID(), "remaining"));
            assertEquals(4.0, source.quotaMs);
            assertNull(Teams.invite(player, target.name));

            assertSame(target, Teams.accept(player, "player"));
            assertEquals(2.0, source.quotaMs);
            assertFalse(source.members.contains(player));
            assertFalse(source.memberNames.contains("player"));
            assertFalse(source.memberIds.containsKey("player"));
            assertEquals(player, target.memberIds.get("player"));
        } finally {
            Teams.prepareLoad(null, null).apply();
        }
    }

    @Test
    void failedLoadProtectsDiskAndKeepsPreviousGroupsAndTeams() throws IOException {
        Path file = directory.resolve("chunkgroups.json");
        GroupStore store = new GroupStore();
        store.init(file);
        try {
            String valid = """
                    {"version":2,"groups":[{"name":"previous"}],"teams":[{"name":"operators"}]}
                    """;
            Files.writeString(file, valid);
            assertTrue(store.load());
            var previous = store.get("previous");
            var operators = Teams.get("operators");

            String invalid = """
                    {"version":2,"groups":[{"name":"replacement"}],"teams":[{}]}
                    """;
            Files.writeString(file, invalid);
            assertFalse(store.load());
            assertSame(previous, store.get("previous"));
            assertSame(operators, Teams.get("operators"));
            assertEquals(1, store.size());
            store.save();
            assertEquals(invalid, Files.readString(file));

            Files.writeString(file, valid);
            assertTrue(store.load());
            store.create("new", "minecraft:overworld");
            store.save();
            assertTrue(Files.readString(file).contains("\"new\""));
        } finally {
            Teams.prepareLoad(null, null).apply();
        }
    }

    @Test
    void pendingLocalTimeCheckpointRoundTrips() {
        Path file = directory.resolve("chunkgroups.json");
        GroupStore store = new GroupStore();
        store.init(file);
        assertTrue(store.load());
        var group = store.create("paused", "minecraft:overworld");
        group.runtime.pendingShift = 37;
        ShiftRegistry.setProgress("minecraft:overworld", 0L, "paused", 12, 8);
        assertEquals(SaveResult.OK, store.saveWithResult());
        ShiftRegistry.clearAll();

        GroupStore restored = new GroupStore();
        restored.init(file);
        assertTrue(restored.load());
        assertEquals(37, restored.get("paused").runtime.pendingShift);
        assertEquals(new ShiftRegistry.Progress("paused", 12, 8),
                ShiftRegistry.progress("minecraft:overworld", 0L, "paused"));
    }

    @Test
    void newerStoreIsNotOverwrittenAfterStartupFailure() throws IOException {
        Path file = directory.resolve("chunkgroups.json");
        String newer = """
                {"version":999,"groups":[{"name":"keep"}]}
                """;
        Files.writeString(file, newer);
        GroupStore store = new GroupStore();
        store.init(file);
        assertFalse(store.load());
        store.save();
        assertEquals(newer, Files.readString(file));
    }
}
