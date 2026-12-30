package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import java.lang.invoke.MethodHandle;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class HyperLaneStridedGatherTest {
    private static final int[] BOUNDARY_LENGTHS = {3, 7, 8, 9, 65, 4097, 16385};

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void aosParticleVelocityUpdateF32() throws Throwable {
        String ir = """
                define void @particle_vx(ptr %p, float %dt, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %i6 = mul i32 %i, 6
                  %ivx = add i32 %i6, 2
                  %iax = add i32 %i6, 5
                  %ivx64 = sext i32 %ivx to i64
                  %iax64 = sext i32 %iax to i64
                  %pvx = getelementptr inbounds float, ptr %p, i64 %ivx64
                  %pax = getelementptr inbounds float, ptr %p, i64 %iax64
                  %vx = load float, ptr %pvx, align 4
                  %ax = load float, ptr %pax, align 4
                  %dv = fmul float %ax, %dt
                  %nvx = fadd float %vx, %dv
                  store float %nvx, ptr %pvx, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "particle_vx");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);

        Random rng = new Random(101L);
        float dt = 0.016f;
        for (int n : BOUNDARY_LENGTHS) {
            int total = n * 6;
            long p = Unsafe.allocateMemory((long) total * 4L);
            float[] ref = new float[total];
            try {
                for (int i = 0; i < total; i++) {
                    float v = rng.nextFloat() * 10f - 5f;
                    Unsafe.putFloat(null, p + (long) i * 4L, v);
                    ref[i] = v;
                }
                for (int i = 0; i < n; i++) {
                    ref[i * 6 + 2] = ref[i * 6 + 2] + ref[i * 6 + 5] * dt;
                }
                mh.invokeExact(p, dt, n);
                for (int i = 0; i < total; i++) {
                    assertEquals(ref[i], Unsafe.getFloat(null, p + (long) i * 4L), 1e-5f, "n=" + n + " i=" + i);
                }
            } finally {
                Unsafe.freeMemory(p);
            }
        }
    }

    @Test
    void rgbaChannelScaleF32() throws Throwable {
        String ir = """
                define void @rgba_scale_g(ptr %rgba, float %gain, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %i4 = mul i32 %i, 4
                  %ig = add i32 %i4, 1
                  %ig64 = sext i32 %ig to i64
                  %pg = getelementptr inbounds float, ptr %rgba, i64 %ig64
                  %vg = load float, ptr %pg, align 4
                  %r = fmul float %vg, %gain
                  store float %r, ptr %pg, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "rgba_scale_g");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);

        Random rng = new Random(102L);
        float gain = 1.5f;
        int n = 65;
        int total = n * 4;
        long buf = Unsafe.allocateMemory((long) total * 4L);
        float[] ref = new float[total];
        try {
            for (int i = 0; i < total; i++) {
                float v = rng.nextFloat();
                Unsafe.putFloat(null, buf + (long) i * 4L, v);
                ref[i] = v;
            }
            for (int i = 0; i < n; i++) {
                ref[i * 4 + 1] = ref[i * 4 + 1] * gain;
            }
            mh.invokeExact(buf, gain, n);
            for (int i = 0; i < total; i++) {
                assertEquals(ref[i], Unsafe.getFloat(null, buf + (long) i * 4L), 1e-6f, "i=" + i);
            }
        } finally {
            Unsafe.freeMemory(buf);
        }
    }

    @Test
    void dynamicStrideSpecializationF32() throws Throwable {
        String ir = """
                define void @dyn_stride_f32(ptr %in, i32 %stride, float %scale, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = mul i32 %i, %stride
                  %idx64 = sext i32 %idx to i64
                  %oi64 = sext i32 %i to i64
                  %pi = getelementptr inbounds float, ptr %in, i64 %idx64
                  %po = getelementptr inbounds float, ptr %out, i64 %oi64
                  %v = load float, ptr %pi, align 4
                  %r = fmul float %v, %scale
                  store float %r, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "dyn_stride_f32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertTrue(report.toString().contains("unit-stride fast path"), () -> "Expected unit-stride fast path, got: " + report);

        Random rng = new Random(103L);
        float scale = 2.25f;
        for (int stride : new int[]{1, 3}) {
            for (int n : BOUNDARY_LENGTHS) {
                long in = Unsafe.allocateMemory((long) n * stride * 4L);
                long out = Unsafe.allocateMemory((long) n * 4L);
                try {
                    for (int i = 0; i < n * stride; i++) {
                        Unsafe.putFloat(null, in + (long) i * 4L, rng.nextFloat() * 10f - 5f);
                    }
                    mh.invokeExact(in, stride, scale, out, n);
                    for (int i = 0; i < n; i++) {
                        float expected = Unsafe.getFloat(null, in + (long) i * stride * 4L) * scale;
                        assertEquals(expected, Unsafe.getFloat(null, out + (long) i * 4L), 1e-5f,
                                "stride=" + stride + " n=" + n + " i=" + i);
                    }
                } finally {
                    Unsafe.freeMemory(in);
                    Unsafe.freeMemory(out);
                }
            }
        }
    }

    @Test
    void dynamicStrideSpecializationF64() throws Throwable {
        String ir = """
                define void @dyn_stride_f64(ptr %in, i32 %stride, double %scale, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = mul i32 %i, %stride
                  %idx64 = sext i32 %idx to i64
                  %oi64 = sext i32 %i to i64
                  %pi = getelementptr inbounds double, ptr %in, i64 %idx64
                  %po = getelementptr inbounds double, ptr %out, i64 %oi64
                  %v = load double, ptr %pi, align 8
                  %r = fmul double %v, %scale
                  store double %r, ptr %po, align 8
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "dyn_stride_f64");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertTrue(report.toString().contains("unit-stride fast path"), () -> "Expected unit-stride fast path, got: " + report);

        Random rng = new Random(104L);
        double scale = 3.5d;
        for (int stride : new int[]{1, 3}) {
            int n = 65;
            long in = Unsafe.allocateMemory((long) n * stride * 8L);
            long out = Unsafe.allocateMemory((long) n * 8L);
            try {
                for (int i = 0; i < n * stride; i++) {
                    Unsafe.putDouble(null, in + (long) i * 8L, rng.nextDouble() * 10d - 5d);
                }
                mh.invokeExact(in, stride, scale, out, n);
                for (int i = 0; i < n; i++) {
                    double expected = Unsafe.getDouble(null, in + (long) i * stride * 8L) * scale;
                    assertEquals(expected, Unsafe.getDouble(null, out + (long) i * 8L), 1e-12d);
                }
            } finally {
                Unsafe.freeMemory(in);
                Unsafe.freeMemory(out);
            }
        }
    }

    @Test
    void dynamicStrideSpecializationI32AndI64() throws Throwable {
        String irI32 = """
                define void @dyn_stride_i32(ptr %in, i32 %stride, i32 %addv, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = mul i32 %i, %stride
                  %idx64 = sext i32 %idx to i64
                  %oi64 = sext i32 %i to i64
                  %pi = getelementptr inbounds i32, ptr %in, i64 %idx64
                  %po = getelementptr inbounds i32, ptr %out, i64 %oi64
                  %v = load i32, ptr %pi, align 4
                  %r = add i32 %v, %addv
                  store i32 %r, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh32 = LlvmToBytecodeCompiler.compileIr(irI32, "dyn_stride_i32");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().toString().contains("unit-stride fast path"));

        for (int stride : new int[]{1, 3}) {
            int n = 65;
            long in = Unsafe.allocateMemory((long) n * stride * 4L);
            long out = Unsafe.allocateMemory((long) n * 4L);
            try {
                for (int i = 0; i < n * stride; i++) Unsafe.putInt(null, in + (long) i * 4L, i * 7 - 20);
                mh32.invokeExact(in, stride, 42, out, n);
                for (int i = 0; i < n; i++) {
                    assertEquals(Unsafe.getInt(null, in + (long) i * stride * 4L) + 42,
                            Unsafe.getInt(null, out + (long) i * 4L));
                }
            } finally {
                Unsafe.freeMemory(in);
                Unsafe.freeMemory(out);
            }
        }

        String irI64 = """
                define void @dyn_stride_i64(ptr %in, i32 %stride, i64 %addv, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = mul i32 %i, %stride
                  %idx64 = sext i32 %idx to i64
                  %oi64 = sext i32 %i to i64
                  %pi = getelementptr inbounds i64, ptr %in, i64 %idx64
                  %po = getelementptr inbounds i64, ptr %out, i64 %oi64
                  %v = load i64, ptr %pi, align 8
                  %r = add i64 %v, %addv
                  store i64 %r, ptr %po, align 8
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh64 = LlvmToBytecodeCompiler.compileIr(irI64, "dyn_stride_i64");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().toString().contains("unit-stride fast path"));

        for (int stride : new int[]{1, 3}) {
            int n = 65;
            long in = Unsafe.allocateMemory((long) n * stride * 8L);
            long out = Unsafe.allocateMemory((long) n * 8L);
            try {
                for (int i = 0; i < n * stride; i++) Unsafe.putLong(null, in + (long) i * 8L, i * 11L - 50L);
                mh64.invokeExact(in, stride, 1000L, out, n);
                for (int i = 0; i < n; i++) {
                    assertEquals(Unsafe.getLong(null, in + (long) i * stride * 8L) + 1000L,
                            Unsafe.getLong(null, out + (long) i * 8L));
                }
            } finally {
                Unsafe.freeMemory(in);
                Unsafe.freeMemory(out);
            }
        }
    }

    @Test
    void indexedGatherF32AndI32() throws Throwable {
        String irF32 = """
                define void @gather_f32(ptr %lut, ptr %idx, ptr %scale, float %bias, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %i64 = sext i32 %i to i64
                  %pidx = getelementptr inbounds i32, ptr %idx, i64 %i64
                  %k = load i32, ptr %pidx, align 4
                  %k64 = sext i32 %k to i64
                  %plut = getelementptr inbounds float, ptr %lut, i64 %k64
                  %vl = load float, ptr %plut, align 4
                  %ps = getelementptr inbounds float, ptr %scale, i64 %i64
                  %vs = load float, ptr %ps, align 4
                  %m = fmul float %vl, %vs
                  %r = fadd float %m, %bias
                  %po = getelementptr inbounds float, ptr %out, i64 %i64
                  store float %r, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mhF = LlvmToBytecodeCompiler.compileIr(irF32, "gather_f32");
        HyperLane.Report repF = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(repF.vectorized(), () -> "Expected vectorization, got: " + repF);
        assertTrue(repF.toString().contains("indexed gather"), () -> "Expected indexed gather, got: " + repF);

        int lutSize = 256;
        Random rng = new Random(105L);
        long lut = Unsafe.allocateMemory((long) lutSize * 4L);
        try {
            for (int i = 0; i < lutSize; i++) {
                Unsafe.putFloat(null, lut + (long) i * 4L, rng.nextFloat() * 100f);
            }
            float bias = 1.25f;
            for (int n : BOUNDARY_LENGTHS) {
                long idx = Unsafe.allocateMemory((long) n * 4L);
                long scale = Unsafe.allocateMemory((long) n * 4L);
                long out = Unsafe.allocateMemory((long) n * 4L);
                try {
                    for (int i = 0; i < n; i++) {
                        Unsafe.putInt(null, idx + (long) i * 4L, rng.nextInt(lutSize));
                        Unsafe.putFloat(null, scale + (long) i * 4L, rng.nextFloat() * 2f - 1f);
                    }
                    mhF.invokeExact(lut, idx, scale, bias, out, n);
                    for (int i = 0; i < n; i++) {
                        int k = Unsafe.getInt(null, idx + (long) i * 4L);
                        float expected = Unsafe.getFloat(null, lut + (long) k * 4L) * Unsafe.getFloat(null, scale + (long) i * 4L) + bias;
                        assertEquals(expected, Unsafe.getFloat(null, out + (long) i * 4L), 1e-4f, "n=" + n + " i=" + i);
                    }
                } finally {
                    Unsafe.freeMemory(idx);
                    Unsafe.freeMemory(scale);
                    Unsafe.freeMemory(out);
                }
            }
        } finally {
            Unsafe.freeMemory(lut);
        }

        String irI32 = """
                define void @gather_i32(ptr %lut, ptr %idx, ptr %scale, i32 %bias, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %i64 = sext i32 %i to i64
                  %pidx = getelementptr inbounds i32, ptr %idx, i64 %i64
                  %k = load i32, ptr %pidx, align 4
                  %k64 = sext i32 %k to i64
                  %plut = getelementptr inbounds i32, ptr %lut, i64 %k64
                  %vl = load i32, ptr %plut, align 4
                  %ps = getelementptr inbounds i32, ptr %scale, i64 %i64
                  %vs = load i32, ptr %ps, align 4
                  %m = mul i32 %vl, %vs
                  %r = add i32 %m, %bias
                  %po = getelementptr inbounds i32, ptr %out, i64 %i64
                  store i32 %r, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mhI = LlvmToBytecodeCompiler.compileIr(irI32, "gather_i32");
        HyperLane.Report repI = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(repI.vectorized(), () -> "Expected gather_i32 vectorization, got: " + repI);
        assertTrue(repI.toString().contains("indexed gather"), () -> "Expected indexed gather, got: " + repI);

        long lutI = Unsafe.allocateMemory((long) lutSize * 4L);
        try {
            for (int i = 0; i < lutSize; i++) Unsafe.putInt(null, lutI + (long) i * 4L, i * 13 - 500);
            int n = 65;
            long idx = Unsafe.allocateMemory((long) n * 4L);
            long scale = Unsafe.allocateMemory((long) n * 4L);
            long out = Unsafe.allocateMemory((long) n * 4L);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putInt(null, idx + (long) i * 4L, rng.nextInt(lutSize));
                    Unsafe.putInt(null, scale + (long) i * 4L, i % 7 - 3);
                }
                mhI.invokeExact(lutI, idx, scale, 99, out, n);
                for (int i = 0; i < n; i++) {
                    int k = Unsafe.getInt(null, idx + (long) i * 4L);
                    int expected = Unsafe.getInt(null, lutI + (long) k * 4L) * Unsafe.getInt(null, scale + (long) i * 4L) + 99;
                    assertEquals(expected, Unsafe.getInt(null, out + (long) i * 4L));
                }
            } finally {
                Unsafe.freeMemory(idx);
                Unsafe.freeMemory(scale);
                Unsafe.freeMemory(out);
            }
        } finally {
            Unsafe.freeMemory(lutI);
        }
    }

    @Test
    void overlappingStridedAliasFallbackF32() throws Throwable {
        String ir = """
                define void @dyn_stride_alias_f32(ptr %in, i32 %stride, float %scale, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = mul i32 %i, %stride
                  %idx64 = sext i32 %idx to i64
                  %oi64 = sext i32 %i to i64
                  %pi = getelementptr inbounds float, ptr %in, i64 %idx64
                  %po = getelementptr inbounds float, ptr %out, i64 %oi64
                  %v = load float, ptr %pi, align 4
                  %r = fmul float %v, %scale
                  store float %r, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "dyn_stride_alias_f32");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());

        int n = 32;
        int stride = 3;
        int total = n * stride + 4;
        long buf = Unsafe.allocateMemory((long) total * 4L);
        float[] ref = new float[total];
        try {
            Random rng = new Random(106L);
            for (int i = 0; i < total; i++) {
                float v = rng.nextFloat() * 10f;
                Unsafe.putFloat(null, buf + (long) i * 4L, v);
                ref[i] = v;
            }
            for (int i = 0; i < n; i++) {
                ref[i + 2] = ref[i * stride] * 2.0f;
            }
            mh.invokeExact(buf, stride, 2.0f, buf + 8L, n);
            for (int i = 0; i < total; i++) {
                assertEquals(ref[i], Unsafe.getFloat(null, buf + (long) i * 4L), 1e-5f, "i=" + i);
            }
        } finally {
            Unsafe.freeMemory(buf);
        }
    }
}
