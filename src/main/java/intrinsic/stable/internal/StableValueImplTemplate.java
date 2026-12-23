package intrinsic.stable.internal;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandles;
import java.util.function.Supplier;
import jdk.internal.misc.Unsafe;

public final class StableValueImplTemplate {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final long VALUE_OFFSET = U.objectFieldOffset(MethodHandles.lookup().lookupClass(), "value");
    private static final Object NULL = new Object();

    @Stable
    private Object value;

    @ForceInline
    public Object get() {
        Object v = value;
        if (v == null) {
            throw new IllegalStateException("StableValue not initialized");
        }
        U.loadFence();
        return v == NULL ? null : v;
    }

    @ForceInline
    public boolean isSet() {
        boolean set = value != null;
        if (set) {
            U.loadFence();
        }
        return set;
    }

    @ForceInline
    public void setOnce(Object v) {
        if (value != null) {
            throw new IllegalStateException("StableValue already set");
        }
        setOnceSlow(v);
    }

    private synchronized void setOnceSlow(Object v) {
        if (value != null) {
            throw new IllegalStateException("StableValue already set");
        }
        U.putReferenceRelease(this, VALUE_OFFSET, (v == null) ? NULL : v);
    }

    @ForceInline
    public Object orElseSet(Object supplier) {
        Object v = value;
        if (v != null) {
            U.loadFence();
            return v == NULL ? null : v;
        }
        return computeSlow((Supplier<?>) supplier);
    }

    private synchronized Object computeSlow(Supplier<?> supplier) {
        Object v = value;
        if (v != null) {
            return v == NULL ? null : v;
        }
        Object computed = supplier.get();
        U.putReferenceRelease(this, VALUE_OFFSET, (computed == null) ? NULL : computed);
        return computed;
    }
}
