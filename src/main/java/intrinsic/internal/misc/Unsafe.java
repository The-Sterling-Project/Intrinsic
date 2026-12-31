/*
 * Copyright (C) 2026 ExodusCoder9
 * SPDX-License-Identifier: LGPL-3.0-only
 *
 * MACHINE GENERATED FILE, DO NOT EDIT
 */

package intrinsic.internal.misc;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import jdk.internal.vm.annotation.ForceInline;

/**
 * Exposes static ForceInline wrappers around {@code jdk.internal.misc.Unsafe}.
 */
public final class Unsafe {
    private static final jdk.internal.misc.Unsafe U;

    public static final int ADDRESS_SIZE;
    public static final long ARRAY_BOOLEAN_BASE_OFFSET;
    public static final int ARRAY_BOOLEAN_INDEX_SCALE;
    public static final long ARRAY_BYTE_BASE_OFFSET;
    public static final int ARRAY_BYTE_INDEX_SCALE;
    public static final long ARRAY_CHAR_BASE_OFFSET;
    public static final int ARRAY_CHAR_INDEX_SCALE;
    public static final long ARRAY_DOUBLE_BASE_OFFSET;
    public static final int ARRAY_DOUBLE_INDEX_SCALE;
    public static final long ARRAY_FLOAT_BASE_OFFSET;
    public static final int ARRAY_FLOAT_INDEX_SCALE;
    public static final long ARRAY_INT_BASE_OFFSET;
    public static final int ARRAY_INT_INDEX_SCALE;
    public static final long ARRAY_LONG_BASE_OFFSET;
    public static final int ARRAY_LONG_INDEX_SCALE;
    public static final long ARRAY_OBJECT_BASE_OFFSET;
    public static final int ARRAY_OBJECT_INDEX_SCALE;
    public static final long ARRAY_SHORT_BASE_OFFSET;
    public static final int ARRAY_SHORT_INDEX_SCALE;
    public static final long INVALID_FIELD_OFFSET;
    public static final int PAGE_SIZE;

