package intrinsic.stable;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.IntSupplier;
import jdk.internal.misc.Unsafe;

/**
 * An int value that can be published once and then read as a stable value.
 */
public final class StableInt {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final long ENCODED_OFFSET = U.objectFieldOffset(StableInt.class, "encoded");
    private static final MethodHandle GET;

    static {
        try {
            GET = MethodHandles.lookup().findVirtual(StableInt.class, "get", MethodType.methodType(int.class));
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    @Stable
    private long encoded;

    /**
     * Creates an unset stable int value.
     */
    public StableInt() {
    }

    /**
     * Returns the published value.
     *
     * @return the published int value
     * @throws IllegalStateException if no value has been published
     */
    @ForceInline
    public int get() {
        long e = U.getLongAcquire(this, ENCODED_OFFSET);
        if (e == 0L) {
            throw new IllegalStateException("StableInt not initialized");
        }
        return (int) e;
    }

    /**
     * Returns the published value using acquire semantics.
     *
     * @return the published int value
     * @throws IllegalStateException if no value has been published
     */
    @ForceInline
    public int getAcquire() {
        long e = U.getLongAcquire(this, ENCODED_OFFSET);
        if (e == 0L) {
            throw new IllegalStateException("StableInt not initialized");
        }
        return (int) e;
    }

    /**
     * Returns whether a value has been published.
     *
     * @return {@code true} if a value has been published
     */
    @ForceInline
    public boolean isSet() {
        return U.getLongAcquire(this, ENCODED_OFFSET) != 0L;
    }

    /**
     * Publishes a value once.
     *
     * @param value the value to publish
     * @throws IllegalStateException if a value has already been published
     */
    @ForceInline
    public void setOnce(int value) {
        if (encoded != 0L) {
            throw new IllegalStateException("StableInt already set");
        }
        setOnceSlow(value);
    }

    private synchronized void setOnceSlow(int value) {
        if (encoded != 0L) {
            throw new IllegalStateException("StableInt already set");
        }
        U.putLongRelease(this, ENCODED_OFFSET, (value & 0xFFFF_FFFFL) | (1L << 32));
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
    public int orElseSet(IntSupplier supplier) {
        if (supplier == null) throw new IllegalArgumentException("supplier is null");
        long e = U.getLongAcquire(this, ENCODED_OFFSET);
        if (e != 0L) {
            return (int) e;
        }
        return computeSlow(supplier);
    }

    private synchronized int computeSlow(IntSupplier supplier) {
        long e = U.getLongAcquire(this, ENCODED_OFFSET);
        if (e != 0L) {
            return (int) e;
        }
        int v = supplier.getAsInt();
        if (encoded != 0L) {
            throw new IllegalStateException("StableInt already set during supplier computation");
        }
        U.putLongRelease(this, ENCODED_OFFSET, (v & 0xFFFF_FFFFL) | (1L << 32));
        return v;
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
