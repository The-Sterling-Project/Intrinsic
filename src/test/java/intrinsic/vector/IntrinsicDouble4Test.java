package intrinsic.vector;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class IntrinsicDouble4Test {
    private static final int[] EDGE_LENGTHS = {0, 1, 2, 3, 4, 5, 7, 8, 9, 15, 16, 17, 33, 65, 128};
    private static final int GUARD_BYTES = 64;

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void initializesWithoutError() {
        assertNull(IntrinsicDouble4.initializationError(),
                () -> "IntrinsicDouble4 init failed: " + IntrinsicDouble4.initializationError());
        assertTrue(IntrinsicDouble4.isVectorSupportAvailable());
    }

    @Test
    void allOpsMatchScalarAcrossEdgeLengths() {
        Random rng = new Random(2026L);
        for (int n : EDGE_LENGTHS) {
            long dataBytes = (long) n * Double.BYTES;
            long alloc = dataBytes + GUARD_BYTES;
            long a = Unsafe.allocateMemory(alloc);
            long b = Unsafe.allocateMemory(alloc);
            long c = Unsafe.allocateMemory(alloc);
            long outVec = Unsafe.allocateMemory(alloc);
            long outRef = Unsafe.allocateMemory(alloc);
            try {
                for (int i = 0; i < n; i++) {
                    double va = (rng.nextDouble() - 0.5) * 200.0;
                    double vb = (rng.nextDouble() - 0.5) * 200.0;
                    if (Math.abs(vb) < 1e-6) vb = 1.25;
                    double vc = (rng.nextDouble() - 0.5) * 200.0;
                    putDouble(a, i, va);
                    putDouble(b, i, vb);
                    putDouble(c, i, vc);
                }
                for (int g = n; g < n + GUARD_BYTES / Double.BYTES; g++) {
                    putDouble(a, g, Double.NaN);
                    putDouble(b, g, Double.NaN);
                    putDouble(c, g, Double.NaN);
                    putDouble(outVec, g, -999.0);
                    putDouble(outRef, g, -999.0);
                }

                IntrinsicDouble4.scalarAdd(a, b, outRef, n);
                IntrinsicDouble4.addLoop(a, b, outVec, n);
                assertDoublesBitEqual(outRef, outVec, n, "addLoop n=" + n);

                IntrinsicDouble4.scalarSub(a, b, outRef, n);
                IntrinsicDouble4.subLoop(a, b, outVec, n);
                assertDoublesBitEqual(outRef, outVec, n, "subLoop n=" + n);

                IntrinsicDouble4.scalarMul(a, b, outRef, n);
                IntrinsicDouble4.mulLoop(a, b, outVec, n);
                assertDoublesBitEqual(outRef, outVec, n, "mulLoop n=" + n);

                IntrinsicDouble4.scalarDiv(a, b, outRef, n);
                IntrinsicDouble4.divLoop(a, b, outVec, n);
                assertDoublesBitEqual(outRef, outVec, n, "divLoop n=" + n);

                IntrinsicDouble4.scalarMin(a, b, outRef, n);
                IntrinsicDouble4.minLoop(a, b, outVec, n);
                assertDoublesBitEqual(outRef, outVec, n, "minLoop n=" + n);

                IntrinsicDouble4.scalarMax(a, b, outRef, n);
                IntrinsicDouble4.maxLoop(a, b, outVec, n);
                assertDoublesBitEqual(outRef, outVec, n, "maxLoop n=" + n);

                IntrinsicDouble4.scalarFma(a, b, c, outRef, n);
                IntrinsicDouble4.fmaLoop(a, b, c, outVec, n);
                assertDoublesBitEqual(outRef, outVec, n, "fmaLoop n=" + n);

                double refSum = IntrinsicDouble4.scalarSum(a, n);
                double vecSum = IntrinsicDouble4.sum(a, n);
                assertClose(refSum, vecSum, "sum n=" + n);

                double refDot = IntrinsicDouble4.scalarDot(a, b, n);
                double vecDot = IntrinsicDouble4.dot(a, b, n);
                assertClose(refDot, vecDot, "dot n=" + n);

                for (int g = n; g < n + GUARD_BYTES / Double.BYTES; g++) {
                    assertEquals(Double.doubleToRawLongBits(-999.0),
                            Unsafe.getLongUnaligned(null, outVec + (long) g * Double.BYTES),
                            "guard byte overwritten for n=" + n);
                }
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
                Unsafe.freeMemory(c);
                Unsafe.freeMemory(outVec);
                Unsafe.freeMemory(outRef);
            }
        }
    }

    @Test
    void handlesSpecialIeee754Values() {
        double[] lhs = {
                -0.0, +0.0, -0.0, +0.0,
                Double.NaN, 1.0, Double.NaN, Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, Double.MIN_VALUE, -Double.MIN_VALUE,
                Double.MIN_NORMAL, 1e150, -1e150, 0.0
        };
        double[] rhs = {
                +0.0, -0.0, -0.0, +0.0,
                1.0, Double.NaN, Double.NaN, Double.NEGATIVE_INFINITY,
                Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, 0.0, 0.0,
                2.0, 1e150, 1e150, 0.0
        };
        int n = lhs.length;
        long bytes = (long) n * Double.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long outVec = Unsafe.allocateMemory(bytes);
        long outRef = Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < n; i++) {
                putDouble(a, i, lhs[i]);
                putDouble(b, i, rhs[i]);
            }

            IntrinsicDouble4.scalarMin(a, b, outRef, n);
            IntrinsicDouble4.minLoop(a, b, outVec, n);
            assertDoublesBitEqual(outRef, outVec, n, "minLoop special IEEE-754");

            IntrinsicDouble4.scalarMax(a, b, outRef, n);
            IntrinsicDouble4.maxLoop(a, b, outVec, n);
            assertDoublesBitEqual(outRef, outVec, n, "maxLoop special IEEE-754");

            IntrinsicDouble4.scalarDiv(a, b, outRef, n);
            IntrinsicDouble4.divLoop(a, b, outVec, n);
            assertDoublesBitEqual(outRef, outVec, n, "divLoop special IEEE-754");

            assertTrue(Double.isNaN(IntrinsicDouble4.sum(a, n)));
            assertTrue(Double.isNaN(IntrinsicDouble4.dot(a, b, n)));

            // Subnormal and large magnitude finite sum/dot (same-lane cancellation for 4-lane unroll-2)
            double[] finite = {Double.MIN_VALUE, Double.MIN_NORMAL, 1e150, 42.5, -Double.MIN_VALUE, -Double.MIN_NORMAL, -1e150, -0.0, 1.25};
            for (int i = 0; i < finite.length; i++) {
                putDouble(a, i, finite[i]);
                putDouble(b, i, i % 4 == 2 ? 1.0 : -1.0);
            }
            assertEquals(43.75, IntrinsicDouble4.sum(a, finite.length));
            assertEquals(-43.75, IntrinsicDouble4.dot(a, b, finite.length));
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
        long bytes = (long) maxLen * Double.BYTES + pad + GUARD_BYTES;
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
                    putDouble(pA, i, rng.nextDouble() * 50.0 - 25.0);
                    putDouble(pB, i, rng.nextDouble() * 50.0 + 1.0);
                }
                for (int n : new int[]{0, 1, 3, 4, 5, 8, 9, 17, 65}) {
                    IntrinsicDouble4.scalarAdd(pA, pB, pOutRef, n);
                    IntrinsicDouble4.addLoop(pA, pB, pOutVec, n);
                    assertDoublesBitEqual(pOutRef, pOutVec, n, "unaligned add off=" + off + " n=" + n);

                    IntrinsicDouble4.scalarDiv(pA, pB, pOutRef, n);
                    IntrinsicDouble4.divLoop(pA, pB, pOutVec, n);
                    assertDoublesBitEqual(pOutRef, pOutVec, n, "unaligned div off=" + off + " n=" + n);

                    assertClose(IntrinsicDouble4.scalarSum(pA, n), IntrinsicDouble4.sum(pA, n),
                            "unaligned sum off=" + off + " n=" + n);
                    assertClose(IntrinsicDouble4.scalarDot(pA, pB, n), IntrinsicDouble4.dot(pA, pB, n),
                            "unaligned dot off=" + off + " n=" + n);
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
        long bytes = (long) total * Double.BYTES;
        long vecBuf = Unsafe.allocateMemory(bytes);
        long refBuf = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long c = Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < total; i++) {
                double v = i + 1.5;
                putDouble(vecBuf, i, v);
                putDouble(refBuf, i, v);
                putDouble(b, i, 2.0);
                putDouble(c, i, -0.5);
            }

            // In-place output aliasing input
            IntrinsicDouble4.scalarAdd(refBuf, b, refBuf, n);
            IntrinsicDouble4.addLoop(vecBuf, b, vecBuf, n);
            assertDoublesBitEqual(refBuf, vecBuf, n, "in-place addLoop");

            // Shifted overlap: out = a + 8 bytes
            IntrinsicDouble4.scalarAdd(refBuf, b, refBuf + Double.BYTES, n);
            IntrinsicDouble4.addLoop(vecBuf, b, vecBuf + Double.BYTES, n);
            assertDoublesBitEqual(refBuf, vecBuf, total, "shifted overlap +8 addLoop");

            // Shifted overlap for FMA: out = a - 8 bytes
            IntrinsicDouble4.scalarFma(refBuf + Double.BYTES, b, c, refBuf, n);
            IntrinsicDouble4.fmaLoop(vecBuf + Double.BYTES, b, c, vecBuf, n);
            assertDoublesBitEqual(refBuf, vecBuf, total, "shifted overlap -8 fmaLoop");
        } finally {
            Unsafe.freeMemory(vecBuf);
            Unsafe.freeMemory(refBuf);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(c);
        }
    }

    private static void putDouble(long base, int index, double value) {
        Unsafe.putLongUnaligned(null, base + (long) index * Double.BYTES, Double.doubleToRawLongBits(value));
    }

    private static double getDouble(long base, int index) {
        return Double.longBitsToDouble(Unsafe.getLongUnaligned(null, base + (long) index * Double.BYTES));
    }

    private static void assertDoublesBitEqual(long expectedBase, long actualBase, int count, String msg) {
        for (int i = 0; i < count; i++) {
            long expBits = Unsafe.getLongUnaligned(null, expectedBase + (long) i * Double.BYTES);
            long actBits = Unsafe.getLongUnaligned(null, actualBase + (long) i * Double.BYTES);
            if (Double.isNaN(Double.longBitsToDouble(expBits)) && Double.isNaN(Double.longBitsToDouble(actBits))) {
                continue;
            }
            assertEquals(expBits, actBits, msg + " at index " + i);
        }
    }

    private static void assertClose(double expected, double actual, String msg) {
        if (Double.isNaN(expected) && Double.isNaN(actual)) return;
        if (expected == actual) return;
        double ulp = Math.max(1e-12, Math.abs(expected) * 1e-11);
        assertEquals(expected, actual, ulp, msg);
    }
}
