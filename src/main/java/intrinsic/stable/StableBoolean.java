package intrinsic.stable;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.BooleanSupplier;
import jdk.internal.misc.Unsafe;

/**
 * A boolean value that can be published once and then read as a stable value.
 */
public final class StableBoolean {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final long ENCODED_OFFSET = U.objectFieldOffset(StableBoolean.class, "encoded");
    private static final MethodHandle GET;

    static {
        try {
            GET = MethodHandles.lookup().findVirtual(StableBoolean.class, "get", MethodType.methodType(boolean.class));
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    @Stable
    private int encoded;

    /**
     * Creates a new instance.
     */
    public StableBoolean() {
    }

    /**
     * Returns the stored value, or throws {@link IllegalStateException} when not yet set.
     */
    @ForceInline
    public boolean get() {
        int e = U.getIntAcquire(this, ENCODED_OFFSET);
        if (e == 0) {
            throw new IllegalStateException("StableBoolean not initialized");
        }
        return e == 2;
    }

    /**
     * Returns whether the value has been published.
     */
    @ForceInline
    public boolean isSet() {
        return U.getIntAcquire(this, ENCODED_OFFSET) != 0;
    }

    /**
     * Publishes a value once. Later calls fail.
     */
    @ForceInline
    public void setOnce(boolean value) {
        if (encoded != 0) {
            throw new IllegalStateException("StableBoolean already set");
        }
        setOnceSlow(value);
    }

    private synchronized void setOnceSlow(boolean value) {
        if (encoded != 0) {
            throw new IllegalStateException("StableBoolean already set");
        }
        U.putIntRelease(this, ENCODED_OFFSET, value ? 2 : 1);
    }

    /**
     * Returns the current value, or computes and publishes one if needed.
     */
    @ForceInline
    public boolean orElseSet(BooleanSupplier supplier) {
        if (supplier == null) throw new IllegalArgumentException("supplier is null");
        int e = U.getIntAcquire(this, ENCODED_OFFSET);
        if (e != 0) {
            return e == 2;
        }
        return computeSlow(supplier);
    }

    private synchronized boolean computeSlow(BooleanSupplier supplier) {
        int e = encoded;
        if (e != 0) {
            return e == 2;
        }
        boolean v = supplier.getAsBoolean();
        if (encoded != 0) {
            throw new IllegalStateException("StableBoolean already set during supplier computation");
        }
        U.putIntRelease(this, ENCODED_OFFSET, v ? 2 : 1);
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
