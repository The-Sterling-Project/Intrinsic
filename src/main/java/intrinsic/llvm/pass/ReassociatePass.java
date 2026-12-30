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
 * The reassociate logic for associative expressions
 * comes from llvm/lib/Transforms/Scalar/Reassociate.cpp.
 *
 * Part of the LLVM Project, under the Apache License v2.0 with LLVM Exceptions.
 * See https://llvm.org/LICENSE.txt for license information.
 * SPDX-License-Identifier: Apache-2.0 WITH LLVM-exception
 */
package intrinsic.llvm.pass;

import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.FastMath;
import intrinsic.llvm.LlvmIr.FloatConst;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.NullPtr;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.SwitchCase;
import intrinsic.llvm.LlvmIr.Unreachable;
import intrinsic.llvm.LlvmIr.Var;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class ReassociatePass {
    private ReassociatePass() {
    }

    public record BinOpDef(String block, int index, BinOp op) {}

    public record InstSite(String block, int index) {}

    public static List<IrBlock> reassociate(List<IrBlock> blocks, List<IrParam> params, Map<String, IrOperand> subst) {
        if (blocks.isEmpty()) return blocks;
        Set<String> reachable = IrPassContext.reachableLabels(blocks);
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : blocks) byLabel.put(b.label(), b);
        Map<String, List<String>> preds = new HashMap<>();
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) continue;
            preds.computeIfAbsent(b.label(), _ -> new ArrayList<>());
            switch (b.terminator()) {
                case Br br -> { if (reachable.contains(br.target())) preds.computeIfAbsent(br.target(), _ -> new ArrayList<>()).add(b.label()); }
                case CondBr cbr -> {
                    if (reachable.contains(cbr.trueTarget())) preds.computeIfAbsent(cbr.trueTarget(), _ -> new ArrayList<>()).add(b.label());
                    if (reachable.contains(cbr.falseTarget())) preds.computeIfAbsent(cbr.falseTarget(), _ -> new ArrayList<>()).add(b.label());
                }
                case Switch sw -> {
                    if (reachable.contains(sw.defaultTarget())) preds.computeIfAbsent(sw.defaultTarget(), _ -> new ArrayList<>()).add(b.label());
                    for (SwitchCase c : sw.cases()) {
                        if (reachable.contains(c.target())) preds.computeIfAbsent(c.target(), _ -> new ArrayList<>()).add(b.label());
                    }
                }
                case Ret ignored -> { }
                case Unreachable ignored -> { }
            }
        }
        String entry = blocks.get(0).label();
        Map<String, String> idom = IrPassContext.computeIdoms(entry, reachable, preds, byLabel);
        Set<String> paramNames = new HashSet<>();
        if (params != null) {
            for (IrParam p : params) paramNames.add(p.name());
        }
        Map<String, Integer> rank = buildRankMap(blocks, params);
        Map<String, Integer> uses = IrPassContext.countUsesInBlocks(blocks, reachable);
        Map<String, BinOpDef> defs = new HashMap<>();
        Map<String, InstSite> sites = new HashMap<>();
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) continue;
            for (IrPhi phi : b.phis()) sites.put(phi.dest(), new InstSite(b.label(), -1));
            int idx = 0;
            for (IrInst inst : b.instructions()) {
                String d = IrPassContext.destOf(inst);
                if (d != null) sites.put(d, new InstSite(b.label(), idx));
                if (inst instanceof BinOp bo) defs.put(bo.dest(), new BinOpDef(b.label(), idx, bo));
                idx++;
            }
        }

        Set<String> consumed = new HashSet<>();
        Set<String> nonRoot = new HashSet<>();
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) continue;
            int idx = 0;
            for (IrInst inst : b.instructions()) {
                if (inst instanceof BinOp bo && isReassocEligible(bo)) {
                    ReassocCtx ctx = new ReassocCtx(b.label(), idx, bo.flags(), defs, uses, rank,
                            paramNames, sites, idom, new boolean[] {true}, new int[] {bo.flags()});
                    markNonRoot(bo.lhs(), bo, ctx, nonRoot);
                    markNonRoot(bo.rhs(), bo, ctx, nonRoot);
                }
                idx++;
            }
        }

        Map<String, List<IrInst>> rebuilds = new HashMap<>();
        Set<String> names = IrPassContext.collectNames(blocks);
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) continue;
            int idx = 0;
            for (IrInst inst : b.instructions()) {
                if (inst instanceof BinOp bo && isReassocEligible(bo) && !nonRoot.contains(bo.dest())) {
                    ReassocCtx ctx = new ReassocCtx(b.label(), idx, bo.flags(), defs, uses, rank,
                            paramNames, sites, idom, new boolean[] {true}, new int[] {bo.flags()});
                    List<IrInst> rebuilt = rebuildAssoc(bo, ctx, consumed, subst, blocks, names);
                    if (rebuilt != null) rebuilds.put(bo.dest(), rebuilt);
                }
                idx++;
            }
        }
        // Retry single-use children whose parent root failed to rebuild.
        for (int bi = blocks.size() - 1; bi >= 0; bi--) {
            IrBlock b = blocks.get(bi);
            if (!reachable.contains(b.label())) continue;
            List<IrInst> insts = b.instructions();
            for (int idx = insts.size() - 1; idx >= 0; idx--) {
                IrInst inst = insts.get(idx);
                if (inst instanceof BinOp bo && isReassocEligible(bo)
                        && nonRoot.contains(bo.dest()) && !consumed.contains(bo.dest())) {
                    ReassocCtx ctx = new ReassocCtx(b.label(), idx, bo.flags(), defs, uses, rank,
                            paramNames, sites, idom, new boolean[] {true}, new int[] {bo.flags()});
                    List<IrInst> rebuilt = rebuildAssoc(bo, ctx, consumed, subst, blocks, names);
                    if (rebuilt != null) rebuilds.put(bo.dest(), rebuilt);
                }
            }
        }
        if (rebuilds.isEmpty()) return blocks;

        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            List<IrInst> insts = new ArrayList<>(b.instructions().size());
            boolean changed = false;
            for (IrInst inst : b.instructions()) {
                if (inst instanceof BinOp bo) {
                    List<IrInst> repl = rebuilds.get(bo.dest());
                    if (repl != null) {
                        insts.addAll(repl);
                        changed = true;
                        continue;
                    }
                    if (consumed.contains(bo.dest()) && !rebuilds.containsKey(bo.dest())) {
                        changed = true;
                        continue;
                    }
                }
                insts.add(inst);
            }
            out.add(changed ? new IrBlock(b.label(), b.phis(), insts, b.terminator()) : b);
        }
        if (subst != null && !subst.isEmpty()) {
            out = FoldAndPropagatePass.foldAndPropagate(out, subst);
        }
        return out;
    }

    public static Map<String, Integer> buildRankMap(List<IrBlock> blocks, List<IrParam> params) {
        Map<String, Integer> rank = new HashMap<>();
        if (params != null) {
            for (IrParam p : params) rank.put(p.name(), 1);
        }
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : blocks) byLabel.put(b.label(), b);
        Set<String> reachable = IrPassContext.reachableLabels(blocks);
        String entry = blocks.isEmpty() ? null : blocks.get(0).label();
        Map<String, Integer> rpo = entry == null ? Map.of() : IrPassContext.computeRpoIndex(entry, reachable, byLabel);
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) continue;
            int rpoIdx = rpo.getOrDefault(b.label(), 0);
            int instIdx = 0;
            for (IrPhi phi : b.phis()) {
                rank.put(phi.dest(), ((rpoIdx + 2) << 16) + instIdx++);
            }
            for (IrInst inst : b.instructions()) {
                String d = IrPassContext.destOf(inst);
                if (d != null) rank.put(d, ((rpoIdx + 2) << 16) + instIdx++);
            }
        }
        return rank;
    }

    public static boolean isReassocEligible(BinOp bo) {
        if (bo.type() == IrType.I1) return false;
        return switch (bo.op()) {
            case "add", "mul", "and", "or", "xor" -> true;
            case "fadd", "fmul" -> bo.type().isFloat()
                    && FastMath.has(bo.flags(), FastMath.REASSOC)
                    && FastMath.has(bo.flags(), FastMath.NSZ);
            default -> false;
        };
    }

    public static boolean dominatesBlock(String a, String b, Map<String, String> idom) {
        if (a.equals(b)) return true;
        String cur = b;
        while (cur != null) {
            cur = idom.get(cur);
            if (a.equals(cur)) return true;
        }
        return false;
    }

    public static boolean dominatesPosition(String name, String block, int index,
                                             Set<String> params, Map<String, InstSite> sites,
                                             Map<String, String> idom) {
        if (params.contains(name)) return true;
        InstSite site = sites.get(name);
        if (site == null) return false;
        if (site.block().equals(block)) return site.index() < index;
        return dominatesBlock(site.block(), block, idom);
    }

    public record ReassocCtx(String block, int index, int rootFlags, Map<String, BinOpDef> defs,
                              Map<String, Integer> uses, Map<String, Integer> rank,
                              Set<String> params, Map<String, InstSite> sites,
                              Map<String, String> idom, boolean[] flagsMatch, int[] commonFlags) {}

    public static boolean sameBlockPredecessor(BinOpDef def, ReassocCtx ctx) {
        return def.block().equals(ctx.block()) && def.index() < ctx.index();
    }

    public static void markNonRoot(IrOperand opnd, BinOp parent, ReassocCtx ctx, Set<String> nonRoot) {
        if (!(opnd instanceof Var v)) return;
        if (ctx.uses().getOrDefault(v.name(), 0) != 1) return;
        BinOpDef def = ctx.defs().get(v.name());
        if (def == null || !sameBlockPredecessor(def, ctx)) return;
        if (!sameTreeShape(parent.op(), parent.type(), def.op())) return;
        nonRoot.add(v.name());
    }

    public static List<IrInst> rebuildAssoc(BinOp root, ReassocCtx ctx, Set<String> consumed,
                                             Map<String, IrOperand> subst, List<IrBlock> blocks) {
        return rebuildAssoc(root, ctx, consumed, subst, blocks, IrPassContext.collectNames(blocks));
    }

    public static List<IrInst> rebuildAssoc(BinOp root, ReassocCtx ctx, Set<String> consumed,
                                             Map<String, IrOperand> subst, List<IrBlock> blocks,
                                             Set<String> names) {
        List<IrOperand> leaves = new ArrayList<>();
        Set<String> localConsumed = new HashSet<>();
        collectLeaves(root, root.op(), root.type(), ctx, localConsumed, leaves, subst);
        if (leaves.size() < 2) return null;

        List<IrOperand> resolved = new ArrayList<>(leaves.size());
        for (IrOperand leaf : leaves) {
            IrOperand r = resolveOp(leaf, subst);
            if (r instanceof Var v && !dominatesPosition(v.name(), ctx.block(), ctx.index(),
                    ctx.params(), ctx.sites(), ctx.idom())) {
                return null;
            }
            resolved.add(r);
        }

        IrOperand constLeaf = null;
        int constCount = 0;
        List<IrOperand> others = new ArrayList<>();
        for (IrOperand leaf : resolved) {
            if (isConstForType(leaf, root.type())) {
                constCount++;
                IrOperand folded = constLeaf == null ? leaf : foldConstBinOp(root.op(), root.type(), constLeaf, leaf);
                if (folded == null) return null;
                constLeaf = folded;
            } else {
                others.add(leaf);
            }
        }

        List<IrOperand> simplified = simplifyLeaves(root.op(), root.type(), others, subst, ctx.defs());
        boolean simplifiedChanged = simplified.size() != others.size() || !simplified.equals(others);
        others = simplified;

        boolean absorbed = false;
        boolean identityDropped = false;
        if (constLeaf != null) {
            if (isAbsorbingConst(root.op(), root.type(), constLeaf, ctx.commonFlags()[0])) {
                others.clear();
                others.add(constLeaf);
                constLeaf = null;
                absorbed = true;
            } else if (isIdentityConst(root.op(), root.type(), constLeaf)) {
                constLeaf = null;
                identityDropped = true;
            }
        }

        boolean constFolded = constCount > 1;
        boolean useful = constFolded || simplifiedChanged || absorbed || identityDropped;
        if (!useful) {
            useful = constLeaf != null && !others.isEmpty() && localConsumed.size() > 0;
        }
        if (!useful) return null;

        List<IrOperand> finalLeaves = new ArrayList<>(others.size() + 1);
        finalLeaves.addAll(others);
        if (constLeaf != null) finalLeaves.add(constLeaf);

        if (finalLeaves.isEmpty()) {
            finalLeaves.add(identityConst(root.op(), root.type()));
        }

        finalLeaves.sort((a, b) -> Integer.compare(rankOf(b, ctx.rank()), rankOf(a, ctx.rank())));

        if (isSameTreeShape(root, finalLeaves, subst)) return null;

        int flags = root.type().isFloat()
                ? (ctx.flagsMatch()[0] ? root.flags() : (ctx.commonFlags()[0] | FastMath.REASSOC | FastMath.NSZ))
                : 0;

        names.add(root.dest());
        String base = root.dest().startsWith("%") ? root.dest() : "%" + root.dest();
        String stem = base.replaceAll("[^%a-zA-Z0-9_.]", "");
        if (!stem.startsWith("%")) stem = "%" + stem;

        List<IrInst> out = new ArrayList<>();
        IrOperand acc = finalLeaves.get(0);
        for (int i = 1; i < finalLeaves.size(); i++) {
            boolean last = i == finalLeaves.size() - 1;
            String dest = last ? root.dest() : IrPassContext.freshName(names, stem + ".ra");
            out.add(new BinOp(dest, root.op(), root.type(), acc, finalLeaves.get(i), flags));
            acc = new Var(dest, root.type());
        }
        if (finalLeaves.size() == 1) {
            if (subst != null) {
                subst.put(root.dest(), finalLeaves.get(0));
                consumed.addAll(localConsumed);
                return List.of();
            }
            return List.of(root);
        }

        consumed.addAll(localConsumed);
        return out;
    }

    public static void collectLeaves(BinOp node, String op, IrType type, ReassocCtx ctx,
                                      Set<String> consumed, List<IrOperand> leaves, Map<String, IrOperand> subst) {
        collectLeaf(node.lhs(), op, type, ctx, consumed, leaves, subst);
        collectLeaf(node.rhs(), op, type, ctx, consumed, leaves, subst);
    }

    public static void collectLeaf(IrOperand opnd, String op, IrType type, ReassocCtx ctx,
                                    Set<String> consumed, List<IrOperand> leaves, Map<String, IrOperand> subst) {
        IrOperand resolved = resolveOp(opnd, subst);
        if (resolved instanceof Var v) {
            BinOpDef def = ctx.defs().get(v.name());
            boolean admissible = def != null
                    && ctx.uses().getOrDefault(v.name(), 0) == 1
                    && sameBlockPredecessor(def, ctx);
            if (admissible && sameTreeShape(op, type, def.op())) {
                consumed.add(v.name());
                if (def.op().flags() != ctx.rootFlags()) ctx.flagsMatch()[0] = false;
                ctx.commonFlags()[0] &= def.op().flags();
                collectLeaves(def.op(), op, type, ctx, consumed, leaves, subst);
                return;
            }
            if (op.equals("add") && admissible
                    && def.op().op().equals("sub") && def.op().type() == type && def.op().type().isIntLike) {
                IrOperand rhs = resolveOp(def.op().rhs(), subst);
                if (rhs instanceof IntConst(long value, IrType type1)) {
                    consumed.add(v.name());
                    if (def.op().flags() != ctx.rootFlags()) ctx.flagsMatch()[0] = false;
                    ctx.commonFlags()[0] &= def.op().flags();
                    collectLeaf(def.op().lhs(), op, type, ctx, consumed, leaves, subst);
                    leaves.add(new IntConst(FoldAndPropagatePass.normalizeIntResult(type1, -value), type1));
                    return;
                }
            }
        }
        leaves.add(resolved);
    }

    public static boolean sameTreeShape(String op, IrType type, BinOp def) {
        if (def.type() != type) return false;
        if (!def.op().equals(op)) return false;
        if (type.isFloat()) return isReassocEligible(def);
        return true;
    }

    public static boolean isConstForType(IrOperand op, IrType type) {
        return (op instanceof IntConst ic && ic.type() == type)
                || (op instanceof FloatConst fc && fc.type() == type);
    }

    public static IrOperand foldConstBinOp(String op, IrType type, IrOperand a, IrOperand b) {
        if (a instanceof IntConst ia && b instanceof IntConst ib) {
            return FoldAndPropagatePass.tryFoldBinOp(op, type, ia, ib, 0);
        }
        if (a instanceof FloatConst fa && b instanceof FloatConst fb) {
            if (type == IrType.F32) {
                float lv = fa.floatValue();
                float rv = fb.floatValue();
                float res = switch (op) {
                    case "fadd" -> lv + rv;
                    case "fmul" -> lv * rv;
                    default -> Float.NaN;
                };
                if (Float.isNaN(res)) return null;
                return new FloatConst(res, type);
            }
            double lv = fa.value();
            double rv = fb.value();
            double res = switch (op) {
                case "fadd" -> lv + rv;
                case "fmul" -> lv * rv;
                default -> Double.NaN;
            };
            if (Double.isNaN(res)) return null;
            return new FloatConst(res, type);
        }
        return null;
    }

    public static boolean isIdentityConst(String op, IrType type, IrOperand c) {
        if (c instanceof IntConst(long value, IrType type1)) {
            long v = type1.narrowUnsigned(value);
            return switch (op) {
                case "add", "xor", "or" -> v == 0L;
                case "mul" -> type.narrowUnsigned(v) == 1L;
                case "and" -> type.narrowUnsigned(v) == type.unsignedMask();
                default -> false;
            };
        }
        if (c instanceof FloatConst fc) {
            if (op.equals("fadd")) return fc.value() == 0.0;
            if (op.equals("fmul")) return (type == IrType.F32 ? (fc.floatValue() == 1.0f) : (fc.value() == 1.0));
        }
        return false;
    }

    public static boolean isAbsorbingConst(String op, IrType type, IrOperand c, int flags) {
        if (c instanceof IntConst ic) {
            long v = type.narrowUnsigned(ic.value());
            return switch (op) {
                case "mul", "and" -> v == 0L;
                case "or" -> v == type.unsignedMask();
                default -> false;
            };
        }
        if (c instanceof FloatConst fc && op.equals("fmul")) {
            return FastMath.has(flags, FastMath.NNAN | FastMath.NINF)
                    && (type == IrType.F32 ? (fc.floatValue() == 0.0f) : (fc.value() == 0.0));
        }
        return false;
    }

    public static IrOperand identityConst(String op, IrType type) {
        return switch (op) {
            case "add", "xor", "or", "fadd" -> type.isFloat() ? new FloatConst(0.0, type) : new IntConst(0L, type);
            case "mul" -> type.isFloat() ? new FloatConst(1.0, type) : new IntConst(1L, type);
            case "and" -> new IntConst(type.unsignedMask(), type);
            case "fmul" -> new FloatConst(1.0, type);
            default -> new IntConst(0L, type);
        };
    }

    private static IrOperand resolveOp(IrOperand op, Map<String, IrOperand> subst) {
        return IrPassContext.resolve(op, subst != null ? subst : Map.of());
    }

    public static List<IrOperand> simplifyLeaves(String op, IrType type, List<IrOperand> leaves,
                                                  Map<String, IrOperand> subst, Map<String, BinOpDef> defs) {
        if (op.equals("xor")) {
            Map<IrOperand, Integer> counts = new LinkedHashMap<>();
            for (IrOperand l : leaves) counts.merge(l, 1, Integer::sum);
            List<IrOperand> out = new ArrayList<>();
            for (Map.Entry<IrOperand, Integer> e : counts.entrySet()) {
                if ((e.getValue() % 2) != 0) out.add(e.getKey());
            }
            return out;
        }
        if (op.equals("and") || op.equals("or")) {
            LinkedHashMap<IrOperand, Boolean> seen = new LinkedHashMap<>();
            List<IrOperand> out = new ArrayList<>();
            for (IrOperand l : leaves) {
                if (seen.putIfAbsent(l, Boolean.TRUE) == null) out.add(l);
            }
            return out;
        }
        if (op.equals("add") && type.isIntLike) {
            List<IrOperand> out = new ArrayList<>(leaves);
            boolean changed = true;
            while (changed) {
                changed = false;
                outer:
                for (int i = 0; i < out.size(); i++) {
                    IrOperand a = out.get(i);
                    for (int j = 0; j < out.size(); j++) {
                        if (i == j) continue;
                        IrOperand b = out.get(j);
                        if (isNegatedPair(a, b, type, subst, defs)) {
                            int hi = Math.max(i, j);
                            int lo = Math.min(i, j);
                            out.remove(hi);
                            out.remove(lo);
                            changed = true;
                            break outer;
                        }
                    }
                }
            }
            return out;
        }
        return leaves;
    }

    public static boolean isNegatedPair(IrOperand a, IrOperand b, IrType type,
                                         Map<String, IrOperand> subst, Map<String, BinOpDef> defs) {
        return isSubZeroOf(b, a, type, subst, defs) || isSubZeroOf(a, b, type, subst, defs);
    }

    public static boolean isSubZeroOf(IrOperand maybeNeg, IrOperand value, IrType type,
                                       Map<String, IrOperand> subst, Map<String, BinOpDef> defs) {
        if (!(maybeNeg instanceof Var v)) return false;
        BinOpDef site = defs.get(v.name());
        if (site == null) return false;
        BinOp def = site.op();
        if (!def.op().equals("sub") || def.type() != type) return false;
        IrOperand lhs = resolveOp(def.lhs(), subst);
        IrOperand rhs = resolveOp(def.rhs(), subst);
        if (!(lhs instanceof IntConst(long value1, IrType type1)) || type1 != type) return false;
        if (type.narrowUnsigned(value1) != 0L) return false;
        return rhs.equals(resolveOp(value, subst));
    }

    public static int rankOf(IrOperand op, Map<String, Integer> rank) {
        if (op instanceof IntConst || op instanceof FloatConst || op instanceof NullPtr) return 0;
        if (op instanceof Var v) return rank.getOrDefault(v.name(), 1);
        return 0;
    }

    public static boolean isSameTreeShape(BinOp root, List<IrOperand> leaves, Map<String, IrOperand> subst) {
        if (leaves.size() != 2) return false;
        IrOperand lhs = resolveOp(root.lhs(), subst);
        IrOperand rhs = resolveOp(root.rhs(), subst);
        return leaves.get(0).equals(lhs) && leaves.get(1).equals(rhs);
    }
}
