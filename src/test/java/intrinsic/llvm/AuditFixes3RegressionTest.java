package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.annotation.Contended;
import intrinsic.bytecode.ContendedPass;
import intrinsic.eval.AdaptiveDispatch;
import intrinsic.eval.ProfitabilityModel.HardwareProfile;
import intrinsic.internal.misc.Unsafe;
import intrinsic.llvm.LlvmIr.Alloca;
import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.FastMath;
import intrinsic.llvm.LlvmIr.Gep;
import intrinsic.llvm.LlvmIr.ICmp;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrModule;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.OpFlags;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.pass.DseAndStoreForwardPass;
import intrinsic.llvm.pass.EarlyCsePass;
import intrinsic.llvm.pass.IndVarSimplifyPass;
import intrinsic.llvm.pass.InstCombinePass;
import intrinsic.llvm.pass.JumpThreadingPass;
import intrinsic.llvm.pass.PassPipelineScheduler;
import intrinsic.opt.BytecodePatcher;
import intrinsic.vm.HotSpotMetaspace;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

public class AuditFixes3RegressionTest {

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    // --- Helper methods for BytecodeToLlvmIrLowerer / LlvmToBytecodeCompiler tests ---

    public static int f2iTest(float v) { return (int) v; }
    public static long f2lTest(float v) { return (long) v; }
    public static int d2iTest(double v) { return (int) v; }
    public static long d2lTest(double v) { return (long) v; }

    public int instanceMethodForPatcher(int x) { return x + 1; }

    public record ContendedSampleRecord(@Contended int a, @Contended int b) {}

    // --- 1. InstCombinePass flag propagation ---

