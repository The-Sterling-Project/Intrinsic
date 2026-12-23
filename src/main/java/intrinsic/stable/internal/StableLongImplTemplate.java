package intrinsic.stable.internal;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandles;
import java.util.function.LongSupplier;
import jdk.internal.misc.Unsafe;

public final class StableLongImplTemplate {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final long SET_OFFSET = U.objectFieldOffset(MethodHandles.lookup().lookupClass(), "set");

    @Stable
    private long hi;
    @Stable
    private long lo;
    @Stable
    private int set;

    @ForceInline
    public long get() {
        if (set == 0) {
            throw new IllegalStateException("StableLong not initialized");
        }
        U.loadFence();
        return ((hi & 0xFFFF_FFFFL) << 32) | (lo & 0xFFFF_FFFFL);
    }

    @ForceInline
    public boolean isSet() {
        boolean s = set != 0;
        if (s) {
            U.loadFence();
        }
        return s;
    }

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
        hi = (value >>> 32) & 0xFFFF_FFFFL;
        lo = value & 0xFFFF_FFFFL;
        U.putIntRelease(this, SET_OFFSET, 1);
    }

    @ForceInline
    public long orElseSet(Object supplier) {
        if (set != 0) {
            U.loadFence();
            return ((hi & 0xFFFF_FFFFL) << 32) | (lo & 0xFFFF_FFFFL);
        }
        return computeSlow((LongSupplier) supplier);
    }

    private synchronized long computeSlow(LongSupplier supplier) {
        if (set != 0) {
            U.loadFence();
            return ((hi & 0xFFFF_FFFFL) << 32) | (lo & 0xFFFF_FFFFL);
        }
        long v = supplier.getAsLong();
        hi = (v >>> 32) & 0xFFFF_FFFFL;
        lo = v & 0xFFFF_FFFFL;
        U.putIntRelease(this, SET_OFFSET, 1);
        return v;
    }
}
