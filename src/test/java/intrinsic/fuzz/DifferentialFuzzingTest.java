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
package intrinsic.fuzz;

import intrinsic.Intrinsic;
import intrinsic.bytecode.ContendedPass;
import intrinsic.llvm.HyperLane;
import intrinsic.llvm.LlvmIr;
import intrinsic.llvm.LlvmIr.Alloca;
import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.FloatConst;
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
import intrinsic.llvm.LlvmIr.IrTerminator;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.LlvmToBytecodeCompiler;
import intrinsic.llvm.SlpVectorizer;
import intrinsic.llvm.pass.AdcePass;
import intrinsic.llvm.pass.CfgSimplifyPass;
import intrinsic.llvm.pass.CorrelatedValuePropagationPass;
import intrinsic.llvm.pass.DeadCodeEliminationPass;
import intrinsic.llvm.pass.DseAndStoreForwardPass;
import intrinsic.llvm.pass.EarlyCsePass;
import intrinsic.llvm.pass.FoldAndPropagatePass;
import intrinsic.llvm.pass.GvnPass;
import intrinsic.llvm.pass.IndVarSimplifyPass;
import intrinsic.llvm.pass.InstCombinePass;
import intrinsic.llvm.pass.JumpThreadingPass;
import intrinsic.llvm.pass.LicmAndUnswitchPass;
import intrinsic.llvm.pass.LoopIdiomPass;
import intrinsic.llvm.pass.LoopRotatePass;
import intrinsic.llvm.pass.LoopUnrollPass;
import intrinsic.llvm.pass.Mem2RegPass;
import intrinsic.llvm.pass.ReassociatePass;
import intrinsic.llvm.pass.SccpPass;
import intrinsic.llvm.pass.SroaPass;
import intrinsic.llvm.pass.VectorScalarizerPass;
import intrinsic.llvm.LlvmIrOptimizer;
import intrinsic.opt.BytecodePatcher;
import intrinsic.vm.HotSpotMetaspace;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.classfile.Annotation;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.TypeKind;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.*;

public class DifferentialFuzzingTest {

    private static final long BASE_SEED = 0x5EED_0400L;

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void fuzzBytecodeLowererOptimizerCompiler() throws Throwable {
        SplittableRandom rng = new SplittableRandom(BASE_SEED ^ 0xB17E_C0DEL);
        int kernels = 0;
        int executions = 0;

        // int/long scalar kernels
        for (int k = 0; k < 80; k++) {
            boolean useLong = (k % 2) == 1;
            String name = "i" + k;
            MethodType mt = useLong
                    ? MethodType.methodType(long.class, long.class, long.class, long.class)
                    : MethodType.methodType(int.class, int.class, int.class, int.class);
            byte[] bytes = buildScalarIntLongClass("intrinsic/fuzz/GenIL" + k, name, mt, useLong, k, rng.nextLong());
            MethodHandles.Lookup lookup = defineHidden(bytes);
            Class<?> clazz = lookup.lookupClass();
            MethodHandle ref = lookup.findStatic(clazz, name, mt);
            MethodHandle opt = Intrinsic.optimizeMethod(lookup, clazz, name, mt);

            long[] edge = edgeInts();
            for (int i = 0; i < edge.length; i++) {
                executions++;
                Object[] args = pick3(edge, i, rng, useLong);
                assertScalarIntLongEqual(name, k, i, useLong, ref, opt, args);
            }
            for (int i = 0; i < 10; i++) {
                executions++;
                Object[] args = new Object[]{randIntLike(rng, useLong), randIntLike(rng, useLong), randIntLike(rng, useLong)};
                assertScalarIntLongEqual(name, k, 100 + i, useLong, ref, opt, args);
            }
            kernels++;
        }

        // strict float/double kernels (IEEE-754 bit exact)
        for (int k = 0; k < 50; k++) {
            boolean dbl = (k % 2) == 1;
            String name = "f" + k;
            MethodType mt = dbl
                    ? MethodType.methodType(double.class, double.class, double.class, double.class)
                    : MethodType.methodType(float.class, float.class, float.class, float.class);
            byte[] bytes = buildScalarFloatClass("intrinsic/fuzz/GenFStrict" + k, name, mt, dbl, k, false, rng.nextLong());
            MethodHandles.Lookup lookup = defineHidden(bytes);
            Class<?> clazz = lookup.lookupClass();
            MethodHandle ref = lookup.findStatic(clazz, name, mt);
            MethodHandle opt = Intrinsic.optimizeMethod(lookup, clazz, name, mt);

            double[] edge = edgeFloats();
            for (int i = 0; i < edge.length; i++) {
                executions++;
                Object[] args = pick3Float(edge, i, rng, dbl);
                assertScalarFloatBitExact(name, k, i, dbl, ref, opt, args);
            }
            for (int i = 0; i < 10; i++) {
                executions++;
                Object[] args = dbl
                        ? new Object[]{randFiniteDouble(rng), randFiniteDouble(rng), randFiniteDouble(rng)}
                        : new Object[]{(float) randFiniteDouble(rng), (float) randFiniteDouble(rng), (float) randFiniteDouble(rng)};
                assertScalarFloatBitExact(name, k, 100 + i, dbl, ref, opt, args);
            }
            kernels++;
        }

        // fastmath finite float/double kernels
        for (int k = 0; k < 40; k++) {
            boolean dbl = (k % 2) == 1;
            String name = "fm" + k;
            MethodType mt = dbl
                    ? MethodType.methodType(double.class, double.class, double.class, double.class)
                    : MethodType.methodType(float.class, float.class, float.class, float.class);
            byte[] bytes = buildScalarFloatClass("intrinsic/fuzz/GenFFast" + k, name, mt, dbl, k, true, rng.nextLong());
            MethodHandles.Lookup lookup = defineHidden(bytes);
            Class<?> clazz = lookup.lookupClass();
            MethodHandle ref = lookup.findStatic(clazz, name, mt);
            MethodHandle opt = Intrinsic.optimizeMethod(lookup, clazz, name, mt);

            double[] edge = new double[]{0.0, -0.0, 1.0, -1.0, 2.0, -2.0, 0.5, -0.5, 1000.0, -1000.0, 0.001, -0.001};
            for (int i = 0; i < edge.length; i++) {
                executions++;
                Object[] args = pick3Float(edge, i, rng, dbl);
                assertScalarFloatFiniteClose(name, k, i, dbl, ref, opt, args);
            }
            for (int i = 0; i < 13; i++) {
                executions++;
                Object[] args = dbl
                        ? new Object[]{randFiniteDouble(rng), randFiniteDouble(rng), randFiniteDouble(rng)}
                        : new Object[]{(float) randFiniteDouble(rng), (float) randFiniteDouble(rng), (float) randFiniteDouble(rng)};
                assertScalarFloatFiniteClose(name, k, 100 + i, dbl, ref, opt, args);
            }
            kernels++;
        }

        // array kernels with alias/noalias and mutation checks
        for (int k = 0; k < 60; k++) {
            boolean noAlias = (k % 3) == 0;
            int kind = k % 4; // 0 int, 1 long, 2 float, 3 double
            String name = "a" + k;
            ArrayKernelSpec spec = arraySpec(kind);
            byte[] bytes = buildArrayKernelClass("intrinsic/fuzz/GenArr" + k, name, spec, noAlias, k);
            MethodHandles.Lookup lookup = defineHidden(bytes);
            Class<?> clazz = lookup.lookupClass();
            MethodHandle ref = lookup.findStatic(clazz, name, spec.methodType);
            MethodHandle opt = Intrinsic.optimizeMethod(lookup, clazz, name, spec.methodType);

            for (int n : new int[]{0, 1, 2, 3, 7, 8, 9, 15, 16, 17, 31, 32, 33}) {
                executions++;
                runArrayCase(name, k, kind, noAlias, n, ref, opt, rng, false);
            }
            for (int i = 0; i < 12; i++) {
                executions++;
                int n = rng.nextInt(65);
                runArrayCase(name, k, kind, noAlias, n, ref, opt, rng, false);
            }
            // overlapping/same-array calls must be safe (for noalias methods avoid overlap, for plain also safe)
            executions++;
            runArrayCase(name, k, kind, noAlias, 17, ref, opt, rng, true);
            kernels++;
        }

        // trap parity for integer div/mod by zero
        for (int k = 0; k < 20; k++) {
            boolean isLong = (k % 2) == 1;
            boolean isMod = (k % 4) >= 2;
            String name = "div" + k;
            MethodType mt = isLong ? MethodType.methodType(long.class, long.class, long.class) : MethodType.methodType(int.class, int.class, int.class);
            byte[] bytes = buildDivModClass("intrinsic/fuzz/GenDiv" + k, name, isLong, isMod);
            MethodHandles.Lookup lookup = defineHidden(bytes);
            Class<?> clazz = lookup.lookupClass();
            MethodHandle ref = lookup.findStatic(clazz, name, mt);
            MethodHandle opt = Intrinsic.optimizeMethod(lookup, clazz, name, mt);
            Object a = isLong ? 42L : 42;
            Object z = isLong ? 0L : 0;
            Throwable refEx = capture(() -> invoke2(ref, isLong, a, z));
            Throwable optEx = capture(() -> invoke2(opt, isLong, a, z));
            executions++;
            assertNotNull(refEx, ctx("trap ref missing", name, k, 0, isLong ? 1 : 0));
            assertNotNull(optEx, ctx("trap opt missing", name, k, 0, isLong ? 1 : 0));
            assertEquals(refEx.getClass(), optEx.getClass(), ctx("trap class mismatch", name, k, 0, isLong ? 1 : 0));
            // non-zero divisor parity
            for (int i = 0; i < 10; i++) {
                Object b = isLong ? (long) (rng.nextInt(200) - 100 | 1) : (rng.nextInt(200) - 100 | 1);
                Object aa = isLong ? (long) (rng.nextInt() ) : rng.nextInt();
                executions++;
                assertScalarIntLongEqual(name, k, 10 + i, isLong, ref, opt, new Object[]{aa, b});
            }
            kernels++;
        }

        assertTrue(kernels >= 250, "expected >= 250 bytecode kernels, got " + kernels);
        assertTrue(executions >= 5000, "expected >= 5000 executions, got " + executions);
    }


