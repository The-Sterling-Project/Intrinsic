package intrinsic.stable;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.Supplier;
import jdk.internal.misc.Unsafe;

/**
 * An object reference that can be published once and then read as a stable value.
 *
 * @param <T> the value type
 */
public final class StableValue<T> {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final long VALUE_OFFSET = U.objectFieldOffset(StableValue.class, "value");
    private static final Object NULL = new Object();
    private static final MethodHandle GET;

    static {
        try {
            GET = MethodHandles.lookup().findVirtual(StableValue.class, "get", MethodType.methodType(Object.class));
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    @Stable
    private Object value;

    /**
     * Creates an unset stable value.
     */
    public StableValue() {
    }

    /**
     * Returns the published value.
     *
     * @return the published value, which may be {@code null}
     * @throws IllegalStateException if no value has been published
     */
    @ForceInline
    @SuppressWarnings("unchecked")
    public T get() {
        Object v = U.getReferenceAcquire(this, VALUE_OFFSET);
        if (v == null) {
            throw new IllegalStateException("StableValue not initialized");
        }
        return v == NULL ? null : (T) v;
    }

    /**
     * Returns the published value using acquire semantics.
     *
     * @return the published value, which may be {@code null}
     * @throws IllegalStateException if no value has been published
     */
    @ForceInline
    @SuppressWarnings("unchecked")
    public T getAcquire() {
        Object v = U.getReferenceAcquire(this, VALUE_OFFSET);
        if (v == null) {
            throw new IllegalStateException("StableValue not initialized");
        }
        return v == NULL ? null : (T) v;
    }

    /**
     * Returns whether a value has been published.
     *
     * @return {@code true} if a value has been published
     */
    @ForceInline
    public boolean isSet() {
        return U.getReferenceAcquire(this, VALUE_OFFSET) != null;
    }

    /**
     * Publishes a value once.
     *
     * @param value the value to publish
     * @throws IllegalStateException if a value has already been published
     */
    @ForceInline
    public void setOnce(T value) {
        if (this.value != null) {
            throw new IllegalStateException("StableValue already set");
        }
        setOnceSlow(value);
    }

    private synchronized void setOnceSlow(T v) {
        if (value != null) {
            throw new IllegalStateException("StableValue already set");
        }
        U.putReferenceRelease(this, VALUE_OFFSET, (v == null) ? NULL : v);
    }

    /**
     * Returns the published value, computing and publishing one if needed.
     *
     * @param supplier supplier used when no value has been published yet
     * @return the published value
     * @throws IllegalArgumentException if {@code supplier} is {@code null}
     * @throws IllegalStateException if publication conflicts during supplier computation
     */
    @ForceInline
    @SuppressWarnings("unchecked")
    public T orElseSet(Supplier<? extends T> supplier) {
        if (supplier == null) throw new IllegalArgumentException("supplier is null");
        Object v = U.getReferenceAcquire(this, VALUE_OFFSET);
        if (v != null) {
            return v == NULL ? null : (T) v;
        }
        return computeSlow(supplier);
    }

    @SuppressWarnings("unchecked")
    private synchronized T computeSlow(Supplier<? extends T> supplier) {
        Object v = U.getReferenceAcquire(this, VALUE_OFFSET);
        if (v != null) {
            return v == NULL ? null : (T) v;
        }
        T computed = supplier.get();
        if (value != null) {
            throw new IllegalStateException("StableValue already set during supplier computation");
        }
        U.putReferenceRelease(this, VALUE_OFFSET, (computed == null) ? NULL : computed);
        return computed;
    }

    /**
     * Returns a method handle to {@link #get()} bound to this instance.
     *
     * @return a bound getter method handle
     */
    public MethodHandle asMethodHandle() {
        return getterHandle();
    }

    /**
     * Returns a method handle to {@link #get()} bound to this instance.
     *
     * @return a bound getter method handle
     */
    public MethodHandle getterHandle() {
        return GET.bindTo(this);
    }
}
