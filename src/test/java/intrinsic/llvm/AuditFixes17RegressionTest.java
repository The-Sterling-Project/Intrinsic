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

import intrinsic.nativeaccess.NativeIntrinsic;
import intrinsic.nativeaccess.NativeIntrinsicBinder;
import intrinsic.vector.VectorSupportAbi;
import intrinsic.vm.HotSpotMetaspace;
import intrinsic.vm.HotSpotVmStructs;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.MethodTypeDesc;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditFixes17RegressionTest {

    private static final int MEM_COMMIT = 0x1000;
    private static final int MEM_FREE = 0x10000;
    private static final int PAGE_READONLY = 0x02;
    private static final int PAGE_READWRITE = 0x04;
    private static final int PAGE_EXECUTE_READ = 0x20;

    // Sample signatures mirroring JDK 25-26 Class<?> and JDK 27+ int lane encodings
    @SuppressWarnings("unused")
    private static Object broadcastCoerced(Class<?> vClass, Class<?> eClass, int length, long bits, Object s, Object op) {
        return null;
    }

    @SuppressWarnings("unused")
    private static Object broadcastCoerced(Class<?> vClass, int eBasicType, int length, long bits, Object s, Object op) {
        return null;
    }

    @Test
    void broadcastCoercedLaneEncodingMatchesFromBitsCoerced() throws Exception {
        if (VectorSupportAbi.hasOp("broadcastCoerced")) {
            assertEquals(
                    VectorSupportAbi.laneTypeIsClass("fromBitsCoerced"),
                    VectorSupportAbi.laneTypeIsClass("broadcastCoerced"));
        }

        Method laneParamIsClass = VectorSupportAbi.class.getDeclaredMethod(
                "laneParamIsClass", Method.class, MethodTypeDesc.class);
        laneParamIsClass.setAccessible(true);
        Method descriptorOf = VectorSupportAbi.class.getDeclaredMethod("descriptorOf", Method.class);
        descriptorOf.setAccessible(true);

        Method classLane = AuditFixes17RegressionTest.class.getDeclaredMethod(
                "broadcastCoerced", Class.class, Class.class, int.class, long.class, Object.class, Object.class);
        Method intLane = AuditFixes17RegressionTest.class.getDeclaredMethod(
                "broadcastCoerced", Class.class, int.class, int.class, long.class, Object.class, Object.class);

        MethodTypeDesc classDesc = (MethodTypeDesc) descriptorOf.invoke(null, classLane);
        MethodTypeDesc intDesc = (MethodTypeDesc) descriptorOf.invoke(null, intLane);

        assertTrue((boolean) laneParamIsClass.invoke(null, classLane, classDesc));
        assertFalse((boolean) laneParamIsClass.invoke(null, intLane, intDesc));
    }

    @Test
    void hotSpotVmStructsInReadableRangeSpansAdjacentUnmergedRanges() throws Exception {
        Class<?> rangeClass = Class.forName("intrinsic.vm.HotSpotVmStructs$MemoryRange");
        Constructor<?> ctor = rangeClass.getDeclaredConstructor(long.class, long.class);
        ctor.setAccessible(true);

        Object r1 = ctor.newInstance(0x1000L, 0x2000L);
        Object r2 = ctor.newInstance(0x2000L, 0x3000L);
        Object r3 = ctor.newInstance(0x4000L, 0x5000L);
        Object top = ctor.newInstance(-0x1000L, 0L);

        Method inReadableRange = HotSpotVmStructs.class.getDeclaredMethod(
                "inReadableRange", List.class, long.class, long.class);
        inReadableRange.setAccessible(true);

        // Intentionally unsorted to verify adjacency handling without pre-sorting
        List<Object> ranges = List.of(r2, top, r3, r1);

        assertTrue((boolean) inReadableRange.invoke(null, ranges, 0x1FFCL, 8L));
        assertTrue((boolean) inReadableRange.invoke(null, ranges, 0x1000L, 0x2000L));
        assertFalse((boolean) inReadableRange.invoke(null, ranges, 0x2FFCL, 8L));
        assertFalse((boolean) inReadableRange.invoke(null, ranges, 0x3FFCL, 8L));
        assertTrue((boolean) inReadableRange.invoke(null, ranges, -8L, 8L));
        assertFalse((boolean) inReadableRange.invoke(null, ranges, -8L, 16L));
    }

    @Test
    void virtualQueryBytecodeReadsStateAtOffset32() throws Exception {
        assertVirtualQueryOffsets(HotSpotVmStructs.class);
        assertVirtualQueryOffsets(HotSpotMetaspace.class);
    }

    @Test
    void hotSpotVmStructsVirtualQueryHandlesStateMultiRegionAndHighAddresses() throws Exception {
        verifyVirtualQueryBehavior(HotSpotVmStructs.class);
    }

    @Test
    void hotSpotMetaspaceVirtualQueryHandlesStateMultiRegionAndHighAddresses() throws Exception {
        verifyVirtualQueryBehavior(HotSpotMetaspace.class);
    }

    private static void assertVirtualQueryOffsets(Class<?> target) throws Exception {
        String resource = "/" + target.getName().replace('.', '/') + ".class";
        byte[] bytes;
        try (InputStream in = target.getResourceAsStream(resource)) {
            if (in == null) {
                throw new AssertionError("Missing class resource: " + resource);
            }
            bytes = in.readAllBytes();
        }
        ClassModel model = ClassFile.of().parse(bytes);
        MethodModel method = model.methods().stream()
                .filter(m -> m.methodName().stringValue().equals("isReadableByVirtualQuery"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing isReadableByVirtualQuery in " + target.getName()));

        Set<Long> intOffsets = new HashSet<>();
        Set<Long> longOffsets = new HashSet<>();
        Long lastLongConst = null;
        for (CodeElement elem : method.code().orElseThrow()) {
            if (elem instanceof ConstantInstruction ci) {
                Object val = ci.constantValue();
                if (val instanceof Long l) {
                    lastLongConst = l;
                }
            } else if (elem instanceof InvokeInstruction ii
                    && ii.owner().asInternalName().equals("java/lang/foreign/MemorySegment")
                    && ii.name().stringValue().equals("get")
                    && lastLongConst != null) {
                String desc = ii.type().stringValue();
                if (desc.contains("OfInt;J)I")) {
                    intOffsets.add(lastLongConst);
                } else if (desc.contains("OfLong;J)J")) {
                    longOffsets.add(lastLongConst);
                }
            } else if (elem instanceof Instruction) {
                lastLongConst = null;
            }
        }

        assertTrue(intOffsets.contains(32L), target.getSimpleName() + " must read State at offset 32, got " + intOffsets);
        assertTrue(intOffsets.contains(36L), target.getSimpleName() + " must read Protect at offset 36, got " + intOffsets);
        assertFalse(intOffsets.contains(16L), target.getSimpleName() + " must not read offset 16 as int, got " + intOffsets);
        assertTrue(longOffsets.contains(0L), target.getSimpleName() + " must read BaseAddress at offset 0, got " + longOffsets);
        assertTrue(longOffsets.contains(24L), target.getSimpleName() + " must read RegionSize at offset 24, got " + longOffsets);
    }

    private static long fakeVirtualQuery(MemorySegment addrSeg, MemorySegment mbi, long len) {
        long addr = addrSeg.address();
        if (len < 48L) {
            return 0L;
        }
        long base;
        long size;
        int allocProtect;
        int state;
        int protect;
        if (Long.compareUnsigned(addr, 0x10000L) >= 0 && Long.compareUnsigned(addr, 0x11000L) < 0) {
            base = 0x10000L;
            size = 0x1000L;
            allocProtect = PAGE_READWRITE;
            state = MEM_COMMIT;
            protect = PAGE_READONLY;
        } else if (Long.compareUnsigned(addr, 0x11000L) >= 0 && Long.compareUnsigned(addr, 0x12000L) < 0) {
            base = 0x11000L;
            size = 0x1000L;
            allocProtect = PAGE_READWRITE;
            state = MEM_COMMIT;
            protect = PAGE_READWRITE;
        } else if (Long.compareUnsigned(addr, 0x12000L) >= 0 && Long.compareUnsigned(addr, 0x13000L) < 0) {
            base = 0x12000L;
            size = 0x1000L;
            allocProtect = MEM_COMMIT;
            state = MEM_FREE;
            protect = PAGE_READWRITE;
        } else if (Long.compareUnsigned(addr, -0x1000L) >= 0 && Long.compareUnsigned(addr, -8L) < 0) {
            base = -0x1000L;
            size = 0x0FF8L;
            allocProtect = PAGE_READWRITE;
            state = MEM_COMMIT;
            protect = PAGE_READONLY;
        } else if (Long.compareUnsigned(addr, -8L) >= 0) {
            base = -8L;
            size = 8L;
            allocProtect = PAGE_READWRITE;
            state = MEM_FREE;
            protect = PAGE_READONLY;
        } else {
            return 0L;
        }
        mbi.set(ValueLayout.JAVA_LONG, 0, base);
        mbi.set(ValueLayout.JAVA_LONG, 8, base);
        mbi.set(ValueLayout.JAVA_INT, 16, allocProtect);
        mbi.set(ValueLayout.JAVA_SHORT, 20, (short) 0);
        mbi.set(ValueLayout.JAVA_LONG, 24, size);
        mbi.set(ValueLayout.JAVA_INT, 32, state);
        mbi.set(ValueLayout.JAVA_INT, 36, protect);
        mbi.set(ValueLayout.JAVA_INT, 40, 0x20000);
        return 48L;
    }

    @NativeIntrinsic(symbol = "labs", library = "customlib")
    private static long labsCustom(long x) {
        return x;
    }

    @NativeIntrinsic(symbol = "labs")
    private static long labsExact(long x) {
        return x;
    }

    @NativeIntrinsic(symbol = "labs")
    private static int labsWrongRet(long x) {
        return (int) x;
    }

    @NativeIntrinsic(symbol = "labs")
    private static long labsWrongParam(int x) {
        return x;
    }

    @NativeIntrinsic(symbol = "labs")
    private static long labsWrongArity(long x, int y) {
        return x + y;
    }

    @NativeIntrinsic(symbol = "strtol")
    private static long strtolSeg(MemorySegment s, MemorySegment end, int base) {
        return 0L;
    }

    @NativeIntrinsic(symbol = "strtol")
    private static long strtolLong(long s, long end, int base) {
        return 0L;
    }

    @NativeIntrinsic(symbol = "strtol")
    private static int strtolWrongRet(MemorySegment s, MemorySegment end, int base) {
        return 0;
    }

    @NativeIntrinsic(symbol = "strtol")
    private static long strtolWrongBase(MemorySegment s, MemorySegment end, long base) {
        return 0L;
    }

    @NativeIntrinsic(symbol = "strtoul")
    private static long strtoulMixed(long s, MemorySegment end, int base) {
        return 0L;
    }

    @NativeIntrinsic(symbol = "strtoul")
    private static long strtoulWrongBase(MemorySegment s, MemorySegment end, short base) {
        return 0L;
    }

    @Test
    void nativeIntrinsicBinderRestrictsWindowsCrtAliasingToDefaultLookupAndExactSignatures() throws Exception {
        Method resolvedSymbolName = NativeIntrinsicBinder.class.getDeclaredMethod(
                "resolvedSymbolName", Method.class, NativeIntrinsic.class);
        resolvedSymbolName.setAccessible(true);
        Method windowsDefaultCrtAlias = NativeIntrinsicBinder.class.getDeclaredMethod(
                "windowsDefaultCrtAlias", String.class, Method.class);
        windowsDefaultCrtAlias.setAccessible(true);

        Method labsCustom = AuditFixes17RegressionTest.class.getDeclaredMethod("labsCustom", long.class);
        Method labsExact = AuditFixes17RegressionTest.class.getDeclaredMethod("labsExact", long.class);
        Method labsWrongRet = AuditFixes17RegressionTest.class.getDeclaredMethod("labsWrongRet", long.class);
        Method labsWrongParam = AuditFixes17RegressionTest.class.getDeclaredMethod("labsWrongParam", int.class);
        Method labsWrongArity = AuditFixes17RegressionTest.class.getDeclaredMethod("labsWrongArity", long.class, int.class);
        Method strtolSeg = AuditFixes17RegressionTest.class.getDeclaredMethod(
                "strtolSeg", MemorySegment.class, MemorySegment.class, int.class);
        Method strtolLong = AuditFixes17RegressionTest.class.getDeclaredMethod(
                "strtolLong", long.class, long.class, int.class);
        Method strtolWrongRet = AuditFixes17RegressionTest.class.getDeclaredMethod(
                "strtolWrongRet", MemorySegment.class, MemorySegment.class, int.class);
        Method strtolWrongBase = AuditFixes17RegressionTest.class.getDeclaredMethod(
                "strtolWrongBase", MemorySegment.class, MemorySegment.class, long.class);
        Method strtoulMixed = AuditFixes17RegressionTest.class.getDeclaredMethod(
                "strtoulMixed", long.class, MemorySegment.class, int.class);
        Method strtoulWrongBase = AuditFixes17RegressionTest.class.getDeclaredMethod(
                "strtoulWrongBase", MemorySegment.class, MemorySegment.class, short.class);

        String prevOs = System.getProperty("os.name");
        try {
            System.setProperty("os.name", "Windows 11");
            assertEquals("labs", resolvedSymbolName.invoke(null, labsCustom, labsCustom.getAnnotation(NativeIntrinsic.class)));
            assertEquals("labs", resolvedSymbolName.invoke(null, labsExact, labsExact.getAnnotation(NativeIntrinsic.class)));
            assertEquals("labs", resolvedSymbolName.invoke(null, labsWrongRet, labsWrongRet.getAnnotation(NativeIntrinsic.class)));
            assertEquals("strtol", resolvedSymbolName.invoke(null, strtolSeg, strtolSeg.getAnnotation(NativeIntrinsic.class)));

            assertEquals("llabs", windowsDefaultCrtAlias.invoke(null, "labs", labsExact));
            assertEquals("labs", windowsDefaultCrtAlias.invoke(null, "labs", labsWrongRet));
            assertEquals("labs", windowsDefaultCrtAlias.invoke(null, "labs", labsWrongParam));
            assertEquals("labs", windowsDefaultCrtAlias.invoke(null, "labs", labsWrongArity));

            assertEquals("strtoll", windowsDefaultCrtAlias.invoke(null, "strtol", strtolSeg));
            assertEquals("strtoll", windowsDefaultCrtAlias.invoke(null, "strtol", strtolLong));
            assertEquals("strtol", windowsDefaultCrtAlias.invoke(null, "strtol", strtolWrongRet));
            assertEquals("strtol", windowsDefaultCrtAlias.invoke(null, "strtol", strtolWrongBase));

            assertEquals("strtoull", windowsDefaultCrtAlias.invoke(null, "strtoul", strtoulMixed));
            assertEquals("strtoul", windowsDefaultCrtAlias.invoke(null, "strtoul", strtoulWrongBase));

            System.setProperty("os.name", "Linux");
            assertEquals("labs", windowsDefaultCrtAlias.invoke(null, "labs", labsExact));
        } finally {
            if (prevOs == null) {
                System.clearProperty("os.name");
            } else {
                System.setProperty("os.name", prevOs);
            }
        }

        // Verify resolvedSymbolName itself never invokes windowsDefaultCrtAlias
        String resource = "/" + NativeIntrinsicBinder.class.getName().replace('.', '/') + ".class";
        byte[] bytes;
        try (InputStream in = NativeIntrinsicBinder.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new AssertionError("Missing class resource: " + resource);
            }
            bytes = in.readAllBytes();
        }
        ClassModel model = ClassFile.of().parse(bytes);
        MethodModel resolvedMethod = model.methods().stream()
                .filter(m -> m.methodName().stringValue().equals("resolvedSymbolName"))
                .findFirst()
                .orElseThrow();
        for (CodeElement elem : resolvedMethod.code().orElseThrow()) {
            if (elem instanceof InvokeInstruction ii) {
                assertFalse(ii.name().stringValue().equals("windowsDefaultCrtAlias"),
                        "resolvedSymbolName must not invoke windowsDefaultCrtAlias");
            }
        }
    }

    private static volatile List<Long> scanQueriedAddrs;
    private static volatile int scanScenario;

    private static long fakeModuleVirtualQuery(MemorySegment addrSeg, MemorySegment mbi, long len) {
        if (len < 48L) {
            return 0L;
        }
        long addr = addrSeg.address();
        scanQueriedAddrs.add(addr);
        long base;
        long alloc;
        long size;
        int state;
        int protect;
        if (scanScenario == 0 || scanScenario == 1) {
            if (addr == 0x20000L) {
                base = 0x20000L;
                alloc = 0x20000L;
                size = 0x1000L;
                state = MEM_COMMIT;
                protect = PAGE_READONLY;
            } else if (addr == 0x21000L) {
                base = 0x21000L;
                alloc = 0x20000L;
                size = 0x1000L;
                state = MEM_COMMIT;
                protect = PAGE_EXECUTE_READ;
            } else if (addr == 0x22000L) {
                base = 0x22000L;
                alloc = (scanScenario == 0) ? 0x22000L : 0x20000L;
                size = 0x1000L;
                state = (scanScenario == 0) ? MEM_COMMIT : MEM_FREE;
                protect = PAGE_READONLY;
            } else if (addr == 0x23000L) {
                base = 0x23000L;
                alloc = 0x20000L;
                size = 0x1000L;
                state = MEM_COMMIT;
                protect = PAGE_READONLY;
            } else {
                // Initial query for knownJvmSymbolAddress()
                base = 0x20000L;
                alloc = 0x20000L;
                size = 0x1000L;
                state = MEM_COMMIT;
                protect = PAGE_READONLY;
            }
        } else {
            // Wraparound scenario: regionBase + regionSize wraps past 0 to 0x1000L
            base = -0x1000L;
            alloc = -0x1000L;
            size = 0x2000L;
            state = MEM_COMMIT;
            protect = PAGE_READONLY;
        }
        mbi.set(ValueLayout.JAVA_LONG, 0, base);
        mbi.set(ValueLayout.JAVA_LONG, 8, alloc);
        mbi.set(ValueLayout.JAVA_INT, 16, PAGE_READWRITE);
        mbi.set(ValueLayout.JAVA_SHORT, 20, (short) 0);
        mbi.set(ValueLayout.JAVA_LONG, 24, size);
        mbi.set(ValueLayout.JAVA_INT, 32, state);
        mbi.set(ValueLayout.JAVA_INT, 36, protect);
        mbi.set(ValueLayout.JAVA_INT, 40, 0x20000);
        return 48L;
    }

    @Test
    void hotSpotVmStructsCollectScanRangesStopsAtAllocationBaseMemFreeAndWraparound() throws Exception {
        String prevOs = System.getProperty("os.name");
        Field handleField = HotSpotVmStructs.class.getDeclaredField("virtualQueryHandle");
        Field unavailableField = HotSpotVmStructs.class.getDeclaredField("virtualQueryUnavailable");
        handleField.setAccessible(true);
        unavailableField.setAccessible(true);
        Object prevHandle = handleField.get(null);
        boolean prevUnavailable = unavailableField.getBoolean(null);

        Method collect = HotSpotVmStructs.class.getDeclaredMethod(
                "collectScanRangesFromVirtualQuery", List.class, List.class);
        collect.setAccessible(true);
        Class<?> rangeClass = Class.forName("intrinsic.vm.HotSpotVmStructs$MemoryRange");
        Method loMethod = rangeClass.getDeclaredMethod("lo");
        Method hiMethod = rangeClass.getDeclaredMethod("hi");
        loMethod.setAccessible(true);
        hiMethod.setAccessible(true);

        MethodHandle fake = MethodHandles.lookup().findStatic(
                AuditFixes17RegressionTest.class,
                "fakeModuleVirtualQuery",
                MethodType.methodType(long.class, MemorySegment.class, MemorySegment.class, long.class));

        try {
            System.setProperty("os.name", "Windows 11");
            handleField.set(null, fake);
            unavailableField.setBoolean(null, false);

            for (int scenario = 0; scenario <= 1; scenario++) {
                scanScenario = scenario;
                scanQueriedAddrs = new ArrayList<>();
                List<Object> scanRanges = new ArrayList<>();
                List<Object> readableRanges = new ArrayList<>();
                boolean ok = (boolean) collect.invoke(null, scanRanges, readableRanges);
                assertTrue(ok);
                assertEquals(2, readableRanges.size(), "scenario " + scenario);
                assertEquals(1, scanRanges.size(), "scenario " + scenario);
                assertEquals(0x20000L, loMethod.invoke(scanRanges.get(0)));
                assertEquals(0x21000L, hiMethod.invoke(scanRanges.get(0)));
                assertFalse(scanQueriedAddrs.contains(0x23000L), "Must stop at boundary in scenario " + scenario);
            }

            scanScenario = 2;
            scanQueriedAddrs = new ArrayList<>();
            List<Object> wrapScanRanges = new ArrayList<>();
            List<Object> wrapReadableRanges = new ArrayList<>();
            boolean wrapOk = (boolean) collect.invoke(null, wrapScanRanges, wrapReadableRanges);
            assertTrue(wrapOk);
            assertTrue(wrapReadableRanges.isEmpty(), "Wrapped range must not be inserted into readableRanges");
            assertTrue(wrapScanRanges.isEmpty(), "Wrapped range must not be inserted into scanRanges");
        } finally {
            if (prevOs == null) {
                System.clearProperty("os.name");
            } else {
                System.setProperty("os.name", prevOs);
            }
            handleField.set(null, prevHandle);
            unavailableField.setBoolean(null, prevUnavailable);
        }
    }

    private static void verifyVirtualQueryBehavior(Class<?> target) throws Exception {
        String prevOs = System.getProperty("os.name");
        Field handleField = target.getDeclaredField("virtualQueryHandle");
        Field unavailableField = target.getDeclaredField("virtualQueryUnavailable");
        handleField.setAccessible(true);
        unavailableField.setAccessible(true);
        Object prevHandle = handleField.get(null);
        boolean prevUnavailable = unavailableField.getBoolean(null);

        Method method = target.getDeclaredMethod("isReadableByVirtualQuery", long.class, long.class);
        method.setAccessible(true);

        MethodHandle fake = MethodHandles.lookup().findStatic(
                AuditFixes17RegressionTest.class,
                "fakeVirtualQuery",
                MethodType.methodType(long.class, MemorySegment.class, MemorySegment.class, long.class));

        try {
            System.setProperty("os.name", "Windows 11");
            handleField.set(null, fake);
            unavailableField.setBoolean(null, false);

            // Offset 16 is PAGE_READWRITE while offset 32 is MEM_COMMIT
            assertTrue((boolean) method.invoke(null, 0x10000L, 16L));
            // Offset 16 is MEM_COMMIT while offset 32 is MEM_FREE
            assertFalse((boolean) method.invoke(null, 0x12000L, 16L));
            // Span crossing adjacent committed readable regions with different protections
            assertTrue((boolean) method.invoke(null, 0x10FFCL, 8L));
            // Span crossing from committed readable region into MEM_FREE region
            assertFalse((boolean) method.invoke(null, 0x11FFCL, 8L));
            // High-address span crossing past readable end into MEM_FREE region must not wrap to true
            assertTrue((boolean) method.invoke(null, -16L, 8L));
            assertFalse((boolean) method.invoke(null, -16L, 16L));
        } finally {
            if (prevOs == null) {
                System.clearProperty("os.name");
            } else {
                System.setProperty("os.name", prevOs);
            }
            handleField.set(null, prevHandle);
            unavailableField.setBoolean(null, prevUnavailable);
        }
    }
}
