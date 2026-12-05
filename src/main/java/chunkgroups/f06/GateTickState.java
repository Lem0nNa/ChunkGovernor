package chunkgroups.f06;

import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupPolicy;

import java.util.Objects;

/**
 * 单个组在一次维度 tick 快照中的 duty 状态。
 *
 * <p>slotBefore 在快照建立时固定；decision 只由 evaluate 产生；dutyCommitted
 * 保证同一 server tick 最多写一次 dutyCounter。确认后的状态变化必须换新代快照。
 */
public final class GateTickState {
    private final ChunkGroup group;
    private final int slotBefore;
    private GroupPolicy.GateDecision decision;
    private boolean dutyCommitted;
    private boolean applied;

    public GateTickState(ChunkGroup group, int slotBefore) {
        this.group = Objects.requireNonNull(group, "group");
        this.slotBefore = slotBefore;
    }

    public ChunkGroup group() {
        return group;
    }

    public int slotBefore() {
        return slotBefore;
    }

    public GroupPolicy.GateDecision decision() {
        return decision;
    }

    public boolean gated() {
        return decision != null && decision.closed();
    }

    public void decide(GroupPolicy.GateDecision decision) {
        this.decision = Objects.requireNonNull(decision, "decision");
    }

    /** 返回 true 表示本次调用取得 duty 提交权；重复调用返回 false。 */
    public boolean beginDutyCommit() {
        if (dutyCommitted) {
            return false;
        }
        dutyCommitted = true;
        return true;
    }

    public boolean dutyCommitted() {
        return dutyCommitted;
    }

    public boolean applied() {
        return applied;
    }

    public void markApplied() {
        applied = true;
    }
}
