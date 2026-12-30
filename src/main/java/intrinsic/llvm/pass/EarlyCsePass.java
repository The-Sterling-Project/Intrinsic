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
 * The EarlyCSE and redundant load logic
 * comes from llvm/lib/Transforms/Scalar/EarlyCSE.cpp.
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
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.NullPtr;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.SwitchCase;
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

public final class EarlyCsePass {
    private EarlyCsePass() {
    }

    public record SimpleValue(String kind, String op, IrType type, IrType type2,
                               IrOperand a, IrOperand b, IrOperand c,
                               List<IrOperand> args, int extra) {
        public SimpleValue {
            args = args == null ? List.of() : List.copyOf(args);
        }
    }

    public record GEPValue(int strideBytes, IrOperand base, IrOperand index, int flags) {}

    public record LoadValue(IrOperand addr, IrType type, int generation) {}

    public static final class ScopedMap<K, V> {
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

    public static List<IrBlock> earlyCse(List<IrBlock> blocks, Map<String, IrOperand> subst) {
        if (blocks.isEmpty()) return blocks;
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : blocks) byLabel.put(b.label(), b);
        Map<String, List<String>> preds = new HashMap<>();
        for (String l : byLabel.keySet()) preds.put(l, new ArrayList<>());
        String entry = blocks.get(0).label();
        for (IrBlock b : blocks) {
            switch (b.terminator()) {
                case Br br -> { if (preds.containsKey(br.target())) preds.get(br.target()).add(b.label()); }
                case CondBr cbr -> {
                    if (preds.containsKey(cbr.trueTarget())) preds.get(cbr.trueTarget()).add(b.label());
                    if (preds.containsKey(cbr.falseTarget())) preds.get(cbr.falseTarget()).add(b.label());
                }
                case Switch sw -> {
                    if (preds.containsKey(sw.defaultTarget())) preds.get(sw.defaultTarget()).add(b.label());
                    for (SwitchCase c : sw.cases()) {
                        if (preds.containsKey(c.target())) preds.get(c.target()).add(b.label());
                    }
                }
                case Ret ignored -> { }
                case Unreachable ignored -> { }
            }
        }
        Set<String> reachable = new HashSet<>();
        Deque<String> work = new ArrayDeque<>();
        reachable.add(entry);
        work.add(entry);
        while (!work.isEmpty()) {
            String cur = work.removeFirst();
            IrBlock b = byLabel.get(cur);
            if (b == null) continue;
            switch (b.terminator()) {
                case Br br -> { if (reachable.add(br.target())) work.add(br.target()); }
                case CondBr cbr -> {
                    if (reachable.add(cbr.trueTarget())) work.add(cbr.trueTarget());
                    if (reachable.add(cbr.falseTarget())) work.add(cbr.falseTarget());
                }
                case Switch sw -> {
                    if (reachable.add(sw.defaultTarget())) work.add(sw.defaultTarget());
                    for (SwitchCase c : sw.cases()) {
                        if (reachable.add(c.target())) work.add(c.target());
                    }
                }
                case Ret ignored -> { }
                case Unreachable ignored -> { }
            }
        }

        Map<String, String> idom = IrPassContext.computeIdoms(entry, reachable, preds, byLabel);
        Map<String, List<String>> domChildren = new HashMap<>();
        for (String l : reachable) domChildren.put(l, new ArrayList<>());
        for (Map.Entry<String, String> e : idom.entrySet()) {
            domChildren.computeIfAbsent(e.getValue(), _ -> new ArrayList<>()).add(e.getKey());
        }

        ScopedMap<SimpleValue, String> values = new ScopedMap<>();
        ScopedMap<GEPValue, String> geps = new ScopedMap<>();
        ScopedMap<LoadValue, IrOperand> loadForward = new ScopedMap<>();

        int beforeSubst = subst != null ? subst.size() : 0;
        dfsCse(entry, byLabel, domChildren, preds, idom, reachable, values, geps, loadForward, subst, 0);
        if (subst != null && subst.size() > beforeSubst) {
            return FoldAndPropagatePass.foldAndPropagate(blocks, subst);
        }
        return blocks;
    }

