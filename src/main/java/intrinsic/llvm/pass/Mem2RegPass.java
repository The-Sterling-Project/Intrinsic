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
 * The SSA promotion (mem2reg) and scalar replacement of aggregates (SROA)
 * algorithms come from llvm/lib/Transforms/Utils/PromoteMemoryToRegister.cpp
 * and llvm/lib/Transforms/Scalar/SROA.cpp.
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
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.Unreachable;
import intrinsic.llvm.LlvmIr.Var;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Mem2RegPass implements IrPass {
    private static final int MAX_SCALARIZED_MEM_BYTES = 32;
    private static final int MAX_SROA_ROUNDS = 4;

    private record PtrOrigin(String allocaName, int byteOffset) {}

    private record PromotableInfo(String name, IrType type, List<String> defBlocks, List<String> useBlocks) {}

    private record SliceInfo(int offset, IrType type, int align, String freshName) {}

    @Override
    public List<IrBlock> run(List<IrBlock> blocks, IrPassContext ctx) {
        return promoteMemoryToRegister(blocks, ctx.subst());
    }

    public static List<IrBlock> promoteMemoryToRegister(List<IrBlock> blocks, Map<String, IrOperand> subst) {
        if (blocks.isEmpty() || !hasAnyAlloca(blocks)) {
            return blocks;
        }
        Set<String> names = IrPassContext.collectNames(blocks);
        List<IrBlock> cur = scalarizeSmallMemIntrinsics(blocks, names);
        for (int round = 0; round < MAX_SROA_ROUNDS; round++) {
            List<IrBlock> split = splitAggregatesSroa(cur, names);
            if (split == cur) break;
            cur = split;
            if (!hasAnyMemIntrinsic(cur)) break;
            cur = scalarizeSmallMemIntrinsics(cur, names);
        }
        return promoteScalars(cur, subst, names);
    }

    private static boolean hasAnyAlloca(List<IrBlock> blocks) {
        for (IrBlock b : blocks) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Alloca) return true;
            }
        }
        return false;
    }

    private static boolean hasAnyMemIntrinsic(List<IrBlock> blocks) {
        for (IrBlock b : blocks) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Call c && isMemIntrinsic(c.callee())) return true;
            }
        }
        return false;
    }

    private static boolean isMemIntrinsic(String callee) {
        if (callee == null) return false;
        String n = callee.startsWith("@") ? callee.substring(1) : callee;
        return n.startsWith("llvm.memcpy.")
                || n.startsWith("llvm.memmove.")
                || n.startsWith("llvm.memset.");
    }

    private static Map<String, Alloca> collectAllocas(List<IrBlock> blocks) {
        Map<String, Alloca> allocas = new LinkedHashMap<>();
        for (IrBlock b : blocks) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Alloca a) {
                    allocas.put(a.dest(), a);
                }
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

    private static List<IrBlock> scalarizeSmallMemIntrinsics(List<IrBlock> blocks, Set<String> names) {
        Map<String, Alloca> allocas = collectAllocas(blocks);
        if (allocas.isEmpty()) return blocks;
        Map<String, PtrOrigin> origins = buildPtrOrigins(blocks, allocas);
        boolean anyChanged = false;
        List<IrBlock> out = new ArrayList<>(blocks.size());

        for (IrBlock b : blocks) {
            List<IrInst> newInsts = new ArrayList<>(b.instructions().size());
            boolean blockChanged = false;
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Call c && isMemIntrinsic(c.callee())) {
                    List<IrInst> expanded = tryExpandMemIntrinsic(c, allocas, origins, names);
                    if (expanded != null) {
                        newInsts.addAll(expanded);
                        blockChanged = true;
                        anyChanged = true;
                        continue;
                    }
                }
                newInsts.add(inst);
            }
            out.add(blockChanged ? new IrBlock(b.label(), b.phis(), newInsts, b.terminator()) : b);
        }
        return anyChanged ? out : blocks;
    }

    private static List<IrInst> tryExpandMemIntrinsic(Call c, Map<String, Alloca> allocas,
                                                      Map<String, PtrOrigin> origins, Set<String> names) {
        String n = c.callee().startsWith("@") ? c.callee().substring(1) : c.callee();
        if (c.args().size() < 3) return null;
        if (c.args().size() >= 4 && (!(c.args().get(3) instanceof IntConst volConst) || volConst.value() != 0L)) {
            return null;
        }
        if (!(c.args().get(2) instanceof IntConst lenConst)) return null;
        long lenLong = lenConst.value();
        if (lenLong < 0 || lenLong > MAX_SCALARIZED_MEM_BYTES) return null;
        int len = (int) lenLong;
        if (len == 0) return List.of();

        IrOperand dst = c.args().get(0);
        PtrOrigin dstOrig = dst instanceof Var dv ? origins.get(dv.name()) : null;

        if (n.startsWith("llvm.memset.")) {
            if (dstOrig == null) return null;
            Alloca dstAlloca = allocas.get(dstOrig.allocaName());
            if (dstAlloca == null) return null;
            int dstOff = dstOrig.byteOffset();
            if (dstOff < 0 || lenLong < 0L || dstOff > dstAlloca.byteSize() || lenLong > (long) dstAlloca.byteSize() - dstOff) {
                return null;
            }
            IrOperand valOp = c.args().get(1);
            int chunk = chooseChunkSize(dstAlloca.allocType(), dstOff, len);
            List<IrInst> out = new ArrayList<>();
            for (int off = 0; off < len; off += chunk) {
                int step = Math.min(chunk, len - off);
                IrType ty = typeForChunk(dstAlloca.allocType(), step, isZeroByteConst(valOp));
                IrOperand addr = emitByteOffsetGep(dst, off, out, names);
                IrOperand storeVal = buildMemsetValue(ty, valOp);
                if (storeVal == null) {
                    ty = IrType.I8;
                    for (int k = 0; k < step; k++) {
                        IrOperand bAddr = emitByteOffsetGep(dst, off + k, out, names);
                        out.add(new Store(IrType.I8, valOp, bAddr, false, AtomicOrdering.NONE, 1));
                    }
                    continue;
                }
                int dstAlign = knownAccessAlign(dstOrig, dstAlloca, off, ty.byteSize);
                out.add(new Store(ty, storeVal, addr, false, AtomicOrdering.NONE, dstAlign));
            }
            return out;
        }

        if (n.startsWith("llvm.memcpy.") || n.startsWith("llvm.memmove.")) {
            IrOperand src = c.args().get(1);
            PtrOrigin srcOrig = src instanceof Var sv ? origins.get(sv.name()) : null;
            if (dstOrig == null && srcOrig == null) return null;
            Alloca srcAlloca = srcOrig != null ? allocas.get(srcOrig.allocaName()) : null;
            Alloca dstAlloca = dstOrig != null ? allocas.get(dstOrig.allocaName()) : null;
            Alloca targetAlloca = dstAlloca != null ? dstAlloca : srcAlloca;
            if (targetAlloca == null) return null;
            if (dstOrig != null && dstAlloca != null) {
                int dstOff = dstOrig.byteOffset();
                if (dstOff < 0 || lenLong < 0L || dstOff > dstAlloca.byteSize() || lenLong > (long) dstAlloca.byteSize() - dstOff) {
                    return null;
                }
            }
            if (srcOrig != null && srcAlloca != null) {
                int srcOff = srcOrig.byteOffset();
                if (srcOff < 0 || lenLong < 0L || srcOff > srcAlloca.byteSize() || lenLong > (long) srcAlloca.byteSize() - srcOff) {
                    return null;
                }
            }
            int baseOff = dstOrig != null ? dstOrig.byteOffset() : srcOrig.byteOffset();
            int chunk = chooseChunkSize(targetAlloca.allocType(), baseOff, len);

            // Emit all loads before stores so overlapping memmove copies remain exact
            List<IrInst> out = new ArrayList<>();
            List<IrType> types = new ArrayList<>();
            List<IrOperand> loaded = new ArrayList<>();
            List<Integer> offsets = new ArrayList<>();
            boolean allowFloatCopy = srcAlloca != null && dstAlloca != null
                    && srcAlloca.allocType() == dstAlloca.allocType();
            for (int off = 0; off < len; off += chunk) {
                int step = Math.min(chunk, len - off);
                IrType ty = typeForChunk(targetAlloca.allocType(), step, allowFloatCopy);
                int srcAlign = knownAccessAlign(srcOrig, srcAlloca, off, ty.byteSize);
                IrOperand sAddr = emitByteOffsetGep(src, off, out, names);
                String tmp = IrPassContext.freshName(names, "%__mem_ld");
                out.add(new Load(tmp, ty, sAddr, false, AtomicOrdering.NONE, srcAlign));
                types.add(ty);
                loaded.add(new Var(tmp, ty));
                offsets.add(off);
            }
            for (int i = 0; i < offsets.size(); i++) {
                IrType ty = types.get(i);
                int off = offsets.get(i);
                int dstAlign = knownAccessAlign(dstOrig, dstAlloca, off, ty.byteSize);
                IrOperand dAddr = emitByteOffsetGep(dst, off, out, names);
                out.add(new Store(ty, loaded.get(i), dAddr, false, AtomicOrdering.NONE, dstAlign));
            }
            return out;
        }
        return null;
    }

    private static int knownAccessAlign(PtrOrigin orig, Alloca alloca, int extraOff, int accessSize) {
        if (orig == null || alloca == null || accessSize <= 1) {
            return 1;
        }
        int allocaAlign = alloca.align() > 0 ? alloca.align() : alloca.allocType().byteSize;
        if (allocaAlign < accessSize) {
            return 1;
        }
        return ((orig.byteOffset() + extraOff) % accessSize) == 0 ? accessSize : 1;
    }

    private static int chooseChunkSize(IrType allocType, int baseOffset, int len) {
        int elemSize = allocType.byteSize;
        if (elemSize > 1 && (baseOffset % elemSize) == 0 && (len % elemSize) == 0) {
            return elemSize;
        }
        if ((len % 8) == 0) return 8;
        if ((len % 4) == 0) return 4;
        if ((len % 2) == 0) return 2;
        return 1;
    }

    private static boolean isZeroByteConst(IrOperand valOp) {
        return valOp instanceof IntConst ic && (ic.value() & 0xFFL) == 0L;
    }

    private static IrType typeForChunk(IrType allocType, int size, boolean allowFloat) {
        if (allocType.byteSize == size && allocType != IrType.I1
                && (allowFloat || (!allocType.isFloat() && allocType != IrType.PTR))) {
            return allocType;
        }
        return switch (size) {
            case 8 -> IrType.I64;
            case 4 -> IrType.I32;
            case 2 -> IrType.I16;
            default -> IrType.I8;
        };
    }

    private static IrOperand buildMemsetValue(IrType ty, IrOperand byteVal) {
        if (!(byteVal instanceof IntConst ic)) return null;
        long b = ic.value() & 0xFFL;
        if (b == 0L) return zeroConst(ty);
        if (ty == IrType.I8) return new IntConst((byte) b, IrType.I8);
        long pattern = 0L;
        for (int i = 0; i < ty.byteSize; i++) {
            pattern |= (b << (i * 8));
        }
        return new IntConst(ty.narrowSigned(pattern), ty);
    }

    private static IrOperand emitByteOffsetGep(IrOperand base, int byteOffset, List<IrInst> out, Set<String> names) {
        if (byteOffset == 0) return base;
        String gepName = IrPassContext.freshName(names, "%__mem_gep");
        out.add(new Gep(gepName, 1, base, new IntConst(byteOffset, IrType.I64)));
        return new Var(gepName, IrType.PTR);
    }

    private static List<IrBlock> splitAggregatesSroa(List<IrBlock> blocks, Set<String> names) {
        Map<String, Alloca> allocas = collectAllocas(blocks);
        if (allocas.isEmpty()) return blocks;
        Map<String, PtrOrigin> origins = buildPtrOrigins(blocks, allocas);

        Set<String> disqualified = new HashSet<>();
        Map<String, Map<Integer, IrType>> sliceTypes = new HashMap<>();
        Map<String, Set<String>> derivedPtrs = new HashMap<>();

        for (Map.Entry<String, PtrOrigin> e : origins.entrySet()) {
            String ptrName = e.getKey();
            String allocaName = e.getValue().allocaName();
            if (!ptrName.equals(allocaName)) {
                derivedPtrs.computeIfAbsent(allocaName, k -> new HashSet<>()).add(ptrName);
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
                // Unused aggregate alloca can be replaced by removing it
                if (!derived.isEmpty()) {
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
                plan.add(new SliceInfo(s.getKey(), s.getValue(), s.getValue().byteSize, sliceName));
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
            case Call c -> {
                for (IrOperand a : c.args()) disqualifyIfOrigin(a, origins, disqualified);
            }
            case Freeze f -> disqualifyIfOrigin(f.value(), origins, disqualified);
            case Alloca ignored -> {
            }
            case Gep ignored -> {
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

    private static List<IrBlock> promoteScalars(List<IrBlock> blocks, Map<String, IrOperand> subst, Set<String> names) {
        Map<String, Alloca> scalarAllocas = new LinkedHashMap<>();
        if (!blocks.isEmpty()) {
            for (IrInst inst : blocks.get(0).instructions()) {
                if (inst instanceof Alloca a && a.arrayCount() == 1 && isPromotableType(a.allocType())) {
                    scalarAllocas.put(a.dest(), a);
                }
            }
        }
        if (scalarAllocas.isEmpty()) return blocks;

        Set<String> notPromotable = new HashSet<>();
        Map<String, IrType> expectedTypes = new HashMap<>();
        Map<String, LinkedHashSet<String>> defBlocksMap = new HashMap<>();
        Map<String, LinkedHashSet<String>> useBlocksMap = new HashMap<>();
        Map<String, Integer> accessCount = new HashMap<>();

        for (IrBlock b : blocks) {
            for (IrPhi phi : b.phis()) {
                for (IrIncoming in : phi.incomings()) {
                    markIfIn(in.value(), scalarAllocas.keySet(), notPromotable);
                }
            }
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Alloca) continue;
                if (inst instanceof Load ld) {
                    if (ld.addr() instanceof Var av && scalarAllocas.containsKey(av.name())) {
                        String an = av.name();
                        if (!ld.isPlain() || ld.type() == IrType.VOID || !checkConsistentType(an, ld.type(), expectedTypes)) {
                            notPromotable.add(an);
                        } else {
                            useBlocksMap.computeIfAbsent(an, k -> new LinkedHashSet<>()).add(b.label());
                            accessCount.merge(an, 1, Integer::sum);
                        }
                    }
                } else if (inst instanceof Store st) {
                    markIfIn(st.value(), scalarAllocas.keySet(), notPromotable);
                    if (st.addr() instanceof Var av && scalarAllocas.containsKey(av.name())) {
                        String an = av.name();
                        if (!st.isPlain() || st.type() == IrType.VOID || !checkConsistentType(an, st.type(), expectedTypes)) {
                            notPromotable.add(an);
                        } else {
                            defBlocksMap.computeIfAbsent(an, k -> new LinkedHashSet<>()).add(b.label());
                            accessCount.merge(an, 1, Integer::sum);
                        }
                    }
                } else if (inst instanceof Call c && IrPassContext.isHintIntrinsic(c.callee())) {
                    // Hint intrinsics such as lifetime.start/end do not block promotion
                } else {
                    markOperandsIn(inst, scalarAllocas.keySet(), notPromotable);
                }
            }
            markTermOperandsIn(b.terminator(), scalarAllocas.keySet(), notPromotable);
        }

        List<PromotableInfo> promotable = new ArrayList<>();
        Set<String> promotedSet = new HashSet<>();
        Map<String, Integer> allocaIndex = new HashMap<>();
        for (Map.Entry<String, Alloca> e : scalarAllocas.entrySet()) {
            String an = e.getKey();
            if (notPromotable.contains(an)) continue;
            IrType ty = expectedTypes.getOrDefault(an, e.getValue().allocType());
            List<String> defs = new ArrayList<>(defBlocksMap.getOrDefault(an, new LinkedHashSet<>()));
            List<String> uses = new ArrayList<>(useBlocksMap.getOrDefault(an, new LinkedHashSet<>()));
            allocaIndex.put(an, promotable.size());
            promotable.add(new PromotableInfo(an, ty, defs, uses));
            promotedSet.add(an);
        }
        if (promotable.isEmpty()) return blocks;

        Set<String> reachable = IrPassContext.reachableLabels(blocks);
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        Map<String, List<String>> preds = new HashMap<>();
        for (IrBlock b : blocks) {
            byLabel.put(b.label(), b);
            preds.computeIfAbsent(b.label(), k -> new ArrayList<>());
        }
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) continue;
            for (String succ : IrPassContext.reachableSuccessors(b.label(), reachable, byLabel)) {
                preds.computeIfAbsent(succ, k -> new ArrayList<>()).add(b.label());
            }
        }
        String entry = blocks.get(0).label();
        Map<String, String> idom = IrPassContext.computeIdoms(entry, reachable, preds, byLabel);
        Map<String, List<String>> domChildren = new HashMap<>();
        for (Map.Entry<String, String> e : idom.entrySet()) {
            domChildren.computeIfAbsent(e.getValue(), k -> new ArrayList<>()).add(e.getKey());
        }
        Map<String, Set<String>> df = computeDominanceFrontiers(reachable, preds, idom);

        // Insert pruned phi nodes at iterated dominance frontiers of live-in blocks
        Map<String, List<String>> newPhisByBlock = new HashMap<>();
        Map<String, Integer> phiAllocaIdx = new HashMap<>();
        Map<String, IrType> phiTypes = new HashMap<>();
        Map<String, List<IrIncoming>> phiIncomings = new HashMap<>();

        for (int idx = 0; idx < promotable.size(); idx++) {
            PromotableInfo info = promotable.get(idx);
            if (info.useBlocks().isEmpty() || info.defBlocks().isEmpty()) {
                continue;
            }
            Set<String> liveIn = computeLiveInBlocks(info.name(), info.useBlocks(), byLabel, preds, reachable);
            Set<String> hasPhi = new HashSet<>();
            Deque<String> work = new ArrayDeque<>();
            Set<String> inWork = new HashSet<>();
            for (String d : info.defBlocks()) {
                if (reachable.contains(d) && inWork.add(d)) {
                    work.add(d);
                }
            }
            while (!work.isEmpty()) {
                String x = work.removeFirst();
                for (String y : df.getOrDefault(x, Set.of())) {
                    if (!liveIn.contains(y)) continue;
                    if (hasPhi.add(y)) {
                        String phiName = IrPassContext.freshName(names, info.name() + ".phi");
                        newPhisByBlock.computeIfAbsent(y, k -> new ArrayList<>()).add(phiName);
                        phiAllocaIdx.put(phiName, idx);
                        phiTypes.put(phiName, info.type());
                        phiIncomings.put(phiName, new ArrayList<>());
                        if (inWork.add(y)) {
                            work.add(y);
                        }
                    }
                }
            }
        }

        IrOperand[] incomingVals = new IrOperand[promotable.size()];
        for (int i = 0; i < promotable.size(); i++) {
            incomingVals[i] = zeroConst(promotable.get(i).type());
        }

        Map<String, List<IrInst>> rewrittenInsts = new HashMap<>();
        Map<String, IrTerminator> rewrittenTerms = new HashMap<>();

        renameDomTree(entry, incomingVals, byLabel, domChildren, reachable,
                allocaIndex, promotedSet, newPhisByBlock, phiAllocaIdx, phiIncomings,
                subst, rewrittenInsts, rewrittenTerms);

        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) {
                List<IrInst> filtered = new ArrayList<>();
                for (IrInst inst : b.instructions()) {
                    if (inst instanceof Alloca a && promotedSet.contains(a.dest())) continue;
                    if (inst instanceof Load ld && ld.addr() instanceof Var av && promotedSet.contains(av.name())) continue;
                    if (inst instanceof Store st && st.addr() instanceof Var av && promotedSet.contains(av.name())) continue;
                    if (inst instanceof Call c && IrPassContext.isHintIntrinsic(c.callee()) && callUsesAnyVar(c, promotedSet)) continue;
                    filtered.add(inst);
                }
                out.add(new IrBlock(b.label(), b.phis(), filtered, b.terminator()));
                continue;
            }
            List<IrPhi> phis = new ArrayList<>();
            for (String phiName : newPhisByBlock.getOrDefault(b.label(), List.of())) {
                phis.add(new IrPhi(phiName, phiTypes.get(phiName), phiIncomings.get(phiName)));
            }
            for (IrPhi phi : b.phis()) {
                List<IrIncoming> incs = new ArrayList<>(phi.incomings().size());
                for (IrIncoming in : phi.incomings()) {
                    incs.add(new IrIncoming(IrPassContext.resolve(in.value(), subst), in.predLabel()));
                }
                phis.add(new IrPhi(phi.dest(), phi.type(), incs, phi.fastMathFlags()));
            }
            List<IrInst> insts = rewrittenInsts.getOrDefault(b.label(), b.instructions());
            IrTerminator term = rewrittenTerms.getOrDefault(b.label(), b.terminator());
            out.add(new IrBlock(b.label(), phis, insts, term));
        }
        return out;
    }

    private static void renameDomTree(String label, IrOperand[] curVals,
                                      Map<String, IrBlock> byLabel,
                                      Map<String, List<String>> domChildren,
                                      Set<String> reachable,
                                      Map<String, Integer> allocaIndex,
                                      Set<String> promotedSet,
                                      Map<String, List<String>> newPhisByBlock,
                                      Map<String, Integer> phiAllocaIdx,
                                      Map<String, List<IrIncoming>> phiIncomings,
                                      Map<String, IrOperand> subst,
                                      Map<String, List<IrInst>> rewrittenInsts,
                                      Map<String, IrTerminator> rewrittenTerms) {
        IrBlock b = byLabel.get(label);
        if (b == null) return;
        IrOperand[] saved = curVals.clone();

        for (String phiName : newPhisByBlock.getOrDefault(label, List.of())) {
            int idx = phiAllocaIdx.get(phiName);
            IrType ty = curVals[idx].type();
            curVals[idx] = new Var(phiName, ty);
        }

        List<IrInst> kept = new ArrayList<>(b.instructions().size());
        for (IrInst inst : b.instructions()) {
            if (inst instanceof Alloca a && promotedSet.contains(a.dest())) {
                continue;
            }
            if (inst instanceof Call c && IrPassContext.isHintIntrinsic(c.callee()) && callUsesAnyVar(c, promotedSet)) {
                continue;
            }
            if (inst instanceof Load ld && ld.addr() instanceof Var av && allocaIndex.containsKey(av.name())) {
                int idx = allocaIndex.get(av.name());
                subst.put(ld.dest(), curVals[idx]);
                continue;
            }
            if (inst instanceof Store st && st.addr() instanceof Var av && allocaIndex.containsKey(av.name())) {
                int idx = allocaIndex.get(av.name());
                curVals[idx] = IrPassContext.resolve(st.value(), subst);
                continue;
            }
            kept.add(resolveInst(inst, subst));
        }
        rewrittenInsts.put(label, kept);

        IrTerminator newTerm = resolveTerm(b.terminator(), subst);
        rewrittenTerms.put(label, newTerm);

        for (String succ : IrPassContext.reachableSuccessors(label, reachable, byLabel)) {
            for (String phiName : newPhisByBlock.getOrDefault(succ, List.of())) {
                int idx = phiAllocaIdx.get(phiName);
                phiIncomings.get(phiName).add(new IrIncoming(curVals[idx], label));
            }
        }

        for (String child : domChildren.getOrDefault(label, List.of())) {
            renameDomTree(child, curVals, byLabel, domChildren, reachable,
                    allocaIndex, promotedSet, newPhisByBlock, phiAllocaIdx, phiIncomings,
                    subst, rewrittenInsts, rewrittenTerms);
        }

        System.arraycopy(saved, 0, curVals, 0, saved.length);
    }

    private static Set<String> computeLiveInBlocks(String allocaName, List<String> useBlocks,
                                                   Map<String, IrBlock> byLabel,
                                                   Map<String, List<String>> preds,
                                                   Set<String> reachable) {
        Set<String> liveIn = new HashSet<>();
        Deque<String> work = new ArrayDeque<>();
        for (String label : useBlocks) {
            if (!reachable.contains(label)) continue;
            IrBlock b = byLabel.get(label);
            if (b == null) continue;
            boolean defBeforeUse = false;
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Store st && st.addr() instanceof Var av && av.name().equals(allocaName)) {
                    defBeforeUse = true;
                    break;
                }
                if (inst instanceof Load ld && ld.addr() instanceof Var av && av.name().equals(allocaName)) {
                    break;
                }
            }
            if (!defBeforeUse && liveIn.add(label)) {
                work.add(label);
            }
        }
        while (!work.isEmpty()) {
            String cur = work.removeFirst();
            for (String p : preds.getOrDefault(cur, List.of())) {
                if (!reachable.contains(p) || liveIn.contains(p)) continue;
                IrBlock pb = byLabel.get(p);
                if (pb == null) continue;
                boolean defines = false;
                for (IrInst inst : pb.instructions()) {
                    if (inst instanceof Store st && st.addr() instanceof Var av && av.name().equals(allocaName)) {
                        defines = true;
                        break;
                    }
                }
                if (!defines && liveIn.add(p)) {
                    work.add(p);
                }
            }
        }
        return liveIn;
    }

    private static Map<String, Set<String>> computeDominanceFrontiers(Set<String> reachable,
                                                                      Map<String, List<String>> preds,
                                                                      Map<String, String> idom) {
        Map<String, Set<String>> df = new HashMap<>();
        for (String b : reachable) {
            List<String> ps = preds.getOrDefault(b, List.of());
            if (ps.size() < 2) continue;
            String idomB = idom.get(b);
            for (String p : ps) {
                String runner = p;
                while (runner != null && !runner.equals(idomB)) {
                    df.computeIfAbsent(runner, k -> new LinkedHashSet<>()).add(b);
                    runner = idom.get(runner);
                }
            }
        }
        return df;
    }

    private static boolean isPromotableType(IrType ty) {
        return ty != IrType.VOID;
    }

    private static boolean checkConsistentType(String allocaName, IrType ty, Map<String, IrType> expectedTypes) {
        IrType prev = expectedTypes.get(allocaName);
        if (prev == null) {
            expectedTypes.put(allocaName, ty);
            return true;
        }
        return prev == ty;
    }

    private static boolean callUsesAnyVar(Call c, Set<String> names) {
        for (IrOperand a : c.args()) {
            if (a instanceof Var v && names.contains(v.name())) return true;
        }
        return false;
    }

    private static void markIfIn(IrOperand op, Set<String> targets, Set<String> out) {
        if (op instanceof Var v && targets.contains(v.name())) {
            out.add(v.name());
        }
    }

    private static void markOperandsIn(IrInst inst, Set<String> targets, Set<String> out) {
        switch (inst) {
            case BinOp b -> {
                markIfIn(b.lhs(), targets, out);
                markIfIn(b.rhs(), targets, out);
            }
            case FNeg f -> markIfIn(f.operand(), targets, out);
            case ICmp c -> {
                markIfIn(c.lhs(), targets, out);
                markIfIn(c.rhs(), targets, out);
            }
            case FCmp c -> {
                markIfIn(c.lhs(), targets, out);
                markIfIn(c.rhs(), targets, out);
            }
            case Cast c -> markIfIn(c.value(), targets, out);
            case Select s -> {
                markIfIn(s.cond(), targets, out);
                markIfIn(s.trueVal(), targets, out);
                markIfIn(s.falseVal(), targets, out);
            }
            case Gep g -> {
                markIfIn(g.base(), targets, out);
                markIfIn(g.index(), targets, out);
            }
            case Call c -> {
                for (IrOperand a : c.args()) markIfIn(a, targets, out);
            }
            case Freeze f -> markIfIn(f.value(), targets, out);
            case Alloca ignored -> {
            }
            case Load ignored -> {
            }
            case Store ignored -> {
            }
        }
    }

    private static void markTermOperandsIn(IrTerminator term, Set<String> targets, Set<String> out) {
        switch (term) {
            case Ret r -> {
                if (r.value() != null) markIfIn(r.value(), targets, out);
            }
            case CondBr c -> markIfIn(c.cond(), targets, out);
            case Switch sw -> markIfIn(sw.value(), targets, out);
            case Br ignored -> {
            }
            case Unreachable ignored -> {
            }
        }
    }

    private static IrInst resolveInst(IrInst inst, Map<String, IrOperand> subst) {
        if (subst.isEmpty()) return inst;
        return switch (inst) {
            case BinOp b -> new BinOp(b.dest(), b.op(), b.type(),
                    IrPassContext.resolve(b.lhs(), subst), IrPassContext.resolve(b.rhs(), subst), b.flags());
            case FNeg f -> new FNeg(f.dest(), f.type(), IrPassContext.resolve(f.operand(), subst), f.fastMathFlags());
            case ICmp c -> new ICmp(c.dest(), c.pred(), c.type(),
                    IrPassContext.resolve(c.lhs(), subst), IrPassContext.resolve(c.rhs(), subst), c.flags());
            case FCmp c -> new FCmp(c.dest(), c.pred(), c.type(),
                    IrPassContext.resolve(c.lhs(), subst), IrPassContext.resolve(c.rhs(), subst), c.fastMathFlags());
            case Cast c -> new Cast(c.dest(), c.op(), c.srcType(),
                    IrPassContext.resolve(c.value(), subst), c.dstType(), c.flags());
            case Select s -> new Select(s.dest(), s.type(),
                    IrPassContext.resolve(s.cond(), subst),
                    IrPassContext.resolve(s.trueVal(), subst),
                    IrPassContext.resolve(s.falseVal(), subst), s.fastMathFlags());
            case Gep g -> new Gep(g.dest(), g.strideBytes(),
                    IrPassContext.resolve(g.base(), subst), IrPassContext.resolve(g.index(), subst), g.flags());
            case Load ld -> new Load(ld.dest(), ld.type(),
                    IrPassContext.resolve(ld.addr(), subst), ld.isVolatile(), ld.ordering(), ld.align());
            case Store st -> new Store(st.type(),
                    IrPassContext.resolve(st.value(), subst),
                    IrPassContext.resolve(st.addr(), subst), st.isVolatile(), st.ordering(), st.align());
            case Call c -> {
                List<IrOperand> args = new ArrayList<>(c.args().size());
                for (IrOperand a : c.args()) args.add(IrPassContext.resolve(a, subst));
                yield new Call(c.dest(), c.retType(), c.callee(), args, c.fastMathFlags(), c.tailKind());
            }
            case Freeze f -> new Freeze(f.dest(), f.type(), IrPassContext.resolve(f.value(), subst));
            case Alloca a -> a;
        };
    }

    private static IrTerminator resolveTerm(IrTerminator term, Map<String, IrOperand> subst) {
        if (subst.isEmpty()) return term;
        return switch (term) {
            case Ret r -> r.value() == null ? r : new Ret(r.type(), IrPassContext.resolve(r.value(), subst));
            case CondBr c -> new CondBr(IrPassContext.resolve(c.cond(), subst), c.trueTarget(), c.falseTarget());
            case Switch sw -> new Switch(sw.type(), IrPassContext.resolve(sw.value(), subst), sw.defaultTarget(), sw.cases());
            case Br b -> b;
            case Unreachable u -> u;
        };
    }

    private static IrOperand zeroConst(IrType type) {
        if (type == IrType.PTR) return NullPtr.INSTANCE;
        if (type.isFloat()) return new FloatConst(0.0, type);
        return new IntConst(0L, type);
    }
}
