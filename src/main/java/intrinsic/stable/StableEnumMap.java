package intrinsic.stable;

import intrinsic.Intrinsic;
import intrinsic.IntrinsicDefineException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.Supplier;

public final class StableEnumMap<E extends Enum<E>, V> {
    private static final MethodHandle CTOR;
    private static final MethodHandle GET;
    private static final MethodHandle IS_SET;
    private static final MethodHandle PUT_ONCE;
    private static final MethodHandle OR_ELSE_SET;
    static {
        try {
            Intrinsic.initialize();
            MethodHandles.Lookup lookup = Intrinsic.defineInJavaBase(intrinsic.stable.internal.StableEnumMapImplTemplate.class);
            if (lookup == null) throw new IntrinsicDefineException("Failed to define StableEnumMap impl", Intrinsic.lastDefineError());
            Class<?> c = lookup.lookupClass();
            CTOR = lookup.findConstructor(c, MethodType.methodType(void.class, int.class)).asType(MethodType.methodType(Object.class, int.class));
            GET = lookup.findVirtual(c, "get", MethodType.methodType(Object.class, int.class)).asType(MethodType.methodType(Object.class, Object.class, int.class));
            IS_SET = lookup.findVirtual(c, "isSet", MethodType.methodType(boolean.class, int.class)).asType(MethodType.methodType(boolean.class, Object.class, int.class));
            PUT_ONCE = lookup.findVirtual(c, "putOnce", MethodType.methodType(void.class, int.class, Object.class)).asType(MethodType.methodType(void.class, Object.class, int.class, Object.class));
            OR_ELSE_SET = lookup.findVirtual(c, "orElseSet", MethodType.methodType(Object.class, int.class, Object.class)).asType(MethodType.methodType(Object.class, Object.class, int.class, Object.class));
        } catch (Throwable t) { throw new ExceptionInInitializerError(t); }
    }

    private final Object hidden;
    private final Class<E> enumType;

    public StableEnumMap(Class<E> enumType) {
        if (enumType == null) throw new IllegalArgumentException("enumType is null");
        this.enumType = enumType;
        E[] constants = enumType.getEnumConstants();
        if (constants == null) throw new IllegalArgumentException("Not an enum: " + enumType);
        try { this.hidden = CTOR.invokeExact(constants.length); }
        catch (Throwable t) { throw new IllegalStateException("Failed to create StableEnumMap", t); }
    }

    private int ordinal(E key) {
        if (key == null) throw new IllegalArgumentException("key is null");
        if (key.getDeclaringClass() != enumType) throw new IllegalArgumentException("Wrong enum type");
        return key.ordinal();
    }

    @SuppressWarnings("unchecked")
    public V get(E key) {
        try { return (V) GET.invokeExact(hidden, ordinal(key)); }
        catch (RuntimeException | Error e) { throw e; }
        catch (Throwable t) { throw new RuntimeException(t); }
    }

    public boolean isSet(E key) {
        try { return (boolean) IS_SET.invokeExact(hidden, ordinal(key)); }
        catch (RuntimeException | Error e) { throw e; }
        catch (Throwable t) { throw new RuntimeException(t); }
    }

    public void putOnce(E key, V value) {
        try { PUT_ONCE.invokeExact(hidden, ordinal(key), (Object) value); }
        catch (RuntimeException | Error e) { throw e; }
        catch (Throwable t) { throw new RuntimeException(t); }
    }

    @SuppressWarnings("unchecked")
    public V orElseSet(E key, Supplier<? extends V> supplier) {
        if (supplier == null) throw new IllegalArgumentException("supplier is null");
        try { return (V) OR_ELSE_SET.invokeExact(hidden, ordinal(key), (Object) supplier); }
        catch (RuntimeException | Error e) { throw e; }
        catch (Throwable t) { throw new RuntimeException(t); }
    }

    public MethodHandle asMethodHandle() {
        return getterHandle();
    }

    public MethodHandle getterHandle() {
        return GET.bindTo(hidden);
    }
}
