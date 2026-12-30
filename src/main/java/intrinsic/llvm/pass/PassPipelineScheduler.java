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
 * The New Pass Manager invalidation and analysis-caching model comes from
 * llvm/include/llvm/IR/PassManager.h.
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
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrTerminator;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.SwitchCase;
import intrinsic.llvm.LlvmIr.Unreachable;

import java.util.*;

public final class PassPipelineScheduler {
    public static final int ASPECT_SSA = 1 << 0;
    public static final int ASPECT_CONSTANTS = 1 << 1;
    public static final int ASPECT_CFG = 1 << 2;
    public static final int ASPECT_LOOPS = 1 << 3;
    public static final int ASPECT_MEMORY = 1 << 4;
    public static final int ASPECT_ALL = ASPECT_SSA | ASPECT_CONSTANTS | ASPECT_CFG | ASPECT_LOOPS | ASPECT_MEMORY;

    public static final int DEFAULT_MAX_EXECUTIONS = 128;

    @FunctionalInterface
    public interface PassAction {
        List<IrBlock> apply(List<IrBlock> blocks, List<IrParam> params, Map<String, IrOperand> subst);
    }

    public record ScheduledPass(
            String name,
            int priority,
            int readsMask,
            boolean requiresLoops,
            boolean requiresMemory,
            PassAction action) {
        public ScheduledPass {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(action, "action");
        }
    }

    public record ScheduleResult(
            List<IrBlock> blocks,
            int totalPassRuns,
            int skippedPassChecks,
            boolean converged,
            List<String> executedPassTrace) {
        public ScheduleResult {
            blocks = List.copyOf(blocks);
            executedPassTrace = List.copyOf(executedPassTrace);
        }
    }

    private record FunctionProfile(
            boolean hasLoops,
            boolean hasMemoryOps,
            int blockCount,
            int instCount,
            int stateHash) {
    }

    private record SeenKey(int passIndex, List<IrBlock> blocks, Map<String, IrOperand> subst) {
    }

    private PassPipelineScheduler() {
    }

    public static ScheduleResult run(List<IrBlock> blocks,
                                     List<IrParam> params,
                                     Map<String, IrOperand> subst,
                                     List<ScheduledPass> passes) {
        return run(blocks, params, subst, passes, DEFAULT_MAX_EXECUTIONS);
    }

    public static ScheduleResult run(List<IrBlock> blocks,
                                     List<IrParam> params,
                                     Map<String, IrOperand> subst,
                                     List<ScheduledPass> passes,
                                     int maxExecutions) {
        Objects.requireNonNull(blocks, "blocks");
        Objects.requireNonNull(params, "params");
        Objects.requireNonNull(subst, "subst");
        Objects.requireNonNull(passes, "passes");
        if (maxExecutions < 0) {
            throw new IllegalArgumentException("maxExecutions must not be negative");
        }

        List<ScheduledPass> ordered = new ArrayList<>(passes);
        ordered.sort(Comparator.comparingInt(ScheduledPass::priority).thenComparing(ScheduledPass::name));

        int[] pendingMask = new int[ordered.size()];
        Arrays.fill(pendingMask, ASPECT_ALL);
        Set<SeenKey> seenStates = new HashSet<>();
        List<String> trace = new ArrayList<>();
        int totalPassRuns = 0;
        int skippedPassChecks = 0;
        FunctionProfile profile = null;

        List<IrBlock> cur = blocks;
        boolean converged = true;
        while (totalPassRuns < maxExecutions) {
            int selected = -1;
            for (int i = 0; i < ordered.size(); i++) {
                if ((pendingMask[i] & ordered.get(i).readsMask()) != 0) {
                    selected = i;
                    break;
                }
            }
            if (selected == -1) {
                return new ScheduleResult(cur, totalPassRuns, skippedPassChecks, true, trace);
            }

            ScheduledPass pass = ordered.get(selected);
            pendingMask[selected] = 0;

            if (profile == null) {
                profile = computeProfile(cur, subst);
            }
            if ((pass.requiresLoops() && !profile.hasLoops())
                    || (pass.requiresMemory() && !profile.hasMemoryOps())) {
                skippedPassChecks++;
                continue;
            }

            SeenKey key = new SeenKey(selected, cur, snapshotSubst(subst));
            if (!seenStates.add(key)) {
                skippedPassChecks++;
                continue;
            }

            List<IrBlock> beforeBlocks = cur;
            Map<String, IrOperand> beforeSubst = snapshotSubst(subst);
            List<IrBlock> after = pass.action().apply(cur, params, subst);
            if (after == null) {
                after = cur;
            }
            totalPassRuns++;
            trace.add(pass.name());

            int changed = computeChangeMask(beforeBlocks, beforeSubst, after, subst);
            cur = after;
            if (changed != 0) {
                profile = null;
                for (int j = 0; j < ordered.size(); j++) {
                    if ((changed & ordered.get(j).readsMask()) != 0) {
                        pendingMask[j] |= changed;
                    }
                }
            }
        }

        for (int i = 0; i < ordered.size(); i++) {
            if ((pendingMask[i] & ordered.get(i).readsMask()) != 0) {
                converged = false;
                break;
            }
        }
        return new ScheduleResult(cur, totalPassRuns, skippedPassChecks, converged, trace);
    }

