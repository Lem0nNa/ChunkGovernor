package chunkgroups.execution.minecraft;

import chunkgroups.Groups;
import chunkgroups.GroupMod;
import chunkgroups.GroupRuntime;
import chunkgroups.core.AccountingFaultRegistry;
import chunkgroups.core.FaultRecord;
import chunkgroups.core.GroupIdentityRegistry;
import chunkgroups.core.GroupKey;
import chunkgroups.core.GroupRef;
import chunkgroups.core.GroupRuntimeId;
import chunkgroups.core.GroupReloadValidator;
import chunkgroups.core.GroupStore;
import chunkgroups.core.LevelInstanceId;
import chunkgroups.core.QuotaAdmission;
import chunkgroups.core.Teams;
import chunkgroups.f06.AccountingStatus;
import chunkgroups.f06.DimensionStreamFatal;
import chunkgroups.f06.DimensionStreamState;
import chunkgroups.f06.DimensionTickBus;
import chunkgroups.f06.DimensionTickConfirmed;
import chunkgroups.f06.DimensionTickSnapshot;
import chunkgroups.f06.DimensionTimeAxis;
import chunkgroups.f06.FatalReason;
import chunkgroups.f06.GateTickState;
import chunkgroups.f06.SequenceReservation;
import chunkgroups.f06.TickReason;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;
import chunkgroups.logic.GroupPolicy;
import chunkgroups.mixin.LevelChunkTickQueueAccessor;
import chunkgroups.mixin.LevelChunkTicksAccessor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 每 tick 的状态机与调度顺序。
 *
 * <p>顺序与重构前一致：tickGroup → buildGate → turboPass → flushDeferred → 每 20 tick repair。
 * v2.3.1 起 P 只在真实 tickTime 确认时增加；本类只建立下一 tick 的 Gated 快照。
 */
public final class GroupTicker {
    private final GroupStore store;
    private final LevelRegistry levels;
    private final DimStore dims;
    private final TicketService tickets;
    private final GateService gate;
    private final TurboService turbo;
    private final DeferredBlockEvents deferred;
    private final ScheduledShiftService shift;
    private final GroupIdentityRegistry identities;
    private final AccountingFaultRegistry accountingFaults;
    private final DimensionTimeAxis axis = new DimensionTimeAxis();

    private final Map<ServerLevel, DimensionTickSnapshot> snapshots = new IdentityHashMap<>();
    private final Map<ChunkGroup, GateTickState> gateTicks = new IdentityHashMap<>();
    private final Map<ChunkGroup, Integer> scheduledRetryBackoff = new IdentityHashMap<>();
    private final Map<LevelInstanceId, Integer> generations = new HashMap<>();

    private record StartupUnpack(long savedPending, Set<Long> chunks) {
    }

    private final Map<ChunkGroup, StartupUnpack> startupUnpacks = new IdentityHashMap<>();

    private int tickCounter;
    private final PlayerProximity proximity = new PlayerProximity();
    private final DutyPhasePlanner dutyPhases = new DutyPhasePlanner();

    public GroupTicker(GroupStore store, LevelRegistry levels, DimStore dims, TicketService tickets,
                       GateService gate, TurboService turbo, DeferredBlockEvents deferred,
                       ScheduledShiftService shift, GroupIdentityRegistry identities,
                       AccountingFaultRegistry accountingFaults) {
        this.store = store;
        this.levels = levels;
        this.dims = dims;
        this.tickets = tickets;
        this.gate = gate;
        this.turbo = turbo;
        this.deferred = deferred;
        this.shift = shift;
        this.identities = identities;
        this.accountingFaults = accountingFaults;
    }

    public void setTestPos(ChunkPos pos) {
        proximity.setTestPos(pos);
    }

    public void reset() {
        shift.reset();
        nextScheduledSaveRetry = Long.MIN_VALUE;
        tickCounter = 0;
        snapshots.clear();
        gateTicks.clear();
        scheduledRetryBackoff.clear();
        startupUnpacks.clear();
        proximity.setTestPos(null);
        proximity.beginTick();
    }

