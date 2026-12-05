package chunkgroups.mixin;

import chunkgroups.logic.ChunkGroup;

import chunkgroups.Groups;
import chunkgroups.execution.minecraft.GateService;
import chunkgroups.execution.minecraft.ShiftRegistry;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * 计划刻"局部化"：门控期间该组的时间轴是暂停的，所以这期间新排的计划刻
 * 不能按真实 {@code gameTime} 算到期，否则解冻时再整体后移一次，延时就变成
 * "冻结内已过的时间 + 原延时"。
 *
 * <p>优先使用批次账本按容器算出的剩余偏移；批次尚未建立时回退到组级
 * pendingShift（门控期间）。
 */
@Mixin(LevelTicks.class)
public class ScheduledTimeShiftMixin {

    @SuppressWarnings({"unchecked", "rawtypes"})
    @ModifyVariable(method = "schedule", at = @At("HEAD"), argsOnly = true, index = 1)
    private ScheduledTick<?> chunkgroups$localizeOnSchedule(ScheduledTick<?> tick) {
        if (tick == null || tick.pos() == null) {
            return tick;
        }
        net.minecraft.server.MinecraftServer server = chunkgroups.GroupRuntime.activeServer();
        if (server == null || !server.isSameThread()) {
            return tick;
        }
        ServerLevel level = GateService.levelOf((LevelTicks<?>) (Object) this);
        if (level == null) {
            return tick;
        }
        String dim = Groups.dim(level);
        long key = new ChunkPos(tick.pos()).toLong();
        int extra = chunkgroups.execution.minecraft.TurboTickContext.schedulingOffset(level, key);
        if (extra != 0) {
            return new ScheduledTick(tick.type(), tick.pos(), Math.addExact(tick.triggerTick(), extra),
                    tick.priority(), tick.subTickOrder());
        }
        LevelTicks<?> self = (LevelTicks<?>) (Object) this;
        boolean fluid = level.getFluidTicks() == self;
        ChunkGroup group = GateService.ownerAt(dim, key);
        long remaining;
        if (ShiftRegistry.has(dim, key)) {
            if (group != null) {
                remaining = Math.max(0L, group.runtime.pendingShift - ShiftRegistry.applied(dim, key, fluid));
            } else {
                remaining = ShiftRegistry.remaining(dim, key, fluid);
            }
        } else {
            remaining = group != null ? group.runtime.pendingShift : 0L;
        }
        long deferred = ShiftRegistry.deferredRemaining(dim, key, fluid);
        remaining = (deferred > 0 && Long.MAX_VALUE - remaining < deferred)
                ? Long.MAX_VALUE : remaining + deferred;
        if (remaining <= 0) {
            return tick;
        }
        long now = level.getGameTime();
        long delay = tick.triggerTick() - now;
        if (delay < 0) {
            delay = 0;
        }
        long target;
        try {
            target = Math.addExact(Math.subtractExact(now, remaining), delay);
        } catch (ArithmeticException overflow) {
            return tick;
        }
        if (target == tick.triggerTick()) {
            return tick;
        }
        return new ScheduledTick(tick.type(), tick.pos(), target, tick.priority(), tick.subTickOrder());
    }
}
