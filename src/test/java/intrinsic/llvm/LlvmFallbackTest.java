package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LlvmFallbackTest {

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void compileIrResourceReturnsCompiledHandleWhenValid() throws Throwable {
        MethodHandle fallback = MethodHandles.lookup().findStatic(LlvmFallbackTest.class, "fallbackAdd",
                MethodType.methodType(void.class, long.class, long.class, long.class, int.class));

        MethodHandle fn = LlvmToBytecodeCompiler.compileIrResource(
                LlvmFallbackTest.class,
                "/intrinsic/llvm/add_f32.ll",
                "add_f32",
                fallback);

        assertNotSame(fallback, fn);
        assertEquals(fallback.type(), fn.type());

        long a = Unsafe.allocateMemory(4L * Float.BYTES);
        long b = Unsafe.allocateMemory(4L * Float.BYTES);
        long out = Unsafe.allocateMemory(4L * Float.BYTES);
        try {
            putFloat(a, 0, 1.0f);
            putFloat(a, 1, 2.0f);
            putFloat(a, 2, 3.0f);
            putFloat(a, 3, 4.0f);
            putFloat(b, 0, 5.0f);
            putFloat(b, 1, 6.0f);
            putFloat(b, 2, 7.0f);
            putFloat(b, 3, 8.0f);
            fn.invokeExact(a, b, out, 4);
            assertEquals(6.0f, getFloat(out, 0), 1e-6f);
            assertEquals(8.0f, getFloat(out, 1), 1e-6f);
            assertEquals(10.0f, getFloat(out, 2), 1e-6f);
            assertEquals(12.0f, getFloat(out, 3), 1e-6f);
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(out);
        }
    }

    @Test
    void compileIrResourceReturnsFallbackWhenMissingOrInvalid() throws Throwable {
        MethodHandle fallback = MethodHandles.lookup().findStatic(LlvmFallbackTest.class, "fallbackAdd",
                MethodType.methodType(void.class, long.class, long.class, long.class, int.class));

        MethodHandle missing = LlvmToBytecodeCompiler.compileIrResource(
                LlvmFallbackTest.class,
                "/intrinsic/llvm/does_not_exist.ll",
                "add_f32",
                fallback);
        assertSame(fallback, missing);

        MethodHandle badIr = LlvmToBytecodeCompiler.compileIr("this is not llvm ir", "add_f32", fallback);
        assertSame(fallback, badIr);

        MethodHandle wrongTypeFallback = MethodHandles.lookup().findStatic(LlvmFallbackTest.class, "wrongTypeFallback",
                MethodType.methodType(int.class, int.class));
        MethodHandle mismatch = LlvmToBytecodeCompiler.compileIrResource(
                LlvmFallbackTest.class,
                "/intrinsic/llvm/add_f32.ll",
                "add_f32",
                wrongTypeFallback);
        assertSame(wrongTypeFallback, mismatch);
    }

    private static void fallbackAdd(long a, long b, long out, int n) {
    }

    private static int wrongTypeFallback(int x) {
        return x;
    }

    private static void putFloat(long addr, int index, float value) {
        Unsafe.putIntUnaligned(null, addr + (long) index * Float.BYTES, Float.floatToRawIntBits(value));
    }

    private static float getFloat(long addr, int index) {
        return Float.intBitsToFloat(Unsafe.getIntUnaligned(null, addr + (long) index * Float.BYTES));
    }
}
