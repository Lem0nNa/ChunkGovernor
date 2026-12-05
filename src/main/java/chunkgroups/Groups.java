package chunkgroups;

import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;
import chunkgroups.logic.GroupPolicy;

import chunkgroups.execution.minecraft.DeferredBlockEvents;
import chunkgroups.execution.minecraft.DimStore;
import chunkgroups.execution.minecraft.GateService;
import chunkgroups.execution.minecraft.GroupReport;
import chunkgroups.core.GroupStore;
import chunkgroups.execution.minecraft.GroupTicker;
import chunkgroups.execution.minecraft.FaultAckService;
import chunkgroups.execution.minecraft.LevelRegistry;
import chunkgroups.execution.minecraft.ScheduledShiftService;
import chunkgroups.execution.minecraft.TicketService;
import chunkgroups.execution.minecraft.TurboService;
import chunkgroups.core.AccountingFaultRegistry;
import chunkgroups.core.FaultRecord;
import chunkgroups.core.GroupIdentityRegistry;
import chunkgroups.core.GroupKey;
import chunkgroups.core.GroupReloadValidator;
import chunkgroups.core.GroupRuntimeId;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.storage.LevelResource;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 对外门面：常量、组模型、查询 API 与生命周期入口。
 *
 * <p>重构后具体实现分散到 {@code chunkgroups.core}：
 * <ul>
 *   <li>{@link GroupStore}：注册表 + JSON 持久化</li>
 *   <li>{@link LevelRegistry}：维度 ↔ ServerLevel、传播器归属</li>
 *   <li>{@link DimStore}：每维度的 held/running/gated 集合</li>
 *   <li>{@link TicketService}：RUN 票、等级收敛</li>
 *   <li>{@link GroupTicker}：每 tick 状态机</li>
 *   <li>{@link GroupEditor}：状态/速度/半径/删除与撤销</li>
 *   <li>{@link GateService}：占空比门控</li>
 *   <li>{@link TurboService}：speed &gt; 100 的多次 tick</li>
 *   <li>{@link DeferredBlockEvents}：门控期间的方块事件暂存</li>
 *   <li>{@link GroupReport}：/cg status、/cg probe 的文本</li>
 * </ul>
 *
 * <p><b>行为契约</b>：所有命令输出、状态迁移、日志文案、JSON 字段与重构前一致。
 */
public final class Groups {
    /** speed 上限：100 以上走“多次 tick 通票”的加速模式。 */
    public static final int MAX_SPEED = GroupPolicy.MAX_SPEED_PERCENT;
    /** 33 = 加载但不 tick（FULL）；31 = 实体/方块全跑。 */
    public static final int LEVEL_RUN = 31;

    static final GroupStore STORE = new GroupStore();
    static final LevelRegistry LEVELS = new LevelRegistry();
    static final DimStore DIMS = new DimStore();
    static final TicketService TICKETS = new TicketService(STORE, LEVELS, DIMS);
    static final GateService GATE = new GateService(DIMS);
    static final TurboService TURBO = new TurboService();
    static final DeferredBlockEvents DEFERRED = new DeferredBlockEvents(LEVELS, DIMS);
    static final ScheduledShiftService SHIFT = new ScheduledShiftService();
    static final GroupIdentityRegistry IDENTITIES = new GroupIdentityRegistry();
    static final AccountingFaultRegistry ACCOUNTING_FAULTS = new AccountingFaultRegistry();
    static final GroupTicker TICKER =
            new GroupTicker(STORE, LEVELS, DIMS, TICKETS, GATE, TURBO, DEFERRED, SHIFT,
                    IDENTITIES, ACCOUNTING_FAULTS);
    static final FaultAckService FAULT_ACK =
            new FaultAckService(STORE, LEVELS, TICKER, IDENTITIES, ACCOUNTING_FAULTS);
    static final GroupReport REPORT = new GroupReport(DIMS, TICKETS);
    static final GroupEditor EDITOR = new GroupEditor(STORE, LEVELS, TICKER);

    private Groups() {
    }

    // ------------------------------------------------------------------ 查询

    public static Map<String, ChunkGroup> all() {
        return STORE.all();
    }

