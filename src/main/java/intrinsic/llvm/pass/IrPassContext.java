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
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrTerminator;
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
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public record IrPassContext(Map<String, IrOperand> subst, List<IrParam> params) {

    public static IrOperand resolve(IrOperand op, Map<String, IrOperand> subst) {
        IrOperand cur = op;
        Set<String> seen = null;
        int steps = 0;
        while (cur instanceof Var v) {
            IrOperand mapped = subst.get(v.name());
            if (mapped == null || mapped.equals(cur)) break;
            if (++steps > 16) {
                if (seen == null) {
                    seen = new HashSet<>();
                    IrOperand trace = op;
                    while (trace instanceof Var tv && !tv.name().equals(v.name())) {
                        seen.add(tv.name());
                        trace = subst.get(tv.name());
                    }
                }
                if (!seen.add(v.name())) break;
            }
            cur = mapped;
        }
        return cur;
    }

    public static boolean isSelfRef(IrOperand op, String dest) {
        return op instanceof Var v && v.name().equals(dest);
    }

    public static String destOf(IrInst inst) {
        return switch (inst) {
            case BinOp b -> b.dest();
            case FNeg f -> f.dest();
            case ICmp c -> c.dest();
            case FCmp c -> c.dest();
            case Cast c -> c.dest();
            case Select s -> s.dest();
            case Gep g -> g.dest();
            case Load l -> l.dest();
            case Call c -> c.dest();
            case Freeze f -> f.dest();
            case Alloca a -> a.dest();
            case Store ignored -> null;
        };
    }

    public static Set<String> reachableLabels(List<IrBlock> blocks) {
        Set<String> reachable = new HashSet<>();
        if (blocks.isEmpty()) return reachable;
        Map<String, IrBlock> byLabel = new HashMap<>();
        for (IrBlock b : blocks) byLabel.put(b.label(), b);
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
                case Ret ignored -> {
                }
                case Unreachable ignored -> {
                }
            }
        }
        return reachable;
    }

    public static Map<String, String> computeIdoms(String entry, Set<String> reachable,
                                                   Map<String, List<String>> preds,
                                                   Map<String, IrBlock> byLabel) {
        Map<String, Integer> rpoIndex = IrPassContext.computeRpoIndex(entry, reachable, byLabel);
        Map<String, String> idom = new HashMap<>();
        idom.put(entry, entry);

        List<String> nodes = new ArrayList<>();
        for (String r : reachable) {
            if (!r.equals(entry) && rpoIndex.containsKey(r)) nodes.add(r);
        }
        nodes.sort(Comparator.comparingInt(a -> rpoIndex.getOrDefault(a, Integer.MAX_VALUE)));

        boolean changed = true;
        while (changed) {
            changed = false;
            for (String n : nodes) {
                String newIdom = null;
                for (String p : preds.getOrDefault(n, List.of())) {
                    if (!reachable.contains(p) || !idom.containsKey(p)) continue;
                    if (newIdom == null) {
                        newIdom = p;
                    } else {
                        newIdom = IrPassContext.intersectDominators(p, newIdom, idom, rpoIndex);
                    }
                }
                if (newIdom == null) continue;
                if (!newIdom.equals(idom.get(n))) {
                    idom.put(n, newIdom);
                    changed = true;
                }
            }
        }
        idom.remove(entry);
        return idom;
    }

    public static Map<String, Integer> computeRpoIndex(String entry, Set<String> reachable,
                                                       Map<String, IrBlock> byLabel) {
        Map<String, Integer> rpoIndex = new HashMap<>();
        Set<String> seen = new HashSet<>();
        List<String> postOrder = new ArrayList<>();
        Deque<String> stack = new ArrayDeque<>();
        Deque<Integer> pos = new ArrayDeque<>();
        seen.add(entry);
        stack.addLast(entry);
        pos.addLast(0);
        while (!stack.isEmpty()) {
            String cur = stack.peekLast();
            List<String> succs = IrPassContext.reachableSuccessors(cur, reachable, byLabel);
            int i = pos.removeLast();
            if (i < succs.size()) {
                pos.addLast(i + 1);
                String s = succs.get(i);
                if (seen.add(s)) {
                    stack.addLast(s);
                    pos.addLast(0);
                }
            } else {
                stack.removeLast();
                postOrder.add(cur);
            }
        }
        for (int i = 0; i < postOrder.size(); i++) {
            String label = postOrder.get(postOrder.size() - 1 - i);
            rpoIndex.put(label, i);
        }
        return rpoIndex;
    }

    public static List<String> reachableSuccessors(String label, Set<String> reachable,
                                                   Map<String, IrBlock> byLabel) {
        IrBlock b = byLabel.get(label);
        if (b == null) return List.of();
        List<String> out = new ArrayList<>(2);
        switch (b.terminator()) {
            case Br br -> {
                if (reachable.contains(br.target())) out.add(br.target());
            }
            case CondBr cbr -> {
                if (reachable.contains(cbr.trueTarget())) out.add(cbr.trueTarget());
                if (reachable.contains(cbr.falseTarget()) && !cbr.falseTarget().equals(cbr.trueTarget()))
                    out.add(cbr.falseTarget());
            }
            case Switch sw -> {
                if (reachable.contains(sw.defaultTarget())) out.add(sw.defaultTarget());
                for (SwitchCase c : sw.cases()) {
                    if (reachable.contains(c.target()) && !out.contains(c.target())) out.add(c.target());
                }
            }
            case Ret ignored -> {
            }
            case Unreachable ignored -> {
            }
        }
        return out;
    }

    public static String intersectDominators(String b1, String b2, Map<String, String> idom,
                                             Map<String, Integer> rpoIndex) {
        String f1 = b1;
        String f2 = b2;
        while (f1 != null && f2 != null && !f1.equals(f2)) {
            while (f1 != null && rpoIndex.getOrDefault(f1, Integer.MAX_VALUE) > rpoIndex.getOrDefault(f2, Integer.MAX_VALUE)) {
                f1 = idom.get(f1);
            }
            while (f2 != null && rpoIndex.getOrDefault(f2, Integer.MAX_VALUE) > rpoIndex.getOrDefault(f1, Integer.MAX_VALUE)) {
                f2 = idom.get(f2);
            }
        }
        return f1 != null ? f1 : f2;
    }

    public static void countUse(IrOperand op, Map<String, Integer> uses) {
        if (op instanceof Var v) uses.merge(v.name(), 1, Integer::sum);
    }

    public static void countInstUses(IrInst inst, Map<String, Integer> uses) {
        switch (inst) {
            case BinOp b -> {
                IrPassContext.countUse(b.lhs(), uses);
                IrPassContext.countUse(b.rhs(), uses);
            }
            case FNeg f -> IrPassContext.countUse(f.operand(), uses);
            case ICmp c -> {
                IrPassContext.countUse(c.lhs(), uses);
                IrPassContext.countUse(c.rhs(), uses);
            }
            case FCmp c -> {
                IrPassContext.countUse(c.lhs(), uses);
                IrPassContext.countUse(c.rhs(), uses);
            }
            case Cast c -> IrPassContext.countUse(c.value(), uses);
            case Select s -> {
                IrPassContext.countUse(s.cond(), uses);
                IrPassContext.countUse(s.trueVal(), uses);
                IrPassContext.countUse(s.falseVal(), uses);
            }
            case Gep g -> {
                IrPassContext.countUse(g.base(), uses);
                IrPassContext.countUse(g.index(), uses);
            }
            case Load l -> IrPassContext.countUse(l.addr(), uses);
            case Store s -> {
                IrPassContext.countUse(s.value(), uses);
                IrPassContext.countUse(s.addr(), uses);
            }
            case Call c -> {
                for (IrOperand a : c.args()) IrPassContext.countUse(a, uses);
            }
            case Freeze f -> IrPassContext.countUse(f.value(), uses);
            case Alloca ignored -> {
            }
        }
    }


    public static Map<String, Integer> countUsesInBlocks(List<IrBlock> blocks, Set<String> reachable) {
        Map<String, Integer> uses = new HashMap<>();
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) continue;
            for (IrPhi phi : b.phis()) {
                for (IrIncoming in : phi.incomings()) countUse(in.value(), uses);
            }
            for (IrInst inst : b.instructions()) countInstUses(inst, uses);
            countTermUses(b.terminator(), uses);
        }
        return uses;
    }

    public static void countTermUses(IrTerminator term, Map<String, Integer> uses) {
        switch (term) {
            case Ret r -> {
                if (r.value() != null) IrPassContext.countUse(r.value(), uses);
            }
            case CondBr c -> IrPassContext.countUse(c.cond(), uses);
            case Switch sw -> IrPassContext.countUse(sw.value(), uses);
            case Br ignored -> {
            }
            case Unreachable ignored -> {
            }
        }
    }

    public static Set<String> collectNames(List<IrBlock> blocks) {
        Set<String> names = new HashSet<>();
        for (IrBlock b : blocks) {
            names.add(b.label());
            for (IrPhi p : b.phis()) names.add(p.dest());
            for (IrInst inst : b.instructions()) {
                String d = IrPassContext.destOf(inst);
                if (d != null) names.add(d);
            }
        }
        return names;
    }

    public static String freshName(Set<String> names, String base) {
        String cand = base;
        int n = 0;
        while (names.contains(cand)) {
            n++;
            cand = base + "." + n;
        }
        names.add(cand);
        return cand;
    }

    public static boolean isPure(IrInst inst) {
        return switch (inst) {
            case Load ld -> !ld.isVolatile() && !ld.isAtomic();
            case Store ignored -> false;
            case Alloca ignored -> false;
            case Call c -> IrPassContext.isPureMathIntrinsic(c.callee());
            case Freeze ignored -> true;
            default -> true;
        };
    }

    public static boolean isHintIntrinsic(String callee) {
        if (callee == null) return false;
        String n = callee.startsWith("@") ? callee.substring(1) : callee;
        return n.equals("llvm.assume")
                || n.equals("llvm.experimental.noalias.scope.decl")
                || n.startsWith("llvm.lifetime.start.")
                || n.startsWith("llvm.lifetime.end.")
                || n.startsWith("llvm.dbg.");
    }

    public static boolean isPureMathIntrinsic(String callee) {
        if (callee == null) return false;
        String n = callee.startsWith("@") ? callee.substring(1) : callee;
        return n.startsWith("llvm.ctpop.")
                || n.startsWith("llvm.ctlz.")
                || n.startsWith("llvm.cttz.")
                || n.startsWith("llvm.abs.")
                || n.startsWith("llvm.smax.")
                || n.startsWith("llvm.smin.")
                || n.startsWith("llvm.umax.")
                || n.startsWith("llvm.umin.")
                || n.startsWith("llvm.fshl.")
                || n.startsWith("llvm.fshr.")
                || n.startsWith("llvm.bswap.")
                || n.startsWith("llvm.bitreverse.")
                || n.startsWith("llvm.smulh.")
                || n.startsWith("llvm.umulh.")
                || n.startsWith("llvm.fma.")
                || n.startsWith("llvm.fmuladd.")
                || n.startsWith("llvm.sqrt.")
                || n.startsWith("llvm.fabs.")
                || n.startsWith("llvm.minnum.")
                || n.startsWith("llvm.maxnum.")
                || n.startsWith("llvm.minimum.")
                || n.startsWith("llvm.maximum.")
                || n.startsWith("llvm.fminimumnum.")
                || n.startsWith("llvm.fmaximumnum.")
                || n.startsWith("llvm.floor.")
                || n.startsWith("llvm.ceil.")
                || n.startsWith("llvm.trunc.")
                || n.startsWith("llvm.round.")
                || n.startsWith("llvm.rint.")
                || n.startsWith("llvm.nearbyint.")
                || n.startsWith("llvm.copysign.")
                || n.startsWith("llvm.sin.")
                || n.startsWith("llvm.cos.")
                || n.startsWith("llvm.exp.")
                || n.startsWith("llvm.exp2.")
                || n.startsWith("llvm.log.")
                || n.startsWith("llvm.log2.")
                || n.startsWith("llvm.pow.");
    }

    public static String pureDest(IrInst inst) {
        return switch (inst) {
            case BinOp b -> b.dest();
            case FNeg fn -> fn.dest();
            case ICmp c -> c.dest();
            case FCmp c -> c.dest();
            case Cast c -> c.dest();
            case Select s -> s.dest();
            case Gep g -> g.dest();
            case Load ld -> (!ld.isVolatile() && !ld.isAtomic()) ? ld.dest() : null;
            case Call c -> IrPassContext.isPureMathIntrinsic(c.callee()) ? c.dest() : null;
            case Freeze f -> f.dest();
            case Alloca ignored -> null;
            default -> null;
        };
    }

    public static void enqueueOperand(IrOperand op, Set<String> live, Deque<String> work) {
        if (op instanceof Var v && live.add(v.name())) {
            work.add(v.name());
        }
    }

    public static void enqueueInstOperands(IrInst inst, Set<String> live, Deque<String> work) {
        switch (inst) {
            case BinOp b -> {
                IrPassContext.enqueueOperand(b.lhs(), live, work);
                IrPassContext.enqueueOperand(b.rhs(), live, work);
            }
            case FNeg fn -> IrPassContext.enqueueOperand(fn.operand(), live, work);
            case ICmp c -> {
                IrPassContext.enqueueOperand(c.lhs(), live, work);
                IrPassContext.enqueueOperand(c.rhs(), live, work);
            }
            case FCmp c -> {
                IrPassContext.enqueueOperand(c.lhs(), live, work);
                IrPassContext.enqueueOperand(c.rhs(), live, work);
            }
            case Cast c -> IrPassContext.enqueueOperand(c.value(), live, work);
            case Select s -> {
                IrPassContext.enqueueOperand(s.cond(), live, work);
                IrPassContext.enqueueOperand(s.trueVal(), live, work);
                IrPassContext.enqueueOperand(s.falseVal(), live, work);
            }
            case Gep g -> {
                IrPassContext.enqueueOperand(g.base(), live, work);
                IrPassContext.enqueueOperand(g.index(), live, work);
            }
            case Load ld -> IrPassContext.enqueueOperand(ld.addr(), live, work);
            case Store st -> {
                IrPassContext.enqueueOperand(st.value(), live, work);
                IrPassContext.enqueueOperand(st.addr(), live, work);
            }
            case Call c -> {
                for (IrOperand a : c.args()) {
                    IrPassContext.enqueueOperand(a, live, work);
                }
            }
            case Freeze f -> IrPassContext.enqueueOperand(f.value(), live, work);
            case Alloca ignored -> {
            }
        }
    }
}
