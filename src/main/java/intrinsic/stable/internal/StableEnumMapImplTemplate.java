package intrinsic.stable.internal;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.util.function.Supplier;
import jdk.internal.misc.Unsafe;

public final class StableEnumMapImplTemplate {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final Object NULL = new Object();
    @Stable
    private final Object[] values;

    public StableEnumMapImplTemplate(int size) {
        if (size < 0) throw new IllegalArgumentException("size < 0");
        this.values = new Object[size];
    }

    @ForceInline
    public Object get(int ordinal) {
        Object v = values[ordinal];
        if (v == null) return null;
        U.loadFence();
        return v == NULL ? null : v;
    }

    @ForceInline
    public boolean isSet(int ordinal) {
        boolean set = values[ordinal] != null;
        if (set) {
            U.loadFence();
        }
        return set;
    }

    @ForceInline
    public void putOnce(int ordinal, Object value) {
        if (values[ordinal] != null) throw new IllegalStateException("StableEnumMap key already set: " + ordinal);
        putOnceSlow(ordinal, value);
    }

    private synchronized void putOnceSlow(int ordinal, Object value) {
        if (values[ordinal] != null) throw new IllegalStateException("StableEnumMap key already set: " + ordinal);
        long offset = Unsafe.ARRAY_OBJECT_BASE_OFFSET + ((long) ordinal * Unsafe.ARRAY_OBJECT_INDEX_SCALE);
        U.putReferenceRelease(values, offset, (value == null) ? NULL : value);
    }

    @ForceInline
    public Object orElseSet(int ordinal, Object supplier) {
        Object v = values[ordinal];
        if (v != null) {
            U.loadFence();
            return v == NULL ? null : v;
        }
        return computeSlow(ordinal, (Supplier<?>) supplier);
    }

    private synchronized Object computeSlow(int ordinal, Supplier<?> supplier) {
        Object v = values[ordinal];
        if (v != null) return v == NULL ? null : v;
        Object computed = supplier.get();
        long offset = Unsafe.ARRAY_OBJECT_BASE_OFFSET + ((long) ordinal * Unsafe.ARRAY_OBJECT_INDEX_SCALE);
        U.putReferenceRelease(values, offset, (computed == null) ? NULL : computed);
        return computed;
    }
}
