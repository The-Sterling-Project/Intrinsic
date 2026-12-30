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
 * The loop rotation transformation comes from
 * llvm/lib/Transforms/Scalar/LoopRotation.cpp.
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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class LoopRotatePass {
    private static final int MAX_HEADER_INSTS = 16;

    private LoopRotatePass() {
    }

    public static List<IrBlock> rotateLoops(List<IrBlock> blocks, Map<String, IrOperand> subst) {
        if (blocks.size() < 2) {
            return blocks;
        }
        List<IrBlock> current = blocks;
        boolean changed = true;
        int rounds = 0;
        while (changed && rounds++ < 8) {
            changed = false;
            List<NaturalLoop> loops = findNaturalLoops(current);
            for (int i = 0; i < loops.size(); i++) {
                NaturalLoop loop = loops.get(i);
                if (isNestedLoop(loop, loops, i)) {
                    continue;
                }
                List<IrBlock> rotated = tryRotate(current, loop, subst);
                if (rotated != null) {
                    current = rotated;
                    changed = true;
                    break;
                }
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
            if (target.blocks().containsAll(other.blocks()) || other.blocks().containsAll(target.blocks())) {
                return true;
            }
        }
        return false;
    }

    record NaturalLoop(String header, String latch, Set<String> blocks, List<String> outsidePreds, Set<String> exits) {}

    static List<NaturalLoop> findNaturalLoops(List<IrBlock> blocks) {
        if (blocks.isEmpty()) {
            return List.of();
        }
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : blocks) {
            byLabel.put(b.label(), b);
        }
        String entry = blocks.get(0).label();
        Set<String> reachable = IrPassContext.reachableLabels(blocks);
        Map<String, List<String>> preds = buildPreds(blocks);
        Map<String, String> idom = IrPassContext.computeIdoms(entry, reachable, preds, byLabel);

        // Group backedges by header
        Map<String, List<String>> backedges = new LinkedHashMap<>();
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) {
                continue;
            }
            for (String succ : successors(b.terminator())) {
                if (dominates(succ, b.label(), entry, idom)) {
                    backedges.computeIfAbsent(succ, ignored -> new ArrayList<>()).add(b.label());
                }
            }
        }

        List<NaturalLoop> result = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : backedges.entrySet()) {
            String header = e.getKey();
            List<String> latches = e.getValue();
            if (latches.size() != 1) {
                continue;
            }
            String latch = latches.get(0);
            Set<String> loopBlocks = new LinkedHashSet<>();
            loopBlocks.add(header);
            if (!latch.equals(header)) {
                Deque<String> work = new ArrayDeque<>();
                loopBlocks.add(latch);
                work.addLast(latch);
                while (!work.isEmpty()) {
                    String cur = work.removeFirst();
                    for (String p : preds.getOrDefault(cur, List.of())) {
                        if (reachable.contains(p) && loopBlocks.add(p)) {
                            work.addLast(p);
                        }
                    }
                }
            }

            List<String> outsidePreds = new ArrayList<>();
            for (String p : preds.getOrDefault(header, List.of())) {
                if (reachable.contains(p) && !loopBlocks.contains(p)) {
                    outsidePreds.add(p);
                }
            }
            if (outsidePreds.isEmpty()) {
                continue;
            }

            Set<String> exits = new LinkedHashSet<>();
            for (String lbl : loopBlocks) {
                IrBlock lb = byLabel.get(lbl);
                if (lb == null) {
                    continue;
                }
                for (String succ : successors(lb.terminator())) {
                    if (!loopBlocks.contains(succ)) {
                        exits.add(succ);
                    }
                }
            }
            result.add(new NaturalLoop(header, latch, loopBlocks, outsidePreds, exits));
        }
        return result;
    }

    private static List<IrBlock> tryRotate(List<IrBlock> blocks, NaturalLoop loop, Map<String, IrOperand> subst) {
        if (loop.header().equals(loop.latch())) {
            return null;
        }
        if (loop.exits().size() != 1) {
            return null;
        }
        String exitLabel = loop.exits().iterator().next();

        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : blocks) {
            byLabel.put(b.label(), b);
        }
        IrBlock header = byLabel.get(loop.header());
        IrBlock latch = byLabel.get(loop.latch());
        IrBlock exit = byLabel.get(exitLabel);
        if (header == null || latch == null || exit == null) {
            return null;
        }
        if (!(header.terminator() instanceof CondBr hdrCbr)) {
            return null;
        }
        if (!(latch.terminator() instanceof Br latchBr) || !latchBr.target().equals(loop.header())) {
            return null;
        }
        if (header.instructions().size() > MAX_HEADER_INSTS) {
            return null;
        }

        boolean trueInLoop = loop.blocks().contains(hdrCbr.trueTarget());
        boolean falseInLoop = loop.blocks().contains(hdrCbr.falseTarget());
        if (trueInLoop == falseInLoop) {
            return null;
        }
        String bodyEntryLabel = trueInLoop ? hdrCbr.trueTarget() : hdrCbr.falseTarget();
        String hdrExit = trueInLoop ? hdrCbr.falseTarget() : hdrCbr.trueTarget();
        if (!hdrExit.equals(exitLabel)) {
            return null;
        }

        // Only rotate when the exit condition lives in the header and bodyEntry has only header as predecessor
        Map<String, List<String>> preds = buildPreds(blocks);
        List<String> bodyPreds = preds.getOrDefault(bodyEntryLabel, List.of());
        if (bodyPreds.size() != 1 || !bodyPreds.get(0).equals(loop.header())) {
            return null;
        }
        // Reject if any other block inside the loop exits
        for (String lbl : loop.blocks()) {
            if (lbl.equals(loop.header())) {
                continue;
            }
            IrBlock lb = byLabel.get(lbl);
            for (String succ : successors(lb.terminator())) {
                if (!loop.blocks().contains(succ)) {
                    return null;
                }
            }
        }
        for (IrInst inst : header.instructions()) {
            if (!canDuplicate(inst)) {
                return null;
            }
        }

        // Ensure a dedicated preheader exists
        List<IrBlock> working = blocks;
        String preheaderLabel = findDedicatedPreheader(working, loop);
        if (preheaderLabel == null) {
            PreheaderResult phRes = insertPreheader(working, loop);
            if (phRes == null) {
                return null;
            }
            working = phRes.blocks();
            preheaderLabel = phRes.preheaderLabel();
            byLabel.clear();
            for (IrBlock b : working) {
                byLabel.put(b.label(), b);
            }
            header = byLabel.get(loop.header());
            latch = byLabel.get(loop.latch());
            exit = byLabel.get(exitLabel);
        }
        IrBlock preheader = byLabel.get(preheaderLabel);
        if (preheader == null || !(preheader.terminator() instanceof Br)) {
            return null;
        }

        Set<String> names = IrPassContext.collectNames(working);
        Map<String, IrOperand> preMap = new HashMap<>();
        Map<String, IrOperand> latchMap = new HashMap<>();
        Map<String, IrType> headerValTypes = new HashMap<>();

        List<IrPhi> rotatedBodyPhis = new ArrayList<>();
        for (IrPhi phi : header.phis()) {
            IrOperand initVal = null;
            IrOperand backVal = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(preheaderLabel)) {
                    initVal = IrPassContext.resolve(inc.value(), subst);
                } else if (inc.predLabel().equals(loop.latch())) {
                    backVal = IrPassContext.resolve(inc.value(), subst);
                } else {
                    return null;
                }
            }
            if (initVal == null || backVal == null) {
                return null;
            }
            preMap.put(phi.dest(), initVal);
            latchMap.put(phi.dest(), backVal);
            headerValTypes.put(phi.dest(), phi.type());
            rotatedBodyPhis.add(new IrPhi(
                    phi.dest(),
                    phi.type(),
                    List.of(new IrIncoming(initVal, preheaderLabel), new IrIncoming(backVal, loop.latch())),
                    phi.fastMathFlags()));
        }

        // Duplicate header instructions into preheader and latch
        List<IrInst> preInsts = new ArrayList<>(preheader.instructions());
        List<IrInst> latchInsts = new ArrayList<>(latch.instructions());
        Map<String, String> headerInstPreNames = new HashMap<>();
        Map<String, String> headerInstLatNames = new HashMap<>();
        for (IrInst inst : header.instructions()) {
            String d = IrPassContext.destOf(inst);
            if (d == null) {
                return null;
            }
            IrType t = typeOfInst(inst);
            if (t == null) {
                return null;
            }
            String preName = IrPassContext.freshName(names, d + ".pre");
            String latName = IrPassContext.freshName(names, d + ".lat");
            preInsts.add(remapInst(inst, preName, preMap, subst));
            latchInsts.add(remapInst(inst, latName, latchMap, subst));
            preMap.put(d, new Var(preName, t));
            latchMap.put(d, new Var(latName, t));
            headerInstPreNames.put(d, preName);
            headerInstLatNames.put(d, latName);
            headerValTypes.put(d, t);
        }

        // Compute which header instruction results are used in body or outside the loop
        Set<String> usedInBody = new HashSet<>();
        Set<String> usedOutsideLoop = new HashSet<>();
        // Include header instructions referenced by header-phi backedges so rotatedBodyPhis,
        // latchInsts, and LCSSA exit phis never reference undefined SSA values
        for (IrPhi phi : header.phis()) {
            collectOperandVar(latchMap.get(phi.dest()), usedInBody);
        }
        Set<String> headerInstSet = new HashSet<>(headerInstPreNames.keySet());
        for (IrBlock b : working) {
            if (b.label().equals(loop.header())) {
                continue;
            }
            boolean inLoop = loop.blocks().contains(b.label());
            Set<String> target = inLoop ? usedInBody : usedOutsideLoop;
            for (IrPhi phi : b.phis()) {
                for (IrIncoming inc : phi.incomings()) {
                    if (inLoop || !inc.predLabel().equals(loop.header())) {
                        collectOperandVar(inc.value(), target);
                    }
                }
            }
            for (IrInst inst : b.instructions()) {
                collectInstVars(inst, target);
            }
            collectTermVars(b.terminator(), target);
        }
        for (String name : new ArrayList<>(usedOutsideLoop)) {
            if (headerValTypes.containsKey(name) && !headerInstSet.contains(name)) {
                collectOperandVar(latchMap.get(name), usedInBody);
            }
        }

        for (IrInst inst : header.instructions()) {
            String d = IrPassContext.destOf(inst);
            if (d != null && usedInBody.contains(d)) {
                IrType t = headerValTypes.get(d);
                rotatedBodyPhis.add(new IrPhi(
                        d,
                        t,
                        List.of(
                                new IrIncoming(new Var(headerInstPreNames.get(d), t), preheaderLabel),
                                new IrIncoming(new Var(headerInstLatNames.get(d), t), loop.latch()))));
            }
        }

        // Build new terminators for preheader and latch
        IrOperand preCond = remapOperand(hdrCbr.cond(), preMap, subst);
        IrOperand latchCond = remapOperand(hdrCbr.cond(), latchMap, subst);
        IrTerminator preTerm = trueInLoop
                ? new CondBr(preCond, bodyEntryLabel, exitLabel)
                : new CondBr(preCond, exitLabel, bodyEntryLabel);
        IrTerminator latchTerm = trueInLoop
                ? new CondBr(latchCond, bodyEntryLabel, exitLabel)
                : new CondBr(latchCond, exitLabel, bodyEntryLabel);

        // Update exit phis and create LCSSA phis for header values used directly outside the loop
        Map<String, IrOperand> outsideRemap = new HashMap<>();
        List<IrPhi> newExitPhis = new ArrayList<>(exit.phis().size());
        for (IrPhi phi : exit.phis()) {
            List<IrIncoming> updated = new ArrayList<>(phi.incomings().size() + 1);
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.header())) {
                    IrOperand preVal = remapOperand(inc.value(), preMap, subst);
                    IrOperand latVal = remapOperand(inc.value(), latchMap, subst);
                    updated.add(new IrIncoming(preVal, preheaderLabel));
                    updated.add(new IrIncoming(latVal, loop.latch()));
                } else {
                    updated.add(inc);
                }
            }
            newExitPhis.add(new IrPhi(phi.dest(), phi.type(), updated, phi.fastMathFlags()));
        }
        int origExitPhiCount = newExitPhis.size();
        if (!usedOutsideLoop.isEmpty()) {
            boolean needsLcssa = false;
            for (String name : usedOutsideLoop) {
                if (headerValTypes.containsKey(name)) {
                    needsLcssa = true;
                    break;
                }
            }
            if (needsLcssa) {
                Map<String, List<String>> exitPreds = buildPreds(working);
                for (String p : exitPreds.getOrDefault(exitLabel, List.of())) {
                    if (!p.equals(loop.header())) {
                        return null;
                    }
                }
            }
        }
        for (String name : usedOutsideLoop) {
            if (!headerValTypes.containsKey(name)) {
                continue;
            }
            IrType t = headerValTypes.get(name);
            String lcssaName = IrPassContext.freshName(names, name + ".lcssa");
            newExitPhis.add(new IrPhi(
                    lcssaName,
                    t,
                    List.of(
                            new IrIncoming(preMap.get(name), preheaderLabel),
                            new IrIncoming(latchMap.get(name), loop.latch()))));
            outsideRemap.put(name, new Var(lcssaName, t));
        }
        if (!outsideRemap.isEmpty()) {
            for (int pi = 0; pi < origExitPhiCount; pi++) {
                IrPhi phi = newExitPhis.get(pi);
                List<IrIncoming> fixed = new ArrayList<>(phi.incomings().size());
                boolean changed = false;
                for (IrIncoming inc : phi.incomings()) {
                    if (!inc.predLabel().equals(preheaderLabel) && !inc.predLabel().equals(loop.latch())) {
                        IrOperand remapped = remapOperand(inc.value(), outsideRemap, subst);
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

        // Rebuild block list without old header
        List<IrBlock> out = new ArrayList<>(working.size() - 1);
        for (IrBlock b : working) {
            if (b.label().equals(loop.header())) {
                continue;
            }
            if (b.label().equals(preheaderLabel)) {
                out.add(new IrBlock(preheaderLabel, preheader.phis(), preInsts, preTerm));
            } else if (b.label().equals(bodyEntryLabel)) {
                List<IrPhi> mergedPhis = new ArrayList<>(rotatedBodyPhis);
                for (IrPhi bp : b.phis()) {
                    List<IrIncoming> updated = new ArrayList<>();
                    for (IrIncoming inc : bp.incomings()) {
                        if (inc.predLabel().equals(loop.header())) {
                            updated.add(new IrIncoming(remapOperand(inc.value(), preMap, subst), preheaderLabel));
                            updated.add(new IrIncoming(remapOperand(inc.value(), latchMap, subst), loop.latch()));
                        } else {
                            updated.add(inc);
                        }
                    }
                    mergedPhis.add(new IrPhi(bp.dest(), bp.type(), updated, bp.fastMathFlags()));
                }
                if (b.label().equals(loop.latch())) {
                    out.add(new IrBlock(b.label(), mergedPhis, latchInsts, latchTerm));
                } else {
                    out.add(new IrBlock(b.label(), mergedPhis, b.instructions(), b.terminator()));
                }
            } else if (b.label().equals(loop.latch())) {
                out.add(new IrBlock(b.label(), b.phis(), latchInsts, latchTerm));
            } else if (b.label().equals(exitLabel)) {
                List<IrInst> exitInsts = outsideRemap.isEmpty() ? b.instructions() : remapInsts(b.instructions(), outsideRemap, subst);
                IrTerminator exitTerm = outsideRemap.isEmpty() ? b.terminator() : remapTerm(b.terminator(), outsideRemap, subst);
                out.add(new IrBlock(exitLabel, newExitPhis, exitInsts, exitTerm));
            } else if (!outsideRemap.isEmpty() && !loop.blocks().contains(b.label())) {
                List<IrPhi> rPhis = remapPhis(b.phis(), outsideRemap, subst);
                List<IrInst> rInsts = remapInsts(b.instructions(), outsideRemap, subst);
                IrTerminator rTerm = remapTerm(b.terminator(), outsideRemap, subst);
                out.add(new IrBlock(b.label(), rPhis, rInsts, rTerm));
            } else {
                out.add(b);
            }
        }
        return out;
    }

    record PreheaderResult(List<IrBlock> blocks, String preheaderLabel) {}

    static String findDedicatedPreheader(List<IrBlock> blocks, NaturalLoop loop) {
        if (loop.outsidePreds().size() != 1) {
            return null;
        }
        String predLabel = loop.outsidePreds().get(0);
        for (IrBlock b : blocks) {
            if (b.label().equals(predLabel)) {
                if (b.terminator() instanceof Br br && br.target().equals(loop.header())) {
                    return predLabel;
                }
                return null;
            }
        }
        return null;
    }

    static PreheaderResult insertPreheader(List<IrBlock> blocks, NaturalLoop loop) {
        Set<String> names = IrPassContext.collectNames(blocks);
        String preLabel = IrPassContext.freshName(names, loop.header() + ".preheader");
        Set<String> outsideSet = new HashSet<>(loop.outsidePreds());

        IrBlock header = null;
        int headerIdx = -1;
        for (int i = 0; i < blocks.size(); i++) {
            if (blocks.get(i).label().equals(loop.header())) {
                header = blocks.get(i);
                headerIdx = i;
                break;
            }
        }
        if (header == null) {
            return null;
        }

        List<IrPhi> prePhis = new ArrayList<>();
        List<IrPhi> newHeaderPhis = new ArrayList<>(header.phis().size());
        for (IrPhi phi : header.phis()) {
            List<IrIncoming> outIncs = new ArrayList<>();
            List<IrIncoming> inIncs = new ArrayList<>();
            for (IrIncoming inc : phi.incomings()) {
                if (outsideSet.contains(inc.predLabel())) {
                    outIncs.add(inc);
                } else {
                    inIncs.add(inc);
                }
            }
            if (outIncs.size() == 1) {
                inIncs.add(new IrIncoming(outIncs.get(0).value(), preLabel));
            } else if (outIncs.size() > 1) {
                String pName = IrPassContext.freshName(names, phi.dest() + ".pre");
                prePhis.add(new IrPhi(pName, phi.type(), outIncs, phi.fastMathFlags()));
                inIncs.add(new IrIncoming(new Var(pName, phi.type()), preLabel));
            }
            newHeaderPhis.add(new IrPhi(phi.dest(), phi.type(), inIncs, phi.fastMathFlags()));
        }

        IrBlock preheader = new IrBlock(preLabel, prePhis, List.of(), new Br(loop.header()));
        List<IrBlock> out = new ArrayList<>(blocks.size() + 1);
        for (int i = 0; i < blocks.size(); i++) {
            IrBlock b = blocks.get(i);
            if (i == headerIdx) {
                out.add(preheader);
                out.add(new IrBlock(b.label(), newHeaderPhis, b.instructions(), b.terminator()));
            } else if (outsideSet.contains(b.label())) {
                out.add(new IrBlock(b.label(), b.phis(), b.instructions(), redirectTarget(b.terminator(), loop.header(), preLabel)));
            } else {
                out.add(b);
            }
        }
        return new PreheaderResult(out, preLabel);
    }

    static boolean canDuplicate(IrInst inst) {
        return switch (inst) {
            case Alloca ignored -> false;
            case Store ignored -> false;
            case Load ld -> ld.isPlain();
            case Call c -> IrPassContext.isPureMathIntrinsic(c.callee());
            default -> true;
        };
    }

    static IrType typeOfInst(IrInst inst) {
        return switch (inst) {
            case BinOp b -> b.type();
            case FNeg f -> f.type();
            case ICmp ignored -> IrType.I1;
            case FCmp ignored -> IrType.I1;
            case Cast c -> c.dstType();
            case Select s -> s.type();
            case Gep ignored -> IrType.PTR;
            case Load l -> l.type();
            case Call c -> c.retType();
            case Freeze f -> f.type();
            case Alloca ignored -> IrType.PTR;
            case Store ignored -> null;
        };
    }

    static Map<String, List<String>> buildPreds(List<IrBlock> blocks) {
        Map<String, List<String>> preds = new HashMap<>();
        for (IrBlock b : blocks) {
            preds.computeIfAbsent(b.label(), ignored -> new ArrayList<>());
        }
        for (IrBlock b : blocks) {
            for (String succ : successors(b.terminator())) {
                preds.computeIfAbsent(succ, ignored -> new ArrayList<>()).add(b.label());
            }
        }
        return preds;
    }

    static List<String> successors(IrTerminator term) {
        return switch (term) {
            case Br br -> List.of(br.target());
            case CondBr cbr -> cbr.trueTarget().equals(cbr.falseTarget())
                    ? List.of(cbr.trueTarget())
                    : List.of(cbr.trueTarget(), cbr.falseTarget());
            case Switch sw -> {
                List<String> out = new ArrayList<>(1 + sw.cases().size());
                out.add(sw.defaultTarget());
                for (SwitchCase c : sw.cases()) {
                    if (!out.contains(c.target())) {
                        out.add(c.target());
                    }
                }
                yield out;
            }
            case Ret ignored -> List.of();
            case Unreachable ignored -> List.of();
        };
    }

    static boolean dominates(String dom, String node, String entry, Map<String, String> idom) {
        String cur = node;
        while (cur != null) {
            if (cur.equals(dom)) {
                return true;
            }
            if (cur.equals(entry)) {
                return false;
            }
            cur = idom.get(cur);
        }
        return false;
    }

    static IrTerminator redirectTarget(IrTerminator term, String from, String to) {
        return switch (term) {
            case Br br -> br.target().equals(from) ? new Br(to) : br;
            case CondBr cbr -> new CondBr(
                    cbr.cond(),
                    cbr.trueTarget().equals(from) ? to : cbr.trueTarget(),
                    cbr.falseTarget().equals(from) ? to : cbr.falseTarget());
            case Switch sw -> {
                List<SwitchCase> cases = new ArrayList<>(sw.cases().size());
                for (SwitchCase c : sw.cases()) {
                    cases.add(c.target().equals(from) ? new SwitchCase(c.value(), to) : c);
                }
                yield new Switch(
                        sw.type(),
                        sw.value(),
                        sw.defaultTarget().equals(from) ? to : sw.defaultTarget(),
                        cases);
            }
            default -> term;
        };
    }

    static IrOperand remapOperand(IrOperand op, Map<String, IrOperand> remap, Map<String, IrOperand> subst) {
        IrOperand resolved = IrPassContext.resolve(op, subst);
        if (resolved instanceof Var v) {
            IrOperand mapped = remap.get(v.name());
            if (mapped != null) {
                return mapped;
            }
        }
        return resolved;
    }

    static IrInst remapInst(IrInst inst, String newDest, Map<String, IrOperand> remap, Map<String, IrOperand> subst) {
        return switch (inst) {
            case BinOp b -> new BinOp(newDest, b.op(), b.type(),
                    remapOperand(b.lhs(), remap, subst),
                    remapOperand(b.rhs(), remap, subst), b.flags());
            case FNeg f -> new FNeg(newDest, f.type(), remapOperand(f.operand(), remap, subst), f.fastMathFlags());
            case ICmp c -> new ICmp(newDest, c.pred(), c.type(),
                    remapOperand(c.lhs(), remap, subst),
                    remapOperand(c.rhs(), remap, subst), c.flags());
            case FCmp c -> new FCmp(newDest, c.pred(), c.type(),
                    remapOperand(c.lhs(), remap, subst),
                    remapOperand(c.rhs(), remap, subst), c.fastMathFlags());
            case Cast c -> new Cast(newDest, c.op(), c.srcType(),
                    remapOperand(c.value(), remap, subst), c.dstType(), c.flags());
            case Select s -> new Select(newDest, s.type(),
                    remapOperand(s.cond(), remap, subst),
                    remapOperand(s.trueVal(), remap, subst),
                    remapOperand(s.falseVal(), remap, subst), s.fastMathFlags());
            case Gep g -> new Gep(newDest, g.strideBytes(),
                    remapOperand(g.base(), remap, subst),
                    remapOperand(g.index(), remap, subst), g.flags());
            case Load l -> new Load(newDest, l.type(), remapOperand(l.addr(), remap, subst),
                    l.isVolatile(), l.ordering(), l.align());
            case Store s -> new Store(s.type(),
                    remapOperand(s.value(), remap, subst),
                    remapOperand(s.addr(), remap, subst),
                    s.isVolatile(), s.ordering(), s.align());
            case Call c -> {
                List<IrOperand> args = new ArrayList<>(c.args().size());
                for (IrOperand a : c.args()) {
                    args.add(remapOperand(a, remap, subst));
                }
                yield new Call(newDest, c.retType(), c.callee(), args, c.fastMathFlags(), c.tailKind());
            }
            case Freeze f -> new Freeze(newDest, f.type(), remapOperand(f.value(), remap, subst));
            case Alloca a -> new Alloca(newDest, a.allocType(), a.arrayCount(), a.align());
        };
    }

    static List<IrPhi> remapPhis(List<IrPhi> phis, Map<String, IrOperand> remap, Map<String, IrOperand> subst) {
        List<IrPhi> out = new ArrayList<>(phis.size());
        for (IrPhi p : phis) {
            List<IrIncoming> incs = new ArrayList<>(p.incomings().size());
            for (IrIncoming inc : p.incomings()) {
                incs.add(new IrIncoming(remapOperand(inc.value(), remap, subst), inc.predLabel()));
            }
            out.add(new IrPhi(p.dest(), p.type(), incs, p.fastMathFlags()));
        }
        return out;
    }

    static List<IrInst> remapInsts(List<IrInst> insts, Map<String, IrOperand> remap, Map<String, IrOperand> subst) {
        List<IrInst> out = new ArrayList<>(insts.size());
        for (IrInst inst : insts) {
            out.add(remapInst(inst, IrPassContext.destOf(inst), remap, subst));
        }
        return out;
    }

    static IrTerminator remapTerm(IrTerminator term, Map<String, IrOperand> remap, Map<String, IrOperand> subst) {
        return switch (term) {
            case Ret r -> r.value() == null ? r : new Ret(r.type(), remapOperand(r.value(), remap, subst));
            case CondBr cbr -> new CondBr(remapOperand(cbr.cond(), remap, subst), cbr.trueTarget(), cbr.falseTarget());
            case Switch sw -> new Switch(sw.type(), remapOperand(sw.value(), remap, subst), sw.defaultTarget(), sw.cases());
            default -> term;
        };
    }

    static void collectOperandVar(IrOperand op, Set<String> out) {
        if (op instanceof Var v) {
            out.add(v.name());
        }
    }

    static void collectInstVars(IrInst inst, Set<String> out) {
        switch (inst) {
            case BinOp b -> {
                collectOperandVar(b.lhs(), out);
                collectOperandVar(b.rhs(), out);
            }
            case FNeg f -> collectOperandVar(f.operand(), out);
            case ICmp c -> {
                collectOperandVar(c.lhs(), out);
                collectOperandVar(c.rhs(), out);
            }
            case FCmp c -> {
                collectOperandVar(c.lhs(), out);
                collectOperandVar(c.rhs(), out);
            }
            case Cast c -> collectOperandVar(c.value(), out);
            case Select s -> {
                collectOperandVar(s.cond(), out);
                collectOperandVar(s.trueVal(), out);
                collectOperandVar(s.falseVal(), out);
            }
            case Gep g -> {
                collectOperandVar(g.base(), out);
                collectOperandVar(g.index(), out);
            }
            case Load l -> collectOperandVar(l.addr(), out);
            case Store s -> {
                collectOperandVar(s.value(), out);
                collectOperandVar(s.addr(), out);
            }
            case Call c -> {
                for (IrOperand a : c.args()) {
                    collectOperandVar(a, out);
                }
            }
            case Freeze f -> collectOperandVar(f.value(), out);
            case Alloca ignored -> {
            }
        }
    }

    static void collectTermVars(IrTerminator term, Set<String> out) {
        switch (term) {
            case Ret r -> {
                if (r.value() != null) {
                    collectOperandVar(r.value(), out);
                }
            }
            case CondBr cbr -> collectOperandVar(cbr.cond(), out);
            case Switch sw -> collectOperandVar(sw.value(), out);
            default -> {
            }
        }
    }
}
