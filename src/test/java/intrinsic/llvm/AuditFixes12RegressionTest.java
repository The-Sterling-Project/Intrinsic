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

import intrinsic.Intrinsic;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.Cast;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.Gep;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrModule;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.OpFlags;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.pass.InstCombinePass;
import intrinsic.llvm.pass.IrPassContext;
import intrinsic.llvm.pass.Mem2RegPass;
import java.lang.invoke.MethodHandle;
import java.util.List;
import java.util.Map;
import intrinsic.internal.misc.Unsafe;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class AuditFixes12RegressionTest {

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void heapArrayGepLoadUsesCorrectArrayBaseOffsetDescriptor() throws Throwable {
        IrFunction fn = new IrFunction(
                "heapLoad",
                IrType.I32,
                List.of(
                        new IrParam(IrType.PTR, "arr", false, "[I"),
                        new IrParam(IrType.I32, "idx")
                ),
                List.of(
                        new IrBlock("entry", List.of(), List.of(
                                new Gep("p", 4, new Var("arr", IrType.PTR), new Var("idx", IrType.I32)),
                                new Load("v", IrType.I32, new Var("p", IrType.PTR))
                        ), new Ret(IrType.I32, new Var("v", IrType.I32)))
                )
        );
        IrModule mod = new IrModule(List.of(fn));
        MethodHandle mh = LlvmToBytecodeCompiler.compileIrModule(mod, "heapLoad");
        int[] arr = {10, 20, 30, 40};
        assertEquals(10, (int) mh.invoke(arr, 0));
        assertEquals(30, (int) mh.invoke(arr, 2));
        assertEquals(40, (int) mh.invoke(arr, 3));
    }

    @Test
    void heapArrayPhiMergesBaseAndDerivedPointer() throws Throwable {
        IrFunction fn = new IrFunction(
                "heapPhi",
                IrType.I32,
                List.of(
                        new IrParam(IrType.PTR, "arr", false, "[I"),
                        new IrParam(IrType.I1, "cond")
                ),
                List.of(
                        new IrBlock("entry", List.of(), List.of(),
                                new CondBr(new Var("cond", IrType.I1), "left", "right")),
                        new IrBlock("left", List.of(), List.of(
                                new Gep("p1", 4, new Var("arr", IrType.PTR), new IntConst(1, IrType.I32))
                        ), new Br("merge")),
                        new IrBlock("right", List.of(), List.of(),
                                new Br("merge")),
                        new IrBlock("merge", List.of(
                                new IrPhi("p", IrType.PTR, List.of(
                                        new IrIncoming(new Var("p1", IrType.PTR), "left"),
                                        new IrIncoming(new Var("arr", IrType.PTR), "right")
                                ))
                        ), List.of(
                                new Load("v", IrType.I32, new Var("p", IrType.PTR))
                        ), new Ret(IrType.I32, new Var("v", IrType.I32)))
                )
        );
        IrModule mod = new IrModule(List.of(fn));
        MethodHandle mh = LlvmToBytecodeCompiler.compileIrModule(mod, "heapPhi");
        int[] arr = {10, 20, 30, 40};
        assertEquals(20, (int) mh.invoke(arr, 1));
        assertEquals(10, (int) mh.invoke(arr, 0));
    }

    @Test
    void axpyF32RejectsPermutedParameterOrder() throws Throwable {
        String ir = """
                define void @axpy_permuted(ptr %x, ptr %y, ptr %dst, float %alpha, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %xi.ptr = getelementptr float, ptr %x, i32 %i
                  %xi = load float, ptr %xi.ptr
                  %yi.ptr = getelementptr float, ptr %y, i32 %i
                  %yi = load float, ptr %yi.ptr
                  %scaled = fmul float %alpha, %xi
                  %sum = fadd float %scaled, %yi
                  %dst.ptr = getelementptr float, ptr %dst, i32 %i
                  store float %sum, ptr %dst.ptr
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "axpy_permuted");
        // Permuted param order must not be matched as the canonical axpy kernel.
        // The function must still produce correct results.
        int n = 257;
        long x = Unsafe.allocateMemory((long) n * 4L);
        long y = Unsafe.allocateMemory((long) n * 4L);
        long dst = Unsafe.allocateMemory((long) n * 4L);
        try {
            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(null, x + (long) i * 4L, i * 0.5f);
                Unsafe.putFloat(null, y + (long) i * 4L, 100f - i);
                Unsafe.putFloat(null, dst + (long) i * 4L, -1f);
            }
            mh.invokeExact(x, y, dst, 2.0f, n);
            for (int i = 0; i < n; i++) {
                float expected = 2.0f * (i * 0.5f) + (100f - i);
                assertEquals(expected, Unsafe.getFloat(null, dst + (long) i * 4L), 1e-5f, "i=" + i);
            }
        } finally {
            Unsafe.freeMemory(x);
            Unsafe.freeMemory(y);
            Unsafe.freeMemory(dst);
        }
    }

    @Test
    void expressionTreeUnitStrideSpecializationPreservesOutputStride() throws Throwable {
        String ir = """
                define void @strided_out_dyn_in(ptr %a, ptr %b, ptr %dst, i32 %stride, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %off = mul i32 %i, %stride
                  %ap = getelementptr float, ptr %a, i32 %off
                  %bp = getelementptr float, ptr %b, i32 %off
                  %av = load float, ptr %ap, align 4
                  %bv = load float, ptr %bp, align 4
                  %sum = fadd float %av, %bv
                  %i2 = shl i32 %i, 1
                  %dp = getelementptr float, ptr %dst, i32 %i2
                  store float %sum, ptr %dp, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "strided_out_dyn_in");

        int n = 257;
        long a = Unsafe.allocateMemory((long) n * 4L);
        long b = Unsafe.allocateMemory((long) n * 4L);
        long dst = Unsafe.allocateMemory((long) n * 2L * 4L);
        try {
            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(null, a + (long) i * 4L, i + 1.0f);
                Unsafe.putFloat(null, b + (long) i * 4L, i * 0.25f);
            }
            for (int i = 0; i < n * 2; i++) {
                Unsafe.putFloat(null, dst + (long) i * 4L, -999f);
            }
            // stride == 1 triggers the unit-stride input specialization.
            // The output has const stride 2 and must remain strided.
            mh.invokeExact(a, b, dst, 1, n);
            for (int i = 0; i < n; i++) {
                float expected = (i + 1.0f) + (i * 0.25f);
                assertEquals(expected, Unsafe.getFloat(null, dst + (long) (i * 2) * 4L), 1e-5f, "dst[" + (i * 2) + "]");
                assertEquals(-999f, Unsafe.getFloat(null, dst + (long) (i * 2 + 1) * 4L), 0.0f, "gap[" + (i * 2 + 1) + "]");
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(dst);
        }
    }

    @Test
    void reductionRejectsSkipPathEarlyReturnWithWrongSeed() throws Throwable {
        String ir = """
                define float @bad_skip(ptr %p, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %early
                early:
                  ret float 42.0
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %acc = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
                  %ptr = getelementptr float, ptr %p, i32 %i
                  %v = load float, ptr %ptr, align 4
                  %acc.next = fadd reassoc float %acc, %v
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret float %acc.next
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "bad_skip");
        int n = 8;
        long p = Unsafe.allocateMemory((long) n * 4L);
        try {
            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(null, p + (long) i * 4L, i + 1.0f);
            }
            // When n <= 0 the skip path must return 42.0, not the reduction seed 0.0.
            float skip = (float) mh.invokeExact(p, 0);
            assertEquals(42.0f, skip, 0.0f);

            float sum = (float) mh.invokeExact(p, n);
            assertEquals(36.0f, sum, 1e-4f);
        } finally {
            Unsafe.freeMemory(p);
        }
    }

    @Test
    void volatileGatherIndexLoadIsNotSilentlyDroppedInReduction() throws Throwable {
        String ir = """
                define float @gather_sum_volatile(ptr %data, ptr %idx, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %acc = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
                  %ip = getelementptr i32, ptr %idx, i32 %i
                  %index = load volatile i32, ptr %ip, align 4
                  %dp = getelementptr float, ptr %data, i32 %index
                  %v = load float, ptr %dp, align 4
                  %acc.next = fadd reassoc float %acc, %v
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  %ret = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
                  ret float %ret
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "gather_sum_volatile");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertFalse(report != null && report.vectorized()
                && report.pattern() != null && report.pattern().contains("getvExpr"),
                "volatile gather index load must not be classified as a plain gather index: " + report);

        int n = 16;
        long data = Unsafe.allocateMemory((long) n * 4L);
        long idx = Unsafe.allocateMemory((long) n * 4L);
        try {
            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(null, data + (long) i * 4L, (float) (i + 1));
                Unsafe.putInt(null, idx + (long) i * 4L, n - 1 - i);
            }
            float result = (float) mh.invokeExact(data, idx, n);
            assertEquals(136.0f, result, 1e-4f);
        } finally {
            Unsafe.freeMemory(data);
            Unsafe.freeMemory(idx);
        }
    }

    @Test
    void volatileGatherIndexLoadIsNotSilentlyDroppedInExprTree() throws Throwable {
        String ir = """
                define void @gather_copy_volatile(ptr %data, ptr %idx, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %ip = getelementptr i32, ptr %idx, i32 %i
                  %index = load volatile i32, ptr %ip, align 4
                  %dp = getelementptr float, ptr %data, i32 %index
                  %v = load float, ptr %dp, align 4
                  %op = getelementptr float, ptr %out, i32 %i
                  store float %v, ptr %op, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "gather_copy_volatile");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertFalse(report != null && report.vectorized()
                && report.pattern() != null && report.pattern().contains("getvExpr"),
                "volatile gather index load must not be classified as a plain gather index: " + report);

        int n = 16;
        long data = Unsafe.allocateMemory((long) n * 4L);
        long idx = Unsafe.allocateMemory((long) n * 4L);
        long out = Unsafe.allocateMemory((long) n * 4L);
        try {
            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(null, data + (long) i * 4L, (float) (i + 10));
                Unsafe.putInt(null, idx + (long) i * 4L, n - 1 - i);
                Unsafe.putFloat(null, out + (long) i * 4L, 0f);
            }
            mh.invokeExact(data, idx, out, n);
            for (int i = 0; i < n; i++) {
                float expected = (float) ((n - 1 - i) + 10);
                assertEquals(expected, Unsafe.getFloat(null, out + (long) i * 4L), 1e-5f, "i=" + i);
            }
        } finally {
            Unsafe.freeMemory(data);
            Unsafe.freeMemory(idx);
            Unsafe.freeMemory(out);
        }
    }

    @Test
    void nonZeroMemsetOnPtrAllocaUsesIntegerChunkType() {
        String ir = """
                define ptr @memset_ptr() {
                entry:
                  %p = alloca ptr, align 8
                  call void @llvm.memset.p0.i64(ptr %p, i8 1, i64 8, i1 false)
                  %v = load ptr, ptr %p, align 8
                  ret ptr %v
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> outBlocks = new Mem2RegPass().run(fn.blocks(), new IrPassContext(new java.util.HashMap<>(), fn.params()));
        IrFunction out = new IrFunction(fn.name(), fn.returnType(), fn.params(), outBlocks);
        for (IrBlock b : out.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Store st) {
                    assertFalse(st.type() == IrType.PTR && st.value() instanceof IntConst,
                            "non-zero memset on alloca ptr must not produce store ptr of integer constant: " + st);
                }
            }
        }
    }

    @Test
    void crossTypeMemcpyIntoPtrAllocaUsesIntegerChunkType() {
        String ir = """
                define ptr @memcpy_ptr() {
                entry:
                  %src = alloca i64, align 8
                  %dst = alloca ptr, align 8
                  store i64 42, ptr %src, align 8
                  call void @llvm.memcpy.p0.p0.i64(ptr %dst, ptr %src, i64 8, i1 false)
                  %v = load ptr, ptr %dst, align 8
                  ret ptr %v
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> outBlocks = new Mem2RegPass().run(fn.blocks(), new IrPassContext(new java.util.HashMap<>(), fn.params()));
        IrFunction out = new IrFunction(fn.name(), fn.returnType(), fn.params(), outBlocks);
        for (IrBlock b : out.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Store st) {
                    assertFalse(st.type() == IrType.PTR && st.value() instanceof IntConst,
                            "cross-type memcpy into alloca ptr must not produce store ptr of integer constant: " + st);
                }
            }
        }
    }

    @Test
    void truncZextWideningDropsPoisonGeneratingFlags() {
        // trunc nuw nsw (zext i8 %x to i64) to i32  =>  zext i8 %x to i32 (no nuw/nsw/nneg)
        IrFunction fn = new IrFunction("f", IrType.I32, List.of(new IrParam(IrType.I8, "x")), List.of(
                new IrBlock("entry", List.of(), List.of(
                        new Cast("wide", "zext", IrType.I8, new Var("x", IrType.I8), IrType.I64, OpFlags.NONE),
                        new Cast("narrow", "trunc", IrType.I64, new Var("wide", IrType.I64), IrType.I32, OpFlags.NUW | OpFlags.NSW)
                ), new Ret(IrType.I32, new Var("narrow", IrType.I32)))
        ));
        List<IrBlock> outBlocks = new InstCombinePass().run(fn.blocks(), new IrPassContext(new java.util.HashMap<>(), fn.params()));
        Cast widened = null;
        for (IrBlock b : outBlocks) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Cast c && c.dest().equals("narrow")) {
                    widened = c;
                }
            }
        }
        assertNotNull(widened, "expected combined cast");
        assertEquals("zext", widened.op());
        assertEquals(IrType.I8, widened.srcType());
        assertEquals(IrType.I32, widened.dstType());
        assertEquals(OpFlags.NONE, widened.flags(), "trunc nuw/nsw must not be carried onto widened zext");
    }

    @Test
    void truncSextWideningDropsPoisonGeneratingFlags() {
        IrFunction fn = new IrFunction("f", IrType.I32, List.of(new IrParam(IrType.I8, "x")), List.of(
                new IrBlock("entry", List.of(), List.of(
                        new Cast("wide", "sext", IrType.I8, new Var("x", IrType.I8), IrType.I64, OpFlags.NONE),
                        new Cast("narrow", "trunc", IrType.I64, new Var("wide", IrType.I64), IrType.I32, OpFlags.NUW | OpFlags.NSW)
                ), new Ret(IrType.I32, new Var("narrow", IrType.I32)))
        ));
        List<IrBlock> outBlocks = new InstCombinePass().run(fn.blocks(), new IrPassContext(new java.util.HashMap<>(), fn.params()));
        Cast widened = null;
        for (IrBlock b : outBlocks) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Cast c && c.dest().equals("narrow")) {
                    widened = c;
                }
            }
        }
        assertNotNull(widened, "expected combined cast");
        assertEquals("sext", widened.op());
        assertEquals(IrType.I8, widened.srcType());
        assertEquals(IrType.I32, widened.dstType());
        assertEquals(OpFlags.NONE, widened.flags(), "trunc nuw/nsw must not be carried onto widened sext");
    }
}
