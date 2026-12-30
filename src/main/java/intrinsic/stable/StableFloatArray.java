package intrinsic.stable;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Objects;
import java.util.function.Supplier;
import jdk.internal.misc.Unsafe;

/**
 * A fixed size float array where each slot can be published once.
 */
public final class StableFloatArray {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final MethodHandle GET;

    static {
        try {
            GET = MethodHandles.lookup().findVirtual(StableFloatArray.class, "get", MethodType.methodType(float.class, int.class));
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    @Stable
    private final long[] encoded;

    /**
     * Creates a new instance.
     */
    public StableFloatArray(int length) {
        if (length < 0) throw new IllegalArgumentException("length < 0");
        this.encoded = new long[length];
    }

    /**
     * Returns the number of elements.
     */
    @ForceInline
    public int length() {
        return encoded.length;
    }

    /**
     * Returns the stored value at {@code index}, or throws {@link IllegalStateException} when not yet set.
     */
    @ForceInline
    public float get(int index) {
        Objects.checkIndex(index, encoded.length);
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) index * Unsafe.ARRAY_LONG_INDEX_SCALE);
        long e = U.getLongAcquire(encoded, offset);
        if (e == 0L) throw new IllegalStateException("StableFloatArray element not initialized: " + index);
        return Float.intBitsToFloat((int) e);
    }

    /**
     * Returns whether the value has been published.
     */
    @ForceInline
    public boolean isSet(int index) {
        Objects.checkIndex(index, encoded.length);
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) index * Unsafe.ARRAY_LONG_INDEX_SCALE);
        return U.getLongAcquire(encoded, offset) != 0L;
    }

    /**
     * Publishes a value once. Later calls fail.
     */
    @ForceInline
    public void setOnce(int index, float value) {
        Objects.checkIndex(index, encoded.length);
        if (encoded[index] != 0L) throw new IllegalStateException("StableFloatArray element already set: " + index);
        setOnceSlow(index, value);
    }

    private synchronized void setOnceSlow(int index, float value) {
        if (encoded[index] != 0L) throw new IllegalStateException("StableFloatArray element already set: " + index);
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) index * Unsafe.ARRAY_LONG_INDEX_SCALE);
        U.putLongRelease(encoded, offset, (Float.floatToRawIntBits(value) & 0xFFFF_FFFFL) | (1L << 32));
    }

    /**
     * Returns the current value, or computes and publishes one if needed.
     */
    @ForceInline
    public float orElseSet(int index, Supplier<Float> supplier) {
        if (supplier == null) throw new IllegalArgumentException("supplier is null");
        Objects.checkIndex(index, encoded.length);
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) index * Unsafe.ARRAY_LONG_INDEX_SCALE);
        long e = U.getLongAcquire(encoded, offset);
        if (e != 0L) {
            return Float.intBitsToFloat((int) e);
        }
        return computeSlow(index, supplier);
    }

    private synchronized float computeSlow(int index, Supplier<Float> supplier) {
        long e = encoded[index];
        if (e != 0L) return Float.intBitsToFloat((int) e);
        float v = Objects.requireNonNull(supplier.get(), "supplier returned null");
        if (encoded[index] != 0L) {
            throw new IllegalStateException("StableFloatArray element already set during supplier computation: " + index);
        }
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) index * Unsafe.ARRAY_LONG_INDEX_SCALE);
        U.putLongRelease(encoded, offset, (Float.floatToRawIntBits(v) & 0xFFFF_FFFFL) | (1L << 32));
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
