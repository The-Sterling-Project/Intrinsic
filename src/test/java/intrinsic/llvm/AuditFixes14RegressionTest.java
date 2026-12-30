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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import intrinsic.annotation.Contended;
import intrinsic.annotation.Monomorphize;
import intrinsic.annotation.ScalarReplace;
import intrinsic.annotation.TypeHint;
import intrinsic.bytecode.ClassPatcher;
import intrinsic.bytecode.ContendedPass;
import intrinsic.eval.AdaptiveDispatch;
import intrinsic.eval.AdaptiveDispatch.Winner;
import intrinsic.opt.BytecodePatcher;
import intrinsic.vm.HotSpotMetaspace;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

final class AuditFixes14RegressionTest {

    @AfterEach
    void resetAdaptiveCache() {
        AdaptiveDispatch.resetCacheForTest();
    }

    @Test
    void adaptiveDispatchHonorsTinyBoundaryAbove4097() throws Throwable {
        String keyLarge = "audit-fix-1-large";
        AdaptiveDispatch.forceSettleForTest(keyLarge, Winner.SCALAR, Winner.SCALAR, Winner.VECTOR, 8192);
        assertEquals(8192, AdaptiveDispatch.learnedCutoff(keyLarge));

        MethodType mt = MethodType.methodType(int.class, int.class);
        MethodHandle scalar = MethodHandles.lookup().findStatic(
                AuditFixes14RegressionTest.class, "scalarTag", mt);
        MethodHandle vector = MethodHandles.lookup().findStatic(
                AuditFixes14RegressionTest.class, "vectorTag", mt);
        MethodHandle dispatched = AdaptiveDispatch.createAdaptiveHandle(keyLarge, mt, scalar, vector, 0, 8192);
        assertEquals(-1, (int) dispatched.invokeExact(5000));
        assertEquals(-1, (int) dispatched.invokeExact(8191));
        assertEquals(1, (int) dispatched.invokeExact(8192));

        String keySmall = "audit-fix-1-small";
        AdaptiveDispatch.forceSettleForTest(keySmall, Winner.SCALAR, Winner.SCALAR, Winner.VECTOR, 128);
        assertEquals(4097, AdaptiveDispatch.learnedCutoff(keySmall));

        String keyMax = "audit-fix-1-max";
        AdaptiveDispatch.forceSettleForTest(keyMax, Winner.SCALAR, Winner.SCALAR, Winner.VECTOR, Integer.MAX_VALUE);
        assertEquals(Integer.MAX_VALUE, AdaptiveDispatch.learnedCutoff(keyMax));
        MethodHandle maxDispatched = AdaptiveDispatch.createAdaptiveHandle(keyMax, mt, scalar, vector, 0, Integer.MAX_VALUE);
        assertEquals(-1, (int) maxDispatched.invokeExact(100_000));
    }

    private static int scalarTag(int len) {
        return -1;
    }

    private static int vectorTag(int len) {
        return 1;
    }

    @Contended
    public interface ContendedIface {
        int value();
    }

    @Contended
    public @interface ContendedAnn {
        String name() default "";
    }

    @Test
    void contendedPassSkipsInterfacesAndAnnotationTypes() throws Exception {
        for (Class<?> type : new Class<?>[]{ContendedIface.class, ContendedAnn.class}) {
            byte[] original = readClassBytes(type);
            assertTrue(ContendedPass.needsPadding(original));
            Optional<byte[]> transformed = ClassPatcher.transformClassBytes(original);
            if (!HotSpotMetaspace.isContendedUnlocked()) {
                assertTrue(transformed.isEmpty(), "Expected empty result for locked interface " + type.getName());
            } else if (transformed.isPresent()) {
                byte[] bytes = transformed.get();
                ClassModel model = ClassFile.of().parse(bytes);
                for (FieldModel field : model.fields()) {
                    assertTrue(field.flags().has(AccessFlag.PUBLIC), "Interface field must be public");
                    assertTrue(field.flags().has(AccessFlag.STATIC), "Interface field must be static");
                    assertTrue(field.flags().has(AccessFlag.FINAL), "Interface field must be final");
                    assertFalse(field.fieldName().stringValue().startsWith("$intrinsic$"));
                }
                assertDoesNotThrow(() -> new ClassLoader(type.getClassLoader()) {
                    Class<?> define(String name, byte[] b) {
                        return defineClass(name, b, 0, b.length);
                    }
                }.define(type.getName(), bytes));
            }
        }
    }

