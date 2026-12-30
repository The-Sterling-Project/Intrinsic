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
 * The fixed width vector scalarization algorithm comes from
 * llvm/lib/Transforms/Scalar/Scalarizer.cpp.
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
import intrinsic.llvm.LlvmIr.OpFlags;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.TailKind;
import intrinsic.llvm.LlvmIr.Unreachable;
import intrinsic.llvm.LlvmIr.Var;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class VectorScalarizerPass implements IrPass {
    public static final int MIN_LANES = 2;
    public static final int MAX_LANES = 32;

    public record VecType(int lanes, IrType elemType) {
        public VecType {
            if (lanes < MIN_LANES || lanes > MAX_LANES) {
                throw new IllegalArgumentException("Unsupported vector width: " + lanes);
            }
            if (elemType == null || elemType == IrType.VOID) {
                throw new IllegalArgumentException("Unsupported vector element type: " + elemType);
            }
        }

        public int byteSize() {
            return lanes * elemType.byteSize;
        }
    }

    public static final class FunctionState {
        private final Map<String, IrOperand[]> vecLanes = new HashMap<>();
        private final Map<String, VecType> vecTypes = new HashMap<>();
        private final Map<String, IrOperand> scalarAliases = new HashMap<>();
        private final Set<String> deferredVecRefs = new HashSet<>();
        private int synthId;

        public String freshName(String prefix) {
            return "%__vscal_" + prefix + "_" + (synthId++);
        }

        public void registerVector(String name, VecType type, IrOperand[] lanes) {
            vecTypes.put(name, type);
            vecLanes.put(name, lanes);
        }

        public void registerScalarAlias(String name, IrOperand target) {
            scalarAliases.put(name, target);
        }

        public VecType lookupVecType(String name) {
            return vecTypes.get(name);
        }

        public IrOperand[] lookupVecLanes(String name) {
            return vecLanes.get(name);
        }

        public void markDeferredVecRef(String name) {
            deferredVecRefs.add(name);
        }

        public IrOperand resolveScalar(IrOperand op) {
            IrOperand cur = op;
            java.util.Set<String> seen = null;
            while (cur instanceof Var v) {
                IrOperand mapped = scalarAliases.get(v.name());
                if (mapped == null || mapped.equals(cur)) {
                    break;
                }
                if (seen == null) {
                    seen = new java.util.HashSet<>();
                }
                if (!seen.add(v.name())) {
                    break;
                }
                cur = mapped;
            }
            return cur;
        }

        public IrOperand[] resolveVecRef(String name, VecType vt, boolean allowDeferred) {
            IrOperand[] existing = vecLanes.get(name);
            if (existing != null) {
                if (existing.length != vt.lanes()) {
                    throw new IllegalArgumentException("Vector lane count mismatch for " + name
                            + ": expected " + vt.lanes() + ", got " + existing.length);
                }
                return existing;
            }
            if (!allowDeferred) {
                throw new IllegalArgumentException("Unknown vector value: " + name);
            }
            // Loop backedge phi references can precede the defining block
            deferredVecRefs.add(name);
            IrOperand[] lanes = new IrOperand[vt.lanes()];
            for (int k = 0; k < vt.lanes(); k++) {
                lanes[k] = new Var(laneName(name, k), vt.elemType());
            }
            return lanes;
        }

        public boolean needsFixup() {
            return !scalarAliases.isEmpty() || !deferredVecRefs.isEmpty();
        }
    }

    @Override
    public List<IrBlock> run(List<IrBlock> blocks, IrPassContext ctx) {
        return scalarize(blocks, ctx.subst());
    }

    /**
     * Entry point retained for {@link IrPass} and external callers. Fixed-width vector
     * scalarization is performed inline during parsing by {@code LlvmIrParser} invoking
     * the static {@code scalarize*} helpers on this class.
     */
    public static List<IrBlock> scalarize(List<IrBlock> blocks, Map<String, IrOperand> subst) {
        if (blocks.isEmpty() || subst == null || subst.isEmpty()) {
            return blocks;
        }
        return blocks;
    }

    public static String laneName(String vecName, int lane) {
        return vecName + ".lane" + lane;
    }

    public static VecType tryParseVecType(String token) {
        if (token == null) {
            return null;
        }
        String t = token.trim();
        if (t.length() < 6 || t.charAt(0) != '<' || t.charAt(t.length() - 1) != '>') {
            return null;
        }
        String inner = t.substring(1, t.length() - 1).trim();
        if (inner.startsWith("vscale")) {
            return null;
        }
        int xIdx = -1;
        for (int i = 0; i < inner.length(); i++) {
            if (inner.charAt(i) == 'x') {
                boolean leftOk = i > 0 && Character.isWhitespace(inner.charAt(i - 1));
                boolean rightOk = i + 1 < inner.length() && Character.isWhitespace(inner.charAt(i + 1));
                if (leftOk && rightOk) {
                    xIdx = i;
                    break;
                }
            }
        }
        if (xIdx < 0) {
            return null;
        }
        String countStr = inner.substring(0, xIdx).trim();
        String elemStr = inner.substring(xIdx + 1).trim();
        int lanes = parsePositiveInt(countStr);
        if (lanes < MIN_LANES || lanes > MAX_LANES) {
            return null;
        }
        IrType elem = tryParseElemType(elemStr);
        if (elem == null) {
            return null;
        }
        return new VecType(lanes, elem);
    }

    private static int parsePositiveInt(String s) {
        if (s.isEmpty()) {
            return -1;
        }
        int val = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
            val = val * 10 + (c - '0');
            if (val > MAX_LANES) {
                return -1;
            }
        }
        return val;
    }

    private static IrType tryParseElemType(String s) {
        return switch (s) {
            case "i1" -> IrType.I1;
            case "i8" -> IrType.I8;
            case "i16" -> IrType.I16;
            case "i32" -> IrType.I32;
            case "i64" -> IrType.I64;
            case "float" -> IrType.F32;
            case "double" -> IrType.F64;
            case "ptr" -> IrType.PTR;
            default -> null;
        };
    }

    public static IrOperand defaultConst(IrType type) {
        if (type == IrType.PTR) {
            return NullPtr.INSTANCE;
        }
        if (type.isFloat()) {
            return new FloatConst(0.0, type);
        }
        return new IntConst(0L, type);
    }

    public static IrOperand[] splatLanes(int lanes, IrOperand scalar) {
        IrOperand[] out = new IrOperand[lanes];
        Arrays.fill(out, scalar);
        return out;
    }

    public static IrOperand[] defaultLanes(VecType vt) {
        return splatLanes(vt.lanes(), defaultConst(vt.elemType()));
    }

    public static void scalarizePhi(String dest, VecType vt, List<IrOperand[]> incomingLanes,
                                    List<String> predLabels, int fmf, FunctionState state,
                                    List<IrPhi> outPhis) {
        int n = vt.lanes();
        IrType elem = vt.elemType();
        IrOperand[] laneVars = new IrOperand[n];
        for (int k = 0; k < n; k++) {
            String lName = laneName(dest, k);
            List<IrIncoming> incomings = new ArrayList<>(incomingLanes.size());
            for (int i = 0; i < incomingLanes.size(); i++) {
                incomings.add(new IrIncoming(incomingLanes.get(i)[k], predLabels.get(i)));
            }
            outPhis.add(new IrPhi(lName, elem, incomings, fmf));
            laneVars[k] = new Var(lName, elem);
        }
        state.registerVector(dest, vt, laneVars);
    }

    public static void scalarizeLoad(String dest, VecType vt, IrOperand addr, boolean isVolatile,
                                     AtomicOrdering ordering, int align, FunctionState state,
                                     List<IrInst> outInsts) {
        int n = vt.lanes();
        IrType elem = vt.elemType();
        if (n <= 0 || elem == null || elem.byteSize <= 0) {
            throw new IllegalArgumentException("Invalid vector load shape");
        }
        if (elem == IrType.I1) {
            throw new UnsupportedOperationException("Cannot scalarize <" + n + " x i1> memory load");
        }
        int laneAlign = align == 0 ? 0 : Math.min(align, elem.byteSize);
        IrOperand resolvedAddr = state.resolveScalar(addr);
        IrOperand[] laneVars = new IrOperand[n];
        for (int k = 0; k < n; k++) {
            IrOperand laneAddr = resolvedAddr;
            if (k > 0) {
                String addrName = state.freshName(dest + ".addr" + k);
                outInsts.add(new Gep(addrName, elem.byteSize, resolvedAddr,
                        new IntConst(k, IrType.I64), OpFlags.INBOUNDS));
                laneAddr = new Var(addrName, IrType.PTR);
            }
            String lName = laneName(dest, k);
            outInsts.add(new Load(lName, elem, laneAddr, isVolatile, ordering, laneAlign));
            laneVars[k] = new Var(lName, elem);
        }
        state.registerVector(dest, vt, laneVars);
    }

    public static void scalarizeStore(VecType vt, IrOperand[] values, IrOperand addr, boolean isVolatile,
                                      AtomicOrdering ordering, int align, FunctionState state,
                                      List<IrInst> outInsts) {
        int n = vt.lanes();
        IrType elem = vt.elemType();
        if (n <= 0 || elem == null || elem.byteSize <= 0 || values == null || values.length != n) {
            throw new IllegalArgumentException("Invalid vector store shape");
        }
        if (elem == IrType.I1) {
            throw new UnsupportedOperationException("Cannot scalarize <" + n + " x i1> memory store");
        }
        int laneAlign = align == 0 ? 0 : Math.min(align, elem.byteSize);
        IrOperand resolvedAddr = state.resolveScalar(addr);
        String prefix = state.freshName("vst");
        for (int k = 0; k < n; k++) {
            IrOperand laneAddr = resolvedAddr;
            if (k > 0) {
                String addrName = state.freshName(prefix + ".addr" + k);
                outInsts.add(new Gep(addrName, elem.byteSize, resolvedAddr,
                        new IntConst(k, IrType.I64), OpFlags.INBOUNDS));
                laneAddr = new Var(addrName, IrType.PTR);
            }
            outInsts.add(new Store(elem, state.resolveScalar(values[k]), laneAddr,
                    isVolatile, ordering, laneAlign));
        }
    }

    public static void scalarizeExtractElement(String dest, VecType vt, IrOperand[] lanes,
                                                IrOperand index, FunctionState state,
                                                List<IrInst> outInsts) {
        IrOperand idx = state.resolveScalar(index);
        int vecLanes = vt.lanes();
        if (idx instanceof IntConst ic) {
            long raw = ic.value();
            if (raw >= 0L && raw < vecLanes) {
                state.registerScalarAlias(dest, state.resolveScalar(lanes[(int) raw]));
            } else {
                state.registerScalarAlias(dest, defaultConst(vt.elemType()));
            }
            return;
        }
        IrType idxType = idx.type();
        IrType elem = vt.elemType();
        int n = vt.lanes();
        IrOperand cur = state.resolveScalar(lanes[0]);
        for (int k = 1; k < n; k++) {
            String cmpName = state.freshName("exeq");
            outInsts.add(new ICmp(cmpName, "eq", idxType, idx, new IntConst(k, idxType)));
            String selDest = (k == n - 1) ? dest : state.freshName("exsel");
            outInsts.add(new Select(selDest, elem, new Var(cmpName, IrType.I1),
                    state.resolveScalar(lanes[k]), cur));
            cur = new Var(selDest, elem);
        }
    }

    public static void scalarizeInsertElement(String dest, VecType vt, IrOperand[] lanes,
                                               IrOperand elt, IrOperand index, FunctionState state,
                                               List<IrInst> outInsts) {
        IrOperand scalarElt = state.resolveScalar(elt);
        IrOperand idx = state.resolveScalar(index);
        int n = vt.lanes();
        if (idx instanceof IntConst ic) {
            IrOperand[] out = new IrOperand[n];
            for (int k = 0; k < n; k++) {
                out[k] = state.resolveScalar(lanes[k]);
            }
            long raw = ic.value();
            if (raw >= 0L && raw < n) {
                out[(int) raw] = scalarElt;
            }
            state.registerVector(dest, vt, out);
            return;
        }
        IrType idxType = idx.type();
        IrType elem = vt.elemType();
        IrOperand[] out = new IrOperand[n];
        for (int k = 0; k < n; k++) {
            String cmpName = state.freshName("ineq");
            outInsts.add(new ICmp(cmpName, "eq", idxType, idx, new IntConst(k, idxType)));
            String lName = laneName(dest, k);
            outInsts.add(new Select(lName, elem, new Var(cmpName, IrType.I1),
                    scalarElt, state.resolveScalar(lanes[k])));
            out[k] = new Var(lName, elem);
        }
        state.registerVector(dest, vt, out);
    }

    public static void scalarizeShuffleVector(String dest, VecType srcVt, IrOperand[] v1, IrOperand[] v2,
                                               int[] mask, FunctionState state) {
        int srcLen = srcVt.lanes();
        int outLen = mask.length;
        IrType elem = srcVt.elemType();
        IrOperand[] out = new IrOperand[outLen];
        for (int k = 0; k < outLen; k++) {
            int m = mask[k];
            if (m < 0 || m >= v1.length + v2.length) {
                out[k] = defaultConst(elem);
            } else if (m < v1.length) {
                out[k] = state.resolveScalar(v1[m]);
            } else {
                out[k] = state.resolveScalar(v2[m - v1.length]);
            }
        }
        if (outLen == 1) {
            state.registerScalarAlias(dest, out[0]);
            return;
        }
        state.registerVector(dest, new VecType(outLen, elem), out);
    }

    public static void scalarizeBinOp(String dest, String op, VecType vt, IrOperand[] lhs,
                                      IrOperand[] rhs, int flags, FunctionState state,
                                      List<IrInst> outInsts) {
        int n = vt.lanes();
        IrType elem = vt.elemType();
        IrOperand[] out = new IrOperand[n];
        for (int k = 0; k < n; k++) {
            String lName = laneName(dest, k);
            outInsts.add(new BinOp(lName, op, elem, state.resolveScalar(lhs[k]),
                    state.resolveScalar(rhs[k]), flags));
            out[k] = new Var(lName, elem);
        }
        state.registerVector(dest, vt, out);
    }

    public static void scalarizeFNeg(String dest, VecType vt, IrOperand[] operand, int fmf,
                                     FunctionState state, List<IrInst> outInsts) {
        int n = vt.lanes();
        IrType elem = vt.elemType();
        IrOperand[] out = new IrOperand[n];
        for (int k = 0; k < n; k++) {
            String lName = laneName(dest, k);
            outInsts.add(new FNeg(lName, elem, state.resolveScalar(operand[k]), fmf));
            out[k] = new Var(lName, elem);
        }
        state.registerVector(dest, vt, out);
    }

    public static void scalarizeFreeze(String dest, VecType vt, IrOperand[] values,
                                       FunctionState state, List<IrInst> outInsts) {
        int n = vt.lanes();
        IrType elem = vt.elemType();
        IrOperand[] out = new IrOperand[n];
        for (int k = 0; k < n; k++) {
            String lName = laneName(dest, k);
            outInsts.add(new Freeze(lName, elem, state.resolveScalar(values[k])));
            out[k] = new Var(lName, elem);
        }
        state.registerVector(dest, vt, out);
    }

    public static void scalarizeCast(String dest, String op, VecType srcVt, IrOperand[] values,
                                     VecType dstVt, int flags, FunctionState state,
                                     List<IrInst> outInsts) {
        if (srcVt.lanes() != dstVt.lanes()) {
            throw new IllegalArgumentException("Vector cast lane mismatch: "
                    + srcVt.lanes() + " vs " + dstVt.lanes());
        }
        int n = dstVt.lanes();
        IrType srcElem = srcVt.elemType();
        IrType dstElem = dstVt.elemType();
        IrOperand[] out = new IrOperand[n];
        for (int k = 0; k < n; k++) {
            String lName = laneName(dest, k);
            outInsts.add(new Cast(lName, op, srcElem, state.resolveScalar(values[k]), dstElem, flags));
            out[k] = new Var(lName, dstElem);
        }
        state.registerVector(dest, dstVt, out);
    }

    public static void scalarizeCmp(String dest, String pred, boolean isFloat, VecType vt,
                                    IrOperand[] lhs, IrOperand[] rhs, int flags,
                                    FunctionState state, List<IrInst> outInsts) {
        int n = vt.lanes();
        IrType elem = vt.elemType();
        IrOperand[] out = new IrOperand[n];
        for (int k = 0; k < n; k++) {
            String lName = laneName(dest, k);
            IrOperand a = state.resolveScalar(lhs[k]);
            IrOperand b = state.resolveScalar(rhs[k]);
            if (isFloat) {
                outInsts.add(new FCmp(lName, pred, elem, a, b, flags));
            } else {
                outInsts.add(new ICmp(lName, pred, elem, a, b, flags));
            }
            out[k] = new Var(lName, IrType.I1);
        }
        state.registerVector(dest, new VecType(n, IrType.I1), out);
    }

    public static void scalarizeSelect(String dest, VecType vt, IrOperand[] condLanes,
                                       IrOperand[] trueLanes, IrOperand[] falseLanes, int fmf,
                                       FunctionState state, List<IrInst> outInsts) {
        int n = vt.lanes();
        IrType elem = vt.elemType();
        IrOperand[] out = new IrOperand[n];
        for (int k = 0; k < n; k++) {
            String lName = laneName(dest, k);
            outInsts.add(new Select(lName, elem, state.resolveScalar(condLanes[k]),
                    state.resolveScalar(trueLanes[k]), state.resolveScalar(falseLanes[k]), fmf));
            out[k] = new Var(lName, elem);
        }
        state.registerVector(dest, vt, out);
    }

    public static void scalarizeElementwiseCall(String dest, VecType retVt, String callee,
                                                List<IrOperand[]> argsPerParam, int fmf,
                                                TailKind tailKind, FunctionState state,
                                                List<IrInst> outInsts) {
        int n = retVt.lanes();
        IrType elem = retVt.elemType();
        String scalarCallee = scalarizeIntrinsicName(callee);
        IrOperand[] out = new IrOperand[n];
        for (int k = 0; k < n; k++) {
            List<IrOperand> laneArgs = new ArrayList<>(argsPerParam.size());
            for (int a = 0; a < argsPerParam.size(); a++) {
                IrOperand[] arg = argsPerParam.get(a);
                // Scalar arguments such as immarg flags broadcast to every lane
                IrOperand val = arg.length == 1 ? arg[0] : arg[k];
                laneArgs.add(state.resolveScalar(val));
            }
            String lName = dest == null ? null : laneName(dest, k);
            outInsts.add(new Call(lName, elem, scalarCallee, laneArgs, fmf, tailKind));
            if (lName != null) {
                out[k] = new Var(lName, elem);
            }
        }
        if (dest != null) {
            state.registerVector(dest, retVt, out);
        }
    }

    public static boolean isReductionIntrinsic(String callee) {
        return callee != null && callee.startsWith("llvm.vector.reduce.");
    }

    public static void scalarizeReductionCall(String dest, IrType retType, String callee,
                                              IrOperand[] vecLanes, IrOperand startVal,
                                              int fmf, FunctionState state, List<IrInst> outInsts) {
        String rest = callee.substring("llvm.vector.reduce.".length());
        int dot = rest.indexOf('.');
        String kind = dot >= 0 ? rest.substring(0, dot) : rest;
        int n = vecLanes.length;
        IrOperand[] level = new IrOperand[n];
        for (int i = 0; i < n; i++) {
            level[i] = state.resolveScalar(vecLanes[i]);
        }

        boolean hasStart = startVal != null;
        IrOperand resolvedStart = hasStart ? state.resolveScalar(startVal) : null;
        boolean dropIdentityStart = false;
        if (hasStart) {
            if (kind.equals("fadd") && resolvedStart instanceof FloatConst fc
                    && (fc.isNegativeZero() || (fc.isPositiveZero() && FastMath.has(fmf, FastMath.NSZ)))) {
                dropIdentityStart = true;
            } else if (kind.equals("fmul") && resolvedStart instanceof FloatConst fc && fc.value() == 1.0) {
                dropIdentityStart = true;
            }
        }
        boolean combineStart = hasStart && !dropIdentityStart;

        boolean sequential = kind.equals("sub")
                || ((kind.equals("fadd") || kind.equals("fmul")) && !FastMath.has(fmf, FastMath.REASSOC));
        if (sequential) {
            if (n == 1 && !combineStart) {
                state.registerScalarAlias(dest, level[0]);
                return;
            }
            IrOperand acc = combineStart ? resolvedStart : level[0];
            int startIdx = combineStart ? 0 : 1;
            for (int i = startIdx; i < n; i++) {
                String outName = (i == n - 1) ? dest : state.freshName("red");
                emitReductionOp(outName, kind, retType, acc, level[i], fmf, outInsts);
                acc = new Var(outName, retType);
            }
            return;
        }

        int len = n;
        while (len > 1) {
            int pairs = len / 2;
            int nextLen = pairs + (len & 1);
            IrOperand[] next = new IrOperand[nextLen];
            boolean isFinal = (nextLen == 1) && !combineStart;
            for (int i = 0; i < pairs; i++) {
                String outName = (isFinal && pairs == 1) ? dest : state.freshName("red");
                emitReductionOp(outName, kind, retType, level[i * 2], level[i * 2 + 1], fmf, outInsts);
                next[i] = new Var(outName, retType);
            }
            if ((len & 1) != 0) {
                next[pairs] = level[len - 1];
            }
            level = next;
            len = nextLen;
        }

        if (combineStart) {
            emitReductionOp(dest, kind, retType, resolvedStart, level[0], fmf, outInsts);
        } else if (n == 1) {
            state.registerScalarAlias(dest, level[0]);
        }
    }

    private static void emitReductionOp(String dest, String kind, IrType type,
                                        IrOperand a, IrOperand b, int fmf,
                                        List<IrInst> outInsts) {
        switch (kind) {
            case "add", "sub", "mul", "and", "or", "xor" ->
                    outInsts.add(new BinOp(dest, kind, type, a, b, 0));
            case "fadd", "fmul" ->
                    outInsts.add(new BinOp(dest, kind, type, a, b, fmf));
            case "smin", "smax", "umin", "umax" ->
                    outInsts.add(new Call(dest, type,
                            "llvm." + kind + "." + scalarTypeSuffix(type),
                            List.of(a, b), fmf, TailKind.NONE));
            case "fmin" ->
                    outInsts.add(new Call(dest, type,
                            "llvm.minnum." + scalarTypeSuffix(type),
                            List.of(a, b), fmf, TailKind.NONE));
            case "fmax" ->
                    outInsts.add(new Call(dest, type,
                            "llvm.maxnum." + scalarTypeSuffix(type),
                            List.of(a, b), fmf, TailKind.NONE));
            default -> throw new IllegalArgumentException("Unsupported vector reduction intrinsic: llvm.vector.reduce." + kind);
        }
    }

    private static String scalarizeIntrinsicName(String callee) {
        String[] parts = callee.split("\\.");
        StringBuilder sb = new StringBuilder(callee.length());
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append('.');
            }
            sb.append(stripVectorPrefix(parts[i]));
        }
        return sb.toString();
    }

    private static String stripVectorPrefix(String part) {
        if (part.length() < 3 || part.charAt(0) != 'v') {
            return part;
        }
        int i = 1;
        while (i < part.length() && part.charAt(i) >= '0' && part.charAt(i) <= '9') {
            i++;
        }
        if (i == 1 || i >= part.length()) {
            return part;
        }
        String suffix = part.substring(i);
        return switch (suffix) {
            case "i1", "i8", "i16", "i32", "i64", "f32", "f64", "p0" -> suffix;
            default -> part;
        };
    }

    private static String scalarTypeSuffix(IrType type) {
        return switch (type) {
            case I1 -> "i1";
            case I8 -> "i8";
            case I16 -> "i16";
            case I32 -> "i32";
            case I64 -> "i64";
            case F32 -> "f32";
            case F64 -> "f64";
            case PTR -> "p0";
            default -> throw new IllegalArgumentException("Unsupported scalar type suffix: " + type);
        };
    }

    public static List<IrBlock> finishFunction(List<IrBlock> blocks, FunctionState state) {
        if (!state.needsFixup()) {
            return blocks;
        }
        Map<String, IrOperand> rewrite = new HashMap<>(state.scalarAliases);
        for (String vecName : state.deferredVecRefs) {
            IrOperand[] lanes = state.vecLanes.get(vecName);
            if (lanes == null) {
                continue;
            }
            for (int k = 0; k < lanes.length; k++) {
                String lName = laneName(vecName, k);
                IrOperand target = state.resolveScalar(lanes[k]);
                if (!(target instanceof Var v && v.name().equals(lName))) {
                    rewrite.put(lName, target);
                }
            }
        }
        if (rewrite.isEmpty()) {
            return blocks;
        }
        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            List<IrPhi> newPhis = new ArrayList<>(b.phis().size());
            for (IrPhi p : b.phis()) {
                List<IrIncoming> newInc = new ArrayList<>(p.incomings().size());
                for (IrIncoming in : p.incomings()) {
                    newInc.add(new IrIncoming(applyRewrite(in.value(), rewrite), in.predLabel()));
                }
                newPhis.add(new IrPhi(p.dest(), p.type(), newInc, p.fastMathFlags()));
            }
            List<IrInst> newInsts = new ArrayList<>(b.instructions().size());
            for (IrInst inst : b.instructions()) {
                newInsts.add(rewriteInst(inst, rewrite));
            }
            IrTerminator newTerm = rewriteTerm(b.terminator(), rewrite);
            out.add(new IrBlock(b.label(), newPhis, newInsts, newTerm));
        }
        return out;
    }

    private static IrOperand applyRewrite(IrOperand op, Map<String, IrOperand> rewrite) {
        IrOperand cur = op;
        java.util.Set<String> seen = null;
        while (cur instanceof Var v) {
            IrOperand mapped = rewrite.get(v.name());
            if (mapped == null || mapped.equals(cur)) {
                break;
            }
            if (seen == null) {
                seen = new java.util.HashSet<>();
            }
            if (!seen.add(v.name())) {
                break;
            }
            cur = mapped;
        }
        return cur;
    }

    private static IrInst rewriteInst(IrInst inst, Map<String, IrOperand> r) {
        return switch (inst) {
            case Alloca a -> a;
            case BinOp b -> new BinOp(b.dest(), b.op(), b.type(),
                    applyRewrite(b.lhs(), r), applyRewrite(b.rhs(), r), b.flags());
            case FNeg fn -> new FNeg(fn.dest(), fn.type(), applyRewrite(fn.operand(), r), fn.fastMathFlags());
            case ICmp c -> new ICmp(c.dest(), c.pred(), c.type(),
                    applyRewrite(c.lhs(), r), applyRewrite(c.rhs(), r), c.flags());
            case FCmp c -> new FCmp(c.dest(), c.pred(), c.type(),
                    applyRewrite(c.lhs(), r), applyRewrite(c.rhs(), r), c.fastMathFlags());
            case Cast c -> new Cast(c.dest(), c.op(), c.srcType(),
                    applyRewrite(c.value(), r), c.dstType(), c.flags());
            case Select s -> new Select(s.dest(), s.type(),
                    applyRewrite(s.cond(), r), applyRewrite(s.trueVal(), r),
                    applyRewrite(s.falseVal(), r), s.fastMathFlags());
            case Gep g -> new Gep(g.dest(), g.strideBytes(),
                    applyRewrite(g.base(), r), applyRewrite(g.index(), r), g.flags());
            case Load l -> new Load(l.dest(), l.type(), applyRewrite(l.addr(), r),
                    l.isVolatile(), l.ordering(), l.align());
            case Store st -> new Store(st.type(), applyRewrite(st.value(), r),
                    applyRewrite(st.addr(), r), st.isVolatile(), st.ordering(), st.align());
            case Call c -> {
                List<IrOperand> args = new ArrayList<>(c.args().size());
                for (IrOperand a : c.args()) {
                    args.add(applyRewrite(a, r));
                }
                yield new Call(c.dest(), c.retType(), c.callee(), args, c.fastMathFlags(), c.tailKind());
            }
            case Freeze f -> new Freeze(f.dest(), f.type(), applyRewrite(f.value(), r));
        };
    }

    private static IrTerminator rewriteTerm(IrTerminator term, Map<String, IrOperand> r) {
        return switch (term) {
            case Ret ret -> ret.value() == null ? ret : new Ret(ret.type(), applyRewrite(ret.value(), r));
            case Br br -> br;
            case CondBr cbr -> new CondBr(applyRewrite(cbr.cond(), r), cbr.trueTarget(), cbr.falseTarget());
            case Switch sw -> new Switch(sw.type(), applyRewrite(sw.value(), r), sw.defaultTarget(), sw.cases());
            case Unreachable u -> u;
        };
    }
}