    @Test
    void instCombineStripsNswOnMulByMinSignedIntToShl() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new BinOp("%r", "mul", IrType.I32, new Var("%x", IrType.I32),
                        new IntConst(Integer.MIN_VALUE, IrType.I32), OpFlags.NSW)
        ), new Ret(IrType.I32, new Var("%r", IrType.I32)));
        List<IrBlock> out = InstCombinePass.combine(List.of(entry), new HashMap<>());
        BinOp shl = (BinOp) out.get(0).instructions().get(0);
        assertEquals("shl", shl.op());
        assertFalse(OpFlags.has(shl.flags(), OpFlags.NSW),
                "mul nsw by INT_MIN must not produce shl nsw");
    }

    @Test
    void instCombineStripsWrapFlagsOnReassociatedConstants() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new BinOp("%t", "add", IrType.I32, new Var("%x", IrType.I32), new IntConst(10, IrType.I32), OpFlags.NONE),
                new BinOp("%r", "add", IrType.I32, new Var("%t", IrType.I32), new IntConst(-5, IrType.I32), OpFlags.NSW | OpFlags.NUW),
                new BinOp("%s1", "sub", IrType.I32, new Var("%x", IrType.I32), new IntConst(10, IrType.I32), OpFlags.NONE),
                new BinOp("%s2", "sub", IrType.I32, new Var("%s1", IrType.I32), new IntConst(5, IrType.I32), OpFlags.NSW),
                new BinOp("%a1", "add", IrType.I32, new Var("%x", IrType.I32), new IntConst(10, IrType.I32), OpFlags.NONE),
                new BinOp("%a2", "sub", IrType.I32, new Var("%a1", IrType.I32), new IntConst(5, IrType.I32), OpFlags.NSW)
        ), new Ret(IrType.I32, new Var("%r", IrType.I32)));
        List<IrBlock> out = InstCombinePass.combine(List.of(entry), new HashMap<>());
        for (IrInst inst : out.get(0).instructions()) {
            if (inst instanceof BinOp b && (b.dest().equals("%r") || b.dest().equals("%s2") || b.dest().equals("%a2"))) {
                assertFalse(OpFlags.has(b.flags(), OpFlags.NSW), b.dest() + " must not retain NSW");
                assertFalse(OpFlags.has(b.flags(), OpFlags.NUW), b.dest() + " must not retain NUW");
            }
        }
    }

    // --- 2. LlvmIrParser GEP struct-inside-array & phi constexpr prelude & quoted vector call ---

    @Test
    void parserHandlesGepStructInsideArray() throws Throwable {
        String ir = """
                define i64 @off1(ptr %p) {
                entry:
                  %g = getelementptr [4 x { i32, i64 }], ptr %p, i64 0, i64 1, i32 1
                  %v = ptrtoint ptr %g to i64
                  ret i64 %v
                }
                define i64 @off0(ptr %p) {
                entry:
                  %g = getelementptr [4 x { i32, i64 }], ptr %p, i64 0, i64 0, i32 1
                  %v = ptrtoint ptr %g to i64
                  ret i64 %v
                }
                """;
        IrModule mod = LlvmIrParser.parse(ir);
        MethodHandle mh1 = LlvmToBytecodeCompiler.compileIrModule(mod, "off1");
        MethodHandle mh0 = LlvmToBytecodeCompiler.compileIrModule(mod, "off0");
        assertEquals(24L, (long) mh1.invokeExact(0L));
        assertEquals(8L, (long) mh0.invokeExact(0L));
    }

    @Test
    void parserFlushesPhiConstExprToPredecessorBlock() {
        String ir = """
                define ptr @f(i1 %c, ptr %p) {
                entry:
                  br i1 %c, label %left, label %right
                left:
                  br label %merge
                right:
                  br label %merge
                merge:
                  %r = phi ptr [ getelementptr (i8, ptr null, i64 16), %left ], [ %p, %right ]
                  ret ptr %r
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        IrBlock left = fn.blocks().stream().filter(b -> b.label().equals("left")).findFirst().orElseThrow();
        IrBlock merge = fn.blocks().stream().filter(b -> b.label().equals("merge")).findFirst().orElseThrow();
        assertTrue(left.instructions().stream().anyMatch(i -> i instanceof Gep),
                "Expected phi constexpr gep to be placed in predecessor %left");
        assertTrue(merge.instructions().isEmpty(),
                "Expected merge block not to contain phi constexpr prelude");
    }

    @Test
    void parserHandlesQuotedVectorCallWithParenInName() {
        String ir = """
                define void @f(ptr %p) {
                entry:
                  %v = load <4 x float>, ptr %p
                  %r = call <4 x float> @"llvm.sqrt.(fake).v4f32"(<4 x float> %v)
                  store <4 x float> %r, ptr %p
                  ret void
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        assertNotNull(fn);
    }

    // --- 3. LoopNestVectorizer guards ---

    @Test
    void loopNestVectorizerRejectsConditionalStoreInInnerLoop() {
        String ir = """
                define void @cond_2d(ptr %a, i32 %lda, ptr %c, i32 %ldc, i32 %rows, i32 %cols) {
                entry:
                  br label %outer
                outer:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %outer.latch ]
                  %ic = icmp slt i32 %i, %rows
                  br i1 %ic, label %inner, label %exit
                inner:
                  %j = phi i32 [ 0, %outer ], [ %j.next, %inner.latch ]
                  %jc = icmp slt i32 %j, %cols
                  br i1 %jc, label %inner.body, label %outer.latch
                inner.body:
                  %ia = mul i32 %i, %lda
                  %oa = add i32 %ia, %j
                  %oa64 = sext i32 %oa to i64
                  %pa = getelementptr inbounds i32, ptr %a, i64 %oa64
                  %va = load i32, ptr %pa
                  %pos = icmp sgt i32 %va, 0
                  br i1 %pos, label %do.store, label %inner.latch
                do.store:
                  %icm = mul i32 %i, %ldc
                  %oc = add i32 %icm, %j
                  %oc64 = sext i32 %oc to i64
                  %pc = getelementptr inbounds i32, ptr %c, i64 %oc64
                  store i32 %va, ptr %pc
                  br label %inner.latch
                inner.latch:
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
        assertNull(LoopNestVectorizer.tryVectorize(fn),
                "Conditional store inside inner loop must not be unconditionally vectorized");
    }

    // --- 4. BytecodeToLlvmIrLowerer saturating fp->int & LlvmToBytecodeCompiler log2 + heap cast ---

    @Test
    void saturatingFpToIntAndLongMatchJvmSemantics() throws Throwable {
        BytecodeToLlvmIrLowerer.LowerResult lr = BytecodeToLlvmIrLowerer.lower(
                AuditFixes3RegressionTest.class, "f2iTest", MethodType.methodType(int.class, float.class));
        assertTrue(lr.supported());
        MethodHandle f2i = LlvmToBytecodeCompiler.compileIrModule(lr.module(), "f2iTest");
        for (float v : new float[]{0f, -0f, 3.7f, -3.7f, Float.NaN, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY, Float.MAX_VALUE, -Float.MAX_VALUE, 2147483648.0f, -2147483648.0f}) {
            assertEquals((int) v, (int) f2i.invokeExact(v), "f2i mismatch for " + v);
        }

        BytecodeToLlvmIrLowerer.LowerResult d2iLr = BytecodeToLlvmIrLowerer.lower(
                AuditFixes3RegressionTest.class, "d2iTest", MethodType.methodType(int.class, double.class));
        assertTrue(d2iLr.supported());
        MethodHandle d2i = LlvmToBytecodeCompiler.compileIrModule(d2iLr.module(), "d2iTest");
        for (double v : new double[]{0.0, 42.9, -42.9, Double.NaN, Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY, 2147483647.0, 2147483647.9, -2147483648.0, -2147483648.9}) {
            assertEquals((int) v, (int) d2i.invokeExact(v), "d2i mismatch for " + v);
        }

        BytecodeToLlvmIrLowerer.LowerResult d2lLr = BytecodeToLlvmIrLowerer.lower(
                AuditFixes3RegressionTest.class, "d2lTest", MethodType.methodType(long.class, double.class));
        assertTrue(d2lLr.supported());
        MethodHandle d2l = LlvmToBytecodeCompiler.compileIrModule(d2lLr.module(), "d2lTest");
        for (double v : new double[]{0.0, 123456.789, Double.NaN, Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY, 9223372036854775808.0, -9223372036854775808.0}) {
            assertEquals((long) v, (long) d2l.invokeExact(v), "d2l mismatch for " + v);
        }
    }

    @Test
    void llvmLog2IsExactForPowersOfTwo() throws Throwable {
        String ir = """
                declare double @llvm.log2.f64(double)
                define double @l2(double %x) {
                entry:
                  %r = call double @llvm.log2.f64(double %x)
                  ret double %r
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "l2");
        assertEquals(29.0, (double) mh.invokeExact((double) (1L << 29)));
        assertEquals(0.0, (double) mh.invokeExact(1.0));
        assertEquals(-1.0, (double) mh.invokeExact(0.5));
        assertEquals(3.0, (double) mh.invokeExact(8.0));
    }

    @Test
    void ptrToIntOnHeapArrayParamThrowsUnsupportedInsteadOfVerifyError() {
        IrParam arr = new IrParam(IrType.PTR, "%arr", false, "[I");
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new LlvmIr.Cast("%v", "ptrtoint", IrType.PTR, new Var("%arr", IrType.PTR), IrType.I64)
        ), new Ret(IrType.I64, new Var("%v", IrType.I64)));
        IrFunction fn = new IrFunction("bad", IrType.I64, List.of(arr), List.of(entry));
        assertThrows(UnsupportedOperationException.class,
                () -> LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(fn)), "bad"));
    }

    // --- 5. IndVarSimplifyPass simplifySubCancellation & NSW/NUW reduction guard ---

    @Test
    void simplifySubCancellationLeavesNoDanglingReferences() throws Exception {
        Method m = IndVarSimplifyPass.class.getDeclaredMethod(
                "simplifySubCancellation", List.class,
                Class.forName("intrinsic.llvm.pass.LoopRotatePass$NaturalLoop"),
                LlvmIr.IrOperand.class, Map.class);
        m.setAccessible(true);

        var nlCtor = Class.forName("intrinsic.llvm.pass.LoopRotatePass$NaturalLoop")
                .getDeclaredConstructor(String.class, String.class, Set.class, List.class, Set.class);
        nlCtor.setAccessible(true);
        Object loop = nlCtor.newInstance("hdr", "hdr", Set.of("hdr"), List.of("entry"), Set.of("exit"));

        Var n = new Var("%n", IrType.I32);
        IrBlock entry = new IrBlock("entry", List.of(), List.of(), new Br("hdr"));
        IrBlock hdr = new IrBlock("hdr", List.of(), List.of(
                new BinOp("%s1", "sub", IrType.I32, n, new Var("%x", IrType.I32)),
                new BinOp("%s2", "sub", IrType.I32, n, new Var("%s1", IrType.I32)),
                new BinOp("%s3", "sub", IrType.I32, n, new Var("%s2", IrType.I32)),
                new BinOp("%s4", "sub", IrType.I32, n, new Var("%s3", IrType.I32))
        ), new CondBr(new IntConst(1, IrType.I1), "hdr", "exit"));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(), new Ret(IrType.I32, new Var("%s4", IrType.I32)));

        @SuppressWarnings("unchecked")
        List<IrBlock> res = (List<IrBlock>) m.invoke(null, List.of(entry, hdr, exit), loop, n, new HashMap<>());
        Set<String> defs = new HashSet<>();
        for (IrBlock b : res) {
            for (IrInst inst : b.instructions()) {
                String d = intrinsic.llvm.pass.IrPassContext.destOf(inst);
                if (d != null) defs.add(d);
            }
        }
        IrBlock exitOut = res.get(2);
        Var retVar = (Var) ((Ret) exitOut.terminator()).value();
        assertTrue(retVar.name().equals("%x") || defs.contains(retVar.name()),
                "Return var must not dangle after simplifySubCancellation, got: " + retVar.name());
    }

    @Test
    void orderIndependentReductionRejectsNswAdd() throws Exception {
        Method m = IndVarSimplifyPass.class.getDeclaredMethod("orderIndependentReductionOp", IrInst.class);
        m.setAccessible(true);
        BinOp nswAdd = new BinOp("%r", "add", IrType.I32, new Var("%a", IrType.I32), new Var("%b", IrType.I32), OpFlags.NSW);
        BinOp plainAdd = new BinOp("%r", "add", IrType.I32, new Var("%a", IrType.I32), new Var("%b", IrType.I32), OpFlags.NONE);
        assertNull(m.invoke(null, nswAdd));
        assertEquals("add", m.invoke(null, plainAdd));
    }

    // --- 6. VectorKernelGenerator stencil overlap guard with negative dy/dx ---

    @Test
    void stencil2DOverlapGuardHandlesNegativeOffsets() throws Throwable {
        String ir = """
                define void @st(ptr %in, i32 %inld, ptr %out, i32 %outld, i32 %y0, i32 %y1, i32 %x0, i32 %x1) {
                entry:
                  br label %outer
                outer:
                  %y = phi i32 [ %y0, %entry ], [ %y.next, %outer.latch ]
                  %yc = icmp slt i32 %y, %y1
                  br i1 %yc, label %inner, label %exit
                inner:
                  %x = phi i32 [ %x0, %outer ], [ %x.next, %inner.body ]
                  %xc = icmp slt i32 %x, %x1
                  br i1 %xc, label %inner.body, label %outer.latch
                inner.body:
                  %ym1 = add i32 %y, -1
                  %i0 = mul i32 %ym1, %inld
                  %o0 = add i32 %i0, %x
                  %o0_64 = sext i32 %o0 to i64
                  %p0 = getelementptr inbounds float, ptr %in, i64 %o0_64
                  %v0 = load float, ptr %p0
                  %m0 = fmul reassoc float %v0, 1.0
                  %i1 = mul i32 %y, %inld
                  %o1 = add i32 %i1, %x
                  %o1_64 = sext i32 %o1 to i64
                  %p1 = getelementptr inbounds float, ptr %in, i64 %o1_64
                  %v1 = load float, ptr %p1
                  %m1 = fmul reassoc float %v1, 2.0
                  %sum = fadd reassoc float %m0, %m1
                  %io = mul i32 %y, %outld
                  %oo = add i32 %io, %x
                  %oo64 = sext i32 %oo to i64
                  %po = getelementptr inbounds float, ptr %out, i64 %oo64
                  store float %sum, ptr %po
                  %x.next = add i32 %x, 1
                  br label %inner
                outer.latch:
                  %y.next = add i32 %y, 1
                  br label %outer
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "st");
        int stride = 16;
        int rows = 6;
        long bytes = (long) rows * stride * 4L;
        long mem = Unsafe.allocateMemory(bytes);
        long ref = Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < rows * stride; i++) {
                float v = i + 1;
                Unsafe.putFloat(mem + i * 4L, v);
                Unsafe.putFloat(ref + i * 4L, v);
            }
            // in starts at row 1, out starts at row 0 -> negative dy=-1 reads row 0 (out!).
            // Must match exact sequential scalar semantics.
            long inOff = stride * 4L;
            int y0 = 0, y1 = 4, x0 = 0, x1 = 16;
            for (int y = y0; y < y1; y++) {
                for (int x = x0; x < x1; x++) {
                    float v0 = Unsafe.getFloat(ref + inOff + ((y - 1L) * stride + x) * 4L);
                    float v1 = Unsafe.getFloat(ref + inOff + ((long) y * stride + x) * 4L);
                    Unsafe.putFloat(ref + ((long) y * stride + x) * 4L, v0 + v1 * 2.0f);
                }
            }
            mh.invokeExact(mem + inOff, stride, mem, stride, y0, y1, x0, x1);
            for (int i = 0; i < rows * stride; i++) {
                assertEquals(Unsafe.getFloat(ref + i * 4L), Unsafe.getFloat(mem + i * 4L), "mismatch at " + i);
            }
        } finally {
            Unsafe.freeMemory(mem);
            Unsafe.freeMemory(ref);
        }
    }

    // --- 7. PassPipelineScheduler detects single-block self-loop ---

    @Test
    void passPipelineSchedulerDetectsSingleBlockSelfLoop() throws Exception {
        Method m = PassPipelineScheduler.class.getDeclaredMethod("hasLoops", List.class);
        m.setAccessible(true);
        IrBlock selfLoop = new IrBlock("entry", List.of(), List.of(),
                new CondBr(new Var("%c", IrType.I1), "entry", "entry"));
        assertTrue((boolean) m.invoke(null, List.of(selfLoop)));
    }

    // --- 8. JumpThreadingPass does not clone Alloca ---

    @Test
    void jumpThreadingDoesNotCloneAllocaIntoNonEntryBlock() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(),
                new CondBr(new Var("%flag", IrType.I1), "mid", "other"));
        IrBlock other = new IrBlock("other", List.of(), List.of(), new Br("mid"));
        IrBlock mid = new IrBlock("mid", List.of(
                new IrPhi("%p", IrType.I1, List.of(
                        new IrIncoming(new IntConst(1, IrType.I1), "entry"),
                        new IrIncoming(new Var("%flag", IrType.I1), "other")))
        ), List.of(
                new Alloca("%slot", IrType.I32, 1, 4)
        ), new CondBr(new Var("%p", IrType.I1), "t", "f"));
        IrBlock t = new IrBlock("t", List.of(), List.of(), new Ret(IrType.I32, new IntConst(1, IrType.I32)));
        IrBlock f = new IrBlock("f", List.of(), List.of(), new Ret(IrType.I32, new IntConst(0, IrType.I32)));
        List<IrBlock> out = JumpThreadingPass.threadJumps(List.of(entry, other, mid, t, f), new HashMap<>());
        long allocaCount = out.stream()
                .flatMap(b -> b.instructions().stream())
                .filter(i -> i instanceof Alloca)
                .count();
        assertEquals(1L, allocaCount, "Alloca must not be cloned by jump threading");
    }

    // --- 9. EarlyCsePass FP commutativity requires NSZ ---

    @Test
    void earlyCseRequiresNszForFloatCommutativity() {
        assertFalse(EarlyCsePass.isCommutative("fadd", IrType.F32, FastMath.NONE));
        assertFalse(EarlyCsePass.isCommutative("fmul", IrType.F64, FastMath.NONE));
        assertTrue(EarlyCsePass.isCommutative("fadd", IrType.F32, FastMath.NSZ));
        assertTrue(EarlyCsePass.isCommutative("fmul", IrType.F64, FastMath.NSZ));
    }

    // --- 10. DseAndStoreForwardPass direct alloca as Gep index escapes ---

    @Test
    void dseTreatsAllocaUsedAsGepIndexAsEscaping() throws Exception {
        Method m = DseAndStoreForwardPass.class.getDeclaredMethod("findNonEscapingAllocas", List.class);
        m.setAccessible(true);
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new Alloca("%a", IrType.I32, 1, 4),
                new Gep("%g", 4, new Var("%p", IrType.PTR), new Var("%a", IrType.I32))
        ), new Ret(IrType.VOID, null));
        @SuppressWarnings("unchecked")
        Set<String> nonEscaping = (Set<String>) m.invoke(null, List.of(entry));
        assertFalse(nonEscaping.contains("%a"));
    }

    // --- 11. HotSpotMetaspace readUnsigned5FromBytes & klassCandidates ---

    @Test
    void readUnsigned5FromBytesHandlesZeroAndZeroContinuation() throws Exception {
        Method m = HotSpotMetaspace.class.getDeclaredMethod("readUnsigned5FromBytes", byte[].class, int[].class, int.class);
        m.setAccessible(true);
        int[] pos = {0};
        int zero = (int) m.invoke(null, new byte[]{0}, pos, 1);
        assertEquals(0, zero);
        assertEquals(1, pos[0]);

        pos[0] = 0;
        byte[] badCont = {(byte) 192, 0};
        int val = (int) m.invoke(null, badCont, pos, 2);
        assertEquals(191, val);
        assertEquals(1, pos[0]);
    }

    // --- 12. ProfitabilityModel HardwareProfile.of validation ---

    @Test
    void hardwareProfileOfRejectsNonPositiveValues() {
        assertThrows(IllegalArgumentException.class,
                () -> HardwareProfile.of("x86_64", 0, 2, 2, 32768, 64.0, 262144, 32.0, 8388608, 16.0, 8.0));
        assertThrows(IllegalArgumentException.class,
                () -> HardwareProfile.of("x86_64", 16, 2, 2, 32768, 0.0, 262144, 32.0, 8388608, 16.0, 8.0));
        assertThrows(IllegalArgumentException.class,
                () -> HardwareProfile.of("x86_64", 16, 2, 2, 0, 64.0, 262144, 32.0, 8388608, 16.0, 8.0));
        assertThrows(IllegalArgumentException.class,
                () -> HardwareProfile.of("x86_64", 16, 2, 2, 32768, Double.NaN, 262144, 32.0, 8388608, 16.0, 8.0));
    }

    // --- 13. ContendedPass skips records ---

    @Test
    void contendedPassSkipsRecordClassesWhenUnlockedCheckFallsBack() throws Exception {
        String res = "/" + ContendedSampleRecord.class.getName().replace('.', '/') + ".class";
        byte[] bytes;
        try (InputStream in = ContendedSampleRecord.class.getResourceAsStream(res)) {
            assertNotNull(in);
            bytes = in.readAllBytes();
        }
        // If RestrictContended is locked, transform must return empty instead of adding instance padding fields to a record.
        if (!HotSpotMetaspace.isContendedUnlocked()) {
            assertTrue(ContendedPass.transform(bytes).isEmpty());
        }
    }

    // --- 14. AdaptiveDispatch ignores len<=0 and exceptions ---

    @Test
    void adaptiveDispatchIgnoresZeroLengthAndExceptions() throws Throwable {
        AdaptiveDispatch.resetCacheForTest();
        MethodHandle throwing = MethodHandles.throwException(int.class, IllegalStateException.class)
                .bindTo(new IllegalStateException("boom"));
        MethodHandle target = MethodHandles.dropArguments(throwing, 0, int.class);
        MethodType type = MethodType.methodType(int.class, int.class);
        MethodHandle site = AdaptiveDispatch.createAdaptiveHandle("throwing-test", type, target, target, 0, 16);
        for (int i = 0; i < 60; i++) {
            assertThrows(IllegalStateException.class, () -> { int ignored = (int) site.invokeExact(0); });
            assertThrows(IllegalStateException.class, () -> { int ignored = (int) site.invokeExact(32); });
        }
        assertFalse(AdaptiveDispatch.isSettled("throwing-test"),
                "Throwing calls must not record probe samples or settle policy");
    }

    // --- 15. BytecodePatcher skips non-static methods ---

    @Test
    void bytecodePatcherRejectsNonStaticMethods() throws Exception {
        Method nonStatic = AuditFixes3RegressionTest.class.getDeclaredMethod("instanceMethodForPatcher", int.class);
        assertFalse(BytecodePatcher.hasApplicablePass(nonStatic));
    }
}
