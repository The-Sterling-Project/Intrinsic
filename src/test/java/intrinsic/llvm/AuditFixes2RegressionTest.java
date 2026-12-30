package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.annotation.IntrinsicOptimize;
import intrinsic.llvm.LlvmIr.Alloca;
import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.Cast;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.Gep;
import intrinsic.llvm.LlvmIr.ICmp;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrModule;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.NullPtr;
import intrinsic.llvm.LlvmIr.OpFlags;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.pass.CorrelatedValuePropagationPass;
import intrinsic.llvm.pass.EarlyCsePass;
import intrinsic.llvm.pass.FoldAndPropagatePass;
import intrinsic.llvm.pass.GvnPass;
import intrinsic.llvm.pass.IndVarSimplifyPass;
import intrinsic.llvm.pass.InstCombinePass;
import intrinsic.llvm.pass.PassPipelineScheduler;
import intrinsic.llvm.pass.ReassociatePass;
import intrinsic.llvm.pass.VectorScalarizerPass;
import org.junit.jupiter.api.Test;

import java.lang.classfile.ClassFile;
import java.lang.classfile.Label;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class AuditFixes2RegressionTest {

    // --- Target helpers for BytecodeToLlvmIrLowerer / LlvmToBytecodeCompiler tests ---

    public static float floatRem(float a, float b) {
        return a % b;
    }

    public static double doubleRem(double a, double b) {
        return a % b;
    }

    public static int compareHeapRefs(int[] a, int[] b) {
        if (a == null) return -1;
        if (b == null) return -2;
        if (a == b) return 1;
        return 0;
    }

    public static int selectDistinctHeapArray(int[] a, int[] b, boolean pickFirst, int idx) {
        int[] chosen = pickFirst ? a : b;
        return chosen[idx];
    }

    public static int recursiveHelper(int n) {
        if (n <= 0) return 0;
        return n + recursiveHelper(n - 1);
    }

    public static class NestedOptimizeHolder {
        public static class Inner {
            @IntrinsicOptimize
            public static int triplePlusOne(int x) {
                return x * 3 + 1;
            }
        }
    }

    @Test
    void testFloatAndDoubleRemCompileAndMatchJvm() throws Throwable {
        MethodHandle fh = compileJavaMethod("floatRem", MethodType.methodType(float.class, float.class, float.class));
        assertEquals(floatRem(7.5f, 2.25f), (float) fh.invokeExact(7.5f, 2.25f));
        assertEquals(floatRem(-7.5f, 2.25f), (float) fh.invokeExact(-7.5f, 2.25f));
        assertTrue(Float.isNaN((float) fh.invokeExact(1.0f, 0.0f)));

        MethodHandle dh = compileJavaMethod("doubleRem", MethodType.methodType(double.class, double.class, double.class));
        assertEquals(doubleRem(10.75, 3.5), (double) dh.invokeExact(10.75, 3.5));
        assertEquals(doubleRem(-10.75, 3.5), (double) dh.invokeExact(-10.75, 3.5));
        assertTrue(Double.isNaN((double) dh.invokeExact(1.0, 0.0)));
    }

    @Test
    void testHeapRefComparisonsCompileWithoutVerifyError() throws Throwable {
        MethodHandle mh = compileJavaMethod("compareHeapRefs",
                MethodType.methodType(int.class, int[].class, int[].class));
        int[] a = new int[]{1, 2};
        int[] b = new int[]{1, 2};
        assertEquals(-1, (int) mh.invokeExact((int[]) null, b));
        assertEquals(-2, (int) mh.invokeExact(a, (int[]) null));
        assertEquals(1, (int) mh.invokeExact(a, a));
        assertEquals(0, (int) mh.invokeExact(a, b));
    }

    @Test
    void testDistinctHeapArraySelectCompilesWithoutVerifyError() throws Throwable {
        MethodHandle mh = compileJavaMethod("selectDistinctHeapArray",
                MethodType.methodType(int.class, int[].class, int[].class, boolean.class, int.class));
        int[] a = new int[]{10, 20, 30};
        int[] b = new int[]{40, 50, 60};
        assertEquals(20, (int) mh.invokeExact(a, b, 1, 1));
        assertEquals(60, (int) mh.invokeExact(a, b, 0, 2));
    }

    @Test
    void testRecursiveHelperFailsFastWithClearMessage() {
        BytecodeToLlvmIrLowerer.LowerResult lr = BytecodeToLlvmIrLowerer.lower(
                AuditFixes2RegressionTest.class,
                "recursiveHelper",
                MethodType.methodType(int.class, int.class));
        assertFalse(lr.supported());
        assertNotNull(lr.reason());
        assertTrue(lr.reason().contains("recursive helper"), "Unexpected reason: " + lr.reason());
    }

    @Test
    void testLoopHeaderAtOffsetZeroIsolatesEntryInsts() throws Throwable {
        // Build a tiny class whose static method sumFromZero(int n) branches straight back to offset 0.
        // Bytecode at offset 0: iload_0; ifle exit; iload_0; iconst_1; isub; istore_0; goto 0; exit: iload_0; ireturn
        // Expects: sumFromZero(5) == 0, sumFromZero(-3) == -3 (if entry store %arg0 -> %l0 ran inside B0, it would infinite-loop!)
        String desc = "intrinsic/llvm/LoopAtZeroFixture";
        byte[] bytes = ClassFile.of().build(ClassDesc.ofInternalName(desc), cb -> {
            cb.withMethodBody("countDownToZero",
                    MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                    code -> {
                        Label start = code.newBoundLabel();
                        Label exit = code.newLabel();
                        code.iload(0);
                        code.ifle(exit);
                        code.iload(0);
                        code.iconst_1();
                        code.isub();
                        code.istore(0);
                        code.goto_(start);
                        code.labelBinding(exit);
                        code.iload(0);
                        code.ireturn();
                    });
        });
        ClassLoader cl = new ClassLoader(AuditFixes2RegressionTest.class.getClassLoader()) {
            Class<?> define() {
                return defineClass("intrinsic.llvm.LoopAtZeroFixture", bytes, 0, bytes.length);
            }

            @Override
            public java.io.InputStream getResourceAsStream(String name) {
                if ("intrinsic/llvm/LoopAtZeroFixture.class".equals(name)) {
                    return new java.io.ByteArrayInputStream(bytes);
                }
                return super.getResourceAsStream(name);
            }
        };
        Class<?> cls = cl.getClass().getDeclaredMethod("define").invoke(cl) instanceof Class<?> c ? c : null;
        assertNotNull(cls);
        BytecodeToLlvmIrLowerer.LowerResult lr = BytecodeToLlvmIrLowerer.lower(
                cls, "countDownToZero", MethodType.methodType(int.class, int.class));
        assertTrue(lr.supported(), "Expected lowering to succeed, got: " + lr.reason());
        // First block must be separate from B0 and contain the initial alloca/store
        List<IrBlock> blocks = lr.irModule().functions().get(0).blocks();
        assertTrue(blocks.size() >= 2);
        assertNotEquals("B0", blocks.get(0).label(), "Expected synthetic entry block before branched-to B0");
        MethodHandle mh = LlvmToBytecodeCompiler.compileIrModule(lr.irModule(), "countDownToZero");
        assertEquals(0, (int) mh.invokeExact(5));
        assertEquals(-3, (int) mh.invokeExact(-3));
    }

    @Test
    void testIndVarSimplifyDoesNotReverseNonCommutativeHashCountdown() throws Throwable {
        // h = h * 31 + i for i = n down to 1
        String ir = """
                define i32 @hash_countdown(i32 %n) {
                entry:
                  %cmp0 = icmp sgt i32 %n, 0
                  br i1 %cmp0, label %loop, label %exit
                loop:
                  %i = phi i32 [ %n, %entry ], [ %dec, %loop ]
                  %h = phi i32 [ 0, %entry ], [ %hnext, %loop ]
                  %mul = mul i32 %h, 31
                  %hnext = add i32 %mul, %i
                  %dec = sub i32 %i, 1
                  %cont = icmp sgt i32 %dec, 0
                  br i1 %cont, label %loop, label %exit
                exit:
                  %res = phi i32 [ 0, %entry ], [ %hnext, %loop ]
                  ret i32 %res
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> after = IndVarSimplifyPass.simplify(fn.blocks(), fn.params(), new HashMap<>());
        IrFunction optFn = new IrFunction(fn.name(), fn.returnType(), fn.params(), after);
        MethodHandle mh = LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(optFn)), "hash_countdown");
        for (int n : new int[]{0, 1, 2, 5, 10}) {
            int expected = 0;
            for (int i = n; i > 0; i--) {
                expected = expected * 31 + i;
            }
            assertEquals(expected, (int) mh.invokeExact(n), "Mismatch for n=" + n);
        }
    }

    @Test
    void testGvnDoesNotCollideGepStrideAndFlags() {
        // stride=4, flags=INBOUNDS(64) -> xor 68; stride=68, flags=0 -> xor 68
        IrParam base = new IrParam(IrType.PTR, "%base");
        IrParam idx = new IrParam(IrType.I64, "%idx");
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new Gep("%p1", 4, new Var("%base", IrType.PTR), new Var("%idx", IrType.I64), OpFlags.INBOUNDS),
                new Gep("%p2", 68, new Var("%base", IrType.PTR), new Var("%idx", IrType.I64), OpFlags.NONE),
                new Load("%v1", IrType.I32, new Var("%p1", IrType.PTR)),
                new Load("%v2", IrType.I32, new Var("%p2", IrType.PTR)),
                new BinOp("%sum", "add", IrType.I32, new Var("%v1", IrType.I32), new Var("%v2", IrType.I32))
        ), new Ret(IrType.I32, new Var("%sum", IrType.I32)));

        Map<String, IrOperand> subst = new HashMap<>();
        GvnPass.run(List.of(entry), subst, List.of(base, idx));
        assertFalse(subst.containsKey("%p2"), "GVN wrongly merged GEPs with different strideBytes and flags");
    }

    @Test
    void testCvpNegativeRangeAndIcmpResultType() {
        // In branch where %x < -1 (signed), %x < 0 must fold to true (1).
        String ir = """
                define i1 @neg_range(i32 %x) {
                entry:
                  %c1 = icmp slt i32 %x, -1
                  br i1 %c1, label %neg, label %other
                neg:
                  %c2 = icmp slt i32 %x, 0
                  ret i1 %c2
                other:
                  ret i1 false
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        Map<String, IrOperand> subst = new HashMap<>();
        CorrelatedValuePropagationPass.run(fn.blocks(), subst, fn.params());
        assertEquals(new IntConst(1L, IrType.I1), subst.get("%c2"),
                "CVP failed to fold icmp slt %x, 0 under %x < -1");

        // Constant ICmp result %cmp must retain I1 type inside CVP baseRanges and simplify Select
        String ir2 = """
                define i32 @const_cmp_select(i32 %a, i32 %b) {
                entry:
                  %z = and i32 %a, 3
                  %cmp = icmp ult i32 %z, 8
                  %sel = select i1 %cmp, i32 %a, i32 %b
                  ret i32 %sel
                }
                """;
        IrFunction fn2 = LlvmIrParser.parse(ir2).functions().get(0);
        Map<String, IrOperand> subst2 = new HashMap<>();
        CorrelatedValuePropagationPass.run(fn2.blocks(), subst2, fn2.params());
        assertEquals(new Var("%a", IrType.I32), subst2.get("%sel"),
                "CVP failed to propagate I1 ICmp result type into Select");
    }

    @Test
    void testFoldAndPropagateIntToPtrNonZero() {
        assertEquals(NullPtr.INSTANCE,
                FoldAndPropagatePass.tryFoldIntCast("inttoptr", IrType.I64, 0L, IrType.PTR));
        assertNull(FoldAndPropagatePass.tryFoldIntCast("inttoptr", IrType.I64, 42L, IrType.PTR),
                "Non-zero inttoptr must not produce IntConst with IrType.PTR");
    }

    @Test
    void testInstCombineShiftCombineRejectsOversizedWrap() {
        IrParam x = new IrParam(IrType.I64, "%x");
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new BinOp("%s1", "shl", IrType.I64, new Var("%x", IrType.I64), new IntConst(-1L, IrType.I64)),
                new BinOp("%s2", "shl", IrType.I64, new Var("%s1", IrType.I64), new IntConst(2L, IrType.I64))
        ), new Ret(IrType.I64, new Var("%s2", IrType.I64)));

        Map<String, IrOperand> subst = new HashMap<>();
        List<IrBlock> out = InstCombinePass.combine(List.of(entry), subst);
        BinOp s2 = (BinOp) out.get(0).instructions().get(1);
        assertEquals(new Var("%s1", IrType.I64), s2.lhs(),
                "InstCombine wrapped (-1 + 2) into shl %x, 1");
    }

    @Test
    void testVectorScalarizerHandlesOneLaneShuffle() {
        VectorScalarizerPass.FunctionState state = new VectorScalarizerPass.FunctionState();
        VectorScalarizerPass.VecType vt = new VectorScalarizerPass.VecType(4, IrType.F32);
        IrOperand[] v1 = {new Var("%a0", IrType.F32), new Var("%a1", IrType.F32), new Var("%a2", IrType.F32), new Var("%a3", IrType.F32)};
        IrOperand[] v2 = {new Var("%b0", IrType.F32), new Var("%b1", IrType.F32), new Var("%b2", IrType.F32), new Var("%b3", IrType.F32)};
        assertDoesNotThrow(() -> VectorScalarizerPass.scalarizeShuffleVector("%s", vt, v1, v2, new int[]{2}, state));
        assertEquals(new Var("%a2", IrType.F32), state.resolveScalar(new Var("%s", IrType.F32)));
    }

    @Test
    void testReassociateAndEarlyCseMaterializeSubstStandalone() {
        IrParam x = new IrParam(IrType.I32, "%x");
        IrBlock reEntry = new IrBlock("entry", List.of(), List.of(
                new BinOp("%t", "xor", IrType.I32, new Var("%x", IrType.I32), new IntConst(0L, IrType.I32))
        ), new Ret(IrType.I32, new Var("%t", IrType.I32)));
        Map<String, IrOperand> subst = new HashMap<>();
        List<IrBlock> reOut = ReassociatePass.reassociate(List.of(reEntry), List.of(x), subst);
        Ret ret = (Ret) reOut.get(0).terminator();
        assertEquals(new Var("%x", IrType.I32), ret.value());

        IrParam a = new IrParam(IrType.I32, "%a");
        IrParam b = new IrParam(IrType.I32, "%b");
        IrBlock cseEntry = new IrBlock("entry", List.of(), List.of(
                new BinOp("%s1", "add", IrType.I32, new Var("%a", IrType.I32), new Var("%b", IrType.I32)),
                new BinOp("%s2", "add", IrType.I32, new Var("%b", IrType.I32), new Var("%a", IrType.I32)),
                new BinOp("%r", "mul", IrType.I32, new Var("%s1", IrType.I32), new Var("%s2", IrType.I32))
        ), new Ret(IrType.I32, new Var("%r", IrType.I32)));
        Map<String, IrOperand> cseSubst = new HashMap<>();
        List<IrBlock> cseOut = EarlyCsePass.earlyCse(List.of(cseEntry), cseSubst);
        BinOp mul = (BinOp) cseOut.get(0).instructions().get(2);
        assertEquals(new Var("%s1", IrType.I32), mul.lhs());
        assertEquals(new Var("%s1", IrType.I32), mul.rhs());
    }

    @Test
    void testPassPipelineSchedulerUsesStructuralEquality() {
        IrParam x = new IrParam(IrType.I32, "%x");
        IrBlock b1 = new IrBlock("entry", List.of(), List.of(
                new BinOp("%t", "add", IrType.I32, new Var("%x", IrType.I32), new IntConst(1L, IrType.I32))
        ), new Ret(IrType.I32, new Var("%t", IrType.I32)));
        PassPipelineScheduler.ScheduledPass pass = new PassPipelineScheduler.ScheduledPass(
                "noop", 1, PassPipelineScheduler.ASPECT_ALL, false, false, (blocks, params, subst) -> blocks);
        PassPipelineScheduler.ScheduleResult res = PassPipelineScheduler.run(
                List.of(b1), List.of(x), new HashMap<>(), List.of(pass), 8);
        assertTrue(res.converged());
        assertEquals(1, res.totalPassRuns());
    }

    @Test
    void testHyperLaneGetvMinimumWithoutNnanAndFminimumnumWithNnan() {
        String minIr = """
                declare float @llvm.minimum.f32(float, float)
                define float @min_reduce(ptr noalias %a, i32 %n) {
                entry:
                  %ok = icmp sgt i32 %n, 0
                  br i1 %ok, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %acc = phi float [ 0x7FF0000000000000, %entry ], [ %m, %loop ]
                  %p = getelementptr inbounds float, ptr %a, i32 %i
                  %v = load float, ptr %p
                  %m = call float @llvm.minimum.f32(float %acc, float %v)
                  %next = add i32 %i, 1
                  %cond = icmp slt i32 %next, %n
                  br i1 %cond, label %loop, label %exit
                exit:
                  %res = phi float [ 0x7FF0000000000000, %entry ], [ %m, %loop ]
                  ret float %res
                }
                """;
        IrFunction minFn = LlvmIrOptimizer.optimize(LlvmIrParser.parse(minIr).functions().get(0));
        HyperLane.Result minRes = HyperLane.tryVectorize(minFn);
        assertNotNull(minRes.report());
        // Should not be rejected for missing nnan
        assertFalse(minRes.report().reason().toLowerCase().contains("nnan"),
                "llvm.minimum.f32 should not require nnan: " + minRes.report().reason());

        String fminNumIr = """
                declare float @llvm.fminimumnum.f32(float, float)
                define float @fminnum_reduce(ptr noalias %a, i32 %n) {
                entry:
                  %ok = icmp sgt i32 %n, 0
                  br i1 %ok, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %acc = phi float [ 0x7FF0000000000000, %entry ], [ %m, %loop ]
                  %p = getelementptr inbounds float, ptr %a, i32 %i
                  %v = load float, ptr %p
                  %m = call nnan float @llvm.fminimumnum.f32(float %acc, float %v)
                  %next = add i32 %i, 1
                  %cond = icmp slt i32 %next, %n
                  br i1 %cond, label %loop, label %exit
                exit:
                  %res = phi float [ 0x7FF0000000000000, %entry ], [ %m, %loop ]
                  ret float %res
                }
                """;
        IrFunction fminNumFn = LlvmIrOptimizer.optimize(LlvmIrParser.parse(fminNumIr).functions().get(0));
        HyperLane.Result fminNumRes = HyperLane.tryVectorize(fminNumFn);
        assertNotNull(fminNumRes.report());
        assertTrue(fminNumRes.report().vectorized() || !fminNumRes.report().reason().toLowerCase().contains("nnan"),
                "Unexpected fminimumnum report: " + fminNumRes.report());
    }

    @Test
    void testIntrinsicOptimizeLookupRecursesIntoNestedClasses() throws Throwable {
        Intrinsic.optimize(MethodHandles.lookup(), NestedOptimizeHolder.class);
        MethodHandle mh = Intrinsic.optimizeMethod(
                MethodHandles.lookup(),
                NestedOptimizeHolder.Inner.class,
                "triplePlusOne",
                MethodType.methodType(int.class, int.class));
        assertNotNull(mh);
        assertEquals(16, (int) mh.invokeExact(5));
    }

    private static MethodHandle compileJavaMethod(String name, MethodType mt) {
        BytecodeToLlvmIrLowerer.LowerResult lr = BytecodeToLlvmIrLowerer.lower(AuditFixes2RegressionTest.class, name, mt);
        assertTrue(lr.supported(), "Lowering failed for " + name + ": " + lr.reason());
        return LlvmToBytecodeCompiler.compileIrModule(lr.irModule(), name);
    }
}
