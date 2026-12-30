package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.eval.AdaptiveDispatch;
import intrinsic.internal.misc.Unsafe;
import java.lang.invoke.MethodHandle;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class HyperLaneProfitabilityTest {

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
        AdaptiveDispatch.resetCacheForTest();
    }

    @Test
    void skipsKnownConstantTripCountBelowBreakEven() throws Throwable {
        String ir = """
                define float @dot_small(ptr %a, ptr %b, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %zero
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %pb = getelementptr inbounds float, ptr %b, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %prod = fmul float %va, %vb
                  %acc.next = fadd reassoc float %acc, %prod
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, 3
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret float %acc.next
                zero:
                  ret float 0.0
                }
                """;
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "dot_small");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertFalse(report.vectorized(), () -> "Expected skip, got: " + report);

        long a = Unsafe.allocateMemory(64);
        long b = Unsafe.allocateMemory(64);
        try {
            for (int i = 0; i < 3; i++) {
                Unsafe.putFloat(a + (long) i * Float.BYTES, (float) (i + 1));
                Unsafe.putFloat(b + (long) i * Float.BYTES, (float) (i + 2));
            }
            float actual = (float) fn.invokeExact(a, b, 3);
            assertEquals(1.0f * 2.0f + 2.0f * 3.0f + 3.0f * 4.0f, actual, 1e-5f);
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
        }
    }

    @Test
    void dynamicDotReportsMetadataAndProducesExactResults() throws Throwable {
        AdaptiveDispatch.resetCacheForTest();
        String ir = """
                define float @dot_dyn(ptr %a, ptr %b, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %zero
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %pb = getelementptr inbounds float, ptr %b, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %prod = fmul float %va, %vb
                  %acc.next = fadd reassoc float %acc, %prod
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret float %acc.next
                zero:
                  ret float 0.0
                }
                """;
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "dot_dyn");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertTrue(report.breakEvenN() > 0, () -> "Expected breakEvenN > 0, got: " + report);
        assertTrue(report.arithmeticIntensity() > 0.0, () -> "Expected arithmeticIntensity > 0, got: " + report);

        Random rng = new Random(7L);
        for (int n : new int[]{3, 128, 8192}) {
            long bytes = Math.max(4L, (long) n * Float.BYTES);
            long a = Unsafe.allocateMemory(bytes);
            long b = Unsafe.allocateMemory(bytes);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putFloat(a + (long) i * Float.BYTES, (rng.nextFloat() - 0.5f) * 10.0f);
                    Unsafe.putFloat(b + (long) i * Float.BYTES, (rng.nextFloat() - 0.5f) * 10.0f);
                }
                float expected = scalarDotF32(a, b, n);
                float actual = (float) fn.invokeExact(a, b, n);
                assertEquals(expected, actual, Math.max(1e-2f, Math.abs(expected) * 1e-4f), "dot_dyn n=" + n);
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
            }
        }
    }

    @Test
    void dynamicSumI32ReportsMetadataAndProducesExactResults() throws Throwable {
        AdaptiveDispatch.resetCacheForTest();
        String ir = """
                define i32 @sum_i32_dyn(ptr %a, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %zero
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi i32 [ 0, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds i32, ptr %a, i64 %idx
                  %va = load i32, ptr %pa, align 4
                  %acc.next = add i32 %acc, %va
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret i32 %acc.next
                zero:
                  ret i32 0
                }
                """;
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "sum_i32_dyn");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertTrue(report.breakEvenN() > 0, () -> "Expected breakEvenN > 0, got: " + report);
        assertTrue(report.arithmeticIntensity() > 0.0, () -> "Expected arithmeticIntensity > 0, got: " + report);

        Random rng = new Random(9L);
        for (int n : new int[]{3, 128, 8192}) {
            long bytes = Math.max(4L, (long) n * Integer.BYTES);
            long a = Unsafe.allocateMemory(bytes);
            try {
                int expected = 0;
                for (int i = 0; i < n; i++) {
                    int v = rng.nextInt(2000) - 1000;
                    Unsafe.putInt(a + (long) i * Integer.BYTES, v);
                    expected += v;
                }
                int actual = (int) fn.invokeExact(a, n);
                assertEquals(expected, actual, "sum_i32_dyn n=" + n);
            } finally {
                Unsafe.freeMemory(a);
            }
        }
    }

    private static float scalarDotF32(long a, long b, int n) {
        float sum = 0.0f;
        for (int i = 0; i < n; i++) {
            sum += Unsafe.getFloat(a + (long) i * Float.BYTES) * Unsafe.getFloat(b + (long) i * Float.BYTES);
        }
        return sum;
    }
}
