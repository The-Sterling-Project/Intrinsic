package intrinsic.stable.internal;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.util.function.IntSupplier;
import jdk.internal.misc.Unsafe;

public final class StableIntArrayImplTemplate {
    private static final Unsafe U = Unsafe.getUnsafe();

    @Stable
    private final long[] encoded;

    public StableIntArrayImplTemplate(int length) {
        if (length < 0) throw new IllegalArgumentException("length < 0");
        this.encoded = new long[length];
    }

    @ForceInline
    public int length() {
        return encoded.length;
    }

    @ForceInline
    public int get(int index) {
        long e = encoded[index];
        if (e == 0L) throw new IllegalStateException("StableIntArray element not initialized: " + index);
        U.loadFence();
        return (int) e;
    }

    @ForceInline
    public boolean isSet(int index) {
        boolean set = encoded[index] != 0L;
        if (set) {
            U.loadFence();
        }
        return set;
    }

    @ForceInline
    public void setOnce(int index, int value) {
        if (encoded[index] != 0L) throw new IllegalStateException("StableIntArray element already set: " + index);
        setOnceSlow(index, value);
    }

    private synchronized void setOnceSlow(int index, int value) {
        if (encoded[index] != 0L) throw new IllegalStateException("StableIntArray element already set: " + index);
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) index * Unsafe.ARRAY_LONG_INDEX_SCALE);
        U.putLongRelease(encoded, offset, (value & 0xFFFF_FFFFL) | (1L << 32));
    }

    @ForceInline
    public int orElseSet(int index, Object supplier) {
        long e = encoded[index];
        if (e != 0L) {
            U.loadFence();
            return (int) e;
        }
        return computeSlow(index, (IntSupplier) supplier);
    }

    private synchronized int computeSlow(int index, IntSupplier supplier) {
        long e = encoded[index];
        if (e != 0L) return (int) e;
        int v = supplier.getAsInt();
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) index * Unsafe.ARRAY_LONG_INDEX_SCALE);
        U.putLongRelease(encoded, offset, (v & 0xFFFF_FFFFL) | (1L << 32));
        return v;
    }
}
