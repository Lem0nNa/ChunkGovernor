package chunkgroups.core;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class UndoPermissionTest {
    @AfterEach
    void reset() {
        Undo.clear();
        Teams.prepareLoad(null, null).apply();
    }

    @Test
    void samePolicyAppliesToListingAndBothSelectionModes() {
        Teams.ensure("repair");
        Teams.addMember("repair", UUID.randomUUID(), "member");
        Undo.pushTeam("cmd", "repair", "team-edit", () -> {});
        Undo.pushGuard("g", "guard-edit", () -> {});
        Undo.push("member", "own-edit", () -> {});

        assertEquals(List.of("own-edit", "team-edit"), Undo.entries("member", false).stream()
                .map(Undo.Entry::description).toList());
        assertEquals("own-edit", Undo.pop("member", false).description());
        assertEquals("team-edit", Undo.popNth("member", false, 1).description());
        assertNull(Undo.pop("outsider", false));
        assertEquals("guard-edit", Undo.pop("operator", true).description());
    }
}
