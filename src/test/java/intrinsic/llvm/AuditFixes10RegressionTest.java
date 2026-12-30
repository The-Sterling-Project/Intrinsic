/*
 * Copyright (C) 2026 ExodusCoder9
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License version 3
 * as published by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 */
package intrinsic.llvm;

import intrinsic.internal.misc.Unsafe;
import intrinsic.llvm.LlvmIr.Alloca;
import intrinsic.llvm.LlvmIr.AtomicOrdering;
import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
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
import intrinsic.llvm.LlvmIr.OpFlags;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.SwitchCase;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.pass.BasicAA;
import intrinsic.llvm.pass.BasicAA.AliasResult;
import intrinsic.llvm.pass.IndVarSimplifyPass;
import intrinsic.llvm.pass.JumpThreadingPass;
import intrinsic.llvm.pass.LoopIdiomPass;
import intrinsic.llvm.pass.Mem2RegPass;
import intrinsic.llvm.pass.SroaPass;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditFixes10RegressionTest {

    // --- 1. HyperLane lenParamIndex for emaF32 and emaF64 ---

    @Test
    void emaAdaptiveDispatchUsesLengthParamIndexTwo() throws Throwable {
        Field emaF32Field = HyperLane.class.getDeclaredField("EMA_F32");
        emaF32Field.setAccessible(true);
        MethodHandle emaF32 = (MethodHandle) emaF32Field.get(null);
        MethodHandle wrappedF32 = HyperLane.wrapCachedHandle("emaF32", emaF32, false, "testEmaF32");
        assertNotSame(emaF32, wrappedF32, "emaF32 must be wrapped with AdaptiveDispatch using lenParamIndex 2");

        Field emaF64Field = HyperLane.class.getDeclaredField("EMA_F64");
        emaF64Field.setAccessible(true);
        MethodHandle emaF64 = (MethodHandle) emaF64Field.get(null);
        MethodHandle wrappedF64 = HyperLane.wrapCachedHandle("emaF64", emaF64, false, "testEmaF64");
        assertNotSame(emaF64, wrappedF64, "emaF64 must be wrapped with AdaptiveDispatch using lenParamIndex 2");

        int n = 64;
        long inF = Unsafe.allocateMemory(n * 4L);
        long outF = Unsafe.allocateMemory(n * 4L);
        long inD = Unsafe.allocateMemory(n * 8L);
        long outD = Unsafe.allocateMemory(n * 8L);
        try {
            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(inF + i * 4L, i + 1.0f);
                Unsafe.putDouble(inD + i * 8L, i + 1.0);
            }
            float alphaF = 0.25f;
            float initF = 2.0f;
            wrappedF32.invokeExact(inF, outF, n, alphaF, initF);
            float accF = initF;
            for (int i = 0; i < n; i++) {
                accF = alphaF * (i + 1.0f) + (1.0f - alphaF) * accF;
                assertEquals(accF, Unsafe.getFloat(outF + i * 4L), 1e-4f);
            }

            double alphaD = 0.25;
            double initD = 2.0;
            wrappedF64.invokeExact(inD, outD, n, alphaD, initD);
            double accD = initD;
            for (int i = 0; i < n; i++) {
                accD = alphaD * (i + 1.0) + (1.0 - alphaD) * accD;
                assertEquals(accD, Unsafe.getDouble(outD + i * 8L), 1e-10);
            }
        } finally {
            Unsafe.freeMemory(inF);
            Unsafe.freeMemory(outF);
            Unsafe.freeMemory(inD);
            Unsafe.freeMemory(outD);
        }
    }

    // --- 2. Sign-extended IntConst GEP indices across AA, Mem2Reg, SROA, SLP, Printer, JumpThreading ---

    @Test
    void basicAASignExtendsNarrowGepIndices() {
        Var base = new Var("%p", IrType.PTR);
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new Gep("%p_i1", 4, base, new IntConst(1L, IrType.I1)),
                new Gep("%p_neg1", 4, base, new IntConst(-1L, IrType.I64)),
                new Gep("%p_pos1", 4, base, new IntConst(1L, IrType.I64)),
                new Gep("%p_i8", 4, base, new IntConst(255L, IrType.I8)),
                new Gep("%p_pos255", 4, base, new IntConst(255L, IrType.I64))
        ), new Ret(IrType.VOID, null));
        List<IrParam> params = List.of(new IrParam(IrType.PTR, "%p"));

        assertEquals(AliasResult.MUST_ALIAS,
                BasicAA.alias(new Var("%p_i1", IrType.PTR), 4, new Var("%p_neg1", IrType.PTR), 4,
                        List.of(entry), params, Map.of()));
        assertEquals(AliasResult.NO_ALIAS,
                BasicAA.alias(new Var("%p_i1", IrType.PTR), 4, new Var("%p_pos1", IrType.PTR), 4,
                        List.of(entry), params, Map.of()));
        assertEquals(AliasResult.MUST_ALIAS,
                BasicAA.alias(new Var("%p_i8", IrType.PTR), 4, new Var("%p_neg1", IrType.PTR), 4,
                        List.of(entry), params, Map.of()));
        assertEquals(AliasResult.NO_ALIAS,
                BasicAA.alias(new Var("%p_i8", IrType.PTR), 4, new Var("%p_pos255", IrType.PTR), 4,
                        List.of(entry), params, Map.of()));
    }

    @Test
    void sroaAndMem2RegSignExtendNarrowGepIndices() throws Throwable {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new Alloca("%a", IrType.I32, 4, 4),
                new Gep("%p1", 4, new Var("%a", IrType.PTR), new IntConst(1L, IrType.I64)),
                new Gep("%p2", 4, new Var("%a", IrType.PTR), new IntConst(2L, IrType.I64)),
                new Gep("%p3", 4, new Var("%a", IrType.PTR), new IntConst(3L, IrType.I64)),
                new Gep("%pm1", 4, new Var("%p2", IrType.PTR), new IntConst(1L, IrType.I1)),
                new Store(IrType.I32, new IntConst(11L, IrType.I32), new Var("%p1", IrType.PTR), false, AtomicOrdering.NONE, 4),
                new Store(IrType.I32, new IntConst(33L, IrType.I32), new Var("%p3", IrType.PTR), false, AtomicOrdering.NONE, 4),
                new Load("%v", IrType.I32, new Var("%pm1", IrType.PTR), false, AtomicOrdering.NONE, 4)
        ), new Ret(IrType.I32, new Var("%v", IrType.I32)));

        List<IrBlock> sroaOut = SroaPass.splitAggregates(List.of(entry));
        IrFunction sroaFn = new IrFunction("sroa_i1", IrType.I32, List.of(), sroaOut);
        MethodHandle mhSroa = LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(sroaFn)), "sroa_i1");
        assertEquals(11, (int) mhSroa.invokeExact(), "SROA must map gep(p2, i1 true) to offset 4 (value 11)");

        List<IrBlock> m2rOut = Mem2RegPass.promoteMemoryToRegister(List.of(entry), new HashMap<>());
        IrFunction m2rFn = new IrFunction("m2r_i1", IrType.I32, List.of(), m2rOut);
        MethodHandle mhM2r = LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(m2rFn)), "m2r_i1");
        assertEquals(11, (int) mhM2r.invokeExact(), "Mem2Reg must map gep(p2, i1 true) to offset 4 (value 11)");
    }

    @Test
    void slpResolveAddrSignExtendsNarrowGepIndices() throws Exception {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new Gep("%p_i1", 4, new Var("%out", IrType.PTR), new IntConst(1L, IrType.I1)),
                new Gep("%p_i8", 4, new Var("%out", IrType.PTR), new IntConst(255L, IrType.I8))
        ), new Ret(IrType.VOID, null));
        IrFunction fn = new IrFunction("slp_gep", IrType.VOID, List.of(new IrParam(IrType.PTR, "%out")), List.of(entry));

        Class<?> ctxClass = Class.forName("intrinsic.llvm.SlpVectorizer$BlockContext");
        Constructor<?> ctor = ctxClass.getDeclaredConstructor(IrFunction.class, IrBlock.class);
        ctor.setAccessible(true);
        Object ctx = ctor.newInstance(fn, entry);
        Method resolveAddr = ctxClass.getDeclaredMethod("resolveAddr", IrOperand.class);
        resolveAddr.setAccessible(true);

        Object addr1 = resolveAddr.invoke(ctx, new Var("%p_i1", IrType.PTR));
        Object addr8 = resolveAddr.invoke(ctx, new Var("%p_i8", IrType.PTR));
        assertNotNull(addr1);
        assertNotNull(addr8);
        Method byteOffset = addr1.getClass().getDeclaredMethod("byteOffset");
        byteOffset.setAccessible(true);
        assertEquals(-4L, (long) byteOffset.invoke(addr1));
        assertEquals(-4L, (long) byteOffset.invoke(addr8));
    }

    @Test
    void printerSignExtendsNarrowGepIndices() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new Gep("%p_i1", 4, new Var("%p", IrType.PTR), new IntConst(1L, IrType.I1)),
                new Gep("%p_i8", 4, new Var("%p", IrType.PTR), new IntConst(255L, IrType.I8))
        ), new Ret(IrType.PTR, new Var("%p_i1", IrType.PTR)));
        IrFunction fn = new IrFunction("print_gep", IrType.PTR, List.of(new IrParam(IrType.PTR, "%p")), List.of(entry));

        String printed = LlvmIrPrinter.print(fn);
        assertTrue(printed.contains("%p_i1 = getelementptr i8, ptr %p, i64 -4"), printed);
        assertTrue(printed.contains("%p_i8 = getelementptr i8, ptr %p, i64 -4"), printed);
    }

    @Test
    void jumpThreadingNormalizesSwitchCaseFactSigned() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(),
                new Switch(IrType.I8, new Var("%x", IrType.I8), "def",
                        List.of(new SwitchCase(255L, "mid"))));
        IrBlock mid = new IrBlock("mid", List.of(), List.of(
                new Gep("%g", 4, new Var("%p", IrType.PTR), new Var("%x", IrType.I8)),
                new ICmp("%c", "eq", IrType.I8, new Var("%x", IrType.I8), new IntConst(-1L, IrType.I8))
        ), new CondBr(new Var("%c", IrType.I1), "yes", "no"));
        IrBlock def = new IrBlock("def", List.of(), List.of(), new Ret(IrType.PTR, new Var("%p", IrType.PTR)));
        IrBlock yes = new IrBlock("yes",
                List.of(new IrPhi("%r", IrType.PTR, List.of(new IrIncoming(new Var("%g", IrType.PTR), "mid")))),
                List.of(),
                new Ret(IrType.PTR, new Var("%r", IrType.PTR)));
        IrBlock no = new IrBlock("no", List.of(), List.of(), new Ret(IrType.PTR, new Var("%p", IrType.PTR)));

        List<IrBlock> threaded = JumpThreadingPass.threadJumps(List.of(entry, mid, def, yes, no), new HashMap<>());
        Gep clonedGep = null;
        for (IrBlock b : threaded) {
            if (b.label().startsWith("mid.thread")) {
                for (LlvmIr.IrInst inst : b.instructions()) {
                    if (inst instanceof Gep g) {
                        clonedGep = g;
                    }
                }
            }
        }
        assertNotNull(clonedGep, "Expected JumpThreadingPass to clone mid block for unique switch case");
        assertTrue(clonedGep.index() instanceof IntConst ic && ic.type() == IrType.I8 && ic.value() == -1L,
                "Expected sign-normalized i8 -1 in cloned GEP, got " + clonedGep.index());
    }

    // --- 3. HyperLane.tryMatchExpressionTree rejects non-positive or dynamic output stride ---

    @Test
    void exprTreeRejectsZeroNegativeAndDynamicOutputStrides() throws Throwable {
        String zeroStrideIr = """
                define void @rmw_zero(ptr noalias %a, ptr noalias %out, i32 %n) {
                entry:
                  %cmp0 = icmp sgt i32 %n, 0
                  br i1 %cmp0, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %pa = getelementptr inbounds float, ptr %a, i32 %i
                  %va = load float, ptr %pa
                  %idx0 = mul i32 %i, 0
                  %po = getelementptr inbounds float, ptr %out, i32 %idx0
                  %vo = load float, ptr %po
                  %sum = fadd float %vo, %va
                  store float %sum, ptr %po
                  %i.next = add nuw nsw i32 %i, 1
                  %cond = icmp slt i32 %i.next, %n
                  br i1 %cond, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        IrFunction zeroFn = LlvmIrParser.parse(zeroStrideIr).functions().get(0);
        HyperLane.Result zeroRes = HyperLane.tryVectorize(zeroFn);
        assertTrue(zeroRes.handle().isEmpty(), "Zero output stride must not be vectorized");

        MethodHandle zeroMh = LlvmToBytecodeCompiler.compileIr(zeroStrideIr, "rmw_zero");
        int n = 16;
        long a = Unsafe.allocateMemory(n * 4L);
        long out = Unsafe.allocateMemory(n * 4L);
        try {
            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(a + i * 4L, 1.0f);
                Unsafe.putFloat(out + i * 4L, 0.0f);
            }
            zeroMh.invokeExact(a, out, n);
            assertEquals(16.0f, Unsafe.getFloat(out), 1e-5f);
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(out);
        }

        String negStrideIr = """
                define void @neg_out(ptr noalias %a, ptr noalias %out, i32 %n) {
                entry:
                  %cmp0 = icmp sgt i32 %n, 0
                  br i1 %cmp0, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %pa = getelementptr inbounds float, ptr %a, i32 %i
                  %va = load float, ptr %pa
                  %idxn = mul i32 %i, -1
                  %po = getelementptr inbounds float, ptr %out, i32 %idxn
                  store float %va, ptr %po
                  %i.next = add nuw nsw i32 %i, 1
                  %cond = icmp slt i32 %i.next, %n
                  br i1 %cond, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        IrFunction negFn = LlvmIrParser.parse(negStrideIr).functions().get(0);
        assertTrue(HyperLane.tryVectorize(negFn).handle().isEmpty(),
                "Negative output stride must not be vectorized");

        String dynStrideIr = """
                define void @dyn_out(ptr noalias %a, ptr noalias %out, i32 %stride, i32 %n) {
                entry:
                  %cmp0 = icmp sgt i32 %n, 0
                  br i1 %cmp0, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %pa = getelementptr inbounds float, ptr %a, i32 %i
                  %va = load float, ptr %pa
                  %idxd = mul i32 %i, %stride
                  %po = getelementptr inbounds float, ptr %out, i32 %idxd
                  store float %va, ptr %po
                  %i.next = add nuw nsw i32 %i, 1
                  %cond = icmp slt i32 %i.next, %n
                  br i1 %cond, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        IrFunction dynFn = LlvmIrParser.parse(dynStrideIr).functions().get(0);
        assertTrue(HyperLane.tryVectorize(dynFn).handle().isEmpty(),
                "Dynamic output stride must not be vectorized");
    }

    // --- 4. IndVarSimplifyPass.extractConstAddStep sign-narrows stepVal ---

    @Test
    void indVarSimplifyRejectsUnnarrowedNegativeI32Step() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(), new Br("loop"));
        IrBlock loop = new IrBlock("loop",
                List.of(new IrPhi("%i", IrType.I32, List.of(
                        new IrIncoming(new IntConst(0L, IrType.I32), "entry"),
                        new IrIncoming(new Var("%i.next", IrType.I32), "loop")))),
                List.of(
                        new BinOp("%i.next", "add", IrType.I32,
                                new Var("%i", IrType.I32),
                                new IntConst(0xFFFF_FFFFL, IrType.I32),
                                OpFlags.NSW),
                        new ICmp("%cond", "slt", IrType.I32,
                                new Var("%i.next", IrType.I32),
                                new IntConst(10L, IrType.I32))
                ),
                new CondBr(new Var("%cond", IrType.I1), "loop", "exit"));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(), new Ret(IrType.VOID, null));

        List<IrBlock> out = IndVarSimplifyPass.simplify(List.of(entry, loop, exit), List.of(), new HashMap<>());
        assertEquals(List.of(entry, loop, exit), out,
                "Un-narrowed negative i32 step (0xFFFFFFFF) must not be normalized as positive trip count 1");
    }

    // --- 5. LoopIdiomPass rewrites secondary exit-block phi incoming labels ---

    @Test
    void loopIdiomRewritesSecondaryExitPhiPredecessor() {
        IrBlock pre = new IrBlock("pre", List.of(), List.of(), new Br("loop"));
        IrBlock loop = new IrBlock("loop",
                List.of(
                        new IrPhi("%x", IrType.I32, List.of(
                                new IrIncoming(new Var("%in", IrType.I32), "pre"),
                                new IrIncoming(new Var("%x.next", IrType.I32), "loop"))),
                        new IrPhi("%cnt", IrType.I32, List.of(
                                new IrIncoming(new IntConst(0L, IrType.I32), "pre"),
                                new IrIncoming(new Var("%cnt.next", IrType.I32), "loop")))),
                List.of(
                        new BinOp("%x.dec", "sub", IrType.I32, new Var("%x", IrType.I32), new IntConst(1L, IrType.I32)),
                        new BinOp("%x.next", "and", IrType.I32, new Var("%x", IrType.I32), new Var("%x.dec", IrType.I32)),
                        new BinOp("%cnt.next", "add", IrType.I32, new Var("%cnt", IrType.I32), new IntConst(1L, IrType.I32)),
                        new ICmp("%cond", "ne", IrType.I32, new Var("%x.next", IrType.I32), new IntConst(0L, IrType.I32))
                ),
                new CondBr(new Var("%cond", IrType.I1), "loop", "exit"));
        IrBlock exit = new IrBlock("exit",
                List.of(
                        new IrPhi("%res", IrType.I32, List.of(new IrIncoming(new Var("%cnt.next", IrType.I32), "loop"))),
                        new IrPhi("%k", IrType.I32, List.of(new IrIncoming(new Var("%in", IrType.I32), "loop")))),
                List.of(new BinOp("%sum", "add", IrType.I32, new Var("%res", IrType.I32), new Var("%k", IrType.I32))),
                new Ret(IrType.I32, new Var("%sum", IrType.I32)));

        List<IrBlock> out = LoopIdiomPass.recognizeLoopIdioms(List.of(pre, loop, exit), new HashMap<>());
        IrBlock outExit = out.stream().filter(b -> b.label().equals("exit")).findFirst().orElseThrow();
        IrPhi kPhi = outExit.phis().stream().filter(p -> p.dest().equals("%k")).findFirst().orElseThrow();
        assertEquals(1, kPhi.incomings().size());
        assertEquals("pre", kPhi.incomings().get(0).predLabel(), "Secondary exit phi must be rewritten from loop to pre");
        assertEquals(new Var("%in", IrType.I32), kPhi.incomings().get(0).value());
        assertFalse(kPhi.incomings().stream().anyMatch(inc -> inc.predLabel().equals("loop")));

        // Verify duplicate preLabel is avoided when exit phi already has an incoming from pre
        IrBlock exitDup = new IrBlock("exit",
                List.of(
                        new IrPhi("%res", IrType.I32, List.of(new IrIncoming(new Var("%cnt.next", IrType.I32), "loop"))),
                        new IrPhi("%k", IrType.I32, List.of(
                                new IrIncoming(new Var("%in", IrType.I32), "loop"),
                                new IrIncoming(new IntConst(7L, IrType.I32), "pre")))),
                List.of(new BinOp("%sum", "add", IrType.I32, new Var("%res", IrType.I32), new Var("%k", IrType.I32))),
                new Ret(IrType.I32, new Var("%sum", IrType.I32)));
        List<IrBlock> outDup = LoopIdiomPass.recognizeLoopIdioms(List.of(pre, loop, exitDup), new HashMap<>());
        IrBlock outExitDup = outDup.stream().filter(b -> b.label().equals("exit")).findFirst().orElseThrow();
        IrPhi kPhiDup = outExitDup.phis().stream().filter(p -> p.dest().equals("%k")).findFirst().orElseThrow();
        assertEquals(1, kPhiDup.incomings().size());
        assertEquals("pre", kPhiDup.incomings().get(0).predLabel());
        assertEquals(new IntConst(7L, IrType.I32), kPhiDup.incomings().get(0).value());
    }

    // --- 6. LlvmToBytecodeCompiler rejects heapBaseVars in Store.value() and Ret.value() ---

    @Test
    void compilerRejectsHeapBaseVarInRetAndStore() {
        IrParam heapArr = new IrParam(IrType.PTR, "%arr", false, "[I");
        IrParam outPtr = new IrParam(IrType.PTR, "%out");

        IrBlock retEntry = new IrBlock("entry", List.of(), List.of(), new Ret(IrType.PTR, new Var("%arr", IrType.PTR)));
        IrFunction retFn = new IrFunction("ret_heap_base", IrType.PTR, List.of(heapArr), List.of(retEntry));
        assertThrows(UnsupportedOperationException.class,
                () -> LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(retFn)), "ret_heap_base"));

        IrBlock storeEntry = new IrBlock("entry", List.of(), List.of(
                new Store(IrType.PTR, new Var("%arr", IrType.PTR), new Var("%out", IrType.PTR), false, AtomicOrdering.NONE, 8)
        ), new Ret(IrType.VOID, null));
        IrFunction storeFn = new IrFunction("store_heap_base", IrType.VOID, List.of(heapArr, outPtr), List.of(storeEntry));
        assertThrows(UnsupportedOperationException.class,
                () -> LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(storeFn)), "store_heap_base"));
    }

    // --- 7. LoopNestVectorizer.stripCast does not strip zext over potentially negative expressions ---

    @Test
    void loopNestRejectsZextOverSubOneIndex() throws Exception {
        String ir = """
                define void @stencil_zext_neg(ptr noalias %in, ptr noalias %out, i32 %h, i32 %w) {
                entry:
                  br label %outer
                outer:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %outer.latch ]
                  %icond = icmp slt i32 %i, %h
                  br i1 %icond, label %inner, label %exit
                inner:
                  %j = phi i32 [ 0, %outer ], [ %j.next, %inner.body ]
                  %jcond = icmp slt i32 %j, %w
                  br i1 %jcond, label %inner.body, label %outer.latch
                inner.body:
                  %im1 = sub i32 %i, 1
                  %im1.z = zext i32 %im1 to i64
                  %w64 = sext i32 %w to i64
                  %j64 = zext i32 %j to i64
                  %rowOff = mul i64 %im1.z, %w64
                  %idx = add i64 %rowOff, %j64
                  %pi = getelementptr inbounds float, ptr %in, i64 %idx
                  %v = load float, ptr %pi
                  %i64 = zext i32 %i to i64
                  %orow = mul i64 %i64, %w64
                  %oidx = add i64 %orow, %j64
                  %po = getelementptr inbounds float, ptr %out, i64 %oidx
                  store float %v, ptr %po
                  %j.next = add nuw nsw i32 %j, 1
                  br label %inner
                outer.latch:
                  %i.next = add nuw nsw i32 %i, 1
                  br label %outer
                exit:
                  ret void
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        assertNull(LoopNestVectorizer.tryVectorize(fn),
                "zext over (i - 1) must not be stripped as a signed offset in LoopNestVectorizer");

        // Verify stripCast directly rejects zext(i - 1) while still stripping zext of a non-negative IV and constant
        Class<?> ctxClass = Class.forName("intrinsic.llvm.LoopNestVectorizer$FuncContext");
        Constructor<?> ctxCtor = ctxClass.getDeclaredConstructor(IrFunction.class);
        ctxCtor.setAccessible(true);
        Object fctx = ctxCtor.newInstance(fn);
        Method discover = LoopNestVectorizer.class.getDeclaredMethod("discoverLoops", ctxClass);
        discover.setAccessible(true);
        discover.invoke(null, fctx);
        Method stripCast = ctxClass.getDeclaredMethod("stripCast", IrOperand.class);
        stripCast.setAccessible(true);
        assertEquals(new Var("%im1.z", IrType.I64), stripCast.invoke(fctx, new Var("%im1.z", IrType.I64)),
                "zext over potentially negative (i - 1) must not be stripped");
        assertEquals(new Var("%j", IrType.I32), stripCast.invoke(fctx, new Var("%j64", IrType.I64)),
                "zext over canonical non-negative induction variable should still be stripped");
    }
}
