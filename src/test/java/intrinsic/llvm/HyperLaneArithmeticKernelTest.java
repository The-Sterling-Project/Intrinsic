package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import intrinsic.vector.IntrinsicDouble4;
import intrinsic.vector.IntrinsicFloat8;
import intrinsic.vector.IntrinsicInt8;
import java.lang.invoke.MethodHandle;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class HyperLaneArithmeticKernelTest {
    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void vectorizesDotF32() throws Throwable {
        String ir = """
                define float @dot_f32(ptr %a, ptr %b, i32 %n) {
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
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "dot_f32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("dotF32", report.pattern());
        assertEquals(8, report.lanes());

        Random rng = new Random(11L);
        for (int n : new int[]{0, 1, 7, 8, 9, 17, 65, 128}) {
            long bytes = Math.max(4L, (long) n * Float.BYTES);
            long a = Unsafe.allocateMemory(bytes);
            long b = Unsafe.allocateMemory(bytes);
            try {
                for (int i = 0; i < n; i++) {
                    putFloat(a, i, rng.nextFloat() * 10.0f - 5.0f);
                    putFloat(b, i, rng.nextFloat() * 10.0f - 5.0f);
                }
                float expected = IntrinsicFloat8.scalarDotF32(a, b, n);
                float actual = (float) fn.invokeExact(a, b, n);
                assertEquals(expected, actual, Math.max(1e-3f, Math.abs(expected) * 1e-4f), "dotF32 n=" + n);
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
            }
        }
    }

    @Test
    void vectorizesAxpyAndScaleF32() throws Throwable {
        String axpyIr = """
                define void @axpy_f32(float %alpha, ptr %x, ptr %y, ptr %dst, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %idx = sext i32 %i to i64
                  %px = getelementptr inbounds float, ptr %x, i64 %idx
                  %py = getelementptr inbounds float, ptr %y, i64 %idx
                  %pd = getelementptr inbounds float, ptr %dst, i64 %idx
                  %vx = load float, ptr %px, align 4
                  %vy = load float, ptr %py, align 4
                  %m = fmul float %alpha, %vx
                  %r = fadd float %m, %vy
                  store float %r, ptr %pd, align 4
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle axpy = LlvmToBytecodeCompiler.compileIr(axpyIr, "axpy_f32");
        HyperLane.Report axpyReport = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(axpyReport.vectorized(), () -> "Expected vectorization, got: " + axpyReport);
        assertEquals("axpyF32Loop", axpyReport.pattern());
        assertTrue(axpyReport.needsAliasCheck());

        String scaleIr = """
                define void @scale_f32(float %alpha, ptr %x, ptr noalias %dst, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %idx = sext i32 %i to i64
                  %px = getelementptr inbounds float, ptr %x, i64 %idx
                  %pd = getelementptr inbounds float, ptr %dst, i64 %idx
                  %vx = load float, ptr %px, align 4
                  %r = fmul float %alpha, %vx
                  store float %r, ptr %pd, align 4
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle scale = LlvmToBytecodeCompiler.compileIr(scaleIr, "scale_f32");
        HyperLane.Report scaleReport = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(scaleReport.vectorized(), () -> "Expected vectorization, got: " + scaleReport);
        assertEquals("scaleF32Loop", scaleReport.pattern());

        int n = 65;
        long bytes = (long) n * Float.BYTES;
        long x = Unsafe.allocateMemory(bytes);
        long y = Unsafe.allocateMemory(bytes);
        long out = Unsafe.allocateMemory(bytes);
        long ref = Unsafe.allocateMemory(bytes);
        try {
            Random rng = new Random(22L);
            for (int i = 0; i < n; i++) {
                putFloat(x, i, rng.nextFloat() * 10.0f);
                putFloat(y, i, rng.nextFloat() * 10.0f);
            }
            IntrinsicFloat8.scalarAxpy(3.5f, x, y, ref, n);
            axpy.invokeExact(3.5f, x, y, out, n);
            for (int i = 0; i < n; i++) {
                assertEquals(Unsafe.getIntUnaligned(null, ref + (long) i * 4),
                        Unsafe.getIntUnaligned(null, out + (long) i * 4));
            }
            IntrinsicFloat8.scalarScale(-1.25f, x, ref, n);
            scale.invokeExact(-1.25f, x, out, n);
            for (int i = 0; i < n; i++) {
                assertEquals(Unsafe.getIntUnaligned(null, ref + (long) i * 4),
                        Unsafe.getIntUnaligned(null, out + (long) i * 4));
            }
        } finally {
            Unsafe.freeMemory(x);
            Unsafe.freeMemory(y);
            Unsafe.freeMemory(out);
            Unsafe.freeMemory(ref);
        }
    }

    @Test
    void vectorizesAxpyAndScaleF64() throws Throwable {
        String axpyIr = """
                define void @axpy_f64(double %alpha, ptr %x, ptr %y, ptr %dst, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %idx = sext i32 %i to i64
                  %px = getelementptr inbounds double, ptr %x, i64 %idx
                  %py = getelementptr inbounds double, ptr %y, i64 %idx
                  %pd = getelementptr inbounds double, ptr %dst, i64 %idx
                  %vx = load double, ptr %px, align 8
                  %vy = load double, ptr %py, align 8
                  %m = fmul double %alpha, %vx
                  %r = fadd double %m, %vy
                  store double %r, ptr %pd, align 8
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle axpy = LlvmToBytecodeCompiler.compileIr(axpyIr, "axpy_f64");
        HyperLane.Report axpyReport = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(axpyReport.vectorized(), () -> "Expected vectorization, got: " + axpyReport);
        assertEquals("axpyF64Loop", axpyReport.pattern());
        assertEquals(4, axpyReport.lanes());

        String scaleIr = """
                define void @scale_f64(double %alpha, ptr %x, ptr %dst, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %idx = sext i32 %i to i64
                  %px = getelementptr inbounds double, ptr %x, i64 %idx
                  %pd = getelementptr inbounds double, ptr %dst, i64 %idx
                  %vx = load double, ptr %px, align 8
                  %r = fmul double %alpha, %vx
                  store double %r, ptr %pd, align 8
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle scale = LlvmToBytecodeCompiler.compileIr(scaleIr, "scale_f64");
        HyperLane.Report scaleReport = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(scaleReport.vectorized(), () -> "Expected vectorization, got: " + scaleReport);
        assertEquals("scaleF64Loop", scaleReport.pattern());
        assertEquals(4, scaleReport.lanes());

        int n = 33;
        long bytes = (long) n * Double.BYTES;
        long x = Unsafe.allocateMemory(bytes);
        long y = Unsafe.allocateMemory(bytes);
        long out = Unsafe.allocateMemory(bytes);
        long ref = Unsafe.allocateMemory(bytes);
        try {
            Random rng = new Random(33L);
            for (int i = 0; i < n; i++) {
                putDouble(x, i, rng.nextDouble() * 100.0 - 50.0);
                putDouble(y, i, rng.nextDouble() * 100.0 - 50.0);
            }
            IntrinsicDouble4.scalarAxpy(2.5, x, y, ref, n);
            axpy.invokeExact(2.5, x, y, out, n);
            for (int i = 0; i < n; i++) {
                assertEquals(Unsafe.getLongUnaligned(null, ref + (long) i * 8),
                        Unsafe.getLongUnaligned(null, out + (long) i * 8));
            }
            IntrinsicDouble4.scalarScale(-0.5, x, ref, n);
            scale.invokeExact(-0.5, x, out, n);
            for (int i = 0; i < n; i++) {
                assertEquals(Unsafe.getLongUnaligned(null, ref + (long) i * 8),
                        Unsafe.getLongUnaligned(null, out + (long) i * 8));
            }
        } finally {
            Unsafe.freeMemory(x);
            Unsafe.freeMemory(y);
            Unsafe.freeMemory(out);
            Unsafe.freeMemory(ref);
        }
    }

    @Test
    void vectorizesMinMaxF32AndI32() throws Throwable {
        String minF32Ir = """
                declare float @llvm.minnum.f32(float, float)
                define float @min_f32(ptr %a, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %empty
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi float [ 0x7FF0000000000000, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %acc.next = call nnan float @llvm.minnum.f32(float %acc, float %va)
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret float %acc.next
                empty:
                  ret float 0x7FF0000000000000
                }
                """;
        MethodHandle minF32 = LlvmToBytecodeCompiler.compileIr(minF32Ir, "min_f32");
        assertEquals("minF32", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

        String maxF32Ir = """
                define float @max_f32(ptr %a, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %empty
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi float [ 0xFFF0000000000000, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %gt = fcmp nnan ogt float %va, %acc
                  %acc.next = select i1 %gt, float %va, float %acc
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret float %acc.next
                empty:
                  ret float 0xFFF0000000000000
                }
                """;
        MethodHandle maxF32 = LlvmToBytecodeCompiler.compileIr(maxF32Ir, "max_f32");
        assertEquals("maxF32", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

        String minF32NoNnanIr = """
                declare float @llvm.minnum.f32(float, float)
                define float @min_f32_nonnan(ptr %a, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %empty
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi float [ 0x7FF0000000000000, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %acc.next = call float @llvm.minnum.f32(float %acc, float %va)
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret float %acc.next
                empty:
                  ret float 0x7FF0000000000000
                }
                """;
        LlvmToBytecodeCompiler.compileIr(minF32NoNnanIr, "min_f32_nonnan");
        assertTrue(!LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized(),
                "minnum without nnan must not vectorize");

        String maxF32NoNnanIr = """
                define float @max_f32_nonnan(ptr %a, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %empty
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi float [ 0xFFF0000000000000, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %gt = fcmp ogt float %va, %acc
                  %acc.next = select i1 %gt, float %va, float %acc
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret float %acc.next
                empty:
                  ret float 0xFFF0000000000000
                }
                """;
        LlvmToBytecodeCompiler.compileIr(maxF32NoNnanIr, "max_f32_nonnan");
        assertTrue(!LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized(),
                "fcmp+select max without nnan must not vectorize");

        String minI32Ir = """
                define i32 @min_i32(ptr %a, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %empty
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi i32 [ 2147483647, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds i32, ptr %a, i64 %idx
                  %va = load i32, ptr %pa, align 4
                  %lt = icmp slt i32 %va, %acc
                  %acc.next = select i1 %lt, i32 %va, i32 %acc
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret i32 %acc.next
                empty:
                  ret i32 2147483647
                }
                """;
        MethodHandle minI32 = LlvmToBytecodeCompiler.compileIr(minI32Ir, "min_i32");
        assertEquals("minI32", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

        String maxI32Ir = """
                define i32 @max_i32(ptr %a, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %empty
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi i32 [ -2147483648, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds i32, ptr %a, i64 %idx
                  %va = load i32, ptr %pa, align 4
                  %gt = icmp sgt i32 %acc, %va
                  %acc.next = select i1 %gt, i32 %acc, i32 %va
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret i32 %acc.next
                empty:
                  ret i32 -2147483648
                }
                """;
        MethodHandle maxI32 = LlvmToBytecodeCompiler.compileIr(maxI32Ir, "max_i32");
        assertEquals("maxI32", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

        int n = 65;
        long fBuf = Unsafe.allocateMemory((long) n * Float.BYTES);
        long iBuf = Unsafe.allocateMemory((long) n * Integer.BYTES);
        try {
            Random rng = new Random(44L);
            for (int i = 0; i < n; i++) {
                putFloat(fBuf, i, rng.nextFloat() * 1000.0f - 500.0f);
                Unsafe.putIntUnaligned(null, iBuf + (long) i * 4, rng.nextInt());
            }
            assertEquals(IntrinsicFloat8.scalarMinF32(fBuf, n), (float) minF32.invokeExact(fBuf, n));
            assertEquals(IntrinsicFloat8.scalarMaxF32(fBuf, n), (float) maxF32.invokeExact(fBuf, n));
            assertEquals(Float.POSITIVE_INFINITY, (float) minF32.invokeExact(fBuf, 0));
            assertEquals(Float.NEGATIVE_INFINITY, (float) maxF32.invokeExact(fBuf, 0));
            assertEquals(IntrinsicInt8.scalarMinI32(iBuf, n), (int) minI32.invokeExact(iBuf, n));
            assertEquals(IntrinsicInt8.scalarMaxI32(iBuf, n), (int) maxI32.invokeExact(iBuf, n));
            assertEquals(Integer.MAX_VALUE, (int) minI32.invokeExact(iBuf, 0));
            assertEquals(Integer.MIN_VALUE, (int) maxI32.invokeExact(iBuf, 0));
        } finally {
            Unsafe.freeMemory(fBuf);
            Unsafe.freeMemory(iBuf);
        }
    }

    @Test
    void vectorizesSumI8SumU8DotWithBiasAndStrided() throws Throwable {
        String sumI8Ir = """
                define i32 @sum_i8(ptr %a, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %zero
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi i32 [ 0, %entry ], [ %acc.next, %loop ]
                  %pa = getelementptr inbounds i8, ptr %a, i32 %i
                  %va = load i8, ptr %pa, align 1
                  %ea = sext i8 %va to i32
                  %acc.next = add i32 %acc, %ea
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret i32 %acc.next
                zero:
                  ret i32 0
                }
                """;
        MethodHandle sumI8 = LlvmToBytecodeCompiler.compileIr(sumI8Ir, "sum_i8");
        assertTrue(!LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized(),
                "scalar sumI8 must not be falsely reported as vectorized");

        String sumU8Ir = sumI8Ir.replace("sum_i8", "sum_u8").replace("sext i8", "zext i8");
        MethodHandle sumU8 = LlvmToBytecodeCompiler.compileIr(sumU8Ir, "sum_u8");
        assertTrue(!LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized(),
                "scalar sumU8 must not be falsely reported as vectorized");

        String dotBiasI8Ir = """
                define i32 @dot_i8_bias(ptr %a, ptr %b, i32 %bias, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %empty
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi i32 [ %bias, %entry ], [ %acc.next, %loop ]
                  %pa = getelementptr inbounds i8, ptr %a, i32 %i
                  %pb = getelementptr inbounds i8, ptr %b, i32 %i
                  %va = load i8, ptr %pa, align 1
                  %vb = load i8, ptr %pb, align 1
                  %ea = sext i8 %va to i32
                  %eb = sext i8 %vb to i32
                  %prod = mul i32 %ea, %eb
                  %acc.next = add i32 %acc, %prod
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret i32 %acc.next
                empty:
                  ret i32 %bias
                }
                """;
        MethodHandle dotBiasI8 = LlvmToBytecodeCompiler.compileIr(dotBiasI8Ir, "dot_i8_bias");
        assertEquals("dotI8I8WithBias", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

        String dotBiasU8I8Ir = dotBiasI8Ir
                .replace("dot_i8_bias", "dot_u8_i8_bias")
                .replace("%ea = sext i8", "%ea = zext i8");
        MethodHandle dotBiasU8I8 = LlvmToBytecodeCompiler.compileIr(dotBiasU8I8Ir, "dot_u8_i8_bias");
        assertEquals("dotU8I8WithBias", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

        String dotStridedI8Ir = """
                define i32 @dot_i8_strided(ptr %a, ptr %b, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %zero
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi i32 [ 0, %entry ], [ %acc.next, %loop ]
                  %ia = mul i32 %i, 2
                  %ib = mul i32 %i, 3
                  %pa = getelementptr inbounds i8, ptr %a, i32 %ia
                  %pb = getelementptr inbounds i8, ptr %b, i32 %ib
                  %va = load i8, ptr %pa, align 1
                  %vb = load i8, ptr %pb, align 1
                  %ea = sext i8 %va to i32
                  %eb = sext i8 %vb to i32
                  %prod = mul i32 %ea, %eb
                  %acc.next = add i32 %acc, %prod
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret i32 %acc.next
                zero:
                  ret i32 0
                }
                """;
        MethodHandle dotStridedI8 = LlvmToBytecodeCompiler.compileIr(dotStridedI8Ir, "dot_i8_strided");
        assertTrue(!LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized(),
                "scalar dotI8I8Strided must not be falsely reported as vectorized");

        String dotStridedU8I8Ir = dotStridedI8Ir
                .replace("dot_i8_strided", "dot_u8_i8_strided")
                .replace("%ea = sext i8", "%ea = zext i8");
        MethodHandle dotStridedU8I8 = LlvmToBytecodeCompiler.compileIr(dotStridedU8I8Ir, "dot_u8_i8_strided");
        assertTrue(!LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized(),
                "scalar dotU8I8Strided must not be falsely reported as vectorized");

        int n = 33;
        long a = Unsafe.allocateMemory(n * 3L);
        long b = Unsafe.allocateMemory(n * 3L);
        try {
            Random rng = new Random(55L);
            for (int i = 0; i < n * 3; i++) {
                Unsafe.putByte(a + i, (byte) rng.nextInt(256));
                Unsafe.putByte(b + i, (byte) rng.nextInt(256));
            }
            assertEquals(IntrinsicInt8.sumI8(a, n), (int) sumI8.invokeExact(a, n));
            assertEquals(IntrinsicInt8.sumU8(a, n), (int) sumU8.invokeExact(a, n));
            assertEquals(IntrinsicInt8.dotI8I8WithBias(a, b, n, 123), (int) dotBiasI8.invokeExact(a, b, 123, n));
            assertEquals(123, (int) dotBiasI8.invokeExact(a, b, 123, 0));
            assertEquals(IntrinsicInt8.dotU8I8WithBias(a, b, n, -45), (int) dotBiasU8I8.invokeExact(a, b, -45, n));
            assertEquals(-45, (int) dotBiasU8I8.invokeExact(a, b, -45, 0));
            assertEquals(IntrinsicInt8.dotI8I8Strided(a, 2L, b, 3L, n), (int) dotStridedI8.invokeExact(a, b, n));
            assertEquals(IntrinsicInt8.dotU8I8Strided(a, 2L, b, 3L, n), (int) dotStridedU8I8.invokeExact(a, b, n));
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
        }
    }

    private static void putFloat(long base, int idx, float val) {
        Unsafe.putIntUnaligned(null, base + (long) idx * Float.BYTES, Float.floatToRawIntBits(val));
    }

    private static void putDouble(long base, int idx, double val) {
        Unsafe.putLongUnaligned(null, base + (long) idx * Double.BYTES, Double.doubleToRawLongBits(val));
    }
}
