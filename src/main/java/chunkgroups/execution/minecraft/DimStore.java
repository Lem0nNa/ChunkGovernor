package chunkgroups.execution.minecraft;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 每个维度一份的运行期集合：RUN 票状态、本 tick 的门控集合。
 *
 * <p>对应原 {@code Groups.DimState} + {@code DIMS} 静态 Map；语义完全一致
 * （集合类型、迭代顺序、computeIfAbsent 的副作用都保留）。
 */
public final class DimStore {
    private final Map<String, Dim> dims = new HashMap<>();

    public Dim state(String dim) {
        return dims.computeIfAbsent(dim, key -> new Dim());
    }

    public Set<Long> running(String dim) {
        return state(dim).tickets.running();
    }

    public Set<Long> gated(String dim) {
        return state(dim).gated;
    }

    /** 每 tick 开头清空门控集合，随后由 GateService 按占空比重建。 */
    public void clearGated() {
        for (Dim dim : dims.values()) {
            dim.gated.clear();
        }
    }

    public void clearDimension(String dim) {
        if (dim != null) {
            dims.remove(dim);
        }
    }

    public void clear() {
        dims.clear();
    }

    public static final class Dim {
        final RunTicketLedger tickets = new RunTicketLedger();
        public final Set<Long> gated = new LinkedHashSet<>();
    }
}
