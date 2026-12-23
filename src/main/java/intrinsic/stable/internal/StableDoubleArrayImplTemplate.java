package intrinsic.stable.internal;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.util.function.DoubleSupplier;
import jdk.internal.misc.Unsafe;

public final class StableDoubleArrayImplTemplate {
    private static final Unsafe U = Unsafe.getUnsafe();

    @Stable
    private final long[] hi;
    @Stable
    private final long[] lo;
    @Stable
    private final byte[] set;

    public StableDoubleArrayImplTemplate(int length) {
        if (length < 0) throw new IllegalArgumentException("length < 0");
        this.hi = new long[length];
        this.lo = new long[length];
        this.set = new byte[length];
    }

    @ForceInline
    public int length() { return set.length; }

    @ForceInline
    public double get(int index) {
        if (set[index] == 0) throw new IllegalStateException("StableDoubleArray element not initialized: " + index);
        U.loadFence();
        long bits = ((hi[index] & 0xFFFF_FFFFL) << 32) | (lo[index] & 0xFFFF_FFFFL);
        return Double.longBitsToDouble(bits);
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
    public void setOnce(int index, double value) {
        if (set[index] != 0) throw new IllegalStateException("StableDoubleArray element already set: " + index);
        setOnceSlow(index, value);
    }

    private synchronized void setOnceSlow(int index, double value) {
        if (set[index] != 0) throw new IllegalStateException("StableDoubleArray element already set: " + index);
        long bits = Double.doubleToRawLongBits(value);
        hi[index] = (bits >>> 32) & 0xFFFF_FFFFL;
        lo[index] = bits & 0xFFFF_FFFFL;
        long offset = Unsafe.ARRAY_BYTE_BASE_OFFSET + ((long) index * Unsafe.ARRAY_BYTE_INDEX_SCALE);
        U.putByteRelease(set, offset, (byte) 1);
    }

    @ForceInline
    public double orElseSet(int index, Object supplier) {
        if (set[index] != 0) {
            U.loadFence();
            long bits = ((hi[index] & 0xFFFF_FFFFL) << 32) | (lo[index] & 0xFFFF_FFFFL);
            return Double.longBitsToDouble(bits);
        }
        return computeSlow(index, (DoubleSupplier) supplier);
    }

    private synchronized double computeSlow(int index, DoubleSupplier supplier) {
        if (set[index] != 0) {
            U.loadFence();
            long bits = ((hi[index] & 0xFFFF_FFFFL) << 32) | (lo[index] & 0xFFFF_FFFFL);
            return Double.longBitsToDouble(bits);
        }
        double v = supplier.getAsDouble();
        long bits = Double.doubleToRawLongBits(v);
        hi[index] = (bits >>> 32) & 0xFFFF_FFFFL;
        lo[index] = bits & 0xFFFF_FFFFL;
        long offset = Unsafe.ARRAY_BYTE_BASE_OFFSET + ((long) index * Unsafe.ARRAY_BYTE_INDEX_SCALE);
        U.putByteRelease(set, offset, (byte) 1);
        return v;
    }
}
