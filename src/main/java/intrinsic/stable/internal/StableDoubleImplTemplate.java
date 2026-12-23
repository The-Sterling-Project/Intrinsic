package intrinsic.stable.internal;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandles;
import java.util.function.DoubleSupplier;
import jdk.internal.misc.Unsafe;

public final class StableDoubleImplTemplate {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final long SET_OFFSET = U.objectFieldOffset(MethodHandles.lookup().lookupClass(), "set");

    @Stable
    private long hi;
    @Stable
    private long lo;
    @Stable
    private int set;

    @ForceInline
    public double get() {
        if (set == 0) {
            throw new IllegalStateException("StableDouble not initialized");
        }
        U.loadFence();
        long bits = ((hi & 0xFFFF_FFFFL) << 32) | (lo & 0xFFFF_FFFFL);
        return Double.longBitsToDouble(bits);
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
    public void setOnce(double value) {
        if (set != 0) {
            throw new IllegalStateException("StableDouble already set");
        }
        setOnceSlow(value);
    }

    private synchronized void setOnceSlow(double value) {
        if (set != 0) {
            throw new IllegalStateException("StableDouble already set");
        }
        long bits = Double.doubleToRawLongBits(value);
        hi = (bits >>> 32) & 0xFFFF_FFFFL;
        lo = bits & 0xFFFF_FFFFL;
        U.putIntRelease(this, SET_OFFSET, 1);
    }

    @ForceInline
    public double orElseSet(Object supplier) {
        if (set != 0) {
            U.loadFence();
            long bits = ((hi & 0xFFFF_FFFFL) << 32) | (lo & 0xFFFF_FFFFL);
            return Double.longBitsToDouble(bits);
        }
        return computeSlow((DoubleSupplier) supplier);
    }

    private synchronized double computeSlow(DoubleSupplier supplier) {
        if (set != 0) {
            U.loadFence();
            long bits = ((hi & 0xFFFF_FFFFL) << 32) | (lo & 0xFFFF_FFFFL);
            return Double.longBitsToDouble(bits);
        }
        double v = supplier.getAsDouble();
        long bits = Double.doubleToRawLongBits(v);
        hi = (bits >>> 32) & 0xFFFF_FFFFL;
        lo = bits & 0xFFFF_FFFFL;
        U.putIntRelease(this, SET_OFFSET, 1);
        return v;
    }
}