    private static Map<String, IrOperand> snapshotSubst(Map<String, IrOperand> subst) {
        if (subst.isEmpty()) {
            return Map.of();
        }
        return new HashMap<>(subst);
    }

    private static FunctionProfile computeProfile(List<IrBlock> blocks, Map<String, IrOperand> subst) {
        int blockCount = blocks.size();
        int instCount = 0;
        boolean hasMemoryOps = false;
        for (IrBlock b : blocks) {
            instCount += b.instructions().size();
            if (!hasMemoryOps) {
                for (IrInst inst : b.instructions()) {
                    if (isMemoryInst(inst)) {
                        hasMemoryOps = true;
                        break;
                    }
                }
            }
        }
        boolean hasLoops = hasLoops(blocks);
        int stateHash = Objects.hash(blocks, subst);
        return new FunctionProfile(hasLoops, hasMemoryOps, blockCount, instCount, stateHash);
    }

    private static boolean isMemoryInst(IrInst inst) {
        return inst instanceof Load
                || inst instanceof Store
                || inst instanceof Alloca
                || inst instanceof Call;
    }

    private static boolean hasLoops(List<IrBlock> blocks) {
        if (blocks.isEmpty()) {
            return false;
        }
        Map<String, IrBlock> byLabel = new HashMap<>(blocks.size() * 2);
        for (IrBlock b : blocks) {
            byLabel.put(b.label(), b);
        }
        Set<String> reachable = reachableLabels(blocks, byLabel);
        if (reachable.isEmpty()) {
            return false;
        }

        Map<String, Integer> color = new HashMap<>(reachable.size() * 2);
        for (String label : reachable) {
            color.put(label, 0);
        }
        String entry = blocks.get(0).label();
        if (!reachable.contains(entry)) {
            return false;
        }
        List<String> stack = new ArrayList<>();
        List<Integer> nextIndex = new ArrayList<>();
        stack.add(entry);
        nextIndex.add(0);
        color.put(entry, 1);

        while (!stack.isEmpty()) {
            int top = stack.size() - 1;
            String cur = stack.get(top);
            List<String> succs = successors(byLabel.get(cur), reachable);
            int idx = nextIndex.get(top);
            if (idx < succs.size()) {
                nextIndex.set(top, idx + 1);
                String succ = succs.get(idx);
                int c = color.getOrDefault(succ, 0);
                if (c == 0) {
                    color.put(succ, 1);
                    stack.add(succ);
                    nextIndex.add(0);
                } else if (c == 1) {
                    return true;
                }
            } else {
                color.put(cur, 2);
                stack.remove(top);
                nextIndex.remove(top);
            }
        }
        return false;
    }

    private static Set<String> reachableLabels(List<IrBlock> blocks, Map<String, IrBlock> byLabel) {
        Set<String> reachable = new HashSet<>();
        if (blocks.isEmpty()) {
            return reachable;
        }
        ArrayList<String> work = new ArrayList<>();
        String entry = blocks.get(0).label();
        reachable.add(entry);
        work.add(entry);
        for (int i = 0; i < work.size(); i++) {
            IrBlock b = byLabel.get(work.get(i));
            if (b == null) continue;
            for (String succ : successors(b, null)) {
                if (byLabel.containsKey(succ) && reachable.add(succ)) {
                    work.add(succ);
                }
            }
        }
        return reachable;
    }

    private static List<String> successors(IrBlock block, Set<String> allowed) {
        if (block == null) {
            return List.of();
        }
        IrTerminator term = block.terminator();
        List<String> out = new ArrayList<>(4);
        switch (term) {
            case Br br -> addSucc(out, br.target(), allowed);
            case CondBr cbr -> {
                addSucc(out, cbr.trueTarget(), allowed);
                addSucc(out, cbr.falseTarget(), allowed);
            }
            case Switch sw -> {
                addSucc(out, sw.defaultTarget(), allowed);
                for (SwitchCase c : sw.cases()) {
                    addSucc(out, c.target(), allowed);
                }
            }
            case Ret ignored -> {
            }
            case Unreachable ignored -> {
            }
        }
        return out;
    }

    private static void addSucc(List<String> out, String target, Set<String> allowed) {
        if (target == null) return;
        if (allowed != null && !allowed.contains(target)) return;
        out.add(target);
    }

