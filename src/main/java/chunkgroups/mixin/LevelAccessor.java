package chunkgroups.mixin;

import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/** 拿 level 的方块实体 ticker 列表，用于 speed&gt;100 时对组内区块多跑几遍。 */
@Mixin(Level.class)
public interface LevelAccessor {

    @Accessor("blockEntityTickers")
    List<TickingBlockEntity> chunkgroups$blockEntityTickers();

    @Accessor("pendingBlockEntityTickers")
    List<TickingBlockEntity> chunkgroups$pendingBlockEntityTickers();

    @Accessor("tickingBlockEntities")
    boolean chunkgroups$isTickingBlockEntities();

    @Accessor("tickingBlockEntities")
    void chunkgroups$setTickingBlockEntities(boolean ticking);
}
