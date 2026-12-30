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
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.Gep;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrModule;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.NullPtr;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.vector.SlpStorePack;
import intrinsic.vm.HotSpotMetaspace;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditFixes8RegressionTest {

    // --- 1. SlpVectorizer store-pack ordering and WAW overlap guards ---

    @Test
    void slpPreservesDisjointWawStorePackOrder() throws Throwable {
        // Param index 2 (%a) is stored BEFORE param index 1 (%b), so lexicographical key sorting would reverse them
        StringBuilder sb = new StringBuilder();
        sb.append("define void @waw_disjoint(ptr %in, ptr %b, ptr %a) {\nentry:\n");
        for (int i = 0; i < 16; i++) {
            sb.append("  %pi").append(i).append(" = getelementptr inbounds float, ptr %in, i64 ").append(i).append('\n');
        }
        for (int i = 0; i < 8; i++) {
            sb.append("  %x").append(i).append(" = load float, ptr %pi").append(i).append('\n');
        }
        for (int i = 0; i < 8; i++) {
            sb.append("  %y").append(i).append(" = load float, ptr %pi").append(i + 8).append('\n');
        }
        for (int i = 0; i < 8; i++) {
            sb.append("  %ax").append(i).append(" = fmul float %x").append(i).append(", 2.0\n");
        }
        for (int i = 0; i < 8; i++) {
            sb.append("  %axp").append(i).append(" = fadd float %ax").append(i).append(", 1.0\n");
        }
        for (int i = 0; i < 8; i++) {
            sb.append("  %by").append(i).append(" = fmul float %y").append(i).append(", 3.0\n");
        }
        for (int i = 0; i < 8; i++) {
            sb.append("  %byp").append(i).append(" = fadd float %by").append(i).append(", 10.0\n");
        }
        for (int i = 0; i < 8; i++) {
            sb.append("  %pa").append(i).append(" = getelementptr inbounds float, ptr %a, i64 ").append(i).append('\n');
        }
        for (int i = 0; i < 8; i++) {
            sb.append("  store float %axp").append(i).append(", ptr %pa").append(i).append('\n');
        }
        for (int i = 0; i < 8; i++) {
            sb.append("  %pb").append(i).append(" = getelementptr inbounds float, ptr %b, i64 ").append(i).append('\n');
        }
        for (int i = 0; i < 8; i++) {
            sb.append("  store float %byp").append(i).append(", ptr %pb").append(i).append('\n');
        }
        sb.append("  ret void\n}\n");

        IrFunction fn = LlvmIrParser.parse(sb.toString()).functions().get(0);
        HyperLane.Result res = SlpVectorizer.tryVectorize(fn);
        assertNotNull(res, "Disjoint WAW SLP store packs should vectorize in program order");
        assertTrue(res.handle().isPresent(), "Expected a compiled SLP MethodHandle");
        MethodHandle mh = res.handle().get();

        long inBuf = Unsafe.allocateMemory(16 * 4L);
        long outBuf = Unsafe.allocateMemory(8 * 4L);
        try {
            for (int i = 0; i < 16; i++) {
                Unsafe.putFloat(inBuf + i * 4L, (float) (i + 1));
            }
            for (int i = 0; i < 8; i++) {
                Unsafe.putFloat(outBuf + i * 4L, -1.0f);
            }
            // Pass the same pointer for %b and %a so the later store (%b) must win
            mh.invokeExact(inBuf, outBuf, outBuf);
            for (int i = 0; i < 8; i++) {
                float expected = (float) (i + 9) * 3.0f + 10.0f;
                assertEquals(expected, Unsafe.getFloat(outBuf + i * 4L), 1e-5f,
                        "Later store pack (%b) must overwrite earlier store pack (%a) at lane " + i);
            }
        } finally {
            Unsafe.freeMemory(inBuf);
            Unsafe.freeMemory(outBuf);
        }
    }

    @Test
    void slpRejectsInterleavedWawStorePacks() {
        String ir = """
                define void @waw_interleaved(ptr %in, ptr %b, ptr %a) {
                entry:
                  %pi0 = getelementptr inbounds float, ptr %in, i64 0
                  %pi1 = getelementptr inbounds float, ptr %in, i64 1
                  %pi2 = getelementptr inbounds float, ptr %in, i64 2
                  %pi3 = getelementptr inbounds float, ptr %in, i64 3
                  %pi4 = getelementptr inbounds float, ptr %in, i64 4
                  %pi5 = getelementptr inbounds float, ptr %in, i64 5
                  %pi6 = getelementptr inbounds float, ptr %in, i64 6
                  %pi7 = getelementptr inbounds float, ptr %in, i64 7
                  %x0 = load float, ptr %pi0
                  %x1 = load float, ptr %pi1
                  %x2 = load float, ptr %pi2
                  %x3 = load float, ptr %pi3
                  %y0 = load float, ptr %pi4
                  %y1 = load float, ptr %pi5
                  %y2 = load float, ptr %pi6
                  %y3 = load float, ptr %pi7
                  %ax0 = fadd float %x0, 1.0
                  %ax1 = fadd float %x1, 1.0
                  %ax2 = fadd float %x2, 1.0
                  %ax3 = fadd float %x3, 1.0
                  %by0 = fadd float %y0, 2.0
                  %by1 = fadd float %y1, 2.0
                  %by2 = fadd float %y2, 2.0
                  %by3 = fadd float %y3, 2.0
                  %pa0 = getelementptr inbounds float, ptr %a, i64 0
                  %pb0 = getelementptr inbounds float, ptr %b, i64 0
                  %pa1 = getelementptr inbounds float, ptr %a, i64 1
                  %pb1 = getelementptr inbounds float, ptr %b, i64 1
                  %pa2 = getelementptr inbounds float, ptr %a, i64 2
                  %pb2 = getelementptr inbounds float, ptr %b, i64 2
                  %pa3 = getelementptr inbounds float, ptr %a, i64 3
                  %pb3 = getelementptr inbounds float, ptr %b, i64 3
                  store float %ax0, ptr %pa0
                  store float %by0, ptr %pb0
                  store float %ax1, ptr %pa1
                  store float %by1, ptr %pb1
                  store float %ax2, ptr %pa2
                  store float %by2, ptr %pb2
                  store float %ax3, ptr %pa3
                  store float %by3, ptr %pb3
                  ret void
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        assertNull(SlpVectorizer.tryVectorize(fn),
                "Interleaved stores to distinct non-noalias pointers must be rejected");
    }

    @Test
    void slpOrderedWawHelperChecksOverlapAndNoAlias() throws Exception {
        Method helper = SlpVectorizer.class.getDeclaredMethod("hasOrderedWawStorePacks", IrFunction.class, List.class);
        helper.setAccessible(true);

        IrBlock empty = new IrBlock("entry", List.of(), List.of(), new Ret(IrType.VOID, null));
        IrFunction aliasingFn = new IrFunction("f", IrType.VOID,
                List.of(new IrParam(IrType.PTR, "%a", false), new IrParam(IrType.PTR, "%b", false)),
                List.of(empty));
        IrFunction noAliasFn = new IrFunction("g", IrType.VOID,
                List.of(new IrParam(IrType.PTR, "%a", true), new IrParam(IrType.PTR, "%b", false)),
                List.of(empty));

        SlpStorePack p1 = new SlpStorePack(0, 0L, 4, null, 1, 5);
        SlpStorePack pOverlap = new SlpStorePack(1, 0L, 4, null, 4, 7);
        SlpStorePack pDisjoint = new SlpStorePack(1, 0L, 4, null, 6, 9);

        assertFalse((boolean) helper.invoke(null, aliasingFn, List.of(p1, pOverlap)));
        assertTrue((boolean) helper.invoke(null, aliasingFn, List.of(p1, pDisjoint)));
        assertTrue((boolean) helper.invoke(null, noAliasFn, List.of(p1, pOverlap)));
    }

    // --- 2. HyperLane prefixSum* needsAliasCheck follows !pOut.noalias() ---

    private static String prefixSumIr(String fnName, String elemType, String addOp, String zero, String outAttr, String fastMath) {
        return "define void @" + fnName + "(ptr %in, ptr" + outAttr + " %out, i32 %n) {\n"
                + "entry:\n"
                + "  %cmp0 = icmp sle i32 %n, 0\n"
                + "  br i1 %cmp0, label %exit, label %loop\n"
                + "loop:\n"
                + "  %i = phi i32 [ 0, %entry ], [ %next, %loop ]\n"
                + "  %acc = phi " + elemType + " [ " + zero + ", %entry ], [ %sum, %loop ]\n"
                + "  %idx = sext i32 %i to i64\n"
                + "  %pin = getelementptr inbounds " + elemType + ", ptr %in, i64 %idx\n"
                + "  %v = load " + elemType + ", ptr %pin\n"
                + "  %sum = " + addOp + fastMath + " " + elemType + " %acc, %v\n"
                + "  %pout = getelementptr inbounds " + elemType + ", ptr %out, i64 %idx\n"
                + "  store " + elemType + " %sum, ptr %pout\n"
                + "  %next = add nsw i32 %i, 1\n"
                + "  %done = icmp slt i32 %next, %n\n"
                + "  br i1 %done, label %loop, label %exit\n"
                + "exit:\n"
                + "  ret void\n"
                + "}\n";
    }

    private static void assertPrefixSumAliasCheck(String name, String elemType, String addOp, String zero, String fastMath) {
        IrFunction aliasing = LlvmIrParser.parse(prefixSumIr(name + "_alias", elemType, addOp, zero, "", fastMath)).functions().get(0);
        HyperLane.Result rAlias = HyperLane.tryVectorize(aliasing);
        assertNotNull(rAlias, name + " without noalias should match HyperLane");
        assertTrue(rAlias.report().needsAliasCheck(), name + " without noalias must request runtime alias guard");

        IrFunction noAlias = LlvmIrParser.parse(prefixSumIr(name + "_noalias", elemType, addOp, zero, " noalias", fastMath)).functions().get(0);
        HyperLane.Result rNoAlias = HyperLane.tryVectorize(noAlias);
        assertNotNull(rNoAlias, name + " with noalias should match HyperLane");
        assertFalse(rNoAlias.report().needsAliasCheck(), name + " with noalias should skip runtime alias guard");
    }

    @Test
    void prefixSumMatchersRespectOutNoAlias() {
        assertPrefixSumAliasCheck("prefixSumI32", "i32", "add", "0", "");
        assertPrefixSumAliasCheck("prefixSumI64", "i64", "add", "0", "");
        assertPrefixSumAliasCheck("prefixSumF32", "float", "fadd", "0.0", " fast");
        assertPrefixSumAliasCheck("prefixSumF64", "double", "fadd", "0.0", " fast");
    }

    // --- 3. LlvmToBytecodeCompiler fails closed on unbacked phi/select merging derived heap GEPs ---

    @Test
    void phiMergingDistinctHeapDerivedGepsThrowsUnsupported() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(),
                new CondBr(new Var("%cond", IrType.I1), "left", "right"));
        IrBlock left = new IrBlock("left", List.of(),
                List.of(new Gep("%p1", 4, new Var("%arr1", IrType.PTR), new IntConst(1L, IrType.I64))),
                new Br("merge"));
        IrBlock right = new IrBlock("right", List.of(),
                List.of(new Gep("%p2", 4, new Var("%arr2", IrType.PTR), new IntConst(1L, IrType.I64))),
                new Br("merge"));
        IrBlock merge = new IrBlock("merge",
                List.of(new IrPhi("%p", IrType.PTR, List.of(
                        new IrIncoming(new Var("%p1", IrType.PTR), "left"),
                        new IrIncoming(new Var("%p2", IrType.PTR), "right")))),
                List.of(new Load("%v", IrType.I32, new Var("%p", IrType.PTR))),
                new Ret(IrType.I32, new Var("%v", IrType.I32)));
        IrFunction fn = new IrFunction("phi_distinct_gep", IrType.I32,
                List.of(new IrParam(IrType.PTR, "%arr1", false, "[I"),
                        new IrParam(IrType.PTR, "%arr2", false, "[I"),
                        new IrParam(IrType.I1, "%cond")),
                List.of(entry, left, right, merge));

        assertThrows(UnsupportedOperationException.class,
                () -> LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(fn)), "phi_distinct_gep"),
                "Merging derived GEPs from distinct heap arrays via phi must fail closed");
    }

    @Test
    void selectMergingDistinctHeapDerivedGepsThrowsUnsupported() {
        IrBlock entry = new IrBlock("entry", List.of(),
                List.of(
                        new Gep("%p1", 4, new Var("%arr1", IrType.PTR), new IntConst(1L, IrType.I64)),
                        new Gep("%p2", 4, new Var("%arr2", IrType.PTR), new IntConst(1L, IrType.I64)),
                        new Select("%p", IrType.PTR, new Var("%cond", IrType.I1),
                                new Var("%p1", IrType.PTR), new Var("%p2", IrType.PTR)),
                        new Load("%v", IrType.I32, new Var("%p", IrType.PTR))),
                new Ret(IrType.I32, new Var("%v", IrType.I32)));
        IrFunction fn = new IrFunction("select_distinct_gep", IrType.I32,
                List.of(new IrParam(IrType.PTR, "%arr1", false, "[I"),
                        new IrParam(IrType.PTR, "%arr2", false, "[I"),
                        new IrParam(IrType.I1, "%cond")),
                List.of(entry));

        assertThrows(UnsupportedOperationException.class,
                () -> LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(fn)), "select_distinct_gep"),
                "Selecting derived GEPs from distinct heap arrays must fail closed");
    }

    @Test
    void loadFromNullableDerivedHeapGepThrowsUnsupported() {
        IrBlock entry = new IrBlock("entry", List.of(),
                List.of(
                        new Gep("%p1", 4, new Var("%arr1", IrType.PTR), new IntConst(1L, IrType.I64)),
                        new Select("%p", IrType.PTR, new Var("%cond", IrType.I1),
                                new NullPtr(), new Var("%p1", IrType.PTR)),
                        new Load("%v", IrType.I32, new Var("%p", IrType.PTR))),
                new Ret(IrType.I32, new Var("%v", IrType.I32)));
        IrFunction fn = new IrFunction("load_nullable_gep", IrType.I32,
                List.of(new IrParam(IrType.PTR, "%arr1", false, "[I"),
                        new IrParam(IrType.I1, "%cond")),
                List.of(entry));

        assertThrows(UnsupportedOperationException.class,
                () -> LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(fn)), "load_nullable_gep"),
                "Dereferencing a nullable derived heap GEP must fail closed");
    }

    // --- 4. HotSpotMetaspace readSymbolRaw and findMethodRaw readability/overflow guards ---

    @Test
    void readSymbolRawGuardsOffsetsAndUnsignedOverflow() throws Exception {
        Method readSymbolRaw = HotSpotMetaspace.class.getDeclaredMethod(
                "readSymbolRaw",
                long.class, int.class, long.class, long.class, long.class, long.class, long.class, long.class);
        readSymbolRaw.setAccessible(true);

        long cpBuf = Unsafe.allocateMemory(256L);
        try {
            for (long off = 0; off < 256L; off += 8L) {
                Unsafe.putLong(cpBuf + off, 0L);
            }
            // Overflow on constantPool + constantPoolLengthOffset
            assertNull(readSymbolRaw.invoke(null, cpBuf, 1, 64L, Long.MAX_VALUE, -1L, 0L, 0L, 8L));
            // Overflow on constantPool + constantPoolTagsOffset
            assertNull(readSymbolRaw.invoke(null, cpBuf, 1, 64L, -1L, Long.MAX_VALUE, 0L, 0L, 8L));
            // Overflow on constantPool + constantPoolSize
            assertNull(readSymbolRaw.invoke(null, cpBuf, 1, Long.MAX_VALUE, -1L, -1L, 0L, 0L, 8L));
            // Negative constantPoolSize
            assertNull(readSymbolRaw.invoke(null, cpBuf, 1, -8L, -1L, -1L, 0L, 0L, 8L));
            // Unreadable tagsArray pointer stored at cpBuf + 0
            Unsafe.putLong(cpBuf, 0x1000L);
            assertNull(readSymbolRaw.invoke(null, cpBuf, 1, 64L, -1L, 0L, 0L, 0L, 8L));
            // Readable tagsArray with overflowing arrayLengthOffset
            Unsafe.putLong(cpBuf, cpBuf + 64L);
            assertNull(readSymbolRaw.invoke(null, cpBuf, 1, 64L, -1L, 0L, Long.MAX_VALUE, 0L, 8L));
            // Negative arrayLengthOffset when tags check is enabled
            assertNull(readSymbolRaw.invoke(null, cpBuf, 1, 64L, -1L, 0L, -4L, 0L, 8L));
        } finally {
            Unsafe.freeMemory(cpBuf);
        }
    }

    @Test
    void findMethodRawGuardsInvalidOffsetsWithoutCrashing() throws Exception {
        Method findMethodRaw = HotSpotMetaspace.class.getDeclaredMethod(
                "findMethodRaw",
                Class.class, String.class, String.class,
                int.class, long.class, int.class, long.class, boolean.class,
                long.class, long.class, long.class,
                long.class, long.class, long.class,
                long.class, long.class,
                long.class, long.class, long.class,
                long.class, long.class);
        findMethodRaw.setAccessible(true);

        long resNeg = (long) findMethodRaw.invoke(null,
                AuditFixes8RegressionTest.class, "noSuch", "()V",
                8, 0L, 0, 0L, false,
                0L, 0L, 8L,
                -1L, 0L, 8L,
                0L, 0L,
                0L, 2L, 64L,
                -1L, -1L);
        assertEquals(0L, resNeg);

        long resOverflow = (long) findMethodRaw.invoke(null,
                AuditFixes8RegressionTest.class, "noSuch", "()V",
                8, 0L, 0, 0L, false,
                0L, 0L, 8L,
                Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE,
                Long.MAX_VALUE, Long.MAX_VALUE,
                Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE,
                Long.MAX_VALUE, Long.MAX_VALUE);
        assertEquals(0L, resOverflow);
    }
}