    /** Track the first unpack of saved tick queues in groups resuming a freeze. */
    public void rememberStartupUnpacks() {
        for (ChunkGroup group : store.all().values()) {
            if (group.state == GroupMode.UNLOADED
                    || (group.speedPercent != 0 && group.state != GroupMode.PAUSED)) {
                continue;
            }
            ServerLevel level = levels.get(group.dimension);
            Set<Long> chunks = new HashSet<>();
            for (var chunk : group.chunks()) {
                var loaded = level == null ? null : level.getChunkSource().getChunkNow(chunk.x(), chunk.z());
                if (loaded == null || ((Object) loaded instanceof LevelChunkTicksAccessor ticks
                        && hasPackedTicks(ticks))) {
                    chunks.add(ChunkPos.asLong(chunk.x(), chunk.z()));
                }
            }
            if (!chunks.isEmpty()) {
                startupUnpacks.put(group, new StartupUnpack(group.runtime.pendingShift, chunks));
            }
        }
    }

    private static boolean hasPackedTicks(LevelChunkTicksAccessor chunk) {
        return ((LevelChunkTickQueueAccessor<?>) (Object) chunk.chunkgroups$blockTicks())
                .chunkgroups$pendingTicks() != null
                || ((LevelChunkTickQueueAccessor<?>) (Object) chunk.chunkgroups$fluidTicks())
                .chunkgroups$pendingTicks() != null;
    }

    public long savedTickUnpackTime(String dimension, long chunkKey, long gameTime) {
        ChunkGroup group = GateService.ownerAt(dimension, chunkKey);
        StartupUnpack startup = startupUnpacks.get(group);
        if (startup == null || !startup.chunks().remove(chunkKey)) {
            return gameTime;
        }
        if (startup.chunks().isEmpty()) {
            startupUnpacks.remove(group);
        }
        if (ShiftRegistry.waiting(dimension, chunkKey)) {
            return gameTime;
        }
        // Vanilla rebases saved delays to unpack time. Exclude the newly accrued frozen
        // time so settlement does not add it again. The pending shift from disk still applies.
        long startupShift = Math.max(0L, group.runtime.pendingShift - startup.savedPending());
        return Math.subtractExact(gameTime, startupShift);
    }

    /** Restore each group after loading its configuration. */
    public void startAll() {
        snapshots.clear();
        gateTicks.clear();
        for (ChunkGroup group : store.all().values()) {
            GroupRuntimeId id = identities.idOf(group);
            boolean faulted = id != null && accountingFaults.contains(id);
            group.runtime.active = false;
            group.runtime.dutyCounter = 0;
            group.runtime.dutyPhase = 0;
            group.runtime.dutyTickNanos = 0;
            // pendingShift 是局部时间连续性的持久检查点；正常重启后必须继续结算，不能清零。
            ServerLevel level = levels.get(group.dimension);
            if (faulted) {
                // fault 组不得重新 beginPrepare；P 由 reload 从旧对象转移而来。
                group.runtime.holding = false;
                if (level != null) {
                    releaseAll(level, group);
                }
                continue;
            }
            if (level == null) {
                GroupMod.LOG.warn("group {} : dimension {} not loaded, skipped",
                        group.name, group.dimension);
                continue;
            }
            if (group.state == GroupMode.ALWAYS) {
                beginPrepare(level, group);
            } else if (group.state == GroupMode.PAUSED) {
                group.runtime.holding = true;
                group.runtime.active = true;
                tickets.ensureRun(level, group);
            } else {
                releaseAll(level, group);
            }
        }
    }

    public void tick(MinecraftServer server) {
        beginTick(server);
        shift.retryDeferred(levels);
        updateGroupStates(server);
        boolean runsNormally = server.tickRateManager().runsNormally();
        if (runsNormally) {
            dutyPhases.plan(store.all().values(), levels, this::isFaulted);
        }
        rebuildGatesAndSettleClocks(server, runsNormally);
        if (nextScheduledSaveRetry != Long.MIN_VALUE && server.getTickCount() >= nextScheduledSaveRetry) {
            saveScheduledState(server.getTickCount());
        }
        if (runsNormally) {
            executeExtraWork(server);
        }
        if (++tickCounter % 20 == 0) {
            repairTickets();
        }
    }

