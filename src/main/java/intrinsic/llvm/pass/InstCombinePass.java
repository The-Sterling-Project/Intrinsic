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
 * The instruction combining and algebraic simplification logic comes from
 * llvm/lib/Transforms/InstCombine/InstructionCombining.cpp,
 * llvm/lib/Transforms/InstCombine/InstCombineAddSub.cpp,
 * llvm/lib/Transforms/InstCombine/InstCombineAndOrXor.cpp,
 * llvm/lib/Transforms/InstCombine/InstCombineMulDivRem.cpp,
 * llvm/lib/Transforms/InstCombine/InstCombineShifts.cpp,
 * llvm/lib/Transforms/InstCombine/InstCombineCasts.cpp,
 * llvm/lib/Transforms/InstCombine/InstCombineSelect.cpp, and
 * llvm/lib/Transforms/InstCombine/InstCombineCompares.cpp.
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
import intrinsic.llvm.LlvmIr.FloatConst;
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
import intrinsic.llvm.LlvmIr.NullPtr;
import intrinsic.llvm.LlvmIr.OpFlags;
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

public final class InstCombinePass implements IrPass {
    private static final int MAX_ITERATIONS = 4;

    @Override
    public List<IrBlock> run(List<IrBlock> blocks, IrPassContext ctx) {
        return combine(blocks, ctx.subst());
    }

    public static List<IrBlock> combine(List<IrBlock> blocks, Map<String, IrOperand> subst) {
        if (blocks.isEmpty()) {
            return blocks;
        }
        List<IrBlock> cur = blocks;
        for (int iter = 0; iter < MAX_ITERATIONS; iter++) {
            List<IrBlock> next = runOnce(cur, subst);
            if (next.equals(cur)) {
                return next;
            }
            cur = next;
        }
        return resolveAllBlocks(cur, subst);
    }

