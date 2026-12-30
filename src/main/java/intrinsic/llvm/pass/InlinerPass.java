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
 * The inlining and call-site cost analysis logic comes from
 * llvm/lib/Transforms/IPO/Inliner.cpp and
 * llvm/lib/Analysis/InlineCost.cpp.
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
import intrinsic.llvm.LlvmIr.FloatConst;
import intrinsic.llvm.LlvmIr.Freeze;
import intrinsic.llvm.LlvmIr.Gep;
import intrinsic.llvm.LlvmIr.ICmp;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrModule;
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
import intrinsic.llvm.LlvmIr.TailKind;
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

public final class InlinerPass {
    private static final int MAX_INLINE_ROUNDS = 4;

    private record CallSite(int blockIndex, int instIndex, String calleeName) {}

    private InlinerPass() {
    }

    public static IrModule inlineModule(IrModule module) {
        return inlineModule(module, null, Map.of());
    }

    public static IrModule inlineModule(IrModule module, String entryFunctionName, Map<String, IrOperand> entryConstants) {
        if (module == null || module.functions().isEmpty()) {
            return module;
        }
        Map<String, IrFunction> byName = new LinkedHashMap<>();
        for (IrFunction fn : module.functions()) {
            byName.put(fn.name(), fn);
        }

        Set<String> recursive = findRecursiveFunctions(byName);
        List<String> order = bottomUpOrder(byName, recursive);
        Map<String, IrOperand> entryConstMap = entryConstants == null ? Map.of() : entryConstants;

        boolean changed = false;
        for (int round = 0; round < MAX_INLINE_ROUNDS; round++) {
            boolean roundChanged = false;
            for (String name : order) {
                IrFunction fn = byName.get(name);
                if (fn == null || fn.blocks().isEmpty()) continue;
                Map<String, IrOperand> initialConsts = name.equals(entryFunctionName) ? entryConstMap : Map.of();
                IrFunction inlined = inlineInFunction(fn, byName, recursive, initialConsts);
                if (inlined != fn) {
                    byName.put(name, inlined);
                    roundChanged = true;
                    changed = true;
                }
            }
            if (!roundChanged) break;
        }

        if (!changed) return module;
        List<IrFunction> out = new ArrayList<>(module.functions().size());
        for (IrFunction fn : module.functions()) {
            out.add(byName.getOrDefault(fn.name(), fn));
        }
        return new IrModule(out);
    }

    private static IrFunction inlineInFunction(IrFunction caller, Map<String, IrFunction> byName,
                                               Set<String> recursive, Map<String, IrOperand> entryConstants) {
        List<IrBlock> blocks = copyBlocks(caller.blocks());
        boolean changed = false;
        Set<String> names = IrPassContext.collectNames(blocks);
        for (IrParam p : caller.params()) {
            names.add(p.name());
        }

        Map<String, Integer> loopDepth = computeLoopDepths(blocks);

        int guard = 0;
        while (guard++ < 256) {
            CallSite site = findInlineCandidate(blocks, byName, recursive, names, caller.params(), loopDepth, entryConstants);
            if (site == null) break;
            IrBlock block = blocks.get(site.blockIndex());
            Call call = (Call) block.instructions().get(site.instIndex());
            IrFunction callee = byName.get(calleeName(call.callee()));
            InlineResult result = inlineCall(blocks, site.blockIndex(), site.instIndex(), call, callee, names);
            if (result == null) {
                break;
            }
            blocks = result.blocks();
            changed = true;
            loopDepth = computeLoopDepths(blocks);
        }
        if (!changed) return caller;
        return new IrFunction(caller.name(), caller.returnType(), new ArrayList<>(caller.params()), blocks,
                caller.alwaysInline(), caller.inlineHint(), caller.noInline());
    }

