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
 * The jump threading algorithm comes from
 * llvm/lib/Transforms/Scalar/JumpThreading.cpp.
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
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrTerminator;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.NullPtr;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.SwitchCase;
import intrinsic.llvm.LlvmIr.Var;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class JumpThreadingPass implements IrPass {
    private static final int MAX_ITERATIONS = 8;
    private static final int MAX_B_INSTS = 12;

    private record Cfg(Map<String, IrBlock> byLabel, Set<String> reachable,
                       Map<String, List<String>> preds, Map<String, String> idoms,
                       Set<String> loopHeaders, String entry) {
        boolean dominates(String a, String b) {
            if (a.equals(b)) return true;
            String cur = b;
            Set<String> seen = new HashSet<>();
            while (cur != null && seen.add(cur)) {
                if (cur.equals(a)) return true;
                if (cur.equals(entry)) break;
                cur = idoms.get(cur);
            }
            return false;
        }
    }

    private record MappedPhi(String dest, IrOperand value) {
    }

    private record ThreadResult(String bLabel, String predLabel, String targetLabel,
                                IrBlock newB, IrBlock newPred, IrBlock newTarget,
                                String threadLabel, IrBlock threadBlock) {
    }

    @Override
    public List<IrBlock> run(List<IrBlock> blocks, IrPassContext ctx) {
        return threadJumps(blocks, ctx.subst());
    }

    public static List<IrBlock> threadJumps(List<IrBlock> blocks, Map<String, IrOperand> subst) {
        if (blocks.isEmpty()) return blocks;
        List<IrBlock> cur = blocks;
        for (int iter = 0; iter < MAX_ITERATIONS; iter++) {
            List<IrBlock> next = runOnce(cur, subst);
            if (next.equals(cur)) return next;
            cur = next;
        }
        return cur;
    }

    private static List<IrBlock> runOnce(List<IrBlock> blocks, Map<String, IrOperand> subst) {
        List<IrBlock> cur = blocks;
        int cap = Math.max(16, blocks.size() * 8);
        for (int step = 0; step < cap; step++) {
            ThreadResult result = findThread(cur, subst);
            if (result == null) return cur;
            cur = applyThread(cur, result);
        }
        return cur;
    }

    private static ThreadResult findThread(List<IrBlock> blocks, Map<String, IrOperand> subst) {
        Cfg cfg = buildCfg(blocks);
        for (IrBlock b : blocks) {
            if (!cfg.reachable().contains(b.label())) continue;
            if (!(b.terminator() instanceof CondBr || b.terminator() instanceof Switch)) continue;
            if (b.instructions().size() > MAX_B_INSTS) continue;
            boolean hasAlloca = false;
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Alloca) {
                    hasAlloca = true;
                    break;
                }
            }
            if (hasAlloca) continue;
            Set<String> bDefs = collectDefs(b);
            for (String predLabel : cfg.preds().getOrDefault(b.label(), List.of())) {
                IrBlock pred = cfg.byLabel().get(predLabel);
                if (pred == null || !cfg.reachable().contains(predLabel)) continue;
                // Only a preheader outside the loop may be threaded across a loop header
                if (cfg.loopHeaders().contains(b.label()) && cfg.dominates(b.label(), predLabel)) continue;
                ThreadResult result = tryPredecessor(blocks, cfg, b, pred, bDefs, subst);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static ThreadResult tryPredecessor(List<IrBlock> blocks, Cfg cfg, IrBlock b,
                                               IrBlock pred, Set<String> bDefs,
                                               Map<String, IrOperand> subst) {
        Map<String, IrOperand> env = new HashMap<>(subst == null ? Map.of() : subst);
        List<IrOperand[]> inequalities = new ArrayList<>();
        collectPredFacts(pred, b.label(), env, inequalities);

        // Evaluate all phi incomings against the predecessor snapshot before committing to env
        Map<String, IrOperand> phiEnvSnapshot = new HashMap<>(env);
        Map<String, IrOperand> phiMap = new HashMap<>();
        for (IrPhi phi : b.phis()) {
            IrIncoming inc = findIncoming(phi, pred.label());
            if (inc == null) return null;
            IrOperand val = IrPassContext.resolve(inc.value(), phiEnvSnapshot);
            if (IrPassContext.isSelfRef(val, phi.dest())) return null;
            phiMap.put(phi.dest(), val);
        }
        // Bail out if an incoming references another phi in this block so transitive env resolution stays simultaneous
        for (IrOperand val : phiMap.values()) {
            if (val instanceof Var v && phiMap.containsKey(v.name())) {
                return null;
            }
        }
        env.putAll(phiMap);
        for (IrInst inst : b.instructions()) {
            evalInst(inst, env, inequalities);
        }

        String targetLabel = resolveTarget(b.terminator(), env);
        if (targetLabel == null || targetLabel.equals(b.label()) || targetLabel.equals(pred.label())) return null;
        if (!cfg.reachable().contains(targetLabel)) return null;
        // A new edge into a loop header from outside its loop would introduce an irreducible loop
        if (cfg.loopHeaders().contains(targetLabel) && !cfg.dominates(targetLabel, pred.label())) return null;
        if (!isDominanceSafe(blocks, cfg, b, targetLabel, bDefs)) return null;

        IrBlock target = cfg.byLabel().get(targetLabel);
        if (target == null) return null;

        List<MappedPhi> mapped = new ArrayList<>();
        for (IrPhi phi : target.phis()) {
            IrIncoming fromB = findIncoming(phi, b.label());
            if (fromB == null) continue;
            IrOperand value = mapPhiValue(fromB.value(), bDefs, phiMap, env, null);
            mapped.add(new MappedPhi(phi.dest(), value));
        }

        boolean predJumpsToTarget = terminatorTargets(pred.terminator(), targetLabel);
        boolean direct = b.instructions().isEmpty();
        if (direct) {
            for (MappedPhi mp : mapped) {
                if (mp.value() instanceof Var v && bDefs.contains(v.name())) {
                    direct = false;
                    break;
                }
                if (predJumpsToTarget && hasConflictingIncoming(target, pred.label(), mp, subst)) {
                    direct = false;
                    break;
                }
            }
        }

        IrBlock newB = new IrBlock(b.label(), removeIncomingFromPhis(b.phis(), pred.label()),
                b.instructions(), b.terminator());

        if (direct) {
            IrBlock newTarget = addPhiIncomings(target, mapped, pred.label());
            IrBlock newPred = new IrBlock(pred.label(), pred.phis(), pred.instructions(),
                    redirectTerminator(pred.terminator(), b.label(), targetLabel));
            return new ThreadResult(b.label(), pred.label(), targetLabel,
                    newB, newPred, newTarget, null, null);
        }

        // Do not clone allocas into non-entry blocks
        for (IrInst inst : b.instructions()) {
            if (inst instanceof Alloca) {
                return null;
            }
        }

        Set<String> names = IrPassContext.collectNames(blocks);
        String threadLabel = IrPassContext.freshName(names, b.label() + ".thread");
        Map<String, IrOperand> valueMapping = new HashMap<>(phiMap);
        List<IrInst> clonedInsts = new ArrayList<>(b.instructions().size());
        for (IrInst inst : b.instructions()) {
            IrInst cloned = cloneInst(inst, env, valueMapping, names);
            clonedInsts.add(cloned);
        }
        IrBlock threadBlock = new IrBlock(threadLabel, List.of(), clonedInsts, new Br(targetLabel));

        IrBlock newTarget = new IrBlock(target.label(), addClonedPhiIncomings(target, b,
                bDefs, phiMap, env, valueMapping, threadLabel),
                target.instructions(), target.terminator());
        IrBlock newPred = new IrBlock(pred.label(), pred.phis(), pred.instructions(),
                redirectTerminator(pred.terminator(), b.label(), threadLabel));
        return new ThreadResult(b.label(), pred.label(), targetLabel,
                newB, newPred, newTarget, threadLabel, threadBlock);
    }

    private static List<IrBlock> applyThread(List<IrBlock> blocks, ThreadResult result) {
        List<IrBlock> out = new ArrayList<>(blocks.size() + 1);
        for (IrBlock b : blocks) {
            if (b.label().equals(result.bLabel())) {
                out.add(result.newB());
            } else if (b.label().equals(result.predLabel())) {
                out.add(result.newPred());
                if (result.threadBlock() != null) out.add(result.threadBlock());
            } else if (b.label().equals(result.targetLabel())) {
                out.add(result.newTarget());
            } else {
                out.add(b);
            }
        }
        return out;
    }

    private static Cfg buildCfg(List<IrBlock> blocks) {
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : blocks) byLabel.put(b.label(), b);
        Set<String> reachable = IrPassContext.reachableLabels(blocks);
        String entry = blocks.get(0).label();
        Map<String, Set<String>> predSets = new HashMap<>();
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) continue;
            for (String s : successors(b.terminator())) {
                if (reachable.contains(s)) {
                    predSets.computeIfAbsent(s, ignored -> new LinkedHashSet<>()).add(b.label());
                }
            }
        }
        Map<String, List<String>> preds = new HashMap<>();
        for (Map.Entry<String, Set<String>> e : predSets.entrySet()) {
            preds.put(e.getKey(), new ArrayList<>(e.getValue()));
        }
        Map<String, String> idoms = IrPassContext.computeIdoms(entry, reachable, preds, byLabel);
        Set<String> loopHeaders = new HashSet<>();
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) continue;
            for (String s : successors(b.terminator())) {
                if (reachable.contains(s) && dominates(idoms, entry, s, b.label())) {
                    loopHeaders.add(s);
                }
            }
        }
        return new Cfg(byLabel, reachable, preds, idoms, loopHeaders, entry);
    }

    private static boolean dominates(Map<String, String> idoms, String entry, String a, String b) {
        if (a.equals(b)) return true;
        String cur = b;
        Set<String> seen = new HashSet<>();
        while (cur != null && seen.add(cur)) {
            if (cur.equals(a)) return true;
            if (cur.equals(entry)) break;
            cur = idoms.get(cur);
        }
        return false;
    }

    private static List<String> successors(IrTerminator term) {
        return switch (term) {
            case Br(String t) -> List.of(t);
            case CondBr(IrOperand ignored, String t, String f) -> t.equals(f) ? List.of(t) : List.of(t, f);
            case Switch(IrType ignored, IrOperand ignored2, String def, List<SwitchCase> cases) -> {
                Set<String> out = new LinkedHashSet<>();
                out.add(def);
                for (SwitchCase c : cases) out.add(c.target());
                yield new ArrayList<>(out);
            }
            default -> List.of();
        };
    }

    private static Set<String> collectDefs(IrBlock b) {
        Set<String> defs = new HashSet<>();
        for (IrPhi phi : b.phis()) defs.add(phi.dest());
        for (IrInst inst : b.instructions()) {
            String dest = IrPassContext.destOf(inst);
            if (dest != null) defs.add(dest);
        }
        return defs;
    }

    private static boolean isDominanceSafe(List<IrBlock> blocks, Cfg cfg, IrBlock b,
                                           String targetLabel, Set<String> bDefs) {
        if (bDefs.isEmpty()) return true;
        for (IrBlock other : blocks) {
            if (!cfg.reachable().contains(other.label()) || other.label().equals(b.label())) continue;
            boolean isTarget = other.label().equals(targetLabel);
            for (IrPhi phi : other.phis()) {
                for (IrIncoming inc : phi.incomings()) {
                    if (!(inc.value() instanceof Var v) || !bDefs.contains(v.name())) continue;
                    if (!(isTarget && inc.predLabel().equals(b.label()))) return false;
                }
            }
            Map<String, Integer> uses = new HashMap<>();
            for (IrInst inst : other.instructions()) IrPassContext.countInstUses(inst, uses);
            IrPassContext.countTermUses(other.terminator(), uses);
            for (String name : uses.keySet()) {
                if (bDefs.contains(name)) return false;
            }
        }
        return true;
    }

    private static void collectPredFacts(IrBlock pred, String bLabel,
                                         Map<String, IrOperand> env,
                                         List<IrOperand[]> inequalities) {
        IrTerminator term = pred.terminator();
        if (term instanceof CondBr(IrOperand cond, String trueTarget, String falseTarget)) {
            boolean onlyTrue = trueTarget.equals(bLabel) && !falseTarget.equals(bLabel);
            boolean onlyFalse = falseTarget.equals(bLabel) && !trueTarget.equals(bLabel);
            if (!onlyTrue && !onlyFalse) return;
            long fact = onlyTrue ? 1L : 0L;
            if (cond instanceof Var cv) {
                env.put(cv.name(), new IntConst(fact, IrType.I1));
            }
            String condName = cond instanceof Var cv ? cv.name() : null;
            if (condName == null) return;
            for (IrInst inst : pred.instructions()) {
                if (!(inst instanceof ICmp cmp) || !cmp.dest().equals(condName)) continue;
                IrOperand l = IrPassContext.resolve(cmp.lhs(), env);
                IrOperand r = IrPassContext.resolve(cmp.rhs(), env);
                String p = cmp.pred();
                if ((fact == 1L && p.equals("eq")) || (fact == 0L && p.equals("ne"))) {
                    addEquality(l, r, env);
                } else if ((fact == 0L && p.equals("eq")) || (fact == 1L && p.equals("ne"))) {
                    inequalities.add(new IrOperand[]{l, r});
                }
                break;
            }
        } else if (term instanceof Switch(IrType type, IrOperand val, String def, List<SwitchCase> cases)) {
            if (def.equals(bLabel)) return;
            Long uniqueCase = null;
            for (SwitchCase c : cases) {
                if (!c.target().equals(bLabel)) continue;
                if (uniqueCase != null) {
                    uniqueCase = null;
                    break;
                }
                uniqueCase = type == IrType.I1 ? (c.value() & 1L) : type.narrowSigned(c.value());
            }
            if (uniqueCase != null && val instanceof Var sv) {
                env.put(sv.name(), new IntConst(uniqueCase, type));
            }
        }
    }

    private static void addEquality(IrOperand l, IrOperand r, Map<String, IrOperand> env) {
        if (l instanceof Var lv && !env.containsKey(lv.name()) && !IrPassContext.isSelfRef(r, lv.name())) {
            env.put(lv.name(), r);
        } else if (r instanceof Var rv && !env.containsKey(rv.name()) && !IrPassContext.isSelfRef(l, rv.name())) {
            env.put(rv.name(), l);
        }
    }

    private static void evalInst(IrInst inst, Map<String, IrOperand> env, List<IrOperand[]> inequalities) {
        String dest = IrPassContext.destOf(inst);
        if (dest == null) return;
        IrOperand result = switch (inst) {
            case BinOp b -> FoldAndPropagatePass.tryFoldBinOp(b.op(), b.type(),
                    IrPassContext.resolve(b.lhs(), env), IrPassContext.resolve(b.rhs(), env), b.flags());
            case ICmp c -> evalICmpWithFacts(c.pred(), c.type(),
                    IrPassContext.resolve(c.lhs(), env), IrPassContext.resolve(c.rhs(), env), inequalities);
            case FCmp c -> {
                IrOperand l = IrPassContext.resolve(c.lhs(), env);
                IrOperand r = IrPassContext.resolve(c.rhs(), env);
                if (l instanceof intrinsic.llvm.LlvmIr.FloatConst lc
                        && r instanceof intrinsic.llvm.LlvmIr.FloatConst rc) {
                    yield new IntConst(FoldAndPropagatePass.evalFCmp(c.pred(), c.type(), lc.value(), rc.value())
                            ? 1L : 0L, IrType.I1);
                }
                yield null;
            }
            case Cast c -> {
                IrOperand v = IrPassContext.resolve(c.value(), env);
                if (c.srcType() == c.dstType() && FoldAndPropagatePass.isIdentityCast(c.op())) yield v;
                if (v instanceof IntConst ic) {
                    yield FoldAndPropagatePass.tryFoldIntCast(c.op(), c.srcType(), ic.value(), c.dstType());
                }
                yield null;
            }
            case Select s -> {
                IrOperand cd = IrPassContext.resolve(s.cond(), env);
                IrOperand t = IrPassContext.resolve(s.trueVal(), env);
                IrOperand f = IrPassContext.resolve(s.falseVal(), env);
                if (cd instanceof IntConst ic) yield (ic.value() & 1L) != 0L ? t : f;
                if (t.equals(f)) yield t;
                yield null;
            }
            case Freeze f -> {
                IrOperand v = IrPassContext.resolve(f.value(), env);
                if (v instanceof IntConst || v instanceof intrinsic.llvm.LlvmIr.FloatConst || v instanceof NullPtr) {
                    yield v;
                }
                yield null;
            }
            default -> null;
        };
        if (result != null && !IrPassContext.isSelfRef(result, dest)) {
            env.put(dest, result);
        }
    }

    private static IrOperand evalICmpWithFacts(String pred, IrType type, IrOperand l, IrOperand r,
                                               List<IrOperand[]> inequalities) {
        if (l instanceof IntConst lc && r instanceof IntConst rc) {
            return new IntConst(FoldAndPropagatePass.evalICmp(pred, type, lc.value(), rc.value()) ? 1L : 0L,
                    IrType.I1);
        }
        if (l.equals(r)) {
            if (pred.equals("eq")) return new IntConst(1L, IrType.I1);
            if (pred.equals("ne")) return new IntConst(0L, IrType.I1);
        }
        for (IrOperand[] pair : inequalities) {
            if ((pair[0].equals(l) && pair[1].equals(r)) || (pair[0].equals(r) && pair[1].equals(l))) {
                if (pred.equals("eq")) return new IntConst(0L, IrType.I1);
                if (pred.equals("ne")) return new IntConst(1L, IrType.I1);
            }
        }
        return null;
    }

    private static String resolveTarget(IrTerminator term, Map<String, IrOperand> env) {
        return switch (term) {
            case CondBr(IrOperand cond, String t, String f) -> {
                if (t.equals(f)) yield null;
                IrOperand c = IrPassContext.resolve(cond, env);
                yield c instanceof IntConst ic ? ((ic.value() & 1L) != 0L ? t : f) : null;
            }
            case Switch(IrType type, IrOperand val, String def, List<SwitchCase> cases) -> {
                IrOperand v = IrPassContext.resolve(val, env);
                if (!(v instanceof IntConst ic)) yield null;
                long key = type.narrowUnsigned(ic.value());
                String target = def;
                for (SwitchCase c : cases) {
                    if (type.narrowUnsigned(c.value()) == key) {
                        target = c.target();
                        break;
                    }
                }
                yield target;
            }
            default -> null;
        };
    }

    private static IrOperand mapPhiValue(IrOperand value, Set<String> bDefs,
                                         Map<String, IrOperand> phiMap, Map<String, IrOperand> env,
                                         Map<String, IrOperand> valueMapping) {
        if (value instanceof Var v && bDefs.contains(v.name())) {
            if (valueMapping != null) {
                IrOperand mapped = valueMapping.get(v.name());
                if (mapped != null) return mapped;
            }
            return phiMap.getOrDefault(v.name(), value);
        }
        return IrPassContext.resolve(value, env);
    }

    private static boolean hasConflictingIncoming(IrBlock target, String predLabel,
                                                  MappedPhi mp, Map<String, IrOperand> subst) {
        IrPhi phi = findPhi(target, mp.dest());
        if (phi == null) return false;
        IrIncoming existing = findIncoming(phi, predLabel);
        if (existing == null) return true;
        return !IrPassContext.resolve(existing.value(), subst == null ? Map.of() : subst).equals(mp.value());
    }

    private static IrBlock addPhiIncomings(IrBlock target, List<MappedPhi> mapped, String predLabel) {
        if (mapped.isEmpty()) return target;
        Map<String, IrOperand> byDest = new HashMap<>();
        for (MappedPhi mp : mapped) byDest.put(mp.dest(), mp.value());
        List<IrPhi> newPhis = new ArrayList<>(target.phis().size());
        for (IrPhi phi : target.phis()) {
            IrOperand value = byDest.get(phi.dest());
            if (value == null || findIncoming(phi, predLabel) != null) {
                newPhis.add(phi);
                continue;
            }
            List<IrIncoming> incomings = new ArrayList<>(phi.incomings());
            incomings.add(new IrIncoming(value, predLabel));
            newPhis.add(new IrPhi(phi.dest(), phi.type(), incomings, phi.fastMathFlags()));
        }
        return new IrBlock(target.label(), newPhis, target.instructions(), target.terminator());
    }

    private static List<IrPhi> addClonedPhiIncomings(IrBlock target, IrBlock b, Set<String> bDefs,
                                                     Map<String, IrOperand> phiMap,
                                                     Map<String, IrOperand> env,
                                                     Map<String, IrOperand> valueMapping,
                                                     String threadLabel) {
        List<IrPhi> newPhis = new ArrayList<>(target.phis().size());
        for (IrPhi phi : target.phis()) {
            IrIncoming fromB = findIncoming(phi, b.label());
            if (fromB == null) {
                newPhis.add(phi);
                continue;
            }
            IrOperand value = mapPhiValue(fromB.value(), bDefs, phiMap, env, valueMapping);
            List<IrIncoming> incomings = new ArrayList<>(phi.incomings());
            incomings.add(new IrIncoming(value, threadLabel));
            newPhis.add(new IrPhi(phi.dest(), phi.type(), incomings, phi.fastMathFlags()));
        }
        return newPhis;
    }

    private static IrInst cloneInst(IrInst inst, Map<String, IrOperand> env,
                                    Map<String, IrOperand> valueMapping, Set<String> names) {
        String dest = IrPassContext.destOf(inst);
        String fresh = dest == null ? null : IrPassContext.freshName(names, dest);
        IrOperand mappedDest = fresh == null ? null : new Var(fresh, destType(inst));
        IrInst cloned = switch (inst) {
            case BinOp b -> new BinOp(fresh, b.op(), b.type(), mapOperand(b.lhs(), env, valueMapping),
                    mapOperand(b.rhs(), env, valueMapping), b.flags());
            case FNeg f -> new FNeg(fresh, f.type(), mapOperand(f.operand(), env, valueMapping), f.fastMathFlags());
            case ICmp c -> new ICmp(fresh, c.pred(), c.type(), mapOperand(c.lhs(), env, valueMapping),
                    mapOperand(c.rhs(), env, valueMapping), c.flags());
            case FCmp c -> new FCmp(fresh, c.pred(), c.type(), mapOperand(c.lhs(), env, valueMapping),
                    mapOperand(c.rhs(), env, valueMapping), c.fastMathFlags());
            case Cast c -> new Cast(fresh, c.op(), c.srcType(), mapOperand(c.value(), env, valueMapping),
                    c.dstType(), c.flags());
            case Select s -> new Select(fresh, s.type(), mapOperand(s.cond(), env, valueMapping),
                    mapOperand(s.trueVal(), env, valueMapping),
                    mapOperand(s.falseVal(), env, valueMapping), s.fastMathFlags());
            case Gep g -> new Gep(fresh, g.strideBytes(), mapOperand(g.base(), env, valueMapping),
                    mapOperand(g.index(), env, valueMapping), g.flags());
            case Load l -> new Load(fresh, l.type(), mapOperand(l.addr(), env, valueMapping),
                    l.isVolatile(), l.ordering(), l.align());
            case Store s -> new Store(s.type(), mapOperand(s.value(), env, valueMapping),
                    mapOperand(s.addr(), env, valueMapping), s.isVolatile(), s.ordering(), s.align());
            case Call c -> {
                List<IrOperand> args = new ArrayList<>(c.args().size());
                for (IrOperand arg : c.args()) args.add(mapOperand(arg, env, valueMapping));
                yield new Call(fresh, c.retType(), c.callee(), args, c.fastMathFlags(), c.tailKind());
            }
            case Freeze f -> new Freeze(fresh, f.type(), mapOperand(f.value(), env, valueMapping));
            case Alloca a -> new Alloca(fresh, a.allocType(), a.arrayCount(), a.align());
        };
        if (mappedDest != null) valueMapping.put(dest, mappedDest);
        return cloned;
    }

    private static IrOperand mapOperand(IrOperand op, Map<String, IrOperand> env,
                                        Map<String, IrOperand> valueMapping) {
        if (op instanceof Var v) {
            IrOperand mapped = valueMapping.get(v.name());
            if (mapped != null) return mapped;
        }
        return IrPassContext.resolve(op, env);
    }

    private static IrType destType(IrInst inst) {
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

    private static IrTerminator redirectTerminator(IrTerminator term, String from, String to) {
        return switch (term) {
            case Br(String t) -> t.equals(from) ? new Br(to) : term;
            case CondBr(IrOperand cond, String t, String f) ->
                    new CondBr(cond, t.equals(from) ? to : t, f.equals(from) ? to : f);
            case Switch(IrType type, IrOperand val, String def, List<SwitchCase> cases) -> {
                boolean changed = def.equals(from);
                List<SwitchCase> newCases = new ArrayList<>(cases.size());
                for (SwitchCase c : cases) {
                    String t = c.target().equals(from) ? to : c.target();
                    changed = changed || !t.equals(c.target());
                    newCases.add(new SwitchCase(c.value(), t));
                }
                yield changed ? new Switch(type, val, def.equals(from) ? to : def, newCases) : term;
            }
            default -> term;
        };
    }

    private static boolean terminatorTargets(IrTerminator term, String target) {
        for (String s : successors(term)) {
            if (s.equals(target)) return true;
        }
        return false;
    }

    private static List<IrPhi> removeIncomingFromPhis(List<IrPhi> phis, String predLabel) {
        List<IrPhi> out = new ArrayList<>(phis.size());
        for (IrPhi phi : phis) {
            List<IrIncoming> kept = new ArrayList<>(phi.incomings().size());
            for (IrIncoming inc : phi.incomings()) {
                if (!inc.predLabel().equals(predLabel)) kept.add(inc);
            }
            out.add(new IrPhi(phi.dest(), phi.type(), kept, phi.fastMathFlags()));
        }
        return out;
    }

    private static IrPhi findPhi(IrBlock b, String dest) {
        for (IrPhi phi : b.phis()) {
            if (phi.dest().equals(dest)) return phi;
        }
        return null;
    }

    private static IrIncoming findIncoming(IrPhi phi, String predLabel) {
        for (IrIncoming inc : phi.incomings()) {
            if (inc.predLabel().equals(predLabel)) return inc;
        }
        return null;
    }
}
