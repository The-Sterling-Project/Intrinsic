package intrinsic.vector;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class IntrinsicInt16Test {
    private static final int[] EDGE_LENGTHS = {0, 1, 7, 8, 15, 16, 17, 31, 32, 33, 65, 128, 257};
    private static final int GUARD_BYTES = 64;
    private static final short GUARD_SENTINEL = (short) 0xBEEF;

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void initializesWithoutError() {
        assertNull(IntrinsicInt16.initializationError(),
                () -> "IntrinsicInt16 init failed: " + IntrinsicInt16.initializationError());
        assertTrue(IntrinsicInt16.isVectorSupportAvailable());
    }

    @Test
    void allOpsMatchScalarAcrossEdgeLengths() {
        Random rng = new Random(202612L);
        for (int n : EDGE_LENGTHS) {
            long dataBytes = (long) n * Short.BYTES;
            long alloc = dataBytes + GUARD_BYTES;
            long a = Unsafe.allocateMemory(alloc);
            long b = Unsafe.allocateMemory(alloc);
            long outVec = Unsafe.allocateMemory(alloc);
            long outRef = Unsafe.allocateMemory(alloc);
            try {
                for (int i = 0; i < n; i++) {
                    putShort(a, i, (short) rng.nextInt());
                    putShort(b, i, (short) rng.nextInt());
                }
                for (int g = n; g < n + GUARD_BYTES / Short.BYTES; g++) {
                    putShort(a, g, (short) 0xCAFE);
                    putShort(b, g, (short) 0xBABE);
                    putShort(outVec, g, GUARD_SENTINEL);
                    putShort(outRef, g, GUARD_SENTINEL);
                }

                assertEquals(IntrinsicInt16.scalarDotI16I16(a, b, n), IntrinsicInt16.dotI16I16(a, b, n), "dotI16I16 n=" + n);
                assertEquals(IntrinsicInt16.scalarDotU16U16(a, b, n), IntrinsicInt16.dotU16U16(a, b, n), "dotU16U16 n=" + n);
                assertEquals(IntrinsicInt16.scalarDotU16I16(a, b, n), IntrinsicInt16.dotU16I16(a, b, n), "dotU16I16 n=" + n);
                assertEquals(IntrinsicInt16.scalarDotI16I16(a, b, n) + 12345,
                        IntrinsicInt16.dotI16I16WithBias(a, b, n, 12345), "dotI16I16WithBias n=" + n);
                assertEquals(IntrinsicInt16.scalarDotU16I16(a, b, n) - 777,
                        IntrinsicInt16.dotU16I16WithBias(a, b, n, -777), "dotU16I16WithBias n=" + n);

                assertEquals(IntrinsicInt16.scalarSumI16(a, n), IntrinsicInt16.sumI16(a, n), "sumI16 n=" + n);
                assertEquals(IntrinsicInt16.scalarSumU16(a, n), IntrinsicInt16.sumU16(a, n), "sumU16 n=" + n);

                IntrinsicInt16.scalarAddI16(a, b, outRef, n);
                IntrinsicInt16.addI16Loop(a, b, outVec, n);
                assertShortsEqual(outRef, outVec, n, "addI16Loop n=" + n);

                IntrinsicInt16.scalarSubI16(a, b, outRef, n);
                IntrinsicInt16.subI16Loop(a, b, outVec, n);
                assertShortsEqual(outRef, outVec, n, "subI16Loop n=" + n);

                IntrinsicInt16.scalarMulI16(a, b, outRef, n);
                IntrinsicInt16.mulI16Loop(a, b, outVec, n);
                assertShortsEqual(outRef, outVec, n, "mulI16Loop n=" + n);

                IntrinsicInt16.scalarAndI16(a, b, outRef, n);
                IntrinsicInt16.andI16Loop(a, b, outVec, n);
                assertShortsEqual(outRef, outVec, n, "andI16Loop n=" + n);

                IntrinsicInt16.scalarOrI16(a, b, outRef, n);
                IntrinsicInt16.orI16Loop(a, b, outVec, n);
                assertShortsEqual(outRef, outVec, n, "orI16Loop n=" + n);

                IntrinsicInt16.scalarXorI16(a, b, outRef, n);
                IntrinsicInt16.xorI16Loop(a, b, outVec, n);
                assertShortsEqual(outRef, outVec, n, "xorI16Loop n=" + n);

                for (int g = n; g < n + GUARD_BYTES / Short.BYTES; g++) {
                    assertEquals(GUARD_SENTINEL,
                            Unsafe.getShortUnaligned(null, outVec + (long) g * Short.BYTES),
                            "guard overwritten for n=" + n);
                }
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
                Unsafe.freeMemory(outVec);
                Unsafe.freeMemory(outRef);
            }
        }
    }

    @Test
    void handlesSignedAndUnsignedExtremesWithoutTruncation() {
        int n = 35;
        long bytes = (long) n * Short.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        try {
            fillShort(a, n, Short.MIN_VALUE);
            fillShort(b, n, Short.MIN_VALUE);
            assertEquals(n * (Short.MIN_VALUE * Short.MIN_VALUE),
                    IntrinsicInt16.dotI16I16(a, b, n), "MIN*MIN");

            fillShort(a, n, Short.MAX_VALUE);
            fillShort(b, n, Short.MAX_VALUE);
            assertEquals(n * (Short.MAX_VALUE * Short.MAX_VALUE),
                    IntrinsicInt16.dotI16I16(a, b, n), "MAX*MAX");

            // Use 1 element for 65535*65535 so int32 accumulation itself does not overflow 32 bits
            fillShort(a, 1, (short) 0xFFFF);
            fillShort(b, 1, (short) 0xFFFF);
            assertEquals(65535 * 65535, IntrinsicInt16.dotU16U16(a, b, 1), "65535*65535");

            fillShort(a, n, (short) 0xFFFF);
            fillShort(b, n, Short.MIN_VALUE);
            assertEquals(IntrinsicInt16.scalarDotU16I16(a, b, n),
                    IntrinsicInt16.dotU16I16(a, b, n), "65535*MIN");
            assertEquals(IntrinsicInt16.scalarDotU16I16(a, b, n) + 42,
                    IntrinsicInt16.dotU16I16WithBias(a, b, n, 42), "65535*MIN+bias");

            assertEquals(n * 65535, IntrinsicInt16.sumU16(a, n), "sumU16 65535");
            assertEquals(n * -1, IntrinsicInt16.sumI16(a, n), "sumI16 -1");
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
        }
    }

    @Test
    void handlesUnalignedOffsets() {
        Random rng = new Random(99L);
        int n = 49;
        long pad = 16L;
        long bytes = (long) n * Short.BYTES + pad;
        long baseA = Unsafe.allocateMemory(bytes);
        long baseB = Unsafe.allocateMemory(bytes);
        long baseVec = Unsafe.allocateMemory(bytes);
        long baseRef = Unsafe.allocateMemory(bytes);
        try {
            for (int off : new int[]{1, 3, 5, 7}) {
                long a = baseA + off;
                long b = baseB + off;
                long outVec = baseVec + off;
                long outRef = baseRef + off;
                for (int i = 0; i < n; i++) {
                    putShort(a, i, (short) rng.nextInt());
                    putShort(b, i, (short) rng.nextInt());
                }
                assertEquals(IntrinsicInt16.scalarDotI16I16(a, b, n),
                        IntrinsicInt16.dotI16I16(a, b, n), "unaligned dotI16I16 off=" + off);
                assertEquals(IntrinsicInt16.scalarSumU16(a, n),
                        IntrinsicInt16.sumU16(a, n), "unaligned sumU16 off=" + off);
                IntrinsicInt16.scalarAddI16(a, b, outRef, n);
                IntrinsicInt16.addI16Loop(a, b, outVec, n);
                assertShortsEqual(outRef, outVec, n, "unaligned addI16Loop off=" + off);
            }
        } finally {
            Unsafe.freeMemory(baseA);
            Unsafe.freeMemory(baseB);
            Unsafe.freeMemory(baseVec);
            Unsafe.freeMemory(baseRef);
        }
    }

    @Test
    void handlesOverlappingDestinationBuffers() {
        Random rng = new Random(777L);
        int n = 40;
        int total = n + 4;
        long bytes = (long) total * Short.BYTES;
        long aVec = Unsafe.allocateMemory(bytes);
        long aRef = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < total; i++) {
                short va = (short) rng.nextInt();
                short vb = (short) rng.nextInt();
                putShort(aVec, i, va);
                putShort(aRef, i, va);
                putShort(b, i, vb);
            }
            IntrinsicInt16.scalarAddI16(aRef, b, aRef + Short.BYTES, n);
            IntrinsicInt16.addI16Loop(aVec, b, aVec + Short.BYTES, n);
            assertShortsEqual(aRef + Short.BYTES, aVec + Short.BYTES, n, "forward overlap");

            for (int i = 0; i < total; i++) {
                short va = (short) rng.nextInt();
                putShort(aVec, i, va);
                putShort(aRef, i, va);
            }
            IntrinsicInt16.scalarSubI16(aRef + Short.BYTES, b, aRef, n);
            IntrinsicInt16.subI16Loop(aVec + Short.BYTES, b, aVec, n);
            assertShortsEqual(aRef, aVec, n, "backward overlap");

            for (int i = 0; i < total; i++) {
                short va = (short) rng.nextInt();
                putShort(aVec, i, va);
                putShort(aRef, i, va);
            }
            IntrinsicInt16.scalarXorI16(aRef, b, aRef, n);
            IntrinsicInt16.xorI16Loop(aVec, b, aVec, n);
            assertShortsEqual(aRef, aVec, n, "in-place");
        } finally {
            Unsafe.freeMemory(aVec);
            Unsafe.freeMemory(aRef);
            Unsafe.freeMemory(b);
        }
    }

    private static void fillShort(long base, int n, short val) {
        for (int i = 0; i < n; i++) {
            putShort(base, i, val);
        }
    }

    private static void putShort(long base, int idx, short val) {
        Unsafe.putShortUnaligned(null, base + (long) idx * Short.BYTES, val);
    }

    private static void assertShortsEqual(long refAddr, long vecAddr, int n, String msg) {
        for (int i = 0; i < n; i++) {
            short expected = Unsafe.getShortUnaligned(null, refAddr + (long) i * Short.BYTES);
            short actual = Unsafe.getShortUnaligned(null, vecAddr + (long) i * Short.BYTES);
            assertEquals(expected, actual, msg + " at index " + i);
        }
    }
}
