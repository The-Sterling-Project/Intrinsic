package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.eval.ProfitabilityModel;
import intrinsic.vector.IntrinsicDouble4;
import intrinsic.vector.IntrinsicFloat8;
import intrinsic.vector.IntrinsicInt8;
import intrinsic.vector.IntrinsicLong4;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompilerSoundnessRegressionTest {

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void profitabilityLog2CeilDoesNotLoopOnMaxInt() {
        ProfitabilityModel.VectorKernelSpec spec = new ProfitabilityModel.VectorKernelSpec(
                ProfitabilityModel.ElementClass.F32,
                ProfitabilityModel.OpClass.PREFIX_SCAN,
                Integer.MAX_VALUE,
                1,
                1,
                8,
                1,
                0,
                false,
                true,
                16);
        ProfitabilityModel.VectorProfitEstimate est = ProfitabilityModel.evaluateVectorKernel(
                spec, ProfitabilityModel.HardwareProfile.DEFAULT_PROFILE);
        assertNotNull(est);
    }

    @Test
    void llvmIrPrinterRoundTripsF32SpecialValuesAndGepStride() {
        String ir = """
                define float @special_nan() {
                entry:
                  ret float nan
                }
                define float @special_inf() {
                entry:
                  ret float inf
                }
                define float @special_ninf() {
                entry:
                  ret float -inf
                }
                define ptr @gep12(ptr %p, i64 %i) {
                entry:
                  %q = getelementptr [12 x i8], ptr %p, i64 %i
                  ret ptr %q
                }
                """;
        LlvmIr.IrModule mod = LlvmIrParser.parse(ir);
        StringBuilder printedBuf = new StringBuilder();
        for (LlvmIr.IrFunction f : mod.functions()) {
            printedBuf.append(LlvmIrPrinter.print(f)).append('\n');
        }
        String printed = printedBuf.toString();
        assertTrue(printed.contains("[12 x i8]"), "Expected [12 x i8] stride in printed IR:\n" + printed);

        LlvmIr.IrModule reparsed = LlvmIrParser.parse(printed);
        LlvmIr.Ret rNan = (LlvmIr.Ret) reparsed.functions().get(0).blocks().get(0).terminator();
        LlvmIr.Ret rInf = (LlvmIr.Ret) reparsed.functions().get(1).blocks().get(0).terminator();
        LlvmIr.Ret rNinf = (LlvmIr.Ret) reparsed.functions().get(2).blocks().get(0).terminator();
        assertTrue(Double.isNaN(((LlvmIr.FloatConst) rNan.value()).value()));
        assertEquals(Double.POSITIVE_INFINITY, ((LlvmIr.FloatConst) rInf.value()).value());
        assertEquals(Double.NEGATIVE_INFINITY, ((LlvmIr.FloatConst) rNinf.value()).value());
    }

    @Test
    void prefixSumAndEmaHandleForwardOverlap() {
        int n = 20;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment f32Buf = arena.allocate((long) (n + 1) * Float.BYTES, 64);
            MemorySegment f32Ref = arena.allocate((long) (n + 1) * Float.BYTES, 64);
            for (int i = 0; i <= n; i++) {
                float v = i + 1.0f;
                f32Buf.setAtIndex(ValueLayout.JAVA_FLOAT, i, v);
                f32Ref.setAtIndex(ValueLayout.JAVA_FLOAT, i, v);
            }
            float accF = 0.0f;
            for (int i = 0; i < n; i++) {
                accF += f32Ref.getAtIndex(ValueLayout.JAVA_FLOAT, i);
                f32Ref.setAtIndex(ValueLayout.JAVA_FLOAT, i + 1, accF);
            }
            IntrinsicFloat8.prefixSumF32(f32Buf.address(), f32Buf.address() + Float.BYTES, n);
            for (int i = 0; i < n; i++) {
                assertEquals(f32Ref.getAtIndex(ValueLayout.JAVA_FLOAT, i + 1),
                        f32Buf.getAtIndex(ValueLayout.JAVA_FLOAT, i + 1), 1e-5f);
            }

            MemorySegment emaBuf = arena.allocate((long) (n + 1) * Float.BYTES, 64);
            MemorySegment emaRef = arena.allocate((long) (n + 1) * Float.BYTES, 64);
            float alpha = 0.25f;
            float init = 2.0f;
            for (int i = 0; i <= n; i++) {
                float v = i + 1.0f;
                emaBuf.setAtIndex(ValueLayout.JAVA_FLOAT, i, v);
                emaRef.setAtIndex(ValueLayout.JAVA_FLOAT, i, v);
            }
            float eAcc = init;
            for (int i = 0; i < n; i++) {
                eAcc = alpha * emaRef.getAtIndex(ValueLayout.JAVA_FLOAT, i) + (1.0f - alpha) * eAcc;
                emaRef.setAtIndex(ValueLayout.JAVA_FLOAT, i + 1, eAcc);
            }
            IntrinsicFloat8.emaF32(emaBuf.address(), emaBuf.address() + Float.BYTES, n, alpha, init);
            for (int i = 0; i < n; i++) {
                assertEquals(emaRef.getAtIndex(ValueLayout.JAVA_FLOAT, i + 1),
                        emaBuf.getAtIndex(ValueLayout.JAVA_FLOAT, i + 1), 1e-4f);
            }

            MemorySegment f64Buf = arena.allocate((long) (n + 1) * Double.BYTES, 64);
            MemorySegment f64Ref = arena.allocate((long) (n + 1) * Double.BYTES, 64);
            for (int i = 0; i <= n; i++) {
                double v = i + 1.0d;
                f64Buf.setAtIndex(ValueLayout.JAVA_DOUBLE, i, v);
                f64Ref.setAtIndex(ValueLayout.JAVA_DOUBLE, i, v);
            }
            double accD = 0.0d;
            for (int i = 0; i < n; i++) {
                accD += f64Ref.getAtIndex(ValueLayout.JAVA_DOUBLE, i);
                f64Ref.setAtIndex(ValueLayout.JAVA_DOUBLE, i + 1, accD);
            }
            IntrinsicDouble4.prefixSumF64(f64Buf.address(), f64Buf.address() + Double.BYTES, n);
            for (int i = 0; i < n; i++) {
                assertEquals(f64Ref.getAtIndex(ValueLayout.JAVA_DOUBLE, i + 1),
                        f64Buf.getAtIndex(ValueLayout.JAVA_DOUBLE, i + 1), 1e-9d);
            }

            MemorySegment i32Buf = arena.allocate((long) (n + 1) * Integer.BYTES, 64);
            MemorySegment i32Ref = arena.allocate((long) (n + 1) * Integer.BYTES, 64);
            for (int i = 0; i <= n; i++) {
                int v = i + 1;
                i32Buf.setAtIndex(ValueLayout.JAVA_INT, i, v);
                i32Ref.setAtIndex(ValueLayout.JAVA_INT, i, v);
            }
            int accI = 0;
            for (int i = 0; i < n; i++) {
                accI += i32Ref.getAtIndex(ValueLayout.JAVA_INT, i);
                i32Ref.setAtIndex(ValueLayout.JAVA_INT, i + 1, accI);
            }
            IntrinsicInt8.prefixSumI32(i32Buf.address(), i32Buf.address() + Integer.BYTES, n);
            for (int i = 0; i < n; i++) {
                assertEquals(i32Ref.getAtIndex(ValueLayout.JAVA_INT, i + 1),
                        i32Buf.getAtIndex(ValueLayout.JAVA_INT, i + 1));
            }

            MemorySegment i64Buf = arena.allocate((long) (n + 1) * Long.BYTES, 64);
            MemorySegment i64Ref = arena.allocate((long) (n + 1) * Long.BYTES, 64);
            for (int i = 0; i <= n; i++) {
                long v = i + 1L;
                i64Buf.setAtIndex(ValueLayout.JAVA_LONG, i, v);
                i64Ref.setAtIndex(ValueLayout.JAVA_LONG, i, v);
            }
            long accL = 0L;
            for (int i = 0; i < n; i++) {
                accL += i64Ref.getAtIndex(ValueLayout.JAVA_LONG, i);
                i64Ref.setAtIndex(ValueLayout.JAVA_LONG, i + 1, accL);
            }
            IntrinsicLong4.prefixSumI64(i64Buf.address(), i64Buf.address() + Long.BYTES, n);
            for (int i = 0; i < n; i++) {
                assertEquals(i64Ref.getAtIndex(ValueLayout.JAVA_LONG, i + 1),
                        i64Buf.getAtIndex(ValueLayout.JAVA_LONG, i + 1));
            }
        }
    }

    @Test
    void f32ExprDivCompilesAndExecutesCorrectly() throws Throwable {
        String ir = """
                define void @div_f32(ptr noalias %a, ptr noalias %b, ptr noalias %out, i32 %n) {
                entry:
                  %cmp0 = icmp sgt i32 %n, 0
                  br i1 %cmp0, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %pb = getelementptr inbounds float, ptr %b, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %va = load float, ptr %pa
                  %vb = load float, ptr %pb
                  %vd = fdiv float %va, %vb
                  store float %vd, ptr %po
                  %next = add nuw nsw i32 %i, 1
                  %cond = icmp slt i32 %next, %n
                  br i1 %cond, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "div_f32");
        int n = 19;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate((long) n * Float.BYTES, 64);
            MemorySegment b = arena.allocate((long) n * Float.BYTES, 64);
            MemorySegment out = arena.allocate((long) n * Float.BYTES, 64);
            for (int i = 0; i < n; i++) {
                a.setAtIndex(ValueLayout.JAVA_FLOAT, i, 10.0f + i);
                b.setAtIndex(ValueLayout.JAVA_FLOAT, i, 2.0f + (i % 5));
            }
            mh.invokeExact(a.address(), b.address(), out.address(), n);
            for (int i = 0; i < n; i++) {
                float expected = (10.0f + i) / (2.0f + (i % 5));
                assertEquals(expected, out.getAtIndex(ValueLayout.JAVA_FLOAT, i), 1e-5f);
            }
        }
    }

    @Test
    void fakeEmaLoopIsNotMiscompiled() throws Throwable {
        String ir = """
                define void @not_ema(ptr %in, ptr %out, i32 %n, float %alpha, float %init) {
                entry:
                  %cmp0 = icmp sgt i32 %n, 0
                  br i1 %cmp0, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %acc = phi float [ %init, %entry ], [ %newacc, %loop ]
                  %idx = sext i32 %i to i64
                  %pi = getelementptr inbounds float, ptr %in, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %x = load float, ptr %pi
                  %m1 = fmul reassoc float %alpha, %x
                  %m2 = fmul reassoc float %m1, %x
                  %newacc = fadd reassoc float %acc, %m2
                  store float %newacc, ptr %po
                  %next = add nuw nsw i32 %i, 1
                  %cond = icmp slt i32 %next, %n
                  br i1 %cond, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "not_ema");
        assertFalse("emaF32".equals(LlvmToBytecodeCompiler.lastHyperLaneReport().pattern()));
        int n = 16;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment in = arena.allocate((long) n * Float.BYTES, 64);
            MemorySegment out = arena.allocate((long) n * Float.BYTES, 64);
            for (int i = 0; i < n; i++) {
                in.setAtIndex(ValueLayout.JAVA_FLOAT, i, 2.0f);
            }
            mh.invokeExact(in.address(), out.address(), n, 0.5f, 1.0f);
            assertEquals(1.0f + 0.5f * 2.0f * 2.0f, out.getAtIndex(ValueLayout.JAVA_FLOAT, 0), 1e-5f);
            assertEquals(1.0f + 2.0f * n, out.getAtIndex(ValueLayout.JAVA_FLOAT, n - 1), 1e-4f);
        }
    }

    @Test
    void minReduceWithPreheaderReturnsPositiveInfinityWhenEmpty() throws Throwable {
        String ir = """
                define float @min_with_bias(ptr noalias %a, ptr noalias %bias, i32 %n) {
                entry:
                  %cmp0 = icmp sgt i32 %n, 0
                  br i1 %cmp0, label %ph, label %exit
                ph:
                  %b = load float, ptr %bias
                  br label %loop
                loop:
                  %i = phi i32 [ 0, %ph ], [ %next, %loop ]
                  %m = phi float [ 0x7FF0000000000000, %ph ], [ %mnext, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %va = load float, ptr %pa
                  %vb = fadd float %va, %b
                  %mnext = call nnan float @llvm.minnum.f32(float %m, float %vb)
                  %next = add nuw nsw i32 %i, 1
                  %cond = icmp slt i32 %next, %n
                  br i1 %cond, label %loop, label %exit
                exit:
                  %res = phi float [ 0x7FF0000000000000, %entry ], [ %mnext, %loop ]
                  ret float %res
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "min_with_bias");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate(64, 64);
            MemorySegment bias = arena.allocate(16, 16);
            bias.setAtIndex(ValueLayout.JAVA_FLOAT, 0, 3.0f);
            float r = (float) mh.invokeExact(a.address(), bias.address(), 0);
            assertEquals(Float.POSITIVE_INFINITY, r);
        }
    }
}
