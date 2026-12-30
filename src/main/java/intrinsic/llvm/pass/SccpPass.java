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
 * The sparse conditional constant propagation algorithm comes from
 * llvm/lib/Transforms/Scalar/SCCP.cpp.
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
import intrinsic.llvm.LlvmIr.FloatConst;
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
import intrinsic.llvm.LlvmIr.NullPtr;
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
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class SccpPass {
    private static final int KIND_TOP = 0;
    private static final int KIND_CONST = 1;
    private static final int KIND_OVERDEFINED = 2;

    private record LatticeVal(int kind, IrOperand constant) {
        static final LatticeVal TOP = new LatticeVal(KIND_TOP, null);
        static final LatticeVal OVERDEFINED = new LatticeVal(KIND_OVERDEFINED, null);

        static LatticeVal constant(IrOperand op) {
            return new LatticeVal(KIND_CONST, op);
        }

        boolean isConst() {
            return kind == KIND_CONST;
        }

        boolean isOverdefined() {
            return kind == KIND_OVERDEFINED;
        }
    }

    private SccpPass() {
    }

    public static List<IrBlock> run(List<IrBlock> blocks, List<IrParam> params, Map<String, IrOperand> subst) {
        if (blocks.isEmpty()) {
            return blocks;
        }
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : blocks) {
            byLabel.put(b.label(), b);
        }

        Map<String, LatticeVal> lattice = new HashMap<>();
        for (IrParam p : params) {
            IrOperand bound = subst != null ? subst.get(p.name()) : null;
            if (isConstOperand(bound)) {
                lattice.put(p.name(), LatticeVal.constant(bound));
            } else {
                lattice.put(p.name(), LatticeVal.OVERDEFINED);
            }
        }
        if (subst != null) {
            for (Map.Entry<String, IrOperand> e : subst.entrySet()) {
                IrOperand resolved = IrPassContext.resolve(e.getValue(), subst);
                if (isConstOperand(resolved)) {
                    lattice.put(e.getKey(), LatticeVal.constant(resolved));
                }
            }
        }

        // Map each variable to the blocks that read it so we only revisit affected users
        Map<String, List<String>> varUsers = new HashMap<>();
        for (IrBlock b : blocks) {
            for (IrPhi phi : b.phis()) {
                for (IrIncoming inc : phi.incomings()) {
                    recordUser(inc.value(), b.label(), varUsers, subst);
                }
            }
            for (IrInst inst : b.instructions()) {
                recordInstUsers(inst, b.label(), varUsers, subst);
            }
            recordTermUsers(b.terminator(), b.label(), varUsers, subst);
        }

        Set<String> executableBlocks = new HashSet<>();
        Set<EdgeKey> executableEdges = new HashSet<>();
        Deque<String> blockWork = new ArrayDeque<>();
        Deque<String> ssaWork = new ArrayDeque<>();

        String entryLabel = blocks.get(0).label();
        executableBlocks.add(entryLabel);
        blockWork.addLast(entryLabel);

        while (!blockWork.isEmpty() || !ssaWork.isEmpty()) {
            while (!blockWork.isEmpty()) {
                String lbl = blockWork.removeFirst();
                IrBlock b = byLabel.get(lbl);
                if (b == null) {
                    continue;
                }
                for (IrPhi phi : b.phis()) {
                    visitPhi(b.label(), phi, executableEdges, lattice, subst, ssaWork);
                }
                for (IrInst inst : b.instructions()) {
                    visitInst(inst, lattice, subst, ssaWork);
                }
                visitTerm(b.label(), b.terminator(), lattice, subst, executableEdges, executableBlocks, blockWork);
            }
            if (!ssaWork.isEmpty()) {
                String changedVar = ssaWork.removeFirst();
                List<String> users = varUsers.get(changedVar);
                if (users == null) {
                    continue;
                }
                for (String userLbl : users) {
                    if (!executableBlocks.contains(userLbl)) {
                        continue;
                    }
                    IrBlock ub = byLabel.get(userLbl);
                    if (ub == null) {
                        continue;
                    }
                    for (IrPhi phi : ub.phis()) {
                        visitPhi(ub.label(), phi, executableEdges, lattice, subst, ssaWork);
                    }
                    for (IrInst inst : ub.instructions()) {
                        visitInst(inst, lattice, subst, ssaWork);
                    }
                    visitTerm(ub.label(), ub.terminator(), lattice, subst, executableEdges, executableBlocks, blockWork);
                }
            }
        }

        boolean changed = false;
        Map<String, IrOperand> constDefs = new HashMap<>();
        for (IrBlock b : blocks) {
            if (!executableBlocks.contains(b.label())) {
                continue;
            }
            for (IrPhi phi : b.phis()) {
                LatticeVal lv = lattice.getOrDefault(phi.dest(), LatticeVal.TOP);
                if (lv.isConst()) {
                    constDefs.put(phi.dest(), lv.constant());
                    if (subst != null) {
                        subst.put(phi.dest(), lv.constant());
                    }
                    changed = true;
                }
            }
            for (IrInst inst : b.instructions()) {
                String dest = IrPassContext.destOf(inst);
                if (dest != null && IrPassContext.isPure(inst)) {
                    LatticeVal lv = lattice.getOrDefault(dest, LatticeVal.TOP);
                    if (lv.isConst()) {
                        constDefs.put(dest, lv.constant());
                        if (subst != null) {
                            subst.put(dest, lv.constant());
                        }
                        changed = true;
                    }
                }
            }
        }

        boolean phiCollapsed = false;
        Map<String, IrPhi> phiByDest = new HashMap<>();
        if (subst != null) {
            for (IrBlock b : blocks) {
                if (!executableBlocks.contains(b.label())) {
                    continue;
                }
                for (IrPhi phi : b.phis()) {
                    if (!constDefs.containsKey(phi.dest())) {
                        phiByDest.put(phi.dest(), phi);
                    }
                }
            }
        }
        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            if (!executableBlocks.contains(b.label())) {
                changed = true;
                continue;
            }
            List<IrPhi> newPhis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                if (constDefs.containsKey(phi.dest())) {
                    continue;
                }
                List<IrIncoming> kept = new ArrayList<>(phi.incomings().size());
                for (IrIncoming inc : phi.incomings()) {
                    if (executableEdges.contains(edgeKey(inc.predLabel(), b.label()))) {
                        IrOperand val = replaceOp(inc.value(), constDefs, subst);
                        kept.add(new IrIncoming(val, inc.predLabel()));
                    } else {
                        changed = true;
                    }
                }
                if (kept.size() == 1 && subst != null) {
                    IrOperand only = kept.get(0).value();
                    if (!IrPassContext.isSelfRef(only, phi.dest())
                            && !formsPhiCycle(phi.dest(), only, phiByDest, executableEdges, constDefs, subst, blocks)) {
                        subst.put(phi.dest(), only);
                        phiCollapsed = true;
                        changed = true;
                        continue;
                    }
                }
                newPhis.add(new IrPhi(phi.dest(), phi.type(), kept, phi.fastMathFlags()));
            }

            List<IrInst> newInsts = new ArrayList<>(b.instructions().size());
            for (IrInst inst : b.instructions()) {
                String dest = IrPassContext.destOf(inst);
                if (dest != null && constDefs.containsKey(dest)) {
                    continue;
                }
                newInsts.add(rewriteInst(inst, constDefs, subst));
            }

            IrTerminator newTerm = rewriteTerm(b.terminator(), constDefs, lattice, subst);
            if (!newTerm.equals(b.terminator())) {
                changed = true;
            }
            out.add(new IrBlock(b.label(), newPhis, newInsts, newTerm));
        }

        if (phiCollapsed) {
            // Re-rewrite earlier blocks so collapsed phi references are never left dangling
            List<IrBlock> resolved = new ArrayList<>(out.size());
            for (IrBlock b : out) {
                List<IrPhi> rPhis = new ArrayList<>(b.phis().size());
                for (IrPhi phi : b.phis()) {
                    List<IrIncoming> rInc = new ArrayList<>(phi.incomings().size());
                    for (IrIncoming inc : phi.incomings()) {
                        rInc.add(new IrIncoming(replaceOp(inc.value(), constDefs, subst), inc.predLabel()));
                    }
                    rPhis.add(new IrPhi(phi.dest(), phi.type(), rInc, phi.fastMathFlags()));
                }
                List<IrInst> rInsts = new ArrayList<>(b.instructions().size());
                for (IrInst inst : b.instructions()) {
                    rInsts.add(rewriteInst(inst, constDefs, subst));
                }
                resolved.add(new IrBlock(b.label(), rPhis, rInsts, rewriteTerm(b.terminator(), constDefs, lattice, subst)));
            }
            out = resolved;
        }

        return changed ? out : blocks;
    }

    private static void visitPhi(String blockLabel, IrPhi phi, Set<EdgeKey> executableEdges,
                                 Map<String, LatticeVal> lattice, Map<String, IrOperand> subst,
                                 Deque<String> ssaWork) {
        LatticeVal merged = LatticeVal.TOP;
        for (IrIncoming inc : phi.incomings()) {
            if (!executableEdges.contains(edgeKey(inc.predLabel(), blockLabel))) {
                continue;
            }
            LatticeVal incVal = evalOperand(inc.value(), lattice, subst);
            merged = meet(merged, incVal);
            if (merged.isOverdefined()) {
                break;
            }
        }
        updateLattice(phi.dest(), merged, lattice, ssaWork);
    }

    private static void visitInst(IrInst inst, Map<String, LatticeVal> lattice,
                                  Map<String, IrOperand> subst, Deque<String> ssaWork) {
        String dest = IrPassContext.destOf(inst);
        if (dest == null) {
            return;
        }
        LatticeVal next = switch (inst) {
            case BinOp b -> evalBinOp(b, lattice, subst);
            case FNeg fn -> evalFNeg(fn, lattice, subst);
            case ICmp cmp -> evalICmp(cmp, lattice, subst);
            case FCmp cmp -> evalFCmp(cmp, lattice, subst);
            case Cast c -> evalCast(c, lattice, subst);
            case Select s -> evalSelect(s, lattice, subst);
            case Freeze f -> evalOperand(f.value(), lattice, subst);
            case Load ignored -> LatticeVal.OVERDEFINED;
            case Call ignored -> LatticeVal.OVERDEFINED;
            case Gep ignored -> LatticeVal.OVERDEFINED;
            case Alloca ignored -> LatticeVal.OVERDEFINED;
            case Store ignored -> LatticeVal.OVERDEFINED;
        };
        updateLattice(dest, next, lattice, ssaWork);
    }

    private static void visitTerm(String fromLabel, IrTerminator term,
                                  Map<String, LatticeVal> lattice, Map<String, IrOperand> subst,
                                  Set<EdgeKey> executableEdges, Set<String> executableBlocks,
                                  Deque<String> blockWork) {
        switch (term) {
            case Br br -> markEdge(fromLabel, br.target(), executableEdges, executableBlocks, blockWork);
            case CondBr cbr -> {
                LatticeVal cv = evalOperand(cbr.cond(), lattice, subst);
                if (cv.isConst() && cv.constant() instanceof IntConst ic) {
                    String target = (ic.value() & 1L) != 0L ? cbr.trueTarget() : cbr.falseTarget();
                    markEdge(fromLabel, target, executableEdges, executableBlocks, blockWork);
                } else if (cv.isOverdefined()) {
                    markEdge(fromLabel, cbr.trueTarget(), executableEdges, executableBlocks, blockWork);
                    markEdge(fromLabel, cbr.falseTarget(), executableEdges, executableBlocks, blockWork);
                }
            }
            case Switch sw -> {
                LatticeVal sv = evalOperand(sw.value(), lattice, subst);
                if (sv.isConst() && sv.constant() instanceof IntConst ic) {
                    long val = FoldAndPropagatePass.normalizeIntResult(sw.type(), ic.value());
                    String target = sw.defaultTarget();
                    for (SwitchCase c : sw.cases()) {
                        if (FoldAndPropagatePass.normalizeIntResult(sw.type(), c.value()) == val) {
                            target = c.target();
                            break;
                        }
                    }
                    markEdge(fromLabel, target, executableEdges, executableBlocks, blockWork);
                } else if (sv.isOverdefined()) {
                    markEdge(fromLabel, sw.defaultTarget(), executableEdges, executableBlocks, blockWork);
                    for (SwitchCase c : sw.cases()) {
                        markEdge(fromLabel, c.target(), executableEdges, executableBlocks, blockWork);
                    }
                }
            }
            case Ret ignored -> {
            }
            case Unreachable ignored -> {
            }
        }
    }

    private static void markEdge(String from, String to, Set<EdgeKey> executableEdges,
                                 Set<String> executableBlocks, Deque<String> blockWork) {
        EdgeKey key = edgeKey(from, to);
        boolean newEdge = executableEdges.add(key);
        boolean newBlock = executableBlocks.add(to);
        if (newEdge || newBlock) {
            blockWork.addLast(to);
        }
    }

    private static LatticeVal evalBinOp(BinOp b, Map<String, LatticeVal> lattice, Map<String, IrOperand> subst) {
        LatticeVal lv = evalOperand(b.lhs(), lattice, subst);
        LatticeVal rv = evalOperand(b.rhs(), lattice, subst);
        if (lv.isConst() && rv.isConst()) {
            IrOperand folded = FoldAndPropagatePass.tryFoldBinOp(b.op(), b.type(), lv.constant(), rv.constant(), b.flags());
            if (isConstOperand(folded)) {
                return LatticeVal.constant(folded);
            }
            return LatticeVal.OVERDEFINED;
        }
        // Short-circuit algebraic absorbing elements when one operand is constant
        if (lv.isConst() && rv.isOverdefined()) {
            IrOperand abs = tryAbsorbing(b.op(), b.type(), lv.constant(), b.rhs(), b.flags());
            if (isConstOperand(abs)) {
                return LatticeVal.constant(abs);
            }
        } else if (rv.isConst() && lv.isOverdefined()) {
            IrOperand abs = tryAbsorbing(b.op(), b.type(), b.lhs(), rv.constant(), b.flags());
            if (isConstOperand(abs)) {
                return LatticeVal.constant(abs);
            }
        }
        if (lv.isOverdefined() || rv.isOverdefined()) {
            return LatticeVal.OVERDEFINED;
        }
        return LatticeVal.TOP;
    }

    private static IrOperand tryAbsorbing(String op, IrType type, IrOperand lhs, IrOperand rhs, int flags) {
        if (lhs instanceof IntConst ic && type.narrowUnsigned(ic.value()) == 0L && ("mul".equals(op) || "and".equals(op))) {
            return new IntConst(0L, type);
        }
        if (rhs instanceof IntConst ic && type.narrowUnsigned(ic.value()) == 0L && ("mul".equals(op) || "and".equals(op))) {
            return new IntConst(0L, type);
        }
        if (lhs instanceof IntConst ic && "or".equals(op) && type.narrowUnsigned(ic.value()) == type.unsignedMask()) {
            return new IntConst(FoldAndPropagatePass.normalizeIntResult(type, type.unsignedMask()), type);
        }
        if (rhs instanceof IntConst ic && "or".equals(op) && type.narrowUnsigned(ic.value()) == type.unsignedMask()) {
            return new IntConst(FoldAndPropagatePass.normalizeIntResult(type, type.unsignedMask()), type);
        }
        return null;
    }

    private static LatticeVal evalFNeg(FNeg fn, Map<String, LatticeVal> lattice, Map<String, IrOperand> subst) {
        LatticeVal ov = evalOperand(fn.operand(), lattice, subst);
        if (ov.isConst() && ov.constant() instanceof FloatConst fc) {
            double neg = fn.type() == IrType.F32 ? -(float) fc.value() : -fc.value();
            return LatticeVal.constant(new FloatConst(neg, fn.type()));
        }
        return ov.isOverdefined() ? LatticeVal.OVERDEFINED : LatticeVal.TOP;
    }

    private static LatticeVal evalICmp(ICmp cmp, Map<String, LatticeVal> lattice, Map<String, IrOperand> subst) {
        LatticeVal lv = evalOperand(cmp.lhs(), lattice, subst);
        LatticeVal rv = evalOperand(cmp.rhs(), lattice, subst);
        if (lv.isConst() && rv.isConst()
                && lv.constant() instanceof IntConst lc
                && rv.constant() instanceof IntConst rc) {
            boolean res = FoldAndPropagatePass.evalICmp(cmp.pred(), cmp.type(), lc.value(), rc.value());
            return LatticeVal.constant(new IntConst(res ? 1L : 0L, IrType.I1));
        }
        return (lv.isOverdefined() || rv.isOverdefined()) ? LatticeVal.OVERDEFINED : LatticeVal.TOP;
    }

    private static LatticeVal evalFCmp(FCmp cmp, Map<String, LatticeVal> lattice, Map<String, IrOperand> subst) {
        LatticeVal lv = evalOperand(cmp.lhs(), lattice, subst);
        LatticeVal rv = evalOperand(cmp.rhs(), lattice, subst);
        if (lv.isConst() && rv.isConst()
                && lv.constant() instanceof FloatConst lc
                && rv.constant() instanceof FloatConst rc) {
            boolean res = FoldAndPropagatePass.evalFCmp(cmp.pred(), cmp.type(), lc.value(), rc.value());
            return LatticeVal.constant(new IntConst(res ? 1L : 0L, IrType.I1));
        }
        return (lv.isOverdefined() || rv.isOverdefined()) ? LatticeVal.OVERDEFINED : LatticeVal.TOP;
    }

    private static LatticeVal evalCast(Cast c, Map<String, LatticeVal> lattice, Map<String, IrOperand> subst) {
        LatticeVal vv = evalOperand(c.value(), lattice, subst);
        if (vv.isConst()) {
            IrOperand v = vv.constant();
            if (FoldAndPropagatePass.isIdentityCast(c.op()) && c.srcType() == c.dstType()) {
                return vv;
            }
            if (v instanceof IntConst ic) {
                IrOperand folded = FoldAndPropagatePass.tryFoldIntCast(c.op(), c.srcType(), ic.value(), c.dstType());
                if (isConstOperand(folded)) {
                    return LatticeVal.constant(folded);
                }
            } else if (v instanceof FloatConst fc) {
                if ("fpext".equals(c.op()) && c.dstType() == IrType.F64) {
                    return LatticeVal.constant(new FloatConst(fc.value(), IrType.F64));
                }
                if ("fptrunc".equals(c.op()) && c.dstType() == IrType.F32) {
                    return LatticeVal.constant(new FloatConst((float) fc.value(), IrType.F32));
                }
            }
            return LatticeVal.OVERDEFINED;
        }
        return vv.isOverdefined() ? LatticeVal.OVERDEFINED : LatticeVal.TOP;
    }

    private static LatticeVal evalSelect(Select s, Map<String, LatticeVal> lattice, Map<String, IrOperand> subst) {
        LatticeVal cv = evalOperand(s.cond(), lattice, subst);
        if (cv.isConst() && cv.constant() instanceof IntConst ic) {
            return (ic.value() & 1L) != 0L
                    ? evalOperand(s.trueVal(), lattice, subst)
                    : evalOperand(s.falseVal(), lattice, subst);
        }
        LatticeVal tv = evalOperand(s.trueVal(), lattice, subst);
        LatticeVal fv = evalOperand(s.falseVal(), lattice, subst);
        return meet(meet(cv.isOverdefined() ? LatticeVal.TOP : cv, tv), fv);
    }

    private static LatticeVal evalOperand(IrOperand op, Map<String, LatticeVal> lattice, Map<String, IrOperand> subst) {
        IrOperand resolved = subst != null ? IrPassContext.resolve(op, subst) : op;
        if (isConstOperand(resolved)) {
            return LatticeVal.constant(resolved);
        }
        if (resolved instanceof Var v) {
            return lattice.getOrDefault(v.name(), LatticeVal.TOP);
        }
        return LatticeVal.OVERDEFINED;
    }

    private static LatticeVal meet(LatticeVal a, LatticeVal b) {
        if (a.kind() == KIND_TOP) {
            return b;
        }
        if (b.kind() == KIND_TOP) {
            return a;
        }
        if (a.isOverdefined() || b.isOverdefined()) {
            return LatticeVal.OVERDEFINED;
        }
        return a.constant().equals(b.constant()) ? a : LatticeVal.OVERDEFINED;
    }

    private static void updateLattice(String name, LatticeVal next, Map<String, LatticeVal> lattice,
                                      Deque<String> ssaWork) {
        LatticeVal cur = lattice.getOrDefault(name, LatticeVal.TOP);
        if (cur.isOverdefined()) {
            return;
        }
        LatticeVal merged = meet(cur, next);
        if (!merged.equals(cur)) {
            lattice.put(name, merged);
            ssaWork.addLast(name);
        }
    }

    private static boolean isConstOperand(IrOperand op) {
        return op instanceof IntConst || op instanceof FloatConst || op instanceof NullPtr;
    }

    private record EdgeKey(String from, String to) {}

    private static EdgeKey edgeKey(String from, String to) {
        return new EdgeKey(from, to);
    }

    private static void recordUser(IrOperand op, String blockLabel, Map<String, List<String>> varUsers,
                                   Map<String, IrOperand> subst) {
        IrOperand resolved = subst != null ? IrPassContext.resolve(op, subst) : op;
        if (resolved instanceof Var v) {
            List<String> list = varUsers.computeIfAbsent(v.name(), ignored -> new ArrayList<>(2));
            if (!list.contains(blockLabel)) {
                list.add(blockLabel);
            }
        }
    }

    private static void recordInstUsers(IrInst inst, String blockLabel, Map<String, List<String>> varUsers,
                                        Map<String, IrOperand> subst) {
        switch (inst) {
            case BinOp b -> {
                recordUser(b.lhs(), blockLabel, varUsers, subst);
                recordUser(b.rhs(), blockLabel, varUsers, subst);
            }
            case FNeg fn -> recordUser(fn.operand(), blockLabel, varUsers, subst);
            case ICmp c -> {
                recordUser(c.lhs(), blockLabel, varUsers, subst);
                recordUser(c.rhs(), blockLabel, varUsers, subst);
            }
            case FCmp c -> {
                recordUser(c.lhs(), blockLabel, varUsers, subst);
                recordUser(c.rhs(), blockLabel, varUsers, subst);
            }
            case Cast c -> recordUser(c.value(), blockLabel, varUsers, subst);
            case Select s -> {
                recordUser(s.cond(), blockLabel, varUsers, subst);
                recordUser(s.trueVal(), blockLabel, varUsers, subst);
                recordUser(s.falseVal(), blockLabel, varUsers, subst);
            }
            case Gep g -> {
                recordUser(g.base(), blockLabel, varUsers, subst);
                recordUser(g.index(), blockLabel, varUsers, subst);
            }
            case Load l -> recordUser(l.addr(), blockLabel, varUsers, subst);
            case Store s -> {
                recordUser(s.value(), blockLabel, varUsers, subst);
                recordUser(s.addr(), blockLabel, varUsers, subst);
            }
            case Call c -> {
                for (IrOperand a : c.args()) {
                    recordUser(a, blockLabel, varUsers, subst);
                }
            }
            case Freeze f -> recordUser(f.value(), blockLabel, varUsers, subst);
            case Alloca ignored -> {
            }
        }
    }

    private static void recordTermUsers(IrTerminator term, String blockLabel, Map<String, List<String>> varUsers,
                                        Map<String, IrOperand> subst) {
        switch (term) {
            case Ret r -> {
                if (r.value() != null) {
                    recordUser(r.value(), blockLabel, varUsers, subst);
                }
            }
            case CondBr c -> recordUser(c.cond(), blockLabel, varUsers, subst);
            case Switch sw -> recordUser(sw.value(), blockLabel, varUsers, subst);
            case Br ignored -> {
            }
            case Unreachable ignored -> {
            }
        }
    }

    private static IrOperand replaceOp(IrOperand op, Map<String, IrOperand> constDefs, Map<String, IrOperand> subst) {
        if (op instanceof Var v) {
            IrOperand c = constDefs.get(v.name());
            if (c != null) {
                return c;
            }
        }
        return subst != null ? IrPassContext.resolve(op, subst) : op;
    }

    private static IrInst rewriteInst(IrInst inst, Map<String, IrOperand> constDefs, Map<String, IrOperand> subst) {
        return switch (inst) {
            case BinOp b -> new BinOp(b.dest(), b.op(), b.type(),
                    replaceOp(b.lhs(), constDefs, subst), replaceOp(b.rhs(), constDefs, subst), b.flags());
            case FNeg fn -> new FNeg(fn.dest(), fn.type(), replaceOp(fn.operand(), constDefs, subst), fn.fastMathFlags());
            case ICmp c -> new ICmp(c.dest(), c.pred(), c.type(),
                    replaceOp(c.lhs(), constDefs, subst), replaceOp(c.rhs(), constDefs, subst), c.flags());
            case FCmp c -> new FCmp(c.dest(), c.pred(), c.type(),
                    replaceOp(c.lhs(), constDefs, subst), replaceOp(c.rhs(), constDefs, subst), c.fastMathFlags());
            case Cast c -> new Cast(c.dest(), c.op(), c.srcType(),
                    replaceOp(c.value(), constDefs, subst), c.dstType(), c.flags());
            case Select s -> new Select(s.dest(), s.type(),
                    replaceOp(s.cond(), constDefs, subst),
                    replaceOp(s.trueVal(), constDefs, subst),
                    replaceOp(s.falseVal(), constDefs, subst), s.fastMathFlags());
            case Gep g -> new Gep(g.dest(), g.strideBytes(),
                    replaceOp(g.base(), constDefs, subst), replaceOp(g.index(), constDefs, subst), g.flags());
            case Load l -> new Load(l.dest(), l.type(),
                    replaceOp(l.addr(), constDefs, subst), l.isVolatile(), l.ordering(), l.align());
            case Store s -> new Store(s.type(),
                    replaceOp(s.value(), constDefs, subst), replaceOp(s.addr(), constDefs, subst),
                    s.isVolatile(), s.ordering(), s.align());
            case Call c -> {
                List<IrOperand> args = new ArrayList<>(c.args().size());
                for (IrOperand a : c.args()) {
                    args.add(replaceOp(a, constDefs, subst));
                }
                yield new Call(c.dest(), c.retType(), c.callee(), args, c.fastMathFlags(), c.tailKind());
            }
            case Freeze f -> new Freeze(f.dest(), f.type(), replaceOp(f.value(), constDefs, subst));
            case Alloca a -> a;
        };
    }

    private static boolean formsPhiCycle(String startDest, IrOperand replacement,
                                         Map<String, IrPhi> phiByDest, Set<EdgeKey> executableEdges,
                                         Map<String, IrOperand> constDefs, Map<String, IrOperand> subst,
                                         List<IrBlock> blocks) {
        Map<String, String> phiBlock = new HashMap<>();
        for (IrBlock b : blocks) {
            for (IrPhi p : b.phis()) {
                phiBlock.put(p.dest(), b.label());
            }
        }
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
            String blockLabel = phiBlock.get(v.name());
            IrOperand single = null;
            int count = 0;
            for (IrIncoming inc : targetPhi.incomings()) {
                if (blockLabel != null && executableEdges.contains(edgeKey(inc.predLabel(), blockLabel))) {
                    single = replaceOp(inc.value(), constDefs, subst);
                    count++;
                    if (count > 1) {
                        return false;
                    }
                }
            }
            if (count != 1) {
                return false;
            }
            cur = single;
        }
        return false;
    }

    private static IrTerminator rewriteTerm(IrTerminator term, Map<String, IrOperand> constDefs,
                                            Map<String, LatticeVal> lattice, Map<String, IrOperand> subst) {
        return switch (term) {
            case Ret r -> r.value() == null ? r : new Ret(r.type(), replaceOp(r.value(), constDefs, subst));
            case CondBr cbr -> {
                if (cbr.trueTarget().equals(cbr.falseTarget())) {
                    yield new Br(cbr.trueTarget());
                }
                LatticeVal cv = evalOperand(cbr.cond(), lattice, subst);
                if (cv.isConst() && cv.constant() instanceof IntConst ic) {
                    yield new Br((ic.value() & 1L) != 0L ? cbr.trueTarget() : cbr.falseTarget());
                }
                yield new CondBr(replaceOp(cbr.cond(), constDefs, subst), cbr.trueTarget(), cbr.falseTarget());
            }
            case Switch sw -> {
                LatticeVal sv = evalOperand(sw.value(), lattice, subst);
                if (sv.isConst() && sv.constant() instanceof IntConst ic) {
                    long val = FoldAndPropagatePass.normalizeIntResult(sw.type(), ic.value());
                    String target = sw.defaultTarget();
                    for (SwitchCase c : sw.cases()) {
                        if (FoldAndPropagatePass.normalizeIntResult(sw.type(), c.value()) == val) {
                            target = c.target();
                            break;
                        }
                    }
                    yield new Br(target);
                }
                yield new Switch(sw.type(), replaceOp(sw.value(), constDefs, subst), sw.defaultTarget(), sw.cases());
            }
            case Br br -> br;
            case Unreachable u -> u;
        };
    }
}
