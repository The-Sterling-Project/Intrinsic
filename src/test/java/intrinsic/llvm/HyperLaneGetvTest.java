package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import java.lang.invoke.MethodHandle;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class HyperLaneGetvTest {
    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void vectorizesPolynomialF32() throws Throwable {
        String ir = """
                define void @poly_f32(ptr %a, ptr %b, ptr %c, float %alpha, float %beta, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %pb = getelementptr inbounds float, ptr %b, i64 %idx
                  %pc = getelementptr inbounds float, ptr %c, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %vc = load float, ptr %pc, align 4
                  %m = fmul float %va, %vb
                  %s = fadd float %m, %vc
                  %s2 = fmul float %s, %alpha
                  %r = fsub float %s2, %beta
                  store float %r, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "poly_f32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertTrue(report.breakEvenN() > 0, () -> "breakEvenN should be > 0, got: " + report);
        assertTrue(report.arithmeticIntensity() > 0.0, () -> "arithmeticIntensity should be > 0, got: " + report);

        Random rng = new Random(1L);
        for (int n : new int[]{3, 7, 8, 9, 65, 4097, 16385}) {
            float alpha = 1.25f;
            float beta = 0.5f;
            long a = Unsafe.allocateMemory((long) n * 4L);
            long b = Unsafe.allocateMemory((long) n * 4L);
            long c = Unsafe.allocateMemory((long) n * 4L);
            long out = Unsafe.allocateMemory((long) n * 4L);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putFloat(null, a + (long) i * 4L, rng.nextFloat() * 10f - 5f);
                    Unsafe.putFloat(null, b + (long) i * 4L, rng.nextFloat() * 10f - 5f);
                    Unsafe.putFloat(null, c + (long) i * 4L, rng.nextFloat() * 10f - 5f);
                }
                mh.invokeExact(a, b, c, alpha, beta, out, n);
                for (int i = 0; i < n; i++) {
                    float va = Unsafe.getFloat(null, a + (long) i * 4L);
                    float vb = Unsafe.getFloat(null, b + (long) i * 4L);
                    float vc = Unsafe.getFloat(null, c + (long) i * 4L);
                    float expected = ((va * vb) + vc) * alpha - beta;
                    float actual = Unsafe.getFloat(null, out + (long) i * 4L);
                    assertEquals(expected, actual, 1e-4f, "n=" + n + " i=" + i);
                }
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
                Unsafe.freeMemory(c);
                Unsafe.freeMemory(out);
            }
        }
    }

    @Test
    void vectorizesPolynomialF64() throws Throwable {
        String ir = """
                define void @poly_f64(ptr %a, ptr %b, ptr %c, double %alpha, double %beta, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds double, ptr %a, i64 %idx
                  %pb = getelementptr inbounds double, ptr %b, i64 %idx
                  %pc = getelementptr inbounds double, ptr %c, i64 %idx
                  %po = getelementptr inbounds double, ptr %out, i64 %idx
                  %va = load double, ptr %pa, align 8
                  %vb = load double, ptr %pb, align 8
                  %vc = load double, ptr %pc, align 8
                  %m = fmul double %va, %vb
                  %s = fadd double %m, %vc
                  %s2 = fmul double %s, %alpha
                  %r = fsub double %s2, %beta
                  store double %r, ptr %po, align 8
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "poly_f64");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);

        Random rng = new Random(2L);
        for (int n : new int[]{3, 7, 8, 9, 65, 4097}) {
            double alpha = 1.25d;
            double beta = 0.5d;
            long a = Unsafe.allocateMemory((long) n * 8L);
            long b = Unsafe.allocateMemory((long) n * 8L);
            long c = Unsafe.allocateMemory((long) n * 8L);
            long out = Unsafe.allocateMemory((long) n * 8L);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putDouble(null, a + (long) i * 8L, rng.nextDouble() * 10.0 - 5.0);
                    Unsafe.putDouble(null, b + (long) i * 8L, rng.nextDouble() * 10.0 - 5.0);
                    Unsafe.putDouble(null, c + (long) i * 8L, rng.nextDouble() * 10.0 - 5.0);
                }
                mh.invokeExact(a, b, c, alpha, beta, out, n);
                for (int i = 0; i < n; i++) {
                    double va = Unsafe.getDouble(null, a + (long) i * 8L);
                    double vb = Unsafe.getDouble(null, b + (long) i * 8L);
                    double vc = Unsafe.getDouble(null, c + (long) i * 8L);
                    double expected = ((va * vb) + vc) * alpha - beta;
                    double actual = Unsafe.getDouble(null, out + (long) i * 8L);
                    assertEquals(expected, actual, 1e-9, "n=" + n + " i=" + i);
                }
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
                Unsafe.freeMemory(c);
                Unsafe.freeMemory(out);
            }
        }
    }

    @Test
    void vectorizesDistanceF32WithCseAndSqrt() throws Throwable {
        String ir = """
                define void @dist_f32(ptr %x, ptr %y, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %px = getelementptr inbounds float, ptr %x, i64 %idx
                  %py = getelementptr inbounds float, ptr %y, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %vx = load float, ptr %px, align 4
                  %vy = load float, ptr %py, align 4
                  %xx = fmul float %vx, %vx
                  %yy = fmul float %vy, %vy
                  %sum = fadd float %xx, %yy
                  %d = call float @llvm.sqrt.f32(float %sum)
                  store float %d, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                declare float @llvm.sqrt.f32(float)
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "dist_f32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertTrue(report.breakEvenN() > 0, () -> "breakEvenN should be > 0, got: " + report);

        Random rng = new Random(3L);
        for (int n : new int[]{3, 7, 8, 9, 65, 4097}) {
            long x = Unsafe.allocateMemory((long) n * 4L);
            long y = Unsafe.allocateMemory((long) n * 4L);
            long out = Unsafe.allocateMemory((long) n * 4L);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putFloat(null, x + (long) i * 4L, rng.nextFloat() * 4f - 2f);
                    Unsafe.putFloat(null, y + (long) i * 4L, rng.nextFloat() * 4f - 2f);
                }
                mh.invokeExact(x, y, out, n);
                for (int i = 0; i < n; i++) {
                    float vx = Unsafe.getFloat(null, x + (long) i * 4L);
                    float vy = Unsafe.getFloat(null, y + (long) i * 4L);
                    float expected = (float) Math.sqrt((double) (vx * vx + vy * vy));
                    float actual = Unsafe.getFloat(null, out + (long) i * 4L);
                    assertEquals(expected, actual, 1e-5f, "n=" + n + " i=" + i);
                }
            } finally {
                Unsafe.freeMemory(x);
                Unsafe.freeMemory(y);
                Unsafe.freeMemory(out);
            }
        }
    }

    @Test
    void vectorizesClampF32() throws Throwable {
        String ir = """
                define void @clamp_f32(ptr %a, ptr %b, float %alpha, float %lo, float %hi, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %pb = getelementptr inbounds float, ptr %b, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %scaled = fmul float %va, %alpha
                  %sum = fadd float %scaled, %vb
                  %mx = call nnan float @llvm.maxnum.f32(float %sum, float %lo)
                  %mn = call nnan float @llvm.minnum.f32(float %mx, float %hi)
                  store float %mn, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                declare float @llvm.maxnum.f32(float, float)
                declare float @llvm.minnum.f32(float, float)
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "clamp_f32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);

        Random rng = new Random(4L);
        for (int n : new int[]{3, 7, 8, 9, 65, 4097}) {
            float alpha = 0.75f;
            float lo = -1.0f;
            float hi = 1.0f;
            long a = Unsafe.allocateMemory((long) n * 4L);
            long b = Unsafe.allocateMemory((long) n * 4L);
            long out = Unsafe.allocateMemory((long) n * 4L);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putFloat(null, a + (long) i * 4L, rng.nextFloat() * 6f - 3f);
                    Unsafe.putFloat(null, b + (long) i * 4L, rng.nextFloat() * 2f - 1f);
                }
                mh.invokeExact(a, b, alpha, lo, hi, out, n);
                for (int i = 0; i < n; i++) {
                    float va = Unsafe.getFloat(null, a + (long) i * 4L);
                    float vb = Unsafe.getFloat(null, b + (long) i * 4L);
                    float expected = Math.min(Math.max(va * alpha + vb, lo), hi);
                    float actual = Unsafe.getFloat(null, out + (long) i * 4L);
                    assertEquals(expected, actual, 1e-5f, "n=" + n + " i=" + i);
                }
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
                Unsafe.freeMemory(out);
            }
        }
    }

    @Test
    void vectorizesBitwiseArithmeticI32() throws Throwable {
        String ir = """
                define void @bitmix_i32(ptr %a, ptr %b, ptr %c, i32 %mask, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds i32, ptr %a, i64 %idx
                  %pb = getelementptr inbounds i32, ptr %b, i64 %idx
                  %pc = getelementptr inbounds i32, ptr %c, i64 %idx
                  %po = getelementptr inbounds i32, ptr %out, i64 %idx
                  %va = load i32, ptr %pa, align 4
                  %vb = load i32, ptr %pb, align 4
                  %vc = load i32, ptr %pc, align 4
                  %x = xor i32 %va, %vb
                  %s = add i32 %x, %vc
                  %r = and i32 %s, %mask
                  store i32 %r, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "bitmix_i32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);

        Random rng = new Random(5L);
        for (int n : new int[]{3, 7, 8, 9, 65, 4097}) {
            int mask = 0x7fffffff;
            long a = Unsafe.allocateMemory((long) n * 4L);
            long b = Unsafe.allocateMemory((long) n * 4L);
            long c = Unsafe.allocateMemory((long) n * 4L);
            long out = Unsafe.allocateMemory((long) n * 4L);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putInt(null, a + (long) i * 4L, rng.nextInt());
                    Unsafe.putInt(null, b + (long) i * 4L, rng.nextInt());
                    Unsafe.putInt(null, c + (long) i * 4L, rng.nextInt());
                }
                mh.invokeExact(a, b, c, mask, out, n);
                for (int i = 0; i < n; i++) {
                    int va = Unsafe.getInt(null, a + (long) i * 4L);
                    int vb = Unsafe.getInt(null, b + (long) i * 4L);
                    int vc = Unsafe.getInt(null, c + (long) i * 4L);
                    int expected = ((va ^ vb) + vc) & mask;
                    int actual = Unsafe.getInt(null, out + (long) i * 4L);
                    assertEquals(expected, actual, "n=" + n + " i=" + i);
                }
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
                Unsafe.freeMemory(c);
                Unsafe.freeMemory(out);
            }
        }
    }

    @Test
    void vectorizesBitwiseArithmeticI64() throws Throwable {
        String ir = """
                define void @bitmix_i64(ptr %a, ptr %b, ptr %c, i64 %mask, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds i64, ptr %a, i64 %idx
                  %pb = getelementptr inbounds i64, ptr %b, i64 %idx
                  %pc = getelementptr inbounds i64, ptr %c, i64 %idx
                  %po = getelementptr inbounds i64, ptr %out, i64 %idx
                  %va = load i64, ptr %pa, align 8
                  %vb = load i64, ptr %pb, align 8
                  %vc = load i64, ptr %pc, align 8
                  %x = xor i64 %va, %vb
                  %s = add i64 %x, %vc
                  %r = and i64 %s, %mask
                  store i64 %r, ptr %po, align 8
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "bitmix_i64");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);

        Random rng = new Random(6L);
        for (int n : new int[]{3, 7, 8, 9, 65, 4097}) {
            long mask = 0x7fffffffffffffffL;
            long a = Unsafe.allocateMemory((long) n * 8L);
            long b = Unsafe.allocateMemory((long) n * 8L);
            long c = Unsafe.allocateMemory((long) n * 8L);
            long out = Unsafe.allocateMemory((long) n * 8L);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putLong(null, a + (long) i * 8L, rng.nextLong());
                    Unsafe.putLong(null, b + (long) i * 8L, rng.nextLong());
                    Unsafe.putLong(null, c + (long) i * 8L, rng.nextLong());
                }
                mh.invokeExact(a, b, c, mask, out, n);
                for (int i = 0; i < n; i++) {
                    long va = Unsafe.getLong(null, a + (long) i * 8L);
                    long vb = Unsafe.getLong(null, b + (long) i * 8L);
                    long vc = Unsafe.getLong(null, c + (long) i * 8L);
                    long expected = ((va ^ vb) + vc) & mask;
                    long actual = Unsafe.getLong(null, out + (long) i * 8L);
                    assertEquals(expected, actual, "n=" + n + " i=" + i);
                }
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
                Unsafe.freeMemory(c);
                Unsafe.freeMemory(out);
            }
        }
    }

    @Test
    void deepTreeDoesNotCrash() throws Throwable {
        // deep chain to stress register pressure, should still vectorize (possibly with lower unroll)
        String ir = """
                define void @deep_f32(ptr %a, ptr %b, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %pb = getelementptr inbounds float, ptr %b, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %t1 = fadd float %va, %vb
                  %t2 = fmul float %t1, %va
                  %t3 = fadd float %t2, %vb
                  %t4 = fmul float %t3, %va
                  %t5 = fadd float %t4, %vb
                  %t6 = fmul float %t5, %va
                  %t7 = fadd float %t6, %vb
                  %t8 = fmul float %t7, %va
                  %t9 = fadd float %t8, %vb
                  %t10 = fmul float %t9, %va
                  store float %t10, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "deep_f32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);

        Random rng = new Random(7L);
        for (int n : new int[]{3, 7, 8, 9, 65, 4097}) {
            long a = Unsafe.allocateMemory((long) n * 4L);
            long b = Unsafe.allocateMemory((long) n * 4L);
            long out = Unsafe.allocateMemory((long) n * 4L);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putFloat(null, a + (long) i * 4L, rng.nextFloat() * 2f - 1f);
                    Unsafe.putFloat(null, b + (long) i * 4L, rng.nextFloat() * 2f - 1f);
                }
                mh.invokeExact(a, b, out, n);
                for (int i = 0; i < n; i++) {
                    float va = Unsafe.getFloat(null, a + (long) i * 4L);
                    float vb = Unsafe.getFloat(null, b + (long) i * 4L);
                    float t = va + vb;
                    t = t * va;
                    t = t + vb;
                    t = t * va;
                    t = t + vb;
                    t = t * va;
                    t = t + vb;
                    t = t * va;
                    t = t + vb;
                    t = t * va;
                    float actual = Unsafe.getFloat(null, out + (long) i * 4L);
                    assertEquals(t, actual, 1e-3f, "n=" + n + " i=" + i);
                }
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
                Unsafe.freeMemory(out);
            }
        }
    }

    @Test
    void aliasSafetyPartialOverlapFallsBack() throws Throwable {
        String ir = """
                define void @alias_f32(ptr %a, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %t = fadd float %va, 1.0
                  %r = fmul float %t, %t
                  store float %r, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "alias_f32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);

        int n = 65;
        long a = Unsafe.allocateMemory((long) (n + 2) * 4L);
        try {
            for (int i = 0; i < n + 2; i++) {
                Unsafe.putFloat(null, a + (long) i * 4L, (float) (i + 1));
            }
            long out = a + 4L; // partial overlap
            mh.invokeExact(a, out, n);
            // scalar reference
            float[] refIn = new float[n + 2];
            for (int i = 0; i < n + 2; i++) refIn[i] = (float) (i + 1);
            float[] refOut = refIn.clone();
            // scalar behavior on original memory layout: reading from a, writing to out=a+4 means overlap
            // compute expected by simulating scalar loop on same array
            for (int i = 0; i < n; i++) {
                float t = refOut[i] + 1.0f;
                refOut[i + 1] = t * t;
            }
            for (int i = 0; i < n; i++) {
                float expected = refOut[i + 1];
                float actual = Unsafe.getFloat(null, out + (long) i * 4L);
                assertEquals(expected, actual, 1e-5f, "i=" + i);
            }
        } finally {
            Unsafe.freeMemory(a);
        }
    }
}
