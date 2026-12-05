package chunkgroups.f06;

import chunkgroups.core.LevelInstanceId;
import net.minecraft.world.level.Level;
import net.minecraft.resources.ResourceKey;

import java.util.Objects;

/**
 * 一次真实维度推进的 sequence 预分配，不修改 axis 状态。
 *
 * <p>只有 {@code Math.addExact} 成功后才会创建本对象；溢出直接抛
 * {@link ArithmeticException}，由确认入口锁存 FATAL，不能返回伪 reservation。
 */
public record SequenceReservation(
        LevelInstanceId levelInstanceId,
        ResourceKey<Level> dimension,
        long previousCommittedSequence,
        long previousPublishedSequence,
        long nextSequence,
        long confirmedGameTime,
        int serverTick) {

    public SequenceReservation {
        Objects.requireNonNull(levelInstanceId, "levelInstanceId");
        Objects.requireNonNull(dimension, "dimension");
        if (nextSequence <= previousCommittedSequence) {
            throw new IllegalArgumentException("nextSequence must advance");
        }
    }
}
