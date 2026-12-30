package intrinsic.llvm;

import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.FloatConst;
import intrinsic.llvm.LlvmIr.Gep;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.pass.BasicAA;
import intrinsic.llvm.pass.BasicAA.AliasResult;
import intrinsic.llvm.pass.LicmAndUnswitchPass;
import intrinsic.llvm.pass.Mem2RegPass;
import intrinsic.llvm.pass.SccpPass;
import intrinsic.llvm.pass.VectorScalarizerPass;
import intrinsic.vector.VectorKernelGenerator;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CompilerDifferentialFuzzTest {
    private static final long SEED = 0xC0DE2026L;
    private static final int[] BOUNDARY_N = {0, 1, 2, 3, 7, 8, 9, 15, 16, 17, 63, 64, 65, 257};
    private static final int[] GEMM_DIMS = {0, 1, 3, 7, 8, 9, 17, 33};
    private static final int GUARD_BYTES = 32;
    private static final byte GUARD_BYTE = (byte) 0xA5;

    private static MemorySegment allocGuarded(Arena arena, long dataBytes) {
        long total = dataBytes + GUARD_BYTES * 2L;
        MemorySegment seg = arena.allocate(total, 8);
        seg.fill(GUARD_BYTE);
        return seg;
    }

    private static void assertGuardsIntact(MemorySegment seg, long dataBytes, String ctx) {
        for (int i = 0; i < GUARD_BYTES; i++) {
            assertEquals(GUARD_BYTE, seg.get(ValueLayout.JAVA_BYTE, i), "Head guard corrupted: " + ctx + " @ " + i);
            assertEquals(GUARD_BYTE, seg.get(ValueLayout.JAVA_BYTE, GUARD_BYTES + dataBytes + i),
                    "Tail guard corrupted: " + ctx + " @ " + i);
        }
    }

    private static float evalF32Op(String op, float a, float b) {
        return switch (op) {
            case "fadd" -> a + b;
            case "fsub" -> a - b;
            case "fmul" -> a * b;
            case "fdiv" -> a / b;
            default -> throw new IllegalArgumentException(op);
        };
    }

    private static double evalF64Op(String op, double a, double b) {
        return switch (op) {
            case "fadd" -> a + b;
            case "fsub" -> a - b;
            case "fmul" -> a * b;
            case "fdiv" -> a / b;
            default -> throw new IllegalArgumentException(op);
        };
    }

    private static int evalI32Op(String op, int a, int b) {
        return switch (op) {
            case "add" -> a + b;
            case "sub" -> a - b;
            case "mul" -> a * b;
            case "and" -> a & b;
            case "or" -> a | b;
            case "xor" -> a ^ b;
            default -> throw new IllegalArgumentException(op);
        };
    }

    private static long evalI64Op(String op, long a, long b) {
        return switch (op) {
            case "add" -> a + b;
            case "sub" -> a - b;
            case "mul" -> a * b;
            case "and" -> a & b;
            case "or" -> a | b;
            case "xor" -> a ^ b;
            default -> throw new IllegalArgumentException(op);
        };
    }

    private static boolean evalFCmpF32(String pred, float a, float b) {
        boolean ord = !Float.isNaN(a) && !Float.isNaN(b);
        return switch (pred) {
            case "oeq" -> ord && a == b;
            case "one" -> ord && a != b;
            case "ogt" -> ord && a > b;
            case "oge" -> ord && a >= b;
            case "olt" -> ord && a < b;
            case "ole" -> ord && a <= b;
            case "ueq" -> !ord || a == b;
            case "une" -> !ord || a != b;
            case "ugt" -> !ord || a > b;
            case "uge" -> !ord || a >= b;
            case "ult" -> !ord || a < b;
            case "ule" -> !ord || a <= b;
            default -> throw new IllegalArgumentException(pred);
        };
    }

    private static boolean evalICmpI32(String pred, int a, int b) {
        return switch (pred) {
            case "eq" -> a == b;
            case "ne" -> a != b;
            case "sgt" -> a > b;
            case "sge" -> a >= b;
            case "slt" -> a < b;
            case "sle" -> a <= b;
            case "ugt" -> Integer.compareUnsigned(a, b) > 0;
            case "uge" -> Integer.compareUnsigned(a, b) >= 0;
            case "ult" -> Integer.compareUnsigned(a, b) < 0;
            case "ule" -> Integer.compareUnsigned(a, b) <= 0;
            default -> throw new IllegalArgumentException(pred);
        };
    }

    private static void assertFloatClose(float expected, float actual, String ctx) {
        if (Float.isNaN(expected)) {
            assertTrue(Float.isNaN(actual), ctx + " expected NaN, got " + actual);
            return;
        }
        if (Float.isInfinite(expected)) {
            assertEquals(expected, actual, ctx);
            return;
        }
        float tol = Math.max(1e-4f, Math.abs(expected) * 1e-4f);
        assertEquals(expected, actual, tol, ctx);
    }

    private static void assertDoubleClose(double expected, double actual, String ctx) {
        if (Double.isNaN(expected)) {
            assertTrue(Double.isNaN(actual), ctx + " expected NaN, got " + actual);
            return;
        }
        if (Double.isInfinite(expected)) {
            assertEquals(expected, actual, ctx);
            return;
        }
        double tol = Math.max(1e-9, Math.abs(expected) * 1e-9);
        assertEquals(expected, actual, tol, ctx);
    }

    @Test
    void auditRegressionChecks() {
        // BasicAA signed-long subtraction overflow regression
        IrParam pA = new IrParam(IrType.PTR, "%a", true);
        Var aVar = new Var("%a", IrType.PTR);
        Gep gLow = new Gep("%g1", 1, aVar, new IntConst(Long.MIN_VALUE + 2L, IrType.I64));
        Gep gHigh = new Gep("%g2", 1, aVar, new IntConst(16L, IrType.I64));
        IrBlock blk = new IrBlock("entry", List.of(), List.of(gLow, gHigh), new Ret(IrType.VOID, null));
        BasicAA aa = new BasicAA(List.of(blk), List.of(pA), Map.of());
        assertEquals(AliasResult.NO_ALIAS, aa.alias(new Var("%g1", IrType.PTR), 4, new Var("%g2", IrType.PTR), 4));

        // BasicAA variable index vs zero offset must be MAY_ALIAS
        Gep gVar = new Gep("%gv", 4, aVar, new Var("%idx", IrType.I64));
        IrBlock blkVar = new IrBlock("entry", List.of(), List.of(gVar), new Ret(IrType.VOID, null));
        BasicAA aaVar = new BasicAA(List.of(blkVar), List.of(pA, new IrParam(IrType.I64, "%idx")), Map.of());
        assertEquals(AliasResult.MAY_ALIAS, aaVar.alias(new Var("%gv", IrType.PTR), 4, aVar, 4));

        // VectorKernelGenerator.overlaps with zero/negative lengths and high addresses
        assertFalse(VectorKernelGenerator.overlaps(1000L, 1004L, 0L));
        assertFalse(VectorKernelGenerator.overlaps(1000L, 1004L, -16L));
        assertFalse(VectorKernelGenerator.overlaps(Long.MAX_VALUE - 4L, 8L, 0L, 8L));
        assertTrue(VectorKernelGenerator.overlaps(Long.MAX_VALUE - 4L, 8L, Long.MAX_VALUE, 8L));
        assertFalse(VectorKernelGenerator.overlaps(-16L, 8L, -4L, 8L));
        assertTrue(VectorKernelGenerator.overlaps(-16L, 16L, -4L, 8L));
        // In-place equality allowed by 3-arg helper, rejected as overlap by 4-arg helper
        assertFalse(VectorKernelGenerator.overlaps(0x8000_0000_0000_0000L, 0x8000_0000_0000_0000L, 64L));
        assertTrue(VectorKernelGenerator.overlaps(0x8000_0000_0000_0000L, 64L, 0x8000_0000_0000_0000L, 64L));
        assertFalse(VectorKernelGenerator.overlaps(0x7FFF_FFFF_FFFF_FFF0L, 16L, 0x8000_0000_0000_0000L, 16L));
        assertTrue(VectorKernelGenerator.overlaps(0x7FFF_FFFF_FFFF_FFF8L, 16L, 0x8000_0000_0000_0000L, 16L));

        // VectorScalarizerPass fadd +0.0 start must NOT be dropped without nsz
        VectorScalarizerPass.FunctionState state = new VectorScalarizerPass.FunctionState();
        List<IrInst> outInsts = new ArrayList<>();
        IrOperand[] negZeros = {new FloatConst(-0.0, IrType.F32), new FloatConst(-0.0, IrType.F32)};
        VectorScalarizerPass.scalarizeReductionCall("%r", IrType.F32, "llvm.vector.reduce.fadd.v2f32",
                negZeros, new FloatConst(0.0, IrType.F32), 0, state, outInsts);
        assertEquals(2, outInsts.size(), "Expected +0.0 start accumulator to be preserved for IEEE-754 fadd without nsz");

        // VectorScalarizerPass shuffle poison/-1 mask must produce typed zero safely
        VectorScalarizerPass.FunctionState sState = new VectorScalarizerPass.FunctionState();
        IrOperand[] v1 = {new IntConst(10, IrType.I32), new IntConst(20, IrType.I32)};
        IrOperand[] v2 = {new IntConst(30, IrType.I32), new IntConst(40, IrType.I32)};
        VectorScalarizerPass.scalarizeShuffleVector("%shuf", new VectorScalarizerPass.VecType(2, IrType.I32),
                v1, v2, new int[]{-1, 3, 99, 0}, sState);
        IrOperand[] shufLanes = sState.lookupVecLanes("%shuf");
        assertNotNull(shufLanes);
        assertEquals(new IntConst(0L, IrType.I32), shufLanes[0]);
        assertEquals(new IntConst(40L, IrType.I32), shufLanes[1]);
        assertEquals(new IntConst(0L, IrType.I32), shufLanes[2]);
        assertEquals(new IntConst(10L, IrType.I32), shufLanes[3]);

        // Mem2RegPass SROA must reject negative constant GEP offsets instead of leaving dangling refs
        String negGepIr = """
                define i32 @neg_gep_sroa(i32 %x) {
                entry:
                  %a = alloca [2 x i32], align 4
                  %p0 = getelementptr inbounds i32, ptr %a, i64 0
                  store i32 %x, ptr %p0, align 4
                  %pneg = getelementptr inbounds i32, ptr %a, i64 -1
                  %v = load i32, ptr %pneg, align 4
                  ret i32 %v
                }
                """;
        IrFunction negFn = LlvmIrParser.parse(negGepIr).functions().get(0);
        List<IrBlock> afterMem2Reg = Mem2RegPass.promoteMemoryToRegister(negFn.blocks(), new HashMap<>());
        assertTrue(afterMem2Reg.get(0).instructions().stream().anyMatch(i -> i instanceof LlvmIr.Alloca),
                "Negative-offset GEP must disqualify alloca from SROA");

        // LicmAndUnswitchPass must NOT speculate sdiv out of an unrotated header-tested loop body
        String unrotatedDivIr = """
                define i32 @unrotated_div(i32 %a, i32 %b, i32 %n) {
                entry:
                  br label %hdr

                hdr:
                  %i = phi i32 [ 0, %entry ], [ %inc, %body ]
                  %acc = phi i32 [ 0, %entry ], [ %sum, %body ]
                  %cond = icmp slt i32 %i, %n
                  br i1 %cond, label %body, label %exit

                body:
                  %q = sdiv i32 %a, %b
                  %sum = add i32 %acc, %q
                  %inc = add nsw i32 %i, 1
                  br label %hdr

                exit:
                  ret i32 %acc
                }
                """;
        IrFunction divFn = LlvmIrParser.parse(unrotatedDivIr).functions().get(0);
        List<IrBlock> afterLicm = LicmAndUnswitchPass.hoistLoopInvariants(divFn.blocks(), divFn.params(), new HashMap<>());
        IrBlock bodyAfter = afterLicm.stream().filter(b -> b.label().equals("body")).findFirst().orElseThrow();
        assertTrue(bodyAfter.instructions().stream().anyMatch(i -> i instanceof BinOp b && "sdiv".equals(b.op())),
                "Trapping sdiv must not be hoisted above zero-trip loop header check");

        // SccpPass CondBr with identical targets collapses to Br and phi collapse leaves no dangling var
        IrBlock bEntry = new IrBlock("entry", List.of(), List.of(),
                new CondBr(new Var("%c", IrType.I1), "merge", "merge"));
        IrBlock bMerge = new IrBlock("merge",
                List.of(new IrPhi("%p", IrType.I32, List.of(
                        new IrIncoming(new Var("%x", IrType.I32), "entry")))),
                List.of(new BinOp("%r", "add", IrType.I32, new Var("%p", IrType.I32), new IntConst(1L, IrType.I32))),
                new Ret(IrType.I32, new Var("%r", IrType.I32)));
        List<IrBlock> afterSccp = SccpPass.run(List.of(bEntry, bMerge),
                List.of(new IrParam(IrType.I1, "%c"), new IrParam(IrType.I32, "%x")),
                new HashMap<>());
        assertTrue(afterSccp.get(0).terminator() instanceof Br br && br.target().equals("merge"));
        assertTrue(afterSccp.get(1).phis().isEmpty());
    }

    @Test
    void fuzz40GetvExpressionTrees() throws Throwable {
        SplittableRandom rng = new SplittableRandom(SEED ^ 1L);
        String[] fpOps = {"fadd", "fsub", "fmul"};
        String[] intOps = {"add", "sub", "mul", "and", "or", "xor"};
        for (int k = 0; k < 40; k++) {
            int kind = k % 4;
            if (kind == 0) {
                String op1 = fpOps[rng.nextInt(fpOps.length)];
                String op2 = fpOps[rng.nextInt(fpOps.length)];
                float s = (rng.nextInt(15) - 7) * 0.5f;
                String ir = String.format("""
                        define void @fuzz_getv_f32_%d(ptr noalias %%a, ptr noalias %%b, ptr noalias %%out, float %%s, i32 %%n) {
                        entry:
                          %%has = icmp sgt i32 %%n, 0
                          br i1 %%has, label %%loop, label %%exit
                        loop:
                          %%i = phi i32 [ 0, %%entry ], [ %%inc, %%loop ]
                          %%idx = sext i32 %%i to i64
                          %%pa = getelementptr inbounds float, ptr %%a, i64 %%idx
                          %%pb = getelementptr inbounds float, ptr %%b, i64 %%idx
                          %%va = load float, ptr %%pa, align 4
                          %%vb = load float, ptr %%pb, align 4
                          %%t1 = %s float %%va, %%vb
                          %%t2 = %s float %%t1, %%s
                          %%po = getelementptr inbounds float, ptr %%out, i64 %%idx
                          store float %%t2, ptr %%po, align 4
                          %%inc = add nsw i32 %%i, 1
                          %%cmp = icmp slt i32 %%inc, %%n
                          br i1 %%cmp, label %%loop, label %%exit
                        exit:
                          ret void
                        }
                        """, k, op1, op2);
                MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fuzz_getv_f32_" + k);
                for (int n : BOUNDARY_N) {
                    long bytes = n * 4L;
                    try (Arena arena = Arena.ofConfined()) {
                        MemorySegment ga = allocGuarded(arena, bytes);
                        MemorySegment gb = allocGuarded(arena, bytes);
                        MemorySegment go = allocGuarded(arena, bytes);
                        float[] aArr = new float[n];
                        float[] bArr = new float[n];
                        for (int i = 0; i < n; i++) {
                            aArr[i] = (rng.nextInt(41) - 20) * 0.25f;
                            bArr[i] = (rng.nextInt(41) - 20) * 0.25f;
                            ga.set(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L, aArr[i]);
                            gb.set(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L, bArr[i]);
                        }
                        mh.invokeExact(ga.address() + GUARD_BYTES, gb.address() + GUARD_BYTES, go.address() + GUARD_BYTES, s, n);
                        assertGuardsIntact(go, bytes, "fuzz_getv_f32_" + k + " n=" + n);
                        for (int i = 0; i < n; i++) {
                            float exp = evalF32Op(op2, evalF32Op(op1, aArr[i], bArr[i]), s);
                            float act = go.get(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L);
                            assertFloatClose(exp, act, "fuzz_getv_f32_" + k + " i=" + i + " n=" + n);
                        }
                    }
                }
            } else if (kind == 1) {
                String op1 = fpOps[rng.nextInt(fpOps.length)];
                String op2 = fpOps[rng.nextInt(fpOps.length)];
                double s = (rng.nextInt(15) - 7) * 0.5;
                String ir = String.format("""
                        define void @fuzz_getv_f64_%d(ptr noalias %%a, ptr noalias %%b, ptr noalias %%out, double %%s, i32 %%n) {
                        entry:
                          %%has = icmp sgt i32 %%n, 0
                          br i1 %%has, label %%loop, label %%exit
                        loop:
                          %%i = phi i32 [ 0, %%entry ], [ %%inc, %%loop ]
                          %%idx = sext i32 %%i to i64
                          %%pa = getelementptr inbounds double, ptr %%a, i64 %%idx
                          %%pb = getelementptr inbounds double, ptr %%b, i64 %%idx
                          %%va = load double, ptr %%pa, align 8
                          %%vb = load double, ptr %%pb, align 8
                          %%t1 = %s double %%va, %%vb
                          %%t2 = %s double %%t1, %%s
                          %%po = getelementptr inbounds double, ptr %%out, i64 %%idx
                          store double %%t2, ptr %%po, align 8
                          %%inc = add nsw i32 %%i, 1
                          %%cmp = icmp slt i32 %%inc, %%n
                          br i1 %%cmp, label %%loop, label %%exit
                        exit:
                          ret void
                        }
                        """, k, op1, op2);
                MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fuzz_getv_f64_" + k);
                for (int n : BOUNDARY_N) {
                    long bytes = n * 8L;
                    try (Arena arena = Arena.ofConfined()) {
                        MemorySegment ga = allocGuarded(arena, bytes);
                        MemorySegment gb = allocGuarded(arena, bytes);
                        MemorySegment go = allocGuarded(arena, bytes);
                        double[] aArr = new double[n];
                        double[] bArr = new double[n];
                        for (int i = 0; i < n; i++) {
                            aArr[i] = (rng.nextInt(41) - 20) * 0.25;
                            bArr[i] = (rng.nextInt(41) - 20) * 0.25;
                            ga.set(ValueLayout.JAVA_DOUBLE_UNALIGNED, GUARD_BYTES + i * 8L, aArr[i]);
                            gb.set(ValueLayout.JAVA_DOUBLE_UNALIGNED, GUARD_BYTES + i * 8L, bArr[i]);
                        }
                        mh.invokeExact(ga.address() + GUARD_BYTES, gb.address() + GUARD_BYTES, go.address() + GUARD_BYTES, s, n);
                        assertGuardsIntact(go, bytes, "fuzz_getv_f64_" + k + " n=" + n);
                        for (int i = 0; i < n; i++) {
                            double exp = evalF64Op(op2, evalF64Op(op1, aArr[i], bArr[i]), s);
                            double act = go.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, GUARD_BYTES + i * 8L);
                            assertDoubleClose(exp, act, "fuzz_getv_f64_" + k + " i=" + i + " n=" + n);
                        }
                    }
                }
            } else if (kind == 2) {
                String op1 = intOps[rng.nextInt(intOps.length)];
                String op2 = intOps[rng.nextInt(intOps.length)];
                int s = rng.nextInt();
                String ir = String.format("""
                        define void @fuzz_getv_i32_%d(ptr noalias %%a, ptr noalias %%b, ptr noalias %%out, i32 %%s, i32 %%n) {
                        entry:
                          %%has = icmp sgt i32 %%n, 0
                          br i1 %%has, label %%loop, label %%exit
                        loop:
                          %%i = phi i32 [ 0, %%entry ], [ %%inc, %%loop ]
                          %%idx = sext i32 %%i to i64
                          %%pa = getelementptr inbounds i32, ptr %%a, i64 %%idx
                          %%pb = getelementptr inbounds i32, ptr %%b, i64 %%idx
                          %%va = load i32, ptr %%pa, align 4
                          %%vb = load i32, ptr %%pb, align 4
                          %%t1 = %s i32 %%va, %%vb
                          %%t2 = %s i32 %%t1, %%s
                          %%po = getelementptr inbounds i32, ptr %%out, i64 %%idx
                          store i32 %%t2, ptr %%po, align 4
                          %%inc = add nsw i32 %%i, 1
                          %%cmp = icmp slt i32 %%inc, %%n
                          br i1 %%cmp, label %%loop, label %%exit
                        exit:
                          ret void
                        }
                        """, k, op1, op2);
                MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fuzz_getv_i32_" + k);
                for (int n : BOUNDARY_N) {
                    long bytes = n * 4L;
                    try (Arena arena = Arena.ofConfined()) {
                        MemorySegment ga = allocGuarded(arena, bytes);
                        MemorySegment gb = allocGuarded(arena, bytes);
                        MemorySegment go = allocGuarded(arena, bytes);
                        int[] aArr = new int[n];
                        int[] bArr = new int[n];
                        for (int i = 0; i < n; i++) {
                            aArr[i] = rng.nextInt();
                            bArr[i] = rng.nextInt();
                            ga.set(ValueLayout.JAVA_INT_UNALIGNED, GUARD_BYTES + i * 4L, aArr[i]);
                            gb.set(ValueLayout.JAVA_INT_UNALIGNED, GUARD_BYTES + i * 4L, bArr[i]);
                        }
                        mh.invokeExact(ga.address() + GUARD_BYTES, gb.address() + GUARD_BYTES, go.address() + GUARD_BYTES, s, n);
                        assertGuardsIntact(go, bytes, "fuzz_getv_i32_" + k + " n=" + n);
                        for (int i = 0; i < n; i++) {
                            int exp = evalI32Op(op2, evalI32Op(op1, aArr[i], bArr[i]), s);
                            int act = go.get(ValueLayout.JAVA_INT_UNALIGNED, GUARD_BYTES + i * 4L);
                            assertEquals(exp, act, "fuzz_getv_i32_" + k + " i=" + i + " n=" + n);
                        }
                    }
                }
            } else {
                String op1 = intOps[rng.nextInt(intOps.length)];
                String op2 = intOps[rng.nextInt(intOps.length)];
                long s = rng.nextLong();
                String ir = String.format("""
                        define void @fuzz_getv_i64_%d(ptr noalias %%a, ptr noalias %%b, ptr noalias %%out, i64 %%s, i32 %%n) {
                        entry:
                          %%has = icmp sgt i32 %%n, 0
                          br i1 %%has, label %%loop, label %%exit
                        loop:
                          %%i = phi i32 [ 0, %%entry ], [ %%inc, %%loop ]
                          %%idx = sext i32 %%i to i64
                          %%pa = getelementptr inbounds i64, ptr %%a, i64 %%idx
                          %%pb = getelementptr inbounds i64, ptr %%b, i64 %%idx
                          %%va = load i64, ptr %%pa, align 8
                          %%vb = load i64, ptr %%pb, align 8
                          %%t1 = %s i64 %%va, %%vb
                          %%t2 = %s i64 %%t1, %%s
                          %%po = getelementptr inbounds i64, ptr %%out, i64 %%idx
                          store i64 %%t2, ptr %%po, align 8
                          %%inc = add nsw i32 %%i, 1
                          %%cmp = icmp slt i32 %%inc, %%n
                          br i1 %%cmp, label %%loop, label %%exit
                        exit:
                          ret void
                        }
                        """, k, op1, op2);
                MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fuzz_getv_i64_" + k);
                for (int n : BOUNDARY_N) {
                    long bytes = n * 8L;
                    try (Arena arena = Arena.ofConfined()) {
                        MemorySegment ga = allocGuarded(arena, bytes);
                        MemorySegment gb = allocGuarded(arena, bytes);
                        MemorySegment go = allocGuarded(arena, bytes);
                        long[] aArr = new long[n];
                        long[] bArr = new long[n];
                        for (int i = 0; i < n; i++) {
                            aArr[i] = rng.nextLong();
                            bArr[i] = rng.nextLong();
                            ga.set(ValueLayout.JAVA_LONG_UNALIGNED, GUARD_BYTES + i * 8L, aArr[i]);
                            gb.set(ValueLayout.JAVA_LONG_UNALIGNED, GUARD_BYTES + i * 8L, bArr[i]);
                        }
                        mh.invokeExact(ga.address() + GUARD_BYTES, gb.address() + GUARD_BYTES, go.address() + GUARD_BYTES, s, n);
                        assertGuardsIntact(go, bytes, "fuzz_getv_i64_" + k + " n=" + n);
                        for (int i = 0; i < n; i++) {
                            long exp = evalI64Op(op2, evalI64Op(op1, aArr[i], bArr[i]), s);
                            long act = go.get(ValueLayout.JAVA_LONG_UNALIGNED, GUARD_BYTES + i * 8L);
                            assertEquals(exp, act, "fuzz_getv_i64_" + k + " i=" + i + " n=" + n);
                        }
                    }
                }
            }
        }
    }

    @Test
    void fuzz36PredicatedDiamondsWithNaNAndExtremeInts() throws Throwable {
        SplittableRandom rng = new SplittableRandom(SEED ^ 2L);
        String[] fPreds = {"oeq", "one", "ogt", "oge", "olt", "ole", "ueq", "une", "ugt", "uge", "ult", "ule"};
        String[] iPreds = {"eq", "ne", "sgt", "sge", "slt", "sle", "ugt", "uge", "ult", "ule"};
        float[] edgeFloats = {
                Float.NaN, -0.0f, +0.0f, 1.0f, -1.0f, 2.5f,
                Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY
        };
        int[] edgeInts = {
                0, 1, -1, Integer.MIN_VALUE, Integer.MAX_VALUE,
                0x80000000, 0x7FFFFFFF, 0x00000001, 0xFFFFFFFF
        };

        for (int k = 0; k < 36; k++) {
            if (k < 24) {
                String pred = fPreds[k % fPreds.length];
                boolean useDiamond = (k / fPreds.length) == 1;
                String ir;
                if (useDiamond) {
                    ir = String.format("""
                            define void @fuzz_fpred_%d(ptr noalias %%a, ptr noalias %%b, ptr noalias %%out, i32 %%n) {
                            entry:
                              %%has = icmp sgt i32 %%n, 0
                              br i1 %%has, label %%loop, label %%exit
                            loop:
                              %%i = phi i32 [ 0, %%entry ], [ %%inc, %%merge ]
                              %%idx = sext i32 %%i to i64
                              %%pa = getelementptr inbounds float, ptr %%a, i64 %%idx
                              %%pb = getelementptr inbounds float, ptr %%b, i64 %%idx
                              %%va = load float, ptr %%pa, align 4
                              %%vb = load float, ptr %%pb, align 4
                              %%c = fcmp %s float %%va, %%vb
                              br i1 %%c, label %%t, label %%f
                            t:
                              %%tv = fadd float %%va, 1.0
                              br label %%merge
                            f:
                              %%fv = fsub float %%vb, 1.0
                              br label %%merge
                            merge:
                              %%r = phi float [ %%tv, %%t ], [ %%fv, %%f ]
                              %%po = getelementptr inbounds float, ptr %%out, i64 %%idx
                              store float %%r, ptr %%po, align 4
                              %%inc = add nsw i32 %%i, 1
                              %%cmp = icmp slt i32 %%inc, %%n
                              br i1 %%cmp, label %%loop, label %%exit
                            exit:
                              ret void
                            }
                            """, k, pred);
                } else {
                    ir = String.format("""
                            define void @fuzz_fpred_%d(ptr noalias %%a, ptr noalias %%b, ptr noalias %%out, i32 %%n) {
                            entry:
                              %%has = icmp sgt i32 %%n, 0
                              br i1 %%has, label %%loop, label %%exit
                            loop:
                              %%i = phi i32 [ 0, %%entry ], [ %%inc, %%loop ]
                              %%idx = sext i32 %%i to i64
                              %%pa = getelementptr inbounds float, ptr %%a, i64 %%idx
                              %%pb = getelementptr inbounds float, ptr %%b, i64 %%idx
                              %%va = load float, ptr %%pa, align 4
                              %%vb = load float, ptr %%pb, align 4
                              %%c = fcmp %s float %%va, %%vb
                              %%tv = fadd float %%va, 1.0
                              %%fv = fsub float %%vb, 1.0
                              %%r = select i1 %%c, float %%tv, float %%fv
                              %%po = getelementptr inbounds float, ptr %%out, i64 %%idx
                              store float %%r, ptr %%po, align 4
                              %%inc = add nsw i32 %%i, 1
                              %%cmp = icmp slt i32 %%inc, %%n
                              br i1 %%cmp, label %%loop, label %%exit
                            exit:
                              ret void
                            }
                            """, k, pred);
                }
                MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fuzz_fpred_" + k);
                for (int n : new int[]{0, 1, 7, 8, 9, 17, 65}) {
                    long bytes = n * 4L;
                    try (Arena arena = Arena.ofConfined()) {
                        MemorySegment ga = allocGuarded(arena, bytes);
                        MemorySegment gb = allocGuarded(arena, bytes);
                        MemorySegment go = allocGuarded(arena, bytes);
                        float[] aArr = new float[n];
                        float[] bArr = new float[n];
                        for (int i = 0; i < n; i++) {
                            aArr[i] = edgeFloats[rng.nextInt(edgeFloats.length)];
                            bArr[i] = edgeFloats[rng.nextInt(edgeFloats.length)];
                            ga.set(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L, aArr[i]);
                            gb.set(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L, bArr[i]);
                        }
                        mh.invokeExact(ga.address() + GUARD_BYTES, gb.address() + GUARD_BYTES, go.address() + GUARD_BYTES, n);
                        assertGuardsIntact(go, bytes, "fuzz_fpred_" + k + " pred=" + pred + " n=" + n);
                        for (int i = 0; i < n; i++) {
                            boolean cond = evalFCmpF32(pred, aArr[i], bArr[i]);
                            float exp = cond ? (aArr[i] + 1.0f) : (bArr[i] - 1.0f);
                            float act = go.get(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L);
                            assertFloatClose(exp, act, "fuzz_fpred_" + k + " pred=" + pred + " a=" + aArr[i] + " b=" + bArr[i]);
                        }
                    }
                }
            } else {
                String pred = iPreds[(k - 24) % iPreds.length];
                String ir = String.format("""
                        define void @fuzz_ipred_%d(ptr noalias %%a, ptr noalias %%b, ptr noalias %%out, i32 %%n) {
                        entry:
                          %%has = icmp sgt i32 %%n, 0
                          br i1 %%has, label %%loop, label %%exit
                        loop:
                          %%i = phi i32 [ 0, %%entry ], [ %%inc, %%loop ]
                          %%idx = sext i32 %%i to i64
                          %%pa = getelementptr inbounds i32, ptr %%a, i64 %%idx
                          %%pb = getelementptr inbounds i32, ptr %%b, i64 %%idx
                          %%va = load i32, ptr %%pa, align 4
                          %%vb = load i32, ptr %%pb, align 4
                          %%c = icmp %s i32 %%va, %%vb
                          %%r = select i1 %%c, i32 %%va, i32 %%vb
                          %%po = getelementptr inbounds i32, ptr %%out, i64 %%idx
                          store i32 %%r, ptr %%po, align 4
                          %%inc = add nsw i32 %%i, 1
                          %%cmp = icmp slt i32 %%inc, %%n
                          br i1 %%cmp, label %%loop, label %%exit
                        exit:
                          ret void
                        }
                        """, k, pred);
                MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fuzz_ipred_" + k);
                for (int n : new int[]{0, 1, 7, 8, 9, 17, 65}) {
                    long bytes = n * 4L;
                    try (Arena arena = Arena.ofConfined()) {
                        MemorySegment ga = allocGuarded(arena, bytes);
                        MemorySegment gb = allocGuarded(arena, bytes);
                        MemorySegment go = allocGuarded(arena, bytes);
                        int[] aArr = new int[n];
                        int[] bArr = new int[n];
                        for (int i = 0; i < n; i++) {
                            aArr[i] = edgeInts[rng.nextInt(edgeInts.length)];
                            bArr[i] = edgeInts[rng.nextInt(edgeInts.length)];
                            ga.set(ValueLayout.JAVA_INT_UNALIGNED, GUARD_BYTES + i * 4L, aArr[i]);
                            gb.set(ValueLayout.JAVA_INT_UNALIGNED, GUARD_BYTES + i * 4L, bArr[i]);
                        }
                        mh.invokeExact(ga.address() + GUARD_BYTES, gb.address() + GUARD_BYTES, go.address() + GUARD_BYTES, n);
                        assertGuardsIntact(go, bytes, "fuzz_ipred_" + k + " pred=" + pred + " n=" + n);
                        for (int i = 0; i < n; i++) {
                            int exp = evalICmpI32(pred, aArr[i], bArr[i]) ? aArr[i] : bArr[i];
                            int act = go.get(ValueLayout.JAVA_INT_UNALIGNED, GUARD_BYTES + i * 4L);
                            assertEquals(exp, act, "fuzz_ipred_" + k + " pred=" + pred + " a=" + aArr[i] + " b=" + bArr[i]);
                        }
                    }
                }
            }
        }
    }

    @Test
    void fuzz30O0AllocaSroaLicmAndUnswitchLoops() throws Throwable {
        SplittableRandom rng = new SplittableRandom(SEED ^ 3L);
        for (int k = 0; k < 30; k++) {
            int mode = k % 3;
            if (mode == 0) {
                float bias = (rng.nextInt(11) - 5) * 0.5f;
                String ir = String.format("""
                        define float @fuzz_o0_while_%d(ptr noalias %%a, i32 %%n) {
                        entry:
                          %%pair = alloca [2 x float], align 4
                          %%p0 = getelementptr inbounds float, ptr %%pair, i64 0
                          %%p1 = getelementptr inbounds float, ptr %%pair, i64 1
                          %%i.addr = alloca i32, align 4
                          store float 0.0, ptr %%p0, align 4
                          store float %s, ptr %%p1, align 4
                          store i32 0, ptr %%i.addr, align 4
                          br label %%while.cond
                        while.cond:
                          %%i0 = load i32, ptr %%i.addr, align 4
                          %%cmp = icmp slt i32 %%i0, %%n
                          br i1 %%cmp, label %%while.body, label %%while.end
                        while.body:
                          %%i1 = load i32, ptr %%i.addr, align 4
                          %%idx = sext i32 %%i1 to i64
                          %%gep = getelementptr inbounds float, ptr %%a, i64 %%idx
                          %%v = load float, ptr %%gep, align 4
                          %%s = load float, ptr %%p0, align 4
                          %%b = load float, ptr %%p1, align 4
                          %%ns = fadd fast float %%s, %%v
                          %%ns2 = fadd fast float %%ns, %%b
                          store float %%ns2, ptr %%p0, align 4
                          %%inc = add nsw i32 %%i1, 1
                          store i32 %%inc, ptr %%i.addr, align 4
                          br label %%while.cond
                        while.end:
                          %%res = load float, ptr %%p0, align 4
                          ret float %%res
                        }
                        """, k, Float.toString(bias));
                MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fuzz_o0_while_" + k);
                for (int n : new int[]{0, 1, 7, 8, 17, 65}) {
                    try (Arena arena = Arena.ofConfined()) {
                        MemorySegment ga = allocGuarded(arena, n * 4L);
                        float exp = 0.0f;
                        for (int i = 0; i < n; i++) {
                            float v = (rng.nextInt(19) - 9) * 0.25f;
                            ga.set(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L, v);
                            exp += v + bias;
                        }
                        float act = (float) mh.invokeExact(ga.address() + GUARD_BYTES, n);
                        assertFloatClose(exp, act, "fuzz_o0_while_" + k + " n=" + n);
                    }
                }
            } else if (mode == 1) {
                float norm = (rng.nextInt(8) + 1) * 0.5f;
                float gain = (rng.nextInt(9) - 4) * 0.5f;
                String ir = String.format("""
                        define void @fuzz_licm_%d(ptr noalias %%dst, ptr noalias %%src, ptr noalias %%gainPtr, float %%norm, i32 %%n) {
                        entry:
                          %%has = icmp sgt i32 %%n, 0
                          br i1 %%has, label %%loop, label %%exit
                        loop:
                          %%i = phi i32 [ 0, %%entry ], [ %%inc, %%loop ]
                          %%idx = sext i32 %%i to i64
                          %%inv = fdiv float 1.0, %%norm
                          %%g = load float, ptr %%gainPtr, align 4
                          %%scale = fmul float %%inv, %%g
                          %%sp = getelementptr inbounds float, ptr %%src, i64 %%idx
                          %%x = load float, ptr %%sp, align 4
                          %%y = fmul float %%x, %%scale
                          %%dp = getelementptr inbounds float, ptr %%dst, i64 %%idx
                          store float %%y, ptr %%dp, align 4
                          %%inc = add nsw i32 %%i, 1
                          %%cmp = icmp slt i32 %%inc, %%n
                          br i1 %%cmp, label %%loop, label %%exit
                        exit:
                          ret void
                        }
                        """, k);
                MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fuzz_licm_" + k);
                for (int n : new int[]{0, 1, 7, 8, 9, 65}) {
                    long bytes = n * 4L;
                    try (Arena arena = Arena.ofConfined()) {
                        MemorySegment gd = allocGuarded(arena, bytes);
                        MemorySegment gs = allocGuarded(arena, bytes);
                        MemorySegment gg = arena.allocate(ValueLayout.JAVA_FLOAT, 1);
                        gg.set(ValueLayout.JAVA_FLOAT, 0, gain);
                        float[] srcArr = new float[n];
                        for (int i = 0; i < n; i++) {
                            srcArr[i] = (rng.nextInt(31) - 15) * 0.25f;
                            gs.set(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L, srcArr[i]);
                        }
                        long gPtr = (n == 0) ? 0L : gg.address();
                        mh.invokeExact(gd.address() + GUARD_BYTES, gs.address() + GUARD_BYTES, gPtr, norm, n);
                        assertGuardsIntact(gd, bytes, "fuzz_licm_" + k + " n=" + n);
                        float scale = (1.0f / norm) * gain;
                        for (int i = 0; i < n; i++) {
                            assertFloatClose(srcArr[i] * scale,
                                    gd.get(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L),
                                    "fuzz_licm_" + k + " i=" + i + " n=" + n);
                        }
                    }
                }
            } else {
                float c0 = (rng.nextInt(9) - 4) * 0.5f;
                float c1 = (rng.nextInt(9) - 4) * 0.5f;
                String ir = String.format("""
                        define void @fuzz_unsw_%d(ptr noalias %%dst, ptr noalias %%src, float %%k, float %%bias, i1 %%flag, i32 %%n) {
                        entry:
                          %%has = icmp sgt i32 %%n, 0
                          br i1 %%has, label %%loop, label %%exit
                        loop:
                          %%i = phi i32 [ 0, %%entry ], [ %%inc, %%latch ]
                          %%idx = sext i32 %%i to i64
                          %%sp = getelementptr inbounds float, ptr %%src, i64 %%idx
                          %%x = load float, ptr %%sp, align 4
                          br i1 %%flag, label %%a, label %%b
                        a:
                          %%ta = fmul float %%x, %%k
                          %%ra = fadd float %%ta, %%bias
                          br label %%latch
                        b:
                          %%tb = fadd float %%x, %%k
                          %%rb = fmul float %%tb, %%bias
                          br label %%latch
                        latch:
                          %%val = phi float [ %%ra, %%a ], [ %%rb, %%b ]
                          %%dp = getelementptr inbounds float, ptr %%dst, i64 %%idx
                          store float %%val, ptr %%dp, align 4
                          %%inc = add nsw i32 %%i, 1
                          %%cmp = icmp slt i32 %%inc, %%n
                          br i1 %%cmp, label %%loop, label %%exit
                        exit:
                          ret void
                        }
                        """, k);
                MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fuzz_unsw_" + k);
                for (int flag = 0; flag <= 1; flag++) {
                    for (int n : new int[]{0, 1, 8, 17, 65}) {
                        long bytes = n * 4L;
                        try (Arena arena = Arena.ofConfined()) {
                            MemorySegment gd = allocGuarded(arena, bytes);
                            MemorySegment gs = allocGuarded(arena, bytes);
                            float[] srcArr = new float[n];
                            for (int i = 0; i < n; i++) {
                                srcArr[i] = (rng.nextInt(31) - 15) * 0.25f;
                                gs.set(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L, srcArr[i]);
                            }
                            mh.invokeExact(gd.address() + GUARD_BYTES, gs.address() + GUARD_BYTES, c0, c1, flag, n);
                            assertGuardsIntact(gd, bytes, "fuzz_unsw_" + k + " flag=" + flag + " n=" + n);
                            for (int i = 0; i < n; i++) {
                                float exp = (flag == 1) ? (srcArr[i] * c0 + c1) : ((srcArr[i] + c0) * c1);
                                assertFloatClose(exp,
                                        gd.get(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L),
                                        "fuzz_unsw_" + k + " flag=" + flag + " i=" + i);
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    void fuzz28VectorScalarizerAndSlpBlocksIncludingHazards() throws Throwable {
        SplittableRandom rng = new SplittableRandom(SEED ^ 4L);
        String[] fpOps = {"fadd", "fsub", "fmul"};
        String[] intOps = {"add", "sub", "mul", "xor"};
        for (int k = 0; k < 28; k++) {
            if (k < 10) {
                String op = fpOps[rng.nextInt(fpOps.length)];
                String ir = String.format("""
                        define void @fuzz_v4f32_%d(ptr noalias %%a, ptr noalias %%b, ptr noalias %%out) {
                        entry:
                          %%va = load <4 x float>, ptr %%a, align 4
                          %%vb = load <4 x float>, ptr %%b, align 4
                          %%vr = %s <4 x float> %%va, %%vb
                          store <4 x float> %%vr, ptr %%out, align 4
                          ret void
                        }
                        """, k, op);
                MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fuzz_v4f32_" + k);
                long bytes = 16L;
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment ga = allocGuarded(arena, bytes);
                    MemorySegment gb = allocGuarded(arena, bytes);
                    MemorySegment go = allocGuarded(arena, bytes);
                    float[] aArr = new float[4];
                    float[] bArr = new float[4];
                    for (int i = 0; i < 4; i++) {
                        aArr[i] = (rng.nextInt(41) - 20) * 0.25f;
                        bArr[i] = (rng.nextInt(41) - 20) * 0.25f;
                        ga.set(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L, aArr[i]);
                        gb.set(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L, bArr[i]);
                    }
                    mh.invokeExact(ga.address() + GUARD_BYTES, gb.address() + GUARD_BYTES, go.address() + GUARD_BYTES);
                    assertGuardsIntact(go, bytes, "fuzz_v4f32_" + k);
                    for (int i = 0; i < 4; i++) {
                        assertFloatClose(evalF32Op(op, aArr[i], bArr[i]),
                                go.get(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L),
                                "fuzz_v4f32_" + k + " lane=" + i);
                    }
                }
            } else if (k < 20) {
                String op = intOps[rng.nextInt(intOps.length)];
                String ir = String.format("""
                        define void @fuzz_v8i32_%d(ptr noalias %%a, ptr noalias %%b, ptr noalias %%out) {
                        entry:
                          %%va = load <8 x i32>, ptr %%a, align 4
                          %%vb = load <8 x i32>, ptr %%b, align 4
                          %%vr = %s <8 x i32> %%va, %%vb
                          store <8 x i32> %%vr, ptr %%out, align 4
                          ret void
                        }
                        """, k, op);
                MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fuzz_v8i32_" + k);
                long bytes = 32L;
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment ga = allocGuarded(arena, bytes);
                    MemorySegment gb = allocGuarded(arena, bytes);
                    MemorySegment go = allocGuarded(arena, bytes);
                    int[] aArr = new int[8];
                    int[] bArr = new int[8];
                    for (int i = 0; i < 8; i++) {
                        aArr[i] = rng.nextInt();
                        bArr[i] = rng.nextInt();
                        ga.set(ValueLayout.JAVA_INT_UNALIGNED, GUARD_BYTES + i * 4L, aArr[i]);
                        gb.set(ValueLayout.JAVA_INT_UNALIGNED, GUARD_BYTES + i * 4L, bArr[i]);
                    }
                    mh.invokeExact(ga.address() + GUARD_BYTES, gb.address() + GUARD_BYTES, go.address() + GUARD_BYTES);
                    assertGuardsIntact(go, bytes, "fuzz_v8i32_" + k);
                    for (int i = 0; i < 8; i++) {
                        assertEquals(evalI32Op(op, aArr[i], bArr[i]),
                                go.get(ValueLayout.JAVA_INT_UNALIGNED, GUARD_BYTES + i * 4L),
                                "fuzz_v8i32_" + k + " lane=" + i);
                    }
                }
            } else {
                // Sequential store-to-load hazard: out[i+1] reads out[i] just written
                float delta = (rng.nextInt(9) + 1) * 0.5f;
                String ir = String.format("""
                        define void @fuzz_slp_hazard_%d(ptr %%a, ptr %%out) {
                        entry:
                          %%a0 = load float, ptr %%a, align 4
                          %%s0 = fadd float %%a0, %s
                          store float %%s0, ptr %%out, align 4
                          %%o0 = load float, ptr %%out, align 4
                          %%s1 = fadd float %%o0, %s
                          %%p1 = getelementptr inbounds float, ptr %%out, i64 1
                          store float %%s1, ptr %%p1, align 4
                          %%o1 = load float, ptr %%p1, align 4
                          %%s2 = fadd float %%o1, %s
                          %%p2 = getelementptr inbounds float, ptr %%out, i64 2
                          store float %%s2, ptr %%p2, align 4
                          %%o2 = load float, ptr %%p2, align 4
                          %%s3 = fadd float %%o2, %s
                          %%p3 = getelementptr inbounds float, ptr %%out, i64 3
                          store float %%s3, ptr %%p3, align 4
                          ret void
                        }
                        """, k, delta, delta, delta, delta);
                MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fuzz_slp_hazard_" + k);
                long bytes = 16L;
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment ga = allocGuarded(arena, bytes);
                    MemorySegment go = allocGuarded(arena, bytes);
                    float init = (rng.nextInt(21) - 10) * 0.5f;
                    ga.set(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES, init);
                    mh.invokeExact(ga.address() + GUARD_BYTES, go.address() + GUARD_BYTES);
                    assertGuardsIntact(go, bytes, "fuzz_slp_hazard_" + k);
                    float cur = init;
                    for (int i = 0; i < 4; i++) {
                        cur += delta;
                        assertFloatClose(cur, go.get(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L),
                                "fuzz_slp_hazard_" + k + " lane=" + i);
                    }
                }
            }
        }
    }

    @Test
    void fuzz20StencilsAndOddDimensionGemms() throws Throwable {
        SplittableRandom rng = new SplittableRandom(SEED ^ 5L);
        for (int k = 0; k < 20; k++) {
            if (k < 10) {
                float w0 = (rng.nextInt(7) - 3) * 0.25f;
                float w1 = (rng.nextInt(7) - 3) * 0.25f;
                String ir = String.format("""
                        define void @fuzz_stencil_%d(ptr noalias %%in, ptr noalias %%out, i32 %%rows, i32 %%cols) {
                        entry:
                          %%rm1 = add nsw i32 %%rows, -1
                          %%cm1 = add nsw i32 %%cols, -1
                          %%hasY = icmp sgt i32 %%rm1, 1
                          br i1 %%hasY, label %%outer, label %%exit
                        outer:
                          %%y = phi i32 [ 1, %%entry ], [ %%y.next, %%outer.latch ]
                          %%hasX = icmp sgt i32 %%cm1, 1
                          br i1 %%hasX, label %%inner, label %%outer.latch
                        inner:
                          %%x = phi i32 [ 1, %%outer ], [ %%x.next, %%inner ]
                          %%yc = mul nsw i32 %%y, %%cols
                          %%cidx = add nsw i32 %%yc, %%x
                          %%cidx64 = sext i32 %%cidx to i64
                          %%lidx = add nsw i32 %%cidx, -1
                          %%lidx64 = sext i32 %%lidx to i64
                          %%ridx = add nsw i32 %%cidx, 1
                          %%ridx64 = sext i32 %%ridx to i64
                          %%pc = getelementptr inbounds float, ptr %%in, i64 %%cidx64
                          %%pl = getelementptr inbounds float, ptr %%in, i64 %%lidx64
                          %%pr = getelementptr inbounds float, ptr %%in, i64 %%ridx64
                          %%vc = load float, ptr %%pc, align 4
                          %%vl = load float, ptr %%pl, align 4
                          %%vr = load float, ptr %%pr, align 4
                          %%t0 = fmul float %%vc, %s
                          %%lr = fadd float %%vl, %%vr
                          %%t1 = fmul float %%lr, %s
                          %%sum = fadd float %%t0, %%t1
                          %%po = getelementptr inbounds float, ptr %%out, i64 %%cidx64
                          store float %%sum, ptr %%po, align 4
                          %%x.next = add nsw i32 %%x, 1
                          %%xcmp = icmp slt i32 %%x.next, %%cm1
                          br i1 %%xcmp, label %%inner, label %%outer.latch
                        outer.latch:
                          %%y.next = add nsw i32 %%y, 1
                          %%ycmp = icmp slt i32 %%y.next, %%rm1
                          br i1 %%ycmp, label %%outer, label %%exit
                        exit:
                          ret void
                        }
                        """, k, Float.toString(w0), Float.toString(w1));
                MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fuzz_stencil_" + k);
                int[] dims = {0, 1, 3, 7, 9, 17};
                for (int r : dims) {
                    for (int c : dims) {
                        long bytes = (long) r * c * 4L;
                        try (Arena arena = Arena.ofConfined()) {
                            MemorySegment gi = allocGuarded(arena, bytes);
                            MemorySegment go = allocGuarded(arena, bytes);
                            float[] inArr = new float[r * c];
                            for (int i = 0; i < inArr.length; i++) {
                                inArr[i] = (rng.nextInt(17) - 8) * 0.25f;
                                gi.set(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L, inArr[i]);
                            }
                            mh.invokeExact(gi.address() + GUARD_BYTES, go.address() + GUARD_BYTES, r, c);
                            assertGuardsIntact(go, bytes, "fuzz_stencil_" + k + " " + r + "x" + c);
                            for (int y = 1; y < r - 1; y++) {
                                for (int x = 1; x < c - 1; x++) {
                                    int idx = y * c + x;
                                    float exp = inArr[idx] * w0 + (inArr[idx - 1] + inArr[idx + 1]) * w1;
                                    assertFloatClose(exp,
                                            go.get(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + idx * 4L),
                                            "fuzz_stencil_" + k + " (" + y + "," + x + ")");
                                }
                            }
                        }
                    }
                }
            } else {
                String ir = String.format("""
                        define void @fuzz_gemm_%d(ptr noalias %%A, ptr noalias %%B, ptr noalias %%C, i32 %%M, i32 %%N, i32 %%K) {
                        entry:
                          %%hasM = icmp sgt i32 %%M, 0
                          br i1 %%hasM, label %%loop.i, label %%exit
                        loop.i:
                          %%i = phi i32 [ 0, %%entry ], [ %%i.next, %%latch.i ]
                          %%hasN = icmp sgt i32 %%N, 0
                          br i1 %%hasN, label %%loop.j, label %%latch.i
                        loop.j:
                          %%j = phi i32 [ 0, %%loop.i ], [ %%j.next, %%latch.j ]
                          %%hasK = icmp sgt i32 %%K, 0
                          br i1 %%hasK, label %%loop.k, label %%zero.c
                        zero.c:
                          br label %%store.c
                        loop.k:
                          %%kk = phi i32 [ 0, %%loop.j ], [ %%kk.next, %%loop.k ]
                          %%acc = phi float [ 0.0, %%loop.j ], [ %%acc.next, %%loop.k ]
                          %%ik = mul nsw i32 %%i, %%K
                          %%aidx = add nsw i32 %%ik, %%kk
                          %%aidx64 = sext i32 %%aidx to i64
                          %%pa = getelementptr inbounds float, ptr %%A, i64 %%aidx64
                          %%va = load float, ptr %%pa, align 4
                          %%kn = mul nsw i32 %%kk, %%N
                          %%bidx = add nsw i32 %%kn, %%j
                          %%bidx64 = sext i32 %%bidx to i64
                          %%pb = getelementptr inbounds float, ptr %%B, i64 %%bidx64
                          %%vb = load float, ptr %%pb, align 4
                          %%prod = fmul fast float %%va, %%vb
                          %%acc.next = fadd fast float %%acc, %%prod
                          %%kk.next = add nsw i32 %%kk, 1
                          %%kcmp = icmp slt i32 %%kk.next, %%K
                          br i1 %%kcmp, label %%loop.k, label %%store.c
                        store.c:
                          %%cval = phi float [ 0.0, %%zero.c ], [ %%acc.next, %%loop.k ]
                          %%in_idx = mul nsw i32 %%i, %%N
                          %%cidx = add nsw i32 %%in_idx, %%j
                          %%cidx64 = sext i32 %%cidx to i64
                          %%pc = getelementptr inbounds float, ptr %%C, i64 %%cidx64
                          store float %%cval, ptr %%pc, align 4
                          br label %%latch.j
                        latch.j:
                          %%j.next = add nsw i32 %%j, 1
                          %%jcmp = icmp slt i32 %%j.next, %%N
                          br i1 %%jcmp, label %%loop.j, label %%latch.i
                        latch.i:
                          %%i.next = add nsw i32 %%i, 1
                          %%icmp = icmp slt i32 %%i.next, %%M
                          br i1 %%icmp, label %%loop.i, label %%exit
                        exit:
                          ret void
                        }
                        """, k);
                MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fuzz_gemm_" + k);
                int m = GEMM_DIMS[rng.nextInt(GEMM_DIMS.length)];
                int n = GEMM_DIMS[rng.nextInt(GEMM_DIMS.length)];
                int kk = GEMM_DIMS[rng.nextInt(GEMM_DIMS.length)];
                long aBytes = (long) m * kk * 4L;
                long bBytes = (long) kk * n * 4L;
                long cBytes = (long) m * n * 4L;
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment ga = allocGuarded(arena, aBytes);
                    MemorySegment gb = allocGuarded(arena, bBytes);
                    MemorySegment gc = allocGuarded(arena, cBytes);
                    float[] aArr = new float[m * kk];
                    float[] bArr = new float[kk * n];
                    for (int i = 0; i < aArr.length; i++) {
                        aArr[i] = (rng.nextInt(13) - 6) * 0.25f;
                        ga.set(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L, aArr[i]);
                    }
                    for (int i = 0; i < bArr.length; i++) {
                        bArr[i] = (rng.nextInt(13) - 6) * 0.25f;
                        gb.set(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + i * 4L, bArr[i]);
                    }
                    mh.invokeExact(ga.address() + GUARD_BYTES, gb.address() + GUARD_BYTES, gc.address() + GUARD_BYTES, m, n, kk);
                    assertGuardsIntact(gc, cBytes, "fuzz_gemm_" + k + " " + m + "x" + n + "x" + kk);
                    for (int i = 0; i < m; i++) {
                        for (int j = 0; j < n; j++) {
                            float exp = 0.0f;
                            for (int p = 0; p < kk; p++) {
                                exp += aArr[i * kk + p] * bArr[p * n + j];
                            }
                            assertFloatClose(exp,
                                    gc.get(ValueLayout.JAVA_FLOAT_UNALIGNED, GUARD_BYTES + (i * n + j) * 4L),
                                    "fuzz_gemm_" + k + " (" + i + "," + j + ")");
                        }
                    }
                }
            }
        }
    }

    @Test
    void fuzz24AdceDeadLoopsSccpSwitchAndLoopRotate() throws Throwable {
        SplittableRandom rng = new SplittableRandom(SEED ^ 6L);
        for (int k = 0; k < 24; k++) {
            int mode = k % 3;
            if (mode == 0) {
                // Dead loop computing unused accumulator before returning live value
                int offset = rng.nextInt(100) - 50;
                int step = rng.nextInt(5) + 1;
                String ir = String.format("""
                        define i32 @fuzz_adce_dead_loop_%d(i32 %%x, i32 %%n) {
                        entry:
                          br label %%dead.hdr
                        dead.hdr:
                          %%i = phi i32 [ 0, %%entry ], [ %%inc, %%dead.body ]
                          %%acc = phi i32 [ 0, %%entry ], [ %%sum, %%dead.body ]
                          %%cond = icmp slt i32 %%i, %%n
                          br i1 %%cond, label %%dead.body, label %%exit
                        dead.body:
                          %%mul = mul i32 %%i, %d
                          %%sum = add i32 %%acc, %%mul
                          %%inc = add nsw i32 %%i, %d
                          br label %%dead.hdr
                        exit:
                          %%res = add i32 %%x, %d
                          ret i32 %%res
                        }
                        """, k, step + 2, step, offset);
                MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fuzz_adce_dead_loop_" + k);
                for (int n : new int[]{0, 1, 7, 32}) {
                    int x = rng.nextInt(1000) - 500;
                    int act = (int) mh.invokeExact(x, n);
                    assertEquals(x + offset, act, "fuzz_adce_dead_loop_" + k + " n=" + n);
                }
            } else if (mode == 1) {
                // Constant switch folded by SCCP into a single return path
                int sel = rng.nextInt(4);
                int c0 = rng.nextInt(100) - 50;
                int c1 = rng.nextInt(100) - 50;
                int c2 = rng.nextInt(100) - 50;
                int cd = rng.nextInt(100) - 50;
                String ir = String.format("""
                        define i32 @fuzz_sccp_switch_%d(i32 %%x) {
                        entry:
                          switch i32 %d, label %%def [
                            i32 0, label %%l0
                            i32 1, label %%l1
                            i32 2, label %%l2
                          ]
                        l0:
                          %%r0 = add i32 %%x, %d
                          br label %%merge
                        l1:
                          %%r1 = add i32 %%x, %d
                          br label %%merge
                        l2:
                          %%r2 = add i32 %%x, %d
                          br label %%merge
                        def:
                          %%rd = add i32 %%x, %d
                          br label %%merge
                        merge:
                          %%out = phi i32 [ %%r0, %%l0 ], [ %%r1, %%l1 ], [ %%r2, %%l2 ], [ %%rd, %%def ]
                          ret i32 %%out
                        }
                        """, k, sel, c0, c1, c2, cd);
                MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fuzz_sccp_switch_" + k);
                int addend = switch (sel) {
                    case 0 -> c0;
                    case 1 -> c1;
                    case 2 -> c2;
                    default -> cd;
                };
                for (int t = 0; t < 4; t++) {
                    int x = rng.nextInt(1000) - 500;
                    int act = (int) mh.invokeExact(x);
                    assertEquals(x + addend, act, "fuzz_sccp_switch_" + k + " sel=" + sel);
                }
            } else {
                // Countdown / offset loop exercising LoopRotatePass preheader insertion
                int startOffset = rng.nextInt(3) + 1;
                int scale = rng.nextInt(7) - 3;
                String ir = String.format("""
                        define i32 @fuzz_rotate_countdown_%d(ptr noalias %%a, i32 %%n) {
                        entry:
                          br label %%hdr
                        hdr:
                          %%i = phi i32 [ %%n, %%entry ], [ %%dec, %%body ]
                          %%acc = phi i32 [ %d, %%entry ], [ %%sum, %%body ]
                          %%cond = icmp sgt i32 %%i, 0
                          br i1 %%cond, label %%body, label %%exit
                        body:
                          %%dec = add nsw i32 %%i, -1
                          %%idx = sext i32 %%dec to i64
                          %%p = getelementptr inbounds i32, ptr %%a, i64 %%idx
                          %%v = load i32, ptr %%p, align 4
                          %%t = mul i32 %%v, %d
                          %%sum = add i32 %%acc, %%t
                          br label %%hdr
                        exit:
                          ret i32 %%acc
                        }
                        """, k, startOffset, scale);
                MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "fuzz_rotate_countdown_" + k);
                for (int n : new int[]{0, 1, 7, 8, 9, 33}) {
                    long bytes = n * 4L;
                    try (Arena arena = Arena.ofConfined()) {
                        MemorySegment ga = allocGuarded(arena, bytes);
                        int exp = startOffset;
                        for (int i = 0; i < n; i++) {
                            int v = rng.nextInt(41) - 20;
                            ga.set(ValueLayout.JAVA_INT_UNALIGNED, GUARD_BYTES + i * 4L, v);
                            exp += v * scale;
                        }
                        int act = (int) mh.invokeExact(ga.address() + GUARD_BYTES, n);
                        assertEquals(exp, act, "fuzz_rotate_countdown_" + k + " n=" + n);
                    }
                }
            }
        }
    }
}
