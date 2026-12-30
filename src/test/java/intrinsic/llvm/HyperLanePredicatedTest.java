package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import java.lang.invoke.MethodHandle;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class HyperLanePredicatedTest {
    private static final int[] BOUNDARY_LENGTHS = {0, 1, 3, 7, 8, 9, 65, 4097, 16385};

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void reluF32Select() throws Throwable {
        String ir = """
                define void @relu_f32_sel(ptr %x, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %px = getelementptr inbounds float, ptr %x, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %vx = load float, ptr %px, align 4
                  %gt = fcmp ogt float %vx, 0.0
                  %r = select i1 %gt, float %vx, float 0.0
                  store float %r, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "relu_f32_sel");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);

        Random rng = new Random(10L);
        for (int n : BOUNDARY_LENGTHS) {
            long bytes = Math.max(4L, (long) n * 4L);
            long x = Unsafe.allocateMemory(bytes);
            long out = Unsafe.allocateMemory(bytes);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putFloat(null, x + (long) i * 4L, rng.nextFloat() * 10f - 5f);
                }
                if (n >= 4) {
                    Unsafe.putFloat(null, x, -0.0f);
                    Unsafe.putFloat(null, x + 4L, Float.NaN);
                    Unsafe.putFloat(null, x + 8L, Float.POSITIVE_INFINITY);
                    Unsafe.putFloat(null, x + 12L, Float.NEGATIVE_INFINITY);
                }
                mh.invokeExact(x, out, n);
                for (int i = 0; i < n; i++) {
                    float vx = Unsafe.getFloat(null, x + (long) i * 4L);
                    float expected = vx > 0.0f ? vx : 0.0f;
                    float actual = Unsafe.getFloat(null, out + (long) i * 4L);
                    assertEquals(expected, actual, 0.0f, "n=" + n + " i=" + i);
                }
            } finally {
                Unsafe.freeMemory(x);
                Unsafe.freeMemory(out);
            }
        }
    }

    @Test
    void reluF64Select() throws Throwable {
        String ir = """
                define void @relu_f64_sel(ptr %x, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %px = getelementptr inbounds double, ptr %x, i64 %idx
                  %po = getelementptr inbounds double, ptr %out, i64 %idx
                  %vx = load double, ptr %px, align 8
                  %gt = fcmp ogt double %vx, 0.0
                  %r = select i1 %gt, double %vx, double 0.0
                  store double %r, ptr %po, align 8
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "relu_f64_sel");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);

        Random rng = new Random(11L);
        for (int n : BOUNDARY_LENGTHS) {
            long bytes = Math.max(8L, (long) n * 8L);
            long x = Unsafe.allocateMemory(bytes);
            long out = Unsafe.allocateMemory(bytes);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putDouble(null, x + (long) i * 8L, rng.nextDouble() * 10d - 5d);
                }
                if (n >= 4) {
                    Unsafe.putDouble(null, x, -0.0d);
                    Unsafe.putDouble(null, x + 8L, Double.NaN);
                    Unsafe.putDouble(null, x + 16L, Double.POSITIVE_INFINITY);
                    Unsafe.putDouble(null, x + 24L, Double.NEGATIVE_INFINITY);
                }
                mh.invokeExact(x, out, n);
                for (int i = 0; i < n; i++) {
                    double vx = Unsafe.getDouble(null, x + (long) i * 8L);
                    double expected = vx > 0.0d ? vx : 0.0d;
                    double actual = Unsafe.getDouble(null, out + (long) i * 8L);
                    assertEquals(expected, actual, 0.0d, "n=" + n + " i=" + i);
                }
            } finally {
                Unsafe.freeMemory(x);
                Unsafe.freeMemory(out);
            }
        }
    }

    @Test
    void leakyReluF32Diamond() throws Throwable {
        String ir = """
                define void @leaky_relu_f32_diamond(ptr %x, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %header, label %exit
                header:
                  %i = phi i32 [ 0, %entry ], [ %next, %merge ]
                  %idx = sext i32 %i to i64
                  %px = getelementptr inbounds float, ptr %x, i64 %idx
                  %vx = load float, ptr %px, align 4
                  %gt = fcmp ogt float %vx, 0.0
                  br i1 %gt, label %then, label %else
                then:
                  %pos = fmul float %vx, 1.0
                  br label %merge
                else:
                  %neg = fmul float %vx, 0.01
                  br label %merge
                merge:
                  %y = phi float [ %pos, %then ], [ %neg, %else ]
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  store float %y, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %header, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "leaky_relu_f32_diamond");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);

        Random rng = new Random(12L);
        for (int n : BOUNDARY_LENGTHS) {
            long bytes = Math.max(4L, (long) n * 4L);
            long x = Unsafe.allocateMemory(bytes);
            long out = Unsafe.allocateMemory(bytes);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putFloat(null, x + (long) i * 4L, rng.nextFloat() * 20f - 10f);
                }
                mh.invokeExact(x, out, n);
                for (int i = 0; i < n; i++) {
                    float vx = Unsafe.getFloat(null, x + (long) i * 4L);
                    float expected = vx > 0.0f ? vx : vx * 0.01f;
                    float actual = Unsafe.getFloat(null, out + (long) i * 4L);
                    assertEquals(expected, actual, 1e-5f, "n=" + n + " i=" + i);
                }
            } finally {
                Unsafe.freeMemory(x);
                Unsafe.freeMemory(out);
            }
        }
    }

    @Test
    void leakyReluF64Diamond() throws Throwable {
        String ir = """
                define void @leaky_relu_f64_diamond(ptr %x, double %alpha, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %header, label %exit
                header:
                  %i = phi i32 [ 0, %entry ], [ %next, %merge ]
                  %idx = sext i32 %i to i64
                  %px = getelementptr inbounds double, ptr %x, i64 %idx
                  %vx = load double, ptr %px, align 8
                  %gt = fcmp ogt double %vx, 0.0
                  br i1 %gt, label %then, label %else
                then:
                  br label %merge
                else:
                  %neg = fmul double %vx, %alpha
                  br label %merge
                merge:
                  %y = phi double [ %vx, %then ], [ %neg, %else ]
                  %po = getelementptr inbounds double, ptr %out, i64 %idx
                  store double %y, ptr %po, align 8
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %header, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "leaky_relu_f64_diamond");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);

        Random rng = new Random(13L);
        double alpha = 0.01d;
        for (int n : BOUNDARY_LENGTHS) {
            long bytes = Math.max(8L, (long) n * 8L);
            long x = Unsafe.allocateMemory(bytes);
            long out = Unsafe.allocateMemory(bytes);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putDouble(null, x + (long) i * 8L, rng.nextDouble() * 20d - 10d);
                }
                mh.invokeExact(x, alpha, out, n);
                for (int i = 0; i < n; i++) {
                    double vx = Unsafe.getDouble(null, x + (long) i * 8L);
                    double expected = vx > 0.0d ? vx : vx * alpha;
                    double actual = Unsafe.getDouble(null, out + (long) i * 8L);
                    assertEquals(expected, actual, 1e-12d, "n=" + n + " i=" + i);
                }
            } finally {
                Unsafe.freeMemory(x);
                Unsafe.freeMemory(out);
            }
        }
    }

    @Test
    void conditionalBitmaskI32SignedAndUnsigned() throws Throwable {
        String ir = """
                define void @cond_mask_i32(ptr %a, i32 %thresh, i32 %mask, i32 %fallback, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds i32, ptr %a, i64 %idx
                  %po = getelementptr inbounds i32, ptr %out, i64 %idx
                  %va = load i32, ptr %pa, align 4
                  %ge = icmp sge i32 %va, %thresh
                  %masked = and i32 %va, %mask
                  %r = select i1 %ge, i32 %masked, i32 %fallback
                  store i32 %r, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "cond_mask_i32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);

        Random rng = new Random(14L);
        int thresh = 100;
        int mask = 0x0F0F_0F0F;
        int fallback = -42;
        for (int n : BOUNDARY_LENGTHS) {
            long bytes = Math.max(4L, (long) n * 4L);
            long a = Unsafe.allocateMemory(bytes);
            long out = Unsafe.allocateMemory(bytes);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putInt(null, a + (long) i * 4L, rng.nextInt());
                }
                mh.invokeExact(a, thresh, mask, fallback, out, n);
                for (int i = 0; i < n; i++) {
                    int va = Unsafe.getInt(null, a + (long) i * 4L);
                    int expected = (va >= thresh) ? (va & mask) : fallback;
                    int actual = Unsafe.getInt(null, out + (long) i * 4L);
                    assertEquals(expected, actual, "n=" + n + " i=" + i);
                }
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(out);
            }
        }

        String irUnsigned = """
                define void @cond_ult_i32(ptr %a, i32 %thresh, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds i32, ptr %a, i64 %idx
                  %po = getelementptr inbounds i32, ptr %out, i64 %idx
                  %va = load i32, ptr %pa, align 4
                  %lt = icmp ult i32 %va, %thresh
                  %r = select i1 %lt, i32 %va, i32 %thresh
                  store i32 %r, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mhU = LlvmToBytecodeCompiler.compileIr(irUnsigned, "cond_ult_i32");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
        int n = 65;
        long a = Unsafe.allocateMemory((long) n * 4L);
        long out = Unsafe.allocateMemory((long) n * 4L);
        try {
            int uThresh = 0x8000_0005;
            for (int i = 0; i < n; i++) {
                Unsafe.putInt(null, a + (long) i * 4L, (i % 3 == 0) ? -1 : i * 100);
            }
            mhU.invokeExact(a, uThresh, out, n);
            for (int i = 0; i < n; i++) {
                int va = Unsafe.getInt(null, a + (long) i * 4L);
                int expected = (Integer.compareUnsigned(va, uThresh) < 0) ? va : uThresh;
                assertEquals(expected, Unsafe.getInt(null, out + (long) i * 4L), "i=" + i);
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(out);
        }
    }

    @Test
    void conditionalBitmaskI64SignedAndUnsigned() throws Throwable {
        String ir = """
                define void @cond_mask_i64(ptr %a, i64 %thresh, i64 %mask, i64 %fallback, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds i64, ptr %a, i64 %idx
                  %po = getelementptr inbounds i64, ptr %out, i64 %idx
                  %va = load i64, ptr %pa, align 8
                  %lt = icmp ult i64 %va, %thresh
                  %masked = and i64 %va, %mask
                  %r = select i1 %lt, i64 %masked, i64 %fallback
                  store i64 %r, ptr %po, align 8
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "cond_mask_i64");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);

        Random rng = new Random(15L);
        long thresh = 0x8000_0000_0000_0005L;
        long mask = 0x00FF_00FF_00FF_00FFL;
        long fallback = -999L;
        for (int n : BOUNDARY_LENGTHS) {
            long bytes = Math.max(8L, (long) n * 8L);
            long a = Unsafe.allocateMemory(bytes);
            long out = Unsafe.allocateMemory(bytes);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putLong(null, a + (long) i * 8L, rng.nextLong());
                }
                mh.invokeExact(a, thresh, mask, fallback, out, n);
                for (int i = 0; i < n; i++) {
                    long va = Unsafe.getLong(null, a + (long) i * 8L);
                    long expected = (Long.compareUnsigned(va, thresh) < 0) ? (va & mask) : fallback;
                    long actual = Unsafe.getLong(null, out + (long) i * 8L);
                    assertEquals(expected, actual, "n=" + n + " i=" + i);
                }
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(out);
            }
        }
    }

    @Test
    void partialOverlapAliasFallbackF32() throws Throwable {
        String ir = """
                define void @relu_alias_f32(ptr %x, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %px = getelementptr inbounds float, ptr %x, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %vx = load float, ptr %px, align 4
                  %gt = fcmp ogt float %vx, 0.0
                  %r = select i1 %gt, float %vx, float 0.0
                  store float %r, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "relu_alias_f32");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());

        int n = 64;
        int total = n + 4;
        long buf = Unsafe.allocateMemory((long) total * 4L);
        float[] ref = new float[total];
        try {
            Random rng = new Random(99L);
            for (int i = 0; i < total; i++) {
                float v = rng.nextFloat() * 10f - 5f;
                Unsafe.putFloat(null, buf + (long) i * 4L, v);
                ref[i] = v;
            }
            // Sequential reference for out = a + 4
            for (int i = 0; i < n; i++) {
                float vx = ref[i];
                ref[i + 4] = vx > 0.0f ? vx : 0.0f;
            }
            mh.invokeExact(buf, buf + 16L, n);
            for (int i = 0; i < total; i++) {
                assertEquals(ref[i], Unsafe.getFloat(null, buf + (long) i * 4L), 0.0f, "i=" + i);
            }
        } finally {
            Unsafe.freeMemory(buf);
        }
    }
}
