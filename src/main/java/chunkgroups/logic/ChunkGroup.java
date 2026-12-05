package chunkgroups.logic;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 持久配置与区块成员表。运行状态独立存放，只由服务端线程更新。 */
public final class ChunkGroup {
    public String name;
    /** 维度 id，例如 minecraft:overworld / minecraft:the_nether。 */
    public String dimension = "minecraft:overworld";
    /** 归属队伍（配额单位）；控制台创建的组归 server（不受配额约束）。 */
    public String owner = "server";
    public GroupMode state = GroupMode.NORMAL;
    /** 持久属性，只修饰 tick，不参与加载/卸载。 */
    public int speedPercent = 100;
    /** 随机刻倍率：-1=auto（跟随 speed），0..max=固定。 */
    public int randomTicks = -1;
    public int budgetChunks = 0; // 0 = unlimited
    /** NORMAL 组是否启用“组级激活”（默认关闭 = 纯原版逐块）。 */
    public boolean activate = false;
    public long dueTick = -1;
    public GroupMode dueState = null;
    /** 组色（#RRGGBB）；null = 客户端按名字 hash 出颜色。 */
    public String color = null;

    /** PAUSED 激活半径（区块数，默认 2 = 32 格）；0 表示用 sim+2。 */
    public int nearRadius = 2;

    public final transient GroupRuntimeState runtime = new GroupRuntimeState();

    private final List<ChunkCoordinate> chunks = new ArrayList<>();
    private final List<ChunkCoordinate> chunksView = Collections.unmodifiableList(chunks);

    public ChunkGroup() {
    }

    public ChunkGroup(String name) {
        this.name = name;
    }

    /** 只读视图，迭代顺序 = 插入顺序，允许历史数据里的重复项（与原实现一致）。 */
    public List<ChunkCoordinate> chunks() {
        return chunksView;
    }

    public int chunkCount() {
        return chunks.size();
    }

    public boolean containsChunk(int x, int z) {
        for (ChunkCoordinate c : chunks) {
            if (c.x() == x && c.z() == z) {
                return true;
            }
        }
        return false;
    }

    public void addChunk(int x, int z) {
        chunks.add(new ChunkCoordinate(x, z));
    }

    /**
     * 用新列表整体替换成员表（启动去重重建时使用）。
     *
     * <p>调用方保证 {@code kept} 来自本组的 {@link #chunks()} 且不含重复项；这里保留传入顺序。
     * 不走 {@link #removeChunk(int, int)}，避免按坐标删除时误删同坐标的首条有效记录。
     */
    public void replaceChunks(List<ChunkCoordinate> kept) {
        chunks.clear();
        chunks.addAll(kept);
    }

    /** 删除所有匹配项（等价于旧的 {@code removeIf}）并返回是否有改动。 */
    public boolean removeChunk(int x, int z) {
        return chunks.removeIf(c -> c.x() == x && c.z() == z);
    }

    /** UNLOADED，或 NORMAL 且未开启组级激活：这些组应回到原版行为。 */
    public boolean isVanilla() {
        return state == GroupMode.UNLOADED || (state == GroupMode.NORMAL && !activate);
    }
}

