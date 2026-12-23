package intrinsic.stable;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.Supplier;
import jdk.internal.misc.Unsafe;

public final class StableFloat {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final long ENCODED_OFFSET = U.objectFieldOffset(StableFloat.class, "encoded");
    private static final MethodHandle GET;

    static {
        try {
            GET = MethodHandles.lookup().findVirtual(StableFloat.class, "get", MethodType.methodType(float.class));
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    @Stable
    private long encoded;

    public StableFloat() {
    }

    @ForceInline
    public float get() {
        long e = U.getLongAcquire(this, ENCODED_OFFSET);
        if (e == 0L) {
            throw new IllegalStateException("StableFloat not initialized");
        }
        return Float.intBitsToFloat((int) e);
    }

    @ForceInline
    public boolean isSet() {
        return U.getLongAcquire(this, ENCODED_OFFSET) != 0L;
    }

    @ForceInline
    public void setOnce(float value) {
        if (encoded != 0L) {
            throw new IllegalStateException("StableFloat already set");
        }
        setOnceSlow(value);
    }

    private synchronized void setOnceSlow(float value) {
        if (encoded != 0L) {
            throw new IllegalStateException("StableFloat already set");
        }
        U.putLongRelease(this, ENCODED_OFFSET, (Float.floatToRawIntBits(value) & 0xFFFF_FFFFL) | (1L << 32));
    }

    @ForceInline
    public float orElseSet(Supplier<Float> supplier) {
        if (supplier == null) throw new IllegalArgumentException("supplier is null");
        long e = U.getLongAcquire(this, ENCODED_OFFSET);
        if (e != 0L) {
            return Float.intBitsToFloat((int) e);
        }
        return computeSlow(supplier);
    }

    private synchronized float computeSlow(Supplier<Float> supplier) {
        long e = encoded;
        if (e != 0L) {
            return Float.intBitsToFloat((int) e);
        }
        float v = supplier.get();
        U.putLongRelease(this, ENCODED_OFFSET, (Float.floatToRawIntBits(v) & 0xFFFF_FFFFL) | (1L << 32));
        return v;
    }

    public MethodHandle asMethodHandle() {
        return getterHandle();
    }

    public MethodHandle getterHandle() {
        return GET.bindTo(this);
    }
}
