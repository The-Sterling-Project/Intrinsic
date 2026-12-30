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
 * A fixed size object array where each slot can be published once.
 */
public final class StableObjectArray<T> {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final Object NULL = new Object();
    private static final MethodHandle GET;

    static {
        try {
            GET = MethodHandles.lookup().findVirtual(StableObjectArray.class, "get", MethodType.methodType(Object.class, int.class));
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    @Stable
    private final Object[] values;

    /**
     * Creates a new instance.
     */
    public StableObjectArray(int length) {
        if (length < 0) throw new IllegalArgumentException("length < 0");
        this.values = new Object[length];
    }

    /**
     * Returns the number of elements.
     */
    @ForceInline
    public int length() {
        return values.length;
    }

    /**
     * Returns the stored value at {@code index}, or throws {@link IllegalStateException} when not yet set.
     */
    @ForceInline
    @SuppressWarnings("unchecked")
    public T get(int index) {
        Objects.checkIndex(index, values.length);
        long offset = Unsafe.ARRAY_OBJECT_BASE_OFFSET + ((long) index * Unsafe.ARRAY_OBJECT_INDEX_SCALE);
        Object v = U.getReferenceAcquire(values, offset);
        if (v == null) throw new IllegalStateException("StableObjectArray element not initialized: " + index);
        return v == NULL ? null : (T) v;
    }

    /**
     * Returns whether the value has been published.
     */
    @ForceInline
    public boolean isSet(int index) {
        Objects.checkIndex(index, values.length);
        long offset = Unsafe.ARRAY_OBJECT_BASE_OFFSET + ((long) index * Unsafe.ARRAY_OBJECT_INDEX_SCALE);
        return U.getReferenceAcquire(values, offset) != null;
    }

    /**
     * Publishes a value once. Later calls fail.
     */
    @ForceInline
    public void setOnce(int index, T value) {
        Objects.checkIndex(index, values.length);
        if (values[index] != null) throw new IllegalStateException("StableObjectArray element already set: " + index);
        setOnceSlow(index, value);
    }

    private synchronized void setOnceSlow(int index, T value) {
        if (values[index] != null) throw new IllegalStateException("StableObjectArray element already set: " + index);
        long offset = Unsafe.ARRAY_OBJECT_BASE_OFFSET + ((long) index * Unsafe.ARRAY_OBJECT_INDEX_SCALE);
        U.putReferenceRelease(values, offset, (value == null) ? NULL : value);
    }

    /**
     * Returns the current value, or computes and publishes one if needed.
     */
    @ForceInline
    @SuppressWarnings("unchecked")
    public T orElseSet(int index, Supplier<? extends T> supplier) {
        if (supplier == null) throw new IllegalArgumentException("supplier is null");
        Objects.checkIndex(index, values.length);
        long offset = Unsafe.ARRAY_OBJECT_BASE_OFFSET + ((long) index * Unsafe.ARRAY_OBJECT_INDEX_SCALE);
        Object v = U.getReferenceAcquire(values, offset);
        if (v != null) {
            return v == NULL ? null : (T) v;
        }
        return computeSlow(index, supplier);
    }

    @SuppressWarnings("unchecked")
    private synchronized T computeSlow(int index, Supplier<? extends T> supplier) {
        Object v = values[index];
        if (v != null) return v == NULL ? null : (T) v;
        T computed = supplier.get();
        if (values[index] != null) {
            throw new IllegalStateException("StableObjectArray element already set during supplier computation: " + index);
        }
        long offset = Unsafe.ARRAY_OBJECT_BASE_OFFSET + ((long) index * Unsafe.ARRAY_OBJECT_INDEX_SCALE);
        U.putReferenceRelease(values, offset, (computed == null) ? NULL : computed);
        return computed;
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