    private void beginTick(MinecraftServer server) {
        chunkgroups.core.Diag.headTicks++;
        chunkgroups.ext.ExtRuntime.beginTick();
        snapshots.clear();
        gateTicks.clear();
        try {
            levels.refresh(server);
        } catch (Throwable t) {
            GroupMod.LOG.error("level refresh failed", t);
        }
        // 每个维度单独登记它的计划刻容器：门控期新排的计划刻要按该维度的组局部化，
        // 多维度之间互不影响（不依赖命令上下文里的全局维度）。
        GateService.bindTicks(server.getAllLevels());
        try {
            chunkgroups.ext.CostMeter.INSTANCE.beginTick();
        } catch (Throwable t) {
            GroupMod.LOG.error("cost meter begin failed", t);
        }
        dims.clearGated();
        GateService.beginFullRebuild();
        proximity.beginTick();
        tickets.retryReleases(server.getAllLevels());
    }

    private void updateGroupStates(MinecraftServer server) {
        for (ChunkGroup group : store.all().values()) {
            if (isFaulted(group)) {
                // fault 组冻结运行态；等待严格 ACK，不能在这里被重新 ensureRun。
                continue;
            }
            ServerLevel level = levels.get(group.dimension);
            if (level == null) {
                continue;
            }
            try {
                tickGroup(server, level, group);
            } catch (Throwable t) {
                GroupMod.LOG.error("tickGroup " + group.name, t);
            }
        }
    }

    private void rebuildGatesAndSettleClocks(MinecraftServer server, boolean runsNormally) {
        for (ServerLevel level : server.getAllLevels()) {
            DimensionTickSnapshot snapshot = new DimensionTickSnapshot(
                    axis.entry(level).levelInstanceId(), level.dimension(),
                    server.getTickCount(), nextGeneration(level));
            snapshots.put(level, snapshot);

            String dimension = Groups.dim(level);
            for (ChunkGroup group : store.all().values()) {
                if (!group.dimension.equals(dimension)) {
                    continue;
                }
                if (isFaulted(group)) {
                    // 已 fault 组不参与门控重算/P 增长；保持原 P，等待人工 ack。
                    continue;
                }
                try {
                    GateTickState state = gateTicks.get(group);
                    if (state == null) {
                        state = new GateTickState(group, group.runtime.dutyCounter);
                        gateTicks.put(group, state);
                        state.decide(gateDecisionAfterSettlement(level, group, state.slotBefore()));
                    }
                    if (runsNormally && !state.dutyCommitted() && state.beginDutyCommit()) {
                        gate.commitDuty(group, state.decision());
                    }
                    if (!state.applied()) {
                        gate.apply(group, state.decision());
                        state.markApplied();
                    }
                    if (state.gated()) {
                        snapshot.put(state);
                    } else {
                        snapshot.remove(group);
                    }
                } catch (Throwable failure) {
                    GroupMod.LOG.error("gate rebuild failed " + group.name, failure);
                }
            }
        }
    }

