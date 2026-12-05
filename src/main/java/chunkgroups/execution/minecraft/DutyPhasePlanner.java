package chunkgroups.execution.minecraft;

import chunkgroups.ext.CostMeter;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.DutyMath;
import chunkgroups.logic.GroupMode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

/** Spreads whole group ticks using cost observed on open ticks. */
final class DutyPhasePlanner {
    private static final double MIN_GAIN_NANOS = 1_000;
    private final List<ChunkGroup> eligible = new ArrayList<>();
    private final List<ChunkGroup> atBoundary = new ArrayList<>();
    private final double[] load = new double[DutyMath.DUTY];

    void plan(Collection<ChunkGroup> groups, LevelRegistry levels, Predicate<ChunkGroup> faulted) {
        eligible.clear();
        atBoundary.clear();
        for (ChunkGroup group : groups) {
            int on = DutyMath.onTicks(group.speedPercent);
            if (on == 0 || on == DutyMath.DUTY || group.state == GroupMode.UNLOADED
                    || group.runtime.holding || levels.get(group.dimension) == null || faulted.test(group)) {
                continue;
            }
            long measured = CostMeter.INSTANCE.previousDutyNanos(group.name);
            if (measured > 0) {
                double previous = group.runtime.dutyTickNanos;
                group.runtime.dutyTickNanos = previous == 0 ? measured : previous + (measured - previous) * 0.2;
            }
            if (group.runtime.dutyTickNanos == 0) {
                continue;
            }
            eligible.add(group);
            if (group.runtime.dutyCounter == 0) {
                atBoundary.add(group);
            }
        }
        if (atBoundary.isEmpty() || eligible.size() < 2) {
            return;
        }
        Arrays.fill(load, 0);
        for (ChunkGroup group : eligible) {
            addLoad(group, group.runtime.dutyTickNanos);
        }
        atBoundary.sort(Comparator.<ChunkGroup>comparingDouble(group -> group.runtime.dutyTickNanos)
                .reversed().thenComparing(group -> group.name));
        for (ChunkGroup group : atBoundary) {
            addLoad(group, -group.runtime.dutyTickNanos);
            int on = DutyMath.onTicks(group.speedPercent);
            group.runtime.dutyPhase = choosePhase(load, on, group.runtime.dutyPhase, group.runtime.dutyTickNanos);
            addLoad(group, group.runtime.dutyTickNanos);
        }
    }

    private void addLoad(ChunkGroup group, double nanos) {
        int start = group.runtime.dutyCounter + group.runtime.dutyPhase;
        int on = DutyMath.onTicks(group.speedPercent);
        for (int tick = 0; tick < load.length; tick++) {
            if (!DutyMath.gates(start + tick, on)) {
                load[tick] += nanos;
            }
        }
    }

    static int choosePhase(double[] load, int on, int prior, double nanos) {
        int best = prior;
        double bestPeak = Double.POSITIVE_INFINITY;
        double bestOverlap = Double.POSITIVE_INFINITY;
        for (int shift = 0; shift < load.length; shift++) {
            int phase = (prior + shift) % load.length;
            double peak = 0;
            double overlap = 0;
            for (int tick = 0; tick < load.length; tick++) {
                double other = load[tick];
                boolean open = !DutyMath.gates(tick + phase, on);
                peak = Math.max(peak, other + (open ? nanos : 0));
                if (open) {
                    overlap += other;
                }
            }
            // Keep the current phase when projected costs are effectively tied.
            if (peak < bestPeak - MIN_GAIN_NANOS || (peak <= bestPeak
                    && overlap < bestOverlap - MIN_GAIN_NANOS)) {
                best = phase;
                bestPeak = peak;
                bestOverlap = overlap;
            }
        }
        return best;
    }
}
