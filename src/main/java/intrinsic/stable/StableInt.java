package intrinsic.stable;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.IntSupplier;
import jdk.internal.misc.Unsafe;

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

    public StableInt() {
    }

    @ForceInline
    public int get() {
        long e = encoded;
        if (e == 0L) {
            throw new IllegalStateException("StableInt not initialized");
        }
        return (int) e;
    }

    @ForceInline
    public int getAcquire() {
        long e = U.getLongAcquire(this, ENCODED_OFFSET);
        if (e == 0L) {
            throw new IllegalStateException("StableInt not initialized");
        }
        return (int) e;
    }

    @ForceInline
    public boolean isSet() {
        return U.getLongAcquire(this, ENCODED_OFFSET) != 0L;
    }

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
        long e = encoded;
        if (e != 0L) {
            return (int) e;
        }
        int v = supplier.getAsInt();
        U.putLongRelease(this, ENCODED_OFFSET, (v & 0xFFFF_FFFFL) | (1L << 32));
        return v;
    }

    public MethodHandle asMethodHandle() {
        return getterHandle();
    }

    public MethodHandle getterHandle() {
        return GET.bindTo(this);
    }
}
