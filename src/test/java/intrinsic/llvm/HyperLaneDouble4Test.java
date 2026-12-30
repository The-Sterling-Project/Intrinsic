package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import intrinsic.vector.IntrinsicDouble4;
import java.lang.invoke.MethodHandle;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class HyperLaneDouble4Test {
    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void vectorizesSumF64() throws Throwable {
        String ir = """
                define double @sum_f64(ptr %a, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %zero
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi double [ 0.0, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds double, ptr %a, i64 %idx
                  %va = load double, ptr %pa, align 8
                  %acc.next = fadd reassoc double %acc, %va
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret double %acc.next
                zero:
                  ret double 0.0
                }
                """;
        MethodHandle sum = LlvmToBytecodeCompiler.compileIr(ir, "sum_f64");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("sumF64", report.pattern());
        assertEquals(4, report.lanes());

        Random rng = new Random(123L);
        for (int n : new int[]{0, 1, 2, 3, 4, 5, 7, 8, 9, 17, 65, 128}) {
            long bytes = Math.max(8L, (long) n * Double.BYTES);
            long a = Unsafe.allocateMemory(bytes);
            try {
                for (int i = 0; i < n; i++) {
                    putDouble(a, i, rng.nextDouble() * 100.0 - 50.0);
                }
                double expected = IntrinsicDouble4.scalarSum(a, n);
                double actual = (double) sum.invokeExact(a, n);
                assertEquals(expected, actual, Math.max(1e-12, Math.abs(expected) * 1e-11), "sumF64 n=" + n);
            } finally {
                Unsafe.freeMemory(a);
            }
        }
    }

    @Test
    void vectorizesDotF64() throws Throwable {
        String ir = """
                define double @dot_f64(ptr %a, ptr %b, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %zero
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi double [ 0.0, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds double, ptr %a, i64 %idx
                  %pb = getelementptr inbounds double, ptr %b, i64 %idx
                  %va = load double, ptr %pa, align 8
                  %vb = load double, ptr %pb, align 8
                  %prod = fmul double %va, %vb
                  %acc.next = fadd reassoc double %acc, %prod
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret double %acc.next
                zero:
                  ret double 0.0
                }
                """;
        MethodHandle dot = LlvmToBytecodeCompiler.compileIr(ir, "dot_f64");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("dotF64", report.pattern());
        assertEquals(4, report.lanes());

        Random rng = new Random(456L);
        for (int n : new int[]{0, 1, 3, 4, 5, 8, 17, 65, 128}) {
            long bytes = Math.max(8L, (long) n * Double.BYTES);
            long a = Unsafe.allocateMemory(bytes);
            long b = Unsafe.allocateMemory(bytes);
            try {
                for (int i = 0; i < n; i++) {
                    putDouble(a, i, rng.nextDouble() * 10.0 - 5.0);
                    putDouble(b, i, rng.nextDouble() * 10.0 - 5.0);
                }
                double expected = IntrinsicDouble4.scalarDot(a, b, n);
                double actual = (double) dot.invokeExact(a, b, n);
                assertEquals(expected, actual, Math.max(1e-12, Math.abs(expected) * 1e-11), "dotF64 n=" + n);
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
            }
        }
    }

    @Test
    void vectorizesBinaryF64OpsAndAliasGuard() throws Throwable {
        verifyBinaryOp("fadd", "addF64Loop", false);
        verifyBinaryOp("fsub", "subF64Loop", false);
        verifyBinaryOp("fmul", "mulF64Loop", false);
        verifyBinaryOp("fdiv", "divF64Loop", false);
        verifyBinaryOp("fadd", "addF64Loop", true);
    }

    @Test
    void vectorizesMinMaxFmaF64() throws Throwable {
        String minIr = """
                declare double @llvm.minimum.f64(double, double)
                define void @min_f64(ptr noalias %a, ptr noalias %b, ptr noalias %out, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds double, ptr %a, i64 %idx
                  %pb = getelementptr inbounds double, ptr %b, i64 %idx
                  %po = getelementptr inbounds double, ptr %out, i64 %idx
                  %va = load double, ptr %pa, align 8
                  %vb = load double, ptr %pb, align 8
                  %r = call double @llvm.minimum.f64(double %va, double %vb)
                  store double %r, ptr %po, align 8
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle minFn = LlvmToBytecodeCompiler.compileIr(minIr, "min_f64");
        HyperLane.Report minReport = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(minReport.vectorized(), () -> "Expected vectorization, got: " + minReport);
        assertEquals("minF64Loop", minReport.pattern());
        assertEquals(4, minReport.lanes());

        String fmaIr = """
                declare double @llvm.fma.f64(double, double, double)
                define void @fma_f64(ptr noalias %a, ptr noalias %b, ptr noalias %c, ptr noalias %out, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds double, ptr %a, i64 %idx
                  %pb = getelementptr inbounds double, ptr %b, i64 %idx
                  %pc = getelementptr inbounds double, ptr %c, i64 %idx
                  %po = getelementptr inbounds double, ptr %out, i64 %idx
                  %va = load double, ptr %pa, align 8
                  %vb = load double, ptr %pb, align 8
                  %vc = load double, ptr %pc, align 8
                  %r = call double @llvm.fma.f64(double %va, double %vb, double %vc)
                  store double %r, ptr %po, align 8
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle fmaFn = LlvmToBytecodeCompiler.compileIr(fmaIr, "fma_f64");
        HyperLane.Report fmaReport = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(fmaReport.vectorized(), () -> "Expected vectorization, got: " + fmaReport);
        assertEquals("fmaF64Loop", fmaReport.pattern());
        assertEquals(4, fmaReport.lanes());

        int n = 33;
        long bytes = (long) n * Double.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long c = Unsafe.allocateMemory(bytes);
        long out = Unsafe.allocateMemory(bytes);
        long ref = Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < n; i++) {
                putDouble(a, i, i * 1.5 - 10.0);
                putDouble(b, i, 20.0 - i * 2.0);
                putDouble(c, i, i * 0.25);
            }
            minFn.invokeExact(a, b, out, n);
            IntrinsicDouble4.scalarMin(a, b, ref, n);
            assertDoublesBitEqual(ref, out, n, "minF64Loop");

            fmaFn.invokeExact(a, b, c, out, n);
            IntrinsicDouble4.scalarFma(a, b, c, ref, n);
            assertDoublesBitEqual(ref, out, n, "fmaF64Loop");
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(c);
            Unsafe.freeMemory(out);
            Unsafe.freeMemory(ref);
        }
    }

    private static void verifyBinaryOp(String irOp, String expectedPattern, boolean aliased) throws Throwable {
        String ptrQual = aliased ? "" : " noalias";
        String ir = """
                define void @bin_f64(ptr%s %%a, ptr%s %%b, ptr%s %%out, i32 %%n) {
                entry:
                  %%has = icmp sgt i32 %%n, 0
                  br i1 %%has, label %%loop, label %%done
                loop:
                  %%i = phi i32 [ 0, %%entry ], [ %%i.next, %%loop ]
                  %%idx = sext i32 %%i to i64
                  %%pa = getelementptr inbounds double, ptr %%a, i64 %%idx
                  %%pb = getelementptr inbounds double, ptr %%b, i64 %%idx
                  %%po = getelementptr inbounds double, ptr %%out, i64 %%idx
                  %%va = load double, ptr %%pa, align 8
                  %%vb = load double, ptr %%pb, align 8
                  %%r = %s double %%va, %%vb
                  store double %%r, ptr %%po, align 8
                  %%i.next = add i32 %%i, 1
                  %%cont = icmp slt i32 %%i.next, %%n
                  br i1 %%cont, label %%loop, label %%done
                done:
                  ret void
                }
                """.formatted(ptrQual, ptrQual, ptrQual, irOp);
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "bin_f64");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization for " + irOp + ", got: " + report);
        assertEquals(expectedPattern, report.pattern());
        assertEquals(4, report.lanes());
        assertEquals(aliased, report.needsAliasCheck());

        int n = 33;
        int total = n + 2;
        long bytes = (long) total * Double.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long out = aliased ? a + Double.BYTES : Unsafe.allocateMemory(bytes);
        long refA = Unsafe.allocateMemory(bytes);
        long refOut = aliased ? refA + Double.BYTES : Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < total; i++) {
                double va = i * 2.25 - 15.0;
                putDouble(a, i, va);
                putDouble(refA, i, va);
                putDouble(b, i, i * 0.5 + 1.5);
            }
            fn.invokeExact(a, b, out, n);
            switch (irOp) {
                case "fadd" -> IntrinsicDouble4.scalarAdd(refA, b, refOut, n);
                case "fsub" -> IntrinsicDouble4.scalarSub(refA, b, refOut, n);
                case "fmul" -> IntrinsicDouble4.scalarMul(refA, b, refOut, n);
                case "fdiv" -> IntrinsicDouble4.scalarDiv(refA, b, refOut, n);
                default -> throw new AssertionError(irOp);
            }
            assertDoublesBitEqual(refOut, out, n, expectedPattern + (aliased ? " aliased" : ""));
        } finally {
            if (!aliased) {
                Unsafe.freeMemory(out);
                Unsafe.freeMemory(refOut);
            }
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(refA);
            Unsafe.freeMemory(b);
        }
    }

    private static void putDouble(long base, int index, double value) {
        Unsafe.putLongUnaligned(null, base + (long) index * Double.BYTES, Double.doubleToRawLongBits(value));
    }

    private static void assertDoublesBitEqual(long expectedBase, long actualBase, int count, String msg) {
        for (int i = 0; i < count; i++) {
            long expBits = Unsafe.getLongUnaligned(null, expectedBase + (long) i * Double.BYTES);
            long actBits = Unsafe.getLongUnaligned(null, actualBase + (long) i * Double.BYTES);
            assertEquals(expBits, actBits, msg + " at index " + i);
        }
    }
}
