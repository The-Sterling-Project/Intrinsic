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
 * The induction variable canonicalization and index widening logic comes
 * from llvm/lib/Transforms/Scalar/IndVarSimplify.cpp.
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
import intrinsic.llvm.LlvmIr.FastMath;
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
import intrinsic.llvm.LlvmIr.OpFlags;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.SwitchCase;
import intrinsic.llvm.LlvmIr.Unreachable;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.pass.BasicAA.AliasResult;
import intrinsic.llvm.pass.LoopRotatePass.NaturalLoop;
import intrinsic.llvm.pass.LoopRotatePass.PreheaderResult;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class IndVarSimplifyPass {
    private IndVarSimplifyPass() {
    }

    public static List<IrBlock> simplify(List<IrBlock> blocks, List<IrParam> params, Map<String, IrOperand> subst) {
        if (blocks.size() < 2) {
            return blocks;
        }
        List<IrBlock> current = blocks;
        List<NaturalLoop> loops = LoopRotatePass.findNaturalLoops(current);
        for (int li = 0; li < loops.size(); li++) {
            List<NaturalLoop> fresh = LoopRotatePass.findNaturalLoops(current);
            if (li >= fresh.size()) {
                break;
            }
            NaturalLoop loop = fresh.get(li);
            if (loop.exits().size() != 1) {
                continue;
            }
            List<IrBlock> next = tryNormalizeCountdown(current, loop, params, subst);
            if (next != null) {
                current = next;
                fresh = LoopRotatePass.findNaturalLoops(current);
                if (li >= fresh.size()) {
                    break;
                }
                loop = fresh.get(li);
                if (loop.exits().size() != 1) {
                    continue;
                }
            }
            next = tryNormalizeNonZeroStartOrStep(current, loop, subst);
            if (next != null) {
                current = next;
                fresh = LoopRotatePass.findNaturalLoops(current);
                if (li >= fresh.size()) {
                    break;
                }
                loop = fresh.get(li);
                if (loop.exits().size() != 1) {
                    continue;
                }
            }
            next = tryWidenInductionVar(current, loop, subst);
            if (next != null) {
                current = next;
            }
        }
        return current;
    }

    private static List<IrBlock> tryNormalizeCountdown(List<IrBlock> blocks, NaturalLoop loop,
                                                       List<IrParam> params, Map<String, IrOperand> subst) {
        Map<String, IrBlock> byLabel = indexBlocks(blocks);
        IrBlock header = byLabel.get(loop.header());
        IrBlock latch = byLabel.get(loop.latch());
        if (header == null || latch == null || !(latch.terminator() instanceof CondBr latchCbr)) {
            return null;
        }
        if (!(latchCbr.cond() instanceof Var condVar)) {
            return null;
        }
        boolean trueContinues = latchCbr.trueTarget().equals(loop.header());
        boolean falseContinues = latchCbr.falseTarget().equals(loop.header());
        if (trueContinues == falseContinues) {
            return null;
        }

        ICmp exitCmp = findICmpByDest(latch, condVar.name());
        if (exitCmp == null || (exitCmp.type() != IrType.I32 && exitCmp.type() != IrType.I64)) {
            return null;
        }
        IrType ivType = exitCmp.type();

        for (IrPhi phi : header.phis()) {
            if (phi.type() != ivType || phi.incomings().size() != 2) {
                continue;
            }
            IrOperand initOp = null;
            String backName = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.latch())) {
                    if (inc.value() instanceof Var v) {
                        backName = v.name();
                    }
                } else {
                    initOp = IrPassContext.resolve(inc.value(), subst);
                }
            }
            if (initOp == null || backName == null || backName.equals(phi.dest())) {
                continue;
            }
            // Reject already-canonical 0-init loops
            if (initOp instanceof IntConst ic && ic.value() == 0L) {
                continue;
            }

            BinOp decOp = findDefInLoop(byLabel, loop, backName);
            if (decOp == null || !isDecrementByOne(decOp, phi.dest(), ivType)) {
                continue;
            }
            if (!isCountdownExitCmp(exitCmp, backName, trueContinues)) {
                continue;
            }
            if (isDefinedInsideLoop(initOp, byLabel, loop)) {
                continue;
            }
            // Reject ne countdown unless init is known strictly positive to avoid wrap-around
            if (("ne".equals(exitCmp.pred()) || "eq".equals(exitCmp.pred()))
                    && !isKnownPositiveBound(initOp, byLabel, loop)) {
                continue;
            }
            // Ensure init is guaranteed strictly positive for signed countdowns
            if (isSignedCountdownPred(exitCmp.pred(), trueContinues)) {
                if (initOp instanceof IntConst ic && ivType.narrowSigned(ic.value()) <= 0L) {
                    continue;
                }
                if (!(initOp instanceof IntConst) && !isKnownPositiveBound(initOp, byLabel, loop)) {
                    continue;
                }
            }
            // Reject unsigned countdown pred ugt since emitted comparison is signed slt
            if ("ugt".equals(exitCmp.pred())) {
                continue;
            }

            // Classify how phi and decOp are used inside and outside the loop
            boolean phiUsedOutside = isVarUsedOutsideLoop(phi.dest(), blocks, loop);
            boolean decUsedOutside = isVarUsedOutsideLoop(backName, blocks, loop);
            if (phiUsedOutside || decUsedOutside) {
                continue;
            }
            boolean phiUsedInBody = hasOtherUsesInLoop(phi.dest(), blocks, loop, decOp.dest(), null);
            boolean decUsedInBody = hasOtherUsesInLoop(backName, blocks, loop, exitCmp.dest(), phi.dest());

            boolean canReverseOrder = false;
            if (phiUsedInBody || decUsedInBody) {
                canReverseOrder = canReorderLoopIterations(blocks, byLabel, loop, phi.dest(), params, subst);
            }

            List<IrBlock> working = blocks;
            String preheaderLabel = findIncomingPreheader(header, loop.latch());
            if (preheaderLabel == null || !isDedicatedPreheader(working, loop, preheaderLabel)) {
                PreheaderResult phRes = LoopRotatePass.insertPreheader(working, loop);
                if (phRes == null) {
                    return null;
                }
                working = phRes.blocks();
                preheaderLabel = phRes.preheaderLabel();
                byLabel = indexBlocks(working);
                header = byLabel.get(loop.header());
                latch = byLabel.get(loop.latch());
                if (header == null || latch == null) {
                    return null;
                }
            }

            Set<String> names = IrPassContext.collectNames(working);
            String ivName = IrPassContext.freshName(names, "%iv");
            String ivNextName = IrPassContext.freshName(names, "%iv.next");
            Var ivVar = new Var(ivName, ivType);
            Var ivNextVar = new Var(ivNextName, ivType);
            IrPhi newIvPhi = new IrPhi(ivName, ivType, List.of(
                    new IrIncoming(new IntConst(0L, ivType), preheaderLabel),
                    new IrIncoming(ivNextVar, loop.latch())));
            BinOp newInc = new BinOp(ivNextName, "add", ivType, ivVar, new IntConst(1L, ivType), OpFlags.NSW | OpFlags.NUW);
            String newPred = trueContinues ? "slt" : "sge";
            ICmp newCmp = new ICmp(exitCmp.dest(), newPred, ivType, ivNextVar, initOp, OpFlags.NONE);

            List<IrInst> headerPrefix = new ArrayList<>();
            Map<String, IrOperand> localReplace = new HashMap<>();
            if (!phiUsedInBody && !decUsedInBody) {
                // Only loop control uses the countdown variable
            } else if (canReverseOrder && !phiUsedInBody && decUsedInBody) {
                // dec visits n-1 .. 0, reversing to 0 .. n-1 maps dec directly to iv
                localReplace.put(backName, ivVar);
            } else if (canReverseOrder && phiUsedInBody && !decUsedInBody) {
                // phi visits n .. 1, mapping to iv + 1 visits 1 .. n
                String oneUp = IrPassContext.freshName(names, "%iv.p1");
                headerPrefix.add(new BinOp(oneUp, "add", ivType, ivVar, new IntConst(1L, ivType), OpFlags.NSW));
                localReplace.put(phi.dest(), new Var(oneUp, ivType));
            } else {
                // Preserve exact countdown order via init - iv and init - iv.next
                if (phiUsedInBody) {
                    String remName = IrPassContext.freshName(names, "%iv.rem");
                    headerPrefix.add(new BinOp(remName, "sub", ivType, initOp, ivVar, OpFlags.NSW));
                    localReplace.put(phi.dest(), new Var(remName, ivType));
                }
                if (decUsedInBody) {
                    String decRemName = IrPassContext.freshName(names, "%iv.drem");
                    headerPrefix.add(new BinOp(decRemName, "sub", ivType, initOp, ivNextVar, OpFlags.NSW));
                    localReplace.put(backName, new Var(decRemName, ivType));
                }
            }

            // If we substitute dec -> n - iv.next or phi -> n - iv, ensure iv.next is placed early if needed
            boolean needEarlyInc = localReplace.containsKey(backName) && !canReverseOrder;

            List<IrBlock> out = new ArrayList<>(working.size());
            for (IrBlock b : working) {
                if (!loop.blocks().contains(b.label())) {
                    out.add(b);
                    continue;
                }
                List<IrPhi> newPhis = new ArrayList<>(b.phis().size());
                if (b.label().equals(loop.header())) {
                    for (IrPhi p : b.phis()) {
                        if (p.dest().equals(phi.dest())) {
                            newPhis.add(newIvPhi);
                        } else {
                            newPhis.add(rewritePhiOperands(p, localReplace));
                        }
                    }
                } else {
                    for (IrPhi p : b.phis()) {
                        newPhis.add(rewritePhiOperands(p, localReplace));
                    }
                }

                List<IrInst> newInsts = new ArrayList<>(b.instructions().size() + headerPrefix.size() + 2);
                if (b.label().equals(loop.header())) {
                    if (needEarlyInc) {
                        newInsts.add(newInc);
                    }
                    newInsts.addAll(headerPrefix);
                }
                for (IrInst inst : b.instructions()) {
                    String d = IrPassContext.destOf(inst);
                    if (d != null && d.equals(decOp.dest())) {
                        if (!needEarlyInc && b.label().equals(loop.latch())) {
                            newInsts.add(newInc);
                        }
                        continue;
                    }
                    if (d != null && d.equals(exitCmp.dest())) {
                        newInsts.add(newCmp);
                        continue;
                    }
                    newInsts.add(rewriteInstOperands(inst, localReplace));
                }
                if (!needEarlyInc && b.label().equals(loop.latch())
                        && newInsts.stream().noneMatch(inst -> ivNextName.equals(IrPassContext.destOf(inst)))) {
                    int insertAt = newInsts.size();
                    for (int k = 0; k < newInsts.size(); k++) {
                        if (exitCmp.dest().equals(IrPassContext.destOf(newInsts.get(k)))) {
                            insertAt = k;
                            break;
                        }
                    }
                    newInsts.add(insertAt, newInc);
                }
                out.add(new IrBlock(b.label(), newPhis, newInsts, b.terminator()));
            }
            return simplifySubCancellation(out, loop, initOp, subst);
        }
        return null;
    }

    private static List<IrBlock> simplifySubCancellation(List<IrBlock> blocks, NaturalLoop loop,
                                                         IrOperand initOp, Map<String, IrOperand> subst) {
        // Fold sub init, (sub init, x) -> x produced when rewriting a[n - i]
        Map<String, BinOp> subs = new HashMap<>();
        for (IrBlock b : blocks) {
            if (!loop.blocks().contains(b.label())) {
                continue;
            }
            for (IrInst inst : b.instructions()) {
                if (inst instanceof BinOp bin && "sub".equals(bin.op()) && bin.lhs().equals(initOp)) {
                    subs.put(bin.dest(), bin);
                }
            }
        }
        if (subs.isEmpty()) {
            return blocks;
        }
        Map<String, IrOperand> fold = new HashMap<>();
        for (BinOp outer : subs.values()) {
            if (outer.rhs() instanceof Var innerVar) {
                BinOp inner = subs.get(innerVar.name());
                if (inner != null) {
                    fold.put(outer.dest(), inner.rhs());
                }
            }
        }
        if (fold.isEmpty()) {
            return blocks;
        }
        // Resolve replacement chains transitively so deleted names are never referenced by surviving ops.
        Map<String, IrOperand> resolvedFold = new HashMap<>(fold.size());
        for (Map.Entry<String, IrOperand> e : fold.entrySet()) {
            IrOperand cur = e.getValue();
            Set<String> seen = new HashSet<>();
            seen.add(e.getKey());
            while (cur instanceof Var v && fold.containsKey(v.name()) && seen.add(v.name())) {
                cur = fold.get(v.name());
            }
            if (!(cur instanceof Var v && fold.containsKey(v.name()))) {
                resolvedFold.put(e.getKey(), cur);
            }
        }
        if (resolvedFold.isEmpty()) {
            return blocks;
        }
        subst.putAll(resolvedFold);
        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            List<IrPhi> newPhis = new ArrayList<>(b.phis().size());
            for (IrPhi p : b.phis()) {
                newPhis.add(rewritePhiOperands(p, resolvedFold));
            }
            List<IrInst> newInsts = new ArrayList<>(b.instructions().size());
            for (IrInst inst : b.instructions()) {
                String d = IrPassContext.destOf(inst);
                if (d != null && resolvedFold.containsKey(d)) {
                    continue;
                }
                newInsts.add(rewriteInstOperands(inst, resolvedFold));
            }
            out.add(new IrBlock(b.label(), newPhis, newInsts, rewriteTermOperands(b.terminator(), resolvedFold)));
        }
        return out;
    }

    private static List<IrBlock> tryNormalizeNonZeroStartOrStep(List<IrBlock> blocks, NaturalLoop loop,
                                                                Map<String, IrOperand> subst) {
        Map<String, IrBlock> byLabel = indexBlocks(blocks);
        IrBlock header = byLabel.get(loop.header());
        IrBlock latch = byLabel.get(loop.latch());
        if (header == null || latch == null || !(latch.terminator() instanceof CondBr latchCbr)) {
            return null;
        }
        if (!(latchCbr.cond() instanceof Var condVar)) {
            return null;
        }
        boolean trueContinues = latchCbr.trueTarget().equals(loop.header());
        boolean falseContinues = latchCbr.falseTarget().equals(loop.header());
        if (trueContinues == falseContinues) {
            return null;
        }
        ICmp exitCmp = findICmpByDest(latch, condVar.name());
        if (exitCmp == null || (exitCmp.type() != IrType.I32 && exitCmp.type() != IrType.I64)) {
            return null;
        }
        IrType ivType = exitCmp.type();

        for (IrPhi phi : header.phis()) {
            if (phi.type() != ivType || phi.incomings().size() != 2) {
                continue;
            }
            IrOperand initOp = null;
            String backName = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.latch())) {
                    if (inc.value() instanceof Var v) {
                        backName = v.name();
                    }
                } else {
                    initOp = IrPassContext.resolve(inc.value(), subst);
                }
            }
            if (initOp == null || backName == null || backName.equals(phi.dest())) {
                continue;
            }
            BinOp stepOp = findDefInLoop(byLabel, loop, backName);
            if (stepOp == null || !"add".equals(stepOp.op()) || stepOp.type() != ivType) {
                continue;
            }
            long stepVal = extractConstAddStep(stepOp, phi.dest());
            if (stepVal <= 0L) {
                continue;
            }
            boolean zeroStart = initOp instanceof IntConst ic && ic.value() == 0L;
            if (zeroStart && stepVal == 1L) {
                continue;
            }
            // Only normalize simple constant-start/constant-bound or unit-step with non-zero start
            if (!(exitCmp.lhs() instanceof Var lv && lv.name().equals(backName))) {
                continue;
            }
            if (!"slt".equals(exitCmp.pred()) && !"ult".equals(exitCmp.pred()) && !"ne".equals(exitCmp.pred())) {
                continue;
            }
            if (!trueContinues) {
                continue;
            }
            IrOperand boundOp = IrPassContext.resolve(exitCmp.rhs(), subst);
            if (!(initOp instanceof IntConst startConst) || !(boundOp instanceof IntConst boundConst)) {
                continue;
            }
            long startVal;
            long boundVal;
            if ("slt".equals(exitCmp.pred())) {
                if (!OpFlags.has(stepOp.flags(), OpFlags.NSW)) {
                    continue;
                }
                startVal = ivType.narrowSigned(startConst.value());
                boundVal = ivType.narrowSigned(boundConst.value());
            } else if ("ult".equals(exitCmp.pred())) {
                if (!OpFlags.has(stepOp.flags(), OpFlags.NUW)) {
                    continue;
                }
                startVal = ivType.narrowUnsigned(startConst.value());
                boundVal = ivType.narrowUnsigned(boundConst.value());
                if (startVal < 0L || boundVal < 0L) {
                    continue;
                }
            } else {
                startVal = ivType.narrowSigned(startConst.value());
                boundVal = ivType.narrowSigned(boundConst.value());
            }
            long span;
            try {
                span = Math.subtractExact(boundVal, startVal);
            } catch (ArithmeticException overflow) {
                continue;
            }
            if (span <= 0L) {
                continue;
            }
            if ("ne".equals(exitCmp.pred()) && (span % stepVal != 0L)) {
                continue;
            }
            long tripCount;
            try {
                tripCount = Math.addExact(span, stepVal - 1L) / stepVal;
            } catch (ArithmeticException overflow) {
                continue;
            }
            if (tripCount <= 0L || (ivType == IrType.I32 && tripCount > Integer.MAX_VALUE)) {
                continue;
            }

            List<IrBlock> working = blocks;
            String preheaderLabel = findIncomingPreheader(header, loop.latch());
            if (preheaderLabel == null || !isDedicatedPreheader(working, loop, preheaderLabel)) {
                PreheaderResult phRes = LoopRotatePass.insertPreheader(working, loop);
                if (phRes == null) {
                    return null;
                }
                working = phRes.blocks();
                preheaderLabel = phRes.preheaderLabel();
            }

            Set<String> names = IrPassContext.collectNames(working);
            String ivName = IrPassContext.freshName(names, "%iv");
            String ivNextName = IrPassContext.freshName(names, "%iv.next");
            Var ivVar = new Var(ivName, ivType);
            Var ivNextVar = new Var(ivNextName, ivType);
            IrPhi newIvPhi = new IrPhi(ivName, ivType, List.of(
                    new IrIncoming(new IntConst(0L, ivType), preheaderLabel),
                    new IrIncoming(ivNextVar, loop.latch())));
            BinOp newInc = new BinOp(ivNextName, "add", ivType, ivVar, new IntConst(1L, ivType), OpFlags.NSW | OpFlags.NUW);
            ICmp newCmp = new ICmp(exitCmp.dest(), "slt", ivType, ivNextVar, new IntConst(tripCount, ivType), OpFlags.NONE);

            List<IrBlock> out = new ArrayList<>(working.size());
            for (IrBlock b : working) {
                if (!loop.blocks().contains(b.label())) {
                    out.add(b);
                    continue;
                }
                List<IrPhi> newPhis = new ArrayList<>(b.phis());
                if (b.label().equals(loop.header())) {
                    newPhis.add(0, newIvPhi);
                }
                List<IrInst> newInsts = new ArrayList<>(b.instructions().size() + 1);
                for (IrInst inst : b.instructions()) {
                    String d = IrPassContext.destOf(inst);
                    if (d != null && d.equals(exitCmp.dest())) {
                        newInsts.add(newInc);
                        newInsts.add(newCmp);
                    } else {
                        newInsts.add(inst);
                    }
                }
                out.add(new IrBlock(b.label(), newPhis, newInsts, b.terminator()));
            }
            return out;
        }
        return null;
    }

    private static List<IrBlock> tryWidenInductionVar(List<IrBlock> blocks, NaturalLoop loop,
                                                      Map<String, IrOperand> subst) {
        Map<String, IrBlock> byLabel = indexBlocks(blocks);
        IrBlock header = byLabel.get(loop.header());
        IrBlock latch = byLabel.get(loop.latch());
        if (header == null || latch == null || !(latch.terminator() instanceof CondBr latchCbr)) {
            return null;
        }
        if (!(latchCbr.cond() instanceof Var condVar)) {
            return null;
        }
        boolean trueContinues = latchCbr.trueTarget().equals(loop.header());
        boolean falseContinues = latchCbr.falseTarget().equals(loop.header());
        if (trueContinues == falseContinues) {
            return null;
        }
        ICmp exitCmp = findICmpByDest(latch, condVar.name());
        if (exitCmp == null || exitCmp.type() != IrType.I32) {
            return null;
        }

        for (IrPhi phi : header.phis()) {
            if (phi.type() != IrType.I32 || phi.incomings().size() != 2) {
                continue;
            }
            IrOperand initOp = null;
            String backName = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.latch())) {
                    if (inc.value() instanceof Var v) {
                        backName = v.name();
                    }
                } else {
                    initOp = IrPassContext.resolve(inc.value(), subst);
                }
            }
            if (!(initOp instanceof IntConst ic && ic.value() == 0L) || backName == null || backName.equals(phi.dest())) {
                continue;
            }
            BinOp incOp = findDefInLoop(byLabel, loop, backName);
            if (incOp == null || !isIncrementByOne(incOp, phi.dest(), IrType.I32)) {
                continue;
            }
            if (!OpFlags.has(incOp.flags(), OpFlags.NSW) && !OpFlags.has(incOp.flags(), OpFlags.NUW)) {
                continue;
            }
            String cmpPred = exitCmp.pred();
            boolean cmpUnsigned = "ult".equals(cmpPred) || "ugt".equals(cmpPred)
                    || "ule".equals(cmpPred) || "uge".equals(cmpPred);
            boolean cmpSigned = "slt".equals(cmpPred) || "sgt".equals(cmpPred)
                    || "sle".equals(cmpPred) || "sge".equals(cmpPred);
            if (cmpSigned && !OpFlags.has(incOp.flags(), OpFlags.NSW)) {
                continue;
            }
            boolean isUnsigned = cmpUnsigned
                    || (!cmpSigned && OpFlags.has(incOp.flags(), OpFlags.NUW) && !OpFlags.has(incOp.flags(), OpFlags.NSW));
            IrOperand boundOp = matchLatchBound(exitCmp, backName, trueContinues);
            if (boundOp == null) {
                continue;
            }
            boundOp = IrPassContext.resolve(boundOp, subst);
            if (isDefinedInsideLoop(boundOp, byLabel, loop)) {
                continue;
            }

            // Collect sext/zext i32 %iv -> i64 casts inside the loop
            List<Cast> extCasts = new ArrayList<>();
            boolean hasUnsafeUse = false;
            Set<String> castDests = new HashSet<>();
            for (String lbl : loop.blocks()) {
                IrBlock lb = byLabel.get(lbl);
                if (lb == null) {
                    continue;
                }
                for (IrInst inst : lb.instructions()) {
                    if (inst instanceof Cast c
                            && ("zext".equals(c.op()) || ("sext".equals(c.op()) && OpFlags.has(incOp.flags(), OpFlags.NSW)))
                            && c.srcType() == IrType.I32
                            && c.dstType() == IrType.I64
                            && c.value() instanceof Var v
                            && v.name().equals(phi.dest())) {
                        extCasts.add(c);
                        castDests.add(c.dest());
                    }
                }
            }
            if (extCasts.isEmpty()) {
                continue;
            }

            // Verify %iv is not used outside the loop or by non-cast/non-inc instructions
            if (isVarUsedOutsideLoop(phi.dest(), blocks, loop) || isVarUsedOutsideLoop(backName, blocks, loop)) {
                continue;
            }
            for (String lbl : loop.blocks()) {
                IrBlock lb = byLabel.get(lbl);
                if (lb == null) {
                    continue;
                }
                for (IrPhi p : lb.phis()) {
                    for (IrIncoming in : p.incomings()) {
                        if (in.value() instanceof Var v && (v.name().equals(phi.dest()) || v.name().equals(backName))) {
                            if (!(lb.label().equals(loop.header()) && p.dest().equals(phi.dest()) && in.predLabel().equals(loop.latch()))) {
                                hasUnsafeUse = true;
                            }
                        }
                    }
                }
                for (IrInst inst : lb.instructions()) {
                    String d = IrPassContext.destOf(inst);
                    if (d != null && (d.equals(incOp.dest()) || d.equals(exitCmp.dest()) || castDests.contains(d))) {
                        continue;
                    }
                    if (instUsesVar(inst, phi.dest()) || instUsesVar(inst, backName)) {
                        hasUnsafeUse = true;
                        break;
                    }
                }
                if (!hasUnsafeUse && (termUsesVar(lb.terminator(), phi.dest()) || termUsesVar(lb.terminator(), backName))) {
                    hasUnsafeUse = true;
                }
                if (hasUnsafeUse) {
                    break;
                }
            }
            if (hasUnsafeUse) {
                continue;
            }

            List<IrBlock> working = blocks;
            String preheaderLabel = findIncomingPreheader(header, loop.latch());
            if (preheaderLabel == null || !isDedicatedPreheader(working, loop, preheaderLabel)) {
                PreheaderResult phRes = LoopRotatePass.insertPreheader(working, loop);
                if (phRes == null) {
                    return null;
                }
                working = phRes.blocks();
                preheaderLabel = phRes.preheaderLabel();
            }

            Set<String> names = IrPassContext.collectNames(working);
            String wideIvName = IrPassContext.freshName(names, phi.dest() + ".wide");
            String wideNextName = IrPassContext.freshName(names, backName + ".wide");
            Var wideIvVar = new Var(wideIvName, IrType.I64);
            Var wideNextVar = new Var(wideNextName, IrType.I64);

            IrOperand wideBound;
            Cast boundExtInst = null;
            if (boundOp instanceof IntConst bc) {
                wideBound = new IntConst(isUnsigned ? (bc.value() & 0xFFFF_FFFFL) : (int) bc.value(), IrType.I64);
            } else {
                String wideBoundName = IrPassContext.freshName(names, "%bound.wide");
                wideBound = new Var(wideBoundName, IrType.I64);
                boundExtInst = new Cast(wideBoundName, isUnsigned ? "zext" : "sext", IrType.I32, boundOp, IrType.I64);
            }

            IrPhi widePhi = new IrPhi(wideIvName, IrType.I64, List.of(
                    new IrIncoming(new IntConst(0L, IrType.I64), preheaderLabel),
                    new IrIncoming(wideNextVar, loop.latch())));
            BinOp wideInc = new BinOp(wideNextName, "add", IrType.I64, wideIvVar, new IntConst(1L, IrType.I64), incOp.flags());
            ICmp wideCmp = new ICmp(exitCmp.dest(), exitCmp.pred(), IrType.I64,
                    exitCmp.lhs() instanceof Var lv && lv.name().equals(backName) ? wideNextVar : wideBound,
                    exitCmp.rhs() instanceof Var rv && rv.name().equals(backName) ? wideNextVar : wideBound,
                    exitCmp.flags());

            Map<String, IrOperand> castReplace = new HashMap<>();
            for (String cd : castDests) {
                castReplace.put(cd, wideIvVar);
                subst.put(cd, wideIvVar);
            }

            List<IrBlock> out = new ArrayList<>(working.size());
            for (IrBlock b : working) {
                if (boundExtInst != null && b.label().equals(preheaderLabel)) {
                    List<IrInst> preInsts = new ArrayList<>(b.instructions().size() + 1);
                    preInsts.addAll(b.instructions());
                    preInsts.add(boundExtInst);
                    out.add(new IrBlock(b.label(), b.phis(), preInsts, b.terminator()));
                    continue;
                }
                if (!loop.blocks().contains(b.label())) {
                    List<IrPhi> newPhis = new ArrayList<>(b.phis().size());
                    for (IrPhi p : b.phis()) {
                        newPhis.add(rewritePhiOperands(p, castReplace));
                    }
                    List<IrInst> newInsts = new ArrayList<>(b.instructions().size());
                    for (IrInst inst : b.instructions()) {
                        newInsts.add(rewriteInstOperands(inst, castReplace));
                    }
                    out.add(new IrBlock(b.label(), newPhis, newInsts, rewriteTermOperands(b.terminator(), castReplace)));
                    continue;
                }
                List<IrPhi> newPhis = new ArrayList<>(b.phis().size());
                for (IrPhi p : b.phis()) {
                    if (b.label().equals(loop.header()) && p.dest().equals(phi.dest())) {
                        newPhis.add(widePhi);
                    } else {
                        newPhis.add(rewritePhiOperands(p, castReplace));
                    }
                }
                List<IrInst> newInsts = new ArrayList<>(b.instructions().size());
                for (IrInst inst : b.instructions()) {
                    String d = IrPassContext.destOf(inst);
                    if (d != null && castDests.contains(d)) {
                        continue;
                    }
                    if (d != null && d.equals(incOp.dest())) {
                        newInsts.add(wideInc);
                        continue;
                    }
                    if (d != null && d.equals(exitCmp.dest())) {
                        newInsts.add(wideCmp);
                        continue;
                    }
                    newInsts.add(rewriteInstOperands(inst, castReplace));
                }
                out.add(new IrBlock(b.label(), newPhis, newInsts, rewriteTermOperands(b.terminator(), castReplace)));
            }
            return out;
        }
        return null;
    }

    private static boolean canReorderLoopIterations(List<IrBlock> blocks, Map<String, IrBlock> byLabel,
                                                    NaturalLoop loop, String ivPhiDest,
                                                    List<IrParam> params, Map<String, IrOperand> subst) {
        List<Store> stores = new ArrayList<>();
        Map<String, IrInst> instByDest = new HashMap<>();
        Map<String, List<String>> users = new HashMap<>();
        Map<String, List<String>> defs = new HashMap<>();
        for (String lbl : loop.blocks()) {
            IrBlock b = byLabel.get(lbl);
            if (b == null) {
                continue;
            }
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Store st) {
                    if (!st.isPlain()) {
                        return false;
                    }
                    stores.add(st);
                } else if (inst instanceof Load ld) {
                    if (!ld.isPlain()) {
                        return false;
                    }
                } else if (inst instanceof Call c) {
                    if (!IrPassContext.isPureMathIntrinsic(c.callee())) {
                        return false;
                    }
                }
                String d = IrPassContext.destOf(inst);
                if (d != null) {
                    instByDest.put(d, inst);
                    Set<String> ops = new HashSet<>();
                    LoopRotatePass.collectInstVars(inst, ops);
                    defs.put(d, new ArrayList<>(ops));
                    for (String op : ops) {
                        users.computeIfAbsent(op, ignored -> new ArrayList<>()).add(d);
                    }
                }
            }
        }
        // Reject when any store exists in the loop (loop-carried WAW/RAW/WAR order)
        if (!stores.isEmpty()) {
            return false;
        }
        IrBlock header = byLabel.get(loop.header());
        if (header == null) {
            return true;
        }
        List<IrPhi> nonIvPhis = new ArrayList<>();
        for (IrPhi p : header.phis()) {
            if (!p.dest().equals(ivPhiDest)) {
                nonIvPhis.add(p);
            }
        }
        // For every non-IV header phi, verify its loop-carried recurrence uses a single
        // commutative+associative operator with no cross-phi dependency.
        Map<String, String> backDefByPhi = new HashMap<>();
        for (IrPhi p : nonIvPhis) {
            for (IrIncoming inc : p.incomings()) {
                if (inc.predLabel().equals(loop.latch())) {
                    if (inc.value() instanceof Var v) {
                        backDefByPhi.put(p.dest(), v.name());
                    } else {
                        return false;
                    }
                }
            }
        }
        Set<String> allowedLiveOuts = new HashSet<>(backDefByPhi.values());
        for (String lbl : loop.blocks()) {
            IrBlock lb = byLabel.get(lbl);
            if (lb == null) {
                continue;
            }
            for (IrPhi p : lb.phis()) {
                if (!allowedLiveOuts.contains(p.dest()) && isVarUsedOutsideLoop(p.dest(), blocks, loop)) {
                    return false;
                }
            }
            for (IrInst inst : lb.instructions()) {
                String d = IrPassContext.destOf(inst);
                if (d != null && !allowedLiveOuts.contains(d) && isVarUsedOutsideLoop(d, blocks, loop)) {
                    return false;
                }
            }
        }
        for (IrPhi p : nonIvPhis) {
            String back = backDefByPhi.get(p.dest());
            if (back == null) {
                return false;
            }
            // Forward reachable from p.dest()
            Set<String> fwd = new HashSet<>();
            java.util.Deque<String> q = new java.util.ArrayDeque<>();
            fwd.add(p.dest());
            q.add(p.dest());
            while (!q.isEmpty()) {
                String cur = q.removeFirst();
                for (String u : users.getOrDefault(cur, List.of())) {
                    if (fwd.add(u)) q.add(u);
                }
            }
            // Reject cross-phi dependence between loop-carried states
            for (IrPhi other : nonIvPhis) {
                if (!other.dest().equals(p.dest())) {
                    String otherBack = backDefByPhi.get(other.dest());
                    if (otherBack != null && fwd.contains(otherBack)) {
                        return false;
                    }
                }
            }
            // Reject if any value derived from this loop-carried phi affects control flow,
            // memory addresses, or trapping integer division/remainder.
            for (String lbl : loop.blocks()) {
                IrBlock lb = byLabel.get(lbl);
                if (lb == null) {
                    continue;
                }
                IrTerminator term = lb.terminator();
                if (term instanceof CondBr cbr && cbr.cond() instanceof Var cv && fwd.contains(cv.name())) {
                    return false;
                }
                if (term instanceof Switch sw && sw.value() instanceof Var sv && fwd.contains(sv.name())) {
                    return false;
                }
                for (IrInst inst : lb.instructions()) {
                    if (inst instanceof Load ld && ld.addr() instanceof Var av && fwd.contains(av.name())) {
                        return false;
                    }
                    if (inst instanceof Gep g) {
                        if ((g.base() instanceof Var bv && fwd.contains(bv.name()))
                                || (g.index() instanceof Var iv && fwd.contains(iv.name()))) {
                            // Propagated through fwd; check if any Load uses it below (already in fwd).
                        }
                    }
                    if (inst instanceof BinOp bin && isTrappingIntDivOrRem(bin.op())) {
                        if ((bin.lhs() instanceof Var lv && fwd.contains(lv.name()))
                                || (bin.rhs() instanceof Var rv && fwd.contains(rv.name()))) {
                            return false;
                        }
                    }
                }
            }
            if (!fwd.contains(back)) {
                // Phi does not feed its own backedge (e.g., carries a previous-iteration value): order matters.
                return false;
            }
            // Backward reachable from back
            Set<String> bwd = new HashSet<>();
            bwd.add(back);
            q.add(back);
            while (!q.isEmpty()) {
                String cur = q.removeFirst();
                if (cur.equals(p.dest())) continue;
                for (String src : defs.getOrDefault(cur, List.of())) {
                    if (fwd.contains(src) && bwd.add(src)) q.add(src);
                }
            }
            String cycleOp = null;
            int phiEdges = 0;
            Map<String, Integer> bwdRefCounts = new HashMap<>();
            for (String node : bwd) {
                if (node.equals(p.dest())) continue;
                IrInst inst = instByDest.get(node);
                if (inst == null) {
                    // Passes through a nested or other phi
                    return false;
                }
                if (!(inst instanceof BinOp bin)) {
                    return false;
                }
                boolean lhsIn = isVarInCycle(bin.lhs(), bwd, p.dest());
                boolean rhsIn = isVarInCycle(bin.rhs(), bwd, p.dest());
                if (lhsIn == rhsIn) {
                    return false;
                }
                String cycleOperand = ((Var) (lhsIn ? bin.lhs() : bin.rhs())).name();
                if (cycleOperand.equals(p.dest())) {
                    phiEdges++;
                    if (phiEdges > 1) {
                        return false;
                    }
                } else {
                    int refs = bwdRefCounts.merge(cycleOperand, 1, Integer::sum);
                    if (refs > 1) {
                        return false;
                    }
                }
                String opKind = orderIndependentReductionOp(inst);
                if (opKind == null) {
                    return false;
                }
                if (cycleOp == null) {
                    cycleOp = opKind;
                } else if (!cycleOp.equals(opKind)) {
                    return false;
                }
            }
            if (phiEdges != 1) {
                return false;
            }
        }
        return true;
    }

    private static boolean isVarInCycle(IrOperand op, Set<String> bwd, String phiDest) {
        return op instanceof Var v && (v.name().equals(phiDest) || bwd.contains(v.name()));
    }

    private static String orderIndependentReductionOp(IrInst inst) {
        if (inst instanceof BinOp bin) {
            return switch (bin.op()) {
                case "add", "mul" -> (bin.type().isIntLike
                        && !OpFlags.has(bin.flags(), OpFlags.NSW)
                        && !OpFlags.has(bin.flags(), OpFlags.NUW)) ? bin.op() : null;
                case "and", "xor" -> bin.type().isIntLike ? bin.op() : null;
                case "or" -> (bin.type().isIntLike && !OpFlags.has(bin.flags(), OpFlags.DISJOINT)) ? bin.op() : null;
                case "fadd", "fmul" -> FastMath.canReassociate(bin.flags()) ? bin.op() : null;
                default -> null;
            };
        }
        return null;
    }

    private static boolean isDecrementByOne(BinOp bin, String phiDest, IrType type) {
        if (bin.type() != type) {
            return false;
        }
        if ("sub".equals(bin.op())) {
            return bin.lhs() instanceof Var lv && lv.name().equals(phiDest)
                    && bin.rhs() instanceof IntConst rc && rc.value() == 1L;
        }
        if ("add".equals(bin.op())) {
            long negOne = type.narrowSigned(-1L);
            return (bin.lhs() instanceof Var lv && lv.name().equals(phiDest)
                    && bin.rhs() instanceof IntConst rc && type.narrowSigned(rc.value()) == negOne)
                    || (bin.rhs() instanceof Var rv && rv.name().equals(phiDest)
                    && bin.lhs() instanceof IntConst lc && type.narrowSigned(lc.value()) == negOne);
        }
        return false;
    }

    private static boolean isIncrementByOne(BinOp bin, String phiDest, IrType type) {
        if (!"add".equals(bin.op()) || bin.type() != type) {
            return false;
        }
        return (bin.lhs() instanceof Var lv && lv.name().equals(phiDest)
                && bin.rhs() instanceof IntConst rc && rc.value() == 1L)
                || (bin.rhs() instanceof Var rv && rv.name().equals(phiDest)
                && bin.lhs() instanceof IntConst lc && lc.value() == 1L);
    }

    private static long extractConstAddStep(BinOp bin, String phiDest) {
        if (bin.lhs() instanceof Var lv && lv.name().equals(phiDest) && bin.rhs() instanceof IntConst rc) {
            return bin.type().narrowSigned(rc.value());
        }
        if (bin.rhs() instanceof Var rv && rv.name().equals(phiDest) && bin.lhs() instanceof IntConst lc) {
            return bin.type().narrowSigned(lc.value());
        }
        return 0L;
    }

    private static boolean isCountdownExitCmp(ICmp cmp, String backName, boolean trueContinues) {
        if (!(cmp.lhs() instanceof Var lv && lv.name().equals(backName)
                && cmp.rhs() instanceof IntConst rc && rc.value() == 0L)) {
            return false;
        }
        String p = cmp.pred();
        if (trueContinues) {
            return "sgt".equals(p) || "ugt".equals(p) || "ne".equals(p);
        }
        return "sle".equals(p) || "eq".equals(p);
    }

    private static boolean isKnownPositiveBound(IrOperand initOp, Map<String, IrBlock> byLabel, NaturalLoop loop) {
        if (initOp instanceof IntConst ic) {
            return ic.type().narrowSigned(ic.value()) > 0L;
        }
        if (!(initOp instanceof Var initVar)) {
            return false;
        }
        // Require every outside predecessor to guard icmp sgt init, 0 entering the loop
        if (loop.outsidePreds().isEmpty()) {
            return false;
        }
        for (String outsidePred : loop.outsidePreds()) {
            boolean guarded = false;
            IrBlock pred = byLabel.get(outsidePred);
            if (pred != null && pred.terminator() instanceof CondBr cbr && cbr.cond() instanceof Var cv) {
                ICmp guard = findICmpByDest(pred, cv.name());
                if (guard != null) {
                    boolean trueEnters = cbr.trueTarget().equals(loop.header());
                    boolean falseEnters = cbr.falseTarget().equals(loop.header());
                    if (trueEnters != falseEnters
                            && isVar(guard.lhs(), initVar.name()) && guard.rhs() instanceof IntConst rc && rc.value() == 0L) {
                        if (trueEnters && "sgt".equals(guard.pred())) {
                            guarded = true;
                        } else if (!trueEnters && "sle".equals(guard.pred())) {
                            guarded = true;
                        }
                    }
                }
            }
            if (!guarded) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSignedCountdownPred(String pred, boolean trueContinues) {
        return trueContinues ? "sgt".equals(pred) : "sle".equals(pred);
    }

    private static IrOperand matchLatchBound(ICmp cmp, String backName, boolean trueContinues) {
        String p = cmp.pred();
        if (cmp.lhs() instanceof Var lv && lv.name().equals(backName)) {
            if (trueContinues && ("slt".equals(p) || "ult".equals(p) || "ne".equals(p))) {
                return cmp.rhs();
            }
            if (!trueContinues && ("sge".equals(p) || "uge".equals(p) || "eq".equals(p))) {
                return cmp.rhs();
            }
        }
        if (cmp.rhs() instanceof Var rv && rv.name().equals(backName)) {
            if (trueContinues && ("sgt".equals(p) || "ugt".equals(p) || "ne".equals(p))) {
                return cmp.lhs();
            }
            if (!trueContinues && ("sle".equals(p) || "ule".equals(p) || "eq".equals(p))) {
                return cmp.lhs();
            }
        }
        return null;
    }

    private static Map<String, IrBlock> indexBlocks(List<IrBlock> blocks) {
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : blocks) {
            byLabel.put(b.label(), b);
        }
        return byLabel;
    }

    private static ICmp findICmpByDest(IrBlock block, String dest) {
        for (IrInst inst : block.instructions()) {
            if (inst instanceof ICmp cmp && cmp.dest().equals(dest)) {
                return cmp;
            }
        }
        return null;
    }

    private static BinOp findDefInLoop(Map<String, IrBlock> byLabel, NaturalLoop loop, String dest) {
        for (String lbl : loop.blocks()) {
            IrBlock b = byLabel.get(lbl);
            if (b == null) {
                continue;
            }
            for (IrInst inst : b.instructions()) {
                if (inst instanceof BinOp bin && bin.dest().equals(dest)) {
                    return bin;
                }
            }
        }
        return null;
    }

    private static boolean isDefinedInsideLoop(IrOperand op, Map<String, IrBlock> byLabel, NaturalLoop loop) {
        if (!(op instanceof Var v)) {
            return false;
        }
        for (String lbl : loop.blocks()) {
            IrBlock b = byLabel.get(lbl);
            if (b == null) {
                continue;
            }
            for (IrPhi p : b.phis()) {
                if (p.dest().equals(v.name())) {
                    return true;
                }
            }
            for (IrInst inst : b.instructions()) {
                String d = IrPassContext.destOf(inst);
                if (d != null && d.equals(v.name())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String findIncomingPreheader(IrBlock header, String latchLabel) {
        for (IrPhi phi : header.phis()) {
            for (IrIncoming inc : phi.incomings()) {
                if (!inc.predLabel().equals(latchLabel)) {
                    return inc.predLabel();
                }
            }
        }
        return null;
    }

    private static boolean isDedicatedPreheader(List<IrBlock> blocks, NaturalLoop loop, String preheaderLabel) {
        if (loop.outsidePreds().size() != 1 || !loop.outsidePreds().get(0).equals(preheaderLabel)) {
            return false;
        }
        for (IrBlock b : blocks) {
            if (b.label().equals(preheaderLabel)) {
                return b.terminator() instanceof Br br && br.target().equals(loop.header());
            }
        }
        return false;
    }

    private static boolean isVarUsedOutsideLoop(String name, List<IrBlock> blocks, NaturalLoop loop) {
        for (IrBlock b : blocks) {
            if (loop.blocks().contains(b.label())) {
                continue;
            }
            for (IrPhi p : b.phis()) {
                for (IrIncoming inc : p.incomings()) {
                    if (inc.value() instanceof Var v && v.name().equals(name)) {
                        return true;
                    }
                }
            }
            for (IrInst inst : b.instructions()) {
                if (instUsesVar(inst, name)) {
                    return true;
                }
            }
            if (termUsesVar(b.terminator(), name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasOtherUsesInLoop(String name, List<IrBlock> blocks, NaturalLoop loop,
                                              String ignoredInstDest, String ignoredPhiDest) {
        for (IrBlock b : blocks) {
            if (!loop.blocks().contains(b.label())) {
                continue;
            }
            for (IrPhi p : b.phis()) {
                if (ignoredPhiDest != null && p.dest().equals(ignoredPhiDest)) {
                    continue;
                }
                for (IrIncoming inc : p.incomings()) {
                    if (inc.value() instanceof Var v && v.name().equals(name)) {
                        return true;
                    }
                }
            }
            for (IrInst inst : b.instructions()) {
                String d = IrPassContext.destOf(inst);
                if (ignoredInstDest != null && ignoredInstDest.equals(d)) {
                    continue;
                }
                if (instUsesVar(inst, name)) {
                    return true;
                }
            }
            if (termUsesVar(b.terminator(), name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTrappingIntDivOrRem(String op) {
        return "sdiv".equals(op) || "udiv".equals(op) || "srem".equals(op) || "urem".equals(op);
    }

    private static boolean instUsesVar(IrInst inst, String name) {
        return switch (inst) {
            case BinOp b -> isVar(b.lhs(), name) || isVar(b.rhs(), name);
            case FNeg fn -> isVar(fn.operand(), name);
            case ICmp c -> isVar(c.lhs(), name) || isVar(c.rhs(), name);
            case FCmp c -> isVar(c.lhs(), name) || isVar(c.rhs(), name);
            case Cast c -> isVar(c.value(), name);
            case Select s -> isVar(s.cond(), name) || isVar(s.trueVal(), name) || isVar(s.falseVal(), name);
            case Gep g -> isVar(g.base(), name) || isVar(g.index(), name);
            case Load l -> isVar(l.addr(), name);
            case Store s -> isVar(s.value(), name) || isVar(s.addr(), name);
            case Call c -> {
                for (IrOperand a : c.args()) {
                    if (isVar(a, name)) {
                        yield true;
                    }
                }
                yield false;
            }
            case Freeze f -> isVar(f.value(), name);
            case Alloca ignored -> false;
        };
    }

    private static boolean termUsesVar(IrTerminator term, String name) {
        return switch (term) {
            case Ret r -> r.value() != null && isVar(r.value(), name);
            case CondBr c -> isVar(c.cond(), name);
            case Switch sw -> isVar(sw.value(), name);
            case Br ignored -> false;
            case Unreachable ignored -> false;
        };
    }

    private static boolean isVar(IrOperand op, String name) {
        return op instanceof Var v && v.name().equals(name);
    }

    private static IrOperand mapOp(IrOperand op, Map<String, IrOperand> repl) {
        if (op instanceof Var v) {
            IrOperand r = repl.get(v.name());
            if (r != null) {
                return r;
            }
        }
        return op;
    }

    private static IrPhi rewritePhiOperands(IrPhi phi, Map<String, IrOperand> repl) {
        if (repl.isEmpty()) {
            return phi;
        }
        List<IrIncoming> incs = new ArrayList<>(phi.incomings().size());
        for (IrIncoming inc : phi.incomings()) {
            incs.add(new IrIncoming(mapOp(inc.value(), repl), inc.predLabel()));
        }
        return new IrPhi(phi.dest(), phi.type(), incs, phi.fastMathFlags());
    }

    private static IrInst rewriteInstOperands(IrInst inst, Map<String, IrOperand> repl) {
        if (repl.isEmpty()) {
            return inst;
        }
        return switch (inst) {
            case BinOp b -> new BinOp(b.dest(), b.op(), b.type(), mapOp(b.lhs(), repl), mapOp(b.rhs(), repl), b.flags());
            case FNeg f -> new FNeg(f.dest(), f.type(), mapOp(f.operand(), repl), f.fastMathFlags());
            case ICmp c -> new ICmp(c.dest(), c.pred(), c.type(), mapOp(c.lhs(), repl), mapOp(c.rhs(), repl), c.flags());
            case FCmp c -> new FCmp(c.dest(), c.pred(), c.type(), mapOp(c.lhs(), repl), mapOp(c.rhs(), repl), c.fastMathFlags());
            case Cast c -> new Cast(c.dest(), c.op(), c.srcType(), mapOp(c.value(), repl), c.dstType(), c.flags());
            case Select s -> new Select(s.dest(), s.type(), mapOp(s.cond(), repl), mapOp(s.trueVal(), repl), mapOp(s.falseVal(), repl), s.fastMathFlags());
            case Gep g -> new Gep(g.dest(), g.strideBytes(), mapOp(g.base(), repl), mapOp(g.index(), repl), g.flags());
            case Load l -> new Load(l.dest(), l.type(), mapOp(l.addr(), repl), l.isVolatile(), l.ordering(), l.align());
            case Store s -> new Store(s.type(), mapOp(s.value(), repl), mapOp(s.addr(), repl), s.isVolatile(), s.ordering(), s.align());
            case Call c -> {
                List<IrOperand> args = new ArrayList<>(c.args().size());
                for (IrOperand a : c.args()) {
                    args.add(mapOp(a, repl));
                }
                yield new Call(c.dest(), c.retType(), c.callee(), args, c.fastMathFlags(), c.tailKind());
            }
            case Freeze f -> new Freeze(f.dest(), f.type(), mapOp(f.value(), repl));
            case Alloca a -> a;
        };
    }

    private static IrTerminator rewriteTermOperands(IrTerminator term, Map<String, IrOperand> repl) {
        if (repl.isEmpty()) {
            return term;
        }
        return switch (term) {
            case Ret r -> r.value() == null ? r : new Ret(r.type(), mapOp(r.value(), repl));
            case CondBr c -> new CondBr(mapOp(c.cond(), repl), c.trueTarget(), c.falseTarget());
            case Switch sw -> new Switch(sw.type(), mapOp(sw.value(), repl), sw.defaultTarget(), sw.cases());
            case Br br -> br;
            case Unreachable u -> u;
        };
    }
}
