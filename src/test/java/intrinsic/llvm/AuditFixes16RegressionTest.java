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

import intrinsic.llvm.LlvmIr.AtomicOrdering;
import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.Gep;
import intrinsic.llvm.LlvmIr.ICmp;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrTerminator;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.OpFlags;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.pass.IndVarSimplifyPass;
import intrinsic.llvm.pass.PassPipelineScheduler;
import intrinsic.llvm.pass.PassPipelineScheduler.ScheduleResult;
import intrinsic.llvm.pass.PassPipelineScheduler.ScheduledPass;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditFixes16RegressionTest {

    // --- 1. IndVarSimplifyPass rejects non-linear recurrences on countdown reversal ---

    @Test
    void countdownNonLinearAddRecurrencePreservesOrderAndResult() {
        List<IrParam> params = List.of(new IrParam(IrType.PTR, "%arr"));
        IrBlock entry = new IrBlock("entry", List.of(), List.of(), new Br("header"));
        IrBlock header = new IrBlock(
                "header",
                List.of(
                        new IrPhi("%i", IrType.I32, List.of(
                                new IrIncoming(new IntConst(2L, IrType.I32), "entry"),
                                new IrIncoming(new Var("%dec", IrType.I32), "header"))),
                        new IrPhi("%acc", IrType.I32, List.of(
                                new IrIncoming(new IntConst(0L, IrType.I32), "entry"),
                                new IrIncoming(new Var("%next", IrType.I32), "header")))),
                List.of(
                        new BinOp("%dec", "sub", IrType.I32, new Var("%i", IrType.I32), new IntConst(1L, IrType.I32), OpFlags.NONE),
                        new Gep("%gep", 4, new Var("%arr", IrType.PTR), new Var("%dec", IrType.I32), OpFlags.NONE),
                        new Load("%v", IrType.I32, new Var("%gep", IrType.PTR), false, AtomicOrdering.NONE, 4),
                        new BinOp("%t", "add", IrType.I32, new Var("%acc", IrType.I32), new Var("%v", IrType.I32), OpFlags.NONE),
                        new BinOp("%next", "add", IrType.I32, new Var("%t", IrType.I32), new Var("%acc", IrType.I32), OpFlags.NONE),
                        new ICmp("%cond", "sgt", IrType.I32, new Var("%dec", IrType.I32), new IntConst(0L, IrType.I32), OpFlags.NONE)),
                new CondBr(new Var("%cond", IrType.I1), "header", "exit"));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(), new Ret(IrType.I32, new Var("%next", IrType.I32)));

        List<IrBlock> orig = List.of(entry, header, exit);
        List<IrBlock> simplified = IndVarSimplifyPass.simplify(orig, params, new HashMap<>());

        assertFalse(usesDirectForwardIndex(simplified),
                "Non-linear recurrence (%acc + %v) + %acc must not be reversed to forward %iv");
        int[] arr = {1, 2};
        assertEquals(5, evalIntLoop(orig, arr));
        assertEquals(5, evalIntLoop(simplified, arr));
    }

    @Test
    void countdownDoubledIntermediateAddRecurrencePreservesOrderAndResult() {
        List<IrParam> params = List.of(new IrParam(IrType.PTR, "%arr"));
        IrBlock entry = new IrBlock("entry", List.of(), List.of(), new Br("header"));
        IrBlock header = new IrBlock(
                "header",
                List.of(
                        new IrPhi("%i", IrType.I32, List.of(
                                new IrIncoming(new IntConst(2L, IrType.I32), "entry"),
                                new IrIncoming(new Var("%dec", IrType.I32), "header"))),
                        new IrPhi("%acc", IrType.I32, List.of(
                                new IrIncoming(new IntConst(0L, IrType.I32), "entry"),
                                new IrIncoming(new Var("%next", IrType.I32), "header")))),
                List.of(
                        new BinOp("%dec", "sub", IrType.I32, new Var("%i", IrType.I32), new IntConst(1L, IrType.I32), OpFlags.NONE),
                        new Gep("%gep", 4, new Var("%arr", IrType.PTR), new Var("%dec", IrType.I32), OpFlags.NONE),
                        new Load("%v", IrType.I32, new Var("%gep", IrType.PTR), false, AtomicOrdering.NONE, 4),
                        new BinOp("%t", "add", IrType.I32, new Var("%acc", IrType.I32), new Var("%v", IrType.I32), OpFlags.NONE),
                        new BinOp("%next", "add", IrType.I32, new Var("%t", IrType.I32), new Var("%t", IrType.I32), OpFlags.NONE),
                        new ICmp("%cond", "sgt", IrType.I32, new Var("%dec", IrType.I32), new IntConst(0L, IrType.I32), OpFlags.NONE)),
                new CondBr(new Var("%cond", IrType.I1), "header", "exit"));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(), new Ret(IrType.I32, new Var("%next", IrType.I32)));

        List<IrBlock> orig = List.of(entry, header, exit);
        List<IrBlock> simplified = IndVarSimplifyPass.simplify(orig, params, new HashMap<>());

        assertFalse(usesDirectForwardIndex(simplified),
                "Non-linear recurrence %t + %t must not be reversed to forward %iv");
        int[] arr = {1, 2};
        assertEquals(10, evalIntLoop(orig, arr));
        assertEquals(10, evalIntLoop(simplified, arr));
    }

    @Test
    void countdownNonLinearXorRecurrencePreservesOrderAndResult() {
        List<IrParam> params = List.of(new IrParam(IrType.PTR, "%arr"));
        IrBlock entry = new IrBlock("entry", List.of(), List.of(), new Br("header"));
        IrBlock header = new IrBlock(
                "header",
                List.of(
                        new IrPhi("%i", IrType.I32, List.of(
                                new IrIncoming(new IntConst(3L, IrType.I32), "entry"),
                                new IrIncoming(new Var("%dec", IrType.I32), "header"))),
                        new IrPhi("%acc", IrType.I32, List.of(
                                new IrIncoming(new IntConst(0L, IrType.I32), "entry"),
                                new IrIncoming(new Var("%next", IrType.I32), "header")))),
                List.of(
                        new BinOp("%dec", "sub", IrType.I32, new Var("%i", IrType.I32), new IntConst(1L, IrType.I32), OpFlags.NONE),
                        new Gep("%gep", 4, new Var("%arr", IrType.PTR), new Var("%dec", IrType.I32), OpFlags.NONE),
                        new Load("%v", IrType.I32, new Var("%gep", IrType.PTR), false, AtomicOrdering.NONE, 4),
                        new BinOp("%t", "xor", IrType.I32, new Var("%acc", IrType.I32), new Var("%v", IrType.I32), OpFlags.NONE),
                        new BinOp("%next", "xor", IrType.I32, new Var("%t", IrType.I32), new Var("%acc", IrType.I32), OpFlags.NONE),
                        new ICmp("%cond", "sgt", IrType.I32, new Var("%dec", IrType.I32), new IntConst(0L, IrType.I32), OpFlags.NONE)),
                new CondBr(new Var("%cond", IrType.I1), "header", "exit"));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(), new Ret(IrType.I32, new Var("%next", IrType.I32)));

        List<IrBlock> orig = List.of(entry, header, exit);
        List<IrBlock> simplified = IndVarSimplifyPass.simplify(orig, params, new HashMap<>());

        assertFalse(usesDirectForwardIndex(simplified),
                "Non-linear recurrence (%acc ^ %v) ^ %acc must not be reversed to forward %iv");
        int[] arr = {10, 20, 30};
        assertEquals(10, evalIntLoop(orig, arr));
        assertEquals(10, evalIntLoop(simplified, arr));
    }

    // --- 2. IndVarSimplifyPass rejects reversal when non-backedge loop defs escape ---

    @Test
    void countdownWithLiveOutAccumulatorPhiPreservesOrderAndResult() {
        List<IrParam> params = List.of(new IrParam(IrType.PTR, "%arr"));
        IrBlock entry = new IrBlock("entry", List.of(), List.of(), new Br("header"));
        IrBlock header = new IrBlock(
                "header",
                List.of(
                        new IrPhi("%i", IrType.I32, List.of(
                                new IrIncoming(new IntConst(2L, IrType.I32), "entry"),
                                new IrIncoming(new Var("%dec", IrType.I32), "header"))),
                        new IrPhi("%acc", IrType.I32, List.of(
                                new IrIncoming(new IntConst(0L, IrType.I32), "entry"),
                                new IrIncoming(new Var("%next", IrType.I32), "header")))),
                List.of(
                        new BinOp("%dec", "sub", IrType.I32, new Var("%i", IrType.I32), new IntConst(1L, IrType.I32), OpFlags.NONE),
                        new Gep("%gep", 4, new Var("%arr", IrType.PTR), new Var("%dec", IrType.I32), OpFlags.NONE),
                        new Load("%v", IrType.I32, new Var("%gep", IrType.PTR), false, AtomicOrdering.NONE, 4),
                        new BinOp("%next", "add", IrType.I32, new Var("%acc", IrType.I32), new Var("%v", IrType.I32), OpFlags.NONE),
                        new ICmp("%cond", "sgt", IrType.I32, new Var("%dec", IrType.I32), new IntConst(0L, IrType.I32), OpFlags.NONE)),
                new CondBr(new Var("%cond", IrType.I1), "header", "exit"));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(), new Ret(IrType.I32, new Var("%acc", IrType.I32)));

        List<IrBlock> orig = List.of(entry, header, exit);
        List<IrBlock> simplified = IndVarSimplifyPass.simplify(orig, params, new HashMap<>());

        assertFalse(usesDirectForwardIndex(simplified),
                "Countdown loop with live-out %acc must not be reversed to forward %iv");
        int[] arr = {10, 20};
        assertEquals(20, evalIntLoop(orig, arr));
        assertEquals(20, evalIntLoop(simplified, arr));
    }

    @Test
    void countdownWithLiveOutLoadPreservesOrderAndResult() {
        List<IrParam> params = List.of(new IrParam(IrType.PTR, "%arr"));
        IrBlock entry = new IrBlock("entry", List.of(), List.of(), new Br("header"));
        IrBlock header = new IrBlock(
                "header",
                List.of(
                        new IrPhi("%i", IrType.I32, List.of(
                                new IrIncoming(new IntConst(2L, IrType.I32), "entry"),
                                new IrIncoming(new Var("%dec", IrType.I32), "header"))),
                        new IrPhi("%acc", IrType.I32, List.of(
                                new IrIncoming(new IntConst(0L, IrType.I32), "entry"),
                                new IrIncoming(new Var("%next", IrType.I32), "header")))),
                List.of(
                        new BinOp("%dec", "sub", IrType.I32, new Var("%i", IrType.I32), new IntConst(1L, IrType.I32), OpFlags.NONE),
                        new Gep("%gep", 4, new Var("%arr", IrType.PTR), new Var("%dec", IrType.I32), OpFlags.NONE),
                        new Load("%v", IrType.I32, new Var("%gep", IrType.PTR), false, AtomicOrdering.NONE, 4),
                        new BinOp("%next", "add", IrType.I32, new Var("%acc", IrType.I32), new Var("%v", IrType.I32), OpFlags.NONE),
                        new ICmp("%cond", "sgt", IrType.I32, new Var("%dec", IrType.I32), new IntConst(0L, IrType.I32), OpFlags.NONE)),
                new CondBr(new Var("%cond", IrType.I1), "header", "exit"));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(), new Ret(IrType.I32, new Var("%v", IrType.I32)));

        List<IrBlock> orig = List.of(entry, header, exit);
        List<IrBlock> simplified = IndVarSimplifyPass.simplify(orig, params, new HashMap<>());

        assertFalse(usesDirectForwardIndex(simplified),
                "Countdown loop with live-out %v must not be reversed to forward %iv");
        int[] arr = {10, 20};
        assertEquals(10, evalIntLoop(orig, arr));
        assertEquals(10, evalIntLoop(simplified, arr));
    }

    @Test
    void countdownLinearReductionWithOnlyBackedgeLiveOutStillReverses() {
        List<IrParam> params = List.of(new IrParam(IrType.PTR, "%arr"));
        IrBlock entry = new IrBlock("entry", List.of(), List.of(), new Br("header"));
        IrBlock header = new IrBlock(
                "header",
                List.of(
                        new IrPhi("%i", IrType.I32, List.of(
                                new IrIncoming(new IntConst(2L, IrType.I32), "entry"),
                                new IrIncoming(new Var("%dec", IrType.I32), "header"))),
                        new IrPhi("%acc", IrType.I32, List.of(
                                new IrIncoming(new IntConst(0L, IrType.I32), "entry"),
                                new IrIncoming(new Var("%next", IrType.I32), "header")))),
                List.of(
                        new BinOp("%dec", "sub", IrType.I32, new Var("%i", IrType.I32), new IntConst(1L, IrType.I32), OpFlags.NONE),
                        new Gep("%gep", 4, new Var("%arr", IrType.PTR), new Var("%dec", IrType.I32), OpFlags.NONE),
                        new Load("%v", IrType.I32, new Var("%gep", IrType.PTR), false, AtomicOrdering.NONE, 4),
                        new BinOp("%next", "add", IrType.I32, new Var("%acc", IrType.I32), new Var("%v", IrType.I32), OpFlags.NONE),
                        new ICmp("%cond", "sgt", IrType.I32, new Var("%dec", IrType.I32), new IntConst(0L, IrType.I32), OpFlags.NONE)),
                new CondBr(new Var("%cond", IrType.I1), "header", "exit"));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(), new Ret(IrType.I32, new Var("%next", IrType.I32)));

        List<IrBlock> orig = List.of(entry, header, exit);
        List<IrBlock> simplified = IndVarSimplifyPass.simplify(orig, params, new HashMap<>());

        assertTrue(usesDirectForwardIndex(simplified),
                "Linear reduction with only %next live-out should still reverse to forward %iv");
        int[] arr = {10, 20};
        assertEquals(30, evalIntLoop(orig, arr));
        assertEquals(30, evalIntLoop(simplified, arr));
    }

    // --- 3. PassPipelineScheduler sets ASPECT_SSA on phi-only changes ---

    @Test
    void schedulerSetsAspectSsaOnPhiOnlyRewriteAndRerunsSsaPass() {
        List<IrBlock> before = List.of(
                new IrBlock("entry", List.of(), List.of(), new CondBr(new Var("%c", IrType.I1), "a", "b")),
                new IrBlock("a", List.of(), List.of(), new Br("merge")),
                new IrBlock("b", List.of(), List.of(), new Br("merge")),
                new IrBlock("merge",
                        List.of(new IrPhi("%p", IrType.I32, List.of(
                                new IrIncoming(new Var("%x", IrType.I32), "a"),
                                new IrIncoming(new Var("%y", IrType.I32), "b")))),
                        List.of(),
                        new Ret(IrType.I32, new Var("%p", IrType.I32))));

        List<IrBlock> after = List.of(
                before.get(0),
                before.get(1),
                before.get(2),
                new IrBlock("merge",
                        List.of(new IrPhi("%p", IrType.I32, List.of(
                                new IrIncoming(new Var("%x", IrType.I32), "a"),
                                new IrIncoming(new Var("%x", IrType.I32), "b")))),
                        List.of(),
                        new Ret(IrType.I32, new Var("%p", IrType.I32))));

        int mask = PassPipelineScheduler.computeChangeMask(before, Map.of(), after, Map.of());
        assertTrue((mask & PassPipelineScheduler.ASPECT_SSA) != 0,
                "Phi-only rewrite must set ASPECT_SSA in computeChangeMask");

        AtomicInteger phiPassRuns = new AtomicInteger();
        AtomicInteger ssaPassRuns = new AtomicInteger();
        ScheduledPass ssaFirst = new ScheduledPass(
                "ssaReader", 1, PassPipelineScheduler.ASPECT_SSA, false, false,
                (blocks, params, subst) -> {
                    ssaPassRuns.incrementAndGet();
                    return blocks;
                });
        ScheduledPass phiRewriter = new ScheduledPass(
                "phiRewriter", 2, PassPipelineScheduler.ASPECT_CFG, false, false,
                (blocks, params, subst) -> {
                    if (phiPassRuns.incrementAndGet() == 1) {
                        return after;
                    }
                    return blocks;
                });

        ScheduleResult result = PassPipelineScheduler.run(
                before, List.of(), new HashMap<>(), List.of(ssaFirst, phiRewriter));
        assertTrue(result.converged());
        assertEquals(2, ssaPassRuns.get(),
                "Pass reading only ASPECT_SSA must re-run after a phi-only rewrite");
    }

    private static boolean usesDirectForwardIndex(List<IrBlock> blocks) {
        for (IrBlock b : blocks) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Gep g && g.index() instanceof Var v && v.name().startsWith("%iv")
                        && !v.name().contains(".rem") && !v.name().contains(".drem")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int evalIntLoop(List<IrBlock> blocks, int[] arr) {
        Map<String, IrBlock> byLabel = new HashMap<>();
        for (IrBlock b : blocks) {
            byLabel.put(b.label(), b);
        }
        Map<String, Integer> env = new HashMap<>();
        String prev = null;
        String cur = blocks.get(0).label();
        for (int step = 0; step < 64; step++) {
            IrBlock block = byLabel.get(cur);
            Map<String, Integer> phiUpdates = new HashMap<>();
            for (IrPhi phi : block.phis()) {
                for (IrIncoming inc : phi.incomings()) {
                    if (inc.predLabel().equals(prev)) {
                        phiUpdates.put(phi.dest(), evalIntOp(inc.value(), env));
                        break;
                    }
                }
            }
            env.putAll(phiUpdates);
            for (IrInst inst : block.instructions()) {
                if (inst instanceof BinOp b) {
                    int l = evalIntOp(b.lhs(), env);
                    int r = evalIntOp(b.rhs(), env);
                    int v = switch (b.op()) {
                        case "add" -> l + r;
                        case "sub" -> l - r;
                        case "xor" -> l ^ r;
                        default -> throw new IllegalStateException("Unexpected op: " + b.op());
                    };
                    env.put(b.dest(), v);
                } else if (inst instanceof Gep g) {
                    env.put(g.dest(), evalIntOp(g.index(), env));
                } else if (inst instanceof Load ld) {
                    int idx = evalIntOp(ld.addr(), env);
                    env.put(ld.dest(), arr[idx]);
                } else if (inst instanceof ICmp c) {
                    int l = evalIntOp(c.lhs(), env);
                    int r = evalIntOp(c.rhs(), env);
                    boolean res = switch (c.pred()) {
                        case "sgt" -> l > r;
                        case "slt" -> l < r;
                        case "sge" -> l >= r;
                        default -> throw new IllegalStateException("Unexpected pred: " + c.pred());
                    };
                    env.put(c.dest(), res ? 1 : 0);
                } else {
                    throw new IllegalStateException("Unexpected inst: " + inst);
                }
            }
            IrTerminator term = block.terminator();
            if (term instanceof Br br) {
                prev = cur;
                cur = br.target();
            } else if (term instanceof CondBr cbr) {
                prev = cur;
                cur = evalIntOp(cbr.cond(), env) != 0 ? cbr.trueTarget() : cbr.falseTarget();
            } else if (term instanceof Ret ret) {
                return evalIntOp(ret.value(), env);
            } else {
                throw new IllegalStateException("Unexpected term: " + term);
            }
        }
        throw new IllegalStateException("Loop did not terminate");
    }

    private static int evalIntOp(IrOperand op, Map<String, Integer> env) {
        if (op instanceof IntConst ic) {
            return (int) ic.value();
        }
        if (op instanceof Var v) {
            return env.get(v.name());
        }
        throw new IllegalStateException("Unexpected operand: " + op);
    }
}
