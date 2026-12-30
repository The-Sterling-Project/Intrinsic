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
 * An immutable int keyed map backed by stable values.
 *
 * @param <V> the value type
 */
public final class StableIntMap<V> {
    private static final Object NULL = new Object();
    private static final MethodHandle GET;

    static {
        try {
            GET = MethodHandles.lookup().findVirtual(StableIntMap.class, "get", MethodType.methodType(Object.class, int.class));
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    @Stable
    private final int[] keys;
    @Stable
    private final Object[] values;
    private final int mask;

    private StableIntMap(int[] ks, Object[] vs) {
        long target = Math.max(2L, (long) ks.length * 2L);
        if (target > (1 << 30)) {
            throw new IllegalArgumentException("Map too large");
        }
        int size = 1;
        while (size < target) size <<= 1;
        this.keys = new int[size];
        this.values = new Object[size];
        this.mask = size - 1;
        for (int i = 0; i < ks.length; i++) {
            int key = ks[i];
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

    private static int mix(int x) {
        int h = x * 0x9E3779B9;
        return h ^ (h >>> 16);
    }

    /**
     * Returns the value for the given key, or {@code null} when the key is absent.
     *
     * @param key the key to look up
     * @return the mapped value, or {@code null} if absent
     */
    @ForceInline
    @SuppressWarnings("unchecked")
    public V get(int key) {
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
     *
     * @param key the key to look up
     * @return {@code true} if the key is present
     */
    @ForceInline
    public boolean containsKey(int key) {
        int slot = mix(key) & mask;
        while (true) {
            if (values[slot] == null) return false;
            if (keys[slot] == key) return true;
            slot = (slot + 1) & mask;
        }
    }

    /**
     * Returns a method handle to {@link #get(int)} bound to this instance.
     *
     * @return a bound getter method handle
     */
    public MethodHandle asMethodHandle() {
        return getterHandle();
    }

    /**
     * Returns a method handle to {@link #get(int)} bound to this instance.
     *
     * @return a bound getter method handle
     */
    public MethodHandle getterHandle() {
        return GET.bindTo(this);
    }

    /**
     * Creates a builder for an immutable map.
     *
     * @param <V> the value type
     * @return a new builder
     */
    public static <V> Builder<V> builder() {
        return new Builder<>();
    }

    /**
     * Builds an immutable stable map.
     *
     * @param <V> the value type
     */
    public static final class Builder<V> {
        private int[] keys = new int[8];
        private Object[] values = new Object[8];
        private final Set<Integer> seen = new HashSet<>();
        private int size;

        /**
         * Adds an entry to the builder.
         *
         * @param key the key to add
         * @param value the value to associate with the key
         * @return this builder
         * @throws IllegalArgumentException if the key was already added
         */
        public Builder<V> put(int key, V value) {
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
         *
         * @return the immutable map
         */
        public StableIntMap<V> freeze() {
            return new StableIntMap<>(Arrays.copyOf(keys, size), Arrays.copyOf(values, size));
        }
    }
}
