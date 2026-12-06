package chunkgroups;

import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;

import chunkgroups.core.Audit;
import chunkgroups.core.GroupSnapshot;
import chunkgroups.core.GroupStore;
import chunkgroups.execution.minecraft.GroupTicker;
import chunkgroups.execution.minecraft.LevelRegistry;
import chunkgroups.core.QuotaAdmission;
import chunkgroups.core.Quotas;
import chunkgroups.core.Undo;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;


/**
 * 组编辑入口：状态/速度/半径/自动模式/删除，以及对应的配额准入、审计和撤销记录。
 *
 * <p>从 {@link Groups} 门面拆出来，门面只保留查询与生命周期；编辑动作集中在这里，
 * 避免“改一个状态要同时动 quota、audit、undo、ticker”的逻辑散落在静态方法里。
 *
 * <p><b>维度约定（1.1.0 修复）</b>：所有动作都用“组自己所属的维度”去挂/撤票，
 * 不再接受调用方传进来的 level。命令执行者常常站在主世界改下界的组，
 * 用执行者的 level 会把手里的 RUN 票挂到另一个维度去——主世界凭空常加载一片区块，
 * 而真正的组永远收不到票（也永远释放不掉）。
 */
final class GroupEditor {
    private final GroupStore store;
    private final LevelRegistry levels;
    private final GroupTicker ticker;

    /** 撤销动作执行期间不再压栈，避免“撤销的撤销”套娃。 */
    private boolean undoing;

    GroupEditor(GroupStore store, LevelRegistry levels, GroupTicker ticker) {
        this.store = store;
        this.levels = levels;
        this.ticker = ticker;
    }

    /** 组所属维度的 level；未加载时返回 null（动作退化为“只改持久状态”）。 */
    private ServerLevel levelOf(ChunkGroup group) {
        return levels.get(group.dimension);
    }

    /**
     * 不记撤销的 setState：给 {@code /cg selftest}、清理残留组这类“机器动作”用。
     *
     * <p>自测会把状态来回切 4 次（ALWAYS → PAUSED → ALWAYS → NORMAL），如果每次压栈，
     * 玩家的 {@code /cg undo list} 里就会堆一批指向已删除组的无效条目。
     */
    String setStateQuiet(ChunkGroup group, GroupMode state) {
        boolean prev = undoing;
        undoing = true;
        try {
            return setState(group, state);
        } finally {
            undoing = prev;
        }
    }

    private void warnUnloaded(String action, ChunkGroup group) {
        GroupMod.LOG.warn("{} : dimension {} not loaded, {} 只写入配置，待该维度加载后生效",
                group.name, group.dimension, action);
    }

    /** reversible=true 时把“重建整组”压进撤销栈（命令删除走这条）。 */
    void delete(String name, boolean reversible) {
        ChunkGroup group = store.get(name);
        if (reversible && group != null) {
            // 快照里显式包含 color（1.1.0 之前漏了它，撤销后颜色会变回“按名字散列”）
            final GroupSnapshot snap = GroupSnapshot.of(group);
            final String owner = snap.owner();
            // 组会被删除，scope 必须用“原队伍名”，否则玩家撤销时无法判定归属
            Undo.pushTeam("cmd", owner, "删组 " + name, () -> {
                if (Groups.get(name) != null) {
                    throw new IllegalStateException("组名已占用：" + name);
                }
                Groups.requireUnclaimedChunks(snap.dimension(), snap.chunks());
                chunkgroups.core.Teams.Team ownerTeam = chunkgroups.core.Teams.get(owner);
                if (ownerTeam == null) {
                    throw new IllegalStateException("原归属队伍已不存在：" + owner);
                }
                if (snap.state() == GroupMode.ALWAYS && !ownerTeam.isServer()
                        && !Quotas.internalChange()
                        && chunkgroups.core.ServerLoad.overBudget(GroupRuntime.activeServer())) {
                    throw new Undo.RetryLater("服务器 MSPT 超预算，暂不能撤销恢复常加载组");
                }
                String budgetErr = chunkgroups.command.CommandSupport.teamBudget(
                        ownerTeam, snap.chunks().size());
                if (budgetErr != null) {
                    throw new IllegalStateException("撤销超出队伍区块上限：" + budgetErr);
                }
                ChunkGroup back = Groups.create(name, snap.dimension(), owner);
                snap.applyTo(back);
                if (Groups.saveWithResult() != chunkgroups.core.SaveResult.OK) {
                    store.remove(name);
                    Groups.retireIdentity(back);
                    throw new Undo.RetryLater("保存组配置失败，撤销重建已回滚：" + name);
                }
                chunkgroups.ext.ExtRuntime.invalidateOwnerCache(snap.dimension());
                for (ChunkCoordinate c : back.chunks()) {
                    chunkgroups.ext.ExtRuntime.onChunkOwnerChanged(
                            snap.dimension(), ChunkPos.asLong(c.x(), c.z()));
                }
                ServerLevel lvl = levels.get(snap.dimension());
                if (lvl != null) {
                    for (ChunkCoordinate c : back.chunks()) {
                        Groups.apply(lvl, back, new ChunkPos(c.x(), c.z()));
                    }
                    ticker.onGroupGateInputChanged(back);
                }
                QuotaAdmission.recordCommittedExpansion(back);
            });
        }
        store.remove(name);
        if (group == null) {
            return;
        }
        // 整组删除不经过 Groups.removeChunk：这里补一次全量失效。
        // 可撤销删除同样失效——撤销重建的组必须重新采样，不得复活旧 EWMA
        // （样本键不含 owner，旧值会被按新语境重新解释）。
        chunkgroups.ext.ExtRuntime.invalidateOwnerCache(group.dimension);
        chunkgroups.core.CostService.onGroupDeleted(name);
        for (ChunkCoordinate c : group.chunks()) {
            chunkgroups.ext.ExtRuntime.onChunkOwnerChanged(group.dimension,
                    ChunkPos.asLong(c.x(), c.z()));
        }
        Audit.log("delete", "删组 " + name,
                group.chunkCount() + " 区块 owner=" + group.owner);
        ServerLevel level = levelOf(group);
        ticker.onGroupRemoved(group);
        if (level != null) {
            ticker.settleScheduledShift(level, group);
            ticker.releaseAll(level, group);
        }
    }

