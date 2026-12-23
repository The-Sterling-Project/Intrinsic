package intrinsic.stable.internal;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;

public final class StableIntMapImplTemplate {
    private static final Object NULL = new Object();
    @Stable
    private final long[] keys;
    @Stable
    private final Object[] values;
    private final int mask;

    public StableIntMapImplTemplate(int[] ks, Object[] vs) {
        int size = 1;
        while (size < Math.max(2, ks.length * 2)) size <<= 1;
        this.keys = new long[size];
        this.values = new Object[size];
        this.mask = size - 1;
        for (int i = 0; i < ks.length; i++) {
            int key = ks[i];
            int slot = mix(key) & mask;
            while (keys[slot] != 0L) {
                if ((int) keys[slot] == key) throw new IllegalArgumentException("Duplicate key: " + key);
                slot = (slot + 1) & mask;
            }
            keys[slot] = (key & 0xFFFF_FFFFL) | (1L << 32);
            Object v = vs[i];
            values[slot] = (v == null) ? NULL : v;
        }
    }

    private static int mix(int x) {
        int h = x * 0x9E3779B9;
        return h ^ (h >>> 16);
    }

    @ForceInline
    public Object get(int key) {
        int slot = mix(key) & mask;
        while (true) {
            long k = keys[slot];
            if (k == 0L) return null;
            if ((int) k == key) {
                Object v = values[slot];
                return v == NULL ? null : v;
            }
            slot = (slot + 1) & mask;
        }
    }

    @ForceInline
    public boolean containsKey(int key) {
        int slot = mix(key) & mask;
        while (true) {
            long k = keys[slot];
            if (k == 0L) return false;
            if ((int) k == key) return true;
            slot = (slot + 1) & mask;
        }
    }
}
