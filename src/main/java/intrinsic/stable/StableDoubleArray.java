package intrinsic.stable;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Objects;
import java.util.function.DoubleSupplier;
import jdk.internal.misc.Unsafe;

/**
 * A fixed size double array where each slot can be published once.
 */
public final class StableDoubleArray {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final MethodHandle GET;

    static {
        try {
            GET = MethodHandles.lookup().findVirtual(StableDoubleArray.class, "get", MethodType.methodType(double.class, int.class));
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    @Stable
    private final int[] hi;
    @Stable
    private final int[] lo;
    @Stable
    private final byte[] set;

    /**
     * Creates a new instance.
     */
    public StableDoubleArray(int length) {
        if (length < 0) throw new IllegalArgumentException("length < 0");
        this.hi = new int[length];
        this.lo = new int[length];
        this.set = new byte[length];
    }

    /**
     * Returns the number of elements.
     */
    @ForceInline
    public int length() {
        return set.length;
    }

    /**
     * Returns the stored value at {@code index}, or throws {@link IllegalStateException} when not yet set.
     */
    @ForceInline
    public double get(int index) {
        Objects.checkIndex(index, set.length);
        long offset = Unsafe.ARRAY_BYTE_BASE_OFFSET + ((long) index * Unsafe.ARRAY_BYTE_INDEX_SCALE);
        if (U.getByteAcquire(set, offset) == 0) throw new IllegalStateException("StableDoubleArray element not initialized: " + index);
        long bits = (((long) hi[index]) << 32) | (lo[index] & 0xFFFF_FFFFL);
        return Double.longBitsToDouble(bits);
    }

    /**
     * Returns whether the value has been published.
     */
    @ForceInline
    public boolean isSet(int index) {
        Objects.checkIndex(index, set.length);
        long offset = Unsafe.ARRAY_BYTE_BASE_OFFSET + ((long) index * Unsafe.ARRAY_BYTE_INDEX_SCALE);
        return U.getByteAcquire(set, offset) != 0;
    }

    /**
     * Publishes a value once. Later calls fail.
     */
    @ForceInline
    public void setOnce(int index, double value) {
        Objects.checkIndex(index, set.length);
        if (set[index] != 0) throw new IllegalStateException("StableDoubleArray element already set: " + index);
        setOnceSlow(index, value);
    }

    private synchronized void setOnceSlow(int index, double value) {
        if (set[index] != 0) throw new IllegalStateException("StableDoubleArray element already set: " + index);
        long bits = Double.doubleToRawLongBits(value);
        hi[index] = (int) (bits >>> 32);
        lo[index] = (int) bits;
        long offset = Unsafe.ARRAY_BYTE_BASE_OFFSET + ((long) index * Unsafe.ARRAY_BYTE_INDEX_SCALE);
        U.putByteRelease(set, offset, (byte) 1);
    }

    /**
     * Returns the current value, or computes and publishes one if needed.
     */
    @ForceInline
    public double orElseSet(int index, DoubleSupplier supplier) {
        if (supplier == null) throw new IllegalArgumentException("supplier is null");
        Objects.checkIndex(index, set.length);
        long offset = Unsafe.ARRAY_BYTE_BASE_OFFSET + ((long) index * Unsafe.ARRAY_BYTE_INDEX_SCALE);
        if (U.getByteAcquire(set, offset) != 0) {
            long bits = (((long) hi[index]) << 32) | (lo[index] & 0xFFFF_FFFFL);
            return Double.longBitsToDouble(bits);
        }
        return computeSlow(index, supplier);
    }

    private synchronized double computeSlow(int index, DoubleSupplier supplier) {
        long offset = Unsafe.ARRAY_BYTE_BASE_OFFSET + ((long) index * Unsafe.ARRAY_BYTE_INDEX_SCALE);
        if (U.getByteAcquire(set, offset) != 0) {
            long bits = (((long) hi[index]) << 32) | (lo[index] & 0xFFFF_FFFFL);
            return Double.longBitsToDouble(bits);
        }
        double v = supplier.getAsDouble();
        if (set[index] != 0) {
            throw new IllegalStateException("StableDoubleArray element already set during supplier computation: " + index);
        }
        long bits = Double.doubleToRawLongBits(v);
        hi[index] = (int) (bits >>> 32);
        lo[index] = (int) bits;
        U.putByteRelease(set, offset, (byte) 1);
        return v;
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
}