    public static ChunkGroup get(String name) {
        return STORE.get(name);
    }

    public static String dim(ServerLevel level) {
        return LEVELS.id(level);
    }

    /** 该组当前的稳定运行期身份；未注册返回 null（启动早期/测试隔离）。 */
    public static GroupRuntimeId runtimeIdOf(ChunkGroup group) {
        return IDENTITIES.idOf(group);
    }

    /** 该组当前生效的账务 fault；没有返回 null。 */
    public static FaultRecord accountingFault(ChunkGroup group) {
        return ACCOUNTING_FAULTS.get(IDENTITIES.idOf(group));
    }

    public static boolean hasAccountingFault(ChunkGroup group) {
        return accountingFault(group) != null;
    }

    /** 严格 ACK；权限和审计写入由命令层传入，任何失败都保留 fault。 */
    public static chunkgroups.f06.FaultAckValidator.Code acknowledgeAccountingFault(
            String name, String actor, boolean permission, FaultAckService.AuditWriter writer) {
        return FAULT_ACK.acknowledge(name, actor, permission, writer);
    }

    /** 组所属维度的 {@link ServerLevel}；维度未加载时返回 null。 */
    public static ServerLevel levelOfGroup(ChunkGroup group) {
        return group == null ? null : LEVELS.get(group.dimension);
    }

    public static ServerLevel levelOf(MinecraftServer server, String dim) {
        return LEVELS.levelOf(server, dim);
    }

    /** 已缓存的维度（每 tick 刷新），找不到返回 null。 */
    public static ServerLevel levelOf(String dim) {
        return LEVELS.get(dim);
    }

    /** 诊断：一格被多组持有（历史脏数据）的清单，最多 limit 条。 */
    public static java.util.List<String> duplicates(int limit) {
        return STORE.duplicates(limit);
    }

    public static String ownerOf(String dim, int x, int z) {
        return STORE.ownerOf(dim, x, z);
    }

    /** 一次性归属快照（/cg fillat、地图面板用），结果与逐格 ownerOf 相同。 */
    public static Map<Long, String> ownerSnapshot(String dim) {
        return STORE.ownerSnapshot(dim);
    }

    /** 撤销前检查整批区块，发现冲突时不改动任何归属。 */
    public static void requireUnclaimedChunks(String dim, List<ChunkCoordinate> chunks) {
        Map<Long, String> owners = ownerSnapshot(dim);
        for (ChunkCoordinate chunk : chunks) {
            String owner = owners.get(ChunkPos.asLong(chunk.x(), chunk.z()));
            if (owner != null) {
                throw new IllegalStateException("区块 " + chunk.x() + "," + chunk.z()
                        + " 已属于组 " + owner);
            }
        }
    }

    /** SPEED_GATE 判据：该区块本 tick 跳过 tick（等级不变）。 */
    public static boolean isGated(String dim, long packed) {
        return DIMS.gated(dim).contains(packed)
                || chunkgroups.execution.minecraft.ShiftRegistry.waiting(dim, packed);
    }

    /** mixin 用：这个对象（传播器 / 计划刻队列）属于哪个维度，认不出返回 null。 */
    public static String dimOf(Object owner) {
        return LEVELS.dimOf(owner);
    }

    public static void setTestPos(ChunkPos pos) {
        TICKER.setTestPos(pos);
    }

    // ------------------------------------------------------------ 组增删改查

    public static ChunkGroup create(String name, String dim) {
        ChunkGroup group = STORE.create(name, dim);
        try {
            IDENTITIES.registerNew(group);
        } catch (RuntimeException failure) {
            STORE.remove(name);
            throw failure;
        }
        return group;
    }

    static void retireIdentity(ChunkGroup group) {
        IDENTITIES.retire(IDENTITIES.idOf(group));
    }

    public static ChunkGroup create(String name, String dim, String owner) {
        chunkgroups.core.Audit.log("create", "建组 " + name, "dim=" + dim + " owner=" + owner);
        ChunkGroup group = create(name, dim);
        group.owner = owner;
        return group;
    }

    public static ChunkGroup create(String name) {
        return create(name, "minecraft:overworld");
    }

    public static void delete(String name) {
        delete(name, false);
    }

