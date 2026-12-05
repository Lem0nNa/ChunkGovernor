package chunkgroups.core;

import chunkgroups.TestBootstrap;
import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;
import chunkgroups.logic.GroupPolicy;
import chunkgroups.logic.Projection;
import chunkgroups.logic.ProjectionContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CostService 的三层（Raw → Effective → Billed）与配额准入的端到端一致性。
 *
 * <p>这些用例不启动服务端：没有 ServerLevel 的维度一律视为"未加载"，
 * 因此凡是需要"已加载"的断言都用显式数字走纯投影（{@code ProjectionTest}）。
 */
class CostServiceF03Test {

    static {
        TestBootstrap.ensure();
    }

    private static ChunkGroup group(String dim, GroupMode state, boolean active, int speed,
                                    int chunks) {
        ChunkGroup g = new ChunkGroup("f03-" + dim + "-" + speed + "-" + chunks);
        g.dimension = dim;
        g.state = state;
        g.speedPercent = speed;
        g.runtime.active = active;
        for (int i = 0; i < chunks; i++) {
            g.addChunk(i, 0);
        }
        return g;
    }

    @Test
    @DisplayName("未加载维度：没有执行就没有成本，也不产生 Infinity")
    void unloadedGroupHasNoCost() {
        ChunkGroup g = group("chunkgroups:not_loaded", GroupMode.ALWAYS, true, 500, 5);
        CostService.CostEstimateDetails d = CostService.details(g);
        assertEquals(0, d.estimate().loadedChunks());
        assertFalse(d.samplesUsable());
        assertEquals(0, d.executionPasses(), 1e-9, "Effective 轮数必须归零");
        assertEquals(0, d.billed().ms(), 1e-9);
        assertFalse(d.billed().capped());
        assertEquals(CostService.DEFAULT_CHUNK_US, d.basePassUs(), 1e-9);
        assertFalse(d.estimate().capped(), "Raw 估算的 capped 恒为 false");
    }

    @Test
    @DisplayName("目标切 ALWAYS：按全组 fallback 估，不因未加载而当成 0")
    void projectToAlwaysUsesFullMembership() {
        ChunkGroup g = group("chunkgroups:not_loaded", GroupMode.NORMAL, false, 100, 5);
        CostService.CostEstimateDetails d = CostService.details(g);
        ProjectionContext ctx = ProjectionContext.stateChange(g, GroupMode.ALWAYS);
        Projection projection = CostService.project(d, ctx);
        assertEquals(5 * CostService.DEFAULT_CHUNK_US, projection.totalUs(), 1e-9);
        assertEquals(5, projection.countedChunks());
        assertEquals(5, projection.fallbackChunks());
        assertEquals(1.25, QuotaAdmission.previewState(g, GroupMode.ALWAYS).ms(), 1e-9);
    }

    @Test
    @DisplayName("NORMAL 无票：目标仍是 LOADED_ONLY，未加载区块不虚构成本")
    void normalKeepsLoadedOnlyTarget() {
        ChunkGroup g = group("chunkgroups:not_loaded", GroupMode.NORMAL, false, 500, 5);
        CostService.CostEstimateDetails d = CostService.details(g);
        assertEquals(0, QuotaAdmission.previewSpeed(g, 500).ms(), 1e-9);
        assertEquals(0, CostService.project(d, ProjectionContext.speedOnly(g, 500)).countedChunks());
        assertEquals(0, QuotaAdmission.previewChunks(g,
                List.of(new ChunkCoordinate(9, 9))).ms(), 1e-9,
                "新增的未加载区块不产生当前成本");
    }

    @Test
    @DisplayName("调试注入值不再被二次折算")
    void injectedCostIsChargedOnce() {
        ChunkGroup g = group("chunkgroups:not_loaded", GroupMode.ALWAYS, true, 200, 2);
        CostService.injectCost(g.name, 1.0);
        try {
            assertEquals(1.0, CostService.estimateMs(g), 1e-9, "1.0ms 注入 = 1.0ms 账单");
            assertEquals(0.5, QuotaAdmission.previewSpeed(g, 100).ms(), 1e-9,
                    "ALWAYS 100% 的份额仍是 1，但轮数减半不作用于注入值（注入是已发生的实测）");
        } finally {
            CostService.injectCost(g.name, null);
        }
    }

    @Test
    @DisplayName("estimate() 与 details() 同源")
    void estimateAndDetailsAgree() {
        ChunkGroup g = group("chunkgroups:not_loaded", GroupMode.NORMAL, true, 200, 3);
        CostService.Estimate viaDetails = CostService.details(g).estimate();
        CostService.Estimate direct = CostService.estimate(g);
        assertEquals(viaDetails, direct);
        assertEquals(CostService.details(g).billed().ms(), CostService.estimateMs(g), 1e-12);
        assertEquals(CostService.details(g).billed().capped(), CostService.estimateCapped(g));
    }

    @Test
    @DisplayName("准入：去重、剔除已有成员，数量必须是真实增量")
    void freshChunksAreDeduplicated() {
        ChunkGroup g = group("chunkgroups:not_loaded", GroupMode.NORMAL, true, 100, 2);
        List<ChunkCoordinate> added = List.of(
                new ChunkCoordinate(0, 0),      // 已在组里
                new ChunkCoordinate(5, 5),
                new ChunkCoordinate(5, 5),      // 重复
                new ChunkCoordinate(6, 5));
        assertEquals(2, QuotaAdmission.freshChunks(g, added).size());
        assertEquals(0, QuotaAdmission.freshChunks(g, List.of()).size());
    }

    @Test
    @DisplayName("类型边界：所有中间结果的构造器都不可公开调用")
    void constructorsAreNotPublic() throws Exception {
        assertPrivateCtor(GroupPolicy.Billing.class);
        assertPrivateCtor(CostService.Billed.class);
        assertPrivateCtor(CostService.CostEstimateDetails.class);
        assertPrivateCtor(Projection.class);
        assertPrivateCtor(ProjectionContext.class);
        assertPrivateCtor(Class.forName("chunkgroups.core.CostService$ChargedEstimate"));
    }

    @Test
    @DisplayName("类型边界：不存在 bill(Estimate)，也不存在 asEstimate")
    void noEscapeHatch() {
        for (Method method : CostService.class.getDeclaredMethods()) {
            if (!method.getName().equals("bill")) {
                continue;
            }
            assertEquals(1, method.getParameterCount(), "bill 只能有一个入参");
            assertFalse(method.getParameterTypes()[0].equals(CostService.Estimate.class),
                    "bill(Estimate) 必须不存在：原始估算未归因");
        }
        assertTrue(java.util.Arrays.stream(Projection.class.getDeclaredMethods())
                .noneMatch(m -> m.getName().equals("asEstimate")));
    }

    private static void assertPrivateCtor(Class<?> type) {
        Constructor<?>[] constructors = type.getDeclaredConstructors();
        assertNotNull(constructors);
        assertTrue(constructors.length > 0, type.getSimpleName() + " 应至少有一个构造器");
        for (Constructor<?> ctor : constructors) {
            assertTrue(Modifier.isPrivate(ctor.getModifiers()),
                    type.getSimpleName() + " 的构造器必须是 private");
        }
    }
}