    private static List<IrBlock> runOnce(List<IrBlock> blocks, Map<String, IrOperand> subst) {
        Map<String, IrInst> defs = collectDefs(blocks);
        List<IrBlock> out = new ArrayList<>(blocks.size());
        boolean changed = false;
        for (IrBlock b : blocks) {
            List<IrPhi> phis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                List<IrIncoming> incomings = new ArrayList<>(phi.incomings().size());
                for (IrIncoming in : phi.incomings()) {
                    incomings.add(new IrIncoming(IrPassContext.resolve(in.value(), subst), in.predLabel()));
                }
                phis.add(new IrPhi(phi.dest(), phi.type(), incomings, phi.fastMathFlags()));
            }

            List<IrInst> insts = new ArrayList<>(b.instructions().size());
            for (IrInst inst : b.instructions()) {
                IrInst resolved = resolveInst(inst, subst);
                IrOperand replacement = tryReplace(resolved, defs, subst);
                if (replacement != null && !IrPassContext.isSelfRef(replacement, IrPassContext.destOf(resolved))) {
                    String dest = IrPassContext.destOf(resolved);
                    if (dest != null) {
                        subst.put(dest, replacement);
                        changed = true;
                        continue;
                    }
                }
                IrInst combined = tryCombine(resolved, defs, subst);
                if (combined != null) {
                    changed = changed || !combined.equals(resolved);
                    insts.add(combined);
                } else {
                    insts.add(resolved);
                }
            }

            IrTerminator term = simplifyTerm(b.terminator(), subst);
            if (!phis.equals(b.phis()) || !insts.equals(b.instructions()) || !term.equals(b.terminator())) {
                changed = true;
            }
            out.add(new IrBlock(b.label(), phis, insts, term));
        }
        return changed ? out : blocks;
    }

    private static Map<String, IrInst> collectDefs(List<IrBlock> blocks) {
        Map<String, IrInst> defs = new HashMap<>();
        for (IrBlock b : blocks) {
            for (IrInst inst : b.instructions()) {
                String d = IrPassContext.destOf(inst);
                if (d != null) {
                    defs.put(d, inst);
                }
            }
        }
        return defs;
    }

    private static IrOperand tryReplace(IrInst inst, Map<String, IrInst> defs, Map<String, IrOperand> subst) {
        return switch (inst) {
            case BinOp b -> simplifyBinOpToOperand(b, defs, subst);
            case ICmp c -> simplifyICmpToOperand(c);
            case FCmp c -> simplifyFCmpToOperand(c);
            case Cast c -> simplifyCastToOperand(c, defs, subst);
            case Select s -> simplifySelectToOperand(s);
            case FNeg f -> simplifyFNegToOperand(f, defs, subst);
            case Freeze f -> (f.value() instanceof IntConst || f.value() instanceof FloatConst || f.value() instanceof NullPtr) ? f.value() : null;
            case Gep g -> (g.index() instanceof IntConst ic && isZero(ic)) ? g.base() : null;
            default -> null;
        };
    }

    private static IrInst tryCombine(IrInst inst, Map<String, IrInst> defs, Map<String, IrOperand> subst) {
        return switch (inst) {
            case BinOp b -> combineBinOp(b, defs, subst);
            case ICmp c -> combineICmp(c, defs, subst);
            case FCmp c -> combineFCmp(c);
            case Cast c -> combineCast(c, defs, subst);
            case Select s -> combineSelect(s, defs, subst);
            case FNeg f -> combineFNeg(f, defs, subst);
            default -> inst;
        };
    }

    private static IrOperand simplifyBinOpToOperand(BinOp b, Map<String, IrInst> defs, Map<String, IrOperand> subst) {
        String op = b.op();
        IrOperand lhs = b.lhs();
        IrOperand rhs = b.rhs();
        IrType ty = b.type();
        if (!ty.isIntLike) {
            return null;
        }
        if (op.equals("sub") && lhs instanceof IntConst lc && isZero(lc) && rhs instanceof Var rv) {
            IrInst def = resolveDef(rv, defs, subst);
            if (def instanceof BinOp inner && inner.op().equals("sub") && inner.type() == ty
                    && inner.lhs() instanceof IntConst ilc && isZero(ilc)) {
                return inner.rhs();
            }
        }
        if (rhs instanceof IntConst rc) {
            long rv = ty.narrowUnsigned(rc.value());
            if (rv == 0L && (op.equals("add") || op.equals("sub") || op.equals("or") || op.equals("xor")
                    || op.equals("shl") || op.equals("lshr") || op.equals("ashr"))) {
                return lhs;
            }
            if (rv == 0L && (op.equals("mul") || op.equals("and"))) {
                return new IntConst(0L, ty);
            }
            if (rv == 1L && (op.equals("mul") || op.equals("udiv") || (op.equals("sdiv") && ty != IrType.I1))) {
                return lhs;
            }
            if (rv == 1L && (op.equals("urem") || (op.equals("srem") && ty != IrType.I1))) {
                return new IntConst(0L, ty);
            }
            if (rv == ty.unsignedMask()) {
                if (op.equals("and")) return lhs;
                if (op.equals("or")) return new IntConst(normalize(ty, rv), ty);
            }
        }
        if (lhs instanceof IntConst lc) {
            long lv = ty.narrowUnsigned(lc.value());
            if (lv == 0L && (op.equals("add") || op.equals("or") || op.equals("xor"))) {
                return rhs;
            }
            if (lv == 0L && (op.equals("mul") || op.equals("and") || op.equals("shl") || op.equals("lshr") || op.equals("ashr"))) {
                return new IntConst(0L, ty);
            }
            if (lv == 1L && op.equals("mul")) {
                return rhs;
            }
            if (lv == ty.unsignedMask()) {
                if (op.equals("and")) return rhs;
                if (op.equals("or")) return new IntConst(normalize(ty, lv), ty);
            }
        }
        if (sameValue(lhs, rhs)) {
            if (op.equals("sub") || op.equals("xor") || op.equals("urem") || op.equals("srem")) return new IntConst(0L, ty);
            if (op.equals("and") || op.equals("or")) return lhs;
            if ((op.equals("udiv") || (op.equals("sdiv") && ty != IrType.I1))) return new IntConst(normalize(ty, 1L), ty);
        }
        return null;
    }

    private static IrInst combineBinOp(BinOp b, Map<String, IrInst> defs, Map<String, IrOperand> subst) {
        String op = b.op();
        IrOperand lhs = b.lhs();
        IrOperand rhs = b.rhs();
        IrType ty = b.type();

        if (ty.isIntLike && isCommutative(op) && shouldSwapOperands(lhs, rhs)) {
            return new BinOp(b.dest(), op, ty, rhs, lhs, b.flags());
        }

        if (ty.isIntLike && rhs instanceof IntConst rc) {
            long rv = ty.narrowUnsigned(rc.value());
            // mul by power of two -> shl
            if (op.equals("mul")) {
                int shift = exactLog2(rv, ty.bitWidth);
                if (shift > 0) {
                    int shlFlags = (shift == ty.bitWidth - 1) ? (b.flags() & ~OpFlags.NSW) : b.flags();
                    return new BinOp(b.dest(), "shl", ty, lhs, new IntConst(shift, ty), shlFlags);
                }
            }
            // unsigned div/rem by power of two
            if (op.equals("udiv")) {
                int shift = exactLog2(rv, ty.bitWidth);
                if (shift > 0) {
                    return new BinOp(b.dest(), "lshr", ty, lhs, new IntConst(shift, ty), b.flags());
                }
            }
            if (op.equals("urem")) {
                int shift = exactLog2(rv, ty.bitWidth);
                if (shift > 0) {
                    long mask = shift == ty.bitWidth ? ty.unsignedMask() : ((1L << shift) - 1L);
                    return new BinOp(b.dest(), "and", ty, lhs, new IntConst(normalize(ty, mask), ty), b.flags());
                }
            }
            // (x & C1) & C2 -> x & (C1&C2) and similar for or/xor
            if ((op.equals("and") || op.equals("or") || op.equals("xor")) && lhs instanceof Var lv) {
                IrInst def = resolveDef(lv, defs, subst);
                if (def instanceof BinOp inner && inner.op().equals(op) && inner.type() == ty && inner.rhs() instanceof IntConst ic2) {
                    long c2 = ty.narrowUnsigned(ic2.value());
                    long folded = switch (op) {
                        case "and" -> rv & c2;
                        case "or" -> rv | c2;
                        case "xor" -> rv ^ c2;
                        default -> rv;
                    };
                    int combinedFlags = op.equals("or")
                            ? (b.flags() & inner.flags() & OpFlags.DISJOINT)
                            : OpFlags.NONE;
                    return new BinOp(b.dest(), op, ty, inner.lhs(), new IntConst(normalize(ty, folded), ty), combinedFlags);
                }
            }
            // (x << c) lshr c -> and x, mask
            if (op.equals("lshr") && lhs instanceof Var lv) {
                IrInst def = resolveDef(lv, defs, subst);
                if (def instanceof BinOp inner && inner.op().equals("shl") && inner.type() == ty && inner.rhs() instanceof IntConst ic2) {
                    long c = ty.narrowUnsigned(ic2.value());
                    if (c > 0 && c < ty.bitWidth && c == rv) {
                        long mask = c == 0 ? ty.unsignedMask() : (ty.unsignedMask() >>> (int) c);
                        return new BinOp(b.dest(), "and", ty, inner.lhs(), new IntConst(normalize(ty, mask), ty), OpFlags.NONE);
                    }
                }
            }
            // (x << C1) << C2 / (x lshr C1) lshr C2 / (x ashr C1) ashr C2
            if ((op.equals("shl") || op.equals("lshr") || op.equals("ashr")) && lhs instanceof Var lv) {
                IrInst def = resolveDef(lv, defs, subst);
                if (def instanceof BinOp inner && inner.op().equals(op) && inner.type() == ty && inner.rhs() instanceof IntConst ic2) {
                    long c1 = ty.narrowUnsigned(ic2.value());
                    long c2 = rv;
                    if (Long.compareUnsigned(c1, ty.bitWidth) < 0 && Long.compareUnsigned(c2, ty.bitWidth) < 0) {
                        long sum = c1 + c2;
                        if (sum >= 0 && sum < ty.bitWidth) {
                            return new BinOp(b.dest(), op, ty, inner.lhs(), new IntConst(sum, ty), b.flags() & inner.flags());
                        }
                    }
                }
            }
            // add (add x, C1), C2 -> add x, (C1+C2)
            if ((op.equals("add") || op.equals("mul")) && lhs instanceof Var lv) {
                IrInst def = resolveDef(lv, defs, subst);
                if (def instanceof BinOp inner && inner.op().equals(op) && inner.type() == ty && inner.rhs() instanceof IntConst ic2) {
                    long c2 = ty.narrowUnsigned(ic2.value());
                    long folded = op.equals("add") ? (rv + c2) : (rv * c2);
                    int safeFlags = b.flags() & ~(OpFlags.NSW | OpFlags.NUW);
                    return new BinOp(b.dest(), op, ty, inner.lhs(), new IntConst(normalize(ty, folded), ty), safeFlags);
                }
            }
            // sub (sub x, C1), C2 -> sub x, (C1+C2)
            if (op.equals("sub") && lhs instanceof Var lv) {
                IrInst def = resolveDef(lv, defs, subst);
                if (def instanceof BinOp inner && inner.op().equals("sub") && inner.type() == ty && inner.rhs() instanceof IntConst ic2) {
                    long c2 = ty.narrowUnsigned(ic2.value());
                    int safeFlags = b.flags() & ~(OpFlags.NSW | OpFlags.NUW);
                    return new BinOp(b.dest(), "sub", ty, inner.lhs(), new IntConst(normalize(ty, rv + c2), ty), safeFlags);
                }
                if (def instanceof BinOp inner && inner.op().equals("add") && inner.type() == ty && inner.rhs() instanceof IntConst ic2) {
                    long c2 = ty.narrowUnsigned(ic2.value());
                    int safeFlags = b.flags() & ~(OpFlags.NSW | OpFlags.NUW);
                    return new BinOp(b.dest(), "add", ty, inner.lhs(), new IntConst(normalize(ty, c2 - rv), ty), safeFlags);
                }
            }
        }



        return b;
    }


    private static IrOperand simplifyICmpToOperand(ICmp c) {
        IrOperand lhs = c.lhs();
        IrOperand rhs = c.rhs();
        if (sameValue(lhs, rhs)) {
            boolean res = switch (c.pred()) {
                case "eq", "uge", "ule", "sge", "sle" -> true;
                case "ne", "ugt", "ult", "sgt", "slt" -> false;
                default -> false;
            };
            return new IntConst(res ? 1L : 0L, IrType.I1);
        }
        if (lhs instanceof IntConst l && rhs instanceof IntConst r) {
            boolean res = FoldAndPropagatePass.evalICmp(c.pred(), c.type(), l.value(), r.value());
            return new IntConst(res ? 1L : 0L, IrType.I1);
        }
        if (c.type() == IrType.I1 && rhs instanceof IntConst rc) {
            long rv = rc.value() & 1L;
            if ((c.pred().equals("eq") && rv == 1L) || (c.pred().equals("ne") && rv == 0L)) {
                return lhs;
            }
        }
        return null;
    }

    private static IrInst combineICmp(ICmp c, Map<String, IrInst> defs, Map<String, IrOperand> subst) {
        IrOperand lhs = c.lhs();
        IrOperand rhs = c.rhs();

        // canonicalize: put constant on right
        if (lhs instanceof IntConst && !(rhs instanceof IntConst)) {
            String swapped = swapPredicate(c.pred());
            if (swapped != null) {
                return new ICmp(c.dest(), swapped, c.type(), rhs, lhs, c.flags());
            }
        }

        if (c.type() == IrType.I1 && rhs instanceof IntConst rc) {
            long rv = rc.value() & 1L;
            if ((c.pred().equals("eq") && rv == 0L) || (c.pred().equals("ne") && rv == 1L)) {
                return new BinOp(c.dest(), "xor", IrType.I1, lhs, new IntConst(1L, IrType.I1));
            }
        }

        if (isEqualityOrUnsignedPred(c.pred()) && lhs instanceof Var lv && rhs instanceof Var rv2) {
            IrInst ldef = resolveDef(lv, defs, subst);
            IrInst rdef = resolveDef(rv2, defs, subst);
            if (ldef instanceof Cast lc && rdef instanceof Cast rc2
                    && lc.op().equals("zext") && rc2.op().equals("zext")
                    && lc.srcType() == rc2.srcType()) {
                return new ICmp(c.dest(), c.pred(), lc.srcType(), lc.value(), rc2.value(), c.flags() & ~OpFlags.SAMESIGN);
            }
        }

        return c;
    }

    private static IrOperand simplifyFCmpToOperand(FCmp c) {
        if (c.lhs() instanceof FloatConst l && c.rhs() instanceof FloatConst r) {
            boolean res = FoldAndPropagatePass.evalFCmp(c.pred(), c.type(), l.value(), r.value());
            return new IntConst(res ? 1L : 0L, IrType.I1);
        }
        return null;
    }

    private static IrInst combineFCmp(FCmp c) {
        IrOperand lhs = c.lhs();
        IrOperand rhs = c.rhs();
        if (lhs instanceof FloatConst && !(rhs instanceof FloatConst)) {
            String swapped = swapFcmpPredicate(c.pred());
            if (swapped != null) {
                return new FCmp(c.dest(), swapped, c.type(), rhs, lhs, c.fastMathFlags());
            }
        }
        return c;
    }

    private static IrOperand simplifyCastToOperand(Cast c, Map<String, IrInst> defs, Map<String, IrOperand> subst) {
        if (c.srcType() == c.dstType() && isIdentityCast(c.op())) {
            return c.value();
        }
        if (c.value() instanceof IntConst ic) {
            IrOperand folded = FoldAndPropagatePass.tryFoldIntCast(c.op(), c.srcType(), ic.value(), c.dstType());
            if (folded != null) return folded;
        }
        // cast of cast collapse
        if (c.value() instanceof Var v) {
            IrInst def = resolveDef(v, defs, subst);
            if (def instanceof Cast inner) {
                IrOperand collapsed = collapseCast(c.op(), c.srcType(), c.dstType(), inner);
                if (collapsed != null) return collapsed;
            }
        }
        return null;
    }

    private static IrInst combineCast(Cast c, Map<String, IrInst> defs, Map<String, IrOperand> subst) {
        if (c.value() instanceof Var v) {
            IrInst def = resolveDef(v, defs, subst);
            if (def instanceof Cast inner) {
                // trunc(trunc(x)) -> trunc(x), sext(sext(x))->sext(x), zext(zext(x))->zext(x)
                if (c.op().equals(inner.op()) && (c.op().equals("trunc") || c.op().equals("zext") || c.op().equals("sext"))) {
                    int flags = c.op().equals("trunc")
                            ? (c.flags() & inner.flags())
                            : (c.op().equals("zext") ? (c.flags() & ~OpFlags.NNEG) : c.flags());
                    return new Cast(c.dest(), c.op(), inner.srcType(), inner.value(), c.dstType(), flags);
                }
                // zext(trunc(x)) or sext(trunc(x)) can be narrowed when inner trunc is from same-or-wider? skip for safety
                // bitcast(bitcast(x)) -> bitcast(x)
                if (c.op().equals("bitcast") && inner.op().equals("bitcast") && c.dstType() == inner.srcType()) {
                    return new Cast(c.dest(), "bitcast", inner.srcType(), inner.value(), c.dstType(), c.flags());
                }
                // trunc(zext(x)) / trunc(sext(x)) -> trunc(x) when dst smaller than middle or just direct
                if (c.op().equals("trunc") && (inner.op().equals("zext") || inner.op().equals("sext") || inner.op().equals("trunc"))) {
                    if (c.dstType().bitWidth <= inner.srcType().bitWidth) {
                        int flags = inner.op().equals("trunc")
                                ? (c.flags() & inner.flags())
                                : (inner.op().equals("zext") ? (c.flags() & ~OpFlags.NSW) : OpFlags.NONE);
                        return new Cast(c.dest(), "trunc", inner.srcType(), inner.value(), c.dstType(), flags);
                    }
                    if (inner.op().equals("zext")) {
                        return new Cast(c.dest(), "zext", inner.srcType(), inner.value(), c.dstType(), OpFlags.NONE);
                    }
                    if (inner.op().equals("sext")) {
                        return new Cast(c.dest(), "sext", inner.srcType(), inner.value(), c.dstType(), OpFlags.NONE);
                    }
                }
                if (c.op().equals("zext") && inner.op().equals("zext")) {
                    return new Cast(c.dest(), "zext", inner.srcType(), inner.value(), c.dstType(), c.flags() & ~OpFlags.NNEG);
                }
                if (c.op().equals("sext") && inner.op().equals("sext")) {
                    return new Cast(c.dest(), "sext", inner.srcType(), inner.value(), c.dstType(), c.flags());
                }
            }
        }
        return c;
    }

    private static IrOperand collapseCast(String op, IrType srcType, IrType dstType, Cast inner) {
        if (op.equals(inner.op()) && (op.equals("trunc") || op.equals("zext") || op.equals("sext"))) {
            // Can't return an inst as operand here; let combineCast handle.
            return null;
        }
        if (op.equals("bitcast") && inner.op().equals("bitcast") && dstType == inner.srcType()) {
            return inner.value();
        }
        return null;
    }

    private static IrOperand simplifySelectToOperand(Select s) {
        if (sameValue(s.trueVal(), s.falseVal())) {
            return s.trueVal();
        }
        if (s.cond() instanceof IntConst ic) {
            return (ic.value() & 1L) != 0L ? s.trueVal() : s.falseVal();
        }
        // select i1 %c, i1 true, i1 false -> %c
        if (s.type() == IrType.I1 && s.trueVal() instanceof IntConst tv && s.falseVal() instanceof IntConst fv) {
            boolean t = (tv.value() & 1L) != 0L;
            boolean f = (fv.value() & 1L) != 0L;
            if (t && !f) return s.cond();
            // select %c, false, true -> xor %c, 1 (needs inst) handled in combine
        }
        return null;
    }

    private static IrInst combineSelect(Select s, Map<String, IrInst> defs, Map<String, IrOperand> subst) {
        // select i1 %c, i1 false, i1 true -> xor %c, 1  (represented as binop; but select returns inst)
        if (s.type() == IrType.I1 && s.trueVal() instanceof IntConst tv && s.falseVal() instanceof IntConst fv) {
            boolean t = (tv.value() & 1L) != 0L;
            boolean f = (fv.value() & 1L) != 0L;
            if (!t && f) {
                return new BinOp(s.dest(), "xor", IrType.I1, s.cond(), new IntConst(1L, IrType.I1));
            }
        }

        // select %c, %x, %x handled by simplifySelectToOperand
        // select with inverted condition pattern: select (xor c,1), a, b -> select c, b, a
        if (s.cond() instanceof Var cv) {
            IrInst def = resolveDef(cv, defs, subst);
            if (def instanceof BinOp bo && bo.op().equals("xor") && bo.type() == IrType.I1) {
                if (bo.rhs() instanceof IntConst one && (one.value() & 1L) == 1L) {
                    return new Select(s.dest(), s.type(), bo.lhs(), s.falseVal(), s.trueVal(), s.fastMathFlags());
                }
                if (bo.lhs() instanceof IntConst one && (one.value() & 1L) == 1L) {
                    return new Select(s.dest(), s.type(), bo.rhs(), s.falseVal(), s.trueVal(), s.fastMathFlags());
                }
            }
        }
        return s;
    }

    private static IrOperand simplifyFNegToOperand(FNeg f, Map<String, IrInst> defs, Map<String, IrOperand> subst) {
        if (f.operand() instanceof FloatConst fc) {
            double neg = f.type() == IrType.F32 ? -(float) fc.value() : -fc.value();
            return new FloatConst(neg, f.type());
        }
        // fneg(fneg(x)) -> x
        if (f.operand() instanceof Var v) {
            IrInst def = resolveDef(v, defs, subst);
            if (def instanceof FNeg inner) {
                return inner.operand();
            }
        }
        return null;
    }

    private static IrInst combineFNeg(FNeg f, Map<String, IrInst> defs, Map<String, IrOperand> subst) {
        if (FastMath.has(f.fastMathFlags(), FastMath.NSZ) && f.operand() instanceof Var v) {
            IrInst def = resolveDef(v, defs, subst);
            if (def instanceof BinOp bo && bo.op().equals("fsub") && bo.type() == f.type()) {
                return new BinOp(f.dest(), "fsub", f.type(), bo.rhs(), bo.lhs(), bo.flags());
            }
        }
        return f;
    }

    private static List<IrBlock> resolveAllBlocks(List<IrBlock> blocks, Map<String, IrOperand> subst) {
        if (subst == null || subst.isEmpty()) {
            return blocks;
        }
        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            List<IrPhi> phis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                List<IrIncoming> incomings = new ArrayList<>(phi.incomings().size());
                for (IrIncoming in : phi.incomings()) {
                    incomings.add(new IrIncoming(r(in.value(), subst), in.predLabel()));
                }
                phis.add(new IrPhi(phi.dest(), phi.type(), incomings, phi.fastMathFlags()));
            }
            List<IrInst> insts = new ArrayList<>(b.instructions().size());
            for (IrInst inst : b.instructions()) {
                insts.add(resolveInst(inst, subst));
            }
            out.add(new IrBlock(b.label(), phis, insts, simplifyTerm(b.terminator(), subst)));
        }
        return out;
    }

    private static IrInst resolveInst(IrInst inst, Map<String, IrOperand> subst) {
        if (subst.isEmpty()) return inst;
        return switch (inst) {
            case BinOp b -> new BinOp(b.dest(), b.op(), b.type(), r(b.lhs(), subst), r(b.rhs(), subst), b.flags());
            case FNeg f -> new FNeg(f.dest(), f.type(), r(f.operand(), subst), f.fastMathFlags());
            case ICmp c -> new ICmp(c.dest(), c.pred(), c.type(), r(c.lhs(), subst), r(c.rhs(), subst), c.flags());
            case FCmp c -> new FCmp(c.dest(), c.pred(), c.type(), r(c.lhs(), subst), r(c.rhs(), subst), c.fastMathFlags());
            case Cast c -> new Cast(c.dest(), c.op(), c.srcType(), r(c.value(), subst), c.dstType(), c.flags());
            case Select s -> new Select(s.dest(), s.type(), r(s.cond(), subst), r(s.trueVal(), subst), r(s.falseVal(), subst), s.fastMathFlags());
            case Gep g -> new Gep(g.dest(), g.strideBytes(), r(g.base(), subst), r(g.index(), subst), g.flags());
            case Load ld -> new Load(ld.dest(), ld.type(), r(ld.addr(), subst), ld.isVolatile(), ld.ordering(), ld.align());
            case Store st -> new Store(st.type(), r(st.value(), subst), r(st.addr(), subst), st.isVolatile(), st.ordering(), st.align());
            case Call c -> {
                List<IrOperand> args = new ArrayList<>(c.args().size());
                for (IrOperand a : c.args()) args.add(r(a, subst));
                yield new Call(c.dest(), c.retType(), c.callee(), args, c.fastMathFlags(), c.tailKind());
            }
            case Freeze f -> new Freeze(f.dest(), f.type(), r(f.value(), subst));
            case Alloca a -> a;
        };
    }

    private static IrTerminator simplifyTerm(IrTerminator term, Map<String, IrOperand> subst) {
        if (subst.isEmpty()) return term;
        return switch (term) {
            case Ret ret -> ret.value() == null ? ret : new Ret(ret.type(), r(ret.value(), subst));
            case CondBr br -> {
                IrOperand cond = r(br.cond(), subst);
                if (cond instanceof IntConst ic) {
                    yield new Br((ic.value() & 1L) != 0L ? br.trueTarget() : br.falseTarget());
                }
                if (br.trueTarget().equals(br.falseTarget())) {
                    yield new Br(br.trueTarget());
                }
                yield new CondBr(cond, br.trueTarget(), br.falseTarget());
            }
            case Switch sw -> {
                IrOperand val = r(sw.value(), subst);
                if (sw.cases().isEmpty()) {
                    yield new Br(sw.defaultTarget());
                }
                if (val instanceof IntConst ic) {
                    long key = sw.type().narrowUnsigned(ic.value());
                    String target = sw.defaultTarget();
                    for (SwitchCase c : sw.cases()) {
                        if (sw.type().narrowUnsigned(c.value()) == key) {
                            target = c.target();
                            break;
                        }
                    }
                    yield new Br(target);
                }
                yield new Switch(sw.type(), val, sw.defaultTarget(), sw.cases());
            }
            case Br b -> b;
            case Unreachable u -> u;
        };
    }

    private static IrInst resolveDef(Var v, Map<String, IrInst> defs, Map<String, IrOperand> subst) {
        IrOperand resolved = IrPassContext.resolve(v, subst);
        if (resolved instanceof Var rv) {
            return defs.get(rv.name());
        }
        return null;
    }

    private static IrOperand r(IrOperand op, Map<String, IrOperand> subst) {
        return IrPassContext.resolve(op, subst);
    }

    private static boolean sameValue(IrOperand a, IrOperand b) {
        if (a.equals(b)) return true;
        if (a instanceof IntConst ia && b instanceof IntConst ib) {
            return ia.type() == ib.type() && ia.type().narrowUnsigned(ia.value()) == ib.type().narrowUnsigned(ib.value());
        }
        return false;
    }

    private static boolean isZero(IntConst c) {
        return c.type().narrowUnsigned(c.value()) == 0L;
    }

    private static long normalize(IrType type, long v) {
        return type.isWideInt() ? v : type.narrowSigned(v);
    }

    private static boolean isIdentityCast(String op) {
        return FoldAndPropagatePass.isIdentityCast(op);
    }

    private static boolean isCommutative(String op) {
        return switch (op) {
            case "add", "mul", "and", "or", "xor" -> true;
            default -> false;
        };
    }

    private static boolean shouldSwapOperands(IrOperand lhs, IrOperand rhs) {
        if (lhs instanceof IntConst && !(rhs instanceof IntConst)) {
            return true;
        }
        if (lhs instanceof Var lv && rhs instanceof Var rv) {
            return lv.name().compareTo(rv.name()) > 0;
        }
        return false;
    }

    private static int exactLog2(long v, int bitWidth) {
        long u = bitWidth == 64 ? v : (v & ((1L << bitWidth) - 1L));
        if (u <= 0) return -1;
        if ((u & (u - 1L)) != 0L) return -1;
        return Long.numberOfTrailingZeros(u);
    }

    private static String swapPredicate(String pred) {
        return switch (pred) {
            case "eq" -> "eq";
            case "ne" -> "ne";
            case "ugt" -> "ult";
            case "uge" -> "ule";
            case "ult" -> "ugt";
            case "ule" -> "uge";
            case "sgt" -> "slt";
            case "sge" -> "sle";
            case "slt" -> "sgt";
            case "sle" -> "sge";
            default -> null;
        };
    }

    private static String swapFcmpPredicate(String pred) {
        return switch (pred) {
            case "oeq" -> "oeq";
            case "one" -> "one";
            case "ogt" -> "olt";
            case "oge" -> "ole";
            case "olt" -> "ogt";
            case "ole" -> "oge";
            case "ueq" -> "ueq";
            case "une" -> "une";
            case "ugt" -> "ult";
            case "uge" -> "ule";
            case "ult" -> "ugt";
            case "ule" -> "uge";
            case "ord" -> "ord";
            case "uno" -> "uno";
            default -> null;
        };
    }

    private static boolean isEqualityOrUnsignedPred(String pred) {
        return switch (pred) {
            case "eq", "ne", "ult", "ule", "ugt", "uge" -> true;
            default -> false;
        };
    }
}
