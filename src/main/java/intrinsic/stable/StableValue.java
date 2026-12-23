package intrinsic.stable;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.Supplier;
import jdk.internal.misc.Unsafe;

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

    public StableValue() {
    }

    @ForceInline
    @SuppressWarnings("unchecked")
    public T get() {
        Object v = value;
        if (v == null) {
            throw new IllegalStateException("StableValue not initialized");
        }
        return v == NULL ? null : (T) v;
    }

    @ForceInline
    @SuppressWarnings("unchecked")
    public T getAcquire() {
        Object v = U.getReferenceAcquire(this, VALUE_OFFSET);
        if (v == null) {
            throw new IllegalStateException("StableValue not initialized");
        }
        return v == NULL ? null : (T) v;
    }

    @ForceInline
    public boolean isSet() {
        return U.getReferenceAcquire(this, VALUE_OFFSET) != null;
    }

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
        Object v = value;
        if (v != null) {
            return v == NULL ? null : (T) v;
        }
        T computed = supplier.get();
        U.putReferenceRelease(this, VALUE_OFFSET, (computed == null) ? NULL : computed);
        return computed;
    }

    public MethodHandle asMethodHandle() {
        return getterHandle();
    }

    public MethodHandle getterHandle() {
        return GET.bindTo(this);
    }
}
