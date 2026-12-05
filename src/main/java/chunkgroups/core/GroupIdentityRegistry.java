package chunkgroups.core;

import chunkgroups.logic.ChunkGroup;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 逻辑组身份注册表：把 {@link GroupKey} 映射到稳定的 {@link GroupRuntimeId}，
 * 同时按 Java 对象身份缓存当前 {@code ChunkGroup} 的归属。
 *
 * <p>这是运行期状态，不写入 {@code chunkgroups.json}。服务器重启后 UUID 全部重新生成。
 * 线程约定：只在服务端主线程使用；{@link IdentityHashMap} 不是并发容器。
 *
 * <p>关键不变量：
 * <ol>
 *   <li>同一个 GroupKey 在 reload 中保持同一个 UUID；</li>
 *   <li>reload 会替换 ChunkGroup 对象，但不会因为对象不同而换 UUID；</li>
 *   <li>显式 retire 后，同名新建必须得到新 UUID；</li>
 *   <li>注册表不把 ChunkGroup 当作值长期保存，只按对象身份建立索引。</li>
 * </ol>
 */
public final class GroupIdentityRegistry {
    private final Map<GroupKey, GroupRuntimeId> byKey = new HashMap<>();
    private final IdentityHashMap<ChunkGroup, GroupRuntimeId> byObject = new IdentityHashMap<>();
    private final IdentityHashMap<ChunkGroup, GroupKey> keyByObject = new IdentityHashMap<>();
    private final Map<GroupRuntimeId, GroupKey> keyById = new HashMap<>();

    /**
     * 首次绑定一个新建组。调用方必须保证该 GroupKey 当前没有被占用；
     * 同名新建在显式 retire 之前应被 GroupStore 拒绝，而不是在这里静默复用旧 UUID。
     */
    public GroupRuntimeId registerNew(ChunkGroup group) {
        Objects.requireNonNull(group, "group");
        if (byObject.containsKey(group)) {
            throw new IllegalArgumentException("group object already registered");
        }
        GroupKey key = GroupKey.of(group);
        if (byKey.containsKey(key)) {
            throw new IllegalArgumentException("group key already registered: " + key);
        }
        GroupRuntimeId id = newGroupRuntimeId();
        byKey.put(key, id);
        keyById.put(id, key);
        attach(group, key, id);
        return id;
    }

    /**
     * reload 专用批量重建：以传入 map 的精确键和当前对象重建对象索引。
     *
     * <p>先完整解析所有入参，再替换内部状态；解析中途抛异常时旧状态保持不变。
     * 同 GroupKey 的旧 UUID 会被保留；旧对象上的索引会被清除，避免旧对象泄漏。
     *
     * @return 新配置下每个 GroupKey 对应的运行期 UUID
     */
    public Map<GroupKey, GroupRuntimeId> bindLoaded(Map<String, ChunkGroup> loaded) {
        Objects.requireNonNull(loaded, "loaded");
        Map<GroupKey, ChunkGroup> incoming = new HashMap<>();
        for (Map.Entry<String, ChunkGroup> entry : loaded.entrySet()) {
            String canonicalName = Objects.requireNonNull(entry.getKey(), "canonicalName");
            ChunkGroup group = Objects.requireNonNull(entry.getValue(), "group");
            GroupKey key = GroupKey.of(group, canonicalName);
            if (incoming.putIfAbsent(key, group) != null) {
                throw new IllegalArgumentException("duplicate group key in reload: " + key);
            }
        }

        Map<GroupKey, GroupRuntimeId> next = new HashMap<>();
        for (GroupKey key : incoming.keySet()) {
            GroupRuntimeId id = byKey.get(key);
            next.put(key, id != null ? id : newGroupRuntimeId());
        }

        // 从这里开始才修改内部状态；上面的解析失败不会破坏旧注册表。
        byKey.clear();
        byKey.putAll(next);
        keyById.clear();
        byObject.clear();
        keyByObject.clear();
        for (Map.Entry<GroupKey, GroupRuntimeId> entry : next.entrySet()) {
            keyById.put(entry.getValue(), entry.getKey());
        }
        for (Map.Entry<GroupKey, ChunkGroup> entry : incoming.entrySet()) {
            attach(entry.getValue(), entry.getKey(), next.get(entry.getKey()));
        }
        return Map.copyOf(next);
    }

