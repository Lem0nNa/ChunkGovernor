package chunkgroups.execution.minecraft;

import chunkgroups.core.DimIds;

import chunkgroups.Groups;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 维度 id ↔ {@code ServerLevel} 缓存，以及“传播器 / 计划刻队列 → 维度”的身份表。
 *
 * <p>{@link #refresh(MinecraftServer)} 每 tick 重建，和旧实现一致：mixin 在
 * 没有维度上下文时用 {@link #dimOf(Object)} 反查。
 */
public final class LevelRegistry {
    private final Map<String, ServerLevel> levels = new LinkedHashMap<>();
    private final Map<Object, String> owners = new IdentityHashMap<>();
    /**
     * {@code ServerLevel -> 维度 id}（身份缓存 + intern），逻辑见 {@link DimIds}。
     *
     * <p>抽出去是为了可测：1.1.0 修的那个“{@code ==} 比字符串永不命中”的 bug 在这里落地，
     * 但它需要一个 {@code ServerLevel} 才能跑到，单测造不出来——于是把机制搬到
     * {@link DimIds}（泛型 key），{@code LevelRegistry} 只留委托。
     */
    private final DimIds<ServerLevel> ids =
            new DimIds<>(level -> level.dimension().identifier().toString());

    /** 维度 id（缓存 + intern）；线程约定：只在服务端主线程调用。 */
    public String id(ServerLevel level) {
        return ids.of(level);
    }

    public void refresh(MinecraftServer server) {
        levels.clear();
        owners.clear();
        for (ServerLevel level : server.getAllLevels()) {
            String dim = id(level);
            levels.put(dim, level);
            owners.put(level.getBlockTicks(), dim);
            owners.put(level.getFluidTicks(), dim);
        }
    }

    /** 已刷新的维度缓存；未刷新时可能为 null（与原行为一致）。 */
    public ServerLevel get(String dim) {
        return levels.get(dim);
    }

    /** 维度实例关闭时立即移除旧实例，允许相同 dimension id 的新实例重新挂票。 */
    public void onUnload(ServerLevel level) {
        if (level == null) {
            return;
        }
        String dim = ids.of(level);
        levels.remove(dim, level);
        owners.remove(level.getBlockTicks());
        owners.remove(level.getFluidTicks());
        ids.remove(level);
    }

    public ServerLevel levelOf(MinecraftServer server, String dim) {
        ServerLevel cached = levels.get(dim);
        if (cached != null) {
            return cached;
        }
        for (ServerLevel level : server.getAllLevels()) {
            if (Groups.dim(level).equals(dim)) {
                levels.put(dim, level);
                return level;
            }
        }
        return null;
    }

    public String dimOf(Object owner) {
        return owners.get(owner);
    }

    public void remove(ServerLevel level) {
        if (level == null) {
            return;
        }
        String dim = ids.of(level);
        if (dim != null && levels.get(dim) == level) {
            levels.remove(dim);
        }
        owners.remove(level.getBlockTicks());
        owners.remove(level.getFluidTicks());
        ids.remove(level);
    }

    public void clear() {
        levels.clear();
        owners.clear();
        ids.clear();
    }
}