package intrinsic.stable.internal;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;

public final class StableLongMapImplTemplate {
    private static final Object NULL = new Object();
    @Stable
    private final long[] keys;
    @Stable
    private final byte[] used;
    @Stable
    private final Object[] values;
    private final int mask;

    public StableLongMapImplTemplate(long[] ks, Object[] vs) {
        int size = 1;
        while (size < Math.max(2, ks.length * 2)) size <<= 1;
        this.keys = new long[size];
        this.used = new byte[size];
        this.values = new Object[size];
        this.mask = size - 1;
        for (int i = 0; i < ks.length; i++) {
            long key = ks[i];
            int slot = mix(key) & mask;
            while (used[slot] != 0) {
                if (keys[slot] == key) throw new IllegalArgumentException("Duplicate key: " + key);
                slot = (slot + 1) & mask;
            }
            keys[slot] = key;
            used[slot] = 1;
            Object v = vs[i];
            values[slot] = (v == null) ? NULL : v;
        }
    }

    private static int mix(long x) {
        long h = x * 0x9E3779B97F4A7C15L;
        h ^= h >>> 32;
        return (int) (h ^ (h >>> 16));
    }

    @ForceInline
    public Object get(long key) {
        int slot = mix(key) & mask;
        while (true) {
            if (used[slot] == 0) return null;
            if (keys[slot] == key) {
                Object v = values[slot];
                return v == NULL ? null : v;
            }
            slot = (slot + 1) & mask;
        }
    }

    @ForceInline
    public boolean containsKey(long key) {
        int slot = mix(key) & mask;
        while (true) {
            if (used[slot] == 0) return false;
            if (keys[slot] == key) return true;
            slot = (slot + 1) & mask;
        }
    }
}