    /**
     * 改名：保留区块、状态、速度、颜色等全部属性，只换键与显示名。
     *
     * <p>不能简单地 create+copy：那样会丢 dueTick/color，也会把撤销记录指到旧名字。
     * fault 期间禁止 rename；GroupRuntimeId 不变，只同步 GroupKey。
     */
    public static boolean rename(String from, String to, String actor) {
        ChunkGroup group = STORE.get(from);
        if (group == null || hasAccountingFault(group)) {
            return false;
        }
        GroupKey oldKey = GroupKey.of(group);
        boolean hadIdentity = IDENTITIES.idOf(group) != null;
        if (STORE.rename(from, to)) {
            try {
                if (!hadIdentity) {
                    IDENTITIES.registerNew(group);
                } else {
                    IDENTITIES.rebindKey(group, GroupKey.of(group));
                }
            } catch (RuntimeException failure) {
                STORE.rename(to, from);
                throw failure;
            }
            if (STORE.saveWithResult() != chunkgroups.core.SaveResult.OK) {
                STORE.rename(to, from);
                if (hadIdentity) {
                    IDENTITIES.rebindKey(group, oldKey);
                } else {
                    retireIdentity(group);
                }
                return false;
            }
            chunkgroups.ext.ExtRuntime.invalidateOwnerCache(group.dimension);
            chunkgroups.core.CostService.onGroupRenamed(from, to);
            chunkgroups.core.Undo.rebindGroupScope(from, to);
            chunkgroups.core.Audit.logGroup(actor, to, "改名 " + from, "-> " + to);
            return true;
        }
        return false;
    }

    public static void delete(String name, boolean reversible) {
        ChunkGroup group = STORE.get(name);
        if (group != null && (hasAccountingFault(group) || !settleBeforeMembershipChange(group))) {
            throw new IllegalStateException("计划刻结算未完成，无法删除组 " + name);
        }
        GroupRuntimeId id = group == null ? null : IDENTITIES.idOf(group);
        EDITOR.delete(name, reversible);
        if (id != null) {
            // 显式删除是另一条退役路径：组已从 store 移除，旧 UUID 与 fault 都不能继续存活。
            IDENTITIES.retire(id);
            ACCOUNTING_FAULTS.acknowledge(id);
        }
    }

    public static String mergeMembers(ChunkGroup source, ChunkGroup target) {
        if (source == target || STORE.get(source.name) != source || STORE.get(target.name) != target
                || !source.dimension.equals(target.dimension)) {
            return "组已变化，无法合并";
        }
        if (hasAccountingFault(source) || hasAccountingFault(target)
                || !settleBeforeMembershipChange(source) || !settleBeforeMembershipChange(target)) {
            return "计划刻未结算，合并已暂缓";
        }
        List<ChunkCoordinate> members = new java.util.ArrayList<>(target.chunks());
        members.addAll(source.chunks());
        var result = STORE.saveMembershipTransfer(source, target, members, false);
        if (result != chunkgroups.core.SaveResult.OK) {
            return "合并未确认保存，内存已恢复：" + result;
        }
        TICKER.onGroupRemoved(source);
        GroupRuntimeId retired = IDENTITIES.idOf(source);
        if (retired != null) {
            IDENTITIES.retire(retired);
        }
        chunkgroups.core.CostService.onGroupDeleted(source.name);
        reconcileTransferredChunks(source, target, source.chunks());
        return null;
    }