    /**
     * 真实 {@code ServerLevel.tickTime} 的 setGameTime 成功后调用。
     *
     * <p>只消费一次 sequence；NO_SNAPSHOT / ACCOUNTING_FAILED / CONFIRMED 都推进
     * committed 和 published；FATAL/UNLOADED 直接返回。
     */
    public void onDimensionTimeConfirmed(ServerLevel level) {
        MinecraftServer server = level.getServer();
        if (server == null || GroupRuntime.activeServer() != server) {
            return;
        }
        DimensionStreamState streamState = axis.state(level);
        if (streamState != DimensionStreamState.ACTIVE) {
            return;
        }

        long confirmedGameTime = level.getGameTime();
        int serverTick = server.getTickCount();
        ShiftRegistry.accrueDeferredForConfirmedTime(Groups.dim(level), confirmedGameTime);
        SequenceReservation reservation;
        try {
            reservation = axis.prepareNext(level, confirmedGameTime, serverTick);
        } catch (ArithmeticException overflow) {
            faultStream(level, serverTick, FatalReason.SEQUENCE_OVERFLOW);
            return;
        }

        DimensionTickSnapshot snapshot = snapshots.get(level);
        TickReason reason = snapshotReason(level, snapshot, serverTick);
        if (reason != TickReason.NONE) {
            publishNoSnapshot(level, reservation, reason);
            return;
        }

        List<GateTickState> candidates = new ArrayList<>();
        for (GateTickState state : snapshot.entries()) {
            if (!state.gated()) {
                continue;
            }
            ChunkGroup group = state.group();
            if (store.get(group.name) != group || identities.idOf(group) == null) {
                continue;
            }
            if (isFaulted(group)) {
                continue;
            }
            candidates.add(state);
        }
        if (candidates.isEmpty()) {
            publishConfirmed(level, reservation, snapshot, List.of());
            return;
        }

        Map<ChunkGroup, Long> nextPending = new IdentityHashMap<>();
        List<GateTickState> overflowed = new ArrayList<>();
        for (GateTickState state : candidates) {
            ChunkGroup group = state.group();
            try {
                nextPending.put(group, Math.addExact(group.runtime.pendingShift, 1L));
            } catch (ArithmeticException failure) {
                overflowed.add(state);
            }
        }
        if (!overflowed.isEmpty()) {
            publishAccountingFailed(level, reservation, snapshot, overflowed, nextPending);
            return;
        }

        List<GroupRef> gated = new ArrayList<>();
        for (GateTickState state : candidates) {
            GroupRuntimeId id = identities.idOf(state.group());
            if (id != null) {
                gated.add(GroupRef.of(id, state.group().name));
            }
        }
        DimensionTickConfirmed event = new DimensionTickConfirmed(
                level.dimension(), reservation.levelInstanceId(), confirmedGameTime,
                reservation.nextSequence(), serverTick, gated, faultedRefs(Groups.dim(level)),
                AccountingStatus.CONFIRMED, TickReason.NONE);
        axis.commit(reservation);
        for (Map.Entry<ChunkGroup, Long> entry : nextPending.entrySet()) {
            entry.getKey().runtime.pendingShift = entry.getValue();
        }
        snapshot.markConfirmed();
        DimensionTickBus.publish(event);
        axis.updatePublished(reservation);
    }

    private void publishNoSnapshot(ServerLevel level, SequenceReservation reservation, TickReason reason) {
        DimensionTickConfirmed event = new DimensionTickConfirmed(
                level.dimension(), reservation.levelInstanceId(),
                reservation.confirmedGameTime(), reservation.nextSequence(),
                reservation.serverTick(), List.of(), faultedRefs(Groups.dim(level)),
                AccountingStatus.NO_SNAPSHOT, reason);
        axis.commit(reservation);
        DimensionTickBus.publish(event);
        axis.updatePublished(reservation);
    }

    private void publishConfirmed(ServerLevel level, SequenceReservation reservation,
                                  DimensionTickSnapshot snapshot, List<GroupRef> gated) {
        DimensionTickConfirmed event = new DimensionTickConfirmed(
                level.dimension(), reservation.levelInstanceId(),
                reservation.confirmedGameTime(), reservation.nextSequence(),
                reservation.serverTick(), gated, faultedRefs(Groups.dim(level)),
                AccountingStatus.CONFIRMED, TickReason.NONE);
        axis.commit(reservation);
        snapshot.markConfirmed();
        DimensionTickBus.publish(event);
        axis.updatePublished(reservation);
    }

    private void publishAccountingFailed(ServerLevel level, SequenceReservation reservation,
                                         DimensionTickSnapshot snapshot, List<GateTickState> overflowed,
                                         Map<ChunkGroup, Long> healthyNextPending) {
        for (GateTickState state : overflowed) {
            ChunkGroup group = state.group();
            GroupRuntimeId id = identities.idOf(group);
            if (id == null) {
                continue;
            }
            FaultRecord candidate = new FaultRecord(
                    id, GroupKey.of(group), reservation.nextSequence(),
                    reservation.confirmedGameTime(), reservation.serverTick(),
                    "PENDING_SHIFT_OVERFLOW",
                    GroupReloadValidator.memberKeys(group));
            accountingFaults.recordIfAbsent(candidate);
            onGroupRemoved(group);
            releaseAll(level, group);
        }
        List<GroupRef> gated = new ArrayList<>();
        for (ChunkGroup healthy : healthyNextPending.keySet()) {
            GroupRuntimeId id = identities.idOf(healthy);
            if (id != null) {
                gated.add(GroupRef.of(id, healthy.name));
            }
        }
        DimensionTickConfirmed event = new DimensionTickConfirmed(
                level.dimension(), reservation.levelInstanceId(),
                reservation.confirmedGameTime(), reservation.nextSequence(),
                reservation.serverTick(), gated, faultedRefs(Groups.dim(level)),
                AccountingStatus.ACCOUNTING_FAILED, TickReason.OVERFLOW);
        axis.commit(reservation);
        for (Map.Entry<ChunkGroup, Long> entry : healthyNextPending.entrySet()) {
            entry.getKey().runtime.pendingShift = entry.getValue();
        }
        snapshot.markConfirmed();
        DimensionTickBus.publish(event);
        axis.updatePublished(reservation);
    }

