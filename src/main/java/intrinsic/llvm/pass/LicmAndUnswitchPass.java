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
 * The loop-invariant code motion and simple loop unswitching logic
 * comes from llvm/lib/Transforms/Scalar/LICM.cpp and
 * llvm/lib/Transforms/Scalar/SimpleLoopUnswitch.cpp.
 *
 * Part of the LLVM Project, under the Apache License v2.0 with LLVM Exceptions.
 * See https://llvm.org/LICENSE.txt for license information.
 * SPDX-License-Identifier: Apache-2.0 WITH LLVM-exception
 */
package intrinsic.llvm.pass;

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
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrTerminator;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.SwitchCase;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.pass.BasicAA.AliasResult;
import intrinsic.llvm.pass.LoopRotatePass.NaturalLoop;
import intrinsic.llvm.pass.LoopRotatePass.PreheaderResult;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class LicmAndUnswitchPass {
    private static final int MAX_UNSWITCH_INSTS = 64;
    private static final int MAX_UNSWITCH_ROUNDS = 4;

    private LicmAndUnswitchPass() {
    }

    public static List<IrBlock> run(List<IrBlock> blocks, List<IrParam> params, Map<String, IrOperand> subst) {
        List<IrBlock> out = hoistLoopInvariants(blocks, params, subst);
        out = unswitchLoops(out, subst);
        return out;
    }

    public static List<IrBlock> hoistLoopInvariants(List<IrBlock> blocks, List<IrParam> params,
                                                    Map<String, IrOperand> subst) {
        if (blocks.size() < 2) {
            return blocks;
        }
        List<IrBlock> current = blocks;
        List<NaturalLoop> loops = LoopRotatePass.findNaturalLoops(current);
        for (int li = 0; li < loops.size(); li++) {
            List<NaturalLoop> freshLoops = LoopRotatePass.findNaturalLoops(current);
            if (li >= freshLoops.size()) {
                break;
            }
            NaturalLoop loop = freshLoops.get(li);
            current = hoistForLoop(current, loop, params, subst);
        }
        return current;
    }

    private static List<IrBlock> hoistForLoop(List<IrBlock> blocks, NaturalLoop loop,
                                              List<IrParam> params, Map<String, IrOperand> subst) {
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : blocks) {
            byLabel.put(b.label(), b);
        }

        Set<String> loopDefs = new HashSet<>();
        List<Store> loopStores = new ArrayList<>();
        boolean hasImpureCall = false;
        boolean hasOrderedStore = false;

        for (String lbl : loop.blocks()) {
            IrBlock b = byLabel.get(lbl);
            if (b == null) {
                continue;
            }
            for (IrPhi phi : b.phis()) {
                loopDefs.add(phi.dest());
            }
            for (IrInst inst : b.instructions()) {
                String d = IrPassContext.destOf(inst);
                if (d != null) {
                    loopDefs.add(d);
                }
                if (inst instanceof Store st) {
                    loopStores.add(st);
                    if (!st.isPlain()) {
                        hasOrderedStore = true;
                    }
                } else if (inst instanceof Load ld && !ld.isPlain()) {
                    hasOrderedStore = true;
                } else if (inst instanceof Call c) {
                    if (!IrPassContext.isPureMathIntrinsic(c.callee())
                            && !IrPassContext.isHintIntrinsic(c.callee())) {
                        hasImpureCall = true;
                    }
                }
            }
        }

        BasicAA aa = new BasicAA(blocks, params, subst);
        Map<String, List<IrInst>> remainingByBlock = new HashMap<>();
        for (String lbl : loop.blocks()) {
            IrBlock b = byLabel.get(lbl);
            if (b != null) {
                remainingByBlock.put(lbl, new ArrayList<>(b.instructions()));
            }
        }

        List<IrInst> hoisted = new ArrayList<>();
        String entry = blocks.get(0).label();
        Set<String> reachable = IrPassContext.reachableLabels(blocks);
        Map<String, List<String>> preds = LoopRotatePass.buildPreds(blocks);
        Map<String, String> idom = IrPassContext.computeIdoms(entry, reachable, preds, byLabel);

        Set<String> exitingBlocks = new HashSet<>();
        for (String lbl : loop.blocks()) {
            IrBlock lb = byLabel.get(lbl);
            if (lb == null) {
                continue;
            }
            for (String succ : LoopRotatePass.successors(lb.terminator())) {
                if (!loop.blocks().contains(succ)) {
                    exitingBlocks.add(lbl);
                    break;
                }
            }
        }

        boolean changed = true;
        while (changed) {
            changed = false;
            for (IrBlock b : blocks) {
                if (!loop.blocks().contains(b.label())) {
                    continue;
                }
                boolean mustExec = b.label().equals(loop.header())
                        || dominatesAll(b.label(), exitingBlocks, entry, idom);
                List<IrInst> insts = remainingByBlock.get(b.label());
                if (insts == null || insts.isEmpty()) {
                    continue;
                }
                for (int i = 0; i < insts.size(); ) {
                    IrInst inst = insts.get(i);
                    if (canHoist(inst, loopDefs, mustExec, hasImpureCall, hasOrderedStore, loopStores, aa, subst)) {
                        insts.remove(i);
                        hoisted.add(inst);
                        String d = IrPassContext.destOf(inst);
                        if (d != null) {
                            loopDefs.remove(d);
                        }
                        changed = true;
                    } else {
                        i++;
                    }
                }
            }
        }

        if (hoisted.isEmpty()) {
            return blocks;
        }

        // Only split edges to create a preheader when we actually have instructions to hoist
        List<IrBlock> working = blocks;
        String preheaderLabel = LoopRotatePass.findDedicatedPreheader(working, loop);
        if (preheaderLabel == null) {
            PreheaderResult phRes = LoopRotatePass.insertPreheader(working, loop);
            if (phRes == null) {
                return blocks;
            }
            working = phRes.blocks();
            preheaderLabel = phRes.preheaderLabel();
        }

        List<IrBlock> out = new ArrayList<>(working.size());
        for (IrBlock b : working) {
            if (b.label().equals(preheaderLabel)) {
                List<IrInst> newPreInsts = new ArrayList<>(b.instructions().size() + hoisted.size());
                newPreInsts.addAll(b.instructions());
                newPreInsts.addAll(hoisted);
                out.add(new IrBlock(b.label(), b.phis(), newPreInsts, b.terminator()));
            } else if (remainingByBlock.containsKey(b.label())) {
                out.add(new IrBlock(b.label(), b.phis(), remainingByBlock.get(b.label()), b.terminator()));
            } else {
                out.add(b);
            }
        }
        return out;
    }

    private static boolean canHoist(IrInst inst, Set<String> loopDefs, boolean mustExec,
                                    boolean hasImpureCall, boolean hasOrderedStore,
                                    List<Store> loopStores, BasicAA aa,
                                    Map<String, IrOperand> subst) {
        if (inst instanceof Alloca || inst instanceof Store) {
            return false;
        }
        if (inst instanceof Load ld) {
            if (!mustExec || !ld.isPlain() || hasImpureCall || hasOrderedStore) {
                return false;
            }
            for (Store st : loopStores) {
                AliasResult res = aa.alias(ld.addr(), ld.type().byteSize, st.addr(), st.type().byteSize);
                if (res != AliasResult.NO_ALIAS) {
                    return false;
                }
            }
        } else if (inst instanceof Call c) {
            if (!IrPassContext.isPureMathIntrinsic(c.callee())) {
                return false;
            }
        } else if (inst instanceof BinOp b) {
            if (isTrappingIntDiv(b.op()) && (!mustExec || hasImpureCall || hasOrderedStore)) {
                return false;
            }
        } else if (!(inst instanceof FNeg
                || inst instanceof Cast
                || inst instanceof ICmp
                || inst instanceof FCmp
                || inst instanceof Select
                || inst instanceof Freeze
                || inst instanceof Gep)) {
            return false;
        }
        return operandsInvariant(inst, loopDefs, subst);
    }

    private static boolean dominatesAll(String blockLabel, Set<String> targets, String entry, Map<String, String> idom) {
        if (targets.isEmpty()) {
            return false;
        }
        for (String t : targets) {
            if (!LoopRotatePass.dominates(blockLabel, t, entry, idom)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isTrappingIntDiv(String op) {
        return "sdiv".equals(op) || "udiv".equals(op) || "srem".equals(op) || "urem".equals(op);
    }

    private static boolean operandsInvariant(IrInst inst, Set<String> loopDefs, Map<String, IrOperand> subst) {
        Set<String> vars = new HashSet<>();
        LoopRotatePass.collectInstVars(inst, vars);
        for (String name : vars) {
            IrOperand resolved = IrPassContext.resolve(new Var(name, IrType.I32), subst);
            if (resolved instanceof Var rv && loopDefs.contains(rv.name())) {
                return false;
            }
        }
        return true;
    }

    public static List<IrBlock> unswitchLoops(List<IrBlock> blocks, Map<String, IrOperand> subst) {
        if (blocks.size() < 3) {
            return blocks;
        }
        List<IrBlock> current = blocks;
        for (int round = 0; round < MAX_UNSWITCH_ROUNDS; round++) {
            boolean changed = false;
            List<NaturalLoop> loops = LoopRotatePass.findNaturalLoops(current);
            for (NaturalLoop loop : loops) {
                List<IrBlock> unswitched = tryUnswitch(current, loop, subst);
                if (unswitched != null) {
                    current = unswitched;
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

    private static List<IrBlock> tryUnswitch(List<IrBlock> blocks, NaturalLoop loop, Map<String, IrOperand> subst) {
        if (loop.exits().size() != 1) {
            return null;
        }
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : blocks) {
            byLabel.put(b.label(), b);
        }

        // Reject oversized loops or loops containing nested loops
        int totalInsts = 0;
        Set<String> loopDefs = new HashSet<>();
        for (String lbl : loop.blocks()) {
            IrBlock b = byLabel.get(lbl);
            if (b == null) {
                return null;
            }
            totalInsts += b.instructions().size();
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
        if (totalInsts > MAX_UNSWITCH_INSTS) {
            return null;
        }

        // Reject nested loops: check if any non-header block is dominated by another inside the loop with a backedge
        String entry = blocks.get(0).label();
        Set<String> reachable = IrPassContext.reachableLabels(blocks);
        Map<String, List<String>> preds = LoopRotatePass.buildPreds(blocks);
        Map<String, String> idom = IrPassContext.computeIdoms(entry, reachable, preds, byLabel);
        for (String lbl : loop.blocks()) {
            IrBlock b = byLabel.get(lbl);
            for (String succ : LoopRotatePass.successors(b.terminator())) {
                if (loop.blocks().contains(succ) && !succ.equals(loop.header())
                        && LoopRotatePass.dominates(succ, lbl, entry, idom)) {
                    return null;
                }
            }
        }

        // Find a loop-invariant internal CondBr
        Var invariantCond = null;
        for (String lbl : loop.blocks()) {
            IrBlock b = byLabel.get(lbl);
            if (b.terminator() instanceof CondBr cbr) {
                if (!loop.blocks().contains(cbr.trueTarget()) || !loop.blocks().contains(cbr.falseTarget())) {
                    continue;
                }
                if (cbr.trueTarget().equals(cbr.falseTarget())) {
                    continue;
                }
                IrOperand condOp = IrPassContext.resolve(cbr.cond(), subst);
                if (condOp instanceof Var cv && !loopDefs.contains(cv.name())) {
                    invariantCond = cv;
                    break;
                }
            }
        }
        if (invariantCond == null) {
            return null;
        }

        // Ensure a dedicated preheader exists
        List<IrBlock> working = blocks;
        String preheaderLabel = LoopRotatePass.findDedicatedPreheader(working, loop);
        if (preheaderLabel == null) {
            PreheaderResult phRes = LoopRotatePass.insertPreheader(working, loop);
            if (phRes == null) {
                return null;
            }
            working = phRes.blocks();
            preheaderLabel = phRes.preheaderLabel();
        }

        byLabel.clear();
        for (IrBlock b : working) {
            byLabel.put(b.label(), b);
        }
        IrBlock preheader = byLabel.get(preheaderLabel);
        String exitLabel = loop.exits().iterator().next();
        IrBlock exitBlock = byLabel.get(exitLabel);
        if (preheader == null || exitBlock == null || !(preheader.terminator() instanceof Br)) {
            return null;
        }

        Set<String> names = IrPassContext.collectNames(working);
        Map<String, String> trueLabels = new HashMap<>();
        Map<String, String> falseLabels = new HashMap<>();
        Map<String, IrOperand> trueMap = new HashMap<>();
        Map<String, IrOperand> falseMap = new HashMap<>();
        Map<String, IrType> loopDefTypes = new HashMap<>();

        trueMap.put(invariantCond.name(), new IntConst(1L, IrType.I1));
        falseMap.put(invariantCond.name(), new IntConst(0L, IrType.I1));

        for (IrBlock b : working) {
            if (!loop.blocks().contains(b.label())) {
                continue;
            }
            trueLabels.put(b.label(), IrPassContext.freshName(names, b.label() + ".t"));
            falseLabels.put(b.label(), IrPassContext.freshName(names, b.label() + ".f"));
            for (IrPhi phi : b.phis()) {
                String tName = IrPassContext.freshName(names, phi.dest() + ".t");
                String fName = IrPassContext.freshName(names, phi.dest() + ".f");
                trueMap.put(phi.dest(), new Var(tName, phi.type()));
                falseMap.put(phi.dest(), new Var(fName, phi.type()));
                loopDefTypes.put(phi.dest(), phi.type());
            }
            for (IrInst inst : b.instructions()) {
                String d = IrPassContext.destOf(inst);
                if (d != null) {
                    IrType t = LoopRotatePass.typeOfInst(inst);
                    if (t != null) {
                        String tName = IrPassContext.freshName(names, d + ".t");
                        String fName = IrPassContext.freshName(names, d + ".f");
                        trueMap.put(d, new Var(tName, t));
                        falseMap.put(d, new Var(fName, t));
                        loopDefTypes.put(d, t);
                    }
                }
            }
        }

        List<IrBlock> trueBlocks = cloneLoopBlocks(working, loop, preheaderLabel, trueLabels, trueMap, invariantCond.name(), true, subst);
        List<IrBlock> falseBlocks = cloneLoopBlocks(working, loop, preheaderLabel, falseLabels, falseMap, invariantCond.name(), false, subst);
        Set<String> liveTrueLabels = new HashSet<>(trueBlocks.size());
        for (IrBlock tb : trueBlocks) {
            liveTrueLabels.add(tb.label());
        }
        Set<String> liveFalseLabels = new HashSet<>(falseBlocks.size());
        for (IrBlock fb : falseBlocks) {
            liveFalseLabels.add(fb.label());
        }

        // Find loop blocks that exit to exitLabel
        Set<String> exitingLoopBlocks = new LinkedHashSet<>();
        for (String lbl : loop.blocks()) {
            IrBlock b = byLabel.get(lbl);
            for (String succ : LoopRotatePass.successors(b.terminator())) {
                if (succ.equals(exitLabel)) {
                    exitingLoopBlocks.add(lbl);
                }
            }
        }

        // Find any loop definitions used outside the loop directly (outside exit phis)
        Set<String> usedOutsideDirect = new HashSet<>();
        for (IrBlock b : working) {
            if (loop.blocks().contains(b.label())) {
                continue;
            }
            for (IrPhi phi : b.phis()) {
                for (IrIncoming inc : phi.incomings()) {
                    if (!loop.blocks().contains(inc.predLabel())) {
                        LoopRotatePass.collectOperandVar(inc.value(), usedOutsideDirect);
                    }
                }
            }
            for (IrInst inst : b.instructions()) {
                LoopRotatePass.collectInstVars(inst, usedOutsideDirect);
            }
            LoopRotatePass.collectTermVars(b.terminator(), usedOutsideDirect);
        }

        // Update exit phis and add merge phis for directly used loop defs, only keeping live clone predecessors
        Map<String, IrOperand> outsideRemap = new HashMap<>();
        List<IrPhi> newExitPhis = new ArrayList<>(exitBlock.phis().size());
        for (IrPhi phi : exitBlock.phis()) {
            List<IrIncoming> updated = new ArrayList<>(phi.incomings().size() + 1);
            for (IrIncoming inc : phi.incomings()) {
                if (loop.blocks().contains(inc.predLabel())) {
                    String tPred = trueLabels.get(inc.predLabel());
                    if (tPred != null && liveTrueLabels.contains(tPred)) {
                        updated.add(new IrIncoming(
                                LoopRotatePass.remapOperand(inc.value(), trueMap, subst),
                                tPred));
                    }
                    String fPred = falseLabels.get(inc.predLabel());
                    if (fPred != null && liveFalseLabels.contains(fPred)) {
                        updated.add(new IrIncoming(
                                LoopRotatePass.remapOperand(inc.value(), falseMap, subst),
                                fPred));
                    }
                } else {
                    updated.add(inc);
                }
            }
            newExitPhis.add(new IrPhi(phi.dest(), phi.type(), updated, phi.fastMathFlags()));
        }
        int origExitPhiCount = newExitPhis.size();
        if (!usedOutsideDirect.isEmpty()) {
            boolean needsMerge = false;
            for (String name : usedOutsideDirect) {
                if (loopDefTypes.containsKey(name)) {
                    needsMerge = true;
                    break;
                }
            }
            if (needsMerge) {
                Map<String, List<String>> exitPreds = LoopRotatePass.buildPreds(working);
                for (String p : exitPreds.getOrDefault(exitLabel, List.of())) {
                    if (!loop.blocks().contains(p)) {
                        return null;
                    }
                }
            }
        }
        for (String name : usedOutsideDirect) {
            IrType t = loopDefTypes.get(name);
            if (t == null) {
                continue;
            }
            String mergedName = IrPassContext.freshName(names, name + ".unsw");
            List<IrIncoming> incs = new ArrayList<>(exitingLoopBlocks.size() * 2);
            for (String ep : exitingLoopBlocks) {
                String tPred = trueLabels.get(ep);
                if (tPred != null && liveTrueLabels.contains(tPred)) {
                    incs.add(new IrIncoming(trueMap.get(name), tPred));
                }
                String fPred = falseLabels.get(ep);
                if (fPred != null && liveFalseLabels.contains(fPred)) {
                    incs.add(new IrIncoming(falseMap.get(name), fPred));
                }
            }
            newExitPhis.add(new IrPhi(mergedName, t, incs));
            outsideRemap.put(name, new Var(mergedName, t));
        }
        if (!outsideRemap.isEmpty()) {
            for (int pi = 0; pi < origExitPhiCount; pi++) {
                IrPhi phi = newExitPhis.get(pi);
                List<IrIncoming> fixed = new ArrayList<>(phi.incomings().size());
                boolean changed = false;
                for (IrIncoming inc : phi.incomings()) {
                    if (!liveTrueLabels.contains(inc.predLabel()) && !liveFalseLabels.contains(inc.predLabel())) {
                        IrOperand remapped = LoopRotatePass.remapOperand(inc.value(), outsideRemap, subst);
                        if (!remapped.equals(inc.value())) {
                            changed = true;
                        }
                        fixed.add(new IrIncoming(remapped, inc.predLabel()));
                    } else {
                        fixed.add(inc);
                    }
                }
                if (changed) {
                    newExitPhis.set(pi, new IrPhi(phi.dest(), phi.type(), fixed, phi.fastMathFlags()));
                }
            }
        }

        IrTerminator preTerm = new CondBr(invariantCond, trueLabels.get(loop.header()), falseLabels.get(loop.header()));
        List<IrBlock> out = new ArrayList<>(working.size() + loop.blocks().size());
        boolean insertedClones = false;
        for (IrBlock b : working) {
            if (b.label().equals(preheaderLabel)) {
                out.add(new IrBlock(preheaderLabel, b.phis(), b.instructions(), preTerm));
            } else if (loop.blocks().contains(b.label())) {
                if (!insertedClones) {
                    out.addAll(trueBlocks);
                    out.addAll(falseBlocks);
                    insertedClones = true;
                }
            } else if (b.label().equals(exitLabel)) {
                List<IrInst> insts = outsideRemap.isEmpty() ? b.instructions() : LoopRotatePass.remapInsts(b.instructions(), outsideRemap, subst);
                IrTerminator term = outsideRemap.isEmpty() ? b.terminator() : LoopRotatePass.remapTerm(b.terminator(), outsideRemap, subst);
                out.add(new IrBlock(exitLabel, newExitPhis, insts, term));
            } else if (!outsideRemap.isEmpty()) {
                out.add(new IrBlock(
                        b.label(),
                        LoopRotatePass.remapPhis(b.phis(), outsideRemap, subst),
                        LoopRotatePass.remapInsts(b.instructions(), outsideRemap, subst),
                        LoopRotatePass.remapTerm(b.terminator(), outsideRemap, subst)));
            } else {
                out.add(b);
            }
        }
        return out;
    }

    private static List<IrBlock> cloneLoopBlocks(List<IrBlock> blocks, NaturalLoop loop,
                                                 String preheaderLabel,
                                                 Map<String, String> labelMap,
                                                 Map<String, IrOperand> varMap,
                                                 String condVarName,
                                                 boolean condValue,
                                                 Map<String, IrOperand> subst) {
        List<IrBlock> clones = new ArrayList<>(loop.blocks().size());
        for (IrBlock b : blocks) {
            if (!loop.blocks().contains(b.label())) {
                continue;
            }
            String newLabel = labelMap.get(b.label());
            List<IrPhi> newPhis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                String newDest = ((Var) varMap.get(phi.dest())).name();
                List<IrIncoming> newIncs = new ArrayList<>(phi.incomings().size());
                for (IrIncoming inc : phi.incomings()) {
                    String newPred = inc.predLabel().equals(preheaderLabel)
                            ? preheaderLabel
                            : labelMap.getOrDefault(inc.predLabel(), inc.predLabel());
                    IrOperand newVal = LoopRotatePass.remapOperand(inc.value(), varMap, subst);
                    newIncs.add(new IrIncoming(newVal, newPred));
                }
                newPhis.add(new IrPhi(newDest, phi.type(), newIncs, phi.fastMathFlags()));
            }
            List<IrInst> newInsts = new ArrayList<>(b.instructions().size());
            for (IrInst inst : b.instructions()) {
                String d = IrPassContext.destOf(inst);
                String newDest = d != null ? ((Var) varMap.get(d)).name() : null;
                newInsts.add(LoopRotatePass.remapInst(inst, newDest, varMap, subst));
            }
            IrTerminator newTerm = cloneTerminator(b.terminator(), labelMap, varMap, condVarName, condValue, subst);
            clones.add(new IrBlock(newLabel, newPhis, newInsts, newTerm));
        }
        // Prune cloned blocks made unreachable by folding the invariant branch and drop their PHI incomings
        String clonedHeader = labelMap.get(loop.header());
        Map<String, IrBlock> cloneMap = new LinkedHashMap<>();
        for (IrBlock cb : clones) {
            cloneMap.put(cb.label(), cb);
        }
        Set<String> reachable = new HashSet<>();
        java.util.Deque<String> work = new java.util.ArrayDeque<>();
        if (cloneMap.containsKey(clonedHeader)) {
            reachable.add(clonedHeader);
            work.addLast(clonedHeader);
        }
        while (!work.isEmpty()) {
            String cur = work.removeFirst();
            IrBlock cb = cloneMap.get(cur);
            if (cb == null) continue;
            for (String succ : LoopRotatePass.successors(cb.terminator())) {
                if (cloneMap.containsKey(succ) && reachable.add(succ)) {
                    work.addLast(succ);
                }
            }
        }
        if (reachable.size() == clones.size()) {
            return clones;
        }
        List<IrBlock> pruned = new ArrayList<>(reachable.size());
        for (IrBlock cb : clones) {
            if (!reachable.contains(cb.label())) {
                continue;
            }
            if (cb.phis().isEmpty()) {
                pruned.add(cb);
                continue;
            }
            List<IrPhi> prunedPhis = new ArrayList<>(cb.phis().size());
            for (IrPhi phi : cb.phis()) {
                List<IrIncoming> kept = new ArrayList<>(phi.incomings().size());
                for (IrIncoming inc : phi.incomings()) {
                    if (inc.predLabel().equals(preheaderLabel) || reachable.contains(inc.predLabel())) {
                        kept.add(inc);
                    }
                }
                prunedPhis.add(new IrPhi(phi.dest(), phi.type(), kept, phi.fastMathFlags()));
            }
            pruned.add(new IrBlock(cb.label(), prunedPhis, cb.instructions(), cb.terminator()));
        }
        return pruned;
    }

    private static IrTerminator cloneTerminator(IrTerminator term,
                                                Map<String, String> labelMap,
                                                Map<String, IrOperand> varMap,
                                                String condVarName,
                                                boolean condValue,
                                                Map<String, IrOperand> subst) {
        return switch (term) {
            case Br br -> new Br(labelMap.getOrDefault(br.target(), br.target()));
            case CondBr cbr -> {
                IrOperand resolved = IrPassContext.resolve(cbr.cond(), subst);
                if (resolved instanceof Var v && v.name().equals(condVarName)) {
                    String chosen = condValue ? cbr.trueTarget() : cbr.falseTarget();
                    yield new Br(labelMap.getOrDefault(chosen, chosen));
                }
                IrOperand newCond = LoopRotatePass.remapOperand(cbr.cond(), varMap, subst);
                String t = labelMap.getOrDefault(cbr.trueTarget(), cbr.trueTarget());
                String f = labelMap.getOrDefault(cbr.falseTarget(), cbr.falseTarget());
                yield new CondBr(newCond, t, f);
            }
            case Switch sw -> {
                List<SwitchCase> cases = new ArrayList<>(sw.cases().size());
                for (SwitchCase c : sw.cases()) {
                    cases.add(new SwitchCase(c.value(), labelMap.getOrDefault(c.target(), c.target())));
                }
                yield new Switch(
                        sw.type(),
                        LoopRotatePass.remapOperand(sw.value(), varMap, subst),
                        labelMap.getOrDefault(sw.defaultTarget(), sw.defaultTarget()),
                        cases);
            }
            default -> term;
        };
    }
}
