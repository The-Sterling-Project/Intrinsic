package intrinsic.llvm;

import intrinsic.llvm.LlvmIr.IrFunction;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VectorScalarizerPassTest {

    @Test
    void fmaV4F32ScalarizesAndRepacksThroughSlpWithGuardBytes() throws Throwable {
        String ir = """
                define void @fma4(ptr noalias %dst, ptr noalias %a, ptr noalias %b, float %k) {
                entry:
                  %va = load <4 x float>, ptr %a, align 16
                  %vb = load <4 x float>, ptr %b, align 16
                  %ins = insertelement <4 x float> poison, float %k, i64 0
                  %splat = shufflevector <4 x float> %ins, <4 x float> poison, <4 x i32> zeroinitializer
                  %res = call <4 x float> @llvm.fma.v4f32(<4 x float> %va, <4 x float> %splat, <4 x float> %vb)
                  store <4 x float> %res, ptr %dst, align 16
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fma4");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertFalse(report.vectorized(), "Expected 4-lane 1-op FMA to stay scalar under SLP cost model, got: " + report);

        float sentinel = -12345.0f;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate(ValueLayout.JAVA_FLOAT, 4);
            MemorySegment b = arena.allocate(ValueLayout.JAVA_FLOAT, 4);
            MemorySegment dst = arena.allocate(ValueLayout.JAVA_FLOAT, 8);
            for (int i = 0; i < 8; i++) {
                dst.setAtIndex(ValueLayout.JAVA_FLOAT, i, sentinel);
            }
            for (int i = 0; i < 4; i++) {
                a.setAtIndex(ValueLayout.JAVA_FLOAT, i, 1.5f + i);
                b.setAtIndex(ValueLayout.JAVA_FLOAT, i, 10.0f - i);
            }
            mh.invokeExact(dst.address(), a.address(), b.address(), 2.5f);
            for (int i = 0; i < 4; i++) {
                float expected = Math.fma(1.5f + i, 2.5f, 10.0f - i);
                assertEquals(expected, dst.getAtIndex(ValueLayout.JAVA_FLOAT, i), 1e-6f);
            }
            for (int i = 4; i < 8; i++) {
                assertEquals(sentinel, dst.getAtIndex(ValueLayout.JAVA_FLOAT, i), 0.0f);
            }
        }
    }

    @Test
    void fmaV8F32ScalarizesAndRepacksThroughSlpWithGuardBytes() throws Throwable {
        String ir = """
                define void @fma8(ptr noalias %dst, ptr noalias %a, ptr noalias %b, float %k) {
                entry:
                  %va = load <8 x float>, ptr %a, align 32
                  %vb = load <8 x float>, ptr %b, align 32
                  %ins = insertelement <8 x float> poison, float %k, i64 0
                  %splat = shufflevector <8 x float> %ins, <8 x float> poison, <8 x i32> zeroinitializer
                  %prod = fmul <8 x float> %va, %splat
                  %sum = fadd <8 x float> %prod, %vb
                  %scaled = fmul <8 x float> %sum, <float 0.5, float 0.5, float 0.5, float 0.5, float 0.5, float 0.5, float 0.5, float 0.5>
                  %out = fadd <8 x float> %scaled, <float 1.0, float 1.0, float 1.0, float 1.0, float 1.0, float 1.0, float 1.0, float 1.0>
                  store <8 x float> %out, ptr %dst, align 32
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fma8");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), "Expected SlpVectorizer to re-pack scalarized <8 x float> FMA, got: " + report);

        float sentinel = 99999.0f;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate(ValueLayout.JAVA_FLOAT, 8);
            MemorySegment b = arena.allocate(ValueLayout.JAVA_FLOAT, 8);
            MemorySegment dst = arena.allocate(ValueLayout.JAVA_FLOAT, 12);
            for (int i = 0; i < 12; i++) {
                dst.setAtIndex(ValueLayout.JAVA_FLOAT, i, sentinel);
            }
            for (int i = 0; i < 8; i++) {
                a.setAtIndex(ValueLayout.JAVA_FLOAT, i, 0.25f * (i + 1));
                b.setAtIndex(ValueLayout.JAVA_FLOAT, i, 100.0f + i);
            }
            mh.invokeExact(dst.address(), a.address(), b.address(), 4.0f);
            for (int i = 0; i < 8; i++) {
                float expected = ((0.25f * (i + 1)) * 4.0f + (100.0f + i)) * 0.5f + 1.0f;
                assertEquals(expected, dst.getAtIndex(ValueLayout.JAVA_FLOAT, i), 1e-5f);
            }
            for (int i = 8; i < 12; i++) {
                assertEquals(sentinel, dst.getAtIndex(ValueLayout.JAVA_FLOAT, i), 0.0f);
            }
        }
    }

    @Test
    void splatShuffleReverseAndConcat() throws Throwable {
        String ir = """
                define float @shuffle_ops(ptr noalias %a, ptr noalias %b) {
                entry:
                  %va = load <4 x float>, ptr %a, align 16
                  %vb = load <4 x float>, ptr %b, align 16
                  %rev = shufflevector <4 x float> %va, <4 x float> poison, <4 x i32> <i32 3, i32 2, i32 1, i32 0>
                  %cat = shufflevector <4 x float> %rev, <4 x float> %vb, <8 x i32> <i32 0, i32 1, i32 2, i32 3, i32 4, i32 5, i32 6, i32 7>
                  %e0 = extractelement <8 x float> %cat, i64 0
                  %e7 = extractelement <8 x float> %cat, i64 7
                  %sum = fadd float %e0, %e7
                  ret float %sum
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "shuffle_ops");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate(ValueLayout.JAVA_FLOAT, 4);
            MemorySegment b = arena.allocate(ValueLayout.JAVA_FLOAT, 4);
            a.setAtIndex(ValueLayout.JAVA_FLOAT, 0, 1.0f);
            a.setAtIndex(ValueLayout.JAVA_FLOAT, 1, 2.0f);
            a.setAtIndex(ValueLayout.JAVA_FLOAT, 2, 3.0f);
            a.setAtIndex(ValueLayout.JAVA_FLOAT, 3, 10.0f);
            b.setAtIndex(ValueLayout.JAVA_FLOAT, 0, 20.0f);
            b.setAtIndex(ValueLayout.JAVA_FLOAT, 1, 30.0f);
            b.setAtIndex(ValueLayout.JAVA_FLOAT, 2, 40.0f);
            b.setAtIndex(ValueLayout.JAVA_FLOAT, 3, 55.0f);
            assertEquals(65.0f, (float) mh.invokeExact(a.address(), b.address()), 1e-6f);
        }
    }

    @Test
    void dynamicExtractAndInsertElement() throws Throwable {
        String ir = """
                define i32 @dyn_lane(ptr noalias %a, i32 %idx, i32 %val) {
                entry:
                  %v = load <4 x i32>, ptr %a, align 16
                  %v2 = insertelement <4 x i32> %v, i32 %val, i32 %idx
                  %out = extractelement <4 x i32> %v2, i32 %idx
                  ret i32 %out
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "dyn_lane");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate(ValueLayout.JAVA_INT, 4);
            for (int i = 0; i < 4; i++) {
                a.setAtIndex(ValueLayout.JAVA_INT, i, i * 10);
            }
            for (int idx = 0; idx < 4; idx++) {
                assertEquals(700 + idx, (int) mh.invokeExact(a.address(), idx, 700 + idx));
            }
        }
    }

    @Test
    void vectorMaskSelectAndScalarSelect() throws Throwable {
        String ir = """
                define void @vec_select(ptr noalias %dst, ptr noalias %a, ptr noalias %b, i1 %use_zero) {
                entry:
                  %va = load <4 x float>, ptr %a, align 16
                  %vb = load <4 x float>, ptr %b, align 16
                  %cmp = fcmp ogt <4 x float> %va, %vb
                  %mx = select <4 x i1> %cmp, <4 x float> %va, <4 x float> %vb
                  %out = select i1 %use_zero, <4 x float> zeroinitializer, <4 x float> %mx
                  store <4 x float> %out, ptr %dst, align 16
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "vec_select");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate(ValueLayout.JAVA_FLOAT, 4);
            MemorySegment b = arena.allocate(ValueLayout.JAVA_FLOAT, 4);
            MemorySegment dst = arena.allocate(ValueLayout.JAVA_FLOAT, 4);
            float[] av = {1.0f, 9.0f, -2.0f, 5.0f};
            float[] bv = {3.0f, 4.0f, -5.0f, 5.0f};
            for (int i = 0; i < 4; i++) {
                a.setAtIndex(ValueLayout.JAVA_FLOAT, i, av[i]);
                b.setAtIndex(ValueLayout.JAVA_FLOAT, i, bv[i]);
            }
            mh.invokeExact(dst.address(), a.address(), b.address(), 0);
            for (int i = 0; i < 4; i++) {
                assertEquals(Math.max(av[i], bv[i]), dst.getAtIndex(ValueLayout.JAVA_FLOAT, i), 1e-6f);
            }
            mh.invokeExact(dst.address(), a.address(), b.address(), 1);
            for (int i = 0; i < 4; i++) {
                assertEquals(0.0f, dst.getAtIndex(ValueLayout.JAVA_FLOAT, i), 0.0f);
            }
        }
    }

    @Test
    void vectorReductionsFaddAddAndSmax() throws Throwable {
        String faddIr = """
                define float @red_fadd(ptr noalias %a, float %start) {
                entry:
                  %v = load <4 x float>, ptr %a, align 16
                  %s0 = call float @llvm.vector.reduce.fadd.v4f32(float -0.0, <4 x float> %v)
                  %s1 = call float @llvm.vector.reduce.fadd.v4f32(float %start, <4 x float> %v)
                  %r = fadd float %s0, %s1
                  ret float %r
                }
                """;
        MethodHandle mhFadd = LlvmToBytecodeCompiler.compileIr(faddIr, "red_fadd");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate(ValueLayout.JAVA_FLOAT, 4);
            a.setAtIndex(ValueLayout.JAVA_FLOAT, 0, 1.5f);
            a.setAtIndex(ValueLayout.JAVA_FLOAT, 1, 2.5f);
            a.setAtIndex(ValueLayout.JAVA_FLOAT, 2, 3.0f);
            a.setAtIndex(ValueLayout.JAVA_FLOAT, 3, 4.0f);
            assertEquals(27.0f, (float) mhFadd.invokeExact(a.address(), 5.0f), 1e-5f);
        }

        String intRedIr = """
                define i32 @red_add8(ptr noalias %a) {
                entry:
                  %v = load <8 x i32>, ptr %a, align 32
                  %s = call i32 @llvm.vector.reduce.add.v8i32(<8 x i32> %v)
                  ret i32 %s
                }

                define i32 @red_smax4(ptr noalias %a) {
                entry:
                  %v = load <4 x i32>, ptr %a, align 16
                  %m = call i32 @llvm.vector.reduce.smax.v4i32(<4 x i32> %v)
                  ret i32 %m
                }
                """;
        MethodHandle mhAdd8 = LlvmToBytecodeCompiler.compileIr(intRedIr, "red_add8");
        MethodHandle mhSmax4 = LlvmToBytecodeCompiler.compileIr(intRedIr, "red_smax4");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate(ValueLayout.JAVA_INT, 8);
            int[] vals = {-5, 3, 12, -1, 7, 8, 2, 4};
            for (int i = 0; i < 8; i++) {
                a.setAtIndex(ValueLayout.JAVA_INT, i, vals[i]);
            }
            assertEquals(30, (int) mhAdd8.invokeExact(a.address()));
            assertEquals(12, (int) mhSmax4.invokeExact(a.address()));
        }
    }

    @Test
    void vectorCastsFnegFreezeAndMathIntrinsics() throws Throwable {
        String ir = """
                define float @vec_misc(ptr noalias %a) {
                entry:
                  %vi = load <4 x i32>, ptr %a, align 16
                  %fz = freeze <4 x i32> %vi
                  %vf = sitofp <4 x i32> %fz to <4 x float>
                  %vn = fneg <4 x float> %vf
                  %va = call <4 x float> @llvm.fabs.v4f32(<4 x float> %vn)
                  %vs = call <4 x float> @llvm.sqrt.v4f32(<4 x float> %va)
                  %sum = call float @llvm.vector.reduce.fadd.v4f32(float -0.0, <4 x float> %vs)
                  ret float %sum
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "vec_misc");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate(ValueLayout.JAVA_INT, 4);
            a.setAtIndex(ValueLayout.JAVA_INT, 0, 1);
            a.setAtIndex(ValueLayout.JAVA_INT, 1, 4);
            a.setAtIndex(ValueLayout.JAVA_INT, 2, 9);
            a.setAtIndex(ValueLayout.JAVA_INT, 3, 16);
            assertEquals(10.0f, (float) mh.invokeExact(a.address()), 1e-5f);
        }
    }

    @Test
    void vectorPhiLoopAccumulatorScalarizesAndExecutesCorrectly() throws Throwable {
        String ir = """
                define float @vec_dot_loop(ptr noalias %a, ptr noalias %b, i32 %n) {
                entry:
                  %n4 = and i32 %n, -4
                  %ok = icmp sgt i32 %n4, 0
                  br i1 %ok, label %loop, label %exit

                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi <4 x float> [ zeroinitializer, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %pb = getelementptr inbounds float, ptr %b, i64 %idx
                  %va = load <4 x float>, ptr %pa, align 4
                  %vb = load <4 x float>, ptr %pb, align 4
                  %prod = fmul fast <4 x float> %va, %vb
                  %acc.next = fadd fast <4 x float> %acc, %prod
                  %i.next = add nuw nsw i32 %i, 4
                  %cond = icmp slt i32 %i.next, %n4
                  br i1 %cond, label %loop, label %done

                done:
                  %red = call fast float @llvm.vector.reduce.fadd.v4f32(float -0.0, <4 x float> %acc.next)
                  br label %exit

                exit:
                  %res = phi float [ 0.0, %entry ], [ %red, %done ]
                  ret float %res
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        assertNotNull(parsed);
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "vec_dot_loop");
        int n = 64;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate(ValueLayout.JAVA_FLOAT, n);
            MemorySegment b = arena.allocate(ValueLayout.JAVA_FLOAT, n);
            float expected = 0.0f;
            for (int i = 0; i < n; i++) {
                float av = (i % 7) + 1.0f;
                float bv = ((i * 3) % 5) * 0.5f;
                a.setAtIndex(ValueLayout.JAVA_FLOAT, i, av);
                b.setAtIndex(ValueLayout.JAVA_FLOAT, i, bv);
                expected += av * bv;
            }
            float actual = (float) mh.invokeExact(a.address(), b.address(), n);
            assertEquals(expected, actual, 1e-3f);
        }
    }
}
