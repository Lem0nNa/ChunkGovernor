package chunkgroups.mixin;

import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.TicketStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 直接拿到 TicketStorage，好按任意等级（31 / 33）加撤自定义票。 */
@Mixin(ServerChunkCache.class)
public interface ServerChunkCacheAccessor {

    @Accessor("ticketStorage")
    TicketStorage chunkgroups$ticketStorage();
}