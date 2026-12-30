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
 * The aggressive dead code elimination algorithm comes from
 * llvm/lib/Transforms/Scalar/ADCE.cpp.
 *
 * Part of the LLVM Project, under the Apache License v2.0 with LLVM Exceptions.
 * See https://llvm.org/LICENSE.txt for license information.
 * SPDX-License-Identifier: Apache-2.0 WITH LLVM-exception
 */
package intrinsic.llvm.pass;

import intrinsic.llvm.LlvmIr.Alloca;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.Call;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrTerminator;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.Unreachable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class AdcePass {
    private static final String VIRTUAL_EXIT = "<adce.exit>";

    private AdcePass() {
    }

    public static List<IrBlock> run(List<IrBlock> blocks) {
        if (blocks.isEmpty()) {
            return blocks;
        }
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : blocks) {
            byLabel.put(b.label(), b);
        }

        Map<String, IrPhi> phiDefs = new HashMap<>();
        Map<String, IrInst> instDefs = new HashMap<>();
        Map<String, String> defBlock = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (IrBlock b : blocks) {
            for (IrPhi phi : b.phis()) {
                if (phiDefs.putIfAbsent(phi.dest(), phi) != null) {
                    ambiguous.add(phi.dest());
                }
                defBlock.put(phi.dest(), b.label());
            }
            for (IrInst inst : b.instructions()) {
                String dest = IrPassContext.destOf(inst);
                if (dest != null) {
                    if (instDefs.putIfAbsent(dest, inst) != null || phiDefs.containsKey(dest)) {
                        ambiguous.add(dest);
                    }
                    defBlock.put(dest, b.label());
                }
            }
        }
        for (String name : phiDefs.keySet()) {
            if (instDefs.containsKey(name)) {
                ambiguous.add(name);
            }
        }

        Map<String, List<String>> preds = LoopRotatePass.buildPreds(blocks);
        Map<String, String> ipdom = computePostDominators(blocks, byLabel, preds);
        Map<String, Set<String>> controlDeps = computeControlDependence(blocks, preds, ipdom);

        Set<String> liveVars = new HashSet<>(ambiguous);
        Set<String> liveBlocks = new HashSet<>();
        Set<String> liveTerminators = new HashSet<>();
        Deque<String> varWork = new ArrayDeque<>();
        Deque<String> blockWork = new ArrayDeque<>();

        for (IrBlock b : blocks) {
            if (b.terminator() instanceof Ret r) {
                markBlockLive(b.label(), liveBlocks, blockWork);
                liveTerminators.add(b.label());
                if (r.value() != null) {
                    IrPassContext.enqueueOperand(r.value(), liveVars, varWork);
                }
            } else if (b.terminator() instanceof Unreachable) {
                markBlockLive(b.label(), liveBlocks, blockWork);
                liveTerminators.add(b.label());
            }

            if (!ambiguous.isEmpty()) {
                for (IrPhi phi : b.phis()) {
                    if (ambiguous.contains(phi.dest())) {
                        markBlockLive(b.label(), liveBlocks, blockWork);
                        for (IrIncoming inc : phi.incomings()) {
                            IrPassContext.enqueueOperand(inc.value(), liveVars, varWork);
                        }
                    }
                }
            }

            for (IrInst inst : b.instructions()) {
                if (isRootInst(inst) || (!ambiguous.isEmpty() && ambiguous.contains(IrPassContext.destOf(inst)))) {
                    markBlockLive(b.label(), liveBlocks, blockWork);
                    IrPassContext.enqueueInstOperands(inst, liveVars, varWork);
                }
            }
        }

        // Preserve blocks that cannot reach any exit (potential infinite loops)
        for (IrBlock b : blocks) {
            if (!ipdom.containsKey(b.label()) && !(b.terminator() instanceof Ret) && !(b.terminator() instanceof Unreachable)) {
                markBlockLive(b.label(), liveBlocks, blockWork);
                liveTerminators.add(b.label());
                enqueueTermOperands(b.terminator(), liveVars, varWork);
            }
        }

        while (!varWork.isEmpty() || !blockWork.isEmpty()) {
            while (!varWork.isEmpty()) {
                String name = varWork.removeFirst();
                String db = defBlock.get(name);
                if (db != null) {
                    markBlockLive(db, liveBlocks, blockWork);
                }
                if (ambiguous.contains(name)) {
                    continue;
                }
                IrPhi phi = phiDefs.get(name);
                if (phi != null) {
                    for (IrIncoming inc : phi.incomings()) {
                        IrPassContext.enqueueOperand(inc.value(), liveVars, varWork);
                        markBlockLive(inc.predLabel(), liveBlocks, blockWork);
                        IrBlock pb = byLabel.get(inc.predLabel());
                        if (pb != null && liveTerminators.add(pb.label())) {
                            enqueueTermOperands(pb.terminator(), liveVars, varWork);
                        }
                    }
                    continue;
                }
                IrInst inst = instDefs.get(name);
                if (inst != null) {
                    IrPassContext.enqueueInstOperands(inst, liveVars, varWork);
                }
            }
            while (!blockWork.isEmpty()) {
                String lbl = blockWork.removeFirst();
                Set<String> cdSet = controlDeps.get(lbl);
                if (cdSet == null) {
                    continue;
                }
                for (String ctrlLbl : cdSet) {
                    if (liveTerminators.add(ctrlLbl)) {
                        markBlockLive(ctrlLbl, liveBlocks, blockWork);
                        IrBlock cb = byLabel.get(ctrlLbl);
                        if (cb != null) {
                            enqueueTermOperands(cb.terminator(), liveVars, varWork);
                        }
                    }
                }
            }
        }

        boolean changed = false;
        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            List<IrPhi> livePhis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                if (liveVars.contains(phi.dest())) {
                    livePhis.add(phi);
                } else {
                    changed = true;
                }
            }
            List<IrInst> liveInsts = new ArrayList<>(b.instructions().size());
            for (IrInst inst : b.instructions()) {
                if (!isRootInst(inst)) {
                    String dest = IrPassContext.destOf(inst);
                    if (dest != null && !liveVars.contains(dest)) {
                        changed = true;
                        continue;
                    }
                }
                liveInsts.add(inst);
            }
            IrTerminator term = b.terminator();
            if (!liveTerminators.contains(b.label()) && (term instanceof CondBr || term instanceof Switch)) {
                String target = nearestLivePostDom(b.label(), ipdom, liveBlocks);
                if (target != null) {
                    term = new Br(target);
                    changed = true;
                }
            }
            out.add(new IrBlock(b.label(), livePhis, liveInsts, term));
        }

        return changed ? out : blocks;
    }

    private static boolean isRootInst(IrInst inst) {
        return switch (inst) {
            case Store ignored -> true;
            case Load ld -> ld.isVolatile() || ld.isAtomic();
            case Call c -> !IrPassContext.isPureMathIntrinsic(c.callee());
            case Alloca ignored -> false;
            default -> false;
        };
    }

    private static void markBlockLive(String label, Set<String> liveBlocks, Deque<String> blockWork) {
        if (label != null && liveBlocks.add(label)) {
            blockWork.addLast(label);
        }
    }

    private static void enqueueTermOperands(IrTerminator term, Set<String> liveVars, Deque<String> varWork) {
        switch (term) {
            case Ret r -> {
                if (r.value() != null) {
                    IrPassContext.enqueueOperand(r.value(), liveVars, varWork);
                }
            }
            case CondBr cbr -> IrPassContext.enqueueOperand(cbr.cond(), liveVars, varWork);
            case Switch sw -> IrPassContext.enqueueOperand(sw.value(), liveVars, varWork);
            case Br ignored -> {
            }
            case Unreachable ignored -> {
            }
        }
    }

    private static String nearestLivePostDom(String label, Map<String, String> ipdom, Set<String> liveBlocks) {
        Set<String> seen = new HashSet<>();
        String cur = ipdom.get(label);
        while (cur != null && !cur.equals(VIRTUAL_EXIT) && seen.add(cur)) {
            if (liveBlocks.contains(cur)) {
                return cur;
            }
            cur = ipdom.get(cur);
        }
        return null;
    }

    private static Map<String, String> computePostDominators(List<IrBlock> blocks, Map<String, IrBlock> byLabel,
                                                             Map<String, List<String>> preds) {
        // Compute immediate post-dominators using reverse CFG rooted at VIRTUAL_EXIT
        Map<String, List<String>> revSuccs = new HashMap<>();
        List<String> exitBlocks = new ArrayList<>();
        for (IrBlock b : blocks) {
            if (b.terminator() instanceof Ret || b.terminator() instanceof Unreachable) {
                exitBlocks.add(b.label());
            }
            revSuccs.put(b.label(), preds.getOrDefault(b.label(), List.of()));
        }
        revSuccs.put(VIRTUAL_EXIT, exitBlocks);

        Set<String> reachableFromExit = new HashSet<>();
        Deque<String> work = new ArrayDeque<>();
        reachableFromExit.add(VIRTUAL_EXIT);
        work.addLast(VIRTUAL_EXIT);
        while (!work.isEmpty()) {
            String cur = work.removeFirst();
            for (String s : revSuccs.getOrDefault(cur, List.of())) {
                if (byLabel.containsKey(s) && reachableFromExit.add(s)) {
                    work.addLast(s);
                }
            }
        }

        Map<String, Integer> rpoIndex = new HashMap<>();
        Set<String> seen = new HashSet<>();
        List<String> postOrder = new ArrayList<>();
        Deque<String> stack = new ArrayDeque<>();
        Deque<Integer> pos = new ArrayDeque<>();
        seen.add(VIRTUAL_EXIT);
        stack.addLast(VIRTUAL_EXIT);
        pos.addLast(0);
        while (!stack.isEmpty()) {
            String cur = stack.peekLast();
            List<String> nexts = revSuccs.getOrDefault(cur, List.of());
            int i = pos.removeLast();
            if (i < nexts.size()) {
                pos.addLast(i + 1);
                String s = nexts.get(i);
                if (reachableFromExit.contains(s) && seen.add(s)) {
                    stack.addLast(s);
                    pos.addLast(0);
                }
            } else {
                stack.removeLast();
                postOrder.add(cur);
            }
        }
        for (int i = 0; i < postOrder.size(); i++) {
            rpoIndex.put(postOrder.get(postOrder.size() - 1 - i), i);
        }

        Map<String, List<String>> fwdSuccs = new HashMap<>();
        for (IrBlock b : blocks) {
            if (b.terminator() instanceof Ret || b.terminator() instanceof Unreachable) {
                fwdSuccs.put(b.label(), List.of(VIRTUAL_EXIT));
            } else {
                fwdSuccs.put(b.label(), LoopRotatePass.successors(b.terminator()));
            }
        }

        Map<String, String> ipdom = new HashMap<>();
        ipdom.put(VIRTUAL_EXIT, VIRTUAL_EXIT);
        List<String> nodes = new ArrayList<>();
        for (String r : reachableFromExit) {
            if (!r.equals(VIRTUAL_EXIT) && rpoIndex.containsKey(r)) {
                nodes.add(r);
            }
        }
        nodes.sort(Comparator.comparingInt(a -> rpoIndex.getOrDefault(a, Integer.MAX_VALUE)));

        boolean changed = true;
        while (changed) {
            changed = false;
            for (String n : nodes) {
                String newIdom = null;
                for (String s : fwdSuccs.getOrDefault(n, List.of())) {
                    if (!reachableFromExit.contains(s) || !ipdom.containsKey(s)) {
                        continue;
                    }
                    if (newIdom == null) {
                        newIdom = s;
                    } else {
                        newIdom = IrPassContext.intersectDominators(s, newIdom, ipdom, rpoIndex);
                    }
                }
                if (newIdom != null && !newIdom.equals(ipdom.get(n))) {
                    ipdom.put(n, newIdom);
                    changed = true;
                }
            }
        }
        ipdom.remove(VIRTUAL_EXIT);
        return ipdom;
    }

    private static Map<String, Set<String>> computeControlDependence(List<IrBlock> blocks,
                                                                     Map<String, List<String>> preds,
                                                                     Map<String, String> ipdom) {
        // Reverse dominance frontier: if b has multiple successors, walk from each successor up to ipdom(b)
        Map<String, Set<String>> cd = new HashMap<>();
        for (IrBlock b : blocks) {
            List<String> succs = LoopRotatePass.successors(b.terminator());
            if (succs.size() < 2) {
                continue;
            }
            String bDom = ipdom.get(b.label());
            for (String s : succs) {
                String runner = s;
                Set<String> seen = new HashSet<>();
                while (runner != null && !runner.equals(bDom) && !runner.equals(VIRTUAL_EXIT) && seen.add(runner)) {
                    cd.computeIfAbsent(runner, ignored -> new LinkedHashSet<>()).add(b.label());
                    runner = ipdom.get(runner);
                }
            }
        }
        return cd;
    }
}