    static {
        exportJdkInternalMisc();
        try {
            Class<?> jdkUnsafe = Class.forName("jdk.internal.misc.Unsafe", false, null);
            MethodHandles.Lookup lookup = implLookup();
            if (lookup == null) throw new IllegalStateException("IMPL_LOOKUP unavailable");
            U = (jdk.internal.misc.Unsafe) lookup.findStatic(jdkUnsafe, "getUnsafe",
                    MethodType.methodType(jdkUnsafe)).invokeWithArguments();
            ADDRESS_SIZE = (int) lookup.findStaticGetter(jdkUnsafe, "ADDRESS_SIZE", int.class).invokeWithArguments();
            ARRAY_BOOLEAN_BASE_OFFSET = (long) lookup.findStaticGetter(jdkUnsafe, "ARRAY_BOOLEAN_BASE_OFFSET", long.class).invokeWithArguments();
            ARRAY_BOOLEAN_INDEX_SCALE = (int) lookup.findStaticGetter(jdkUnsafe, "ARRAY_BOOLEAN_INDEX_SCALE", int.class).invokeWithArguments();
            ARRAY_BYTE_BASE_OFFSET = (long) lookup.findStaticGetter(jdkUnsafe, "ARRAY_BYTE_BASE_OFFSET", long.class).invokeWithArguments();
            ARRAY_BYTE_INDEX_SCALE = (int) lookup.findStaticGetter(jdkUnsafe, "ARRAY_BYTE_INDEX_SCALE", int.class).invokeWithArguments();
            ARRAY_CHAR_BASE_OFFSET = (long) lookup.findStaticGetter(jdkUnsafe, "ARRAY_CHAR_BASE_OFFSET", long.class).invokeWithArguments();
            ARRAY_CHAR_INDEX_SCALE = (int) lookup.findStaticGetter(jdkUnsafe, "ARRAY_CHAR_INDEX_SCALE", int.class).invokeWithArguments();
            ARRAY_DOUBLE_BASE_OFFSET = (long) lookup.findStaticGetter(jdkUnsafe, "ARRAY_DOUBLE_BASE_OFFSET", long.class).invokeWithArguments();
            ARRAY_DOUBLE_INDEX_SCALE = (int) lookup.findStaticGetter(jdkUnsafe, "ARRAY_DOUBLE_INDEX_SCALE", int.class).invokeWithArguments();
            ARRAY_FLOAT_BASE_OFFSET = (long) lookup.findStaticGetter(jdkUnsafe, "ARRAY_FLOAT_BASE_OFFSET", long.class).invokeWithArguments();
            ARRAY_FLOAT_INDEX_SCALE = (int) lookup.findStaticGetter(jdkUnsafe, "ARRAY_FLOAT_INDEX_SCALE", int.class).invokeWithArguments();
            ARRAY_INT_BASE_OFFSET = (long) lookup.findStaticGetter(jdkUnsafe, "ARRAY_INT_BASE_OFFSET", long.class).invokeWithArguments();
            ARRAY_INT_INDEX_SCALE = (int) lookup.findStaticGetter(jdkUnsafe, "ARRAY_INT_INDEX_SCALE", int.class).invokeWithArguments();
            ARRAY_LONG_BASE_OFFSET = (long) lookup.findStaticGetter(jdkUnsafe, "ARRAY_LONG_BASE_OFFSET", long.class).invokeWithArguments();
            ARRAY_LONG_INDEX_SCALE = (int) lookup.findStaticGetter(jdkUnsafe, "ARRAY_LONG_INDEX_SCALE", int.class).invokeWithArguments();
            ARRAY_OBJECT_BASE_OFFSET = (long) lookup.findStaticGetter(jdkUnsafe, "ARRAY_OBJECT_BASE_OFFSET", long.class).invokeWithArguments();
            ARRAY_OBJECT_INDEX_SCALE = (int) lookup.findStaticGetter(jdkUnsafe, "ARRAY_OBJECT_INDEX_SCALE", int.class).invokeWithArguments();
            ARRAY_SHORT_BASE_OFFSET = (long) lookup.findStaticGetter(jdkUnsafe, "ARRAY_SHORT_BASE_OFFSET", long.class).invokeWithArguments();
            ARRAY_SHORT_INDEX_SCALE = (int) lookup.findStaticGetter(jdkUnsafe, "ARRAY_SHORT_INDEX_SCALE", int.class).invokeWithArguments();
            INVALID_FIELD_OFFSET = (long) lookup.findStaticGetter(jdkUnsafe, "INVALID_FIELD_OFFSET", long.class).invokeWithArguments();
            PAGE_SIZE = U.pageSize();
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    private static void exportJdkInternalMisc() {
        MethodHandles.Lookup lookup = implLookup();
        if (lookup == null) return;
        try {
            MethodHandle addExports = lookup.findVirtual(Module.class, "implAddExports",
                    MethodType.methodType(void.class, String.class, Module.class));
            addExports.invoke(Object.class.getModule(), "jdk.internal.misc", Unsafe.class.getModule());
        } catch (Throwable ignored) {
        }
    }

    private static MethodHandles.Lookup implLookup() {
        try {
            Class<?> sunUnsafeClass = Class.forName("sun.misc.Unsafe");
            Field theUnsafe = sunUnsafeClass.getDeclaredField("theUnsafe");
            theUnsafe.setAccessible(true);
            Object sunUnsafe = theUnsafe.get(null);
            Field implField = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
            Object base = sunUnsafeClass.getMethod("staticFieldBase", Field.class).invoke(sunUnsafe, implField);
            long offset = (long) sunUnsafeClass.getMethod("staticFieldOffset", Field.class).invoke(sunUnsafe, implField);
            return (MethodHandles.Lookup) sunUnsafeClass.getMethod("getObject", Object.class, long.class)
                    .invoke(sunUnsafe, base, offset);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Unsafe() {
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#addressSize}.
     *
     * @return the value returned by {@code addressSize}
     */
    @ForceInline
    public static int addressSize() {
        return U.addressSize();
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#allocateInstance}.
     *
     * @param p0 parameter 0 forwarded to {@code allocateInstance}
     *
     * @return the value returned by {@code allocateInstance}
     *
     * @throws java.lang.InstantiationException if thrown by {@code allocateInstance}
     */
    @ForceInline
    public static Object allocateInstance(Class<?> p0) throws java.lang.InstantiationException {
        return U.allocateInstance(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#allocateMemory}.
     *
     * @param p0 parameter 0 forwarded to {@code allocateMemory}
     *
     * @return the value returned by {@code allocateMemory}
     */
    @ForceInline
    public static long allocateMemory(long p0) {
        return U.allocateMemory(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#allocateUninitializedArray}.
     *
     * @param p0 parameter 0 forwarded to {@code allocateUninitializedArray}
     * @param p1 parameter 1 forwarded to {@code allocateUninitializedArray}
     *
     * @return the value returned by {@code allocateUninitializedArray}
     */
    @ForceInline
    public static Object allocateUninitializedArray(Class<?> p0, int p1) {
        return U.allocateUninitializedArray(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#arrayBaseOffset}.
     *
     * @param p0 parameter 0 forwarded to {@code arrayBaseOffset}
     *
     * @return the value returned by {@code arrayBaseOffset}
     */
    @ForceInline
    public static long arrayBaseOffset(Class<?> p0) {
        return U.arrayBaseOffset(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#arrayIndexScale}.
     *
     * @param p0 parameter 0 forwarded to {@code arrayIndexScale}
     *
     * @return the value returned by {@code arrayIndexScale}
     */
    @ForceInline
    public static int arrayIndexScale(Class<?> p0) {
        return U.arrayIndexScale(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeBoolean}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeBoolean}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeBoolean}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeBoolean}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeBoolean}
     *
     * @return the value returned by {@code compareAndExchangeBoolean}
     */
    @ForceInline
    public static boolean compareAndExchangeBoolean(Object p0, long p1, boolean p2, boolean p3) {
        return U.compareAndExchangeBoolean(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeBooleanAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeBooleanAcquire}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeBooleanAcquire}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeBooleanAcquire}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeBooleanAcquire}
     *
     * @return the value returned by {@code compareAndExchangeBooleanAcquire}
     */
    @ForceInline
    public static boolean compareAndExchangeBooleanAcquire(Object p0, long p1, boolean p2, boolean p3) {
        return U.compareAndExchangeBooleanAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeBooleanRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeBooleanRelease}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeBooleanRelease}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeBooleanRelease}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeBooleanRelease}
     *
     * @return the value returned by {@code compareAndExchangeBooleanRelease}
     */
    @ForceInline
    public static boolean compareAndExchangeBooleanRelease(Object p0, long p1, boolean p2, boolean p3) {
        return U.compareAndExchangeBooleanRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeByte}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeByte}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeByte}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeByte}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeByte}
     *
     * @return the value returned by {@code compareAndExchangeByte}
     */
    @ForceInline
    public static byte compareAndExchangeByte(Object p0, long p1, byte p2, byte p3) {
        return U.compareAndExchangeByte(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeByteAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeByteAcquire}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeByteAcquire}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeByteAcquire}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeByteAcquire}
     *
     * @return the value returned by {@code compareAndExchangeByteAcquire}
     */
    @ForceInline
    public static byte compareAndExchangeByteAcquire(Object p0, long p1, byte p2, byte p3) {
        return U.compareAndExchangeByteAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeByteRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeByteRelease}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeByteRelease}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeByteRelease}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeByteRelease}
     *
     * @return the value returned by {@code compareAndExchangeByteRelease}
     */
    @ForceInline
    public static byte compareAndExchangeByteRelease(Object p0, long p1, byte p2, byte p3) {
        return U.compareAndExchangeByteRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeChar}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeChar}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeChar}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeChar}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeChar}
     *
     * @return the value returned by {@code compareAndExchangeChar}
     */
    @ForceInline
    public static char compareAndExchangeChar(Object p0, long p1, char p2, char p3) {
        return U.compareAndExchangeChar(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeCharAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeCharAcquire}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeCharAcquire}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeCharAcquire}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeCharAcquire}
     *
     * @return the value returned by {@code compareAndExchangeCharAcquire}
     */
    @ForceInline
    public static char compareAndExchangeCharAcquire(Object p0, long p1, char p2, char p3) {
        return U.compareAndExchangeCharAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeCharRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeCharRelease}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeCharRelease}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeCharRelease}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeCharRelease}
     *
     * @return the value returned by {@code compareAndExchangeCharRelease}
     */
    @ForceInline
    public static char compareAndExchangeCharRelease(Object p0, long p1, char p2, char p3) {
        return U.compareAndExchangeCharRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeDouble}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeDouble}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeDouble}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeDouble}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeDouble}
     *
     * @return the value returned by {@code compareAndExchangeDouble}
     */
    @ForceInline
    public static double compareAndExchangeDouble(Object p0, long p1, double p2, double p3) {
        return U.compareAndExchangeDouble(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeDoubleAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeDoubleAcquire}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeDoubleAcquire}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeDoubleAcquire}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeDoubleAcquire}
     *
     * @return the value returned by {@code compareAndExchangeDoubleAcquire}
     */
    @ForceInline
    public static double compareAndExchangeDoubleAcquire(Object p0, long p1, double p2, double p3) {
        return U.compareAndExchangeDoubleAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeDoubleRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeDoubleRelease}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeDoubleRelease}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeDoubleRelease}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeDoubleRelease}
     *
     * @return the value returned by {@code compareAndExchangeDoubleRelease}
     */
    @ForceInline
    public static double compareAndExchangeDoubleRelease(Object p0, long p1, double p2, double p3) {
        return U.compareAndExchangeDoubleRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeFloat}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeFloat}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeFloat}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeFloat}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeFloat}
     *
     * @return the value returned by {@code compareAndExchangeFloat}
     */
    @ForceInline
    public static float compareAndExchangeFloat(Object p0, long p1, float p2, float p3) {
        return U.compareAndExchangeFloat(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeFloatAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeFloatAcquire}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeFloatAcquire}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeFloatAcquire}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeFloatAcquire}
     *
     * @return the value returned by {@code compareAndExchangeFloatAcquire}
     */
    @ForceInline
    public static float compareAndExchangeFloatAcquire(Object p0, long p1, float p2, float p3) {
        return U.compareAndExchangeFloatAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeFloatRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeFloatRelease}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeFloatRelease}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeFloatRelease}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeFloatRelease}
     *
     * @return the value returned by {@code compareAndExchangeFloatRelease}
     */
    @ForceInline
    public static float compareAndExchangeFloatRelease(Object p0, long p1, float p2, float p3) {
        return U.compareAndExchangeFloatRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeInt}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeInt}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeInt}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeInt}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeInt}
     *
     * @return the value returned by {@code compareAndExchangeInt}
     */
    @ForceInline
    public static int compareAndExchangeInt(Object p0, long p1, int p2, int p3) {
        return U.compareAndExchangeInt(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeIntAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeIntAcquire}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeIntAcquire}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeIntAcquire}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeIntAcquire}
     *
     * @return the value returned by {@code compareAndExchangeIntAcquire}
     */
    @ForceInline
    public static int compareAndExchangeIntAcquire(Object p0, long p1, int p2, int p3) {
        return U.compareAndExchangeIntAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeIntRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeIntRelease}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeIntRelease}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeIntRelease}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeIntRelease}
     *
     * @return the value returned by {@code compareAndExchangeIntRelease}
     */
    @ForceInline
    public static int compareAndExchangeIntRelease(Object p0, long p1, int p2, int p3) {
        return U.compareAndExchangeIntRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeLong}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeLong}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeLong}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeLong}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeLong}
     *
     * @return the value returned by {@code compareAndExchangeLong}
     */
    @ForceInline
    public static long compareAndExchangeLong(Object p0, long p1, long p2, long p3) {
        return U.compareAndExchangeLong(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeLongAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeLongAcquire}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeLongAcquire}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeLongAcquire}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeLongAcquire}
     *
     * @return the value returned by {@code compareAndExchangeLongAcquire}
     */
    @ForceInline
    public static long compareAndExchangeLongAcquire(Object p0, long p1, long p2, long p3) {
        return U.compareAndExchangeLongAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeLongRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeLongRelease}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeLongRelease}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeLongRelease}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeLongRelease}
     *
     * @return the value returned by {@code compareAndExchangeLongRelease}
     */
    @ForceInline
    public static long compareAndExchangeLongRelease(Object p0, long p1, long p2, long p3) {
        return U.compareAndExchangeLongRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeReference}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeReference}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeReference}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeReference}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeReference}
     *
     * @return the value returned by {@code compareAndExchangeReference}
     */
    @ForceInline
    public static Object compareAndExchangeReference(Object p0, long p1, Object p2, Object p3) {
        return U.compareAndExchangeReference(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeReferenceAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeReferenceAcquire}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeReferenceAcquire}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeReferenceAcquire}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeReferenceAcquire}
     *
     * @return the value returned by {@code compareAndExchangeReferenceAcquire}
     */
    @ForceInline
    public static Object compareAndExchangeReferenceAcquire(Object p0, long p1, Object p2, Object p3) {
        return U.compareAndExchangeReferenceAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeReferenceRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeReferenceRelease}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeReferenceRelease}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeReferenceRelease}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeReferenceRelease}
     *
     * @return the value returned by {@code compareAndExchangeReferenceRelease}
     */
    @ForceInline
    public static Object compareAndExchangeReferenceRelease(Object p0, long p1, Object p2, Object p3) {
        return U.compareAndExchangeReferenceRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeShort}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeShort}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeShort}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeShort}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeShort}
     *
     * @return the value returned by {@code compareAndExchangeShort}
     */
    @ForceInline
    public static short compareAndExchangeShort(Object p0, long p1, short p2, short p3) {
        return U.compareAndExchangeShort(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeShortAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeShortAcquire}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeShortAcquire}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeShortAcquire}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeShortAcquire}
     *
     * @return the value returned by {@code compareAndExchangeShortAcquire}
     */
    @ForceInline
    public static short compareAndExchangeShortAcquire(Object p0, long p1, short p2, short p3) {
        return U.compareAndExchangeShortAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndExchangeShortRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndExchangeShortRelease}
     * @param p1 parameter 1 forwarded to {@code compareAndExchangeShortRelease}
     * @param p2 parameter 2 forwarded to {@code compareAndExchangeShortRelease}
     * @param p3 parameter 3 forwarded to {@code compareAndExchangeShortRelease}
     *
     * @return the value returned by {@code compareAndExchangeShortRelease}
     */
    @ForceInline
    public static short compareAndExchangeShortRelease(Object p0, long p1, short p2, short p3) {
        return U.compareAndExchangeShortRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndSetBoolean}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndSetBoolean}
     * @param p1 parameter 1 forwarded to {@code compareAndSetBoolean}
     * @param p2 parameter 2 forwarded to {@code compareAndSetBoolean}
     * @param p3 parameter 3 forwarded to {@code compareAndSetBoolean}
     *
     * @return the value returned by {@code compareAndSetBoolean}
     */
    @ForceInline
    public static boolean compareAndSetBoolean(Object p0, long p1, boolean p2, boolean p3) {
        return U.compareAndSetBoolean(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndSetByte}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndSetByte}
     * @param p1 parameter 1 forwarded to {@code compareAndSetByte}
     * @param p2 parameter 2 forwarded to {@code compareAndSetByte}
     * @param p3 parameter 3 forwarded to {@code compareAndSetByte}
     *
     * @return the value returned by {@code compareAndSetByte}
     */
    @ForceInline
    public static boolean compareAndSetByte(Object p0, long p1, byte p2, byte p3) {
        return U.compareAndSetByte(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndSetChar}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndSetChar}
     * @param p1 parameter 1 forwarded to {@code compareAndSetChar}
     * @param p2 parameter 2 forwarded to {@code compareAndSetChar}
     * @param p3 parameter 3 forwarded to {@code compareAndSetChar}
     *
     * @return the value returned by {@code compareAndSetChar}
     */
    @ForceInline
    public static boolean compareAndSetChar(Object p0, long p1, char p2, char p3) {
        return U.compareAndSetChar(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndSetDouble}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndSetDouble}
     * @param p1 parameter 1 forwarded to {@code compareAndSetDouble}
     * @param p2 parameter 2 forwarded to {@code compareAndSetDouble}
     * @param p3 parameter 3 forwarded to {@code compareAndSetDouble}
     *
     * @return the value returned by {@code compareAndSetDouble}
     */
    @ForceInline
    public static boolean compareAndSetDouble(Object p0, long p1, double p2, double p3) {
        return U.compareAndSetDouble(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndSetFloat}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndSetFloat}
     * @param p1 parameter 1 forwarded to {@code compareAndSetFloat}
     * @param p2 parameter 2 forwarded to {@code compareAndSetFloat}
     * @param p3 parameter 3 forwarded to {@code compareAndSetFloat}
     *
     * @return the value returned by {@code compareAndSetFloat}
     */
    @ForceInline
    public static boolean compareAndSetFloat(Object p0, long p1, float p2, float p3) {
        return U.compareAndSetFloat(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndSetInt}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndSetInt}
     * @param p1 parameter 1 forwarded to {@code compareAndSetInt}
     * @param p2 parameter 2 forwarded to {@code compareAndSetInt}
     * @param p3 parameter 3 forwarded to {@code compareAndSetInt}
     *
     * @return the value returned by {@code compareAndSetInt}
     */
    @ForceInline
    public static boolean compareAndSetInt(Object p0, long p1, int p2, int p3) {
        return U.compareAndSetInt(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndSetLong}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndSetLong}
     * @param p1 parameter 1 forwarded to {@code compareAndSetLong}
     * @param p2 parameter 2 forwarded to {@code compareAndSetLong}
     * @param p3 parameter 3 forwarded to {@code compareAndSetLong}
     *
     * @return the value returned by {@code compareAndSetLong}
     */
    @ForceInline
    public static boolean compareAndSetLong(Object p0, long p1, long p2, long p3) {
        return U.compareAndSetLong(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndSetReference}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndSetReference}
     * @param p1 parameter 1 forwarded to {@code compareAndSetReference}
     * @param p2 parameter 2 forwarded to {@code compareAndSetReference}
     * @param p3 parameter 3 forwarded to {@code compareAndSetReference}
     *
     * @return the value returned by {@code compareAndSetReference}
     */
    @ForceInline
    public static boolean compareAndSetReference(Object p0, long p1, Object p2, Object p3) {
        return U.compareAndSetReference(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#compareAndSetShort}.
     *
     * @param p0 parameter 0 forwarded to {@code compareAndSetShort}
     * @param p1 parameter 1 forwarded to {@code compareAndSetShort}
     * @param p2 parameter 2 forwarded to {@code compareAndSetShort}
     * @param p3 parameter 3 forwarded to {@code compareAndSetShort}
     *
     * @return the value returned by {@code compareAndSetShort}
     */
    @ForceInline
    public static boolean compareAndSetShort(Object p0, long p1, short p2, short p3) {
        return U.compareAndSetShort(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#copyMemory}.
     *
     * @param p0 parameter 0 forwarded to {@code copyMemory}
     * @param p1 parameter 1 forwarded to {@code copyMemory}
     * @param p2 parameter 2 forwarded to {@code copyMemory}
     * @param p3 parameter 3 forwarded to {@code copyMemory}
     * @param p4 parameter 4 forwarded to {@code copyMemory}
     */
    @ForceInline
    public static void copyMemory(Object p0, long p1, Object p2, long p3, long p4) {
        U.copyMemory(p0, p1, p2, p3, p4);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#copyMemory}.
     *
     * @param p0 parameter 0 forwarded to {@code copyMemory}
     * @param p1 parameter 1 forwarded to {@code copyMemory}
     * @param p2 parameter 2 forwarded to {@code copyMemory}
     */
    @ForceInline
    public static void copyMemory(long p0, long p1, long p2) {
        U.copyMemory(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#copySwapMemory}.
     *
     * @param p0 parameter 0 forwarded to {@code copySwapMemory}
     * @param p1 parameter 1 forwarded to {@code copySwapMemory}
     * @param p2 parameter 2 forwarded to {@code copySwapMemory}
     * @param p3 parameter 3 forwarded to {@code copySwapMemory}
     * @param p4 parameter 4 forwarded to {@code copySwapMemory}
     * @param p5 parameter 5 forwarded to {@code copySwapMemory}
     */
    @ForceInline
    public static void copySwapMemory(Object p0, long p1, Object p2, long p3, long p4, long p5) {
        U.copySwapMemory(p0, p1, p2, p3, p4, p5);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#copySwapMemory}.
     *
     * @param p0 parameter 0 forwarded to {@code copySwapMemory}
     * @param p1 parameter 1 forwarded to {@code copySwapMemory}
     * @param p2 parameter 2 forwarded to {@code copySwapMemory}
     * @param p3 parameter 3 forwarded to {@code copySwapMemory}
     */
    @ForceInline
    public static void copySwapMemory(long p0, long p1, long p2, long p3) {
        U.copySwapMemory(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#dataCacheLineAlignDown}.
     *
     * @param p0 parameter 0 forwarded to {@code dataCacheLineAlignDown}
     *
     * @return the value returned by {@code dataCacheLineAlignDown}
     */
    @ForceInline
    public static long dataCacheLineAlignDown(long p0) {
        return U.dataCacheLineAlignDown(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#dataCacheLineFlushSize}.
     *
     * @return the value returned by {@code dataCacheLineFlushSize}
     */
    @ForceInline
    public static int dataCacheLineFlushSize() {
        return U.dataCacheLineFlushSize();
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#ensureClassInitialized}.
     *
     * @param p0 parameter 0 forwarded to {@code ensureClassInitialized}
     */
    @ForceInline
    public static void ensureClassInitialized(Class<?> p0) {
        U.ensureClassInitialized(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#freeMemory}.
     *
     * @param p0 parameter 0 forwarded to {@code freeMemory}
     */
    @ForceInline
    public static void freeMemory(long p0) {
        U.freeMemory(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#fullFence}.
     */
    @ForceInline
    public static void fullFence() {
        U.fullFence();
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAddress}.
     *
     * @param p0 parameter 0 forwarded to {@code getAddress}
     * @param p1 parameter 1 forwarded to {@code getAddress}
     *
     * @return the value returned by {@code getAddress}
     */
    @ForceInline
    public static long getAddress(Object p0, long p1) {
        return U.getAddress(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAddress}.
     *
     * @param p0 parameter 0 forwarded to {@code getAddress}
     *
     * @return the value returned by {@code getAddress}
     */
    @ForceInline
    public static long getAddress(long p0) {
        return U.getAddress(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddByte}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddByte}
     * @param p1 parameter 1 forwarded to {@code getAndAddByte}
     * @param p2 parameter 2 forwarded to {@code getAndAddByte}
     *
     * @return the value returned by {@code getAndAddByte}
     */
    @ForceInline
    public static byte getAndAddByte(Object p0, long p1, byte p2) {
        return U.getAndAddByte(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddByteAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddByteAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndAddByteAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndAddByteAcquire}
     *
     * @return the value returned by {@code getAndAddByteAcquire}
     */
    @ForceInline
    public static byte getAndAddByteAcquire(Object p0, long p1, byte p2) {
        return U.getAndAddByteAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddByteRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddByteRelease}
     * @param p1 parameter 1 forwarded to {@code getAndAddByteRelease}
     * @param p2 parameter 2 forwarded to {@code getAndAddByteRelease}
     *
     * @return the value returned by {@code getAndAddByteRelease}
     */
    @ForceInline
    public static byte getAndAddByteRelease(Object p0, long p1, byte p2) {
        return U.getAndAddByteRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddChar}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddChar}
     * @param p1 parameter 1 forwarded to {@code getAndAddChar}
     * @param p2 parameter 2 forwarded to {@code getAndAddChar}
     *
     * @return the value returned by {@code getAndAddChar}
     */
    @ForceInline
    public static char getAndAddChar(Object p0, long p1, char p2) {
        return U.getAndAddChar(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddCharAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddCharAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndAddCharAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndAddCharAcquire}
     *
     * @return the value returned by {@code getAndAddCharAcquire}
     */
    @ForceInline
    public static char getAndAddCharAcquire(Object p0, long p1, char p2) {
        return U.getAndAddCharAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddCharRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddCharRelease}
     * @param p1 parameter 1 forwarded to {@code getAndAddCharRelease}
     * @param p2 parameter 2 forwarded to {@code getAndAddCharRelease}
     *
     * @return the value returned by {@code getAndAddCharRelease}
     */
    @ForceInline
    public static char getAndAddCharRelease(Object p0, long p1, char p2) {
        return U.getAndAddCharRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddDouble}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddDouble}
     * @param p1 parameter 1 forwarded to {@code getAndAddDouble}
     * @param p2 parameter 2 forwarded to {@code getAndAddDouble}
     *
     * @return the value returned by {@code getAndAddDouble}
     */
    @ForceInline
    public static double getAndAddDouble(Object p0, long p1, double p2) {
        return U.getAndAddDouble(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddDoubleAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddDoubleAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndAddDoubleAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndAddDoubleAcquire}
     *
     * @return the value returned by {@code getAndAddDoubleAcquire}
     */
    @ForceInline
    public static double getAndAddDoubleAcquire(Object p0, long p1, double p2) {
        return U.getAndAddDoubleAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddDoubleRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddDoubleRelease}
     * @param p1 parameter 1 forwarded to {@code getAndAddDoubleRelease}
     * @param p2 parameter 2 forwarded to {@code getAndAddDoubleRelease}
     *
     * @return the value returned by {@code getAndAddDoubleRelease}
     */
    @ForceInline
    public static double getAndAddDoubleRelease(Object p0, long p1, double p2) {
        return U.getAndAddDoubleRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddFloat}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddFloat}
     * @param p1 parameter 1 forwarded to {@code getAndAddFloat}
     * @param p2 parameter 2 forwarded to {@code getAndAddFloat}
     *
     * @return the value returned by {@code getAndAddFloat}
     */
    @ForceInline
    public static float getAndAddFloat(Object p0, long p1, float p2) {
        return U.getAndAddFloat(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddFloatAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddFloatAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndAddFloatAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndAddFloatAcquire}
     *
     * @return the value returned by {@code getAndAddFloatAcquire}
     */
    @ForceInline
    public static float getAndAddFloatAcquire(Object p0, long p1, float p2) {
        return U.getAndAddFloatAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddFloatRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddFloatRelease}
     * @param p1 parameter 1 forwarded to {@code getAndAddFloatRelease}
     * @param p2 parameter 2 forwarded to {@code getAndAddFloatRelease}
     *
     * @return the value returned by {@code getAndAddFloatRelease}
     */
    @ForceInline
    public static float getAndAddFloatRelease(Object p0, long p1, float p2) {
        return U.getAndAddFloatRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddInt}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddInt}
     * @param p1 parameter 1 forwarded to {@code getAndAddInt}
     * @param p2 parameter 2 forwarded to {@code getAndAddInt}
     *
     * @return the value returned by {@code getAndAddInt}
     */
    @ForceInline
    public static int getAndAddInt(Object p0, long p1, int p2) {
        return U.getAndAddInt(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddIntAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddIntAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndAddIntAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndAddIntAcquire}
     *
     * @return the value returned by {@code getAndAddIntAcquire}
     */
    @ForceInline
    public static int getAndAddIntAcquire(Object p0, long p1, int p2) {
        return U.getAndAddIntAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddIntRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddIntRelease}
     * @param p1 parameter 1 forwarded to {@code getAndAddIntRelease}
     * @param p2 parameter 2 forwarded to {@code getAndAddIntRelease}
     *
     * @return the value returned by {@code getAndAddIntRelease}
     */
    @ForceInline
    public static int getAndAddIntRelease(Object p0, long p1, int p2) {
        return U.getAndAddIntRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddLong}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddLong}
     * @param p1 parameter 1 forwarded to {@code getAndAddLong}
     * @param p2 parameter 2 forwarded to {@code getAndAddLong}
     *
     * @return the value returned by {@code getAndAddLong}
     */
    @ForceInline
    public static long getAndAddLong(Object p0, long p1, long p2) {
        return U.getAndAddLong(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddLongAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddLongAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndAddLongAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndAddLongAcquire}
     *
     * @return the value returned by {@code getAndAddLongAcquire}
     */
    @ForceInline
    public static long getAndAddLongAcquire(Object p0, long p1, long p2) {
        return U.getAndAddLongAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddLongRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddLongRelease}
     * @param p1 parameter 1 forwarded to {@code getAndAddLongRelease}
     * @param p2 parameter 2 forwarded to {@code getAndAddLongRelease}
     *
     * @return the value returned by {@code getAndAddLongRelease}
     */
    @ForceInline
    public static long getAndAddLongRelease(Object p0, long p1, long p2) {
        return U.getAndAddLongRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddShort}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddShort}
     * @param p1 parameter 1 forwarded to {@code getAndAddShort}
     * @param p2 parameter 2 forwarded to {@code getAndAddShort}
     *
     * @return the value returned by {@code getAndAddShort}
     */
    @ForceInline
    public static short getAndAddShort(Object p0, long p1, short p2) {
        return U.getAndAddShort(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddShortAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddShortAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndAddShortAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndAddShortAcquire}
     *
     * @return the value returned by {@code getAndAddShortAcquire}
     */
    @ForceInline
    public static short getAndAddShortAcquire(Object p0, long p1, short p2) {
        return U.getAndAddShortAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndAddShortRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndAddShortRelease}
     * @param p1 parameter 1 forwarded to {@code getAndAddShortRelease}
     * @param p2 parameter 2 forwarded to {@code getAndAddShortRelease}
     *
     * @return the value returned by {@code getAndAddShortRelease}
     */
    @ForceInline
    public static short getAndAddShortRelease(Object p0, long p1, short p2) {
        return U.getAndAddShortRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndBoolean}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndBoolean}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndBoolean}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndBoolean}
     *
     * @return the value returned by {@code getAndBitwiseAndBoolean}
     */
    @ForceInline
    public static boolean getAndBitwiseAndBoolean(Object p0, long p1, boolean p2) {
        return U.getAndBitwiseAndBoolean(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndBooleanAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndBooleanAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndBooleanAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndBooleanAcquire}
     *
     * @return the value returned by {@code getAndBitwiseAndBooleanAcquire}
     */
    @ForceInline
    public static boolean getAndBitwiseAndBooleanAcquire(Object p0, long p1, boolean p2) {
        return U.getAndBitwiseAndBooleanAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndBooleanRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndBooleanRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndBooleanRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndBooleanRelease}
     *
     * @return the value returned by {@code getAndBitwiseAndBooleanRelease}
     */
    @ForceInline
    public static boolean getAndBitwiseAndBooleanRelease(Object p0, long p1, boolean p2) {
        return U.getAndBitwiseAndBooleanRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndByte}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndByte}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndByte}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndByte}
     *
     * @return the value returned by {@code getAndBitwiseAndByte}
     */
    @ForceInline
    public static byte getAndBitwiseAndByte(Object p0, long p1, byte p2) {
        return U.getAndBitwiseAndByte(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndByteAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndByteAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndByteAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndByteAcquire}
     *
     * @return the value returned by {@code getAndBitwiseAndByteAcquire}
     */
    @ForceInline
    public static byte getAndBitwiseAndByteAcquire(Object p0, long p1, byte p2) {
        return U.getAndBitwiseAndByteAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndByteRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndByteRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndByteRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndByteRelease}
     *
     * @return the value returned by {@code getAndBitwiseAndByteRelease}
     */
    @ForceInline
    public static byte getAndBitwiseAndByteRelease(Object p0, long p1, byte p2) {
        return U.getAndBitwiseAndByteRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndChar}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndChar}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndChar}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndChar}
     *
     * @return the value returned by {@code getAndBitwiseAndChar}
     */
    @ForceInline
    public static char getAndBitwiseAndChar(Object p0, long p1, char p2) {
        return U.getAndBitwiseAndChar(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndCharAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndCharAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndCharAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndCharAcquire}
     *
     * @return the value returned by {@code getAndBitwiseAndCharAcquire}
     */
    @ForceInline
    public static char getAndBitwiseAndCharAcquire(Object p0, long p1, char p2) {
        return U.getAndBitwiseAndCharAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndCharRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndCharRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndCharRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndCharRelease}
     *
     * @return the value returned by {@code getAndBitwiseAndCharRelease}
     */
    @ForceInline
    public static char getAndBitwiseAndCharRelease(Object p0, long p1, char p2) {
        return U.getAndBitwiseAndCharRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndInt}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndInt}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndInt}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndInt}
     *
     * @return the value returned by {@code getAndBitwiseAndInt}
     */
    @ForceInline
    public static int getAndBitwiseAndInt(Object p0, long p1, int p2) {
        return U.getAndBitwiseAndInt(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndIntAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndIntAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndIntAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndIntAcquire}
     *
     * @return the value returned by {@code getAndBitwiseAndIntAcquire}
     */
    @ForceInline
    public static int getAndBitwiseAndIntAcquire(Object p0, long p1, int p2) {
        return U.getAndBitwiseAndIntAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndIntRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndIntRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndIntRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndIntRelease}
     *
     * @return the value returned by {@code getAndBitwiseAndIntRelease}
     */
    @ForceInline
    public static int getAndBitwiseAndIntRelease(Object p0, long p1, int p2) {
        return U.getAndBitwiseAndIntRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndLong}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndLong}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndLong}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndLong}
     *
     * @return the value returned by {@code getAndBitwiseAndLong}
     */
    @ForceInline
    public static long getAndBitwiseAndLong(Object p0, long p1, long p2) {
        return U.getAndBitwiseAndLong(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndLongAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndLongAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndLongAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndLongAcquire}
     *
     * @return the value returned by {@code getAndBitwiseAndLongAcquire}
     */
    @ForceInline
    public static long getAndBitwiseAndLongAcquire(Object p0, long p1, long p2) {
        return U.getAndBitwiseAndLongAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndLongRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndLongRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndLongRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndLongRelease}
     *
     * @return the value returned by {@code getAndBitwiseAndLongRelease}
     */
    @ForceInline
    public static long getAndBitwiseAndLongRelease(Object p0, long p1, long p2) {
        return U.getAndBitwiseAndLongRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndShort}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndShort}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndShort}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndShort}
     *
     * @return the value returned by {@code getAndBitwiseAndShort}
     */
    @ForceInline
    public static short getAndBitwiseAndShort(Object p0, long p1, short p2) {
        return U.getAndBitwiseAndShort(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndShortAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndShortAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndShortAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndShortAcquire}
     *
     * @return the value returned by {@code getAndBitwiseAndShortAcquire}
     */
    @ForceInline
    public static short getAndBitwiseAndShortAcquire(Object p0, long p1, short p2) {
        return U.getAndBitwiseAndShortAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseAndShortRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseAndShortRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseAndShortRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseAndShortRelease}
     *
     * @return the value returned by {@code getAndBitwiseAndShortRelease}
     */
    @ForceInline
    public static short getAndBitwiseAndShortRelease(Object p0, long p1, short p2) {
        return U.getAndBitwiseAndShortRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrBoolean}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrBoolean}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrBoolean}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrBoolean}
     *
     * @return the value returned by {@code getAndBitwiseOrBoolean}
     */
    @ForceInline
    public static boolean getAndBitwiseOrBoolean(Object p0, long p1, boolean p2) {
        return U.getAndBitwiseOrBoolean(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrBooleanAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrBooleanAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrBooleanAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrBooleanAcquire}
     *
     * @return the value returned by {@code getAndBitwiseOrBooleanAcquire}
     */
    @ForceInline
    public static boolean getAndBitwiseOrBooleanAcquire(Object p0, long p1, boolean p2) {
        return U.getAndBitwiseOrBooleanAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrBooleanRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrBooleanRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrBooleanRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrBooleanRelease}
     *
     * @return the value returned by {@code getAndBitwiseOrBooleanRelease}
     */
    @ForceInline
    public static boolean getAndBitwiseOrBooleanRelease(Object p0, long p1, boolean p2) {
        return U.getAndBitwiseOrBooleanRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrByte}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrByte}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrByte}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrByte}
     *
     * @return the value returned by {@code getAndBitwiseOrByte}
     */
    @ForceInline
    public static byte getAndBitwiseOrByte(Object p0, long p1, byte p2) {
        return U.getAndBitwiseOrByte(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrByteAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrByteAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrByteAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrByteAcquire}
     *
     * @return the value returned by {@code getAndBitwiseOrByteAcquire}
     */
    @ForceInline
    public static byte getAndBitwiseOrByteAcquire(Object p0, long p1, byte p2) {
        return U.getAndBitwiseOrByteAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrByteRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrByteRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrByteRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrByteRelease}
     *
     * @return the value returned by {@code getAndBitwiseOrByteRelease}
     */
    @ForceInline
    public static byte getAndBitwiseOrByteRelease(Object p0, long p1, byte p2) {
        return U.getAndBitwiseOrByteRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrChar}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrChar}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrChar}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrChar}
     *
     * @return the value returned by {@code getAndBitwiseOrChar}
     */
    @ForceInline
    public static char getAndBitwiseOrChar(Object p0, long p1, char p2) {
        return U.getAndBitwiseOrChar(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrCharAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrCharAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrCharAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrCharAcquire}
     *
     * @return the value returned by {@code getAndBitwiseOrCharAcquire}
     */
    @ForceInline
    public static char getAndBitwiseOrCharAcquire(Object p0, long p1, char p2) {
        return U.getAndBitwiseOrCharAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrCharRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrCharRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrCharRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrCharRelease}
     *
     * @return the value returned by {@code getAndBitwiseOrCharRelease}
     */
    @ForceInline
    public static char getAndBitwiseOrCharRelease(Object p0, long p1, char p2) {
        return U.getAndBitwiseOrCharRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrInt}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrInt}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrInt}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrInt}
     *
     * @return the value returned by {@code getAndBitwiseOrInt}
     */
    @ForceInline
    public static int getAndBitwiseOrInt(Object p0, long p1, int p2) {
        return U.getAndBitwiseOrInt(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrIntAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrIntAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrIntAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrIntAcquire}
     *
     * @return the value returned by {@code getAndBitwiseOrIntAcquire}
     */
    @ForceInline
    public static int getAndBitwiseOrIntAcquire(Object p0, long p1, int p2) {
        return U.getAndBitwiseOrIntAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrIntRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrIntRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrIntRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrIntRelease}
     *
     * @return the value returned by {@code getAndBitwiseOrIntRelease}
     */
    @ForceInline
    public static int getAndBitwiseOrIntRelease(Object p0, long p1, int p2) {
        return U.getAndBitwiseOrIntRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrLong}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrLong}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrLong}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrLong}
     *
     * @return the value returned by {@code getAndBitwiseOrLong}
     */
    @ForceInline
    public static long getAndBitwiseOrLong(Object p0, long p1, long p2) {
        return U.getAndBitwiseOrLong(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrLongAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrLongAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrLongAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrLongAcquire}
     *
     * @return the value returned by {@code getAndBitwiseOrLongAcquire}
     */
    @ForceInline
    public static long getAndBitwiseOrLongAcquire(Object p0, long p1, long p2) {
        return U.getAndBitwiseOrLongAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrLongRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrLongRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrLongRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrLongRelease}
     *
     * @return the value returned by {@code getAndBitwiseOrLongRelease}
     */
    @ForceInline
    public static long getAndBitwiseOrLongRelease(Object p0, long p1, long p2) {
        return U.getAndBitwiseOrLongRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrShort}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrShort}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrShort}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrShort}
     *
     * @return the value returned by {@code getAndBitwiseOrShort}
     */
    @ForceInline
    public static short getAndBitwiseOrShort(Object p0, long p1, short p2) {
        return U.getAndBitwiseOrShort(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrShortAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrShortAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrShortAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrShortAcquire}
     *
     * @return the value returned by {@code getAndBitwiseOrShortAcquire}
     */
    @ForceInline
    public static short getAndBitwiseOrShortAcquire(Object p0, long p1, short p2) {
        return U.getAndBitwiseOrShortAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseOrShortRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseOrShortRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseOrShortRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseOrShortRelease}
     *
     * @return the value returned by {@code getAndBitwiseOrShortRelease}
     */
    @ForceInline
    public static short getAndBitwiseOrShortRelease(Object p0, long p1, short p2) {
        return U.getAndBitwiseOrShortRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorBoolean}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorBoolean}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorBoolean}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorBoolean}
     *
     * @return the value returned by {@code getAndBitwiseXorBoolean}
     */
    @ForceInline
    public static boolean getAndBitwiseXorBoolean(Object p0, long p1, boolean p2) {
        return U.getAndBitwiseXorBoolean(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorBooleanAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorBooleanAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorBooleanAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorBooleanAcquire}
     *
     * @return the value returned by {@code getAndBitwiseXorBooleanAcquire}
     */
    @ForceInline
    public static boolean getAndBitwiseXorBooleanAcquire(Object p0, long p1, boolean p2) {
        return U.getAndBitwiseXorBooleanAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorBooleanRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorBooleanRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorBooleanRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorBooleanRelease}
     *
     * @return the value returned by {@code getAndBitwiseXorBooleanRelease}
     */
    @ForceInline
    public static boolean getAndBitwiseXorBooleanRelease(Object p0, long p1, boolean p2) {
        return U.getAndBitwiseXorBooleanRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorByte}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorByte}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorByte}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorByte}
     *
     * @return the value returned by {@code getAndBitwiseXorByte}
     */
    @ForceInline
    public static byte getAndBitwiseXorByte(Object p0, long p1, byte p2) {
        return U.getAndBitwiseXorByte(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorByteAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorByteAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorByteAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorByteAcquire}
     *
     * @return the value returned by {@code getAndBitwiseXorByteAcquire}
     */
    @ForceInline
    public static byte getAndBitwiseXorByteAcquire(Object p0, long p1, byte p2) {
        return U.getAndBitwiseXorByteAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorByteRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorByteRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorByteRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorByteRelease}
     *
     * @return the value returned by {@code getAndBitwiseXorByteRelease}
     */
    @ForceInline
    public static byte getAndBitwiseXorByteRelease(Object p0, long p1, byte p2) {
        return U.getAndBitwiseXorByteRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorChar}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorChar}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorChar}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorChar}
     *
     * @return the value returned by {@code getAndBitwiseXorChar}
     */
    @ForceInline
    public static char getAndBitwiseXorChar(Object p0, long p1, char p2) {
        return U.getAndBitwiseXorChar(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorCharAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorCharAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorCharAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorCharAcquire}
     *
     * @return the value returned by {@code getAndBitwiseXorCharAcquire}
     */
    @ForceInline
    public static char getAndBitwiseXorCharAcquire(Object p0, long p1, char p2) {
        return U.getAndBitwiseXorCharAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorCharRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorCharRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorCharRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorCharRelease}
     *
     * @return the value returned by {@code getAndBitwiseXorCharRelease}
     */
    @ForceInline
    public static char getAndBitwiseXorCharRelease(Object p0, long p1, char p2) {
        return U.getAndBitwiseXorCharRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorInt}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorInt}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorInt}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorInt}
     *
     * @return the value returned by {@code getAndBitwiseXorInt}
     */
    @ForceInline
    public static int getAndBitwiseXorInt(Object p0, long p1, int p2) {
        return U.getAndBitwiseXorInt(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorIntAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorIntAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorIntAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorIntAcquire}
     *
     * @return the value returned by {@code getAndBitwiseXorIntAcquire}
     */
    @ForceInline
    public static int getAndBitwiseXorIntAcquire(Object p0, long p1, int p2) {
        return U.getAndBitwiseXorIntAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorIntRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorIntRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorIntRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorIntRelease}
     *
     * @return the value returned by {@code getAndBitwiseXorIntRelease}
     */
    @ForceInline
    public static int getAndBitwiseXorIntRelease(Object p0, long p1, int p2) {
        return U.getAndBitwiseXorIntRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorLong}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorLong}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorLong}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorLong}
     *
     * @return the value returned by {@code getAndBitwiseXorLong}
     */
    @ForceInline
    public static long getAndBitwiseXorLong(Object p0, long p1, long p2) {
        return U.getAndBitwiseXorLong(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorLongAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorLongAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorLongAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorLongAcquire}
     *
     * @return the value returned by {@code getAndBitwiseXorLongAcquire}
     */
    @ForceInline
    public static long getAndBitwiseXorLongAcquire(Object p0, long p1, long p2) {
        return U.getAndBitwiseXorLongAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorLongRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorLongRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorLongRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorLongRelease}
     *
     * @return the value returned by {@code getAndBitwiseXorLongRelease}
     */
    @ForceInline
    public static long getAndBitwiseXorLongRelease(Object p0, long p1, long p2) {
        return U.getAndBitwiseXorLongRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorShort}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorShort}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorShort}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorShort}
     *
     * @return the value returned by {@code getAndBitwiseXorShort}
     */
    @ForceInline
    public static short getAndBitwiseXorShort(Object p0, long p1, short p2) {
        return U.getAndBitwiseXorShort(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorShortAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorShortAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorShortAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorShortAcquire}
     *
     * @return the value returned by {@code getAndBitwiseXorShortAcquire}
     */
    @ForceInline
    public static short getAndBitwiseXorShortAcquire(Object p0, long p1, short p2) {
        return U.getAndBitwiseXorShortAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndBitwiseXorShortRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndBitwiseXorShortRelease}
     * @param p1 parameter 1 forwarded to {@code getAndBitwiseXorShortRelease}
     * @param p2 parameter 2 forwarded to {@code getAndBitwiseXorShortRelease}
     *
     * @return the value returned by {@code getAndBitwiseXorShortRelease}
     */
    @ForceInline
    public static short getAndBitwiseXorShortRelease(Object p0, long p1, short p2) {
        return U.getAndBitwiseXorShortRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetBoolean}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetBoolean}
     * @param p1 parameter 1 forwarded to {@code getAndSetBoolean}
     * @param p2 parameter 2 forwarded to {@code getAndSetBoolean}
     *
     * @return the value returned by {@code getAndSetBoolean}
     */
    @ForceInline
    public static boolean getAndSetBoolean(Object p0, long p1, boolean p2) {
        return U.getAndSetBoolean(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetBooleanAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetBooleanAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndSetBooleanAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndSetBooleanAcquire}
     *
     * @return the value returned by {@code getAndSetBooleanAcquire}
     */
    @ForceInline
    public static boolean getAndSetBooleanAcquire(Object p0, long p1, boolean p2) {
        return U.getAndSetBooleanAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetBooleanRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetBooleanRelease}
     * @param p1 parameter 1 forwarded to {@code getAndSetBooleanRelease}
     * @param p2 parameter 2 forwarded to {@code getAndSetBooleanRelease}
     *
     * @return the value returned by {@code getAndSetBooleanRelease}
     */
    @ForceInline
    public static boolean getAndSetBooleanRelease(Object p0, long p1, boolean p2) {
        return U.getAndSetBooleanRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetByte}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetByte}
     * @param p1 parameter 1 forwarded to {@code getAndSetByte}
     * @param p2 parameter 2 forwarded to {@code getAndSetByte}
     *
     * @return the value returned by {@code getAndSetByte}
     */
    @ForceInline
    public static byte getAndSetByte(Object p0, long p1, byte p2) {
        return U.getAndSetByte(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetByteAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetByteAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndSetByteAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndSetByteAcquire}
     *
     * @return the value returned by {@code getAndSetByteAcquire}
     */
    @ForceInline
    public static byte getAndSetByteAcquire(Object p0, long p1, byte p2) {
        return U.getAndSetByteAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetByteRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetByteRelease}
     * @param p1 parameter 1 forwarded to {@code getAndSetByteRelease}
     * @param p2 parameter 2 forwarded to {@code getAndSetByteRelease}
     *
     * @return the value returned by {@code getAndSetByteRelease}
     */
    @ForceInline
    public static byte getAndSetByteRelease(Object p0, long p1, byte p2) {
        return U.getAndSetByteRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetChar}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetChar}
     * @param p1 parameter 1 forwarded to {@code getAndSetChar}
     * @param p2 parameter 2 forwarded to {@code getAndSetChar}
     *
     * @return the value returned by {@code getAndSetChar}
     */
    @ForceInline
    public static char getAndSetChar(Object p0, long p1, char p2) {
        return U.getAndSetChar(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetCharAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetCharAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndSetCharAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndSetCharAcquire}
     *
     * @return the value returned by {@code getAndSetCharAcquire}
     */
    @ForceInline
    public static char getAndSetCharAcquire(Object p0, long p1, char p2) {
        return U.getAndSetCharAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetCharRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetCharRelease}
     * @param p1 parameter 1 forwarded to {@code getAndSetCharRelease}
     * @param p2 parameter 2 forwarded to {@code getAndSetCharRelease}
     *
     * @return the value returned by {@code getAndSetCharRelease}
     */
    @ForceInline
    public static char getAndSetCharRelease(Object p0, long p1, char p2) {
        return U.getAndSetCharRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetDouble}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetDouble}
     * @param p1 parameter 1 forwarded to {@code getAndSetDouble}
     * @param p2 parameter 2 forwarded to {@code getAndSetDouble}
     *
     * @return the value returned by {@code getAndSetDouble}
     */
    @ForceInline
    public static double getAndSetDouble(Object p0, long p1, double p2) {
        return U.getAndSetDouble(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetDoubleAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetDoubleAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndSetDoubleAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndSetDoubleAcquire}
     *
     * @return the value returned by {@code getAndSetDoubleAcquire}
     */
    @ForceInline
    public static double getAndSetDoubleAcquire(Object p0, long p1, double p2) {
        return U.getAndSetDoubleAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetDoubleRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetDoubleRelease}
     * @param p1 parameter 1 forwarded to {@code getAndSetDoubleRelease}
     * @param p2 parameter 2 forwarded to {@code getAndSetDoubleRelease}
     *
     * @return the value returned by {@code getAndSetDoubleRelease}
     */
    @ForceInline
    public static double getAndSetDoubleRelease(Object p0, long p1, double p2) {
        return U.getAndSetDoubleRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetFloat}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetFloat}
     * @param p1 parameter 1 forwarded to {@code getAndSetFloat}
     * @param p2 parameter 2 forwarded to {@code getAndSetFloat}
     *
     * @return the value returned by {@code getAndSetFloat}
     */
    @ForceInline
    public static float getAndSetFloat(Object p0, long p1, float p2) {
        return U.getAndSetFloat(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetFloatAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetFloatAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndSetFloatAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndSetFloatAcquire}
     *
     * @return the value returned by {@code getAndSetFloatAcquire}
     */
    @ForceInline
    public static float getAndSetFloatAcquire(Object p0, long p1, float p2) {
        return U.getAndSetFloatAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetFloatRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetFloatRelease}
     * @param p1 parameter 1 forwarded to {@code getAndSetFloatRelease}
     * @param p2 parameter 2 forwarded to {@code getAndSetFloatRelease}
     *
     * @return the value returned by {@code getAndSetFloatRelease}
     */
    @ForceInline
    public static float getAndSetFloatRelease(Object p0, long p1, float p2) {
        return U.getAndSetFloatRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetInt}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetInt}
     * @param p1 parameter 1 forwarded to {@code getAndSetInt}
     * @param p2 parameter 2 forwarded to {@code getAndSetInt}
     *
     * @return the value returned by {@code getAndSetInt}
     */
    @ForceInline
    public static int getAndSetInt(Object p0, long p1, int p2) {
        return U.getAndSetInt(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetIntAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetIntAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndSetIntAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndSetIntAcquire}
     *
     * @return the value returned by {@code getAndSetIntAcquire}
     */
    @ForceInline
    public static int getAndSetIntAcquire(Object p0, long p1, int p2) {
        return U.getAndSetIntAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetIntRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetIntRelease}
     * @param p1 parameter 1 forwarded to {@code getAndSetIntRelease}
     * @param p2 parameter 2 forwarded to {@code getAndSetIntRelease}
     *
     * @return the value returned by {@code getAndSetIntRelease}
     */
    @ForceInline
    public static int getAndSetIntRelease(Object p0, long p1, int p2) {
        return U.getAndSetIntRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetLong}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetLong}
     * @param p1 parameter 1 forwarded to {@code getAndSetLong}
     * @param p2 parameter 2 forwarded to {@code getAndSetLong}
     *
     * @return the value returned by {@code getAndSetLong}
     */
    @ForceInline
    public static long getAndSetLong(Object p0, long p1, long p2) {
        return U.getAndSetLong(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetLongAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetLongAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndSetLongAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndSetLongAcquire}
     *
     * @return the value returned by {@code getAndSetLongAcquire}
     */
    @ForceInline
    public static long getAndSetLongAcquire(Object p0, long p1, long p2) {
        return U.getAndSetLongAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetLongRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetLongRelease}
     * @param p1 parameter 1 forwarded to {@code getAndSetLongRelease}
     * @param p2 parameter 2 forwarded to {@code getAndSetLongRelease}
     *
     * @return the value returned by {@code getAndSetLongRelease}
     */
    @ForceInline
    public static long getAndSetLongRelease(Object p0, long p1, long p2) {
        return U.getAndSetLongRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetReference}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetReference}
     * @param p1 parameter 1 forwarded to {@code getAndSetReference}
     * @param p2 parameter 2 forwarded to {@code getAndSetReference}
     *
     * @return the value returned by {@code getAndSetReference}
     */
    @ForceInline
    public static Object getAndSetReference(Object p0, long p1, Object p2) {
        return U.getAndSetReference(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetReferenceAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetReferenceAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndSetReferenceAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndSetReferenceAcquire}
     *
     * @return the value returned by {@code getAndSetReferenceAcquire}
     */
    @ForceInline
    public static Object getAndSetReferenceAcquire(Object p0, long p1, Object p2) {
        return U.getAndSetReferenceAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetReferenceRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetReferenceRelease}
     * @param p1 parameter 1 forwarded to {@code getAndSetReferenceRelease}
     * @param p2 parameter 2 forwarded to {@code getAndSetReferenceRelease}
     *
     * @return the value returned by {@code getAndSetReferenceRelease}
     */
    @ForceInline
    public static Object getAndSetReferenceRelease(Object p0, long p1, Object p2) {
        return U.getAndSetReferenceRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetShort}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetShort}
     * @param p1 parameter 1 forwarded to {@code getAndSetShort}
     * @param p2 parameter 2 forwarded to {@code getAndSetShort}
     *
     * @return the value returned by {@code getAndSetShort}
     */
    @ForceInline
    public static short getAndSetShort(Object p0, long p1, short p2) {
        return U.getAndSetShort(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetShortAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetShortAcquire}
     * @param p1 parameter 1 forwarded to {@code getAndSetShortAcquire}
     * @param p2 parameter 2 forwarded to {@code getAndSetShortAcquire}
     *
     * @return the value returned by {@code getAndSetShortAcquire}
     */
    @ForceInline
    public static short getAndSetShortAcquire(Object p0, long p1, short p2) {
        return U.getAndSetShortAcquire(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getAndSetShortRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code getAndSetShortRelease}
     * @param p1 parameter 1 forwarded to {@code getAndSetShortRelease}
     * @param p2 parameter 2 forwarded to {@code getAndSetShortRelease}
     *
     * @return the value returned by {@code getAndSetShortRelease}
     */
    @ForceInline
    public static short getAndSetShortRelease(Object p0, long p1, short p2) {
        return U.getAndSetShortRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getBoolean}.
     *
     * @param p0 parameter 0 forwarded to {@code getBoolean}
     * @param p1 parameter 1 forwarded to {@code getBoolean}
     *
     * @return the value returned by {@code getBoolean}
     */
    @ForceInline
    public static boolean getBoolean(Object p0, long p1) {
        return U.getBoolean(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getBooleanAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getBooleanAcquire}
     * @param p1 parameter 1 forwarded to {@code getBooleanAcquire}
     *
     * @return the value returned by {@code getBooleanAcquire}
     */
    @ForceInline
    public static boolean getBooleanAcquire(Object p0, long p1) {
        return U.getBooleanAcquire(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getBooleanOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code getBooleanOpaque}
     * @param p1 parameter 1 forwarded to {@code getBooleanOpaque}
     *
     * @return the value returned by {@code getBooleanOpaque}
     */
    @ForceInline
    public static boolean getBooleanOpaque(Object p0, long p1) {
        return U.getBooleanOpaque(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getBooleanVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code getBooleanVolatile}
     * @param p1 parameter 1 forwarded to {@code getBooleanVolatile}
     *
     * @return the value returned by {@code getBooleanVolatile}
     */
    @ForceInline
    public static boolean getBooleanVolatile(Object p0, long p1) {
        return U.getBooleanVolatile(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getByte}.
     *
     * @param p0 parameter 0 forwarded to {@code getByte}
     * @param p1 parameter 1 forwarded to {@code getByte}
     *
     * @return the value returned by {@code getByte}
     */
    @ForceInline
    public static byte getByte(Object p0, long p1) {
        return U.getByte(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getByte}.
     *
     * @param p0 parameter 0 forwarded to {@code getByte}
     *
     * @return the value returned by {@code getByte}
     */
    @ForceInline
    public static byte getByte(long p0) {
        return U.getByte(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getByteAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getByteAcquire}
     * @param p1 parameter 1 forwarded to {@code getByteAcquire}
     *
     * @return the value returned by {@code getByteAcquire}
     */
    @ForceInline
    public static byte getByteAcquire(Object p0, long p1) {
        return U.getByteAcquire(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getByteOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code getByteOpaque}
     * @param p1 parameter 1 forwarded to {@code getByteOpaque}
     *
     * @return the value returned by {@code getByteOpaque}
     */
    @ForceInline
    public static byte getByteOpaque(Object p0, long p1) {
        return U.getByteOpaque(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getByteVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code getByteVolatile}
     * @param p1 parameter 1 forwarded to {@code getByteVolatile}
     *
     * @return the value returned by {@code getByteVolatile}
     */
    @ForceInline
    public static byte getByteVolatile(Object p0, long p1) {
        return U.getByteVolatile(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getChar}.
     *
     * @param p0 parameter 0 forwarded to {@code getChar}
     * @param p1 parameter 1 forwarded to {@code getChar}
     *
     * @return the value returned by {@code getChar}
     */
    @ForceInline
    public static char getChar(Object p0, long p1) {
        return U.getChar(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getChar}.
     *
     * @param p0 parameter 0 forwarded to {@code getChar}
     *
     * @return the value returned by {@code getChar}
     */
    @ForceInline
    public static char getChar(long p0) {
        return U.getChar(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getCharAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getCharAcquire}
     * @param p1 parameter 1 forwarded to {@code getCharAcquire}
     *
     * @return the value returned by {@code getCharAcquire}
     */
    @ForceInline
    public static char getCharAcquire(Object p0, long p1) {
        return U.getCharAcquire(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getCharOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code getCharOpaque}
     * @param p1 parameter 1 forwarded to {@code getCharOpaque}
     *
     * @return the value returned by {@code getCharOpaque}
     */
    @ForceInline
    public static char getCharOpaque(Object p0, long p1) {
        return U.getCharOpaque(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getCharUnaligned}.
     *
     * @param p0 parameter 0 forwarded to {@code getCharUnaligned}
     * @param p1 parameter 1 forwarded to {@code getCharUnaligned}
     *
     * @return the value returned by {@code getCharUnaligned}
     */
    @ForceInline
    public static char getCharUnaligned(Object p0, long p1) {
        return U.getCharUnaligned(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getCharUnaligned}.
     *
     * @param p0 parameter 0 forwarded to {@code getCharUnaligned}
     * @param p1 parameter 1 forwarded to {@code getCharUnaligned}
     * @param p2 parameter 2 forwarded to {@code getCharUnaligned}
     *
     * @return the value returned by {@code getCharUnaligned}
     */
    @ForceInline
    public static char getCharUnaligned(Object p0, long p1, boolean p2) {
        return U.getCharUnaligned(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getCharVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code getCharVolatile}
     * @param p1 parameter 1 forwarded to {@code getCharVolatile}
     *
     * @return the value returned by {@code getCharVolatile}
     */
    @ForceInline
    public static char getCharVolatile(Object p0, long p1) {
        return U.getCharVolatile(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getDouble}.
     *
     * @param p0 parameter 0 forwarded to {@code getDouble}
     * @param p1 parameter 1 forwarded to {@code getDouble}
     *
     * @return the value returned by {@code getDouble}
     */
    @ForceInline
    public static double getDouble(Object p0, long p1) {
        return U.getDouble(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getDouble}.
     *
     * @param p0 parameter 0 forwarded to {@code getDouble}
     *
     * @return the value returned by {@code getDouble}
     */
    @ForceInline
    public static double getDouble(long p0) {
        return U.getDouble(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getDoubleAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getDoubleAcquire}
     * @param p1 parameter 1 forwarded to {@code getDoubleAcquire}
     *
     * @return the value returned by {@code getDoubleAcquire}
     */
    @ForceInline
    public static double getDoubleAcquire(Object p0, long p1) {
        return U.getDoubleAcquire(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getDoubleOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code getDoubleOpaque}
     * @param p1 parameter 1 forwarded to {@code getDoubleOpaque}
     *
     * @return the value returned by {@code getDoubleOpaque}
     */
    @ForceInline
    public static double getDoubleOpaque(Object p0, long p1) {
        return U.getDoubleOpaque(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getDoubleVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code getDoubleVolatile}
     * @param p1 parameter 1 forwarded to {@code getDoubleVolatile}
     *
     * @return the value returned by {@code getDoubleVolatile}
     */
    @ForceInline
    public static double getDoubleVolatile(Object p0, long p1) {
        return U.getDoubleVolatile(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getFloat}.
     *
     * @param p0 parameter 0 forwarded to {@code getFloat}
     * @param p1 parameter 1 forwarded to {@code getFloat}
     *
     * @return the value returned by {@code getFloat}
     */
    @ForceInline
    public static float getFloat(Object p0, long p1) {
        return U.getFloat(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getFloat}.
     *
     * @param p0 parameter 0 forwarded to {@code getFloat}
     *
     * @return the value returned by {@code getFloat}
     */
    @ForceInline
    public static float getFloat(long p0) {
        return U.getFloat(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getFloatAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getFloatAcquire}
     * @param p1 parameter 1 forwarded to {@code getFloatAcquire}
     *
     * @return the value returned by {@code getFloatAcquire}
     */
    @ForceInline
    public static float getFloatAcquire(Object p0, long p1) {
        return U.getFloatAcquire(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getFloatOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code getFloatOpaque}
     * @param p1 parameter 1 forwarded to {@code getFloatOpaque}
     *
     * @return the value returned by {@code getFloatOpaque}
     */
    @ForceInline
    public static float getFloatOpaque(Object p0, long p1) {
        return U.getFloatOpaque(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getFloatVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code getFloatVolatile}
     * @param p1 parameter 1 forwarded to {@code getFloatVolatile}
     *
     * @return the value returned by {@code getFloatVolatile}
     */
    @ForceInline
    public static float getFloatVolatile(Object p0, long p1) {
        return U.getFloatVolatile(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getInt}.
     *
     * @param p0 parameter 0 forwarded to {@code getInt}
     * @param p1 parameter 1 forwarded to {@code getInt}
     *
     * @return the value returned by {@code getInt}
     */
    @ForceInline
    public static int getInt(Object p0, long p1) {
        return U.getInt(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getInt}.
     *
     * @param p0 parameter 0 forwarded to {@code getInt}
     *
     * @return the value returned by {@code getInt}
     */
    @ForceInline
    public static int getInt(long p0) {
        return U.getInt(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getIntAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getIntAcquire}
     * @param p1 parameter 1 forwarded to {@code getIntAcquire}
     *
     * @return the value returned by {@code getIntAcquire}
     */
    @ForceInline
    public static int getIntAcquire(Object p0, long p1) {
        return U.getIntAcquire(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getIntOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code getIntOpaque}
     * @param p1 parameter 1 forwarded to {@code getIntOpaque}
     *
     * @return the value returned by {@code getIntOpaque}
     */
    @ForceInline
    public static int getIntOpaque(Object p0, long p1) {
        return U.getIntOpaque(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getIntUnaligned}.
     *
     * @param p0 parameter 0 forwarded to {@code getIntUnaligned}
     * @param p1 parameter 1 forwarded to {@code getIntUnaligned}
     *
     * @return the value returned by {@code getIntUnaligned}
     */
    @ForceInline
    public static int getIntUnaligned(Object p0, long p1) {
        return U.getIntUnaligned(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getIntUnaligned}.
     *
     * @param p0 parameter 0 forwarded to {@code getIntUnaligned}
     * @param p1 parameter 1 forwarded to {@code getIntUnaligned}
     * @param p2 parameter 2 forwarded to {@code getIntUnaligned}
     *
     * @return the value returned by {@code getIntUnaligned}
     */
    @ForceInline
    public static int getIntUnaligned(Object p0, long p1, boolean p2) {
        return U.getIntUnaligned(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getIntVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code getIntVolatile}
     * @param p1 parameter 1 forwarded to {@code getIntVolatile}
     *
     * @return the value returned by {@code getIntVolatile}
     */
    @ForceInline
    public static int getIntVolatile(Object p0, long p1) {
        return U.getIntVolatile(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getLoadAverage}.
     *
     * @param p0 parameter 0 forwarded to {@code getLoadAverage}
     * @param p1 parameter 1 forwarded to {@code getLoadAverage}
     *
     * @return the value returned by {@code getLoadAverage}
     */
    @ForceInline
    public static int getLoadAverage(double[] p0, int p1) {
        return U.getLoadAverage(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getLong}.
     *
     * @param p0 parameter 0 forwarded to {@code getLong}
     * @param p1 parameter 1 forwarded to {@code getLong}
     *
     * @return the value returned by {@code getLong}
     */
    @ForceInline
    public static long getLong(Object p0, long p1) {
        return U.getLong(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getLong}.
     *
     * @param p0 parameter 0 forwarded to {@code getLong}
     *
     * @return the value returned by {@code getLong}
     */
    @ForceInline
    public static long getLong(long p0) {
        return U.getLong(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getLongAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getLongAcquire}
     * @param p1 parameter 1 forwarded to {@code getLongAcquire}
     *
     * @return the value returned by {@code getLongAcquire}
     */
    @ForceInline
    public static long getLongAcquire(Object p0, long p1) {
        return U.getLongAcquire(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getLongOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code getLongOpaque}
     * @param p1 parameter 1 forwarded to {@code getLongOpaque}
     *
     * @return the value returned by {@code getLongOpaque}
     */
    @ForceInline
    public static long getLongOpaque(Object p0, long p1) {
        return U.getLongOpaque(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getLongUnaligned}.
     *
     * @param p0 parameter 0 forwarded to {@code getLongUnaligned}
     * @param p1 parameter 1 forwarded to {@code getLongUnaligned}
     *
     * @return the value returned by {@code getLongUnaligned}
     */
    @ForceInline
    public static long getLongUnaligned(Object p0, long p1) {
        return U.getLongUnaligned(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getLongUnaligned}.
     *
     * @param p0 parameter 0 forwarded to {@code getLongUnaligned}
     * @param p1 parameter 1 forwarded to {@code getLongUnaligned}
     * @param p2 parameter 2 forwarded to {@code getLongUnaligned}
     *
     * @return the value returned by {@code getLongUnaligned}
     */
    @ForceInline
    public static long getLongUnaligned(Object p0, long p1, boolean p2) {
        return U.getLongUnaligned(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getLongVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code getLongVolatile}
     * @param p1 parameter 1 forwarded to {@code getLongVolatile}
     *
     * @return the value returned by {@code getLongVolatile}
     */
    @ForceInline
    public static long getLongVolatile(Object p0, long p1) {
        return U.getLongVolatile(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getReferenceAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getReferenceAcquire}
     * @param p1 parameter 1 forwarded to {@code getReferenceAcquire}
     *
     * @return the value returned by {@code getReferenceAcquire}
     */
    @ForceInline
    public static Object getReferenceAcquire(Object p0, long p1) {
        return U.getReferenceAcquire(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getReferenceOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code getReferenceOpaque}
     * @param p1 parameter 1 forwarded to {@code getReferenceOpaque}
     *
     * @return the value returned by {@code getReferenceOpaque}
     */
    @ForceInline
    public static Object getReferenceOpaque(Object p0, long p1) {
        return U.getReferenceOpaque(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getReferenceVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code getReferenceVolatile}
     * @param p1 parameter 1 forwarded to {@code getReferenceVolatile}
     *
     * @return the value returned by {@code getReferenceVolatile}
     */
    @ForceInline
    public static Object getReferenceVolatile(Object p0, long p1) {
        return U.getReferenceVolatile(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getShort}.
     *
     * @param p0 parameter 0 forwarded to {@code getShort}
     * @param p1 parameter 1 forwarded to {@code getShort}
     *
     * @return the value returned by {@code getShort}
     */
    @ForceInline
    public static short getShort(Object p0, long p1) {
        return U.getShort(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getShort}.
     *
     * @param p0 parameter 0 forwarded to {@code getShort}
     *
     * @return the value returned by {@code getShort}
     */
    @ForceInline
    public static short getShort(long p0) {
        return U.getShort(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getShortAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code getShortAcquire}
     * @param p1 parameter 1 forwarded to {@code getShortAcquire}
     *
     * @return the value returned by {@code getShortAcquire}
     */
    @ForceInline
    public static short getShortAcquire(Object p0, long p1) {
        return U.getShortAcquire(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getShortOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code getShortOpaque}
     * @param p1 parameter 1 forwarded to {@code getShortOpaque}
     *
     * @return the value returned by {@code getShortOpaque}
     */
    @ForceInline
    public static short getShortOpaque(Object p0, long p1) {
        return U.getShortOpaque(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getShortUnaligned}.
     *
     * @param p0 parameter 0 forwarded to {@code getShortUnaligned}
     * @param p1 parameter 1 forwarded to {@code getShortUnaligned}
     *
     * @return the value returned by {@code getShortUnaligned}
     */
    @ForceInline
    public static short getShortUnaligned(Object p0, long p1) {
        return U.getShortUnaligned(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getShortUnaligned}.
     *
     * @param p0 parameter 0 forwarded to {@code getShortUnaligned}
     * @param p1 parameter 1 forwarded to {@code getShortUnaligned}
     * @param p2 parameter 2 forwarded to {@code getShortUnaligned}
     *
     * @return the value returned by {@code getShortUnaligned}
     */
    @ForceInline
    public static short getShortUnaligned(Object p0, long p1, boolean p2) {
        return U.getShortUnaligned(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getShortVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code getShortVolatile}
     * @param p1 parameter 1 forwarded to {@code getShortVolatile}
     *
     * @return the value returned by {@code getShortVolatile}
     */
    @ForceInline
    public static short getShortVolatile(Object p0, long p1) {
        return U.getShortVolatile(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#getUncompressedObject}.
     *
     * @param p0 parameter 0 forwarded to {@code getUncompressedObject}
     *
     * @return the value returned by {@code getUncompressedObject}
     */
    @ForceInline
    public static Object getUncompressedObject(long p0) {
        return U.getUncompressedObject(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#isBigEndian}.
     *
     * @return the value returned by {@code isBigEndian}
     */
    @ForceInline
    public static boolean isBigEndian() {
        return U.isBigEndian();
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#loadFence}.
     */
    @ForceInline
    public static void loadFence() {
        U.loadFence();
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#loadLoadFence}.
     */
    @ForceInline
    public static void loadLoadFence() {
        U.loadLoadFence();
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#objectFieldOffset}.
     *
     * @param p0 parameter 0 forwarded to {@code objectFieldOffset}
     * @param p1 parameter 1 forwarded to {@code objectFieldOffset}
     *
     * @return the value returned by {@code objectFieldOffset}
     */
    @ForceInline
    public static long objectFieldOffset(Class<?> p0, String p1) {
        return U.objectFieldOffset(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#objectFieldOffset}.
     *
     * @param p0 parameter 0 forwarded to {@code objectFieldOffset}
     *
     * @return the value returned by {@code objectFieldOffset}
     */
    @ForceInline
    public static long objectFieldOffset(Field p0) {
        return U.objectFieldOffset(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#pageSize}.
     *
     * @return the value returned by {@code pageSize}
     */
    @ForceInline
    public static int pageSize() {
        return U.pageSize();
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#park}.
     *
     * @param p0 parameter 0 forwarded to {@code park}
     * @param p1 parameter 1 forwarded to {@code park}
     */
    @ForceInline
    public static void park(boolean p0, long p1) {
        U.park(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putAddress}.
     *
     * @param p0 parameter 0 forwarded to {@code putAddress}
     * @param p1 parameter 1 forwarded to {@code putAddress}
     * @param p2 parameter 2 forwarded to {@code putAddress}
     */
    @ForceInline
    public static void putAddress(Object p0, long p1, long p2) {
        U.putAddress(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putAddress}.
     *
     * @param p0 parameter 0 forwarded to {@code putAddress}
     * @param p1 parameter 1 forwarded to {@code putAddress}
     */
    @ForceInline
    public static void putAddress(long p0, long p1) {
        U.putAddress(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putBoolean}.
     *
     * @param p0 parameter 0 forwarded to {@code putBoolean}
     * @param p1 parameter 1 forwarded to {@code putBoolean}
     * @param p2 parameter 2 forwarded to {@code putBoolean}
     */
    @ForceInline
    public static void putBoolean(Object p0, long p1, boolean p2) {
        U.putBoolean(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putBooleanOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code putBooleanOpaque}
     * @param p1 parameter 1 forwarded to {@code putBooleanOpaque}
     * @param p2 parameter 2 forwarded to {@code putBooleanOpaque}
     */
    @ForceInline
    public static void putBooleanOpaque(Object p0, long p1, boolean p2) {
        U.putBooleanOpaque(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putBooleanRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code putBooleanRelease}
     * @param p1 parameter 1 forwarded to {@code putBooleanRelease}
     * @param p2 parameter 2 forwarded to {@code putBooleanRelease}
     */
    @ForceInline
    public static void putBooleanRelease(Object p0, long p1, boolean p2) {
        U.putBooleanRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putBooleanVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code putBooleanVolatile}
     * @param p1 parameter 1 forwarded to {@code putBooleanVolatile}
     * @param p2 parameter 2 forwarded to {@code putBooleanVolatile}
     */
    @ForceInline
    public static void putBooleanVolatile(Object p0, long p1, boolean p2) {
        U.putBooleanVolatile(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putByte}.
     *
     * @param p0 parameter 0 forwarded to {@code putByte}
     * @param p1 parameter 1 forwarded to {@code putByte}
     * @param p2 parameter 2 forwarded to {@code putByte}
     */
    @ForceInline
    public static void putByte(Object p0, long p1, byte p2) {
        U.putByte(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putByte}.
     *
     * @param p0 parameter 0 forwarded to {@code putByte}
     * @param p1 parameter 1 forwarded to {@code putByte}
     */
    @ForceInline
    public static void putByte(long p0, byte p1) {
        U.putByte(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putByteOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code putByteOpaque}
     * @param p1 parameter 1 forwarded to {@code putByteOpaque}
     * @param p2 parameter 2 forwarded to {@code putByteOpaque}
     */
    @ForceInline
    public static void putByteOpaque(Object p0, long p1, byte p2) {
        U.putByteOpaque(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putByteRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code putByteRelease}
     * @param p1 parameter 1 forwarded to {@code putByteRelease}
     * @param p2 parameter 2 forwarded to {@code putByteRelease}
     */
    @ForceInline
    public static void putByteRelease(Object p0, long p1, byte p2) {
        U.putByteRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putByteVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code putByteVolatile}
     * @param p1 parameter 1 forwarded to {@code putByteVolatile}
     * @param p2 parameter 2 forwarded to {@code putByteVolatile}
     */
    @ForceInline
    public static void putByteVolatile(Object p0, long p1, byte p2) {
        U.putByteVolatile(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putChar}.
     *
     * @param p0 parameter 0 forwarded to {@code putChar}
     * @param p1 parameter 1 forwarded to {@code putChar}
     * @param p2 parameter 2 forwarded to {@code putChar}
     */
    @ForceInline
    public static void putChar(Object p0, long p1, char p2) {
        U.putChar(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putChar}.
     *
     * @param p0 parameter 0 forwarded to {@code putChar}
     * @param p1 parameter 1 forwarded to {@code putChar}
     */
    @ForceInline
    public static void putChar(long p0, char p1) {
        U.putChar(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putCharOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code putCharOpaque}
     * @param p1 parameter 1 forwarded to {@code putCharOpaque}
     * @param p2 parameter 2 forwarded to {@code putCharOpaque}
     */
    @ForceInline
    public static void putCharOpaque(Object p0, long p1, char p2) {
        U.putCharOpaque(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putCharRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code putCharRelease}
     * @param p1 parameter 1 forwarded to {@code putCharRelease}
     * @param p2 parameter 2 forwarded to {@code putCharRelease}
     */
    @ForceInline
    public static void putCharRelease(Object p0, long p1, char p2) {
        U.putCharRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putCharUnaligned}.
     *
     * @param p0 parameter 0 forwarded to {@code putCharUnaligned}
     * @param p1 parameter 1 forwarded to {@code putCharUnaligned}
     * @param p2 parameter 2 forwarded to {@code putCharUnaligned}
     */
    @ForceInline
    public static void putCharUnaligned(Object p0, long p1, char p2) {
        U.putCharUnaligned(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putCharUnaligned}.
     *
     * @param p0 parameter 0 forwarded to {@code putCharUnaligned}
     * @param p1 parameter 1 forwarded to {@code putCharUnaligned}
     * @param p2 parameter 2 forwarded to {@code putCharUnaligned}
     * @param p3 parameter 3 forwarded to {@code putCharUnaligned}
     */
    @ForceInline
    public static void putCharUnaligned(Object p0, long p1, char p2, boolean p3) {
        U.putCharUnaligned(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putCharVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code putCharVolatile}
     * @param p1 parameter 1 forwarded to {@code putCharVolatile}
     * @param p2 parameter 2 forwarded to {@code putCharVolatile}
     */
    @ForceInline
    public static void putCharVolatile(Object p0, long p1, char p2) {
        U.putCharVolatile(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putDouble}.
     *
     * @param p0 parameter 0 forwarded to {@code putDouble}
     * @param p1 parameter 1 forwarded to {@code putDouble}
     * @param p2 parameter 2 forwarded to {@code putDouble}
     */
    @ForceInline
    public static void putDouble(Object p0, long p1, double p2) {
        U.putDouble(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putDouble}.
     *
     * @param p0 parameter 0 forwarded to {@code putDouble}
     * @param p1 parameter 1 forwarded to {@code putDouble}
     */
    @ForceInline
    public static void putDouble(long p0, double p1) {
        U.putDouble(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putDoubleOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code putDoubleOpaque}
     * @param p1 parameter 1 forwarded to {@code putDoubleOpaque}
     * @param p2 parameter 2 forwarded to {@code putDoubleOpaque}
     */
    @ForceInline
    public static void putDoubleOpaque(Object p0, long p1, double p2) {
        U.putDoubleOpaque(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putDoubleRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code putDoubleRelease}
     * @param p1 parameter 1 forwarded to {@code putDoubleRelease}
     * @param p2 parameter 2 forwarded to {@code putDoubleRelease}
     */
    @ForceInline
    public static void putDoubleRelease(Object p0, long p1, double p2) {
        U.putDoubleRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putDoubleVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code putDoubleVolatile}
     * @param p1 parameter 1 forwarded to {@code putDoubleVolatile}
     * @param p2 parameter 2 forwarded to {@code putDoubleVolatile}
     */
    @ForceInline
    public static void putDoubleVolatile(Object p0, long p1, double p2) {
        U.putDoubleVolatile(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putFloat}.
     *
     * @param p0 parameter 0 forwarded to {@code putFloat}
     * @param p1 parameter 1 forwarded to {@code putFloat}
     * @param p2 parameter 2 forwarded to {@code putFloat}
     */
    @ForceInline
    public static void putFloat(Object p0, long p1, float p2) {
        U.putFloat(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putFloat}.
     *
     * @param p0 parameter 0 forwarded to {@code putFloat}
     * @param p1 parameter 1 forwarded to {@code putFloat}
     */
    @ForceInline
    public static void putFloat(long p0, float p1) {
        U.putFloat(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putFloatOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code putFloatOpaque}
     * @param p1 parameter 1 forwarded to {@code putFloatOpaque}
     * @param p2 parameter 2 forwarded to {@code putFloatOpaque}
     */
    @ForceInline
    public static void putFloatOpaque(Object p0, long p1, float p2) {
        U.putFloatOpaque(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putFloatRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code putFloatRelease}
     * @param p1 parameter 1 forwarded to {@code putFloatRelease}
     * @param p2 parameter 2 forwarded to {@code putFloatRelease}
     */
    @ForceInline
    public static void putFloatRelease(Object p0, long p1, float p2) {
        U.putFloatRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putFloatVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code putFloatVolatile}
     * @param p1 parameter 1 forwarded to {@code putFloatVolatile}
     * @param p2 parameter 2 forwarded to {@code putFloatVolatile}
     */
    @ForceInline
    public static void putFloatVolatile(Object p0, long p1, float p2) {
        U.putFloatVolatile(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putInt}.
     *
     * @param p0 parameter 0 forwarded to {@code putInt}
     * @param p1 parameter 1 forwarded to {@code putInt}
     * @param p2 parameter 2 forwarded to {@code putInt}
     */
    @ForceInline
    public static void putInt(Object p0, long p1, int p2) {
        U.putInt(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putInt}.
     *
     * @param p0 parameter 0 forwarded to {@code putInt}
     * @param p1 parameter 1 forwarded to {@code putInt}
     */
    @ForceInline
    public static void putInt(long p0, int p1) {
        U.putInt(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putIntOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code putIntOpaque}
     * @param p1 parameter 1 forwarded to {@code putIntOpaque}
     * @param p2 parameter 2 forwarded to {@code putIntOpaque}
     */
    @ForceInline
    public static void putIntOpaque(Object p0, long p1, int p2) {
        U.putIntOpaque(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putIntRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code putIntRelease}
     * @param p1 parameter 1 forwarded to {@code putIntRelease}
     * @param p2 parameter 2 forwarded to {@code putIntRelease}
     */
    @ForceInline
    public static void putIntRelease(Object p0, long p1, int p2) {
        U.putIntRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putIntUnaligned}.
     *
     * @param p0 parameter 0 forwarded to {@code putIntUnaligned}
     * @param p1 parameter 1 forwarded to {@code putIntUnaligned}
     * @param p2 parameter 2 forwarded to {@code putIntUnaligned}
     */
    @ForceInline
    public static void putIntUnaligned(Object p0, long p1, int p2) {
        U.putIntUnaligned(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putIntUnaligned}.
     *
     * @param p0 parameter 0 forwarded to {@code putIntUnaligned}
     * @param p1 parameter 1 forwarded to {@code putIntUnaligned}
     * @param p2 parameter 2 forwarded to {@code putIntUnaligned}
     * @param p3 parameter 3 forwarded to {@code putIntUnaligned}
     */
    @ForceInline
    public static void putIntUnaligned(Object p0, long p1, int p2, boolean p3) {
        U.putIntUnaligned(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putIntVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code putIntVolatile}
     * @param p1 parameter 1 forwarded to {@code putIntVolatile}
     * @param p2 parameter 2 forwarded to {@code putIntVolatile}
     */
    @ForceInline
    public static void putIntVolatile(Object p0, long p1, int p2) {
        U.putIntVolatile(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putLong}.
     *
     * @param p0 parameter 0 forwarded to {@code putLong}
     * @param p1 parameter 1 forwarded to {@code putLong}
     * @param p2 parameter 2 forwarded to {@code putLong}
     */
    @ForceInline
    public static void putLong(Object p0, long p1, long p2) {
        U.putLong(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putLong}.
     *
     * @param p0 parameter 0 forwarded to {@code putLong}
     * @param p1 parameter 1 forwarded to {@code putLong}
     */
    @ForceInline
    public static void putLong(long p0, long p1) {
        U.putLong(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putLongOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code putLongOpaque}
     * @param p1 parameter 1 forwarded to {@code putLongOpaque}
     * @param p2 parameter 2 forwarded to {@code putLongOpaque}
     */
    @ForceInline
    public static void putLongOpaque(Object p0, long p1, long p2) {
        U.putLongOpaque(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putLongRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code putLongRelease}
     * @param p1 parameter 1 forwarded to {@code putLongRelease}
     * @param p2 parameter 2 forwarded to {@code putLongRelease}
     */
    @ForceInline
    public static void putLongRelease(Object p0, long p1, long p2) {
        U.putLongRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putLongUnaligned}.
     *
     * @param p0 parameter 0 forwarded to {@code putLongUnaligned}
     * @param p1 parameter 1 forwarded to {@code putLongUnaligned}
     * @param p2 parameter 2 forwarded to {@code putLongUnaligned}
     */
    @ForceInline
    public static void putLongUnaligned(Object p0, long p1, long p2) {
        U.putLongUnaligned(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putLongUnaligned}.
     *
     * @param p0 parameter 0 forwarded to {@code putLongUnaligned}
     * @param p1 parameter 1 forwarded to {@code putLongUnaligned}
     * @param p2 parameter 2 forwarded to {@code putLongUnaligned}
     * @param p3 parameter 3 forwarded to {@code putLongUnaligned}
     */
    @ForceInline
    public static void putLongUnaligned(Object p0, long p1, long p2, boolean p3) {
        U.putLongUnaligned(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putLongVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code putLongVolatile}
     * @param p1 parameter 1 forwarded to {@code putLongVolatile}
     * @param p2 parameter 2 forwarded to {@code putLongVolatile}
     */
    @ForceInline
    public static void putLongVolatile(Object p0, long p1, long p2) {
        U.putLongVolatile(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putReferenceOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code putReferenceOpaque}
     * @param p1 parameter 1 forwarded to {@code putReferenceOpaque}
     * @param p2 parameter 2 forwarded to {@code putReferenceOpaque}
     */
    @ForceInline
    public static void putReferenceOpaque(Object p0, long p1, Object p2) {
        U.putReferenceOpaque(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putReferenceRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code putReferenceRelease}
     * @param p1 parameter 1 forwarded to {@code putReferenceRelease}
     * @param p2 parameter 2 forwarded to {@code putReferenceRelease}
     */
    @ForceInline
    public static void putReferenceRelease(Object p0, long p1, Object p2) {
        U.putReferenceRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putReferenceVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code putReferenceVolatile}
     * @param p1 parameter 1 forwarded to {@code putReferenceVolatile}
     * @param p2 parameter 2 forwarded to {@code putReferenceVolatile}
     */
    @ForceInline
    public static void putReferenceVolatile(Object p0, long p1, Object p2) {
        U.putReferenceVolatile(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putShort}.
     *
     * @param p0 parameter 0 forwarded to {@code putShort}
     * @param p1 parameter 1 forwarded to {@code putShort}
     * @param p2 parameter 2 forwarded to {@code putShort}
     */
    @ForceInline
    public static void putShort(Object p0, long p1, short p2) {
        U.putShort(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putShort}.
     *
     * @param p0 parameter 0 forwarded to {@code putShort}
     * @param p1 parameter 1 forwarded to {@code putShort}
     */
    @ForceInline
    public static void putShort(long p0, short p1) {
        U.putShort(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putShortOpaque}.
     *
     * @param p0 parameter 0 forwarded to {@code putShortOpaque}
     * @param p1 parameter 1 forwarded to {@code putShortOpaque}
     * @param p2 parameter 2 forwarded to {@code putShortOpaque}
     */
    @ForceInline
    public static void putShortOpaque(Object p0, long p1, short p2) {
        U.putShortOpaque(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putShortRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code putShortRelease}
     * @param p1 parameter 1 forwarded to {@code putShortRelease}
     * @param p2 parameter 2 forwarded to {@code putShortRelease}
     */
    @ForceInline
    public static void putShortRelease(Object p0, long p1, short p2) {
        U.putShortRelease(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putShortUnaligned}.
     *
     * @param p0 parameter 0 forwarded to {@code putShortUnaligned}
     * @param p1 parameter 1 forwarded to {@code putShortUnaligned}
     * @param p2 parameter 2 forwarded to {@code putShortUnaligned}
     */
    @ForceInline
    public static void putShortUnaligned(Object p0, long p1, short p2) {
        U.putShortUnaligned(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putShortUnaligned}.
     *
     * @param p0 parameter 0 forwarded to {@code putShortUnaligned}
     * @param p1 parameter 1 forwarded to {@code putShortUnaligned}
     * @param p2 parameter 2 forwarded to {@code putShortUnaligned}
     * @param p3 parameter 3 forwarded to {@code putShortUnaligned}
     */
    @ForceInline
    public static void putShortUnaligned(Object p0, long p1, short p2, boolean p3) {
        U.putShortUnaligned(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#putShortVolatile}.
     *
     * @param p0 parameter 0 forwarded to {@code putShortVolatile}
     * @param p1 parameter 1 forwarded to {@code putShortVolatile}
     * @param p2 parameter 2 forwarded to {@code putShortVolatile}
     */
    @ForceInline
    public static void putShortVolatile(Object p0, long p1, short p2) {
        U.putShortVolatile(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#reallocateMemory}.
     *
     * @param p0 parameter 0 forwarded to {@code reallocateMemory}
     * @param p1 parameter 1 forwarded to {@code reallocateMemory}
     *
     * @return the value returned by {@code reallocateMemory}
     */
    @ForceInline
    public static long reallocateMemory(long p0, long p1) {
        return U.reallocateMemory(p0, p1);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#setMemory}.
     *
     * @param p0 parameter 0 forwarded to {@code setMemory}
     * @param p1 parameter 1 forwarded to {@code setMemory}
     * @param p2 parameter 2 forwarded to {@code setMemory}
     * @param p3 parameter 3 forwarded to {@code setMemory}
     */
    @ForceInline
    public static void setMemory(Object p0, long p1, long p2, byte p3) {
        U.setMemory(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#setMemory}.
     *
     * @param p0 parameter 0 forwarded to {@code setMemory}
     * @param p1 parameter 1 forwarded to {@code setMemory}
     * @param p2 parameter 2 forwarded to {@code setMemory}
     */
    @ForceInline
    public static void setMemory(long p0, long p1, byte p2) {
        U.setMemory(p0, p1, p2);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#shouldBeInitialized}.
     *
     * @param p0 parameter 0 forwarded to {@code shouldBeInitialized}
     *
     * @return the value returned by {@code shouldBeInitialized}
     */
    @ForceInline
    public static boolean shouldBeInitialized(Class<?> p0) {
        return U.shouldBeInitialized(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#staticFieldBase}.
     *
     * @param p0 parameter 0 forwarded to {@code staticFieldBase}
     *
     * @return the value returned by {@code staticFieldBase}
     */
    @ForceInline
    public static Object staticFieldBase(Field p0) {
        return U.staticFieldBase(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#staticFieldOffset}.
     *
     * @param p0 parameter 0 forwarded to {@code staticFieldOffset}
     *
     * @return the value returned by {@code staticFieldOffset}
     */
    @ForceInline
    public static long staticFieldOffset(Field p0) {
        return U.staticFieldOffset(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#storeFence}.
     */
    @ForceInline
    public static void storeFence() {
        U.storeFence();
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#storeStoreFence}.
     */
    @ForceInline
    public static void storeStoreFence() {
        U.storeStoreFence();
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#unalignedAccess}.
     *
     * @return the value returned by {@code unalignedAccess}
     */
    @ForceInline
    public static boolean unalignedAccess() {
        return U.unalignedAccess();
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#unpark}.
     *
     * @param p0 parameter 0 forwarded to {@code unpark}
     */
    @ForceInline
    public static void unpark(Object p0) {
        U.unpark(p0);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetBoolean}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetBoolean}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetBoolean}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetBoolean}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetBoolean}
     *
     * @return the value returned by {@code weakCompareAndSetBoolean}
     */
    @ForceInline
    public static boolean weakCompareAndSetBoolean(Object p0, long p1, boolean p2, boolean p3) {
        return U.weakCompareAndSetBoolean(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetBooleanAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetBooleanAcquire}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetBooleanAcquire}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetBooleanAcquire}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetBooleanAcquire}
     *
     * @return the value returned by {@code weakCompareAndSetBooleanAcquire}
     */
    @ForceInline
    public static boolean weakCompareAndSetBooleanAcquire(Object p0, long p1, boolean p2, boolean p3) {
        return U.weakCompareAndSetBooleanAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetBooleanPlain}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetBooleanPlain}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetBooleanPlain}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetBooleanPlain}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetBooleanPlain}
     *
     * @return the value returned by {@code weakCompareAndSetBooleanPlain}
     */
    @ForceInline
    public static boolean weakCompareAndSetBooleanPlain(Object p0, long p1, boolean p2, boolean p3) {
        return U.weakCompareAndSetBooleanPlain(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetBooleanRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetBooleanRelease}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetBooleanRelease}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetBooleanRelease}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetBooleanRelease}
     *
     * @return the value returned by {@code weakCompareAndSetBooleanRelease}
     */
    @ForceInline
    public static boolean weakCompareAndSetBooleanRelease(Object p0, long p1, boolean p2, boolean p3) {
        return U.weakCompareAndSetBooleanRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetByte}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetByte}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetByte}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetByte}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetByte}
     *
     * @return the value returned by {@code weakCompareAndSetByte}
     */
    @ForceInline
    public static boolean weakCompareAndSetByte(Object p0, long p1, byte p2, byte p3) {
        return U.weakCompareAndSetByte(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetByteAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetByteAcquire}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetByteAcquire}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetByteAcquire}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetByteAcquire}
     *
     * @return the value returned by {@code weakCompareAndSetByteAcquire}
     */
    @ForceInline
    public static boolean weakCompareAndSetByteAcquire(Object p0, long p1, byte p2, byte p3) {
        return U.weakCompareAndSetByteAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetBytePlain}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetBytePlain}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetBytePlain}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetBytePlain}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetBytePlain}
     *
     * @return the value returned by {@code weakCompareAndSetBytePlain}
     */
    @ForceInline
    public static boolean weakCompareAndSetBytePlain(Object p0, long p1, byte p2, byte p3) {
        return U.weakCompareAndSetBytePlain(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetByteRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetByteRelease}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetByteRelease}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetByteRelease}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetByteRelease}
     *
     * @return the value returned by {@code weakCompareAndSetByteRelease}
     */
    @ForceInline
    public static boolean weakCompareAndSetByteRelease(Object p0, long p1, byte p2, byte p3) {
        return U.weakCompareAndSetByteRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetChar}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetChar}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetChar}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetChar}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetChar}
     *
     * @return the value returned by {@code weakCompareAndSetChar}
     */
    @ForceInline
    public static boolean weakCompareAndSetChar(Object p0, long p1, char p2, char p3) {
        return U.weakCompareAndSetChar(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetCharAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetCharAcquire}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetCharAcquire}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetCharAcquire}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetCharAcquire}
     *
     * @return the value returned by {@code weakCompareAndSetCharAcquire}
     */
    @ForceInline
    public static boolean weakCompareAndSetCharAcquire(Object p0, long p1, char p2, char p3) {
        return U.weakCompareAndSetCharAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetCharPlain}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetCharPlain}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetCharPlain}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetCharPlain}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetCharPlain}
     *
     * @return the value returned by {@code weakCompareAndSetCharPlain}
     */
    @ForceInline
    public static boolean weakCompareAndSetCharPlain(Object p0, long p1, char p2, char p3) {
        return U.weakCompareAndSetCharPlain(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetCharRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetCharRelease}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetCharRelease}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetCharRelease}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetCharRelease}
     *
     * @return the value returned by {@code weakCompareAndSetCharRelease}
     */
    @ForceInline
    public static boolean weakCompareAndSetCharRelease(Object p0, long p1, char p2, char p3) {
        return U.weakCompareAndSetCharRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetDouble}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetDouble}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetDouble}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetDouble}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetDouble}
     *
     * @return the value returned by {@code weakCompareAndSetDouble}
     */
    @ForceInline
    public static boolean weakCompareAndSetDouble(Object p0, long p1, double p2, double p3) {
        return U.weakCompareAndSetDouble(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetDoubleAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetDoubleAcquire}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetDoubleAcquire}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetDoubleAcquire}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetDoubleAcquire}
     *
     * @return the value returned by {@code weakCompareAndSetDoubleAcquire}
     */
    @ForceInline
    public static boolean weakCompareAndSetDoubleAcquire(Object p0, long p1, double p2, double p3) {
        return U.weakCompareAndSetDoubleAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetDoublePlain}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetDoublePlain}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetDoublePlain}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetDoublePlain}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetDoublePlain}
     *
     * @return the value returned by {@code weakCompareAndSetDoublePlain}
     */
    @ForceInline
    public static boolean weakCompareAndSetDoublePlain(Object p0, long p1, double p2, double p3) {
        return U.weakCompareAndSetDoublePlain(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetDoubleRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetDoubleRelease}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetDoubleRelease}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetDoubleRelease}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetDoubleRelease}
     *
     * @return the value returned by {@code weakCompareAndSetDoubleRelease}
     */
    @ForceInline
    public static boolean weakCompareAndSetDoubleRelease(Object p0, long p1, double p2, double p3) {
        return U.weakCompareAndSetDoubleRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetFloat}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetFloat}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetFloat}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetFloat}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetFloat}
     *
     * @return the value returned by {@code weakCompareAndSetFloat}
     */
    @ForceInline
    public static boolean weakCompareAndSetFloat(Object p0, long p1, float p2, float p3) {
        return U.weakCompareAndSetFloat(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetFloatAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetFloatAcquire}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetFloatAcquire}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetFloatAcquire}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetFloatAcquire}
     *
     * @return the value returned by {@code weakCompareAndSetFloatAcquire}
     */
    @ForceInline
    public static boolean weakCompareAndSetFloatAcquire(Object p0, long p1, float p2, float p3) {
        return U.weakCompareAndSetFloatAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetFloatPlain}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetFloatPlain}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetFloatPlain}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetFloatPlain}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetFloatPlain}
     *
     * @return the value returned by {@code weakCompareAndSetFloatPlain}
     */
    @ForceInline
    public static boolean weakCompareAndSetFloatPlain(Object p0, long p1, float p2, float p3) {
        return U.weakCompareAndSetFloatPlain(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetFloatRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetFloatRelease}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetFloatRelease}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetFloatRelease}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetFloatRelease}
     *
     * @return the value returned by {@code weakCompareAndSetFloatRelease}
     */
    @ForceInline
    public static boolean weakCompareAndSetFloatRelease(Object p0, long p1, float p2, float p3) {
        return U.weakCompareAndSetFloatRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetInt}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetInt}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetInt}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetInt}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetInt}
     *
     * @return the value returned by {@code weakCompareAndSetInt}
     */
    @ForceInline
    public static boolean weakCompareAndSetInt(Object p0, long p1, int p2, int p3) {
        return U.weakCompareAndSetInt(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetIntAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetIntAcquire}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetIntAcquire}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetIntAcquire}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetIntAcquire}
     *
     * @return the value returned by {@code weakCompareAndSetIntAcquire}
     */
    @ForceInline
    public static boolean weakCompareAndSetIntAcquire(Object p0, long p1, int p2, int p3) {
        return U.weakCompareAndSetIntAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetIntPlain}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetIntPlain}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetIntPlain}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetIntPlain}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetIntPlain}
     *
     * @return the value returned by {@code weakCompareAndSetIntPlain}
     */
    @ForceInline
    public static boolean weakCompareAndSetIntPlain(Object p0, long p1, int p2, int p3) {
        return U.weakCompareAndSetIntPlain(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetIntRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetIntRelease}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetIntRelease}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetIntRelease}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetIntRelease}
     *
     * @return the value returned by {@code weakCompareAndSetIntRelease}
     */
    @ForceInline
    public static boolean weakCompareAndSetIntRelease(Object p0, long p1, int p2, int p3) {
        return U.weakCompareAndSetIntRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetLong}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetLong}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetLong}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetLong}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetLong}
     *
     * @return the value returned by {@code weakCompareAndSetLong}
     */
    @ForceInline
    public static boolean weakCompareAndSetLong(Object p0, long p1, long p2, long p3) {
        return U.weakCompareAndSetLong(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetLongAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetLongAcquire}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetLongAcquire}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetLongAcquire}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetLongAcquire}
     *
     * @return the value returned by {@code weakCompareAndSetLongAcquire}
     */
    @ForceInline
    public static boolean weakCompareAndSetLongAcquire(Object p0, long p1, long p2, long p3) {
        return U.weakCompareAndSetLongAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetLongPlain}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetLongPlain}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetLongPlain}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetLongPlain}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetLongPlain}
     *
     * @return the value returned by {@code weakCompareAndSetLongPlain}
     */
    @ForceInline
    public static boolean weakCompareAndSetLongPlain(Object p0, long p1, long p2, long p3) {
        return U.weakCompareAndSetLongPlain(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetLongRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetLongRelease}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetLongRelease}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetLongRelease}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetLongRelease}
     *
     * @return the value returned by {@code weakCompareAndSetLongRelease}
     */
    @ForceInline
    public static boolean weakCompareAndSetLongRelease(Object p0, long p1, long p2, long p3) {
        return U.weakCompareAndSetLongRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetReference}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetReference}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetReference}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetReference}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetReference}
     *
     * @return the value returned by {@code weakCompareAndSetReference}
     */
    @ForceInline
    public static boolean weakCompareAndSetReference(Object p0, long p1, Object p2, Object p3) {
        return U.weakCompareAndSetReference(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetReferenceAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetReferenceAcquire}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetReferenceAcquire}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetReferenceAcquire}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetReferenceAcquire}
     *
     * @return the value returned by {@code weakCompareAndSetReferenceAcquire}
     */
    @ForceInline
    public static boolean weakCompareAndSetReferenceAcquire(Object p0, long p1, Object p2, Object p3) {
        return U.weakCompareAndSetReferenceAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetReferencePlain}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetReferencePlain}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetReferencePlain}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetReferencePlain}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetReferencePlain}
     *
     * @return the value returned by {@code weakCompareAndSetReferencePlain}
     */
    @ForceInline
    public static boolean weakCompareAndSetReferencePlain(Object p0, long p1, Object p2, Object p3) {
        return U.weakCompareAndSetReferencePlain(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetReferenceRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetReferenceRelease}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetReferenceRelease}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetReferenceRelease}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetReferenceRelease}
     *
     * @return the value returned by {@code weakCompareAndSetReferenceRelease}
     */
    @ForceInline
    public static boolean weakCompareAndSetReferenceRelease(Object p0, long p1, Object p2, Object p3) {
        return U.weakCompareAndSetReferenceRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetShort}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetShort}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetShort}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetShort}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetShort}
     *
     * @return the value returned by {@code weakCompareAndSetShort}
     */
    @ForceInline
    public static boolean weakCompareAndSetShort(Object p0, long p1, short p2, short p3) {
        return U.weakCompareAndSetShort(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetShortAcquire}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetShortAcquire}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetShortAcquire}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetShortAcquire}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetShortAcquire}
     *
     * @return the value returned by {@code weakCompareAndSetShortAcquire}
     */
    @ForceInline
    public static boolean weakCompareAndSetShortAcquire(Object p0, long p1, short p2, short p3) {
        return U.weakCompareAndSetShortAcquire(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetShortPlain}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetShortPlain}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetShortPlain}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetShortPlain}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetShortPlain}
     *
     * @return the value returned by {@code weakCompareAndSetShortPlain}
     */
    @ForceInline
    public static boolean weakCompareAndSetShortPlain(Object p0, long p1, short p2, short p3) {
        return U.weakCompareAndSetShortPlain(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#weakCompareAndSetShortRelease}.
     *
     * @param p0 parameter 0 forwarded to {@code weakCompareAndSetShortRelease}
     * @param p1 parameter 1 forwarded to {@code weakCompareAndSetShortRelease}
     * @param p2 parameter 2 forwarded to {@code weakCompareAndSetShortRelease}
     * @param p3 parameter 3 forwarded to {@code weakCompareAndSetShortRelease}
     *
     * @return the value returned by {@code weakCompareAndSetShortRelease}
     */
    @ForceInline
    public static boolean weakCompareAndSetShortRelease(Object p0, long p1, short p2, short p3) {
        return U.weakCompareAndSetShortRelease(p0, p1, p2, p3);
    }

    /**
     * Delegates to {@code jdk.internal.misc.Unsafe#writebackMemory}.
     *
     * @param p0 parameter 0 forwarded to {@code writebackMemory}
     * @param p1 parameter 1 forwarded to {@code writebackMemory}
     */
    @ForceInline
    public static void writebackMemory(long p0, long p1) {
        U.writebackMemory(p0, p1);
    }
}
