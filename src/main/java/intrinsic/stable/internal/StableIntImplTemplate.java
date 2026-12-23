package intrinsic.stable.internal;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandles;
import java.util.function.IntSupplier;
import jdk.internal.misc.Unsafe;

public final class StableIntImplTemplate {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final long ENCODED_OFFSET = U.objectFieldOffset(MethodHandles.lookup().lookupClass(), "encoded");

    @Stable
    private long encoded;

    @ForceInline
    public int get() {
        long e = encoded;
        if (e == 0L) {
            throw new IllegalStateException("StableInt not initialized");
        }
        U.loadFence();
        return (int) e;
    }

    @ForceInline
    public boolean isSet() {
        boolean set = encoded != 0L;
        if (set) {
            U.loadFence();
        }
        return set;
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
    public int orElseSet(Object supplier) {
        long e = encoded;
        if (e != 0L) {
            U.loadFence();
            return (int) e;
        }
        return computeSlow((IntSupplier) supplier);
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
}