    public static void undoMerge(chunkgroups.core.GroupSnapshot original, ChunkGroup target) {
        if (STORE.get(original.name()) != null || STORE.get(target.name) != target
                || hasAccountingFault(target) || !settleBeforeMembershipChange(target)) {
            throw new IllegalStateException("源组名已占用、目标组已替换或计划刻未结算");
        }
        chunkgroups.core.Teams.Team origTeam = chunkgroups.core.Teams.get(original.owner());
        if (origTeam == null) {
            throw new IllegalStateException("原归属队伍已不存在：" + original.owner());
        }
        if (original.state() == GroupMode.ALWAYS && !origTeam.isServer()
                && !chunkgroups.core.Quotas.internalChange()
                && chunkgroups.core.ServerLoad.overBudget(GroupRuntime.activeServer())) {
            throw new chunkgroups.core.Undo.RetryLater("服务器 MSPT 超预算，暂不能撤销恢复常加载组");
        }
        if (!original.owner().equals(target.owner)) {
            String budgetErr = chunkgroups.command.CommandSupport.teamBudget(
                    origTeam, original.chunks().size());
            if (budgetErr != null) {
                throw new IllegalStateException("撤销合并超出原队伍区块上限：" + budgetErr);
            }
        }
        var transferred = new java.util.HashSet<>(original.chunks());
        if (!new java.util.HashSet<>(target.chunks()).containsAll(transferred)) {
            throw new IllegalStateException("合并区块已移出目标组");
        }
        var remaining = target.chunks().stream().filter(c -> !transferred.contains(c)).toList();
        ChunkGroup restored = new ChunkGroup(original.name());
        original.applyTo(restored);
        var result = STORE.saveMembershipTransfer(restored, target, remaining, true);
        if (result != chunkgroups.core.SaveResult.OK) {
            throw new chunkgroups.core.Undo.RetryLater("撤销未确认保存，内存已恢复：" + result);
        }
        IDENTITIES.registerNew(restored);
        reconcileTransferredChunks(target, restored, restored.chunks());
        TICKER.onGroupGateInputChanged(target);
        chunkgroups.core.QuotaAdmission.recordCommittedExpansion(restored);
    }

    private static void reconcileTransferredChunks(ChunkGroup source, ChunkGroup target,
                                                    List<ChunkCoordinate> members) {
        ServerLevel level = LEVELS.get(target.dimension);
        for (ChunkCoordinate chunk : members) {
            long key = ChunkPos.asLong(chunk.x(), chunk.z());
            chunkgroups.ext.ExtRuntime.onChunkOwnerChanged(source.dimension, key);
            GateService.forgetOwner(source.dimension, key, source);
            if (level != null) {
                TICKETS.releaseChunk(level, key);
                apply(level, target, new ChunkPos(chunk.x(), chunk.z()));
            }
        }
        TICKER.onGroupGateInputChanged(target);
    }

    // -------------------------------------------------------------- 状态入口

    /** 设置组状态；维度未加载时只写入持久状态。返回配额拒绝原因或 null。 */
    public static void restoreGuardEdit(ChunkGroup group, GroupMode mode, int speed,
                                        long dueTick, GroupMode dueState) {
        EDITOR.restoreGuardEdit(group, mode, speed, dueTick, dueState);
    }

    public static String applyScheduledState(ChunkGroup group, GroupMode state) {
        return EDITOR.setState(group, state, false);
    }

    public static String setState(ChunkGroup group, GroupMode state) {
        if (hasAccountingFault(group)) {
            return "ACCOUNTING_FAULT_ACTIVE";
        }
        return EDITOR.setState(group, state);
    }

    /** 同 {@link #setState}，但不压撤销栈（自测/清理用，避免污染玩家的 /cg undo list）。 */
    public static String setStateQuiet(ChunkGroup group, GroupMode state) {
        if (hasAccountingFault(group)) {
            return "ACCOUNTING_FAULT_ACTIVE";
        }
        return EDITOR.setStateQuiet(group, state);
    }

    /** 设置 PAUSED 的激活半径（区块）。0 = 回落到 sim+2。 */
    public static void setRadius(ChunkGroup group, int chunks) {
        EDITOR.setRadius(group, chunks);
    }

    /**
     * 切换 speed：speed 是持久属性，不重置、不改变加载/卸载；
     * 若组正在跑（31），重新保证整组 RUN 票并应用新的占空比/加速。
     */
    public static String setSpeed(ChunkGroup group, int percent) {
        if (hasAccountingFault(group)) {
            return "ACCOUNTING_FAULT_ACTIVE";
        }
        return EDITOR.setSpeed(group, percent);
    }

    public static String setActivate(ChunkGroup group, boolean on) {
        return EDITOR.setActivate(group, on);
    }

    // ------------------------------------------------------------ 生命周期

