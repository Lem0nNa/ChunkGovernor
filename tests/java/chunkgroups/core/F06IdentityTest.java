package chunkgroups.core;

import chunkgroups.TestBootstrap;
import chunkgroups.logic.ChunkGroup;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F06 身份/fault 基础类型的纯逻辑测试。
 *
 * <p>不启动服务端，不加载世界；只需要 Minecraft 的 Identifier/ResourceKey 注册表
 * bootstrap。测试目的是钉住 v2.3.2 的四条基础不变量：
 * GroupKey 精确匹配、reload 换对象不换 UUID、显式 retire 后同名新 UUID、
 * fault 记录只保存快照而不持有组对象。
 */
class F06IdentityTest {
    static {
        TestBootstrap.ensure();
    }

    private static ChunkGroup group(String name, String dimension) {
        ChunkGroup group = new ChunkGroup(name);
        group.dimension = dimension;
        return group;
    }

    @Test
    @DisplayName("GroupKey 使用维度 + 精确组名，不做 trim/大小写规范化")
    void groupKeyIsExact() {
        ChunkGroup group = group("spawn", "minecraft:overworld");
        GroupKey key = GroupKey.of(group);

        assertEquals("spawn", key.canonicalName());
        assertEquals("minecraft:overworld", key.dimension().identifier().toString());
        assertEquals(key, GroupKey.of(group("spawn", "minecraft:overworld")));
        assertNotEquals(key, GroupKey.of(group, "spawn "));
        assertNotEquals(key, GroupKey.of(group("spawn", "minecraft:the_nether")));
    }

    @Test
    @DisplayName("reload 替换 ChunkGroup 对象但同 GroupKey 保持 UUID")
    void reloadPreservesRuntimeIdByKey() {
        GroupIdentityRegistry registry = new GroupIdentityRegistry();
        ChunkGroup first = group("spawn", "minecraft:overworld");
        GroupRuntimeId firstId = registry.registerNew(first);
        GroupKey firstKey = registry.requireKey(first);

        ChunkGroup reloaded = group("spawn", "minecraft:overworld");
        Map<String, ChunkGroup> loaded = new HashMap<>();
        loaded.put("spawn", reloaded);

        Map<GroupKey, GroupRuntimeId> ids = registry.bindLoaded(loaded);
        assertEquals(firstId, ids.get(firstKey));
        assertEquals(firstId, registry.requireId(reloaded));
        assertEquals(firstKey, registry.requireKey(reloaded));
        assertNull(registry.idOf(first), "旧对象索引必须清除，避免 reload 后误用旧组");
        assertEquals(1, registry.size());
    }

    @Test
    @DisplayName("显式 retire 后同名新建必须拿到新 UUID")
    void retireThenRecreateGetsNewId() {
        GroupIdentityRegistry registry = new GroupIdentityRegistry();
        ChunkGroup old = group("spawn", "minecraft:overworld");
        GroupRuntimeId oldId = registry.registerNew(old);
        GroupKey key = registry.requireKey(old);

        assertTrue(registry.retire(oldId));
        assertFalse(registry.containsKey(key));
        assertNull(registry.keyForId(oldId));
        assertNull(registry.idOf(old));

        ChunkGroup replacement = group("spawn", "minecraft:overworld");
        GroupRuntimeId newId = registry.registerNew(replacement);
        assertNotEquals(oldId, newId, "删除后同名创建不能被当成旧逻辑组");
    }

    @Test
    @DisplayName("重命名只换 GroupKey，UUID 不变")
    void renameKeepsRuntimeId() {
        GroupIdentityRegistry registry = new GroupIdentityRegistry();
        ChunkGroup group = group("old", "minecraft:overworld");
        GroupRuntimeId id = registry.registerNew(group);
        GroupKey oldKey = registry.requireKey(group);

        group.name = "new";
        GroupKey newKey = GroupKey.of(group);
        registry.rebindKey(group, newKey);

        assertEquals(id, registry.requireId(group));
        assertEquals(newKey, registry.requireKey(group));
        assertNull(registry.idForKey(oldKey));
        assertEquals(id, registry.idForKey(newKey));
        assertEquals(newKey, registry.keyForId(id));
    }

    @Test
    @DisplayName("reload 解析失败时不破坏旧注册表")
    void failedReloadLeavesRegistryUntouched() {
        GroupIdentityRegistry registry = new GroupIdentityRegistry();
        ChunkGroup old = group("spawn", "minecraft:overworld");
        GroupRuntimeId oldId = registry.registerNew(old);

        Map<String, ChunkGroup> bad = new HashMap<>();
        bad.put("bad", group("bad", "not a valid dimension"));

        assertThrows(IllegalArgumentException.class, () -> registry.bindLoaded(bad));
        assertEquals(oldId, registry.requireId(old));
        assertEquals(1, registry.size());
    }

    @Test
    @DisplayName("FaultRecord 防御性复制成员集合并保留首次观测")
    void faultRecordIsImmutableAndFirstWins() {
        GroupRuntimeId id = new GroupRuntimeId(UUID.randomUUID());
        GroupKey key = GroupKey.of(group("spawn", "minecraft:overworld"));
        Set<Long> members = new HashSet<>();
        members.add(1L);
        members.add(2L);

        FaultRecord first = new FaultRecord(id, key, 10L, 100L, 7, "audit failed", members);
        members.add(3L);
        assertEquals(Set.of(1L, 2L), first.affectedChunkKeys(), "构造后外部修改不得影响快照");
        assertThrows(UnsupportedOperationException.class, () -> first.affectedChunkKeys().add(4L));

        AccountingFaultRegistry faults = new AccountingFaultRegistry();
        FaultRecord second = new FaultRecord(id, key, 20L, 200L, 8, "later", Set.of(3L));
        assertEquals(first, faults.recordIfAbsent(first));
        assertEquals(first, faults.recordIfAbsent(second), "同一运行期组的首个 fault 必须获胜");
        assertEquals(first, faults.get(id));
        assertTrue(faults.contains(id));
        assertEquals(Set.of(id), faults.ids());
        assertEquals(first, faults.acknowledge(id));
        assertFalse(faults.contains(id));
    }

    @Test
    @DisplayName("弱身份表按 == 区分对象，不按 equals 合并")
    void weakIdentityRegistryUsesIdentityNotEquals() {
        WeakIdentityRegistry<String, String> registry = new WeakIdentityRegistry<>();
        String first = new String("same");
        String second = new String("same");

        assertEquals("first", registry.getOrCreate(first, () -> "first"));
        assertEquals("second", registry.getOrCreate(second, () -> "second"));
        assertEquals("first", registry.get(first));
        assertEquals(2, registry.size());
        assertEquals("first", registry.remove(first));
        assertNull(registry.get(first));
        assertEquals(1, registry.size());
    }

    @Test
    @DisplayName("GroupRef/LevelInstanceId 只保存 UUID 与显示名")
    void eventIdentityIsStable() {
        GroupRuntimeId id = new GroupRuntimeId(UUID.randomUUID());
        GroupKey key = GroupKey.of(group("spawn", "minecraft:overworld"));
        GroupRef ref = GroupRef.of(id, key);

        assertEquals(id.value(), ref.groupRuntimeId());
        assertEquals("spawn", ref.groupName());
        LevelInstanceId levelId = new LevelInstanceId(UUID.randomUUID());
        assertNotEquals(levelId, new LevelInstanceId(UUID.randomUUID()));
    }
}
