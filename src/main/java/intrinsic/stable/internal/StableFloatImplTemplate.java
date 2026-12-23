package intrinsic.stable.internal;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandles;
import java.util.function.Supplier;
import jdk.internal.misc.Unsafe;

public final class StableFloatImplTemplate {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final long ENCODED_OFFSET = U.objectFieldOffset(MethodHandles.lookup().lookupClass(), "encoded");

    @Stable
    private long encoded;

    @ForceInline
    public float get() {
        long e = encoded;
        if (e == 0L) {
            throw new IllegalStateException("StableFloat not initialized");
        }
        U.loadFence();
        return Float.intBitsToFloat((int) e);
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
    public float orElseSet(Object supplier) {
        long e = encoded;
        if (e != 0L) {
            U.loadFence();
            return Float.intBitsToFloat((int) e);
        }
        return computeSlow(supplier);
    }

    @SuppressWarnings("unchecked")
    private synchronized float computeSlow(Object supplier) {
        long e = encoded;
        if (e != 0L) {
            return Float.intBitsToFloat((int) e);
        }
        float v = ((Supplier<Float>) supplier).get();
        U.putLongRelease(this, ENCODED_OFFSET, (Float.floatToRawIntBits(v) & 0xFFFF_FFFFL) | (1L << 32));
        return v;
    }
}
