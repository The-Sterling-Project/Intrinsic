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
 * The dominator-tree global value numbering and redundant load elimination
 * logic comes from llvm/lib/Transforms/Scalar/GVN.cpp.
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
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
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

public final class GvnPass implements IrPass {
    private static final int MAX_ITERATIONS = 4;

    private record ExprKey(String kind, String op, IrType type, IrType type2, int a, int b, int c,
                           List<Integer> args, int extra) {
        ExprKey {
            args = args == null ? List.of() : List.copyOf(args);
        }
    }

    private record Leader(String name, IrType type, String block, int index) {}

    private record MemKey(int baseVn, long offsetBytes, IrType type) {}

    private record MemLeader(IrOperand value, String block, int index) {}

    private static final class ScopedMap<K, V> {
        private final Map<K, V> map = new HashMap<>();
        private final Deque<List<Runnable>> undo = new ArrayDeque<>();

        void push() {
            undo.addLast(new ArrayList<>());
        }

        void pop() {
            List<Runnable> ops = undo.removeLast();
            for (int i = ops.size() - 1; i >= 0; i--) ops.get(i).run();
        }

        V get(K key) {
            return map.get(key);
        }

        void put(K key, V value) {
            V prev = map.put(key, value);
            List<Runnable> ops = undo.peekLast();
            if (ops == null) return;
            if (prev == null) {
                ops.add(() -> map.remove(key));
            } else {
                ops.add(() -> map.put(key, prev));
            }
        }
    }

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
        return cur;
    }

    private static List<IrBlock> runOnce(List<IrBlock> blocks, Map<String, IrOperand> subst,
                                         List<intrinsic.llvm.LlvmIr.IrParam> params) {
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : blocks) byLabel.put(b.label(), b);
        Set<String> reachable = IrPassContext.reachableLabels(blocks);
        if (reachable.isEmpty()) return blocks;

        String entry = blocks.get(0).label();
        Map<String, List<String>> preds = new HashMap<>();
        for (String l : byLabel.keySet()) preds.put(l, new ArrayList<>());
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) continue;
            for (String succ : IrPassContext.reachableSuccessors(b.label(), reachable, byLabel)) {
                preds.computeIfAbsent(succ, k -> new ArrayList<>()).add(b.label());
            }
        }

        Map<String, String> idom = IrPassContext.computeIdoms(entry, reachable, preds, byLabel);
        Map<String, List<String>> domChildren = new HashMap<>();
        for (String l : reachable) domChildren.put(l, new ArrayList<>());
        for (Map.Entry<String, String> e : idom.entrySet()) {
            if (reachable.contains(e.getKey()) && reachable.contains(e.getValue())) {
                domChildren.computeIfAbsent(e.getValue(), k -> new ArrayList<>()).add(e.getKey());
            }
        }
        domChildren.computeIfAbsent(entry, k -> new ArrayList<>());

        BasicAA aa = new BasicAA(blocks, params == null ? List.of() : params, subst);
        Map<String, Integer> valueNums = new HashMap<>();
        Map<String, IrOperand> constKeys = new HashMap<>();
        int[] nextVn = new int[]{1};

        if (params != null) {
            for (intrinsic.llvm.LlvmIr.IrParam p : params) {
                assignVnForName(valueNums, p.name(), nextVn);
            }
        }

        ScopedMap<ExprKey, Leader> leaders = new ScopedMap<>();
        ScopedMap<Integer, Leader> vnLeaders = new ScopedMap<>();
        ScopedMap<MemKey, MemLeader> memLeaders = new ScopedMap<>();
        boolean[] changed = new boolean[]{false};
        Set<String> visited = new HashSet<>();
        dfs(entry, byLabel, domChildren, idom, reachable, preds, leaders, vnLeaders, memLeaders, valueNums, constKeys, nextVn, subst, aa, visited, changed);

        if (!changed[0]) {
            return blocks;
        }

        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) {
                out.add(b);
                continue;
            }
            List<IrPhi> phis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                if (subst.containsKey(phi.dest()) && !IrPassContext.isSelfRef(subst.get(phi.dest()), phi.dest())) {
                    changed[0] = true;
                    continue;
                }
                List<IrIncoming> incomings = new ArrayList<>(phi.incomings().size());
                for (IrIncoming in : phi.incomings()) {
                    incomings.add(new IrIncoming(r(in.value(), subst), in.predLabel()));
                }
                phis.add(new IrPhi(phi.dest(), phi.type(), incomings, phi.fastMathFlags()));
            }
            List<IrInst> insts = new ArrayList<>(b.instructions().size());
            for (IrInst inst : b.instructions()) {
                String d = IrPassContext.destOf(inst);
                if (d != null && subst.containsKey(d) && !IrPassContext.isSelfRef(subst.get(d), d)) {
                    continue;
                }
                insts.add(resolveInst(inst, subst));
            }
            IrTerminator term = resolveTerm(b.terminator(), subst);
            out.add(new IrBlock(b.label(), phis, insts, term));
        }
        return out;
    }

    private static void dfs(String label,
                            Map<String, IrBlock> byLabel,
                            Map<String, List<String>> domChildren,
                            Map<String, String> idom,
                            Set<String> reachable,
                            Map<String, List<String>> preds,
                            ScopedMap<ExprKey, Leader> leaders,
                            ScopedMap<Integer, Leader> vnLeaders,
                            ScopedMap<MemKey, MemLeader> memLeaders,
                            Map<String, Integer> valueNums,
                            Map<String, IrOperand> constKeys,
                            int[] nextVn,
                            Map<String, IrOperand> subst,
                            BasicAA aa,
                            Set<String> visited,
                            boolean[] changed) {
        IrBlock b = byLabel.get(label);
        if (b == null || !reachable.contains(label) || !visited.add(label)) return;
        leaders.push();
        vnLeaders.push();
        memLeaders.push();

        // Number phi nodes on block entry before instructions
        for (IrPhi phi : b.phis()) {
            int phiVn = assignVnForName(valueNums, phi.dest(), nextVn);
            Integer common = commonIncomingVn(phi, valueNums, constKeys, nextVn, subst);
            if (common != null) {
                Leader leader = vnLeaders.get(common);
                if (leader != null && strictlyDominates(leader.block(), label, idom)) {
                    if (!IrPassContext.isSelfRef(new Var(leader.name(), leader.type()), phi.dest())) {
                        subst.put(phi.dest(), new Var(leader.name(), leader.type()));
                        valueNums.put(phi.dest(), common);
                        changed[0] = true;
                        continue;
                    }
                }
                valueNums.put(phi.dest(), common);
                vnLeaders.put(common, new Leader(phi.dest(), phi.type(), label, -1));
            } else {
                valueNums.put(phi.dest(), phiVn);
                vnLeaders.put(phiVn, new Leader(phi.dest(), phi.type(), label, -1));
            }
        }

        List<IrInst> resolved = new ArrayList<>(b.instructions().size());
        for (IrInst inst : b.instructions()) resolved.add(resolveInst(inst, subst));

        for (int i = 0; i < resolved.size(); i++) {
            IrInst inst = resolved.get(i);
            switch (inst) {
                case BinOp bo -> {
                    ExprKey key = binOpKey(bo, valueNums, constKeys, nextVn, subst);
                    Leader existing = leaders.get(key);
                    if (existing != null && dominates(existing.block(), label, idom)) {
                        subst.put(bo.dest(), new Var(existing.name(), existing.type()));
                        valueNums.put(bo.dest(), vnOfOperand(new Var(existing.name(), existing.type()), valueNums, constKeys, nextVn, subst));
                        changed[0] = true;
                    } else {
                        int vn = assignVnForName(valueNums, bo.dest(), nextVn);
                        Leader ldr = new Leader(bo.dest(), bo.type(), label, i);
                        leaders.put(key, ldr);
                        vnLeaders.put(vn, ldr);
                    }
                }
                case FNeg fn -> {
                    int a = vnOfOperand(fn.operand(), valueNums, constKeys, nextVn, subst);
                    ExprKey key = new ExprKey("fneg", "fneg", fn.type(), null, a, -1, -1, null, fn.fastMathFlags());
                    Leader existing = leaders.get(key);
                    if (existing != null && dominates(existing.block(), label, idom)) {
                        subst.put(fn.dest(), new Var(existing.name(), existing.type()));
                        valueNums.put(fn.dest(), vnOfOperand(new Var(existing.name(), existing.type()), valueNums, constKeys, nextVn, subst));
                        changed[0] = true;
                    } else {
                        int vn = assignVnForName(valueNums, fn.dest(), nextVn);
                        Leader ldr = new Leader(fn.dest(), fn.type(), label, i);
                        leaders.put(key, ldr);
                        vnLeaders.put(vn, ldr);
                    }
                }
                case ICmp c -> {
                    int l = vnOfOperand(c.lhs(), valueNums, constKeys, nextVn, subst);
                    int r = vnOfOperand(c.rhs(), valueNums, constKeys, nextVn, subst);
                    String pred = c.pred();
                    if (isCommutativeIcmp(pred) && l > r) { int t = l; l = r; r = t; }
                    ExprKey key = new ExprKey("icmp", pred, IrType.I1, c.type(), l, r, -1, null, c.flags());
                    Leader existing = leaders.get(key);
                    if (existing != null && dominates(existing.block(), label, idom)) {
                        subst.put(c.dest(), new Var(existing.name(), IrType.I1));
                        valueNums.put(c.dest(), vnOfOperand(new Var(existing.name(), IrType.I1), valueNums, constKeys, nextVn, subst));
                        changed[0] = true;
                    } else {
                        int vn = assignVnForName(valueNums, c.dest(), nextVn);
                        Leader ldr = new Leader(c.dest(), IrType.I1, label, i);
                        leaders.put(key, ldr);
                        vnLeaders.put(vn, ldr);
                    }
                }
                case FCmp c -> {
                    int l = vnOfOperand(c.lhs(), valueNums, constKeys, nextVn, subst);
                    int r = vnOfOperand(c.rhs(), valueNums, constKeys, nextVn, subst);
                    String pred = c.pred();
                    if (isCommutativeFcmp(pred, c.fastMathFlags()) && l > r) { int t = l; l = r; r = t; }
                    ExprKey key = new ExprKey("fcmp", pred, IrType.I1, c.type(), l, r, -1, null, c.fastMathFlags());
                    Leader existing = leaders.get(key);
                    if (existing != null && dominates(existing.block(), label, idom)) {
                        subst.put(c.dest(), new Var(existing.name(), IrType.I1));
                        valueNums.put(c.dest(), vnOfOperand(new Var(existing.name(), IrType.I1), valueNums, constKeys, nextVn, subst));
                        changed[0] = true;
                    } else {
                        int vn = assignVnForName(valueNums, c.dest(), nextVn);
                        Leader ldr = new Leader(c.dest(), IrType.I1, label, i);
                        leaders.put(key, ldr);
                        vnLeaders.put(vn, ldr);
                    }
                }
                case Cast c -> {
                    int v = vnOfOperand(c.value(), valueNums, constKeys, nextVn, subst);
                    ExprKey key = new ExprKey("cast", c.op(), c.dstType(), c.srcType(), v, -1, -1, null, c.flags());
                    Leader existing = leaders.get(key);
                    if (existing != null && dominates(existing.block(), label, idom)) {
                        subst.put(c.dest(), new Var(existing.name(), c.dstType()));
                        valueNums.put(c.dest(), vnOfOperand(new Var(existing.name(), c.dstType()), valueNums, constKeys, nextVn, subst));
                        changed[0] = true;
                    } else {
                        int vn = assignVnForName(valueNums, c.dest(), nextVn);
                        Leader ldr = new Leader(c.dest(), c.dstType(), label, i);
                        leaders.put(key, ldr);
                        vnLeaders.put(vn, ldr);
                    }
                }
                case Select s -> {
                    int cond = vnOfOperand(s.cond(), valueNums, constKeys, nextVn, subst);
                    int tv = vnOfOperand(s.trueVal(), valueNums, constKeys, nextVn, subst);
                    int fv = vnOfOperand(s.falseVal(), valueNums, constKeys, nextVn, subst);
                    ExprKey key = new ExprKey("select", "", s.type(), null, cond, tv, fv, null, s.fastMathFlags());
                    Leader existing = leaders.get(key);
                    if (existing != null && dominates(existing.block(), label, idom)) {
                        subst.put(s.dest(), new Var(existing.name(), s.type()));
                        valueNums.put(s.dest(), vnOfOperand(new Var(existing.name(), s.type()), valueNums, constKeys, nextVn, subst));
                        changed[0] = true;
                    } else {
                        int vn = assignVnForName(valueNums, s.dest(), nextVn);
                        Leader ldr = new Leader(s.dest(), s.type(), label, i);
                        leaders.put(key, ldr);
                        vnLeaders.put(vn, ldr);
                    }
                }
                case Gep g -> {
                    int base = vnOfOperand(g.base(), valueNums, constKeys, nextVn, subst);
                    int idx = vnOfOperand(g.index(), valueNums, constKeys, nextVn, subst);
                    ExprKey key = new ExprKey("gep", "gep", IrType.PTR, null, base, idx, g.strideBytes(), null, g.flags());
                    Leader existing = leaders.get(key);
                    if (existing != null && dominates(existing.block(), label, idom)) {
                        subst.put(g.dest(), new Var(existing.name(), IrType.PTR));
                        valueNums.put(g.dest(), vnOfOperand(new Var(existing.name(), IrType.PTR), valueNums, constKeys, nextVn, subst));
                        changed[0] = true;
                    } else {
                        int vn = assignVnForName(valueNums, g.dest(), nextVn);
                        Leader ldr = new Leader(g.dest(), IrType.PTR, label, i);
                        leaders.put(key, ldr);
                        vnLeaders.put(vn, ldr);
                    }
                }
                case Freeze f -> {
                    int v = vnOfOperand(f.value(), valueNums, constKeys, nextVn, subst);
                    ExprKey key = new ExprKey("freeze", "freeze", f.type(), null, v, -1, -1, null, 0);
                    Leader existing = leaders.get(key);
                    if (existing != null && dominates(existing.block(), label, idom)) {
                        subst.put(f.dest(), new Var(existing.name(), f.type()));
                        valueNums.put(f.dest(), vnOfOperand(new Var(existing.name(), f.type()), valueNums, constKeys, nextVn, subst));
                        changed[0] = true;
                    } else {
                        int vn = assignVnForName(valueNums, f.dest(), nextVn);
                        Leader ldr = new Leader(f.dest(), f.type(), label, i);
                        leaders.put(key, ldr);
                        vnLeaders.put(vn, ldr);
                    }
                }
                case Load ld -> {
                    if (ld.isPlain()) {
                        MemKey mk = memKey(aa, ld.addr(), ld.type(), valueNums, constKeys, nextVn, subst);
                        if (mk != null) {
                            MemLeader ml = memLeaders.get(mk);
                            if (ml != null && dominates(ml.block(), label, idom)
                                    && isMemorySafe(ml.block(), ml.index(), label, i, ld.addr(), ld.type().byteSize, byLabel, preds, idom, reachable, aa, subst)) {
                                if (!IrPassContext.isSelfRef(ml.value(), ld.dest())) {
                                    subst.put(ld.dest(), ml.value());
                                    valueNums.put(ld.dest(), vnOfOperand(ml.value(), valueNums, constKeys, nextVn, subst));
                                    changed[0] = true;
                                    break;
                                }
                            }
                            int vn = assignVnForName(valueNums, ld.dest(), nextVn);
                            vnLeaders.put(vn, new Leader(ld.dest(), ld.type(), label, i));
                            memLeaders.put(mk, new MemLeader(new Var(ld.dest(), ld.type()), label, i));
                        } else {
                            int vn = assignVnForName(valueNums, ld.dest(), nextVn);
                            vnLeaders.put(vn, new Leader(ld.dest(), ld.type(), label, i));
                        }
                    } else {
                        int vn = assignVnForName(valueNums, ld.dest(), nextVn);
                        vnLeaders.put(vn, new Leader(ld.dest(), ld.type(), label, i));
                    }
                }
                case Store st -> {
                    if (st.isPlain()) {
                        MemKey mk = memKey(aa, st.addr(), st.type(), valueNums, constKeys, nextVn, subst);
                        if (mk != null) {
                            memLeaders.put(mk, new MemLeader(st.value(), label, i));
                        }
                    }
                }
                case Call c -> {
                    if (c.dest() != null) {
                        int vn = assignVnForName(valueNums, c.dest(), nextVn);
                        vnLeaders.put(vn, new Leader(c.dest(), c.retType(), label, i));
                    }
                }
                case Alloca a -> {
                    int vn = assignVnForName(valueNums, a.dest(), nextVn);
                    vnLeaders.put(vn, new Leader(a.dest(), IrType.PTR, label, i));
                }
            }
        }

        for (String child : domChildren.getOrDefault(label, List.of())) {
            if (idom.get(child) != null && idom.get(child).equals(label)) {
                dfs(child, byLabel, domChildren, idom, reachable, preds, leaders, vnLeaders, memLeaders, valueNums, constKeys, nextVn, subst, aa, visited, changed);
            }
        }

        memLeaders.pop();
        vnLeaders.pop();
        leaders.pop();
    }

    private static Integer commonIncomingVn(IrPhi phi, Map<String, Integer> valueNums,
                                            Map<String, IrOperand> constKeys, int[] nextVn,
                                            Map<String, IrOperand> subst) {
        Integer common = null;
        for (IrIncoming in : phi.incomings()) {
            IrOperand v = r(in.value(), subst);
            Integer vn = vnOfOperandMaybe(v, valueNums, constKeys, nextVn);
            if (vn == null) return null;
            if (common == null) common = vn;
            else if (!common.equals(vn)) return null;
        }
        return common;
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

    private static boolean strictlyDominates(String dom, String block, Map<String, String> idom) {
        return !dom.equals(block) && dominates(dom, block, idom);
    }

    private static ExprKey binOpKey(BinOp bo, Map<String, Integer> valueNums,
                                    Map<String, IrOperand> constKeys, int[] nextVn,
                                    Map<String, IrOperand> subst) {
        int lhs = vnOfOperand(bo.lhs(), valueNums, constKeys, nextVn, subst);
        int rhs = vnOfOperand(bo.rhs(), valueNums, constKeys, nextVn, subst);
        if (isCommutative(bo.op(), bo.type(), bo.flags()) && lhs > rhs) {
            int t = lhs; lhs = rhs; rhs = t;
        }
        return new ExprKey("binop", bo.op(), bo.type(), null, lhs, rhs, -1, null, bo.flags());
    }

    private static boolean isCommutative(String op, IrType type, int flags) {
        return switch (op) {
            case "add", "mul", "and", "or", "xor" -> true;
            case "fadd", "fmul" -> type.isFloat() && FastMath.has(flags, FastMath.NSZ);
            default -> false;
        };
    }

    private static boolean isCommutativeIcmp(String pred) {
        return pred.equals("eq") || pred.equals("ne");
    }

    private static boolean isCommutativeFcmp(String pred, int flags) {
        if (!FastMath.has(flags, FastMath.NSZ)) return false;
        return pred.equals("oeq") || pred.equals("one") || pred.equals("ueq") || pred.equals("une");
    }

    private static int vnOfOperand(IrOperand op, Map<String, Integer> valueNums,
                                   Map<String, IrOperand> constKeys, int[] nextVn,
                                   Map<String, IrOperand> subst) {
        IrOperand r = r(op, subst);
        Integer vn = vnOfOperandMaybe(r, valueNums, constKeys, nextVn);
        if (vn != null) return vn;
        if (r instanceof Var v) {
            return assignVnForName(valueNums, v.name(), nextVn);
        }
        // fallback
        return assignVnForName(valueNums, "$unk:" + r, nextVn);
    }

    private static Integer vnOfOperandMaybe(IrOperand op, Map<String, Integer> valueNums,
                                            Map<String, IrOperand> constKeys, int[] nextVn) {
        if (op instanceof Var v) {
            return valueNums.get(v.name());
        }
        if (op instanceof IntConst ic) {
            String key = "i:" + ic.type() + ":" + ic.type().narrowUnsigned(ic.value());
            return valueNums.computeIfAbsent(key, k -> nextVn[0]++);
        }
        if (op instanceof FloatConst fc) {
            long bits = Double.doubleToRawLongBits(fc.type() == IrType.F32 ? (double) fc.floatValue() : fc.value());
            String key = "f:" + fc.type() + ":" + bits;
            return valueNums.computeIfAbsent(key, k -> nextVn[0]++);
        }
        if (op instanceof NullPtr) {
            return valueNums.computeIfAbsent("null", k -> nextVn[0]++);
        }
        return null;
    }

    private static int assignVnForName(Map<String, Integer> valueNums, String name, int[] nextVn) {
        return valueNums.computeIfAbsent(name, k -> nextVn[0]++);
    }

    private static MemKey memKey(BasicAA aa, IrOperand addr, IrType type,
                                 Map<String, Integer> valueNums, Map<String, IrOperand> constKeys, int[] nextVn,
                                 Map<String, IrOperand> subst) {
        BasicAA.PointerLoc loc = aa.resolvePointer(r(addr, subst));
        if (!loc.hasConstantOffset()) return null;
        IrOperand base = loc.base();
        int baseVn = vnOfOperand(base, valueNums, constKeys, nextVn, subst);
        return new MemKey(baseVn, loc.offsetBytes(), type);
    }

    private static boolean isMemorySafe(String leaderBlock, int leaderIndex,
                                        String useBlock, int useIndex,
                                        IrOperand loadAddr, int loadSize,
                                        Map<String, IrBlock> byLabel,
                                        Map<String, List<String>> preds,
                                        Map<String, String> idom,
                                        Set<String> reachable,
                                        BasicAA aa,
                                        Map<String, IrOperand> subst) {
        if (leaderBlock.equals(useBlock)) {
            if (leaderIndex >= useIndex) return false;
            return isRangeClear(byLabel.get(useBlock), leaderIndex + 1, useIndex, loadAddr, loadSize, aa, subst);
        }
        if (!dominates(leaderBlock, useBlock, idom)) return false;
        if (!isRangeClear(byLabel.get(useBlock), 0, useIndex, loadAddr, loadSize, aa, subst)) return false;

        // walk predecessors from useBlock to leaderBlock
        Deque<String> work = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        for (String p : preds.getOrDefault(useBlock, List.of())) {
            if (reachable.contains(p)) work.add(p);
        }
        boolean leaderReachableFromUse = isReachableFrom(useBlock, leaderBlock, byLabel, reachable);
        while (!work.isEmpty()) {
            String cur = work.removeFirst();
            if (!seen.add(cur)) continue;
            if (cur.equals(leaderBlock)) {
                if (!isRangeClear(byLabel.get(cur), leaderIndex + 1, Integer.MAX_VALUE, loadAddr, loadSize, aa, subst)) return false;
                if (leaderReachableFromUse) {
                    for (String p : preds.getOrDefault(cur, List.of())) {
                        if (reachable.contains(p)) work.add(p);
                    }
                }
                continue;
            }
            // if this block is not dominated by leader block, path goes above leader - but leader must dominate use, so going above leader means bad
            if (!dominates(leaderBlock, cur, idom)) {
                // we crossed above leader without passing through leader; unsafe
                return false;
            }
            if (!isRangeClear(byLabel.get(cur), 0, Integer.MAX_VALUE, loadAddr, loadSize, aa, subst)) return false;
            List<String> ps = preds.getOrDefault(cur, List.of());
            if (ps.isEmpty()) {
                // reached entry without passing leader
                return false;
            }
            for (String p : ps) {
                if (reachable.contains(p)) work.add(p);
            }
        }
        return true;
    }

    private static boolean isReachableFrom(String start, String target, Map<String, IrBlock> byLabel, Set<String> reachable) {
        if (start.equals(target)) return true;
        Deque<String> work = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        work.add(start);
        seen.add(start);
        while (!work.isEmpty()) {
            String cur = work.removeFirst();
            IrBlock b = byLabel.get(cur);
            if (b == null) continue;
            for (String s : IrPassContext.reachableSuccessors(cur, reachable, byLabel)) {
                if (s.equals(target)) return true;
                if (seen.add(s)) work.add(s);
            }
        }
        return false;
    }

    private static boolean isRangeClear(IrBlock block, int startInclusive, int endExclusive,
                                        IrOperand loadAddr, int loadSize,
                                        BasicAA aa, Map<String, IrOperand> subst) {
        if (block == null) return false;
        List<IrInst> insts = block.instructions();
        int end = Math.min(endExclusive, insts.size());
        for (int i = Math.max(0, startInclusive); i < end; i++) {
            IrInst inst = insts.get(i);
            if (inst instanceof Store st) {
                BasicAA.AliasResult ar = aa.alias(st.addr(), st.type().byteSize, r(loadAddr, subst), loadSize);
                if (ar != BasicAA.AliasResult.NO_ALIAS) return false;
                if (!st.isPlain()) return false;
            } else if (inst instanceof Load ld) {
                if (!ld.isPlain()) return false;
            } else if (inst instanceof Call c) {
                if (!isMemoryHarmlessCall(c.callee())) return false;
            }
        }
        return true;
    }

    private static boolean isMemoryHarmlessCall(String callee) {
        return IrPassContext.isHintIntrinsic(callee) || IrPassContext.isPureMathIntrinsic(callee);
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
