package chunkgroups.core;

import java.util.Objects;
import java.util.Set;

/**
 * 一次已冻结的账务 fault。
 *
 * <p>记录只保存稳定身份和冻结时的标量/成员快照，绝不持有 {@code ChunkGroup}
 * 或 {@code ServerLevel}。这样 reload 换掉组对象、维度实例卸载后，
 * 故障范围仍可审计，也不会把旧世界对象拖住。
 *
 * <p>{@code affectedChunkKeys} 必须是 fault 发生当时该组完整成员集合的快照
 * （{@code ChunkPos.asLong} 的 key），不是某个索引/已加载子集。
 *
 * @param groupRuntimeId 逻辑组运行期身份
 * @param groupKey 维度 + 精确组名
 * @param firstSequence 首次发现 fault 的维度确认序号
 * @param firstGameTime 首次发现 fault 时的维度 gameTime
 * @param firstServerTick 首次发现 fault 时的服务端 tick 计数
 * @param reason 稳定、可审计的原因文本
 * @param affectedChunkKeys 冻结时的完整成员区块 key 集合
 */
public record FaultRecord(
        GroupRuntimeId groupRuntimeId,
        GroupKey groupKey,
        long firstSequence,
        long firstGameTime,
        int firstServerTick,
        String reason,
        Set<Long> affectedChunkKeys) {

    public FaultRecord {
        Objects.requireNonNull(groupRuntimeId, "groupRuntimeId");
        Objects.requireNonNull(groupKey, "groupKey");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(affectedChunkKeys, "affectedChunkKeys");
        affectedChunkKeys = Set.copyOf(affectedChunkKeys);
    }
}
