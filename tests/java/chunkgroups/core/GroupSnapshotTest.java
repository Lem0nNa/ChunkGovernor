package chunkgroups.core;

import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link GroupSnapshot} 回归测试（对应 1.1.0 的“静默型修复”第 2 处）。
 *
 * <p>背景：{@code /cg del} 是可撤销的（撤销栈里存一个“重建整组”的闭包）。1.0.12 的闭包
 * 逐个捕获属性，漏了 {@code color}，于是撤销之后组回来了、区块回来了、速度和状态都对，
 * 只有颜色退回“按名字散列”。玩家看到的结论是“撤销没完全生效”，但代码里根本没有任何报错。
 *
 * <p>测试策略：不造 {@code ServerLevel}（造不出来，也不该为了测试去 mock 整个服务端），
 * 只验证快照的**完备性**——这是唯一会漏的东西。区块归属/挂票那部分由 {@code ChunkOps}
 * 自己的测试覆盖。
 *
 * <p>1.2.1 追加：{@link #snapshotCoversEveryPersistentField()} 用反射把“完备性”本身变成断言，
 * 而不是靠人记得往 {@code of/applyTo} 里多搬一个字段。
 */
class GroupSnapshotTest {

    static {
        chunkgroups.TestBootstrap.ensure();
    }

    private static ChunkGroup sample() {
        ChunkGroup group = new ChunkGroup("nether-gold");
        group.dimension = "minecraft:the_nether";
        group.owner = "alice";
        group.state = GroupMode.PAUSED;
        group.speedPercent = 250;
        group.randomTicks = 4;
        group.budgetChunks = 7;
        group.activate = true;
        group.nearRadius = 3;
        group.color = "#AABBCC";
        group.dueTick = 12345L;
        group.dueState = GroupMode.ALWAYS;
        group.addChunk(10, -20);
        group.addChunk(11, -20);
        return group;
    }

    @Test
    @DisplayName("快照 → 恢复：全部持久属性逐项一致（含 color / budget / due）")
    void restoresAllPersistentFields() {
        ChunkGroup original = sample();
        GroupSnapshot snap = GroupSnapshot.of(original);

        // 模拟“组已被删、撤销时重建”：新组只有名字，其它全是默认值
        ChunkGroup restored = new ChunkGroup("nether-gold");
        snap.applyTo(restored);

        assertEquals("nether-gold", restored.name);
        assertEquals("minecraft:the_nether", restored.dimension);
        assertEquals("alice", restored.owner);
        assertEquals(GroupMode.PAUSED, restored.state);
        assertEquals(250, restored.speedPercent);
        assertEquals(4, restored.randomTicks);
        assertEquals(7, restored.budgetChunks, "配额上限必须复原，否则撤销后组会变成无上限");
        assertTrue(restored.activate);
        assertEquals(3, restored.nearRadius);
        // 这一行就是 1.0.12 漏掉的那个字段
        assertEquals("#AABBCC", restored.color, "撤销后颜色必须复原，否则玩家会以为撤销没生效");
        assertEquals(12345L, restored.dueTick, "预定的状态切换时刻必须复原");
        assertEquals(GroupMode.ALWAYS, restored.dueState, "预定的状态切换目标必须复原");
        assertEquals(2, restored.chunkCount());
        assertTrue(restored.containsChunk(10, -20));
        assertTrue(restored.containsChunk(11, -20));
    }

    @Test
    @DisplayName("快照是拷贝：原组后续变更不影响已存快照")
    void snapshotIsDetached() {
        ChunkGroup original = sample();
        GroupSnapshot snap = GroupSnapshot.of(original);

        original.color = "#000000";
        original.addChunk(99, 99);
        original.speedPercent = 500;
        original.budgetChunks = 0;

        ChunkGroup restored = new ChunkGroup("nether-gold");
        snap.applyTo(restored);
        assertEquals(2, restored.chunkCount(), "快照必须持有区块拷贝，不能指向原组内部列表");
        assertEquals("#AABBCC", restored.color);
        assertEquals(250, restored.speedPercent);
        assertEquals(7, restored.budgetChunks);
    }

    @Test
    @DisplayName("默认组：color / due 为 null / -1 时快照也保持原值")
    void nullColorStaysNull() {
        ChunkGroup original = new ChunkGroup("plain");
        GroupSnapshot snap = GroupSnapshot.of(original);
        assertEquals("minecraft:overworld", snap.dimension());
        assertEquals("server", snap.owner());
        assertEquals(100, snap.speedPercent());
        assertEquals(-1, snap.randomTicks());
        assertEquals(-1L, snap.dueTick());
        assertNull(snap.dueState());
        assertNull(original.color);

        ChunkGroup restored = new ChunkGroup("plain");
        restored.color = "#FFFFFF";
        restored.dueState = GroupMode.PAUSED;
        snap.applyTo(restored);
        assertNull(restored.color, "null 颜色不能被写成别的值（客户端要按名字散列）");
        assertNull(restored.dueState, "null 预定状态不能被写成别的值");
    }

    /**
     * 结构性断言：{@code ChunkGroup} 里每一个“会被写盘”的字段都必须出现在快照里。
     *
     * <p>筛选口径与 {@code GroupStore} 的持久化口径对齐：
     * <ul>
     *   <li>跳过 {@code static}（类级常量，不属于某个组）；</li>
     *   <li>跳过 {@code transient}（运行时字段，由 ticker 每 tick 重算）；</li>
     *   <li>跳过 {@code final}（区块集合由 {@code chunks} 分量单独处理，且不可重新赋值）。</li>
     * </ul>
     * 剩下的就是“删了还能不能原样回来”的全部答案。任何一个没进快照，这条测试就红——
     * 包括以后新增的字段，不需要人记得改测试。
     */
    @Test
    @DisplayName("结构锁：Group 的每个持久字段都必须是 GroupSnapshot 的分量")
    void snapshotCoversEveryPersistentField() {
        Set<String> components = new LinkedHashSet<>();
        for (RecordComponent rc : GroupSnapshot.class.getRecordComponents()) {
            components.add(rc.getName());
        }

        Set<String> missing = new LinkedHashSet<>();
        for (Field f : ChunkGroup.class.getDeclaredFields()) {
            int mods = f.getModifiers();
            if (Modifier.isStatic(mods) || Modifier.isTransient(mods) || Modifier.isFinal(mods)) {
                continue;
            }
            if (!components.contains(f.getName())) {
                missing.add(f.getName());
            }
        }
        assertTrue(missing.isEmpty(),
                "Group 的持久字段没进 GroupSnapshot，删组撤销会静默丢值：" + missing);
    }

    @Test
    @DisplayName("结构锁：快照的每个分量都能在 Group 里找到同名字段（防拼错）")
    void everyComponentMapsToAField() {
        Set<String> fieldNames = new LinkedHashSet<>();
        for (Field f : ChunkGroup.class.getDeclaredFields()) {
            fieldNames.add(f.getName());
        }
        for (RecordComponent rc : GroupSnapshot.class.getRecordComponents()) {
            assertTrue(fieldNames.contains(rc.getName()),
                    "快照分量 " + rc.getName() + " 在 ChunkGroup 里没有同名字段，可能是拼错了");
        }
    }
}
