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
import intrinsic.annotation.Monomorphize;
import intrinsic.annotation.ScalarReplace;
import intrinsic.opt.BytecodePatcher;
import intrinsic.vm.HotSpotVmStructs;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.ConstantDynamicEntry;
import java.lang.classfile.constantpool.ConstantPoolBuilder;
import java.lang.classfile.constantpool.MethodHandleEntry;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditFixes13RegressionTest {

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    public static final class Pair {
        public final int a;
        public final int b;

        public Pair(int a, int b) {
            this.a = a;
            this.b = b;
        }
    }

    public static final class LambdaMonomorphizeOwner {
        private LambdaMonomorphizeOwner() {
        }

        private static int privateHelper(int v) {
            return v * 3 + 1;
        }

        @Monomorphize
        public static int applyWithLambda(IntUnaryOperator op, int x) {
            IntUnaryOperator inc = y -> y + 1;
            return op.applyAsInt(inc.applyAsInt(x));
        }

        @ScalarReplace(types = {Pair.class})
        public static int scalarReplaceWithPrivateMethodRef(int x) {
            Pair p = new Pair(x, x + 2);
            IntUnaryOperator fn = LambdaMonomorphizeOwner::privateHelper;
            return fn.applyAsInt(p.a) + p.b;
        }

        public static int publicHelper(int v) {
            return v + 7;
        }

        public static int applyWithPublicMethodRef(int x) {
            IntUnaryOperator fn = LambdaMonomorphizeOwner::publicHelper;
            return fn.applyAsInt(x);
        }
    }

    private static boolean invokeAccessesOwnerPrivateMember(Class<?> owner, byte[] bytes, Method method) throws Exception {
        Method m = BytecodePatcher.class.getDeclaredMethod(
                "accessesOwnerPrivateMember", Class.class, byte[].class, Method.class);
        m.setAccessible(true);
        return (boolean) m.invoke(null, owner, bytes, method);
    }

    private static byte[] readClassBytes(Class<?> cls) throws Exception {
        String resource = "/" + cls.getName().replace('.', '/') + ".class";
        try (InputStream in = cls.getResourceAsStream(resource)) {
            assertNotNull(in, "Missing class resource: " + resource);
            return in.readAllBytes();
        }
    }

    @Test
    void bytecodePatcherRejectsLambdaAccessingSyntheticPrivateMethod() throws Exception {
        Method method = LambdaMonomorphizeOwner.class.getDeclaredMethod(
                "applyWithLambda", IntUnaryOperator.class, int.class);
        byte[] bytes = readClassBytes(LambdaMonomorphizeOwner.class);
        assertTrue(invokeAccessesOwnerPrivateMember(LambdaMonomorphizeOwner.class, bytes, method),
                "Expected invokedynamic lambda handle targeting owner private synthetic method to be detected");

        BytecodePatcher.optimizeMethod(LambdaMonomorphizeOwner.class, method);
        int result = LambdaMonomorphizeOwner.applyWithLambda(v -> v * 2, 5);
        assertEquals(12, result);
    }

    @Test
    void bytecodePatcherRejectsScalarReplaceWithPrivateMethodReference() throws Exception {
        Method method = LambdaMonomorphizeOwner.class.getDeclaredMethod(
                "scalarReplaceWithPrivateMethodRef", int.class);
        byte[] bytes = readClassBytes(LambdaMonomorphizeOwner.class);
        assertTrue(invokeAccessesOwnerPrivateMember(LambdaMonomorphizeOwner.class, bytes, method),
                "Expected invokedynamic private method reference to be detected");

        BytecodePatcher.optimizeMethod(LambdaMonomorphizeOwner.class, method);
        int result = LambdaMonomorphizeOwner.scalarReplaceWithPrivateMethodRef(4);
        assertEquals(19, result);
    }

    @Test
    void bytecodePatcherAllowsPublicMethodReference() throws Exception {
        Method method = LambdaMonomorphizeOwner.class.getDeclaredMethod(
                "applyWithPublicMethodRef", int.class);
        byte[] bytes = readClassBytes(LambdaMonomorphizeOwner.class);
        assertFalse(invokeAccessesOwnerPrivateMember(LambdaMonomorphizeOwner.class, bytes, method),
                "Public owner method reference should not be flagged as private member access");
    }

    @Test
    void bytecodePatcherDetectsPrivateFieldInsideConstantDynamicArgument() throws Exception {
        Class<?> owner = LambdaMonomorphizeOwner.class;
        ClassDesc ownerDesc = ClassDesc.of(owner.getName());
        ClassDesc bsmOwner = ClassDesc.of("java.lang.invoke.ConstantBootstraps");

        byte[] synthetic = ClassFile.of().build(ownerDesc, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
            cb.withField("SECRET", ConstantDescs.CD_int,
                    ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
            cb.withMethod("readSecret", MethodTypeDesc.of(ConstantDescs.CD_int),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> mb.withCode(code -> {
                        ConstantPoolBuilder cp = code.constantPool();
                        MethodHandleEntry bsm = cp.methodHandleEntry(
                                MethodHandleDesc.ofMethod(
                                        DirectMethodHandleDesc.Kind.STATIC,
                                        bsmOwner,
                                        "invoke",
                                        MethodTypeDesc.of(
                                                ConstantDescs.CD_Object,
                                                ConstantDescs.CD_MethodHandles_Lookup,
                                                ConstantDescs.CD_String,
                                                ConstantDescs.CD_Class,
                                                ConstantDescs.CD_MethodHandle,
                                                ConstantDescs.CD_Object.arrayType())));
                        MethodHandleEntry secretHandle = cp.methodHandleEntry(
                                MethodHandleDesc.ofField(
                                        DirectMethodHandleDesc.Kind.STATIC_GETTER,
                                        ownerDesc,
                                        "SECRET",
                                        ConstantDescs.CD_int));
                        ConstantDynamicEntry condy = cp.constantDynamicEntry(
                                cp.bsmEntry(bsm, List.of(secretHandle)),
                                cp.nameAndTypeEntry("secret", ConstantDescs.CD_int));
                        code.ldc(condy);
                        code.ireturn();
                    }));
        });

        Method readSecretMatcher = synthesizeMethodDescriptorHolder();
        assertTrue(invokeAccessesOwnerPrivateMember(owner, synthetic, readSecretMatcher),
                "Expected ldc ConstantDynamic bootstrap arg referencing private field SECRET to be detected");
    }

    private static Method synthesizeMethodDescriptorHolder() throws Exception {
        class Holder {
            public static int readSecret() {
                return 0;
            }
        }
        return Holder.class.getDeclaredMethod("readSecret");
    }

    @Test
    void hotSpotVmStructsHighAddressBoundsAvoidUnsignedWrap() throws Exception {
        // Reproduces the previous wraparound range where p = -16L caused p + 16L to wrap to 0L
        long lo = 0xFFFF_FFFF_FFFF_FFE8L;
        long hi = 0xFFFF_FFFF_FFFF_FFF8L;
        long start = (lo + 7L) & ~7L;
        assertEquals(lo, start);
        if (Long.compareUnsigned(start, lo + 8L) < 0) {
            start += 8L;
        }
        assertEquals(0xFFFF_FFFF_FFFF_FFF0L, start);

        // Old predicate wrapped p + 16L to 0L and erroneously entered the loop
        assertTrue(Long.compareUnsigned(start, -16L) <= 0
                && Long.compareUnsigned(start + 16L, hi) <= 0);
        // Fixed subtraction predicate rejects the range before any read
        assertFalse(Long.compareUnsigned(start, hi) < 0
                && Long.compareUnsigned(hi - start, 16L) >= 0);

        // Boundary where r.hi - r.lo is exactly 24 bytes starting at -40L succeeds once and exits before wrap
        long lo2 = -40L;
        long hi2 = -16L;
        long start2 = -32L;
        int iterations = 0;
        for (long p = start2; Long.compareUnsigned(p, hi2) < 0 && Long.compareUnsigned(hi2 - p, 16L) >= 0; p += 8L) {
            iterations++;
            assertTrue(Long.compareUnsigned(p, lo2) >= 0);
            assertTrue(Long.compareUnsigned(hi2 - p, 16L) >= 0);
            if (Long.compareUnsigned(p, -8L) >= 0) {
                break;
            }
        }
        assertEquals(1, iterations);

        // Verify inReadableRange helper directly with high unsigned addresses
        Class<?> rangeCls = Class.forName("intrinsic.vm.HotSpotVmStructs$MemoryRange");
        Constructor<?> rangeCtor = rangeCls.getDeclaredConstructor(long.class, long.class);
        rangeCtor.setAccessible(true);
        Object range = rangeCtor.newInstance(lo, hi);
        Method inReadable = HotSpotVmStructs.class.getDeclaredMethod("inReadableRange", List.class, long.class, long.class);
        inReadable.setAccessible(true);
        assertTrue((boolean) inReadable.invoke(null, List.of(range), start, 8L));
        assertFalse((boolean) inReadable.invoke(null, List.of(range), start, 16L));

        OptionalLong missing = HotSpotVmStructs.flagAddress("DefinitelyMissingAudit13Flag");
        assertFalse(missing.isPresent());
    }
}
