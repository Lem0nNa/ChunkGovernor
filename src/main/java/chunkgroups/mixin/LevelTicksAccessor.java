package chunkgroups.mixin;

import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.LevelTicks;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 读取 {@code LevelTicks} 当前已登记的全部容器。
 *
 * <p>真实成本从 off 打开时，已加载区块不会重新触发 {@code addContainer}；
 * 用这个 accessor 一次性重建 {@code ScheduledCostIndex}，避免“开启后旧区块不计时”。
 */
@Mixin(LevelTicks.class)
public interface LevelTicksAccessor {

    @Accessor("allContainers")
    Long2ObjectMap<LevelChunkTicks<?>> chunkgroups$allContainers();

    @Accessor("nextTickForContainer")
    Long2LongMap chunkgroups$nextTickForContainer();
}