    private void faultStream(ServerLevel level, int serverTick, FatalReason reason) {
        DimensionTimeAxis.StreamEntry entry = axis.entry(level);
        if (!axis.markFatal(level)) {
            return;
        }
        if (!axis.beginFatalPublish(level)) {
            return;
        }
        DimensionStreamFatal event = new DimensionStreamFatal(
                entry.dimension(), entry.levelInstanceId(), entry.lastPublishedSequence(),
                entry.lastPublishedGameTime(), serverTick, reason);
        DimensionTickBus.publishFatal(event);
    }

    private TickReason snapshotReason(ServerLevel level, DimensionTickSnapshot snapshot, int serverTick) {
        LevelInstanceId currentId = axis.entry(level).levelInstanceId();
        int currentGeneration = generations.getOrDefault(currentId, 0);
        return freshness(snapshot, currentId, currentGeneration, serverTick);
    }

    /**
     * 快照新鲜度判定；独立成静态函数，便于不启动服务端就能钉住
     * “同一 server tick 第二次确认不得重复累加 P”的规则。
     */
    static TickReason freshness(DimensionTickSnapshot snapshot, LevelInstanceId currentId,
                                int currentGeneration, int serverTick) {
        if (snapshot == null) {
            return TickReason.NO_SNAPSHOT;
        }
        if (snapshot.confirmed()) {
            return TickReason.STALE_SNAPSHOT;
        }
        if (!snapshot.levelInstanceId().equals(currentId)) {
            return TickReason.STALE_LEVEL;
        }
        if (snapshot.generation() != currentGeneration) {
            return TickReason.STALE_GENERATION;
        }
        if (snapshot.serverTick() != serverTick) {
            return TickReason.STALE_SNAPSHOT;
        }
        return TickReason.NONE;
    }

    private List<GroupRef> faultedRefs(String dimension) {
        List<GroupRef> refs = new ArrayList<>();
        for (ChunkGroup group : store.all().values()) {
            if (!group.dimension.equals(dimension)) {
                continue;
            }
            GroupRuntimeId id = identities.idOf(group);
            if (id != null && accountingFaults.contains(id)) {
                refs.add(GroupRef.of(id, group.name));
            }
        }
        return refs;
    }

    private int nextGeneration(ServerLevel level) {
        LevelInstanceId id = axis.entry(level).levelInstanceId();
        return generations.merge(id, 1, Integer::sum);
    }

    /**
     * 状态变化（setState/setSpeed/activate）统一入口：只预览 + apply，不推进 duty slot。
     */
    public void onGroupGateInputChanged(ChunkGroup group) {
        ServerLevel level = levels.get(group.dimension);
        if (level == null) {
            return;
        }
        if (isFaulted(group)) {
            gateTicks.remove(group);
            gate.clearGroupOwnership(group);
            DimensionTickSnapshot snapshot = snapshots.get(level);
            if (snapshot != null) {
                snapshot.remove(group);
            }
            return;
        }
        GateTickState state = gateTicks.get(group);
        int slotBefore = state != null ? state.slotBefore() : group.runtime.dutyCounter;
        GroupPolicy.GateDecision decision = gateDecisionAfterSettlement(level, group, slotBefore);
        if (state == null) {
            state = new GateTickState(group, slotBefore);
            gateTicks.put(group, state);
        }
        state.decide(decision);
        gate.apply(group, decision);
        DimensionTickSnapshot snapshot = snapshots.get(level);
        if (snapshot != null) {
            if (decision.closed()) {
                snapshot.put(state);
            } else {
                snapshot.remove(group);
            }
        }
    }

