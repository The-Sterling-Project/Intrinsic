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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import intrinsic.Intrinsic;
import intrinsic.eval.ProfitabilityModel.VectorProfitEstimate;
import intrinsic.vector.ExprNode;
import intrinsic.vector.IntrinsicDouble4;
import intrinsic.vector.IntrinsicFloat8;
import intrinsic.vector.VectorKernelGenerator;
import intrinsic.vm.HotSpotMetaspace;
import intrinsic.vm.HotSpotVmStructs;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

final class AuditFixes15RegressionTest {

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void estimateForPatternExcludesElementwiseMinMaxLoops() throws Exception {
        Method estimate = HyperLane.class.getDeclaredMethod(
                "estimateForPattern", String.class, int.class, int.class, boolean.class);
        estimate.setAccessible(true);

        VectorProfitEstimate addF32 = (VectorProfitEstimate) estimate.invoke(null, "addLoop", HyperLane.LANES, -1, false);
        VectorProfitEstimate minF32Loop = (VectorProfitEstimate) estimate.invoke(null, "minLoop", HyperLane.LANES, -1, false);
        VectorProfitEstimate maxF32Loop = (VectorProfitEstimate) estimate.invoke(null, "maxLoop", HyperLane.LANES, -1, false);
        VectorProfitEstimate minF32Red = (VectorProfitEstimate) estimate.invoke(null, "minF32", HyperLane.LANES, -1, false);

        assertEquals(addF32.arithmeticIntensity(), minF32Loop.arithmeticIntensity(), 1e-12);
        assertEquals(addF32.arithmeticIntensity(), maxF32Loop.arithmeticIntensity(), 1e-12);
        assertEquals(addF32.breakEvenN(), minF32Loop.breakEvenN());
        assertEquals(addF32.breakEvenN(), maxF32Loop.breakEvenN());
        assertEquals(1.0 / 12.0, minF32Loop.arithmeticIntensity(), 1e-12);
        assertEquals(1.0 / 4.0, minF32Red.arithmeticIntensity(), 1e-12);

        VectorProfitEstimate addF64 = (VectorProfitEstimate) estimate.invoke(null, "addF64Loop", HyperLane.DOUBLE_LANES, -1, false);
        VectorProfitEstimate minF64Loop = (VectorProfitEstimate) estimate.invoke(null, "minF64Loop", HyperLane.DOUBLE_LANES, -1, false);
        VectorProfitEstimate maxF64Loop = (VectorProfitEstimate) estimate.invoke(null, "maxF64Loop", HyperLane.DOUBLE_LANES, -1, false);

        assertEquals(addF64.arithmeticIntensity(), minF64Loop.arithmeticIntensity(), 1e-12);
        assertEquals(addF64.arithmeticIntensity(), maxF64Loop.arithmeticIntensity(), 1e-12);
        assertEquals(addF64.breakEvenN(), minF64Loop.breakEvenN());
        assertEquals(addF64.breakEvenN(), maxF64Loop.breakEvenN());
        assertEquals(1.0 / 24.0, minF64Loop.arithmeticIntensity(), 1e-12);

        if (IntrinsicFloat8.hasVectorizedMin()) {
            String irF32 = """
                    define void @min_f32_loop(ptr %a, ptr %b, ptr noalias %out, i32 %n) {
                    entry:
                      %cmp = icmp sgt i32 %n, 0
                      br i1 %cmp, label %loop, label %exit
                    loop:
                      %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                      %idx = sext i32 %i to i64
                      %pa = getelementptr inbounds float, ptr %a, i64 %idx
                      %pb = getelementptr inbounds float, ptr %b, i64 %idx
                      %po = getelementptr inbounds float, ptr %out, i64 %idx
                      %va = load float, ptr %pa, align 4
                      %vb = load float, ptr %pb, align 4
                      %m = call float @llvm.minimum.f32(float %va, float %vb)
                      store float %m, ptr %po, align 4
                      %next = add i32 %i, 1
                      %cont = icmp slt i32 %next, %n
                      br i1 %cont, label %loop, label %exit
                    exit:
                      ret void
                    }
                    """;
            LlvmToBytecodeCompiler.compileIr(irF32, "min_f32_loop");
            HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
            assertTrue(report.vectorized());
            assertEquals("minLoop", report.pattern());
            assertEquals(1.0 / 12.0, report.arithmeticIntensity(), 1e-12);
        }

        if (IntrinsicDouble4.hasVectorizedMax()) {
            String irF64 = """
                    define void @max_f64_loop(ptr %a, ptr %b, ptr noalias %out, i32 %n) {
                    entry:
                      %cmp = icmp sgt i32 %n, 0
                      br i1 %cmp, label %loop, label %exit
                    loop:
                      %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                      %idx = sext i32 %i to i64
                      %pa = getelementptr inbounds double, ptr %a, i64 %idx
                      %pb = getelementptr inbounds double, ptr %b, i64 %idx
                      %po = getelementptr inbounds double, ptr %out, i64 %idx
                      %va = load double, ptr %pa, align 8
                      %vb = load double, ptr %pb, align 8
                      %m = call double @llvm.maximum.f64(double %va, double %vb)
                      store double %m, ptr %po, align 8
                      %next = add i32 %i, 1
                      %cont = icmp slt i32 %next, %n
                      br i1 %cont, label %loop, label %exit
                    exit:
                      ret void
                    }
                    """;
            LlvmToBytecodeCompiler.compileIr(irF64, "max_f64_loop");
            HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
            assertTrue(report.vectorized());
            assertEquals("maxF64Loop", report.pattern());
            assertEquals(1.0 / 24.0, report.arithmeticIntensity(), 1e-12);
        }
    }