    public static void onServerStarted(MinecraftServer server) {
        clearRuntime();
        STORE.init(server.getWorldPath(LevelResource.ROOT).resolve("chunkgroups.json"));
        // 静默开关要在任何推送发生之前恢复，否则重启后头几秒的守护消息会漏出去
        chunkgroups.core.Quiet.init(server);
        if (!STORE.load()) {
            GroupMod.LOG.error("chunkgroups.json 加载失败（损坏或版本高于支持），启动时未加载任何组");
        }
        // 不变量：一格只能属于一个组。历史上的 copy 会造出"两组同格"，
        // 那种格子在面板/地图上会显示成另一个组、点选也对不上，启动时统一清掉。
        STORE.dedupe();
        IDENTITIES.clear();
        IDENTITIES.bindLoaded(STORE.all());
        LEVELS.refresh(server);
        initExtRuntime();
        rebuildScheduledCostIndex(server);
        TICKER.rememberStartupUnpacks();
        TICKER.startAll();
        int orphans = chunkgroups.core.Teams.reconcileOrphans();
        if (orphans > 0) {
            GroupMod.LOG.warn("reconciled {} orphan group(s) -> server team", orphans);
        }
        GroupMod.LOG.info("loaded {} group(s) from {}", STORE.size(), STORE.path());
    }

    static void clearRuntime() {
        DIMS.clear();
        LEVELS.clear();
        DEFERRED.clear();
        TICKER.reset();
        TICKER.clearTimeAxis();
        GateService.clearOwners();
        GateService.bindTicks(List.of());
        IDENTITIES.clear();
        ACCOUNTING_FAULTS.clear();
        chunkgroups.core.Undo.clear();
        chunkgroups.core.Quotas.clearStrikes();
        chunkgroups.core.ServerLoad.reset();
        chunkgroups.core.CostService.reset();
        chunkgroups.ext.ExtRuntime.reset();
        chunkgroups.ext.ScheduledCostIndex.clear();
        chunkgroups.ui.Menu.clearCooldowns();
    }

    public static long savedTickUnpackTime(ServerLevel level, long chunkKey, long gameTime) {
        return TICKER.savedTickUnpackTime(dim(level), chunkKey, gameTime);
    }

    static void settleBeforeShutdown() {
        for (ChunkGroup group : STORE.all().values()) {
            if (group.runtime.pendingShift <= 0) {
                continue;
            }
            ServerLevel level = LEVELS.get(group.dimension);
            if (level != null) {
                TICKER.settleScheduledShift(level, group);
            }
        }
    }