    public static int computeChangeMask(List<IrBlock> beforeBlocks,
                                        Map<String, IrOperand> beforeSubst,
                                        List<IrBlock> afterBlocks,
                                        Map<String, IrOperand> afterSubst) {
        if (beforeBlocks.equals(afterBlocks) && Objects.equals(beforeSubst, afterSubst)) {
            return 0;
        }
        int mask = 0;
        if (!Objects.equals(beforeSubst, afterSubst) || instructionsChanged(beforeBlocks, afterBlocks)) {
            mask |= ASPECT_SSA;
        }
        if (constantsChanged(beforeBlocks, beforeSubst, afterBlocks, afterSubst)) {
            mask |= ASPECT_CONSTANTS;
        }
        if (cfgChanged(beforeBlocks, afterBlocks)) {
            mask |= ASPECT_CFG;
        }
        if (loopStructureChanged(beforeBlocks, afterBlocks) || (mask & ASPECT_CFG) != 0) {
            mask |= ASPECT_LOOPS;
        }
        if (memoryChanged(beforeBlocks, afterBlocks)) {
            mask |= ASPECT_MEMORY;
        }
        if (mask == 0) {
            mask = ASPECT_ALL;
        }
        return mask;
    }

    private static boolean instructionsChanged(List<IrBlock> beforeBlocks, List<IrBlock> afterBlocks) {
        if (beforeBlocks.size() != afterBlocks.size()) {
            return true;
        }
        for (int i = 0; i < beforeBlocks.size(); i++) {
            IrBlock b = beforeBlocks.get(i);
            IrBlock a = afterBlocks.get(i);
            if (!Objects.equals(b.label(), a.label())) {
                return true;
            }
            if (!Objects.equals(b.phis(), a.phis())) {
                return true;
            }
            if (!Objects.equals(b.instructions(), a.instructions())) {
                return true;
            }
            if (!Objects.equals(b.terminator(), a.terminator())) {
                return true;
            }
        }
        return false;
    }

    private static boolean constantsChanged(List<IrBlock> beforeBlocks,
                                            Map<String, IrOperand> beforeSubst,
                                            List<IrBlock> afterBlocks,
                                            Map<String, IrOperand> afterSubst) {
        if (!Objects.equals(beforeSubst, afterSubst)) {
            return true;
        }
        Map<String, String> before = constantFingerprint(beforeBlocks);
        Map<String, String> after = constantFingerprint(afterBlocks);
        return !before.equals(after);
    }

    private static Map<String, String> constantFingerprint(List<IrBlock> blocks) {
        Map<String, String> out = new HashMap<>();
        for (IrBlock b : blocks) {
            for (IrPhi phi : b.phis()) {
                out.put("phi:" + b.label() + ":" + phi.dest(), phi.incomings().toString());
            }
            for (IrInst inst : b.instructions()) {
                String dest = IrPassContext.destOf(inst);
                if (dest == null) continue;
                String fp = constantOperandFingerprint(inst);
                if (fp != null) {
                    out.put(dest, fp);
                }
            }
            out.put("term:" + b.label(), b.terminator().toString());
        }
        return out;
    }

    private static String constantOperandFingerprint(IrInst inst) {
        return switch (inst) {
            case intrinsic.llvm.LlvmIr.BinOp op -> "bin:" + op.op() + ":" + op.lhs() + ":" + op.rhs() + ":" + op.flags();
            case intrinsic.llvm.LlvmIr.ICmp op -> "icmp:" + op.pred() + ":" + op.lhs() + ":" + op.rhs() + ":" + op.flags();
            case intrinsic.llvm.LlvmIr.FCmp op -> "fcmp:" + op.pred() + ":" + op.lhs() + ":" + op.rhs() + ":" + op.fastMathFlags();
            case intrinsic.llvm.LlvmIr.Cast op -> "cast:" + op.op() + ":" + op.srcType() + "->" + op.dstType() + ":" + op.value() + ":" + op.flags();
            case intrinsic.llvm.LlvmIr.Select op -> "sel:" + op.cond() + ":" + op.trueVal() + ":" + op.falseVal() + ":" + op.fastMathFlags();
            case intrinsic.llvm.LlvmIr.Freeze op -> "freeze:" + op.value();
            case intrinsic.llvm.LlvmIr.FNeg op -> "fneg:" + op.operand() + ":" + op.fastMathFlags();
            case intrinsic.llvm.LlvmIr.Gep op -> "gep:" + op.strideBytes() + ":" + op.base() + ":" + op.index() + ":" + op.flags();
            case intrinsic.llvm.LlvmIr.Load op -> "load:" + op.type() + ":" + op.addr() + ":" + op.align() + ":" + op.isVolatile() + ":" + op.ordering();
            case intrinsic.llvm.LlvmIr.Store op -> "store:" + op.value() + ":" + op.addr() + ":" + op.align() + ":" + op.isVolatile() + ":" + op.ordering();
            case intrinsic.llvm.LlvmIr.Call op -> "call:" + op.callee() + ":" + op.args();
            default -> null;
        };
    }