    private static CallSite findInlineCandidate(List<IrBlock> blocks, Map<String, IrFunction> byName,
                                                Set<String> recursive, Set<String> names,
                                                List<IrParam> callerParams,
                                                Map<String, Integer> loopDepth,
                                                Map<String, IrOperand> entryConstants) {
        for (int bi = 0; bi < blocks.size(); bi++) {
            IrBlock b = blocks.get(bi);
            for (int ii = 0; ii < b.instructions().size(); ii++) {
                IrInst inst = b.instructions().get(ii);
                if (!(inst instanceof Call call)) continue;
                String calleeName = calleeName(call.callee());
                if (calleeName == null || calleeName.startsWith("llvm.")) continue;
                if (recursive.contains(calleeName)) continue;
                IrFunction callee = byName.get(calleeName);
                if (callee == null || callee.blocks().isEmpty()) continue;
                if (!callee.blocks().get(0).phis().isEmpty()) continue;
                if (callee.noInline()) continue;
                if (call.args().size() != callee.params().size()) continue;
                if (!argTypesMatch(call, callee)) continue;
                Map<String, IrOperand> constArgs = bindConstantArgs(callee, call, entryConstants);
                Analysis analysis = analyzeSpecialized(callee, constArgs);
                int callerInstCount = countInsts(blocks);
                int depth = loopDepth.getOrDefault(b.label(), 0);
                boolean ok = ProfitabilityModel.shouldInlineCallSite(
                        analysis.specializedInstCost(),
                        callerInstCount,
                        depth,
                        analysis.prunedBranches(),
                        analysis.constantArgs(),
                        analysis.allocaCount(),
                        callee.alwaysInline(),
                        callee.inlineHint(),
                        callee.noInline());
                if (ok) {
                    return new CallSite(bi, ii, calleeName);
                }
            }
        }
        return null;
    }

    private static boolean argTypesMatch(Call call, IrFunction callee) {
        for (int i = 0; i < call.args().size(); i++) {
            if (call.args().get(i).type() != callee.params().get(i).type()) return false;
        }
        return call.retType() == callee.returnType();
    }

    private static String calleeName(String callee) {
        if (callee == null) return null;
        return callee.startsWith("@") ? callee.substring(1) : callee;
    }

    private static Map<String, IrOperand> bindConstantArgs(IrFunction callee, Call call, Map<String, IrOperand> entryConstants) {
        Map<String, IrOperand> map = new HashMap<>();
        for (int i = 0; i < callee.params().size() && i < call.args().size(); i++) {
            IrOperand arg = IrPassContext.resolve(call.args().get(i), entryConstants);
            if (arg instanceof IntConst || arg instanceof FloatConst || arg instanceof NullPtr) {
                map.put(callee.params().get(i).name(), arg);
            }
        }
        return map;
    }

    private record Analysis(int specializedInstCost, int prunedBranches, int constantArgs, int allocaCount) {}

