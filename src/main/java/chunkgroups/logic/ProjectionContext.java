package chunkgroups.logic;

/**
 * 目标状态的投影上下文：目标 Raw 计费 + 目标会执行哪一批区块 + 新增数量。
 *
 * <p>当前态与目标态必须分开表达——调用方不允许自己拼 {@code (from, to)} 参数，
 * 否则"哪些区块会被执行"这件事会散落在命令层，准入与计费迟早不一致。
 *
 * <p>构造器私有，唯一入口是三个静态工厂：
 * {@link #speedOnly}、{@link #stateChange}、{@link #addChunks}。
 */
public final class ProjectionContext {
    /** 目标会执行哪一批区块。 */
    public enum ChunkSet {
        /** 只算当前已加载的成员（NORMAL 无票：不主动加载，但被加载了就照跑）。 */
        LOADED_ONLY,
        /** 全组成员（持票状态：本 Mod 会把整组加载起来）。 */
        ALL_MEMBERS,
        /** 不执行（UNLOADED）。 */
        NONE;

        /** 该集合在给定规模下会执行多少个区块。 */
        public int count(int loadedChunks, int memberChunks) {
            return switch (this) {
                case NONE -> 0;
                case LOADED_ONLY -> Math.min(loadedChunks, memberChunks);
                case ALL_MEMBERS -> memberChunks;
            };
        }
    }

    private final GroupPolicy.Billing target;
    private final ChunkSet chunkSet;
    private final int addedChunks;
    private final int loadedAddedChunks;

    private ProjectionContext(GroupPolicy.Billing target, ChunkSet chunkSet,
                              int addedChunks, int loadedAddedChunks) {
        this.target = target;
        this.chunkSet = chunkSet;
        this.addedChunks = addedChunks;
        this.loadedAddedChunks = Math.min(addedChunks, Math.max(0, loadedAddedChunks));
    }

    public GroupPolicy.Billing target() {
        return target;
    }

    public ChunkSet chunkSet() {
        return chunkSet;
    }

    public int addedChunks() {
        return addedChunks;
    }

    /**
     * 目标会执行的区块数（`loaded` 与"当前成员数"由调用方从同一次扫描给出）。
     *
     * <p>{@code LOADED_ONLY} 下新增区块里"当前已经加载"的那部分会立刻执行 Turbo，
     * 必须计入——只按数量乘单价会把这部分当成免费（这正是 CG-16 的另一半）。
     */
    public int countedChunks(int loadedChunks, int memberChunks) {
        if (chunkSet == ChunkSet.LOADED_ONLY) {
            return Math.min(loadedChunks, memberChunks) + loadedAddedChunks;
        }
        return chunkSet.count(loadedChunks, memberChunks + addedChunks);
    }

    /** 只改速度：状态与成员不变，是否持票按当前运行态。 */
    public static ProjectionContext speedOnly(ChunkGroup group, int speedPercent) {
        boolean active = group.runtime.active;
        GroupPolicy.Billing target = GroupPolicy.billing(
                group.state, active, group.runtime.holding, speedPercent);
        return new ProjectionContext(target, chunkSetOf(group.state, active), 0, 0);
    }

    /** 改状态：按 {@code setState} 的真实副作用推导目标是否持票。 */
    public static ProjectionContext stateChange(ChunkGroup group, GroupMode state) {
        boolean active = targetActive(state, group.activate);
        GroupPolicy.Billing target = GroupPolicy.billing(state, active, false, group.speedPercent);
        return new ProjectionContext(target, chunkSetOf(state, active), 0, 0);
    }

    /**
     * 加区块：成员会变多，非 vanilla 的组会先 prepare（整组持票）。
     *
     * @param addedChunks       去重并剔除已有成员后的新增数量
     * @param loadedAddedChunks 这些新增坐标里<b>当前已经加载</b>的数量（NORMAL 无票组会立刻执行）
     */
    public static ProjectionContext addChunks(ChunkGroup group, int addedChunks,
                                              int loadedAddedChunks) {
        boolean vanilla = isVanilla(group.state, group.activate);
        boolean active = group.runtime.active || !vanilla;
        GroupPolicy.Billing target = GroupPolicy.billing(
                group.state, active, group.runtime.holding, group.speedPercent);
        return new ProjectionContext(target, chunkSetOf(group.state, active),
                Math.max(0, addedChunks), loadedAddedChunks);
    }

    /**
     * {@code setState} 之后这个组会不会持票。
     *
     * <p>与 {@code GroupEditor.setState} 一致：vanilla（UNLOADED 或 NORMAL 未开 activate）
     * 走 {@code releaseAll}，其余走 {@code beginPrepare}（立即 active）。
     */
    public static boolean targetActive(GroupMode state, boolean activate) {
        return !isVanilla(state, activate);
    }

    /** 目标区块集合：UNLOADED 不执行；持票则整组都会加载，否则只算已经加载的。 */
    public static ChunkSet chunkSetOf(GroupMode state, boolean targetActive) {
        if (state == GroupMode.UNLOADED) {
            return ChunkSet.NONE;
        }
        return targetActive ? ChunkSet.ALL_MEMBERS : ChunkSet.LOADED_ONLY;
    }

    /** UNLOADED，或 NORMAL 且未开启组级激活：回到原版行为。 */
    public static boolean isVanilla(GroupMode state, boolean activate) {
        return state == GroupMode.UNLOADED || (state == GroupMode.NORMAL && !activate);
    }
}
