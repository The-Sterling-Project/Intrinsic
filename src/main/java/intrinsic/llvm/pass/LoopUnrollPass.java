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
 *
 * -------------------------------------------------------------------------
 * Parts of this file are based on LLVM's code.
 *
 * The loop unrolling transformation comes from
 * llvm/lib/Transforms/Scalar/LoopUnrollPass.cpp and
 * llvm/lib/Transforms/Utils/LoopUnroll.cpp.
 *
 * Part of the LLVM Project, under the Apache License v2.0 with LLVM Exceptions.
 * See https://llvm.org/LICENSE.txt for license information.
 * SPDX-License-Identifier: Apache-2.0 WITH LLVM-exception
 */
package intrinsic.llvm.pass;

import intrinsic.eval.ProfitabilityModel;
import intrinsic.llvm.LlvmIr.Alloca;
import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.Call;
import intrinsic.llvm.LlvmIr.Cast;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.FCmp;
import intrinsic.llvm.LlvmIr.FNeg;
import intrinsic.llvm.LlvmIr.Freeze;
import intrinsic.llvm.LlvmIr.Gep;
import intrinsic.llvm.LlvmIr.ICmp;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrTerminator;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.SwitchCase;
import intrinsic.llvm.LlvmIr.Unreachable;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.pass.LoopRotatePass.NaturalLoop;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class LoopUnrollPass {
    private static final int MAX_TRIP_COUNT = 16;
    private static final int MAX_ITERATIONS = 4;

    private record UnrollCandidate(
            NaturalLoop loop,
            IrPhi ivPhi,
            IrOperand preheaderInit,
            IrOperand latchStepValue,
            String latchExitLabel,
            boolean headerIsTrueTarget,
            int tripCount
    ) {}

    private LoopUnrollPass() {
    }

    public static List<IrBlock> unroll(List<IrBlock> blocks) {
        if (blocks == null || blocks.size() < 2) {
            return blocks;
        }
        List<IrBlock> current = blocks;
        for (int round = 0; round < MAX_ITERATIONS; round++) {
            List<NaturalLoop> loops = LoopRotatePass.findNaturalLoops(current);
            boolean changed = false;
            for (int i = 0; i < loops.size(); i++) {
                NaturalLoop loop = loops.get(i);
                boolean nested = isNestedLoop(loop, loops, i);
                UnrollCandidate candidate = analyze(loop, current, nested);
                if (candidate == null) {
                    continue;
                }
                List<IrBlock> unrolled = tryUnroll(current, candidate);
                if (unrolled != null) {
                    current = unrolled;
                    changed = true;
                    break;
                }
            }
            if (!changed) {
                break;
            }
        }
        return current;
    }

    private static boolean isNestedLoop(NaturalLoop target, List<NaturalLoop> all, int selfIdx) {
        for (int i = 0; i < all.size(); i++) {
            if (i == selfIdx) {
                continue;
            }
            NaturalLoop other = all.get(i);
            if (!target.blocks().equals(other.blocks()) && target.blocks().containsAll(other.blocks())) {
                return true;
            }
        }
        return false;
    }

    private static UnrollCandidate analyze(NaturalLoop loop, List<IrBlock> blocks, boolean nested) {
        if (nested) {
            return null;
        }
        if (loop.outsidePreds().size() != 1) {
            return null;
        }
        String preheaderLabel = loop.outsidePreds().get(0);
        Map<String, IrBlock> byLabel = indexBlocks(blocks);
        IrBlock preheader = byLabel.get(preheaderLabel);
        IrBlock header = byLabel.get(loop.header());
        IrBlock latch = byLabel.get(loop.latch());
        if (preheader == null || header == null || latch == null) {
            return null;
        }
        if (!(preheader.terminator() instanceof Br preBr) || !preBr.target().equals(loop.header())) {
            return null;
        }
        if (!(latch.terminator() instanceof CondBr latchBr)) {
            return null;
        }
        boolean headerIsTrue = latchBr.trueTarget().equals(loop.header());
        boolean headerIsFalse = latchBr.falseTarget().equals(loop.header());
        if (headerIsTrue == headerIsFalse) {
            return null;
        }
        String exitLabel = headerIsTrue ? latchBr.falseTarget() : latchBr.trueTarget();
        if (!loop.exits().contains(exitLabel) || loop.blocks().contains(exitLabel)) {
            return null;
        }

        // Latch must be the sole exiting block
        for (String lbl : loop.blocks()) {
            IrBlock b = byLabel.get(lbl);
            if (b == null) {
                return null;
            }
            for (String succ : successors(b.terminator())) {
                if (!loop.blocks().contains(succ)) {
                    if (!lbl.equals(loop.latch()) || !succ.equals(exitLabel)) {
                        return null;
                    }
                }
            }
        }

        // No allocas in loop body
        for (String lbl : loop.blocks()) {
            IrBlock b = byLabel.get(lbl);
            if (b == null) continue;
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Alloca) {
                    return null;
                }
            }
        }

        // Canonical induction phi in header
        for (IrPhi phi : header.phis()) {
            UnrollCandidate c = tryAnalyzeIv(loop, blocks, byLabel, preheaderLabel, latch, latchBr, exitLabel, headerIsTrue, phi);
            if (c != null) {
                return c;
            }
        }
        return null;
    }

    private static UnrollCandidate tryAnalyzeIv(NaturalLoop loop, List<IrBlock> blocks,
                                                Map<String, IrBlock> byLabel,
                                                String preheaderLabel, IrBlock latch, CondBr latchBr,
                                                String exitLabel, boolean headerIsTrue,
                                                IrPhi ivPhi) {
        IrOperand init = incomingValue(ivPhi, preheaderLabel);
        IrOperand latchIncoming = incomingValue(ivPhi, loop.latch());
        if (!(init instanceof IntConst initConst) || !(latchIncoming instanceof Var stepVar)) {
            return null;
        }
        if (ivPhi.incomings().size() != 2) {
            return null;
        }

        BinOp stepInst = findDefBinOp(loop, byLabel, stepVar.name());
        if (stepInst == null || !stepInst.op().equals("add") || stepInst.type() != ivPhi.type()) {
            return null;
        }
        IrOperand stepLhs = IrPassContext.resolve(stepInst.lhs(), Map.of());
        IrOperand stepRhs = IrPassContext.resolve(stepInst.rhs(), Map.of());
        IntConst stepConst = null;
        if (stepLhs instanceof Var v && v.name().equals(ivPhi.dest()) && stepRhs instanceof IntConst c) {
            stepConst = c;
        } else if (stepRhs instanceof Var v && v.name().equals(ivPhi.dest()) && stepLhs instanceof IntConst c) {
            stepConst = c;
        } else {
            return null;
        }

        ICmp cmp = findLatchCmp(latch, latchBr.cond(), loop, byLabel);
        if (cmp == null) {
            return null;
        }
        IrOperand cmpLhs = IrPassContext.resolve(cmp.lhs(), Map.of());
        IrOperand cmpRhs = IrPassContext.resolve(cmp.rhs(), Map.of());

        boolean cmpUsesStep = false;
        boolean cmpUsesIv = false;
        IrOperand bound = null;
        String pred = cmp.pred();
        IrType cmpType = cmp.type();

        // Normalize to form (ivOrStep pred bound)
        if (isVar(cmpLhs, ivPhi.dest())) {
            cmpUsesIv = true;
            bound = cmpRhs;
        } else if (isVar(cmpLhs, stepVar.name())) {
            cmpUsesStep = true;
            bound = cmpRhs;
        } else if (isVar(cmpRhs, ivPhi.dest())) {
            cmpUsesIv = true;
            bound = cmpLhs;
            pred = swapPred(pred);
        } else if (isVar(cmpRhs, stepVar.name())) {
            cmpUsesStep = true;
            bound = cmpLhs;
            pred = swapPred(pred);
        } else {
            return null;
        }

        if (!(bound instanceof IntConst boundConst)) {
            return null;
        }
        if (!cmpUsesIv && !cmpUsesStep) {
            return null;
        }
        if (cmpType != ivPhi.type()) {
            return null;
        }

        int tripCount = computeTripCount(initConst, stepConst, pred, cmpType, boundConst, headerIsTrue, cmpUsesStep, ivPhi.type());
        if (tripCount < 1 || tripCount > MAX_TRIP_COUNT) {
            return null;
        }

        // Profitability check
        int bodyInstCount = countBodyInsts(loop, byLabel);
        int callerInstCount = countTotalInsts(blocks);
        boolean hasMemoryOps = hasMemoryOps(loop, byLabel);
        if (!ProfitabilityModel.shouldFullUnrollLoop(tripCount, bodyInstCount, callerInstCount, hasMemoryOps, false)) {
            return null;
        }

        return new UnrollCandidate(loop, ivPhi, initConst, latchIncoming, exitLabel, headerIsTrue, tripCount);
    }

    private static IrOperand incomingValue(IrPhi phi, String predLabel) {
        for (IrIncoming in : phi.incomings()) {
            if (in.predLabel().equals(predLabel)) {
                return in.value();
            }
        }
        return null;
    }

    private static boolean isVar(IrOperand op, String name) {
        return op instanceof Var v && v.name().equals(name);
    }

    private static String swapPred(String pred) {
        return switch (pred) {
            case "slt" -> "sgt";
            case "sle" -> "sge";
            case "sgt" -> "slt";
            case "sge" -> "sle";
            case "ult" -> "ugt";
            case "ule" -> "uge";
            case "ugt" -> "ult";
            case "uge" -> "ule";
            case "eq", "ne" -> pred;
            default -> pred;
        };
    }

    private static BinOp findDefBinOp(NaturalLoop loop, Map<String, IrBlock> byLabel, String name) {
        for (String lbl : loop.blocks()) {
            IrBlock b = byLabel.get(lbl);
            if (b == null) continue;
            for (IrInst inst : b.instructions()) {
                if (inst instanceof BinOp bin && bin.dest().equals(name)) {
                    return bin;
                }
            }
        }
        return null;
    }

    private static ICmp findLatchCmp(IrBlock latch, IrOperand cond, NaturalLoop loop, Map<String, IrBlock> byLabel) {
        if (!(cond instanceof Var condVar)) {
            return null;
        }
        for (IrInst inst : latch.instructions()) {
            if (inst instanceof ICmp cmp && cmp.dest().equals(condVar.name())) {
                return cmp;
            }
        }
        // fallback: search whole loop
        for (String lbl : loop.blocks()) {
            IrBlock b = byLabel.get(lbl);
            if (b == null) continue;
            for (IrInst inst : b.instructions()) {
                if (inst instanceof ICmp cmp && cmp.dest().equals(condVar.name())) {
                    return cmp;
                }
            }
        }
        return null;
    }

    private static int computeTripCount(IntConst initConst, IntConst stepConst, String pred,
                                        IrType cmpType, IntConst boundConst,
                                        boolean headerIsTrue, boolean cmpUsesStep, IrType ivType) {
        long iv = narrowToType(initConst.value(), ivType);
        long step = narrowToType(stepConst.value(), ivType);
        if (step == 0) {
            return -1;
        }
        for (int t = 0; t <= MAX_TRIP_COUNT; t++) {
            long next = narrowToType(iv + step, ivType);
            long compared = cmpUsesStep ? next : iv;
            boolean cond = FoldAndPropagatePass.evalICmp(pred, cmpType, compared, boundConst.value());
            boolean takesBackedge = headerIsTrue ? cond : !cond;
            if (!takesBackedge) {
                return t + 1;
            }
            iv = next;
        }
        return -1;
    }

    private static long narrowToType(long value, IrType type) {
        return switch (type) {
            case I1 -> (value & 1L) != 0 ? 1L : 0L;
            case I8 -> (byte) value;
            case I16 -> (short) value;
            case I32 -> (int) value;
            case I64 -> value;
            default -> value;
        };
    }

    private static int countBodyInsts(NaturalLoop loop, Map<String, IrBlock> byLabel) {
        int count = 0;
        for (String lbl : loop.blocks()) {
            IrBlock b = byLabel.get(lbl);
            if (b == null) continue;
            for (IrInst inst : b.instructions()) {
                if (!(inst instanceof Alloca)) {
                    count++;
                }
            }
            // count terminator as cheap control flow, exclude simple br
            if (b.terminator() instanceof CondBr || b.terminator() instanceof Switch) {
                count++;
            }
        }
        return count;
    }

    private static int countTotalInsts(List<IrBlock> blocks) {
        int count = 0;
        for (IrBlock b : blocks) {
            count += b.instructions().size();
        }
        return count;
    }

    private static boolean hasMemoryOps(NaturalLoop loop, Map<String, IrBlock> byLabel) {
        for (String lbl : loop.blocks()) {
            IrBlock b = byLabel.get(lbl);
            if (b == null) continue;
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Load || inst instanceof Store) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Map<String, IrBlock> indexBlocks(List<IrBlock> blocks) {
        Map<String, IrBlock> map = new LinkedHashMap<>();
        for (IrBlock b : blocks) {
            map.put(b.label(), b);
        }
        return map;
    }

    private static List<String> successors(IrTerminator term) {
        return switch (term) {
            case Br b -> List.of(b.target());
            case CondBr b -> List.of(b.trueTarget(), b.falseTarget());
            case Switch s -> {
                List<String> out = new ArrayList<>(s.cases().size() + 1);
                out.add(s.defaultTarget());
                for (SwitchCase c : s.cases()) {
                    out.add(c.target());
                }
                yield out;
            }
            case Ret ignored -> List.of();
            case Unreachable ignored -> List.of();
        };
    }


    private static List<IrBlock> tryUnroll(List<IrBlock> blocks, UnrollCandidate candidate) {
        NaturalLoop loop = candidate.loop();
        Map<String, IrBlock> byLabel = indexBlocks(blocks);
        IrBlock preheader = null;
        for (String pred : loop.outsidePreds()) {
            preheader = byLabel.get(pred);
            if (preheader != null) {
                break;
            }
        }
        IrBlock header = byLabel.get(loop.header());
        IrBlock latch = byLabel.get(loop.latch());
        IrBlock exitBlock = byLabel.get(candidate.latchExitLabel());
        if (preheader == null || header == null || latch == null || exitBlock == null) {
            return null;
        }

        List<IrBlock> loopBlocksInOrder = new ArrayList<>();
        for (IrBlock b : blocks) {
            if (loop.blocks().contains(b.label())) {
                loopBlocksInOrder.add(b);
            }
        }
        if (loopBlocksInOrder.isEmpty()) {
            return null;
        }

        Set<String> names = IrPassContext.collectNames(blocks);

        Set<String> loopDefs = new HashSet<>();
        for (IrBlock b : loopBlocksInOrder) {
            for (IrPhi phi : b.phis()) {
                loopDefs.add(phi.dest());
            }
            for (IrInst inst : b.instructions()) {
                String d = IrPassContext.destOf(inst);
                if (d != null) {
                    loopDefs.add(d);
                }
            }
        }

        List<List<IrBlock>> allIterBlocks = new ArrayList<>();
        String finalLatchLabel = null;
        Map<String, IrOperand> finalOperandMap = new HashMap<>();
        Map<String, IrOperand> prevOperandMap = null;

        for (int iter = 0; iter < candidate.tripCount(); iter++) {
            Map<String, IrOperand> iterOperandMap = new HashMap<>();
            Map<String, String> labelMap = new HashMap<>();
            Map<String, String> localValueMap = new HashMap<>();

            for (IrBlock b : loopBlocksInOrder) {
                labelMap.put(b.label(), IrPassContext.freshName(names, b.label() + ".u" + iter));
            }
            for (IrBlock b : loopBlocksInOrder) {
                for (IrPhi phi : b.phis()) {
                    localValueMap.put(phi.dest(), IrPassContext.freshName(names, phi.dest() + ".u" + iter));
                }
                for (IrInst inst : b.instructions()) {
                    String d = IrPassContext.destOf(inst);
                    if (d != null) {
                        localValueMap.put(d, IrPassContext.freshName(names, d + ".u" + iter));
                    }
                }
            }

            for (IrPhi phi : header.phis()) {
                if (iter == 0) {
                    IrOperand initVal = incomingValue(phi, preheader.label());
                    if (initVal == null) {
                        return null;
                    }
                    iterOperandMap.put(phi.dest(), initVal);
                } else {
                    IrOperand latchVal = incomingValue(phi, loop.latch());
                    if (latchVal == null) {
                        return null;
                    }
                    iterOperandMap.put(phi.dest(), remapOperand(latchVal, prevOperandMap, Map.of()));
                }
            }

            List<IrBlock> clonedIter = new ArrayList<>();
            for (IrBlock b : loopBlocksInOrder) {
                String newLabel = labelMap.get(b.label());
                List<IrPhi> newPhis = new ArrayList<>();
                if (!b.label().equals(loop.header())) {
                    for (IrPhi phi : b.phis()) {
                        List<IrIncoming> incomings = new ArrayList<>();
                        for (IrIncoming in : phi.incomings()) {
                            String mappedPred = labelMap.getOrDefault(in.predLabel(), in.predLabel());
                            IrOperand val = remapOperand(in.value(), iterOperandMap, localValueMap);
                            incomings.add(new IrIncoming(val, mappedPred));
                        }
                        String destName = localValueMap.get(phi.dest());
                        newPhis.add(new IrPhi(destName, phi.type(), incomings, phi.fastMathFlags()));
                        iterOperandMap.put(phi.dest(), new Var(destName, phi.type()));
                    }
                }

                List<IrInst> newInsts = new ArrayList<>();
                for (IrInst inst : b.instructions()) {
                    IrInst remapped = remapInstForUnroll(inst, iterOperandMap, localValueMap);
                    newInsts.add(remapped);
                    String d = IrPassContext.destOf(inst);
                    if (d != null) {
                        String nd = localValueMap.get(d);
                        if (nd != null) {
                            iterOperandMap.put(d, new Var(nd, instType(inst)));
                        }
                    }
                }

                IrTerminator newTerm = remapTerminatorForUnroll(b.terminator(), iterOperandMap, localValueMap, labelMap);
                clonedIter.add(new IrBlock(newLabel, newPhis, newInsts, newTerm));
            }

            int latchIdx = indexOfOriginal(loopBlocksInOrder, loop.latch());
            if (latchIdx < 0) {
                return null;
            }
            IrBlock clonedLatch = clonedIter.get(latchIdx);
            IrTerminator fixedTerm;
            if (iter < candidate.tripCount() - 1) {
                fixedTerm = clonedLatch.terminator();
            } else {
                fixedTerm = new Br(candidate.latchExitLabel());
            }
            clonedIter.set(latchIdx, new IrBlock(clonedLatch.label(), clonedLatch.phis(), clonedLatch.instructions(), fixedTerm));

            if (iter == candidate.tripCount() - 1) {
                finalLatchLabel = labelMap.get(loop.latch());
                finalOperandMap = new HashMap<>(iterOperandMap);
            }

            allIterBlocks.add(clonedIter);
            prevOperandMap = new HashMap<>(iterOperandMap);
        }

        for (int iter = 0; iter < candidate.tripCount() - 1; iter++) {
            List<IrBlock> clonedIter = allIterBlocks.get(iter);
            int latchIdx = indexOfOriginal(loopBlocksInOrder, loop.latch());
            int headerIdx = indexOfOriginal(loopBlocksInOrder, loop.header());
            if (latchIdx < 0 || headerIdx < 0) {
                return null;
            }
            String nextHeader = allIterBlocks.get(iter + 1).get(headerIdx).label();
            IrBlock lb = clonedIter.get(latchIdx);
            clonedIter.set(latchIdx, new IrBlock(lb.label(), lb.phis(), lb.instructions(), new Br(nextHeader)));
        }

        String firstHeaderLabel = allIterBlocks.get(0).get(indexOfOriginal(loopBlocksInOrder, loop.header())).label();
        IrBlock updatedPreheader = replaceTerminator(preheader, redirectTerminator(preheader.terminator(), loop.header(), firstHeaderLabel));

        IrBlock updatedExit = updateExitPhis(exitBlock, loop.latch(), finalLatchLabel, finalOperandMap);

        Map<String, IrOperand> outsideSubst = new HashMap<>();
        for (String def : loopDefs) {
            IrOperand mapped = finalOperandMap.get(def);
            if (mapped != null) {
                outsideSubst.put(def, mapped);
            }
        }

        Set<String> dominatedByExit = computeDominatedBy(exitBlock.label(), blocks);

        List<IrBlock> out = new ArrayList<>();
        boolean emittedLoop = false;
        for (IrBlock b : blocks) {
            if (b.label().equals(preheader.label())) {
                out.add(updatedPreheader);
                continue;
            }
            if (b.label().equals(exitBlock.label())) {
                IrBlock exitToEmit = updatedExit;
                if (!outsideSubst.isEmpty()) {
                    exitToEmit = materializeOneBlock(exitToEmit, outsideSubst);
                }
                out.add(exitToEmit);
                continue;
            }
            if (loop.blocks().contains(b.label())) {
                if (!emittedLoop && b.label().equals(loop.header())) {
                    for (List<IrBlock> iterBlocks : allIterBlocks) {
                        out.addAll(iterBlocks);
                    }
                    emittedLoop = true;
                }
                continue;
            }
            if (!outsideSubst.isEmpty() && (dominatedByExit.contains(b.label()) || usesAnyDef(b, loopDefs))) {
                out.add(materializeOneBlock(b, outsideSubst));
            } else {
                out.add(b);
            }
        }
        if (!emittedLoop) {
            return null;
        }
        return out;
    }

    private static boolean usesAnyDef(IrBlock b, Set<String> defs) {
        for (IrPhi phi : b.phis()) {
            for (IrIncoming in : phi.incomings()) {
                if (in.value() instanceof Var v && defs.contains(v.name())) return true;
            }
        }
        for (IrInst inst : b.instructions()) {
            if (instUsesAny(inst, defs)) return true;
        }
        return terminatorUsesAny(b.terminator(), defs);
    }

    private static boolean instUsesAny(IrInst inst, Set<String> defs) {
        return switch (inst) {
            case BinOp b -> uses(b.lhs(), defs) || uses(b.rhs(), defs);
            case FNeg f -> uses(f.operand(), defs);
            case ICmp c -> uses(c.lhs(), defs) || uses(c.rhs(), defs);
            case FCmp c -> uses(c.lhs(), defs) || uses(c.rhs(), defs);
            case Cast c -> uses(c.value(), defs);
            case Select s -> uses(s.cond(), defs) || uses(s.trueVal(), defs) || uses(s.falseVal(), defs);
            case Gep g -> uses(g.base(), defs) || uses(g.index(), defs);
            case Load l -> uses(l.addr(), defs);
            case Store s -> uses(s.value(), defs) || uses(s.addr(), defs);
            case Call c -> {
                for (IrOperand a : c.args()) if (uses(a, defs)) yield true;
                yield false;
            }
            case Freeze f -> uses(f.value(), defs);
            case Alloca ignored -> false;
        };
    }

    private static boolean terminatorUsesAny(IrTerminator term, Set<String> defs) {
        return switch (term) {
            case Ret r -> r.value() != null && uses(r.value(), defs);
            case CondBr br -> uses(br.cond(), defs);
            case Switch sw -> uses(sw.value(), defs);
            case Br ignored -> false;
            case Unreachable ignored -> false;
        };
    }

    private static boolean uses(IrOperand op, Set<String> defs) {
        return op instanceof Var v && defs.contains(v.name());
    }

    private static int indexOfOriginal(List<IrBlock> loopBlocksInOrder, String label) {
        for (int i = 0; i < loopBlocksInOrder.size(); i++) {
            if (loopBlocksInOrder.get(i).label().equals(label)) {
                return i;
            }
        }
        return -1;
    }

    private static IrBlock replaceTerminator(IrBlock block, IrTerminator term) {
        return new IrBlock(block.label(), block.phis(), block.instructions(), term);
    }

    private static IrTerminator redirectTerminator(IrTerminator term, String oldTarget, String newTarget) {
        return switch (term) {
            case Br b -> b.target().equals(oldTarget) ? new Br(newTarget) : b;
            case CondBr b -> {
                String t = b.trueTarget().equals(oldTarget) ? newTarget : b.trueTarget();
                String f = b.falseTarget().equals(oldTarget) ? newTarget : b.falseTarget();
                if (t.equals(b.trueTarget()) && f.equals(b.falseTarget())) yield b;
                yield new CondBr(b.cond(), t, f);
            }
            case Switch s -> {
                String def = s.defaultTarget().equals(oldTarget) ? newTarget : s.defaultTarget();
                List<SwitchCase> cases = new ArrayList<>(s.cases().size());
                boolean changed = !def.equals(s.defaultTarget());
                for (SwitchCase c : s.cases()) {
                    String target = c.target().equals(oldTarget) ? newTarget : c.target();
                    changed |= !target.equals(c.target());
                    cases.add(new SwitchCase(c.value(), target));
                }
                yield changed ? new Switch(s.type(), s.value(), def, cases) : s;
            }
            case Ret r -> r;
            case Unreachable u -> u;
        };
    }

    private static IrBlock updateExitPhis(IrBlock exitBlock, String oldLatchLabel, String newLatchLabel, Map<String, IrOperand> finalOperandMap) {
        if (newLatchLabel == null) {
            return exitBlock;
        }
        List<IrPhi> phis = new ArrayList<>(exitBlock.phis().size());
        boolean changed = false;
        for (IrPhi phi : exitBlock.phis()) {
            List<IrIncoming> incomings = new ArrayList<>(phi.incomings().size());
            boolean phiChanged = false;
            for (IrIncoming in : phi.incomings()) {
                if (in.predLabel().equals(oldLatchLabel)) {
                    incomings.add(new IrIncoming(remapOperand(in.value(), finalOperandMap, Map.of()), newLatchLabel));
                    phiChanged = true;
                } else {
                    incomings.add(in);
                }
            }
            if (phiChanged) {
                changed = true;
                phis.add(new IrPhi(phi.dest(), phi.type(), incomings, phi.fastMathFlags()));
            } else {
                phis.add(phi);
            }
        }
        if (!changed) {
            return exitBlock;
        }
        return new IrBlock(exitBlock.label(), phis, exitBlock.instructions(), exitBlock.terminator());
    }

    private static Set<String> computeDominatedBy(String blockLabel, List<IrBlock> blocks) {
        Set<String> out = new HashSet<>();
        if (blocks.isEmpty()) {
            return out;
        }
        Map<String, IrBlock> byLabel = indexBlocks(blocks);
        Set<String> reachable = IrPassContext.reachableLabels(blocks);
        Map<String, List<String>> preds = new HashMap<>();
        for (String l : byLabel.keySet()) {
            preds.put(l, new ArrayList<>());
        }
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) continue;
            for (String s : IrPassContext.reachableSuccessors(b.label(), reachable, byLabel)) {
                preds.computeIfAbsent(s, k -> new ArrayList<>()).add(b.label());
            }
        }
        String entry = blocks.get(0).label();
        Map<String, String> idom = IrPassContext.computeIdoms(entry, reachable, preds, byLabel);
        for (String lbl : byLabel.keySet()) {
            if (dominates(blockLabel, lbl, idom)) {
                out.add(lbl);
            }
        }
        return out;
    }

    private static boolean dominates(String dom, String block, Map<String, String> idom) {
        if (dom.equals(block)) return true;
        String cur = block;
        Set<String> seen = new HashSet<>();
        while (cur != null && seen.add(cur)) {
            String p = idom.get(cur);
            if (p == null) return false;
            if (p.equals(dom)) return true;
            cur = p;
        }
        return false;
    }

    private static IrOperand remapOperand(IrOperand op, Map<String, IrOperand> valueMap, Map<String, String> localNameMap) {
        if (op instanceof Var v) {
            IrOperand mapped = valueMap.get(v.name());
            if (mapped != null) {
                return mapped;
            }
            String local = localNameMap.get(v.name());
            if (local != null) {
                return new Var(local, v.type());
            }
            return v;
        }
        return op;
    }

    private static IrInst remapInstForUnroll(IrInst inst, Map<String, IrOperand> valueMap, Map<String, String> localNameMap) {
        return switch (inst) {
            case BinOp b -> new BinOp(localNameMap.getOrDefault(b.dest(), b.dest()), b.op(), b.type(),
                    remapOperand(b.lhs(), valueMap, localNameMap), remapOperand(b.rhs(), valueMap, localNameMap), b.flags());
            case FNeg f -> new FNeg(localNameMap.getOrDefault(f.dest(), f.dest()), f.type(),
                    remapOperand(f.operand(), valueMap, localNameMap), f.fastMathFlags());
            case ICmp c -> new ICmp(localNameMap.getOrDefault(c.dest(), c.dest()), c.pred(), c.type(),
                    remapOperand(c.lhs(), valueMap, localNameMap), remapOperand(c.rhs(), valueMap, localNameMap), c.flags());
            case FCmp c -> new FCmp(localNameMap.getOrDefault(c.dest(), c.dest()), c.pred(), c.type(),
                    remapOperand(c.lhs(), valueMap, localNameMap), remapOperand(c.rhs(), valueMap, localNameMap), c.fastMathFlags());
            case Cast c -> new Cast(localNameMap.getOrDefault(c.dest(), c.dest()), c.op(), c.srcType(),
                    remapOperand(c.value(), valueMap, localNameMap), c.dstType(), c.flags());
            case Select s -> new Select(localNameMap.getOrDefault(s.dest(), s.dest()), s.type(),
                    remapOperand(s.cond(), valueMap, localNameMap),
                    remapOperand(s.trueVal(), valueMap, localNameMap),
                    remapOperand(s.falseVal(), valueMap, localNameMap), s.fastMathFlags());
            case Gep g -> new Gep(localNameMap.getOrDefault(g.dest(), g.dest()), g.strideBytes(),
                    remapOperand(g.base(), valueMap, localNameMap), remapOperand(g.index(), valueMap, localNameMap), g.flags());
            case Load ld -> new Load(localNameMap.getOrDefault(ld.dest(), ld.dest()), ld.type(),
                    remapOperand(ld.addr(), valueMap, localNameMap), ld.isVolatile(), ld.ordering(), ld.align());
            case Store st -> new Store(st.type(), remapOperand(st.value(), valueMap, localNameMap),
                    remapOperand(st.addr(), valueMap, localNameMap), st.isVolatile(), st.ordering(), st.align());
            case Call c -> {
                List<IrOperand> args = new ArrayList<>(c.args().size());
                for (IrOperand a : c.args()) args.add(remapOperand(a, valueMap, localNameMap));
                yield new Call(c.dest() == null ? null : localNameMap.getOrDefault(c.dest(), c.dest()),
                        c.retType(), c.callee(), args, c.fastMathFlags(), c.tailKind());
            }
            case Freeze f -> new Freeze(localNameMap.getOrDefault(f.dest(), f.dest()), f.type(),
                    remapOperand(f.value(), valueMap, localNameMap));
            case Alloca a -> new Alloca(localNameMap.getOrDefault(a.dest(), a.dest()), a.allocType(), a.arrayCount(), a.align());
        };
    }

    private static IrTerminator remapTerminatorForUnroll(IrTerminator term, Map<String, IrOperand> valueMap,
                                                          Map<String, String> localNameMap, Map<String, String> labelMap) {
        return switch (term) {
            case Ret r -> r.value() == null ? r : new Ret(r.type(), remapOperand(r.value(), valueMap, localNameMap));
            case Br br -> new Br(labelMap.getOrDefault(br.target(), br.target()));
            case CondBr br -> new CondBr(remapOperand(br.cond(), valueMap, localNameMap),
                    labelMap.getOrDefault(br.trueTarget(), br.trueTarget()),
                    labelMap.getOrDefault(br.falseTarget(), br.falseTarget()));
            case Switch sw -> {
                List<SwitchCase> cases = new ArrayList<>(sw.cases().size());
                for (SwitchCase c : sw.cases()) {
                    cases.add(new SwitchCase(c.value(), labelMap.getOrDefault(c.target(), c.target())));
                }
                yield new Switch(sw.type(), remapOperand(sw.value(), valueMap, localNameMap),
                        labelMap.getOrDefault(sw.defaultTarget(), sw.defaultTarget()), cases);
            }
            case Unreachable u -> u;
        };
    }

    private static IrBlock materializeOneBlock(IrBlock b, Map<String, IrOperand> subst) {
        List<IrPhi> phis = new ArrayList<>(b.phis().size());
        boolean changed = false;
        for (IrPhi phi : b.phis()) {
            List<IrIncoming> incomings = new ArrayList<>(phi.incomings().size());
            for (IrIncoming in : phi.incomings()) {
                IrOperand v = remapOperand(in.value(), subst, Map.of());
                changed |= v != in.value();
                incomings.add(new IrIncoming(v, in.predLabel()));
            }
            phis.add(new IrPhi(phi.dest(), phi.type(), incomings, phi.fastMathFlags()));
        }
        List<IrInst> insts = new ArrayList<>(b.instructions().size());
        for (IrInst inst : b.instructions()) {
            IrInst mapped = remapInstForUnroll(inst, subst, Map.of());
            changed |= mapped != inst;
            insts.add(mapped);
        }
        IrTerminator term = remapTerminatorForUnroll(b.terminator(), subst, Map.of(), Map.of());
        changed |= term != b.terminator();
        if (!changed) {
            return b;
        }
        return new IrBlock(b.label(), phis, insts, term);
    }

    private static IrType instType(IrInst inst) {
        return switch (inst) {
            case BinOp b -> b.type();
            case FNeg f -> f.type();
            case ICmp ignored -> IrType.I1;
            case FCmp ignored -> IrType.I1;
            case Cast c -> c.dstType();
            case Select s -> s.type();
            case Gep ignored -> IrType.PTR;
            case Load l -> l.type();
            case Store ignored -> IrType.VOID;
            case Call c -> c.retType();
            case Freeze f -> f.type();
            case Alloca ignored -> IrType.PTR;
        };
    }
}
