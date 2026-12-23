package intrinsic.stable.internal;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.util.function.LongSupplier;
import jdk.internal.misc.Unsafe;

public final class StableLongArrayImplTemplate {
    private static final Unsafe U = Unsafe.getUnsafe();

    @Stable
    private final long[] hi;
    @Stable
    private final long[] lo;
    @Stable
    private final byte[] set;

    public StableLongArrayImplTemplate(int length) {
        if (length < 0) throw new IllegalArgumentException("length < 0");
        this.hi = new long[length];
        this.lo = new long[length];
        this.set = new byte[length];
    }

    @ForceInline
    public int length() { return set.length; }

    @ForceInline
    public long get(int index) {
        if (set[index] == 0) throw new IllegalStateException("StableLongArray element not initialized: " + index);
        U.loadFence();
        return ((hi[index] & 0xFFFF_FFFFL) << 32) | (lo[index] & 0xFFFF_FFFFL);
    }

    @ForceInline
    public boolean isSet(int index) {
        boolean s = set[index] != 0;
        if (s) {
            U.loadFence();
        }
        return s;
    }

    @ForceInline
    public void setOnce(int index, long value) {
        if (set[index] != 0) throw new IllegalStateException("StableLongArray element already set: " + index);
        setOnceSlow(index, value);
    }

    private synchronized void setOnceSlow(int index, long value) {
        if (set[index] != 0) throw new IllegalStateException("StableLongArray element already set: " + index);
        hi[index] = (value >>> 32) & 0xFFFF_FFFFL;
        lo[index] = value & 0xFFFF_FFFFL;
        long offset = Unsafe.ARRAY_BYTE_BASE_OFFSET + ((long) index * Unsafe.ARRAY_BYTE_INDEX_SCALE);
        U.putByteRelease(set, offset, (byte) 1);
    }

    @ForceInline
    public long orElseSet(int index, Object supplier) {
        if (set[index] != 0) {
            U.loadFence();
            return ((hi[index] & 0xFFFF_FFFFL) << 32) | (lo[index] & 0xFFFF_FFFFL);
        }
        return computeSlow(index, (LongSupplier) supplier);
    }

    private synchronized long computeSlow(int index, LongSupplier supplier) {
        if (set[index] != 0) {
            U.loadFence();
            return ((hi[index] & 0xFFFF_FFFFL) << 32) | (lo[index] & 0xFFFF_FFFFL);
        }
        long v = supplier.getAsLong();
        hi[index] = (v >>> 32) & 0xFFFF_FFFFL;
        lo[index] = v & 0xFFFF_FFFFL;
        long offset = Unsafe.ARRAY_BYTE_BASE_OFFSET + ((long) index * Unsafe.ARRAY_BYTE_INDEX_SCALE);
        U.putByteRelease(set, offset, (byte) 1);
        return v;
    }
}
