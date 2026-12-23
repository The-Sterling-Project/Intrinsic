package intrinsic.stable;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.DoubleSupplier;
import jdk.internal.misc.Unsafe;

public final class StableDouble {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final long SET_OFFSET = U.objectFieldOffset(StableDouble.class, "set");
    private static final MethodHandle GET;

    static {
        try {
            GET = MethodHandles.lookup().findVirtual(StableDouble.class, "get", MethodType.methodType(double.class));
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

    public StableDouble() {
    }

    @ForceInline
    public double get() {
        if (U.getIntAcquire(this, SET_OFFSET) == 0) {
            throw new IllegalStateException("StableDouble not initialized");
        }
        long bits = (((long) hi) << 32) | (lo & 0xFFFF_FFFFL);
        return Double.longBitsToDouble(bits);
    }

    @ForceInline
    public boolean isSet() {
        return U.getIntAcquire(this, SET_OFFSET) != 0;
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
        hi = (int) (bits >>> 32);
        lo = (int) bits;
        U.putIntRelease(this, SET_OFFSET, 1);
    }

    @ForceInline
    public double orElseSet(DoubleSupplier supplier) {
        if (supplier == null) throw new IllegalArgumentException("supplier is null");
        if (U.getIntAcquire(this, SET_OFFSET) != 0) {
            long bits = (((long) hi) << 32) | (lo & 0xFFFF_FFFFL);
            return Double.longBitsToDouble(bits);
        }
        return computeSlow(supplier);
    }

    private synchronized double computeSlow(DoubleSupplier supplier) {
        if (U.getIntAcquire(this, SET_OFFSET) != 0) {
            long bits = (((long) hi) << 32) | (lo & 0xFFFF_FFFFL);
            return Double.longBitsToDouble(bits);
        }
        double v = supplier.getAsDouble();
        long bits = Double.doubleToRawLongBits(v);
        hi = (int) (bits >>> 32);
        lo = (int) bits;
        U.putIntRelease(this, SET_OFFSET, 1);
        return v;
    }

    public MethodHandle asMethodHandle() {
        return getterHandle();
    }

    public MethodHandle getterHandle() {
        return GET.bindTo(this);
    }
}
