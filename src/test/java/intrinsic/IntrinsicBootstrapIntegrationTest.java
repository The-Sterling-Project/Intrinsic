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

public class IntrinsicBootstrapIntegrationTest {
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

        assertTrue(IntrinsicFloat8.isVectorSupportAvailable(),
                () -> "IntrinsicFloat8 vector init failed: " + IntrinsicFloat8.initializationError());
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
            IntrinsicFloat8.subLoop(a, b, out, count);
            for (int i = 0; i < count; i++) {
                assertEquals(i - 2f, Unsafe.getFloat(out + (long) i * Float.BYTES));
            }
            IntrinsicFloat8.minLoop(a, b, out, count);
            for (int i = 0; i < count; i++) {
                assertEquals(Math.min(i, 2f), Unsafe.getFloat(out + (long) i * Float.BYTES));
            }
            IntrinsicFloat8.maxLoop(a, b, out, count);
            for (int i = 0; i < count; i++) {
                assertEquals(Math.max(i, 2f), Unsafe.getFloat(out + (long) i * Float.BYTES));
            }
            assertEquals(0f, IntrinsicFloat8.sum(a, 0));
            assertEquals(0f + 1f + 2f + 3f + 4f, IntrinsicFloat8.sum(a, 5));
            assertEquals(28f, IntrinsicFloat8.sum(a, 8));
            assertEquals(36f, IntrinsicFloat8.sum(a, count));

            // Partially overlapping buffers force scalarMul (validates '*' vs '-' even with VectorSupport).
            // out = addrA - 4 bytes (backward overlap) so each source element is read before being overwritten.
            long overlapCount = 5;
            long overlapBytes = (overlapCount + 1) * Float.BYTES;
            long overlapBuf = Unsafe.allocateMemory(overlapBytes);
            long overlapB = Unsafe.allocateMemory(overlapBytes);
            try {
                long overlapA = overlapBuf + Float.BYTES;
                for (int i = 0; i < overlapCount; i++) {
                    Unsafe.putFloat(overlapA + (long) i * Float.BYTES, i + 1f);
                    Unsafe.putFloat(overlapB + (long) i * Float.BYTES, 3f);
                }
                Unsafe.putFloat(overlapBuf, -99f);
                IntrinsicFloat8.mulLoop(overlapA, overlapB, overlapBuf, (int) overlapCount);
                for (int i = 0; i < overlapCount; i++) {
                    assertEquals((i + 1f) * 3f, Unsafe.getFloat(overlapBuf + (long) i * Float.BYTES));
                }
                assertEquals((float) overlapCount, Unsafe.getFloat(overlapA + (long) (overlapCount - 1) * Float.BYTES));
            } finally {
                Unsafe.freeMemory(overlapBuf);
                Unsafe.freeMemory(overlapB);
            }

            // Forward overlap: out = addrA + 4 bytes. out[i] aliases a[i+1], so sequential scalar
            // reads a[i+1] after iteration i overwrote it (read-after-write hazard). The overlap
            // guard must force scalar to avoid vector chunks reading not-yet-overwritten values.
            int fwdCount = 40; // >= 32 to span multiple 8-lane vector chunks
            long fwdBytes = (long) (fwdCount + 1) * Float.BYTES;
            long fwdBuf = Unsafe.allocateMemory(fwdBytes);
            long fwdBufRef = Unsafe.allocateMemory(fwdBytes);
            long fwdB = Unsafe.allocateMemory((long) fwdCount * Float.BYTES);
            try {
                long fwdA = fwdBuf; // a occupies [0..count-1], out will occupy [1..count]
                long fwdARef = fwdBufRef;
                for (int i = 0; i < fwdCount; i++) {
                    float av = (i + 2); // 2,3,4,...
                    float bv = (i % 5) + 1; // 1..5 repeating
                    Unsafe.putFloat(fwdA + (long) i * Float.BYTES, av);
                    Unsafe.putFloat(fwdARef + (long) i * Float.BYTES, av);
                    Unsafe.putFloat(fwdB + (long) i * Float.BYTES, bv);
                }
                // sentinel past end of a (will be overwritten by out's last element in ref)
                Unsafe.putFloat(fwdBuf + (long) fwdCount * Float.BYTES, -999f);
                Unsafe.putFloat(fwdBufRef + (long) fwdCount * Float.BYTES, -999f);

                // Reference: sequential scalar on overlapping layout (out = a + 4 bytes).
                for (int i = 0; i < fwdCount; i++) {
                    float av = Unsafe.getFloat(fwdARef + (long) i * Float.BYTES);
                    float bv = Unsafe.getFloat(fwdB + (long) i * Float.BYTES);
                    Unsafe.putFloat(fwdARef + (long) (i + 1) * Float.BYTES, av * bv);
                }

                IntrinsicFloat8.mulLoop(fwdA, fwdB, fwdA + Float.BYTES, fwdCount);

                // Must match sequential scalar element-by-element.
                for (int i = 0; i < fwdCount; i++) {
                    assertEquals(Unsafe.getFloat(fwdBufRef + (long) (i + 1) * Float.BYTES),
                            Unsafe.getFloat(fwdBuf + (long) (i + 1) * Float.BYTES),
                            "forward-overlap mismatch at " + i);
                }
                // a[0] is never written by out (out starts at a+4).
                assertEquals(2f, Unsafe.getFloat(fwdBuf));

                // Sanity: this forward-overlap result differs from non-overlapping multiply for at least one element,
                // proving the hazard is real (otherwise the test would not catch a wrong vectorization).
                boolean differsFromNonOverlap = false;
                for (int i = 1; i < fwdCount; i++) {
                    float nonOverlap = (i + 2) * ((i % 5) + 1);
                    if (Float.compare(nonOverlap, Unsafe.getFloat(fwdBuf + (long) (i + 1) * Float.BYTES)) != 0) {
                        differsFromNonOverlap = true;
                        break;
                    }
                }
                assertTrue(differsFromNonOverlap, "forward overlap should produce a read-after-write-dependent result");
            } finally {
                Unsafe.freeMemory(fwdBuf);
                Unsafe.freeMemory(fwdBufRef);
                Unsafe.freeMemory(fwdB);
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
