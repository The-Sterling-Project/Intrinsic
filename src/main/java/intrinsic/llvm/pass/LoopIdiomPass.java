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
 * The loop idiom logic for popcount and shift until zero bit scans
 * comes from llvm/lib/Transforms/Scalar/LoopIdiomRecognize.cpp.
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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class LoopIdiomPass {
    private LoopIdiomPass() {
    }

    public static List<IrBlock> recognizeLoopIdioms(List<IrBlock> blocks, Map<String, IrOperand> subst) {
        if (blocks.size() < 2) return blocks;
        Map<String, IrBlock> byLabel = new HashMap<>();
        for (IrBlock b : blocks) byLabel.put(b.label(), b);

        Map<String, List<String>> preds = new HashMap<>();
        for (IrBlock b : blocks) {
            preds.computeIfAbsent(b.label(), _ -> new ArrayList<>());
            switch (b.terminator()) {
                case Br br -> preds.computeIfAbsent(br.target(), _ -> new ArrayList<>()).add(b.label());
                case CondBr cbr -> {
                    preds.computeIfAbsent(cbr.trueTarget(), _ -> new ArrayList<>()).add(b.label());
                    preds.computeIfAbsent(cbr.falseTarget(), _ -> new ArrayList<>()).add(b.label());
                }
                case Switch sw -> {
                    preds.computeIfAbsent(sw.defaultTarget(), _ -> new ArrayList<>()).add(b.label());
                    for (SwitchCase c : sw.cases()) {
                        preds.computeIfAbsent(c.target(), _ -> new ArrayList<>()).add(b.label());
                    }
                }
                case Ret ignored -> { }
                case Unreachable ignored -> { }
            }
        }

        for (int i = 0; i < blocks.size(); i++) {
            IrBlock b = blocks.get(i);
            if (!(b.terminator() instanceof CondBr cbr)) continue;
            String loopLabel = b.label();
            String exitLabel;
            boolean backedgeWhenTrue;
            if (cbr.trueTarget().equals(loopLabel) && !cbr.falseTarget().equals(loopLabel)) {
                exitLabel = cbr.falseTarget();
                backedgeWhenTrue = true;
            } else if (cbr.falseTarget().equals(loopLabel) && !cbr.trueTarget().equals(loopLabel)) {
                exitLabel = cbr.trueTarget();
                backedgeWhenTrue = false;
            } else {
                continue;
            }

            List<String> p = preds.getOrDefault(loopLabel, List.of());
            String preheader = null;
            int selfCount = 0;
            for (String pl : p) {
                if (pl.equals(loopLabel)) selfCount++;
                else if (preheader == null) preheader = pl;
                else { preheader = null; break; }
            }
            if (preheader == null || selfCount != 1) continue;
            IrBlock pre = byLabel.get(preheader);
            IrBlock exit = byLabel.get(exitLabel);
            if (pre == null || exit == null) continue;
            if (b.phis().size() != 2) continue;

            List<IrBlock> rewritten = tryRecognizePopcount(blocks, byLabel, b, pre, exit, loopLabel, preheader, exitLabel, cbr, backedgeWhenTrue, subst);
            if (rewritten != null) return rewritten;
            rewritten = tryRecognizeShiftUntilZero(blocks, byLabel, b, pre, exit, loopLabel, preheader, exitLabel, cbr, backedgeWhenTrue, subst);
            if (rewritten != null) return rewritten;
        }
        return blocks;
    }

    public static List<IrBlock> tryRecognizePopcount(List<IrBlock> blocks, Map<String, IrBlock> byLabel,
                                                      IrBlock loop, IrBlock pre, IrBlock exit,
                                                      String loopLabel, String preLabel, String exitLabel,
                                                      CondBr cbr, boolean backedgeWhenTrue,
                                                      Map<String, IrOperand> subst) {
        IrPhi phiA = loop.phis().get(0);
        IrPhi phiB = loop.phis().get(1);
        List<IrBlock> r = tryRecognizePopcountAssign(blocks, byLabel, loop, pre, exit, loopLabel, preLabel, exitLabel, cbr, backedgeWhenTrue, subst, phiA, phiB);
        if (r != null) return r;
        return tryRecognizePopcountAssign(blocks, byLabel, loop, pre, exit, loopLabel, preLabel, exitLabel, cbr, backedgeWhenTrue, subst, phiB, phiA);
    }

    public static List<IrBlock> tryRecognizePopcountAssign(List<IrBlock> blocks, Map<String, IrBlock> byLabel,
                                                            IrBlock loop, IrBlock pre, IrBlock exit,
                                                            String loopLabel, String preLabel, String exitLabel,
                                                            CondBr cbr, boolean backedgeWhenTrue,
                                                            Map<String, IrOperand> subst,
                                                            IrPhi xPhi, IrPhi cntPhi) {
        if (!xPhi.type().isIntLike || xPhi.type() == IrType.I1 || xPhi.type() == IrType.PTR) return null;
        if (!cntPhi.type().isIntLike || cntPhi.type() == IrType.PTR) return null;
        IrOperand x0 = incomingFrom(xPhi, preLabel);
        IrOperand xNextFromBackedge = incomingFrom(xPhi, loopLabel);
        IrOperand cnt0 = incomingFrom(cntPhi, preLabel);
        IrOperand cntNextFromBackedge = incomingFrom(cntPhi, loopLabel);
        if (x0 == null || xNextFromBackedge == null || cnt0 == null || cntNextFromBackedge == null) return null;
        if (!(xNextFromBackedge instanceof Var xNextVar) || !(cntNextFromBackedge instanceof Var cntNextVar)) return null;

        BinOp xNextOp = findDefBinOp(loop, xNextVar.name());
        if (xNextOp == null || !xNextOp.op().equals("and") || xNextOp.type() != xPhi.type()) return null;
        String subName = matchDecOfPhi(xNextOp.lhs(), xNextOp.rhs(), xPhi.dest(), xPhi.type(), loop);
        if (subName == null) return null;
        boolean andShape = (isVar(xNextOp.lhs(), xPhi.dest()) && subName.equals(varName(xNextOp.rhs())))
                || (isVar(xNextOp.rhs(), xPhi.dest()) && subName.equals(varName(xNextOp.lhs())));
        if (!andShape) return null;

        BinOp cntNextOp = findDefBinOp(loop, cntNextVar.name());
        if (cntNextOp == null || !cntNextOp.op().equals("add") || cntNextOp.type() != cntPhi.type()) return null;
        if (!isAddOfVarAndConst(cntNextOp, cntPhi.dest(), 1L)) return null;

        if (!(cbr.cond() instanceof Var condVar)) return null;
        ICmp icmp = findDefICmp(loop, condVar.name());
        if (icmp == null) return null;
        if (!isNeZeroOfVar(icmp, xNextOp.dest(), backedgeWhenTrue)) return null;
        if (isUsedOutsideLoop(blocks, loopLabel, xNextOp.dest())) return null;
        if (isUsedOutsideLoop(blocks, loopLabel, xPhi.dest())) return null;
        if (isUsedOutsideLoop(blocks, loopLabel, cntPhi.dest())) return null;
        if (loopHasSideEffectsOrExternalUses(blocks, loop, loopLabel, cntNextOp.dest())) return null;

        IrOperand x0Resolved = IrPassContext.resolve(x0, subst);
        if (x0Resolved instanceof IntConst ic) {
            int knownTripCount = Long.bitCount(xPhi.type().narrowUnsigned(ic.value()));
            ProfitabilityModel.LoopIdiomEstimate estimate = ProfitabilityModel.evaluateLoopIdiom("bitCount", knownTripCount);
            if (!estimate.profitable()) return null;
        }

        String intrinsic = "llvm.ctpop." + llvmType(xPhi.type());
        return rewriteWithCount(blocks, byLabel, pre, exit, loopLabel, preLabel, exitLabel, cntPhi, cnt0, cntNextOp, xPhi, x0, intrinsic, false, false, subst);
    }

    public static List<IrBlock> tryRecognizeShiftUntilZero(List<IrBlock> blocks, Map<String, IrBlock> byLabel,
                                                            IrBlock loop, IrBlock pre, IrBlock exit,
                                                            String loopLabel, String preLabel, String exitLabel,
                                                            CondBr cbr, boolean backedgeWhenTrue,
                                                            Map<String, IrOperand> subst) {
        IrPhi phiA = loop.phis().get(0);
        IrPhi phiB = loop.phis().get(1);
        List<IrBlock> r = tryRecognizeShiftUntilZeroAssign(blocks, byLabel, loop, pre, exit, loopLabel, preLabel, exitLabel, cbr, backedgeWhenTrue, subst, phiA, phiB);
        if (r != null) return r;
        return tryRecognizeShiftUntilZeroAssign(blocks, byLabel, loop, pre, exit, loopLabel, preLabel, exitLabel, cbr, backedgeWhenTrue, subst, phiB, phiA);
    }

    public static List<IrBlock> tryRecognizeShiftUntilZeroAssign(List<IrBlock> blocks, Map<String, IrBlock> byLabel,
                                                                  IrBlock loop, IrBlock pre, IrBlock exit,
                                                                  String loopLabel, String preLabel, String exitLabel,
                                                                  CondBr cbr, boolean backedgeWhenTrue,
                                                                  Map<String, IrOperand> subst,
                                                                  IrPhi xPhi, IrPhi cntPhi) {
        if (!xPhi.type().isIntLike || xPhi.type() == IrType.I1 || xPhi.type() == IrType.PTR) return null;
        if (!cntPhi.type().isIntLike || cntPhi.type() == IrType.PTR) return null;
        IrOperand x0 = incomingFrom(xPhi, preLabel);
        IrOperand xNextFromBackedge = incomingFrom(xPhi, loopLabel);
        IrOperand cnt0 = incomingFrom(cntPhi, preLabel);
        IrOperand cntNextFromBackedge = incomingFrom(cntPhi, loopLabel);
        if (x0 == null || xNextFromBackedge == null || cnt0 == null || cntNextFromBackedge == null) return null;
        if (!(xNextFromBackedge instanceof Var xNextVar) || !(cntNextFromBackedge instanceof Var cntNextVar)) return null;

        BinOp xNextOp = findDefBinOp(loop, xNextVar.name());
        if (xNextOp == null || xNextOp.type() != xPhi.type()) return null;
        boolean isLshr = xNextOp.op().equals("lshr");
        boolean isShl = xNextOp.op().equals("shl");
        if (!isLshr && !isShl) return null;
        if (!isVar(xNextOp.lhs(), xPhi.dest())) return null;
        if (!isConstInt(xNextOp.rhs(), 1L, xPhi.type())) return null;

        BinOp cntNextOp = findDefBinOp(loop, cntNextVar.name());
        if (cntNextOp == null || cntNextOp.type() != cntPhi.type()) return null;
        boolean cntAdd = isAddOfVarAndConst(cntNextOp, cntPhi.dest(), 1L);
        boolean cntSub = isSubOfVarAndConst(cntNextOp, cntPhi.dest(), 1L);
        if (!cntAdd && !cntSub) return null;

        if (!(cbr.cond() instanceof Var condVar)) return null;
        ICmp icmp = findDefICmp(loop, condVar.name());
        if (icmp == null) return null;
        if (!isNeZeroOfVar(icmp, xNextOp.dest(), backedgeWhenTrue)) return null;
        if (isUsedOutsideLoop(blocks, loopLabel, xNextOp.dest())) return null;
        if (isUsedOutsideLoop(blocks, loopLabel, xPhi.dest())) return null;
        if (isUsedOutsideLoop(blocks, loopLabel, cntPhi.dest())) return null;
        if (loopHasSideEffectsOrExternalUses(blocks, loop, loopLabel, cntNextOp.dest())) return null;

        IrOperand x0Resolved2 = IrPassContext.resolve(x0, subst);
        if (x0Resolved2 instanceof IntConst ic) {
            long v = xPhi.type().narrowUnsigned(ic.value());
            int bw = xPhi.type().bitWidth;
            int knownTripCount;
            if (isLshr) {
                knownTripCount = (v == 0) ? 1 : (64 - Long.numberOfLeadingZeros(v));
            } else {
                knownTripCount = (v == 0) ? 1 : (bw - Long.numberOfTrailingZeros(v));
            }
            String idiomKind = isLshr ? "numberOfLeadingZeros" : "numberOfTrailingZeros";
            ProfitabilityModel.LoopIdiomEstimate estimate = ProfitabilityModel.evaluateLoopIdiom(idiomKind, knownTripCount);
            if (!estimate.profitable()) return null;
        }

        String intrinsic = (isLshr ? "llvm.ctlz." : "llvm.cttz.") + llvmType(xPhi.type());
        return rewriteWithCount(blocks, byLabel, pre, exit, loopLabel, preLabel, exitLabel, cntPhi, cnt0, cntNextOp, xPhi, x0, intrinsic, true, cntSub, subst);
    }

    public static IrOperand incomingFrom(IrPhi phi, String predLabel) {
        for (IrIncoming in : phi.incomings()) {
            if (in.predLabel().equals(predLabel)) return in.value();
        }
        return null;
    }

    private static boolean loopHasSideEffectsOrExternalUses(List<IrBlock> blocks, IrBlock loop,
                                                            String loopLabel, String allowedExitDef) {
        for (IrInst inst : loop.instructions()) {
            if (!IrPassContext.isPure(inst)) return true;
            if (inst instanceof BinOp bo) {
                String op = bo.op();
                if (op.equals("sdiv") || op.equals("srem") || op.equals("udiv") || op.equals("urem")) {
                    return true;
                }
            }
            String dest = IrPassContext.destOf(inst);
            if (dest != null && !dest.equals(allowedExitDef) && isUsedOutsideLoop(blocks, loopLabel, dest)) {
                return true;
            }
        }
        return false;
    }

    public static BinOp findDefBinOp(IrBlock block, String name) {
        for (IrInst inst : block.instructions()) {
            if (inst instanceof BinOp b && b.dest().equals(name)) return b;
        }
        return null;
    }

    public static ICmp findDefICmp(IrBlock block, String name) {
        for (IrInst inst : block.instructions()) {
            if (inst instanceof ICmp c && c.dest().equals(name)) return c;
        }
        return null;
    }

    public static String varName(IrOperand op) {
        return op instanceof Var v ? v.name() : null;
    }

    public static boolean isVar(IrOperand op, String name) {
        return op instanceof Var v && v.name().equals(name);
    }

    public static boolean isConstInt(IrOperand op, long value, IrType type) {
        return op instanceof IntConst(long value1, IrType type1) && type1 == type && type1.narrowSigned(value1) == type.narrowSigned(value);
    }

    public static boolean isAddOfVarAndConst(BinOp op, String var, long c) {
        if (!op.op().equals("add")) return false;
        if (isVar(op.lhs(), var) && op.rhs() instanceof IntConst(long value, IrType type) && type.narrowSigned(value) == op.type().narrowSigned(c)) return true;
        if (isVar(op.rhs(), var) && op.lhs() instanceof IntConst(long value, IrType type) && type.narrowSigned(value) == op.type().narrowSigned(c)) return true;
        return false;
    }

    public static boolean isSubOfVarAndConst(BinOp op, String var, long c) {
        if (!op.op().equals("sub")) return false;
        return isVar(op.lhs(), var) && op.rhs() instanceof IntConst(long value, IrType type) && type.narrowSigned(value) == op.type().narrowSigned(c);
    }

    public static String matchDecOfPhi(IrOperand lhs, IrOperand rhs, String phiDest, IrType type, IrBlock loop) {
        String l = varName(lhs);
        String r = varName(rhs);
        if (l != null) {
            BinOp b = findDefBinOp(loop, l);
            if (b != null && isDecOfVar(b, phiDest, type)) return l;
        }
        if (r != null) {
            BinOp b = findDefBinOp(loop, r);
            if (b != null && isDecOfVar(b, phiDest, type)) return r;
        }
        return null;
    }

    public static boolean isDecOfVar(BinOp op, String var, IrType type) {
        if (op.type() != type) return false;
        if (op.op().equals("sub")) {
            return isVar(op.lhs(), var) && isConstInt(op.rhs(), 1L, type);
        }
        if (op.op().equals("add")) {
            if (isVar(op.lhs(), var) && isConstInt(op.rhs(), -1L, type)) return true;
            if (isVar(op.rhs(), var) && isConstInt(op.lhs(), -1L, type)) return true;
        }
        return false;
    }

    public static boolean isNeZeroOfVar(ICmp icmp, String varName, boolean backedgeWhenTrue) {
        IrOperand lhs = icmp.lhs();
        IrOperand rhs = icmp.rhs();
        boolean lhsIsVar = isVar(lhs, varName);
        boolean rhsIsVar = isVar(rhs, varName);
        boolean lhsIsZero = lhs instanceof IntConst(long value, IrType type) && type.narrowUnsigned(value) == 0L;
        boolean rhsIsZero = rhs instanceof IntConst(long value, IrType type) && type.narrowUnsigned(value) == 0L;
        if (!((lhsIsVar && rhsIsZero) || (rhsIsVar && lhsIsZero))) return false;
        String pred = icmp.pred();
        if (backedgeWhenTrue) {
            return pred.equals("ne");
        }
        return pred.equals("eq");
    }

    public static boolean isUsedOutsideLoop(List<IrBlock> blocks, String loopLabel, String name) {
        for (IrBlock b : blocks) {
            if (b.label().equals(loopLabel)) continue;
            for (IrPhi phi : b.phis()) {
                for (IrIncoming in : phi.incomings()) {
                    if (in.value() instanceof Var v && v.name().equals(name)) return true;
                }
            }
            for (IrInst inst : b.instructions()) {
                if (instUsesName(inst, name)) return true;
            }
            if (termUsesName(b.terminator(), name)) return true;
        }
        return false;
    }

    public static boolean instUsesName(IrInst inst, String name) {
        return switch (inst) {
            case BinOp b -> isVar(b.lhs(), name) || isVar(b.rhs(), name);
            case FNeg f -> isVar(f.operand(), name);
            case ICmp c -> isVar(c.lhs(), name) || isVar(c.rhs(), name);
            case FCmp c -> isVar(c.lhs(), name) || isVar(c.rhs(), name);
            case Cast c -> isVar(c.value(), name);
            case Select s -> isVar(s.cond(), name) || isVar(s.trueVal(), name) || isVar(s.falseVal(), name);
            case Gep g -> isVar(g.base(), name) || isVar(g.index(), name);
            case Load l -> isVar(l.addr(), name);
            case Store s -> isVar(s.value(), name) || isVar(s.addr(), name);
            case Call c -> {
                for (IrOperand a : c.args()) if (isVar(a, name)) yield true;
                yield false;
            }
            case Freeze f -> isVar(f.value(), name);
            case Alloca ignored -> false;
        };
    }

    public static boolean termUsesName(IrTerminator term, String name) {
        return switch (term) {
            case Ret r -> r.value() != null && isVar(r.value(), name);
            case CondBr c -> isVar(c.cond(), name);
            case Switch sw -> isVar(sw.value(), name);
            case Br ignored -> false;
            case Unreachable ignored -> false;
        };
    }

    public static String llvmType(IrType type) {
        return switch (type) {
            case I1 -> "i1";
            case I8 -> "i8";
            case I16 -> "i16";
            case I32 -> "i32";
            case I64 -> "i64";
            case PTR -> "ptr";
            case F32 -> "f32";
            case F64 -> "f64";
            case VOID -> "void";
        };
    }

    public static boolean preheaderGuaranteesNonZero(IrBlock pre, String preLabel, String loopLabel, String exitLabel, IrOperand x0,
                                                      List<IrBlock> blocks) {
        if (pre.terminator() instanceof CondBr(IrOperand cond, String trueTarget, String falseTarget)) {
            if (trueTarget.equals(exitLabel) && falseTarget.equals(loopLabel)
                    || trueTarget.equals(loopLabel) && falseTarget.equals(exitLabel)) {
                if (cond instanceof Var condVar) {
                    ICmp icmp = findDefICmp(pre, condVar.name());
                    if (icmp != null && isZeroCheckOn(icmp, x0)) {
                        if (icmp.pred().equals("ne")) {
                            return trueTarget.equals(loopLabel) && falseTarget.equals(exitLabel);
                        }
                        if (icmp.pred().equals("eq")) {
                            return trueTarget.equals(exitLabel) && falseTarget.equals(loopLabel);
                        }
                    }
                }
            }
            return false;
        }
        if (!(pre.terminator() instanceof Br(String target)) || !target.equals(loopLabel)) return false;
        String predLabel = null;
        for (IrBlock b : blocks) {
            switch (b.terminator()) {
                case Br b2 -> {
                    if (b2.target().equals(preLabel)) {
                        if (predLabel != null) return false;
                        predLabel = b.label();
                    }
                }
                case CondBr cb -> {
                    if (cb.trueTarget().equals(preLabel) || cb.falseTarget().equals(preLabel)) {
                        if (predLabel != null) return false;
                        predLabel = b.label();
                    }
                }
                case Switch sw -> {
                    boolean hitsPre = sw.defaultTarget().equals(preLabel);
                    if (!hitsPre) {
                        for (SwitchCase c : sw.cases()) {
                            if (c.target().equals(preLabel)) {
                                hitsPre = true;
                                break;
                            }
                        }
                    }
                    if (hitsPre) {
                        if (predLabel != null) return false;
                        predLabel = b.label();
                    }
                }
                case Ret ignored -> { }
                case Unreachable ignored -> { }
            }
        }
        if (predLabel == null) return false;
        IrBlock pred = null;
        for (IrBlock b : blocks) if (b.label().equals(predLabel)) { pred = b; break; }
        if (pred == null || !(pred.terminator() instanceof CondBr(
                IrOperand cond, String trueTarget, String falseTarget
        ))) return false;
        if (!(cond instanceof Var condVar)) return false;
        ICmp icmp = findDefICmp(pred, condVar.name());
        if (icmp == null || !isZeroCheckOn(icmp, x0)) return false;
        if (icmp.pred().equals("ne")) return trueTarget.equals(preLabel) && !falseTarget.equals(preLabel);
        if (icmp.pred().equals("eq")) return falseTarget.equals(preLabel) && !trueTarget.equals(preLabel);
        return false;
    }

    public static boolean isZeroCheckOn(ICmp icmp, IrOperand x0) {
        String xName = varName(x0);
        IrOperand lhs = icmp.lhs();
        IrOperand rhs = icmp.rhs();
        boolean lhsIsX = xName != null ? isVar(lhs, xName) : lhs.equals(x0);
        boolean rhsIsX = xName != null ? isVar(rhs, xName) : rhs.equals(x0);
        boolean lhsIsZero = lhs instanceof IntConst(long value, IrType type) && type.narrowUnsigned(value) == 0L;
        boolean rhsIsZero = rhs instanceof IntConst(long value, IrType type) && type.narrowUnsigned(value) == 0L;
        return (lhsIsX && rhsIsZero) || (rhsIsX && lhsIsZero);
    }

    public static IrOperand findExitZeroPathValue(IrBlock exit, String preLabel, String loopLabel,
                                                   String cntNextName, IrOperand fallback) {
        for (IrPhi phi : exit.phis()) {
            boolean usesCntNextFromLoop = false;
            IrOperand zeroVal = null;
            for (IrIncoming in : phi.incomings()) {
                if (in.predLabel().equals(loopLabel) && isVar(in.value(), cntNextName)) usesCntNextFromLoop = true;
                if (in.predLabel().equals(preLabel)) zeroVal = in.value();
            }
            if (usesCntNextFromLoop && zeroVal != null) return zeroVal;
        }
        return fallback;
    }

    public static List<IrBlock> rewriteWithCount(List<IrBlock> blocks, Map<String, IrBlock> byLabel,
                                                 IrBlock pre, IrBlock exit,
                                                  String loopLabel, String preLabel, String exitLabel,
                                                  IrPhi cntPhi, IrOperand cnt0, BinOp cntNextOp,
                                                  IrPhi xPhi, IrOperand x0,
                                                  String intrinsicName, boolean isShift, boolean cntSub,
                                                  Map<String, IrOperand> subst) {
        if (!(xPhi.type().isIntLike)) return null;
        Set<String> names = IrPassContext.collectNames(blocks);
        String base = cntNextOp.dest().startsWith("%") ? cntNextOp.dest() : "%" + cntNextOp.dest();
        String stem = base.replaceAll("[^%a-zA-Z0-9_.]", "");
        if (!stem.startsWith("%")) stem = "%" + stem;
        String ctName = IrPassContext.freshName(names, stem + ".ct");
        List<IrInst> newPreInsts = new ArrayList<>(pre.instructions());
        IrType xTy = xPhi.type();
        IrType cntTy = cntPhi.type();

        boolean preheaderIsCondGuard = (pre.terminator() instanceof CondBr)
                && preheaderGuaranteesNonZero(pre, preLabel, loopLabel, exitLabel, x0, blocks);
        boolean predGuardsNonZero = !(pre.terminator() instanceof CondBr)
                && preheaderGuaranteesNonZero(pre, preLabel, loopLabel, exitLabel, x0, blocks);

        if (pre.terminator() instanceof Br(String target)) {
            if (!target.equals(loopLabel)) return null;
        } else if (pre.terminator() instanceof CondBr) {
            if (!preheaderIsCondGuard) return null;
        } else {
            return null;
        }

        if (preheaderIsCondGuard) {
            IrOperand expectedZeroVal = null;
            boolean seenCountPhi = false;
            for (IrPhi phi : exit.phis()) {
                IrOperand loopVal = incomingFrom(phi, loopLabel);
                if (loopVal == null) continue;
                if (!isVar(loopVal, cntNextOp.dest())) return null;
                IrOperand preVal = incomingFrom(phi, preLabel);
                if (!seenCountPhi) {
                    expectedZeroVal = preVal;
                    seenCountPhi = true;
                } else if (preVal == null || !preVal.equals(expectedZeroVal)) {
                    return null;
                }
            }
        }

        IrOperand countVal;
        if (!isShift) {
            Call ctpop = new Call(ctName, xTy, intrinsicName, List.of(IrPassContext.resolve(x0, subst)));
            newPreInsts.add(ctpop);
            IrOperand ctpopVal = new Var(ctName, xTy);
            IrOperand ctAsCntTy = fitToType(newPreInsts, names, stem + ".ctc", ctpopVal, xTy, cntTy);
            String addName = IrPassContext.freshName(names, stem + ".add");
            newPreInsts.add(new BinOp(addName, "add", cntTy, IrPassContext.resolve(cnt0, subst), ctAsCntTy));
            IrOperand added = new Var(addName, cntTy);
            if (predGuardsNonZero) {
                countVal = added;
            } else if (preheaderIsCondGuard) {
                IrOperand zeroVal = findExitZeroPathValue(exit, preLabel, loopLabel, cntNextOp.dest(), IrPassContext.resolve(cnt0, subst));
                String cmpName = IrPassContext.freshName(names, stem + ".iszero");
                newPreInsts.add(new ICmp(cmpName, "eq", xTy, IrPassContext.resolve(x0, subst), new IntConst(0L, xTy)));
                String selName = IrPassContext.freshName(names, stem + ".sel");
                newPreInsts.add(new Select(selName, cntTy, new Var(cmpName, IrType.I1), zeroVal, added));
                countVal = new Var(selName, cntTy);
            } else {
                // Unguarded do-while runs once even when x0 is 0, returning cnt0 + 1
                String oneMoreName = IrPassContext.freshName(names, stem + ".z1");
                newPreInsts.add(new BinOp(oneMoreName, "add", cntTy, IrPassContext.resolve(cnt0, subst), new IntConst(1L, cntTy)));
                String cmpName = IrPassContext.freshName(names, stem + ".iszero");
                newPreInsts.add(new ICmp(cmpName, "eq", xTy, IrPassContext.resolve(x0, subst), new IntConst(0L, xTy)));
                String selName = IrPassContext.freshName(names, stem + ".sel");
                newPreInsts.add(new Select(selName, cntTy, new Var(cmpName, IrType.I1), new Var(oneMoreName, cntTy), added));
                countVal = new Var(selName, cntTy);
            }
        } else {
            boolean isShl = intrinsicName.startsWith("llvm.cttz.");
            String shiftName = IrPassContext.freshName(names, stem + ".sh");
            newPreInsts.add(new BinOp(shiftName, isShl ? "shl" : "lshr", xTy, IrPassContext.resolve(x0, subst), new IntConst(1L, xTy)));
            List<IrOperand> args = new ArrayList<>(2);
            args.add(new Var(shiftName, xTy));
            args.add(new IntConst(0L, IrType.I1));
            Call ct = new Call(ctName, xTy, intrinsicName, args);
            newPreInsts.add(ct);
            String bwName = IrPassContext.freshName(names, stem + ".bw");
            newPreInsts.add(new BinOp(bwName, "sub", xTy, new IntConst(xTy.bitWidth, xTy), new Var(ctName, xTy)));
            String plus1Name = IrPassContext.freshName(names, stem + ".p1");
            newPreInsts.add(new BinOp(plus1Name, "add", xTy, new Var(bwName, xTy), new IntConst(1L, xTy)));
            IrOperand bwVal = fitToType(newPreInsts, names, stem + ".bwc", new Var(plus1Name, xTy), xTy, cntTy);
            String combName = IrPassContext.freshName(names, stem + ".comb");
            if (cntSub) {
                newPreInsts.add(new BinOp(combName, "sub", cntTy, IrPassContext.resolve(cnt0, subst), bwVal));
            } else {
                newPreInsts.add(new BinOp(combName, "add", cntTy, IrPassContext.resolve(cnt0, subst), bwVal));
            }
            IrOperand added = new Var(combName, cntTy);
            if (predGuardsNonZero) {
                countVal = added;
            } else if (preheaderIsCondGuard) {
                IrOperand zeroVal = findExitZeroPathValue(exit, preLabel, loopLabel, cntNextOp.dest(), IrPassContext.resolve(cnt0, subst));
                String cmpName = IrPassContext.freshName(names, stem + ".iszero");
                newPreInsts.add(new ICmp(cmpName, "eq", xTy, IrPassContext.resolve(x0, subst), new IntConst(0L, xTy)));
                String selName = IrPassContext.freshName(names, stem + ".sel");
                newPreInsts.add(new Select(selName, cntTy, new Var(cmpName, IrType.I1), zeroVal, added));
                countVal = new Var(selName, cntTy);
            } else {
                countVal = added;
            }
        }

        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            if (b.label().equals(preLabel)) {
                out.add(new IrBlock(b.label(), b.phis(), newPreInsts, new Br(exitLabel)));
                continue;
            }
            if (b.label().equals(loopLabel)) {
                out.add(b);
                continue;
            }
            boolean changed = false;
            List<IrPhi> newPhis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                boolean phiChanged = false;
                boolean hasLoopCntNext = false;
                for (IrIncoming in : phi.incomings()) {
                    if (in.predLabel().equals(loopLabel) && isVar(in.value(), cntNextOp.dest())) {
                        hasLoopCntNext = true;
                        break;
                    }
                }
                if (hasLoopCntNext) {
                    List<IrIncoming> ins = new ArrayList<>();
                    ins.add(new IrIncoming(countVal, preLabel));
                    for (IrIncoming in : phi.incomings()) {
                        if (in.predLabel().equals(loopLabel) || in.predLabel().equals(preLabel)) continue;
                        ins.add(in);
                    }
                    newPhis.add(new IrPhi(phi.dest(), phi.type(), ins, phi.fastMathFlags()));
                    changed = true;
                    continue;
                }
                boolean hasPre = false;
                for (IrIncoming in : phi.incomings()) {
                    if (in.predLabel().equals(preLabel)) {
                        hasPre = true;
                        break;
                    }
                }
                List<IrIncoming> ins = new ArrayList<>(phi.incomings().size());
                for (IrIncoming in : phi.incomings()) {
                    IrOperand v = in.value();
                    if (isVar(v, cntNextOp.dest())) {
                        v = countVal;
                        phiChanged = true;
                    }
                    if (in.predLabel().equals(loopLabel)) {
                        phiChanged = true;
                        if (hasPre) {
                            continue;
                        }
                        ins.add(new IrIncoming(v, preLabel));
                        hasPre = true;
                    } else {
                        ins.add(new IrIncoming(v, in.predLabel()));
                    }
                }
                if (phiChanged) { changed = true; newPhis.add(new IrPhi(phi.dest(), phi.type(), ins, phi.fastMathFlags())); }
                else newPhis.add(phi);
            }
            List<IrInst> newInsts = b.instructions();
            boolean instChanged = false;
            for (IrInst inst : b.instructions()) { if (instUsesName(inst, cntNextOp.dest())) { instChanged = true; break; } }
            if (instChanged) {
                List<IrInst> ni = new ArrayList<>(b.instructions().size());
                for (IrInst inst : b.instructions()) ni.add(replaceUseInInst(inst, cntNextOp.dest(), countVal));
                newInsts = ni;
                changed = true;
            }
            IrTerminator term = b.terminator();
            if (termUsesName(term, cntNextOp.dest())) { term = replaceUseInTerm(term, cntNextOp.dest(), countVal); changed = true; }
            out.add(changed ? new IrBlock(b.label(), newPhis, newInsts, term) : b);
        }
        return out;
    }

    public static IrOperand fitToType(List<IrInst> insts, Set<String> names, String base, IrOperand val, IrType from, IrType to) {
        if (from == to) return val;
        String name = IrPassContext.freshName(names, base);
        String op;
        if (!from.isIntLike || !to.isIntLike) return val;
        if (from.bitWidth == to.bitWidth) {
            op = "bitcast";
        } else if (from.bitWidth < to.bitWidth) {
            op = "zext";
        } else {
            op = "trunc";
        }
        insts.add(new Cast(name, op, from, val, to));
        return new Var(name, to);
    }

    public static IrInst replaceUseInInst(IrInst inst, String name, IrOperand repl) {
        return switch (inst) {
            case BinOp b -> new BinOp(b.dest(), b.op(), b.type(), replIf(b.lhs(), name, repl), replIf(b.rhs(), name, repl), b.flags());
            case FNeg f -> new FNeg(f.dest(), f.type(), replIf(f.operand(), name, repl), f.fastMathFlags());
            case ICmp c -> new ICmp(c.dest(), c.pred(), c.type(), replIf(c.lhs(), name, repl), replIf(c.rhs(), name, repl), c.flags());
            case FCmp c -> new FCmp(c.dest(), c.pred(), c.type(), replIf(c.lhs(), name, repl), replIf(c.rhs(), name, repl), c.fastMathFlags());
            case Cast c -> new Cast(c.dest(), c.op(), c.srcType(), replIf(c.value(), name, repl), c.dstType(), c.flags());
            case Select s -> new Select(s.dest(), s.type(), replIf(s.cond(), name, repl), replIf(s.trueVal(), name, repl), replIf(s.falseVal(), name, repl), s.fastMathFlags());
            case Gep g -> new Gep(g.dest(), g.strideBytes(), replIf(g.base(), name, repl), replIf(g.index(), name, repl), g.flags());
            case Load l -> new Load(l.dest(), l.type(), replIf(l.addr(), name, repl), l.isVolatile(), l.ordering(), l.align());
            case Store s -> new Store(s.type(), replIf(s.value(), name, repl), replIf(s.addr(), name, repl), s.isVolatile(), s.ordering(), s.align());
            case Call c -> {
                List<IrOperand> args = new ArrayList<>(c.args().size());
                for (IrOperand a : c.args()) args.add(replIf(a, name, repl));
                yield new Call(c.dest(), c.retType(), c.callee(), args, c.fastMathFlags(), c.tailKind());
            }
            case Freeze f -> new Freeze(f.dest(), f.type(), replIf(f.value(), name, repl));
            case Alloca a -> a;
        };
    }

    public static IrTerminator replaceUseInTerm(IrTerminator term, String name, IrOperand repl) {
        return switch (term) {
            case Ret r -> r.value() == null ? r : new Ret(r.type(), replIf(r.value(), name, repl));
            case CondBr c -> new CondBr(replIf(c.cond(), name, repl), c.trueTarget(), c.falseTarget());
            case Switch sw -> new Switch(sw.type(), replIf(sw.value(), name, repl), sw.defaultTarget(), sw.cases());
            case Br b -> b;
            case Unreachable u -> u;
        };
    }

    public static IrOperand replIf(IrOperand op, String name, IrOperand repl) {
        return isVar(op, name) ? repl : op;
    }
}
