package chunkgroups.core;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 运行期账务 fault 表。
 *
 * <p>首个 fault 记录获胜：同一 GroupRuntimeId 已存在时，不再用后续观测覆盖首次
 * sequence/gameTime/members。只有通过全部 ACK 验收后才 remove。
 *
 * <p>这是运行期状态，不写入 {@code chunkgroups.json}；服务器重启后清空。
 * 线程约定：服务端主线程。
 */
public final class AccountingFaultRegistry {
    private final Map<GroupRuntimeId, FaultRecord> faults = new HashMap<>();

    /**
     * 原子地登记首个 fault。
     *
     * @return 当前生效的记录：若已有旧记录则返回旧记录，否则返回 candidate
     */
    public FaultRecord recordIfAbsent(FaultRecord candidate) {
        Objects.requireNonNull(candidate, "candidate");
        FaultRecord existing = faults.putIfAbsent(candidate.groupRuntimeId(), candidate);
        return existing != null ? existing : candidate;
    }

    public FaultRecord get(GroupRuntimeId id) {
        return id == null ? null : faults.get(id);
    }

    public boolean contains(GroupRuntimeId id) {
        return id != null && faults.containsKey(id);
    }

    /** ACK 全部验收通过后移除；返回被移除的记录，未存在返回 null。 */
    public FaultRecord acknowledge(GroupRuntimeId id) {
        return id == null ? null : faults.remove(id);
    }

    /** 当前 fault 组 id 的不可变快照，供阶段 A 排除使用。 */
    public Set<GroupRuntimeId> ids() {
        return Set.copyOf(faults.keySet());
    }

    /** 当前 fault 记录的不可变快照，供审计/展示使用；不暴露可变 map。 */
    public Map<GroupRuntimeId, FaultRecord> snapshot() {
        return Map.copyOf(faults);
    }

    public int size() {
        return faults.size();
    }

    public void clear() {
        faults.clear();
    }
}