    /** 从磁盘重读 chunkgroups.json（组 + 队伍 + 配置），并重新挂票。 */
    /** @return false 表示文件版本过高、解析失败或 fault 组预检不通过；内存里仍是旧数据。 */
    public static boolean reload(MinecraftServer server) {
        if (TICKER.hasUnconfirmedScheduledSave()) {
            GroupMod.LOG.warn("reload deferred until scheduled state persistence is confirmed");
            return false;
        }
        final GroupStore.LoadPlan plan;
        try {
            plan = STORE.parseOnly();
        } catch (Exception e) {
            STORE.suspendWrites();
            GroupMod.LOG.error("reload parse failed; keeping previous store", e);
            return false;
        }

        Map<String, ChunkGroup> current = new LinkedHashMap<>(STORE.all());
        Map<String, ChunkGroup> incoming = plan.fileMissing()
                ? new LinkedHashMap<>(current)
                : new LinkedHashMap<>(plan.groups());
        GroupReloadValidator.Validation validation = GroupReloadValidator.validate(
                current, incoming, IDENTITIES, ACCOUNTING_FAULTS);
        if (!validation.accepted()) {
            STORE.suspendWrites();
            GroupMod.LOG.warn("reload rejected: {} group={} faultFirstSequence={}",
                    validation.code(),
                    validation.fault() == null ? "-" : validation.fault().groupKey().canonicalName(),
                    validation.fault() == null ? -1L : validation.fault().firstSequence());
            return false;
        }

        for (ChunkGroup group : current.values()) {
            if (!hasAccountingFault(group) && !settleBeforeMembershipChange(group)) {
                GroupMod.LOG.warn("reload deferred while scheduled ticks are unsettled for {}", group.name);
                return false;
            }
        }

        // fault 组的 P 必须从旧对象原样转移到新对象，不能因 reload/startAll 变 0。
        Map<GroupKey, Long> faultPending = new HashMap<>();
        for (FaultRecord fault : ACCOUNTING_FAULTS.snapshot().values()) {
            ChunkGroup oldGroup = current.get(fault.groupKey().canonicalName());
            if (oldGroup != null && Objects.equals(fault.groupRuntimeId(), IDENTITIES.idOf(oldGroup))) {
                faultPending.put(fault.groupKey(), oldGroup.runtime.pendingShift);
            }
        }

        try {
            if (!STORE.applyParsed(plan)) {
                throw new IllegalStateException("GroupStore.applyParsed returned false");
            }
            IDENTITIES.bindLoaded(incoming);
            // Runtime debt includes settlements performed above and may be newer than the file.
            // The saved queue is restored only by GroupStore.load at startup.
        } catch (Exception e) {
            STORE.suspendWrites();
            GroupMod.LOG.error("reload apply failed; keeping previous store", e);
            return false;
        }

        for (ChunkGroup incomingGroup : incoming.values()) {
            // reload 先结清当前内存对象；磁盘中的 pendingShift 可能是上次周期保存的旧检查点。
            // 健康组以刚结清的内存状态为准，只有 fault 组需要转移未确认的 P。
            if (!faultPending.containsKey(GroupKey.of(incomingGroup))) {
                incomingGroup.runtime.pendingShift = 0;
            }
        }
        for (Map.Entry<GroupKey, Long> entry : faultPending.entrySet()) {
            ChunkGroup incomingGroup = incoming.get(entry.getKey().canonicalName());
            if (incomingGroup != null) {
                incomingGroup.runtime.pendingShift = entry.getValue();
            }
        }

        // 只对旧对象撤票。fault 组不在这里 settle，否则会先清 P，ack 的 Step 5 就会假通过。
        for (ChunkGroup group : current.values()) {
            TICKER.onGroupRemoved(group);
            ServerLevel level = LEVELS.get(group.dimension);
            if (level == null) {
                continue;
            }
            if (faultPending.containsKey(GroupKey.of(group))) {
                TICKER.releaseAll(level, group);
            } else {
                TICKER.settleScheduledShift(level, group);
                TICKER.releaseAll(level, group);
            }
        }
        chunkgroups.core.Undo.clear();
        chunkgroups.core.Quotas.clearStrikes();
        LEVELS.refresh(server);
        DIMS.clearGated();
        GateService.clearOwners();
        initExtRuntime();
        rebuildScheduledCostIndex(server);
        TICKER.startAll();
        int orphans = chunkgroups.core.Teams.reconcileOrphans();
        if (orphans > 0) {
            GroupMod.LOG.warn("reload: {} orphan group(s) -> server", orphans);
        }
        GroupRuntime.clearInitFailure();
        chunkgroups.core.Audit.log("admin", "reload", "重读 chunkgroups.json");
        GroupMod.LOG.info("reloaded {} group(s)", STORE.size());
        return true;
    }

    public static void onTick(MinecraftServer server) {
        TICKER.tick(server);
    }

    /** tick 末尾收敛：持有组里若还有 holder 停在 31/32，直接钉回 31。 */
    public static void settleAfterTick(MinecraftServer server) {
        chunkgroups.core.Diag.tailTicks++;
        TICKETS.settleAfterTick();
        chunkgroups.ext.CostMeter.INSTANCE.endTick();
    }

    // ------------------------------------------------------- 单区块（命令用）

    public static void apply(ServerLevel level, ChunkGroup group, ChunkPos pos) {
        if (!group.isVanilla() && !group.runtime.active) {
            // 组还没激活：先让状态机接管整组（否则单区块 RUN 票没人回收，
            // “原版”组会常驻加载并 tick）。激活后下一 tick 由 idleFlow 正常释放或冻结。
            TICKER.beginPrepare(level, group);
        }
        TICKETS.apply(level, group, pos);
    }