    /** 当前对象对应的 UUID；未注册返回 null。 */
    public GroupRuntimeId idOf(ChunkGroup group) {
        return group == null ? null : byObject.get(group);
    }

    /** 当前对象对应的 UUID；未注册直接抛异常，避免调用方把 null 当成正常值。 */
    public GroupRuntimeId requireId(ChunkGroup group) {
        GroupRuntimeId id = idOf(group);
        if (id == null) {
            throw new IllegalStateException("group object has no runtime identity");
        }
        return id;
    }

    /** 当前对象注册时使用的精确 GroupKey；未注册返回 null。 */
    public GroupKey keyOf(ChunkGroup group) {
        return group == null ? null : keyByObject.get(group);
    }

    public GroupKey requireKey(ChunkGroup group) {
        GroupKey key = keyOf(group);
        if (key == null) {
            throw new IllegalStateException("group object has no runtime identity");
        }
        return key;
    }

    /** 按逻辑键查 UUID；未注册返回 null。 */
    public GroupRuntimeId idForKey(GroupKey key) {
        return key == null ? null : byKey.get(key);
    }

    /** 按 UUID 查逻辑键；已 retire 返回 null。 */
    public GroupKey keyForId(GroupRuntimeId id) {
        return id == null ? null : keyById.get(id);
    }

    /**
     * 组重命名后同步键。旧 GroupKey 退役，UUID 保持不变。
     *
     * <p>如果新键已被另一个 UUID 占用，抛异常；调用方必须在改 store 之前先确认。
     */
    public void rebindKey(ChunkGroup group, GroupKey newKey) {
        Objects.requireNonNull(group, "group");
        Objects.requireNonNull(newKey, "newKey");
        GroupRuntimeId id = requireId(group);
        GroupKey oldKey = requireKey(group);
        if (oldKey.equals(newKey)) {
            return;
        }
        GroupRuntimeId occupant = byKey.get(newKey);
        if (occupant != null && !occupant.equals(id)) {
            throw new IllegalArgumentException("group key already registered: " + newKey);
        }
        byKey.remove(oldKey);
        byKey.put(newKey, id);
        keyById.put(id, newKey);
        keyByObject.put(group, newKey);
    }

    /** 显式删除一个运行期身份；该 UUID 之后不会复用。 */
    public boolean retire(GroupRuntimeId id) {
        if (id == null) {
            return false;
        }
        GroupKey key = keyById.remove(id);
        if (key == null) {
            return false;
        }
        byKey.remove(key);
        removeObjectBindings(id);
        return true;
    }

    public boolean retireKey(GroupKey key) {
        GroupRuntimeId id = idForKey(key);
        return id != null && retire(id);
    }

    public boolean containsKey(GroupKey key) {
        return key != null && byKey.containsKey(key);
    }

    public boolean containsId(GroupRuntimeId id) {
        return id != null && keyById.containsKey(id);
    }

    /**
     * 当前活跃逻辑组数量。只统计 GroupKey 表，不统计旧对象残留索引。
     */
    public int size() {
        return byKey.size();
    }

    /** 服务器停止或测试隔离时清空；不会复用任何 UUID。 */
    public void clear() {
        byKey.clear();
        byObject.clear();
        keyByObject.clear();
        keyById.clear();
    }

    private void attach(ChunkGroup group, GroupKey key, GroupRuntimeId id) {
        byObject.put(group, id);
        keyByObject.put(group, key);
    }

    private void removeObjectBindings(GroupRuntimeId id) {
        Iterator<Map.Entry<ChunkGroup, GroupRuntimeId>> iterator = byObject.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<ChunkGroup, GroupRuntimeId> entry = iterator.next();
            if (entry.getValue().equals(id)) {
                keyByObject.remove(entry.getKey());
                iterator.remove();
            }
        }
    }

    private static GroupRuntimeId newGroupRuntimeId() {
        return new GroupRuntimeId(UUID.randomUUID());
    }
}
