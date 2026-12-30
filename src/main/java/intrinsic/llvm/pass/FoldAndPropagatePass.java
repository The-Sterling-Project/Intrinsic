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
import intrinsic.llvm.LlvmIr.SwitchCase;
import intrinsic.llvm.LlvmIr.Unreachable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class FoldAndPropagatePass {
    private FoldAndPropagatePass() {
    }

    public static List<IrBlock> foldAndPropagate(List<IrBlock> blocks, Map<String, IrOperand> subst) {
        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            List<IrPhi> newPhis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                List<IrIncoming> incomings = new ArrayList<>(phi.incomings().size());
                for (IrIncoming inc : phi.incomings()) {
                    incomings.add(new IrIncoming(IrPassContext.resolve(inc.value(), subst), inc.predLabel()));
                }
                newPhis.add(new IrPhi(phi.dest(), phi.type(), incomings, phi.fastMathFlags()));
            }

            List<IrInst> newInsts = new ArrayList<>(b.instructions().size());
            for (IrInst inst : b.instructions()) {
                IrInst simplified = simplifyInst(inst, subst);
                if (simplified != null) {
                    newInsts.add(simplified);
                }
            }

            IrTerminator newTerm = simplifyTerm(b.terminator(), subst);
            out.add(new IrBlock(b.label(), newPhis, newInsts, newTerm));
        }
        return out;
    }

    public static IrInst simplifyInst(IrInst inst, Map<String, IrOperand> subst) {
        return switch (inst) {
            case BinOp b -> {
                IrOperand lhs = IrPassContext.resolve(b.lhs(), subst);
                IrOperand rhs = IrPassContext.resolve(b.rhs(), subst);
                IrOperand folded = FoldAndPropagatePass.tryFoldBinOp(b.op(), b.type(), lhs, rhs, b.flags());
                if (folded != null && !IrPassContext.isSelfRef(folded, b.dest())) {
                    subst.put(b.dest(), folded);
                    yield null;
                }
                yield new BinOp(b.dest(), b.op(), b.type(), lhs, rhs, b.flags());
            }
            case FNeg fn -> {
                IrOperand op = IrPassContext.resolve(fn.operand(), subst);
                if (op instanceof FloatConst fc) {
                    double neg = fn.type() == IrType.F32 ? -(float) fc.value() : -fc.value();
                    subst.put(fn.dest(), new FloatConst(neg, fn.type()));
                    yield null;
                }
                yield new FNeg(fn.dest(), fn.type(), op, fn.fastMathFlags());
            }
            case ICmp cmp -> {
                IrOperand lhs = IrPassContext.resolve(cmp.lhs(), subst);
                IrOperand rhs = IrPassContext.resolve(cmp.rhs(), subst);
                if (lhs instanceof IntConst l && rhs instanceof IntConst r) {
                    boolean res = evalICmp(cmp.pred(), cmp.type(), l.value(), r.value());
                    subst.put(cmp.dest(), new IntConst(res ? 1L : 0L, IrType.I1));
                    yield null;
                }
                yield new ICmp(cmp.dest(), cmp.pred(), cmp.type(), lhs, rhs, cmp.flags());
            }
            case FCmp cmp -> {
                IrOperand lhs = IrPassContext.resolve(cmp.lhs(), subst);
                IrOperand rhs = IrPassContext.resolve(cmp.rhs(), subst);
                if (lhs instanceof FloatConst l && rhs instanceof FloatConst r) {
                    boolean res = evalFCmp(cmp.pred(), cmp.type(), l.value(), r.value());
                    subst.put(cmp.dest(), new IntConst(res ? 1L : 0L, IrType.I1));
                    yield null;
                }
                yield new FCmp(cmp.dest(), cmp.pred(), cmp.type(), lhs, rhs, cmp.fastMathFlags());
            }
            case Cast c -> {
                IrOperand val = IrPassContext.resolve(c.value(), subst);
                if (c.srcType() == c.dstType() && isIdentityCast(c.op())) {
                    if (!IrPassContext.isSelfRef(val, c.dest())) {
                        subst.put(c.dest(), val);
                        yield null;
                    }
                }
                if (val instanceof IntConst ic) {
                    IrOperand folded = tryFoldIntCast(c.op(), c.srcType(), ic.value(), c.dstType());
                    if (folded != null) {
                        subst.put(c.dest(), folded);
                        yield null;
                    }
                }
                yield new Cast(c.dest(), c.op(), c.srcType(), val, c.dstType(), c.flags());
            }
            case Select s -> {
                IrOperand cond = IrPassContext.resolve(s.cond(), subst);
                IrOperand t = IrPassContext.resolve(s.trueVal(), subst);
                IrOperand f = IrPassContext.resolve(s.falseVal(), subst);
                if (cond instanceof IntConst ic) {
                    IrOperand chosen = (ic.value() & 1L) != 0L ? t : f;
                    if (!IrPassContext.isSelfRef(chosen, s.dest())) {
                        subst.put(s.dest(), chosen);
                        yield null;
                    }
                }
                if (t.equals(f) && !IrPassContext.isSelfRef(t, s.dest())) {
                    subst.put(s.dest(), t);
                    yield null;
                }
                yield new Select(s.dest(), s.type(), cond, t, f, s.fastMathFlags());
            }
            case Freeze f -> {
                IrOperand val = IrPassContext.resolve(f.value(), subst);
                if (val instanceof IntConst || val instanceof FloatConst || val instanceof NullPtr) {
                    subst.put(f.dest(), val);
                    yield null;
                }
                yield new Freeze(f.dest(), f.type(), val);
            }
            case Alloca a -> a;
            case Gep g -> {
                IrOperand base = IrPassContext.resolve(g.base(), subst);
                IrOperand idx = IrPassContext.resolve(g.index(), subst);
                if (idx instanceof IntConst(long value, IrType type) && type.narrowUnsigned(value) == 0L && !IrPassContext.isSelfRef(base, g.dest())) {
                    subst.put(g.dest(), base);
                    yield null;
                }
                yield new Gep(g.dest(), g.strideBytes(), base, idx, g.flags());
            }
            case Load ld -> new Load(ld.dest(), ld.type(), IrPassContext.resolve(ld.addr(), subst), ld.isVolatile(), ld.ordering(), ld.align());
            case Store st -> new Store(st.type(), IrPassContext.resolve(st.value(), subst), IrPassContext.resolve(st.addr(), subst), st.isVolatile(), st.ordering(), st.align());
            case Call call -> {
                List<IrOperand> newArgs = new ArrayList<>(call.args().size());
                for (IrOperand a : call.args()) {
                    newArgs.add(IrPassContext.resolve(a, subst));
                }
                yield new Call(call.dest(), call.retType(), call.callee(), newArgs, call.fastMathFlags(), call.tailKind());
            }
        };
    }

    public static boolean isIdentityCast(String op) {
        return switch (op) {
            case "sext", "zext", "trunc", "bitcast", "fpext", "fptrunc", "ptrtoaddr", "ptrtoint", "inttoptr" -> true;
            default -> false;
        };
    }

    public static IrTerminator simplifyTerm(IrTerminator term, Map<String, IrOperand> subst) {
        return switch (term) {
            case Ret r -> r.value() == null ? r : new Ret(r.type(), IrPassContext.resolve(r.value(), subst));
            case Br br -> br;
            case Unreachable u -> u;
            case CondBr cbr -> {
                IrOperand cond = IrPassContext.resolve(cbr.cond(), subst);
                if (cond instanceof IntConst ic) {
                    yield new Br((ic.value() & 1L) != 0L ? cbr.trueTarget() : cbr.falseTarget());
                }
                if (cbr.trueTarget().equals(cbr.falseTarget())) {
                    yield new Br(cbr.trueTarget());
                }
                yield new CondBr(cond, cbr.trueTarget(), cbr.falseTarget());
            }
            case Switch sw -> {
                IrOperand val = IrPassContext.resolve(sw.value(), subst);
                if (sw.cases().isEmpty()) {
                    yield new Br(sw.defaultTarget());
                }
                if (val instanceof IntConst ic) {
                    long key = sw.type().narrowUnsigned(ic.value());
                    String target = sw.defaultTarget();
                    for (SwitchCase c : sw.cases()) {
                        if (sw.type().narrowUnsigned(c.value()) == key) {
                            target = c.target();
                            break;
                        }
                    }
                    yield new Br(target);
                }
                yield new Switch(sw.type(), val, sw.defaultTarget(), sw.cases());
            }
        };
    }

    public static IrOperand tryFoldBinOp(String op, IrType type, IrOperand lhs, IrOperand rhs, int flags) {
        if (type.isIntLike) {
            boolean is64 = type.isWideInt();
            if (lhs instanceof IntConst l && rhs instanceof IntConst r) {
                long lv = l.value();
                long rv = r.value();
                Long res = switch (op) {
                    case "add" -> lv + rv;
                    case "sub" -> lv - rv;
                    case "mul" -> lv * rv;
                    case "sdiv" -> {
                        long ls = type.narrowSigned(lv);
                        long rs = type.narrowSigned(rv);
                        if (rs == 0L || (ls == minSigned(type) && rs == -1L)) yield null;
                        yield ls / rs;
                    }
                    case "srem" -> {
                        long ls = type.narrowSigned(lv);
                        long rs = type.narrowSigned(rv);
                        if (rs == 0L || (ls == minSigned(type) && rs == -1L)) yield null;
                        yield ls % rs;
                    }
                    case "udiv" -> {
                        long lu = type.narrowUnsigned(lv);
                        long ru = type.narrowUnsigned(rv);
                        if (ru == 0L) yield null;
                        yield is64 ? Long.divideUnsigned(lu, ru)
                                : Integer.toUnsignedLong(Integer.divideUnsigned((int) lu, (int) ru));
                    }
                    case "urem" -> {
                        long lu = type.narrowUnsigned(lv);
                        long ru = type.narrowUnsigned(rv);
                        if (ru == 0L) yield null;
                        yield is64 ? Long.remainderUnsigned(lu, ru)
                                : Integer.toUnsignedLong(Integer.remainderUnsigned((int) lu, (int) ru));
                    }
                    case "and" -> lv & rv;
                    case "or" -> lv | rv;
                    case "xor" -> lv ^ rv;
                    case "shl" -> {
                        long shift = type.narrowUnsigned(rv);
                        if (Long.compareUnsigned(shift, type.bitWidth) >= 0) yield null;
                        yield lv << (int) shift;
                    }
                    case "lshr" -> {
                        long shift = type.narrowUnsigned(rv);
                        if (Long.compareUnsigned(shift, type.bitWidth) >= 0) yield null;
                        yield type.narrowUnsigned(lv) >>> (int) shift;
                    }
                    case "ashr" -> {
                        long shift = type.narrowUnsigned(rv);
                        if (Long.compareUnsigned(shift, type.bitWidth) >= 0) yield null;
                        yield type.narrowSigned(lv) >> (int) shift;
                    }
                    default -> null;
                };
                if (res != null) {
                    return new IntConst(FoldAndPropagatePass.normalizeIntResult(type, res), type);
                }
            }
            if (rhs instanceof IntConst r) {
                long rv = type.narrowUnsigned(r.value());
                if (rv == 0L && (op.equals("add") || op.equals("sub") || op.equals("or") || op.equals("xor")
                        || op.equals("shl") || op.equals("lshr") || op.equals("ashr"))) {
                    return lhs;
                }
                if (rv == 0L && (op.equals("mul") || op.equals("and"))) {
                    return new IntConst(0L, type);
                }
                if (rv == 1L && (op.equals("mul") || op.equals("udiv") || (op.equals("sdiv") && type != IrType.I1))) {
                    return lhs;
                }
                if (rv == 1L && (op.equals("urem") || (op.equals("srem") && type != IrType.I1))) {
                    return new IntConst(0L, type);
                }
                if (rv == type.unsignedMask()) {
                    if (op.equals("and")) return lhs;
                    if (op.equals("or")) return new IntConst(FoldAndPropagatePass.normalizeIntResult(type, rv), type);
                }
            }
            if (lhs instanceof IntConst l) {
                long lv = type.narrowUnsigned(l.value());
                if (lv == 0L && (op.equals("add") || op.equals("or") || op.equals("xor"))) {
                    return rhs;
                }
                if (lv == 0L && (op.equals("mul") || op.equals("and"))) {
                    return new IntConst(0L, type);
                }
                if (lv == 1L && op.equals("mul")) {
                    return rhs;
                }
                if (lv == type.unsignedMask()) {
                    if (op.equals("and")) return rhs;
                    if (op.equals("or")) return new IntConst(FoldAndPropagatePass.normalizeIntResult(type, lv), type);
                }
            }
            if (lhs.equals(rhs)) {
                if (op.equals("sub") || op.equals("xor")) return new IntConst(0L, type);
                if (op.equals("and") || op.equals("or")) return lhs;
            }
        } else if (type == IrType.F32) {
            if (lhs instanceof FloatConst l && rhs instanceof FloatConst r) {
                float lf = (float) l.value();
                float rf = (float) r.value();
                float res = switch (op) {
                    case "fadd" -> lf + rf;
                    case "fsub" -> lf - rf;
                    case "fmul" -> lf * rf;
                    case "fdiv" -> lf / rf;
                    default -> Float.NaN;
                };
                if (!Float.isNaN(res)) {
                    return new FloatConst(res, type);
                }
            }
            boolean nsz = FastMath.has(flags, FastMath.NSZ);
            if (rhs instanceof FloatConst r) {
                if (op.equals("fadd") && (r.isNegativeZero() || (nsz && r.isPositiveZero()))) return lhs;
                if (op.equals("fsub") && (r.isPositiveZero() || (nsz && r.isNegativeZero()))) return lhs;
                if ((float) r.value() == 1.0f && (op.equals("fmul") || op.equals("fdiv"))) return lhs;
            }
            if (lhs instanceof FloatConst l) {
                if (op.equals("fadd") && (l.isNegativeZero() || (nsz && l.isPositiveZero()))) return rhs;
                if ((float) l.value() == 1.0f && op.equals("fmul")) return rhs;
            }
        } else if (type == IrType.F64) {
            if (lhs instanceof FloatConst l && rhs instanceof FloatConst r) {
                double lv = l.value();
                double rv = r.value();
                double res = switch (op) {
                    case "fadd" -> lv + rv;
                    case "fsub" -> lv - rv;
                    case "fmul" -> lv * rv;
                    case "fdiv" -> lv / rv;
                    default -> Double.NaN;
                };
                if (!Double.isNaN(res)) {
                    return new FloatConst(res, type);
                }
            }
            boolean nsz = FastMath.has(flags, FastMath.NSZ);
            if (rhs instanceof FloatConst r) {
                if (op.equals("fadd") && (r.isNegativeZero() || (nsz && r.isPositiveZero()))) return lhs;
                if (op.equals("fsub") && (r.isPositiveZero() || (nsz && r.isNegativeZero()))) return lhs;
                if (r.value() == 1.0 && (op.equals("fmul") || op.equals("fdiv"))) return lhs;
            }
            if (lhs instanceof FloatConst l) {
                if (op.equals("fadd") && (l.isNegativeZero() || (nsz && l.isPositiveZero()))) return rhs;
                if (l.value() == 1.0 && op.equals("fmul")) return rhs;
            }
        }
        return null;
    }

    public static IrOperand tryFoldIntCast(String op, IrType src, long v, IrType dst) {
        if (!dst.isIntLike) return null;
        return switch (op) {
            case "sext" -> new IntConst(FoldAndPropagatePass.normalizeIntResult(dst, src.narrowSigned(v)), dst);
            case "zext" -> new IntConst(FoldAndPropagatePass.normalizeIntResult(dst, src.narrowUnsigned(v)), dst);
            case "trunc" -> new IntConst(FoldAndPropagatePass.normalizeIntResult(dst, v), dst);
            case "ptrtoaddr", "ptrtoint" -> new IntConst(FoldAndPropagatePass.normalizeIntResult(dst, src.narrowUnsigned(v)), dst);
            case "inttoptr" -> {
                long addr = src.narrowUnsigned(v);
                yield addr == 0L ? NullPtr.INSTANCE : null;
            }
            default -> null;
        };
    }

    public static boolean evalICmp(String pred, IrType type, long l, long r) {
        boolean is64 = type.isWideInt();
        long lv = is64 ? l : type.narrowSigned(l);
        long rv = is64 ? r : type.narrowSigned(r);
        long lu = is64 ? l : type.narrowUnsigned(l);
        long ru = is64 ? r : type.narrowUnsigned(r);
        return switch (pred) {
            case "eq" -> lv == rv;
            case "ne" -> lv != rv;
            case "slt" -> lv < rv;
            case "sle" -> lv <= rv;
            case "sgt" -> lv > rv;
            case "sge" -> lv >= rv;
            case "ult" -> (is64 ? Long.compareUnsigned(lu, ru) : Integer.compareUnsigned((int) lu, (int) ru)) < 0;
            case "ule" -> (is64 ? Long.compareUnsigned(lu, ru) : Integer.compareUnsigned((int) lu, (int) ru)) <= 0;
            case "ugt" -> (is64 ? Long.compareUnsigned(lu, ru) : Integer.compareUnsigned((int) lu, (int) ru)) > 0;
            case "uge" -> (is64 ? Long.compareUnsigned(lu, ru) : Integer.compareUnsigned((int) lu, (int) ru)) >= 0;
            default -> throw new IllegalArgumentException("Unsupported icmp pred: " + pred);
        };
    }

    public static boolean evalFCmp(String pred, IrType type, double l, double r) {
        double lv = type == IrType.F32 ? (float) l : l;
        double rv = type == IrType.F32 ? (float) r : r;
        boolean unordered = Double.isNaN(lv) || Double.isNaN(rv);
        return switch (pred) {
            case "oeq" -> !unordered && lv == rv;
            case "ueq" -> unordered || lv == rv;
            case "one" -> !unordered && lv != rv;
            case "une" -> unordered || lv != rv;
            case "olt" -> !unordered && lv < rv;
            case "ult" -> unordered || lv < rv;
            case "ole" -> !unordered && lv <= rv;
            case "ule" -> unordered || lv <= rv;
            case "ogt" -> !unordered && lv > rv;
            case "ugt" -> unordered || lv > rv;
            case "oge" -> !unordered && lv >= rv;
            case "uge" -> unordered || lv >= rv;
            case "ord" -> !unordered;
            case "uno" -> unordered;
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("Unsupported fcmp pred: " + pred);
        };
    }

    public static long normalizeIntResult(IrType type, long value) {
        return type == IrType.I1 ? (value & 1L) : type.narrowSigned(value);
    }

    public static long minSigned(IrType type) {
        return switch (type) {
            case I1 -> -1L;
            case I8 -> Byte.MIN_VALUE;
            case I16 -> Short.MIN_VALUE;
            case I32 -> Integer.MIN_VALUE;
            case I64, PTR -> Long.MIN_VALUE;
            default -> 0L;
        };
    }
}