    private GroupPolicy.GateDecision gateDecisionAfterSettlement(ServerLevel level, ChunkGroup group, int slot) {
        GroupPolicy.GateDecision desired = gate.evaluate(group, slot);
        boolean requiresReadiness = !group.isVanilla()
                && (group.state != GroupMode.NORMAL || group.runtime.active);
        if (!desired.closed() && requiresReadiness && !tickets.allMembersReady(level, group)) {
            return new GroupPolicy.GateDecision(true, slot);
        }
        if (!desired.closed() && group.runtime.pendingShift > 0) {
            settleScheduledShift(level, group);
            if (group.runtime.pendingShift > 0) {
                return new GroupPolicy.GateDecision(true, slot);
            }
        }
        if (!desired.closed()) {
            startupUnpacks.remove(group);
        }
        return desired;
    }

    /** 删除/替换组时清掉 tick-local 引用和该组自己的 owner/gated。 */
    public boolean hasSnapshotEntry(ChunkGroup group) {
        for (DimensionTickSnapshot snapshot : snapshots.values()) {
            for (GateTickState state : snapshot.entries()) {
                if (state.group() == group) {
                    return true;
                }
            }
        }
        return false;
    }

    public void onGroupRemoved(ChunkGroup group) {
        startupUnpacks.remove(group);
        gateTicks.remove(group);
        scheduledRetryBackoff.remove(group);
        shift.onGroupRemoved(group);
        for (DimensionTickSnapshot snapshot : snapshots.values()) {
            snapshot.remove(group);
        }
        gate.clearGroupOwnership(group);
    }

    public void clearSnapshots() {
        snapshots.clear();
        gateTicks.clear();
    }

    /** 服务器停止/新运行期开始时清空时间轴；reload/startAll 不走这里。 */
    public void clearTimeAxis() {
        axis.clear();
        generations.clear();
    }

    /** 维度实例卸载：只发一次，不消耗普通 sequence，不影响 P。 */
    public void onDimensionLevelUnloaded(ServerLevel level) {
        DimensionTimeAxis.StreamEntry entry = axis.existing(level);
        boolean shouldPublish = entry != null && axis.markUnloaded(level);
        snapshots.remove(level);
        if (entry != null) {
            generations.remove(entry.levelInstanceId());
        }
        // 卸载维度后不再有该维度的 owner 与批次；否则严格 ACK 或重载偏移会读到旧状态。
        String dimension = Groups.dim(level);
        for (ChunkGroup group : store.all().values()) {
            if (group.dimension.equals(dimension)) {
                if (!isFaulted(group) && group.runtime.pendingShift > 0) {
                    shift.deferBatchOnUnload(dimension, group, group.runtime.pendingShift, level.getGameTime());
                    group.runtime.pendingShift = 0;
                }
                onGroupRemoved(group);
                group.runtime.active = false;
                group.runtime.holding = false;
            }
        }
        dims.clearDimension(dimension);
        chunkgroups.ext.ScheduledCostIndex.removeOwner(level.getBlockTicks());
        chunkgroups.ext.ScheduledCostIndex.removeOwner(level.getFluidTicks());
        levels.remove(level);
        if (!shouldPublish) {
            return;
        }
        MinecraftServer server = level.getServer();
        int serverTick = server == null ? -1 : server.getTickCount();
        DimensionTickBus.publishUnloaded(new chunkgroups.f06.F06DimensionLevelUnloaded(
                entry.dimension(), entry.levelInstanceId(), entry.lastPublishedSequence(),
                entry.lastPublishedGameTime(), serverTick,
                chunkgroups.f06.F06DimensionLevelUnloaded.UnloadReason.LEVEL_UNLOADED));
    }

    private boolean isFaulted(ChunkGroup group) {
        GroupRuntimeId id = identities.idOf(group);
        return id != null && accountingFaults.contains(id);
    }

    private void executeExtraWork(MinecraftServer server) {
        List<ChunkGroup> healthy = new ArrayList<>();
        for (ChunkGroup group : store.all().values()) {
            if (!isFaulted(group)) {
                healthy.add(group);
            }
        }
        try {
            deferred.flush();
        } catch (Throwable t) {
            GroupMod.LOG.error("deferred block event flush failed", t);
        }
        turbo.tick(healthy, levels);

        try {
            chunkgroups.core.Quotas.tick(server);
        } catch (Throwable t) {
            GroupMod.LOG.error("quota guard failed", t);
        }
    }

