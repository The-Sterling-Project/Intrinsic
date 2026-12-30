package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.llvm.LlvmIr.Alloca;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.pass.LicmAndUnswitchPass;
import intrinsic.llvm.pass.SccpPass;
import intrinsic.vector.VectorKernelGenerator;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptimizationPassRegressionTest {

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void loopNestRejectsExtraStoreInOuterLoop() throws Throwable {
        String ir = """
                define void @elem2d_extra_store(ptr noalias %a, ptr noalias %out, ptr noalias %flag, i32 %h, i32 %w) {
                entry:
                  br label %outer
                outer:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %outer.latch ]
                  %ocmp = icmp slt i32 %i, %h
                  br i1 %ocmp, label %inner, label %exit
                inner:
                  %j = phi i32 [ 0, %outer ], [ %j.next, %body ]
                  %icmp = icmp slt i32 %j, %w
                  br i1 %icmp, label %body, label %outer.latch
                body:
                  %row = mul i32 %i, %w
                  %idx = add i32 %row, %j
                  %idx64 = sext i32 %idx to i64
                  %pa = getelementptr float, ptr %a, i64 %idx64
                  %po = getelementptr float, ptr %out, i64 %idx64
                  %va = load float, ptr %pa
                  %vr = fadd float %va, 1.0
                  store float %vr, ptr %po
                  %j.next = add i32 %j, 1
                  br label %inner
                outer.latch:
                  store i32 %i, ptr %flag
                  %i.next = add i32 %i, 1
                  br label %outer
                exit:
                  ret void
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        assertNull(LoopNestVectorizer.tryVectorize(fn));

        // Ensure compiled execution preserves the outer-loop store
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "elem2d_extra_store");
        try (Arena arena = Arena.ofConfined()) {
            int h = 4, w = 8;
            MemorySegment a = arena.allocate((long) h * w * Float.BYTES, 64);
            MemorySegment out = arena.allocate((long) h * w * Float.BYTES, 64);
            MemorySegment flag = arena.allocate(Integer.BYTES, 16);
            flag.setAtIndex(ValueLayout.JAVA_INT, 0, -1);
            mh.invokeExact(a.address(), out.address(), flag.address(), h, w);
            assertEquals(h - 1, flag.getAtIndex(ValueLayout.JAVA_INT, 0));
        }
    }

    @Test
    void loopNestRejectsInvertedBranchPolarity() {
        String ir = """
                define void @elem2d_inverted(ptr noalias %a, ptr noalias %out, i32 %h, i32 %w) {
                entry:
                  br label %outer
                outer:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %outer.latch ]
                  %ocmp = icmp slt i32 %i, %h
                  br i1 %ocmp, label %exit, label %inner
                inner:
                  %j = phi i32 [ 0, %outer ], [ %j.next, %body ]
                  %icmp = icmp slt i32 %j, %w
                  br i1 %icmp, label %body, label %outer.latch
                body:
                  %row = mul i32 %i, %w
                  %idx = add i32 %row, %j
                  %idx64 = sext i32 %idx to i64
                  %pa = getelementptr float, ptr %a, i64 %idx64
                  %po = getelementptr float, ptr %out, i64 %idx64
                  %va = load float, ptr %pa
                  %vr = fadd float %va, 1.0
                  store float %vr, ptr %po
                  %j.next = add i32 %j, 1
                  br label %inner
                outer.latch:
                  %i.next = add i32 %i, 1
                  br label %outer
                exit:
                  ret void
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        assertNull(LoopNestVectorizer.tryVectorize(fn));
    }

    @Test
    void loopNestRejectsMaxIntSleBoundOverflow() {
        String ir = """
                define void @elem2d_sle_max(ptr noalias %a, ptr noalias %out, i32 %w) {
                entry:
                  br label %outer
                outer:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %outer.latch ]
                  %ocmp = icmp sle i32 %i, 2147483647
                  br i1 %ocmp, label %inner, label %exit
                inner:
                  %j = phi i32 [ 0, %outer ], [ %j.next, %body ]
                  %icmp = icmp slt i32 %j, %w
                  br i1 %icmp, label %body, label %outer.latch
                body:
                  %row = mul i32 %i, %w
                  %idx = add i32 %row, %j
                  %idx64 = sext i32 %idx to i64
                  %pa = getelementptr float, ptr %a, i64 %idx64
                  %po = getelementptr float, ptr %out, i64 %idx64
                  %va = load float, ptr %pa
                  %vr = fadd float %va, 1.0
                  store float %vr, ptr %po
                  %j.next = add i32 %j, 1
                  br label %inner
                outer.latch:
                  %i.next = add i32 %i, 1
                  br label %outer
                exit:
                  ret void
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        assertNull(LoopNestVectorizer.tryVectorize(fn));
    }

    @Test
    void loopNestRejectsMinnumWithoutNnan() {
        String ir = """
                define void @elem2d_minnum_strict(ptr noalias %a, ptr noalias %b, ptr noalias %out, i32 %h, i32 %w) {
                entry:
                  br label %outer
                outer:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %outer.latch ]
                  %ocmp = icmp slt i32 %i, %h
                  br i1 %ocmp, label %inner, label %exit
                inner:
                  %j = phi i32 [ 0, %outer ], [ %j.next, %body ]
                  %icmp = icmp slt i32 %j, %w
                  br i1 %icmp, label %body, label %outer.latch
                body:
                  %row = mul i32 %i, %w
                  %idx = add i32 %row, %j
                  %idx64 = sext i32 %idx to i64
                  %pa = getelementptr float, ptr %a, i64 %idx64
                  %pb = getelementptr float, ptr %b, i64 %idx64
                  %po = getelementptr float, ptr %out, i64 %idx64
                  %va = load float, ptr %pa
                  %vb = load float, ptr %pb
                  %vr = call float @llvm.minnum.f32(float %va, float %vb)
                  store float %vr, ptr %po
                  %j.next = add i32 %j, 1
                  br label %inner
                outer.latch:
                  %i.next = add i32 %i, 1
                  br label %outer
                exit:
                  ret void
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        assertNull(LoopNestVectorizer.tryVectorize(fn));
    }

    @Test
    void indVarCountdownPreservesSingleStoreWawOrder() throws Throwable {
        String ir = """
                define void @countdown_waw(ptr noalias %a, i32 %n) {
                entry:
                  %cmp0 = icmp sgt i32 %n, 0
                  br i1 %cmp0, label %loop, label %exit
                loop:
                  %i = phi i32 [ %n, %entry ], [ %dec, %loop ]
                  %dec = sub i32 %i, 1
                  %slot = and i32 %dec, 3
                  %idx64 = sext i32 %slot to i64
                  %pa = getelementptr inbounds i32, ptr %a, i64 %idx64
                  store i32 %dec, ptr %pa
                  %cond = icmp sgt i32 %dec, 0
                  br i1 %cond, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "countdown_waw");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate(4L * Integer.BYTES, 64);
            mh.invokeExact(a.address(), 10);
            // Countdown writes 9,8,7,6,5,4,3,2,1,0 so slots 0..3 must end as 0,1,2,3 (NOT 8,9,6,7)
            assertEquals(0, a.getAtIndex(ValueLayout.JAVA_INT, 0));
            assertEquals(1, a.getAtIndex(ValueLayout.JAVA_INT, 1));
            assertEquals(2, a.getAtIndex(ValueLayout.JAVA_INT, 2));
            assertEquals(3, a.getAtIndex(ValueLayout.JAVA_INT, 3));
        }
    }

    @Test
    void slpDoesNotContractFaddFmulWithoutContractFlag() throws Throwable {
        // Choose values where strict round(a*b) + c != fma(a, b, c)
        // a = 1.0 + 2^-27, b = 1.0 + 2^-27, c = -1.0 (in double: exact product differs from rounded by 2^-54)
        String ir = """
                define void @strict_mul_add(ptr noalias %a, ptr noalias %b, ptr noalias %c, ptr noalias %out) {
                entry:
                  %a0 = load double, ptr %a
                  %pa1 = getelementptr double, ptr %a, i64 1
                  %a1 = load double, ptr %pa1
                  %pa2 = getelementptr double, ptr %a, i64 2
                  %a2 = load double, ptr %pa2
                  %pa3 = getelementptr double, ptr %a, i64 3
                  %a3 = load double, ptr %pa3

                  %b0 = load double, ptr %b
                  %pb1 = getelementptr double, ptr %b, i64 1
                  %b1 = load double, ptr %pb1
                  %pb2 = getelementptr double, ptr %b, i64 2
                  %b2 = load double, ptr %pb2
                  %pb3 = getelementptr double, ptr %b, i64 3
                  %b3 = load double, ptr %pb3

                  %c0 = load double, ptr %c
                  %pc1 = getelementptr double, ptr %c, i64 1
                  %c1 = load double, ptr %pc1
                  %pc2 = getelementptr double, ptr %c, i64 2
                  %c2 = load double, ptr %pc2
                  %pc3 = getelementptr double, ptr %c, i64 3
                  %c3 = load double, ptr %pc3

                  %m0 = fmul double %a0, %b0
                  %m1 = fmul double %a1, %b1
                  %m2 = fmul double %a2, %b2
                  %m3 = fmul double %a3, %b3

                  %r0 = fadd double %m0, %c0
                  %r1 = fadd double %m1, %c1
                  %r2 = fadd double %m2, %c2
                  %r3 = fadd double %m3, %c3

                  store double %r0, ptr %out
                  %po1 = getelementptr double, ptr %out, i64 1
                  store double %r1, ptr %po1
                  %po2 = getelementptr double, ptr %out, i64 2
                  store double %r2, ptr %po2
                  %po3 = getelementptr double, ptr %out, i64 3
                  store double %r3, ptr %po3
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "strict_mul_add");
        double av = 1.0 + Math.scalb(1.0, -27);
        double bv = 1.0 + Math.scalb(1.0, -27);
        double cv = -1.0;
        double expectedStrict = (av * bv) + cv;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate(4L * Double.BYTES, 64);
            MemorySegment b = arena.allocate(4L * Double.BYTES, 64);
            MemorySegment c = arena.allocate(4L * Double.BYTES, 64);
            MemorySegment out = arena.allocate(4L * Double.BYTES, 64);
            for (int i = 0; i < 4; i++) {
                a.setAtIndex(ValueLayout.JAVA_DOUBLE, i, av);
                b.setAtIndex(ValueLayout.JAVA_DOUBLE, i, bv);
                c.setAtIndex(ValueLayout.JAVA_DOUBLE, i, cv);
            }
            mh.invokeExact(a.address(), b.address(), c.address(), out.address());
            for (int i = 0; i < 4; i++) {
                assertEquals(Double.doubleToRawLongBits(expectedStrict),
                        Double.doubleToRawLongBits(out.getAtIndex(ValueLayout.JAVA_DOUBLE, i)));
            }
        }
    }

    @Test
    void sccpNormalizesAllOnesOrAndHandlesArrowLabels() {
        String ir = """
                define i32 @or_all_ones(i32 %x) {
                entry:
                  %r = or i32 %x, -1
                  ret i32 %r
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        Map<String, IrOperand> subst = new HashMap<>();
        List<IrBlock> out = SccpPass.run(fn.blocks(), fn.params(), subst);
        Ret ret = (Ret) out.get(0).terminator();
        assertEquals(new IntConst(-1L, IrType.I32), ret.value());
    }

    @Test
    void licmUnswitchPrunesDeadPhiIncomingInClonedLoop() {
        String ir = """
                define i32 @unswitch_phi(i1 %flag, i32 %n) {
                entry:
                  br label %header
                header:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %latch ]
                  %acc = phi i32 [ 0, %entry ], [ %acc.next, %latch ]
                  %c = icmp slt i32 %i, %n
                  br i1 %c, label %dispatch, label %exit
                dispatch:
                  br i1 %flag, label %then, label %else
                then:
                  %t = add i32 %acc, 1
                  br label %latch
                else:
                  %e = add i32 %acc, 2
                  br label %latch
                latch:
                  %acc.next = phi i32 [ %t, %then ], [ %e, %else ]
                  %i.next = add i32 %i, 1
                  br label %header
                exit:
                  ret i32 %acc
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        Map<String, IrOperand> subst = new HashMap<>();
        List<IrBlock> out = LicmAndUnswitchPass.unswitchLoops(fn.blocks(), subst);
        assertNotNull(out);
        for (IrBlock b : out) {
            if (b.label().startsWith("latch")) {
                for (IrPhi phi : b.phis()) {
                    assertEquals(1, phi.incomings().size(),
                            "Expected pruned single-pred phi in cloned latch " + b.label() + ", got: " + phi.incomings());
                }
            }
        }
    }

    @Test
    void allocaByteSizeThrowsOnOverflow() {
        Alloca a = new Alloca("%big", IrType.I64, (Integer.MAX_VALUE / 4), 8);
        assertThrows(ArithmeticException.class, a::byteSize);
        assertTrue(true);
    }

    @Test
    void requantizeRoundsShift63And64Correctly() {
        // acc = Integer.MIN_VALUE, bias = Integer.MIN_VALUE => biased = -2^32, mult = -(1<<30) => prod = +2^62.
        int prodPos2Pow62 = VectorKernelGenerator.requantize(
                Integer.MIN_VALUE, Integer.MIN_VALUE, -(1 << 30), 63, -100, 100);
        assertEquals(1, prodPos2Pow62, "2^62 rounded >> 63 must equal 1");

        // biased = +2^32? Max positive biased = Integer.MAX_VALUE + Integer.MAX_VALUE = 2^32 - 2.
        // biased = -2^32, mult = +(1<<30) => prod = -2^62 => (-2^62 + 2^62) >> 63 = 0.
        int prodNeg2Pow62 = VectorKernelGenerator.requantize(
                Integer.MIN_VALUE, Integer.MIN_VALUE, (1 << 30), 63, -100, 100);
        assertEquals(0, prodNeg2Pow62, "-2^62 rounded >> 63 must equal 0");

        // biased = -2^32, mult = (1<<30) + 1 => prod = -2^62 - 2^32 < -2^62 => rounds to -1.
        int prodBelowNeg2Pow62 = VectorKernelGenerator.requantize(
                Integer.MIN_VALUE, Integer.MIN_VALUE, (1 << 30) + 1, 63, -100, 100);
        assertEquals(-1, prodBelowNeg2Pow62, "(-2^62 - 2^32) rounded >> 63 must equal -1");

        // shift >= 64 always yields 0 before clamping.
        assertEquals(0, VectorKernelGenerator.requantize(
                Integer.MIN_VALUE, Integer.MIN_VALUE, (1 << 30), 64, -100, 100));
        assertEquals(0, VectorKernelGenerator.requantize(
                Integer.MIN_VALUE, Integer.MIN_VALUE, -(1 << 30), 64, -100, 100));
        assertEquals(5, VectorKernelGenerator.requantize(
                Integer.MIN_VALUE, Integer.MIN_VALUE, (1 << 30), 70, 5, 10));
    }

    @Test
    void overlaps4ArgReturnsTrueForNegativeLengths() {
        assertTrue(VectorKernelGenerator.overlaps(0x1000L, -1L, 0x2000L, 16L));
        assertTrue(VectorKernelGenerator.overlaps(0x1000L, 16L, 0x2000L, -4L));
        assertFalse(VectorKernelGenerator.overlaps(0x1000L, 0L, 0x1000L, 16L));
        assertFalse(VectorKernelGenerator.overlaps(0x1000L, 16L, 0x1000L, 0L));
    }

    @Test
    void licmUnswitchDoesNotLeaveDanglingExitPhiPredecessors() {
        String ir = """
                define i32 @unswitch_exit_phi(i1 %flag, i32 %n) {
                entry:
                  br label %header
                header:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %latch ]
                  %c = icmp slt i32 %i, %n
                  br i1 %c, label %dispatch, label %exit
                dispatch:
                  br i1 %flag, label %then, label %else
                then:
                  %t = add i32 %i, 10
                  %texit = icmp eq i32 %i, 3
                  br i1 %texit, label %exit, label %latch
                else:
                  %e = add i32 %i, 20
                  %eexit = icmp eq i32 %i, 5
                  br i1 %eexit, label %exit, label %latch
                latch:
                  %v = phi i32 [ %t, %then ], [ %e, %else ]
                  %i.next = add i32 %i, 1
                  br label %header
                exit:
                  %res = phi i32 [ 0, %header ], [ %t, %then ], [ %e, %else ]
                  ret i32 %res
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> out = LicmAndUnswitchPass.unswitchLoops(fn.blocks(), new HashMap<>());
        assertNotNull(out);
        java.util.Set<String> allLabels = new java.util.HashSet<>();
        for (IrBlock b : out) {
            allLabels.add(b.label());
        }
        for (IrBlock b : out) {
            for (IrPhi phi : b.phis()) {
                for (var inc : phi.incomings()) {
                    assertTrue(allLabels.contains(inc.predLabel()),
                            "Dangling phi predecessor '" + inc.predLabel() + "' in block " + b.label()
                                    + " for phi " + phi.dest() + ": all=" + allLabels);
                }
            }
        }
    }

    @Test
    void getvExprWithoutNoaliasAndScalarParamStaysSelfGuarded() throws Throwable {
        String ir = """
                define void @getv_scalar_param(ptr %a, ptr %b, ptr %out, float %alpha, i32 %n) {
                entry:
                  %cmp0 = icmp sgt i32 %n, 0
                  br i1 %cmp0, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %pb = getelementptr inbounds float, ptr %b, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %va = load float, ptr %pa
                  %vb = load float, ptr %pb
                  %m = fmul float %va, %alpha
                  %s = fadd float %m, %vb
                  %r = fmul float %s, %vb
                  store float %r, ptr %po
                  %i.next = add nsw i32 %i, 1
                  %cond = icmp slt i32 %i.next, %n
                  br i1 %cond, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        byte[] bytes = LlvmToBytecodeCompiler.compileIrBytes(ir, "getv_scalar_param");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), "Expected getvExpr to vectorize: " + report);
        assertEquals("getvExpr", report.pattern(), "Unexpected pattern: " + report);
        assertTrue(report.needsAliasCheck(), "Expected alias check flag without noalias: " + report);

        // Self-guarded getvExpr must dispatch straight to VEC.invokeExact without emitVectorDispatchWithAliasGuard
        java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(bytes);
        boolean callsInvokeExact = false;
        boolean callsCompareUnsigned = false;
        for (var mm : cm.methods()) {
            if (!mm.methodName().stringValue().equals("getv_scalar_param")) continue;
            for (var el : mm.code().orElseThrow().elementList()) {
                if (el instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                    if (ii.name().stringValue().equals("invokeExact")) callsInvokeExact = true;
                    if (ii.name().stringValue().equals("compareUnsigned")) callsCompareUnsigned = true;
                }
            }
        }
        assertTrue(callsInvokeExact, "Expected direct VEC.invokeExact dispatch for self-guarded getvExpr");
        assertFalse(callsCompareUnsigned, "Redundant outer alias guard should not be emitted for self-guarded getvExpr");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "getv_scalar_param");
        int n = 1025;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate((long) n * Float.BYTES, 64);
            MemorySegment b = arena.allocate((long) n * Float.BYTES, 64);
            MemorySegment out = arena.allocate((long) n * Float.BYTES, 64);
            float alpha = 2.5f;
            for (int i = 0; i < n; i++) {
                a.setAtIndex(ValueLayout.JAVA_FLOAT, i, i * 0.25f);
                b.setAtIndex(ValueLayout.JAVA_FLOAT, i, 1.0f - i * 0.1f);
            }
            mh.invokeExact(a.address(), b.address(), out.address(), alpha, n);
            for (int i = 0; i < n; i++) {
                float va = a.getAtIndex(ValueLayout.JAVA_FLOAT, i);
                float vb = b.getAtIndex(ValueLayout.JAVA_FLOAT, i);
                float expected = (va * alpha + vb) * vb;
                assertEquals(expected, out.getAtIndex(ValueLayout.JAVA_FLOAT, i), 1e-4f, "mismatch at " + i);
            }
        }
    }

    @Test
    void intrinsicInt16ExposesEmitterWhenAvailable() {
        if (intrinsic.vector.IntrinsicInt16.isVectorSupportAvailable()) {
            assertNotNull(intrinsic.vector.IntrinsicInt16.emitter());
        }
    }
}