    String setState(ChunkGroup group, GroupMode state) {
        return setState(group, state, true);
    }

    String setState(ChunkGroup group, GroupMode state, boolean save) {
        if (Groups.hasAccountingFault(group)) {
            return "ACCOUNTING_FAULT_ACTIVE";
        }
        String quotaError = QuotaAdmission.admitState(group, state);
        if (quotaError != null) {
            return quotaError;
        }
        if ((state == GroupMode.UNLOADED || (state == GroupMode.NORMAL && !group.activate))
                && !Groups.settleBeforeMembershipChange(group)) {
            return "计划刻结算未完成，暂不能撤票";
        }
        GroupMode old = group.state;
        long oldDueTick = group.dueTick;
        GroupMode oldDueState = group.dueState;
        if (old != state || oldDueState != null) {
            Audit.log("state", "状态 " + group.name, old + " -> " + state);
            if (!undoing && !Quotas.internalChange()) {
                Undo.pushGroupEdit(group.name,
                        "状态 " + group.name + " " + old + " -> " + state,
                        () -> {
                            restoreMode(group, old, oldDueTick, oldDueState);
                        });
            }
        }
        if (old != state) {
            chunkgroups.ext.ExtRuntime.invalidateGroupSamples(group.dimension, group.chunks());
        }
        group.state = state;
        group.dueTick = -1;
        group.dueState = null;
        ServerLevel level = levelOf(group);
        if (level == null) {
            // 维度没加载：只改持久状态，票由该维度加载后的 startAll()/tickGroup() 负责
            warnUnloaded("setState", group);
        } else {
            ticker.onGroupGateInputChanged(group);
            if (group.isVanilla()) {
                if (state == GroupMode.UNLOADED) {
                    ticker.settleScheduledShift(level, group);
                }
                ticker.releaseAll(level, group);
            } else {
                ticker.beginPrepare(level, group);
            }
        }
        GroupMod.LOG.info("state {} : {} -> {}", group.name, old, state);
        if (save) {
            Groups.save();
        }
        QuotaAdmission.recordCommittedExpansion(group);
        return null;
    }

    private void restoreMode(ChunkGroup group, GroupMode mode, long dueTick, GroupMode dueState) {
        requireExistingGroup(group);
        chunkgroups.core.Teams.Team ownerTeam = chunkgroups.core.Teams.get(group.owner);
        if (mode == GroupMode.ALWAYS && (ownerTeam == null || !ownerTeam.isServer())
                && !Quotas.internalChange()
                && chunkgroups.core.ServerLoad.overBudget(GroupRuntime.activeServer())) {
            throw new Undo.RetryLater("服务器 MSPT 超预算，暂不能撤销恢复常加载状态");
        }
        boolean previous = undoing;
        undoing = true;
        try {
            String error = setState(group, mode, false);
            if (error != null) {
                throw new IllegalStateException(error);
            }
            group.dueTick = dueTick;
            group.dueState = dueState;
            Groups.save();
        } finally {
            undoing = previous;
        }
    }

