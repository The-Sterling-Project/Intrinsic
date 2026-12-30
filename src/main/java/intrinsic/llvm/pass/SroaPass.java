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
 * The scalar replacement of aggregates algorithm comes from
 * llvm/lib/Transforms/Scalar/SROA.cpp.
 *
 * Part of the LLVM Project, under the Apache License v2.0 with LLVM Exceptions.
 * See https://llvm.org/LICENSE.txt for license information.
 * SPDX-License-Identifier: Apache-2.0 WITH LLVM-exception
 */
package intrinsic.llvm.pass;

import intrinsic.llvm.LlvmIr.Alloca;
import intrinsic.llvm.LlvmIr.AtomicOrdering;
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
import intrinsic.llvm.LlvmIr.Unreachable;
import intrinsic.llvm.LlvmIr.Var;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class SroaPass implements IrPass {
    private static final int MAX_ROUNDS = 4;

    private record PtrOrigin(String allocaName, int byteOffset) {}

    private record SliceInfo(int offset, IrType type, int align, String freshName) {}

    @Override
    public List<IrBlock> run(List<IrBlock> blocks, IrPassContext ctx) {
        return splitAggregates(blocks);
    }

    public static List<IrBlock> splitAggregates(List<IrBlock> blocks) {
        if (blocks.isEmpty()) {
            return blocks;
        }
        List<IrBlock> cur = blocks;
        Set<String> names = IrPassContext.collectNames(blocks);
        for (int round = 0; round < MAX_ROUNDS; round++) {
            List<IrBlock> next = splitOnce(cur, names);
            if (next == cur) {
                return cur;
            }
            cur = next;
        }
        return cur;
    }

    private static List<IrBlock> splitOnce(List<IrBlock> blocks, Set<String> names) {
        Map<String, Alloca> allocas = collectEntryAllocas(blocks);
        if (allocas.isEmpty()) {
            return blocks;
        }
        Map<String, PtrOrigin> origins = buildPtrOrigins(blocks, allocas);

        Set<String> disqualified = new HashSet<>();
        Map<String, Map<Integer, IrType>> sliceTypes = new HashMap<>();
        Map<String, Set<String>> derivedPtrs = new HashMap<>();

        for (Map.Entry<String, PtrOrigin> e : origins.entrySet()) {
            if (!e.getKey().equals(e.getValue().allocaName())) {
                derivedPtrs.computeIfAbsent(e.getValue().allocaName(), k -> new HashSet<>()).add(e.getKey());
            }
        }

        for (IrBlock b : blocks) {
            for (IrPhi phi : b.phis()) {
                for (IrIncoming in : phi.incomings()) {
                    disqualifyIfOrigin(in.value(), origins, disqualified);
                }
            }
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Alloca) continue;
                if (inst instanceof Gep g) {
                    if (g.base() instanceof Var bv && origins.containsKey(bv.name())) {
                        if (!(g.index() instanceof IntConst) || !origins.containsKey(g.dest())) {
                            disqualified.add(origins.get(bv.name()).allocaName());
                        }
                    }
                    disqualifyIfOrigin(g.index(), origins, disqualified);
                } else if (inst instanceof Cast c && c.op().equals("bitcast")
                        && c.srcType() == IrType.PTR && c.dstType() == IrType.PTR
                        && c.value() instanceof Var bv && origins.containsKey(bv.name())) {
                    // Tracked as alias in origins
                } else if (inst instanceof Load ld) {
                    if (ld.addr() instanceof Var av && origins.containsKey(av.name())) {
                        PtrOrigin o = origins.get(av.name());
                        Alloca baseAlloca = allocas.get(o.allocaName());
                        if (!ld.isPlain() || ld.type() == IrType.VOID || !isInAllocaBounds(o, ld.type(), baseAlloca)) {
                            disqualified.add(o.allocaName());
                        } else {
                            recordSliceType(o, ld.type(), sliceTypes, disqualified);
                        }
                    }
                } else if (inst instanceof Store st) {
                    disqualifyIfOrigin(st.value(), origins, disqualified);
                    if (st.addr() instanceof Var av && origins.containsKey(av.name())) {
                        PtrOrigin o = origins.get(av.name());
                        Alloca baseAlloca = allocas.get(o.allocaName());
                        if (!st.isPlain() || st.type() == IrType.VOID || !isInAllocaBounds(o, st.type(), baseAlloca)) {
                            disqualified.add(o.allocaName());
                        } else {
                            recordSliceType(o, st.type(), sliceTypes, disqualified);
                        }
                    }
                } else if (inst instanceof Call c && IrPassContext.isHintIntrinsic(c.callee())) {
                    // Lifetime and debug hints do not block SROA
                } else {
                    disqualifyOperands(inst, origins, disqualified);
                }
            }
            disqualifyTermOperands(b.terminator(), origins, disqualified);
        }

        Map<String, List<SliceInfo>> splitPlans = new LinkedHashMap<>();
        Set<String> deadDerived = new HashSet<>();
        for (Map.Entry<String, Alloca> e : allocas.entrySet()) {
            String allocaName = e.getKey();
            Alloca a = e.getValue();
            if (disqualified.contains(allocaName)) continue;
            Set<String> derived = derivedPtrs.getOrDefault(allocaName, Set.of());
            if (a.arrayCount() <= 1 && derived.isEmpty()) continue;

            Map<Integer, IrType> slices = sliceTypes.get(allocaName);
            if (slices == null || slices.isEmpty()) {
                if (!derived.isEmpty() || a.arrayCount() > 1) {
                    splitPlans.put(allocaName, List.of());
                    deadDerived.addAll(derived);
                }
                continue;
            }
            if (hasOverlappingSlices(slices)) continue;

            List<Map.Entry<Integer, IrType>> sorted = new ArrayList<>(slices.entrySet());
            sorted.sort(Comparator.comparingInt(Map.Entry::getKey));
            List<SliceInfo> plan = new ArrayList<>(sorted.size());
            for (Map.Entry<Integer, IrType> s : sorted) {
                String sliceName = IrPassContext.freshName(names, allocaName + ".sroa." + s.getKey());
                int align = s.getValue().byteSize;
                plan.add(new SliceInfo(s.getKey(), s.getValue(), align, sliceName));
            }
            splitPlans.put(allocaName, plan);
            deadDerived.addAll(derived);
        }

        if (splitPlans.isEmpty()) return blocks;

        Map<String, Map<Integer, String>> sliceNameByAllocaOffset = new HashMap<>();
        for (Map.Entry<String, List<SliceInfo>> e : splitPlans.entrySet()) {
            Map<Integer, String> byOff = new HashMap<>();
            for (SliceInfo si : e.getValue()) byOff.put(si.offset(), si.freshName());
            sliceNameByAllocaOffset.put(e.getKey(), byOff);
        }

        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            List<IrInst> newInsts = new ArrayList<>(b.instructions().size());
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Alloca a && splitPlans.containsKey(a.dest())) {
                    for (SliceInfo si : splitPlans.get(a.dest())) {
                        newInsts.add(new Alloca(si.freshName(), si.type(), 1, si.align()));
                    }
                    continue;
                }
                if (inst instanceof Gep g && deadDerived.contains(g.dest())) {
                    continue;
                }
                if (inst instanceof Cast c && deadDerived.contains(c.dest())) {
                    continue;
                }
                if (inst instanceof Call c && IrPassContext.isHintIntrinsic(c.callee()) && callReferencesAny(c, origins, splitPlans.keySet())) {
                    continue;
                }
                if (inst instanceof Load ld && ld.addr() instanceof Var av && origins.containsKey(av.name())) {
                    PtrOrigin o = origins.get(av.name());
                    Map<Integer, String> byOff = sliceNameByAllocaOffset.get(o.allocaName());
                    if (byOff != null) {
                        String sliceName = byOff.get(o.byteOffset());
                        if (sliceName != null) {
                            newInsts.add(new Load(ld.dest(), ld.type(), new Var(sliceName, IrType.PTR), false, AtomicOrdering.NONE, ld.type().byteSize));
                            continue;
                        }
                    }
                }
                if (inst instanceof Store st && st.addr() instanceof Var av && origins.containsKey(av.name())) {
                    PtrOrigin o = origins.get(av.name());
                    Map<Integer, String> byOff = sliceNameByAllocaOffset.get(o.allocaName());
                    if (byOff != null) {
                        String sliceName = byOff.get(o.byteOffset());
                        if (sliceName != null) {
                            newInsts.add(new Store(st.type(), st.value(), new Var(sliceName, IrType.PTR), false, AtomicOrdering.NONE, st.type().byteSize));
                            continue;
                        }
                    }
                }
                newInsts.add(inst);
            }
            out.add(new IrBlock(b.label(), b.phis(), newInsts, b.terminator()));
        }
        return out;
    }

    private static Map<String, Alloca> collectEntryAllocas(List<IrBlock> blocks) {
        Map<String, Alloca> allocas = new LinkedHashMap<>();
        IrBlock entry = blocks.get(0);
        for (IrInst inst : entry.instructions()) {
            if (inst instanceof Alloca a) {
                allocas.put(a.dest(), a);
            }
        }
        return allocas;
    }

    private static Map<String, PtrOrigin> buildPtrOrigins(List<IrBlock> blocks, Map<String, Alloca> allocas) {
        Map<String, PtrOrigin> origins = new HashMap<>();
        for (String name : allocas.keySet()) {
            origins.put(name, new PtrOrigin(name, 0));
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (IrBlock b : blocks) {
                for (IrInst inst : b.instructions()) {
                    if (inst instanceof Gep g && g.base() instanceof Var bv && g.index() instanceof IntConst ic) {
                        PtrOrigin baseOrig = origins.get(bv.name());
                        if (baseOrig != null && !origins.containsKey(g.dest())) {
                            try {
                                long delta = Math.multiplyExact((long) g.strideBytes(), ic.type().narrowSigned(ic.value()));
                                long off = Math.addExact((long) baseOrig.byteOffset(), delta);
                                if (off >= 0L && off <= Integer.MAX_VALUE) {
                                    origins.put(g.dest(), new PtrOrigin(baseOrig.allocaName(), (int) off));
                                    changed = true;
                                }
                            } catch (ArithmeticException overflow) {
                                // Leave out of origins so SROA disqualifies the alloca
                            }
                        }
                    } else if (inst instanceof Cast c && c.op().equals("bitcast")
                            && c.srcType() == IrType.PTR && c.dstType() == IrType.PTR
                            && c.value() instanceof Var bv) {
                        PtrOrigin baseOrig = origins.get(bv.name());
                        if (baseOrig != null && !origins.containsKey(c.dest())) {
                            origins.put(c.dest(), baseOrig);
                            changed = true;
                        }
                    }
                }
            }
        }
        return origins;
    }

    private static boolean isInAllocaBounds(PtrOrigin o, IrType accessType, Alloca baseAlloca) {
        if (baseAlloca == null || o.byteOffset() < 0) {
            return false;
        }
        long totalBytes = (long) baseAlloca.allocType().byteSize * (long) baseAlloca.arrayCount();
        long end = (long) o.byteOffset() + (long) accessType.byteSize;
        return end <= totalBytes;
    }

    private static void recordSliceType(PtrOrigin o, IrType ty,
                                        Map<String, Map<Integer, IrType>> sliceTypes,
                                        Set<String> disqualified) {
        Map<Integer, IrType> map = sliceTypes.computeIfAbsent(o.allocaName(), k -> new HashMap<>());
        IrType existing = map.get(o.byteOffset());
        if (existing == null) {
            map.put(o.byteOffset(), ty);
        } else if (existing != ty) {
            disqualified.add(o.allocaName());
        }
    }

    private static boolean hasOverlappingSlices(Map<Integer, IrType> slices) {
        List<Map.Entry<Integer, IrType>> sorted = new ArrayList<>(slices.entrySet());
        sorted.sort(Comparator.comparingInt(Map.Entry::getKey));
        long prevEnd = -1L;
        for (Map.Entry<Integer, IrType> e : sorted) {
            if ((long) e.getKey() < prevEnd) return true;
            prevEnd = (long) e.getKey() + (long) e.getValue().byteSize;
        }
        return false;
    }

    private static boolean callReferencesAny(Call c, Map<String, PtrOrigin> origins, Set<String> allocaNames) {
        for (IrOperand a : c.args()) {
            if (a instanceof Var v) {
                PtrOrigin o = origins.get(v.name());
                if (o != null && allocaNames.contains(o.allocaName())) return true;
            }
        }
        return false;
    }

    private static void disqualifyIfOrigin(IrOperand op, Map<String, PtrOrigin> origins, Set<String> disqualified) {
        if (op instanceof Var v) {
            PtrOrigin o = origins.get(v.name());
            if (o != null) disqualified.add(o.allocaName());
        }
    }

    private static void disqualifyOperands(IrInst inst, Map<String, PtrOrigin> origins, Set<String> disqualified) {
        switch (inst) {
            case BinOp b -> {
                disqualifyIfOrigin(b.lhs(), origins, disqualified);
                disqualifyIfOrigin(b.rhs(), origins, disqualified);
            }
            case FNeg f -> disqualifyIfOrigin(f.operand(), origins, disqualified);
            case ICmp c -> {
                disqualifyIfOrigin(c.lhs(), origins, disqualified);
                disqualifyIfOrigin(c.rhs(), origins, disqualified);
            }
            case FCmp c -> {
                disqualifyIfOrigin(c.lhs(), origins, disqualified);
                disqualifyIfOrigin(c.rhs(), origins, disqualified);
            }
            case Cast c -> disqualifyIfOrigin(c.value(), origins, disqualified);
            case Select s -> {
                disqualifyIfOrigin(s.cond(), origins, disqualified);
                disqualifyIfOrigin(s.trueVal(), origins, disqualified);
                disqualifyIfOrigin(s.falseVal(), origins, disqualified);
            }
            case Gep g -> {
                disqualifyIfOrigin(g.base(), origins, disqualified);
                disqualifyIfOrigin(g.index(), origins, disqualified);
            }
            case Call c -> {
                for (IrOperand a : c.args()) disqualifyIfOrigin(a, origins, disqualified);
            }
            case Freeze f -> disqualifyIfOrigin(f.value(), origins, disqualified);
            case Alloca ignored -> {
            }
            case Load ignored -> {
            }
            case Store ignored -> {
            }
        }
    }

    private static void disqualifyTermOperands(IrTerminator term, Map<String, PtrOrigin> origins, Set<String> disqualified) {
        switch (term) {
            case Ret r -> {
                if (r.value() != null) disqualifyIfOrigin(r.value(), origins, disqualified);
            }
            case CondBr c -> disqualifyIfOrigin(c.cond(), origins, disqualified);
            case Switch sw -> disqualifyIfOrigin(sw.value(), origins, disqualified);
            case Br ignored -> {
            }
            case Unreachable ignored -> {
            }
        }
    }
}
