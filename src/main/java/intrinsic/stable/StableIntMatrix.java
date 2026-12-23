package intrinsic.stable;

import intrinsic.Intrinsic;
import intrinsic.IntrinsicDefineException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.IntSupplier;

public final class StableIntMatrix {
    private static final MethodHandle CTOR;
    private static final MethodHandle ROWS;
    private static final MethodHandle COLS;
    private static final MethodHandle GET;
    private static final MethodHandle IS_SET;
    private static final MethodHandle SET_ONCE;
    private static final MethodHandle OR_ELSE_SET;
    static {
        try {
            Intrinsic.initialize();
            MethodHandles.Lookup lookup = Intrinsic.defineInJavaBase(intrinsic.stable.internal.StableIntMatrixImplTemplate.class);
            if (lookup == null) throw new IntrinsicDefineException("Failed to define StableIntMatrix impl", Intrinsic.lastDefineError());
            Class<?> c = lookup.lookupClass();
            CTOR = lookup.findConstructor(c, MethodType.methodType(void.class, int.class, int.class)).asType(MethodType.methodType(Object.class, int.class, int.class));
            ROWS = lookup.findVirtual(c, "rows", MethodType.methodType(int.class)).asType(MethodType.methodType(int.class, Object.class));
            COLS = lookup.findVirtual(c, "cols", MethodType.methodType(int.class)).asType(MethodType.methodType(int.class, Object.class));
            GET = lookup.findVirtual(c, "get", MethodType.methodType(int.class, int.class, int.class)).asType(MethodType.methodType(int.class, Object.class, int.class, int.class));
            IS_SET = lookup.findVirtual(c, "isSet", MethodType.methodType(boolean.class, int.class, int.class)).asType(MethodType.methodType(boolean.class, Object.class, int.class, int.class));
            SET_ONCE = lookup.findVirtual(c, "setOnce", MethodType.methodType(void.class, int.class, int.class, int.class)).asType(MethodType.methodType(void.class, Object.class, int.class, int.class, int.class));
            OR_ELSE_SET = lookup.findVirtual(c, "orElseSet", MethodType.methodType(int.class, int.class, int.class, Object.class)).asType(MethodType.methodType(int.class, Object.class, int.class, int.class, Object.class));
        } catch (Throwable t) { throw new ExceptionInInitializerError(t); }
    }
    private final Object hidden;
    public StableIntMatrix(int rows, int cols) { try { this.hidden = CTOR.invokeExact(rows, cols); } catch (Throwable t) { throw new IllegalStateException("Failed to create StableIntMatrix", t); } }
    public int rows() { try { return (int) ROWS.invokeExact(hidden); } catch (RuntimeException | Error e) { throw e; } catch (Throwable t) { throw new RuntimeException(t); } }
    public int cols() { try { return (int) COLS.invokeExact(hidden); } catch (RuntimeException | Error e) { throw e; } catch (Throwable t) { throw new RuntimeException(t); } }
    public int get(int row, int col) { try { return (int) GET.invokeExact(hidden, row, col); } catch (RuntimeException | Error e) { throw e; } catch (Throwable t) { throw new RuntimeException(t); } }
    public boolean isSet(int row, int col) { try { return (boolean) IS_SET.invokeExact(hidden, row, col); } catch (RuntimeException | Error e) { throw e; } catch (Throwable t) { throw new RuntimeException(t); } }
    public void setOnce(int row, int col, int value) { try { SET_ONCE.invokeExact(hidden, row, col, value); } catch (RuntimeException | Error e) { throw e; } catch (Throwable t) { throw new RuntimeException(t); } }
    public int orElseSet(int row, int col, IntSupplier supplier) { if (supplier == null) throw new IllegalArgumentException("supplier is null"); try { return (int) OR_ELSE_SET.invokeExact(hidden, row, col, (Object) supplier); } catch (RuntimeException | Error e) { throw e; } catch (Throwable t) { throw new RuntimeException(t); } }
    public MethodHandle asMethodHandle() {
        return getterHandle();
    }

    public MethodHandle getterHandle() { return GET.bindTo(hidden); }
}
