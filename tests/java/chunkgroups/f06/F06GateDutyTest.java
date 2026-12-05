package chunkgroups.f06;

import chunkgroups.TestBootstrap;
import chunkgroups.execution.minecraft.DimStore;
import chunkgroups.execution.minecraft.GateService;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;
import chunkgroups.logic.GroupPolicy;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GateService 的纯逻辑测试：评估不写 duty、apply 幂等、单组清理不误删别组。
 */
class F06GateDutyTest {
    static {
        TestBootstrap.ensure();
    }

    private static ChunkGroup group(String name, int x, int z) {
        ChunkGroup group = new ChunkGroup(name);
        group.dimension = "minecraft:overworld";
        group.state = GroupMode.NORMAL;
        group.speedPercent = 50;
        group.addChunk(x, z);
        return group;
    }

    @Test
    @DisplayName("evaluate 只返回 decision，不推进 dutyCounter")
    void evaluateDoesNotMutateDuty() {
        DimStore dims = new DimStore();
        GateService service = new GateService(dims);
        ChunkGroup group = group("a", 0, 0);
        group.runtime.dutyCounter = 7;

        GroupPolicy.GateDecision decision = service.evaluate(group, 7);

        assertEquals(7, group.runtime.dutyCounter, "评估阶段不能写回");
        assertEquals(group.runtime.dutyCounter, 7);
        assertTrue(decision.nextSlot() >= 0);
    }

    @Test
    @DisplayName("commitDuty 是唯一 duty 写入口，apply 不重复推进")
    void commitDutyIsOnlyWriterAndApplyIsIdempotent() {
        DimStore dims = new DimStore();
        GateService service = new GateService(dims);
        ChunkGroup group = group("a", 0, 0);
        group.runtime.holding = true;
        group.runtime.dutyCounter = 4;

        GroupPolicy.GateDecision decision = service.evaluate(group, 4);
        assertEquals(4, group.runtime.dutyCounter);
        assertTrue(decision.closed());

        service.commitDuty(group, decision);
        assertEquals(4, group.runtime.dutyCounter, "holding 的 nextSlot 不推进");
        service.apply(group, decision);
        service.apply(group, decision);

        assertTrue(dims.gated(group.dimension).contains(ChunkPos.asLong(0, 0)));
        assertEquals(group, GateService.ownerAt(group.dimension, ChunkPos.asLong(0, 0)));
        assertEquals(1, dims.gated(group.dimension).size(), "重复 apply 不能重复计数");
    }

    @Test
    @DisplayName("单组清理只删除自己的 owner，不影响同格的其他组")
    void clearGroupOwnershipIsLocal() {
        DimStore dims = new DimStore();
        GateService service = new GateService(dims);
        ChunkGroup first = group("a", 0, 0);
        ChunkGroup second = group("b", 0, 0);
        first.runtime.holding = true;
        second.runtime.holding = true;

        GroupPolicy.GateDecision closed = new GroupPolicy.GateDecision(true, 0);
        service.apply(first, closed);
        service.apply(second, closed);
        long packed = ChunkPos.asLong(0, 0);
        assertEquals(second, GateService.ownerAt(first.dimension, packed));

        service.clearGroupOwnership(first);
        assertEquals(second, GateService.ownerAt(first.dimension, packed),
                "清理 A 不能误删 B 的 owner");
        assertTrue(dims.gated(first.dimension).contains(packed),
                "只要 B 还在，gated 集合就必须保留该格");

        service.clearGroupOwnership(second);
        assertNull(GateService.ownerAt(first.dimension, packed));
        assertFalse(dims.gated(first.dimension).contains(packed));
    }

    @Test
    @DisplayName("全量重建清一次全局索引，随后各组 apply 可重建")
    void beginFullRebuildClearsOnceAndApplyCanRebuild() {
        DimStore dims = new DimStore();
        GateService service = new GateService(dims);
        ChunkGroup group = group("a", 0, 0);
        group.runtime.holding = true;

        service.apply(group, new GroupPolicy.GateDecision(true, 0));
        assertTrue(GateService.ownedChunkCount(group) > 0);
        GateService.beginFullRebuild();
        assertEquals(0, GateService.ownedChunkCount(group));
        assertEquals(0, GateService.ownedChunkCount(group("empty", 1, 1)));

        service.apply(group, new GroupPolicy.GateDecision(true, 0));
        assertEquals(1, GateService.ownedChunkCount(group));
    }
}