    private void repairTickets() {
        for (ChunkGroup group : store.all().values()) {
            if (isFaulted(group)) {
                continue;
            }
            ServerLevel level = levels.get(group.dimension);
            if (level == null) {
                continue;
            }
            try {
                tickets.repair(level, group);
            } catch (Throwable ignored) {
                // 补偿失败留到下一个 20 tick 周期
            }
        }
    }

    private long nextScheduledSaveRetry = Long.MIN_VALUE;

    public boolean hasUnconfirmedScheduledSave() {
        return nextScheduledSaveRetry != Long.MIN_VALUE;
    }

    private void saveScheduledState(long tick) {
        var result = store.saveWithResult();
        if (result == chunkgroups.core.SaveResult.OK) {
            nextScheduledSaveRetry = Long.MIN_VALUE;
        } else {
            nextScheduledSaveRetry = tick + 200;
            GroupMod.LOG.warn("scheduled state was applied but persistence is unconfirmed: {}", result);
        }
    }

    private void tickGroup(MinecraftServer server, ServerLevel level, ChunkGroup group) {
        if (group.dueTick > 0 && level.getGameTime() >= group.dueTick) {
            GroupMode target = group.dueState;
            if (target == null) {
                group.dueTick = -1;
            } else {
                String error;
                if (target == GroupMode.ALWAYS && !Teams.SERVER_TEAM.equals(group.owner)
                        && chunkgroups.core.ServerLoad.overBudget(server)) {
                    error = "server MSPT over budget";
                } else {
                    try {
                        error = Groups.applyScheduledState(group, target);
                    } catch (RuntimeException failure) {
                        if (group.state == target && group.dueState == null) {
                            GroupMod.LOG.error("scheduled state applied with degraded world changes for " + group.name,
                                    failure);
                            error = null;
                        } else {
                            error = failure.toString();
                        }
                    }
                }
                if (error != null) {
                    int delay = scheduledRetryBackoff.getOrDefault(group, 20);
                    group.dueTick = level.getGameTime() + delay;
                    scheduledRetryBackoff.put(group, Math.min(600, delay * 2));
                    if (delay == 20 || delay >= 600) {
                        GroupMod.LOG.warn("scheduled change delayed ({}t) for {}: {}",
                                delay, group.name, error);
                    }
                } else {
                    scheduledRetryBackoff.remove(group);
                    saveScheduledState(server.getTickCount());
                    GroupMod.LOG.info("scheduled change: {} -> {}", group.name, target);
                }
            }
        }
        boolean nearby = GroupPolicy.needsProximity(group.state, group.activate)
                && proximity.hasNearbyPlayer(server, level, group);
        switch (GroupPolicy.intent(group.state, group.activate, nearby)) {
            case RELEASE_IF_ACTIVE -> {
                if (group.runtime.active) {
                    releaseAll(level, group);
                }
            }
            case RELEASE_IF_HELD -> {
                if (group.runtime.active || group.runtime.holding) {
                    releaseAll(level, group);
                    GroupMod.LOG.info("released {} (no player near)", group.name);
                }
            }
            case KEEP_LOADED -> activateFlow(level, group);
            case FREEZE -> freeze(level, group);
        }
    }

    /** 靠近/常加载：整组保持 31，解除门控。 */
    private void activateFlow(ServerLevel level, ChunkGroup group) {
        // PAUSED 的"靠近解冻"也要过配额：否则玩家走近就能免费带走一个超配额组
        if (group.runtime.holding && Teams.quotaMode == Teams.QuotaMode.ENFORCE) {
            String over = QuotaAdmission.admitState(group, GroupMode.ALWAYS);
            if (over != null) {
                long now = level.getGameTime();
                if (now - group.runtime.lastDeniedTick > 600) {
                    group.runtime.lastDeniedTick = now;
                    group.runtime.lastGuardReason = "靠近但超配额：" + over;
                    chunkgroups.core.Audit.log("quota", "拒绝解冻 " + group.name,
                            over + "（队=" + group.owner + "）");
                }
                return;
            }
        }
        tickets.ensureRun(level, group);
        if (group.runtime.holding || !group.runtime.active) {
            chunkgroups.ext.ExtRuntime.invalidateGroupSamples(group.dimension, group.chunks());
        }
        if (group.runtime.holding) {
            group.runtime.holding = false;
            GroupMod.LOG.info("unfreeze {} -> 31 (running)", group.name);
        }
        group.runtime.active = true;
    }

