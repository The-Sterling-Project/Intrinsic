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
 * The reduction recurrence validation logic for expression-tree reductions
 * (RecurrenceDescriptor::isReductionPHI and isMinMaxRecurrence rules) comes
 * from llvm/lib/Analysis/IVDescriptors.cpp and
 * llvm/lib/Transforms/Vectorize/LoopVectorize.cpp.
 *
 * Part of the LLVM Project, under the Apache License v2.0 with LLVM Exceptions.
 * See https://llvm.org/LICENSE.txt for license information.
 * SPDX-License-Identifier: Apache-2.0 WITH LLVM-exception
 */
package intrinsic.llvm;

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
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrTerminator;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.SwitchCase;
import intrinsic.llvm.LlvmIr.Unreachable;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.eval.AdaptiveDispatch;
import intrinsic.eval.ProfitabilityModel;
import intrinsic.eval.ProfitabilityModel.ElementClass;
import intrinsic.eval.ProfitabilityModel.OpClass;
import intrinsic.eval.ProfitabilityModel.VectorKernelSpec;
import intrinsic.vector.IntrinsicDouble4;
import intrinsic.vector.IntrinsicFloat8;
import intrinsic.vector.IntrinsicInt16;
import intrinsic.vector.IntrinsicInt8;
import intrinsic.vector.IntrinsicLong4;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class HyperLane {
    public static final int LANES = 8;
    public static final int DOUBLE_LANES = 4;
    public static final int LONG_LANES = 4;
    public static final int SHORT_LANES = 16;
    private static final MethodHandle ADD_LOOP;
    private static final MethodHandle SUB_LOOP;
    private static final MethodHandle MUL_LOOP;
    private static final MethodHandle MIN_LOOP;
    private static final MethodHandle MAX_LOOP;
    private static final MethodHandle FMA_LOOP;
    private static final MethodHandle SUM_LOOP;
    private static final MethodHandle DOT_F32_LOOP;
    private static final MethodHandle AXPY_F32_LOOP;
    private static final MethodHandle SCALE_F32_LOOP;
    private static final MethodHandle MIN_F32_LOOP;
    private static final MethodHandle MAX_F32_LOOP;
    private static final MethodHandle ADD_F64_LOOP;
    private static final MethodHandle SUB_F64_LOOP;
    private static final MethodHandle MUL_F64_LOOP;
    private static final MethodHandle DIV_F64_LOOP;
    private static final MethodHandle MIN_F64_LOOP;
    private static final MethodHandle MAX_F64_LOOP;
    private static final MethodHandle FMA_F64_LOOP;
    private static final MethodHandle SUM_F64_LOOP;
    private static final MethodHandle DOT_F64_LOOP;
    private static final MethodHandle AXPY_F64_LOOP;
    private static final MethodHandle SCALE_F64_LOOP;
    private static final MethodHandle DOT_I8_I8;
    private static final MethodHandle DOT_U8_U8;
    private static final MethodHandle DOT_U8_I8;
    private static final MethodHandle DOT_I8_I8_BIAS;
    private static final MethodHandle DOT_U8_I8_BIAS;
    private static final MethodHandle DOT_I8_I8_STRIDED;
    private static final MethodHandle DOT_U8_I8_STRIDED;
    private static final MethodHandle SUM_I8;
    private static final MethodHandle SUM_U8;
    private static final MethodHandle SUM_I32;
    private static final MethodHandle MIN_I32;
    private static final MethodHandle MAX_I32;
    private static final MethodHandle ADD_I32_LOOP;
    private static final MethodHandle SUB_I32_LOOP;
    private static final MethodHandle MUL_I32_LOOP;
    private static final MethodHandle SUM_I64;
    private static final MethodHandle ADD_I64_LOOP;
    private static final MethodHandle SUB_I64_LOOP;
    private static final MethodHandle MUL_I64_LOOP;
    private static final MethodHandle AND_I64_LOOP;
    private static final MethodHandle OR_I64_LOOP;
    private static final MethodHandle XOR_I64_LOOP;
    private static final MethodHandle DOT_I16_I16;
    private static final MethodHandle DOT_U16_U16;
    private static final MethodHandle DOT_U16_I16;
    private static final MethodHandle DOT_I16_I16_BIAS;
    private static final MethodHandle DOT_U16_I16_BIAS;
    private static final MethodHandle SUM_I16;
    private static final MethodHandle SUM_U16;
    private static final MethodHandle ADD_I16_LOOP;
    private static final MethodHandle SUB_I16_LOOP;
    private static final MethodHandle MUL_I16_LOOP;
    private static final MethodHandle AND_I16_LOOP;
    private static final MethodHandle OR_I16_LOOP;
    private static final MethodHandle XOR_I16_LOOP;
    private static final MethodHandle PREFIX_SUM_I32;
    private static final MethodHandle PREFIX_SUM_I64;
    private static final MethodHandle PREFIX_SUM_F32;
    private static final MethodHandle PREFIX_SUM_F64;
    private static final MethodHandle EMA_F32;
    private static final MethodHandle EMA_F64;

    static {
        try {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            MethodType binType = MethodType.methodType(void.class, long.class, long.class, long.class, int.class);
            MethodType fmaType = MethodType.methodType(void.class, long.class, long.class, long.class, long.class, int.class);
            MethodType sumType = MethodType.methodType(float.class, long.class, int.class);
            MethodType dotF32Type = MethodType.methodType(float.class, long.class, long.class, int.class);
            MethodType axpyF32Type = MethodType.methodType(void.class, float.class, long.class, long.class, long.class, int.class);
            MethodType scaleF32Type = MethodType.methodType(void.class, float.class, long.class, long.class, int.class);
            MethodType sumF64Type = MethodType.methodType(double.class, long.class, int.class);
            MethodType dotF64Type = MethodType.methodType(double.class, long.class, long.class, int.class);
            MethodType axpyF64Type = MethodType.methodType(void.class, double.class, long.class, long.class, long.class, int.class);
            MethodType scaleF64Type = MethodType.methodType(void.class, double.class, long.class, long.class, int.class);
            MethodType dotI8Type = MethodType.methodType(int.class, long.class, long.class, int.class);
            MethodType dotI8BiasType = MethodType.methodType(int.class, long.class, long.class, int.class, int.class);
            MethodType dotI8StridedType = MethodType.methodType(int.class, long.class, long.class, long.class, long.class, int.class);
            MethodType sumI32Type = MethodType.methodType(int.class, long.class, int.class);
            MethodType sumI64Type = MethodType.methodType(long.class, long.class, int.class);
            MethodType prefixSumType = MethodType.methodType(void.class, long.class, long.class, int.class);
            MethodType emaF32Type = MethodType.methodType(void.class, long.class, long.class, int.class, float.class, float.class);
            MethodType emaF64Type = MethodType.methodType(void.class, long.class, long.class, int.class, double.class, double.class);
            ADD_LOOP = lookup.findStatic(IntrinsicFloat8.class, "addLoop", binType);
            SUB_LOOP = lookup.findStatic(IntrinsicFloat8.class, "subLoop", binType);
            MUL_LOOP = lookup.findStatic(IntrinsicFloat8.class, "mulLoop", binType);
            MIN_LOOP = lookup.findStatic(IntrinsicFloat8.class, "minLoop", binType);
            MAX_LOOP = lookup.findStatic(IntrinsicFloat8.class, "maxLoop", binType);
            FMA_LOOP = lookup.findStatic(IntrinsicFloat8.class, "fmaLoop", fmaType);
            SUM_LOOP = lookup.findStatic(IntrinsicFloat8.class, "sum", sumType);
            DOT_F32_LOOP = lookup.findStatic(IntrinsicFloat8.class, "dotF32", dotF32Type);
            AXPY_F32_LOOP = lookup.findStatic(IntrinsicFloat8.class, "axpyLoop", axpyF32Type);
            SCALE_F32_LOOP = lookup.findStatic(IntrinsicFloat8.class, "scaleLoop", scaleF32Type);
            MIN_F32_LOOP = lookup.findStatic(IntrinsicFloat8.class, "minF32", sumType);
            MAX_F32_LOOP = lookup.findStatic(IntrinsicFloat8.class, "maxF32", sumType);
            ADD_F64_LOOP = lookup.findStatic(IntrinsicDouble4.class, "addLoop", binType);
            SUB_F64_LOOP = lookup.findStatic(IntrinsicDouble4.class, "subLoop", binType);
            MUL_F64_LOOP = lookup.findStatic(IntrinsicDouble4.class, "mulLoop", binType);
            DIV_F64_LOOP = lookup.findStatic(IntrinsicDouble4.class, "divLoop", binType);
            MIN_F64_LOOP = lookup.findStatic(IntrinsicDouble4.class, "minLoop", binType);
            MAX_F64_LOOP = lookup.findStatic(IntrinsicDouble4.class, "maxLoop", binType);
            FMA_F64_LOOP = lookup.findStatic(IntrinsicDouble4.class, "fmaLoop", fmaType);
            SUM_F64_LOOP = lookup.findStatic(IntrinsicDouble4.class, "sum", sumF64Type);
            DOT_F64_LOOP = lookup.findStatic(IntrinsicDouble4.class, "dot", dotF64Type);
            AXPY_F64_LOOP = lookup.findStatic(IntrinsicDouble4.class, "axpyLoop", axpyF64Type);
            SCALE_F64_LOOP = lookup.findStatic(IntrinsicDouble4.class, "scaleLoop", scaleF64Type);
            DOT_I8_I8 = lookup.findStatic(IntrinsicInt8.class, "dotI8I8", dotI8Type);
            DOT_U8_U8 = lookup.findStatic(IntrinsicInt8.class, "dotU8U8", dotI8Type);
            DOT_U8_I8 = lookup.findStatic(IntrinsicInt8.class, "dotU8I8", dotI8Type);
            DOT_I8_I8_BIAS = lookup.findStatic(IntrinsicInt8.class, "dotI8I8WithBias", dotI8BiasType);
            DOT_U8_I8_BIAS = lookup.findStatic(IntrinsicInt8.class, "dotU8I8WithBias", dotI8BiasType);
            DOT_I8_I8_STRIDED = lookup.findStatic(IntrinsicInt8.class, "dotI8I8Strided", dotI8StridedType);
            DOT_U8_I8_STRIDED = lookup.findStatic(IntrinsicInt8.class, "dotU8I8Strided", dotI8StridedType);
            SUM_I8 = lookup.findStatic(IntrinsicInt8.class, "sumI8", sumI32Type);
            SUM_U8 = lookup.findStatic(IntrinsicInt8.class, "sumU8", sumI32Type);
            SUM_I32 = lookup.findStatic(IntrinsicInt8.class, "sumI32", sumI32Type);
            MIN_I32 = lookup.findStatic(IntrinsicInt8.class, "minI32", sumI32Type);
            MAX_I32 = lookup.findStatic(IntrinsicInt8.class, "maxI32", sumI32Type);
            ADD_I32_LOOP = lookup.findStatic(IntrinsicInt8.class, "addI32Loop", binType);
            SUB_I32_LOOP = lookup.findStatic(IntrinsicInt8.class, "subI32Loop", binType);
            MUL_I32_LOOP = lookup.findStatic(IntrinsicInt8.class, "mulI32Loop", binType);
            SUM_I64 = lookup.findStatic(IntrinsicLong4.class, "sumI64", sumI64Type);
            ADD_I64_LOOP = lookup.findStatic(IntrinsicLong4.class, "addI64Loop", binType);
            SUB_I64_LOOP = lookup.findStatic(IntrinsicLong4.class, "subI64Loop", binType);
            MUL_I64_LOOP = lookup.findStatic(IntrinsicLong4.class, "mulI64Loop", binType);
            AND_I64_LOOP = lookup.findStatic(IntrinsicLong4.class, "andI64Loop", binType);
            OR_I64_LOOP = lookup.findStatic(IntrinsicLong4.class, "orI64Loop", binType);
            XOR_I64_LOOP = lookup.findStatic(IntrinsicLong4.class, "xorI64Loop", binType);
            DOT_I16_I16 = lookup.findStatic(IntrinsicInt16.class, "dotI16I16", dotI8Type);
            DOT_U16_U16 = lookup.findStatic(IntrinsicInt16.class, "dotU16U16", dotI8Type);
            DOT_U16_I16 = lookup.findStatic(IntrinsicInt16.class, "dotU16I16", dotI8Type);
            DOT_I16_I16_BIAS = lookup.findStatic(IntrinsicInt16.class, "dotI16I16WithBias", dotI8BiasType);
            DOT_U16_I16_BIAS = lookup.findStatic(IntrinsicInt16.class, "dotU16I16WithBias", dotI8BiasType);
            SUM_I16 = lookup.findStatic(IntrinsicInt16.class, "sumI16", sumI32Type);
            SUM_U16 = lookup.findStatic(IntrinsicInt16.class, "sumU16", sumI32Type);
            ADD_I16_LOOP = lookup.findStatic(IntrinsicInt16.class, "addI16Loop", binType);
            SUB_I16_LOOP = lookup.findStatic(IntrinsicInt16.class, "subI16Loop", binType);
            MUL_I16_LOOP = lookup.findStatic(IntrinsicInt16.class, "mulI16Loop", binType);
            AND_I16_LOOP = lookup.findStatic(IntrinsicInt16.class, "andI16Loop", binType);
            OR_I16_LOOP = lookup.findStatic(IntrinsicInt16.class, "orI16Loop", binType);
            XOR_I16_LOOP = lookup.findStatic(IntrinsicInt16.class, "xorI16Loop", binType);
            PREFIX_SUM_I32 = lookup.findStatic(IntrinsicInt8.class, "prefixSumI32", prefixSumType);
            PREFIX_SUM_I64 = lookup.findStatic(IntrinsicLong4.class, "prefixSumI64", prefixSumType);
            PREFIX_SUM_F32 = lookup.findStatic(IntrinsicFloat8.class, "prefixSumF32", prefixSumType);
            PREFIX_SUM_F64 = lookup.findStatic(IntrinsicDouble4.class, "prefixSumF64", prefixSumType);
            EMA_F32 = lookup.findStatic(IntrinsicFloat8.class, "emaF32", emaF32Type);
            EMA_F64 = lookup.findStatic(IntrinsicDouble4.class, "emaF64", emaF64Type);
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    public record Report(boolean vectorized, String pattern, int lanes, String reason, boolean needsAliasCheck, int breakEvenN, double arithmeticIntensity) {
        public Report(boolean vectorized, String pattern, int lanes, String reason) {
            this(vectorized, pattern, lanes, reason, false, 0, 0.0);
        }

        public Report(boolean vectorized, String pattern, int lanes, String reason, boolean needsAliasCheck) {
            this(vectorized, pattern, lanes, reason, needsAliasCheck, 0, 0.0);
        }

        public static Report skipped(String reason) {
            return new Report(false, "none", 1, reason, false, 0, 0.0);
        }

        public static Report matched(String pattern) {
            return new Report(true, pattern, LANES, "lowered to IntrinsicFloat8." + pattern + " (VectorSupport 8-lane)", false, 0, 0.0);
        }

        public static Report matched(String pattern, boolean needsAliasCheck) {
            String suffix = needsAliasCheck ? " (runtime alias guard)" : "";
            return new Report(true, pattern, LANES,
                    "lowered to IntrinsicFloat8." + pattern + " (VectorSupport 8-lane)" + suffix,
                    needsAliasCheck, 0, 0.0);
        }

        public static Report matchedInt(String pattern, boolean needsAliasCheck) {
            String suffix = needsAliasCheck ? " (runtime alias guard)" : "";
            return new Report(true, pattern, LANES,
                    "lowered to IntrinsicInt8." + pattern + " (VectorSupport 8-lane)" + suffix,
                    needsAliasCheck, 0, 0.0);
        }

        public static Report matchedDouble(String pattern, boolean needsAliasCheck) {
            String suffix = needsAliasCheck ? " (runtime alias guard)" : "";
            return new Report(true, pattern, DOUBLE_LANES,
                    "lowered to IntrinsicDouble4." + pattern + " (VectorSupport 4-lane)" + suffix,
                    needsAliasCheck, 0, 0.0);
        }

        public static Report matchedLong(String pattern, boolean needsAliasCheck) {
            String suffix = needsAliasCheck ? " (runtime alias guard)" : "";
            return new Report(true, pattern, LONG_LANES,
                    "lowered to IntrinsicLong4." + pattern + " (VectorSupport 4-lane)" + suffix,
                    needsAliasCheck, 0, 0.0);
        }

        public static Report matchedShort(String pattern, boolean needsAliasCheck) {
            String suffix = needsAliasCheck ? " (runtime alias guard)" : "";
            return new Report(true, pattern, SHORT_LANES,
                    "lowered to IntrinsicInt16." + pattern + " (VectorSupport 16-lane)" + suffix,
                    needsAliasCheck, 0, 0.0);
        }


        public String hint() {
            if (vectorized) {
                return "";
            }
            String r = reason == null ? "" : reason;
            String lower = r.toLowerCase();
            if (lower.contains("reassoc")) {
                return "Use -fassociative-math -fno-signed-zeros (or -ffast-math) so floating-point reductions can be vectorized";
            }
            if (lower.contains("nnan") || lower.contains("ordered min/max")) {
                return "Use -ffast-math or add nnan (for example -ffinite-math-only) so min/max can be vectorized";
            }
            if (lower.contains("volatile") || lower.contains("atomic")) {
                return "Use plain (non-volatile, non-atomic) loads and stores for vectorizable kernels";
            }
            if (lower.contains("stride") || lower.contains("no single guarded self-loop cfg") || lower.contains("unsupported loop")) {
                return "Use a single counted for (int i = 0; i < n; i++) loop with contiguous element accesses";
            }
            if (lower.contains("vectorsupport unavailable")) {
                return "Run on a HotSpot JDK with VectorSupport available, or keep the scalar fallback";
            }
            return "Check that the kernel matches a supported HyperLane pattern and uses plain contiguous memory accesses";
        }

        public String formatExplanation(String functionName) {
            String name = (functionName == null || functionName.isBlank()) ? "<unknown>" : functionName;
            StringBuilder sb = new StringBuilder();
            sb.append("HyperLane ").append(vectorized ? "VECTORIZED" : "SCALAR").append(": ").append(name).append('\n');
            sb.append("  pattern: ").append(pattern).append('\n');
            sb.append("  lanes: ").append(lanes).append('\n');
            sb.append("  aliasCheck: ").append(needsAliasCheck).append('\n');
            sb.append("  reason: ").append(reason).append('\n');
            if (!vectorized) {
                String h = hint();
                if (!h.isEmpty()) {
                    sb.append("  fix: ").append(h).append('\n');
                }
            }
            return sb.toString();
        }
    }

    public record Result(Optional<MethodHandle> handle, Report report) {}

    private record Cfg(
            IrBlock entry,
            IrBlock loop,
            Map<String, IrBlock> byLabel,
            Set<String> reachable,
            List<IrBlock> preGuardBlocks,
            IrBlock guard,
            boolean loopWhenTrue,
            String loopSide,
            String skipSide
    ) {}

    private record GuardedLoop(String indVar, String exitLabel, int constTripCount) {
        GuardedLoop(String indVar, String exitLabel) {
            this(indVar, exitLabel, -1);
        }
    }

    private record ExitResolution(IrBlock retBlock, String lastPred, Set<String> trampolineLabels) {}

    private HyperLane() {
    }

    public static MethodHandle vectorHandleForPattern(String pattern) {
        return switch (pattern) {
            case "sum" -> IntrinsicFloat8.hasVectorizedSum() ? SUM_LOOP : null;
            case "dotF32" -> IntrinsicFloat8.hasVectorizedDot() ? DOT_F32_LOOP : null;
            case "axpyF32Loop" -> IntrinsicFloat8.hasVectorizedAxpy() ? AXPY_F32_LOOP : null;
            case "scaleF32Loop" -> IntrinsicFloat8.hasVectorizedScale() ? SCALE_F32_LOOP : null;
            case "minF32" -> IntrinsicFloat8.hasVectorizedMinF32() ? MIN_F32_LOOP : null;
            case "maxF32" -> IntrinsicFloat8.hasVectorizedMaxF32() ? MAX_F32_LOOP : null;
            case "addLoop" -> IntrinsicFloat8.hasVectorizedAdd() ? ADD_LOOP : null;
            case "subLoop" -> IntrinsicFloat8.hasVectorizedSub() ? SUB_LOOP : null;
            case "mulLoop" -> IntrinsicFloat8.hasVectorizedMul() ? MUL_LOOP : null;
            case "minLoop" -> IntrinsicFloat8.hasVectorizedMin() ? MIN_LOOP : null;
            case "maxLoop" -> IntrinsicFloat8.hasVectorizedMax() ? MAX_LOOP : null;
            case "fmaLoop" -> IntrinsicFloat8.hasVectorizedFma() ? FMA_LOOP : null;
            case "sumF64" -> IntrinsicDouble4.hasVectorizedSum() ? SUM_F64_LOOP : null;
            case "dotF64" -> IntrinsicDouble4.hasVectorizedDot() ? DOT_F64_LOOP : null;
            case "axpyF64Loop" -> IntrinsicDouble4.hasVectorizedAxpy() ? AXPY_F64_LOOP : null;
            case "scaleF64Loop" -> IntrinsicDouble4.hasVectorizedScale() ? SCALE_F64_LOOP : null;
            case "addF64Loop" -> IntrinsicDouble4.hasVectorizedAdd() ? ADD_F64_LOOP : null;
            case "subF64Loop" -> IntrinsicDouble4.hasVectorizedSub() ? SUB_F64_LOOP : null;
            case "mulF64Loop" -> IntrinsicDouble4.hasVectorizedMul() ? MUL_F64_LOOP : null;
            case "divF64Loop" -> IntrinsicDouble4.hasVectorizedDiv() ? DIV_F64_LOOP : null;
            case "minF64Loop" -> IntrinsicDouble4.hasVectorizedMin() ? MIN_F64_LOOP : null;
            case "maxF64Loop" -> IntrinsicDouble4.hasVectorizedMax() ? MAX_F64_LOOP : null;
            case "fmaF64Loop" -> IntrinsicDouble4.hasVectorizedFma() ? FMA_F64_LOOP : null;
            case "dotI8I8" -> IntrinsicInt8.hasVectorizedDotI8() ? DOT_I8_I8 : null;
            case "dotU8U8" -> IntrinsicInt8.hasVectorizedDotU8() ? DOT_U8_U8 : null;
            case "dotU8I8" -> IntrinsicInt8.hasVectorizedDotU8I8() ? DOT_U8_I8 : null;
            case "dotI8I8WithBias" -> IntrinsicInt8.hasVectorizedDotI8() ? DOT_I8_I8_BIAS : null;
            case "dotU8I8WithBias" -> IntrinsicInt8.hasVectorizedDotU8I8() ? DOT_U8_I8_BIAS : null;
            case "dotI8I8Strided" -> IntrinsicInt8.hasVectorizedDotStrided() ? DOT_I8_I8_STRIDED : null;
            case "dotU8I8Strided" -> IntrinsicInt8.hasVectorizedDotStrided() ? DOT_U8_I8_STRIDED : null;
            case "sumI8" -> IntrinsicInt8.hasVectorizedSumI8() ? SUM_I8 : null;
            case "sumU8" -> IntrinsicInt8.hasVectorizedSumU8() ? SUM_U8 : null;
            case "sumI32" -> IntrinsicInt8.hasVectorizedSumI32() ? SUM_I32 : null;
            case "minI32" -> IntrinsicInt8.hasVectorizedMinI32() ? MIN_I32 : null;
            case "maxI32" -> IntrinsicInt8.hasVectorizedMaxI32() ? MAX_I32 : null;
            case "addI32Loop" -> IntrinsicInt8.hasVectorizedAddI32() ? ADD_I32_LOOP : null;
            case "subI32Loop" -> IntrinsicInt8.hasVectorizedSubI32() ? SUB_I32_LOOP : null;
            case "mulI32Loop" -> IntrinsicInt8.hasVectorizedMulI32() ? MUL_I32_LOOP : null;
            case "sumI64" -> IntrinsicLong4.hasVectorizedSumI64() ? SUM_I64 : null;
            case "addI64Loop" -> IntrinsicLong4.hasVectorizedAddI64() ? ADD_I64_LOOP : null;
            case "subI64Loop" -> IntrinsicLong4.hasVectorizedSubI64() ? SUB_I64_LOOP : null;
            case "mulI64Loop" -> IntrinsicLong4.hasVectorizedMulI64() ? MUL_I64_LOOP : null;
            case "andI64Loop" -> IntrinsicLong4.hasVectorizedAndI64() ? AND_I64_LOOP : null;
            case "orI64Loop" -> IntrinsicLong4.hasVectorizedOrI64() ? OR_I64_LOOP : null;
            case "xorI64Loop" -> IntrinsicLong4.hasVectorizedXorI64() ? XOR_I64_LOOP : null;
            case "prefixSumI32" -> IntrinsicInt8.isVectorSupportAvailable() ? PREFIX_SUM_I32 : null;
            case "prefixSumI64" -> IntrinsicLong4.isVectorSupportAvailable() ? PREFIX_SUM_I64 : null;
            case "prefixSumF32" -> IntrinsicFloat8.isVectorSupportAvailable() ? PREFIX_SUM_F32 : null;
            case "prefixSumF64" -> IntrinsicDouble4.isVectorSupportAvailable() ? PREFIX_SUM_F64 : null;
            case "emaF32" -> IntrinsicFloat8.isVectorSupportAvailable() ? EMA_F32 : null;
            case "emaF64" -> IntrinsicDouble4.isVectorSupportAvailable() ? EMA_F64 : null;
            case "dotI16I16" -> IntrinsicInt16.hasVectorizedDotI16() ? DOT_I16_I16 : null;
            case "dotU16U16" -> IntrinsicInt16.hasVectorizedDotU16() ? DOT_U16_U16 : null;
            case "dotU16I16" -> IntrinsicInt16.hasVectorizedDotU16I16() ? DOT_U16_I16 : null;
            case "dotI16I16WithBias" -> IntrinsicInt16.hasVectorizedDotI16() ? DOT_I16_I16_BIAS : null;
            case "dotU16I16WithBias" -> IntrinsicInt16.hasVectorizedDotU16I16() ? DOT_U16_I16_BIAS : null;
            case "sumI16" -> IntrinsicInt16.hasVectorizedSumI16() ? SUM_I16 : null;
            case "sumU16" -> IntrinsicInt16.hasVectorizedSumU16() ? SUM_U16 : null;
            case "addI16Loop" -> IntrinsicInt16.hasVectorizedAddI16() ? ADD_I16_LOOP : null;
            case "subI16Loop" -> IntrinsicInt16.hasVectorizedSubI16() ? SUB_I16_LOOP : null;
            case "mulI16Loop" -> IntrinsicInt16.hasVectorizedMulI16() ? MUL_I16_LOOP : null;
            case "andI16Loop" -> IntrinsicInt16.hasVectorizedAndI16() ? AND_I16_LOOP : null;
            case "orI16Loop" -> IntrinsicInt16.hasVectorizedOrI16() ? OR_I16_LOOP : null;
            case "xorI16Loop" -> IntrinsicInt16.hasVectorizedXorI16() ? XOR_I16_LOOP : null;
            default -> null;
        };
    }

    static MethodHandle wrapCachedHandle(String pattern, MethodHandle vectorHandle, boolean needsAliasCheck, String kernelKey) {
        if (vectorHandle == null || !isAdaptiveOverheadKernel(pattern)) {
            return vectorHandle;
        }
        MethodHandle scalarHandle = scalarHandleForPattern(pattern);
        if (scalarHandle == null) {
            return vectorHandle;
        }
        int lanes = isDoublePattern(pattern) ? DOUBLE_LANES
                : isLongPattern(pattern) ? LONG_LANES
                : isShortPattern(pattern) ? SHORT_LANES
                : LANES;
        ProfitabilityModel.VectorProfitEstimate estimate = estimateForPattern(pattern, lanes, -1, needsAliasCheck);
        int lenParamIndex = ("emaF32".equals(pattern) || "emaF64".equals(pattern))
                ? 2
                : vectorHandle.type().parameterCount() - 1;
        try {
            return AdaptiveDispatch.createAdaptiveHandle(
                    kernelKey + ":" + pattern,
                    vectorHandle.type(),
                    scalarHandle,
                    vectorHandle,
                    lenParamIndex,
                    estimate.breakEvenN());
        } catch (Throwable ignored) {
            return vectorHandle;
        }
    }

    private static boolean isAdaptiveOverheadKernel(String pattern) {
        if ("dotI8I8".equals(pattern)) return true;
        if ("dotU8U8".equals(pattern)) return true;
        if ("dotU8I8".equals(pattern)) return true;
        if ("dotI16I16".equals(pattern)) return true;
        if ("dotU16U16".equals(pattern)) return true;
        if ("dotU16I16".equals(pattern)) return true;
        if ("dotF32".equals(pattern)) return true;
        if ("dotF64".equals(pattern)) return true;
        if ("minF32".equals(pattern)) return true;
        if ("maxF32".equals(pattern)) return true;
        if ("minI32".equals(pattern)) return true;
        if ("maxI32".equals(pattern)) return true;
        if ("sum".equals(pattern)) return true;
        if ("sumF64".equals(pattern)) return true;
        if ("sumI32".equals(pattern)) return true;
        if ("sumI64".equals(pattern)) return true;
        if ("sumI16".equals(pattern)) return true;
        if ("sumU16".equals(pattern)) return true;
        if ("prefixSumI32".equals(pattern)) return true;
        if ("prefixSumI64".equals(pattern)) return true;
        if ("prefixSumF32".equals(pattern)) return true;
        if ("prefixSumF64".equals(pattern)) return true;
        if ("emaF32".equals(pattern)) return true;
        if ("emaF64".equals(pattern)) return true;
        return false;
    }

    private static ProfitabilityModel.VectorProfitEstimate estimateForPattern(String pattern, int lanes, int constTripCount, boolean hasAliasGuard) {
        ElementClass elem = ElementClass.F32;
        OpClass op = OpClass.STREAMING_ALU;
        int opsPerElem = 1;
        int bytesMovedPerElem = 12;
        int liveInputVecs = 2;
        int liveConstVecs = 0;
        boolean hasHorizontalReduction = false;

        if (pattern.contains("F64")) {
            elem = ElementClass.F64;
            bytesMovedPerElem = 24;
        } else if (pattern.contains("I64")) {
            elem = ElementClass.I64;
            bytesMovedPerElem = 24;
        } else if (pattern.contains("I16") || pattern.contains("U16")) {
            if (pattern.startsWith("dotU16")) {
                elem = ElementClass.U16;
            } else {
                elem = ElementClass.I16;
            }
            bytesMovedPerElem = 4;
        } else if (pattern.contains("I8") || pattern.contains("U8")) {
            if (pattern.startsWith("dotU8")) {
                elem = ElementClass.U8;
            } else {
                elem = ElementClass.I8;
            }
            bytesMovedPerElem = 2;
        } else if (pattern.contains("I32")) {
            elem = ElementClass.I32;
            bytesMovedPerElem = 12;
        }

        if (pattern.startsWith("dot")) {
            op = OpClass.REDUCTION_ADD_DOT;
            opsPerElem = 2;
            hasHorizontalReduction = true;
            if (pattern.contains("F64")) {
                bytesMovedPerElem = 16;
            } else if (pattern.contains("F32")) {
                bytesMovedPerElem = 8;
            } else if (pattern.contains("I16") || pattern.contains("U16")) {
                bytesMovedPerElem = 4;
            } else {
                bytesMovedPerElem = 2;
            }
            liveInputVecs = 2;
        } else if (pattern.startsWith("sum")) {
            op = OpClass.REDUCTION_ADD_DOT;
            opsPerElem = 1;
            hasHorizontalReduction = true;
            if (pattern.contains("F64") || pattern.contains("I64")) {
                bytesMovedPerElem = 8;
            } else if (pattern.contains("I16") || pattern.contains("U16")) {
                bytesMovedPerElem = 2;
            } else if (pattern.contains("I8") || pattern.contains("U8")) {
                bytesMovedPerElem = 1;
            } else {
                bytesMovedPerElem = 4;
            }
            liveInputVecs = 1;
        } else if ((pattern.startsWith("min") || pattern.startsWith("max")) && !pattern.endsWith("Loop")) {
            op = OpClass.REDUCTION_MIN_MAX;
            opsPerElem = 1;
            hasHorizontalReduction = true;
            if (pattern.contains("F64")) {
                bytesMovedPerElem = 8;
            } else if (pattern.contains("I32")) {
                bytesMovedPerElem = 4;
            } else {
                bytesMovedPerElem = 4;
            }
            liveInputVecs = 1;
        } else if (pattern.startsWith("fma") || pattern.startsWith("axpy")) {
            op = OpClass.FMA_TERNARY;
            opsPerElem = 2;
            if (pattern.contains("F64")) {
                bytesMovedPerElem = 32;
            } else {
                bytesMovedPerElem = 16;
            }
            liveInputVecs = 3;
        } else if (pattern.startsWith("scale")) {
            op = OpClass.STREAMING_ALU;
            opsPerElem = 1;
            if (pattern.contains("F64")) {
                bytesMovedPerElem = 16;
            } else {
                bytesMovedPerElem = 8;
            }
            liveInputVecs = 1;
            liveConstVecs = 1;
        } else if (pattern.startsWith("prefixSum") || pattern.startsWith("ema")) {
            op = OpClass.PREFIX_SCAN;
            opsPerElem = 2;
            hasHorizontalReduction = false;
            liveInputVecs = 1;
            liveConstVecs = 0;
            if (pattern.contains("F64") || pattern.contains("I64")) {
                bytesMovedPerElem = 16;
            } else {
                bytesMovedPerElem = 8;
            }
        } else {
            op = OpClass.STREAMING_ALU;
            opsPerElem = 1;
            liveInputVecs = 2;
            if (pattern.contains("F64") || pattern.contains("I64")) {
                bytesMovedPerElem = 24;
            } else if (pattern.contains("I16") || pattern.contains("U16")) {
                bytesMovedPerElem = 6;
            } else if (pattern.contains("I8") || pattern.contains("U8")) {
                bytesMovedPerElem = 3;
            } else {
                bytesMovedPerElem = 12;
            }
        }

        VectorKernelSpec spec = new VectorKernelSpec(
                elem,
                op,
                lanes,
                4,
                opsPerElem,
                bytesMovedPerElem,
                liveInputVecs,
                liveConstVecs,
                hasAliasGuard,
                hasHorizontalReduction,
                constTripCount);
        return ProfitabilityModel.evaluateVectorKernel(spec);
    }

    private static Result applyProfitability(
            String pattern,
            MethodHandle vectorHandle,
            boolean needsAliasCheck,
            int lanes,
            int constTripCount,
            String kernelKey) {
        ProfitabilityModel.VectorProfitEstimate estimate = estimateForPattern(pattern, lanes, constTripCount, needsAliasCheck);
        if (constTripCount >= 0 && constTripCount < estimate.breakEvenN()) {
            return new Result(Optional.empty(), Report.skipped("below analytical break-even N_min=" + estimate.breakEvenN()));
        }

        MethodHandle chosen = vectorHandle;
        boolean dynamic = constTripCount < 0;
        if (dynamic && isAdaptiveOverheadKernel(pattern)) {
            MethodHandle scalarHandle = scalarHandleForPattern(pattern);
            if (scalarHandle != null) {
                int lenParamIndex = ("emaF32".equals(pattern) || "emaF64".equals(pattern))
                        ? 2
                        : vectorHandle.type().parameterCount() - 1;
                try {
                    chosen = AdaptiveDispatch.createAdaptiveHandle(
                            kernelKey + ":" + pattern,
                            vectorHandle.type(),
                            scalarHandle,
                            vectorHandle,
                            lenParamIndex,
                            estimate.breakEvenN());
                } catch (Throwable ignored) {
                    chosen = vectorHandle;
                }
            }
        }

        Report report = buildReport(pattern, needsAliasCheck, estimate.breakEvenN(), estimate.arithmeticIntensity());
        return new Result(Optional.of(chosen), report);
    }

    private static MethodHandle scalarHandleForPattern(String pattern) {
        try {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            if ("dotI8I8".equals(pattern)) return lookup.findStatic(IntrinsicInt8.class, "scalarDotI8I8", MethodType.methodType(int.class, long.class, long.class, int.class));
            if ("dotU8U8".equals(pattern)) return lookup.findStatic(IntrinsicInt8.class, "scalarDotU8U8", MethodType.methodType(int.class, long.class, long.class, int.class));
            if ("dotU8I8".equals(pattern)) return lookup.findStatic(IntrinsicInt8.class, "scalarDotU8I8", MethodType.methodType(int.class, long.class, long.class, int.class));
            if ("dotI16I16".equals(pattern)) return lookup.findStatic(IntrinsicInt16.class, "scalarDotI16I16", MethodType.methodType(int.class, long.class, long.class, int.class));
            if ("dotU16U16".equals(pattern)) return lookup.findStatic(IntrinsicInt16.class, "scalarDotU16U16", MethodType.methodType(int.class, long.class, long.class, int.class));
            if ("dotU16I16".equals(pattern)) return lookup.findStatic(IntrinsicInt16.class, "scalarDotU16I16", MethodType.methodType(int.class, long.class, long.class, int.class));
            if ("dotF32".equals(pattern)) return lookup.findStatic(IntrinsicFloat8.class, "scalarDotF32", MethodType.methodType(float.class, long.class, long.class, int.class));
            if ("dotF64".equals(pattern)) return lookup.findStatic(IntrinsicDouble4.class, "scalarDot", MethodType.methodType(double.class, long.class, long.class, int.class));
            if ("minF32".equals(pattern)) return lookup.findStatic(IntrinsicFloat8.class, "scalarMinF32", MethodType.methodType(float.class, long.class, int.class));
            if ("maxF32".equals(pattern)) return lookup.findStatic(IntrinsicFloat8.class, "scalarMaxF32", MethodType.methodType(float.class, long.class, int.class));
            if ("minI32".equals(pattern)) return lookup.findStatic(IntrinsicInt8.class, "scalarMinI32", MethodType.methodType(int.class, long.class, int.class));
            if ("maxI32".equals(pattern)) return lookup.findStatic(IntrinsicInt8.class, "scalarMaxI32", MethodType.methodType(int.class, long.class, int.class));
            if ("sum".equals(pattern)) return lookup.findStatic(IntrinsicFloat8.class, "scalarSum", MethodType.methodType(float.class, long.class, int.class));
            if ("sumF64".equals(pattern)) return lookup.findStatic(IntrinsicDouble4.class, "scalarSum", MethodType.methodType(double.class, long.class, int.class));
            if ("sumI32".equals(pattern)) return lookup.findStatic(IntrinsicInt8.class, "scalarSumI32", MethodType.methodType(int.class, long.class, int.class));
            if ("sumI64".equals(pattern)) return lookup.findStatic(IntrinsicLong4.class, "scalarSumI64", MethodType.methodType(long.class, long.class, int.class));
            if ("sumI16".equals(pattern)) return lookup.findStatic(IntrinsicInt16.class, "scalarSumI16", MethodType.methodType(int.class, long.class, int.class));
            if ("sumU16".equals(pattern)) return lookup.findStatic(IntrinsicInt16.class, "scalarSumU16", MethodType.methodType(int.class, long.class, int.class));
            if ("prefixSumI32".equals(pattern)) return lookup.findStatic(IntrinsicInt8.class, "scalarPrefixSumI32", MethodType.methodType(void.class, long.class, long.class, int.class));
            if ("prefixSumI64".equals(pattern)) return lookup.findStatic(IntrinsicLong4.class, "scalarPrefixSumI64", MethodType.methodType(void.class, long.class, long.class, int.class));
            if ("prefixSumF32".equals(pattern)) return lookup.findStatic(IntrinsicFloat8.class, "scalarPrefixSumF32", MethodType.methodType(void.class, long.class, long.class, int.class));
            if ("prefixSumF64".equals(pattern)) return lookup.findStatic(IntrinsicDouble4.class, "scalarPrefixSumF64", MethodType.methodType(void.class, long.class, long.class, int.class));
            if ("emaF32".equals(pattern)) return lookup.findStatic(IntrinsicFloat8.class, "scalarEmaF32", MethodType.methodType(void.class, long.class, long.class, int.class, float.class, float.class));
            if ("emaF64".equals(pattern)) return lookup.findStatic(IntrinsicDouble4.class, "scalarEmaF64", MethodType.methodType(void.class, long.class, long.class, int.class, double.class, double.class));
        } catch (Throwable ignored) {
            return null;
        }
        return null;
    }

    private static Report buildReport(String pattern, boolean needsAliasCheck, int breakEvenN, double arithmeticIntensity) {
        String suffix = needsAliasCheck ? " (runtime alias guard)" : "";
        if (isDoublePattern(pattern)) {
            return new Report(true, pattern, DOUBLE_LANES,
                    "lowered to IntrinsicDouble4." + pattern + " (VectorSupport 4-lane)" + suffix,
                    needsAliasCheck, breakEvenN, arithmeticIntensity);
        }
        if (isLongPattern(pattern)) {
            return new Report(true, pattern, LONG_LANES,
                    "lowered to IntrinsicLong4." + pattern + " (VectorSupport 4-lane)" + suffix,
                    needsAliasCheck, breakEvenN, arithmeticIntensity);
        }
        if (isShortPattern(pattern)) {
            return new Report(true, pattern, SHORT_LANES,
                    "lowered to IntrinsicInt16." + pattern + " (VectorSupport 16-lane)" + suffix,
                    needsAliasCheck, breakEvenN, arithmeticIntensity);
        }
        if (isIntPattern(pattern)) {
            return new Report(true, pattern, LANES,
                    "lowered to IntrinsicInt8." + pattern + " (VectorSupport 8-lane)" + suffix,
                    needsAliasCheck, breakEvenN, arithmeticIntensity);
        }
        return new Report(true, pattern, LANES,
                "lowered to IntrinsicFloat8." + pattern + " (VectorSupport 8-lane)" + suffix,
                needsAliasCheck, breakEvenN, arithmeticIntensity);
    }

    private static boolean isDoublePattern(String pattern) {
        return pattern.contains("F64");
    }

    private static boolean isLongPattern(String pattern) {
        return pattern.contains("I64") && !pattern.contains("I16");
    }

    private static boolean isShortPattern(String pattern) {
        return pattern.contains("I16") || pattern.contains("U16");
    }

    private static boolean isIntPattern(String pattern) {
        return pattern.contains("I32") || pattern.contains("I8") || pattern.contains("U8");
    }

    public static Result tryVectorize(IrFunction fn) {
        boolean floatAvail = IntrinsicFloat8.isVectorSupportAvailable();
        boolean doubleAvail = IntrinsicDouble4.isVectorSupportAvailable();
        boolean intAvail = IntrinsicInt8.isVectorSupportAvailable();
        boolean longAvail = IntrinsicLong4.isVectorSupportAvailable();
        boolean shortAvail = IntrinsicInt16.isVectorSupportAvailable();
        if (!floatAvail && !doubleAvail && !intAvail && !longAvail && !shortAvail) {
            return new Result(Optional.empty(), Report.skipped("VectorSupport unavailable"));
        }

        boolean hasHeapArrays = false;
        for (IrParam p : fn.params()) {
            if (p.isHeapArray()) {
                hasHeapArrays = true;
                break;
            }
        }

        Cfg cfg = analyzeCfg(fn);
        if (cfg == null) {
            IrFunction ifConverted = tryIfConvertDiamondLoop(fn);
            if (ifConverted != fn) {
                Cfg diamondCfg = analyzeCfg(ifConverted);
                if (diamondCfg != null) {
                    Result getv = tryMatchExpressionTree(ifConverted, diamondCfg);
                    if (getv != null) return getv;
                    Result getvRed = tryMatchExpressionTreeReduction(ifConverted, diamondCfg);
                    if (getvRed != null) return getvRed;
                }
            }
            Result nest = LoopNestVectorizer.tryVectorize(fn);
            if (nest != null) return nest;
            Result slp = SlpVectorizer.tryVectorize(fn);
            if (slp != null) return slp;
            return new Result(Optional.empty(), Report.skipped("no single guarded self-loop CFG"));
        }

        if (hasHeapArrays) {
            Result getv = tryMatchExpressionTree(fn, cfg);
            if (getv != null) return getv;
            Result getvRed = tryMatchExpressionTreeReduction(fn, cfg);
            if (getvRed != null) return getvRed;
            Result nest = LoopNestVectorizer.tryVectorize(fn);
            if (nest != null) return nest;
            Result slp = SlpVectorizer.tryVectorize(fn);
            if (slp != null) return slp;
            return new Result(Optional.empty(), Report.skipped("no heap-array VectorSupport codegen match"));
        }

        if (floatAvail) {
            Result prefixSumF32Result = tryMatchPrefixSumF32(fn, cfg);
            if (prefixSumF32Result != null) return prefixSumF32Result;

            Result emaF32Result = tryMatchEmaF32(fn, cfg);
            if (emaF32Result != null) return emaF32Result;

            Result sumResult = tryMatchSum(fn, cfg);
            if (sumResult != null) return sumResult;

            Result dotF32Result = tryMatchDotF32(fn, cfg);
            if (dotF32Result != null) return dotF32Result;

            Result minMaxF32Result = tryMatchMinMaxF32(fn, cfg);
            if (minMaxF32Result != null) return minMaxF32Result;

            Result axpyF32Result = tryMatchAxpyF32(fn, cfg);
            if (axpyF32Result != null) return axpyF32Result;

            Result scaleF32Result = tryMatchScaleF32(fn, cfg);
            if (scaleF32Result != null) return scaleF32Result;

            Result fmaResult = tryMatchFma(fn, cfg);
            if (fmaResult != null) return fmaResult;

            Result binResult = tryMatchBinary(fn, cfg);
            if (binResult != null) return binResult;
        }

        if (doubleAvail) {
            Result prefixSumF64Result = tryMatchPrefixSumF64(fn, cfg);
            if (prefixSumF64Result != null) return prefixSumF64Result;

            Result emaF64Result = tryMatchEmaF64(fn, cfg);
            if (emaF64Result != null) return emaF64Result;

            Result sumF64Result = tryMatchSumF64(fn, cfg);
            if (sumF64Result != null) return sumF64Result;

            Result dotF64Result = tryMatchDotF64(fn, cfg);
            if (dotF64Result != null) return dotF64Result;

            Result axpyF64Result = tryMatchAxpyF64(fn, cfg);
            if (axpyF64Result != null) return axpyF64Result;

            Result scaleF64Result = tryMatchScaleF64(fn, cfg);
            if (scaleF64Result != null) return scaleF64Result;

            Result fmaF64Result = tryMatchFmaF64(fn, cfg);
            if (fmaF64Result != null) return fmaF64Result;

            Result binF64Result = tryMatchBinaryF64(fn, cfg);
            if (binF64Result != null) return binF64Result;
        }

        if (intAvail) {
            Result prefixSumI32Result = tryMatchPrefixSumI32(fn, cfg);
            if (prefixSumI32Result != null) return prefixSumI32Result;

            Result dotInt8Result = tryMatchDotInt8(fn, cfg);
            if (dotInt8Result != null) return dotInt8Result;

            Result dotInt8BiasResult = tryMatchDotInt8WithBias(fn, cfg);
            if (dotInt8BiasResult != null) return dotInt8BiasResult;

            Result dotInt8StridedResult = tryMatchDotInt8Strided(fn, cfg);
            if (dotInt8StridedResult != null) return dotInt8StridedResult;

            Result sumI8Result = tryMatchSumI8(fn, cfg);
            if (sumI8Result != null) return sumI8Result;

            Result sumI32Result = tryMatchSumI32(fn, cfg);
            if (sumI32Result != null) return sumI32Result;

            Result minMaxI32Result = tryMatchMinMaxI32(fn, cfg);
            if (minMaxI32Result != null) return minMaxI32Result;

            Result binI32Result = tryMatchBinaryI32(fn, cfg);
            if (binI32Result != null) return binI32Result;
        }

        if (longAvail) {
            Result prefixSumI64Result = tryMatchPrefixSumI64(fn, cfg);
            if (prefixSumI64Result != null) return prefixSumI64Result;

            Result sumI64Result = tryMatchSumI64(fn, cfg);
            if (sumI64Result != null) return sumI64Result;

            Result binI64Result = tryMatchBinaryI64(fn, cfg);
            if (binI64Result != null) return binI64Result;
        }

        if (shortAvail) {
            Result dotI16Result = tryMatchDotInt16(fn, cfg);
            if (dotI16Result != null) return dotI16Result;

            Result dotI16BiasResult = tryMatchDotInt16WithBias(fn, cfg);
            if (dotI16BiasResult != null) return dotI16BiasResult;

            Result sumI16Result = tryMatchSumI16(fn, cfg);
            if (sumI16Result != null) return sumI16Result;

            Result binI16Result = tryMatchBinaryI16(fn, cfg);
            if (binI16Result != null) return binI16Result;
        }

        Result getv = tryMatchExpressionTree(fn, cfg);
        if (getv != null) return getv;

        Result getvRed = tryMatchExpressionTreeReduction(fn, cfg);
        if (getvRed != null) return getvRed;

        return new Result(Optional.empty(), Report.skipped("loop pattern not vectorizable by HyperLane"));
    }

    private static Result tryMatchSumF64(IrFunction fn, Cfg cfg) {
        if (!IntrinsicDouble4.hasVectorizedSum()) return null;
        if (fn.returnType() != IrType.F64 || fn.params().size() != 2) return null;
        IrParam pAddr = fn.params().get(0);
        IrParam pCount = fn.params().get(1);
        if (pAddr.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();


        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.type() == IrType.F64) {
                if (accPhi != null) return null;
                boolean hasNonSelf = false;
                boolean hasSelf = false;
                boolean allZeroInit = true;
                String back = null;
                for (IrIncoming inc : phi.incomings()) {
                    if (inc.predLabel().equals(loop.label())) {
                        hasSelf = true;
                        if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                            back = v.name();
                        } else {
                            return null;
                        }
                    } else {
                        hasNonSelf = true;
                        if (!(inc.value() instanceof FloatConst fc) || !fc.isPositiveZero()) {
                            allZeroInit = false;
                            break;
                        }
                    }
                }
                if (!hasNonSelf || !hasSelf || !allZeroInit || back == null) return null;
                accPhi = phi;
                accBack = back;
            } else if (!phi.dest().equals(indVar)) {
                return null;
            }
        }
        if (accPhi == null || accBack == null) return null;

        Load f64Load = null;
        BinOp fadd = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Store || inst instanceof Call || inst instanceof FNeg
                    || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F64 || !ld.isPlain() || f64Load != null) return null;
                f64Load = ld;
            } else if (inst instanceof BinOp b && b.type().isFloat()) {
                if (!b.op().equals("fadd") || b.type() != IrType.F64
                        || !FastMath.canReassociate(b.flags()) || fadd != null) {
                    return null;
                }
                fadd = b;
            }
        }
        if (f64Load == null || fadd == null) return null;
        if (!fadd.dest().equals(accBack)) return null;
        if (!usesDoubleBaseAndIndex(loop, f64Load.addr(), pAddr.name(), indVar)) return null;

        String phiName = accPhi.dest();
        String loadName = f64Load.dest();
        boolean validFadd = (isVar(fadd.lhs(), phiName) && isVar(fadd.rhs(), loadName))
                || (isVar(fadd.lhs(), loadName) && isVar(fadd.rhs(), phiName));
        if (!validFadd) return null;

        if (!exitReturnsF64Accumulator(cfg, g.exitLabel(), fadd.dest())) return null;
        if (!validateF64SkipPath(cfg, true, g.exitLabel())) return null;

        return applyProfitability("sumF64", SUM_F64_LOOP, false, DOUBLE_LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchDotF64(IrFunction fn, Cfg cfg) {
        if (!IntrinsicDouble4.hasVectorizedDot()) return null;
        if (fn.returnType() != IrType.F64 || fn.params().size() != 3) return null;
        IrParam pA = fn.params().get(0);
        IrParam pB = fn.params().get(1);
        IrParam pCount = fn.params().get(2);
        if (pA.type() != IrType.PTR || pB.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();

        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.type() == IrType.F64) {
                if (accPhi != null) return null;
                boolean hasNonSelf = false;
                boolean hasSelf = false;
                boolean allZeroInit = true;
                String back = null;
                for (IrIncoming inc : phi.incomings()) {
                    if (inc.predLabel().equals(loop.label())) {
                        hasSelf = true;
                        if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                            back = v.name();
                        } else {
                            return null;
                        }
                    } else {
                        hasNonSelf = true;
                        if (!(inc.value() instanceof FloatConst fc) || !fc.isPositiveZero()) {
                            allZeroInit = false;
                            break;
                        }
                    }
                }
                if (!hasNonSelf || !hasSelf || !allZeroInit || back == null) return null;
                accPhi = phi;
                accBack = back;
            } else if (!phi.dest().equals(indVar)) {
                return null;
            }
        }
        if (accPhi == null || accBack == null) return null;

        Map<String, String> f64LoadToBase = new HashMap<>();
        BinOp fmul = null;
        BinOp fadd = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Store || inst instanceof Call || inst instanceof FNeg
                    || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F64 || !ld.isPlain()) return null;
                String base = resolveDoubleBaseAndIndex(loop, ld.addr(), fn.params(), indVar);
                if (base == null || f64LoadToBase.putIfAbsent(ld.dest(), base) != null) return null;
            } else if (inst instanceof BinOp b && b.type().isFloat()) {
                if (b.type() != IrType.F64) return null;
                if (b.op().equals("fmul")) {
                    if (fmul != null) return null;
                    fmul = b;
                } else if (b.op().equals("fadd") && b.dest().equals(accBack)) {
                    if (!FastMath.canReassociate(b.flags()) || fadd != null) return null;
                    fadd = b;
                } else {
                    return null;
                }
            }
        }
        if (f64LoadToBase.size() != 2 || fmul == null || fadd == null) return null;

        boolean validFadd = (isVar(fadd.lhs(), accPhi.dest()) && isVar(fadd.rhs(), fmul.dest()))
                || (isVar(fadd.lhs(), fmul.dest()) && isVar(fadd.rhs(), accPhi.dest()));
        if (!validFadd) return null;

        if (!(fmul.lhs() instanceof Var lv) || !(fmul.rhs() instanceof Var rv)) return null;
        String baseL = f64LoadToBase.get(lv.name());
        String baseR = f64LoadToBase.get(rv.name());
        if (baseL == null || baseR == null) return null;
        boolean matches = (baseL.equals(pA.name()) && baseR.equals(pB.name()))
                || (baseL.equals(pB.name()) && baseR.equals(pA.name()));
        if (!matches) return null;

        if (!exitReturnsF64Accumulator(cfg, g.exitLabel(), fadd.dest())) return null;
        if (!validateF64SkipPath(cfg, true, g.exitLabel())) return null;

        return applyProfitability("dotF64", DOT_F64_LOOP, false, DOUBLE_LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchAxpyF64(IrFunction fn, Cfg cfg) {
        if (!IntrinsicDouble4.hasVectorizedAxpy()) return null;
        if (fn.returnType() != IrType.VOID || fn.params().size() != 5) return null;
        IrParam pAlpha = fn.params().get(0);
        IrParam pX = fn.params().get(1);
        IrParam pY = fn.params().get(2);
        IrParam pDst = fn.params().get(3);
        IrParam pCount = fn.params().get(4);
        if (pAlpha.type() != IrType.F64 || pX.type() != IrType.PTR || pY.type() != IrType.PTR
                || pDst.type() != IrType.PTR || pCount.type() != IrType.I32) {
            return null;
        }
        boolean needsAliasCheck = !pDst.noalias();
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null || loop.phis().size() != 1) return null;
        String indVar = g.indVar();

        int loadCount = 0;
        int lastLoadIdx = -1;
        int storeIdx = -1;
        Store store = null;
        Map<String, String> loadToBase = new HashMap<>();
        BinOp fmul = null;
        BinOp fadd = null;

        List<IrInst> insts = loop.instructions();
        for (int i = 0; i < insts.size(); i++) {
            IrInst inst = insts.get(i);
            if (inst instanceof FNeg || inst instanceof Select || inst instanceof FCmp
                    || inst instanceof Call || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F64 || !ld.isPlain()) return null;
                loadCount++;
                lastLoadIdx = i;
                String base = resolveDoubleBaseAndIndex(loop, ld.addr(), fn.params(), indVar);
                if (base == null || loadToBase.putIfAbsent(ld.dest(), base) != null) return null;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.F64 || !st.isPlain() || store != null) return null;
                store = st;
                storeIdx = i;
            } else if (inst instanceof BinOp b && b.type() == IrType.F64) {
                if (b.op().equals("fmul") && fmul == null) {
                    fmul = b;
                } else if (b.op().equals("fadd") && fadd == null) {
                    fadd = b;
                } else {
                    return null;
                }
            }
        }
        if (loadCount != 2 || store == null || storeIdx <= lastLoadIdx || fmul == null || fadd == null) {
            return null;
        }
        String xLoadName = null;
        if (isVar(fmul.lhs(), pAlpha.name()) && fmul.rhs() instanceof Var rv) {
            xLoadName = rv.name();
        } else if (isVar(fmul.rhs(), pAlpha.name()) && fmul.lhs() instanceof Var lv) {
            xLoadName = lv.name();
        }
        if (xLoadName == null || !pX.name().equals(loadToBase.get(xLoadName))) return null;

        String yLoadName = null;
        if (isVar(fadd.lhs(), fmul.dest()) && fadd.rhs() instanceof Var rv) {
            yLoadName = rv.name();
        } else if (isVar(fadd.rhs(), fmul.dest()) && fadd.lhs() instanceof Var lv) {
            yLoadName = lv.name();
        }
        if (yLoadName == null || !pY.name().equals(loadToBase.get(yLoadName))) return null;

        if (!usesDoubleBaseAndIndex(loop, store.addr(), pDst.name(), indVar)) return null;
        if (!isVar(store.value(), fadd.dest())) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateF64SkipPath(cfg, false, g.exitLabel())) return null;

        return applyProfitability("axpyF64Loop", AXPY_F64_LOOP, needsAliasCheck, DOUBLE_LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchScaleF64(IrFunction fn, Cfg cfg) {
        if (!IntrinsicDouble4.hasVectorizedScale()) return null;
        if (fn.returnType() != IrType.VOID || fn.params().size() != 4) return null;
        IrParam pAlpha = fn.params().get(0);
        IrParam pX = fn.params().get(1);
        IrParam pDst = fn.params().get(2);
        IrParam pCount = fn.params().get(3);
        if (pAlpha.type() != IrType.F64 || pX.type() != IrType.PTR
                || pDst.type() != IrType.PTR || pCount.type() != IrType.I32) {
            return null;
        }
        boolean needsAliasCheck = !pDst.noalias();
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null || loop.phis().size() != 1) return null;
        String indVar = g.indVar();

        Load load = null;
        int lastLoadIdx = -1;
        int storeIdx = -1;
        Store store = null;
        BinOp fmul = null;

        List<IrInst> insts = loop.instructions();
        for (int i = 0; i < insts.size(); i++) {
            IrInst inst = insts.get(i);
            if (inst instanceof FNeg || inst instanceof Select || inst instanceof FCmp
                    || inst instanceof Call || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F64 || !ld.isPlain() || load != null) return null;
                load = ld;
                lastLoadIdx = i;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.F64 || !st.isPlain() || store != null) return null;
                store = st;
                storeIdx = i;
            } else if (inst instanceof BinOp b && b.type() == IrType.F64) {
                if (!b.op().equals("fmul") || fmul != null) return null;
                fmul = b;
            }
        }
        if (load == null || store == null || storeIdx <= lastLoadIdx || fmul == null) return null;
        if (!usesDoubleBaseAndIndex(loop, load.addr(), pX.name(), indVar)) return null;
        boolean validMul = (isVar(fmul.lhs(), pAlpha.name()) && isVar(fmul.rhs(), load.dest()))
                || (isVar(fmul.rhs(), pAlpha.name()) && isVar(fmul.lhs(), load.dest()));
        if (!validMul) return null;
        if (!usesDoubleBaseAndIndex(loop, store.addr(), pDst.name(), indVar)) return null;
        if (!isVar(store.value(), fmul.dest())) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateF64SkipPath(cfg, false, g.exitLabel())) return null;

        return applyProfitability("scaleF64Loop", SCALE_F64_LOOP, needsAliasCheck, DOUBLE_LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchBinaryF64(IrFunction fn, Cfg cfg) {
        if (fn.returnType() != IrType.VOID || fn.params().size() != 4) return null;
        IrParam pA = fn.params().get(0);
        IrParam pB = fn.params().get(1);
        IrParam pOut = fn.params().get(2);
        IrParam pCount = fn.params().get(3);
        if (pA.type() != IrType.PTR || pB.type() != IrType.PTR
                || pOut.type() != IrType.PTR || pCount.type() != IrType.I32) {
            return null;
        }
        boolean needsAliasCheck = !pOut.noalias();
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null || loop.phis().size() != 1) return null;
        String indVar = g.indVar();

        int loadCount = 0;
        int lastLoadIdx = -1;
        int storeIdx = -1;
        Store store = null;
        Map<String, String> loadToBase = new HashMap<>();
        String matchedOp = null;
        String matchedDest = null;
        IrOperand opLhs = null;
        IrOperand opRhs = null;

        List<IrInst> insts = loop.instructions();
        for (int i = 0; i < insts.size(); i++) {
            IrInst inst = insts.get(i);
            if (inst instanceof FNeg || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F64 || !ld.isPlain()) return null;
                loadCount++;
                lastLoadIdx = i;
                String base = resolveDoubleBaseAndIndex(loop, ld.addr(), fn.params(), indVar);
                if (base == null || loadToBase.putIfAbsent(ld.dest(), base) != null) return null;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.F64 || !st.isPlain() || store != null) return null;
                store = st;
                storeIdx = i;
            } else if (inst instanceof BinOp b && b.type().isFloat()) {
                String op = switch (b.op()) {
                    case "fadd" -> "addF64Loop";
                    case "fsub" -> "subF64Loop";
                    case "fmul" -> "mulF64Loop";
                    case "fdiv" -> "divF64Loop";
                    default -> null;
                };
                if (op == null || b.type() != IrType.F64 || matchedOp != null) return null;
                matchedOp = op;
                matchedDest = b.dest();
                opLhs = b.lhs();
                opRhs = b.rhs();
            } else if (inst instanceof Call call) {
                if (call.dest() == null || call.retType() != IrType.F64 || call.args().size() != 2 || matchedOp != null) {
                    return null;
                }
                String callee = call.callee();
                String op = isFpMinIntrinsic(callee, IrType.F64, call.fastMathFlags()) ? "minF64Loop"
                        : isFpMaxIntrinsic(callee, IrType.F64, call.fastMathFlags()) ? "maxF64Loop"
                        : null;
                if (op == null) return null;
                matchedOp = op;
                matchedDest = call.dest();
                opLhs = call.args().get(0);
                opRhs = call.args().get(1);
            }
        }
        if (loadCount != 2 || store == null || storeIdx <= lastLoadIdx || matchedOp == null || matchedDest == null) {
            return null;
        }
        if (!(opLhs instanceof Var lv) || !(opRhs instanceof Var rv)) return null;
        String baseL = loadToBase.get(lv.name());
        String baseR = loadToBase.get(rv.name());
        if (baseL == null || baseR == null) return null;

        boolean exactOrder = baseL.equals(pA.name()) && baseR.equals(pB.name());
        boolean swappedOrder = baseL.equals(pB.name()) && baseR.equals(pA.name());
        boolean commutative = !matchedOp.equals("subF64Loop") && !matchedOp.equals("divF64Loop");
        if (!exactOrder && !(commutative && swappedOrder)) {
            return null;
        }
        if (!usesDoubleBaseAndIndex(loop, store.addr(), pOut.name(), indVar)) return null;
        if (!isVar(store.value(), matchedDest)) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateF64SkipPath(cfg, false, g.exitLabel())) return null;

        MethodHandle mh = vectorHandleForPattern(matchedOp);
        if (mh == null) return null;
        return applyProfitability(matchedOp, mh, needsAliasCheck, DOUBLE_LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchFmaF64(IrFunction fn, Cfg cfg) {
        if (!IntrinsicDouble4.hasVectorizedFma()) return null;
        if (fn.returnType() != IrType.VOID || fn.params().size() != 5) return null;
        IrParam pA = fn.params().get(0);
        IrParam pB = fn.params().get(1);
        IrParam pC = fn.params().get(2);
        IrParam pOut = fn.params().get(3);
        IrParam pCount = fn.params().get(4);
        if (pA.type() != IrType.PTR || pB.type() != IrType.PTR || pC.type() != IrType.PTR
                || pOut.type() != IrType.PTR || pCount.type() != IrType.I32) {
            return null;
        }
        boolean needsAliasCheck = !pOut.noalias();
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null || loop.phis().size() != 1) return null;
        String indVar = g.indVar();

        int loadCount = 0;
        int lastLoadIdx = -1;
        int storeIdx = -1;
        Store store = null;
        Map<String, String> loadToBase = new HashMap<>();
        Call fmaCall = null;

        List<IrInst> insts = loop.instructions();
        for (int i = 0; i < insts.size(); i++) {
            IrInst inst = insts.get(i);
            if (inst instanceof FNeg || inst instanceof Select || inst instanceof FCmp
                    || isTrappingIntDiv(inst)
                    || (inst instanceof BinOp b && b.type().isFloat())) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F64 || !ld.isPlain()) return null;
                loadCount++;
                lastLoadIdx = i;
                String base = resolveDoubleBaseAndIndex(loop, ld.addr(), fn.params(), indVar);
                if (base == null || loadToBase.putIfAbsent(ld.dest(), base) != null) return null;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.F64 || !st.isPlain() || store != null) return null;
                store = st;
                storeIdx = i;
            } else if (inst instanceof Call call) {
                String c = call.callee();
                if (fmaCall == null && call.dest() != null && call.retType() == IrType.F64 && call.args().size() == 3
                        && (c.equals("llvm.fma.f64") || c.equals("llvm.fmuladd.f64"))) {
                    fmaCall = call;
                } else {
                    return null;
                }
            }
        }
        if (loadCount != 3 || store == null || storeIdx <= lastLoadIdx || fmaCall == null) return null;
        if (!(fmaCall.args().get(0) instanceof Var v0)
                || !(fmaCall.args().get(1) instanceof Var v1)
                || !(fmaCall.args().get(2) instanceof Var v2)) {
            return null;
        }
        String b0 = loadToBase.get(v0.name());
        String b1 = loadToBase.get(v1.name());
        String b2 = loadToBase.get(v2.name());
        if (b0 == null || b1 == null || b2 == null) return null;

        boolean mulMatches = (b0.equals(pA.name()) && b1.equals(pB.name()))
                || (b0.equals(pB.name()) && b1.equals(pA.name()));
        if (!mulMatches || !b2.equals(pC.name())) return null;
        if (!usesDoubleBaseAndIndex(loop, store.addr(), pOut.name(), indVar)) return null;
        if (!isVar(store.value(), fmaCall.dest())) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateF64SkipPath(cfg, false, g.exitLabel())) return null;

        return applyProfitability("fmaF64Loop", FMA_F64_LOOP, needsAliasCheck, DOUBLE_LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchDotInt8(IrFunction fn, Cfg cfg) {
        if (fn.returnType() != IrType.I32 || fn.params().size() != 3) return null;
        IrParam pA = fn.params().get(0);
        IrParam pB = fn.params().get(1);
        IrParam pCount = fn.params().get(2);
        if (pA.type() != IrType.PTR || pB.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();

        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.dest().equals(indVar)) continue;
            if (phi.type() != IrType.I32 || accPhi != null) return null;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            boolean allZeroInit = true;
            String back = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                        back = v.name();
                    } else {
                        return null;
                    }
                } else {
                    hasNonSelf = true;
                    if (!isIntConst(inc.value(), 0L)) {
                        allZeroInit = false;
                        break;
                    }
                }
            }
            if (!hasNonSelf || !hasSelf || !allZeroInit || back == null) return null;
            accPhi = phi;
            accBack = back;
        }
        if (accPhi == null || accBack == null) return null;

        Map<String, String> i8LoadToBase = new HashMap<>();
        Map<String, Cast> castByDest = new HashMap<>();
        BinOp mulOp = null;
        BinOp addOp = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Store || inst instanceof Call || inst instanceof FNeg
                    || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.I8 || !ld.isPlain()) return null;
                String base = resolveByteBaseAndIndex(loop, ld.addr(), fn.params(), indVar);
                if (base == null || i8LoadToBase.putIfAbsent(ld.dest(), base) != null) return null;
            } else if (inst instanceof Cast c) {
                if (c.srcType() == IrType.I8 && c.dstType() == IrType.I32
                        && (c.op().equals("sext") || c.op().equals("zext"))) {
                    castByDest.put(c.dest(), c);
                }
            } else if (inst instanceof BinOp b && b.type() == IrType.I32) {
                if (b.op().equals("mul")) {
                    if (mulOp != null) return null;
                    mulOp = b;
                } else if (b.op().equals("add") && b.dest().equals(accBack)) {
                    if (addOp != null) return null;
                    addOp = b;
                }
            }
        }
        if (i8LoadToBase.size() != 2 || mulOp == null || addOp == null) return null;

        boolean validAdd = (isVar(addOp.lhs(), accPhi.dest()) && isVar(addOp.rhs(), mulOp.dest()))
                || (isVar(addOp.lhs(), mulOp.dest()) && isVar(addOp.rhs(), accPhi.dest()));
        if (!validAdd) return null;

        if (!(mulOp.lhs() instanceof Var lv) || !(mulOp.rhs() instanceof Var rv)) return null;
        Cast cl = castByDest.get(lv.name());
        Cast cr = castByDest.get(rv.name());
        if (cl == null || cr == null) return null;
        if (!(cl.value() instanceof Var la) || !(cr.value() instanceof Var rb)) return null;
        String baseL = i8LoadToBase.get(la.name());
        String baseR = i8LoadToBase.get(rb.name());
        if (baseL == null || baseR == null) return null;

        boolean signedL = cl.op().equals("sext");
        boolean signedR = cr.op().equals("sext");

        String pattern = null;
        if (baseL.equals(pA.name()) && baseR.equals(pB.name())) {
            if (signedL && signedR) pattern = "dotI8I8";
            else if (!signedL && !signedR) pattern = "dotU8U8";
            else if (!signedL) pattern = "dotU8I8";
        } else if (baseL.equals(pB.name()) && baseR.equals(pA.name())) {
            if (signedL && signedR) pattern = "dotI8I8";
            else if (!signedL && !signedR) pattern = "dotU8U8";
            else if (signedL) pattern = "dotU8I8";
        }
        if (pattern == null) return null;

        if (!exitReturnsI32Accumulator(cfg, g.exitLabel(), addOp.dest())) return null;
        if (!validateI32SkipPath(cfg, true, g.exitLabel())) return null;

        MethodHandle mh = vectorHandleForPattern(pattern);
        if (mh == null) return null;
        return applyProfitability(pattern, mh, false, LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchDotInt8WithBias(IrFunction fn, Cfg cfg) {
        if (fn.returnType() != IrType.I32 || fn.params().size() != 4) return null;
        IrParam pA = fn.params().get(0);
        IrParam pB = fn.params().get(1);
        IrParam p2 = fn.params().get(2);
        IrParam p3 = fn.params().get(3);
        if (pA.type() != IrType.PTR || pB.type() != IrType.PTR || p2.type() != IrType.I32 || p3.type() != IrType.I32) {
            return null;
        }
        IrParam pCount;
        IrParam pBias;
        boolean swapTrailing;
        if (hasSafeEntryGuard(cfg, p2.name())) {
            pCount = p2;
            pBias = p3;
            swapTrailing = false;
        } else if (hasSafeEntryGuard(cfg, p3.name())) {
            pCount = p3;
            pBias = p2;
            swapTrailing = true;
        } else {
            return null;
        }

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();

        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.dest().equals(indVar)) continue;
            if (phi.type() != IrType.I32 || accPhi != null) return null;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            boolean allBiasInit = true;
            String back = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                        back = v.name();
                    } else {
                        return null;
                    }
                } else {
                    hasNonSelf = true;
                    if (!isVar(inc.value(), pBias.name())) {
                        allBiasInit = false;
                        break;
                    }
                }
            }
            if (!hasNonSelf || !hasSelf || !allBiasInit || back == null) return null;
            accPhi = phi;
            accBack = back;
        }
        if (accPhi == null || accBack == null) return null;

        Map<String, String> i8LoadToBase = new HashMap<>();
        Map<String, Cast> castByDest = new HashMap<>();
        BinOp mulOp = null;
        BinOp addOp = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Store || inst instanceof Call || inst instanceof FNeg
                    || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.I8 || !ld.isPlain()) return null;
                String base = resolveByteBaseAndIndex(loop, ld.addr(), fn.params(), indVar);
                if (base == null || i8LoadToBase.putIfAbsent(ld.dest(), base) != null) return null;
            } else if (inst instanceof Cast c) {
                if (c.srcType() == IrType.I8 && c.dstType() == IrType.I32
                        && (c.op().equals("sext") || c.op().equals("zext"))) {
                    castByDest.put(c.dest(), c);
                }
            } else if (inst instanceof BinOp b && b.type() == IrType.I32) {
                if (b.op().equals("mul")) {
                    if (mulOp != null) return null;
                    mulOp = b;
                } else if (b.op().equals("add") && b.dest().equals(accBack)) {
                    if (addOp != null) return null;
                    addOp = b;
                }
            }
        }
        if (i8LoadToBase.size() != 2 || mulOp == null || addOp == null) return null;

        boolean validAdd = (isVar(addOp.lhs(), accPhi.dest()) && isVar(addOp.rhs(), mulOp.dest()))
                || (isVar(addOp.lhs(), mulOp.dest()) && isVar(addOp.rhs(), accPhi.dest()));
        if (!validAdd) return null;

        if (!(mulOp.lhs() instanceof Var lv) || !(mulOp.rhs() instanceof Var rv)) return null;
        Cast cl = castByDest.get(lv.name());
        Cast cr = castByDest.get(rv.name());
        if (cl == null || cr == null) return null;
        if (!(cl.value() instanceof Var la) || !(cr.value() instanceof Var rb)) return null;
        String baseL = i8LoadToBase.get(la.name());
        String baseR = i8LoadToBase.get(rb.name());
        if (baseL == null || baseR == null) return null;

        boolean signedL = cl.op().equals("sext");
        boolean signedR = cr.op().equals("sext");

        String pattern = null;
        if (baseL.equals(pA.name()) && baseR.equals(pB.name())) {
            if (signedL && signedR) pattern = "dotI8I8WithBias";
            else if (!signedL && signedR) pattern = "dotU8I8WithBias";
        } else if (baseL.equals(pB.name()) && baseR.equals(pA.name())) {
            if (signedL && signedR) pattern = "dotI8I8WithBias";
            else if (signedL && !signedR) pattern = "dotU8I8WithBias";
        }
        if (pattern == null) return null;

        if (!exitReturnsI32ParamOrAcc(cfg, g.exitLabel(), addOp.dest(), pBias.name())) return null;
        if (!validateI32BiasSkipPath(cfg, g.exitLabel(), pBias.name())) return null;

        MethodHandle mh = vectorHandleForPattern(pattern);
        if (mh == null) return null;
        if (swapTrailing) {
            mh = MethodHandles.permuteArguments(mh,
                    MethodType.methodType(int.class, long.class, long.class, int.class, int.class),
                    0, 1, 3, 2);
        }
        return applyProfitability(pattern, mh, false, LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchDotInt8Strided(IrFunction fn, Cfg cfg) {
        if (fn.returnType() != IrType.I32 || fn.params().size() != 3) return null;
        IrParam pA = fn.params().get(0);
        IrParam pB = fn.params().get(1);
        IrParam pCount = fn.params().get(2);
        if (pA.type() != IrType.PTR || pB.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();

        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.dest().equals(indVar)) continue;
            if (phi.type() != IrType.I32 || accPhi != null) return null;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            boolean allZeroInit = true;
            String back = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                        back = v.name();
                    } else {
                        return null;
                    }
                } else {
                    hasNonSelf = true;
                    if (!isIntConst(inc.value(), 0L)) {
                        allZeroInit = false;
                        break;
                    }
                }
            }
            if (!hasNonSelf || !hasSelf || !allZeroInit || back == null) return null;
            accPhi = phi;
            accBack = back;
        }
        if (accPhi == null || accBack == null) return null;

        Map<String, String> i8LoadToBase = new HashMap<>();
        Map<String, Integer> i8LoadToStride = new HashMap<>();
        Map<String, Cast> castByDest = new HashMap<>();
        BinOp mulOp = null;
        BinOp addOp = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Store || inst instanceof Call || inst instanceof FNeg
                    || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.I8 || !ld.isPlain()) return null;
                BaseStride bs = resolveByteBaseAndStride(loop, ld.addr(), fn.params(), indVar);
                if (bs == null || i8LoadToBase.putIfAbsent(ld.dest(), bs.base()) != null) return null;
                i8LoadToStride.put(ld.dest(), bs.stride());
            } else if (inst instanceof Cast c) {
                if (c.srcType() == IrType.I8 && c.dstType() == IrType.I32
                        && (c.op().equals("sext") || c.op().equals("zext"))) {
                    castByDest.put(c.dest(), c);
                }
            } else if (inst instanceof BinOp b && b.type() == IrType.I32) {
                if (b.op().equals("mul") && isCastProduct(b, castByDest)) {
                    if (mulOp != null && !b.dest().equals(mulOp.dest())) return null;
                    mulOp = b;
                } else if (b.op().equals("add") && b.dest().equals(accBack)) {
                    if (addOp != null) return null;
                    addOp = b;
                }
            }
        }
        if (i8LoadToBase.size() != 2 || mulOp == null || addOp == null) return null;

        boolean validAdd = (isVar(addOp.lhs(), accPhi.dest()) && isVar(addOp.rhs(), mulOp.dest()))
                || (isVar(addOp.lhs(), mulOp.dest()) && isVar(addOp.rhs(), accPhi.dest()));
        if (!validAdd) return null;

        if (!(mulOp.lhs() instanceof Var lv) || !(mulOp.rhs() instanceof Var rv)) return null;
        Cast cl = castByDest.get(lv.name());
        Cast cr = castByDest.get(rv.name());
        if (cl == null || cr == null) return null;
        if (!(cl.value() instanceof Var la) || !(cr.value() instanceof Var rb)) return null;
        String baseL = i8LoadToBase.get(la.name());
        String baseR = i8LoadToBase.get(rb.name());
        if (baseL == null || baseR == null) return null;
        int strideL = i8LoadToStride.get(la.name());
        int strideR = i8LoadToStride.get(rb.name());
        if (strideL == 1 && strideR == 1) return null;

        boolean signedL = cl.op().equals("sext");
        boolean signedR = cr.op().equals("sext");

        String pattern = null;
        long strideA = 1;
        long strideB = 1;
        if (baseL.equals(pA.name()) && baseR.equals(pB.name())) {
            strideA = strideL;
            strideB = strideR;
            if (signedL && signedR) pattern = "dotI8I8Strided";
            else if (!signedL && signedR) pattern = "dotU8I8Strided";
        } else if (baseL.equals(pB.name()) && baseR.equals(pA.name())) {
            strideA = strideR;
            strideB = strideL;
            if (signedL && signedR) pattern = "dotI8I8Strided";
            else if (signedL && !signedR) pattern = "dotU8I8Strided";
        }
        if (pattern == null) return null;

        if (!exitReturnsI32Accumulator(cfg, g.exitLabel(), addOp.dest())) return null;
        if (!validateI32SkipPath(cfg, true, g.exitLabel())) return null;

        MethodHandle mh = vectorHandleForPattern(pattern);
        if (mh == null) return null;
        mh = MethodHandles.insertArguments(mh, 1, strideA);
        mh = MethodHandles.insertArguments(mh, 2, strideB);
        return applyProfitability(pattern, mh, false, LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchSumI8(IrFunction fn, Cfg cfg) {
        if (fn.returnType() != IrType.I32 || fn.params().size() != 2) return null;
        IrParam pAddr = fn.params().get(0);
        IrParam pCount = fn.params().get(1);
        if (pAddr.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();

        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.dest().equals(indVar)) continue;
            if (phi.type() != IrType.I32 || accPhi != null) return null;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            boolean allZeroInit = true;
            String back = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                        back = v.name();
                    } else {
                        return null;
                    }
                } else {
                    hasNonSelf = true;
                    if (!isIntConst(inc.value(), 0L)) {
                        allZeroInit = false;
                        break;
                    }
                }
            }
            if (!hasNonSelf || !hasSelf || !allZeroInit || back == null) return null;
            accPhi = phi;
            accBack = back;
        }
        if (accPhi == null || accBack == null) return null;

        Load i8Load = null;
        Cast extCast = null;
        BinOp addOp = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Store || inst instanceof Call || inst instanceof FNeg
                    || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.I8 || !ld.isPlain() || i8Load != null) return null;
                i8Load = ld;
            } else if (inst instanceof Cast c && c.srcType() == IrType.I8 && c.dstType() == IrType.I32
                    && (c.op().equals("sext") || c.op().equals("zext"))) {
                if (extCast != null) return null;
                extCast = c;
            } else if (inst instanceof BinOp b && b.type() == IrType.I32 && b.dest().equals(accBack)) {
                if (!b.op().equals("add") || addOp != null) return null;
                addOp = b;
            }
        }
        if (i8Load == null || extCast == null || addOp == null) return null;
        if (!isVar(extCast.value(), i8Load.dest())) return null;
        if (resolveByteBaseAndIndex(loop, i8Load.addr(), List.of(pAddr), indVar) == null) return null;

        boolean validAdd = (isVar(addOp.lhs(), accPhi.dest()) && isVar(addOp.rhs(), extCast.dest()))
                || (isVar(addOp.lhs(), extCast.dest()) && isVar(addOp.rhs(), accPhi.dest()));
        if (!validAdd) return null;

        if (!exitReturnsI32Accumulator(cfg, g.exitLabel(), addOp.dest())) return null;
        if (!validateI32SkipPath(cfg, true, g.exitLabel())) return null;

        String pattern = extCast.op().equals("sext") ? "sumI8" : "sumU8";
        MethodHandle mh = vectorHandleForPattern(pattern);
        if (mh == null) return null;
        return applyProfitability(pattern, mh, false, LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchSumI32(IrFunction fn, Cfg cfg) {
        if (!IntrinsicInt8.hasVectorizedSumI32()) return null;
        if (fn.returnType() != IrType.I32 || fn.params().size() != 2) return null;
        IrParam pAddr = fn.params().get(0);
        IrParam pCount = fn.params().get(1);
        if (pAddr.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();

        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.dest().equals(indVar)) continue;
            if (phi.type() != IrType.I32 || accPhi != null) return null;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            boolean allZeroInit = true;
            String back = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                        back = v.name();
                    } else {
                        return null;
                    }
                } else {
                    hasNonSelf = true;
                    if (!isIntConst(inc.value(), 0L)) {
                        allZeroInit = false;
                        break;
                    }
                }
            }
            if (!hasNonSelf || !hasSelf || !allZeroInit || back == null) return null;
            accPhi = phi;
            accBack = back;
        }
        if (accPhi == null || accBack == null) return null;

        Load i32Load = null;
        BinOp addOp = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Store || inst instanceof Call || inst instanceof FNeg
                    || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.I32 || !ld.isPlain() || i32Load != null) return null;
                i32Load = ld;
            } else if (inst instanceof BinOp b && b.type() == IrType.I32 && b.dest().equals(accBack)) {
                if (!b.op().equals("add") || addOp != null) return null;
                addOp = b;
            }
        }
        if (i32Load == null || addOp == null) return null;
        if (!usesBaseAndIndex(loop, i32Load.addr(), pAddr.name(), indVar)) return null;

        boolean validAdd = (isVar(addOp.lhs(), accPhi.dest()) && isVar(addOp.rhs(), i32Load.dest()))
                || (isVar(addOp.lhs(), i32Load.dest()) && isVar(addOp.rhs(), accPhi.dest()));
        if (!validAdd) return null;

        if (!exitReturnsI32Accumulator(cfg, g.exitLabel(), addOp.dest())) return null;
        if (!validateI32SkipPath(cfg, true, g.exitLabel())) return null;

        return applyProfitability("sumI32", SUM_I32, false, LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchMinMaxI32(IrFunction fn, Cfg cfg) {
        if (fn.returnType() != IrType.I32 || fn.params().size() != 2) return null;
        IrParam pAddr = fn.params().get(0);
        IrParam pCount = fn.params().get(1);
        if (pAddr.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();

        IrPhi accPhi = null;
        String accBack = null;
        Boolean isMin = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.dest().equals(indVar)) continue;
            if (phi.type() != IrType.I32 || accPhi != null) return null;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            String back = null;
            long initVal = 0;
            boolean initSet = false;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                        back = v.name();
                    } else {
                        return null;
                    }
                } else {
                    hasNonSelf = true;
                    if (!(inc.value() instanceof IntConst ic)) return null;
                    long incVal = IrType.I32.narrowSigned(ic.value());
                    if (!initSet) {
                        initVal = incVal;
                        initSet = true;
                    } else if (initVal != incVal) {
                        return null;
                    }
                }
            }
            if (!hasNonSelf || !hasSelf || !initSet || back == null) return null;
            long narrowedSeed = IrType.I32.narrowSigned(initVal);
            if (narrowedSeed == Integer.MAX_VALUE) {
                isMin = true;
            } else if (narrowedSeed == Integer.MIN_VALUE) {
                isMin = false;
            } else {
                return null;
            }
            accPhi = phi;
            accBack = back;
        }
        if (accPhi == null || accBack == null || isMin == null) return null;
        if (isMin && !IntrinsicInt8.hasVectorizedMinI32()) return null;
        if (!isMin && !IntrinsicInt8.hasVectorizedMaxI32()) return null;

        CondBr loopBr = (CondBr) loop.terminator();
        Load i32Load = null;
        ICmp cmp = null;
        Select sel = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Store || inst instanceof Call || inst instanceof FNeg
                    || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.I32 || !ld.isPlain() || i32Load != null) return null;
                i32Load = ld;
            } else if (inst instanceof ICmp c && c.type() == IrType.I32) {
                if (isVar(loopBr.cond(), c.dest())) continue;
                if (c.pred().equals("slt") || c.pred().equals("sle")
                        || c.pred().equals("sgt") || c.pred().equals("sge")) {
                    if (cmp != null) return null;
                    cmp = c;
                }
            } else if (inst instanceof Select s && s.type() == IrType.I32 && s.dest().equals(accBack)) {
                if (sel != null) return null;
                sel = s;
            }
        }
        if (i32Load == null || cmp == null || sel == null) return null;
        if (!usesBaseAndIndex(loop, i32Load.addr(), pAddr.name(), indVar)) return null;
        if (!isVar(sel.cond(), cmp.dest())) return null;
        if (!isMinMaxSelect(cmp.lhs(), cmp.rhs(), cmp.pred(), sel.trueVal(), sel.falseVal(),
                accPhi.dest(), i32Load.dest(), isMin)) {
            return null;
        }

        long expectedSeed = isMin ? Integer.MAX_VALUE : Integer.MIN_VALUE;
        if (!exitReturnsI32AccumulatorWithSeed(cfg, g.exitLabel(), sel.dest(), expectedSeed)) return null;
        if (!validateI32SeedSkipPath(cfg, g.exitLabel(), expectedSeed)) return null;

        String pattern = isMin ? "minI32" : "maxI32";
        MethodHandle mh = vectorHandleForPattern(pattern);
        if (mh == null) return null;
        return applyProfitability(pattern, mh, false, LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchBinaryI32(IrFunction fn, Cfg cfg) {
        if (fn.returnType() != IrType.VOID || fn.params().size() != 4) return null;
        IrParam pA = fn.params().get(0);
        IrParam pB = fn.params().get(1);
        IrParam pOut = fn.params().get(2);
        IrParam pCount = fn.params().get(3);
        if (pA.type() != IrType.PTR || pB.type() != IrType.PTR
                || pOut.type() != IrType.PTR || pCount.type() != IrType.I32) {
            return null;
        }
        boolean needsAliasCheck = !pOut.noalias();
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null || loop.phis().size() != 1) return null;
        String indVar = g.indVar();

        int loadCount = 0;
        int lastLoadIdx = -1;
        int storeIdx = -1;
        Store store = null;
        Map<String, String> loadToBase = new HashMap<>();
        String matchedOp = null;
        String matchedDest = null;
        IrOperand opLhs = null;
        IrOperand opRhs = null;

        List<IrInst> insts = loop.instructions();
        for (int i = 0; i < insts.size(); i++) {
            IrInst inst = insts.get(i);
            if (inst instanceof FNeg || inst instanceof Select || inst instanceof FCmp
                    || inst instanceof Call || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.I32 || !ld.isPlain()) return null;
                loadCount++;
                lastLoadIdx = i;
                String base = resolveBaseAndIndex(loop, ld.addr(), fn.params(), indVar);
                if (base == null || loadToBase.putIfAbsent(ld.dest(), base) != null) return null;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.I32 || !st.isPlain() || store != null) return null;
                store = st;
                storeIdx = i;
            } else if (inst instanceof BinOp b && b.type() == IrType.I32) {
                String op = switch (b.op()) {
                    case "add" -> b.dest().equals(indVar) ? null : "addI32Loop";
                    case "sub" -> "subI32Loop";
                    case "mul" -> "mulI32Loop";
                    default -> null;
                };
                if (op == null) continue;
                if (op.equals("addI32Loop")
                        && ((isVar(b.lhs(), indVar) && isIntConst(b.rhs(), 1L))
                        || (isIntConst(b.lhs(), 1L) && isVar(b.rhs(), indVar)))) {
                    continue;
                }
                if (matchedOp != null) return null;
                matchedOp = op;
                matchedDest = b.dest();
                opLhs = b.lhs();
                opRhs = b.rhs();
            }
        }
        if (loadCount != 2 || store == null || storeIdx <= lastLoadIdx || matchedOp == null || matchedDest == null) {
            return null;
        }
        if (!(opLhs instanceof Var lv) || !(opRhs instanceof Var rv)) return null;
        String baseL = loadToBase.get(lv.name());
        String baseR = loadToBase.get(rv.name());
        if (baseL == null || baseR == null) return null;

        boolean exactOrder = baseL.equals(pA.name()) && baseR.equals(pB.name());
        boolean swappedOrder = baseL.equals(pB.name()) && baseR.equals(pA.name());
        boolean commutative = !matchedOp.equals("subI32Loop");
        if (!exactOrder && !(commutative && swappedOrder)) {
            return null;
        }
        if (!usesBaseAndIndex(loop, store.addr(), pOut.name(), indVar)) return null;
        if (!isVar(store.value(), matchedDest)) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateSkipPath(cfg, false, g.exitLabel())) return null;

        MethodHandle mh = vectorHandleForPattern(matchedOp);
        if (mh == null) return null;
        return applyProfitability(matchedOp, mh, needsAliasCheck, LANES, g.constTripCount(), fn.name());
    }



    private static Result tryMatchEmaF32(IrFunction fn, Cfg cfg) {
        if (!IntrinsicFloat8.isVectorSupportAvailable()) return null;
        if (fn.returnType() != IrType.VOID || fn.params().size() != 5) return null;
        IrParam pIn = fn.params().get(0);
        IrParam pOut = fn.params().get(1);
        IrParam pCount = fn.params().get(2);
        IrParam pAlpha = fn.params().get(3);
        IrParam pInit = fn.params().get(4);
        if (pIn.type() != IrType.PTR || pOut.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (pAlpha.type() != IrType.F32 || pInit.type() != IrType.F32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;
        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();
        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.dest().equals(indVar)) continue;
            if (phi.type() != IrType.F32 || accPhi != null) return null;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            boolean initFromParam = false;
            String back = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                        back = v.name();
                    } else {
                        return null;
                    }
                } else {
                    hasNonSelf = true;
                    if (inc.value() instanceof Var v && v.name().equals(pInit.name())) {
                        initFromParam = true;
                    } else {
                        initFromParam = false;
                        break;
                    }
                }
            }
            if (!hasNonSelf || !hasSelf || !initFromParam || back == null) return null;
            accPhi = phi;
            accBack = back;
        }
        if (accPhi == null || accBack == null) return null;
        Load inLoad = null;
        Store store = null;
        BinOp accAdd = null;
        java.util.List<BinOp> fmuls = new java.util.ArrayList<>(2);
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Call || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F32 || !ld.isPlain() || inLoad != null) return null;
                inLoad = ld;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.F32 || !st.isPlain() || store != null) return null;
                store = st;
            } else if (inst instanceof BinOp b && b.type() == IrType.F32) {
                if (b.op().equals("fmul")) {
                    fmuls.add(b);
                } else if (b.op().equals("fadd") && b.dest().equals(accBack)) {
                    if (accAdd != null) return null;
                    accAdd = b;
                } else if (b.op().equals("fsub") && b.lhs() instanceof FloatConst fc && fc.value() == 1.0 && isVar(b.rhs(), pAlpha.name())) {
                    // allow hoisted or in-loop 1.0 - alpha
                } else {
                    return null;
                }
            }
        }
        if (inLoad == null || store == null || accAdd == null || fmuls.size() != 2) return null;
        if (!FastMath.canReassociate(accAdd.flags())) return null;
        BinOp alphaMul = null;
        BinOp betaMul = null;
        for (BinOp m : fmuls) {
            if (!FastMath.canReassociate(m.flags())) return null;
            boolean isAlpha = (isVar(m.lhs(), pAlpha.name()) && isVar(m.rhs(), inLoad.dest()))
                    || (isVar(m.rhs(), pAlpha.name()) && isVar(m.lhs(), inLoad.dest()));
            if (isAlpha) {
                alphaMul = m;
            } else if (isVar(m.lhs(), accPhi.dest()) || isVar(m.rhs(), accPhi.dest())) {
                IrOperand betaOp = isVar(m.lhs(), accPhi.dest()) ? m.rhs() : m.lhs();
                if (isOneMinusParam(fn, betaOp, pAlpha.name(), IrType.F32)) {
                    betaMul = m;
                }
            }
        }
        if (alphaMul == null || betaMul == null) return null;
        boolean validAdd = (isVar(accAdd.lhs(), alphaMul.dest()) && isVar(accAdd.rhs(), betaMul.dest()))
                || (isVar(accAdd.lhs(), betaMul.dest()) && isVar(accAdd.rhs(), alphaMul.dest()));
        if (!validAdd) return null;
        if (!usesBaseAndIndex(loop, inLoad.addr(), pIn.name(), indVar)) return null;
        if (!usesBaseAndIndex(loop, store.addr(), pOut.name(), indVar)) return null;
        if (!isVar(store.value(), accAdd.dest())) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateSkipPath(cfg, false, g.exitLabel())) return null;
        boolean needsAliasCheck = !pOut.noalias();
        return applyProfitability("emaF32", EMA_F32, needsAliasCheck, LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchEmaF64(IrFunction fn, Cfg cfg) {
        if (!IntrinsicDouble4.isVectorSupportAvailable()) return null;
        if (fn.returnType() != IrType.VOID || fn.params().size() != 5) return null;
        IrParam pIn = fn.params().get(0);
        IrParam pOut = fn.params().get(1);
        IrParam pCount = fn.params().get(2);
        IrParam pAlpha = fn.params().get(3);
        IrParam pInit = fn.params().get(4);
        if (pIn.type() != IrType.PTR || pOut.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (pAlpha.type() != IrType.F64 || pInit.type() != IrType.F64) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;
        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();
        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.dest().equals(indVar)) continue;
            if (phi.type() != IrType.F64 || accPhi != null) return null;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            boolean initFromParam = false;
            String back = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                        back = v.name();
                    } else {
                        return null;
                    }
                } else {
                    hasNonSelf = true;
                    if (inc.value() instanceof Var v && v.name().equals(pInit.name())) {
                        initFromParam = true;
                    } else {
                        initFromParam = false;
                        break;
                    }
                }
            }
            if (!hasNonSelf || !hasSelf || !initFromParam || back == null) return null;
            accPhi = phi;
            accBack = back;
        }
        if (accPhi == null || accBack == null) return null;
        Load inLoad = null;
        Store store = null;
        BinOp accAdd = null;
        java.util.List<BinOp> fmuls = new java.util.ArrayList<>(2);
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Call || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F64 || !ld.isPlain() || inLoad != null) return null;
                inLoad = ld;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.F64 || !st.isPlain() || store != null) return null;
                store = st;
            } else if (inst instanceof BinOp b && b.type() == IrType.F64) {
                if (b.op().equals("fmul")) {
                    fmuls.add(b);
                } else if (b.op().equals("fadd") && b.dest().equals(accBack)) {
                    if (accAdd != null) return null;
                    accAdd = b;
                } else if (b.op().equals("fsub") && b.lhs() instanceof FloatConst fc && fc.value() == 1.0 && isVar(b.rhs(), pAlpha.name())) {
                    // allow hoisted or in-loop 1.0 - alpha
                } else {
                    return null;
                }
            }
        }
        if (inLoad == null || store == null || accAdd == null || fmuls.size() != 2) return null;
        if (!FastMath.canReassociate(accAdd.flags())) return null;
        BinOp alphaMul = null;
        BinOp betaMul = null;
        for (BinOp m : fmuls) {
            if (!FastMath.canReassociate(m.flags())) return null;
            boolean isAlpha = (isVar(m.lhs(), pAlpha.name()) && isVar(m.rhs(), inLoad.dest()))
                    || (isVar(m.rhs(), pAlpha.name()) && isVar(m.lhs(), inLoad.dest()));
            if (isAlpha) {
                alphaMul = m;
            } else if (isVar(m.lhs(), accPhi.dest()) || isVar(m.rhs(), accPhi.dest())) {
                IrOperand betaOp = isVar(m.lhs(), accPhi.dest()) ? m.rhs() : m.lhs();
                if (isOneMinusParam(fn, betaOp, pAlpha.name(), IrType.F64)) {
                    betaMul = m;
                }
            }
        }
        if (alphaMul == null || betaMul == null) return null;
        boolean validAdd = (isVar(accAdd.lhs(), alphaMul.dest()) && isVar(accAdd.rhs(), betaMul.dest()))
                || (isVar(accAdd.lhs(), betaMul.dest()) && isVar(accAdd.rhs(), alphaMul.dest()));
        if (!validAdd) return null;
        if (!usesDoubleBaseAndIndex(loop, inLoad.addr(), pIn.name(), indVar)) return null;
        if (!usesDoubleBaseAndIndex(loop, store.addr(), pOut.name(), indVar)) return null;
        if (!isVar(store.value(), accAdd.dest())) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateF64SkipPath(cfg, false, g.exitLabel())) return null;
        boolean needsAliasCheck = !pOut.noalias();
        return applyProfitability("emaF64", EMA_F64, needsAliasCheck, DOUBLE_LANES, g.constTripCount(), fn.name());
    }

    private static boolean isOneMinusParam(IrFunction fn, IrOperand op, String paramName, IrType type) {
        if (!(op instanceof Var v)) return false;
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof BinOp bo && bo.dest().equals(v.name())
                        && bo.type() == type && "fsub".equals(bo.op())) {
                    return bo.lhs() instanceof FloatConst fc && fc.value() == 1.0 && isVar(bo.rhs(), paramName);
                }
            }
        }
        return false;
    }
    private static Result tryMatchPrefixSumI32(IrFunction fn, Cfg cfg) {
        if (!IntrinsicInt8.isVectorSupportAvailable()) return null;
        if (fn.returnType() != IrType.VOID || fn.params().size() != 3) return null;
        IrParam pIn = fn.params().get(0);
        IrParam pOut = fn.params().get(1);
        IrParam pCount = fn.params().get(2);
        if (pIn.type() != IrType.PTR || pOut.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;
        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();
        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.dest().equals(indVar)) continue;
            if (phi.type() != IrType.I32 || accPhi != null) return null;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            boolean allZeroInit = true;
            String back = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                        back = v.name();
                    } else {
                        return null;
                    }
                } else {
                    hasNonSelf = true;
                    if (!isIntConst(inc.value(), 0L)) {
                        allZeroInit = false;
                        break;
                    }
                }
            }
            if (!hasNonSelf || !hasSelf || !allZeroInit || back == null) return null;
            accPhi = phi;
            accBack = back;
        }
        if (accPhi == null || accBack == null) return null;
        Load inLoad = null;
        BinOp addOp = null;
        Store store = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Call || inst instanceof FNeg || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.I32 || !ld.isPlain() || inLoad != null) return null;
                inLoad = ld;
            } else if (inst instanceof BinOp b && b.type() == IrType.I32 && b.dest().equals(accBack)) {
                if (!b.op().equals("add") || addOp != null) return null;
                addOp = b;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.I32 || !st.isPlain() || store != null) return null;
                store = st;
            }
        }
        if (inLoad == null || addOp == null || store == null) return null;
        if (!usesBaseAndIndex(loop, inLoad.addr(), pIn.name(), indVar)) return null;
        if (!usesBaseAndIndex(loop, store.addr(), pOut.name(), indVar)) return null;
        boolean validAdd = (isVar(addOp.lhs(), accPhi.dest()) && isVar(addOp.rhs(), inLoad.dest()))
                || (isVar(addOp.lhs(), inLoad.dest()) && isVar(addOp.rhs(), accPhi.dest()));
        if (!validAdd) return null;
        if (!isVar(store.value(), addOp.dest())) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateSkipPath(cfg, false, g.exitLabel())) return null;
        boolean needsAliasCheck = !pOut.noalias();
        return applyProfitability("prefixSumI32", PREFIX_SUM_I32, needsAliasCheck, LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchPrefixSumI64(IrFunction fn, Cfg cfg) {
        if (!IntrinsicLong4.isVectorSupportAvailable()) return null;
        if (fn.returnType() != IrType.VOID || fn.params().size() != 3) return null;
        IrParam pIn = fn.params().get(0);
        IrParam pOut = fn.params().get(1);
        IrParam pCount = fn.params().get(2);
        if (pIn.type() != IrType.PTR || pOut.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;
        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();
        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.dest().equals(indVar)) continue;
            if (phi.type() != IrType.I64 || accPhi != null) return null;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            boolean allZeroInit = true;
            String back = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                        back = v.name();
                    } else {
                        return null;
                    }
                } else {
                    hasNonSelf = true;
                    if (!isIntConst(inc.value(), 0L)) {
                        allZeroInit = false;
                        break;
                    }
                }
            }
            if (!hasNonSelf || !hasSelf || !allZeroInit || back == null) return null;
            accPhi = phi;
            accBack = back;
        }
        if (accPhi == null || accBack == null) return null;
        Load inLoad = null;
        BinOp addOp = null;
        Store store = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Call || inst instanceof FNeg || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.I64 || !ld.isPlain() || inLoad != null) return null;
                inLoad = ld;
            } else if (inst instanceof BinOp b && b.type() == IrType.I64 && b.dest().equals(accBack)) {
                if (!b.op().equals("add") || addOp != null) return null;
                addOp = b;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.I64 || !st.isPlain() || store != null) return null;
                store = st;
            }
        }
        if (inLoad == null || addOp == null || store == null) return null;
        if (!usesLongBaseAndIndex(loop, inLoad.addr(), pIn.name(), indVar)) return null;
        if (!usesLongBaseAndIndex(loop, store.addr(), pOut.name(), indVar)) return null;
        boolean validAdd = (isVar(addOp.lhs(), accPhi.dest()) && isVar(addOp.rhs(), inLoad.dest()))
                || (isVar(addOp.lhs(), inLoad.dest()) && isVar(addOp.rhs(), accPhi.dest()));
        if (!validAdd) return null;
        if (!isVar(store.value(), addOp.dest())) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateI64SkipPath(cfg, false, g.exitLabel())) return null;
        boolean needsAliasCheck = !pOut.noalias();
        return applyProfitability("prefixSumI64", PREFIX_SUM_I64, needsAliasCheck, LONG_LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchPrefixSumF32(IrFunction fn, Cfg cfg) {
        if (!IntrinsicFloat8.isVectorSupportAvailable()) return null;
        if (fn.returnType() != IrType.VOID || fn.params().size() != 3) return null;
        IrParam pIn = fn.params().get(0);
        IrParam pOut = fn.params().get(1);
        IrParam pCount = fn.params().get(2);
        if (pIn.type() != IrType.PTR || pOut.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;
        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();
        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.dest().equals(indVar)) continue;
            if (phi.type() != IrType.F32 || accPhi != null) return null;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            boolean allZeroInit = true;
            String back = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                        back = v.name();
                    } else {
                        return null;
                    }
                } else {
                    hasNonSelf = true;
                    if (!(inc.value() instanceof FloatConst fc) || !fc.isPositiveZero()) {
                        allZeroInit = false;
                        break;
                    }
                }
            }
            if (!hasNonSelf || !hasSelf || !allZeroInit || back == null) return null;
            accPhi = phi;
            accBack = back;
        }
        if (accPhi == null || accBack == null) return null;
        Load inLoad = null;
        BinOp addOp = null;
        Store store = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Call || inst instanceof FNeg || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F32 || !ld.isPlain() || inLoad != null) return null;
                inLoad = ld;
            } else if (inst instanceof BinOp b && b.type() == IrType.F32 && b.dest().equals(accBack)) {
                if (!b.op().equals("fadd") || addOp != null || !FastMath.canReassociate(b.flags())) return null;
                addOp = b;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.F32 || !st.isPlain() || store != null) return null;
                store = st;
            }
        }
        if (inLoad == null || addOp == null || store == null) return null;
        if (!usesBaseAndIndex(loop, inLoad.addr(), pIn.name(), indVar)) return null;
        if (!usesBaseAndIndex(loop, store.addr(), pOut.name(), indVar)) return null;
        boolean validAdd = (isVar(addOp.lhs(), accPhi.dest()) && isVar(addOp.rhs(), inLoad.dest()))
                || (isVar(addOp.lhs(), inLoad.dest()) && isVar(addOp.rhs(), accPhi.dest()));
        if (!validAdd) return null;
        if (!isVar(store.value(), addOp.dest())) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateSkipPath(cfg, false, g.exitLabel())) return null;
        boolean needsAliasCheck = !pOut.noalias();
        return applyProfitability("prefixSumF32", PREFIX_SUM_F32, needsAliasCheck, LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchPrefixSumF64(IrFunction fn, Cfg cfg) {
        if (!IntrinsicDouble4.isVectorSupportAvailable()) return null;
        if (fn.returnType() != IrType.VOID || fn.params().size() != 3) return null;
        IrParam pIn = fn.params().get(0);
        IrParam pOut = fn.params().get(1);
        IrParam pCount = fn.params().get(2);
        if (pIn.type() != IrType.PTR || pOut.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;
        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();
        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.dest().equals(indVar)) continue;
            if (phi.type() != IrType.F64 || accPhi != null) return null;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            boolean allZeroInit = true;
            String back = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                        back = v.name();
                    } else {
                        return null;
                    }
                } else {
                    hasNonSelf = true;
                    if (!(inc.value() instanceof FloatConst fc) || !fc.isPositiveZero()) {
                        allZeroInit = false;
                        break;
                    }
                }
            }
            if (!hasNonSelf || !hasSelf || !allZeroInit || back == null) return null;
            accPhi = phi;
            accBack = back;
        }
        if (accPhi == null || accBack == null) return null;
        Load inLoad = null;
        BinOp addOp = null;
        Store store = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Call || inst instanceof FNeg || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F64 || !ld.isPlain() || inLoad != null) return null;
                inLoad = ld;
            } else if (inst instanceof BinOp b && b.type() == IrType.F64 && b.dest().equals(accBack)) {
                if (!b.op().equals("fadd") || addOp != null || !FastMath.canReassociate(b.flags())) return null;
                addOp = b;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.F64 || !st.isPlain() || store != null) return null;
                store = st;
            }
        }
        if (inLoad == null || addOp == null || store == null) return null;
        if (!usesDoubleBaseAndIndex(loop, inLoad.addr(), pIn.name(), indVar)) return null;
        if (!usesDoubleBaseAndIndex(loop, store.addr(), pOut.name(), indVar)) return null;
        boolean validAdd = (isVar(addOp.lhs(), accPhi.dest()) && isVar(addOp.rhs(), inLoad.dest()))
                || (isVar(addOp.lhs(), inLoad.dest()) && isVar(addOp.rhs(), accPhi.dest()));
        if (!validAdd) return null;
        if (!isVar(store.value(), addOp.dest())) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateF64SkipPath(cfg, false, g.exitLabel())) return null;
        boolean needsAliasCheck = !pOut.noalias();
        return applyProfitability("prefixSumF64", PREFIX_SUM_F64, needsAliasCheck, DOUBLE_LANES, g.constTripCount(), fn.name());
    }
    private static Result tryMatchSumI64(IrFunction fn, Cfg cfg) {
        if (!IntrinsicLong4.hasVectorizedSumI64()) return null;
        if (fn.returnType() != IrType.I64 || fn.params().size() != 2) return null;
        IrParam pAddr = fn.params().get(0);
        IrParam pCount = fn.params().get(1);
        if (pAddr.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();

        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.dest().equals(indVar)) continue;
            if (phi.type() != IrType.I64 || accPhi != null) return null;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            boolean allZeroInit = true;
            String back = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                        back = v.name();
                    } else {
                        return null;
                    }
                } else {
                    hasNonSelf = true;
                    if (!isIntConst(inc.value(), 0L)) {
                        allZeroInit = false;
                        break;
                    }
                }
            }
            if (!hasNonSelf || !hasSelf || !allZeroInit || back == null) return null;
            accPhi = phi;
            accBack = back;
        }
        if (accPhi == null || accBack == null) return null;

        Load i64Load = null;
        BinOp addOp = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Store || inst instanceof Call || inst instanceof FNeg
                    || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.I64 || !ld.isPlain() || i64Load != null) return null;
                i64Load = ld;
            } else if (inst instanceof BinOp b && b.type() == IrType.I64 && b.dest().equals(accBack)) {
                if (!b.op().equals("add") || addOp != null) return null;
                addOp = b;
            }
        }
        if (i64Load == null || addOp == null) return null;
        if (!usesLongBaseAndIndex(loop, i64Load.addr(), pAddr.name(), indVar)) return null;

        boolean validAdd = (isVar(addOp.lhs(), accPhi.dest()) && isVar(addOp.rhs(), i64Load.dest()))
                || (isVar(addOp.lhs(), i64Load.dest()) && isVar(addOp.rhs(), accPhi.dest()));
        if (!validAdd) return null;

        if (!exitReturnsI64Accumulator(cfg, g.exitLabel(), addOp.dest())) return null;
        if (!validateI64SkipPath(cfg, true, g.exitLabel())) return null;

        return applyProfitability("sumI64", SUM_I64, false, LONG_LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchBinaryI64(IrFunction fn, Cfg cfg) {
        if (fn.returnType() != IrType.VOID || fn.params().size() != 4) return null;
        IrParam pA = fn.params().get(0);
        IrParam pB = fn.params().get(1);
        IrParam pOut = fn.params().get(2);
        IrParam pCount = fn.params().get(3);
        if (pA.type() != IrType.PTR || pB.type() != IrType.PTR
                || pOut.type() != IrType.PTR || pCount.type() != IrType.I32) {
            return null;
        }
        boolean needsAliasCheck = !pOut.noalias();
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null || loop.phis().size() != 1) return null;
        String indVar = g.indVar();

        int loadCount = 0;
        int lastLoadIdx = -1;
        int storeIdx = -1;
        Store store = null;
        Map<String, String> loadToBase = new HashMap<>();
        String matchedOp = null;
        String matchedDest = null;
        IrOperand opLhs = null;
        IrOperand opRhs = null;

        List<IrInst> insts = loop.instructions();
        for (int i = 0; i < insts.size(); i++) {
            IrInst inst = insts.get(i);
            if (inst instanceof FNeg || inst instanceof Select || inst instanceof FCmp
                    || inst instanceof Call || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.I64 || !ld.isPlain()) return null;
                loadCount++;
                lastLoadIdx = i;
                String base = resolveLongBaseAndIndex(loop, ld.addr(), fn.params(), indVar);
                if (base == null || loadToBase.putIfAbsent(ld.dest(), base) != null) return null;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.I64 || !st.isPlain() || store != null) return null;
                store = st;
                storeIdx = i;
            } else if (inst instanceof BinOp b && b.type() == IrType.I64) {
                String op = switch (b.op()) {
                    case "add" -> b.dest().equals(indVar) ? null : "addI64Loop";
                    case "sub" -> "subI64Loop";
                    case "mul" -> "mulI64Loop";
                    case "and" -> "andI64Loop";
                    case "or" -> "orI64Loop";
                    case "xor" -> "xorI64Loop";
                    default -> null;
                };
                if (op == null) continue;
                if (op.equals("addI64Loop")
                        && ((isVar(b.lhs(), indVar) && isIntConst(b.rhs(), 1L))
                        || (isIntConst(b.lhs(), 1L) && isVar(b.rhs(), indVar)))) {
                    continue;
                }
                if (matchedOp != null) return null;
                matchedOp = op;
                matchedDest = b.dest();
                opLhs = b.lhs();
                opRhs = b.rhs();
            }
        }
        if (loadCount != 2 || store == null || storeIdx <= lastLoadIdx || matchedOp == null || matchedDest == null) {
            return null;
        }
        if (!(opLhs instanceof Var lv) || !(opRhs instanceof Var rv)) return null;
        String baseL = loadToBase.get(lv.name());
        String baseR = loadToBase.get(rv.name());
        if (baseL == null || baseR == null) return null;

        boolean exactOrder = baseL.equals(pA.name()) && baseR.equals(pB.name());
        boolean swappedOrder = baseL.equals(pB.name()) && baseR.equals(pA.name());
        boolean commutative = !matchedOp.equals("subI64Loop");
        if (!exactOrder && !(commutative && swappedOrder)) {
            return null;
        }
        if (!usesLongBaseAndIndex(loop, store.addr(), pOut.name(), indVar)) return null;
        if (!isVar(store.value(), matchedDest)) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateI64SkipPath(cfg, false, g.exitLabel())) return null;

        MethodHandle mh = vectorHandleForPattern(matchedOp);
        if (mh == null) return null;
        return applyProfitability(matchedOp, mh, needsAliasCheck, LONG_LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchDotInt16(IrFunction fn, Cfg cfg) {
        if (fn.returnType() != IrType.I32 || fn.params().size() != 3) return null;
        IrParam pA = fn.params().get(0);
        IrParam pB = fn.params().get(1);
        IrParam pCount = fn.params().get(2);
        if (pA.type() != IrType.PTR || pB.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();

        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.dest().equals(indVar)) continue;
            if (phi.type() != IrType.I32 || accPhi != null) return null;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            boolean allZeroInit = true;
            String back = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                        back = v.name();
                    } else {
                        return null;
                    }
                } else {
                    hasNonSelf = true;
                    if (!isIntConst(inc.value(), 0L)) {
                        allZeroInit = false;
                        break;
                    }
                }
            }
            if (!hasNonSelf || !hasSelf || !allZeroInit || back == null) return null;
            accPhi = phi;
            accBack = back;
        }
        if (accPhi == null || accBack == null) return null;

        Map<String, String> i16LoadToBase = new HashMap<>();
        Map<String, Cast> castByDest = new HashMap<>();
        BinOp mulOp = null;
        BinOp addOp = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Store || inst instanceof Call || inst instanceof FNeg
                    || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.I16 || !ld.isPlain()) return null;
                String base = resolveShortBaseAndIndex(loop, ld.addr(), fn.params(), indVar);
                if (base == null || i16LoadToBase.putIfAbsent(ld.dest(), base) != null) return null;
            } else if (inst instanceof Cast c) {
                if (c.srcType() == IrType.I16 && c.dstType() == IrType.I32
                        && (c.op().equals("sext") || c.op().equals("zext"))) {
                    castByDest.put(c.dest(), c);
                }
            } else if (inst instanceof BinOp b && b.type() == IrType.I32) {
                if (b.op().equals("mul")) {
                    if (mulOp != null) return null;
                    mulOp = b;
                } else if (b.op().equals("add") && b.dest().equals(accBack)) {
                    if (addOp != null) return null;
                    addOp = b;
                }
            }
        }
        if (i16LoadToBase.size() != 2 || mulOp == null || addOp == null) return null;

        boolean validAdd = (isVar(addOp.lhs(), accPhi.dest()) && isVar(addOp.rhs(), mulOp.dest()))
                || (isVar(addOp.lhs(), mulOp.dest()) && isVar(addOp.rhs(), accPhi.dest()));
        if (!validAdd) return null;

        if (!(mulOp.lhs() instanceof Var lv) || !(mulOp.rhs() instanceof Var rv)) return null;
        Cast cl = castByDest.get(lv.name());
        Cast cr = castByDest.get(rv.name());
        if (cl == null || cr == null) return null;
        if (!(cl.value() instanceof Var la) || !(cr.value() instanceof Var rb)) return null;
        String baseL = i16LoadToBase.get(la.name());
        String baseR = i16LoadToBase.get(rb.name());
        if (baseL == null || baseR == null) return null;

        boolean signedL = cl.op().equals("sext");
        boolean signedR = cr.op().equals("sext");

        String pattern = null;
        if (baseL.equals(pA.name()) && baseR.equals(pB.name())) {
            if (signedL && signedR) pattern = "dotI16I16";
            else if (!signedL && !signedR) pattern = "dotU16U16";
            else if (!signedL) pattern = "dotU16I16";
        } else if (baseL.equals(pB.name()) && baseR.equals(pA.name())) {
            if (signedL && signedR) pattern = "dotI16I16";
            else if (!signedL && !signedR) pattern = "dotU16U16";
            else if (signedL) pattern = "dotU16I16";
        }
        if (pattern == null) return null;

        if (!exitReturnsI32Accumulator(cfg, g.exitLabel(), addOp.dest())) return null;
        if (!validateI32SkipPath(cfg, true, g.exitLabel())) return null;

        MethodHandle mh = vectorHandleForPattern(pattern);
        if (mh == null) return null;
        return applyProfitability(pattern, mh, false, SHORT_LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchDotInt16WithBias(IrFunction fn, Cfg cfg) {
        if (fn.returnType() != IrType.I32 || fn.params().size() != 4) return null;
        IrParam pA = fn.params().get(0);
        IrParam pB = fn.params().get(1);
        IrParam p2 = fn.params().get(2);
        IrParam p3 = fn.params().get(3);
        if (pA.type() != IrType.PTR || pB.type() != IrType.PTR || p2.type() != IrType.I32 || p3.type() != IrType.I32) {
            return null;
        }
        IrParam pCount;
        IrParam pBias;
        boolean swapTrailing;
        if (hasSafeEntryGuard(cfg, p2.name())) {
            pCount = p2;
            pBias = p3;
            swapTrailing = false;
        } else if (hasSafeEntryGuard(cfg, p3.name())) {
            pCount = p3;
            pBias = p2;
            swapTrailing = true;
        } else {
            return null;
        }

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();

        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.dest().equals(indVar)) continue;
            if (phi.type() != IrType.I32 || accPhi != null) return null;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            boolean allBiasInit = true;
            String back = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                        back = v.name();
                    } else {
                        return null;
                    }
                } else {
                    hasNonSelf = true;
                    if (!isVar(inc.value(), pBias.name())) {
                        allBiasInit = false;
                        break;
                    }
                }
            }
            if (!hasNonSelf || !hasSelf || !allBiasInit || back == null) return null;
            accPhi = phi;
            accBack = back;
        }
        if (accPhi == null || accBack == null) return null;

        Map<String, String> i16LoadToBase = new HashMap<>();
        Map<String, Cast> castByDest = new HashMap<>();
        BinOp mulOp = null;
        BinOp addOp = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Store || inst instanceof Call || inst instanceof FNeg
                    || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.I16 || !ld.isPlain()) return null;
                String base = resolveShortBaseAndIndex(loop, ld.addr(), fn.params(), indVar);
                if (base == null || i16LoadToBase.putIfAbsent(ld.dest(), base) != null) return null;
            } else if (inst instanceof Cast c) {
                if (c.srcType() == IrType.I16 && c.dstType() == IrType.I32
                        && (c.op().equals("sext") || c.op().equals("zext"))) {
                    castByDest.put(c.dest(), c);
                }
            } else if (inst instanceof BinOp b && b.type() == IrType.I32) {
                if (b.op().equals("mul")) {
                    if (mulOp != null) return null;
                    mulOp = b;
                } else if (b.op().equals("add") && b.dest().equals(accBack)) {
                    if (addOp != null) return null;
                    addOp = b;
                }
            }
        }
        if (i16LoadToBase.size() != 2 || mulOp == null || addOp == null) return null;

        boolean validAdd = (isVar(addOp.lhs(), accPhi.dest()) && isVar(addOp.rhs(), mulOp.dest()))
                || (isVar(addOp.lhs(), mulOp.dest()) && isVar(addOp.rhs(), accPhi.dest()));
        if (!validAdd) return null;

        if (!(mulOp.lhs() instanceof Var lv) || !(mulOp.rhs() instanceof Var rv)) return null;
        Cast cl = castByDest.get(lv.name());
        Cast cr = castByDest.get(rv.name());
        if (cl == null || cr == null) return null;
        if (!(cl.value() instanceof Var la) || !(cr.value() instanceof Var rb)) return null;
        String baseL = i16LoadToBase.get(la.name());
        String baseR = i16LoadToBase.get(rb.name());
        if (baseL == null || baseR == null) return null;

        boolean signedL = cl.op().equals("sext");
        boolean signedR = cr.op().equals("sext");

        String pattern = null;
        if (baseL.equals(pA.name()) && baseR.equals(pB.name())) {
            if (signedL && signedR) pattern = "dotI16I16WithBias";
            else if (!signedL && signedR) pattern = "dotU16I16WithBias";
        } else if (baseL.equals(pB.name()) && baseR.equals(pA.name())) {
            if (signedL && signedR) pattern = "dotI16I16WithBias";
            else if (signedL && !signedR) pattern = "dotU16I16WithBias";
        }
        if (pattern == null) return null;

        if (!exitReturnsI32ParamOrAcc(cfg, g.exitLabel(), addOp.dest(), pBias.name())) return null;
        if (!validateI32BiasSkipPath(cfg, g.exitLabel(), pBias.name())) return null;

        MethodHandle mh = vectorHandleForPattern(pattern);
        if (mh == null) return null;
        if (swapTrailing) {
            mh = MethodHandles.permuteArguments(mh,
                    MethodType.methodType(int.class, long.class, long.class, int.class, int.class),
                    0, 1, 3, 2);
        }
        return applyProfitability(pattern, mh, false, SHORT_LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchSumI16(IrFunction fn, Cfg cfg) {
        if (fn.returnType() != IrType.I32 || fn.params().size() != 2) return null;
        IrParam pAddr = fn.params().get(0);
        IrParam pCount = fn.params().get(1);
        if (pAddr.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();

        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.dest().equals(indVar)) continue;
            if (phi.type() != IrType.I32 || accPhi != null) return null;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            boolean allZeroInit = true;
            String back = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                        back = v.name();
                    } else {
                        return null;
                    }
                } else {
                    hasNonSelf = true;
                    if (!isIntConst(inc.value(), 0L)) {
                        allZeroInit = false;
                        break;
                    }
                }
            }
            if (!hasNonSelf || !hasSelf || !allZeroInit || back == null) return null;
            accPhi = phi;
            accBack = back;
        }
        if (accPhi == null || accBack == null) return null;

        Load i16Load = null;
        Cast widenCast = null;
        BinOp addOp = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Store || inst instanceof Call || inst instanceof FNeg
                    || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.I16 || !ld.isPlain() || i16Load != null) return null;
                i16Load = ld;
            } else if (inst instanceof Cast c && c.srcType() == IrType.I16 && c.dstType() == IrType.I32
                    && (c.op().equals("sext") || c.op().equals("zext"))) {
                if (widenCast != null) return null;
                widenCast = c;
            } else if (inst instanceof BinOp b && b.type() == IrType.I32 && b.dest().equals(accBack)) {
                if (!b.op().equals("add") || addOp != null) return null;
                addOp = b;
            }
        }
        if (i16Load == null || widenCast == null || addOp == null) return null;
        if (!usesShortBaseAndIndex(loop, i16Load.addr(), pAddr.name(), indVar)) return null;
        if (!isVar(widenCast.value(), i16Load.dest())) return null;

        boolean validAdd = (isVar(addOp.lhs(), accPhi.dest()) && isVar(addOp.rhs(), widenCast.dest()))
                || (isVar(addOp.lhs(), widenCast.dest()) && isVar(addOp.rhs(), accPhi.dest()));
        if (!validAdd) return null;

        if (!exitReturnsI32Accumulator(cfg, g.exitLabel(), addOp.dest())) return null;
        if (!validateI32SkipPath(cfg, true, g.exitLabel())) return null;

        String pattern = widenCast.op().equals("sext") ? "sumI16" : "sumU16";
        MethodHandle mh = vectorHandleForPattern(pattern);
        if (mh == null) return null;
        return applyProfitability(pattern, mh, false, SHORT_LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchBinaryI16(IrFunction fn, Cfg cfg) {
        if (fn.returnType() != IrType.VOID || fn.params().size() != 4) return null;
        IrParam pA = fn.params().get(0);
        IrParam pB = fn.params().get(1);
        IrParam pOut = fn.params().get(2);
        IrParam pCount = fn.params().get(3);
        if (pA.type() != IrType.PTR || pB.type() != IrType.PTR
                || pOut.type() != IrType.PTR || pCount.type() != IrType.I32) {
            return null;
        }
        boolean needsAliasCheck = !pOut.noalias();
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null || loop.phis().size() != 1) return null;
        String indVar = g.indVar();

        int loadCount = 0;
        int lastLoadIdx = -1;
        int storeIdx = -1;
        Store store = null;
        Map<String, String> loadToBase = new HashMap<>();
        String matchedOp = null;
        String matchedDest = null;
        IrOperand opLhs = null;
        IrOperand opRhs = null;

        List<IrInst> insts = loop.instructions();
        for (int i = 0; i < insts.size(); i++) {
            IrInst inst = insts.get(i);
            if (inst instanceof FNeg || inst instanceof Select || inst instanceof FCmp
                    || inst instanceof Call || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.I16 || !ld.isPlain()) return null;
                loadCount++;
                lastLoadIdx = i;
                String base = resolveShortBaseAndIndex(loop, ld.addr(), fn.params(), indVar);
                if (base == null || loadToBase.putIfAbsent(ld.dest(), base) != null) return null;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.I16 || !st.isPlain() || store != null) return null;
                store = st;
                storeIdx = i;
            } else if (inst instanceof BinOp b && b.type() == IrType.I16) {
                String op = switch (b.op()) {
                    case "add" -> b.dest().equals(indVar) ? null : "addI16Loop";
                    case "sub" -> "subI16Loop";
                    case "mul" -> "mulI16Loop";
                    case "and" -> "andI16Loop";
                    case "or" -> "orI16Loop";
                    case "xor" -> "xorI16Loop";
                    default -> null;
                };
                if (op == null) continue;
                if (matchedOp != null) return null;
                matchedOp = op;
                matchedDest = b.dest();
                opLhs = b.lhs();
                opRhs = b.rhs();
            }
        }
        if (loadCount != 2 || store == null || storeIdx <= lastLoadIdx || matchedOp == null || matchedDest == null) {
            return null;
        }
        if (!(opLhs instanceof Var lv) || !(opRhs instanceof Var rv)) return null;
        String baseL = loadToBase.get(lv.name());
        String baseR = loadToBase.get(rv.name());
        if (baseL == null || baseR == null) return null;

        boolean exactOrder = baseL.equals(pA.name()) && baseR.equals(pB.name());
        boolean swappedOrder = baseL.equals(pB.name()) && baseR.equals(pA.name());
        boolean commutative = !matchedOp.equals("subI16Loop");
        if (!exactOrder && !(commutative && swappedOrder)) {
            return null;
        }
        if (!usesShortBaseAndIndex(loop, store.addr(), pOut.name(), indVar)) return null;
        if (!isVar(store.value(), matchedDest)) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateSkipPath(cfg, false, g.exitLabel())) return null;

        MethodHandle mh = vectorHandleForPattern(matchedOp);
        if (mh == null) return null;
        return applyProfitability(matchedOp, mh, needsAliasCheck, SHORT_LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchSum(IrFunction fn, Cfg cfg) {
        if (!IntrinsicFloat8.hasVectorizedSum()) return null;
        if (fn.returnType() != IrType.F32 || fn.params().size() != 2) return null;
        IrParam pAddr = fn.params().get(0);
        IrParam pCount = fn.params().get(1);
        if (pAddr.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();

        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.type() == IrType.F32) {
                if (accPhi != null) return null;
                boolean hasNonSelf = false;
                boolean hasSelf = false;
                boolean allZeroInit = true;
                String back = null;
                for (IrIncoming inc : phi.incomings()) {
                    if (inc.predLabel().equals(loop.label())) {
                        hasSelf = true;
                        if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                            back = v.name();
                        } else {
                            return null;
                        }
                    } else {
                        hasNonSelf = true;
                        if (!(inc.value() instanceof FloatConst fc) || !fc.isPositiveZero()) {
                            allZeroInit = false;
                            break;
                        }
                    }
                }
                if (!hasNonSelf || !hasSelf || !allZeroInit || back == null) return null;
                accPhi = phi;
                accBack = back;
            } else if (!phi.dest().equals(indVar)) {
                return null;
            }
        }
        if (accPhi == null || accBack == null) return null;

        Load f32Load = null;
        BinOp fadd = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Store || inst instanceof Call || inst instanceof FNeg
                    || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F32 || !ld.isPlain() || f32Load != null) return null;
                f32Load = ld;
            } else if (inst instanceof BinOp b && b.type().isFloat()) {
                if (!b.op().equals("fadd") || b.type() != IrType.F32
                        || !FastMath.canReassociate(b.flags()) || fadd != null) {
                    return null;
                }
                fadd = b;
            }
        }
        if (f32Load == null || fadd == null) return null;
        if (!fadd.dest().equals(accBack)) return null;
        if (!usesBaseAndIndex(loop, f32Load.addr(), pAddr.name(), indVar)) return null;

        String phiName = accPhi.dest();
        String loadName = f32Load.dest();
        boolean validFadd = (isVar(fadd.lhs(), phiName) && isVar(fadd.rhs(), loadName))
                || (isVar(fadd.lhs(), loadName) && isVar(fadd.rhs(), phiName));
        if (!validFadd) return null;

        if (!exitReturnsAccumulator(cfg, g.exitLabel(), fadd.dest())) return null;
        if (!validateSkipPath(cfg, true, g.exitLabel())) return null;

        return applyProfitability("sum", SUM_LOOP, false, LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchDotF32(IrFunction fn, Cfg cfg) {
        if (!IntrinsicFloat8.hasVectorizedDot()) return null;
        if (fn.returnType() != IrType.F32 || fn.params().size() != 3) return null;
        IrParam pA = fn.params().get(0);
        IrParam pB = fn.params().get(1);
        IrParam pCount = fn.params().get(2);
        if (pA.type() != IrType.PTR || pB.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();

        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.type() == IrType.F32) {
                if (accPhi != null) return null;
                boolean hasNonSelf = false;
                boolean hasSelf = false;
                boolean allZeroInit = true;
                String back = null;
                for (IrIncoming inc : phi.incomings()) {
                    if (inc.predLabel().equals(loop.label())) {
                        hasSelf = true;
                        if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                            back = v.name();
                        } else {
                            return null;
                        }
                    } else {
                        hasNonSelf = true;
                        if (!(inc.value() instanceof FloatConst fc) || !fc.isPositiveZero()) {
                            allZeroInit = false;
                            break;
                        }
                    }
                }
                if (!hasNonSelf || !hasSelf || !allZeroInit || back == null) return null;
                accPhi = phi;
                accBack = back;
            } else if (!phi.dest().equals(indVar)) {
                return null;
            }
        }
        if (accPhi == null || accBack == null) return null;

        Map<String, String> f32LoadToBase = new HashMap<>();
        BinOp fmul = null;
        BinOp fadd = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Store || inst instanceof Call || inst instanceof FNeg
                    || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F32 || !ld.isPlain()) return null;
                String base = resolveBaseAndIndex(loop, ld.addr(), fn.params(), indVar);
                if (base == null || f32LoadToBase.putIfAbsent(ld.dest(), base) != null) return null;
            } else if (inst instanceof BinOp b && b.type().isFloat()) {
                if (b.type() != IrType.F32) return null;
                if (b.op().equals("fmul")) {
                    if (fmul != null) return null;
                    fmul = b;
                } else if (b.op().equals("fadd") && b.dest().equals(accBack)) {
                    if (!FastMath.canReassociate(b.flags()) || fadd != null) return null;
                    fadd = b;
                } else {
                    return null;
                }
            }
        }
        if (f32LoadToBase.size() != 2 || fmul == null || fadd == null) return null;

        boolean validFadd = (isVar(fadd.lhs(), accPhi.dest()) && isVar(fadd.rhs(), fmul.dest()))
                || (isVar(fadd.lhs(), fmul.dest()) && isVar(fadd.rhs(), accPhi.dest()));
        if (!validFadd) return null;

        if (!(fmul.lhs() instanceof Var lv) || !(fmul.rhs() instanceof Var rv)) return null;
        String baseL = f32LoadToBase.get(lv.name());
        String baseR = f32LoadToBase.get(rv.name());
        if (baseL == null || baseR == null) return null;
        boolean matches = (baseL.equals(pA.name()) && baseR.equals(pB.name()))
                || (baseL.equals(pB.name()) && baseR.equals(pA.name()));
        if (!matches) return null;

        if (!exitReturnsAccumulator(cfg, g.exitLabel(), fadd.dest())) return null;
        if (!validateSkipPath(cfg, true, g.exitLabel())) return null;

        return applyProfitability("dotF32", DOT_F32_LOOP, false, LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchMinMaxF32(IrFunction fn, Cfg cfg) {
        if (fn.returnType() != IrType.F32 || fn.params().size() != 2) return null;
        IrParam pAddr = fn.params().get(0);
        IrParam pCount = fn.params().get(1);
        if (pAddr.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();

        IrPhi accPhi = null;
        String accBack = null;
        Boolean isMin = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.type() == IrType.F32) {
                if (accPhi != null) return null;
                boolean hasNonSelf = false;
                boolean hasSelf = false;
                String back = null;
                double initVal = 0.0;
                boolean initSet = false;
                for (IrIncoming inc : phi.incomings()) {
                    if (inc.predLabel().equals(loop.label())) {
                        hasSelf = true;
                        if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                            back = v.name();
                        } else {
                            return null;
                        }
                    } else {
                        hasNonSelf = true;
                        if (!(inc.value() instanceof FloatConst fc)) return null;
                        if (!initSet) {
                            initVal = fc.value();
                            initSet = true;
                        } else if (Double.doubleToRawLongBits(initVal) != Double.doubleToRawLongBits(fc.value())) {
                            return null;
                        }
                    }
                }
                if (!hasNonSelf || !hasSelf || !initSet || back == null) return null;
                if (initVal == Double.POSITIVE_INFINITY) {
                    isMin = true;
                } else if (initVal == Double.NEGATIVE_INFINITY) {
                    isMin = false;
                } else {
                    return null;
                }
                accPhi = phi;
                accBack = back;
            } else if (!phi.dest().equals(indVar)) {
                return null;
            }
        }
        if (accPhi == null || accBack == null || isMin == null) return null;
        if (isMin && !IntrinsicFloat8.hasVectorizedMinF32()) return null;
        if (!isMin && !IntrinsicFloat8.hasVectorizedMaxF32()) return null;

        Load f32Load = null;
        Call minMaxCall = null;
        FCmp cmp = null;
        Select sel = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Store || inst instanceof FNeg || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F32 || !ld.isPlain() || f32Load != null) return null;
                f32Load = ld;
            } else if (inst instanceof Call call) {
                if (minMaxCall != null || call.dest() == null || call.retType() != IrType.F32 || call.args().size() != 2) {
                    return null;
                }
                String callee = call.callee();
                boolean matchesMin = isMin && isFpMinIntrinsic(callee, IrType.F32, call.fastMathFlags());
                boolean matchesMax = !isMin && isFpMaxIntrinsic(callee, IrType.F32, call.fastMathFlags());
                if (!matchesMin && !matchesMax) return null;
                minMaxCall = call;
            } else if (inst instanceof FCmp c && c.type() == IrType.F32) {
                if (cmp != null) return null;
                cmp = c;
            } else if (inst instanceof Select s && s.type() == IrType.F32 && s.dest().equals(accBack)) {
                if (sel != null) return null;
                sel = s;
            }
        }
        if (f32Load == null) return null;
        if (!usesBaseAndIndex(loop, f32Load.addr(), pAddr.name(), indVar)) return null;

        String resultDest;
        if (minMaxCall != null && cmp == null && sel == null) {
            if (!minMaxCall.dest().equals(accBack)) return null;
            boolean validArgs = (isVar(minMaxCall.args().get(0), accPhi.dest()) && isVar(minMaxCall.args().get(1), f32Load.dest()))
                    || (isVar(minMaxCall.args().get(0), f32Load.dest()) && isVar(minMaxCall.args().get(1), accPhi.dest()));
            if (!validArgs) return null;
            resultDest = minMaxCall.dest();
        } else if (minMaxCall == null && cmp != null && sel != null) {
            if (!isVar(sel.cond(), cmp.dest())) return null;
            if (!FastMath.has(cmp.fastMathFlags(), FastMath.NNAN)) return null;
            String pred = cmp.pred();
            boolean validPred = pred.equals("olt") || pred.equals("ole")
                    || pred.equals("ogt") || pred.equals("oge");
            if (!validPred) return null;
            if (!isFloatMinMaxSelect(cmp.lhs(), cmp.rhs(), pred, sel.trueVal(), sel.falseVal(),
                    accPhi.dest(), f32Load.dest(), isMin)) {
                return null;
            }
            resultDest = sel.dest();
        } else {
            return null;
        }

        double expectedSeed = isMin ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY;
        if (!exitReturnsF32AccumulatorWithSeed(cfg, g.exitLabel(), resultDest, expectedSeed)) return null;
        if (!validateF32SeedSkipPath(cfg, g.exitLabel(), expectedSeed)) return null;

        String pattern = isMin ? "minF32" : "maxF32";
        MethodHandle mh = vectorHandleForPattern(pattern);
        if (mh == null) return null;
        return applyProfitability(pattern, mh, false, LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchAxpyF32(IrFunction fn, Cfg cfg) {
        if (!IntrinsicFloat8.hasVectorizedAxpy()) return null;
        if (fn.returnType() != IrType.VOID || fn.params().size() != 5) return null;
        IrParam pAlpha = fn.params().get(0);
        IrParam pX = fn.params().get(1);
        IrParam pY = fn.params().get(2);
        IrParam pDst = fn.params().get(3);
        IrParam pCount = fn.params().get(4);
        if (pAlpha.type() != IrType.F32 || pX.type() != IrType.PTR || pY.type() != IrType.PTR
                || pDst.type() != IrType.PTR || pCount.type() != IrType.I32) {
            return null;
        }
        boolean needsAliasCheck = !pDst.noalias();
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null || loop.phis().size() != 1) return null;
        String indVar = g.indVar();

        int loadCount = 0;
        int lastLoadIdx = -1;
        int storeIdx = -1;
        Store store = null;
        Map<String, String> loadToBase = new HashMap<>();
        BinOp fmul = null;
        BinOp fadd = null;

        List<IrInst> insts = loop.instructions();
        for (int i = 0; i < insts.size(); i++) {
            IrInst inst = insts.get(i);
            if (inst instanceof FNeg || inst instanceof Select || inst instanceof FCmp
                    || inst instanceof Call || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F32 || !ld.isPlain()) return null;
                loadCount++;
                lastLoadIdx = i;
                String base = resolveBaseAndIndex(loop, ld.addr(), fn.params(), indVar);
                if (base == null || loadToBase.putIfAbsent(ld.dest(), base) != null) return null;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.F32 || !st.isPlain() || store != null) return null;
                store = st;
                storeIdx = i;
            } else if (inst instanceof BinOp b && b.type() == IrType.F32) {
                if (b.op().equals("fmul") && fmul == null) {
                    fmul = b;
                } else if (b.op().equals("fadd") && fadd == null) {
                    fadd = b;
                } else {
                    return null;
                }
            }
        }
        if (loadCount != 2 || store == null || storeIdx <= lastLoadIdx || fmul == null || fadd == null) {
            return null;
        }
        String xLoadName = null;
        if (isVar(fmul.lhs(), pAlpha.name()) && fmul.rhs() instanceof Var rv) {
            xLoadName = rv.name();
        } else if (isVar(fmul.rhs(), pAlpha.name()) && fmul.lhs() instanceof Var lv) {
            xLoadName = lv.name();
        }
        if (xLoadName == null || !pX.name().equals(loadToBase.get(xLoadName))) return null;

        String yLoadName = null;
        if (isVar(fadd.lhs(), fmul.dest()) && fadd.rhs() instanceof Var rv) {
            yLoadName = rv.name();
        } else if (isVar(fadd.rhs(), fmul.dest()) && fadd.lhs() instanceof Var lv) {
            yLoadName = lv.name();
        }
        if (yLoadName == null || !pY.name().equals(loadToBase.get(yLoadName))) return null;

        if (!usesBaseAndIndex(loop, store.addr(), pDst.name(), indVar)) return null;
        if (!isVar(store.value(), fadd.dest())) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateSkipPath(cfg, false, g.exitLabel())) return null;

        return applyProfitability("axpyF32Loop", AXPY_F32_LOOP, needsAliasCheck, LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchScaleF32(IrFunction fn, Cfg cfg) {
        if (!IntrinsicFloat8.hasVectorizedScale()) return null;
        if (fn.returnType() != IrType.VOID || fn.params().size() != 4) return null;
        IrParam pAlpha = fn.params().get(0);
        IrParam pX = fn.params().get(1);
        IrParam pDst = fn.params().get(2);
        IrParam pCount = fn.params().get(3);
        if (pAlpha.type() != IrType.F32 || pX.type() != IrType.PTR
                || pDst.type() != IrType.PTR || pCount.type() != IrType.I32) {
            return null;
        }
        boolean needsAliasCheck = !pDst.noalias();
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null || loop.phis().size() != 1) return null;
        String indVar = g.indVar();

        Load load = null;
        int lastLoadIdx = -1;
        int storeIdx = -1;
        Store store = null;
        BinOp fmul = null;

        List<IrInst> insts = loop.instructions();
        for (int i = 0; i < insts.size(); i++) {
            IrInst inst = insts.get(i);
            if (inst instanceof FNeg || inst instanceof Select || inst instanceof FCmp
                    || inst instanceof Call || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F32 || !ld.isPlain() || load != null) return null;
                load = ld;
                lastLoadIdx = i;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.F32 || !st.isPlain() || store != null) return null;
                store = st;
                storeIdx = i;
            } else if (inst instanceof BinOp b && b.type() == IrType.F32) {
                if (!b.op().equals("fmul") || fmul != null) return null;
                fmul = b;
            }
        }
        if (load == null || store == null || storeIdx <= lastLoadIdx || fmul == null) return null;
        if (!usesBaseAndIndex(loop, load.addr(), pX.name(), indVar)) return null;
        boolean validMul = (isVar(fmul.lhs(), pAlpha.name()) && isVar(fmul.rhs(), load.dest()))
                || (isVar(fmul.rhs(), pAlpha.name()) && isVar(fmul.lhs(), load.dest()));
        if (!validMul) return null;
        if (!usesBaseAndIndex(loop, store.addr(), pDst.name(), indVar)) return null;
        if (!isVar(store.value(), fmul.dest())) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateSkipPath(cfg, false, g.exitLabel())) return null;

        return applyProfitability("scaleF32Loop", SCALE_F32_LOOP, needsAliasCheck, LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchBinary(IrFunction fn, Cfg cfg) {
        if (fn.returnType() != IrType.VOID || fn.params().size() != 4) return null;
        IrParam pA = fn.params().get(0);
        IrParam pB = fn.params().get(1);
        IrParam pOut = fn.params().get(2);
        IrParam pCount = fn.params().get(3);
        if (pA.type() != IrType.PTR || pB.type() != IrType.PTR
                || pOut.type() != IrType.PTR || pCount.type() != IrType.I32) {
            return null;
        }
        boolean needsAliasCheck = !pOut.noalias();
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null || loop.phis().size() != 1) return null;
        String indVar = g.indVar();

        int loadCount = 0;
        int lastLoadIdx = -1;
        int storeIdx = -1;
        Store store = null;
        Map<String, String> loadToBase = new HashMap<>();
        String matchedOp = null;
        String matchedDest = null;
        IrOperand opLhs = null;
        IrOperand opRhs = null;

        List<IrInst> insts = loop.instructions();
        for (int i = 0; i < insts.size(); i++) {
            IrInst inst = insts.get(i);
            if (inst instanceof FNeg || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F32 || !ld.isPlain()) return null;
                loadCount++;
                lastLoadIdx = i;
                String base = resolveBaseAndIndex(loop, ld.addr(), fn.params(), indVar);
                if (base == null || loadToBase.putIfAbsent(ld.dest(), base) != null) return null;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.F32 || !st.isPlain() || store != null) return null;
                store = st;
                storeIdx = i;
            } else if (inst instanceof BinOp b && b.type().isFloat()) {
                String op = switch (b.op()) {
                    case "fadd" -> "addLoop";
                    case "fsub" -> "subLoop";
                    case "fmul" -> "mulLoop";
                    default -> null;
                };
                if (op == null || b.type() != IrType.F32 || matchedOp != null) return null;
                matchedOp = op;
                matchedDest = b.dest();
                opLhs = b.lhs();
                opRhs = b.rhs();
            } else if (inst instanceof Call call) {
                if (call.dest() == null || call.retType() != IrType.F32 || call.args().size() != 2 || matchedOp != null) {
                    return null;
                }
                String callee = call.callee();
                String op = isFpMinIntrinsic(callee, IrType.F32, call.fastMathFlags()) ? "minLoop"
                        : isFpMaxIntrinsic(callee, IrType.F32, call.fastMathFlags()) ? "maxLoop"
                        : null;
                if (op == null) return null;
                matchedOp = op;
                matchedDest = call.dest();
                opLhs = call.args().get(0);
                opRhs = call.args().get(1);
            }
        }
        if (loadCount != 2 || store == null || storeIdx <= lastLoadIdx || matchedOp == null || matchedDest == null) {
            return null;
        }
        if (!(opLhs instanceof Var lv) || !(opRhs instanceof Var rv)) return null;
        String baseL = loadToBase.get(lv.name());
        String baseR = loadToBase.get(rv.name());
        if (baseL == null || baseR == null) return null;

        boolean exactOrder = baseL.equals(pA.name()) && baseR.equals(pB.name());
        boolean swappedOrder = baseL.equals(pB.name()) && baseR.equals(pA.name());
        boolean commutative = !matchedOp.equals("subLoop");
        if (!exactOrder && !(commutative && swappedOrder)) {
            return null;
        }
        if (!usesBaseAndIndex(loop, store.addr(), pOut.name(), indVar)) return null;
        if (!isVar(store.value(), matchedDest)) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateSkipPath(cfg, false, g.exitLabel())) return null;

        MethodHandle mh = vectorHandleForPattern(matchedOp);
        if (mh == null) return null;
        return applyProfitability(matchedOp, mh, needsAliasCheck, LANES, g.constTripCount(), fn.name());
    }

    private static Result tryMatchFma(IrFunction fn, Cfg cfg) {
        if (!IntrinsicFloat8.hasVectorizedFma()) return null;
        if (fn.returnType() != IrType.VOID || fn.params().size() != 5) return null;
        IrParam pA = fn.params().get(0);
        IrParam pB = fn.params().get(1);
        IrParam pC = fn.params().get(2);
        IrParam pOut = fn.params().get(3);
        IrParam pCount = fn.params().get(4);
        if (pA.type() != IrType.PTR || pB.type() != IrType.PTR || pC.type() != IrType.PTR
                || pOut.type() != IrType.PTR || pCount.type() != IrType.I32) {
            return null;
        }
        boolean needsAliasCheck = !pOut.noalias();
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null || loop.phis().size() != 1) return null;
        String indVar = g.indVar();

        int loadCount = 0;
        int lastLoadIdx = -1;
        int storeIdx = -1;
        Store store = null;
        Map<String, String> loadToBase = new HashMap<>();
        Call fmaCall = null;

        List<IrInst> insts = loop.instructions();
        for (int i = 0; i < insts.size(); i++) {
            IrInst inst = insts.get(i);
            if (inst instanceof FNeg || inst instanceof Select || inst instanceof FCmp
                    || isTrappingIntDiv(inst)
                    || (inst instanceof BinOp b && b.type().isFloat())) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F32 || !ld.isPlain()) return null;
                loadCount++;
                lastLoadIdx = i;
                String base = resolveBaseAndIndex(loop, ld.addr(), fn.params(), indVar);
                if (base == null || loadToBase.putIfAbsent(ld.dest(), base) != null) return null;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.F32 || !st.isPlain() || store != null) return null;
                store = st;
                storeIdx = i;
            } else if (inst instanceof Call call) {
                String c = call.callee();
                if (fmaCall == null && call.dest() != null && call.retType() == IrType.F32 && call.args().size() == 3
                        && (c.equals("llvm.fma.f32") || c.equals("llvm.fmuladd.f32"))) {
                    fmaCall = call;
                } else {
                    return null;
                }
            }
        }
        if (loadCount != 3 || store == null || storeIdx <= lastLoadIdx || fmaCall == null) return null;
        if (!(fmaCall.args().get(0) instanceof Var v0)
                || !(fmaCall.args().get(1) instanceof Var v1)
                || !(fmaCall.args().get(2) instanceof Var v2)) {
            return null;
        }
        String b0 = loadToBase.get(v0.name());
        String b1 = loadToBase.get(v1.name());
        String b2 = loadToBase.get(v2.name());
        if (b0 == null || b1 == null || b2 == null) return null;

        boolean mulMatches = (b0.equals(pA.name()) && b1.equals(pB.name()))
                || (b0.equals(pB.name()) && b1.equals(pA.name()));
        if (!mulMatches || !b2.equals(pC.name())) return null;
        if (!usesBaseAndIndex(loop, store.addr(), pOut.name(), indVar)) return null;
        if (!isVar(store.value(), fmaCall.dest())) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateSkipPath(cfg, false, g.exitLabel())) return null;

        return applyProfitability("fmaLoop", FMA_LOOP, needsAliasCheck, LANES, g.constTripCount(), fn.name());
    }

    private static Cfg analyzeCfg(IrFunction fn) {
        if (fn.blocks().isEmpty()) return null;
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : fn.blocks()) {
            if (byLabel.putIfAbsent(b.label(), b) != null) return null;
        }
        IrBlock entry = fn.blocks().get(0);
        Set<String> reachable = computeReachable(byLabel, entry.label());
        IrBlock loop = findSingleSelfLoop(byLabel, reachable);
        if (loop == null || entry.label().equals(loop.label())) return null;
        if (hasOtherCycle(byLabel, entry.label(), loop.label())) return null;

        Set<String> preheaderLabels = computeLoopDominatingBlocks(byLabel, entry, loop.label());
        List<Store> loopStores = new ArrayList<>();
        boolean hasUnsafeLoopStore = false;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Store st) {
                loopStores.add(st);
                if (!st.isPlain()) {
                    hasUnsafeLoopStore = true;
                }
            }
        }
        intrinsic.llvm.pass.BasicAA aa = new intrinsic.llvm.pass.BasicAA(fn.blocks(), fn.params(), Map.of());

        for (String lbl : reachable) {
            if (lbl.equals(loop.label())) continue;
            IrBlock b = byLabel.get(lbl);
            if (b == null) return null;
            boolean inPreheader = preheaderLabels.contains(lbl);
            for (IrInst inst : b.instructions()) {
                if (isUnsafeNonLoopInst(inst, inPreheader, hasUnsafeLoopStore, loopStores, aa)) return null;
            }
        }

        IrBlock cur = entry;
        List<IrBlock> preGuardBlocks = new ArrayList<>();
        Set<String> preGuardVisited = new HashSet<>();
        while (cur.terminator() instanceof Br(String target)) {
            if (!preGuardVisited.add(cur.label())) return null;
            if (target.equals(loop.label())) return null;
            preGuardBlocks.add(cur);
            cur = byLabel.get(target);
            if (cur == null) return null;
        }
        if (cur.label().equals(loop.label()) || !(cur.terminator() instanceof CondBr cbr)) {
            return null;
        }
        preGuardBlocks.add(cur);

        boolean tToLoop = canReach(byLabel, cbr.trueTarget(), loop.label());
        boolean fToLoop = canReach(byLabel, cbr.falseTarget(), loop.label());
        if (tToLoop == fToLoop) return null;

        String loopSide = tToLoop ? cbr.trueTarget() : cbr.falseTarget();
        String skipSide = tToLoop ? cbr.falseTarget() : cbr.trueTarget();
        if (!reachesLoopUnconditionally(byLabel, loopSide, loop.label())) return null;

        return new Cfg(entry, loop, byLabel, reachable, preGuardBlocks, cur, tToLoop, loopSide, skipSide);
    }

    private static Set<String> computeReachable(Map<String, IrBlock> byLabel, String entryLabel) {
        Set<String> reachable = new HashSet<>();
        Deque<String> work = new ArrayDeque<>();
        reachable.add(entryLabel);
        work.add(entryLabel);
        while (!work.isEmpty()) {
            String lbl = work.removeFirst();
            IrBlock b = byLabel.get(lbl);
            if (b == null) continue;
            for (String succ : successors(b.terminator())) {
                if (reachable.add(succ)) work.add(succ);
            }
        }
        return reachable;
    }

    private static IrBlock findSingleSelfLoop(Map<String, IrBlock> byLabel, Set<String> reachable) {
        IrBlock found = null;
        for (String lbl : reachable) {
            IrBlock b = byLabel.get(lbl);
            if (b == null) continue;
            if (b.terminator() instanceof Br(String target) && target.equals(lbl)) {
                return null;
            }
            if (b.terminator() instanceof Switch sw) {
                if (sw.defaultTarget().equals(lbl)) return null;
                for (SwitchCase c : sw.cases()) {
                    if (c.target().equals(lbl)) return null;
                }
            }
            if (b.terminator() instanceof CondBr cbr) {
                boolean tSelf = cbr.trueTarget().equals(lbl);
                boolean fSelf = cbr.falseTarget().equals(lbl);
                if (tSelf && fSelf) return null;
                if (tSelf || fSelf) {
                    if (found != null) return null;
                    found = b;
                }
            }
        }
        return found;
    }

    private static boolean hasOtherCycle(Map<String, IrBlock> byLabel, String entryLabel, String loopLabel) {
        Map<String, Integer> color = new HashMap<>();
        Deque<String> stack = new ArrayDeque<>();
        Deque<Integer> idxStack = new ArrayDeque<>();
        color.put(entryLabel, 1);
        stack.push(entryLabel);
        idxStack.push(0);
        while (!stack.isEmpty()) {
            String u = stack.peek();
            int idx = idxStack.pop();
            IrBlock ub = byLabel.get(u);
            List<String> succs = ub == null ? List.of() : successors(ub.terminator());
            if (idx < succs.size()) {
                idxStack.push(idx + 1);
                String v = succs.get(idx);
                if (u.equals(loopLabel) && v.equals(loopLabel)) continue;
                int c = color.getOrDefault(v, 0);
                if (c == 1) return true;
                if (c == 0 && byLabel.containsKey(v)) {
                    color.put(v, 1);
                    stack.push(v);
                    idxStack.push(0);
                }
            } else {
                stack.pop();
                color.put(u, 2);
            }
        }
        return false;
    }

    private static List<String> successors(IrTerminator term) {
        return switch (term) {
            case Br br -> List.of(br.target());
            case CondBr cbr -> List.of(cbr.trueTarget(), cbr.falseTarget());
            case Switch sw -> {
                List<String> out = new ArrayList<>(sw.cases().size() + 1);
                out.add(sw.defaultTarget());
                for (SwitchCase c : sw.cases()) {
                    if (!out.contains(c.target())) {
                        out.add(c.target());
                    }
                }
                yield out;
            }
            case Ret ignored -> List.of();
            case Unreachable ignored -> List.of();
        };
    }

    private static boolean isTrappingIntDiv(IrInst inst) {
        if (inst instanceof BinOp b) {
            return switch (b.op()) {
                case "sdiv", "srem", "udiv", "urem" -> true;
                default -> false;
            };
        }
        return false;
    }

    private static boolean isPureMathIntrinsicName(String callee) {
        if (intrinsic.llvm.pass.IrPassContext.isPureMathIntrinsic(callee)) return true;
        if (callee == null) return false;
        String n = callee.startsWith("@") ? callee.substring(1) : callee;
        return n.startsWith("llvm.minimumnum.") || n.startsWith("llvm.maximumnum.");
    }

    private static boolean isUnsafeNonLoopInst(IrInst inst, boolean inPreheader, boolean hasUnsafeLoopStore,
                                                 List<Store> loopStores, intrinsic.llvm.pass.BasicAA aa) {
        if (inst instanceof Load ld) {
            if (!inPreheader || !ld.isPlain() || hasUnsafeLoopStore) {
                return true;
            }
            for (Store st : loopStores) {
                if (aa.alias(ld.addr(), ld.type().byteSize, st.addr(), st.type().byteSize)
                        != intrinsic.llvm.pass.BasicAA.AliasResult.NO_ALIAS) {
                    return true;
                }
            }
            return false;
        }
        if (inst instanceof Store || isTrappingIntDiv(inst)) {
            return true;
        }
        if (inst instanceof Call c) {
            return !inPreheader || !isPureMathIntrinsicName(c.callee());
        }
        return false;
    }

    private static Set<String> computeLoopDominatingBlocks(Map<String, IrBlock> byLabel, IrBlock entry, String loopLabel) {
        Set<String> dom = new HashSet<>();
        IrBlock cur = entry;
        Set<String> seen = new HashSet<>();
        while (cur != null && seen.add(cur.label())) {
            if (cur.label().equals(loopLabel)) break;
            dom.add(cur.label());
            if (cur.terminator() instanceof Br br) {
                cur = byLabel.get(br.target());
            } else if (cur.terminator() instanceof CondBr cbr) {
                boolean tLoop = canReach(byLabel, cbr.trueTarget(), loopLabel);
                boolean fLoop = canReach(byLabel, cbr.falseTarget(), loopLabel);
                if (tLoop == fLoop) break;
                String loopSide = tLoop ? cbr.trueTarget() : cbr.falseTarget();
                if (!reachesLoopUnconditionally(byLabel, loopSide, loopLabel)) break;
                IrBlock p = byLabel.get(loopSide);
                while (p != null && !p.label().equals(loopLabel) && seen.add(p.label())) {
                    dom.add(p.label());
                    if (p.terminator() instanceof Br br2) {
                        p = byLabel.get(br2.target());
                    } else {
                        break;
                    }
                }
                break;
            } else {
                break;
            }
        }
        return dom;
    }

    private static Map<String, IrInst> collectPreheaderDefs(IrFunction fn, Cfg cfg) {
        Set<String> domBlocks = computeLoopDominatingBlocks(cfg.byLabel(), cfg.entry(), cfg.loop().label());
        Map<String, IrInst> defs = new LinkedHashMap<>();
        for (IrBlock b : fn.blocks()) {
            if (!domBlocks.contains(b.label())) continue;
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Call c) {
                    if (isPureMathIntrinsicName(c.callee()) && c.dest() != null) {
                        defs.put(c.dest(), inst);
                    }
                    continue;
                }
                String d = intrinsic.llvm.pass.IrPassContext.destOf(inst);
                if (d == null) continue;
                if (inst instanceof BinOp || inst instanceof FNeg || inst instanceof Cast
                        || inst instanceof Select || inst instanceof Gep || inst instanceof Freeze) {
                    defs.put(d, inst);
                } else if (inst instanceof Load ld && ld.isPlain()) {
                    defs.put(d, inst);
                }
            }
        }
        return defs;
    }

    private static boolean reachesLoopUnconditionally(Map<String, IrBlock> byLabel, String fromLabel, String loopLabel) {
        Set<String> seen = new HashSet<>();
        String cur = fromLabel;
        while (!cur.equals(loopLabel)) {
            if (!seen.add(cur)) return false;
            IrBlock b = byLabel.get(cur);
            if (b == null || !(b.terminator() instanceof Br(String target))) return false;
            cur = target;
        }
        return true;
    }

    private static boolean canReach(Map<String, IrBlock> byLabel, String fromLabel, String targetLabel) {
        Deque<String> work = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        work.add(fromLabel);
        visited.add(fromLabel);
        while (!work.isEmpty()) {
            String lbl = work.removeFirst();
            if (lbl.equals(targetLabel)) return true;
            IrBlock b = byLabel.get(lbl);
            if (b == null) continue;
            for (String succ : successors(b.terminator())) {
                if (visited.add(succ)) work.add(succ);
            }
        }
        return false;
    }

    private static GuardedLoop findGuardedLoop(Cfg cfg, String countParam) {
        IrBlock loop = cfg.loop();
        CondBr cbr = (CondBr) loop.terminator();
        boolean loopsWhenTrue = cbr.trueTarget().equals(loop.label());
        String exitLabel = loopsWhenTrue ? cbr.falseTarget() : cbr.trueTarget();
        for (IrPhi phi : loop.phis()) {
            if (phi.type() != IrType.I32 && phi.type() != IrType.I64) continue;
            boolean startsAtZero = true;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            boolean invalidPhi = false;
            String backVal = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (backVal == null || backVal.equals(v.name()))) {
                        backVal = v.name();
                    } else {
                        invalidPhi = true;
                        break;
                    }
                } else {
                    hasNonSelf = true;
                    if (!isIntConst(inc.value(), 0L)) {
                        startsAtZero = false;
                        break;
                    }
                }
            }
            if (invalidPhi || !hasNonSelf || !hasSelf || !startsAtZero || backVal == null || backVal.equals(phi.dest())) {
                continue;
            }
            int stepCount = 0;
            boolean validBound = false;
            int constTripCount = -1;
            for (IrInst inst : loop.instructions()) {
                if (inst instanceof BinOp b && b.dest().equals(backVal)) {
                    if (b.op().equals("add") && b.type() == phi.type()
                            && ((isVar(b.lhs(), phi.dest()) && isIntConst(b.rhs(), 1L))
                            || (isIntConst(b.lhs(), 1L) && isVar(b.rhs(), phi.dest())))) {
                        stepCount++;
                    } else {
                        stepCount = 2;
                    }
                }
                if (inst instanceof ICmp cmp && cmp.type() == phi.type() && isVar(cbr.cond(), cmp.dest())) {
                    if (isVar(cmp.lhs(), backVal)
                            && cmp.rhs() instanceof Var rv
                            && isSameOrExtOf(cfg, rv.name(), countParam, cmp.type())) {
                        if (loopsWhenTrue && (cmp.pred().equals("slt") || cmp.pred().equals("ult") || cmp.pred().equals("ne"))) {
                            validBound = true;
                        } else if (!loopsWhenTrue && (cmp.pred().equals("eq") || cmp.pred().equals("sge") || cmp.pred().equals("uge"))) {
                            validBound = true;
                        }
                    } else if (isVar(cmp.rhs(), backVal)
                            && cmp.lhs() instanceof Var lv
                            && isSameOrExtOf(cfg, lv.name(), countParam, cmp.type())) {
                        if (loopsWhenTrue && (cmp.pred().equals("sgt") || cmp.pred().equals("ugt") || cmp.pred().equals("ne"))) {
                            validBound = true;
                        } else if (!loopsWhenTrue && (cmp.pred().equals("eq") || cmp.pred().equals("sle") || cmp.pred().equals("ule"))) {
                            validBound = true;
                        }
                    }
                    // Reject constant trip counts that do not match the runtime countParam
                }
            }
            if (stepCount == 1 && validBound) return new GuardedLoop(phi.dest(), exitLabel, constTripCount);
        }
        return null;
    }

    private static boolean hasSafeEntryGuard(Cfg cfg, String countParam) {
        CondBr cbr = (CondBr) cfg.guard().terminator();
        return isPositiveCountGuard(cfg, cbr.cond(), countParam, cfg.loopWhenTrue());
    }

    private static boolean isPositiveCountGuard(Cfg cfg, IrOperand cond, String countParam, boolean loopWhenTrue) {
        if (!(cond instanceof Var cv)) return false;
        ICmp match = null;
        for (IrBlock b : cfg.preGuardBlocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof ICmp cmp && cmp.dest().equals(cv.name())) {
                    if (match != null) return false;
                    match = cmp;
                }
            }
        }
        if (match == null) return false;

        boolean lhsIsCount = match.lhs() instanceof Var lv
                && isSameOrSextOf(cfg.preGuardBlocks(), lv.name(), countParam, match.type());
        boolean rhsIsCount = match.rhs() instanceof Var rv
                && isSameOrSextOf(cfg.preGuardBlocks(), rv.name(), countParam, match.type());
        boolean lhsZero = isIntConst(match.lhs(), 0L);
        boolean rhsZero = isIntConst(match.rhs(), 0L);
        boolean lhsOne = isIntConst(match.lhs(), 1L);
        boolean rhsOne = isIntConst(match.rhs(), 1L);
        String pred = match.pred();

        if (lhsIsCount && rhsZero) {
            return loopWhenTrue ? pred.equals("sgt") : pred.equals("sle");
        }
        if (lhsZero && rhsIsCount) {
            return loopWhenTrue ? pred.equals("slt") : pred.equals("sge");
        }
        if (lhsIsCount && rhsOne) {
            return loopWhenTrue ? pred.equals("sge") : pred.equals("slt");
        }
        if (lhsOne && rhsIsCount) {
            return loopWhenTrue ? pred.equals("sle") : pred.equals("sgt");
        }
        return false;
    }

    private static boolean validateSkipPath(Cfg cfg, boolean isSum, String exitLabel) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        Set<String> trampolineLabels = er.trampolineLabels();
        String retLabel = er.retBlock().label();
        Deque<String> work = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        work.add(cfg.skipSide());
        visited.add(cfg.skipSide());
        while (!work.isEmpty()) {
            String lbl = work.removeFirst();
            if (lbl.equals(cfg.loop().label())) return false;
            if (trampolineLabels.contains(lbl)) return false;
            IrBlock b = cfg.byLabel().get(lbl);
            if (b == null) return false;
            switch (b.terminator()) {
                case Br br -> {
                    if (visited.add(br.target())) work.add(br.target());
                }
                case CondBr cbr -> {
                    if (visited.add(cbr.trueTarget())) work.add(cbr.trueTarget());
                    if (visited.add(cbr.falseTarget())) work.add(cbr.falseTarget());
                }
                case Switch sw -> {
                    if (visited.add(sw.defaultTarget())) work.add(sw.defaultTarget());
                    for (SwitchCase c : sw.cases()) {
                        if (visited.add(c.target())) work.add(c.target());
                    }
                }
                case Unreachable ignored -> {
                    return false;
                }
                case Ret ret -> {
                    if (isSum) {
                        if (!lbl.equals(retLabel)
                                && (ret.type() != IrType.F32 || ret.value() == null || !returnsPositiveZero(b, ret.value()))) {
                            return false;
                        }
                    } else {
                        if (!b.phis().isEmpty() || ret.type() != IrType.VOID || ret.value() != null) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    private static boolean returnsPositiveZero(IrBlock block, IrOperand rv) {
        if (rv instanceof FloatConst fc) {
            return fc.isPositiveZero();
        }
        if (rv instanceof Var v) {
            for (IrPhi phi : block.phis()) {
                if (!phi.dest().equals(v.name())) continue;
                boolean sawIncoming = false;
                for (IrIncoming inc : phi.incomings()) {
                    sawIncoming = true;
                    if (!(inc.value() instanceof FloatConst fc) || !fc.isPositiveZero()) {
                        return false;
                    }
                }
                return sawIncoming;
            }
        }
        return false;
    }

    private static ExitResolution resolveExitBlock(Cfg cfg, String loopLabel, String exitLabel) {
        Set<String> visited = new HashSet<>();
        Set<String> trampolineLabels = new HashSet<>();
        String curLabel = exitLabel;
        String lastPred = loopLabel;
        while (true) {
            if (!visited.add(curLabel)) return null;
            IrBlock cur = cfg.byLabel().get(curLabel);
            if (cur == null) return null;
            if (cur.instructions().isEmpty() && cur.phis().isEmpty() && cur.terminator() instanceof Br(String target)) {
                trampolineLabels.add(curLabel);
                lastPred = curLabel;
                curLabel = target;
                continue;
            }
            return new ExitResolution(cur, lastPred, trampolineLabels);
        }
    }

    private static boolean isCleanVoidExit(Cfg cfg, String exitLabel) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        IrBlock exit = er.retBlock();
        if (!exit.instructions().isEmpty() || !exit.phis().isEmpty()) return false;
        return exit.terminator() instanceof Ret(IrType type, IrOperand value) && type == IrType.VOID && value == null;
    }

    private static boolean validateI32SkipPath(Cfg cfg, boolean isSum, String exitLabel) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        Set<String> trampolineLabels = er.trampolineLabels();
        String retLabel = er.retBlock().label();
        Deque<String> work = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        work.add(cfg.skipSide());
        visited.add(cfg.skipSide());
        while (!work.isEmpty()) {
            String lbl = work.removeFirst();
            if (lbl.equals(cfg.loop().label())) return false;
            if (trampolineLabels.contains(lbl)) return false;
            IrBlock b = cfg.byLabel().get(lbl);
            if (b == null) return false;
            switch (b.terminator()) {
                case Br br -> {
                    if (visited.add(br.target())) work.add(br.target());
                }
                case CondBr cbr -> {
                    if (visited.add(cbr.trueTarget())) work.add(cbr.trueTarget());
                    if (visited.add(cbr.falseTarget())) work.add(cbr.falseTarget());
                }
                case Switch sw -> {
                    if (visited.add(sw.defaultTarget())) work.add(sw.defaultTarget());
                    for (SwitchCase c : sw.cases()) {
                        if (visited.add(c.target())) work.add(c.target());
                    }
                }
                case Unreachable ignored -> {
                    return false;
                }
                case Ret ret -> {
                    if (isSum && !lbl.equals(retLabel)
                            && (ret.type() != IrType.I32 || ret.value() == null || !returnsIntZero(b, ret.value()))) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean returnsIntZero(IrBlock block, IrOperand rv) {
        if (isIntConst(rv, 0L)) return true;
        if (rv instanceof Var v) {
            for (IrPhi phi : block.phis()) {
                if (!phi.dest().equals(v.name())) continue;
                boolean sawIncoming = false;
                for (IrIncoming inc : phi.incomings()) {
                    sawIncoming = true;
                    if (!isIntConst(inc.value(), 0L)) return false;
                }
                return sawIncoming;
            }
        }
        return false;
    }

    private static boolean exitReturnsI32Accumulator(Cfg cfg, String exitLabel, String addDest) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        IrBlock exit = er.retBlock();
        if (!exit.instructions().isEmpty()) return false;
        if (!(exit.terminator() instanceof Ret(IrType type, IrOperand rv)) || type != IrType.I32 || rv == null) return false;
        boolean skipReachesExit = canReach(cfg.byLabel(), cfg.skipSide(), exit.label());
        if (isVar(rv, addDest)) {
            return !skipReachesExit && exit.phis().isEmpty();
        }
        if (rv instanceof Var v) {
            if (exit.phis().size() != 1) return false;
            IrPhi phi = exit.phis().get(0);
            if (!phi.dest().equals(v.name())) return false;
            boolean sawLoopIncoming = false;
            boolean sawOtherIncoming = false;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(er.lastPred())) {
                    if (!isVar(inc.value(), addDest)) return false;
                    sawLoopIncoming = true;
                } else {
                    if (!isIntConst(inc.value(), 0L)) return false;
                    sawOtherIncoming = true;
                }
            }
            return sawLoopIncoming && (!skipReachesExit || sawOtherIncoming);
        }
        return false;
    }

    private static String resolveByteBaseAndIndex(IrBlock loop, IrOperand addr, List<IrParam> params, String indVar) {
        if (!(addr instanceof Var av)) return null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Gep g && g.dest().equals(av.name())
                    && g.base() instanceof Var bv
                    && g.strideBytes() == 1
                    && isVarOrExt(loop, g.index(), indVar)) {
                for (IrParam p : params) {
                    if (p.name().equals(bv.name()) && p.type() == IrType.PTR) {
                        return p.name();
                    }
                }
            }
        }
        return null;
    }

    private static boolean exitReturnsAccumulator(Cfg cfg, String exitLabel, String faddDest) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        IrBlock exit = er.retBlock();
        if (!exit.instructions().isEmpty()) return false;
        if (!(exit.terminator() instanceof Ret(IrType type, IrOperand rv)) || type != IrType.F32 || rv == null) return false;
        boolean skipReachesExit = canReach(cfg.byLabel(), cfg.skipSide(), exit.label());
        if (isVar(rv, faddDest)) {
            return !skipReachesExit && exit.phis().isEmpty();
        }
        if (rv instanceof Var v) {
            if (exit.phis().size() != 1) return false;
            IrPhi phi = exit.phis().get(0);
            if (!phi.dest().equals(v.name())) return false;
            boolean sawLoopIncoming = false;
            boolean sawOtherIncoming = false;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(er.lastPred())) {
                    if (!isVar(inc.value(), faddDest)) return false;
                    sawLoopIncoming = true;
                } else {
                    if (!(inc.value() instanceof FloatConst fc) || !fc.isPositiveZero()) return false;
                    sawOtherIncoming = true;
                }
            }
            return sawLoopIncoming && (!skipReachesExit || sawOtherIncoming);
        }
        return false;
    }

    private static boolean isSameOrSextOf(List<IrBlock> blocks, String varName, String targetParam, IrType expectedType) {
        if (varName.equals(targetParam)) {
            return expectedType == IrType.I32;
        }
        if (expectedType != IrType.I64) {
            return false;
        }
        Cast match = null;
        int defs = 0;
        for (IrBlock block : blocks) {
            for (IrPhi phi : block.phis()) {
                if (phi.dest().equals(varName)) return false;
            }
            for (IrInst inst : block.instructions()) {
                String dest = instDest(inst);
                if (dest == null || !dest.equals(varName)) continue;
                defs++;
                if (inst instanceof Cast c && c.op().equals("sext")
                        && c.srcType() == IrType.I32
                        && c.dstType() == IrType.I64
                        && isVar(c.value(), targetParam)) {
                    match = c;
                } else {
                    return false;
                }
            }
        }
        return defs == 1 && match != null;
    }

    private static boolean isSameOrExtOf(Cfg cfg, String varName, String targetParam, IrType expectedType) {
        if (varName.equals(targetParam)) {
            return expectedType == IrType.I32;
        }
        if (expectedType != IrType.I64) {
            return false;
        }
        Cast match = null;
        int defs = 0;
        for (String lbl : cfg.reachable()) {
            IrBlock block = cfg.byLabel().get(lbl);
            if (block == null) continue;
            for (IrPhi phi : block.phis()) {
                if (phi.dest().equals(varName)) return false;
            }
            for (IrInst inst : block.instructions()) {
                String dest = instDest(inst);
                if (dest == null || !dest.equals(varName)) continue;
                defs++;
                if (inst instanceof Cast c && (c.op().equals("zext") || c.op().equals("sext"))
                        && c.srcType() == IrType.I32
                        && c.dstType() == IrType.I64
                        && isVar(c.value(), targetParam)) {
                    match = c;
                } else {
                    return false;
                }
            }
        }
        return defs == 1 && match != null;
    }

    private static String instDest(IrInst inst) {
        return switch (inst) {
            case BinOp b -> b.dest();
            case FNeg fn -> fn.dest();
            case ICmp c -> c.dest();
            case FCmp c -> c.dest();
            case Cast c -> c.dest();
            case Select s -> s.dest();
            case Freeze f -> f.dest();
            case Alloca a -> a.dest();
            case Gep g -> g.dest();
            case Load ld -> ld.dest();
            case Store ignored -> null;
            case Call c -> c.dest();
        };
    }

    private static boolean usesBaseAndIndex(IrBlock loop, IrOperand addr, String paramName, String indVar) {
        if (!(addr instanceof Var av)) return false;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Gep g && g.dest().equals(av.name())
                    && isVar(g.base(), paramName)
                    && isFloatElementIndex(loop, g, indVar)) {
                return true;
            }
        }
        return false;
    }

    private static String resolveBaseAndIndex(IrBlock loop, IrOperand addr, List<IrParam> params, String indVar) {
        if (!(addr instanceof Var av)) return null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Gep g && g.dest().equals(av.name())
                    && g.base() instanceof Var bv
                    && isFloatElementIndex(loop, g, indVar)) {
                for (IrParam p : params) {
                    if (p.name().equals(bv.name()) && p.type() == IrType.PTR) {
                        return p.name();
                    }
                }
            }
        }
        return null;
    }

    private static boolean isFloatElementIndex(IrBlock loop, Gep g, String indVar) {
        if (g.strideBytes() == Float.BYTES && isVarOrExt(loop, g.index(), indVar)) {
            return true;
        }
        if (g.strideBytes() == 1 && g.index() instanceof Var iv) {
            return isScaledIndexVar(loop, iv.name(), indVar, Float.BYTES);
        }
        return false;
    }

    private static boolean validateF64SkipPath(Cfg cfg, boolean isSum, String exitLabel) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        Set<String> trampolineLabels = er.trampolineLabels();
        String retLabel = er.retBlock().label();
        Deque<String> work = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        work.add(cfg.skipSide());
        visited.add(cfg.skipSide());
        while (!work.isEmpty()) {
            String lbl = work.removeFirst();
            if (lbl.equals(cfg.loop().label())) return false;
            if (trampolineLabels.contains(lbl)) return false;
            IrBlock b = cfg.byLabel().get(lbl);
            if (b == null) return false;
            switch (b.terminator()) {
                case Br br -> {
                    if (visited.add(br.target())) work.add(br.target());
                }
                case CondBr cbr -> {
                    if (visited.add(cbr.trueTarget())) work.add(cbr.trueTarget());
                    if (visited.add(cbr.falseTarget())) work.add(cbr.falseTarget());
                }
                case Switch sw -> {
                    if (visited.add(sw.defaultTarget())) work.add(sw.defaultTarget());
                    for (SwitchCase c : sw.cases()) {
                        if (visited.add(c.target())) work.add(c.target());
                    }
                }
                case Unreachable ignored -> {
                    return false;
                }
                case Ret ret -> {
                    if (isSum) {
                        if (!lbl.equals(retLabel)
                                && (ret.type() != IrType.F64 || ret.value() == null || !returnsPositiveZero(b, ret.value()))) {
                            return false;
                        }
                    } else {
                        if (!b.phis().isEmpty() || ret.type() != IrType.VOID || ret.value() != null) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    private static boolean exitReturnsF64Accumulator(Cfg cfg, String exitLabel, String faddDest) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        IrBlock exit = er.retBlock();
        if (!exit.instructions().isEmpty()) return false;
        if (!(exit.terminator() instanceof Ret(IrType type, IrOperand rv)) || type != IrType.F64 || rv == null) return false;
        boolean skipReachesExit = canReach(cfg.byLabel(), cfg.skipSide(), exit.label());
        if (isVar(rv, faddDest)) {
            return !skipReachesExit && exit.phis().isEmpty();
        }
        if (rv instanceof Var v) {
            if (exit.phis().size() != 1) return false;
            IrPhi phi = exit.phis().get(0);
            if (!phi.dest().equals(v.name())) return false;
            boolean sawLoopIncoming = false;
            boolean sawOtherIncoming = false;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(er.lastPred())) {
                    if (!isVar(inc.value(), faddDest)) return false;
                    sawLoopIncoming = true;
                } else {
                    if (!(inc.value() instanceof FloatConst fc) || !fc.isPositiveZero()) return false;
                    sawOtherIncoming = true;
                }
            }
            return sawLoopIncoming && (!skipReachesExit || sawOtherIncoming);
        }
        return false;
    }

    private static boolean usesDoubleBaseAndIndex(IrBlock loop, IrOperand addr, String paramName, String indVar) {
        if (!(addr instanceof Var av)) return false;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Gep g && g.dest().equals(av.name())
                    && isVar(g.base(), paramName)
                    && isDoubleElementIndex(loop, g, indVar)) {
                return true;
            }
        }
        return false;
    }

    private static String resolveDoubleBaseAndIndex(IrBlock loop, IrOperand addr, List<IrParam> params, String indVar) {
        if (!(addr instanceof Var av)) return null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Gep g && g.dest().equals(av.name())
                    && g.base() instanceof Var bv
                    && isDoubleElementIndex(loop, g, indVar)) {
                for (IrParam p : params) {
                    if (p.name().equals(bv.name()) && p.type() == IrType.PTR) {
                        return p.name();
                    }
                }
            }
        }
        return null;
    }

    private static boolean isDoubleElementIndex(IrBlock loop, Gep g, String indVar) {
        if (g.strideBytes() == Double.BYTES && isVarOrExt(loop, g.index(), indVar)) {
            return true;
        }
        if (g.strideBytes() == 1 && g.index() instanceof Var iv) {
            return isScaledIndexVar(loop, iv.name(), indVar, Double.BYTES);
        }
        return false;
    }

    private static boolean validateI64SkipPath(Cfg cfg, boolean isSum, String exitLabel) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        Set<String> trampolineLabels = er.trampolineLabels();
        String retLabel = er.retBlock().label();
        Deque<String> work = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        work.add(cfg.skipSide());
        visited.add(cfg.skipSide());
        while (!work.isEmpty()) {
            String lbl = work.removeFirst();
            if (lbl.equals(cfg.loop().label())) return false;
            if (trampolineLabels.contains(lbl)) return false;
            IrBlock b = cfg.byLabel().get(lbl);
            if (b == null) return false;
            switch (b.terminator()) {
                case Br br -> {
                    if (visited.add(br.target())) work.add(br.target());
                }
                case CondBr cbr -> {
                    if (visited.add(cbr.trueTarget())) work.add(cbr.trueTarget());
                    if (visited.add(cbr.falseTarget())) work.add(cbr.falseTarget());
                }
                case Switch sw -> {
                    if (visited.add(sw.defaultTarget())) work.add(sw.defaultTarget());
                    for (SwitchCase c : sw.cases()) {
                        if (visited.add(c.target())) work.add(c.target());
                    }
                }
                case Unreachable ignored -> {
                    return false;
                }
                case Ret ret -> {
                    if (isSum && !lbl.equals(retLabel)
                            && (ret.type() != IrType.I64 || ret.value() == null || !returnsIntZero(b, ret.value()))) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean exitReturnsI64Accumulator(Cfg cfg, String exitLabel, String addDest) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        IrBlock exit = er.retBlock();
        if (!exit.instructions().isEmpty()) return false;
        if (!(exit.terminator() instanceof Ret(IrType type, IrOperand rv)) || type != IrType.I64 || rv == null) return false;
        boolean skipReachesExit = canReach(cfg.byLabel(), cfg.skipSide(), exit.label());
        if (isVar(rv, addDest)) {
            return !skipReachesExit && exit.phis().isEmpty();
        }
        if (rv instanceof Var v) {
            if (exit.phis().size() != 1) return false;
            IrPhi phi = exit.phis().get(0);
            if (!phi.dest().equals(v.name())) return false;
            boolean sawLoopIncoming = false;
            boolean sawOtherIncoming = false;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(er.lastPred())) {
                    if (!isVar(inc.value(), addDest)) return false;
                    sawLoopIncoming = true;
                } else {
                    if (!isIntConst(inc.value(), 0L)) return false;
                    sawOtherIncoming = true;
                }
            }
            return sawLoopIncoming && (!skipReachesExit || sawOtherIncoming);
        }
        return false;
    }

    private static boolean usesLongBaseAndIndex(IrBlock loop, IrOperand addr, String paramName, String indVar) {
        if (!(addr instanceof Var av)) return false;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Gep g && g.dest().equals(av.name())
                    && isVar(g.base(), paramName)
                    && isLongElementIndex(loop, g, indVar)) {
                return true;
            }
        }
        return false;
    }

    private static String resolveLongBaseAndIndex(IrBlock loop, IrOperand addr, List<IrParam> params, String indVar) {
        if (!(addr instanceof Var av)) return null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Gep g && g.dest().equals(av.name())
                    && g.base() instanceof Var bv
                    && isLongElementIndex(loop, g, indVar)) {
                for (IrParam p : params) {
                    if (p.name().equals(bv.name()) && p.type() == IrType.PTR) {
                        return p.name();
                    }
                }
            }
        }
        return null;
    }

    private static boolean isLongElementIndex(IrBlock loop, Gep g, String indVar) {
        if (g.strideBytes() == Long.BYTES && isVarOrExt(loop, g.index(), indVar)) {
            return true;
        }
        if (g.strideBytes() == 1 && g.index() instanceof Var iv) {
            return isScaledIndexVar(loop, iv.name(), indVar, Long.BYTES);
        }
        return false;
    }

    private static boolean usesShortBaseAndIndex(IrBlock loop, IrOperand addr, String paramName, String indVar) {
        if (!(addr instanceof Var av)) return false;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Gep g && g.dest().equals(av.name())
                    && isVar(g.base(), paramName)
                    && isShortElementIndex(loop, g, indVar)) {
                return true;
            }
        }
        return false;
    }

    private static String resolveShortBaseAndIndex(IrBlock loop, IrOperand addr, List<IrParam> params, String indVar) {
        if (!(addr instanceof Var av)) return null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Gep g && g.dest().equals(av.name())
                    && g.base() instanceof Var bv
                    && isShortElementIndex(loop, g, indVar)) {
                for (IrParam p : params) {
                    if (p.name().equals(bv.name()) && p.type() == IrType.PTR) {
                        return p.name();
                    }
                }
            }
        }
        return null;
    }

    private static boolean isShortElementIndex(IrBlock loop, Gep g, String indVar) {
        if (g.strideBytes() == Short.BYTES && isVarOrExt(loop, g.index(), indVar)) {
            return true;
        }
        if (g.strideBytes() == 1 && g.index() instanceof Var iv) {
            return isScaledIndexVar(loop, iv.name(), indVar, Short.BYTES);
        }
        return false;
    }

    private static boolean isScaledIndexVar(IrBlock loop, String idxName, String indVar, int scaleBytes) {
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof BinOp b && b.dest().equals(idxName)) {
                if (b.op().equals("mul") && isIntConst(b.rhs(), scaleBytes) && isVarOrExt(loop, b.lhs(), indVar)) {
                    return true;
                }
                if (b.op().equals("mul") && isIntConst(b.lhs(), scaleBytes) && isVarOrExt(loop, b.rhs(), indVar)) {
                    return true;
                }
                if (b.op().equals("shl") && isPowerOfTwo(scaleBytes) && isIntConst(b.rhs(), Integer.numberOfTrailingZeros(scaleBytes))
                        && isVarOrExt(loop, b.lhs(), indVar)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isPowerOfTwo(int v) {
        return v > 0 && (v & (v - 1)) == 0;
    }

    private static boolean isVarOrExt(IrBlock loop, IrOperand op, String indVar) {
        if (!(op instanceof Var v)) return false;
        if (v.name().equals(indVar)) return true;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Cast c && c.dest().equals(v.name())
                    && (c.op().equals("zext") || c.op().equals("sext"))
                    && c.srcType() == IrType.I32
                    && c.dstType() == IrType.I64
                    && isVar(c.value(), indVar)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isIntConst(IrOperand op, long expected) {
        return op instanceof IntConst ic && ic.value() == expected;
    }

    private static boolean isVar(IrOperand op, String name) {
        return op instanceof Var v && v.name().equals(name);
    }

    private record BaseStride(String base, int stride) {}

    private static BaseStride resolveByteBaseAndStride(IrBlock loop, IrOperand addr, List<IrParam> params, String indVar) {
        if (!(addr instanceof Var av)) return null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Gep g && g.dest().equals(av.name()) && g.base() instanceof Var bv) {
                String paramName = null;
                for (IrParam p : params) {
                    if (p.name().equals(bv.name()) && p.type() == IrType.PTR) {
                        paramName = p.name();
                        break;
                    }
                }
                if (paramName == null) continue;
                int stride = resolveConstantIndexStride(loop, g, indVar);
                if (stride > 0) {
                    return new BaseStride(paramName, stride);
                }
            }
        }
        return null;
    }

    private static int resolveConstantIndexStride(IrBlock loop, Gep g, String indVar) {
        if (isVarOrExt(loop, g.index(), indVar)) {
            return g.strideBytes() > 0 ? g.strideBytes() : -1;
        }
        if (g.strideBytes() == 1 && g.index() instanceof Var iv) {
            for (IrInst inst : loop.instructions()) {
                if (inst instanceof BinOp b && b.dest().equals(iv.name())) {
                    if (b.op().equals("mul")) {
                        if (b.rhs() instanceof IntConst ic && ic.value() > 0 && ic.value() <= Integer.MAX_VALUE && isVarOrExt(loop, b.lhs(), indVar)) {
                            return (int) ic.value();
                        }
                        if (b.lhs() instanceof IntConst ic && ic.value() > 0 && ic.value() <= Integer.MAX_VALUE && isVarOrExt(loop, b.rhs(), indVar)) {
                            return (int) ic.value();
                        }
                    } else if (b.op().equals("shl") && b.rhs() instanceof IntConst ic
                            && ic.value() >= 0 && ic.value() < 30 && isVarOrExt(loop, b.lhs(), indVar)) {
                        return 1 << (int) ic.value();
                    }
                }
            }
        }
        return -1;
    }

    private static boolean isCastProduct(BinOp b, Map<String, Cast> castByDest) {
        return b.lhs() instanceof Var lv && b.rhs() instanceof Var rv
                && castByDest.containsKey(lv.name()) && castByDest.containsKey(rv.name());
    }

    private static boolean isMinMaxSelect(IrOperand lhs, IrOperand rhs, String pred,
                                          IrOperand tVal, IrOperand fVal,
                                          String accName, String elemName, boolean isMin) {
        boolean cmpAccElem = isVar(lhs, accName) && isVar(rhs, elemName);
        boolean cmpElemAcc = isVar(lhs, elemName) && isVar(rhs, accName);
        if (!cmpAccElem && !cmpElemAcc) return false;
        boolean less = pred.equals("slt") || pred.equals("sle");
        boolean greater = pred.equals("sgt") || pred.equals("sge");
        if (!less && !greater) return false;
        if (isMin) {
            if ((less && cmpAccElem) || (greater && cmpElemAcc)) {
                return isVar(tVal, accName) && isVar(fVal, elemName);
            }
            return isVar(tVal, elemName) && isVar(fVal, accName);
        } else {
            if ((greater && cmpAccElem) || (less && cmpElemAcc)) {
                return isVar(tVal, accName) && isVar(fVal, elemName);
            }
            return isVar(tVal, elemName) && isVar(fVal, accName);
        }
    }

    private static boolean isFloatMinMaxSelect(IrOperand lhs, IrOperand rhs, String pred,
                                               IrOperand tVal, IrOperand fVal,
                                               String accName, String elemName, boolean isMin) {
        boolean cmpAccElem = isVar(lhs, accName) && isVar(rhs, elemName);
        boolean cmpElemAcc = isVar(lhs, elemName) && isVar(rhs, accName);
        if (!cmpAccElem && !cmpElemAcc) return false;
        boolean less = pred.equals("olt") || pred.equals("ole") || pred.equals("ult") || pred.equals("ule");
        boolean greater = pred.equals("ogt") || pred.equals("oge") || pred.equals("ugt") || pred.equals("uge");
        if (!less && !greater) return false;
        if (isMin) {
            if ((less && cmpAccElem) || (greater && cmpElemAcc)) {
                return isVar(tVal, accName) && isVar(fVal, elemName);
            }
            return isVar(tVal, elemName) && isVar(fVal, accName);
        } else {
            if ((greater && cmpAccElem) || (less && cmpElemAcc)) {
                return isVar(tVal, accName) && isVar(fVal, elemName);
            }
            return isVar(tVal, elemName) && isVar(fVal, accName);
        }
    }

    private static boolean exitReturnsI32ParamOrAcc(Cfg cfg, String exitLabel, String addDest, String biasParam) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        IrBlock exit = er.retBlock();
        if (!exit.instructions().isEmpty()) return false;
        if (!(exit.terminator() instanceof Ret(IrType type, IrOperand rv)) || type != IrType.I32 || rv == null) return false;
        boolean skipReachesExit = canReach(cfg.byLabel(), cfg.skipSide(), exit.label());
        if (isVar(rv, addDest)) {
            return !skipReachesExit && exit.phis().isEmpty();
        }
        if (rv instanceof Var v) {
            if (exit.phis().size() != 1) return false;
            IrPhi phi = exit.phis().get(0);
            if (!phi.dest().equals(v.name())) return false;
            boolean sawLoopIncoming = false;
            boolean sawOtherIncoming = false;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(er.lastPred())) {
                    if (!isVar(inc.value(), addDest)) return false;
                    sawLoopIncoming = true;
                } else {
                    if (!isVar(inc.value(), biasParam)) return false;
                    sawOtherIncoming = true;
                }
            }
            return sawLoopIncoming && (!skipReachesExit || sawOtherIncoming);
        }
        return false;
    }

    private static boolean validateI32BiasSkipPath(Cfg cfg, String exitLabel, String biasParam) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        Set<String> trampolineLabels = er.trampolineLabels();
        String retLabel = er.retBlock().label();
        Deque<String> work = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        work.add(cfg.skipSide());
        visited.add(cfg.skipSide());
        while (!work.isEmpty()) {
            String lbl = work.removeFirst();
            if (lbl.equals(cfg.loop().label()) || trampolineLabels.contains(lbl)) return false;
            IrBlock b = cfg.byLabel().get(lbl);
            if (b == null) return false;
            switch (b.terminator()) {
                case Br br -> {
                    if (visited.add(br.target())) work.add(br.target());
                }
                case CondBr cbr -> {
                    if (visited.add(cbr.trueTarget())) work.add(cbr.trueTarget());
                    if (visited.add(cbr.falseTarget())) work.add(cbr.falseTarget());
                }
                case Switch sw -> {
                    if (visited.add(sw.defaultTarget())) work.add(sw.defaultTarget());
                    for (SwitchCase c : sw.cases()) {
                        if (visited.add(c.target())) work.add(c.target());
                    }
                }
                case Unreachable ignored -> {
                    return false;
                }
                case Ret ret -> {
                    if (!lbl.equals(retLabel)
                            && (ret.type() != IrType.I32 || ret.value() == null || !isVar(ret.value(), biasParam))) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean exitReturnsI32AccumulatorWithSeed(Cfg cfg, String exitLabel, String dest, long seed) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        IrBlock exit = er.retBlock();
        if (!exit.instructions().isEmpty()) return false;
        if (!(exit.terminator() instanceof Ret(IrType type, IrOperand rv)) || type != IrType.I32 || rv == null) return false;
        boolean skipReachesExit = canReach(cfg.byLabel(), cfg.skipSide(), exit.label());
        if (isVar(rv, dest)) {
            return !skipReachesExit && exit.phis().isEmpty();
        }
        if (rv instanceof Var v) {
            if (exit.phis().size() != 1) return false;
            IrPhi phi = exit.phis().get(0);
            if (!phi.dest().equals(v.name())) return false;
            boolean sawLoopIncoming = false;
            boolean sawOtherIncoming = false;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(er.lastPred())) {
                    if (!isVar(inc.value(), dest)) return false;
                    sawLoopIncoming = true;
                } else {
                    if (!(inc.value() instanceof IntConst ic)
                            || IrType.I32.narrowSigned(ic.value()) != IrType.I32.narrowSigned(seed)) return false;
                    sawOtherIncoming = true;
                }
            }
            return sawLoopIncoming && (!skipReachesExit || sawOtherIncoming);
        }
        return false;
    }

    private static boolean validateI32SeedSkipPath(Cfg cfg, String exitLabel, long seed) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        Set<String> trampolineLabels = er.trampolineLabels();
        String retLabel = er.retBlock().label();
        Deque<String> work = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        work.add(cfg.skipSide());
        visited.add(cfg.skipSide());
        while (!work.isEmpty()) {
            String lbl = work.removeFirst();
            if (lbl.equals(cfg.loop().label()) || trampolineLabels.contains(lbl)) return false;
            IrBlock b = cfg.byLabel().get(lbl);
            if (b == null) return false;
            switch (b.terminator()) {
                case Br br -> {
                    if (visited.add(br.target())) work.add(br.target());
                }
                case CondBr cbr -> {
                    if (visited.add(cbr.trueTarget())) work.add(cbr.trueTarget());
                    if (visited.add(cbr.falseTarget())) work.add(cbr.falseTarget());
                }
                case Switch sw -> {
                    if (visited.add(sw.defaultTarget())) work.add(sw.defaultTarget());
                    for (SwitchCase c : sw.cases()) {
                        if (visited.add(c.target())) work.add(c.target());
                    }
                }
                case Unreachable ignored -> {
                    return false;
                }
                case Ret ret -> {
                    if (!lbl.equals(retLabel)) {
                        if (ret.type() != IrType.I32 || !(ret.value() instanceof IntConst ic)
                                || IrType.I32.narrowSigned(ic.value()) != IrType.I32.narrowSigned(seed)) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    private static boolean exitReturnsF32AccumulatorWithSeed(Cfg cfg, String exitLabel, String dest, double seed) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        IrBlock exit = er.retBlock();
        if (!exit.instructions().isEmpty()) return false;
        if (!(exit.terminator() instanceof Ret(IrType type, IrOperand rv)) || type != IrType.F32 || rv == null) return false;
        boolean skipReachesExit = canReach(cfg.byLabel(), cfg.skipSide(), exit.label());
        if (isVar(rv, dest)) {
            return !skipReachesExit && exit.phis().isEmpty();
        }
        if (rv instanceof Var v) {
            if (exit.phis().size() != 1) return false;
            IrPhi phi = exit.phis().get(0);
            if (!phi.dest().equals(v.name())) return false;
            boolean sawLoopIncoming = false;
            boolean sawOtherIncoming = false;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(er.lastPred())) {
                    if (!isVar(inc.value(), dest)) return false;
                    sawLoopIncoming = true;
                } else {
                    if (!(inc.value() instanceof FloatConst fc)
                            || Double.doubleToRawLongBits(fc.value()) != Double.doubleToRawLongBits(seed)) {
                        return false;
                    }
                    sawOtherIncoming = true;
                }
            }
            return sawLoopIncoming && (!skipReachesExit || sawOtherIncoming);
        }
        return false;
    }

    private static boolean validateF32SeedSkipPath(Cfg cfg, String exitLabel, double seed) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        Set<String> trampolineLabels = er.trampolineLabels();
        String retLabel = er.retBlock().label();
        Deque<String> work = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        work.add(cfg.skipSide());
        visited.add(cfg.skipSide());
        while (!work.isEmpty()) {
            String lbl = work.removeFirst();
            if (lbl.equals(cfg.loop().label()) || trampolineLabels.contains(lbl)) return false;
            IrBlock b = cfg.byLabel().get(lbl);
            if (b == null) return false;
            switch (b.terminator()) {
                case Br br -> {
                    if (visited.add(br.target())) work.add(br.target());
                }
                case CondBr cbr -> {
                    if (visited.add(cbr.trueTarget())) work.add(cbr.trueTarget());
                    if (visited.add(cbr.falseTarget())) work.add(cbr.falseTarget());
                }
                case Switch sw -> {
                    if (visited.add(sw.defaultTarget())) work.add(sw.defaultTarget());
                    for (SwitchCase c : sw.cases()) {
                        if (visited.add(c.target())) work.add(c.target());
                    }
                }
                case Unreachable ignored -> {
                    return false;
                }
                case Ret ret -> {
                    if (!lbl.equals(retLabel)
                            && (ret.type() != IrType.F32 || !(ret.value() instanceof FloatConst fc)
                            || Double.doubleToRawLongBits(fc.value()) != Double.doubleToRawLongBits(seed))) {
                        return false;
                    }
                }
            }
        }
        return true;
    }



    private record AccessDesc(String baseParam, int strideKind, int constStride, int strideParamIndex, int constOffset, String idxBaseParam) {}

    private static AccessDesc resolveAccessDesc(IrBlock loop, IrOperand addr, IrFunction fn, String indVar, int elemBytes) {
        String unitBase = resolveBaseAndIndexForStride(loop, addr, fn, indVar, elemBytes);
        if (unitBase != null) {
            return new AccessDesc(unitBase, intrinsic.vector.ExprNode.STRIDE_UNIT, 1, -1, 0, null);
        }
        if (!(addr instanceof Var av)) return null;
        Gep gep = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Gep g && g.dest().equals(av.name())) {
                gep = g;
                break;
            }
        }
        if (gep == null || !(gep.base() instanceof Var bv)) return null;
        String baseParam = null;
        for (IrParam p : fn.params()) {
            if (p.name().equals(bv.name()) && p.type() == IrType.PTR) {
                baseParam = p.name();
                break;
            }
        }
        if (baseParam == null) return null;

        // Check indirect gather: base + sext/zext(load i32 (idxBase + i * 4)) * elemBytes
        if (gep.strideBytes() == elemBytes) {
            String idxBase = matchGatherIndexBase(loop, gep.index(), fn, indVar);
            if (idxBase != null) {
                return new AccessDesc(baseParam, intrinsic.vector.ExprNode.STRIDE_GATHER, 0, -1, 0, idxBase);
            }
            // Check affine element index: i * stride + constOffset
            int[] affine = matchAffineIndex(loop, gep.index(), fn, indVar);
            if (affine != null) {
                if (affine[1] < 0 && affine[0] == 1 && affine[2] == 0) {
                    return new AccessDesc(baseParam, intrinsic.vector.ExprNode.STRIDE_UNIT, 1, -1, 0, null);
                }
                return new AccessDesc(baseParam, intrinsic.vector.ExprNode.STRIDE_AFFINE, affine[0], affine[1], affine[2], null);
            }
        }
        // Handle gep with constant struct stride: strideBytes == k * elemBytes
        if (gep.strideBytes() > elemBytes && gep.strideBytes() % elemBytes == 0 && isVarOrExt(loop, gep.index(), indVar)) {
            int k = gep.strideBytes() / elemBytes;
            return new AccessDesc(baseParam, intrinsic.vector.ExprNode.STRIDE_AFFINE, k, -1, 0, null);
        }
        return null;
    }

    private static String matchGatherIndexBase(IrBlock loop, IrOperand indexOp, IrFunction fn, String indVar) {
        IrOperand cur = unwrapCast(loop, indexOp);
        if (!(cur instanceof Var cv)) return null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Load ld && ld.dest().equals(cv.name()) && ld.isPlain() && ld.type() == IrType.I32) {
                return resolveBaseAndIndexForStride(loop, ld.addr(), fn, indVar, 4);
            }
        }
        return null;
    }

    private static IrOperand unwrapCast(IrBlock loop, IrOperand op) {
        IrOperand cur = op;
        for (int depth = 0; depth < 4; depth++) {
            if (!(cur instanceof Var cv)) break;
            Cast found = null;
            for (IrInst inst : loop.instructions()) {
                if (inst instanceof Cast c && c.dest().equals(cv.name())
                        && ("sext".equals(c.op()) || "zext".equals(c.op()))) {
                    found = c;
                    break;
                }
            }
            if (found == null) break;
            cur = found.value();
        }
        return cur;
    }

    // Returns {constStride, strideParamIndex, constOffset} or null
    private static int[] matchAffineIndex(IrBlock loop, IrOperand indexOp, IrFunction fn, String indVar) {
        IrOperand cur = unwrapCast(loop, indexOp);
        if (!(cur instanceof Var cv)) return null;
        if (cv.name().equals(indVar)) {
            return new int[]{1, -1, 0};
        }
        BinOp def = findBinOp(loop, cv.name());
        if (def == null) return null;
        if ("add".equals(def.op())) {
            if (def.rhs() instanceof IntConst rc) {
                if (rc.value() < Integer.MIN_VALUE || rc.value() > Integer.MAX_VALUE) return null;
                int[] inner = matchMulOrInd(loop, def.lhs(), fn, indVar);
                if (inner != null) {
                    inner[2] = (int) rc.value();
                    return inner;
                }
            }
            if (def.lhs() instanceof IntConst lc) {
                if (lc.value() < Integer.MIN_VALUE || lc.value() > Integer.MAX_VALUE) return null;
                int[] inner = matchMulOrInd(loop, def.rhs(), fn, indVar);
                if (inner != null) {
                    inner[2] = (int) lc.value();
                    return inner;
                }
            }
        }
        return matchMulOrInd(loop, cur, fn, indVar);
    }

    private static int[] matchMulOrInd(IrBlock loop, IrOperand op, IrFunction fn, String indVar) {
        IrOperand cur = unwrapCast(loop, op);
        if (!(cur instanceof Var cv)) return null;
        if (cv.name().equals(indVar)) {
            return new int[]{1, -1, 0};
        }
        BinOp def = findBinOp(loop, cv.name());
        if (def == null) return null;
        if ("mul".equals(def.op())) {
            IrOperand a = unwrapCast(loop, def.lhs());
            IrOperand b = unwrapCast(loop, def.rhs());
            if (isVar(a, indVar)) {
                return strideFromOperand(b, fn);
            }
            if (isVar(b, indVar)) {
                return strideFromOperand(a, fn);
            }
            return null;
        }
        if ("shl".equals(def.op())) {
            IrOperand a = unwrapCast(loop, def.lhs());
            IrOperand b = def.rhs();
            if (isVar(a, indVar) && b instanceof IntConst ic) {
                long shift = ic.value();
                int bitWidth = def.type().bitWidth;
                if (shift >= 0 && shift < bitWidth - 1) {
                    long stride = 1L << shift;
                    if (stride <= Integer.MAX_VALUE) {
                        return new int[]{(int) stride, -1, 0};
                    }
                }
            }
        }
        return null;
    }

    private static int[] strideFromOperand(IrOperand op, IrFunction fn) {
        if (op instanceof IntConst ic) {
            if (ic.value() < Integer.MIN_VALUE || ic.value() > Integer.MAX_VALUE) return null;
            return new int[]{(int) ic.value(), -1, 0};
        }
        if (op instanceof Var v) {
            for (int pi = 0; pi < fn.params().size(); pi++) {
                IrParam p = fn.params().get(pi);
                if (p.name().equals(v.name()) && p.type() == IrType.I32) {
                    return new int[]{1, pi, 0};
                }
            }
        }
        return null;
    }

    private static BinOp findBinOp(IrBlock loop, String dest) {
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof BinOp b && b.dest().equals(dest)) {
                return b;
            }
        }
        return null;
    }

    private static String resolveBaseAndIndexForStride(IrBlock loop, IrOperand addr, IrFunction fn, String indVar, int strideBytes) {
        if (!(addr instanceof Var av)) return null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Gep g && g.dest().equals(av.name())
                    && g.base() instanceof Var bv
                    && isElementIndexForStride(loop, g, indVar, strideBytes)) {
                for (IrParam p : fn.params()) {
                    if (p.name().equals(bv.name()) && p.type() == IrType.PTR) {
                        return p.name();
                    }
                }
            }
        }
        return null;
    }

    private static boolean isElementIndexForStride(IrBlock loop, Gep g, String indVar, int strideBytes) {
        if (g.strideBytes() == strideBytes && isVarOrExt(loop, g.index(), indVar)) {
            return true;
        }
        if (g.strideBytes() == 1 && g.index() instanceof Var iv) {
            return isScaledIndexVar(loop, iv.name(), indVar, strideBytes);
        }
        return false;
    }

    private static Class<?> loadClass(String name) throws ClassNotFoundException {
        ClassLoader cl = HyperLane.class.getClassLoader();
        if (cl == null) {
            cl = ClassLoader.getSystemClassLoader();
        }
        return Class.forName(name, false, cl);
    }

    private static Object newScalarBinding(Class<?> sbClass, int kind, int paramIndex, long constBits) throws Throwable {
        return sbClass.getConstructor(int.class, int.class, long.class).newInstance(kind, paramIndex, constBits);
    }

    private static Object exprLoad(Class<?> exprClass, int inputIndex) throws Throwable {
        return exprClass.getMethod("load", int.class).invoke(null, inputIndex);
    }

    private static Object exprScalar(Class<?> exprClass, int scalarSlotIndex) throws Throwable {
        return exprClass.getMethod("scalar", int.class).invoke(null, scalarSlotIndex);
    }

    private static Object exprBinary(Class<?> exprClass, int op, Object a, Object b) throws Throwable {
        return exprClass.getMethod("binary", int.class, exprClass, exprClass).invoke(null, op, a, b);
    }

    private static Object exprUnary(Class<?> exprClass, int op, Object a) throws Throwable {
        return exprClass.getMethod("unary", int.class, exprClass).invoke(null, op, a);
    }

    private static Object exprFma(Class<?> exprClass, Object a, Object b, Object c) throws Throwable {
        return exprClass.getMethod("fma", exprClass, exprClass, exprClass).invoke(null, a, b, c);
    }

    private static Object exprLoadStrided(Class<?> exprClass, int inputIndex, int constStride, int strideParamIndex, int constOffset) throws Throwable {
        return exprClass.getMethod("loadStrided", int.class, int.class, int.class, int.class)
                .invoke(null, inputIndex, constStride, strideParamIndex, constOffset);
    }

    private static Object exprGather(Class<?> exprClass, int tableInputIndex, int indexInputIndex) throws Throwable {
        return exprClass.getMethod("gather", int.class, int.class)
                .invoke(null, tableInputIndex, indexInputIndex);
    }

    private static Object cloneExprAsUnitStride(Object node, Class<?> exprClass,
                                                java.util.IdentityHashMap<Object, Object> memo) throws Throwable {
        if (node == null) return null;
        Object existing = memo.get(node);
        if (existing != null) return existing;
        Class<?> c = node.getClass();
        Object copy;
        if (c.getField("isLoad").getBoolean(node)) {
            int inIdx = c.getField("inputIndex").getInt(node);
            int sKind = c.getField("strideKind").getInt(node);
            int cStride = c.getField("constStride").getInt(node);
            int sParam = c.getField("strideParamIndex").getInt(node);
            int cOff = c.getField("constOffset").getInt(node);
            int effStride = (sKind == intrinsic.vector.ExprNode.STRIDE_AFFINE && sParam >= 0) ? 1 : cStride;
            if (sKind == intrinsic.vector.ExprNode.STRIDE_AFFINE && (effStride != 1 || cOff != 0)) {
                copy = exprClass.getMethod("loadStrided", int.class, int.class, int.class, int.class)
                        .invoke(null, inIdx, effStride, -1, cOff);
            } else {
                copy = exprLoad(exprClass, inIdx);
            }
        } else if (c.getField("isScalar").getBoolean(node)) {
            copy = exprScalar(exprClass, c.getField("scalarSlotIndex").getInt(node));
        } else if (c.getField("isConst").getBoolean(node)) {
            copy = exprClass.getMethod("constant", long.class).invoke(null, c.getField("constBits").getLong(node));
        } else if (c.getField("isCmp").getBoolean(node)) {
            Object ca = cloneExprAsUnitStride(c.getField("a").get(node), exprClass, memo);
            Object cb = cloneExprAsUnitStride(c.getField("b").get(node), exprClass, memo);
            copy = exprCmp(exprClass, c.getField("predTag").getInt(node), ca, cb);
        } else if (c.getField("isSelect").getBoolean(node)) {
            Object ca = cloneExprAsUnitStride(c.getField("a").get(node), exprClass, memo);
            Object cb = cloneExprAsUnitStride(c.getField("b").get(node), exprClass, memo);
            Object cc = cloneExprAsUnitStride(c.getField("c").get(node), exprClass, memo);
            copy = exprSelect(exprClass, ca, cb, cc);
        } else {
            int op = c.getField("op").getInt(node);
            Object ca = cloneExprAsUnitStride(c.getField("a").get(node), exprClass, memo);
            Object cb = cloneExprAsUnitStride(c.getField("b").get(node), exprClass, memo);
            Object cc = cloneExprAsUnitStride(c.getField("c").get(node), exprClass, memo);
            if (op == intrinsic.vector.VectorKernelGenerator.EXPR_FMA) {
                copy = exprFma(exprClass, ca, cb, cc);
            } else if (op == intrinsic.vector.VectorKernelGenerator.EXPR_SQRT || op == intrinsic.vector.VectorKernelGenerator.EXPR_ABS) {
                copy = exprUnary(exprClass, op, ca);
            } else {
                copy = exprBinary(exprClass, op, ca, cb);
            }
        }
        memo.put(node, copy);
        return copy;
    }

    private static boolean allIntsEqualOne(int[] values) {
        for (int v : values) {
            if (v != 1) return false;
        }
        return true;
    }

    private static boolean isOne(int v) {
        return v == 1;
    }

    private static boolean isNonPositiveStride(int v) {
        return v <= 0;
    }

    private static Object exprCmp(Class<?> exprClass, int predTag, Object a, Object b) throws Throwable {
        return exprClass.getMethod("cmp", int.class, exprClass, exprClass).invoke(null, predTag, a, b);
    }

    private static Object exprSelect(Class<?> exprClass, Object cond, Object trueExpr, Object falseExpr) throws Throwable {
        return exprClass.getMethod("select", exprClass, exprClass, exprClass).invoke(null, cond, trueExpr, falseExpr);
    }

    private static int mapFCmpPred(String pred, boolean[] swapOut) {
        swapOut[0] = false;
        if ("oeq".equals(pred)) return intrinsic.vector.ExprNode.CMP_EQ;
        if ("ogt".equals(pred)) return intrinsic.vector.ExprNode.CMP_GT;
        if ("oge".equals(pred)) return intrinsic.vector.ExprNode.CMP_GE;
        if ("olt".equals(pred)) return intrinsic.vector.ExprNode.CMP_LT;
        if ("ole".equals(pred)) return intrinsic.vector.ExprNode.CMP_LE;
        if ("une".equals(pred)) return intrinsic.vector.ExprNode.CMP_NE;
        // Invert ordered predicate by swapping select branches for exact NaN semantics
        if ("ugt".equals(pred)) { swapOut[0] = true; return intrinsic.vector.ExprNode.CMP_LE; }
        if ("uge".equals(pred)) { swapOut[0] = true; return intrinsic.vector.ExprNode.CMP_LT; }
        if ("ult".equals(pred)) { swapOut[0] = true; return intrinsic.vector.ExprNode.CMP_GE; }
        if ("ule".equals(pred)) { swapOut[0] = true; return intrinsic.vector.ExprNode.CMP_GT; }
        return -1;
    }

    private static int mapICmpPred(String pred) {
        if ("eq".equals(pred)) return intrinsic.vector.ExprNode.CMP_EQ;
        if ("ne".equals(pred)) return intrinsic.vector.ExprNode.CMP_NE;
        if ("sgt".equals(pred)) return intrinsic.vector.ExprNode.CMP_GT;
        if ("sge".equals(pred)) return intrinsic.vector.ExprNode.CMP_GE;
        if ("slt".equals(pred)) return intrinsic.vector.ExprNode.CMP_LT;
        if ("sle".equals(pred)) return intrinsic.vector.ExprNode.CMP_LE;
        if ("ugt".equals(pred)) return intrinsic.vector.ExprNode.CMP_UGT;
        if ("uge".equals(pred)) return intrinsic.vector.ExprNode.CMP_UGE;
        if ("ult".equals(pred)) return intrinsic.vector.ExprNode.CMP_ULT;
        if ("ule".equals(pred)) return intrinsic.vector.ExprNode.CMP_ULE;
        return -1;
    }

    private static boolean isPureSideEffectFree(IrInst inst) {
        if (isTrappingIntDiv(inst)) return false;
        return inst instanceof BinOp
                || inst instanceof Gep
                || inst instanceof Cast
                || inst instanceof ICmp
                || inst instanceof FCmp
                || inst instanceof Select
                || inst instanceof FNeg
                || inst instanceof Freeze;
    }

    private static IrFunction tryIfConvertDiamondLoop(IrFunction fn) {
        Map<String, IrBlock> byLabel = new HashMap<>();
        Map<String, Integer> predCount = new HashMap<>();
        for (IrBlock b : fn.blocks()) {
            byLabel.put(b.label(), b);
        }
        for (IrBlock b : fn.blocks()) {
            IrTerminator term = b.terminator();
            if (term instanceof Br br) {
                predCount.merge(br.target(), 1, Integer::sum);
            } else if (term instanceof CondBr cbr) {
                predCount.merge(cbr.trueTarget(), 1, Integer::sum);
                if (!cbr.falseTarget().equals(cbr.trueTarget())) {
                    predCount.merge(cbr.falseTarget(), 1, Integer::sum);
                }
            } else if (term instanceof Switch sw) {
                Set<String> seen = new HashSet<>();
                if (seen.add(sw.defaultTarget())) {
                    predCount.merge(sw.defaultTarget(), 1, Integer::sum);
                }
                for (SwitchCase sc : sw.cases()) {
                    if (seen.add(sc.target())) {
                        predCount.merge(sc.target(), 1, Integer::sum);
                    }
                }
            }
        }
        for (IrBlock header : fn.blocks()) {
            if (!(header.terminator() instanceof CondBr hbr)) continue;
            if (!(hbr.cond() instanceof Var condVar)) continue;
            String trueLbl = hbr.trueTarget();
            String falseLbl = hbr.falseTarget();
            if (trueLbl.equals(falseLbl)) continue;

            IrBlock tBlk = byLabel.get(trueLbl);
            IrBlock fBlk = byLabel.get(falseLbl);
            if (tBlk == null || fBlk == null) continue;

            IrBlock thenBlk = null;
            IrBlock elseBlk = null;
            IrBlock mergeBlk = null;
            String truePred = null;
            String falsePred = null;

            if (tBlk.phis().isEmpty() && fBlk.phis().isEmpty()
                    && tBlk.terminator() instanceof Br tBr
                    && fBlk.terminator() instanceof Br fBr
                    && tBr.target().equals(fBr.target())) {
                // Full 2-branch diamond: header -> then / else -> merge
                thenBlk = tBlk;
                elseBlk = fBlk;
                mergeBlk = byLabel.get(tBr.target());
                truePred = thenBlk.label();
                falsePred = elseBlk.label();
            } else if (tBlk.phis().isEmpty() && tBlk.terminator() instanceof Br tBr
                    && tBr.target().equals(falseLbl)) {
                // Bypass diamond: header -> then -> merge, header -> merge
                thenBlk = tBlk;
                mergeBlk = fBlk;
                truePred = thenBlk.label();
                falsePred = header.label();
            } else if (fBlk.phis().isEmpty() && fBlk.terminator() instanceof Br fBr
                    && fBr.target().equals(trueLbl)) {
                // Bypass diamond: header -> else -> merge, header -> merge
                elseBlk = fBlk;
                mergeBlk = tBlk;
                truePred = header.label();
                falsePred = elseBlk.label();
            } else {
                continue;
            }

            if (mergeBlk == null || mergeBlk == header || mergeBlk.phis().isEmpty()) continue;
            if (thenBlk != null && predCount.getOrDefault(thenBlk.label(), 0) != 1) continue;
            if (elseBlk != null && predCount.getOrDefault(elseBlk.label(), 0) != 1) continue;
            if (predCount.getOrDefault(mergeBlk.label(), 0) != 2) continue;
            if (!(mergeBlk.terminator() instanceof CondBr mbr)) continue;
            boolean loopsBack = mbr.trueTarget().equals(header.label()) || mbr.falseTarget().equals(header.label());
            if (!loopsBack) continue;

            boolean pure = true;
            if (thenBlk != null) {
                for (IrInst inst : thenBlk.instructions()) {
                    if (!isPureSideEffectFree(inst)) { pure = false; break; }
                }
            }
            if (pure && elseBlk != null) {
                for (IrInst inst : elseBlk.instructions()) {
                    if (!isPureSideEffectFree(inst)) { pure = false; break; }
                }
            }
            if (!pure) continue;

            List<IrInst> mergedInsts = new ArrayList<>(header.instructions());
            if (thenBlk != null) mergedInsts.addAll(thenBlk.instructions());
            if (elseBlk != null) mergedInsts.addAll(elseBlk.instructions());

            boolean phiOk = true;
            for (IrPhi phi : mergeBlk.phis()) {
                if (phi.incomings().size() != 2) { phiOk = false; break; }
                IrOperand trueVal = null;
                IrOperand falseVal = null;
                for (IrIncoming inc : phi.incomings()) {
                    if (inc.predLabel().equals(truePred)) {
                        trueVal = inc.value();
                    } else if (inc.predLabel().equals(falsePred)) {
                        falseVal = inc.value();
                    }
                }
                if (trueVal == null || falseVal == null) { phiOk = false; break; }
                mergedInsts.add(new Select(phi.dest(), phi.type(), condVar, trueVal, falseVal, phi.fastMathFlags()));
            }
            if (!phiOk) continue;

            mergedInsts.addAll(mergeBlk.instructions());

            String mergeLbl = mergeBlk.label();
            List<IrPhi> rewrittenPhis = new ArrayList<>(header.phis().size());
            for (IrPhi phi : header.phis()) {
                List<IrIncoming> incs = new ArrayList<>(phi.incomings().size());
                for (IrIncoming inc : phi.incomings()) {
                    String pred = inc.predLabel().equals(mergeLbl) ? header.label() : inc.predLabel();
                    incs.add(new IrIncoming(inc.value(), pred));
                }
                rewrittenPhis.add(new IrPhi(phi.dest(), phi.type(), incs, phi.fastMathFlags()));
            }

            IrBlock mergedHeader = new IrBlock(header.label(), rewrittenPhis, mergedInsts, mergeBlk.terminator());
            List<IrBlock> newBlocks = new ArrayList<>(fn.blocks().size());
            for (IrBlock b : fn.blocks()) {
                if (b == header) {
                    newBlocks.add(mergedHeader);
                } else if (b == thenBlk || b == elseBlk || b == mergeBlk) {
                } else {
                    boolean changed = false;
                    List<IrPhi> exitPhis = new ArrayList<>(b.phis().size());
                    for (IrPhi phi : b.phis()) {
                        List<IrIncoming> incs = new ArrayList<>(phi.incomings().size());
                        for (IrIncoming inc : phi.incomings()) {
                            if (inc.predLabel().equals(mergeLbl)) {
                                incs.add(new IrIncoming(inc.value(), header.label()));
                                changed = true;
                            } else {
                                incs.add(inc);
                            }
                        }
                        exitPhis.add(changed ? new IrPhi(phi.dest(), phi.type(), incs, phi.fastMathFlags()) : phi);
                    }
                    newBlocks.add(changed ? new IrBlock(b.label(), exitPhis, b.instructions(), b.terminator()) : b);
                }
            }
            return new IrFunction(fn.name(), fn.returnType(), fn.params(), newBlocks);
        }
        return fn;
    }

    private static Object nodeForOperand(
            IrOperand op, IrBlock loop, String indVar, IrType elemType,
            Map<String, Object> valueNodes,
            Map<String, Integer> scalarIndexByName,
            List<Object> scalarBindings,
            Class<?> exprClass,
            Class<?> sbClass) throws Throwable {
        return nodeForOperand(op, loop, indVar, elemType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass,
                Map.of(), null, 0);
    }

    private static Object nodeForOperand(
            IrOperand op, IrBlock loop, String indVar, IrType elemType,
            Map<String, Object> valueNodes,
            Map<String, Integer> scalarIndexByName,
            List<Object> scalarBindings,
            Class<?> exprClass,
            Class<?> sbClass,
            Map<String, IrInst> preheaderDefs,
            List<Var> extraPreheaderScalars,
            int origParamCount) throws Throwable {
        if (op instanceof Var v) {
            Object n = valueNodes.get(v.name());
            if (n != null) return n;
            Integer si = scalarIndexByName.get(v.name());
            if (si != null) {
                return exprScalar(exprClass, si);
            }
            if (extraPreheaderScalars != null && v.type() == elemType && preheaderDefs.containsKey(v.name())) {
                int kind;
                if (elemType == IrType.F32) kind = intrinsic.vector.VectorKernelGenerator.SCALAR_F32_PARAM;
                else if (elemType == IrType.F64) kind = intrinsic.vector.VectorKernelGenerator.SCALAR_F64_PARAM;
                else if (elemType == IrType.I32) kind = intrinsic.vector.VectorKernelGenerator.SCALAR_I32_PARAM;
                else if (elemType == IrType.I64) kind = intrinsic.vector.VectorKernelGenerator.SCALAR_I64_PARAM;
                else return null;
                int paramIndex = origParamCount + extraPreheaderScalars.size();
                extraPreheaderScalars.add(v);
                int newSi = scalarBindings.size();
                scalarIndexByName.put(v.name(), newSi);
                scalarBindings.add(newScalarBinding(sbClass, kind, paramIndex, 0L));
                return exprScalar(exprClass, newSi);
            }
            return null;
        }
        if (op instanceof FloatConst fc) {
            if (elemType == IrType.F32) {
                int bits = Float.floatToRawIntBits((float) fc.value());
                int si = scalarBindings.size();
                scalarBindings.add(newScalarBinding(sbClass, intrinsic.vector.VectorKernelGenerator.SCALAR_F32_CONST, -1, bits));
                return exprScalar(exprClass, si);
            } else if (elemType == IrType.F64) {
                long bits = Double.doubleToRawLongBits(fc.value());
                int si = scalarBindings.size();
                scalarBindings.add(newScalarBinding(sbClass, intrinsic.vector.VectorKernelGenerator.SCALAR_F64_CONST, -1, bits));
                return exprScalar(exprClass, si);
            }
            return null;
        }
        if (op instanceof IntConst ic) {
            if (elemType == IrType.I32) {
                int si = scalarBindings.size();
                scalarBindings.add(newScalarBinding(sbClass, intrinsic.vector.VectorKernelGenerator.SCALAR_I32_CONST, -1, (int) ic.value()));
                return exprScalar(exprClass, si);
            } else if (elemType == IrType.I64) {
                int si = scalarBindings.size();
                scalarBindings.add(newScalarBinding(sbClass, intrinsic.vector.VectorKernelGenerator.SCALAR_I64_CONST, -1, ic.value()));
                return exprScalar(exprClass, si);
            }
            return null;
        }
        return null;
    }

    private static Integer mapBinOp(String op, IrType elemType) {
        if (elemType == IrType.F32 || elemType == IrType.F64) {
            if ("fadd".equals(op)) return intrinsic.vector.VectorKernelGenerator.EXPR_ADD;
            if ("fsub".equals(op)) return intrinsic.vector.VectorKernelGenerator.EXPR_SUB;
            if ("fmul".equals(op)) return intrinsic.vector.VectorKernelGenerator.EXPR_MUL;
            if ("fdiv".equals(op)) return intrinsic.vector.VectorKernelGenerator.EXPR_DIV;
            return null;
        }
        if (elemType == IrType.I32 || elemType == IrType.I64) {
            if ("add".equals(op)) return intrinsic.vector.VectorKernelGenerator.EXPR_ADD;
            if ("sub".equals(op)) return intrinsic.vector.VectorKernelGenerator.EXPR_SUB;
            if ("mul".equals(op)) return intrinsic.vector.VectorKernelGenerator.EXPR_MUL;
            if ("and".equals(op)) return intrinsic.vector.VectorKernelGenerator.EXPR_AND;
            if ("or".equals(op)) return intrinsic.vector.VectorKernelGenerator.EXPR_OR;
            if ("xor".equals(op)) return intrinsic.vector.VectorKernelGenerator.EXPR_XOR;
            return null;
        }
        return null;
    }

    private static boolean isFpMinIntrinsic(String callee, IrType fpType, int fastMathFlags) {
        if (callee == null) return false;
        String suffix;
        if (fpType == IrType.F32) {
            suffix = ".f32";
        } else if (fpType == IrType.F64) {
            suffix = ".f64";
        } else {
            return false;
        }
        if (callee.equals("llvm.minimum" + suffix)) return true;
        if (callee.equals("llvm.minnum" + suffix)
                || callee.equals("llvm.fminimumnum" + suffix)
                || callee.equals("llvm.minimumnum" + suffix)) {
            return FastMath.has(fastMathFlags, FastMath.NNAN);
        }
        return false;
    }

    private static boolean isFpMaxIntrinsic(String callee, IrType fpType, int fastMathFlags) {
        if (callee == null) return false;
        String suffix;
        if (fpType == IrType.F32) {
            suffix = ".f32";
        } else if (fpType == IrType.F64) {
            suffix = ".f64";
        } else {
            return false;
        }
        if (callee.equals("llvm.maximum" + suffix)) return true;
        if (callee.equals("llvm.maxnum" + suffix)
                || callee.equals("llvm.fmaximumnum" + suffix)
                || callee.equals("llvm.maximumnum" + suffix)) {
            return FastMath.has(fastMathFlags, FastMath.NNAN);
        }
        return false;
    }

    private static Object nodeForCall(
            Call c, IrType elemType, IrBlock loop, String indVar,
            Map<String, Object> valueNodes,
            Map<String, Integer> scalarIndexByName,
            List<Object> scalarBindings,
            Class<?> exprClass,
            Class<?> sbClass) throws Throwable {
        String callee = c.callee();
        if (callee == null) return null;
        if (elemType == IrType.F32 || elemType == IrType.F64) {
            String suffix = elemType == IrType.F32 ? ".f32" : ".f64";
            if (callee.equals("llvm.fma" + suffix) || callee.equals("llvm.fmuladd" + suffix)) {
                if (c.args().size() != 3) return null;
                Object a = nodeForOperand(c.args().get(0), loop, indVar, elemType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass);
                Object b = nodeForOperand(c.args().get(1), loop, indVar, elemType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass);
                Object cc = nodeForOperand(c.args().get(2), loop, indVar, elemType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass);
                if (a == null || b == null || cc == null) return null;
                return exprFma(exprClass, a, b, cc);
            }
            if (callee.equals("llvm.sqrt" + suffix)) {
                if (c.args().size() != 1) return null;
                Object a = nodeForOperand(c.args().get(0), loop, indVar, elemType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass);
                if (a == null) return null;
                return exprUnary(exprClass, intrinsic.vector.VectorKernelGenerator.EXPR_SQRT, a);
            }
            if (callee.equals("llvm.fabs" + suffix)) {
                if (c.args().size() != 1) return null;
                Object a = nodeForOperand(c.args().get(0), loop, indVar, elemType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass);
                if (a == null) return null;
                return exprUnary(exprClass, intrinsic.vector.VectorKernelGenerator.EXPR_ABS, a);
            }
            if (isFpMinIntrinsic(callee, elemType, c.fastMathFlags())) {
                if (c.args().size() != 2) return null;
                Object a = nodeForOperand(c.args().get(0), loop, indVar, elemType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass);
                Object b = nodeForOperand(c.args().get(1), loop, indVar, elemType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass);
                if (a == null || b == null) return null;
                return exprBinary(exprClass, intrinsic.vector.VectorKernelGenerator.EXPR_MIN, a, b);
            }
            if (isFpMaxIntrinsic(callee, elemType, c.fastMathFlags())) {
                if (c.args().size() != 2) return null;
                Object a = nodeForOperand(c.args().get(0), loop, indVar, elemType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass);
                Object b = nodeForOperand(c.args().get(1), loop, indVar, elemType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass);
                if (a == null || b == null) return null;
                return exprBinary(exprClass, intrinsic.vector.VectorKernelGenerator.EXPR_MAX, a, b);
            }
        }
        if (elemType == IrType.I32 || elemType == IrType.I64) {
            String suffix = elemType == IrType.I32 ? ".i32" : ".i64";
            if (callee.equals("llvm.smin" + suffix)) {
                if (c.args().size() != 2) return null;
                Object a = nodeForOperand(c.args().get(0), loop, indVar, elemType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass);
                Object b = nodeForOperand(c.args().get(1), loop, indVar, elemType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass);
                if (a == null || b == null) return null;
                return exprBinary(exprClass, intrinsic.vector.VectorKernelGenerator.EXPR_MIN, a, b);
            }
            if (callee.equals("llvm.smax" + suffix)) {
                if (c.args().size() != 2) return null;
                Object a = nodeForOperand(c.args().get(0), loop, indVar, elemType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass);
                Object b = nodeForOperand(c.args().get(1), loop, indVar, elemType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass);
                if (a == null || b == null) return null;
                return exprBinary(exprClass, intrinsic.vector.VectorKernelGenerator.EXPR_MAX, a, b);
            }
            if (callee.equals("llvm.abs" + suffix)) {
                if (c.args().size() < 1) return null;
                Object a = nodeForOperand(c.args().get(0), loop, indVar, elemType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass);
                if (a == null) return null;
                return exprUnary(exprClass, intrinsic.vector.VectorKernelGenerator.EXPR_ABS, a);
            }
        }
        return null;
    }

    private static void collectExprTopo(Object node,
                                        java.util.IdentityHashMap<Object, Boolean> seen,
                                        java.util.ArrayList<Object> out) throws Throwable {
        if (node == null || seen.put(node, Boolean.TRUE) != null) return;
        Class<?> c = node.getClass();
        collectExprTopo(c.getField("a").get(node), seen, out);
        collectExprTopo(c.getField("b").get(node), seen, out);
        collectExprTopo(c.getField("c").get(node), seen, out);
        out.add(node);
    }

    private static boolean exprTreeHasCompareOrSelect(Object node, java.util.Set<Object> seen) throws Throwable {
        if (node == null || !seen.add(node)) return false;
        if (node instanceof intrinsic.vector.ExprNode e) {
            if (e.isCmp || e.isSelect) return true;
            return exprTreeHasCompareOrSelect(e.a, seen)
                    || exprTreeHasCompareOrSelect(e.b, seen)
                    || exprTreeHasCompareOrSelect(e.c, seen);
        }
        Class<?> c = node.getClass();
        if (c.getField("isCmp").getBoolean(node) || c.getField("isSelect").getBoolean(node)) return true;
        return exprTreeHasCompareOrSelect(c.getField("a").get(node), seen)
                || exprTreeHasCompareOrSelect(c.getField("b").get(node), seen)
                || exprTreeHasCompareOrSelect(c.getField("c").get(node), seen);
    }

    private static boolean hasCompareBlendSupport(Object emitter) {
        return !(emitter instanceof intrinsic.vector.VectorKernelGenerator.IntrinsicEmitter ie)
                || ie.hasCompareBlend();
    }

    private static int computeExprDepthOriginal(Object node,
                                                java.util.IdentityHashMap<Object, Integer> memo) throws Throwable {
        if (node == null) return 0;
        Integer cached = memo.get(node);
        if (cached != null) return cached;
        Class<?> c = node.getClass();
        boolean isLoad = c.getField("isLoad").getBoolean(node);
        boolean isScalar = c.getField("isScalar").getBoolean(node);
        boolean isConst = c.getField("isConst").getBoolean(node);
        int d;
        if (isLoad || isScalar || isConst) {
            d = 1;
        } else {
            int da = computeExprDepthOriginal(c.getField("a").get(node), memo);
            int db = computeExprDepthOriginal(c.getField("b").get(node), memo);
            int dc = computeExprDepthOriginal(c.getField("c").get(node), memo);
            int m = da;
            if (db > m) m = db;
            if (dc > m) m = dc;
            d = m + 1;
        }
        memo.put(node, d);
        return d;
    }

    private static int countOps(Object node) throws Throwable {
        java.util.ArrayList<Object> topo = new java.util.ArrayList<>();
        collectExprTopo(node, new java.util.IdentityHashMap<>(), topo);
        int ops = 0;
        for (Object n : topo) {
            Class<?> c = n.getClass();
            boolean isLoad = c.getField("isLoad").getBoolean(n);
            boolean isScalar = c.getField("isScalar").getBoolean(n);
            boolean isConst = c.getField("isConst").getBoolean(n);
            if (isLoad || isScalar || isConst) continue;
            int op = c.getField("op").getInt(n);
            if (op == intrinsic.vector.VectorKernelGenerator.EXPR_FMA) {
                ops += 2;
            } else {
                ops += 1;
            }
        }
        return Math.max(1, ops);
    }

    private static boolean sameExpr(Object x, Object y) throws Throwable {
        if (x == y) return true;
        if (x == null || y == null) return false;
        Class<?> cx = x.getClass();
        Class<?> cy = y.getClass();
        if (cx != cy) return false;
        boolean xLoad = cx.getField("isLoad").getBoolean(x);
        boolean yLoad = cy.getField("isLoad").getBoolean(y);
        boolean xScalar = cx.getField("isScalar").getBoolean(x);
        boolean yScalar = cy.getField("isScalar").getBoolean(y);
        boolean xConst = cx.getField("isConst").getBoolean(x);
        boolean yConst = cy.getField("isConst").getBoolean(y);
        boolean xCmp = cx.getField("isCmp").getBoolean(x);
        boolean yCmp = cy.getField("isCmp").getBoolean(y);
        boolean xSel = cx.getField("isSelect").getBoolean(x);
        boolean ySel = cy.getField("isSelect").getBoolean(y);
        if (xLoad != yLoad || xScalar != yScalar || xConst != yConst || xCmp != yCmp || xSel != ySel) return false;
        if (xLoad) {
            return cx.getField("inputIndex").getInt(x) == cy.getField("inputIndex").getInt(y)
                    && cx.getField("strideKind").getInt(x) == cy.getField("strideKind").getInt(y)
                    && cx.getField("constStride").getInt(x) == cy.getField("constStride").getInt(y)
                    && cx.getField("strideParamIndex").getInt(x) == cy.getField("strideParamIndex").getInt(y)
                    && cx.getField("constOffset").getInt(x) == cy.getField("constOffset").getInt(y)
                    && cx.getField("indexInputIndex").getInt(x) == cy.getField("indexInputIndex").getInt(y);
        }
        if (xScalar) return cx.getField("scalarSlotIndex").getInt(x) == cy.getField("scalarSlotIndex").getInt(y);
        if (xConst) return cx.getField("constBits").getLong(x) == cy.getField("constBits").getLong(y);
        if (xCmp && cx.getField("predTag").getInt(x) != cy.getField("predTag").getInt(y)) return false;
        if (cx.getField("op").getInt(x) != cy.getField("op").getInt(y)) return false;
        return sameExpr(cx.getField("a").get(x), cy.getField("a").get(y))
                && sameExpr(cx.getField("b").get(x), cy.getField("b").get(y))
                && sameExpr(cx.getField("c").get(x), cy.getField("c").get(y));
    }

    private static Object dedupeExpr(Object node,
                                     java.util.IdentityHashMap<Object, Object> canon) throws Throwable {
        if (node == null) return null;
        Object existing = canon.get(node);
        if (existing != null) return existing;
        Class<?> c = node.getClass();
        c.getField("a").set(node, dedupeExpr(c.getField("a").get(node), canon));
        c.getField("b").set(node, dedupeExpr(c.getField("b").get(node), canon));
        c.getField("c").set(node, dedupeExpr(c.getField("c").get(node), canon));
        for (Map.Entry<Object, Object> e : canon.entrySet()) {
            Object other = e.getKey();
            if (sameExpr(node, other)) {
                return other;
            }
        }
        canon.put(node, node);
        return node;
    }

    private static boolean isAssoc(int op) {
        return op == intrinsic.vector.VectorKernelGenerator.EXPR_ADD
                || op == intrinsic.vector.VectorKernelGenerator.EXPR_MUL
                || op == intrinsic.vector.VectorKernelGenerator.EXPR_AND
                || op == intrinsic.vector.VectorKernelGenerator.EXPR_OR
                || op == intrinsic.vector.VectorKernelGenerator.EXPR_XOR;
    }

    private static void flattenAssoc(Object node, int op,
                                     java.util.ArrayList<Object> out) throws Throwable {
        if (node != null) {
            Class<?> c = node.getClass();
            boolean isLoad = c.getField("isLoad").getBoolean(node);
            boolean isScalar = c.getField("isScalar").getBoolean(node);
            boolean isConst = c.getField("isConst").getBoolean(node);
            boolean isCmp = c.getField("isCmp").getBoolean(node);
            boolean isSel = c.getField("isSelect").getBoolean(node);
            int nodeOp = c.getField("op").getInt(node);
            if (!isLoad && !isScalar && !isConst && !isCmp && !isSel && nodeOp == op) {
                flattenAssoc(c.getField("a").get(node), op, out);
                flattenAssoc(c.getField("b").get(node), op, out);
                return;
            }
        }
        if (node != null) {
            out.add(node);
        }
    }

    private static Object buildBalanced(java.util.ArrayList<Object> terms, int lo, int hi, int op, Class<?> exprClass) throws Throwable {
        int n = hi - lo;
        if (n == 1) return terms.get(lo);
        int mid = lo + n / 2;
        Object left = buildBalanced(terms, lo, mid, op, exprClass);
        Object right = buildBalanced(terms, mid, hi, op, exprClass);
        return exprBinary(exprClass, op, left, right);
    }

    private static boolean isMul(Object node) throws Throwable {
        if (node == null) return false;
        Class<?> c = node.getClass();
        boolean isLoad = c.getField("isLoad").getBoolean(node);
        boolean isScalar = c.getField("isScalar").getBoolean(node);
        boolean isConst = c.getField("isConst").getBoolean(node);
        boolean isCmp = c.getField("isCmp").getBoolean(node);
        boolean isSel = c.getField("isSelect").getBoolean(node);
        return !isLoad && !isScalar && !isConst && !isCmp && !isSel && c.getField("op").getInt(node) == intrinsic.vector.VectorKernelGenerator.EXPR_MUL;
    }

    private static Object tryFuseFma(Object node, Class<?> exprClass) throws Throwable {
        if (node == null) return null;
        Class<?> c = node.getClass();
        int op = c.getField("op").getInt(node);
        Object a = c.getField("a").get(node);
        Object b = c.getField("b").get(node);
        if (op == intrinsic.vector.VectorKernelGenerator.EXPR_ADD) {
            if (isMul(a)) {
                return exprFma(exprClass, a.getClass().getField("a").get(a), a.getClass().getField("b").get(a), b);
            }
            if (isMul(b)) {
                return exprFma(exprClass, b.getClass().getField("a").get(b), b.getClass().getField("b").get(b), a);
            }
        }
        return null;
    }

    private static Object balanceExpr(Object node, Class<?> exprClass, boolean allowFma, boolean allowReassoc) throws Throwable {
        return balanceExpr(node, exprClass, allowFma, allowReassoc, new java.util.IdentityHashMap<>());
    }

    private static Object balanceExpr(Object node, Class<?> exprClass, boolean allowFma, boolean allowReassoc,
                                      java.util.IdentityHashMap<Object, Object> memo) throws Throwable {
        if (node == null) return null;
        if (memo.containsKey(node)) return memo.get(node);
        memo.put(node, node);
        Class<?> c = node.getClass();
        c.getField("a").set(node, balanceExpr(c.getField("a").get(node), exprClass, allowFma, allowReassoc, memo));
        c.getField("b").set(node, balanceExpr(c.getField("b").get(node), exprClass, allowFma, allowReassoc, memo));
        c.getField("c").set(node, balanceExpr(c.getField("c").get(node), exprClass, allowFma, allowReassoc, memo));
        boolean isLoad = c.getField("isLoad").getBoolean(node);
        boolean isScalar = c.getField("isScalar").getBoolean(node);
        boolean isConst = c.getField("isConst").getBoolean(node);
        boolean isCmp = c.getField("isCmp").getBoolean(node);
        boolean isSel = c.getField("isSelect").getBoolean(node);
        int op = c.getField("op").getInt(node);
        Object result = node;
        if (allowReassoc && !isLoad && !isScalar && !isConst && !isCmp && !isSel && isAssoc(op)) {
            java.util.ArrayList<Object> terms = new java.util.ArrayList<>();
            flattenAssoc(node, op, terms);
            if (terms.size() > 2) {
                result = buildBalanced(terms, 0, terms.size(), op, exprClass);
            }
        }
        if (result == node && allowFma && !isLoad && !isScalar && !isConst && !isCmp && !isSel
                && (op == intrinsic.vector.VectorKernelGenerator.EXPR_ADD || op == intrinsic.vector.VectorKernelGenerator.EXPR_SUB)) {
            Object fused = tryFuseFma(node, exprClass);
            if (fused != null) result = fused;
        }
        memo.put(node, result);
        return result;
    }

    private static boolean allFpBinOpsReassoc(IrBlock loop) {
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof BinOp b && b.type().isFloat() && !FastMath.canReassociate(b.flags())) {
                return false;
            }
        }
        return true;
    }

    private static boolean allFpBinOpsContract(IrBlock loop) {
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof BinOp b && b.type().isFloat()
                    && ("fadd".equals(b.op()) || "fsub".equals(b.op()) || "fmul".equals(b.op()))
                    && !FastMath.has(b.flags(), FastMath.CONTRACT)) {
                return false;
            }
        }
        return true;
    }

    private static ProfitabilityModel.ElementClass toEvalElement(intrinsic.vector.VectorKernelGenerator.ElementType type) {
        if (type == intrinsic.vector.VectorKernelGenerator.ElementType.F32) return ProfitabilityModel.ElementClass.F32;
        if (type == intrinsic.vector.VectorKernelGenerator.ElementType.F64) return ProfitabilityModel.ElementClass.F64;
        if (type == intrinsic.vector.VectorKernelGenerator.ElementType.I32) return ProfitabilityModel.ElementClass.I32;
        if (type == intrinsic.vector.VectorKernelGenerator.ElementType.I64) return ProfitabilityModel.ElementClass.I64;
        return ProfitabilityModel.ElementClass.F32;
    }

    private static ProfitabilityModel.OpClass toEvalOpForExpr(intrinsic.vector.VectorKernelGenerator.ElementType type, int opsPerElem) {
        if (opsPerElem > 1) {
            return ProfitabilityModel.OpClass.FMA_TERNARY;
        }
        return ProfitabilityModel.OpClass.STREAMING_ALU;
    }

    private static Object emitterForElem(intrinsic.vector.VectorKernelGenerator.ElementType type, Class<?> vectorKernelGeneratorClass) throws Throwable {
        ClassLoader cl = vectorKernelGeneratorClass.getClassLoader();
        if (cl == null) {
            cl = ClassLoader.getSystemClassLoader();
        }
        if (type == intrinsic.vector.VectorKernelGenerator.ElementType.F32) {
            return Class.forName("intrinsic.vector.IntrinsicFloat8", false, cl).getMethod("emitter").invoke(null);
        }
        if (type == intrinsic.vector.VectorKernelGenerator.ElementType.F64) {
            return Class.forName("intrinsic.vector.IntrinsicDouble4", false, cl).getMethod("emitter").invoke(null);
        }
        if (type == intrinsic.vector.VectorKernelGenerator.ElementType.I32) {
            return Class.forName("intrinsic.vector.IntrinsicInt8", false, cl).getMethod("emitter").invoke(null);
        }
        if (type == intrinsic.vector.VectorKernelGenerator.ElementType.I64) {
            return Class.forName("intrinsic.vector.IntrinsicLong4", false, cl).getMethod("emitter").invoke(null);
        }
        return null;
    }


    private static Result tryMatchExpressionTree(IrFunction fn, Cfg cfg) {
        try {
            if (fn.returnType() != IrType.VOID) return null;
            if (fn.params().size() < 3) return null;

            IrParam pCount = fn.params().get(fn.params().size() - 1);
            if (pCount.type() != IrType.I32) return null;
            if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

            GuardedLoop g = findGuardedLoop(cfg, pCount.name());
            if (g == null) return null;
            IrBlock loop = cfg.loop();
            if (loop.phis().size() != 1) return null;
            String indVar = g.indVar();

            IrPhi indPhi = null;
            for (IrPhi phi : loop.phis()) {
                if (phi.dest().equals(indVar)) {
                    indPhi = phi;
                    break;
                }
            }
            String indBack = null;
            if (indPhi != null) {
                for (IrIncoming inc : indPhi.incomings()) {
                    if (inc.predLabel().equals(loop.label()) && inc.value() instanceof Var v) {
                        indBack = v.name();
                    }
                }
            }
            if (indBack == null) return null;

            Store outStore = null;
            for (IrInst inst : loop.instructions()) {
                if (inst instanceof Store st) {
                    if (outStore != null) return null;
                    outStore = st;
                }
            }
            if (outStore == null || !outStore.isPlain()) return null;

            IrType elemIrType = outStore.type();
            int lanes;
            intrinsic.vector.VectorKernelGenerator.ElementType elemType;
            if (elemIrType == IrType.F32) {
                lanes = LANES;
                elemType = intrinsic.vector.VectorKernelGenerator.ElementType.F32;
            } else if (elemIrType == IrType.F64) {
                lanes = DOUBLE_LANES;
                elemType = intrinsic.vector.VectorKernelGenerator.ElementType.F64;
            } else if (elemIrType == IrType.I32) {
                lanes = LANES;
                elemType = intrinsic.vector.VectorKernelGenerator.ElementType.I32;
            } else if (elemIrType == IrType.I64) {
                lanes = LONG_LANES;
                elemType = intrinsic.vector.VectorKernelGenerator.ElementType.I64;
            } else {
                return null;
            }

            int strideBytes = elemType.byteSize;
            AccessDesc outAccess = resolveAccessDesc(loop, outStore.addr(), fn, indVar, strideBytes);
            if (outAccess == null
                    || outAccess.strideKind() == intrinsic.vector.ExprNode.STRIDE_GATHER
                    || (outAccess.strideParamIndex() < 0 && outAccess.constStride() <= 0)) return null;
            String outPtrName = outAccess.baseParam();

            Map<String, IrParam> paramByName = new HashMap<>();
            for (IrParam p : fn.params()) paramByName.put(p.name(), p);

            IrParam outParam = paramByName.get(outPtrName);
            if (outParam == null || outParam.type() != IrType.PTR) return null;
            int outParamIndex = -1;
            for (int i = 0; i < fn.params().size(); i++) {
                if (fn.params().get(i).name().equals(outPtrName)) { outParamIndex = i; break; }
            }
            if (outParamIndex < 0) return null;

            boolean needsAliasCheck = !outParam.noalias();

            Class<?> exprClass = loadClass("intrinsic.vector.ExprNode");
            Class<?> sbClass = loadClass("intrinsic.vector.ScalarBinding");
            Class<?> vkClass = loadClass("intrinsic.vector.VectorKernelGenerator");

            Map<String, Object> valueNodes = new HashMap<>();
            List<String> inputParamNames = new ArrayList<>();
            Map<String, Integer> inputIndexByParam = new HashMap<>();
            List<Object> scalarBindings = new ArrayList<>();
            Map<String, Integer> scalarIndexByName = new HashMap<>();

            for (int pi = 0; pi < fn.params().size(); pi++) {
                IrParam p = fn.params().get(pi);
                if (p.type() == IrType.PTR) continue;
                if (p.name().equals(pCount.name())) continue;
                if (p.type() != elemIrType) continue;
                int kind = -1;
                if (p.type() == IrType.F32) kind = intrinsic.vector.VectorKernelGenerator.SCALAR_F32_PARAM;
                else if (p.type() == IrType.F64) kind = intrinsic.vector.VectorKernelGenerator.SCALAR_F64_PARAM;
                else if (p.type() == IrType.I32) kind = intrinsic.vector.VectorKernelGenerator.SCALAR_I32_PARAM;
                else if (p.type() == IrType.I64) kind = intrinsic.vector.VectorKernelGenerator.SCALAR_I64_PARAM;
                else return null;
                scalarIndexByName.put(p.name(), scalarBindings.size());
                scalarBindings.add(newScalarBinding(sbClass, kind, pi, 0L));
            }

            java.util.Set<String> gatherIndexLoadDests = new java.util.HashSet<>();
            for (IrInst inst : loop.instructions()) {
                if (inst instanceof Gep gepInst && gepInst.strideBytes() == strideBytes) {
                    IrOperand idxOp = unwrapCast(loop, gepInst.index());
                    if (idxOp instanceof Var iv) {
                        for (IrInst ldInst : loop.instructions()) {
                            if (ldInst instanceof Load ld && ld.isPlain() && ld.dest().equals(iv.name()) && ld.type() == IrType.I32
                                    && resolveBaseAndIndexForStride(loop, ld.addr(), fn, indVar, 4) != null) {
                                gatherIndexLoadDests.add(ld.dest());
                            }
                        }
                    }
                }
            }

            boolean hasStrided = outAccess.strideKind() == intrinsic.vector.ExprNode.STRIDE_AFFINE;
            boolean hasGather = false;
            java.util.LinkedHashSet<Integer> dynamicStrideParams = new java.util.LinkedHashSet<>();
            if (outAccess.strideParamIndex() >= 0) {
                dynamicStrideParams.add(outAccess.strideParamIndex());
            }

            for (IrInst inst : loop.instructions()) {
                if (inst instanceof Load ld) {
                    if (gatherIndexLoadDests.contains(ld.dest())) {
                        continue;
                    }
                    if (!ld.isPlain() || ld.type() != elemIrType) return null;
                    AccessDesc acc = resolveAccessDesc(loop, ld.addr(), fn, indVar, strideBytes);
                    if (acc == null) return null;
                    String base = acc.baseParam();
                    if (base.equals(outPtrName)) {
                        boolean sameAccess = acc.strideKind() == outAccess.strideKind()
                                && acc.constStride() == outAccess.constStride()
                                && acc.strideParamIndex() == outAccess.strideParamIndex()
                                && acc.constOffset() == outAccess.constOffset();
                        boolean disjointAoSFields = acc.strideKind() == intrinsic.vector.ExprNode.STRIDE_AFFINE
                                && outAccess.strideKind() == intrinsic.vector.ExprNode.STRIDE_AFFINE
                                && acc.strideParamIndex() == outAccess.strideParamIndex()
                                && acc.constStride() == outAccess.constStride()
                                && acc.constOffset() != outAccess.constOffset()
                                && (acc.strideParamIndex() >= 0
                                || (acc.constStride() > 1
                                && Math.floorMod(acc.constOffset(), acc.constStride())
                                != Math.floorMod(outAccess.constOffset(), outAccess.constStride())));
                        if (!sameAccess && !disjointAoSFields) {
                            return null;
                        }
                    }
                    Integer idx = inputIndexByParam.get(base);
                    if (idx == null) {
                        if (inputParamNames.size() >= 6) return null;
                        idx = inputParamNames.size();
                        inputParamNames.add(base);
                        inputIndexByParam.put(base, idx);
                    }
                    if (acc.strideKind() == intrinsic.vector.ExprNode.STRIDE_GATHER) {
                        hasGather = true;
                        String idxParam = acc.idxBaseParam();
                        if (idxParam.equals(outPtrName)) return null;
                        Integer idxParamSlot = inputIndexByParam.get(idxParam);
                        if (idxParamSlot == null) {
                            if (inputParamNames.size() >= 6) return null;
                            idxParamSlot = inputParamNames.size();
                            inputParamNames.add(idxParam);
                            inputIndexByParam.put(idxParam, idxParamSlot);
                        }
                        valueNodes.put(ld.dest(), exprGather(exprClass, idx, idxParamSlot));
                    } else if (acc.strideKind() == intrinsic.vector.ExprNode.STRIDE_AFFINE) {
                        hasStrided = true;
                        if (acc.strideParamIndex() >= 0) {
                            dynamicStrideParams.add(acc.strideParamIndex());
                        }
                        valueNodes.put(ld.dest(), exprLoadStrided(exprClass, idx, acc.constStride(), acc.strideParamIndex(), acc.constOffset()));
                    } else {
                        valueNodes.put(ld.dest(), exprLoad(exprClass, idx));
                    }
                }
            }

            java.util.Set<String> addrCalcDests = new java.util.HashSet<>();
            java.util.ArrayDeque<String> addrWork = new java.util.ArrayDeque<>();
            for (IrInst inst : loop.instructions()) {
                if (inst instanceof Gep gepInst && gepInst.index() instanceof Var iv) {
                    addrWork.add(iv.name());
                }
            }
            while (!addrWork.isEmpty()) {
                String name = addrWork.poll();
                if (name.equals(indVar) || !addrCalcDests.add(name)) continue;
                for (IrInst inst : loop.instructions()) {
                    if (inst instanceof BinOp b && b.dest().equals(name)) {
                        if (b.lhs() instanceof Var lv) addrWork.add(lv.name());
                        if (b.rhs() instanceof Var rv) addrWork.add(rv.name());
                    } else if (inst instanceof Cast c && c.dest().equals(name)) {
                        if (c.value() instanceof Var cv) addrWork.add(cv.name());
                    }
                }
            }

            Map<String, IrInst> preheaderDefs = collectPreheaderDefs(fn, cfg);
            List<Var> extraPreheaderScalars = new ArrayList<>();
            int origParamCount = fn.params().size();

            java.util.Set<String> swappedCmps = new java.util.HashSet<>();
            for (IrInst inst : loop.instructions()) {
                if (inst instanceof Load || inst instanceof Store) continue;
                if (inst instanceof BinOp b) {
                    if (b.dest().equals(indBack) || addrCalcDests.contains(b.dest())) {
                        continue;
                    }
                    if (b.type() != elemIrType) {
                        return null;
                    }
                    Object left = nodeForOperand(b.lhs(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                    Object right = nodeForOperand(b.rhs(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                    if (left == null || right == null) return null;
                    Integer op = mapBinOp(b.op(), elemIrType);
                    if (op == null) return null;
                    valueNodes.put(b.dest(), exprBinary(exprClass, op, left, right));
                } else if (inst instanceof Call c) {
                    Object node = nodeForCall(c, elemIrType, loop, indVar, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass);
                    if (node == null) return null;
                    if (c.dest() == null) return null;
                    valueNodes.put(c.dest(), node);
                } else if (inst instanceof FCmp fc) {
                    if (fc.type() == elemIrType && (elemIrType == IrType.F32 || elemIrType == IrType.F64)) {
                        boolean[] swapOut = new boolean[1];
                        int predTag = mapFCmpPred(fc.pred(), swapOut);
                        if (predTag >= 0) {
                            Object left = nodeForOperand(fc.lhs(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                            Object right = nodeForOperand(fc.rhs(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                            if (left != null && right != null) {
                                valueNodes.put(fc.dest(), exprCmp(exprClass, predTag, left, right));
                                if (swapOut[0]) {
                                    swappedCmps.add(fc.dest());
                                }
                            }
                        }
                    }
                } else if (inst instanceof ICmp ic) {
                    if (ic.type() == elemIrType && (elemIrType == IrType.I32 || elemIrType == IrType.I64)) {
                        int predTag = mapICmpPred(ic.pred());
                        if (predTag >= 0) {
                            Object left = nodeForOperand(ic.lhs(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                            Object right = nodeForOperand(ic.rhs(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                            if (left != null && right != null) {
                                valueNodes.put(ic.dest(), exprCmp(exprClass, predTag, left, right));
                            }
                        }
                    }
                } else if (inst instanceof Select sel) {
                    if (sel.type() != elemIrType) return null;
                    Object cond = nodeForOperand(sel.cond(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                    Object tv = nodeForOperand(sel.trueVal(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                    Object fv = nodeForOperand(sel.falseVal(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                    if (cond == null || tv == null || fv == null) return null;
                    if (!cond.getClass().getField("isCmp").getBoolean(cond)) return null;
                    if (sel.cond() instanceof Var cv && swappedCmps.contains(cv.name())) {
                        Object tmp = tv;
                        tv = fv;
                        fv = tmp;
                    }
                    valueNodes.put(sel.dest(), exprSelect(exprClass, cond, tv, fv));
                } else if (inst instanceof Gep || inst instanceof Cast) {
                    // address calc or index extension
                } else {
                    return null;
                }
            }

            for (IrInst inst : loop.instructions()) {
                if (inst instanceof Store || inst instanceof Load || inst instanceof BinOp || inst instanceof Call || inst instanceof Gep || inst instanceof Cast || inst instanceof ICmp || inst instanceof FCmp || inst instanceof Select) {
                    continue;
                }
                return null;
            }

            Object root = nodeForOperand(outStore.value(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
            if (root == null) return null;

            root = dedupeExpr(root, new java.util.IdentityHashMap<>());
            java.util.ArrayList<Object> preTopo = new java.util.ArrayList<>();
            collectExprTopo(root, new java.util.IdentityHashMap<>(), preTopo);
            if (preTopo.size() > 32) return null;
            boolean isFloatElem = elemIrType == IrType.F32 || elemIrType == IrType.F64;
            root = balanceExpr(root, exprClass, isFloatElem && allFpBinOpsContract(loop), !isFloatElem || allFpBinOpsReassoc(loop));

            java.util.ArrayList<Object> topo = new java.util.ArrayList<>();
            collectExprTopo(root, new java.util.IdentityHashMap<>(), topo);
            int nodeCount = topo.size();
            if (nodeCount > 32) return null;

            int opsPerElem = countOps(root);
            int nonLeafNodes = 0;
            boolean hasSelect = false;
            for (Object n : topo) {
                Class<?> nc = n.getClass();
                if (nc.getField("isSelect").getBoolean(n)) {
                    hasSelect = true;
                }
                if (!nc.getField("isLoad").getBoolean(n)
                        && !nc.getField("isScalar").getBoolean(n)
                        && !nc.getField("isConst").getBoolean(n)) {
                    nonLeafNodes++;
                }
            }
            if (!hasSelect && !hasStrided && !hasGather && extraPreheaderScalars.isEmpty() && nonLeafNodes < 2) return null;
            if ((hasSelect || hasStrided || hasGather || !extraPreheaderScalars.isEmpty()) && nonLeafNodes < 1) return null;
            int bytesMovedPerElem = (inputParamNames.size() + 1) * elemType.byteSize;
            if (hasGather) {
                bytesMovedPerElem *= 2;
            } else if (hasStrided) {
                bytesMovedPerElem = (bytesMovedPerElem * 3) / 2;
            }
            int liveInputVecs = Math.max(1, inputParamNames.size());
            int liveConstVecs = scalarBindings.size() > 0 ? 1 : 0;
            ProfitabilityModel.OpClass opClass = (hasGather || hasStrided)
                    ? ProfitabilityModel.OpClass.STRIDED_GATHER
                    : toEvalOpForExpr(elemType, opsPerElem);
            ProfitabilityModel.VectorKernelSpec vkSpec = new ProfitabilityModel.VectorKernelSpec(
                    toEvalElement(elemType),
                    opClass,
                    lanes,
                    4,
                    Math.max(1, opsPerElem),
                    Math.max(1, bytesMovedPerElem),
                    liveInputVecs,
                    liveConstVecs,
                    needsAliasCheck,
                    false,
                    g.constTripCount());
            ProfitabilityModel.VectorProfitEstimate est = ProfitabilityModel.evaluateVectorKernel(vkSpec);
            if (g.constTripCount() >= 0 && g.constTripCount() < est.breakEvenN()) {
                return new Result(Optional.empty(), Report.skipped("below analytical break-even N_min=" + est.breakEvenN()));
            }

            int[] paramTypeTags = new int[origParamCount + extraPreheaderScalars.size()];
            for (int i = 0; i < origParamCount; i++) {
                IrType t = fn.params().get(i).type();
                if (t == IrType.PTR) {
                    paramTypeTags[i] = intrinsic.vector.VectorKernelGenerator.PT_LONG;
                } else if (t == IrType.I32) {
                    paramTypeTags[i] = intrinsic.vector.VectorKernelGenerator.PT_INT;
                } else if (t == IrType.I64) {
                    paramTypeTags[i] = intrinsic.vector.VectorKernelGenerator.PT_LONG;
                } else if (t == IrType.F32) {
                    paramTypeTags[i] = intrinsic.vector.VectorKernelGenerator.PT_FLOAT;
                } else if (t == IrType.F64) {
                    paramTypeTags[i] = intrinsic.vector.VectorKernelGenerator.PT_DOUBLE;
                } else {
                    return null;
                }
            }
            for (int i = 0; i < extraPreheaderScalars.size(); i++) {
                IrType t = extraPreheaderScalars.get(i).type();
                int idx = origParamCount + i;
                if (t == IrType.F32) paramTypeTags[idx] = intrinsic.vector.VectorKernelGenerator.PT_FLOAT;
                else if (t == IrType.F64) paramTypeTags[idx] = intrinsic.vector.VectorKernelGenerator.PT_DOUBLE;
                else if (t == IrType.I32) paramTypeTags[idx] = intrinsic.vector.VectorKernelGenerator.PT_INT;
                else if (t == IrType.I64) paramTypeTags[idx] = intrinsic.vector.VectorKernelGenerator.PT_LONG;
                else return null;
            }

            int[] inputPtrParamIndices = new int[inputParamNames.size()];
            for (int i = 0; i < inputParamNames.size(); i++) {
                String pn = inputParamNames.get(i);
                int idx = -1;
                for (int pi = 0; pi < fn.params().size(); pi++) {
                    if (fn.params().get(pi).name().equals(pn)) { idx = pi; break; }
                }
                if (idx < 0) return null;
                inputPtrParamIndices[i] = idx;
            }

            Object scalarArr = java.lang.reflect.Array.newInstance(sbClass, scalarBindings.size());
            for (int i = 0; i < scalarBindings.size(); i++) {
                java.lang.reflect.Array.set(scalarArr, i, scalarBindings.get(i));
            }

            String[] paramHeapArrayDescs = new String[paramTypeTags.length];
            boolean hasHeap = false;
            for (int i = 0; i < fn.params().size(); i++) {
                IrParam p = fn.params().get(i);
                if (p.isHeapArray()) {
                    paramHeapArrayDescs[i] = p.heapArrayClassName();
                    hasHeap = true;
                }
            }
            if (!hasHeap) paramHeapArrayDescs = null;

            Class<?> specClass = loadClass("intrinsic.vector.ExprKernelSpec");
            java.lang.reflect.Constructor<?> specCtor = null;
            for (java.lang.reflect.Constructor<?> ct : specClass.getConstructors()) {
                if (ct.getParameterCount() == 18) {
                    specCtor = ct;
                    break;
                }
            }
            if (specCtor == null) {
                for (java.lang.reflect.Constructor<?> ct : specClass.getConstructors()) {
                    if (ct.getParameterCount() == 17) { specCtor = ct; break; }
                }
            }
            if (specCtor == null) return null;
            Object spec;
            if (specCtor.getParameterCount() == 18) {
                spec = specCtor.newInstance(
                        elemType,
                        paramTypeTags,
                        inputPtrParamIndices,
                        scalarArr,
                        root,
                        outParamIndex,
                        fn.params().size() - 1,
                        est.recommendedUnroll(),
                        Math.max(1, opsPerElem),
                        Math.max(1, bytesMovedPerElem),
                        liveInputVecs,
                        liveConstVecs,
                        outAccess.strideKind(),
                        outAccess.constStride(),
                        outAccess.strideParamIndex(),
                        outAccess.constOffset(),
                        intrinsic.vector.VectorKernelGenerator.REDUCE_NONE,
                        paramHeapArrayDescs);
            } else {
                spec = specCtor.newInstance(
                        elemType,
                        paramTypeTags,
                        inputPtrParamIndices,
                        scalarArr,
                        root,
                        outParamIndex,
                        fn.params().size() - 1,
                        est.recommendedUnroll(),
                        Math.max(1, opsPerElem),
                        Math.max(1, bytesMovedPerElem),
                        liveInputVecs,
                        liveConstVecs,
                        outAccess.strideKind(),
                        outAccess.constStride(),
                        outAccess.strideParamIndex(),
                        outAccess.constOffset(),
                        intrinsic.vector.VectorKernelGenerator.REDUCE_NONE);
            }

            Object emitter = emitterForElem(elemType, vkClass);
            if (emitter == null) return null;
            boolean compareBlendSupported = hasCompareBlendSupport(emitter);
            if (!compareBlendSupported
                    && exprTreeHasCompareOrSelect(root, java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()))) {
                return null;
            }

            MethodHandle vectorHandle = (MethodHandle) vkClass
                    .getMethod("emitExpressionTreeKernelObject", Object.class, Object.class)
                    .invoke(null, spec, emitter);
            if (vectorHandle == null) return null;

            MethodHandle chosen = vectorHandle;
            boolean specializedUnitStride = false;
            MethodHandle scalarFallbackForStride = null;
            if (!dynamicStrideParams.isEmpty()) {
                try {
                    scalarFallbackForStride = (MethodHandle) vkClass
                            .getMethod("emitExpressionTreeScalarKernelObject", Object.class, Object.class, Object.class)
                            .invoke(null, spec, java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_void, buildParamDescs(paramTypeTags)), emitter);
                } catch (Throwable ignored) {
                    scalarFallbackForStride = null;
                }
            }
            if (!dynamicStrideParams.isEmpty() && !hasGather) {
                try {
                    Object unitRoot = cloneExprAsUnitStride(root, exprClass, new java.util.IdentityHashMap<>());
                    if (!compareBlendSupported
                            && exprTreeHasCompareOrSelect(unitRoot, java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()))) {
                        return null;
                    }
                    int unitOutOff = outAccess.constOffset();
                    int unitOutKind;
                    int unitOutStride;
                    if (outAccess.strideParamIndex() >= 0) {
                        unitOutStride = 1;
                        unitOutKind = (unitOutOff == 0)
                                ? intrinsic.vector.ExprNode.STRIDE_UNIT
                                : intrinsic.vector.ExprNode.STRIDE_AFFINE;
                    } else {
                        unitOutKind = outAccess.strideKind();
                        unitOutStride = outAccess.constStride();
                    }
                    Object unitSpec;
                    if (specCtor.getParameterCount() == 18) {
                        unitSpec = specCtor.newInstance(
                                elemType,
                                paramTypeTags,
                                inputPtrParamIndices,
                                scalarArr,
                                unitRoot,
                                outParamIndex,
                                fn.params().size() - 1,
                                est.recommendedUnroll(),
                                Math.max(1, opsPerElem),
                                Math.max(1, (inputParamNames.size() + 1) * elemType.byteSize),
                                liveInputVecs,
                                liveConstVecs,
                                unitOutKind,
                                unitOutStride,
                                -1,
                                unitOutOff,
                                intrinsic.vector.VectorKernelGenerator.REDUCE_NONE,
                                paramHeapArrayDescs);
                    } else {
                        unitSpec = specCtor.newInstance(
                                elemType,
                                paramTypeTags,
                                inputPtrParamIndices,
                                scalarArr,
                                unitRoot,
                                outParamIndex,
                                fn.params().size() - 1,
                                est.recommendedUnroll(),
                                Math.max(1, opsPerElem),
                                Math.max(1, (inputParamNames.size() + 1) * elemType.byteSize),
                                liveInputVecs,
                                liveConstVecs,
                                unitOutKind,
                                unitOutStride,
                                -1,
                                unitOutOff,
                                intrinsic.vector.VectorKernelGenerator.REDUCE_NONE);
                    }
                    MethodHandle unitHandle = (MethodHandle) vkClass
                            .getMethod("emitExpressionTreeKernelObject", Object.class, Object.class)
                            .invoke(null, unitSpec, emitter);
                    if (unitHandle != null) {
                        java.lang.invoke.MethodHandles.Lookup hl = java.lang.invoke.MethodHandles.lookup();
                        java.lang.invoke.MethodType guardType = vectorHandle.type().changeReturnType(boolean.class);
                        MethodHandle isOneMh = hl.findStatic(HyperLane.class, "isOne",
                                java.lang.invoke.MethodType.methodType(boolean.class, int.class));
                        MethodHandle isNonPositiveMh = hl.findStatic(HyperLane.class, "isNonPositiveStride",
                                java.lang.invoke.MethodType.methodType(boolean.class, int.class));
                        MethodHandle oneTest = null;
                        MethodHandle nonPositiveTest = null;
                        for (Integer sp : dynamicStrideParams) {
                            MethodHandle oneCheck = java.lang.invoke.MethodHandles.permuteArguments(
                                    java.lang.invoke.MethodHandles.dropArguments(isOneMh, 1,
                                            dropOneParam(vectorHandle.type().parameterArray(), sp)),
                                    guardType,
                                    buildPermuteOrder(vectorHandle.type().parameterCount(), sp));
                            MethodHandle nonPositiveCheck = java.lang.invoke.MethodHandles.permuteArguments(
                                    java.lang.invoke.MethodHandles.dropArguments(isNonPositiveMh, 1,
                                            dropOneParam(vectorHandle.type().parameterArray(), sp)),
                                    guardType,
                                    buildPermuteOrder(vectorHandle.type().parameterCount(), sp));
                            if (oneTest == null) {
                                oneTest = oneCheck;
                                nonPositiveTest = nonPositiveCheck;
                            } else {
                                oneTest = java.lang.invoke.MethodHandles.guardWithTest(
                                        oneTest,
                                        oneCheck,
                                        java.lang.invoke.MethodHandles.dropArguments(
                                                java.lang.invoke.MethodHandles.constant(boolean.class, Boolean.FALSE),
                                                0,
                                                vectorHandle.type().parameterList()));
                                nonPositiveTest = java.lang.invoke.MethodHandles.guardWithTest(
                                        nonPositiveTest,
                                        java.lang.invoke.MethodHandles.dropArguments(
                                                java.lang.invoke.MethodHandles.constant(boolean.class, Boolean.TRUE),
                                                0,
                                                vectorHandle.type().parameterList()),
                                        nonPositiveCheck);
                            }
                        }
                        if (oneTest != null) {
                            MethodHandle stridedOrUnit = java.lang.invoke.MethodHandles.guardWithTest(oneTest, unitHandle, vectorHandle);
                            if (nonPositiveTest != null && scalarFallbackForStride != null) {
                                chosen = java.lang.invoke.MethodHandles.guardWithTest(nonPositiveTest, scalarFallbackForStride, stridedOrUnit);
                            } else {
                                chosen = stridedOrUnit;
                            }
                            specializedUnitStride = true;
                        }
                    }
                } catch (Throwable ignored) {
                    chosen = vectorHandle;
                }
            }
            if (!dynamicStrideParams.isEmpty() && !specializedUnitStride && scalarFallbackForStride != null) {
                try {
                    java.lang.invoke.MethodHandles.Lookup hl = java.lang.invoke.MethodHandles.lookup();
                    MethodHandle isNonPositiveMh = hl.findStatic(HyperLane.class, "isNonPositiveStride",
                            java.lang.invoke.MethodType.methodType(boolean.class, int.class));
                    java.lang.invoke.MethodType guardType = vectorHandle.type().changeReturnType(boolean.class);
                    MethodHandle nonPositiveTest = null;
                    for (Integer sp : dynamicStrideParams) {
                        MethodHandle nonPositiveCheck = java.lang.invoke.MethodHandles.permuteArguments(
                                java.lang.invoke.MethodHandles.dropArguments(isNonPositiveMh, 1,
                                        dropOneParam(vectorHandle.type().parameterArray(), sp)),
                                guardType,
                                buildPermuteOrder(vectorHandle.type().parameterCount(), sp));
                        if (nonPositiveTest == null) {
                            nonPositiveTest = nonPositiveCheck;
                        } else {
                            nonPositiveTest = java.lang.invoke.MethodHandles.guardWithTest(
                                    nonPositiveTest,
                                    java.lang.invoke.MethodHandles.dropArguments(
                                            java.lang.invoke.MethodHandles.constant(boolean.class, Boolean.TRUE),
                                            0,
                                            vectorHandle.type().parameterList()),
                                    nonPositiveCheck);
                        }
                    }
                    if (nonPositiveTest != null) {
                        chosen = java.lang.invoke.MethodHandles.guardWithTest(nonPositiveTest, scalarFallbackForStride, chosen);
                    }
                } catch (Throwable ignored) {
                    // keep chosen
                }
            }
            boolean dynamic = g.constTripCount() < 0;
            if (dynamic && !specializedUnitStride && dynamicStrideParams.isEmpty()) {
                try {
                    MethodHandle scalarHandle = (MethodHandle) vkClass
                            .getMethod("emitExpressionTreeScalarKernelObject", Object.class, Object.class, Object.class)
                            .invoke(null, spec, java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_void, buildParamDescs(paramTypeTags)), emitter);
                    if (scalarHandle != null) {
                        int lenParamIndex = fn.params().size() - 1;
                        chosen = AdaptiveDispatch.createAdaptiveHandle(
                                fn.name() + ":getv",
                                vectorHandle.type(),
                                scalarHandle,
                                vectorHandle,
                                lenParamIndex,
                                est.breakEvenN());
                    }
                } catch (Throwable ignored) {
                    chosen = vectorHandle;
                }
            }

            if (!extraPreheaderScalars.isEmpty()) {
                chosen = wrapWithPreheaderEvaluators(fn, preheaderDefs, extraPreheaderScalars, chosen);
                if (chosen == null) return null;
            }

            String desc = "lowered to GETV expression-tree kernel"
                    + (hasGather ? " (indexed gather)" : (hasStrided ? " (strided)" : ""))
                    + (extraPreheaderScalars.isEmpty() ? "" : " (LICM preheader bindings)")
                    + (specializedUnitStride ? " [unit-stride fast path]" : "")
                    + (needsAliasCheck ? " (runtime alias guard)" : "");
            Report report = new Report(true, "getvExpr", lanes, desc,
                    needsAliasCheck, est.breakEvenN(), est.arithmeticIntensity());
            return new Result(Optional.of(chosen), report);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean exitReturnsReductionSeed(Cfg cfg, String exitLabel, IrType retType, String accBack, boolean isFloat, double floatSeed, long intSeed) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        IrBlock exit = er.retBlock();
        if (!exit.instructions().isEmpty()) return false;
        if (!(exit.terminator() instanceof Ret(IrType type, IrOperand rv)) || type != retType || rv == null) return false;
        boolean skipReachesExit = canReach(cfg.byLabel(), cfg.skipSide(), exit.label());
        if (isVar(rv, accBack)) {
            return !skipReachesExit && exit.phis().isEmpty();
        }
        if (rv instanceof Var v) {
            if (exit.phis().size() != 1) return false;
            IrPhi phi = exit.phis().get(0);
            if (!phi.dest().equals(v.name())) return false;
            boolean sawLoopIncoming = false;
            boolean sawOtherIncoming = false;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(er.lastPred())) {
                    if (!isVar(inc.value(), accBack)) return false;
                    sawLoopIncoming = true;
                } else {
                    if (isFloat) {
                        if (!(inc.value() instanceof FloatConst fc)
                                || Double.doubleToRawLongBits(fc.value()) != Double.doubleToRawLongBits(floatSeed)) {
                            return false;
                        }
                    } else {
                        if (!(inc.value() instanceof IntConst ic)
                                || retType.narrowSigned(ic.value()) != retType.narrowSigned(intSeed)) {
                            return false;
                        }
                    }
                    sawOtherIncoming = true;
                }
            }
            return sawLoopIncoming && (!skipReachesExit || sawOtherIncoming);
        }
        return false;
    }

    private static boolean validateReductionSeedSkipPath(Cfg cfg, String exitLabel, IrType retType, boolean isFloat, double floatSeed, long intSeed) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        Set<String> trampolineLabels = er.trampolineLabels();
        String retLabel = er.retBlock().label();
        Deque<String> work = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        work.add(cfg.skipSide());
        visited.add(cfg.skipSide());
        while (!work.isEmpty()) {
            String lbl = work.removeFirst();
            if (lbl.equals(cfg.loop().label()) || trampolineLabels.contains(lbl)) return false;
            IrBlock b = cfg.byLabel().get(lbl);
            if (b == null) return false;
            switch (b.terminator()) {
                case Br br -> {
                    if (visited.add(br.target())) work.add(br.target());
                }
                case CondBr cbr -> {
                    if (visited.add(cbr.trueTarget())) work.add(cbr.trueTarget());
                    if (visited.add(cbr.falseTarget())) work.add(cbr.falseTarget());
                }
                case Switch sw -> {
                    if (visited.add(sw.defaultTarget())) work.add(sw.defaultTarget());
                    for (SwitchCase c : sw.cases()) {
                        if (visited.add(c.target())) work.add(c.target());
                    }
                }
                case Unreachable ignored -> {
                    return false;
                }
                case Ret ret -> {
                    if (!lbl.equals(retLabel)) {
                        if (ret.type() != retType || ret.value() == null) return false;
                        if (isFloat) {
                            if (!(ret.value() instanceof FloatConst fc)
                                    || Double.doubleToRawLongBits(fc.value()) != Double.doubleToRawLongBits(floatSeed)) {
                                return false;
                            }
                        } else {
                            if (!(ret.value() instanceof IntConst ic)
                                    || retType.narrowSigned(ic.value()) != retType.narrowSigned(intSeed)) {
                                return false;
                            }
                        }
                    }
                }
            }
        }
        return true;
    }

    private static Result tryMatchExpressionTreeReduction(IrFunction fn, Cfg cfg) {
        try {
            IrType elemIrType = fn.returnType();
            int lanes;
            intrinsic.vector.VectorKernelGenerator.ElementType elemType;
            boolean isFloat;
            if (elemIrType == IrType.F32) {
                lanes = LANES;
                elemType = intrinsic.vector.VectorKernelGenerator.ElementType.F32;
                isFloat = true;
            } else if (elemIrType == IrType.F64) {
                lanes = DOUBLE_LANES;
                elemType = intrinsic.vector.VectorKernelGenerator.ElementType.F64;
                isFloat = true;
            } else if (elemIrType == IrType.I32) {
                lanes = LANES;
                elemType = intrinsic.vector.VectorKernelGenerator.ElementType.I32;
                isFloat = false;
            } else if (elemIrType == IrType.I64) {
                lanes = LONG_LANES;
                elemType = intrinsic.vector.VectorKernelGenerator.ElementType.I64;
                isFloat = false;
            } else {
                return null;
            }

            if (fn.params().size() < 2) return null;
            IrParam pCount = fn.params().get(fn.params().size() - 1);
            if (pCount.type() != IrType.I32) return null;
            if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

            GuardedLoop g = findGuardedLoop(cfg, pCount.name());
            if (g == null) return null;
            IrBlock loop = cfg.loop();
            // Reduction loops must have exactly one induction phi and one accumulator phi
            if (loop.phis().size() != 2) return null;
            String indVar = g.indVar();

            IrPhi indPhi = null;
            IrPhi accPhi = null;
            for (IrPhi phi : loop.phis()) {
                if (phi.dest().equals(indVar)) {
                    indPhi = phi;
                } else if (phi.type() == elemIrType && accPhi == null) {
                    accPhi = phi;
                } else {
                    return null;
                }
            }
            if (indPhi == null || accPhi == null) return null;

            String indBack = null;
            for (IrIncoming inc : indPhi.incomings()) {
                if (inc.predLabel().equals(loop.label()) && inc.value() instanceof Var v) {
                    indBack = v.name();
                }
            }
            if (indBack == null) return null;

            // Validate accumulator recurrence seed and backedge (RecurrenceDescriptor::isReductionPHI)
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            String accBack = null;
            boolean initSet = false;
            double floatSeed = 0.0;
            long intSeed = 0L;
            for (IrIncoming inc : accPhi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (accBack == null || accBack.equals(v.name()))) {
                        accBack = v.name();
                    } else {
                        return null;
                    }
                } else {
                    hasNonSelf = true;
                    if (isFloat) {
                        if (!(inc.value() instanceof FloatConst fc)) return null;
                        if (!initSet) {
                            floatSeed = fc.value();
                            initSet = true;
                        } else if (Double.doubleToRawLongBits(floatSeed) != Double.doubleToRawLongBits(fc.value())) {
                            return null;
                        }
                    } else {
                        if (!(inc.value() instanceof IntConst ic)) return null;
                        long incIntSeed = elemIrType.narrowSigned(ic.value());
                        if (!initSet) {
                            intSeed = incIntSeed;
                            initSet = true;
                        } else if (intSeed != incIntSeed) {
                            return null;
                        }
                    }
                }
            }
            if (!hasNonSelf || !hasSelf || !initSet || accBack == null) return null;

            long normSeed = (elemIrType == IrType.I32 || elemIrType == IrType.I64)
                    ? elemIrType.narrowSigned(intSeed) : intSeed;
            int reductionKind;
            if (isFloat) {
                if (Double.doubleToRawLongBits(floatSeed) == Double.doubleToRawLongBits(0.0)) {
                    reductionKind = intrinsic.vector.VectorKernelGenerator.REDUCE_SUM;
                } else if (floatSeed == Double.POSITIVE_INFINITY) {
                    reductionKind = intrinsic.vector.VectorKernelGenerator.REDUCE_MIN;
                } else if (floatSeed == Double.NEGATIVE_INFINITY) {
                    reductionKind = intrinsic.vector.VectorKernelGenerator.REDUCE_MAX;
                } else {
                    return null;
                }
            } else {
                long minSeed = elemIrType == IrType.I32 ? Integer.MAX_VALUE : Long.MAX_VALUE;
                long maxSeed = elemIrType == IrType.I32 ? Integer.MIN_VALUE : Long.MIN_VALUE;
                if (normSeed == 0L) {
                    reductionKind = intrinsic.vector.VectorKernelGenerator.REDUCE_SUM;
                } else if (normSeed == minSeed) {
                    reductionKind = intrinsic.vector.VectorKernelGenerator.REDUCE_MIN;
                } else if (normSeed == maxSeed) {
                    reductionKind = intrinsic.vector.VectorKernelGenerator.REDUCE_MAX;
                } else {
                    return null;
                }
            }

            if (!exitReturnsReductionSeed(cfg, g.exitLabel(), elemIrType, accBack, isFloat, floatSeed, normSeed)) {
                return null;
            }
            if (!validateReductionSeedSkipPath(cfg, g.exitLabel(), elemIrType, isFloat, floatSeed, normSeed)) {
                return null;
            }

            // Locate the single reduction update instruction defining accBack
            IrInst reduceInst = null;
            IrOperand exprRootOp = null;
            String reduceCmpDest = null;
            String accPhiName = accPhi.dest();

            for (IrInst inst : loop.instructions()) {
                if (inst instanceof Store) return null;
                if (isTrappingIntDiv(inst)) return null;
                if (inst instanceof BinOp b && b.dest().equals(accBack)) {
                    if (reduceInst != null || reductionKind != intrinsic.vector.VectorKernelGenerator.REDUCE_SUM) return null;
                    if (b.type() != elemIrType) return null;
                    if (isFloat) {
                        if (!b.op().equals("fadd") || !FastMath.canReassociate(b.flags())) return null;
                    } else {
                        if (!b.op().equals("add")) return null;
                    }
                    boolean lhsAcc = isVar(b.lhs(), accPhiName);
                    boolean rhsAcc = isVar(b.rhs(), accPhiName);
                    if (lhsAcc == rhsAcc) return null;
                    exprRootOp = lhsAcc ? b.rhs() : b.lhs();
                    reduceInst = b;
                } else if (inst instanceof Call c && c.dest() != null && c.dest().equals(accBack)) {
                    if (reduceInst != null || (reductionKind != intrinsic.vector.VectorKernelGenerator.REDUCE_MIN
                            && reductionKind != intrinsic.vector.VectorKernelGenerator.REDUCE_MAX)) {
                        return null;
                    }
                    if (c.retType() != elemIrType || c.args().size() != 2) return null;
                    String callee = c.callee();
                    boolean isMin = reductionKind == intrinsic.vector.VectorKernelGenerator.REDUCE_MIN;
                    boolean hasNnan = FastMath.has(c.fastMathFlags(), FastMath.NNAN);
                    boolean ok = false;
                    if (elemIrType == IrType.F32) {
                        ok = isMin
                                ? (callee.equals("llvm.minimum.f32")
                                    || ((callee.equals("llvm.minnum.f32") || callee.equals("llvm.minimumnum.f32") || callee.equals("llvm.fminimumnum.f32")) && hasNnan))
                                : (callee.equals("llvm.maximum.f32")
                                    || ((callee.equals("llvm.maxnum.f32") || callee.equals("llvm.maximumnum.f32") || callee.equals("llvm.fmaximumnum.f32")) && hasNnan));
                    } else if (elemIrType == IrType.F64) {
                        ok = isMin
                                ? (callee.equals("llvm.minimum.f64")
                                    || ((callee.equals("llvm.minnum.f64") || callee.equals("llvm.minimumnum.f64") || callee.equals("llvm.fminimumnum.f64")) && hasNnan))
                                : (callee.equals("llvm.maximum.f64")
                                    || ((callee.equals("llvm.maxnum.f64") || callee.equals("llvm.maximumnum.f64") || callee.equals("llvm.fmaximumnum.f64")) && hasNnan));
                    } else if (elemIrType == IrType.I32) {
                        ok = isMin ? callee.equals("llvm.smin.i32") : callee.equals("llvm.smax.i32");
                    } else if (elemIrType == IrType.I64) {
                        ok = isMin ? callee.equals("llvm.smin.i64") : callee.equals("llvm.smax.i64");
                    }
                    if (!ok) return null;
                    boolean a0Acc = isVar(c.args().get(0), accPhiName);
                    boolean a1Acc = isVar(c.args().get(1), accPhiName);
                    if (a0Acc == a1Acc) return null;
                    exprRootOp = a0Acc ? c.args().get(1) : c.args().get(0);
                    reduceInst = c;
                } else if (inst instanceof Select sel && sel.dest().equals(accBack)) {
                    if (reduceInst != null || (reductionKind != intrinsic.vector.VectorKernelGenerator.REDUCE_MIN
                            && reductionKind != intrinsic.vector.VectorKernelGenerator.REDUCE_MAX)) {
                        return null;
                    }
                    if (sel.type() != elemIrType || !(sel.cond() instanceof Var condVar)) return null;
                    boolean tvAcc = isVar(sel.trueVal(), accPhiName);
                    boolean fvAcc = isVar(sel.falseVal(), accPhiName);
                    if (tvAcc == fvAcc) return null;
                    IrOperand candOp = tvAcc ? sel.falseVal() : sel.trueVal();
                    boolean isMin = reductionKind == intrinsic.vector.VectorKernelGenerator.REDUCE_MIN;
                    boolean validCmp = false;
                    for (IrInst ci : loop.instructions()) {
                        if (isFloat && ci instanceof FCmp fc && fc.dest().equals(condVar.name()) && fc.type() == elemIrType) {
                            if (!FastMath.has(fc.fastMathFlags(), FastMath.NNAN)) return null;
                            String pred = fc.pred();
                            boolean lhsAcc = isVar(fc.lhs(), accPhiName);
                            boolean rhsCand = isOperandEqual(fc.rhs(), candOp);
                            boolean lhsCand = isOperandEqual(fc.lhs(), candOp);
                            boolean rhsAcc = isVar(fc.rhs(), accPhiName);
                            boolean lessPred = pred.equals("olt") || pred.equals("ole") || pred.equals("ult") || pred.equals("ule");
                            boolean greaterPred = pred.equals("ogt") || pred.equals("oge") || pred.equals("ugt") || pred.equals("uge");
                            if (lhsAcc && rhsCand) {
                                // if acc < cand (isMin) pick acc (tvAcc), if acc > cand (isMax) pick acc (tvAcc)
                                validCmp = (isMin && ((lessPred && tvAcc) || (greaterPred && fvAcc)))
                                        || (!isMin && ((greaterPred && tvAcc) || (lessPred && fvAcc)));
                            } else if (lhsCand && rhsAcc) {
                                // if cand < acc (isMin) pick cand (fvAcc), if cand > acc (isMax) pick cand (fvAcc)
                                validCmp = (isMin && ((lessPred && fvAcc) || (greaterPred && tvAcc)))
                                        || (!isMin && ((greaterPred && fvAcc) || (lessPred && tvAcc)));
                            }
                            if (validCmp) {
                                reduceCmpDest = fc.dest();
                            }
                        } else if (!isFloat && ci instanceof ICmp ic && ic.dest().equals(condVar.name()) && ic.type() == elemIrType) {
                            String pred = ic.pred();
                            boolean lhsAcc = isVar(ic.lhs(), accPhiName);
                            boolean rhsCand = isOperandEqual(ic.rhs(), candOp);
                            boolean lhsCand = isOperandEqual(ic.lhs(), candOp);
                            boolean rhsAcc = isVar(ic.rhs(), accPhiName);
                            boolean lessPred = pred.equals("slt") || pred.equals("sle");
                            boolean greaterPred = pred.equals("sgt") || pred.equals("sge");
                            if (lhsAcc && rhsCand) {
                                validCmp = (isMin && ((lessPred && tvAcc) || (greaterPred && fvAcc)))
                                        || (!isMin && ((greaterPred && tvAcc) || (lessPred && fvAcc)));
                            } else if (lhsCand && rhsAcc) {
                                validCmp = (isMin && ((lessPred && fvAcc) || (greaterPred && tvAcc)))
                                        || (!isMin && ((greaterPred && fvAcc) || (lessPred && tvAcc)));
                            }
                            if (validCmp) {
                                reduceCmpDest = ic.dest();
                            }
                        }
                    }
                    if (!validCmp) return null;
                    exprRootOp = candOp;
                    reduceInst = sel;
                }
            }
            if (reduceInst == null || exprRootOp == null) return null;

            // Ensure accPhi is not referenced anywhere outside the single reduction update and its compare
            for (IrInst inst : loop.instructions()) {
                if (inst == reduceInst) continue;
                if (inst instanceof FCmp fc && fc.dest().equals(reduceCmpDest)) continue;
                if (inst instanceof ICmp ic && ic.dest().equals(reduceCmpDest)) continue;
                if (instUsesVar(inst, accPhiName)) return null;
            }
            if (isVar(exprRootOp, accPhiName)) return null;

            Class<?> exprClass = loadClass("intrinsic.vector.ExprNode");
            Class<?> sbClass = loadClass("intrinsic.vector.ScalarBinding");
            Class<?> vkClass = loadClass("intrinsic.vector.VectorKernelGenerator");

            Map<String, Object> valueNodes = new HashMap<>();
            List<String> inputParamNames = new ArrayList<>();
            Map<String, Integer> inputIndexByParam = new HashMap<>();
            List<Object> scalarBindings = new ArrayList<>();
            Map<String, Integer> scalarIndexByName = new HashMap<>();

            for (int pi = 0; pi < fn.params().size(); pi++) {
                IrParam p = fn.params().get(pi);
                if (p.type() == IrType.PTR) continue;
                if (p.name().equals(pCount.name())) continue;
                if (p.type() != elemIrType) continue;
                int kind;
                if (p.type() == IrType.F32) kind = intrinsic.vector.VectorKernelGenerator.SCALAR_F32_PARAM;
                else if (p.type() == IrType.F64) kind = intrinsic.vector.VectorKernelGenerator.SCALAR_F64_PARAM;
                else if (p.type() == IrType.I32) kind = intrinsic.vector.VectorKernelGenerator.SCALAR_I32_PARAM;
                else if (p.type() == IrType.I64) kind = intrinsic.vector.VectorKernelGenerator.SCALAR_I64_PARAM;
                else return null;
                scalarIndexByName.put(p.name(), scalarBindings.size());
                scalarBindings.add(newScalarBinding(sbClass, kind, pi, 0L));
            }

            int strideBytes = elemType.byteSize;
            java.util.Set<String> gatherIndexLoadDests = new java.util.HashSet<>();
            for (IrInst inst : loop.instructions()) {
                if (inst instanceof Gep gepInst && gepInst.strideBytes() == strideBytes) {
                    IrOperand idxOp = unwrapCast(loop, gepInst.index());
                    if (idxOp instanceof Var iv) {
                        for (IrInst ldInst : loop.instructions()) {
                            if (ldInst instanceof Load ld && ld.isPlain() && ld.dest().equals(iv.name()) && ld.type() == IrType.I32
                                    && resolveBaseAndIndexForStride(loop, ld.addr(), fn, indVar, 4) != null) {
                                gatherIndexLoadDests.add(ld.dest());
                            }
                        }
                    }
                }
            }

            boolean hasStrided = false;
            boolean hasGather = false;
            for (IrInst inst : loop.instructions()) {
                if (inst instanceof Load ld) {
                    if (gatherIndexLoadDests.contains(ld.dest())) continue;
                    if (!ld.isPlain() || ld.type() != elemIrType) return null;
                    AccessDesc acc = resolveAccessDesc(loop, ld.addr(), fn, indVar, strideBytes);
                    if (acc == null) return null;
                    String base = acc.baseParam();
                    Integer idx = inputIndexByParam.get(base);
                    if (idx == null) {
                        if (inputParamNames.size() >= 6) return null;
                        idx = inputParamNames.size();
                        inputParamNames.add(base);
                        inputIndexByParam.put(base, idx);
                    }
                    if (acc.strideKind() == intrinsic.vector.ExprNode.STRIDE_GATHER) {
                        hasGather = true;
                        String idxParam = acc.idxBaseParam();
                        Integer idxParamSlot = inputIndexByParam.get(idxParam);
                        if (idxParamSlot == null) {
                            if (inputParamNames.size() >= 6) return null;
                            idxParamSlot = inputParamNames.size();
                            inputParamNames.add(idxParam);
                            inputIndexByParam.put(idxParam, idxParamSlot);
                        }
                        valueNodes.put(ld.dest(), exprGather(exprClass, idx, idxParamSlot));
                    } else if (acc.strideKind() == intrinsic.vector.ExprNode.STRIDE_AFFINE) {
                        hasStrided = true;
                        valueNodes.put(ld.dest(), exprLoadStrided(exprClass, idx, acc.constStride(), acc.strideParamIndex(), acc.constOffset()));
                    } else {
                        valueNodes.put(ld.dest(), exprLoad(exprClass, idx));
                    }
                }
            }

            java.util.Set<String> addrCalcDests = new java.util.HashSet<>();
            java.util.ArrayDeque<String> addrWork = new java.util.ArrayDeque<>();
            for (IrInst inst : loop.instructions()) {
                if (inst instanceof Gep gepInst && gepInst.index() instanceof Var iv) {
                    addrWork.add(iv.name());
                }
            }
            while (!addrWork.isEmpty()) {
                String name = addrWork.poll();
                if (name.equals(indVar) || !addrCalcDests.add(name)) continue;
                for (IrInst inst : loop.instructions()) {
                    if (inst instanceof BinOp b && b.dest().equals(name)) {
                        if (b.lhs() instanceof Var lv) addrWork.add(lv.name());
                        if (b.rhs() instanceof Var rv) addrWork.add(rv.name());
                    } else if (inst instanceof Cast c && c.dest().equals(name)) {
                        if (c.value() instanceof Var cv) addrWork.add(cv.name());
                    }
                }
            }

            Map<String, IrInst> preheaderDefs = collectPreheaderDefs(fn, cfg);
            List<Var> extraPreheaderScalars = new ArrayList<>();
            int origParamCount = fn.params().size();

            java.util.Set<String> swappedCmps = new java.util.HashSet<>();
            for (IrInst inst : loop.instructions()) {
                if (inst == reduceInst) continue;
                if (inst instanceof Load) continue;
                if (inst instanceof BinOp b) {
                    if (b.dest().equals(indBack) || addrCalcDests.contains(b.dest())) continue;
                    if (b.type() != elemIrType) return null;
                    Object left = nodeForOperand(b.lhs(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                    Object right = nodeForOperand(b.rhs(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                    if (left == null || right == null) return null;
                    Integer op = mapBinOp(b.op(), elemIrType);
                    if (op == null) return null;
                    valueNodes.put(b.dest(), exprBinary(exprClass, op, left, right));
                } else if (inst instanceof Call c) {
                    Object node = nodeForCall(c, elemIrType, loop, indVar, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass);
                    if (node == null || c.dest() == null) return null;
                    valueNodes.put(c.dest(), node);
                } else if (inst instanceof FCmp fc) {
                    if (fc.dest().equals(reduceCmpDest)) continue;
                    if (fc.type() == elemIrType && (elemIrType == IrType.F32 || elemIrType == IrType.F64)) {
                        boolean[] swapOut = new boolean[1];
                        int predTag = mapFCmpPred(fc.pred(), swapOut);
                        if (predTag >= 0) {
                            Object left = nodeForOperand(fc.lhs(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                            Object right = nodeForOperand(fc.rhs(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                            if (left != null && right != null) {
                                valueNodes.put(fc.dest(), exprCmp(exprClass, predTag, left, right));
                                if (swapOut[0]) swappedCmps.add(fc.dest());
                            }
                        }
                    }
                } else if (inst instanceof ICmp ic) {
                    if (ic.dest().equals(reduceCmpDest)) continue;
                    if (ic.type() == elemIrType && (elemIrType == IrType.I32 || elemIrType == IrType.I64)) {
                        int predTag = mapICmpPred(ic.pred());
                        if (predTag >= 0) {
                            Object left = nodeForOperand(ic.lhs(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                            Object right = nodeForOperand(ic.rhs(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                            if (left != null && right != null) {
                                valueNodes.put(ic.dest(), exprCmp(exprClass, predTag, left, right));
                            }
                        }
                    }
                } else if (inst instanceof Select sel) {
                    if (sel.type() != elemIrType) return null;
                    Object cond = nodeForOperand(sel.cond(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                    Object tv = nodeForOperand(sel.trueVal(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                    Object fv = nodeForOperand(sel.falseVal(), loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
                    if (cond == null || tv == null || fv == null) return null;
                    if (!cond.getClass().getField("isCmp").getBoolean(cond)) return null;
                    if (sel.cond() instanceof Var cv && swappedCmps.contains(cv.name())) {
                        Object tmp = tv;
                        tv = fv;
                        fv = tmp;
                    }
                    valueNodes.put(sel.dest(), exprSelect(exprClass, cond, tv, fv));
                } else if (inst instanceof Gep || inst instanceof Cast) {
                    // address calc or index extension
                } else {
                    return null;
                }
            }

            Object root = nodeForOperand(exprRootOp, loop, indVar, elemIrType, valueNodes, scalarIndexByName, scalarBindings, exprClass, sbClass, preheaderDefs, extraPreheaderScalars, origParamCount);
            if (root == null) return null;

            root = dedupeExpr(root, new java.util.IdentityHashMap<>());
            java.util.ArrayList<Object> preTopo = new java.util.ArrayList<>();
            collectExprTopo(root, new java.util.IdentityHashMap<>(), preTopo);
            if (preTopo.size() > 32) return null;
            root = balanceExpr(root, exprClass, isFloat && allFpBinOpsContract(loop), !isFloat || allFpBinOpsReassoc(loop));

            java.util.ArrayList<Object> topo = new java.util.ArrayList<>();
            collectExprTopo(root, new java.util.IdentityHashMap<>(), topo);
            int nodeCount = topo.size();
            if (nodeCount > 32) return null;

            int opsPerElem = countOps(root) + 1;
            int bytesMovedPerElem = Math.max(1, inputParamNames.size()) * elemType.byteSize;
            if (hasGather) bytesMovedPerElem *= 2;
            else if (hasStrided) bytesMovedPerElem = (bytesMovedPerElem * 3) / 2;
            int liveInputVecs = Math.max(1, inputParamNames.size());
            int liveConstVecs = scalarBindings.size() > 0 ? 1 : 0;

            ProfitabilityModel.OpClass opClass = (hasGather || hasStrided)
                    ? ProfitabilityModel.OpClass.STRIDED_GATHER
                    : toEvalOpForExpr(elemType, opsPerElem);
            ProfitabilityModel.VectorKernelSpec vkSpec = new ProfitabilityModel.VectorKernelSpec(
                    toEvalElement(elemType),
                    opClass,
                    lanes,
                    4,
                    Math.max(1, opsPerElem),
                    Math.max(1, bytesMovedPerElem),
                    liveInputVecs,
                    liveConstVecs,
                    false,
                    true,
                    g.constTripCount());
            ProfitabilityModel.VectorProfitEstimate est = ProfitabilityModel.evaluateVectorKernel(vkSpec);
            if (g.constTripCount() >= 0 && g.constTripCount() < est.breakEvenN()) {
                return new Result(Optional.empty(), Report.skipped("below analytical break-even N_min=" + est.breakEvenN()));
            }

            int[] paramTypeTags = new int[origParamCount + extraPreheaderScalars.size()];
            for (int i = 0; i < origParamCount; i++) {
                IrType t = fn.params().get(i).type();
                if (t == IrType.PTR) paramTypeTags[i] = intrinsic.vector.VectorKernelGenerator.PT_LONG;
                else if (t == IrType.I32) paramTypeTags[i] = intrinsic.vector.VectorKernelGenerator.PT_INT;
                else if (t == IrType.I64) paramTypeTags[i] = intrinsic.vector.VectorKernelGenerator.PT_LONG;
                else if (t == IrType.F32) paramTypeTags[i] = intrinsic.vector.VectorKernelGenerator.PT_FLOAT;
                else if (t == IrType.F64) paramTypeTags[i] = intrinsic.vector.VectorKernelGenerator.PT_DOUBLE;
                else return null;
            }
            for (int i = 0; i < extraPreheaderScalars.size(); i++) {
                IrType t = extraPreheaderScalars.get(i).type();
                int idx = origParamCount + i;
                if (t == IrType.F32) paramTypeTags[idx] = intrinsic.vector.VectorKernelGenerator.PT_FLOAT;
                else if (t == IrType.F64) paramTypeTags[idx] = intrinsic.vector.VectorKernelGenerator.PT_DOUBLE;
                else if (t == IrType.I32) paramTypeTags[idx] = intrinsic.vector.VectorKernelGenerator.PT_INT;
                else if (t == IrType.I64) paramTypeTags[idx] = intrinsic.vector.VectorKernelGenerator.PT_LONG;
                else return null;
            }

            int[] inputPtrParamIndices = new int[inputParamNames.size()];
            for (int i = 0; i < inputParamNames.size(); i++) {
                String pn = inputParamNames.get(i);
                int idx = -1;
                for (int pi = 0; pi < fn.params().size(); pi++) {
                    if (fn.params().get(pi).name().equals(pn)) { idx = pi; break; }
                }
                if (idx < 0) return null;
                inputPtrParamIndices[i] = idx;
            }

            Object scalarArr = java.lang.reflect.Array.newInstance(sbClass, scalarBindings.size());
            for (int i = 0; i < scalarBindings.size(); i++) {
                java.lang.reflect.Array.set(scalarArr, i, scalarBindings.get(i));
            }

            String[] paramHeapArrayDescs = new String[paramTypeTags.length];
            boolean hasHeap = false;
            for (int i = 0; i < fn.params().size(); i++) {
                IrParam p = fn.params().get(i);
                if (p.isHeapArray()) {
                    paramHeapArrayDescs[i] = p.heapArrayClassName();
                    hasHeap = true;
                }
            }
            if (!hasHeap) paramHeapArrayDescs = null;

            Class<?> specClass = loadClass("intrinsic.vector.ExprKernelSpec");
            java.lang.reflect.Constructor<?> specCtor = null;
            for (java.lang.reflect.Constructor<?> ct : specClass.getConstructors()) {
                if (ct.getParameterCount() == 18) {
                    specCtor = ct;
                    break;
                }
            }
            if (specCtor == null) {
                for (java.lang.reflect.Constructor<?> ct : specClass.getConstructors()) {
                    if (ct.getParameterCount() == 17) { specCtor = ct; break; }
                }
            }
            if (specCtor == null) return null;
            Object spec;
            if (specCtor.getParameterCount() == 18) {
                spec = specCtor.newInstance(
                        elemType,
                        paramTypeTags,
                        inputPtrParamIndices,
                        scalarArr,
                        root,
                        -1,
                        fn.params().size() - 1,
                        est.recommendedUnroll(),
                        Math.max(1, opsPerElem),
                        Math.max(1, bytesMovedPerElem),
                        liveInputVecs,
                        liveConstVecs,
                        intrinsic.vector.ExprNode.STRIDE_UNIT,
                        1,
                        -1,
                        0,
                        reductionKind,
                        paramHeapArrayDescs);
            } else {
                spec = specCtor.newInstance(
                        elemType,
                        paramTypeTags,
                        inputPtrParamIndices,
                        scalarArr,
                        root,
                        -1,
                        fn.params().size() - 1,
                        est.recommendedUnroll(),
                        Math.max(1, opsPerElem),
                        Math.max(1, bytesMovedPerElem),
                        liveInputVecs,
                        liveConstVecs,
                        intrinsic.vector.ExprNode.STRIDE_UNIT,
                        1,
                        -1,
                        0,
                        reductionKind);
            }

            Object emitter = emitterForElem(elemType, vkClass);
            if (emitter == null) return null;
            if (!hasCompareBlendSupport(emitter)
                    && exprTreeHasCompareOrSelect(root, java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()))) {
                return null;
            }

            MethodHandle vectorHandle = (MethodHandle) vkClass
                    .getMethod("emitExpressionTreeKernelObject", Object.class, Object.class)
                    .invoke(null, spec, emitter);
            if (vectorHandle == null) return null;

            MethodHandle chosen = vectorHandle;
            if (!extraPreheaderScalars.isEmpty()) {
                chosen = wrapWithPreheaderEvaluators(fn, preheaderDefs, extraPreheaderScalars, chosen,
                        reductionKind, elemType);
                if (chosen == null) return null;
            }

            String kindLabel = reductionKind == intrinsic.vector.VectorKernelGenerator.REDUCE_SUM ? "sum"
                    : (reductionKind == intrinsic.vector.VectorKernelGenerator.REDUCE_MIN ? "min" : "max");
            String desc = "lowered to GETV expression-tree " + kindLabel + " reduction"
                    + (hasGather ? " (indexed gather)" : (hasStrided ? " (strided)" : ""))
                    + (extraPreheaderScalars.isEmpty() ? "" : " (LICM preheader bindings)");
            Report report = new Report(true, "getvReduce", lanes, desc,
                    false, est.breakEvenN(), est.arithmeticIntensity());
            return new Result(Optional.of(chosen), report);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isOperandEqual(IrOperand a, IrOperand b) {
        if (a == b) return true;
        if (a instanceof Var va && b instanceof Var vb) return va.name().equals(vb.name());
        if (a instanceof IntConst ia && b instanceof IntConst ib) return ia.value() == ib.value();
        if (a instanceof FloatConst fa && b instanceof FloatConst fb) {
            return Double.doubleToRawLongBits(fa.value()) == Double.doubleToRawLongBits(fb.value());
        }
        return false;
    }

    private static boolean instUsesVar(IrInst inst, String name) {
        if (inst instanceof BinOp b) return isVar(b.lhs(), name) || isVar(b.rhs(), name);
        if (inst instanceof FNeg fn) return isVar(fn.operand(), name);
        if (inst instanceof Cast c) return isVar(c.value(), name);
        if (inst instanceof Freeze f) return isVar(f.value(), name);
        if (inst instanceof FCmp fc) return isVar(fc.lhs(), name) || isVar(fc.rhs(), name);
        if (inst instanceof ICmp ic) return isVar(ic.lhs(), name) || isVar(ic.rhs(), name);
        if (inst instanceof Select s) return isVar(s.cond(), name) || isVar(s.trueVal(), name) || isVar(s.falseVal(), name);
        if (inst instanceof Load l) return isVar(l.addr(), name);
        if (inst instanceof Store st) return isVar(st.addr(), name) || isVar(st.value(), name);
        if (inst instanceof Gep g) return isVar(g.base(), name) || isVar(g.index(), name);
        if (inst instanceof Call c) {
            for (IrOperand arg : c.args()) {
                if (isVar(arg, name)) return true;
            }
        }
        return false;
    }

    private static Class<?>[] dropOneParam(Class<?>[] params, int idx) {
        Class<?>[] out = new Class<?>[params.length - 1];
        int j = 0;
        for (int i = 0; i < params.length; i++) {
            if (i != idx) out[j++] = params[i];
        }
        return out;
    }

    private static int[] buildPermuteOrder(int paramCount, int targetIdx) {
        int[] order = new int[paramCount];
        order[0] = targetIdx;
        int j = 1;
        for (int i = 0; i < paramCount; i++) {
            if (i != targetIdx) order[j++] = i;
        }
        return order;
    }

    private static java.lang.constant.ClassDesc[] buildParamDescs(int[] paramTypeTags) {
        java.lang.constant.ClassDesc[] params = new java.lang.constant.ClassDesc[paramTypeTags.length];
        for (int i = 0; i < paramTypeTags.length; i++) {
            if (paramTypeTags[i] == intrinsic.vector.VectorKernelGenerator.PT_LONG) params[i] = java.lang.constant.ConstantDescs.CD_long;
            else if (paramTypeTags[i] == intrinsic.vector.VectorKernelGenerator.PT_INT) params[i] = java.lang.constant.ConstantDescs.CD_int;
            else if (paramTypeTags[i] == intrinsic.vector.VectorKernelGenerator.PT_FLOAT) params[i] = java.lang.constant.ConstantDescs.CD_float;
            else if (paramTypeTags[i] == intrinsic.vector.VectorKernelGenerator.PT_DOUBLE) params[i] = java.lang.constant.ConstantDescs.CD_double;
            else throw new IllegalArgumentException("Unknown tag: " + paramTypeTags[i]);
        }
        return params;
    }

    private static MethodHandle wrapWithPreheaderEvaluators(IrFunction fn, Map<String, IrInst> preheaderDefs,
                                                            List<Var> extraScalars, MethodHandle kernel) {
        return wrapWithPreheaderEvaluators(fn, preheaderDefs, extraScalars, kernel, -1, null);
    }

    private static MethodHandle wrapWithPreheaderEvaluators(IrFunction fn, Map<String, IrInst> preheaderDefs,
                                                            List<Var> extraScalars, MethodHandle kernel,
                                                            int reductionKind,
                                                            intrinsic.vector.VectorKernelGenerator.ElementType elemType) {
        try {
            int origCount = fn.params().size();
            Class<?>[] origClasses = new Class<?>[origCount];
            Map<String, Integer> paramIndexByName = new HashMap<>();
            for (int i = 0; i < origCount; i++) {
                IrParam p = fn.params().get(i);
                origClasses[i] = classForIrType(p.type());
                paramIndexByName.put(p.name(), i);
            }
            Class<?> retClass = kernel.type().returnType();
            MethodType origType = MethodType.methodType(retClass, origClasses);
            MethodHandle current = kernel;

            // Bind extra trailing parameters one by one from last to first using foldArguments
            for (int ei = extraScalars.size() - 1; ei >= 0; ei--) {
                Var extra = extraScalars.get(ei);
                Class<?> extraClass = classForIrType(extra.type());
                MethodType evalType = MethodType.methodType(extraClass, origClasses);
                MethodHandle eval = buildPreheaderExprHandle(extra, origClasses, paramIndexByName, preheaderDefs, new HashMap<>());
                if (eval == null) {
                    return null;
                }
                if (!eval.type().equals(evalType)) {
                    eval = eval.asType(evalType);
                }
                int totalParams = origCount + ei + 1;
                int lastIdx = totalParams - 1;
                // Map target params (0..lastIdx-1, lastIdx) to frontClasses (1..lastIdx, 0)
                int[] toFront = new int[totalParams];
                for (int i = 0; i < lastIdx; i++) {
                    toFront[i] = i + 1;
                }
                toFront[lastIdx] = 0;
                Class<?>[] frontClasses = new Class<?>[totalParams];
                frontClasses[0] = extraClass;
                System.arraycopy(origClasses, 0, frontClasses, 1, origCount);
                for (int i = origCount; i < lastIdx; i++) {
                    frontClasses[i + 1] = classForIrType(extraScalars.get(i - origCount).type());
                }
                MethodHandle permuted = MethodHandles.permuteArguments(
                        current, MethodType.methodType(retClass, frontClasses), toFront);
                MethodHandle evalPadded = eval;
                if (ei > 0) {
                    List<Class<?>> extraTrailing = new ArrayList<>(ei);
                    for (int j = 0; j < ei; j++) {
                        extraTrailing.add(classForIrType(extraScalars.get(j).type()));
                    }
                    evalPadded = MethodHandles.dropArguments(eval, origCount, extraTrailing);
                }
                current = MethodHandles.foldArguments(permuted, evalPadded);
            }

            // Guard preheader loads so they only execute when count > 0
            int countIdx = origCount - 1;
            MethodHandle isPos = MethodHandles.lookup().findStatic(
                    HyperLane.class, "isPositive", MethodType.methodType(boolean.class, int.class));
            MethodHandle test = MethodHandles.permuteArguments(
                    MethodHandles.dropArguments(isPos, 1, dropOneParam(origClasses, countIdx)),
                    origType.changeReturnType(boolean.class),
                    buildPermuteOrder(origCount, countIdx));
            MethodHandle noop = reductionIdentityHandle(origType, reductionKind, elemType);
            return MethodHandles.guardWithTest(test, current, noop);
        } catch (Throwable t) {
            return null;
        }
    }

    private static MethodHandle reductionIdentityHandle(MethodType origType, int reductionKind,
                                                          intrinsic.vector.VectorKernelGenerator.ElementType elemType) {
        if (elemType != null) {
            if (reductionKind == intrinsic.vector.VectorKernelGenerator.REDUCE_MIN) {
                Object id;
                if (elemType == intrinsic.vector.VectorKernelGenerator.ElementType.F32) {
                    id = Float.POSITIVE_INFINITY;
                } else if (elemType == intrinsic.vector.VectorKernelGenerator.ElementType.F64) {
                    id = Double.POSITIVE_INFINITY;
                } else if (elemType == intrinsic.vector.VectorKernelGenerator.ElementType.I32) {
                    id = Integer.MAX_VALUE;
                } else {
                    id = Long.MAX_VALUE;
                }
                return MethodHandles.dropArguments(
                        MethodHandles.constant(origType.returnType(), id), 0, origType.parameterList());
            }
            if (reductionKind == intrinsic.vector.VectorKernelGenerator.REDUCE_MAX) {
                Object id;
                if (elemType == intrinsic.vector.VectorKernelGenerator.ElementType.F32) {
                    id = Float.NEGATIVE_INFINITY;
                } else if (elemType == intrinsic.vector.VectorKernelGenerator.ElementType.F64) {
                    id = Double.NEGATIVE_INFINITY;
                } else if (elemType == intrinsic.vector.VectorKernelGenerator.ElementType.I32) {
                    id = Integer.MIN_VALUE;
                } else {
                    id = Long.MIN_VALUE;
                }
                return MethodHandles.dropArguments(
                        MethodHandles.constant(origType.returnType(), id), 0, origType.parameterList());
            }
        }
        return MethodHandles.empty(origType);
    }

    private static Class<?> classForIrType(IrType t) {
        if (t == IrType.PTR || t == IrType.I64) return long.class;
        if (t == IrType.I32 || t == IrType.I16 || t == IrType.I8 || t == IrType.I1) return int.class;
        if (t == IrType.F32) return float.class;
        if (t == IrType.F64) return double.class;
        throw new IllegalArgumentException("Unsupported preheader type: " + t);
    }

    private static MethodHandle buildPreheaderExprHandle(IrOperand op, Class<?>[] origClasses,
                                                         Map<String, Integer> paramIndexByName,
                                                         Map<String, IrInst> preheaderDefs,
                                                         Map<String, MethodHandle> memo) throws Throwable {
        if (op instanceof FloatConst fc) {
            MethodHandle c;
            if (fc.type() == IrType.F32) {
                c = MethodHandles.constant(float.class, (float) fc.value());
            } else {
                c = MethodHandles.constant(double.class, fc.value());
            }
            return MethodHandles.dropArguments(c, 0, origClasses);
        }
        if (op instanceof IntConst ic) {
            MethodHandle c;
            if (ic.type() == IrType.I64 || ic.type() == IrType.PTR) {
                c = MethodHandles.constant(long.class, ic.value());
            } else {
                c = MethodHandles.constant(int.class, (int) ic.value());
            }
            return MethodHandles.dropArguments(c, 0, origClasses);
        }
        if (!(op instanceof Var v)) {
            return null;
        }
        MethodHandle cached = memo.get(v.name());
        if (cached != null) {
            return cached;
        }
        Integer pi = paramIndexByName.get(v.name());
        if (pi != null) {
            MethodHandle id = MethodHandles.identity(origClasses[pi]);
            MethodHandle h = MethodHandles.permuteArguments(
                    MethodHandles.dropArguments(id, 1, dropOneParam(origClasses, pi)),
                    MethodType.methodType(origClasses[pi], origClasses),
                    buildPermuteOrder(origClasses.length, pi));
            memo.put(v.name(), h);
            return h;
        }
        IrInst def = preheaderDefs.get(v.name());
        if (def == null) {
            return null;
        }
        MethodHandles.Lookup hl = MethodHandles.lookup();
        MethodHandle result = null;
        if (def instanceof BinOp b) {
            MethodHandle lhs = buildPreheaderExprHandle(b.lhs(), origClasses, paramIndexByName, preheaderDefs, memo);
            MethodHandle rhs = buildPreheaderExprHandle(b.rhs(), origClasses, paramIndexByName, preheaderDefs, memo);
            if (lhs == null || rhs == null) return null;
            MethodHandle opMh = preheaderBinOpHandle(hl, b.op(), b.type());
            if (opMh == null) return null;
            result = combineUnaryOrBinary(opMh, origClasses, lhs, rhs);
        } else if (def instanceof FNeg fn) {
            MethodHandle operand = buildPreheaderExprHandle(fn.operand(), origClasses, paramIndexByName, preheaderDefs, memo);
            if (operand == null) return null;
            MethodHandle neg = fn.type() == IrType.F32
                    ? hl.findStatic(HyperLane.class, "phFnegF32", MethodType.methodType(float.class, float.class))
                    : hl.findStatic(HyperLane.class, "phFnegF64", MethodType.methodType(double.class, double.class));
            result = MethodHandles.filterReturnValue(operand, neg);
        } else if (def instanceof Load ld && ld.isPlain()) {
            MethodHandle addr = buildPreheaderExprHandle(ld.addr(), origClasses, paramIndexByName, preheaderDefs, memo);
            if (addr == null) return null;
            MethodHandle loadMh = preheaderLoadHandle(hl, ld.type());
            if (loadMh == null) return null;
            result = MethodHandles.filterReturnValue(addr, loadMh);
        } else if (def instanceof Gep g) {
            MethodHandle base = buildPreheaderExprHandle(g.base(), origClasses, paramIndexByName, preheaderDefs, memo);
            MethodHandle idx = buildPreheaderExprHandle(g.index(), origClasses, paramIndexByName, preheaderDefs, memo);
            if (base == null || idx == null) return null;
            MethodHandle gepMh = MethodHandles.insertArguments(
                    hl.findStatic(HyperLane.class, "phGep", MethodType.methodType(long.class, long.class, long.class, long.class)),
                    2, g.strideBytes());
            result = combineUnaryOrBinary(gepMh, origClasses, base, idx.asType(MethodType.methodType(long.class, origClasses)));
        }
        if (result != null) {
            memo.put(v.name(), result);
        }
        return result;
    }

    private static MethodHandle combineUnaryOrBinary(MethodHandle binary, Class<?>[] origClasses,
                                                     MethodHandle lhs, MethodHandle rhs) {
        Class<?> rType = binary.type().returnType();
        Class<?> aType = binary.type().parameterType(0);
        Class<?> bType = binary.type().parameterType(1);
        MethodHandle step1 = MethodHandles.foldArguments(
                MethodHandles.dropArguments(binary, 2, origClasses),
                MethodHandles.dropArguments(lhs, 0, bType));
        MethodHandle step2 = MethodHandles.foldArguments(step1, rhs);
        return step2.asType(MethodType.methodType(rType, origClasses));
    }

    private static MethodHandle preheaderBinOpHandle(MethodHandles.Lookup hl, String op, IrType type) throws Throwable {
        if (type == IrType.F32) {
            if ("fadd".equals(op)) return hl.findStatic(HyperLane.class, "phFaddF32", MethodType.methodType(float.class, float.class, float.class));
            if ("fsub".equals(op)) return hl.findStatic(HyperLane.class, "phFsubF32", MethodType.methodType(float.class, float.class, float.class));
            if ("fmul".equals(op)) return hl.findStatic(HyperLane.class, "phFmulF32", MethodType.methodType(float.class, float.class, float.class));
            if ("fdiv".equals(op)) return hl.findStatic(HyperLane.class, "phFdivF32", MethodType.methodType(float.class, float.class, float.class));
        } else if (type == IrType.F64) {
            if ("fadd".equals(op)) return hl.findStatic(HyperLane.class, "phFaddF64", MethodType.methodType(double.class, double.class, double.class));
            if ("fsub".equals(op)) return hl.findStatic(HyperLane.class, "phFsubF64", MethodType.methodType(double.class, double.class, double.class));
            if ("fmul".equals(op)) return hl.findStatic(HyperLane.class, "phFmulF64", MethodType.methodType(double.class, double.class, double.class));
            if ("fdiv".equals(op)) return hl.findStatic(HyperLane.class, "phFdivF64", MethodType.methodType(double.class, double.class, double.class));
        } else if (type == IrType.I32) {
            if ("add".equals(op)) return hl.findStatic(HyperLane.class, "phAddI32", MethodType.methodType(int.class, int.class, int.class));
            if ("sub".equals(op)) return hl.findStatic(HyperLane.class, "phSubI32", MethodType.methodType(int.class, int.class, int.class));
            if ("mul".equals(op)) return hl.findStatic(HyperLane.class, "phMulI32", MethodType.methodType(int.class, int.class, int.class));
        } else if (type == IrType.I64) {
            if ("add".equals(op)) return hl.findStatic(HyperLane.class, "phAddI64", MethodType.methodType(long.class, long.class, long.class));
            if ("sub".equals(op)) return hl.findStatic(HyperLane.class, "phSubI64", MethodType.methodType(long.class, long.class, long.class));
            if ("mul".equals(op)) return hl.findStatic(HyperLane.class, "phMulI64", MethodType.methodType(long.class, long.class, long.class));
        }
        return null;
    }

    private static MethodHandle preheaderLoadHandle(MethodHandles.Lookup hl, IrType type) throws Throwable {
        if (type == IrType.F32) return hl.findStatic(HyperLane.class, "phLoadF32", MethodType.methodType(float.class, long.class));
        if (type == IrType.F64) return hl.findStatic(HyperLane.class, "phLoadF64", MethodType.methodType(double.class, long.class));
        if (type == IrType.I32) return hl.findStatic(HyperLane.class, "phLoadI32", MethodType.methodType(int.class, long.class));
        if (type == IrType.I64) return hl.findStatic(HyperLane.class, "phLoadI64", MethodType.methodType(long.class, long.class));
        return null;
    }

    private static boolean isPositive(int n) { return n > 0; }
    private static float phFnegF32(float a) { return -a; }
    private static double phFnegF64(double a) { return -a; }
    private static float phFaddF32(float a, float b) { return a + b; }
    private static float phFsubF32(float a, float b) { return a - b; }
    private static float phFmulF32(float a, float b) { return a * b; }
    private static float phFdivF32(float a, float b) { return a / b; }
    private static double phFaddF64(double a, double b) { return a + b; }
    private static double phFsubF64(double a, double b) { return a - b; }
    private static double phFmulF64(double a, double b) { return a * b; }
    private static double phFdivF64(double a, double b) { return a / b; }
    private static int phAddI32(int a, int b) { return a + b; }
    private static int phSubI32(int a, int b) { return a - b; }
    private static int phMulI32(int a, int b) { return a * b; }
    private static long phAddI64(long a, long b) { return a + b; }
    private static long phSubI64(long a, long b) { return a - b; }
    private static long phMulI64(long a, long b) { return a * b; }
    private static long phGep(long base, long idx, long stride) { return base + idx * stride; }
    private static float phLoadF32(long addr) { return Float.intBitsToFloat(jdk.internal.misc.Unsafe.getUnsafe().getIntUnaligned(null, addr)); }
    private static double phLoadF64(long addr) { return Double.longBitsToDouble(jdk.internal.misc.Unsafe.getUnsafe().getLongUnaligned(null, addr)); }
    private static int phLoadI32(long addr) { return jdk.internal.misc.Unsafe.getUnsafe().getIntUnaligned(null, addr); }
    private static long phLoadI64(long addr) { return jdk.internal.misc.Unsafe.getUnsafe().getLongUnaligned(null, addr); }

}
