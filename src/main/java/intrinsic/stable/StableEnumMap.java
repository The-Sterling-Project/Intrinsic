package intrinsic.stable;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Objects;
import java.util.function.Supplier;
import jdk.internal.misc.Unsafe;

/**
 * A map from enum keys to values where each key can be bound once.
 */
public final class StableEnumMap<E extends Enum<E>, V> {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final Object NULL = new Object();
    private static final MethodHandle GET_BY_ORDINAL;

    static {
        try {
            GET_BY_ORDINAL = MethodHandles.lookup().findVirtual(
                    StableEnumMap.class, "getByOrdinal", MethodType.methodType(Object.class, int.class));
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    @Stable
    private final Object[] values;
    private final Class<E> enumType;

    /**
     * Creates a new instance.
     */
    public StableEnumMap(Class<E> enumType) {
        if (enumType == null) throw new IllegalArgumentException("enumType is null");
        this.enumType = enumType;
        E[] constants = enumType.getEnumConstants();
        if (constants == null) throw new IllegalArgumentException("Not an enum: " + enumType);
        this.values = new Object[constants.length];
    }

    private int ordinal(E key) {
        if (key == null) throw new IllegalArgumentException("key is null");
        if (key.getDeclaringClass() != enumType) throw new IllegalArgumentException("Wrong enum type");
        return key.ordinal();
    }

    @ForceInline
    private Object getByOrdinal(int ordinal) {
        Objects.checkIndex(ordinal, values.length);
        long offset = Unsafe.ARRAY_OBJECT_BASE_OFFSET + ((long) ordinal * Unsafe.ARRAY_OBJECT_INDEX_SCALE);
        Object v = U.getReferenceAcquire(values, offset);
        return v == NULL ? null : v;
    }

    /**
     * Returns the stored value for {@code key}, or {@code null} when not yet set.
     */
    @ForceInline
    @SuppressWarnings("unchecked")
    public V get(E key) {
        return (V) getByOrdinal(ordinal(key));
    }

    /**
     * Returns whether the value has been published.
     */
    @ForceInline
    public boolean isSet(E key) {
        int ord = ordinal(key);
        Objects.checkIndex(ord, values.length);
        long offset = Unsafe.ARRAY_OBJECT_BASE_OFFSET + ((long) ord * Unsafe.ARRAY_OBJECT_INDEX_SCALE);
        return U.getReferenceAcquire(values, offset) != null;
    }

    /**
     * Publishes a value once for the given key. Later calls fail.
     */
    @ForceInline
    public void putOnce(E key, V value) {
        int ord = ordinal(key);
        if (values[ord] != null) throw new IllegalStateException("StableEnumMap key already set: " + ord);
        putOnceSlow(ord, value);
    }

    private synchronized void putOnceSlow(int ordinal, V value) {
        if (values[ordinal] != null) throw new IllegalStateException("StableEnumMap key already set: " + ordinal);
        long offset = Unsafe.ARRAY_OBJECT_BASE_OFFSET + ((long) ordinal * Unsafe.ARRAY_OBJECT_INDEX_SCALE);
        U.putReferenceRelease(values, offset, (value == null) ? NULL : value);
    }

    /**
     * Returns the current value, or computes and publishes one if needed.
     */
    @ForceInline
    @SuppressWarnings("unchecked")
    public V orElseSet(E key, Supplier<? extends V> supplier) {
        if (supplier == null) throw new IllegalArgumentException("supplier is null");
        int ord = ordinal(key);
        Objects.checkIndex(ord, values.length);
        long offset = Unsafe.ARRAY_OBJECT_BASE_OFFSET + ((long) ord * Unsafe.ARRAY_OBJECT_INDEX_SCALE);
        Object v = U.getReferenceAcquire(values, offset);
        if (v != null) {
            return v == NULL ? null : (V) v;
        }
        return computeSlow(ord, supplier);
    }

    @SuppressWarnings("unchecked")
    private synchronized V computeSlow(int ordinal, Supplier<? extends V> supplier) {
        Object v = values[ordinal];
        if (v != null) return v == NULL ? null : (V) v;
        V computed = supplier.get();
        if (values[ordinal] != null) {
            throw new IllegalStateException("StableEnumMap key already set during supplier computation: " + ordinal);
        }
        long offset = Unsafe.ARRAY_OBJECT_BASE_OFFSET + ((long) ordinal * Unsafe.ARRAY_OBJECT_INDEX_SCALE);
        U.putReferenceRelease(values, offset, (computed == null) ? NULL : computed);
        return computed;
    }

    /**
     * Returns a method handle to the getter.
     */
    public MethodHandle asMethodHandle() {
        return getterHandle();
    }

    /**
     * Returns a method handle to the getter.
     */
    public MethodHandle getterHandle() {
        return GET_BY_ORDINAL.bindTo(this);
    }
}