    public static void dfsCse(String label,
                               Map<String, IrBlock> byLabel,
                               Map<String, List<String>> domChildren,
                               Map<String, List<String>> preds,
                               Map<String, String> idom,
                               Set<String> reachable,
                               ScopedMap<SimpleValue, String> values,
                               ScopedMap<GEPValue, String> geps,
                               ScopedMap<LoadValue, IrOperand> loadForward,
                               Map<String, IrOperand> subst,
                               int generation) {
        IrBlock b = byLabel.get(label);
        if (b == null || !reachable.contains(label)) return;
        values.push();
        geps.push();
        loadForward.push();
        int currentGeneration = generation;
        List<String> p = preds.getOrDefault(label, List.of());
        int predCount = 0;
        for (String pp : p) if (reachable.contains(pp)) predCount++;
        if (predCount != 1) currentGeneration++;

        for (IrInst inst : b.instructions()) {
            switch (inst) {
                case Load ld -> {
                    if (ld.isVolatile() || ld.isAtomic()) {
                        currentGeneration++;
                        break;
                    }
                    IrOperand addr = IrPassContext.resolve(ld.addr(), subst);
                    LoadValue key = new LoadValue(addr, ld.type(), currentGeneration);
                    IrOperand avail = loadForward.get(key);
                    if (avail != null) {
                        subst.put(ld.dest(), avail);
                    } else {
                        loadForward.put(key, new Var(ld.dest(), ld.type()));
                    }
                }
                case Store st -> {
                    currentGeneration++;
                    if (!st.isVolatile() && !st.isAtomic()) {
                        IrOperand addr = IrPassContext.resolve(st.addr(), subst);
                        IrOperand val = IrPassContext.resolve(st.value(), subst);
                        LoadValue key = new LoadValue(addr, st.type(), currentGeneration);
                        loadForward.put(key, val);
                    }
                }
                case Call call -> {
                    if (IrPassContext.isHintIntrinsic(call.callee())) {
                        break;
                    }
                    if (!IrPassContext.isPureMathIntrinsic(call.callee())) {
                        currentGeneration++;
                    } else {
                        SimpleValue key = callKey(call, subst);
                        String leader = values.get(key);
                        if (leader != null && call.dest() != null) {
                            subst.put(call.dest(), new Var(leader, call.retType()));
                        } else if (call.dest() != null) {
                            values.put(key, call.dest());
                        }
                    }
                }
                case BinOp bo -> {
                    SimpleValue key = binOpKey(bo, subst);
                    String leader = values.get(key);
                    if (leader != null) {
                        subst.put(bo.dest(), new Var(leader, bo.type()));
                    } else {
                        values.put(key, bo.dest());
                    }
                }
                case FNeg fn -> {
                    SimpleValue key = new SimpleValue("fneg", "fneg", fn.type(), null,
                            IrPassContext.resolve(fn.operand(), subst), null, null, null, fn.fastMathFlags());
                    String leader = values.get(key);
                    if (leader != null) subst.put(fn.dest(), new Var(leader, fn.type()));
                    else values.put(key, fn.dest());
                }
                case ICmp c -> {
                    CmpKey ck = icmpKey(c, subst);
                    SimpleValue key = new SimpleValue("icmp", ck.pred(), IrType.I1, c.type(), ck.lhs(), ck.rhs(), null, null, c.flags());
                    String leader = values.get(key);
                    if (leader != null) subst.put(c.dest(), new Var(leader, IrType.I1));
                    else values.put(key, c.dest());
                }
                case FCmp c -> {
                    CmpKey ck = fcmpKey(c, subst);
                    SimpleValue key = new SimpleValue("fcmp", ck.pred(), IrType.I1, c.type(), ck.lhs(), ck.rhs(), null, null, c.fastMathFlags());
                    String leader = values.get(key);
                    if (leader != null) subst.put(c.dest(), new Var(leader, IrType.I1));
                    else values.put(key, c.dest());
                }
                case Cast c -> {
                    SimpleValue key = new SimpleValue("cast", c.op(), c.dstType(), c.srcType(),
                            IrPassContext.resolve(c.value(), subst), null, null, null, c.flags());
                    String leader = values.get(key);
                    if (leader != null) subst.put(c.dest(), new Var(leader, c.dstType()));
                    else values.put(key, c.dest());
                }
                case Select s -> {
                    SimpleValue key = new SimpleValue("select", "", s.type(), null,
                            IrPassContext.resolve(s.cond(), subst), IrPassContext.resolve(s.trueVal(), subst), IrPassContext.resolve(s.falseVal(), subst), null, s.fastMathFlags());
                    String leader = values.get(key);
                    if (leader != null) subst.put(s.dest(), new Var(leader, s.type()));
                    else values.put(key, s.dest());
                }
                case Gep g -> {
                    GEPValue key = new GEPValue(g.strideBytes(), IrPassContext.resolve(g.base(), subst), IrPassContext.resolve(g.index(), subst), g.flags());
                    String leader = geps.get(key);
                    if (leader != null) subst.put(g.dest(), new Var(leader, IrType.PTR));
                    else geps.put(key, g.dest());
                }
                case Freeze f -> {
                    SimpleValue key = new SimpleValue("freeze", "freeze", f.type(), null,
                            IrPassContext.resolve(f.value(), subst), null, null, null, 0);
                    String leader = values.get(key);
                    if (leader != null) subst.put(f.dest(), new Var(leader, f.type()));
                    else values.put(key, f.dest());
                }
                case Alloca ignored -> {
                }
            }
        }

        for (String child : domChildren.getOrDefault(label, List.of())) {
            if (idom.get(child) != null && idom.get(child).equals(label)) {
                dfsCse(child, byLabel, domChildren, preds, idom, reachable, values, geps, loadForward, subst, currentGeneration);
            }
        }
        loadForward.pop();
        geps.pop();
        values.pop();
    }

