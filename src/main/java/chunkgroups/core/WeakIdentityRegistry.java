package chunkgroups.core;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 以对象“身份”为键的弱引用注册表。
 *
 * <p>典型用途：{@code ServerLevel -> LevelInstanceId}。表的 key 使用
 * {@link WeakReference}，因此不会像普通 Map 那样把已卸载的维度对象永久拖住；
 * value 必须由调用方保证不反向持有 key（否则弱引用会被 value 重新变强）。
 *
 * <p>为什么不用 {@link java.util.WeakHashMap}：它使用 {@code equals/hashCode}，
 * 而这里要求 {@code ==} 身份；并且需要显式 {@link ReferenceQueue} 清理，
 * 不能让已清空的 key 永远占着桶位。
 *
 * <p>线程约定：只在服务端主线程使用。
 *
 * @param <K> 身份 key 类型
 * @param <V> 值类型；不能引用 K
 */
public final class WeakIdentityRegistry<K, V> {
    private final Map<IdentityWeakReference<K>, V> entries = new HashMap<>();
    private final ReferenceQueue<K> queue = new ReferenceQueue<>();

    /** 取已有值；key 已回收或未注册返回 null。 */
    public V get(K key) {
        Objects.requireNonNull(key, "key");
        expunge();
        return entries.get(new IdentityWeakReference<>(key, null));
    }

    /** 取已有值，没有则用 factory 创建并登记。 */
    public V getOrCreate(K key, Supplier<V> factory) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(factory, "factory");
        expunge();
        IdentityWeakReference<K> probe = new IdentityWeakReference<>(key, null);
        V existing = entries.get(probe);
        if (existing != null) {
            return existing;
        }
        V value = Objects.requireNonNull(factory.get(), "factory result");
        entries.put(new IdentityWeakReference<>(key, queue), value);
        return value;
    }

    /** 移除当前仍存活的 key 对应项；返回旧值，没有返回 null。 */
    public V remove(K key) {
        Objects.requireNonNull(key, "key");
        expunge();
        return entries.remove(new IdentityWeakReference<>(key, null));
    }

    /** 当前有效条目数；会先清理已被 GC 的 key。 */
    public int size() {
        expunge();
        return entries.size();
    }

    public boolean contains(K key) {
        return get(key) != null;
    }

    /** 主动清理已回收 key；生产路径在每次访问时也会调用。 */
    public void expunge() {
        Reference<? extends K> cleared;
        while ((cleared = queue.poll()) != null) {
            entries.remove(cleared);
        }
    }

    public void clear() {
        entries.clear();
        while (queue.poll() != null) {
            // 清空队列，避免旧引用在下次注册时被误认为新条目。
        }
    }

    /**
     * 身份弱引用：equals 只比较 referent 的 {@code ==}，不比较内容。
     */
    private static final class IdentityWeakReference<K> extends WeakReference<K> {
        private final int hash;

        private IdentityWeakReference(K referent, ReferenceQueue<? super K> queue) {
            super(referent, queue);
            this.hash = System.identityHashCode(referent);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof IdentityWeakReference<?> reference)) {
                return false;
            }
            Object left = get();
            Object right = reference.get();
            return left != null && left == right;
        }
    }
}