    public static final class Pair {
        public final int x;
        public final int y;

        public Pair(int x, int y) {
            this.x = x;
            this.y = y;
        }
    }

    public static final class NestOuter {
        private static int SECRET = 42;

        private static int secretHelper(int x) {
            return x + 10;
        }

        public static final class NestInner {
            @ScalarReplace
            public static int readOuterPrivateField(int x) {
                Pair p = new Pair(x, SECRET);
                return p.x + p.y;
            }

            @ScalarReplace
            public static int callOuterPrivateMethod(int x) {
                Pair p = new Pair(x, secretHelper(x));
                return p.x + p.y;
            }

            @Monomorphize
            public static int indyOuterPrivateMember(@TypeHint(Square.class) Shape s) {
                IntUnaryOperator fn = NestOuter::secretHelper;
                return fn.applyAsInt(s.area());
            }
        }
    }

    @Test
    void bytecodePatcherRejectsNestmatePrivateMemberAccesses() throws Exception {
        Method fieldMethod = NestOuter.NestInner.class.getDeclaredMethod("readOuterPrivateField", int.class);
        Method callMethod = NestOuter.NestInner.class.getDeclaredMethod("callOuterPrivateMethod", int.class);
        Method indyMethod = NestOuter.NestInner.class.getDeclaredMethod("indyOuterPrivateMember", Shape.class);

        BytecodePatcher.optimizeMethod(NestOuter.NestInner.class, fieldMethod);
        BytecodePatcher.optimizeMethod(NestOuter.NestInner.class, callMethod);
        BytecodePatcher.optimizeMethod(NestOuter.NestInner.class, indyMethod);

        assertFalse(HotSpotMetaspace.isRedirected(fieldMethod));
        assertFalse(HotSpotMetaspace.isRedirected(callMethod));
        assertFalse(HotSpotMetaspace.isRedirected(indyMethod));

        assertEquals(47, NestOuter.NestInner.readOuterPrivateField(5));
        assertEquals(20, NestOuter.NestInner.callOuterPrivateMethod(5));
        assertEquals(35, NestOuter.NestInner.indyOuterPrivateMember(new Square(5)));
    }

    public interface Shape {
        int area();
    }

    public static final class Square implements Shape {
        public final int side;

        public Square(int side) {
            this.side = side;
        }

        @Override
        public int area() {
            return side * side;
        }
    }

    public static final class SyncHolder {
        @ScalarReplace
        public static synchronized int scalarCompute(int x) {
            Pair p = new Pair(x, x + 1);
            return p.x + p.y;
        }

        @Monomorphize
        public static synchronized int monoCompute(@TypeHint(Square.class) Shape s) {
            return s.area();
        }
    }

    @Test
    void bytecodePatcherSkipsSynchronizedStaticMethods() throws Exception {
        Method scalarMethod = SyncHolder.class.getDeclaredMethod("scalarCompute", int.class);
        Method monoMethod = SyncHolder.class.getDeclaredMethod("monoCompute", Shape.class);

        BytecodePatcher.optimizeMethod(SyncHolder.class, scalarMethod);
        BytecodePatcher.optimizeMethod(SyncHolder.class, monoMethod);

        assertFalse(HotSpotMetaspace.isRedirected(scalarMethod));
        assertFalse(HotSpotMetaspace.isRedirected(monoMethod));

        assertEquals(15, SyncHolder.scalarCompute(7));
        assertEquals(25, SyncHolder.monoCompute(new Square(5)));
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
