package intrinsic.stable;

import intrinsic.Intrinsic;
import intrinsic.IntrinsicDefineException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.Supplier;

public final class StableValue<T> {
    private static final MethodHandle CTOR;
    private static final MethodHandle GET;
    private static final MethodHandle IS_SET;
    private static final MethodHandle SET_ONCE;
    private static final MethodHandle OR_ELSE_SET;

    static {
        try {
            Intrinsic.initialize();
            MethodHandles.Lookup lookup = Intrinsic.defineInJavaBase(intrinsic.stable.internal.StableValueImplTemplate.class);
            if (lookup == null) throw new IntrinsicDefineException("Failed to define StableValue impl", Intrinsic.lastDefineError());
            Class<?> c = lookup.lookupClass();
            CTOR = lookup.findConstructor(c, MethodType.methodType(void.class)).asType(MethodType.methodType(Object.class));
            GET = lookup.findVirtual(c, "get", MethodType.methodType(Object.class)).asType(MethodType.methodType(Object.class, Object.class));
            IS_SET = lookup.findVirtual(c, "isSet", MethodType.methodType(boolean.class)).asType(MethodType.methodType(boolean.class, Object.class));
            SET_ONCE = lookup.findVirtual(c, "setOnce", MethodType.methodType(void.class, Object.class)).asType(MethodType.methodType(void.class, Object.class, Object.class));
            OR_ELSE_SET = lookup.findVirtual(c, "orElseSet", MethodType.methodType(Object.class, Object.class)).asType(MethodType.methodType(Object.class, Object.class, Object.class));
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    private final Object hidden;

    public StableValue() {
        try {
            this.hidden = CTOR.invokeExact();
        } catch (Throwable t) {
            throw new IllegalStateException("Failed to create StableValue", t);
        }
    }

    @SuppressWarnings("unchecked")
    public T get() {
        try { return (T) GET.invokeExact(hidden); }
        catch (RuntimeException | Error e) { throw e; }
        catch (Throwable t) { throw new RuntimeException(t); }
    }

    public boolean isSet() {
        try { return (boolean) IS_SET.invokeExact(hidden); }
        catch (RuntimeException | Error e) { throw e; }
        catch (Throwable t) { throw new RuntimeException(t); }
    }

    public void setOnce(T value) {
        try { SET_ONCE.invokeExact(hidden, (Object) value); }
        catch (RuntimeException | Error e) { throw e; }
        catch (Throwable t) { throw new RuntimeException(t); }
    }

    @SuppressWarnings("unchecked")
    public T orElseSet(Supplier<? extends T> supplier) {
        if (supplier == null) throw new IllegalArgumentException("supplier is null");
        try { return (T) OR_ELSE_SET.invokeExact(hidden, (Object) supplier); }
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