    public static SimpleValue binOpKey(BinOp bo, Map<String, IrOperand> subst) {
        IrOperand lhs = IrPassContext.resolve(bo.lhs(), subst);
        IrOperand rhs = IrPassContext.resolve(bo.rhs(), subst);
        if (isCommutative(bo.op(), bo.type(), bo.flags()) && operandOrder(lhs, rhs) > 0) {
            IrOperand tmp = lhs; lhs = rhs; rhs = tmp;
        }
        return new SimpleValue("binop", bo.op(), bo.type(), null, lhs, rhs, null, null, bo.flags());
    }

    public static boolean isCommutative(String op) {
        return switch (op) {
            case "add", "mul", "and", "or", "xor", "fadd", "fmul" -> true;
            default -> false;
        };
    }

    public static boolean isCommutative(String op, IrType type, int flags) {
        return switch (op) {
            case "add", "mul", "and", "or", "xor" -> true;
            case "fadd", "fmul" -> type.isFloat() && FastMath.has(flags, FastMath.NSZ);
            default -> false;
        };
    }

    public static int operandOrder(IrOperand a, IrOperand b) {
        String ka = operandSortKey(a);
        String kb = operandSortKey(b);
        return ka.compareTo(kb);
    }

    public static String operandSortKey(IrOperand op) {
        return switch (op) {
            case Var v -> "2:" + v.name() + ":" + v.type();
            case IntConst c -> "0:" + c.type() + ":" + c.value();
            case FloatConst c -> "1:" + c.type() + ":" + Double.doubleToRawLongBits(c.value());
            case NullPtr np -> "0:ptr:null";
        };
    }

    public record CmpKey(String pred, IrOperand lhs, IrOperand rhs) {}

    public static CmpKey icmpKey(ICmp c, Map<String, IrOperand> subst) {
        IrOperand lhs = IrPassContext.resolve(c.lhs(), subst);
        IrOperand rhs = IrPassContext.resolve(c.rhs(), subst);
        String pred = c.pred();
        String swapped = swapIcmpPred(pred);
        if (swapped != null && operandOrder(lhs, rhs) > 0) {
            return new CmpKey(swapped, rhs, lhs);
        }
        if (isSymmetricIcmpPred(pred) && operandOrder(lhs, rhs) > 0) {
            return new CmpKey(pred, rhs, lhs);
        }
        return new CmpKey(pred, lhs, rhs);
    }

    public static CmpKey fcmpKey(FCmp c, Map<String, IrOperand> subst) {
        IrOperand lhs = IrPassContext.resolve(c.lhs(), subst);
        IrOperand rhs = IrPassContext.resolve(c.rhs(), subst);
        String pred = c.pred();
        String swapped = swapFcmpPred(pred);
        if (swapped != null && operandOrder(lhs, rhs) > 0) {
            return new CmpKey(swapped, rhs, lhs);
        }
        if (isSymmetricFcmpPred(pred) && operandOrder(lhs, rhs) > 0) {
            return new CmpKey(pred, rhs, lhs);
        }
        return new CmpKey(pred, lhs, rhs);
    }

    public static boolean isSymmetricIcmpPred(String pred) {
        return pred.equals("eq") || pred.equals("ne");
    }

    public static boolean isSymmetricFcmpPred(String pred) {
        return switch (pred) {
            case "oeq", "ueq", "one", "une", "ord", "uno", "true", "false" -> true;
            default -> false;
        };
    }

    public static String swapIcmpPred(String pred) {
        return switch (pred) {
            case "slt" -> "sgt";
            case "sgt" -> "slt";
            case "sle" -> "sge";
            case "sge" -> "sle";
            case "ult" -> "ugt";
            case "ugt" -> "ult";
            case "ule" -> "uge";
            case "uge" -> "ule";
            default -> null;
        };
    }

    public static String swapFcmpPred(String pred) {
        return switch (pred) {
            case "olt" -> "ogt";
            case "ogt" -> "olt";
            case "ole" -> "oge";
            case "oge" -> "ole";
            case "ult" -> "ugt";
            case "ugt" -> "ult";
            case "ule" -> "uge";
            case "uge" -> "ule";
            default -> null;
        };
    }

    public static SimpleValue callKey(Call call, Map<String, IrOperand> subst) {
        List<IrOperand> args = new ArrayList<>(call.args().size());
        for (IrOperand a : call.args()) args.add(IrPassContext.resolve(a, subst));
        String callee = call.callee();
        if (callee != null && callee.startsWith("@")) callee = callee.substring(1);
        return new SimpleValue("call", callee, call.retType(), null, null, null, null, args, call.fastMathFlags());
    }
}
