package intrinsic.stable;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * An immutable long keyed map backed by stable values.
 */
public final class StableLongMap<V> {
    private static final Object NULL = new Object();
    private static final MethodHandle GET;

    static {
        try {
            GET = MethodHandles.lookup().findVirtual(StableLongMap.class, "get", MethodType.methodType(Object.class, long.class));
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    @Stable
    private final long[] keys;
    @Stable
    private final Object[] values;
    private final int mask;

    private StableLongMap(long[] ks, Object[] vs) {
        long target = Math.max(2L, (long) ks.length * 2L);
        if (target > (1 << 30)) {
            throw new IllegalArgumentException("Map too large");
        }
        int size = 1;
        while (size < target) size <<= 1;
        this.keys = new long[size];
        this.values = new Object[size];
        this.mask = size - 1;
        for (int i = 0; i < ks.length; i++) {
            long key = ks[i];
            int slot = mix(key) & mask;
            while (values[slot] != null) {
                if (keys[slot] == key) throw new IllegalArgumentException("Duplicate key: " + key);
                slot = (slot + 1) & mask;
            }
            keys[slot] = key;
            Object v = vs[i];
            values[slot] = (v == null) ? NULL : v;
        }
    }

    private static int mix(long x) {
        long h = x * 0x9E3779B97F4A7C15L;
        h ^= h >>> 32;
        return (int) (h ^ (h >>> 16));
    }

    /**
     * Returns the current value for the given key or index, or the default when it has not been set.
     */
    @ForceInline
    @SuppressWarnings("unchecked")
    public V get(long key) {
        int slot = mix(key) & mask;
        while (true) {
            Object v = values[slot];
            if (v == null) return null;
            if (keys[slot] == key) {
                return v == NULL ? null : (V) v;
            }
            slot = (slot + 1) & mask;
        }
    }

    /**
     * Returns whether the map contains the given key.
     */
    @ForceInline
    public boolean containsKey(long key) {
        int slot = mix(key) & mask;
        while (true) {
            if (values[slot] == null) return false;
            if (keys[slot] == key) return true;
            slot = (slot + 1) & mask;
        }
    }

    /**
     * Returns a method handle to the getter.
     */
    public MethodHandle asMethodHandle() {
        return getterHandle();
    }

    /**
     * Returns a method handle to the getter.
     */
    public MethodHandle getterHandle() {
        return GET.bindTo(this);
    }

    /**
     * Creates a builder for an immutable map.
     */
    public static <V> Builder<V> builder() {
        return new Builder<>();
    }

    /**
     * Builds an immutable stable map.
     */
    public static final class Builder<V> {
        private long[] keys = new long[8];
        private Object[] values = new Object[8];
        private final Set<Long> seen = new HashSet<>();
        private int size;

        /**
         * Adds an entry to the builder. Duplicate keys fail.
         */
        public Builder<V> put(long key, V value) {
            if (!seen.add(key)) throw new IllegalArgumentException("Duplicate key: " + key);
            if (size == keys.length) {
                int newSize = keys.length * 2;
                if (newSize < 0) throw new IllegalArgumentException("Map too large");
                keys = Arrays.copyOf(keys, newSize);
                values = Arrays.copyOf(values, newSize);
            }
            keys[size] = key;
            values[size] = value;
            size++;
            return this;
        }

        /**
         * Builds an immutable map from the accumulated entries.
         */
        public StableLongMap<V> freeze() {
            return new StableLongMap<>(Arrays.copyOf(keys, size), Arrays.copyOf(values, size));
        }
    }
}
