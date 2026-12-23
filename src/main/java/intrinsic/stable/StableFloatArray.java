package intrinsic.stable;

import intrinsic.Intrinsic;
import intrinsic.IntrinsicDefineException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.Supplier;

public final class StableFloatArray {
    private static final MethodHandle CTOR;
    private static final MethodHandle LENGTH;
    private static final MethodHandle GET;
    private static final MethodHandle IS_SET;
    private static final MethodHandle SET_ONCE;
    private static final MethodHandle OR_ELSE_SET;
    static {
        try {
            Intrinsic.initialize();
            MethodHandles.Lookup lookup = Intrinsic.defineInJavaBase(intrinsic.stable.internal.StableFloatArrayImplTemplate.class);
            if (lookup == null) throw new IntrinsicDefineException("Failed to define StableFloatArray impl", Intrinsic.lastDefineError());
            Class<?> c = lookup.lookupClass();
            CTOR = lookup.findConstructor(c, MethodType.methodType(void.class, int.class)).asType(MethodType.methodType(Object.class, int.class));
            LENGTH = lookup.findVirtual(c, "length", MethodType.methodType(int.class)).asType(MethodType.methodType(int.class, Object.class));
            GET = lookup.findVirtual(c, "get", MethodType.methodType(float.class, int.class)).asType(MethodType.methodType(float.class, Object.class, int.class));
            IS_SET = lookup.findVirtual(c, "isSet", MethodType.methodType(boolean.class, int.class)).asType(MethodType.methodType(boolean.class, Object.class, int.class));
            SET_ONCE = lookup.findVirtual(c, "setOnce", MethodType.methodType(void.class, int.class, float.class)).asType(MethodType.methodType(void.class, Object.class, int.class, float.class));
            OR_ELSE_SET = lookup.findVirtual(c, "orElseSet", MethodType.methodType(float.class, int.class, Object.class)).asType(MethodType.methodType(float.class, Object.class, int.class, Object.class));
        } catch (Throwable t) { throw new ExceptionInInitializerError(t); }
    }
    private final Object hidden;
    public StableFloatArray(int length) { try { this.hidden = CTOR.invokeExact(length); } catch (Throwable t) { throw new IllegalStateException("Failed to create StableFloatArray", t); } }
    public int length() { try { return (int) LENGTH.invokeExact(hidden); } catch (RuntimeException | Error e) { throw e; } catch (Throwable t) { throw new RuntimeException(t); } }
    public float get(int index) { try { return (float) GET.invokeExact(hidden, index); } catch (RuntimeException | Error e) { throw e; } catch (Throwable t) { throw new RuntimeException(t); } }
    public boolean isSet(int index) { try { return (boolean) IS_SET.invokeExact(hidden, index); } catch (RuntimeException | Error e) { throw e; } catch (Throwable t) { throw new RuntimeException(t); } }
    public void setOnce(int index, float value) { try { SET_ONCE.invokeExact(hidden, index, value); } catch (RuntimeException | Error e) { throw e; } catch (Throwable t) { throw new RuntimeException(t); } }
    public float orElseSet(int index, Supplier<Float> supplier) { if (supplier == null) throw new IllegalArgumentException("supplier is null"); try { return (float) OR_ELSE_SET.invokeExact(hidden, index, (Object) supplier); } catch (RuntimeException | Error e) { throw e; } catch (Throwable t) { throw new RuntimeException(t); } }
    public MethodHandle asMethodHandle() {
        return getterHandle();
    }

    public MethodHandle getterHandle() { return GET.bindTo(hidden); }
}
