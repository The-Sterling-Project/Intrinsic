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
 * The correlated value propagation and lazy value range analysis logic comes
 * from llvm/lib/Transforms/Scalar/CorrelatedValuePropagation.cpp and
 * llvm/lib/Analysis/LazyValueInfo.cpp.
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
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.Unreachable;
import intrinsic.llvm.LlvmIr.Var;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class CorrelatedValuePropagationPass implements IrPass {
    private static final int MAX_ITERATIONS = 6;
    private static final int MAX_BASE_ITERATIONS = 4;
    private static final int MAX_COND_DEPTH = 6;

    private record IntRange(IrType type, long sMin, long sMax, long uMin, long uMax) {
        static IntRange empty(IrType type) {
            return new IntRange(type, 1L, 0L, 1L, 0L);
        }

        static IntRange full(IrType type) {
            return new IntRange(type, signedMin(type), signedMax(type), 0L, type.unsignedMask()).normalize();
        }

        static IntRange constant(IrType type, long rawValue) {
            long sv = type == IrType.I1 ? ((rawValue & 1L) == 0L ? 0L : -1L) : type.narrowSigned(rawValue);
            long uv = type.narrowUnsigned(rawValue);
            return new IntRange(type, sv, sv, uv, uv).normalize();
        }

        boolean isEmpty() {
            return sMin > sMax || Long.compareUnsigned(uMin, uMax) > 0;
        }

        boolean isNonNegative() {
            return !isEmpty() && sMin >= 0L;
        }

        boolean isStrictlyPositive() {
            return !isEmpty() && sMin >= 1L;
        }

        Long asSingleConstant() {
            return isEmpty() || sMin != sMax ? null : sMin;
        }

        IntRange intersect(IntRange other) {
            if (other == null || other.type != type) return this;
            return new IntRange(type, Math.max(sMin, other.sMin), Math.min(sMax, other.sMax),
                    unsignedMax(uMin, other.uMin), unsignedMin(uMax, other.uMax)).normalize();
        }

        IntRange union(IntRange other) {
            if (other == null || other.type != type) return this;
            if (isEmpty()) return other;
            if (other.isEmpty()) return this;
            return new IntRange(type, Math.min(sMin, other.sMin), Math.max(sMax, other.sMax),
                    unsignedMin(uMin, other.uMin), unsignedMax(uMax, other.uMax)).normalize();
        }

        IntRange trimNe(long rawValue) {
            if (isEmpty()) return this;
            long c = type == IrType.I1 ? ((rawValue & 1L) == 0L ? 0L : -1L) : type.narrowSigned(rawValue);
            long uc = type.narrowUnsigned(rawValue);
            long lo = sMin;
            long hi = sMax;
            long ulo = uMin;
            long uhi = uMax;
            if (lo == c) {
                if (c >= signedMax(type)) return empty(type);
                lo = c + 1L;
            }
            if (hi == c) {
                if (c <= signedMin(type)) return empty(type);
                hi = c - 1L;
            }
            if (Long.compareUnsigned(ulo, uc) == 0) {
                if (Long.compareUnsigned(ulo, type.unsignedMask()) >= 0) return empty(type);
                ulo = uc + 1L;
            }
            if (Long.compareUnsigned(uhi, uc) == 0) {
                if (uc == 0L) return empty(type);
                uhi = uc - 1L;
            }
            return new IntRange(type, lo, hi, ulo, uhi).normalize();
        }

        IntRange normalize() {
            if (isEmpty()) return this;
            long lo = clampSigned(sMin);
            long hi = clampSigned(sMax);
            long ulo = unsignedMax(0L, uMin);
            long uhi = unsignedMin(type.unsignedMask(), uMax);
            if (lo >= 0L) {
                ulo = unsignedMax(ulo, lo);
                uhi = unsignedMin(uhi, hi);
            } else if (hi < 0L) {
                ulo = unsignedMax(ulo, type.narrowUnsigned(lo));
                uhi = unsignedMin(uhi, type.narrowUnsigned(hi));
            }
            long signedMaxValue = signedMax(type);
            long signedMinUnsigned = type.narrowUnsigned(signedMin(type));
            if (Long.compareUnsigned(uhi, signedMaxValue) <= 0) {
                lo = Math.max(lo, ulo);
                hi = Math.min(hi, uhi);
            } else if (Long.compareUnsigned(ulo, signedMinUnsigned) >= 0) {
                lo = Math.max(lo, type.narrowSigned(ulo));
                hi = Math.min(hi, type.narrowSigned(uhi));
            }
            return new IntRange(type, lo, hi, ulo, uhi);
        }

        private long clampSigned(long v) {
            return Math.max(signedMin(type), Math.min(signedMax(type), v));
        }
    }

    private record EdgeFact(String pred, String target, String var, IntRange range) {}

    @Override
    public List<IrBlock> run(List<IrBlock> blocks, IrPassContext ctx) {
        return run(blocks, ctx.subst(), ctx.params());
    }

    public static List<IrBlock> run(List<IrBlock> blocks, Map<String, IrOperand> subst, List<IrParam> params) {
        if (blocks.isEmpty()) return blocks;
        Map<String, IrOperand> env = subst == null ? new HashMap<>() : subst;
        List<IrParam> fnParams = params == null ? List.of() : params;
        List<IrBlock> cur = blocks;
        for (int iter = 0; iter < MAX_ITERATIONS; iter++) {
            List<IrBlock> next = runOnce(cur, env, fnParams);
            if (next.equals(cur)) return next;
            cur = next;
        }
        return resolveAllBlocks(cur, env);
    }

    private static List<IrBlock> runOnce(List<IrBlock> blocks, Map<String, IrOperand> env, List<IrParam> params) {
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        Map<String, IrInst> defs = new HashMap<>();
        Map<String, IrType> valueTypes = new HashMap<>();
        for (IrBlock b : blocks) {
            byLabel.put(b.label(), b);
            for (IrPhi p : b.phis()) {
                valueTypes.put(p.dest(), p.type());
            }
            for (IrInst inst : b.instructions()) {
                String d = IrPassContext.destOf(inst);
                if (d != null) {
                    defs.put(d, inst);
                    IrType t = instType(inst);
                    if (t != null) valueTypes.put(d, t);
                }
            }
        }
        for (IrParam p : params) {
            valueTypes.put(p.name(), p.type());
        }

        Set<String> reachable = IrPassContext.reachableLabels(blocks);
        String entry = blocks.get(0).label();
        Map<String, List<String>> preds = new HashMap<>();
        for (String label : reachable) preds.put(label, new ArrayList<>());
        for (String label : reachable) {
            for (String succ : IrPassContext.reachableSuccessors(label, reachable, byLabel)) {
                preds.get(succ).add(label);
            }
        }
        Map<String, String> idoms = IrPassContext.computeIdoms(entry, reachable, preds, byLabel);

        Map<String, IntRange> baseRanges = computeBaseRanges(blocks, params, valueTypes, env);
        List<EdgeFact> edgeFacts = collectEdgeFacts(blocks, byLabel, reachable, defs, env);
        Map<String, List<EdgeFact>> applicable = new HashMap<>();
        for (String label : reachable) {
            List<EdgeFact> facts = new ArrayList<>();
            for (EdgeFact ef : edgeFacts) {
                if (ef.target() == null || entry == null || ef.target().equals(entry)) continue;
                if (!dominates(ef.target(), label, idoms, entry)) continue;
                List<String> targetPreds = preds.getOrDefault(ef.target(), List.of());
                if (targetPreds.size() == 1 && targetPreds.get(0).equals(ef.pred())) {
                    facts.add(ef);
                }
            }
            applicable.put(label, facts);
        }

        List<IrBlock> out = new ArrayList<>(blocks.size());
        boolean changed = false;
        for (IrBlock b : blocks) {
            List<IrPhi> phis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                List<IrIncoming> incomings = new ArrayList<>(phi.incomings().size());
                for (IrIncoming in : phi.incomings()) {
                    incomings.add(new IrIncoming(r(in.value(), env), in.predLabel()));
                }
                phis.add(new IrPhi(phi.dest(), phi.type(), incomings, phi.fastMathFlags()));
            }
            List<IrInst> insts = new ArrayList<>(b.instructions().size());
            List<EdgeFact> facts = applicable.getOrDefault(b.label(), List.of());
            for (IrInst raw : b.instructions()) {
                IrInst inst = resolveInst(raw, env);
                if (reachable.contains(b.label())) {
                    IrInst simplified = simplifyInst(inst, baseRanges, facts, env);
                    if (simplified == null) {
                        changed = true;
                        continue;
                    }
                    if (!simplified.equals(inst)) changed = true;
                    insts.add(simplified);
                } else {
                    insts.add(inst);
                }
            }
            IrTerminator term = resolveTerm(b.terminator(), env);
            if (!phis.equals(b.phis()) || !insts.equals(b.instructions()) || !term.equals(b.terminator())) {
                changed = true;
            }
            out.add(new IrBlock(b.label(), phis, insts, term));
        }
        return changed ? out : blocks;
    }

    private static Map<String, IntRange> computeBaseRanges(List<IrBlock> blocks, List<IrParam> params,
                                                           Map<String, IrType> valueTypes,
                                                           Map<String, IrOperand> env) {
        Map<String, IntRange> ranges = new HashMap<>();
        for (Map.Entry<String, IrType> e : valueTypes.entrySet()) {
            if (isScalarInt(e.getValue())) {
                ranges.put(e.getKey(), IntRange.full(e.getValue()));
            }
        }
        for (IrParam p : params) {
            if (isScalarInt(p.type())) {
                ranges.putIfAbsent(p.name(), IntRange.full(p.type()));
            }
        }
        for (int iter = 0; iter < MAX_BASE_ITERATIONS; iter++) {
            boolean changed = false;
            for (IrBlock b : blocks) {
                for (IrInst inst : b.instructions()) {
                    String dest = IrPassContext.destOf(inst);
                    if (dest == null) continue;
                    IntRange derived = deriveBaseRange(inst, ranges, env);
                    if (derived == null) continue;
                    IntRange prev = ranges.get(dest);
                    IntRange next = prev == null ? derived : prev.intersect(derived);
                    if (!next.equals(prev)) {
                        ranges.put(dest, next);
                        changed = true;
                    }
                }
            }
            if (!changed) break;
        }
        return ranges;
    }

    private static IntRange deriveBaseRange(IrInst inst, Map<String, IntRange> ranges,
                                            Map<String, IrOperand> env) {
        if (inst instanceof BinOp b && isScalarInt(b.type())) {
            IrOperand lhs = r(b.lhs(), env);
            IrOperand rhs = r(b.rhs(), env);
            IrType ty = b.type();
            return switch (b.op()) {
                case "and" -> {
                    for (IrOperand op : List.of(lhs, rhs)) {
                        if (op instanceof IntConst c && c.value() >= 0L) {
                            yield new IntRange(ty, signedMin(ty), signedMax(ty), 0L,
                                    ty.narrowUnsigned(c.value())).normalize();
                        }
                    }
                    yield null;
                }
                case "lshr" -> {
                    if (rhs instanceof IntConst c) {
                        long shift = ty.narrowUnsigned(c.value());
                        if (Long.compareUnsigned(shift, ty.bitWidth) < 0) {
                            yield new IntRange(ty, signedMin(ty), signedMax(ty), 0L,
                                    ty.unsignedMask() >>> (int) shift).normalize();
                        }
                    }
                    yield null;
                }
                case "urem" -> {
                    if (rhs instanceof IntConst c) {
                        long mod = ty.narrowUnsigned(c.value());
                        if (mod > 0L) {
                            yield new IntRange(ty, signedMin(ty), signedMax(ty), 0L, mod - 1L).normalize();
                        }
                    }
                    yield null;
                }
                default -> null;
            };
        }
        if (inst instanceof Cast c && isScalarInt(c.dstType())) {
            IrType dst = c.dstType();
            if (c.op().equals("zext") && c.srcType().bitWidth < 64) {
                long upper = (1L << c.srcType().bitWidth) - 1L;
                return new IntRange(dst, signedMin(dst), signedMax(dst), 0L, upper).normalize();
            }
            if (c.op().equals("sext") && isScalarInt(c.srcType())) {
                return new IntRange(dst, signedMin(c.srcType()), signedMax(c.srcType()),
                        0L, dst.unsignedMask()).normalize();
            }
            return null;
        }
        if (inst instanceof ICmp cmp && isScalarInt(cmp.type())) {
            IntRange lr = pureRange(cmp.lhs(), ranges, env);
            IntRange rr = pureRange(cmp.rhs(), ranges, env);
            Boolean val = constantFoldIcmp(cmp.pred(), cmp.type(), lr, rr);
            return val == null ? null : IntRange.constant(IrType.I1, val ? 1L : 0L);
        }
        return null;
    }

    private static List<EdgeFact> collectEdgeFacts(List<IrBlock> blocks, Map<String, IrBlock> byLabel,
                                                   Set<String> reachable, Map<String, IrInst> defs,
                                                   Map<String, IrOperand> env) {
        List<EdgeFact> facts = new ArrayList<>();
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) continue;
            if (!(b.terminator() instanceof CondBr cbr)) continue;
            if (cbr.trueTarget().equals(cbr.falseTarget())) continue;
            IrOperand cond = r(cbr.cond(), env);
            if (reachable.contains(cbr.trueTarget())) {
                Map<String, IntRange> trueFacts = new HashMap<>();
                extractConstraints(cond, true, defs, env, trueFacts, 0);
                for (Map.Entry<String, IntRange> e : trueFacts.entrySet()) {
                    facts.add(new EdgeFact(b.label(), cbr.trueTarget(), e.getKey(), e.getValue()));
                }
            }
            if (reachable.contains(cbr.falseTarget())) {
                Map<String, IntRange> falseFacts = new HashMap<>();
                extractConstraints(cond, false, defs, env, falseFacts, 0);
                for (Map.Entry<String, IntRange> e : falseFacts.entrySet()) {
                    facts.add(new EdgeFact(b.label(), cbr.falseTarget(), e.getKey(), e.getValue()));
                }
            }
        }
        return facts;
    }

    private static void extractConstraints(IrOperand cond, boolean wantTrue, Map<String, IrInst> defs,
                                           Map<String, IrOperand> env, Map<String, IntRange> facts, int depth) {
        if (depth > MAX_COND_DEPTH || !(cond instanceof Var v)) return;
        IrInst def = defs.get(v.name());
        if (def instanceof ICmp cmp) {
            String pred = wantTrue ? cmp.pred() : invertPred(cmp.pred());
            if (pred != null) addIcmpFact(pred, cmp.lhs(), cmp.rhs(), cmp.type(), facts, env);
            return;
        }
        if (def instanceof BinOp bin && bin.type() == IrType.I1) {
            if (wantTrue && bin.op().equals("and")) {
                extractConstraints(r(bin.lhs(), env), true, defs, env, facts, depth + 1);
                extractConstraints(r(bin.rhs(), env), true, defs, env, facts, depth + 1);
            } else if (!wantTrue && bin.op().equals("or")) {
                extractConstraints(r(bin.lhs(), env), false, defs, env, facts, depth + 1);
                extractConstraints(r(bin.rhs(), env), false, defs, env, facts, depth + 1);
            }
        }
    }

    private static void addIcmpFact(String pred, IrOperand lhsOperand, IrOperand rhsOperand, IrType type,
                                    Map<String, IntRange> facts, Map<String, IrOperand> env) {
        if (!isScalarInt(type)) return;
        IrOperand lhs = r(lhsOperand, env);
        IrOperand rhs = r(rhsOperand, env);
        if (lhs instanceof Var v && rhs instanceof IntConst c && isScalarInt(v.type())) {
            IntRange range = constraintFor(pred, v.type(), c.value());
            if (!range.isEmpty()) facts.merge(v.name(), range, IntRange::intersect);
        } else if (rhs instanceof Var v && lhs instanceof IntConst c && isScalarInt(v.type())) {
            IntRange range = constraintFor(swapPred(pred), v.type(), c.value());
            if (!range.isEmpty()) facts.merge(v.name(), range, IntRange::intersect);
        }
    }

    private static IntRange constraintFor(String pred, IrType ty, long rawC) {
        IntRange full = IntRange.full(ty);
        long c = ty == IrType.I1 ? ((rawC & 1L) == 0L ? 0L : -1L) : ty.narrowSigned(rawC);
        long uc = ty.narrowUnsigned(rawC);
        return switch (pred) {
            case "eq" -> IntRange.constant(ty, rawC);
            case "ne" -> full.trimNe(rawC);
            case "slt" -> c <= signedMin(ty) ? IntRange.empty(ty)
                    : new IntRange(ty, full.sMin, Math.min(full.sMax, c - 1L), full.uMin, full.uMax).normalize();
            case "sle" -> new IntRange(ty, full.sMin, Math.min(full.sMax, c), full.uMin, full.uMax).normalize();
            case "sgt" -> c >= signedMax(ty) ? IntRange.empty(ty)
                    : new IntRange(ty, Math.max(full.sMin, c + 1L), full.sMax, full.uMin, full.uMax).normalize();
            case "sge" -> new IntRange(ty, Math.max(full.sMin, c), full.sMax, full.uMin, full.uMax).normalize();
            case "ult" -> uc == 0L ? IntRange.empty(ty)
                    : new IntRange(ty, full.sMin, full.sMax, full.uMin, unsignedMin(full.uMax, uc - 1L)).normalize();
            case "ule" -> new IntRange(ty, full.sMin, full.sMax, full.uMin, unsignedMin(full.uMax, uc)).normalize();
            case "ugt" -> Long.compareUnsigned(uc, ty.unsignedMask()) >= 0 ? IntRange.empty(ty)
                    : new IntRange(ty, full.sMin, full.sMax, unsignedMax(full.uMin, uc + 1L), full.uMax).normalize();
            case "uge" -> new IntRange(ty, full.sMin, full.sMax, unsignedMax(full.uMin, uc), full.uMax).normalize();
            default -> full;
        };
    }

    private static IrInst simplifyInst(IrInst inst, Map<String, IntRange> baseRanges,
                                       List<EdgeFact> facts, Map<String, IrOperand> env) {
        if (inst instanceof ICmp cmp && isScalarInt(cmp.type())) {
            IrType ty = cmp.type();
            IntRange lr = rangeFor(cmp.lhs(), baseRanges, facts, env);
            IntRange rr = rangeFor(cmp.rhs(), baseRanges, facts, env);
            Boolean val = constantFoldIcmp(cmp.pred(), ty, lr, rr);
            if (val != null) {
                env.put(cmp.dest(), new IntConst(val ? 1L : 0L, IrType.I1));
                return null;
            }
            if (isNonNegative(lr) && isNonNegative(rr)) {
                String unsignedPred = toUnsignedPred(cmp.pred());
                if (unsignedPred != null) {
                    return new ICmp(cmp.dest(), unsignedPred, ty, cmp.lhs(), cmp.rhs(), cmp.flags());
                }
            }
        } else if (inst instanceof Select sel) {
            IntRange cr = rangeFor(sel.cond(), baseRanges, facts, env);
            Long single = cr == null ? null : cr.asSingleConstant();
            if (single != null) {
                long uv = sel.cond().type().narrowUnsigned(single);
                if (uv == 0L || uv == 1L) {
                    IrOperand chosen = r(uv == 1L ? sel.trueVal() : sel.falseVal(), env);
                    if (!IrPassContext.isSelfRef(chosen, sel.dest())) {
                        env.put(sel.dest(), chosen);
                        return null;
                    }
                }
            }
        } else if (inst instanceof BinOp bin && (bin.op().equals("sdiv") || bin.op().equals("srem"))) {
            IntRange lr = rangeFor(bin.lhs(), baseRanges, facts, env);
            IntRange rr = rangeFor(bin.rhs(), baseRanges, facts, env);
            if (isNonNegative(lr) && isNonNegative(rr)) {
                return new BinOp(bin.dest(), bin.op().equals("sdiv") ? "udiv" : "urem",
                        bin.type(), bin.lhs(), bin.rhs(), bin.flags());
            }
        } else if (inst instanceof Cast cast && cast.op().equals("sext")) {
            IntRange sr = rangeFor(cast.value(), baseRanges, facts, env);
            if (isNonNegative(sr)) {
                return new Cast(cast.dest(), "zext", cast.srcType(), cast.value(), cast.dstType(), cast.flags());
            }
        }
        return inst;
    }

    private static Boolean constantFoldIcmp(String pred, IrType type, IntRange lr, IntRange rr) {
        if (lr == null || rr == null || lr.isEmpty() || rr.isEmpty()) return null;
        if (pred.equals("eq") || pred.equals("ne")) {
            boolean disjoint = lr.sMax < rr.sMin || rr.sMax < lr.sMin
                    || Long.compareUnsigned(lr.uMax, rr.uMin) < 0
                    || Long.compareUnsigned(rr.uMax, lr.uMin) < 0;
            if (disjoint) return pred.equals("ne");
            Long lc = lr.asSingleConstant();
            Long rc = rr.asSingleConstant();
            if (lc != null && rc != null) {
                return pred.equals("eq") == lc.equals(rc);
            }
            return null;
        }
        if (isSignedPred(pred)) {
            return switch (pred) {
                case "slt" -> lr.sMax < rr.sMin ? Boolean.TRUE : lr.sMin >= rr.sMax ? Boolean.FALSE : null;
                case "sle" -> lr.sMax <= rr.sMin ? Boolean.TRUE : lr.sMin > rr.sMax ? Boolean.FALSE : null;
                case "sgt" -> lr.sMin > rr.sMax ? Boolean.TRUE : lr.sMax <= rr.sMin ? Boolean.FALSE : null;
                case "sge" -> lr.sMin >= rr.sMax ? Boolean.TRUE : lr.sMax < rr.sMin ? Boolean.FALSE : null;
                default -> null;
            };
        }
        return switch (pred) {
            case "ult" -> Long.compareUnsigned(lr.uMax, rr.uMin) < 0 ? Boolean.TRUE
                    : Long.compareUnsigned(lr.uMin, rr.uMax) >= 0 ? Boolean.FALSE : null;
            case "ule" -> Long.compareUnsigned(lr.uMax, rr.uMin) <= 0 ? Boolean.TRUE
                    : Long.compareUnsigned(lr.uMin, rr.uMax) > 0 ? Boolean.FALSE : null;
            case "ugt" -> Long.compareUnsigned(lr.uMin, rr.uMax) > 0 ? Boolean.TRUE
                    : Long.compareUnsigned(lr.uMax, rr.uMin) <= 0 ? Boolean.FALSE : null;
            case "uge" -> Long.compareUnsigned(lr.uMin, rr.uMax) >= 0 ? Boolean.TRUE
                    : Long.compareUnsigned(lr.uMax, rr.uMin) < 0 ? Boolean.FALSE : null;
            default -> null;
        };
    }

    private static IntRange rangeFor(IrOperand op, Map<String, IntRange> baseRanges,
                                     List<EdgeFact> facts, Map<String, IrOperand> env) {
        IrOperand res = r(op, env);
        if (res instanceof IntConst ic) return IntRange.constant(ic.type(), ic.value());
        if (res instanceof Var v && isScalarInt(v.type())) {
            IntRange range = baseRanges.getOrDefault(v.name(), IntRange.full(v.type()));
            for (EdgeFact ef : facts) {
                if (!ef.var().equals(v.name()) || ef.range().type() != v.type()) continue;
                IntRange narrowed = range.intersect(ef.range());
                if (!narrowed.isEmpty()) range = narrowed;
            }
            return range;
        }
        return null;
    }

    private static IntRange pureRange(IrOperand op, Map<String, IntRange> ranges, Map<String, IrOperand> env) {
        IrOperand res = r(op, env);
        if (res instanceof IntConst ic) return IntRange.constant(ic.type(), ic.value());
        if (res instanceof Var v && isScalarInt(v.type())) {
            return ranges.getOrDefault(v.name(), IntRange.full(v.type()));
        }
        return null;
    }

    private static boolean dominates(String a, String b, Map<String, String> idoms, String entry) {
        if (a.equals(b) || a.equals(entry)) return true;
        String cur = b;
        Set<String> seen = new HashSet<>();
        while (cur != null && seen.add(cur)) {
            String d = idoms.get(cur);
            if (d == null) break;
            if (d.equals(a)) return true;
            cur = d;
        }
        return false;
    }

    private static boolean isScalarInt(IrType t) {
        return t == IrType.I1 || t == IrType.I8 || t == IrType.I16 || t == IrType.I32 || t == IrType.I64;
    }

    private static boolean isNonNegative(IntRange r) {
        return r != null && r.isNonNegative();
    }

    private static long signedMin(IrType t) {
        return switch (t) {
            case I1 -> -1L;
            case I8 -> Byte.MIN_VALUE;
            case I16 -> Short.MIN_VALUE;
            case I32 -> Integer.MIN_VALUE;
            default -> Long.MIN_VALUE;
        };
    }

    private static long signedMax(IrType t) {
        return switch (t) {
            case I1 -> 0L;
            case I8 -> Byte.MAX_VALUE;
            case I16 -> Short.MAX_VALUE;
            case I32 -> Integer.MAX_VALUE;
            default -> Long.MAX_VALUE;
        };
    }

    private static long unsignedMin(long a, long b) {
        return Long.compareUnsigned(a, b) <= 0 ? a : b;
    }

    private static long unsignedMax(long a, long b) {
        return Long.compareUnsigned(a, b) >= 0 ? a : b;
    }

    private static boolean isSignedPred(String pred) {
        return pred.equals("slt") || pred.equals("sle") || pred.equals("sgt") || pred.equals("sge");
    }

    private static String toUnsignedPred(String pred) {
        return switch (pred) {
            case "slt" -> "ult";
            case "sle" -> "ule";
            case "sgt" -> "ugt";
            case "sge" -> "uge";
            default -> null;
        };
    }

    private static String invertPred(String pred) {
        return switch (pred) {
            case "eq" -> "ne";
            case "ne" -> "eq";
            case "slt" -> "sge";
            case "sle" -> "sgt";
            case "sgt" -> "sle";
            case "sge" -> "slt";
            case "ult" -> "uge";
            case "ule" -> "ugt";
            case "ugt" -> "ule";
            case "uge" -> "ult";
            default -> null;
        };
    }

    private static String swapPred(String pred) {
        return switch (pred) {
            case "eq" -> "eq";
            case "ne" -> "ne";
            case "slt" -> "sgt";
            case "sle" -> "sge";
            case "sgt" -> "slt";
            case "sge" -> "sle";
            case "ult" -> "ugt";
            case "ule" -> "uge";
            case "ugt" -> "ult";
            case "uge" -> "ule";
            default -> null;
        };
    }

    private static IrOperand r(IrOperand op, Map<String, IrOperand> env) {
        return IrPassContext.resolve(op, env);
    }

    private static IrType instType(IrInst inst) {
        return switch (inst) {
            case BinOp b -> b.type();
            case FNeg f -> f.type();
            case ICmp ignored -> IrType.I1;
            case FCmp ignored -> IrType.I1;
            case Cast c -> c.dstType();
            case Select s -> s.type();
            case Load l -> l.type();
            case Freeze f -> f.type();
            case Alloca a -> a.allocType();
            case Call c -> c.retType();
            case Gep ignored -> IrType.PTR;
            case Store ignored -> null;
        };
    }

    private static List<IrBlock> resolveAllBlocks(List<IrBlock> blocks, Map<String, IrOperand> env) {
        if (env == null || env.isEmpty()) {
            return blocks;
        }
        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            List<IrPhi> phis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                List<IrIncoming> incomings = new ArrayList<>(phi.incomings().size());
                for (IrIncoming in : phi.incomings()) {
                    incomings.add(new IrIncoming(r(in.value(), env), in.predLabel()));
                }
                phis.add(new IrPhi(phi.dest(), phi.type(), incomings, phi.fastMathFlags()));
            }
            List<IrInst> insts = new ArrayList<>(b.instructions().size());
            for (IrInst inst : b.instructions()) {
                insts.add(resolveInst(inst, env));
            }
            out.add(new IrBlock(b.label(), phis, insts, resolveTerm(b.terminator(), env)));
        }
        return out;
    }

    private static IrInst resolveInst(IrInst inst, Map<String, IrOperand> env) {
        if (env.isEmpty()) return inst;
        return switch (inst) {
            case BinOp b -> new BinOp(b.dest(), b.op(), b.type(), r(b.lhs(), env), r(b.rhs(), env), b.flags());
            case FNeg f -> new FNeg(f.dest(), f.type(), r(f.operand(), env), f.fastMathFlags());
            case ICmp c -> new ICmp(c.dest(), c.pred(), c.type(), r(c.lhs(), env), r(c.rhs(), env), c.flags());
            case FCmp c -> new FCmp(c.dest(), c.pred(), c.type(), r(c.lhs(), env), r(c.rhs(), env), c.fastMathFlags());
            case Cast c -> new Cast(c.dest(), c.op(), c.srcType(), r(c.value(), env), c.dstType(), c.flags());
            case Select s -> new Select(s.dest(), s.type(), r(s.cond(), env), r(s.trueVal(), env),
                    r(s.falseVal(), env), s.fastMathFlags());
            case Gep g -> new Gep(g.dest(), g.strideBytes(), r(g.base(), env), r(g.index(), env), g.flags());
            case Load l -> new Load(l.dest(), l.type(), r(l.addr(), env), l.isVolatile(), l.ordering(), l.align());
            case Store st -> new Store(st.type(), r(st.value(), env), r(st.addr(), env),
                    st.isVolatile(), st.ordering(), st.align());
            case Call c -> {
                List<IrOperand> args = new ArrayList<>(c.args().size());
                for (IrOperand a : c.args()) args.add(r(a, env));
                yield new Call(c.dest(), c.retType(), c.callee(), args, c.fastMathFlags(), c.tailKind());
            }
            case Freeze f -> new Freeze(f.dest(), f.type(), r(f.value(), env));
            case Alloca a -> a;
        };
    }

    private static IrTerminator resolveTerm(IrTerminator term, Map<String, IrOperand> env) {
        if (env.isEmpty()) return term;
        return switch (term) {
            case Ret ret -> ret.value() == null ? ret : new Ret(ret.type(), r(ret.value(), env));
            case CondBr br -> new CondBr(r(br.cond(), env), br.trueTarget(), br.falseTarget());
            case Switch sw -> new Switch(sw.type(), r(sw.value(), env), sw.defaultTarget(), sw.cases());
            case Br b -> b;
            case Unreachable u -> u;
        };
    }
}
