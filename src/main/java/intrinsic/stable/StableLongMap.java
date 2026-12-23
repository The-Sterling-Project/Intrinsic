package intrinsic.stable;

import intrinsic.Intrinsic;
import intrinsic.IntrinsicDefineException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

public final class StableLongMap<V> {
    private static final MethodHandle CTOR;
    private static final MethodHandle GET;
    private static final MethodHandle CONTAINS;

    static {
        try {
            Intrinsic.initialize();
            MethodHandles.Lookup lookup = Intrinsic.defineInJavaBase(intrinsic.stable.internal.StableLongMapImplTemplate.class);
            if (lookup == null) throw new IntrinsicDefineException("Failed to define StableLongMap impl", Intrinsic.lastDefineError());
            Class<?> c = lookup.lookupClass();
            CTOR = lookup.findConstructor(c, MethodType.methodType(void.class, long[].class, Object[].class)).asType(MethodType.methodType(Object.class, long[].class, Object[].class));
            GET = lookup.findVirtual(c, "get", MethodType.methodType(Object.class, long.class)).asType(MethodType.methodType(Object.class, Object.class, long.class));
            CONTAINS = lookup.findVirtual(c, "containsKey", MethodType.methodType(boolean.class, long.class)).asType(MethodType.methodType(boolean.class, Object.class, long.class));
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    private final Object hidden;

    private StableLongMap(Object hidden) {
        this.hidden = hidden;
    }

    @SuppressWarnings("unchecked")
    public V get(long key) {
        try { return (V) GET.invokeExact(hidden, key); }
        catch (RuntimeException | Error e) { throw e; }
        catch (Throwable t) { throw new RuntimeException(t); }
    }

    public boolean containsKey(long key) {
        try { return (boolean) CONTAINS.invokeExact(hidden, key); }
        catch (RuntimeException | Error e) { throw e; }
        catch (Throwable t) { throw new RuntimeException(t); }
    }

    public MethodHandle asMethodHandle() {
        return getterHandle();
    }

    public MethodHandle getterHandle() {
        return GET.bindTo(hidden);
    }

    public static <V> Builder<V> builder() {
        return new Builder<>();
    }

    public static final class Builder<V> {
        private long[] keys = new long[8];
        private Object[] values = new Object[8];
        private final Set<Long> seen = new HashSet<>();
        private int size;

        public Builder<V> put(long key, V value) {
            if (!seen.add(key)) throw new IllegalArgumentException("Duplicate key: " + key);
            if (size == keys.length) {
                keys = Arrays.copyOf(keys, keys.length * 2);
                values = Arrays.copyOf(values, values.length * 2);
            }
            keys[size] = key;
            values[size] = value;
            size++;
            return this;
        }

        public StableLongMap<V> freeze() {
            try {
                Object hidden = CTOR.invokeExact(Arrays.copyOf(keys, size), Arrays.copyOf(values, size));
                return new StableLongMap<>(hidden);
            } catch (Throwable t) {
                throw new IllegalStateException("Failed to freeze StableLongMap", t);
            }
        }
    }
}
