package intrinsic.stable;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Objects;
import java.util.function.LongSupplier;
import jdk.internal.misc.Unsafe;

/**
 * A fixed size long array where each slot can be published once.
 */
public final class StableLongArray {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final MethodHandle GET;

    static {
        try {
            GET = MethodHandles.lookup().findVirtual(StableLongArray.class, "get", MethodType.methodType(long.class, int.class));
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
    public StableLongArray(int length) {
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
    public long get(int index) {
        Objects.checkIndex(index, set.length);
        long offset = Unsafe.ARRAY_BYTE_BASE_OFFSET + ((long) index * Unsafe.ARRAY_BYTE_INDEX_SCALE);
        if (U.getByteAcquire(set, offset) == 0) throw new IllegalStateException("StableLongArray element not initialized: " + index);
        return (((long) hi[index]) << 32) | (lo[index] & 0xFFFF_FFFFL);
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
    public void setOnce(int index, long value) {
        Objects.checkIndex(index, set.length);
        if (set[index] != 0) throw new IllegalStateException("StableLongArray element already set: " + index);
        setOnceSlow(index, value);
    }

    private synchronized void setOnceSlow(int index, long value) {
        if (set[index] != 0) throw new IllegalStateException("StableLongArray element already set: " + index);
        hi[index] = (int) (value >>> 32);
        lo[index] = (int) value;
        long offset = Unsafe.ARRAY_BYTE_BASE_OFFSET + ((long) index * Unsafe.ARRAY_BYTE_INDEX_SCALE);
        U.putByteRelease(set, offset, (byte) 1);
    }

    /**
     * Returns the current value, or computes and publishes one if needed.
     */
    @ForceInline
    public long orElseSet(int index, LongSupplier supplier) {
        if (supplier == null) throw new IllegalArgumentException("supplier is null");
        Objects.checkIndex(index, set.length);
        long offset = Unsafe.ARRAY_BYTE_BASE_OFFSET + ((long) index * Unsafe.ARRAY_BYTE_INDEX_SCALE);
        if (U.getByteAcquire(set, offset) != 0) {
            return (((long) hi[index]) << 32) | (lo[index] & 0xFFFF_FFFFL);
        }
        return computeSlow(index, supplier);
    }

    private synchronized long computeSlow(int index, LongSupplier supplier) {
        long offset = Unsafe.ARRAY_BYTE_BASE_OFFSET + ((long) index * Unsafe.ARRAY_BYTE_INDEX_SCALE);
        if (U.getByteAcquire(set, offset) != 0) {
            return (((long) hi[index]) << 32) | (lo[index] & 0xFFFF_FFFFL);
        }
        long v = supplier.getAsLong();
        if (set[index] != 0) {
            throw new IllegalStateException("StableLongArray element already set during supplier computation: " + index);
        }
        hi[index] = (int) (v >>> 32);
        lo[index] = (int) v;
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
