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
package intrinsic.llvm.pass;

import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrTerminator;
import intrinsic.llvm.LlvmIr.Ret;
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
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class CfgSimplifyPass {
    private CfgSimplifyPass() {
    }

    public static List<IrBlock> pruneUnreachableBlocks(List<IrBlock> blocks) {
        if (blocks.isEmpty()) return blocks;
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : blocks) {
            byLabel.put(b.label(), b);
        }
        Map<String, Set<String>> preds = new HashMap<>();
        Set<String> reachable = new HashSet<>();
        Deque<String> work = new ArrayDeque<>();
        String entry = blocks.get(0).label();
        reachable.add(entry);
        preds.put(entry, new HashSet<>());
        work.add(entry);
        while (!work.isEmpty()) {
            String lbl = work.removeFirst();
            IrBlock b = byLabel.get(lbl);
            if (b == null) continue;
            switch (b.terminator()) {
                case Br br -> {
                    preds.computeIfAbsent(br.target(), ignored -> new HashSet<>()).add(lbl);
                    if (reachable.add(br.target())) work.add(br.target());
                }
                case CondBr cbr -> {
                    preds.computeIfAbsent(cbr.trueTarget(), ignored -> new HashSet<>()).add(lbl);
                    if (reachable.add(cbr.trueTarget())) work.add(cbr.trueTarget());
                    preds.computeIfAbsent(cbr.falseTarget(), ignored -> new HashSet<>()).add(lbl);
                    if (reachable.add(cbr.falseTarget())) work.add(cbr.falseTarget());
                }
                case Switch sw -> {
                    preds.computeIfAbsent(sw.defaultTarget(), ignored -> new HashSet<>()).add(lbl);
                    if (reachable.add(sw.defaultTarget())) work.add(sw.defaultTarget());
                    for (SwitchCase c : sw.cases()) {
                        preds.computeIfAbsent(c.target(), ignored -> new HashSet<>()).add(lbl);
                        if (reachable.add(c.target())) work.add(c.target());
                    }
                }
                case Ret ignored -> {}
                case Unreachable ignored -> {}
            }
        }
        List<IrBlock> out = new ArrayList<>(reachable.size());
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) continue;
            Set<String> blockPreds = preds.getOrDefault(b.label(), Set.of());
            List<IrPhi> prunedPhis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                List<IrIncoming> valid = new ArrayList<>(phi.incomings().size());
                for (IrIncoming inc : phi.incomings()) {
                    if (blockPreds.contains(inc.predLabel())) {
                        valid.add(inc);
                    }
                }
                prunedPhis.add(new IrPhi(phi.dest(), phi.type(), valid, phi.fastMathFlags()));
            }
            out.add(new IrBlock(b.label(), prunedPhis, b.instructions(), b.terminator()));
        }
        return out;
    }

    public static List<IrBlock> collapseSinglePhis(List<IrBlock> blocks, Map<String, IrOperand> subst) {
        Map<String, IrPhi> phiByDest = new HashMap<>();
        for (IrBlock b : blocks) {
            for (IrPhi phi : b.phis()) {
                phiByDest.put(phi.dest(), phi);
            }
        }
        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            List<IrPhi> remaining = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                IrOperand replacement = findUniquePhiValue(phi, subst);
                if (replacement != null && !formsPhiCycle(phi.dest(), replacement, phiByDest, subst)) {
                    subst.put(phi.dest(), replacement);
                } else {
                    remaining.add(phi);
                }
            }
            out.add(new IrBlock(b.label(), remaining, b.instructions(), b.terminator()));
        }
        return out;
    }

    private static boolean formsPhiCycle(String startDest, IrOperand replacement,
                                         Map<String, IrPhi> phiByDest, Map<String, IrOperand> subst) {
        IrOperand cur = replacement;
        Set<String> seen = new HashSet<>();
        while (cur instanceof Var v) {
            if (v.name().equals(startDest)) {
                return true;
            }
            if (!seen.add(v.name())) {
                return true;
            }
            IrOperand mapped = subst.get(v.name());
            if (mapped != null) {
                cur = mapped;
                continue;
            }
            IrPhi targetPhi = phiByDest.get(v.name());
            if (targetPhi == null) {
                return false;
            }
            cur = findUniquePhiValue(targetPhi, subst);
        }
        return false;
    }

    public static IrOperand findUniquePhiValue(IrPhi phi, Map<String, IrOperand> subst) {
        if (phi.incomings().isEmpty()) {
            return null;
        }
        IrOperand unique = null;
        for (IrIncoming inc : phi.incomings()) {
            IrOperand val = IrPassContext.resolve(inc.value(), subst);
            if (IrPassContext.isSelfRef(val, phi.dest())) {
                continue;
            }
            if (unique == null) {
                unique = val;
            } else if (!unique.equals(val)) {
                return null;
            }
        }
        return unique;
    }

    public static List<IrBlock> mergeLinearBlocks(List<IrBlock> blocks) {
        if (blocks.size() <= 1) return blocks;
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : blocks) {
            byLabel.put(b.label(), b);
        }
        Set<String> reachable = new HashSet<>();
        Deque<String> work = new ArrayDeque<>();
        String entry = blocks.get(0).label();
        reachable.add(entry);
        work.add(entry);
        while (!work.isEmpty()) {
            String cur = work.removeFirst();
            IrBlock b = byLabel.get(cur);
            if (b == null) continue;
            switch (b.terminator()) {
                case Br br -> {
                    if (reachable.add(br.target())) work.add(br.target());
                }
                case CondBr cbr -> {
                    if (reachable.add(cbr.trueTarget())) work.add(cbr.trueTarget());
                    if (reachable.add(cbr.falseTarget())) work.add(cbr.falseTarget());
                }
                case Switch sw -> {
                    if (reachable.add(sw.defaultTarget())) work.add(sw.defaultTarget());
                    for (SwitchCase c : sw.cases()) {
                        if (reachable.add(c.target())) work.add(c.target());
                    }
                }
                case Ret ignored -> {}
                case Unreachable ignored -> {}
            }
        }
        List<IrBlock> live = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            if (reachable.contains(b.label())) live.add(b);
        }
        if (live.size() <= 1) return live;

        Map<String, Integer> predCount = new HashMap<>();
        byLabel = new LinkedHashMap<>();
        for (IrBlock b : live) {
            byLabel.put(b.label(), b);
            predCount.putIfAbsent(b.label(), 0);
        }
        for (IrBlock b : live) {
            switch (b.terminator()) {
                case Br br -> predCount.merge(br.target(), 1, Integer::sum);
                case CondBr cbr -> {
                    predCount.merge(cbr.trueTarget(), 1, Integer::sum);
                    predCount.merge(cbr.falseTarget(), 1, Integer::sum);
                }
                case Switch sw -> {
                    predCount.merge(sw.defaultTarget(), 1, Integer::sum);
                    for (SwitchCase c : sw.cases()) {
                        predCount.merge(c.target(), 1, Integer::sum);
                    }
                }
                case Ret ignored -> {}
                case Unreachable ignored -> {}
            }
        }

        Set<String> merged = new HashSet<>();
        Map<String, String> mergedInto = new HashMap<>();
        Map<String, IrBlock> outMap = new LinkedHashMap<>();
        for (IrBlock orig : live) {
            String bLabel = orig.label();
            if (merged.contains(bLabel)) continue;
            List<IrInst> insts = new ArrayList<>(orig.instructions());
            IrTerminator term = orig.terminator();
            while (term instanceof Br(String tLabel)) {
                if (tLabel.equals(bLabel) || tLabel.equals(entry) || merged.contains(tLabel)) break;
                if (predCount.getOrDefault(tLabel, 0) != 1) break;
                IrBlock target = outMap.getOrDefault(tLabel, byLabel.get(tLabel));
                if (target == null || !target.phis().isEmpty()) break;
                insts.addAll(target.instructions());
                term = target.terminator();
                outMap.remove(tLabel);
                merged.add(tLabel);
                mergedInto.put(tLabel, bLabel);
            }
            outMap.put(bLabel, new IrBlock(bLabel, orig.phis(), insts, term));
        }

        List<IrBlock> out = new ArrayList<>(outMap.values());
        if (mergedInto.isEmpty()) {
            return out;
        }
        List<IrBlock> rewritten = new ArrayList<>(out.size());
        for (IrBlock b : out) {
            if (b.phis().isEmpty()) {
                rewritten.add(b);
                continue;
            }
            List<IrPhi> newPhis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                List<IrIncoming> newIncomings = new ArrayList<>(phi.incomings().size());
                for (IrIncoming inc : phi.incomings()) {
                    String pred = inc.predLabel();
                    while (mergedInto.containsKey(pred)) {
                        pred = mergedInto.get(pred);
                    }
                    newIncomings.add(new IrIncoming(inc.value(), pred));
                }
                newPhis.add(new IrPhi(phi.dest(), phi.type(), newIncomings, phi.fastMathFlags()));
            }
            rewritten.add(new IrBlock(b.label(), newPhis, b.instructions(), b.terminator()));
        }
        return rewritten;
    }
}
