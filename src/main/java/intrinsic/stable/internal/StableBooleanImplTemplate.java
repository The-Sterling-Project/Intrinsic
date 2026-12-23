package intrinsic.stable.internal;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandles;
import java.util.function.BooleanSupplier;
import jdk.internal.misc.Unsafe;

public final class StableBooleanImplTemplate {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final long ENCODED_OFFSET = U.objectFieldOffset(MethodHandles.lookup().lookupClass(), "encoded");

    @Stable
    private int encoded;

    @ForceInline
    public boolean get() {
        int e = encoded;
        if (e == 0) {
            throw new IllegalStateException("StableBoolean not initialized");
        }
        U.loadFence();
        return e == 2;
    }

    @ForceInline
    public boolean isSet() {
        boolean set = encoded != 0;
        if (set) {
            U.loadFence();
        }
        return set;
    }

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

    @ForceInline
    public boolean orElseSet(Object supplier) {
        int e = encoded;
        if (e != 0) {
            U.loadFence();
            return e == 2;
        }
        return computeSlow((BooleanSupplier) supplier);
    }

    private synchronized boolean computeSlow(BooleanSupplier supplier) {
        int e = encoded;
        if (e != 0) {
            return e == 2;
        }
        boolean v = supplier.getAsBoolean();
        U.putIntRelease(this, ENCODED_OFFSET, v ? 2 : 1);
        return v;
    }
}