    private static boolean cfgChanged(List<IrBlock> beforeBlocks, List<IrBlock> afterBlocks) {
        if (beforeBlocks.size() != afterBlocks.size()) {
            return true;
        }
        for (int i = 0; i < beforeBlocks.size(); i++) {
            IrBlock b = beforeBlocks.get(i);
            IrBlock a = afterBlocks.get(i);
            if (!Objects.equals(b.label(), a.label())) {
                return true;
            }
            if (!Objects.equals(b.phis(), a.phis())) {
                return true;
            }
            if (!terminatorShapeEquals(b.terminator(), a.terminator())) {
                return true;
            }
        }
        return false;
    }

    private static boolean terminatorShapeEquals(IrTerminator before, IrTerminator after) {
        if (before.getClass() != after.getClass()) {
            return false;
        }
        return switch (before) {
            case Br b -> Objects.equals(b.target(), ((Br) after).target());
            case CondBr b -> {
                CondBr a = (CondBr) after;
                yield Objects.equals(b.cond(), a.cond())
                        && Objects.equals(b.trueTarget(), a.trueTarget())
                        && Objects.equals(b.falseTarget(), a.falseTarget());
            }
            case Switch b -> {
                Switch a = (Switch) after;
                yield Objects.equals(b.value(), a.value())
                        && Objects.equals(b.defaultTarget(), a.defaultTarget())
                        && Objects.equals(b.cases(), a.cases());
            }
            case Ret b -> Objects.equals(b, after);
            case Unreachable ignored -> true;
        };
    }

    private static boolean loopStructureChanged(List<IrBlock> beforeBlocks, List<IrBlock> afterBlocks) {
        return !Objects.equals(loopSignature(beforeBlocks), loopSignature(afterBlocks));
    }

    private static String loopSignature(List<IrBlock> blocks) {
        Map<String, List<String>> succs = new HashMap<>();
        for (IrBlock b : blocks) {
            succs.put(b.label(), successors(b, null));
        }
        StringBuilder sb = new StringBuilder();
        for (IrBlock b : blocks) {
            String from = b.label();
            List<String> out = succs.getOrDefault(from, List.of());
            for (String to : out) {
                if (isBackedge(from, to, succs)) {
                    sb.append(from).append("->").append(to).append(';');
                }
            }
        }
        sb.append("|phi:");
        for (IrBlock b : blocks) {
            if (b.phis().isEmpty()) continue;
            sb.append(b.label()).append(':');
            for (IrPhi phi : b.phis()) {
                sb.append(phi.dest()).append('=');
                for (IrIncoming in : phi.incomings()) {
                    sb.append(in.predLabel()).append(',');
                }
                sb.append(';');
            }
        }
        return sb.toString();
    }

    private static boolean isBackedge(String from, String to, Map<String, List<String>> succs) {
        if (from.equals(to)) {
            return true;
        }
        Set<String> visited = new HashSet<>();
        ArrayList<String> work = new ArrayList<>();
        visited.add(to);
        work.add(to);
        for (int i = 0; i < work.size(); i++) {
            String cur = work.get(i);
            if (cur.equals(from)) {
                return true;
            }
            for (String s : succs.getOrDefault(cur, List.of())) {
                if (visited.add(s)) {
                    work.add(s);
                }
            }
        }
        return false;
    }

    private static boolean memoryChanged(List<IrBlock> beforeBlocks, List<IrBlock> afterBlocks) {
        return !Objects.equals(memoryFingerprint(beforeBlocks), memoryFingerprint(afterBlocks));
    }

    private static List<String> memoryFingerprint(List<IrBlock> blocks) {
        List<String> out = new ArrayList<>();
        for (IrBlock b : blocks) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Load l) {
                    out.add("L:" + b.label() + ":" + l.type() + ":" + l.addr() + ":" + l.align() + ":" + l.isVolatile() + ":" + l.ordering());
                } else if (inst instanceof Store s) {
                    out.add("S:" + b.label() + ":" + s.value() + ":" + s.addr() + ":" + s.align() + ":" + s.isVolatile() + ":" + s.ordering());
                } else if (inst instanceof Alloca a) {
                    out.add("A:" + b.label() + ":" + a.allocType() + ":" + a.arrayCount() + ":" + a.align());
                } else if (inst instanceof Call c) {
                    out.add("C:" + b.label() + ":" + c.callee() + ":" + c.args() + ":" + c.retType() + ":" + c.tailKind());
                }
            }
        }
        return out;
    }
}
