package intrinsic.stable.internal;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.util.function.Supplier;
import jdk.internal.misc.Unsafe;

public final class StableObjectArrayImplTemplate {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final Object NULL = new Object();
    @Stable
    private final Object[] values;

    public StableObjectArrayImplTemplate(int length) {
        if (length < 0) throw new IllegalArgumentException("length < 0");
        this.values = new Object[length];
    }

    @ForceInline
    public int length() { return values.length; }

    @ForceInline
    public Object get(int index) {
        Object v = values[index];
        if (v == null) throw new IllegalStateException("StableObjectArray element not initialized: " + index);
        U.loadFence();
        return v == NULL ? null : v;
    }

    @ForceInline
    public boolean isSet(int index) {
        boolean set = values[index] != null;
        if (set) {
            U.loadFence();
        }
        return set;
    }

    @ForceInline
    public void setOnce(int index, Object value) {
        if (values[index] != null) throw new IllegalStateException("StableObjectArray element already set: " + index);
        setOnceSlow(index, value);
    }

    private synchronized void setOnceSlow(int index, Object value) {
        if (values[index] != null) throw new IllegalStateException("StableObjectArray element already set: " + index);
        long offset = Unsafe.ARRAY_OBJECT_BASE_OFFSET + ((long) index * Unsafe.ARRAY_OBJECT_INDEX_SCALE);
        U.putReferenceRelease(values, offset, (value == null) ? NULL : value);
    }

    @ForceInline
    public Object orElseSet(int index, Object supplier) {
        Object v = values[index];
        if (v != null) {
            U.loadFence();
            return v == NULL ? null : v;
        }
        return computeSlow(index, (Supplier<?>) supplier);
    }

    private synchronized Object computeSlow(int index, Supplier<?> supplier) {
        Object v = values[index];
        if (v != null) return v == NULL ? null : v;
        Object computed = supplier.get();
        long offset = Unsafe.ARRAY_OBJECT_BASE_OFFSET + ((long) index * Unsafe.ARRAY_OBJECT_INDEX_SCALE);
        U.putReferenceRelease(values, offset, (computed == null) ? NULL : computed);
        return computed;
    }
}