    void restoreGuardEdit(ChunkGroup group, GroupMode mode, int speed, long dueTick, GroupMode dueState) {
        requireExistingGroup(group);
        String speedError = chunkgroups.core.Teams.validateSpeed(speed);
        if (speedError != null) {
            throw new IllegalStateException(speedError);
        }
        boolean previous = Quotas.internalChange();
        Quotas.setInternal(true);
        try {
            boolean changed = false;
            if (group.state != mode) {
                restoreMode(group, mode, dueTick, dueState);
                changed = true;
            } else if (group.dueTick != dueTick || group.dueState != dueState) {
                group.dueTick = dueTick;
                group.dueState = dueState;
                changed = true;
            }
            if (group.speedPercent != speed) {
                String error = setSpeed(group, speed);
                if (error != null) {
                    throw new IllegalStateException(error);
                }
                changed = true;
            }
            if (changed) {
                Groups.save();
            }
        } finally {
            Quotas.setInternal(previous);
        }
    }

    private void requireExistingGroup(ChunkGroup group) {
        if (store.get(group.name) != group || Groups.hasAccountingFault(group)) {
            throw new IllegalStateException("组已替换或存在待确认故障：" + group.name);
        }
    }

    void setRadius(ChunkGroup group, int chunks) {
        group.nearRadius = Math.max(0, Math.min(32, chunks));
        Groups.save();
    }

    String setSpeed(ChunkGroup group, int percent) {
        if (Groups.hasAccountingFault(group)) {
            return "ACCOUNTING_FAULT_ACTIVE";
        }
        int clamped = Math.max(0, Math.min(Groups.MAX_SPEED, percent));
        String vanillaError = chunkgroups.core.Teams.validateSpeed(clamped);
        if (vanillaError != null) {
            return vanillaError;
        }
        String quotaError = QuotaAdmission.admitSpeed(group, clamped);
        if (quotaError != null) {
            return quotaError;
        }
        if (group.speedPercent != clamped) {
            int prev = group.speedPercent;
            Audit.log("speed", "速度 " + group.name, prev + "% -> " + clamped + "%");
            if (!undoing && !Quotas.internalChange()) {
                Undo.pushGroupEdit(group.name,
                        "速度 " + group.name + " " + prev + "% -> " + clamped + "%",
                        () -> {
                            undoing = true;
                            try {
                                requireExistingGroup(group);
                                String error = setSpeed(group, prev);
                                if (error != null) {
                                    throw new IllegalStateException(error);
                                }
                            } finally {
                                undoing = false;
                            }
                        });
            }
        }
        if (group.speedPercent != clamped) {
            chunkgroups.ext.ExtRuntime.invalidateGroupSamples(group.dimension, group.chunks());
        }
        group.speedPercent = clamped;
        ServerLevel level = levelOf(group);
        if (level == null) {
            warnUnloaded("setSpeed", group);
        } else {
            ticker.onGroupGateInputChanged(group);
            if (group.runtime.active) {
                ticker.beginPrepare(level, group);
            }
        }
        Groups.save();
        QuotaAdmission.recordCommittedExpansion(group);
        return null;
    }

    String setActivate(ChunkGroup group, boolean on) {
        if (Groups.hasAccountingFault(group)) {
            GroupMod.LOG.warn("setActivate rejected for faulted group {}", group.name);
            return "ACCOUNTING_FAULT_ACTIVE";
        }
        if (group.state == GroupMode.NORMAL && !on && !Groups.settleBeforeMembershipChange(group)) {
            return "计划刻未结算，暂不能关闭自动激活";
        }
        if (group.activate != on) {
            chunkgroups.ext.ExtRuntime.invalidateGroupSamples(group.dimension, group.chunks());
        }
        group.activate = on;
        ServerLevel level = levelOf(group);
        if (level == null) {
            warnUnloaded("setActivate", group);
        } else {
            ticker.onGroupGateInputChanged(group);
            if (group.state == GroupMode.NORMAL) {
                if (on) {
                    ticker.beginPrepare(level, group);
                } else {
                    ticker.releaseAll(level, group);
                }
            }
        }
        Groups.save();
        if (group.state == GroupMode.NORMAL && on) {
            QuotaAdmission.recordCommittedExpansion(group);
        }
        return null;
    }
}
