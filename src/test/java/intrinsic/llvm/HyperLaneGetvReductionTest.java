package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import intrinsic.vector.VectorKernelGenerator;
import java.lang.invoke.MethodHandle;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class HyperLaneGetvReductionTest {
    private static final int[] SIZES = {0, 1, 7, 8, 9, 15, 16, 17, 63, 64, 65, 257, 4096};

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void mseVarianceF32VectorizesAndMatchesAcrossSizesAndWarmup() throws Throwable {
        String ir = """
                define float @mse_f32(ptr %a, ptr %b, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %acc = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %pb = getelementptr inbounds float, ptr %b, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %d = fsub float %va, %vb
                  %sq = fmul float %d, %d
                  %acc.next = fadd reassoc float %acc, %sq
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  %res = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
                  ret float %res
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "mse_f32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("getvReduce", report.pattern());
        assertFalse(report.needsAliasCheck(), "Reductions only read memory");

        Random rng = new Random(101L);
        for (int n : SIZES) {
            long bytes = Math.max(4L, (long) n * 4L);
            long a = Unsafe.allocateMemory(bytes);
            long b = Unsafe.allocateMemory(bytes);
            try {
                float expected = 0.0f;
                for (int i = 0; i < n; i++) {
                    float va = rng.nextFloat() * 4.0f - 2.0f;
                    float vb = rng.nextFloat() * 4.0f - 2.0f;
                    Unsafe.putFloat(null, a + (long) i * 4L, va);
                    Unsafe.putFloat(null, b + (long) i * 4L, vb);
                    float d = va - vb;
                    expected += d * d;
                }
                float actual = (float) mh.invokeExact(a, b, n);
                float tol = Math.max(1e-4f, Math.abs(expected) * 1e-4f);
                assertEquals(expected, actual, tol, "mse_f32 n=" + n);
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
            }
        }

        // C2 warmup across 25,000 iterations
        int wn = 257;
        long a = Unsafe.allocateMemory((long) wn * 4L);
        long b = Unsafe.allocateMemory((long) wn * 4L);
        try {
            float expected = 0.0f;
            for (int i = 0; i < wn; i++) {
                float va = (i % 13) * 0.25f - 1.5f;
                float vb = (i % 7) * 0.5f - 1.0f;
                Unsafe.putFloat(null, a + (long) i * 4L, va);
                Unsafe.putFloat(null, b + (long) i * 4L, vb);
                float d = va - vb;
                expected += d * d;
            }
            float last = 0.0f;
            for (int iter = 0; iter < 25_000; iter++) {
                last = (float) mh.invokeExact(a, b, wn);
            }
            assertEquals(expected, last, Math.max(1e-4f, Math.abs(expected) * 1e-4f));
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
        }
    }

    @Test
    void fusedPredicatedReluDotF32Vectorizes() throws Throwable {
        String ir = """
                define float @relu_dot_f32(ptr %a, ptr %b, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %acc = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %pb = getelementptr inbounds float, ptr %b, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %pos = fcmp ogt float %va, 0.0
                  %relu = select i1 %pos, float %va, float 0.0
                  %prod = fmul float %relu, %vb
                  %acc.next = fadd reassoc float %acc, %prod
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  %res = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
                  ret float %res
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "relu_dot_f32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("getvReduce", report.pattern());
        assertFalse(report.needsAliasCheck());

        Random rng = new Random(202L);
        for (int n : SIZES) {
            long bytes = Math.max(4L, (long) n * 4L);
            long a = Unsafe.allocateMemory(bytes);
            long b = Unsafe.allocateMemory(bytes);
            try {
                float expected = 0.0f;
                for (int i = 0; i < n; i++) {
                    float va = rng.nextFloat() * 6.0f - 3.0f;
                    float vb = rng.nextFloat() * 4.0f - 2.0f;
                    Unsafe.putFloat(null, a + (long) i * 4L, va);
                    Unsafe.putFloat(null, b + (long) i * 4L, vb);
                    expected += (va > 0.0f ? va : 0.0f) * vb;
                }
                float actual = (float) mh.invokeExact(a, b, n);
                float tol = Math.max(1e-3f, Math.abs(expected) * 1e-4f);
                assertEquals(expected, actual, tol, "relu_dot_f32 n=" + n);
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
            }
        }
    }

    @Test
    void rmsNormPreheaderBoundF32Vectorizes() throws Throwable {
        String ir = """
                define float @rmsnorm_sq_f32(ptr %x, float %eps, float %scale, i32 %n) {
                entry:
                  %invStd = fadd float %scale, %eps
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %acc = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %px = getelementptr inbounds float, ptr %x, i64 %idx
                  %vx = load float, ptr %px, align 4
                  %s = fmul float %vx, %invStd
                  %sq = fmul float %s, %s
                  %acc.next = fadd reassoc float %acc, %sq
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  %res = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
                  ret float %res
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "rmsnorm_sq_f32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("getvReduce", report.pattern());

        Random rng = new Random(303L);
        for (int n : SIZES) {
            long bytes = Math.max(4L, (long) n * 4L);
            long x = Unsafe.allocateMemory(bytes);
            float eps = 0.05f;
            float scale = 0.7f;
            float invStd = scale + eps;
            try {
                float expected = 0.0f;
                for (int i = 0; i < n; i++) {
                    float vx = rng.nextFloat() * 4.0f - 2.0f;
                    Unsafe.putFloat(null, x + (long) i * 4L, vx);
                    float s = vx * invStd;
                    expected += s * s;
                }
                float actual = (float) mh.invokeExact(x, eps, scale, n);
                float tol = Math.max(1e-3f, Math.abs(expected) * 1e-4f);
                assertEquals(expected, actual, tol, "rmsnorm_sq_f32 n=" + n);
            } finally {
                Unsafe.freeMemory(x);
            }
        }
    }

    @Test
    void normF64Vectorizes() throws Throwable {
        String ir = """
                define double @norm_f64(ptr %a, ptr %b, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %acc = phi double [ 0.0, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds double, ptr %a, i64 %idx
                  %pb = getelementptr inbounds double, ptr %b, i64 %idx
                  %va = load double, ptr %pa, align 8
                  %vb = load double, ptr %pb, align 8
                  %d = fsub double %va, %vb
                  %sq = fmul double %d, %d
                  %acc.next = fadd reassoc double %acc, %sq
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  %res = phi double [ 0.0, %entry ], [ %acc.next, %loop ]
                  ret double %res
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "norm_f64");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("getvReduce", report.pattern());

        Random rng = new Random(404L);
        for (int n : SIZES) {
            long bytes = Math.max(8L, (long) n * 8L);
            long a = Unsafe.allocateMemory(bytes);
            long b = Unsafe.allocateMemory(bytes);
            try {
                double expected = 0.0d;
                for (int i = 0; i < n; i++) {
                    double va = rng.nextDouble() * 4.0 - 2.0;
                    double vb = rng.nextDouble() * 4.0 - 2.0;
                    Unsafe.putDouble(null, a + (long) i * 8L, va);
                    Unsafe.putDouble(null, b + (long) i * 8L, vb);
                    double d = va - vb;
                    expected += d * d;
                }
                double actual = (double) mh.invokeExact(a, b, n);
                double tol = Math.max(1e-9, Math.abs(expected) * 1e-11);
                assertEquals(expected, actual, tol, "norm_f64 n=" + n);
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
            }
        }
    }

    @Test
    void intAndLongExpressionReductionsVectorizeWithoutFastMath() throws Throwable {
        String irI32 = """
                define i32 @sqdiff_i32(ptr %a, ptr %b, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %acc = phi i32 [ 0, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds i32, ptr %a, i64 %idx
                  %pb = getelementptr inbounds i32, ptr %b, i64 %idx
                  %va = load i32, ptr %pa, align 4
                  %vb = load i32, ptr %pb, align 4
                  %d = sub i32 %va, %vb
                  %sq = mul i32 %d, %d
                  %acc.next = add i32 %acc, %sq
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  %res = phi i32 [ 0, %entry ], [ %acc.next, %loop ]
                  ret i32 %res
                }
                """;
        MethodHandle mhI32 = LlvmToBytecodeCompiler.compileIr(irI32, "sqdiff_i32");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
        assertEquals("getvReduce", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

        String irI64 = """
                define i64 @sqdiff_i64(ptr %a, ptr %b, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %acc = phi i64 [ 0, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds i64, ptr %a, i64 %idx
                  %pb = getelementptr inbounds i64, ptr %b, i64 %idx
                  %va = load i64, ptr %pa, align 8
                  %vb = load i64, ptr %pb, align 8
                  %d = sub i64 %va, %vb
                  %sq = mul i64 %d, %d
                  %acc.next = add i64 %acc, %sq
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  %res = phi i64 [ 0, %entry ], [ %acc.next, %loop ]
                  ret i64 %res
                }
                """;
        MethodHandle mhI64 = LlvmToBytecodeCompiler.compileIr(irI64, "sqdiff_i64");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
        assertEquals("getvReduce", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

        Random rng = new Random(505L);
        for (int n : SIZES) {
            long bytes4 = Math.max(4L, (long) n * 4L);
            long a4 = Unsafe.allocateMemory(bytes4);
            long b4 = Unsafe.allocateMemory(bytes4);
            long bytes8 = Math.max(8L, (long) n * 8L);
            long a8 = Unsafe.allocateMemory(bytes8);
            long b8 = Unsafe.allocateMemory(bytes8);
            try {
                int exp32 = 0;
                long exp64 = 0L;
                for (int i = 0; i < n; i++) {
                    int va32 = rng.nextInt(200) - 100;
                    int vb32 = rng.nextInt(200) - 100;
                    Unsafe.putInt(null, a4 + (long) i * 4L, va32);
                    Unsafe.putInt(null, b4 + (long) i * 4L, vb32);
                    int d32 = va32 - vb32;
                    exp32 += d32 * d32;

                    long va64 = rng.nextInt(1000) - 500;
                    long vb64 = rng.nextInt(1000) - 500;
                    Unsafe.putLong(null, a8 + (long) i * 8L, va64);
                    Unsafe.putLong(null, b8 + (long) i * 8L, vb64);
                    long d64 = va64 - vb64;
                    exp64 += d64 * d64;
                }
                assertEquals(exp32, (int) mhI32.invokeExact(a4, b4, n), "sqdiff_i32 n=" + n);
                assertEquals(exp64, (long) mhI64.invokeExact(a8, b8, n), "sqdiff_i64 n=" + n);
            } finally {
                Unsafe.freeMemory(a4);
                Unsafe.freeMemory(b4);
                Unsafe.freeMemory(a8);
                Unsafe.freeMemory(b8);
            }
        }
    }

    @Test
    void minMaxExpressionReductionsVectorizeAndEnforceFastMath() throws Throwable {
        String minF32Ir = """
                define float @min_expr_f32(ptr %a, ptr %b, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %acc = phi float [ 0x7FF0000000000000, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %pb = getelementptr inbounds float, ptr %b, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %d = fsub float %va, %vb
                  %c = fcmp nnan olt float %acc, %d
                  %acc.next = select i1 %c, float %acc, float %d
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  %res = phi float [ 0x7FF0000000000000, %entry ], [ %acc.next, %loop ]
                  ret float %res
                }
                """;
        MethodHandle minF32 = LlvmToBytecodeCompiler.compileIr(minF32Ir, "min_expr_f32");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
        assertEquals("getvReduce", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

        String maxI32Ir = """
                define i32 @max_expr_i32(ptr %a, ptr %b, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %acc = phi i32 [ -2147483648, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds i32, ptr %a, i64 %idx
                  %pb = getelementptr inbounds i32, ptr %b, i64 %idx
                  %va = load i32, ptr %pa, align 4
                  %vb = load i32, ptr %pb, align 4
                  %d = sub i32 %va, %vb
                  %c = icmp sgt i32 %acc, %d
                  %acc.next = select i1 %c, i32 %acc, i32 %d
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  %res = phi i32 [ -2147483648, %entry ], [ %acc.next, %loop ]
                  ret i32 %res
                }
                """;
        MethodHandle maxI32 = LlvmToBytecodeCompiler.compileIr(maxI32Ir, "max_expr_i32");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
        assertEquals("getvReduce", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

        // Fast-math guards: fadd without reassoc and fcmp without nnan must stay scalar
        String noReassoc = """
                define float @no_reassoc(ptr %a, ptr %b, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %acc = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %pb = getelementptr inbounds float, ptr %b, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %d = fsub float %va, %vb
                  %sq = fmul float %d, %d
                  %acc.next = fadd float %acc, %sq
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  %res = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
                  ret float %res
                }
                """;
        LlvmToBytecodeCompiler.compileIr(noReassoc, "no_reassoc");
        assertFalse(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized(), "fadd without reassoc must not vectorize");

        Random rng = new Random(606L);
        for (int n : SIZES) {
            long bytes = Math.max(4L, (long) n * 4L);
            long af = Unsafe.allocateMemory(bytes);
            long bf = Unsafe.allocateMemory(bytes);
            long ai = Unsafe.allocateMemory(bytes);
            long bi = Unsafe.allocateMemory(bytes);
            try {
                float expMin = Float.POSITIVE_INFINITY;
                int expMax = Integer.MIN_VALUE;
                for (int i = 0; i < n; i++) {
                    float vaf = rng.nextFloat() * 10.0f - 5.0f;
                    float vbf = rng.nextFloat() * 10.0f - 5.0f;
                    Unsafe.putFloat(null, af + (long) i * 4L, vaf);
                    Unsafe.putFloat(null, bf + (long) i * 4L, vbf);
                    expMin = Math.min(expMin, vaf - vbf);

                    int vai = rng.nextInt(1000) - 500;
                    int vbi = rng.nextInt(1000) - 500;
                    Unsafe.putInt(null, ai + (long) i * 4L, vai);
                    Unsafe.putInt(null, bi + (long) i * 4L, vbi);
                    expMax = Math.max(expMax, vai - vbi);
                }
                assertEquals(expMin, (float) minF32.invokeExact(af, bf, n), "min_expr_f32 n=" + n);
                assertEquals(expMax, (int) maxI32.invokeExact(ai, bi, n), "max_expr_i32 n=" + n);
            } finally {
                Unsafe.freeMemory(af);
                Unsafe.freeMemory(bf);
                Unsafe.freeMemory(ai);
                Unsafe.freeMemory(bi);
            }
        }
    }

    @Test
    void directionalRuntimeAliasingHandlesInPlaceBackwardAndForwardHazard() throws Throwable {
        // Direct unit checks on VectorKernelGenerator.overlaps(addrOut, addrIn, bytes)
        assertFalse(VectorKernelGenerator.overlaps(1000L, 1000L, 64L), "in-place is safe");
        assertFalse(VectorKernelGenerator.overlaps(996L, 1000L, 64L), "backward shift is safe");
        assertFalse(VectorKernelGenerator.overlaps(1064L, 1000L, 64L), "disjoint after end is safe");
        assertTrue(VectorKernelGenerator.overlaps(1004L, 1000L, 64L), "forward hazard must fall back");
        assertTrue(VectorKernelGenerator.overlaps(1060L, 1000L, 64L), "last-element forward hazard must fall back");
        assertFalse(VectorKernelGenerator.overlaps(1004L, 1000L, 0L), "zero bytes is safe");

        String ir = """
                define void @affine_map(ptr %in, ptr %out, float %alpha, float %beta, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %pi = getelementptr inbounds float, ptr %in, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %vi = load float, ptr %pi, align 4
                  %m = fmul float %vi, %alpha
                  %r = fadd float %m, %beta
                  %s = fmul float %r, %alpha
                  store float %s, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "affine_map");
        HyperLane.Report rep = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(rep.vectorized(), () -> "Expected vectorization, got: " + rep);
        assertEquals("getvExpr", rep.pattern());

        int n = 65;
        long totalBytes = (long) (n + 2) * 4L;
        long buf = Unsafe.allocateMemory(totalBytes);
        long ref = Unsafe.allocateMemory(totalBytes);
        try {
            // In-place: out == in
            for (int i = 0; i < n; i++) {
                float v = i * 0.5f - 10.0f;
                Unsafe.putFloat(null, buf + (long) i * 4L, v);
                Unsafe.putFloat(null, ref + (long) i * 4L, (v * 2.0f + 1.0f) * 2.0f);
            }
            mh.invokeExact(buf, buf, 2.0f, 1.0f, n);
            for (int i = 0; i < n; i++) {
                assertEquals(Unsafe.getFloat(null, ref + (long) i * 4L),
                        Unsafe.getFloat(null, buf + (long) i * 4L), 1e-5f, "in-place i=" + i);
            }

            // Backward shift: out < in (out[i] = (in[i + 1] * 1 + 1) * 1)
            for (int i = 0; i <= n; i++) {
                float v = i * 1.0f;
                Unsafe.putFloat(null, buf + (long) i * 4L, v);
                Unsafe.putFloat(null, ref + (long) i * 4L, v);
            }
            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(null, ref + (long) i * 4L,
                        (Unsafe.getFloat(null, ref + (long) (i + 1) * 4L) * 1.0f + 1.0f) * 1.0f);
            }
            mh.invokeExact(buf + 4L, buf, 1.0f, 1.0f, n);
            for (int i = 0; i < n; i++) {
                assertEquals(Unsafe.getFloat(null, ref + (long) i * 4L),
                        Unsafe.getFloat(null, buf + (long) i * 4L), 1e-5f, "backward i=" + i);
            }

            // Forward hazard: in < out < in + bytes (out[i + 1] = (out[i] * 1 + 1) * 1)
            for (int i = 0; i <= n; i++) {
                Unsafe.putFloat(null, buf + (long) i * 4L, 0.0f);
                Unsafe.putFloat(null, ref + (long) i * 4L, 0.0f);
            }
            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(null, ref + (long) (i + 1) * 4L,
                        (Unsafe.getFloat(null, ref + (long) i * 4L) * 1.0f + 1.0f) * 1.0f);
            }
            mh.invokeExact(buf, buf + 4L, 1.0f, 1.0f, n);
            for (int i = 0; i <= n; i++) {
                assertEquals(Unsafe.getFloat(null, ref + (long) i * 4L),
                        Unsafe.getFloat(null, buf + (long) i * 4L), 1e-5f, "forward i=" + i);
            }
        } finally {
            Unsafe.freeMemory(buf);
            Unsafe.freeMemory(ref);
        }
    }
}
