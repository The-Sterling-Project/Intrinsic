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
package intrinsic.llvm;

import intrinsic.internal.misc.Unsafe;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrModule;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.vector.GemmKernelSpec;
import intrinsic.vector.IntrinsicFloat8;
import intrinsic.vector.Stencil2DKernelSpec;
import intrinsic.vector.VectorKernelGenerator;
import intrinsic.vm.HotSpotMetaspace;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditFixes9RegressionTest {

    private static int redirectTarget(int x) {
        return x + 1;
    }

    private static int redirectReplacement(int x) {
        return x + 2;
    }

    // --- 1. SlpVectorizer.selectMainStraightLineBlock entry reachability ---

    @Test
    void slpRejectsUnreachableStoreBlock() {
        StringBuilder sb = new StringBuilder();
        sb.append("define void @unreachable_stores(ptr %in, ptr %out) {\n");
        sb.append("entry:\n");
        sb.append("  ret void\n");
        sb.append("dead:\n");
        for (int i = 0; i < 4; i++) {
            sb.append("  %pi").append(i).append(" = getelementptr inbounds float, ptr %in, i64 ").append(i).append('\n');
            sb.append("  %x").append(i).append(" = load float, ptr %pi").append(i).append('\n');
            sb.append("  %m").append(i).append(" = fmul float %x").append(i).append(", 2.0\n");
            sb.append("  %a").append(i).append(" = fadd float %m").append(i).append(", 1.0\n");
            sb.append("  %po").append(i).append(" = getelementptr inbounds float, ptr %out, i64 ").append(i).append('\n');
            sb.append("  store float %a").append(i).append(", ptr %po").append(i).append('\n');
        }
        sb.append("  ret void\n}\n");

        IrFunction fn = LlvmIrParser.parse(sb.toString()).functions().get(0);
        assertNull(SlpVectorizer.tryVectorize(fn),
                "Unreachable block containing stores must not be selected by SlpVectorizer");
    }

    @Test
    void slpAcceptsReachableLinearChain() {
        StringBuilder sb = new StringBuilder();
        sb.append("define void @reachable_stores(ptr noalias %in, ptr noalias %out) {\n");
        sb.append("entry:\n");
        sb.append("  br label %body\n");
        sb.append("body:\n");
        for (int i = 0; i < 8; i++) {
            sb.append("  %pi").append(i).append(" = getelementptr inbounds float, ptr %in, i64 ").append(i).append('\n');
            sb.append("  %x").append(i).append(" = load float, ptr %pi").append(i).append('\n');
            sb.append("  %m").append(i).append(" = fmul float %x").append(i).append(", 2.0\n");
            sb.append("  %a").append(i).append(" = fadd float %m").append(i).append(", 1.0\n");
            sb.append("  %po").append(i).append(" = getelementptr inbounds float, ptr %out, i64 ").append(i).append('\n');
            sb.append("  store float %a").append(i).append(", ptr %po").append(i).append('\n');
        }
        sb.append("  ret void\n}\n");

        IrFunction fn = LlvmIrParser.parse(sb.toString()).functions().get(0);
        HyperLane.Result res = SlpVectorizer.tryVectorize(fn);
        assertNotNull(res, "Reachable linear chain should still be vectorized by SlpVectorizer");
        assertTrue(res.handle().isPresent());
    }

    // --- 2. SlpVectorizer.buildSlpTree isolates BuildStats on failed FMA fusion ---

    @Test
    void slpFmaFailureDoesNotPolluteBuildStats() throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("define void @fma_fail(ptr noalias %a, ptr noalias %b, ptr noalias %out, float %c) {\n");
        sb.append("entry:\n");
        for (int i = 0; i < 4; i++) {
            sb.append("  %pa").append(i).append(" = getelementptr inbounds float, ptr %a, i64 ").append(i).append('\n');
            sb.append("  %la").append(i).append(" = load float, ptr %pa").append(i).append('\n');
            sb.append("  %pb").append(i).append(" = getelementptr inbounds float, ptr %b, i64 ").append(i).append('\n');
            sb.append("  %lb").append(i).append(" = load float, ptr %pb").append(i).append('\n');
            sb.append("  %m").append(i).append(" = fmul contract float %la").append(i).append(", %lb").append(i).append('\n');
        }
        // Lanes 0..2 use scalar %c, lane 3 uses constant 1.0, so addC fails after mulA and mulB succeed
        sb.append("  %r0 = fadd contract float %m0, %c\n");
        sb.append("  %r1 = fadd contract float %m1, %c\n");
        sb.append("  %r2 = fadd contract float %m2, %c\n");
        sb.append("  %r3 = fadd contract float %m3, 1.0\n");
        sb.append("  ret void\n}\n");

        IrFunction fn = LlvmIrParser.parse(sb.toString()).functions().get(0);
        Class<?> ctxClass = Class.forName("intrinsic.llvm.SlpVectorizer$BlockContext");
        Constructor<?> ctxCtor = ctxClass.getDeclaredConstructor(IrFunction.class, LlvmIr.IrBlock.class);
        ctxCtor.setAccessible(true);
        Object ctx = ctxCtor.newInstance(fn, fn.blocks().get(0));

        Class<?> statsClass = Class.forName("intrinsic.llvm.SlpVectorizer$BuildStats");
        Constructor<?> statsCtor = statsClass.getDeclaredConstructor();
        statsCtor.setAccessible(true);
        Object stats = statsCtor.newInstance();

        Method buildTree = SlpVectorizer.class.getDeclaredMethod(
                "buildSlpTree", ctxClass, IrOperand[].class, VectorKernelGenerator.ElementType.class, statsClass);
        buildTree.setAccessible(true);

        IrOperand[] roots = new IrOperand[]{
                new LlvmIr.Var("%r0", IrType.F32),
                new LlvmIr.Var("%r1", IrType.F32),
                new LlvmIr.Var("%r2", IrType.F32),
                new LlvmIr.Var("%r3", IrType.F32)
        };
        Object tree = buildTree.invoke(null, ctx, roots, VectorKernelGenerator.ElementType.F32, stats);
        assertNull(tree);

        Field contigLoads = statsClass.getDeclaredField("contigLoads");
        Field gathers = statsClass.getDeclaredField("gathers");
        Field broadcasts = statsClass.getDeclaredField("broadcasts");
        Field opsPerElem = statsClass.getDeclaredField("opsPerElem");
        Field readPtrParams = statsClass.getDeclaredField("readPtrParams");
        contigLoads.setAccessible(true);
        gathers.setAccessible(true);
        broadcasts.setAccessible(true);
        opsPerElem.setAccessible(true);
        readPtrParams.setAccessible(true);

        // Non-FMA fallback visits mulA and mulB once, never double-counted by the failed FMA attempt
        assertEquals(2, contigLoads.getInt(stats), "Failed FMA attempt must not double-count contigLoads");
        assertEquals(0, gathers.getInt(stats));
        assertEquals(0, broadcasts.getInt(stats));
        assertEquals(1, opsPerElem.getInt(stats), "Failed FMA attempt must not double-count opsPerElem");
        assertEquals(Set.of(0, 1), readPtrParams.get(stats));
    }

    // --- 3. LlvmToBytecodeCompiler rejects unsafe uses of nullableHeapAddrVars ---

    private static IrFunction asHeapArrayFn(String ir) {
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrParam> params = List.of(
                new IrParam(IrType.PTR, "%a", false, "[I"),
                new IrParam(IrType.I32, "%pickNull"));
        return new IrFunction(parsed.name(), parsed.returnType(), params, parsed.blocks());
    }

    @Test
    void nullableHeapAddrVarsRejectedInGepCastNonNullCmpAndMemOps() throws Throwable {
        String gepIr = """
                define i32 @null_gep_use(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %m = select i1 %flag, ptr null, ptr %gep
                  %g2 = getelementptr inbounds i32, ptr %m, i64 1
                  %v = load i32, ptr %g2
                  ret i32 %v
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapArrayFn(gepIr))), "null_gep_use"));

        String castIr = """
                define i64 @null_cast_use(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %m = select i1 %flag, ptr null, ptr %gep
                  %i = ptrtoint ptr %m to i64
                  ret i64 %i
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapArrayFn(castIr))), "null_cast_use"));

        String cmpDerivedIr = """
                define i32 @null_cmp_derived(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %m = select i1 %flag, ptr null, ptr %gep
                  %eq = icmp eq ptr %m, %gep
                  %r = zext i1 %eq to i32
                  ret i32 %r
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapArrayFn(cmpDerivedIr))), "null_cmp_derived"));

        String cmpBaseIr = """
                define i32 @null_cmp_base(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %m = select i1 %flag, ptr null, ptr %gep
                  %eq = icmp eq ptr %a, %m
                  %r = zext i1 %eq to i32
                  ret i32 %r
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapArrayFn(cmpBaseIr))), "null_cmp_base"));

        String memcpyIr = """
                define void @null_memcpy_use(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %m = select i1 %flag, ptr null, ptr %gep
                  call void @llvm.memcpy.p0.p0.i64(ptr %m, ptr %gep, i64 4, i1 false)
                  ret void
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapArrayFn(memcpyIr))), "null_memcpy_use"));

        String memmoveIr = """
                define void @null_memmove_use(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %m = select i1 %flag, ptr null, ptr %gep
                  call void @llvm.memmove.p0.p0.i64(ptr %gep, ptr %m, i64 4, i1 false)
                  ret void
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapArrayFn(memmoveIr))), "null_memmove_use"));

        String memsetIr = """
                define void @null_memset_use(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %m = select i1 %flag, ptr null, ptr %gep
                  call void @llvm.memset.p0.i64(ptr %m, i8 0, i64 4, i1 false)
                  ret void
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapArrayFn(memsetIr))), "null_memset_use"));

        // Confirm null comparison itself remains supported
        String cmpNullIr = """
                define i32 @null_cmp_null(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %m = select i1 %flag, ptr null, ptr %gep
                  %eq = icmp eq ptr %m, null
                  %r = zext i1 %eq to i32
                  ret i32 %r
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapArrayFn(cmpNullIr))), "null_cmp_null");
        int[] data = new int[]{1, 2, 3, 4};
        assertEquals(1, (int) mh.invoke(data, 1));
        assertEquals(0, (int) mh.invoke(data, 0));
    }

    private static IrFunction asTwoHeapArrayFn(String ir) {
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrParam> params = List.of(
                new IrParam(IrType.PTR, "%a", false, "[I"),
                new IrParam(IrType.PTR, "%b", false, "[I"),
                new IrParam(IrType.I32, "%pickNull"));
        return new IrFunction(parsed.name(), parsed.returnType(), params, parsed.blocks());
    }

    private static IrFunction asHeapAndRawPtrFn(String ir) {
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrParam> params = List.of(
                new IrParam(IrType.PTR, "%a", false, "[I"),
                new IrParam(IrType.PTR, "%raw"),
                new IrParam(IrType.I32, "%pickNull"));
        return new IrFunction(parsed.name(), parsed.returnType(), params, parsed.blocks());
    }

    @Test
    void nullableHeapAddrVarsRejectedInSelectPhiStoreAndRet() {
        String chainedSelectIr = """
                define i32 @null_select_chain(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag1 = icmp eq i32 %pickNull, 1
                  %flag2 = icmp eq i32 %pickNull, 2
                  %m1 = select i1 %flag1, ptr null, ptr %gep
                  %m2 = select i1 %flag2, ptr %m1, ptr null
                  %v = load i32, ptr %m2
                  ret i32 %v
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapArrayFn(chainedSelectIr))), "null_select_chain"));

        String mixedSelectIr = """
                define i32 @null_select_mixed(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag1 = icmp eq i32 %pickNull, 1
                  %flag2 = icmp eq i32 %pickNull, 2
                  %m1 = select i1 %flag1, ptr null, ptr %gep
                  %m2 = select i1 %flag2, ptr %m1, ptr %gep
                  %v = load i32, ptr %m2
                  ret i32 %v
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapArrayFn(mixedSelectIr))), "null_select_mixed"));

        String chainedPhiIr = """
                define i32 @null_phi_chain(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag1 = icmp eq i32 %pickNull, 1
                  %flag2 = icmp eq i32 %pickNull, 2
                  %m1 = select i1 %flag1, ptr null, ptr %gep
                  br i1 %flag2, label %then, label %else
                then:
                  br label %merge
                else:
                  br label %merge
                merge:
                  %m2 = phi ptr [ %m1, %then ], [ null, %else ]
                  %v = load i32, ptr %m2
                  ret i32 %v
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapArrayFn(chainedPhiIr))), "null_phi_chain"));

        String storeValIr = """
                define void @null_store_val(ptr %a, ptr %raw, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %m = select i1 %flag, ptr null, ptr %gep
                  store ptr %m, ptr %raw
                  ret void
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapAndRawPtrFn(storeValIr))), "null_store_val"));

        String retValIr = """
                define ptr @null_ret_val(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %m = select i1 %flag, ptr null, ptr %gep
                  ret ptr %m
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapArrayFn(retValIr))), "null_ret_val"));
    }

    @Test
    void freezeRejectedOnHeapBaseDerivedAndNullablePointers() {
        String freezeBaseIr = """
                define i32 @freeze_base(ptr %a, i32 %pickNull) {
                entry:
                  %f = freeze ptr %a
                  %v = load i32, ptr %f
                  ret i32 %v
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapArrayFn(freezeBaseIr))), "freeze_base"));

        String freezeDerivedIr = """
                define i32 @freeze_derived(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %f = freeze ptr %gep
                  %v = load i32, ptr %f
                  ret i32 %v
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapArrayFn(freezeDerivedIr))), "freeze_derived"));

        String freezeNullableIr = """
                define i32 @freeze_nullable(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %m = select i1 %flag, ptr null, ptr %gep
                  %f = freeze ptr %m
                  %v = load i32, ptr %f
                  ret i32 %v
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapArrayFn(freezeNullableIr))), "freeze_nullable"));
    }

    @Test
    void nullableHeapAddrVarsIcmpRestrictedToNullOrSelfEqNe() throws Throwable {
        String cmpDistinctArraysEqIr = """
                define i32 @null_cmp_two_arrays_eq(ptr %a, ptr %b, i32 %pickNull) {
                entry:
                  %ga = getelementptr inbounds i32, ptr %a, i64 1
                  %gb = getelementptr inbounds i32, ptr %b, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %ma = select i1 %flag, ptr null, ptr %ga
                  %mb = select i1 %flag, ptr null, ptr %gb
                  %eq = icmp eq ptr %ma, %mb
                  %r = zext i1 %eq to i32
                  ret i32 %r
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asTwoHeapArrayFn(cmpDistinctArraysEqIr))), "null_cmp_two_arrays_eq"));

        String cmpDistinctArraysNeIr = """
                define i32 @null_cmp_two_arrays_ne(ptr %a, ptr %b, i32 %pickNull) {
                entry:
                  %ga = getelementptr inbounds i32, ptr %a, i64 1
                  %gb = getelementptr inbounds i32, ptr %b, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %ma = select i1 %flag, ptr null, ptr %ga
                  %mb = select i1 %flag, ptr null, ptr %gb
                  %ne = icmp ne ptr %ma, %mb
                  %r = zext i1 %ne to i32
                  ret i32 %r
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asTwoHeapArrayFn(cmpDistinctArraysNeIr))), "null_cmp_two_arrays_ne"));

        String cmpOffHeapIr = """
                define i32 @null_cmp_offheap(ptr %a, ptr %raw, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %m = select i1 %flag, ptr null, ptr %gep
                  %eq = icmp eq ptr %m, %raw
                  %r = zext i1 %eq to i32
                  ret i32 %r
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapAndRawPtrFn(cmpOffHeapIr))), "null_cmp_offheap"));

        String cmpOrderedSltIr = """
                define i32 @null_cmp_slt(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %m = select i1 %flag, ptr null, ptr %gep
                  %lt = icmp slt ptr %m, null
                  %r = zext i1 %lt to i32
                  ret i32 %r
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapArrayFn(cmpOrderedSltIr))), "null_cmp_slt"));

        String cmpOrderedUltIr = """
                define i32 @null_cmp_ult(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %m = select i1 %flag, ptr null, ptr %gep
                  %lt = icmp ult ptr %m, null
                  %r = zext i1 %lt to i32
                  ret i32 %r
                }
                """;
        assertThrows(UnsupportedOperationException.class, () ->
                LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(asHeapArrayFn(cmpOrderedUltIr))), "null_cmp_ult"));

        // Confirm eq/ne against null and identical Var remain supported
        String cmpSelfNeNullIr = """
                define i32 @null_cmp_self_and_ne_null(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %m = select i1 %flag, ptr null, ptr %gep
                  %selfEq = icmp eq ptr %m, %m
                  %neNull = icmp ne ptr %m, null
                  %s = zext i1 %selfEq to i32
                  %n = zext i1 %neNull to i32
                  %t = shl i32 %s, 1
                  %r = or i32 %t, %n
                  ret i32 %r
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIrModule(
                new IrModule(List.of(asHeapArrayFn(cmpSelfNeNullIr))), "null_cmp_self_and_ne_null");
        int[] data = new int[]{1, 2, 3, 4};
        assertEquals(2, (int) mh.invoke(data, 1));
        assertEquals(3, (int) mh.invoke(data, 0));
    }

    // --- 4. VectorKernelGenerator.emitTiledGemmKernel guards ldc <= 0 when k == 0 ---

    @Test
    void gemmKZeroRespectsNonPositiveLdcGuard() throws Throwable {
        int[] tags = {
                VectorKernelGenerator.PT_LONG, VectorKernelGenerator.PT_LONG, VectorKernelGenerator.PT_LONG,
                VectorKernelGenerator.PT_INT, VectorKernelGenerator.PT_INT, VectorKernelGenerator.PT_INT,
                VectorKernelGenerator.PT_INT, VectorKernelGenerator.PT_INT, VectorKernelGenerator.PT_INT
        };
        GemmKernelSpec spec = new GemmKernelSpec(
                VectorKernelGenerator.ElementType.F32, tags,
                0, 1, 2, 3, 4, 5, 6, 7, 8,
                false, 4, 16, 16);
        MethodHandle mh = VectorKernelGenerator.emitTiledGemmKernel(spec, IntrinsicFloat8.emitter(), false);

        long aBuf = Unsafe.allocateMemory(16 * 4L);
        long bBuf = Unsafe.allocateMemory(16 * 4L);
        long cBuf = Unsafe.allocateMemory(16 * 4L);
        try {
            for (int i = 0; i < 16; i++) {
                Unsafe.putFloat(cBuf + i * 4L, 42.0f);
            }
            // With k == 0 and ldc <= 0, kernel must exit cleanly to done without touching cBuf
            mh.invokeExact(aBuf, bBuf, cBuf, 4, 4, 0, 4, 4, 0);
            mh.invokeExact(aBuf, bBuf, cBuf, 4, 4, 0, 4, 4, -1);
            for (int i = 0; i < 16; i++) {
                assertEquals(42.0f, Unsafe.getFloat(cBuf + i * 4L), 0.0f);
            }
            // With k == 0 and valid ldc, overwrite mode still zeroes C
            mh.invokeExact(aBuf, bBuf, cBuf, 4, 4, 0, 4, 4, 4);
            for (int i = 0; i < 16; i++) {
                assertEquals(0.0f, Unsafe.getFloat(cBuf + i * 4L), 0.0f);
            }
        } finally {
            Unsafe.freeMemory(aBuf);
            Unsafe.freeMemory(bBuf);
            Unsafe.freeMemory(cBuf);
        }
    }

    // --- 5. VectorKernelGenerator.emit2DStencilKernel widens y before adding tapDy ---

    @Test
    void stencil2DWidensYBeforeAddingTapDy() throws Throwable {
        int[] tags = {
                VectorKernelGenerator.PT_LONG, VectorKernelGenerator.PT_INT,
                VectorKernelGenerator.PT_LONG, VectorKernelGenerator.PT_INT,
                VectorKernelGenerator.PT_INT, VectorKernelGenerator.PT_INT,
                VectorKernelGenerator.PT_INT, VectorKernelGenerator.PT_INT
        };
        int[] tapDy = {2};
        int[] tapDx = {0};
        long[] weights = {Integer.toUnsignedLong(Float.floatToRawIntBits(3.0f))};
        int[] weightParams = {-1};
        Stencil2DKernelSpec spec = new Stencil2DKernelSpec(
                VectorKernelGenerator.ElementType.F32, tags,
                0, 1, 2, 3,
                4, 0, 5, 0, 6, 0, 7, 0,
                tapDy, tapDx, weights, weightParams);
        MethodHandle mh = VectorKernelGenerator.emit2DStencilKernel(spec, IntrinsicFloat8.emitter(), false);

        long inBuf = Unsafe.allocateMemory(16 * 4L);
        long outBuf = Unsafe.allocateMemory(16 * 4L);
        try {
            Unsafe.putFloat(inBuf, 7.0f);
            Unsafe.putFloat(outBuf, -1.0f);
            int yStart = Integer.MAX_VALUE - 1;
            int yEnd = Integer.MAX_VALUE;
            // (long) yStart + 2 == 2147483648L, while 32-bit int (yStart + 2) wraps to -2147483648
            long inBase = inBuf - (((long) yStart + 2L) * 4L);
            long outBase = outBuf - ((long) yStart * 4L);
            mh.invokeExact(inBase, 1, outBase, 1, yStart, yEnd, 0, 1);
            assertEquals(21.0f, Unsafe.getFloat(outBuf), 1e-5f);
        } finally {
            Unsafe.freeMemory(inBuf);
            Unsafe.freeMemory(outBuf);
        }
    }

    // --- 6..10. HotSpotMetaspace pointer readability and unsigned wrap guards ---

    @Test
    void hotSpotMetaspaceMethodOfResolvesValidMethod() throws Exception {
        if (!HotSpotMetaspace.isAvailable()) {
            return;
        }
        Method m = AuditFixes9RegressionTest.class.getDeclaredMethod("redirectTarget", int.class);
        long ptr = HotSpotMetaspace.methodOf(m);
        assertTrue(ptr != 0L && (ptr & 0x7L) == 0L);
    }

    @Test
    void hotSpotMetaspaceConstantPoolSymbolRejectsWrapAndInvalidArgs() throws Exception {
        Method m = HotSpotMetaspace.class.getDeclaredMethod("constantPoolSymbol", long.class, int.class);
        m.setAccessible(true);
        assertNull(m.invoke(null, 0L, 1));
        assertNull(m.invoke(null, -8L, 1));
        assertNull(m.invoke(null, -8L, 0));
        assertNull(m.invoke(null, -8L, 65536));
    }

    @Test
    void hotSpotMetaspaceReadSymbolAndRawDirectRejectUnsignedWrap() throws Exception {
        Method readSymbol = HotSpotMetaspace.class.getDeclaredMethod("readSymbol", long.class);
        readSymbol.setAccessible(true);
        assertNull(readSymbol.invoke(null, -8L));
        assertNull(readSymbol.invoke(null, 0L));

        Method readSymbolRawDirect = HotSpotMetaspace.class.getDeclaredMethod(
                "readSymbolRawDirect", long.class, long.class, long.class);
        readSymbolRawDirect.setAccessible(true);
        assertNull(readSymbolRawDirect.invoke(null, -8L, 16L, 24L));
        assertNull(readSymbolRawDirect.invoke(null, -16L, 32L, 40L));
        assertNull(readSymbolRawDirect.invoke(null, -16L, 8L, 24L));
    }

    @Test
    void hotSpotMetaspaceRedirectMethodDoesNotMutateTargetFlagsOnUnlinkedReplacement() throws Exception {
        if (!HotSpotMetaspace.isAvailable()) {
            return;
        }
        Field i2iField = HotSpotMetaspace.class.getDeclaredField("METHOD_I2I_ENTRY_OFFSET");
        i2iField.setAccessible(true);
        long i2iOffset = i2iField.getLong(null);

        Method target = AuditFixes9RegressionTest.class.getDeclaredMethod("redirectTarget", int.class);
        Method repl = AuditFixes9RegressionTest.class.getDeclaredMethod("redirectReplacement", int.class);
        long replPtr = HotSpotMetaspace.methodOf(repl);

        boolean origForce = HotSpotMetaspace.isForceInline(target);
        boolean origDont = HotSpotMetaspace.isDontInline(target);
        long origI2i = Unsafe.getAddress(replPtr + i2iOffset);
        try {
            HotSpotMetaspace.setForceInline(target, true);
            HotSpotMetaspace.setDontInline(target, false);
            Unsafe.putAddress(replPtr + i2iOffset, 0L);
            Unsafe.storeFence();

            assertThrows(IllegalStateException.class, () -> HotSpotMetaspace.redirectMethod(target, repl));
            assertEquals(true, HotSpotMetaspace.isForceInline(target),
                    "Failed redirectMethod validation must not clear target force_inline flag");
            assertEquals(false, HotSpotMetaspace.isDontInline(target),
                    "Failed redirectMethod validation must not set target dont_inline flag");
        } finally {
            Unsafe.putAddress(replPtr + i2iOffset, origI2i);
            Unsafe.storeFence();
            HotSpotMetaspace.setForceInline(target, origForce);
            HotSpotMetaspace.setDontInline(target, origDont);
        }
    }

    @Test
    void hotSpotMetaspaceMatchesKlassNameRejectsUnsignedWrap() throws Exception {
        Method matchesKlassNameRaw = HotSpotMetaspace.class.getDeclaredMethod(
                "matchesKlassNameRaw", long.class, Class.class, long.class, long.class, long.class);
        matchesKlassNameRaw.setAccessible(true);
        assertFalse((boolean) matchesKlassNameRaw.invoke(
                null, -8L, AuditFixes9RegressionTest.class, 16L, 0L, 6L));

        Method matchesKlassName = HotSpotMetaspace.class.getDeclaredMethod(
                "matchesKlassName", long.class, Class.class);
        matchesKlassName.setAccessible(true);
        assertFalse((boolean) matchesKlassName.invoke(null, -8L, AuditFixes9RegressionTest.class));
    }
}
