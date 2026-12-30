package intrinsic.vector;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class IntrinsicLong4Test {
    private static final int[] EDGE_LENGTHS = {0, 1, 2, 3, 4, 5, 7, 8, 9, 15, 16, 17, 33, 65, 128};
    private static final int GUARD_BYTES = 64;

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void initializesWithoutError() {
        assertNull(IntrinsicLong4.initializationError(),
                () -> "IntrinsicLong4 init failed: " + IntrinsicLong4.initializationError());
        assertTrue(IntrinsicLong4.isVectorSupportAvailable());
    }

    @Test
    void allOpsMatchScalarAcrossEdgeLengths() {
        Random rng = new Random(2026L);
        for (int n : EDGE_LENGTHS) {
            long dataBytes = (long) n * Long.BYTES;
            long alloc = dataBytes + GUARD_BYTES;
            long a = Unsafe.allocateMemory(alloc);
            long b = Unsafe.allocateMemory(alloc);
            long outVec = Unsafe.allocateMemory(alloc);
            long outRef = Unsafe.allocateMemory(alloc);
            try {
                for (int i = 0; i < n; i++) {
                    putLong(a, i, rng.nextLong());
                    putLong(b, i, rng.nextLong());
                }
                for (int g = n; g < n + GUARD_BYTES / Long.BYTES; g++) {
                    putLong(a, g, 0xCAFEBABEDEADBEEFL);
                    putLong(b, g, 0xDEADBEEFCAFEBABEL);
                    putLong(outVec, g, -999L);
                    putLong(outRef, g, -999L);
                }

                long refSum = IntrinsicLong4.scalarSumI64(a, n);
                long vecSum = IntrinsicLong4.sumI64(a, n);
                assertEquals(refSum, vecSum, "sumI64 n=" + n);

                IntrinsicLong4.scalarAddI64(a, b, outRef, n);
                IntrinsicLong4.addI64Loop(a, b, outVec, n);
                assertLongsEqual(outRef, outVec, n, "addI64Loop n=" + n);

                IntrinsicLong4.scalarSubI64(a, b, outRef, n);
                IntrinsicLong4.subI64Loop(a, b, outVec, n);
                assertLongsEqual(outRef, outVec, n, "subI64Loop n=" + n);

                IntrinsicLong4.scalarMulI64(a, b, outRef, n);
                IntrinsicLong4.mulI64Loop(a, b, outVec, n);
                assertLongsEqual(outRef, outVec, n, "mulI64Loop n=" + n);

                IntrinsicLong4.scalarAndI64(a, b, outRef, n);
                IntrinsicLong4.andI64Loop(a, b, outVec, n);
                assertLongsEqual(outRef, outVec, n, "andI64Loop n=" + n);

                IntrinsicLong4.scalarOrI64(a, b, outRef, n);
                IntrinsicLong4.orI64Loop(a, b, outVec, n);
                assertLongsEqual(outRef, outVec, n, "orI64Loop n=" + n);

                IntrinsicLong4.scalarXorI64(a, b, outRef, n);
                IntrinsicLong4.xorI64Loop(a, b, outVec, n);
                assertLongsEqual(outRef, outVec, n, "xorI64Loop n=" + n);

                for (int g = n; g < n + GUARD_BYTES / Long.BYTES; g++) {
                    assertEquals(-999L,
                            Unsafe.getLongUnaligned(null, outVec + (long) g * Long.BYTES),
                            "guard byte overwritten for n=" + n);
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
    void handlesBoundaryValuesAndBitwisePatterns() {
        long[] lhs = {
                Long.MIN_VALUE, Long.MAX_VALUE, -1L, 0L,
                1L, 0x5555555555555555L, 0xAAAAAAAAAAAAAAAAL, Long.MIN_VALUE,
                Long.MAX_VALUE, Long.MAX_VALUE, Long.MIN_VALUE, -1L,
                0x5555555555555555L, 0xAAAAAAAAAAAAAAAAL, 1L, 0L
        };
        long[] rhs = {
                1L, 1L, 1L, -1L,
                Long.MAX_VALUE, 0xAAAAAAAAAAAAAAAAL, 0x5555555555555555L, -1L,
                Long.MIN_VALUE, Long.MAX_VALUE, Long.MIN_VALUE, -1L,
                0x5555555555555555L, 0xAAAAAAAAAAAAAAAAL, -1L, 0L
        };
        int n = lhs.length;
        long bytes = (long) n * Long.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long outVec = Unsafe.allocateMemory(bytes);
        long outRef = Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < n; i++) {
                putLong(a, i, lhs[i]);
                putLong(b, i, rhs[i]);
            }

            assertEquals(IntrinsicLong4.scalarSumI64(a, n), IntrinsicLong4.sumI64(a, n), "sumI64 boundary");

            IntrinsicLong4.scalarAddI64(a, b, outRef, n);
            IntrinsicLong4.addI64Loop(a, b, outVec, n);
            assertLongsEqual(outRef, outVec, n, "addI64Loop boundary");

            IntrinsicLong4.scalarSubI64(a, b, outRef, n);
            IntrinsicLong4.subI64Loop(a, b, outVec, n);
            assertLongsEqual(outRef, outVec, n, "subI64Loop boundary");

            IntrinsicLong4.scalarMulI64(a, b, outRef, n);
            IntrinsicLong4.mulI64Loop(a, b, outVec, n);
            assertLongsEqual(outRef, outVec, n, "mulI64Loop boundary");

            IntrinsicLong4.scalarAndI64(a, b, outRef, n);
            IntrinsicLong4.andI64Loop(a, b, outVec, n);
            assertLongsEqual(outRef, outVec, n, "andI64Loop boundary");

            IntrinsicLong4.scalarOrI64(a, b, outRef, n);
            IntrinsicLong4.orI64Loop(a, b, outVec, n);
            assertLongsEqual(outRef, outVec, n, "orI64Loop boundary");

            IntrinsicLong4.scalarXorI64(a, b, outRef, n);
            IntrinsicLong4.xorI64Loop(a, b, outVec, n);
            assertLongsEqual(outRef, outVec, n, "xorI64Loop boundary");
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(outVec);
            Unsafe.freeMemory(outRef);
        }
    }

    @Test
    void handlesUnalignedOffsetsSafely() {
        Random rng = new Random(1337L);
        int maxLen = 65;
        int pad = 16;
        long bytes = (long) maxLen * Long.BYTES + pad + GUARD_BYTES;
        long rawA = Unsafe.allocateMemory(bytes);
        long rawB = Unsafe.allocateMemory(bytes);
        long rawOutVec = Unsafe.allocateMemory(bytes);
        long rawOutRef = Unsafe.allocateMemory(bytes);
        try {
            for (int off : new int[]{1, 3, 5, 7}) {
                long pA = rawA + off;
                long pB = rawB + off;
                long pOutVec = rawOutVec + off;
                long pOutRef = rawOutRef + off;
                for (int i = 0; i < maxLen; i++) {
                    putLong(pA, i, rng.nextLong());
                    putLong(pB, i, rng.nextLong());
                }
                for (int n : new int[]{0, 1, 3, 4, 5, 8, 9, 17, 65}) {
                    assertEquals(IntrinsicLong4.scalarSumI64(pA, n), IntrinsicLong4.sumI64(pA, n),
                            "unaligned sumI64 off=" + off + " n=" + n);

                    IntrinsicLong4.scalarAddI64(pA, pB, pOutRef, n);
                    IntrinsicLong4.addI64Loop(pA, pB, pOutVec, n);
                    assertLongsEqual(pOutRef, pOutVec, n, "unaligned addI64 off=" + off + " n=" + n);

                    IntrinsicLong4.scalarXorI64(pA, pB, pOutRef, n);
                    IntrinsicLong4.xorI64Loop(pA, pB, pOutVec, n);
                    assertLongsEqual(pOutRef, pOutVec, n, "unaligned xorI64 off=" + off + " n=" + n);
                }
            }
        } finally {
            Unsafe.freeMemory(rawA);
            Unsafe.freeMemory(rawB);
            Unsafe.freeMemory(rawOutVec);
            Unsafe.freeMemory(rawOutRef);
        }
    }

    @Test
    void handlesAliasingAndOverlapGuards() {
        int n = 33;
        int total = n + 4;
        long bytes = (long) total * Long.BYTES;
        long vecBuf = Unsafe.allocateMemory(bytes);
        long refBuf = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < total; i++) {
                long v = i * 17L - 100L;
                putLong(vecBuf, i, v);
                putLong(refBuf, i, v);
                putLong(b, i, 0x5555555555555555L ^ i);
            }

            IntrinsicLong4.scalarAddI64(refBuf, b, refBuf, n);
            IntrinsicLong4.addI64Loop(vecBuf, b, vecBuf, n);
            assertLongsEqual(refBuf, vecBuf, n, "in-place addI64Loop");

            IntrinsicLong4.scalarAddI64(refBuf, b, refBuf + Long.BYTES, n);
            IntrinsicLong4.addI64Loop(vecBuf, b, vecBuf + Long.BYTES, n);
            assertLongsEqual(refBuf, vecBuf, total, "shifted overlap +8 addI64Loop");

            IntrinsicLong4.scalarXorI64(refBuf + Long.BYTES, b, refBuf, n);
            IntrinsicLong4.xorI64Loop(vecBuf + Long.BYTES, b, vecBuf, n);
            assertLongsEqual(refBuf, vecBuf, total, "shifted overlap -8 xorI64Loop");
        } finally {
            Unsafe.freeMemory(vecBuf);
            Unsafe.freeMemory(refBuf);
            Unsafe.freeMemory(b);
        }
    }

    private static void putLong(long base, int index, long value) {
        Unsafe.putLongUnaligned(null, base + (long) index * Long.BYTES, value);
    }

    private static void assertLongsEqual(long expectedBase, long actualBase, int count, String msg) {
        for (int i = 0; i < count; i++) {
            long exp = Unsafe.getLongUnaligned(null, expectedBase + (long) i * Long.BYTES);
            long act = Unsafe.getLongUnaligned(null, actualBase + (long) i * Long.BYTES);
            assertEquals(exp, act, msg + " at index " + i);
        }
    }
}