    /** 将区块加入现有组，先结清旧成员累计的冻结时间。 */
    public static void addChunk(ChunkGroup group, int x, int z) {
        requireNoAccountingFault(group, "addChunk");
        if (STORE.get(group.name) != group) {
            return;
        }
        if (!settleBeforeMembershipChange(group)) {
            throw new IllegalStateException("请等待组的计划刻结算完成：" + group.name);
        }
        ServerLevel level = LEVELS.get(group.dimension);
        // 归属变更 → 旧样本失效。判据用**预期**执行语境（addChunk 会先 beginPrepare），
        // 且只看 Raw：当前没加载不代表将来不跑（用 Effective 会把未挂票的 500% 组判成 1 轮语境，
        // 留下本该作废的样本，激活后 b 会低估 5 倍）。
        long key = ChunkPos.asLong(x, z);
        double targetMeasuredPasses = GroupPolicy.measuredPassesForChunkAddition(
                group.state, group.activate, group.runtime.active, group.runtime.holding,
                group.speedPercent);
        chunkgroups.ext.ExtRuntime.invalidateOwnerCache(group.dimension);
        if (targetMeasuredPasses != 1.0) {
            chunkgroups.ext.ExtRuntime.onChunkOwnerChanged(group.dimension, key);
        }
        group.addChunk(x, z);
        if (level != null) {
            apply(level, group, new ChunkPos(x, z));
            // 命令可能发生在本 tick 的全量门控重建之后；新成员必须立即继承当前组门控，
            // 否则 speed=0 / holding 组的新区块可能漏跑一轮原版 tick。
            TICKER.onGroupGateInputChanged(group);
        }
    }

    public static boolean removeChunk(ChunkGroup group, int x, int z) {
        requireNoAccountingFault(group, "removeChunk");
        if (STORE.get(group.name) != group || !group.containsChunk(x, z)) {
            return false;
        }
        ServerLevel level = LEVELS.get(group.dimension);
        long key = ChunkPos.asLong(x, z);
        if (!settleBeforeMembershipChange(group)) {
            return false;
        }
        if (!group.removeChunk(x, z)) {
            return false;
        }
        chunkgroups.ext.ExtRuntime.onChunkOwnerChanged(group.dimension, key);
        GateService.forgetOwner(group.dimension, key, group);
        chunkgroups.execution.minecraft.ShiftRegistry.clear(group.dimension, key);
        if (level != null) {
            TICKETS.releaseChunk(level, key);
        }
        return true;
    }

    public static boolean settleBeforeMembershipChange(ChunkGroup group) {
        ServerLevel level = LEVELS.get(group.dimension);
        if (group.runtime.pendingShift > 0 && level != null) {
            TICKER.settleScheduledShift(level, group);
        }
        return group.runtime.pendingShift <= 0;
    }

    private static void requireNoAccountingFault(ChunkGroup group, String operation) {
        if (hasAccountingFault(group)) {
            throw new IllegalStateException("ACCOUNTING_FAULT_ACTIVE: " + operation + " " + group.name);
        }
    }

    public static int parkedCount(ServerLevel level, int x, int z, boolean fluid) {
        return SHIFT.parkedCount(level, x, z, fluid);
    }

    public static int restoreParked(ServerLevel level, int x, int z, boolean fluid, int delay, int limit) {
        return SHIFT.restoreParked(level, x, z, fluid, delay, limit);
    }

    public static void syncAll(ServerLevel level) {
        TICKETS.syncAll(level);
    }

    // ------------------------------------------------------------ 门控/事件

    /** 被门控/持有的区块里的方块事件先存起来，门打开再补发。 */
    public static boolean deferBlockEvent(String dim, BlockPos pos, Block block, int p1, int p2) {
        return DEFERRED.defer(dim, pos, block, p1, p2);
    }

    /** 保存可重放的方块事件；由 GroupStore 与组配置在同一文件中原子写入。 */
    public static com.google.gson.JsonArray saveDeferredBlockEvents() {
        return DEFERRED.save();
    }

    /** 启动时恢复正常停机前积累的方块事件。 */
    public static void loadDeferredBlockEvents(com.google.gson.JsonArray input) {
        DEFERRED.load(input);
    }

    /** 诊断：方块事件队列当前积压条数。 */
    public static int deferredDepth() {
        return DEFERRED.depth();
    }

