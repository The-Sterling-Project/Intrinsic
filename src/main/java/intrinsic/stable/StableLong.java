package intrinsic.stable;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.LongSupplier;
import jdk.internal.misc.Unsafe;

/**
 * A long value that can be published once and then read as a stable value.
 */
public final class StableLong {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final long SET_OFFSET = U.objectFieldOffset(StableLong.class, "set");
    private static final MethodHandle GET;

    static {
        try {
            GET = MethodHandles.lookup().findVirtual(StableLong.class, "get", MethodType.methodType(long.class));
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    @Stable
    private int hi;
    @Stable
    private int lo;
    @Stable
    private int set;

    /**
     * Creates a new instance.
     */
    public StableLong() {
    }

    /**
     * Returns the stored value, or throws {@link IllegalStateException} when not yet set.
     */
    @ForceInline
    public long get() {
        if (U.getIntAcquire(this, SET_OFFSET) == 0) {
            throw new IllegalStateException("StableLong not initialized");
        }
        return (((long) hi) << 32) | (lo & 0xFFFF_FFFFL);
    }

    /**
     * Returns whether the value has been published.
     */
    @ForceInline
    public boolean isSet() {
        return U.getIntAcquire(this, SET_OFFSET) != 0;
    }

    /**
     * Publishes a value once. Later calls fail.
     */
    @ForceInline
    public void setOnce(long value) {
        if (set != 0) {
            throw new IllegalStateException("StableLong already set");
        }
        setOnceSlow(value);
    }

    private synchronized void setOnceSlow(long value) {
        if (set != 0) {
            throw new IllegalStateException("StableLong already set");
        }
        hi = (int) (value >>> 32);
        lo = (int) value;
        U.putIntRelease(this, SET_OFFSET, 1);
    }

    /**
     * Returns the current value, or computes and publishes one if needed.
     */
    @ForceInline
    public long orElseSet(LongSupplier supplier) {
        if (supplier == null) throw new IllegalArgumentException("supplier is null");
        if (U.getIntAcquire(this, SET_OFFSET) != 0) {
            return (((long) hi) << 32) | (lo & 0xFFFF_FFFFL);
        }
        return computeSlow(supplier);
    }

    private synchronized long computeSlow(LongSupplier supplier) {
        if (U.getIntAcquire(this, SET_OFFSET) != 0) {
            return (((long) hi) << 32) | (lo & 0xFFFF_FFFFL);
        }
        long v = supplier.getAsLong();
        if (set != 0) {
            throw new IllegalStateException("StableLong already set during supplier computation");
        }
        hi = (int) (v >>> 32);
        lo = (int) v;
        U.putIntRelease(this, SET_OFFSET, 1);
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