    private static Analysis analyzeSpecialized(IrFunction callee, Map<String, IrOperand> constArgs) {
        // Analyze a temporary copy so the original callee is never mutated
        List<IrBlock> blocks = copyBlocks(callee.blocks());
        Map<String, IrOperand> subst = new HashMap<>(constArgs);
        List<IrParam> remaining = new ArrayList<>();
        for (IrParam p : callee.params()) {
            if (!constArgs.containsKey(p.name())) remaining.add(p);
        }
        // Simulate the same constant fold and CFG cleanup the optimizer would run
        blocks = SccpPass.run(blocks, remaining, subst);
        blocks = FoldAndPropagatePass.foldAndPropagate(blocks, subst);
        blocks = CfgSimplifyPass.pruneUnreachableBlocks(blocks);
        blocks = CfgSimplifyPass.collapseSinglePhis(blocks, subst);
        blocks = FoldAndPropagatePass.foldAndPropagate(blocks, subst);
        blocks = CfgSimplifyPass.mergeLinearBlocks(blocks);

        int cost = 0;
        int allocas = 0;
        for (IrBlock b : blocks) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Alloca) allocas++;
                cost += instCost(inst);
            }
            cost += termCost(b.terminator());
        }
        int prunedBranches = countBranches(callee.blocks()) - countBranches(blocks);
        if (prunedBranches < 0) prunedBranches = 0;
        return new Analysis(cost, prunedBranches, constArgs.size(), allocas);
    }

    private static int countBranches(List<IrBlock> blocks) {
        int n = 0;
        for (IrBlock b : blocks) {
            if (b.terminator() instanceof CondBr || b.terminator() instanceof Switch) n++;
        }
        return n;
    }

    private static int instCost(IrInst inst) {
        return switch (inst) {
            case Alloca ignored -> 0;
            case Load ignored -> 4;
            case Store ignored -> 4;
            case Call ignored -> 10;
            case Gep ignored -> 1;
            case Cast ignored -> 1;
            case Select ignored -> 1;
            case ICmp ignored -> 1;
            case FCmp ignored -> 1;
            case BinOp ignored -> 1;
            case FNeg ignored -> 1;
            case Freeze ignored -> 0;
        };
    }

    private static int termCost(IrTerminator term) {
        return switch (term) {
            case Br ignored -> 0;
            case Ret ignored -> 1;
            case CondBr ignored -> 1;
            case Switch ignored -> 2;
            case Unreachable ignored -> 0;
        };
    }

    private static int countInsts(List<IrBlock> blocks) {
        int n = 0;
        for (IrBlock b : blocks) n += b.instructions().size();
        return n;
    }

    private record InlineResult(List<IrBlock> blocks) {}


    private static InlineResult inlineSingleBlock(List<IrBlock> blocks, int blockIndex, int instIndex,
                                                  IrBlock b, Call call, IrFunction callee, IrBlock only,
                                                  Set<String> names) {
        Map<String, String> valueMap = new HashMap<>();
        for (IrInst inst : only.instructions()) {
            String d = IrPassContext.destOf(inst);
            if (d != null) valueMap.put(d, IrPassContext.freshName(names, d + ".inl"));
        }
        Map<String, IrOperand> argSubst = new HashMap<>();
        for (int i = 0; i < callee.params().size() && i < call.args().size(); i++) {
            argSubst.put(callee.params().get(i).name(), call.args().get(i));
        }

        List<IrInst> spliced = new ArrayList<>();
        List<IrInst> hoistedAllocas = new ArrayList<>();
        for (IrInst inst : only.instructions()) {
            IrInst remapped = remapInst(inst, valueMap, argSubst);
            if (remapped instanceof Alloca) hoistedAllocas.add(remapped);
            else spliced.add(remapped);
        }

        Map<String, IrOperand> callDestSubst = new HashMap<>();
        if (only.terminator() instanceof Ret ret) {
            if (call.dest() != null && ret.value() != null) {
                callDestSubst.put(call.dest(), remapOperand(ret.value(), valueMap, argSubst));
            } else if (call.dest() != null && ret.value() == null) {
                callDestSubst.put(call.dest(), zeroConst(call.retType()));
            }
        } else if (only.terminator() instanceof Unreachable) {
            if (call.dest() != null) callDestSubst.put(call.dest(), zeroConst(call.retType()));
            List<IrInst> before = new ArrayList<>();
            for (int i = 0; i < instIndex; i++) before.add(b.instructions().get(i));
            before.addAll(spliced);
            IrBlock newB = new IrBlock(b.label(), b.phis(), before, new Unreachable());
            List<IrBlock> newBlocks = new ArrayList<>(blocks);
            newBlocks.set(blockIndex, newB);
            if (!hoistedAllocas.isEmpty()) {
                newBlocks = hoistAllocas(newBlocks, blockIndex, hoistedAllocas);
            }
            newBlocks = removePhiIncomingsFrom(newBlocks, b.label());
            newBlocks = materializeSubst(newBlocks, callDestSubst);
            return new InlineResult(newBlocks);
        }

        List<IrInst> merged = new ArrayList<>(b.instructions().size() + spliced.size());
        for (int i = 0; i < instIndex; i++) merged.add(b.instructions().get(i));
        merged.addAll(spliced);
        for (int i = instIndex + 1; i < b.instructions().size(); i++) merged.add(b.instructions().get(i));

        IrBlock newB = new IrBlock(b.label(), b.phis(), merged, b.terminator());
        List<IrBlock> newBlocks = new ArrayList<>(blocks);
        newBlocks.set(blockIndex, newB);
        if (!hoistedAllocas.isEmpty()) {
            newBlocks = hoistAllocas(newBlocks, blockIndex, hoistedAllocas);
        }
        if (!callDestSubst.isEmpty()) {
            newBlocks = materializeSubst(newBlocks, callDestSubst);
        }
        return new InlineResult(newBlocks);
    }

    private static List<IrBlock> hoistAllocas(List<IrBlock> blocks, int sourceBlockIndex, List<IrInst> hoistedAllocas) {
        int entryIdx = 0;
        IrBlock entry = blocks.get(entryIdx);
        List<IrInst> merged = new ArrayList<>(hoistedAllocas.size() + entry.instructions().size());
        int insertPos = 0;
        for (int i = 0; i < entry.instructions().size(); i++) {
            if (entry.instructions().get(i) instanceof Alloca) insertPos = i + 1;
            else break;
        }
        for (int i = 0; i < insertPos; i++) merged.add(entry.instructions().get(i));
        merged.addAll(hoistedAllocas);
        for (int i = insertPos; i < entry.instructions().size(); i++) merged.add(entry.instructions().get(i));
        List<IrBlock> out = new ArrayList<>(blocks);
        out.set(entryIdx, new IrBlock(entry.label(), entry.phis(), merged, entry.terminator()));
        return out;
    }
    private static InlineResult inlineCall(List<IrBlock> blocks, int blockIndex, int instIndex,
                                           Call call, IrFunction callee, Set<String> names) {
        IrBlock b = blocks.get(blockIndex);
        // Fast path for single block callee: splice directly, preserving CFG shape
        if (callee.blocks().size() == 1 && callee.blocks().get(0).phis().isEmpty()) {
            IrBlock only = callee.blocks().get(0);
            if (only.terminator() instanceof Ret || only.terminator() instanceof Unreachable) {
                InlineResult fast = inlineSingleBlock(blocks, blockIndex, instIndex, b, call, callee, only, names);
                if (fast != null) return fast;
            }
        }
        String contLabel = IrPassContext.freshName(names, b.label() + ".inline.cont");
        String clonePrefix = b.label() + ".inl";

        Map<String, String> labelMap = new HashMap<>();
        for (IrBlock cb : callee.blocks()) {
            labelMap.put(cb.label(), IrPassContext.freshName(names, clonePrefix + "." + cb.label()));
        }
        Map<String, String> valueMap = new HashMap<>();
        for (IrBlock cb : callee.blocks()) {
            for (IrPhi phi : cb.phis()) {
                valueMap.put(phi.dest(), IrPassContext.freshName(names, phi.dest() + ".inl"));
            }
            for (IrInst inst : cb.instructions()) {
                String d = IrPassContext.destOf(inst);
                if (d != null) valueMap.put(d, IrPassContext.freshName(names, d + ".inl"));
            }
        }

        Map<String, IrOperand> argSubst = new HashMap<>();
        for (int i = 0; i < callee.params().size() && i < call.args().size(); i++) {
            argSubst.put(callee.params().get(i).name(), call.args().get(i));
        }

        List<IrBlock> cloned = new ArrayList<>();
        List<IrIncoming> retIncomings = new ArrayList<>();
        boolean hasRet = false;
        for (IrBlock cb : callee.blocks()) {
            String newLabel = labelMap.get(cb.label());
            List<IrPhi> phis = new ArrayList<>();
            for (IrPhi phi : cb.phis()) {
                List<IrIncoming> incomings = new ArrayList<>();
                for (IrIncoming in : phi.incomings()) {
                    String mappedPred = labelMap.getOrDefault(in.predLabel(), in.predLabel());
                    incomings.add(new IrIncoming(remapOperand(in.value(), valueMap, argSubst), mappedPred));
                }
                phis.add(new IrPhi(valueMap.get(phi.dest()), phi.type(), incomings, phi.fastMathFlags()));
            }
            List<IrInst> insts = new ArrayList<>();
            for (IrInst inst : cb.instructions()) {
                insts.add(remapInst(inst, valueMap, argSubst));
            }
            IrTerminator term = remapTerminator(cb.terminator(), valueMap, argSubst, labelMap);
            if (cb.terminator() instanceof Ret ret) {
                hasRet = true;
                if (ret.value() != null) {
                    retIncomings.add(new IrIncoming(remapOperand(ret.value(), valueMap, argSubst), newLabel));
                }
                term = new Br(contLabel);
            } else if (cb.terminator() instanceof Unreachable) {
                term = new Unreachable();
            }
            cloned.add(new IrBlock(newLabel, phis, insts, term));
        }

        List<IrInst> hoistedAllocas = new ArrayList<>();
        if (!cloned.isEmpty()) {
            IrBlock clonedEntry = cloned.get(0);
            List<IrInst> entryInsts = new ArrayList<>();
            for (IrInst inst : clonedEntry.instructions()) {
                if (inst instanceof Alloca) {
                    hoistedAllocas.add(inst);
                } else {
                    entryInsts.add(inst);
                }
            }
            cloned.set(0, new IrBlock(clonedEntry.label(), clonedEntry.phis(), entryInsts, clonedEntry.terminator()));
        }

        List<IrInst> before = new ArrayList<>();
        for (int i = 0; i < instIndex; i++) before.add(b.instructions().get(i));
        List<IrInst> after = new ArrayList<>();
        for (int i = instIndex + 1; i < b.instructions().size(); i++) after.add(b.instructions().get(i));

        String clonedEntryLabel = labelMap.get(callee.blocks().get(0).label());
        IrBlock beforeBlock = new IrBlock(b.label(), b.phis(), before, new Br(clonedEntryLabel));

        List<IrPhi> contPhis = new ArrayList<>();
        Map<String, IrOperand> callDestSubst = new HashMap<>();
        if (call.dest() != null) {
            if (!hasRet) {
                // No return edge reaches the continuation
            } else if (call.retType() == IrType.VOID) {
                // no value
            } else if (retIncomings.size() == 1) {
                callDestSubst.put(call.dest(), retIncomings.get(0).value());
            } else if (retIncomings.size() > 1) {
                String phiName = IrPassContext.freshName(names, call.dest() + ".inl.phi");
                contPhis.add(new IrPhi(phiName, call.retType(), retIncomings));
                callDestSubst.put(call.dest(), new Var(phiName, call.retType()));
            }
        }

        IrTerminator contTerm = b.terminator();
        if (!hasRet) {
            contTerm = new Unreachable();
            after.clear();
            contPhis.clear();
            if (call.dest() != null) {
                callDestSubst.put(call.dest(), zeroConst(call.retType()));
            }
        }

        IrBlock contBlock = new IrBlock(contLabel, contPhis, after, contTerm);

        List<IrBlock> newBlocks = new ArrayList<>(blocks.size() + cloned.size() + 1);
        for (int i = 0; i < blocks.size(); i++) {
            if (i == blockIndex) {
                newBlocks.add(beforeBlock);
                newBlocks.addAll(cloned);
                newBlocks.add(contBlock);
            } else {
                newBlocks.add(blocks.get(i));
            }
        }

        if (!hoistedAllocas.isEmpty()) {
            int entryIdx = 0;
            IrBlock entry = newBlocks.get(entryIdx);
            List<IrInst> merged = new ArrayList<>(hoistedAllocas.size() + entry.instructions().size());
            int insertPos = 0;
            for (int i = 0; i < entry.instructions().size(); i++) {
                if (entry.instructions().get(i) instanceof Alloca) {
                    insertPos = i + 1;
                } else {
                    break;
                }
            }
            for (int i = 0; i < insertPos; i++) merged.add(entry.instructions().get(i));
            merged.addAll(hoistedAllocas);
            for (int i = insertPos; i < entry.instructions().size(); i++) merged.add(entry.instructions().get(i));
            newBlocks.set(entryIdx, new IrBlock(entry.label(), entry.phis(), merged, entry.terminator()));
        }

        String oldLabel = b.label();
        newBlocks = rewritePhiPredLabels(newBlocks, oldLabel, contLabel);

        if (!hasRet) {
            newBlocks = removePhiIncomingsFrom(newBlocks, contLabel);
        }

        if (!callDestSubst.isEmpty()) {
            newBlocks = materializeSubst(newBlocks, callDestSubst);
        }

        return new InlineResult(newBlocks);
    }

    private static IrOperand remapOperand(IrOperand op, Map<String, String> valueMap, Map<String, IrOperand> argSubst) {
        if (op instanceof Var v) {
            IrOperand arg = argSubst.get(v.name());
            if (arg != null) return arg;
            String mapped = valueMap.get(v.name());
            if (mapped != null) return new Var(mapped, v.type());
            return v;
        }
        return op;
    }

    private static IrInst remapInst(IrInst inst, Map<String, String> valueMap, Map<String, IrOperand> argSubst) {
        return switch (inst) {
            case BinOp b -> new BinOp(valueMap.getOrDefault(b.dest(), b.dest()), b.op(), b.type(),
                    remapOperand(b.lhs(), valueMap, argSubst), remapOperand(b.rhs(), valueMap, argSubst), b.flags());
            case FNeg f -> new FNeg(valueMap.getOrDefault(f.dest(), f.dest()), f.type(),
                    remapOperand(f.operand(), valueMap, argSubst), f.fastMathFlags());
            case ICmp c -> new ICmp(valueMap.getOrDefault(c.dest(), c.dest()), c.pred(), c.type(),
                    remapOperand(c.lhs(), valueMap, argSubst), remapOperand(c.rhs(), valueMap, argSubst), c.flags());
            case FCmp c -> new FCmp(valueMap.getOrDefault(c.dest(), c.dest()), c.pred(), c.type(),
                    remapOperand(c.lhs(), valueMap, argSubst), remapOperand(c.rhs(), valueMap, argSubst), c.fastMathFlags());
            case Cast c -> new Cast(valueMap.getOrDefault(c.dest(), c.dest()), c.op(), c.srcType(),
                    remapOperand(c.value(), valueMap, argSubst), c.dstType(), c.flags());
            case Select s -> new Select(valueMap.getOrDefault(s.dest(), s.dest()), s.type(),
                    remapOperand(s.cond(), valueMap, argSubst),
                    remapOperand(s.trueVal(), valueMap, argSubst),
                    remapOperand(s.falseVal(), valueMap, argSubst), s.fastMathFlags());
            case Gep g -> new Gep(valueMap.getOrDefault(g.dest(), g.dest()), g.strideBytes(),
                    remapOperand(g.base(), valueMap, argSubst), remapOperand(g.index(), valueMap, argSubst), g.flags());
            case Load ld -> new Load(valueMap.getOrDefault(ld.dest(), ld.dest()), ld.type(),
                    remapOperand(ld.addr(), valueMap, argSubst), ld.isVolatile(), ld.ordering(), ld.align());
            case Store st -> new Store(st.type(), remapOperand(st.value(), valueMap, argSubst),
                    remapOperand(st.addr(), valueMap, argSubst), st.isVolatile(), st.ordering(), st.align());
            case Call c -> {
                List<IrOperand> args = new ArrayList<>(c.args().size());
                for (IrOperand a : c.args()) args.add(remapOperand(a, valueMap, argSubst));
                TailKind tail = c.tailKind() == TailKind.MUSTTAIL ? TailKind.NONE : c.tailKind();
                yield new Call(c.dest() == null ? null : valueMap.getOrDefault(c.dest(), c.dest()),
                        c.retType(), c.callee(), args, c.fastMathFlags(), tail);
            }
            case Freeze f -> new Freeze(valueMap.getOrDefault(f.dest(), f.dest()), f.type(),
                    remapOperand(f.value(), valueMap, argSubst));
            case Alloca a -> new Alloca(valueMap.getOrDefault(a.dest(), a.dest()), a.allocType(), a.arrayCount(), a.align());
        };
    }

    private static IrTerminator remapTerminator(IrTerminator term, Map<String, String> valueMap,
                                                Map<String, IrOperand> argSubst, Map<String, String> labelMap) {
        return switch (term) {
            case Ret r -> r.value() == null ? r : new Ret(r.type(), remapOperand(r.value(), valueMap, argSubst));
            case Br br -> new Br(labelMap.getOrDefault(br.target(), br.target()));
            case CondBr br -> new CondBr(remapOperand(br.cond(), valueMap, argSubst),
                    labelMap.getOrDefault(br.trueTarget(), br.trueTarget()),
                    labelMap.getOrDefault(br.falseTarget(), br.falseTarget()));
            case Switch sw -> {
                List<SwitchCase> cases = new ArrayList<>(sw.cases().size());
                for (SwitchCase c : sw.cases()) {
                    cases.add(new SwitchCase(c.value(), labelMap.getOrDefault(c.target(), c.target())));
                }
                yield new Switch(sw.type(), remapOperand(sw.value(), valueMap, argSubst),
                        labelMap.getOrDefault(sw.defaultTarget(), sw.defaultTarget()), cases);
            }
            case Unreachable u -> u;
        };
    }

    private static List<IrBlock> rewritePhiPredLabels(List<IrBlock> blocks, String oldLabel, String newLabel) {
        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            boolean changed = false;
            List<IrPhi> phis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                boolean phiChanged = false;
                List<IrIncoming> incomings = new ArrayList<>(phi.incomings().size());
                for (IrIncoming in : phi.incomings()) {
                    if (in.predLabel().equals(oldLabel)) {
                        incomings.add(new IrIncoming(in.value(), newLabel));
                        phiChanged = true;
                        changed = true;
                    } else {
                        incomings.add(in);
                    }
                }
                phis.add(phiChanged ? new IrPhi(phi.dest(), phi.type(), incomings, phi.fastMathFlags()) : phi);
            }
            out.add(changed ? new IrBlock(b.label(), phis, b.instructions(), b.terminator()) : b);
        }
        return out;
    }

    private static List<IrBlock> removePhiIncomingsFrom(List<IrBlock> blocks, String deadPred) {
        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            boolean changed = false;
            List<IrPhi> phis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                boolean phiChanged = false;
                List<IrIncoming> incomings = new ArrayList<>();
                for (IrIncoming in : phi.incomings()) {
                    if (in.predLabel().equals(deadPred)) {
                        phiChanged = true;
                        changed = true;
                    } else {
                        incomings.add(in);
                    }
                }
                phis.add(phiChanged ? new IrPhi(phi.dest(), phi.type(), incomings, phi.fastMathFlags()) : phi);
            }
            out.add(changed ? new IrBlock(b.label(), phis, b.instructions(), b.terminator()) : b);
        }
        return out;
    }

    private static List<IrBlock> materializeSubst(List<IrBlock> blocks, Map<String, IrOperand> subst) {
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
            out.add(new IrBlock(b.label(), phis, insts, resolveTerm(b.terminator(), subst)));
        }
        return out;
    }

    private static IrInst resolveInst(IrInst inst, Map<String, IrOperand> subst) {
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

    private static IrTerminator resolveTerm(IrTerminator term, Map<String, IrOperand> subst) {
        return switch (term) {
            case Ret ret -> ret.value() == null ? ret : new Ret(ret.type(), r(ret.value(), subst));
            case CondBr br -> new CondBr(r(br.cond(), subst), br.trueTarget(), br.falseTarget());
            case Switch sw -> new Switch(sw.type(), r(sw.value(), subst), sw.defaultTarget(), sw.cases());
            case Br b -> b;
            case Unreachable u -> u;
        };
    }

    private static IrOperand r(IrOperand op, Map<String, IrOperand> subst) {
        return IrPassContext.resolve(op, subst);
    }

    private static IrOperand zeroConst(IrType type) {
        if (type == IrType.PTR) return NullPtr.INSTANCE;
        if (type.isFloat()) return new FloatConst(0.0, type);
        return new IntConst(0L, type);
    }

    private static List<IrBlock> copyBlocks(List<IrBlock> blocks) {
        // IrBlock and instruction records are immutable, so shallow list copies are enough
        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            out.add(new IrBlock(b.label(), new ArrayList<>(b.phis()), new ArrayList<>(b.instructions()), b.terminator()));
        }
        return out;
    }

    private static Map<String, Integer> computeLoopDepths(List<IrBlock> blocks) {
        Map<String, Integer> depth = new HashMap<>();
        for (IrBlock b : blocks) depth.put(b.label(), 0);
        if (blocks.isEmpty()) return depth;
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : blocks) byLabel.put(b.label(), b);
        Set<String> reachable = IrPassContext.reachableLabels(blocks);
        Map<String, List<String>> preds = new HashMap<>();
        for (String l : byLabel.keySet()) preds.put(l, new ArrayList<>());
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) continue;
            for (String s : IrPassContext.reachableSuccessors(b.label(), reachable, byLabel)) {
                preds.computeIfAbsent(s, k -> new ArrayList<>()).add(b.label());
            }
        }
        String entry = blocks.get(0).label();
        Map<String, String> idom = IrPassContext.computeIdoms(entry, reachable, preds, byLabel);

        // Identify backedges and increment depth for natural loop bodies
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) continue;
            for (String succ : IrPassContext.reachableSuccessors(b.label(), reachable, byLabel)) {
                if (dominates(succ, b.label(), idom)) {
                    // Backedge b -> succ, where succ is the loop header
                    markLoop(succ, b.label(), preds, depth);
                }
            }
        }
        return depth;
    }

    private static void markLoop(String header, String latch, Map<String, List<String>> preds, Map<String, Integer> depth) {
        Deque<String> work = new ArrayDeque<>();
        Set<String> inLoop = new HashSet<>();
        inLoop.add(header);
        if (inLoop.add(latch)) work.add(latch);
        while (!work.isEmpty()) {
            String cur = work.removeFirst();
            for (String p : preds.getOrDefault(cur, List.of())) {
                if (inLoop.add(p)) work.add(p);
            }
        }
        for (String n : inLoop) {
            depth.put(n, depth.getOrDefault(n, 0) + 1);
        }
    }

    private static boolean dominates(String dom, String block, Map<String, String> idom) {
        if (dom.equals(block)) return true;
        String cur = block;
        Set<String> seen = new HashSet<>();
        while (cur != null && seen.add(cur)) {
            String p = idom.get(cur);
            if (p == null) return false;
            if (p.equals(dom)) return true;
            cur = p;
        }
        return false;
    }

    private static Set<String> findRecursiveFunctions(Map<String, IrFunction> byName) {
        Map<String, Set<String>> calls = new HashMap<>();
        for (Map.Entry<String, IrFunction> e : byName.entrySet()) {
            calls.put(e.getKey(), calleesOf(e.getValue(), byName));
        }
        List<List<String>> sccs = tarjanScc(new ArrayList<>(byName.keySet()), calls);
        Set<String> recursive = new HashSet<>();
        for (List<String> scc : sccs) {
            if (scc.size() > 1) {
                recursive.addAll(scc);
            } else if (scc.size() == 1) {
                String n = scc.get(0);
                if (calls.getOrDefault(n, Set.of()).contains(n)) recursive.add(n);
            }
        }
        return recursive;
    }

    private static List<String> bottomUpOrder(Map<String, IrFunction> byName, Set<String> recursive) {
        Map<String, Set<String>> calls = new HashMap<>();
        for (Map.Entry<String, IrFunction> e : byName.entrySet()) {
            Set<String> c = new HashSet<>();
            for (String t : calleesOf(e.getValue(), byName)) {
                if (byName.containsKey(t) && !recursive.contains(t)) {
                    c.add(t);
                }
            }
            calls.put(e.getKey(), c);
        }
        LinkedHashMap<String, Integer> state = new LinkedHashMap<>();
        for (String n : byName.keySet()) state.put(n, 0);
        List<String> order = new ArrayList<>();
        for (String n : byName.keySet()) {
            dfsOrder(n, calls, state, order);
        }
        return order;
    }

    private static void dfsOrder(String n, Map<String, Set<String>> calls, Map<String, Integer> state, List<String> order) {
        int st = state.getOrDefault(n, 0);
        if (st != 0) return;
        state.put(n, 1);
        for (String c : calls.getOrDefault(n, Set.of())) {
            if (state.getOrDefault(c, 0) == 0) dfsOrder(c, calls, state, order);
        }
        state.put(n, 2);
        order.add(n);
    }

    private static Set<String> calleesOf(IrFunction fn, Map<String, IrFunction> byName) {
        Set<String> out = new HashSet<>();
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Call c) {
                    String n = calleeName(c.callee());
                    if (n != null && byName.containsKey(n)) out.add(n);
                }
            }
        }
        return out;
    }

    private static List<List<String>> tarjanScc(List<String> nodes, Map<String, Set<String>> edges) {
        Map<String, Integer> index = new HashMap<>();
        Map<String, Integer> low = new HashMap<>();
        Deque<String> stack = new ArrayDeque<>();
        Set<String> onStack = new HashSet<>();
        int[] next = new int[]{0};
        List<List<String>> out = new ArrayList<>();
        for (String n : nodes) {
            if (!index.containsKey(n)) strongconnect(n, edges, index, low, stack, onStack, next, out);
        }
        return out;
    }

    private static void strongconnect(String v, Map<String, Set<String>> edges,
                                      Map<String, Integer> index, Map<String, Integer> low,
                                      Deque<String> stack, Set<String> onStack, int[] next,
                                      List<List<String>> out) {
        index.put(v, next[0]);
        low.put(v, next[0]);
        next[0]++;
        stack.push(v);
        onStack.add(v);
        for (String w : edges.getOrDefault(v, Set.of())) {
            if (!index.containsKey(w)) {
                strongconnect(w, edges, index, low, stack, onStack, next, out);
                low.put(v, Math.min(low.get(v), low.get(w)));
            } else if (onStack.contains(w)) {
                low.put(v, Math.min(low.get(v), index.get(w)));
            }
        }
        if (low.get(v).equals(index.get(v))) {
            List<String> comp = new ArrayList<>();
            String w;
            do {
                w = stack.pop();
                onStack.remove(w);
                comp.add(w);
            } while (!w.equals(v));
            out.add(comp);
        }
    }
}