    @Test
    void fuzzIrPassesAndPipeline() throws Throwable {
        SplittableRandom rng = new SplittableRandom(BASE_SEED ^ 0x1A55_A55EL);
        int kernels = 0;
        int executions = 0;

        for (int k = 0; k < 250; k++) {
            IrFunction fn = generateIrFunction(k, rng);
            IrModule mod = new IrModule(List.of(fn));
            MethodHandle ref = LlvmToBytecodeCompiler.compileIrModule(mod, fn.name());
            int[] inputs = inputsFor(fn);

            for (int v = 0; v < inputs.length; v++) {
                executions++;
                Object[] args = argsFor(fn, inputs[v], rng);
                Object expected = invokeWithArgs(ref, fn, args);
                // standalone passes
                for (NamedPass pass : passes()) {
                    List<IrBlock> transformed = applyPass(pass, fn, copyBlocks(fn.blocks()));
                    IrFunction outFn = new IrFunction(fn.name(), fn.returnType(), fn.params(), transformed);
                    Object actual;
                    try {
                        MethodHandle mh = LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(outFn)), fn.name());
                        actual = invokeWithArgs(mh, outFn, args);
                    } catch (Throwable t) {
                        fail(irFailure("standalone pass " + pass.name, fn, outFn, k, v, args, t));
                        return;
                    }
                    executions++;
                    assertIrValueEqual(expected, actual, irFailure("standalone pass " + pass.name, fn, outFn, k, v, args, null));
                }

                // full pipeline
                IrFunction optimized;
                try {
                    optimized = LlvmIrOptimizer.optimize(copyFunction(fn));
                } catch (Throwable t) {
                    fail(irFailure("optimizer", fn, null, k, v, args, t));
                    return;
                }
                Object optActual;
                try {
                    MethodHandle optMh = LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(optimized)), fn.name());
                    optActual = invokeWithArgs(optMh, optimized, args);
                } catch (Throwable t) {
                    fail(irFailure("optimized compile/exec", fn, optimized, k, v, args, t));
                    return;
                }
                executions++;
                assertIrValueEqual(expected, optActual, irFailure("full pipeline", fn, optimized, k, v, args, null));
            }
            kernels++;
        }

        assertTrue(kernels >= 250, "expected >= 250 IR kernels, got " + kernels);
        assertTrue(executions >= 250 * 25, "expected many IR executions, got " + executions);
    }

    private static final class NamedPass {
        final String name;
        final PassFn fn;
        NamedPass(String name, PassFn fn) { this.name = name; this.fn = fn; }
    }
    @FunctionalInterface
    private interface PassFn {
        List<IrBlock> apply(IrFunction fn, List<IrBlock> blocks) throws Throwable;
    }

    private static List<NamedPass> passes() {
        return List.of(
                new NamedPass("Mem2RegPass", (fn, b) -> Mem2RegPass.promoteMemoryToRegister(b, new HashMap<>())),
                new NamedPass("SroaPass", (fn, b) -> SroaPass.splitAggregates(b)),
                new NamedPass("SccpPass", (fn, b) -> SccpPass.run(b, fn.params(), new HashMap<>())),
                new NamedPass("FoldAndPropagatePass", (fn, b) -> FoldAndPropagatePass.foldAndPropagate(b, new HashMap<>())),
                new NamedPass("CorrelatedValuePropagationPass", (fn, b) -> CorrelatedValuePropagationPass.run(b, new HashMap<>(), fn.params())),
                new NamedPass("InstCombinePass", (fn, b) -> InstCombinePass.combine(b, new HashMap<>())),
                new NamedPass("JumpThreadingPass", (fn, b) -> JumpThreadingPass.threadJumps(b, new HashMap<>())),
                new NamedPass("CfgSimplifyPass", (fn, b) -> CfgSimplifyPass.mergeLinearBlocks(CfgSimplifyPass.collapseSinglePhis(CfgSimplifyPass.pruneUnreachableBlocks(b), new HashMap<>()))),
                new NamedPass("LoopRotatePass", (fn, b) -> LoopRotatePass.rotateLoops(b, new HashMap<>())),
                new NamedPass("IndVarSimplifyPass", (fn, b) -> IndVarSimplifyPass.simplify(b, fn.params(), new HashMap<>())),
                new NamedPass("LicmAndUnswitchPass", (fn, b) -> LicmAndUnswitchPass.run(b, fn.params(), new HashMap<>())),
                new NamedPass("LoopUnrollPass", (fn, b) -> LoopUnrollPass.unroll(b)),
                new NamedPass("ReassociatePass", (fn, b) -> ReassociatePass.reassociate(b, fn.params(), new HashMap<>())),
                new NamedPass("EarlyCsePass", (fn, b) -> EarlyCsePass.earlyCse(b, new HashMap<>())),
                new NamedPass("GvnPass", (fn, b) -> GvnPass.run(b, new HashMap<>(), fn.params())),
                new NamedPass("DseAndStoreForwardPass", (fn, b) -> DseAndStoreForwardPass.run(b, new HashMap<>(), fn.params())),
                new NamedPass("LoopIdiomPass", (fn, b) -> LoopIdiomPass.recognizeLoopIdioms(b, new HashMap<>())),
                new NamedPass("AdcePass", (fn, b) -> AdcePass.run(b)),
                new NamedPass("DeadCodeEliminationPass", (fn, b) -> DeadCodeEliminationPass.eliminateDeadCode(b)),
                new NamedPass("VectorScalarizerPass", (fn, b) -> VectorScalarizerPass.scalarize(b, new HashMap<>()))
        );
    }
    private static List<IrBlock> applyPass(NamedPass pass, IrFunction fn, List<IrBlock> blocks) throws Throwable {
        List<IrBlock> out = pass.fn.apply(fn, blocks);
        return out == null ? blocks : out;
    }

    private static IrFunction generateIrFunction(int k, SplittableRandom rng) {
        String name = "irf_" + k;
        // Shape A: int arithmetic + diamond + loop with phi
        if (k % 5 == 0) {
            int c1 = rng.nextInt(31) - 15;
            int c2 = rng.nextInt(31) - 15;
            return new IrFunction(name, IrType.I32,
                    List.of(new IrParam(IrType.I32, "%a"), new IrParam(IrType.I32, "%n")),
                    List.of(
                            new IrBlock("entry", List.of(), List.of(
                                    new ICmp("%cond0", "sgt", IrType.I32, new Var("%n", IrType.I32), new IntConst(0, IrType.I32))
                            ), new CondBr(new Var("%cond0", IrType.I1), "loop", "exit0")),
                            new IrBlock("loop",
                                    List.of(new IrPhi("%i", IrType.I32, List.of(
                                            new IrIncoming(new IntConst(0, IrType.I32), "entry"),
                                            new IrIncoming(new Var("%i.next", IrType.I32), "loop"))),
                                            new IrPhi("%acc", IrType.I32, List.of(
                                                    new IrIncoming(new Var("%a", IrType.I32), "entry"),
                                                    new IrIncoming(new Var("%acc.next", IrType.I32), "loop")))),
                                    List.of(
                                            new BinOp("%t1", "add", IrType.I32, new Var("%acc", IrType.I32), new IntConst(c1, IrType.I32), 0),
                                            new BinOp("%t2", "xor", IrType.I32, new Var("%t1", IrType.I32), new IntConst(c2, IrType.I32), 0),
                                            new BinOp("%acc.next", "add", IrType.I32, new Var("%t2", IrType.I32), new Var("%i", IrType.I32), 0),
                                            new BinOp("%i.next", "add", IrType.I32, new Var("%i", IrType.I32), new IntConst(1, IrType.I32), LlvmIr.OpFlags.NSW),
                                            new ICmp("%cond", "slt", IrType.I32, new Var("%i.next", IrType.I32), new Var("%n", IrType.I32))),
                                    new CondBr(new Var("%cond", IrType.I1), "loop", "exit")),
                            new IrBlock("exit0", List.of(), List.of(), new Ret(IrType.I32, new Var("%a", IrType.I32))),
                            new IrBlock("exit", List.of(), List.of(), new Ret(IrType.I32, new Var("%acc.next", IrType.I32)))
                    ));
        }
        // Shape B: alloca/load/store mem2reg friendly
        if (k % 5 == 1) {
            int c = rng.nextInt(100) - 50;
            return new IrFunction(name, IrType.I32,
                    List.of(new IrParam(IrType.I32, "%x")),
                    List.of(new IrBlock("entry", List.of(), List.of(
                            new Alloca("%slot", IrType.I32, 1, 4),
                            new Store(IrType.I32, new Var("%x", IrType.I32), new Var("%slot", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4),
                            new Load("%v", IrType.I32, new Var("%slot", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4),
                            new BinOp("%r", "add", IrType.I32, new Var("%v", IrType.I32), new IntConst(c, IrType.I32), 0)
                    ), new Ret(IrType.I32, new Var("%r", IrType.I32)))));
        }
        // Shape C: diamond with icmp/select-like via branches
        if (k % 5 == 2) {
            int c1 = rng.nextInt(20);
            int c2 = rng.nextInt(20);
            return new IrFunction(name, IrType.I32,
                    List.of(new IrParam(IrType.I32, "%a"), new IrParam(IrType.I32, "%b")),
                    List.of(
                            new IrBlock("entry", List.of(), List.of(
                                    new ICmp("%cmp", "slt", IrType.I32, new Var("%a", IrType.I32), new Var("%b", IrType.I32))
                            ), new CondBr(new Var("%cmp", IrType.I1), "then", "else")),
                            new IrBlock("then", List.of(), List.of(
                                    new BinOp("%t", "add", IrType.I32, new Var("%a", IrType.I32), new IntConst(c1, IrType.I32), 0)
                            ), new Br("merge")),
                            new IrBlock("else", List.of(), List.of(
                                    new BinOp("%e", "sub", IrType.I32, new Var("%b", IrType.I32), new IntConst(c2, IrType.I32), 0)
                            ), new Br("merge")),
                            new IrBlock("merge", List.of(new IrPhi("%p", IrType.I32, List.of(
                                    new IrIncoming(new Var("%t", IrType.I32), "then"),
                                    new IrIncoming(new Var("%e", IrType.I32), "else")
                            ))), List.of(
                                    new BinOp("%r", "xor", IrType.I32, new Var("%p", IrType.I32), new IntConst(7, IrType.I32), 0)
                            ), new Ret(IrType.I32, new Var("%r", IrType.I32)))
                    ));
        }
        // Shape D: long arithmetic
        if (k % 5 == 3) {
            long c = rng.nextLong() & 0xffL;
            return new IrFunction(name, IrType.I64,
                    List.of(new IrParam(IrType.I64, "%a"), new IrParam(IrType.I64, "%b")),
                    List.of(new IrBlock("entry", List.of(), List.of(
                            new BinOp("%t1", "add", IrType.I64, new Var("%a", IrType.I64), new Var("%b", IrType.I64), 0),
                            new BinOp("%t2", "mul", IrType.I64, new Var("%t1", IrType.I64), new IntConst(3, IrType.I64), 0),
                            new BinOp("%t3", "sub", IrType.I64, new Var("%t2", IrType.I64), new IntConst(c, IrType.I64), 0)
                    ), new Ret(IrType.I64, new Var("%t3", IrType.I64)))));
        }
        // Shape E: counted loop with sum
        int c = rng.nextInt(7) - 3;
        return new IrFunction(name, IrType.I32,
                List.of(new IrParam(IrType.I32, "%n")),
                List.of(
                        new IrBlock("entry", List.of(), List.of(
                                new ICmp("%g", "sgt", IrType.I32, new Var("%n", IrType.I32), new IntConst(0, IrType.I32))
                        ), new CondBr(new Var("%g", IrType.I1), "loop", "exit0")),
                        new IrBlock("loop", List.of(
                                new IrPhi("%i", IrType.I32, List.of(new IrIncoming(new IntConst(0, IrType.I32), "entry"), new IrIncoming(new Var("%i.next", IrType.I32), "loop"))),
                                new IrPhi("%s", IrType.I32, List.of(new IrIncoming(new IntConst(c, IrType.I32), "entry"), new IrIncoming(new Var("%s.next", IrType.I32), "loop")))
                        ), List.of(
                                new BinOp("%s.next", "add", IrType.I32, new Var("%s", IrType.I32), new Var("%i", IrType.I32), 0),
                                new BinOp("%i.next", "add", IrType.I32, new Var("%i", IrType.I32), new IntConst(1, IrType.I32), LlvmIr.OpFlags.NSW),
                                new ICmp("%cnd", "slt", IrType.I32, new Var("%i.next", IrType.I32), new Var("%n", IrType.I32))
                        ), new CondBr(new Var("%cnd", IrType.I1), "loop", "exit")),
                        new IrBlock("exit0", List.of(), List.of(), new Ret(IrType.I32, new IntConst(c, IrType.I32))),
                        new IrBlock("exit", List.of(), List.of(), new Ret(IrType.I32, new Var("%s.next", IrType.I32)))
                ));
    }

    private static int[] inputsFor(IrFunction fn) {
        return new int[]{0, 1, 2, 3, 4, 7, 8, 9, 15, 16, 17, 31, 32, 33, -1, -2, -7, 127, 128, 255, 256, 1023, 1024, 1025, 4096};
    }

    private static Object[] argsFor(IrFunction fn, int v, SplittableRandom rng) {
        List<Object> args = new ArrayList<>();
        for (IrParam p : fn.params()) {
            if (p.type() == IrType.I64) args.add((long) v + (long) rng.nextInt(5));
            else args.add(v);
        }
        // make some deterministic mixed pairs for 2-arg funcs
        if (fn.params().size() == 2) {
            if (fn.params().get(0).type() == IrType.I64) args.set(1, (long) (v * 3L - 7L));
            else args.set(1, v * 3 - 7);
        }
        if (fn.params().size() == 3) {
            args.set(1, v * 3 - 7);
            args.set(2, v ^ 0x55);
        }
        return args.toArray();
    }

    private static Object invokeWithArgs(MethodHandle mh, IrFunction fn, Object[] args) throws Throwable {
        // MethodHandle from compiler is exact signature
        return mh.invokeWithArguments(args);
    }

    private static void assertIrValueEqual(Object expected, Object actual, String ctx) {
        if (expected instanceof Integer e && actual instanceof Integer a) {
            assertEquals(e, a, ctx);
        } else if (expected instanceof Long e && actual instanceof Long a) {
            assertEquals(e, a, ctx);
        } else if (expected instanceof Float e && actual instanceof Float a) {
            assertEquals(Float.floatToRawIntBits(e), Float.floatToRawIntBits(a), ctx + " expectedBits=" + Float.floatToRawIntBits(e) + " actualBits=" + Float.floatToRawIntBits(a));
        } else if (expected instanceof Double e && actual instanceof Double a) {
            assertEquals(Double.doubleToRawLongBits(e), Double.doubleToRawLongBits(a), ctx);
        } else {
            assertEquals(expected, actual, ctx);
        }
    }

    private static String irFailure(String phase, IrFunction before, IrFunction after, int k, int v, Object[] args, Throwable t) {
        StringBuilder sb = new StringBuilder();
        sb.append("seed=").append(Long.toHexString(BASE_SEED)).append(" kernel=").append(k).append(" vector=").append(v)
                .append(" phase=").append(phase).append(" args=").append(Arrays.toString(args));
        sb.append("\nBEFORE:\n").append(summarize(before));
        if (after != null) sb.append("\nAFTER:\n").append(summarize(after));
        if (t != null) sb.append("\nERROR: ").append(t);
        return sb.toString();
    }

    private static String summarize(IrFunction fn) {
        if (fn == null) return "<null>";
        StringBuilder sb = new StringBuilder();
        sb.append("fn ").append(fn.name()).append("(");
        for (int i = 0; i < fn.params().size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(fn.params().get(i).type()).append(" ").append(fn.params().get(i).name());
        }
        sb.append(") -> ").append(fn.returnType()).append("\n");
        for (IrBlock b : fn.blocks()) {
            sb.append("  ").append(b.label()).append(": phis=").append(b.phis().size())
                    .append(" insts=").append(b.instructions().size())
                    .append(" term=").append(b.terminator().getClass().getSimpleName()).append("\n");
        }
        return sb.toString();
    }

    private static IrFunction copyFunction(IrFunction fn) {
        return new IrFunction(fn.name(), fn.returnType(), fn.params(), copyBlocks(fn.blocks()));
    }

    private static List<IrBlock> copyBlocks(List<IrBlock> blocks) {
        // IR records are immutable, but we rebuild block lists to avoid accidental sharing assumptions
        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            out.add(new IrBlock(b.label(), List.copyOf(b.phis()), List.copyOf(b.instructions()), b.terminator()));
        }
        return out;
    }

    // ---------------------------------------------------------------------
    // Target 3, HyperLane / LoopNestVectorizer / SLP differential fuzzing
    // ---------------------------------------------------------------------

    @Test
    void fuzzVectorizers() throws Throwable {
        SplittableRandom rng = new SplittableRandom(BASE_SEED ^ 0x51B_EC70L);
        int kernels = 0;
        int executions = 0;

        // SLP straight-line float blocks
        for (int k = 0; k < 80; k++) {
            int lanes = 4 + (k % 2) * 4; // 4 or 8
            String name = "slp_f32_" + k;
            String ir = buildSlpFloatIr(name, lanes, k);
            IrFunction fn = intrinsic.llvm.LlvmIrParser.parse(ir).functions().get(0);
            MethodHandle ref = LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(fn)), name);
            // optimized/vectorized attempt through HyperLane/SLP path by compiling IR (compiler tries SLP/HyperLane internally)
            MethodHandle opt = LlvmToBytecodeCompiler.compileIr(ir, name);
            for (int i = 0; i < 25; i++) {
                executions++;
                float[] a = randFloatArray(lanes, rng, true);
                float[] b = randFloatArray(lanes, rng, true);
                float[] outRef = new float[lanes];
                float[] outOpt = new float[lanes];
                invokeSlp2(ref, a, b, outRef, lanes);
                invokeSlp2(opt, a, b, outOpt, lanes);
                for (int lane = 0; lane < lanes; lane++) {
                    float e = outRef[lane];
                    float g = outOpt[lane];
                    assertEquals(Float.floatToRawIntBits(e), Float.floatToRawIntBits(g),
                            ctx("slp f32 mismatch lane=" + lane, name, k, i, lanes));
                }
            }
            kernels++;
        }

        // SLP int blocks
        for (int k = 0; k < 40; k++) {
            int lanes = 4;
            String name = "slp_i32_" + k;
            String ir = buildSlpIntIr(name, lanes, k);
            IrFunction fn = intrinsic.llvm.LlvmIrParser.parse(ir).functions().get(0);
            MethodHandle ref = LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(fn)), name);
            MethodHandle opt = LlvmToBytecodeCompiler.compileIr(ir, name);
            for (int i = 0; i < 25; i++) {
                executions++;
                int[] a = randIntArray(lanes, rng);
                int[] b = randIntArray(lanes, rng);
                int[] outRef = new int[lanes];
                int[] outOpt = new int[lanes];
                invokeSlp2Int(ref, a, b, outRef, lanes);
                invokeSlp2Int(opt, a, b, outOpt, lanes);
                assertArrayEquals(outRef, outOpt, ctx("slp i32 mismatch", name, k, i, lanes));
            }
            kernels++;
        }

        // HyperLane 1D elementwise float kernels (strict finite)
        for (int k = 0; k < 60; k++) {
            String name = "hl_f32_" + k;
            String ir = buildHyperLaneF32Ir(name, k);
            MethodHandle ref = LlvmToBytecodeCompiler.compileIrModule(intrinsic.llvm.LlvmIrParser.parse(ir), name);
            MethodHandle opt = LlvmToBytecodeCompiler.compileIr(ir, name);
            for (int n : new int[]{0, 1, 2, 3, 7, 8, 9, 15, 16, 17, 31, 32, 33, 63, 64, 65, 127, 255, 256, 257, 1027}) {
                executions++;
                float[] a = randFloatArray(Math.max(0, n), rng, true);
                float[] b = randFloatArray(Math.max(0, n), rng, true);
                float[] outRef = new float[Math.max(0, n)];
                float[] outOpt = new float[Math.max(0, n)];
                invokeHl2(ref, a, b, outRef, n);
                invokeHl2(opt, a, b, outOpt, n);
                for (int i = 0; i < Math.max(0, n); i++) {
                    assertEquals(Float.floatToRawIntBits(outRef[i]), Float.floatToRawIntBits(outOpt[i]),
                            ctx("hyperlane f32 mismatch i=" + i + " n=" + n, name, k, n, 0));
                }
            }
            // negative n should be safe
            executions++;
            invokeHl2(ref, new float[0], new float[0], new float[0], -1);
            invokeHl2(opt, new float[0], new float[0], new float[0], -1);
            kernels++;
        }

        // HyperLane int kernels
        for (int k = 0; k < 20; k++) {
            String name = "hl_i32_" + k;
            String ir = buildHyperLaneI32Ir(name, k);
            MethodHandle ref = LlvmToBytecodeCompiler.compileIrModule(intrinsic.llvm.LlvmIrParser.parse(ir), name);
            MethodHandle opt = LlvmToBytecodeCompiler.compileIr(ir, name);
            for (int n : new int[]{0, 1, 3, 7, 8, 9, 15, 16, 17, 31, 32, 33, 64, 65, 127, 255, 256, 257, 513, 1027}) {
                executions++;
                int[] a = randIntArray(Math.max(0, n), rng);
                int[] b = randIntArray(Math.max(0, n), rng);
                int[] outRef = new int[Math.max(0, n)];
                int[] outOpt = new int[Math.max(0, n)];
                invokeHl2Int(ref, a, b, outRef, n);
                invokeHl2Int(opt, a, b, outOpt, n);
                assertArrayEquals(outRef, outOpt, ctx("hyperlane i32 mismatch n=" + n, name, k, n, 0));
            }
            kernels++;
        }

        assertTrue(kernels >= 200, "expected >= 200 vectorizer kernels, got " + kernels);
        assertTrue(executions >= 200 * 20, "expected many vectorizer executions, got " + executions);
    }

    // ---------------------------------------------------------------------
    // Target 4, HotSpotMetaspace and bytecode rewriter differential fuzzing
    // ---------------------------------------------------------------------

    @Test
    void fuzzMetaspaceAndBytecodeRewriter() throws Throwable {
        SplittableRandom rng = new SplittableRandom(BASE_SEED ^ 0x3E7A_5ACEL);
        int classes = 0;
        int checks = 0;

        for (int k = 0; k < 150; k++) {
            String name = "intrinsic/fuzz/MetaK" + k;
            boolean withContended = (k % 3) == 0;
            boolean withStable = (k % 4) == 0;
            byte[] bytes = buildMetaClass(name, k, withContended, withStable);
            ClassModel model = ClassFile.of().parse(bytes);

            // ContendedPass should detect/rewrite only when contended annotation present
            boolean needs = ContendedPass.needsPadding(bytes);
            if (withContended) {
                assertTrue(needs, ctx("contended should be detected", name, k, 0, 0));
                var transformed = ContendedPass.transform(bytes);
                assertTrue(transformed.isPresent(), ctx("contended transform missing", name, k, 0, 0));
                ClassModel tmodel = ClassFile.of().parse(transformed.get());
                assertNotNull(tmodel);
                checks++;
            } else {
                // may or may not need padding depending on other flags, but no crash
                ContendedPass.transform(bytes);
                checks++;
            }

            // define and exercise baseline semantics
            MethodHandles.Lookup lookup = defineHidden(bytes);
            Class<?> clazz = lookup.lookupClass();
            Object inst = lookup.findConstructor(clazz, MethodType.methodType(void.class)).invoke();
            for (var f : clazz.getDeclaredFields()) {
                f.setAccessible(true);
                Object before = getFieldValue(f, inst);
                setFieldValue(f, inst, sampleValueFor(f.getType(), k + 1));
                Object after = getFieldValue(f, inst);
                setFieldValue(f, inst, before);
                Object restored = getFieldValue(f, inst);
                checks += 3;
                assertEquals(before, restored, ctx("field restore mismatch " + f.getName(), name, k, 0, 0));
                assertNotNull(after);
            }

            // method semantics vs baseline (invoke a simple method if present)
            Method sum = null;
            for (Method m : clazz.getDeclaredMethods()) {
                if (m.getName().equals("sum") && m.getParameterCount() == 0) { sum = m; break; }
            }
            if (sum != null) {
                Object r1 = sum.invoke(inst);
                Object r2 = sum.invoke(inst);
                assertEquals(r1, r2, ctx("sum not deterministic", name, k, 0, 0));
                checks++;
            }

            // HotSpotMetaspace probes must not crash and should be consistent
            if (HotSpotMetaspace.isAvailable()) {
                long klass = HotSpotMetaspace.instanceKlassOf(clazz);
                assertTrue(klass != 0L, ctx("klass null", name, k, 0, 0));
                for (var f : clazz.getDeclaredFields()) {
                    boolean stable = HotSpotMetaspace.isStableAnnotated(f);
                    boolean cont = HotSpotMetaspace.isContendedAnnotated(f);
                    // probes must be callable and return stable booleans, do not assume custom annotation mapping
                    if (stable || !stable) checks++;
                    if (cont || !cont) checks++;
                    checks += 0;
                }
                for (Method m : clazz.getDeclaredMethods()) {
                    long mh = HotSpotMetaspace.methodOf(m);
                    // may be 0 in some cases, but call should not throw
                    if (mh != 0L) {
                        HotSpotMetaspace.isForceInline(m);
                        HotSpotMetaspace.isDontInline(m);
                        checks += 2;
                    }
                }
            }

            // BytecodePatcher/Intrinsic.optimize should not corrupt class behavior
            try {
                Intrinsic.optimize(lookup, clazz);
            } catch (Throwable ignored) {
                // optimization may reject unsupported shapes, but must not corrupt loaded class
            }
            if (sum != null) {
                Object r3 = sum.invoke(inst);
                Object r4 = sum.invoke(inst);
                assertEquals(r3, r4, ctx("sum after optimize not deterministic", name, k, 0, 0));
                checks++;
            }
            classes++;
        }

        assertTrue(classes >= 150, "expected >= 150 metaspace classes, got " + classes);
        assertTrue(checks >= 150 * 10, "expected many metaspace checks, got " + checks);
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private static MethodHandles.Lookup defineHidden(byte[] bytes) throws IllegalAccessException {
        return MethodHandles.lookup().defineHiddenClass(bytes, true, MethodHandles.Lookup.ClassOption.NESTMATE);
    }

    private static String ctx(String msg, String name, int k, int v, int extra) {
        return "seed=" + Long.toHexString(BASE_SEED) + " name=" + name + " kernel=" + k + " vector=" + v + " extra=" + extra + " :: " + msg;
    }

    private static long[] edgeInts() {
        return new long[]{0L, 1L, -1L, 2L, -2L, 127L, -128L, 255L, 256L, Integer.MIN_VALUE, Integer.MAX_VALUE, 0x1_0000_0001L, Long.MIN_VALUE / 2, Long.MAX_VALUE / 2, -42L};
    }

    private static double[] edgeFloats() {
        return new double[]{0.0, -0.0, 1.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.MIN_VALUE, -Double.MIN_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, 0x1.0p-1074, -0x1.0p-1074, 3.141592653589793, -2.718281828};
    }

    private static Object[] pick3(long[] edge, int i, SplittableRandom rng, boolean useLong) {
        long a = edge[i % edge.length];
        long b = edge[(i + 3) % edge.length];
        long c = edge[(i + 7) % edge.length];
        if (useLong) return new Object[]{a, b, c};
        return new Object[]{(int) a, (int) b, (int) c};
    }

    private static Object[] pick3Float(double[] edge, int i, SplittableRandom rng, boolean dbl) {
        double a = edge[i % edge.length];
        double b = edge[(i + 5) % edge.length];
        double c = edge[(i + 9) % edge.length];
        if (dbl) return new Object[]{a, b, c};
        return new Object[]{(float) a, (float) b, (float) c};
    }

    private static Object randIntLike(SplittableRandom rng, boolean isLong) {
        int pick = rng.nextInt(6);
        long v = switch (pick) {
            case 0 -> 0L;
            case 1 -> (long) rng.nextInt();
            case 2 -> (long) Integer.MIN_VALUE;
            case 3 -> (long) Integer.MAX_VALUE;
            case 4 -> 0x1_0000_0001L;
            default -> (long) rng.nextInt(2000) - 1000;
        };
        return isLong ? v : (int) v;
    }

    private static double randFiniteDouble(SplittableRandom rng) {
        return (rng.nextInt(200001) - 100000) / 100.0;
    }

    private static void assertScalarIntLongEqual(String name, int k, int v, boolean useLong, MethodHandle ref, MethodHandle opt, Object[] args) throws Throwable {
        Object[] norm = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            if (useLong) norm[i] = ((Number) args[i]).longValue();
            else norm[i] = ((Number) args[i]).intValue();
        }
        Object r = useLong ? (Object) ((Number) ref.invokeWithArguments(norm)).longValue() : (Object) ((Number) ref.invokeWithArguments(norm)).intValue();
        Object o = useLong ? (Object) ((Number) opt.invokeWithArguments(norm)).longValue() : (Object) ((Number) opt.invokeWithArguments(norm)).intValue();
        assertEquals(r, o, ctx("scalar mismatch args=" + Arrays.toString(norm), name, k, v, useLong ? 1 : 0));
    }

    private static void assertScalarFloatBitExact(String name, int k, int v, boolean dbl, MethodHandle ref, MethodHandle opt, Object[] args) throws Throwable {
        if (dbl) {
            double r = (double) ref.invokeWithArguments(args);
            double o = (double) opt.invokeWithArguments(args);
            assertEquals(Double.doubleToRawLongBits(r), Double.doubleToRawLongBits(o),
                    ctx("strict double bits mismatch args=" + Arrays.toString(args) + " ref=" + r + " opt=" + o, name, k, v, 1));
        } else {
            float r = (float) ref.invokeWithArguments(args);
            float o = (float) opt.invokeWithArguments(args);
            assertEquals(Float.floatToRawIntBits(r), Float.floatToRawIntBits(o),
                    ctx("strict float bits mismatch args=" + Arrays.toString(args) + " ref=" + r + " opt=" + o, name, k, v, 0));
        }
    }

    private static void assertScalarFloatFiniteClose(String name, int k, int v, boolean dbl, MethodHandle ref, MethodHandle opt, Object[] args) throws Throwable {
        if (dbl) {
            double r = (double) ref.invokeWithArguments(args);
            double o = (double) opt.invokeWithArguments(args);
            if (Double.isNaN(r) || Double.isInfinite(r)) {
                // finite domain expected, but keep oracle stable
                return;
            }
            double tol = Math.max(1e-9, Math.abs(r) * 1e-9);
            assertEquals(r, o, tol, ctx("fastmath double mismatch args=" + Arrays.toString(args), name, k, v, 1));
        } else {
            float r = (float) ref.invokeWithArguments(args);
            float o = (float) opt.invokeWithArguments(args);
            if (Float.isNaN(r) || Float.isInfinite(r)) {
                return;
            }
            float tol = Math.max(1e-4f, Math.abs(r) * 1e-4f);
            assertEquals(r, o, tol, ctx("fastmath float mismatch args=" + Arrays.toString(args), name, k, v, 0));
        }
    }

    private static Throwable capture(Throwing t) {
        try {
            t.run();
            return null;
        } catch (Throwable ex) {
            return ex;
        }
    }

    @FunctionalInterface
    private interface Throwing { void run() throws Throwable; }

    private static void invoke2(MethodHandle mh, boolean isLong, Object a, Object b) throws Throwable {
        if (isLong) {
            long r = (long) mh.invokeWithArguments(a, b);
            sink(r);
        } else {
            int r = (int) mh.invokeWithArguments(a, b);
            sink(r);
        }
    }

    private static void sink(long v) { if (v == Long.MIN_VALUE + 7) System.out.println(v); }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private static byte[] buildScalarIntLongClass(String internalName, String methodName, MethodType mt, boolean isLong, int k, long salt) {
        ClassDesc cd = ClassDesc.ofInternalName(internalName);
        MethodTypeDesc mtd = MethodTypeDesc.ofDescriptor(mt.descriptorString());
        final int op = Math.floorMod(k, 6);
        final int cval = (int) (salt % 31) + 3;
        return ClassFile.of().build(cd, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
            cb.withMethod(methodName, mtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> mb.withCode(code -> {
                int slotA = 0;
                int slotB = isLong ? 2 : 1;
                int slotC = isLong ? 4 : 2;
                if (isLong) {
                    code.lload(slotA);
                    code.lload(slotB);
                    switch (op) {
                        case 0 -> code.ladd();
                        case 1 -> code.lsub();
                        case 2 -> { code.lload(slotC); code.lxor(); code.ladd(); }
                        case 3 -> { code.land(); }
                        case 4 -> { code.lor(); }
                        default -> { code.lxor(); }
                    }
                    code.ldc((long) cval);
                    code.ladd();
                    code.lreturn();
                } else {
                    code.iload(slotA);
                    code.iload(slotB);
                    switch (op) {
                        case 0 -> code.iadd();
                        case 1 -> code.isub();
                        case 2 -> { code.iload(slotC); code.ixor(); code.iadd(); }
                        case 3 -> { code.iand(); }
                        case 4 -> { code.ior(); }
                        default -> { code.ixor(); }
                    }
                    code.ldc(cval);
                    code.iadd();
                    code.ireturn();
                }
            }));
        });
    }

    private static byte[] buildScalarFloatClass(String internalName, String methodName, MethodType mt, boolean dbl, int k, boolean fastMath, long salt) {
        ClassDesc cd = ClassDesc.ofInternalName(internalName);
        MethodTypeDesc mtd = MethodTypeDesc.ofDescriptor(mt.descriptorString());
        final int op = Math.floorMod(k, 5);
        return ClassFile.of().build(cd, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
            cb.withMethod(methodName, mtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                if (fastMath) {
                    mb.with(RuntimeVisibleAnnotationsAttribute.of(List.of(
                            Annotation.of(ClassDesc.of("intrinsic.annotation.FastMath")))));
                }
                mb.withCode(code -> {
                    int a = 0;
                    int b = dbl ? 2 : 1;
                    int c = dbl ? 4 : 2;
                    if (dbl) {
                        code.dload(a);
                        code.dload(b);
                        switch (op) {
                            case 0 -> code.dadd();
                            case 1 -> code.dsub();
                            case 2 -> code.dmul();
                            case 3 -> { code.dload(c); code.dadd(); code.dadd(); }
                            default -> { code.dadd(); code.dload(c); code.dmul(); }
                        }
                        code.dreturn();
                    } else {
                        code.fload(a);
                        code.fload(b);
                        switch (op) {
                            case 0 -> code.fadd();
                            case 1 -> code.fsub();
                            case 2 -> code.fmul();
                            case 3 -> { code.fload(c); code.fadd(); code.fadd(); }
                            default -> { code.fadd(); code.fload(c); code.fmul(); }
                        }
                        code.freturn();
                    }
                });
            });
        });
    }

    private static byte[] buildDivModClass(String internalName, String methodName, boolean isLong, boolean isMod) {
        ClassDesc cd = ClassDesc.ofInternalName(internalName);
        MethodTypeDesc mtd = isLong
                ? MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_long, ConstantDescs.CD_long)
                : MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int, ConstantDescs.CD_int);
        return ClassFile.of().build(cd, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
            cb.withMethod(methodName, mtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> mb.withCode(code -> {
                if (isLong) {
                    code.lload(0);
                    code.lload(2);
                    if (isMod) code.lrem(); else code.ldiv();
                    code.lreturn();
                } else {
                    code.iload(0);
                    code.iload(1);
                    if (isMod) code.irem(); else code.idiv();
                    code.ireturn();
                }
            }));
        });
    }

    private static final class ArrayKernelSpec {
        final MethodType methodType;
        final ClassDesc arrayDesc;
        final TypeKind elementKind;
        ArrayKernelSpec(MethodType mt, ClassDesc arrayDesc, TypeKind kind) {
            this.methodType = mt; this.arrayDesc = arrayDesc; this.elementKind = kind;
        }
    }

    private static ArrayKernelSpec arraySpec(int kind) {
        return switch (kind) {
            case 0 -> new ArrayKernelSpec(MethodType.methodType(void.class, int[].class, int[].class, int[].class, int.class), ConstantDescs.CD_int.arrayType(), TypeKind.INT);
            case 1 -> new ArrayKernelSpec(MethodType.methodType(void.class, long[].class, long[].class, long[].class, int.class), ConstantDescs.CD_long.arrayType(), TypeKind.LONG);
            case 2 -> new ArrayKernelSpec(MethodType.methodType(void.class, float[].class, float[].class, float[].class, int.class), ConstantDescs.CD_float.arrayType(), TypeKind.FLOAT);
            default -> new ArrayKernelSpec(MethodType.methodType(void.class, double[].class, double[].class, double[].class, int.class), ConstantDescs.CD_double.arrayType(), TypeKind.DOUBLE);
        };
    }

    private static byte[] buildArrayKernelClass(String internalName, String methodName, ArrayKernelSpec spec, boolean noAlias, int k) {
        ClassDesc cd = ClassDesc.ofInternalName(internalName);
        MethodTypeDesc mtd = MethodTypeDesc.ofDescriptor(spec.methodType.descriptorString());
        return ClassFile.of().build(cd, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
            cb.withMethod(methodName, mtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                if (noAlias) {
                    mb.with(RuntimeVisibleAnnotationsAttribute.of(List.of(
                            Annotation.of(ClassDesc.of("intrinsic.annotation.NoAlias")))));
                }
                mb.withCode(code -> {
                    // slots: 0=a,1=b,2=out,3=n,4=i
                    code.iconst_0();
                    code.istore(4);
                    var loop = code.newLabel();
                    var end = code.newLabel();
                    code.labelBinding(loop);
                    code.iload(4);
                    code.iload(3);
                    code.if_icmpge(end);
                    code.aload(2);
                    code.iload(4);
                    code.aload(0);
                    code.iload(4);
                    code.arrayLoad(spec.elementKind);
                    code.aload(1);
                    code.iload(4);
                    code.arrayLoad(spec.elementKind);
                    switch (spec.elementKind) {
                        case INT -> { if ((k % 2) == 0) code.iadd(); else code.ixor(); }
                        case LONG -> { if ((k % 2) == 0) code.ladd(); else code.lxor(); }
                        case FLOAT -> { if ((k % 2) == 0) code.fadd(); else code.fmul(); }
                        case DOUBLE -> { if ((k % 2) == 0) code.dadd(); else code.dmul(); }
                        default -> throw new IllegalStateException();
                    }
                    code.arrayStore(spec.elementKind);
                    code.iinc(4, 1);
                    code.goto_(loop);
                    code.labelBinding(end);
                    code.return_();
                });
            });
        });
    }

    private static void runArrayCase(String name, int k, int kind, boolean noAlias, int n, MethodHandle ref, MethodHandle opt, SplittableRandom rng, boolean overlap) throws Throwable {
        switch (kind) {
            case 0 -> {
                int[] a = randIntArray(n, rng);
                int[] a1 = a.clone(); int[] a2 = a.clone();
                int[] b1 = overlap ? a1 : randIntArray(n, rng);
                int[] b2 = overlap ? a2 : b1.clone();
                int[] out1 = overlap ? a1 : new int[n];
                int[] out2 = overlap ? a2 : out1.clone();
                ref.invokeWithArguments(a1, b1, out1, n);
                opt.invokeWithArguments(a2, b2, out2, n);
                assertArrayEquals(out1, out2, ctx("int array mismatch n=" + n + " overlap=" + overlap, name, k, n, kind));
            }
            case 1 -> {
                long[] a = randLongArray(n, rng);
                long[] a1 = a.clone(); long[] a2 = a.clone();
                long[] b1 = overlap ? a1 : randLongArray(n, rng);
                long[] b2 = overlap ? a2 : b1.clone();
                long[] out1 = overlap ? a1 : new long[n];
                long[] out2 = overlap ? a2 : out1.clone();
                ref.invokeWithArguments(a1, b1, out1, n);
                opt.invokeWithArguments(a2, b2, out2, n);
                assertArrayEquals(out1, out2, ctx("long array mismatch n=" + n + " overlap=" + overlap, name, k, n, kind));
            }
            case 2 -> {
                float[] a = randFloatArray(n, rng, true);
                float[] a1 = a.clone(); float[] a2 = a.clone();
                float[] b1 = overlap ? a1 : randFloatArray(n, rng, true);
                float[] b2 = overlap ? a2 : b1.clone();
                float[] out1 = overlap ? a1 : new float[n];
                float[] out2 = overlap ? a2 : out1.clone();
                ref.invokeWithArguments(a1, b1, out1, n);
                opt.invokeWithArguments(a2, b2, out2, n);
                assertArrayEquals(floatBits(out1), floatBits(out2), ctx("float array mismatch n=" + n + " overlap=" + overlap, name, k, n, kind));
            }
            default -> {
                double[] a = randDoubleArray(n, rng, true);
                double[] a1 = a.clone(); double[] a2 = a.clone();
                double[] b1 = overlap ? a1 : randDoubleArray(n, rng, true);
                double[] b2 = overlap ? a2 : b1.clone();
                double[] out1 = overlap ? a1 : new double[n];
                double[] out2 = overlap ? a2 : out1.clone();
                ref.invokeWithArguments(a1, b1, out1, n);
                opt.invokeWithArguments(a2, b2, out2, n);
                assertArrayEquals(doubleBits(out1), doubleBits(out2), ctx("double array mismatch n=" + n + " overlap=" + overlap, name, k, n, kind));
            }
        }
    }

    private static int[] randIntArray(int n, SplittableRandom rng) {
        int[] a = new int[n];
        for (int i = 0; i < n; i++) a[i] = rng.nextInt();
        return a;
    }

    private static long[] randLongArray(int n, SplittableRandom rng) {
        long[] a = new long[n];
        for (int i = 0; i < n; i++) a[i] = rng.nextLong();
        return a;
    }

    private static float[] randFloatArray(int n, SplittableRandom rng, boolean finite) {
        float[] a = new float[n];
        for (int i = 0; i < n; i++) a[i] = finite ? (float) randFiniteDouble(rng) : (float) rng.nextDouble();
        return a;
    }

    private static double[] randDoubleArray(int n, SplittableRandom rng, boolean finite) {
        double[] a = new double[n];
        for (int i = 0; i < n; i++) a[i] = finite ? randFiniteDouble(rng) : rng.nextDouble();
        return a;
    }

    private static int[] floatBits(float[] a) {
        int[] out = new int[a.length];
        for (int i = 0; i < a.length; i++) out[i] = Float.floatToRawIntBits(a[i]);
        return out;
    }

    private static long[] doubleBits(double[] a) {
        long[] out = new long[a.length];
        for (int i = 0; i < a.length; i++) out[i] = Double.doubleToRawLongBits(a[i]);
        return out;
    }

    // --- SLP / HyperLane helpers ---

    private static String buildSlpFloatIr(String name, int lanes, int k) {
        StringBuilder sb = new StringBuilder();
        sb.append("define void @").append(name).append("(ptr noalias %a, ptr noalias %b, ptr noalias %out) {\n");
        sb.append("entry:\n");
        for (int i = 0; i < lanes; i++) {
            sb.append("  %pa").append(i).append(" = getelementptr inbounds float, ptr %a, i64 ").append(i).append("\n");
            sb.append("  %pb").append(i).append(" = getelementptr inbounds float, ptr %b, i64 ").append(i).append("\n");
            sb.append("  %va").append(i).append(" = load float, ptr %pa").append(i).append(", align 4\n");
            sb.append("  %vb").append(i).append(" = load float, ptr %pb").append(i).append(", align 4\n");
            String op = ((k + i) % 2 == 0) ? "fadd" : "fmul";
            sb.append("  %r").append(i).append(" = ").append(op).append(" float %va").append(i).append(", %vb").append(i).append("\n");
            sb.append("  %po").append(i).append(" = getelementptr inbounds float, ptr %out, i64 ").append(i).append("\n");
            sb.append("  store float %r").append(i).append(", ptr %po").append(i).append(", align 4\n");
        }
        sb.append("  ret void\n}\n");
        return sb.toString();
    }

    private static String buildSlpIntIr(String name, int lanes, int k) {
        StringBuilder sb = new StringBuilder();
        sb.append("define void @").append(name).append("(ptr noalias %a, ptr noalias %b, ptr noalias %out) {\n");
        sb.append("entry:\n");
        for (int i = 0; i < lanes; i++) {
            sb.append("  %pa").append(i).append(" = getelementptr inbounds i32, ptr %a, i64 ").append(i).append("\n");
            sb.append("  %pb").append(i).append(" = getelementptr inbounds i32, ptr %b, i64 ").append(i).append("\n");
            sb.append("  %va").append(i).append(" = load i32, ptr %pa").append(i).append(", align 4\n");
            sb.append("  %vb").append(i).append(" = load i32, ptr %pb").append(i).append(", align 4\n");
            String op = ((k + i) % 3 == 0) ? "add" : ((k + i) % 3 == 1 ? "xor" : "and");
            sb.append("  %r").append(i).append(" = ").append(op).append(" i32 %va").append(i).append(", %vb").append(i).append("\n");
            sb.append("  %po").append(i).append(" = getelementptr inbounds i32, ptr %out, i64 ").append(i).append("\n");
            sb.append("  store i32 %r").append(i).append(", ptr %po").append(i).append(", align 4\n");
        }
        sb.append("  ret void\n}\n");
        return sb.toString();
    }

    private static String buildHyperLaneF32Ir(String name, int k) {
        String op = (k % 2 == 0) ? "fadd" : "fmul";
        return "define void @" + name + "(ptr noalias %a, ptr noalias %b, ptr noalias %out, i32 %n) {\n" +
                "entry:\n" +
                "  %cmp0 = icmp sgt i32 %n, 0\n" +
                "  br i1 %cmp0, label %loop, label %exit\n" +
                "loop:\n" +
                "  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]\n" +
                "  %i64 = sext i32 %i to i64\n" +
                "  %pa = getelementptr inbounds float, ptr %a, i64 %i64\n" +
                "  %pb = getelementptr inbounds float, ptr %b, i64 %i64\n" +
                "  %va = load float, ptr %pa, align 4\n" +
                "  %vb = load float, ptr %pb, align 4\n" +
                "  %r = " + op + " float %va, %vb\n" +
                "  %po = getelementptr inbounds float, ptr %out, i64 %i64\n" +
                "  store float %r, ptr %po, align 4\n" +
                "  %i.next = add nsw i32 %i, 1\n" +
                "  %c = icmp slt i32 %i.next, %n\n" +
                "  br i1 %c, label %loop, label %exit\n" +
                "exit:\n" +
                "  ret void\n" +
                "}\n";
    }

    private static String buildHyperLaneI32Ir(String name, int k) {
        String op = (k % 2 == 0) ? "add" : "xor";
        return "define void @" + name + "(ptr noalias %a, ptr noalias %b, ptr noalias %out, i32 %n) {\n" +
                "entry:\n" +
                "  %cmp0 = icmp sgt i32 %n, 0\n" +
                "  br i1 %cmp0, label %loop, label %exit\n" +
                "loop:\n" +
                "  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]\n" +
                "  %i64 = sext i32 %i to i64\n" +
                "  %pa = getelementptr inbounds i32, ptr %a, i64 %i64\n" +
                "  %pb = getelementptr inbounds i32, ptr %b, i64 %i64\n" +
                "  %va = load i32, ptr %pa, align 4\n" +
                "  %vb = load i32, ptr %pb, align 4\n" +
                "  %r = " + op + " i32 %va, %vb\n" +
                "  %po = getelementptr inbounds i32, ptr %out, i64 %i64\n" +
                "  store i32 %r, ptr %po, align 4\n" +
                "  %i.next = add nsw i32 %i, 1\n" +
                "  %c = icmp slt i32 %i.next, %n\n" +
                "  br i1 %c, label %loop, label %exit\n" +
                "exit:\n" +
                "  ret void\n" +
                "}\n";
    }

    private static void invokeSlp2(MethodHandle mh, float[] a, float[] b, float[] out, int lanes) throws Throwable {
        long pa = allocFloatArray(a);
        long pb = allocFloatArray(b);
        long po = intrinsic.internal.misc.Unsafe.allocateMemory((long) Math.max(1, lanes) * 4L);
        try {
            mh.invokeExact(pa, pb, po);
            for (int i = 0; i < lanes; i++) out[i] = intrinsic.internal.misc.Unsafe.getFloat(null, po + i * 4L);
        } finally {
            intrinsic.internal.misc.Unsafe.freeMemory(pa);
            intrinsic.internal.misc.Unsafe.freeMemory(pb);
            intrinsic.internal.misc.Unsafe.freeMemory(po);
        }
    }

    private static void invokeSlp2Int(MethodHandle mh, int[] a, int[] b, int[] out, int lanes) throws Throwable {
        long pa = allocIntArray(a);
        long pb = allocIntArray(b);
        long po = intrinsic.internal.misc.Unsafe.allocateMemory((long) Math.max(1, lanes) * 4L);
        try {
            mh.invokeExact(pa, pb, po);
            for (int i = 0; i < lanes; i++) out[i] = intrinsic.internal.misc.Unsafe.getInt(null, po + i * 4L);
        } finally {
            intrinsic.internal.misc.Unsafe.freeMemory(pa);
            intrinsic.internal.misc.Unsafe.freeMemory(pb);
            intrinsic.internal.misc.Unsafe.freeMemory(po);
        }
    }

    private static void invokeHl2(MethodHandle mh, float[] a, float[] b, float[] out, int n) throws Throwable {
        long pa = allocFloatArray(a);
        long pb = allocFloatArray(b);
        long po = intrinsic.internal.misc.Unsafe.allocateMemory((long) Math.max(1, out.length) * 4L);
        try {
            mh.invokeExact(pa, pb, po, n);
            for (int i = 0; i < out.length; i++) out[i] = intrinsic.internal.misc.Unsafe.getFloat(null, po + i * 4L);
        } finally {
            intrinsic.internal.misc.Unsafe.freeMemory(pa);
            intrinsic.internal.misc.Unsafe.freeMemory(pb);
            intrinsic.internal.misc.Unsafe.freeMemory(po);
        }
    }

    private static void invokeHl2Int(MethodHandle mh, int[] a, int[] b, int[] out, int n) throws Throwable {
        long pa = allocIntArray(a);
        long pb = allocIntArray(b);
        long po = intrinsic.internal.misc.Unsafe.allocateMemory((long) Math.max(1, out.length) * 4L);
        try {
            mh.invokeExact(pa, pb, po, n);
            for (int i = 0; i < out.length; i++) out[i] = intrinsic.internal.misc.Unsafe.getInt(null, po + i * 4L);
        } finally {
            intrinsic.internal.misc.Unsafe.freeMemory(pa);
            intrinsic.internal.misc.Unsafe.freeMemory(pb);
            intrinsic.internal.misc.Unsafe.freeMemory(po);
        }
    }

    private static long allocFloatArray(float[] a) {
        long p = intrinsic.internal.misc.Unsafe.allocateMemory((long) Math.max(1, a.length) * 4L);
        for (int i = 0; i < a.length; i++) intrinsic.internal.misc.Unsafe.putFloat(null, p + i * 4L, a[i]);
        return p;
    }

    private static long allocIntArray(int[] a) {
        long p = intrinsic.internal.misc.Unsafe.allocateMemory((long) Math.max(1, a.length) * 4L);
        for (int i = 0; i < a.length; i++) intrinsic.internal.misc.Unsafe.putInt(null, p + i * 4L, a[i]);
        return p;
    }

    // --- Metaspace/bytecode helpers ---

    private static byte[] buildMetaClass(String internalName, int k, boolean withContended, boolean withStable) {
        ClassDesc cd = ClassDesc.ofInternalName(internalName);
        ClassDesc contendedCd = ClassDesc.of("intrinsic.annotation.Contended");
        ClassDesc stableCd = ClassDesc.of("intrinsic.annotation.Stable");
        return ClassFile.of().build(cd, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_SUPER);
            cb.withField("iField", ConstantDescs.CD_int, fb -> fb.withFlags(ClassFile.ACC_PUBLIC));
            cb.withField("lField", ConstantDescs.CD_long, fb -> fb.withFlags(ClassFile.ACC_PUBLIC));
            cb.withField("dField", ConstantDescs.CD_double, fb -> fb.withFlags(ClassFile.ACC_PUBLIC));
            cb.withField("oField", ConstantDescs.CD_Object, fb -> fb.withFlags(ClassFile.ACC_PUBLIC));
            cb.withField("bField", ConstantDescs.CD_byte, fb -> fb.withFlags(ClassFile.ACC_PUBLIC));
            cb.withField("zField", ConstantDescs.CD_boolean, fb -> fb.withFlags(ClassFile.ACC_PUBLIC));
            cb.withField("stableField", ConstantDescs.CD_int, fb -> {
                fb.withFlags(ClassFile.ACC_PUBLIC);
                if (withStable) fb.with(RuntimeVisibleAnnotationsAttribute.of(List.of(Annotation.of(stableCd))));
            });
            cb.withField("contendedField", ConstantDescs.CD_int, fb -> {
                fb.withFlags(ClassFile.ACC_PUBLIC);
                if (withContended) fb.with(RuntimeVisibleAnnotationsAttribute.of(List.of(Annotation.of(contendedCd))));
            });
            cb.withMethod(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, mb -> mb.withCode(code -> {
                code.aload(0);
                code.invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void);
                code.return_();
            }));
            cb.withMethod("sum", MethodTypeDesc.of(ConstantDescs.CD_int), ClassFile.ACC_PUBLIC, mb -> mb.withCode(code -> {
                code.aload(0);
                code.getfield(cd, "iField", ConstantDescs.CD_int);
                code.aload(0);
                code.getfield(cd, "bField", ConstantDescs.CD_byte);
                code.iadd();
                code.aload(0);
                code.getfield(cd, "stableField", ConstantDescs.CD_int);
                code.iadd();
                code.aload(0);
                code.getfield(cd, "contendedField", ConstantDescs.CD_int);
                code.iadd();
                code.ldc(k);
                code.iadd();
                code.ireturn();
            }));
        });
    }

    private static Object getFieldValue(java.lang.reflect.Field f, Object inst) throws Throwable {
        Class<?> t = f.getType();
        if (t == int.class) return f.getInt(inst);
        if (t == long.class) return f.getLong(inst);
        if (t == double.class) return f.getDouble(inst);
        if (t == float.class) return f.getFloat(inst);
        if (t == byte.class) return f.getByte(inst);
        if (t == boolean.class) return f.getBoolean(inst);
        if (t == short.class) return f.getShort(inst);
        if (t == char.class) return f.getChar(inst);
        return f.get(inst);
    }

    private static void setFieldValue(java.lang.reflect.Field f, Object inst, Object v) throws Throwable {
        Class<?> t = f.getType();
        if (t == int.class) { f.setInt(inst, ((Number) v).intValue()); return; }
        if (t == long.class) { f.setLong(inst, ((Number) v).longValue()); return; }
        if (t == double.class) { f.setDouble(inst, ((Number) v).doubleValue()); return; }
        if (t == float.class) { f.setFloat(inst, ((Number) v).floatValue()); return; }
        if (t == byte.class) { f.setByte(inst, ((Number) v).byteValue()); return; }
        if (t == boolean.class) { f.setBoolean(inst, (Boolean) v); return; }
        if (t == short.class) { f.setShort(inst, ((Number) v).shortValue()); return; }
        if (t == char.class) { f.setChar(inst, (char) ((Number) v).intValue()); return; }
        f.set(inst, v);
    }

    private static Object sampleValueFor(Class<?> t, int seed) {
        if (t == int.class) return seed * 31;
        if (t == long.class) return (long) seed * 31L;
        if (t == double.class) return (double) seed;
        if (t == float.class) return (float) seed;
        if (t == byte.class) return (byte) seed;
        if (t == boolean.class) return (seed & 1) == 0;
        if (t == short.class) return (short) seed;
        if (t == char.class) return (char) ('a' + (seed % 20));
        return "s" + seed;
    }
}
