package intrinsic.stable;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Objects;
import java.util.function.IntSupplier;
import jdk.internal.misc.Unsafe;

/**
 * A fixed size int array where each slot can be published once.
 */
public final class StableIntArray {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final MethodHandle GET;

    static {
        try {
            GET = MethodHandles.lookup().findVirtual(StableIntArray.class, "get", MethodType.methodType(int.class, int.class));
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    @Stable
    private final long[] encoded;

    /**
     * Creates an unset stable int array.
     *
     * @param length the number of slots
     * @throws IllegalArgumentException if {@code length} is negative
     */
    public StableIntArray(int length) {
        if (length < 0) throw new IllegalArgumentException("length < 0");
        this.encoded = new long[length];
    }

    /**
     * Returns the number of slots.
     *
     * @return the array length
     */
    @ForceInline
    public int length() {
        return encoded.length;
    }

    /**
     * Returns the published value at the given index.
     *
     * @param index the slot index
     * @return the published int value
     * @throws IndexOutOfBoundsException if {@code index} is out of range
     * @throws IllegalStateException if the slot has not been published
     */
    @ForceInline
    public int get(int index) {
        Objects.checkIndex(index, encoded.length);
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) index * Unsafe.ARRAY_LONG_INDEX_SCALE);
        long e = U.getLongAcquire(encoded, offset);
        if (e == 0L) throw new IllegalStateException("StableIntArray element not initialized: " + index);
        return (int) e;
    }

    /**
     * Returns whether the slot has been published.
     *
     * @param index the slot index
     * @return {@code true} if the slot has been published
     * @throws IndexOutOfBoundsException if {@code index} is out of range
     */
    @ForceInline
    public boolean isSet(int index) {
        Objects.checkIndex(index, encoded.length);
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) index * Unsafe.ARRAY_LONG_INDEX_SCALE);
        return U.getLongAcquire(encoded, offset) != 0L;
    }

    /**
     * Publishes a value once for the given slot.
     *
     * @param index the slot index
     * @param value the value to publish
     * @throws IndexOutOfBoundsException if {@code index} is out of range
     * @throws IllegalStateException if the slot has already been published
     */
    @ForceInline
    public void setOnce(int index, int value) {
        Objects.checkIndex(index, encoded.length);
        if (encoded[index] != 0L) throw new IllegalStateException("StableIntArray element already set: " + index);
        setOnceSlow(index, value);
    }

    private synchronized void setOnceSlow(int index, int value) {
        if (encoded[index] != 0L) throw new IllegalStateException("StableIntArray element already set: " + index);
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) index * Unsafe.ARRAY_LONG_INDEX_SCALE);
        U.putLongRelease(encoded, offset, (value & 0xFFFF_FFFFL) | (1L << 32));
    }

    /**
     * Returns the published value for the slot, computing and publishing one if needed.
     *
     * @param index the slot index
     * @param supplier supplier used when the slot has not been published yet
     * @return the published value
     * @throws IllegalArgumentException if {@code supplier} is {@code null}
     * @throws IndexOutOfBoundsException if {@code index} is out of range
     * @throws IllegalStateException if publication conflicts during supplier computation
     */
    @ForceInline
    public int orElseSet(int index, IntSupplier supplier) {
        if (supplier == null) throw new IllegalArgumentException("supplier is null");
        Objects.checkIndex(index, encoded.length);
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) index * Unsafe.ARRAY_LONG_INDEX_SCALE);
        long e = U.getLongAcquire(encoded, offset);
        if (e != 0L) {
            return (int) e;
        }
        return computeSlow(index, supplier);
    }

    private synchronized int computeSlow(int index, IntSupplier supplier) {
        long e = encoded[index];
        if (e != 0L) return (int) e;
        int v = supplier.getAsInt();
        if (encoded[index] != 0L) {
            throw new IllegalStateException("StableIntArray element already set during supplier computation: " + index);
        }
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) index * Unsafe.ARRAY_LONG_INDEX_SCALE);
        U.putLongRelease(encoded, offset, (v & 0xFFFF_FFFFL) | (1L << 32));
        return v;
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
}
