package chunkgroups.execution.minecraft;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ShiftRegistryPersistenceTest {
    static {
        chunkgroups.TestBootstrap.ensure();
    }

    @AfterEach
    void clear() {
        ShiftRegistry.clearAll();
        GateService.clearOwners();
    }

    @Test
    void deferredDebtAccruesOnlyWhenItsGroupIsNotAlsoGated() {
        String dimension = "minecraft:overworld";
        long chunk = net.minecraft.world.level.ChunkPos.asLong(4, 5);
        var dims = new DimStore();
        var gate = new GateService(dims);
        var group = new chunkgroups.logic.ChunkGroup("gated-group");
        group.dimension = dimension;
        group.addChunk(4, 5);
        gate.apply(group, new chunkgroups.logic.GroupPolicy.GateDecision(true, 0));
        ShiftRegistry.defer(dimension, chunk, 10, 10, 100L);

        ShiftRegistry.accrueDeferredForConfirmedTime(dimension, 101L);
        assertEquals(10, ShiftRegistry.deferredRemaining(dimension, chunk, false),
                "整组门控期间已经由 pendingShift 计时，不能在 deferred 中重复累计");

        gate.apply(group, new chunkgroups.logic.GroupPolicy.GateDecision(false, 0));
        ShiftRegistry.accrueDeferredForConfirmedTime(dimension, 102L);
        assertEquals(11, ShiftRegistry.deferredRemaining(dimension, chunk, false),
                "组已打开但区块仍 waiting 时，应累计该区块额外冻结的一 tick");
    }

    @Test
    void deferredDebtAndPartialContainerProgressRoundTrip() {
        String dimension = "minecraft:overworld";
        long chunk = 0x0000000100000002L;
        ShiftRegistry.defer(dimension, chunk, 12, 7, 900L);
        ShiftRegistry.setProgress(dimension, chunk, "factory", 5, 9);

        var deferred = ShiftRegistry.saveDeferred();
        var progress = ShiftRegistry.saveProgress();
        ShiftRegistry.clearAll();

        ShiftRegistry.loadDeferred(deferred);
        ShiftRegistry.loadProgress(progress);

        assertEquals(12, ShiftRegistry.deferredRemaining(dimension, chunk, false));
        assertEquals(7, ShiftRegistry.deferredRemaining(dimension, chunk, true));
        ShiftRegistry.Debt debt = ShiftRegistry.deferred().get(dimension).get(chunk);
        assertNotNull(debt);
        assertEquals(900L, debt.lastAccountedGameTime());
        assertEquals(new ShiftRegistry.Progress("factory", 5, 9),
                ShiftRegistry.progress(dimension, chunk, "factory"));
    }
}
