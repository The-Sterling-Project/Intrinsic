package intrinsic.vm;

import intrinsic.Intrinsic;
import intrinsic.annotation.Contended;
import intrinsic.annotation.Stable;
import intrinsic.bytecode.ClassPatcher;
import intrinsic.internal.misc.Unsafe;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

public class StableAndContendedAnnotationTest {

    static class StableUser {
        @Stable
        int value;

        StableUser(int value) {
            this.value = value;
        }

        int read() {
            return value;
        }
    }

    static class ContendedFieldsUser {
        @Contended
        volatile long a;
        long b;
        @Contended
        volatile long c;
    }

    static class ContendedGroupedUser {
        @Contended("g")
        volatile long g1;
        @Contended("g")
        volatile long g2;
        @Contended("h")
        volatile long h1;
    }

    @Contended
    static class ContendedTypeUser {
        long x;
        long y;
    }

    @Test
    void stableAnnotationFlipsHotSpotFieldFlag() throws Throwable {
        Field f = StableUser.class.getDeclaredField("value");
        // Bit may already be set by an earlier test in the same forked JVM.
        boolean before = HotSpotMetaspace.isStableAnnotated(f);

        Intrinsic.optimize(StableUser.class);

        assertTrue(HotSpotMetaspace.isStableAnnotated(f), "before=" + before);

        StableUser u = new StableUser(42);
        int sum = 0;
        for (int i = 0; i < 200_000; i++) {
            sum += u.read();
        }
        assertEquals(200_000L * 42L, (long) sum);
    }

    @Test
    void contendedFieldPaddingInjectsCacheLineSpacing() throws Throwable {
        byte[] original = classBytes(ContendedFieldsUser.class);
        Optional<byte[]> transformed = ClassPatcher.transformClassBytes(original);
        assertTrue(transformed.isPresent());

        Class<?> patched = defineHidden(ContendedFieldsUser.class, transformed.get());
        long offA = Unsafe.objectFieldOffset(patched.getDeclaredField("a"));
        long offB = Unsafe.objectFieldOffset(patched.getDeclaredField("b"));
        long offC = Unsafe.objectFieldOffset(patched.getDeclaredField("c"));

        // Different contended fields (ungrouped) must be isolated from each other
        assertTrue(Math.abs(offA - offC) >= 128, "a vs c spacing=" + Math.abs(offA - offC));
        if (HotSpotMetaspace.isContendedUnlocked()) {
            assertTrue(HotSpotMetaspace.isContendedAnnotated(patched.getDeclaredField("a")));
            assertTrue(HotSpotMetaspace.isContendedAnnotated(patched.getDeclaredField("c")));
        } else {
            // Padding fields were injected
            assertNotNull(patched.getDeclaredField("$intrinsic$prePad$U_a$0"));
            assertNotNull(patched.getDeclaredField("$intrinsic$postPad$U_a$15"));
            assertNotNull(patched.getDeclaredField("$intrinsic$prePad$U_c$0"));
            assertNotNull(patched.getDeclaredField("$intrinsic$postPad$U_c$15"));
        }
        // non-contended field still present
        assertTrue(offB >= 0);
    }

    @Test
    void contendedGroupsShareBlockButDifferentGroupsAreSeparated() throws Throwable {
        byte[] original = classBytes(ContendedGroupedUser.class);
        Optional<byte[]> transformed = ClassPatcher.transformClassBytes(original);
        assertTrue(transformed.isPresent());

        Class<?> patched = defineHidden(ContendedGroupedUser.class, transformed.get());
        long g1 = Unsafe.objectFieldOffset(patched.getDeclaredField("g1"));
        long g2 = Unsafe.objectFieldOffset(patched.getDeclaredField("g2"));
        long h1 = Unsafe.objectFieldOffset(patched.getDeclaredField("h1"));

        assertTrue(Math.abs(g1 - g2) < 128, "same group spacing=" + Math.abs(g1 - g2));
        assertTrue(Math.abs(g1 - h1) >= 128, "different group spacing=" + Math.abs(g1 - h1));
        assertTrue(Math.abs(g2 - h1) >= 128, "different group spacing=" + Math.abs(g2 - h1));
    }

