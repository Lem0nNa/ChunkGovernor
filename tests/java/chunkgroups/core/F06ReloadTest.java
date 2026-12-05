package chunkgroups.core;

import chunkgroups.TestBootstrap;
import chunkgroups.logic.ChunkCoordinates;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T43/T47 的批次 2 测试：GroupStore 两阶段解析不改旧状态，fault 组 reload 预检
 * 在成员、状态、缺失或身份不一致时整次拒绝。
 */
class F06ReloadTest {
    static {
        TestBootstrap.ensure();
    }

    @TempDir
    Path directory;

    private static ChunkGroup group(String name, String dim) {
        ChunkGroup group = new ChunkGroup(name);
        group.dimension = dim;
        return group;
    }

    private static Set<Long> keys(int... xz) {
        Set<Long> keys = new HashSet<>();
        for (int i = 0; i < xz.length; i += 2) {
            keys.add(ChunkCoordinates.pack(xz[i], xz[i + 1]));
        }
        return Set.copyOf(keys);
    }

    @Test
    @DisplayName("parseOnly 不替换 store；applyParsed 才替换")
    void parseOnlyIsSideEffectFree() throws Exception {
        Path file = directory.resolve("chunkgroups.json");
        GroupStore store = new GroupStore();
        store.init(file);
        Files.writeString(file, """
                {"version":2,"groups":[{"name":"old","dimension":"minecraft:overworld"}],"teams":[]}
                """);
        assertTrue(store.load());
        ChunkGroup old = store.get("old");
        assertSame(old, store.get("old"));

        Files.writeString(file, """
                {"version":2,"groups":[{"name":"new","dimension":"minecraft:overworld"}],"teams":[]}
                """);
        GroupStore.LoadPlan plan = store.parseOnly();
        assertSame(old, store.get("old"), "parseOnly 不得提前替换对象");
        assertEquals(1, plan.groups().size());

        assertTrue(store.applyParsed(plan));
        assertSame(plan.groups().get("new"), store.get("new"));
        assertEquals(1, store.size());
    }

    @Test
    @DisplayName("parseOnly 解析失败时旧 store 与旧对象保持不变")
    void failedParseKeepsPreviousStore() throws Exception {
        Path file = directory.resolve("chunkgroups.json");
        GroupStore store = new GroupStore();
        store.init(file);
        Files.writeString(file, """
                {"version":2,"groups":[{"name":"old","dimension":"minecraft:overworld"}],"teams":[]}
                """);
        assertTrue(store.load());
        ChunkGroup old = store.get("old");

        Files.writeString(file, """
                {"version":2,"groups":[{"name":"bad","dimension":"minecraft:overworld"}],"teams":[{}]}
                """);
        assertThrows(Exception.class, store::parseOnly);
        assertSame(old, store.get("old"));
        assertEquals(1, store.size());
    }

    @Test
    @DisplayName("fault 组成员未变、状态 UNLOADED、同身份时允许 reload")
    void faultedGroupUnchangedIsAccepted() {
        GroupIdentityRegistry identities = new GroupIdentityRegistry();
        AccountingFaultRegistry faults = new AccountingFaultRegistry();
        ChunkGroup current = group("spawn", "minecraft:overworld");
        current.state = GroupMode.UNLOADED;
        current.addChunk(0, 0);
        current.addChunk(1, 0);
        GroupRuntimeId id = identities.registerNew(current);

        GroupKey key = identities.requireKey(current);
        FaultRecord fault = new FaultRecord(id, key, 10L, 100L, 5, "OVERFLOW", keys(0, 0, 1, 0));
        faults.recordIfAbsent(fault);

        ChunkGroup incoming = group("spawn", "minecraft:overworld");
        incoming.state = GroupMode.UNLOADED;
        incoming.addChunk(0, 0);
        incoming.addChunk(1, 0);
        Map<String, ChunkGroup> currentMap = new HashMap<>();
        currentMap.put("spawn", current);
        Map<String, ChunkGroup> incomingMap = new HashMap<>();
        incomingMap.put("spawn", incoming);

        assertTrue(GroupReloadValidator.validate(
                currentMap, incomingMap, identities, faults).accepted());

        identities.bindLoaded(incomingMap);
        assertEquals(id, identities.idOf(incoming),
                "bindLoaded 后同一 GroupKey 必须仍是同一 UUID");
    }

    @Test
    @DisplayName("fault 组成员的 reload 变化必须整次拒绝")
    void faultedGroupMembershipChangedIsRejected() {
        GroupIdentityRegistry identities = new GroupIdentityRegistry();
        AccountingFaultRegistry faults = new AccountingFaultRegistry();
        ChunkGroup current = group("spawn", "minecraft:overworld");
        current.state = GroupMode.UNLOADED;
        current.addChunk(0, 0);
        GroupRuntimeId id = identities.registerNew(current);
        FaultRecord fault = new FaultRecord(id, identities.requireKey(current),
                10L, 100L, 5, "OVERFLOW", keys(0, 0));
        faults.recordIfAbsent(fault);

        ChunkGroup incoming = group("spawn", "minecraft:overworld");
        incoming.state = GroupMode.UNLOADED;
        incoming.addChunk(0, 0);
        incoming.addChunk(1, 0);

        Map<String, ChunkGroup> currentMap = Map.of("spawn", current);
        Map<String, ChunkGroup> incomingMap = Map.of("spawn", incoming);
        GroupReloadValidator.Validation validation = GroupReloadValidator.validate(
                currentMap, incomingMap, identities, faults);
        assertFalse(validation.accepted());
        assertEquals(GroupReloadValidator.Rejection.GROUP_MEMBERSHIP_CHANGED, validation.rejection());
    }

    @Test
    @DisplayName("fault 组缺失或状态改回 NORMAL 都必须拒绝")
    void faultedGroupMissingOrStateChangedIsRejected() {
        GroupIdentityRegistry identities = new GroupIdentityRegistry();
        AccountingFaultRegistry faults = new AccountingFaultRegistry();
        ChunkGroup current = group("spawn", "minecraft:overworld");
        current.state = GroupMode.UNLOADED;
        current.addChunk(0, 0);
        GroupRuntimeId id = identities.registerNew(current);
        FaultRecord fault = new FaultRecord(id, identities.requireKey(current),
                10L, 100L, 5, "OVERFLOW", keys(0, 0));
        faults.recordIfAbsent(fault);

        Map<String, ChunkGroup> currentMap = Map.of("spawn", current);
        GroupReloadValidator.Validation missing = GroupReloadValidator.validate(
                currentMap, Map.of(), identities, faults);
        assertEquals(GroupReloadValidator.Rejection.FAULTED_GROUP_MISSING, missing.rejection());

        ChunkGroup incoming = group("spawn", "minecraft:overworld");
        incoming.state = GroupMode.NORMAL;
        incoming.addChunk(0, 0);
        GroupReloadValidator.Validation state = GroupReloadValidator.validate(
                currentMap, Map.of("spawn", incoming), identities, faults);
        assertEquals(GroupReloadValidator.Rejection.FAULTED_GROUP_STATE_CHANGED, state.rejection());
    }
}