    /** 诊断：方块事件因超上限被丢掉的累计条数。 */
    public static long deferredDropped() {
        return DEFERRED.dropped();
    }

    public static void forceActivateAt(ServerLevel level, ChunkPos pos) {
        TICKER.forceActivateAt(level, pos);
    }

    /** F06 tickTime 注入点：确认本次真实维度推进。 */
    public static void onDimensionTimeConfirmed(ServerLevel level) {
        TICKER.onDimensionTimeConfirmed(level);
    }

    /** 维度实例卸载；由 ServerLevel.close 注入点调用。 */
    public static void onDimensionLevelUnloaded(ServerLevel level) {
        TICKER.onDimensionLevelUnloaded(level);
    }

    /** 状态/速度/激活变化后的统一门控预览入口。 */
    public static void onGroupGateInputChanged(ChunkGroup group) {
        TICKER.onGroupGateInputChanged(group);
    }

    // ---------------------------------------------------------------- 展示

    public static String status(ChunkGroup group) {
        return REPORT.status(group);
    }

    /** 对外显示用的状态词（不再暴露 31/32/33 这种内部等级）。 */
    public static String modeLabel(ChunkGroup group) {
        return REPORT.modeLabel(group);
    }

    /** 诊断：票、两个传播器等级、实际状态。 */
    public static String diag(ServerLevel level, ChunkPos pos) {
        return REPORT.diag(level, pos);
    }

    // -------------------------------------------------------------- 持久化

    public static boolean transferOwner(ChunkGroup group, String owner, String actor) {
        if (group == null || owner == null || hasAccountingFault(group)
                || chunkgroups.core.Teams.get(owner) == null) {
            return false;
        }
        String oldOwner = group.owner;
        if (owner.equals(oldOwner)) {
            return true;
        }
        group.owner = owner;
        if (STORE.saveWithResult() != chunkgroups.core.SaveResult.OK) {
            group.owner = oldOwner;
            return false;
        }
        chunkgroups.core.QuotaAdmission.recordCommittedExpansion(group);
        chunkgroups.core.Audit.logGroup(actor, group.name, "转移归属", oldOwner + " -> " + owner);
        return true;
    }

    static void saveIfChanged() {
        STORE.saveIfChanged();
    }

    public static void save() {
        STORE.save();
    }

    public static chunkgroups.core.SaveResult saveWithResult() {
        return STORE.saveWithResult();
    }

    /** 启动/重载时把新子系统接到现有 Groups 上；只做接线，不复制业务逻辑。 */
    private static void initExtRuntime() {
        chunkgroups.ext.ExtRuntime.reset();
        chunkgroups.ext.ExtRuntime.index = new chunkgroups.ext.GroupsAdapter();
        chunkgroups.ext.CostMeter.INSTANCE.attach(chunkgroups.ext.ExtRuntime.index);
        chunkgroups.ext.CostMeter.INSTANCE.reset();
    }

    /**
     * 真实成本从 off 切到 on 时，已加载区块不会重新 addContainer；
     * 这里扫一遍 block/fluid 的 LevelTicks 容器重建身份表。
     */
    public static void rebuildScheduledCostIndex(MinecraftServer server) {
        chunkgroups.ext.ScheduledCostIndex.clear();
        if (server == null || !chunkgroups.ext.CostMeter.INSTANCE.realEnabled()) {
            return;
        }
        for (ServerLevel level : server.getAllLevels()) {
            registerTicks(level.getBlockTicks());
            registerTicks(level.getFluidTicks());
        }
    }

    private static void registerTicks(net.minecraft.world.ticks.LevelTicks<?> ticks) {
        if (ticks == null) {
            return;
        }
        chunkgroups.mixin.LevelTicksAccessor accessor =
                (chunkgroups.mixin.LevelTicksAccessor) (Object) ticks;
        var containers = accessor.chunkgroups$allContainers();
        if (containers == null) {
            return;
        }
        for (var entry : containers.long2ObjectEntrySet()) {
            chunkgroups.ext.ScheduledCostIndex.put(ticks, entry.getValue(), entry.getLongKey());
        }
    }
}