    @Test
    void contendedTypePaddingInjectsPreAndPostPadding() throws Throwable {
        byte[] original = classBytes(ContendedTypeUser.class);
        Optional<byte[]> transformed = ClassPatcher.transformClassBytes(original);
        assertTrue(transformed.isPresent());

        Class<?> patched = defineHidden(ContendedTypeUser.class, transformed.get());
        long x = Unsafe.objectFieldOffset(patched.getDeclaredField("x"));
        long y = Unsafe.objectFieldOffset(patched.getDeclaredField("y"));
        long min = Math.min(x, y);

        // prePad should push first real field away from object header by at least 128 bytes
        assertTrue(min >= 128, "min field offset=" + min);

        if (HotSpotMetaspace.isContendedUnlocked()) {
            // Class-level @Contended sets the Klass contended flag, not per-field FieldFlags
            assertNotNull(patched.getAnnotation(jdk.internal.vm.annotation.Contended.class));
        } else {
            // postPad fields exist
            assertNotNull(patched.getDeclaredField("$intrinsic$prePad0"));
            assertNotNull(patched.getDeclaredField("$intrinsic$prePad15"));
            assertNotNull(patched.getDeclaredField("$intrinsic$postPad0"));
            assertNotNull(patched.getDeclaredField("$intrinsic$postPad15"));
        }
    }

    static class StaticStableUser {
        @Stable
        static int staticValue = 7;

        @jdk.internal.vm.annotation.Stable
        static int jdkStaticValue = 9;

        @jdk.internal.vm.annotation.Stable
        int jdkInstanceValue = 11;
    }

    @jdk.internal.vm.annotation.Contended
    static class JdkContendedTypeUser {
        long v;
    }

    @Test
    void staticAndJdkStableAnnotationsFlipHotSpotFieldFlags() throws Throwable {
        Field sf = StaticStableUser.class.getDeclaredField("staticValue");
        Field jksf = StaticStableUser.class.getDeclaredField("jdkStaticValue");
        Field jkif = StaticStableUser.class.getDeclaredField("jdkInstanceValue");

        Intrinsic.optimize(StaticStableUser.class);

        assertTrue(HotSpotMetaspace.isStableAnnotated(sf), "mirror @Stable static field");
        assertTrue(HotSpotMetaspace.isStableAnnotated(jksf), "JDK @Stable static field");
        assertTrue(HotSpotMetaspace.isStableAnnotated(jkif), "JDK @Stable instance field");
    }

    static class ContendedHotSpotLayoutUser {
        @Contended
        volatile long a;
        volatile long b;
    }

    @Test
    void contendedUsesNativeHotSpotLayoutWhenUnlocked() throws Throwable {
        Intrinsic.initialize();
        assertTrue(HotSpotMetaspace.isContendedUnlocked(), "RestrictContended should be unlocked by Intrinsic.initialize()");

        String definedName = ContendedHotSpotLayoutUser.class.getName();
        byte[] original = classBytes(ContendedHotSpotLayoutUser.class);
        Optional<byte[]> transformed = ClassPatcher.transformClassBytes(original);
        assertTrue(transformed.isPresent(), "transform should rewrite contended annotation");

        Class<?> defined = defineInChildLoader(definedName, transformed.get());
        Field a = defined.getDeclaredField("a");
        Field b = defined.getDeclaredField("b");

        assertTrue(HotSpotMetaspace.isContendedAnnotated(a), "field should have HotSpot contended flag");
        assertTrue(Math.abs(Unsafe.objectFieldOffset(b) - Unsafe.objectFieldOffset(a)) >= 128,
                "spacing=" + Math.abs(Unsafe.objectFieldOffset(b) - Unsafe.objectFieldOffset(a)));
        assertThrows(NoSuchFieldException.class, () -> defined.getDeclaredField("$intrinsic$prePad$U_a$0"));
    }

    private static Class<?> defineInChildLoader(String name, byte[] bytes) {
        class BytesLoader extends ClassLoader {
            BytesLoader() {
                super(ContendedHotSpotLayoutUser.class.getClassLoader());
            }

            Class<?> define() {
                return defineClass(name, bytes, 0, bytes.length);
            }
        }
        return new BytesLoader().define();
    }

    @Test
    void optimizePackageDetectsJdkTypeLevelContended() throws Exception {
        java.lang.reflect.Method m = Intrinsic.class.getDeclaredMethod("hasIntrinsicAnnotations", Class.class);
        m.setAccessible(true);
        assertTrue((boolean) m.invoke(null, JdkContendedTypeUser.class),
                "expected hasIntrinsicAnnotations to detect class-level jdk.internal.vm.annotation.Contended");
    }

    private static byte[] classBytes(Class<?> clazz) throws Exception {
        String resource = "/" + clazz.getName().replace('.', '/') + ".class";
        try (var in = clazz.getResourceAsStream(resource)) {
            assertNotNull(in, "missing resource " + resource);
            return in.readAllBytes();
        }
    }

    private static Class<?> defineHidden(Class<?> host, byte[] bytes) throws Throwable {
        MethodHandles.Lookup lookup = Intrinsic.definePrivilegedHiddenClass(host, bytes);
        assertNotNull(lookup, "definePrivilegedHiddenClass failed: " + Intrinsic.lastDefineError());
        return lookup.lookupClass();
    }
}