    @Test
    void tryMatchAxpyF32GatesOnHasVectorizedAxpy() throws Exception {
        Set<String> calls = invokedMethodsInHyperLane("tryMatchAxpyF32");
        assertTrue(calls.contains("intrinsic/vector/IntrinsicFloat8.hasVectorizedAxpy"));
        assertFalse(calls.contains("intrinsic/vector/IntrinsicFloat8.hasVectorizedFma"));

        String ir = """
                define void @axpy_f32(float %alpha, ptr %x, ptr %y, ptr noalias %dst, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %px = getelementptr inbounds float, ptr %x, i64 %idx
                  %py = getelementptr inbounds float, ptr %y, i64 %idx
                  %pd = getelementptr inbounds float, ptr %dst, i64 %idx
                  %vx = load float, ptr %px, align 4
                  %vy = load float, ptr %py, align 4
                  %prod = fmul float %alpha, %vx
                  %sum = fadd float %prod, %vy
                  store float %sum, ptr %pd, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        LlvmToBytecodeCompiler.compileIr(ir, "axpy_f32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertEquals(IntrinsicFloat8.hasVectorizedAxpy(), report.vectorized());
        if (IntrinsicFloat8.hasVectorizedAxpy()) {
            assertEquals("axpyF32Loop", report.pattern());
        }
    }

    @Test
    void tryMatchExpressionTreeReductionChecksCompareBlendSupport() throws Exception {
        Set<String> calls = invokedMethodsInHyperLane("tryMatchExpressionTreeReduction");
        assertTrue(calls.contains("intrinsic/llvm/HyperLane.hasCompareBlendSupport"));
        assertTrue(calls.contains("intrinsic/llvm/HyperLane.exprTreeHasCompareOrSelect"));

        String ir = """
                define float @relu_sum_f32(ptr %a, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %acc = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %pos = fcmp ogt float %va, 0.0
                  %rv = select i1 %pos, float %va, float 0.0
                  %acc.next = fadd reassoc float %acc, %rv
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  %res = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
                  ret float %res
                }
                """;
        LlvmToBytecodeCompiler.compileIr(ir, "relu_sum_f32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertEquals(IntrinsicFloat8.emitter().hasCompareBlend(), report.vectorized());
        if (report.vectorized()) {
            assertEquals("getvReduce", report.pattern());
        }
    }

    @Test
    void flattenAssocDoesNotFlattenCmpOrSelectNodes() throws Exception {
        Method flattenAssoc = HyperLane.class.getDeclaredMethod(
                "flattenAssoc", Object.class, int.class, ArrayList.class);
        flattenAssoc.setAccessible(true);

        ExprNode a = ExprNode.load(0);
        ExprNode b = ExprNode.load(1);
        ExprNode c = ExprNode.load(2);
        ExprNode d = ExprNode.load(3);

        ExprNode cmpNode = ExprNode.cmp(ExprNode.CMP_GT, a, b);
        cmpNode.op = VectorKernelGenerator.EXPR_ADD;
        ExprNode cmpRoot = ExprNode.binary(VectorKernelGenerator.EXPR_ADD, cmpNode, c);

        ArrayList<Object> cmpOut = new ArrayList<>();
        flattenAssoc.invoke(null, cmpRoot, VectorKernelGenerator.EXPR_ADD, cmpOut);
        assertEquals(2, cmpOut.size());
        assertSame(cmpNode, cmpOut.get(0));
        assertSame(c, cmpOut.get(1));

        ExprNode selNode = ExprNode.select(cmpNode, a, b);
        selNode.op = VectorKernelGenerator.EXPR_ADD;
        ExprNode selRoot = ExprNode.binary(VectorKernelGenerator.EXPR_ADD, selNode, d);

        ArrayList<Object> selOut = new ArrayList<>();
        flattenAssoc.invoke(null, selRoot, VectorKernelGenerator.EXPR_ADD, selOut);
        assertEquals(2, selOut.size());
        assertSame(selNode, selOut.get(0));
        assertSame(d, selOut.get(1));
        assertSame(b, selNode.c);
    }

    private static int selfRedirectSample(int x) {
        return x + 1;
    }

    @Test
    void redirectMethodTreatsDistinctMethodInstancesAsEqual() throws Exception {
        Method m1 = AuditFixes15RegressionTest.class.getDeclaredMethod("selfRedirectSample", int.class);
        Method m2 = AuditFixes15RegressionTest.class.getDeclaredMethod("selfRedirectSample", int.class);
        assertNotSame(m1, m2);
        assertEquals(m1, m2);

        Field retainedField = HotSpotMetaspace.class.getDeclaredField("RETAINED_REDIRECT_OBJECTS");
        retainedField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Set<Object> retained = (Set<Object>) retainedField.get(null);
        boolean wasRetainedM1 = retained.contains(m1);
        boolean wasRetainedM2 = retained.contains(m2);
        boolean wasRetainedOwner = retained.contains(AuditFixes15RegressionTest.class);
        boolean wasDontInline = HotSpotMetaspace.isDontInline(m1);

        HotSpotMetaspace.redirectMethod(m1, m2);

        assertFalse(HotSpotMetaspace.isRedirected(m1));
        assertFalse(HotSpotMetaspace.isRedirected(m2));
        assertEquals(wasDontInline, HotSpotMetaspace.isDontInline(m1));
        assertEquals(wasRetainedM1, retained.contains(m1));
        assertEquals(wasRetainedM2, retained.contains(m2));
        assertEquals(wasRetainedOwner, retained.contains(AuditFixes15RegressionTest.class));
    }

    @Test
    void resolveVmIntrinsicIdRejectsZeroAndNegativeNumericIds() {
        assertTrue(HotSpotMetaspace.resolveVmIntrinsicId("-1").isEmpty());
        assertTrue(HotSpotMetaspace.resolveVmIntrinsicId("-100").isEmpty());
        assertTrue(HotSpotMetaspace.resolveVmIntrinsicId("0").isEmpty());
        assertTrue(HotSpotMetaspace.resolveVmIntrinsicId("1").isPresent());
        assertEquals((short) 1, HotSpotMetaspace.resolveVmIntrinsicId("1").orElseThrow());
    }

    @Test
    void readableChecksRejectInvalidAndWraparoundRanges() throws Exception {
        Method metaspaceReadable = HotSpotMetaspace.class.getDeclaredMethod("isReadableBytes", long.class, long.class);
        metaspaceReadable.setAccessible(true);
        Method vmStructsReadable = HotSpotVmStructs.class.getDeclaredMethod("isReadableAddress", long.class, long.class);
        vmStructsReadable.setAccessible(true);

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment seg = arena.allocate(256L, 8L);
            long validAddr = seg.address();

            assertTrue((boolean) metaspaceReadable.invoke(null, validAddr, 8L));
            assertTrue((boolean) vmStructsReadable.invoke(null, validAddr, 8L));

            long[][] badCases = {
                    {0L, 1L},
                    {0L, 8L},
                    {-1L, 1L},
                    {-1L, 8L},
                    {-8L, 16L},
                    {validAddr, 0L},
                    {validAddr, -1L},
                    {validAddr, Long.MAX_VALUE},
            };
            for (long[] c : badCases) {
                assertFalse((boolean) metaspaceReadable.invoke(null, c[0], c[1]),
                        "HotSpotMetaspace.isReadableBytes should reject addr=" + Long.toHexString(c[0]) + " len=" + c[1]);
                assertFalse((boolean) vmStructsReadable.invoke(null, c[0], c[1]),
                        "HotSpotVmStructs.isReadableAddress should reject addr=" + Long.toHexString(c[0]) + " len=" + c[1]);
            }
        }
    }

    @Test
    void readCStringReadsAcrossChunkBoundariesAndRejectsUnreadablePointers() throws Exception {
        Method readCString = HotSpotVmStructs.class.getDeclaredMethod("readCString", long.class);
        readCString.setAccessible(true);

        int[] lengths = {0, 1, 63, 64, 65, 127, 128, 129, 191, 192, 193, 320};
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment seg = arena.allocate(1024L, 8L);
            long base = seg.address();
            for (int len : lengths) {
                String expected = "a".repeat(len);
                byte[] utf8 = expected.getBytes(StandardCharsets.UTF_8);
                seg.fill((byte) 0x5A);
                MemorySegment.copy(MemorySegment.ofArray(utf8), 0L, seg, 0L, utf8.length);
                seg.set(java.lang.foreign.ValueLayout.JAVA_BYTE, utf8.length, (byte) 0);
                String actual = (String) readCString.invoke(null, base);
                assertEquals(expected, actual, "Mismatch for C string length " + len);
            }
        }

        assertNull(readCString.invoke(null, 0L));
        assertNull(readCString.invoke(null, -1L));
        assertNull(readCString.invoke(null, 0x1000L));
    }

    @Test
    @SuppressWarnings("unchecked")
    void sortAndMergeRangesSortsDeduplicatesMergesAndHandlesTopOfAddressSpace() throws Exception {
        Class<?> rangeClass = Class.forName("intrinsic.vm.HotSpotVmStructs$MemoryRange");
        Constructor<?> ctor = rangeClass.getDeclaredConstructor(long.class, long.class);
        ctor.setAccessible(true);
        Method loMethod = rangeClass.getDeclaredMethod("lo");
        Method hiMethod = rangeClass.getDeclaredMethod("hi");
        loMethod.setAccessible(true);
        hiMethod.setAccessible(true);
        Method sortAndMerge = HotSpotVmStructs.class.getDeclaredMethod("sortAndMergeRanges", List.class);
        sortAndMerge.setAccessible(true);

        List<Object> input = new ArrayList<>();
        input.add(ctor.newInstance(-0x1000L, 0L));
        input.add(ctor.newInstance(-0x800L, -0x400L));
        input.add(ctor.newInstance(0x3000L, 0x4000L));
        input.add(ctor.newInstance(0x1000L, 0x2000L));
        input.add(ctor.newInstance(0x1000L, 0x2000L));
        input.add(ctor.newInstance(0x1800L, 0x3000L));
        input.add(ctor.newInstance(0x4000L, 0x5000L));
        input.add(ctor.newInstance(0x7000L, 0x8000L));
        input.add(ctor.newInstance(0L, 0L));
        input.add(ctor.newInstance(0x9000L, 0x8800L));
        input.add(ctor.newInstance(-0x2000L, -0x1000L));

        List<Object> merged = (List<Object>) sortAndMerge.invoke(null, input);
        assertEquals(3, merged.size());

        assertEquals(0x1000L, (long) loMethod.invoke(merged.get(0)));
        assertEquals(0x5000L, (long) hiMethod.invoke(merged.get(0)));
        assertEquals(0x7000L, (long) loMethod.invoke(merged.get(1)));
        assertEquals(0x8000L, (long) hiMethod.invoke(merged.get(1)));
        assertEquals(-0x2000L, (long) loMethod.invoke(merged.get(2)));
        assertEquals(0L, (long) hiMethod.invoke(merged.get(2)));

        List<Object> empty = new ArrayList<>();
        assertTrue(((List<Object>) sortAndMerge.invoke(null, empty)).isEmpty());

        List<Object> onlyZero = new ArrayList<>();
        onlyZero.add(ctor.newInstance(0L, 0L));
        assertTrue(((List<Object>) sortAndMerge.invoke(null, onlyZero)).isEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    void inReadableRangeHandlesMergedRangesAndTopOfAddressSpace() throws Exception {
        Class<?> rangeClass = Class.forName("intrinsic.vm.HotSpotVmStructs$MemoryRange");
        Constructor<?> ctor = rangeClass.getDeclaredConstructor(long.class, long.class);
        ctor.setAccessible(true);
        Method sortAndMerge = HotSpotVmStructs.class.getDeclaredMethod("sortAndMergeRanges", List.class);
        sortAndMerge.setAccessible(true);
        Method inReadableRange = HotSpotVmStructs.class.getDeclaredMethod(
                "inReadableRange", List.class, long.class, long.class);
        inReadableRange.setAccessible(true);

        List<Object> raw = new ArrayList<>();
        raw.add(ctor.newInstance(0x2000L, 0x3000L));
        raw.add(ctor.newInstance(0x1000L, 0x2000L));
        raw.add(ctor.newInstance(-0x1000L, 0L));
        raw.add(ctor.newInstance(-0x2000L, -0x1000L));
        List<Object> merged = (List<Object>) sortAndMerge.invoke(null, raw);

        assertTrue((boolean) inReadableRange.invoke(null, merged, 0x1000L, 0x2000L));
        assertTrue((boolean) inReadableRange.invoke(null, merged, 0x1F00L, 0x200L));
        assertFalse((boolean) inReadableRange.invoke(null, merged, 0x1000L, 0x2001L));
        assertFalse((boolean) inReadableRange.invoke(null, merged, 0x0FFFL, 1L));

        // Top-of-address-space range [-0x2000L, 0L) represents [2^64 - 0x2000, 2^64)
        assertTrue((boolean) inReadableRange.invoke(null, merged, -0x2000L, 0x2000L));
        assertTrue((boolean) inReadableRange.invoke(null, merged, -1L, 1L));
        assertFalse((boolean) inReadableRange.invoke(null, merged, -0x2000L, 0x2001L));
        assertFalse((boolean) inReadableRange.invoke(null, merged, -1L, 2L));
        assertFalse((boolean) inReadableRange.invoke(null, merged, 0L, 1L));
        assertFalse((boolean) inReadableRange.invoke(null, merged, -0x2001L, 1L));
    }

    @Test
    void contendedIsUnlockedOnSupportedPlatforms() {
        String os = System.getProperty("os.name", "").toLowerCase();
        boolean supported = os.contains("linux") || os.contains("mac") || os.contains("darwin") || os.contains("win");
        if (supported) {
            assertTrue(HotSpotMetaspace.isContendedUnlocked(),
                    "Expected HotSpotMetaspace.isContendedUnlocked() to be true on " + os);
        }
    }

    @Test
    void customClassLoaderInitializesWithoutIllegalAccessError() throws Exception {
        runIntrinsicFirstCustomClassLoaderCheck();
        verifyCustomClassLoaderWithoutCommandLineExports();
    }

    @Test
    void customClassLoaderHardeningFixes() throws Exception {
        runLlvmToBytecodeCompilerCallerModuleCheck();
        runRepeatInitializeUnlocksNewCallerCheck();
    }

    // Invoked by a fresh JVM without --add-exports to prove dynamic module unlocking works
    // for KnotClassLoader-like isolated class loaders in either initialization order
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "hardening".equals(args[0])) {
            runLlvmToBytecodeCompilerCallerModuleCheck();
            runRepeatInitializeUnlocksNewCallerCheck();
        } else if (args.length > 0 && "unsafe-first".equals(args[0])) {
            runUnsafeFirstCustomClassLoaderCheck();
        } else {
            runIntrinsicFirstCustomClassLoaderCheck();
        }
        System.out.println("CUSTOM_LOADER_OK");
    }

    private static void runIntrinsicFirstCustomClassLoaderCheck() throws Exception {
        try (URLClassLoader child = newCustomClassLoader()) {
            Module appModule = AuditFixes15RegressionTest.class.getModule();
            Module childModule = child.getUnnamedModule();
            assertFalse(appModule.isNamed());
            assertFalse(childModule.isNamed());
            assertNotSame(appModule, childModule);
            Thread current = Thread.currentThread();
            ClassLoader previous = current.getContextClassLoader();
            current.setContextClassLoader(child);
            try {
                Class<?> intrinsic = Class.forName("intrinsic.Intrinsic", true, child);
                assertSame(childModule, intrinsic.getModule());
                try {
                    intrinsic.getMethod("initialize").invoke(null);
                    assertTrue(Object.class.getModule().isExported("jdk.internal.misc", childModule),
                            "java.base/jdk.internal.misc must be exported to the custom ClassLoader unnamed module");
                    Class<?> unsafe = Class.forName("intrinsic.internal.misc.Unsafe", true, child);
                    assertTrue(unsafe.getClassLoader() == null || unsafe.getClassLoader() == child);
                    assertTrue(Object.class.getModule().isExported("jdk.internal.misc", unsafe.getModule()));
                    assertEquals(8, unsafe.getField("ADDRESS_SIZE").get(null));
                    assertEquals(8, unsafe.getMethod("addressSize").invoke(null));
                    Class<?> metaspace = Class.forName("intrinsic.vm.HotSpotMetaspace", true, child);
                    assertTrue((boolean) metaspace.getMethod("isContendedUnlocked").invoke(null));
                } catch (Throwable t) {
                    assertNoLinkageFailure(t);
                    throw t;
                }
            } finally {
                current.setContextClassLoader(previous);
            }
        }
    }

    private static void runUnsafeFirstCustomClassLoaderCheck() throws Exception {
        try (URLClassLoader child = newCustomClassLoader()) {
            Module childModule = child.getUnnamedModule();
            Thread current = Thread.currentThread();
            ClassLoader previous = current.getContextClassLoader();
            current.setContextClassLoader(child);
            try {
                Class<?> unsafe = Class.forName("intrinsic.internal.misc.Unsafe", true, child);
                assertTrue(unsafe.getClassLoader() == null || unsafe.getClassLoader() == child);
                assertTrue(Object.class.getModule().isExported("jdk.internal.misc", unsafe.getModule()));
                assertEquals(8, unsafe.getMethod("addressSize").invoke(null));
                Class<?> intrinsic = Class.forName("intrinsic.Intrinsic", true, child);
                intrinsic.getMethod("initialize").invoke(null);
                assertTrue(Object.class.getModule().isExported("jdk.internal.misc", childModule));
                Class<?> metaspace = Class.forName("intrinsic.vm.HotSpotMetaspace", true, child);
                assertTrue((boolean) metaspace.getMethod("isContendedUnlocked").invoke(null));
            } catch (Throwable t) {
                assertNoLinkageFailure(t);
                throw t;
            } finally {
                current.setContextClassLoader(previous);
            }
        }
    }

    private static void runLlvmToBytecodeCompilerCallerModuleCheck() throws Exception {
        try (URLClassLoader child = newCustomClassLoader()) {
            Module childModule = child.getUnnamedModule();
            Thread current = Thread.currentThread();
            ClassLoader previous = current.getContextClassLoader();
            // An unrelated TCCL forces unlocking to come from the StackWalker caller frame
            current.setContextClassLoader(ClassLoader.getPlatformClassLoader());
            try {
                Class<?> compiler = Class.forName("intrinsic.llvm.LlvmToBytecodeCompiler", true, child);
                assertSame(childModule, compiler.getModule());
                assertTrue(Object.class.getModule().isExported("jdk.internal.misc", childModule),
                        "java.base/jdk.internal.misc must be exported to the compiler caller module");
                Class<?> jdkUnsafe = Class.forName("jdk.internal.misc.Unsafe", false, null);
                boolean expected = jdkUnsafe.getMethod("arrayBaseOffset", Class.class).getReturnType() == int.class;
                Field probe = compiler.getDeclaredField("UNSAFE_ARRAY_BASE_OFFSET_RETURNS_INT");
                probe.setAccessible(true);
                assertEquals(expected, probe.get(null),
                        "LlvmToBytecodeCompiler static unsafe probe must match the live JDK signature");
                Class<?> plan = Class.forName("intrinsic.llvm.VectorPlan", true, child);
                assertTrue(((Number) plan.getMethod("arrayBaseOffsetBytes", String.class).invoke(null, "[I")).longValue() > 0L,
                        "VectorPlan must resolve array base offsets through the bootstrap Unsafe wrapper");
            } catch (Throwable t) {
                assertNoLinkageFailure(t);
                throw t;
            } finally {
                current.setContextClassLoader(previous);
            }
        }
    }

    private static void runRepeatInitializeUnlocksNewCallerCheck() throws Exception {
        try (URLClassLoader first = newCustomClassLoader(); URLClassLoader second = newCustomClassLoader()) {
            Module firstModule = first.getUnnamedModule();
            Module secondModule = second.getUnnamedModule();
            assertNotSame(firstModule, secondModule);
            Thread current = Thread.currentThread();
            ClassLoader previous = current.getContextClassLoader();
            current.setContextClassLoader(first);
            try {
                Class<?> firstIntrinsic = Class.forName("intrinsic.Intrinsic", true, first);
                assertSame(firstModule, firstIntrinsic.getModule());
                firstIntrinsic.getMethod("initialize").invoke(null);
                Field initialized = firstIntrinsic.getDeclaredField("initialized");
                initialized.setAccessible(true);
                assertTrue((boolean) initialized.get(null));
                assertTrue(Object.class.getModule().isExported("jdk.internal.misc", firstModule));
                // Repeat call on the already-initialized Intrinsic with a newly seen caller/TCCL unnamed module
                current.setContextClassLoader(second);
                firstIntrinsic.getMethod("initialize").invoke(null);
                assertTrue(Object.class.getModule().isExported("jdk.internal.misc", secondModule),
                        "Repeat initialize must unlock a newly seen context ClassLoader unnamed module");
                // A second distinct custom loader caller invoking its own Intrinsic.initialize() also succeeds
                current.setContextClassLoader(ClassLoader.getPlatformClassLoader());
                Class<?> secondIntrinsic = Class.forName("intrinsic.Intrinsic", true, second);
                assertSame(secondModule, secondIntrinsic.getModule());
                secondIntrinsic.getMethod("initialize").invoke(null);
                assertTrue(Object.class.getModule().isExported("jdk.internal.misc", secondModule));
                Class<?> secondCompiler = Class.forName("intrinsic.llvm.LlvmToBytecodeCompiler", true, second);
                assertSame(secondModule, secondCompiler.getModule());
            } catch (Throwable t) {
                assertNoLinkageFailure(t);
                throw t;
            } finally {
                current.setContextClassLoader(previous);
            }
        }
    }

    private static void assertNoLinkageFailure(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause() == c ? null : c.getCause()) {
            if (c instanceof IllegalAccessError || c instanceof ExceptionInInitializerError) {
                fail("Custom ClassLoader must not fail with IllegalAccessError or ExceptionInInitializerError", c);
            }
        }
    }

    private static URLClassLoader newCustomClassLoader() throws Exception {
        Path classesDir = Path.of("build/classes/java/main").toAbsolutePath();
        Path resourcesDir = Path.of("build/resources/main").toAbsolutePath();
        assertTrue(Files.isDirectory(classesDir), "Missing compiled main classes at " + classesDir);
        assertTrue(Files.isDirectory(resourcesDir), "Missing main resources at " + resourcesDir);
        URL[] urls = { classesDir.toUri().toURL(), resourcesDir.toUri().toURL() };
        return new URLClassLoader(urls, ClassLoader.getPlatformClassLoader());
    }

    private static void verifyCustomClassLoaderWithoutCommandLineExports() throws Exception {
        for (String mode : List.of("intrinsic-first", "unsafe-first", "hardening")) {
            List<String> command = new ArrayList<>();
            command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
            command.add("--add-modules=jdk.incubator.vector");
            if (ModuleLayer.boot().findModule("jdk.internal.vm.ci").isPresent()) {
                command.add("--add-modules=jdk.internal.vm.ci");
            }
            command.add("--enable-native-access=ALL-UNNAMED");
            command.add("-XX:+UseSerialGC");
            command.add("-cp");
            command.add(System.getProperty("java.class.path"));
            command.add(AuditFixes15RegressionTest.class.getName());
            command.add(mode);
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int exit = process.waitFor();
            assertEquals(0, exit, "Isolated JVM (" + mode + ") without --add-exports flags failed\n" + output);
            assertTrue(output.contains("CUSTOM_LOADER_OK"), "Missing custom loader success marker for " + mode + "\n" + output);
        }
    }

    private static Set<String> invokedMethodsInHyperLane(String methodName) throws Exception {
        byte[] bytes = readClassBytes(HyperLane.class);
        ClassModel model = ClassFile.of().parse(bytes);
        Set<String> calls = new HashSet<>();
        for (MethodModel method : model.methods()) {
            if (!method.methodName().stringValue().equals(methodName)) {
                continue;
            }
            if (method.code().isEmpty()) {
                continue;
            }
            for (CodeElement el : method.code().get()) {
                if (el instanceof InvokeInstruction inv) {
                    calls.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                }
            }
        }
        return calls;
    }

    private static byte[] readClassBytes(Class<?> type) throws Exception {
        String resource = "/" + type.getName().replace('.', '/') + ".class";
        try (InputStream in = type.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing class resource " + resource);
            }
            return in.readAllBytes();
        }
    }
}
