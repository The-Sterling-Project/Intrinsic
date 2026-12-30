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
 * The dead store elimination and memory forwarding logic comes from
 * llvm/lib/Transforms/Scalar/DeadStoreElimination.cpp.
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class DseAndStoreForwardPass implements IrPass {
    private static final int MAX_ITERATIONS = 4;

    private static final class MemKey {
        private final String baseKey;
        private final long offsetBytes;
        private final IrType type;
        private final IrOperand fullAddr;

        private MemKey(String baseKey, long offsetBytes, IrType type, IrOperand fullAddr) {
            this.baseKey = baseKey;
            this.offsetBytes = offsetBytes;
            this.type = type;
            this.fullAddr = fullAddr;
        }

        String baseKey() { return baseKey; }
        long offsetBytes() { return offsetBytes; }
        IrType type() { return type; }
        IrOperand fullAddr() { return fullAddr; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof MemKey other)) return false;
            return offsetBytes == other.offsetBytes
                    && type == other.type
                    && java.util.Objects.equals(baseKey, other.baseKey);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(baseKey, offsetBytes, type);
        }
    }

    private record KnownStore(int index, IrOperand value) {}

    private record KnownLoad(IrOperand value) {}

    @Override
    public List<IrBlock> run(List<IrBlock> blocks, IrPassContext ctx) {
        return run(blocks, ctx.subst(), ctx.params());
    }

    public static List<IrBlock> run(List<IrBlock> blocks, Map<String, IrOperand> subst, List<intrinsic.llvm.LlvmIr.IrParam> params) {
        if (blocks.isEmpty()) {
            return blocks;
        }
        List<IrBlock> cur = blocks;
        for (int iter = 0; iter < MAX_ITERATIONS; iter++) {
            List<IrBlock> next = runOnce(cur, subst, params);
            if (next.equals(cur)) {
                return next;
            }
            cur = next;
        }
        return resolveAllBlocks(cur, subst);
    }

    private static List<IrBlock> runOnce(List<IrBlock> blocks, Map<String, IrOperand> subst,
                                         List<intrinsic.llvm.LlvmIr.IrParam> params) {
        BasicAA aa = new BasicAA(blocks, params == null ? List.of() : params, subst);
        Set<String> nonEscapingAllocas = findNonEscapingAllocas(blocks);
        boolean changed = false;
        List<IrBlock> out = new ArrayList<>(blocks.size());

        for (IrBlock b : blocks) {
            List<IrPhi> phis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                List<IrIncoming> incomings = new ArrayList<>(phi.incomings().size());
                for (IrIncoming in : phi.incomings()) {
                    incomings.add(new IrIncoming(IrPassContext.resolve(in.value(), subst), in.predLabel()));
                }
                phis.add(new IrPhi(phi.dest(), phi.type(), incomings, phi.fastMathFlags()));
            }

            List<IrInst> resolved = new ArrayList<>(b.instructions().size());
            for (IrInst inst : b.instructions()) {
                resolved.add(resolveInst(inst, subst));
            }

            boolean[] dead = new boolean[resolved.size()];
            Map<MemKey, KnownStore> activeStores = new LinkedHashMap<>();
            Map<MemKey, KnownLoad> activeLoads = new LinkedHashMap<>();

            for (int i = 0; i < resolved.size(); i++) {
                IrInst inst = resolved.get(i);
                if (inst instanceof Load ld) {
                    if (ld.isPlain()) {
                        MemKey key = memKey(aa, ld.addr(), ld.type());
                        if (key != null) {
                            KnownStore ks = activeStores.get(key);
                            if (ks != null && !IrPassContext.isSelfRef(ks.value(), ld.dest())) {
                                subst.put(ld.dest(), ks.value());
                                dead[i] = true;
                                changed = true;
                                continue;
                            }
                            KnownLoad kl = activeLoads.get(key);
                            if (kl != null && !IrPassContext.isSelfRef(kl.value(), ld.dest())) {
                                subst.put(ld.dest(), kl.value());
                                dead[i] = true;
                                changed = true;
                                continue;
                            }
                            // Earlier stores that may alias this load cannot be eliminated by later stores
                            clearAliasedStores(activeStores, aa, ld.addr(), ld.type().byteSize);
                            activeLoads.put(key, new KnownLoad(new Var(ld.dest(), ld.type())));
                            continue;
                        }
                    }
                    activeStores.clear();
                    activeLoads.clear();
                } else if (inst instanceof Store st) {
                    if (st.isPlain()) {
                        MemKey key = memKey(aa, st.addr(), st.type());
                        if (key != null) {
                            KnownStore prev = activeStores.get(key);
                            if (prev != null) {
                                dead[prev.index()] = true;
                                changed = true;
                            }
                            clearAliasedStores(activeStores, aa, st.addr(), st.type().byteSize);
                            clearAliasedLoads(activeLoads, aa, st.addr(), st.type().byteSize);
                            activeStores.put(key, new KnownStore(i, st.value()));
                            continue;
                        }
                    }
                    activeStores.clear();
                    activeLoads.clear();
                } else if (inst instanceof Call c) {
                    if (!isMemoryHarmlessCall(c.callee())) {
                        activeStores.clear();
                        activeLoads.clear();
                    }
                } else if (isPotentialMemoryBarrier(inst)) {
                    activeStores.clear();
                    activeLoads.clear();
                }
            }

            // Exit-dead local alloca stores in blocks ending with ret
            if (b.terminator() instanceof Ret) {
                List<MemKey> seenReads = new ArrayList<>();
                for (int i = resolved.size() - 1; i >= 0; i--) {
                    if (dead[i]) continue;
                    IrInst inst = resolved.get(i);
                    if (inst instanceof Load ld) {
                        MemKey key = ld.isPlain() ? memKey(aa, ld.addr(), ld.type()) : null;
                        if (key == null) {
                            break;
                        }
                        seenReads.add(key);
                    } else if (inst instanceof Store st) {
                        MemKey key = st.isPlain() ? memKey(aa, st.addr(), st.type()) : null;
                        if (key == null) {
                            break;
                        }
                        if (isStoreToNonEscapingAlloca(st, aa, nonEscapingAllocas) && !isAliasedByAnyRead(aa, st, seenReads)) {
                            dead[i] = true;
                            changed = true;
                        }
                    } else if (inst instanceof Call c) {
                        if (!isMemoryHarmlessCall(c.callee())) {
                            break;
                        }
                    } else if (isPotentialMemoryBarrier(inst)) {
                        break;
                    }
                }
            }

            List<IrInst> kept = new ArrayList<>(resolved.size());
            for (int i = 0; i < resolved.size(); i++) {
                if (!dead[i]) {
                    kept.add(resolved.get(i));
                }
            }

            IrTerminator term = resolveTerm(b.terminator(), subst);
            if (!phis.equals(b.phis()) || !kept.equals(b.instructions()) || !term.equals(b.terminator())) {
                changed = true;
            }
            out.add(new IrBlock(b.label(), phis, kept, term));
        }

        return changed ? out : blocks;
    }



    private static void clearAliasedStores(Map<MemKey, KnownStore> activeStores, BasicAA aa, IrOperand addr, int size) {
        activeStores.entrySet().removeIf(e -> aliases(aa, addr, size, e.getKey()));
    }

    private static void clearAliasedLoads(Map<MemKey, KnownLoad> activeLoads, BasicAA aa, IrOperand addr, int size) {
        activeLoads.entrySet().removeIf(e -> aliases(aa, addr, size, e.getKey()));
    }

    private static boolean aliases(BasicAA aa, IrOperand addr, int size, MemKey key) {
        BasicAA.PointerLoc loc = aa.resolvePointer(addr);
        if (!loc.hasConstantOffset()) return true;
        String baseKey = baseKey(loc.base());
        if (baseKey == null) return true;
        if (!baseKey.equals(key.baseKey())) {
            BasicAA.AliasResult ar = aa.alias(addr, size, key.fullAddr(), key.type().byteSize);
            return ar != BasicAA.AliasResult.NO_ALIAS;
        }
        long off = loc.offsetBytes();
        if (off == key.offsetBytes() && size == key.type().byteSize) {
            return true;
        }
        return !rangesDisjoint(off, size, key.offsetBytes(), key.type().byteSize);
    }

    private static boolean rangesDisjoint(long off1, int size1, long off2, int size2) {
        if (off1 < off2) {
            return Long.compareUnsigned(off2 - off1, size1) >= 0;
        }
        if (off2 < off1) {
            return Long.compareUnsigned(off1 - off2, size2) >= 0;
        }
        return false;
    }

    private static MemKey memKey(BasicAA aa, IrOperand addr, IrType type) {
        BasicAA.PointerLoc loc = aa.resolvePointer(addr);
        if (!loc.hasConstantOffset()) return null;
        String baseKey = baseKey(loc.base());
        if (baseKey == null) return null;
        return new MemKey(baseKey, loc.offsetBytes(), type, addr);
    }

    private static String baseKey(IrOperand base) {
        if (base instanceof Var v) return "v:" + v.name();
        if (base instanceof intrinsic.llvm.LlvmIr.NullPtr) return "null";
        return null;
    }

    private static boolean isMemoryHarmlessCall(String callee) {
        return IrPassContext.isHintIntrinsic(callee) || isPureMathCall(callee);
    }

    private static boolean isPureMathCall(String callee) {
        if (callee == null) return false;
        String n = callee.startsWith("@") ? callee.substring(1) : callee;
        return n.startsWith("llvm.sqrt.")
                || n.startsWith("llvm.fma.")
                || n.startsWith("llvm.fabs.")
                || n.startsWith("llvm.minnum.")
                || n.startsWith("llvm.maxnum.")
                || IrPassContext.isPureMathIntrinsic(callee);
    }

    private static boolean isPotentialMemoryBarrier(IrInst inst) {
        return inst instanceof Load ld && !ld.isPlain()
                || inst instanceof Store st && !st.isPlain();
    }

    private static Set<String> findNonEscapingAllocas(List<IrBlock> blocks) {
        Set<String> allocas = new HashSet<>();
        Set<String> escaping = new HashSet<>();
        Map<String, IrOperand> empty = Map.of();
        BasicAA aa = new BasicAA(blocks, List.of(), empty);
        // collect all allocas
        for (IrBlock b : blocks) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Alloca a) allocas.add(a.dest());
            }
        }
        if (allocas.isEmpty()) return Set.of();

        // track derived pointers from allocas
        Set<String> derived = new HashSet<>(allocas);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (IrBlock b : blocks) {
                for (IrInst inst : b.instructions()) {
                    if (inst instanceof Gep g && g.base() instanceof Var bv && derived.contains(bv.name())) {
                        if (derived.add(g.dest())) changed = true;
                    } else if (inst instanceof Cast c && c.op().equals("bitcast") && c.srcType() == IrType.PTR && c.dstType() == IrType.PTR
                            && c.value() instanceof Var bv && derived.contains(bv.name())) {
                        if (derived.add(c.dest())) changed = true;
                    }
                }
            }
        }

        for (IrBlock b : blocks) {
            for (IrPhi phi : b.phis()) {
                for (IrIncoming in : phi.incomings()) {
                    if (in.value() instanceof Var v && derived.contains(v.name())) escaping.addAll(resolveAllocaRoots(v.name(), allocas, derived, blocks));
                }
            }
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Load ld) {
                    if (ld.addr() instanceof Var av && derived.contains(av.name()) && !allocas.contains(av.name())) {
                        // loading through derived ptr is fine if derived is from alloca, but if the pointer itself was loaded from memory that's not this case
                    }
                } else if (inst instanceof Store st) {
                    if (st.value() instanceof Var vv && derived.contains(vv.name())) {
                        escaping.addAll(resolveAllocaRoots(vv.name(), allocas, derived, blocks));
                    }
                    if (st.addr() instanceof Var av && derived.contains(av.name())) {
                        // storing to derived alloca address is fine
                    } else if (st.addr() instanceof Var av && !derived.contains(av.name())) {
                        // store to somewhere else, value already handled
                    }
                } else if (inst instanceof Call c) {
                    if (IrPassContext.isHintIntrinsic(c.callee())) continue;
                    for (IrOperand arg : c.args()) {
                        if (arg instanceof Var v && derived.contains(v.name())) {
                            escaping.addAll(resolveAllocaRoots(v.name(), allocas, derived, blocks));
                        }
                    }
                } else {
                    // any other instruction using derived pointer as operand escapes conservatively
                    for (Var used : usedVars(inst)) {
                        boolean isPtrBitcast = inst instanceof Cast c
                                && "bitcast".equals(c.op())
                                && c.srcType() == IrType.PTR
                                && c.dstType() == IrType.PTR
                                && c.value() instanceof Var cv
                                && cv.name().equals(used.name());
                        if (derived.contains(used.name()) && !allocas.contains(used.name())) {
                            // non-load/store/call/ret use of derived pointer (e.g. gep base handled above, ptrtoint etc)
                            if (!(inst instanceof Gep g && g.base() instanceof Var bv && bv.name().equals(used.name()))
                                    && !isPtrBitcast) {
                                escaping.addAll(resolveAllocaRoots(used.name(), allocas, derived, blocks));
                            }
                        } else if (derived.contains(used.name()) && allocas.contains(used.name())) {
                            // direct use of alloca var in non-load/store/call/ret/gep-base/ptr-bitcast contexts
                            boolean isGepBase = inst instanceof Gep g && g.base() instanceof Var bv && bv.name().equals(used.name());
                            if (!isGepBase && !isPtrBitcast && !(inst instanceof Load) && !(inst instanceof Store)) {
                                escaping.add(used.name());
                            }
                        }
                    }
                }
            }
            IrTerminator term = b.terminator();
            switch (term) {
                case CondBr cb -> {
                    if (cb.cond() instanceof Var v && derived.contains(v.name())) escaping.addAll(resolveAllocaRoots(v.name(), allocas, derived, blocks));
                }
                case Switch sw -> {
                    if (sw.value() instanceof Var v && derived.contains(v.name())) escaping.addAll(resolveAllocaRoots(v.name(), allocas, derived, blocks));
                }
                case Ret r -> {
                    if (r.value() instanceof Var v && derived.contains(v.name())) escaping.addAll(resolveAllocaRoots(v.name(), allocas, derived, blocks));
                }
                case Br ignored -> { }
                case Unreachable ignored -> { }
            }
        }

        Set<String> out = new HashSet<>();
        for (String a : allocas) {
            if (!escaping.contains(a)) out.add(a);
        }
        return out;
    }

    private static Set<String> resolveAllocaRoots(String name, Set<String> allocas, Set<String> derived, List<IrBlock> blocks) {
        // conservative, if it's an alloca itself return it, if derived find which allocas it may come from by walking defs
        Set<String> roots = new HashSet<>();
        if (allocas.contains(name)) {
            roots.add(name);
            return roots;
        }
        // walk back
        Map<String, IrInst> defs = new HashMap<>();
        for (IrBlock b : blocks) {
            for (IrInst inst : b.instructions()) {
                String d = IrPassContext.destOf(inst);
                if (d != null) defs.put(d, inst);
            }
        }
        ArrayList<String> work = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        work.add(name);
        while (!work.isEmpty()) {
            String cur = work.remove(work.size() - 1);
            if (!seen.add(cur)) continue;
            if (allocas.contains(cur)) { roots.add(cur); continue; }
            IrInst def = defs.get(cur);
            if (def instanceof Gep g && g.base() instanceof Var bv) work.add(bv.name());
            else if (def instanceof Cast c && c.value() instanceof Var vv) work.add(vv.name());
            else {
                // unknown origin: be conservative by marking all allocas as escaping only if this was derived
                // but easier: mark all allocas
                roots.addAll(allocas);
            }
        }
        return roots;
    }

    private static List<Var> usedVars(IrInst inst) {
        List<Var> out = new ArrayList<>();
        switch (inst) {
            case BinOp b -> { addVar(out, b.lhs()); addVar(out, b.rhs()); }
            case FNeg f -> addVar(out, f.operand());
            case ICmp c -> { addVar(out, c.lhs()); addVar(out, c.rhs()); }
            case FCmp c -> { addVar(out, c.lhs()); addVar(out, c.rhs()); }
            case Cast c -> addVar(out, c.value());
            case Select s -> { addVar(out, s.cond()); addVar(out, s.trueVal()); addVar(out, s.falseVal()); }
            case Gep g -> { addVar(out, g.base()); addVar(out, g.index()); }
            case Load ld -> addVar(out, ld.addr());
            case Store st -> { addVar(out, st.value()); addVar(out, st.addr()); }
            case Call c -> { for (IrOperand a : c.args()) addVar(out, a); }
            case Freeze f -> addVar(out, f.value());
            case Alloca ignored -> { }
        }
        return out;
    }

    private static void addVar(List<Var> out, IrOperand op) {
        if (op instanceof Var v) out.add(v);
    }

    private static boolean isAliasedByAnyRead(BasicAA aa, Store st, List<MemKey> seenReads) {
        for (MemKey readKey : seenReads) {
            if (aliases(aa, st.addr(), st.type().byteSize, readKey)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isStoreToNonEscapingAlloca(Store st, BasicAA aa, Set<String> nonEscapingAllocas) {
        BasicAA.PointerLoc loc = aa.resolvePointer(st.addr());
        return loc.base() instanceof Var v && nonEscapingAllocas.contains(v.name());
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
            out.add(new IrBlock(b.label(), phis, insts, resolveTerm(b.terminator(), subst)));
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

    private static IrTerminator resolveTerm(IrTerminator term, Map<String, IrOperand> subst) {
        if (subst.isEmpty()) return term;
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
}
