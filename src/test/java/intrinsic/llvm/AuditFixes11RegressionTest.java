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
import intrinsic.nativeaccess.NativeIntrinsic;
import intrinsic.nativeaccess.NativeIntrinsicBinder;
import intrinsic.vector.IntrinsicDouble4;
import intrinsic.vector.IntrinsicFloat8;
import intrinsic.vector.IntrinsicInt16;
import intrinsic.vector.IntrinsicInt8;
import intrinsic.vector.IntrinsicLong4;
import intrinsic.vector.VectorSupportAbi;
import intrinsic.vm.HotSpotMetaspace;
import java.io.IOException;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import jdk.internal.misc.Unsafe;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditFixes11RegressionTest {

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    public interface MultiNativeSpec {
        @NativeIntrinsic(symbol = "abs")
        int absInt(int value);

        @NativeIntrinsic(symbol = "labs")
        long absLong(long value);
    }

    @Test
    void binderCreateSupportsMultipleMethodsWithoutClassDataMismatch() {
        MultiNativeSpec spec = NativeIntrinsicBinder.create(MultiNativeSpec.class);
        assertEquals(42, spec.absInt(-42));
        assertEquals(123456789012L, spec.absLong(-123456789012L));
    }

    @Test
    void nativeBootstrapTimeoutInterruptsHungProcessWhileDrainingOutput() throws Exception {
        Class<?> nativeBootstrapClass = Class.forName("intrinsic.NativeBootstrap");
        Method waitMethod = nativeBootstrapClass.getDeclaredMethod(
                "waitForProcessWithDrain", Process.class, List.class, long.class, TimeUnit.class);
        waitMethod.setAccessible(true);

        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        List<String> cmd = windows
                ? List.of("cmd", "/c", "echo hanging && ping -n 20 127.0.0.1 >nul")
                : List.of("sh", "-c", "echo hanging; sleep 20");
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        long startNanos = System.nanoTime();
        try {
            InvocationTargetException ex = assertThrows(
                    InvocationTargetException.class,
                    () -> waitMethod.invoke(null, p, cmd, 300L, TimeUnit.MILLISECONDS));
            Throwable cause = ex.getCause();
            assertTrue(cause instanceof IOException, "Expected IOException, got " + cause);
            assertTrue(cause.getMessage().contains("Command timed out"), cause.getMessage());
            assertTrue(cause.getMessage().contains("hanging"), cause.getMessage());
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            assertTrue(elapsedMs < 5_000L, "Timeout took too long: " + elapsedMs + "ms");
            assertFalse(p.isAlive(), "Hung process must be destroyed after timeout");
        } finally {
            if (p.isAlive()) {
                p.destroyForcibly();
            }
        }
    }

    @Test
    void trampolineRetainsCleanerTokenWithStableFieldAndReachabilityFence() throws Throwable {
        Method wrap = NativeIntrinsicBinder.class.getDeclaredMethod(
                "wrapTrampoline", MethodHandle.class, Object.class);
        wrap.setAccessible(true);

        MethodHandle add = MethodHandles.lookup().findStatic(
                AuditFixes11RegressionTest.class, "addInts",
                MethodType.methodType(int.class, int.class, int.class));
        Object token = new Object();
        MethodHandle wrapped = (MethodHandle) wrap.invoke(null, add, token);
        assertEquals(7, (int) wrapped.invokeExact(3, 4));

        // Verify the trampoline hidden class holds the exact token in a static field
        Unsafe u = Unsafe.getUnsafe();
        Field memberField = null;
        for (Class<?> c = wrapped.getClass(); c != null && memberField == null; c = c.getSuperclass()) {
            try {
                memberField = c.getDeclaredField("member");
            } catch (NoSuchFieldException ignored) {
            }
        }
        assertNotNull(memberField, "DirectMethodHandle.member not found on " + wrapped.getClass());
        Object member = u.getReference(wrapped, u.objectFieldOffset(memberField));
        Field clazzField = member.getClass().getDeclaredField("clazz");
        Class<?> trampolineClass = (Class<?>) u.getReference(member, u.objectFieldOffset(clazzField));
        Field tokenField = trampolineClass.getDeclaredField("TOKEN");
        Object tokenBase = u.staticFieldBase(tokenField);
        long tokenOffset = u.staticFieldOffset(tokenField);
        assertSame(token, u.getReference(tokenBase, tokenOffset));
        assertTrue(tokenField.isAnnotationPresent(jdk.internal.vm.annotation.Stable.class));

        // Verify exceptional path still executes cleanly after the reachabilityFence handler
        MethodHandle boom = MethodHandles.lookup().findStatic(
                AuditFixes11RegressionTest.class, "throwSample",
                MethodType.methodType(int.class, int.class));
        MethodHandle wrappedBoom = (MethodHandle) wrap.invoke(null, boom, token);
        IllegalStateException thrown = assertThrows(
                IllegalStateException.class,
                () -> {
                    int ignored = (int) wrappedBoom.invokeExact(5);
                    assertEquals(5, ignored);
                });
        assertEquals("boom:5", thrown.getMessage());

        // Exercise bindMachineCode end to end on supported Linux/macOS architectures
        String arch = System.getProperty("os.arch", "").toLowerCase();
        if (arch.contains("amd64") || arch.contains("x86_64")) {
            byte[] ret42 = new byte[] { (byte) 0xB8, 42, 0, 0, 0, (byte) 0xC3 };
            MethodHandle mh = NativeIntrinsicBinder.bindMachineCode(
                    ret42, FunctionDescriptor.of(ValueLayout.JAVA_INT), true, false);
            assertEquals(42, (int) mh.invokeExact());
        } else if (arch.contains("aarch64") || arch.contains("arm64")) {
            byte[] ret42 = new byte[] {
                    (byte) 0x40, (byte) 0x05, (byte) 0x80, (byte) 0x52,
                    (byte) 0xC0, (byte) 0x03, (byte) 0x5F, (byte) 0xD6
            };
            MethodHandle mh = NativeIntrinsicBinder.bindMachineCode(
                    ret42, FunctionDescriptor.of(ValueLayout.JAVA_INT), true, false);
            assertEquals(42, (int) mh.invokeExact());
        }
    }

    private static int addInts(int a, int b) {
        return a + b;
    }

    private static int throwSample(int x) {
        throw new IllegalStateException("boom:" + x);
    }

    private static final class SyntheticConvertTargets {
        static Object convert(Object a, Class<?> fromVectorClass, int fromEtype) {
            return null;
        }

        static Object convert(Object a, Class<?> fromVectorClass, Class<?> fromEtype) {
            return null;
        }
    }

    @Test
    void vectorSupportAbiConvertChecksParam2OnlyAndEmittersUseActualOpNames() throws Exception {
        Method laneParamIsClass = VectorSupportAbi.class.getDeclaredMethod("laneParamIsClass", Method.class);
        laneParamIsClass.setAccessible(true);

        Method intEtype = SyntheticConvertTargets.class.getDeclaredMethod(
                "convert", Object.class, Class.class, int.class);
        Method classEtype = SyntheticConvertTargets.class.getDeclaredMethod(
                "convert", Object.class, Class.class, Class.class);

        assertFalse((boolean) laneParamIsClass.invoke(null, intEtype));
        assertTrue((boolean) laneParamIsClass.invoke(null, classEtype));

        // Verify source emitters pass actual op names rather than hardcoding "load" everywhere
        for (String fileName : List.of(
                "IntrinsicFloat8.java",
                "IntrinsicDouble4.java",
                "IntrinsicInt8.java",
                "IntrinsicInt16.java",
                "IntrinsicLong4.java")) {
            Path src = Path.of("src/main/java/intrinsic/vector", fileName);
            String text = Files.readString(src);
            assertTrue(text.contains("emitLaneType(code, ") && text.contains("\"store\""), fileName);
            assertTrue(text.contains("\"binaryOp\""), fileName);
            assertTrue(text.contains("\"reductionCoerced\""), fileName);
            assertTrue(text.contains("\"fromBitsCoerced\""), fileName);
        }
        assertTrue(Files.readString(Path.of("src/main/java/intrinsic/vector/IntrinsicInt8.java"))
                .contains("\"convert\""));
        assertTrue(Files.readString(Path.of("src/main/java/intrinsic/vector/IntrinsicInt16.java"))
                .contains("\"convert\""));
    }

    @Test
    void vectorHeapFallbacksWorkWithoutIllegalAccessException() throws Exception {
        assertTrue(Object.class.getModule().isExported("jdk.internal.vm.vector", Intrinsic.class.getModule()));

        // Float8
        {
            assertNotNull(IntrinsicFloat8.emitter());
            float[] src = { 1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f };
            float[] dst = new float[8];
            Method loadFb = IntrinsicFloat8.class.getDeclaredMethod("loadHeapFallback", Object.class, long.class, Object.class);
            Method storeFb = IntrinsicFloat8.class.getDeclaredMethod("storeHeapFallback", Object.class, long.class, Object.class);
            loadFb.setAccessible(true);
            storeFb.setAccessible(true);
            Object vec = loadFb.invoke(null, src, Unsafe.ARRAY_FLOAT_BASE_OFFSET, null);
            storeFb.invoke(null, dst, Unsafe.ARRAY_FLOAT_BASE_OFFSET, vec);
            assertArrayEquals(src, dst);
        }
        // Double4
        {
            assertNotNull(IntrinsicDouble4.emitter());
            double[] src = { 1.5, 2.5, 3.5, 4.5 };
            double[] dst = new double[4];
            Method loadFb = IntrinsicDouble4.class.getDeclaredMethod("loadHeapFallback", Object.class, long.class, Object.class);
            Method storeFb = IntrinsicDouble4.class.getDeclaredMethod("storeHeapFallback", Object.class, long.class, Object.class);
            loadFb.setAccessible(true);
            storeFb.setAccessible(true);
            Object vec = loadFb.invoke(null, src, Unsafe.ARRAY_DOUBLE_BASE_OFFSET, null);
            storeFb.invoke(null, dst, Unsafe.ARRAY_DOUBLE_BASE_OFFSET, vec);
            assertArrayEquals(src, dst);
        }
        // Int8
        {
            assertNotNull(IntrinsicInt8.emitter());
            int[] src = { 10, 20, 30, 40, 50, 60, 70, 80 };
            int[] dst = new int[8];
            Method loadFb = IntrinsicInt8.class.getDeclaredMethod("loadHeapFallback", Object.class, long.class, Object.class);
            Method storeFb = IntrinsicInt8.class.getDeclaredMethod("storeHeapFallback", Object.class, long.class, Object.class);
            loadFb.setAccessible(true);
            storeFb.setAccessible(true);
            Object vec = loadFb.invoke(null, src, Unsafe.ARRAY_INT_BASE_OFFSET, null);
            storeFb.invoke(null, dst, Unsafe.ARRAY_INT_BASE_OFFSET, vec);
            assertArrayEquals(src, dst);
        }
        // Int16
        {
            assertNotNull(IntrinsicInt16.emitter());
            short[] src = { 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16 };
            short[] dst = new short[16];
            Method loadFb = IntrinsicInt16.class.getDeclaredMethod("loadHeapFallback", Object.class, long.class, Object.class);
            Method storeFb = IntrinsicInt16.class.getDeclaredMethod("storeHeapFallback", Object.class, long.class, Object.class);
            loadFb.setAccessible(true);
            storeFb.setAccessible(true);
            Object vec = loadFb.invoke(null, src, Unsafe.ARRAY_SHORT_BASE_OFFSET, null);
            storeFb.invoke(null, dst, Unsafe.ARRAY_SHORT_BASE_OFFSET, vec);
            assertArrayEquals(src, dst);
        }
        // Long4
        {
            assertNotNull(IntrinsicLong4.emitter());
            long[] src = { 100L, -200L, 300L, -400L };
            long[] dst = new long[4];
            Method loadFb = IntrinsicLong4.class.getDeclaredMethod("loadHeapFallback", Object.class, long.class, Object.class);
            Method storeFb = IntrinsicLong4.class.getDeclaredMethod("storeHeapFallback", Object.class, long.class, Object.class);
            loadFb.setAccessible(true);
            storeFb.setAccessible(true);
            Object vec = loadFb.invoke(null, src, Unsafe.ARRAY_LONG_BASE_OFFSET, null);
            storeFb.invoke(null, dst, Unsafe.ARRAY_LONG_BASE_OFFSET, vec);
            assertArrayEquals(src, dst);
        }
    }

    @Test
    void hotSpotMetaspaceRejectsSentinelMinusOneWhenMapsUnavailable() throws Exception {
        Field unavailableField = HotSpotMetaspace.class.getDeclaredField("readableRangesUnavailable");
        unavailableField.setAccessible(true);
        boolean prev = unavailableField.getBoolean(null);

        Method isReadableByte = HotSpotMetaspace.class.getDeclaredMethod("isReadableByte", long.class);
        Method isReadableBytes = HotSpotMetaspace.class.getDeclaredMethod("isReadableBytes", long.class, long.class);
        isReadableByte.setAccessible(true);
        isReadableBytes.setAccessible(true);

        try {
            unavailableField.setBoolean(null, true);
            assertFalse((boolean) isReadableByte.invoke(null, -1L));
            assertFalse((boolean) isReadableBytes.invoke(null, -1L, 1L));
            assertFalse((boolean) isReadableBytes.invoke(null, 0L, 1L));
        } finally {
            unavailableField.setBoolean(null, prev);
        }
    }
}