    private void freeze(ServerLevel level, ChunkGroup group) {
        tickets.ensureRun(level, group);
        group.runtime.active = true;
        if (!group.runtime.holding) {
            chunkgroups.ext.ExtRuntime.invalidateGroupSamples(group.dimension, group.chunks());
            group.runtime.holding = true;
            GroupMod.LOG.info("freeze {} -> 31 + 100% gate (no player near)", group.name);
        }
    }

    /** 兼容旧调用：现在等价于“保证整组 31”。 */
    public void beginPrepare(ServerLevel level, ChunkGroup group) {
        if (group.runtime.holding || !group.runtime.active) {
            chunkgroups.ext.ExtRuntime.invalidateGroupSamples(group.dimension, group.chunks());
        }
        group.runtime.holding = false;
        group.runtime.active = true;
        tickets.ensureRun(level, group);
        GroupMod.LOG.info("prepare {} ({} chunk(s)) -> 31 (gate mode)",
                group.name, group.chunkCount());
    }

    public void releaseAll(ServerLevel level, ChunkGroup group) {
        if (group.runtime.active || group.runtime.holding) {
            chunkgroups.ext.ExtRuntime.invalidateGroupSamples(group.dimension, group.chunks());
        }
        tickets.releaseChunks(level, group);
        group.runtime.active = false;
        group.runtime.holding = false;
    }

    /** 在解除门控或丢弃组运行态之前结清计划刻偏移。 */
    public void settleScheduledShift(ServerLevel level, ChunkGroup group) {
        long pending = group.runtime.pendingShift;
        if (pending <= 0) {
            return;
        }
        // 批次失败时保留 pending，只重试未完成容器；完成才清零。
        try {
            boolean complete = shift.settle(level, group, pending);
            if (complete) {
                group.runtime.pendingShift = 0;
            }
        } catch (RuntimeException failure) {
            GroupMod.LOG.error("scheduled shift failed " + group.name, failure);
        }
    }

    public enum ShiftOutcome {
        EMPTY,
        SHIFTED,
        INCOMPLETE,
        FAILED
    }

    /**
     * ACK 专用 checked 结算：失败时保留 pendingShift，不制造 P=0 假象。
     *
     * <p>先确认所有成员区块已加载；未加载返回 INCOMPLETE。已加载但容器缺失
     * 属于“没有可偏移的计划刻”，按成功处理（返回 SHIFTED）。
     */
    public ShiftOutcome settleScheduledShiftChecked(ServerLevel level, ChunkGroup group) {
        long pending = group.runtime.pendingShift;
        if (pending <= 0) {
            return ShiftOutcome.EMPTY;
        }
        if (level == null) {
            return ShiftOutcome.INCOMPLETE;
        }
        for (chunkgroups.logic.ChunkCoordinate chunk : group.chunks()) {
            if (level.getChunkSource().getChunkNow(chunk.x(), chunk.z()) == null) {
                return ShiftOutcome.INCOMPLETE;
            }
        }
        try {
            if (!shift.settle(level, group, pending)) {
                return ShiftOutcome.INCOMPLETE;
            }
            group.runtime.pendingShift = 0;
            return ShiftOutcome.SHIFTED;
        } catch (RuntimeException failure) {
            GroupMod.LOG.error("scheduled shift failed (checked) " + group.name, failure);
            return ShiftOutcome.FAILED;
        }
    }

    /**
     * 登录救援：某玩家正在这个区块登录。若该区块属于某个组，就让那个组在接下来 10 秒内
     * 强制当作“有人在附近”，下一个 tick 就会 APPLY 到 31，不会触发看门狗。
     */
    public void forceActivateAt(ServerLevel level, ChunkPos pos) {
        String dim = Groups.dim(level);
        for (ChunkGroup group : store.all().values()) {
            if (!group.dimension.equals(dim)) {
                continue;
            }
            if (group.containsChunk(pos.x, pos.z)) {
                if (isFaulted(group) || group.state == GroupMode.UNLOADED) {
                    return;
                }
                group.runtime.forceNearUntil = level.getGameTime() + 200;
                GroupMod.LOG.info("login rescue: activate group {} for chunk {},{}",
                        group.name, pos.x, pos.z);
                return;
            }
        }
    }
}
