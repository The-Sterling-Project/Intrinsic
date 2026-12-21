package intrinsic;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import intrinsic.internal.misc.Unsafe;
import intrinsic.vector.IntrinsicFloat8;
import jdk.internal.vm.annotation.ForceInline;
import jdk.internal.vm.annotation.Stable;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class StandaloneIntrinsicTest {
    static final class Template {
        @Stable
        static int value = 41;

        @ForceInline
        static int addOne(int value) {
            return value + 1;
        }
    }

    @Test
    void initializeUnsafeFloat8AndDefineInJavaBaseWork() throws Throwable {
        Intrinsic.initialize();
        Intrinsic.initialize();

        long address = Unsafe.allocateMemory(16L);
        try {
            Unsafe.putInt(address, 1234);
            assertEquals(1234, Unsafe.getInt(address));
        } finally {
            Unsafe.freeMemory(address);
        }

        int count = 9;
        long bytes = (long) count * Float.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long c = Unsafe.allocateMemory(bytes);
        long out = Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < count; i++) {
                Unsafe.putFloat(a + (long) i * Float.BYTES, i);
                Unsafe.putFloat(b + (long) i * Float.BYTES, 2f);
                Unsafe.putFloat(c + (long) i * Float.BYTES, 1f);
                Unsafe.putFloat(out + (long) i * Float.BYTES, 0f);
            }
            IntrinsicFloat8.fmaLoop(a, b, c, out, count);
            for (int i = 0; i < count; i++) {
                assertEquals(Math.fma(i, 2f, 1f), Unsafe.getFloat(out + (long) i * Float.BYTES));
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(c);
            Unsafe.freeMemory(out);
        }

        MethodHandles.Lookup lookup = Intrinsic.defineInJavaBase(Template.class);
        assertNotNull(lookup);
        Class<?> hidden = lookup.lookupClass();
        assertEquals("java.lang.invoke", hidden.getPackageName());
        MethodHandle mh = lookup.findStatic(hidden, "addOne", MethodType.methodType(int.class, int.class));
        assertEquals(42, (int) mh.invokeExact(41));
    }
}
