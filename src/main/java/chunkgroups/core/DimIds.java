package chunkgroups.core;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * “对象身份 → 维度 id 字符串”的缓存，只在命中不了时算一次，并把结果 {@link String#intern()}。
 *
 * <p>从 {@code LevelRegistry} 里抽出来的原因有两个：
 * <ol>
 *   <li>它是 1.1.0 修掉的一个“静默 bug”的落点：{@code dimension().identifier().toString()}
 *       每次都新建 String，下游用 {@code ==} 比维度 id 的缓存（CostMeter / ExtRuntime）永远不命中，
 *       看起来在比对，其实一直走慢路径。</li>
 *   <li>抽成泛型类之后，不必造 {@code ServerLevel} 就能测：传两个普通 Object 当 key 即可，
 *       见 {@code tests/java/chunkgroups/core/DimIdsTest}。</li>
 * </ol>
 *
 * <p>线程约定：只在服务端主线程使用（{@link IdentityHashMap} 不是并发的）。
 *
 * @param <K> 维度对象的类型（生产里是 {@code ServerLevel}，测试里可以是任意身份对象）
 */
public final class DimIds<K> {
    private final Map<K, String> ids = new IdentityHashMap<>();
    private final Function<K, String> resolve;

    public DimIds(Function<K, String> resolve) {
        this.resolve = resolve;
    }

    /** 取维度的 id；同一个 key 永远返回同一个字符串实例。 */
    public String of(K level) {
        if (level == null) {
            return null;
        }
        String cached = ids.get(level);
        if (cached != null) {
            return cached;
        }
        String id = resolve.apply(level);
        if (id == null) {
            return null;
        }
        String interned = id.intern();
        ids.put(level, interned);
        return interned;
    }

    public void remove(K level) {
        if (level != null) {
            ids.remove(level);
        }
    }

    public int size() {
        return ids.size();
    }

    public void clear() {
        ids.clear();
    }
}
