package intrinsic.vector;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class VectorKernelArithmeticTest {
    private static final int[] EDGE_LENGTHS = {0, 1, 3, 4, 7, 8, 9, 15, 16, 17, 33, 65, 128};
    private static final int GUARD_BYTES = 64;

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void initializesAllVectorClassesWithoutError() {
        assertNull(IntrinsicFloat8.initializationError());
        assertNull(IntrinsicDouble4.initializationError());
        assertNull(IntrinsicInt8.initializationError());
        assertTrue(IntrinsicFloat8.hasVectorizedDot());
        assertTrue(IntrinsicFloat8.hasVectorizedAxpy());
        assertTrue(IntrinsicFloat8.hasVectorizedScale());
        assertTrue(IntrinsicFloat8.hasVectorizedMinF32());
        assertTrue(IntrinsicFloat8.hasVectorizedMaxF32());
        assertTrue(IntrinsicDouble4.hasVectorizedAxpy());
        assertTrue(IntrinsicDouble4.hasVectorizedScale());
        assertTrue(IntrinsicInt8.hasVectorizedMinI32());
        assertTrue(IntrinsicInt8.hasVectorizedMaxI32());
    }

    @Test
    void float8DotAxpyScaleMinMaxMatchScalarAcrossEdgeLengths() {
        Random rng = new Random(20261L);
        float alpha = -2.375f;
        for (int n : EDGE_LENGTHS) {
            long bytes = (long) n * Float.BYTES;
            long alloc = bytes + GUARD_BYTES;
            long a = Unsafe.allocateMemory(alloc);
            long b = Unsafe.allocateMemory(alloc);
            long outVec = Unsafe.allocateMemory(alloc);
            long outRef = Unsafe.allocateMemory(alloc);
            try {
                for (int i = 0; i < n; i++) {
                    putFloat(a, i, (rng.nextFloat() - 0.5f) * 100.0f);
                    putFloat(b, i, (rng.nextFloat() - 0.5f) * 100.0f);
                }
                for (int g = n; g < n + GUARD_BYTES / Float.BYTES; g++) {
                    putFloat(a, g, Float.NaN);
                    putFloat(b, g, Float.NaN);
                    putFloat(outVec, g, -777.0f);
                    putFloat(outRef, g, -777.0f);
                }

                float refDot = IntrinsicFloat8.scalarDotF32(a, b, n);
                float vecDot = IntrinsicFloat8.dotF32(a, b, n);
                assertCloseF(refDot, vecDot, "dotF32 n=" + n);

                IntrinsicFloat8.scalarAxpy(alpha, a, b, outRef, n);
                IntrinsicFloat8.axpyLoop(alpha, a, b, outVec, n);
                assertFloatsBitEqual(outRef, outVec, n, "axpyF32 n=" + n);

                IntrinsicFloat8.scalarScale(alpha, a, outRef, n);
                IntrinsicFloat8.scaleLoop(alpha, a, outVec, n);
                assertFloatsBitEqual(outRef, outVec, n, "scaleF32 n=" + n);

                assertEquals(Float.floatToRawIntBits(IntrinsicFloat8.scalarMinF32(a, n)),
                        Float.floatToRawIntBits(IntrinsicFloat8.minF32(a, n)), "minF32 n=" + n);
                assertEquals(Float.floatToRawIntBits(IntrinsicFloat8.scalarMaxF32(a, n)),
                        Float.floatToRawIntBits(IntrinsicFloat8.maxF32(a, n)), "maxF32 n=" + n);

                for (int g = n; g < n + GUARD_BYTES / Float.BYTES; g++) {
                    assertEquals(Float.floatToRawIntBits(-777.0f),
                            Unsafe.getIntUnaligned(null, outVec + (long) g * Float.BYTES),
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
    void float8MinMaxHandleSpecialIeee754Values() {
        assertEquals(Float.POSITIVE_INFINITY, IntrinsicFloat8.minF32(0L, 0));
        assertEquals(Float.NEGATIVE_INFINITY, IntrinsicFloat8.maxF32(0L, 0));

        float[] signedZero = {+0.0f, -0.0f, +0.0f, +0.0f, +0.0f, +0.0f, +0.0f, +0.0f, +0.0f};
        checkFloatMinMax(signedZero, "signedZero");

        float[] withNegZeroMax = {-0.0f, -0.0f, -0.0f, -0.0f, +0.0f, -0.0f, -0.0f, -0.0f, -0.0f};
        checkFloatMinMax(withNegZeroMax, "withNegZeroMax");

        float[] withNanMain = {1.0f, -2.0f, 3.0f, Float.NaN, 5.0f, -6.0f, 7.0f, 8.0f, 9.0f, 10.0f,
                11.0f, 12.0f, 13.0f, 14.0f, 15.0f, 16.0f, 17.0f};
        checkFloatMinMax(withNanMain, "withNanMain");

        float[] withNanTail = {1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f, 7.0f, 8.0f, Float.NaN};
        checkFloatMinMax(withNanTail, "withNanTail");

        float[] withInfs = {1.0f, Float.NEGATIVE_INFINITY, 3.0f, 4.0f, Float.POSITIVE_INFINITY, -2.0f, 0.0f, 5.0f, 6.0f};
        checkFloatMinMax(withInfs, "withInfs");
    }

    @Test
    void float8AndDouble4UnalignedAndInPlace() {
        Random rng = new Random(99L);
        int n = 33;
        int pad = 3;
        long bytesF = (long) n * Float.BYTES + pad;
        long aF = Unsafe.allocateMemory(bytesF);
        long bF = Unsafe.allocateMemory(bytesF);
        long oF = Unsafe.allocateMemory(bytesF);
        long rF = Unsafe.allocateMemory(bytesF);
        try {
            long pa = aF + pad;
            long pb = bF + pad;
            long po = oF + pad;
            long pr = rF + pad;
            for (int i = 0; i < n; i++) {
                putFloat(pa, i, rng.nextFloat() * 20.0f - 10.0f);
                putFloat(pb, i, rng.nextFloat() * 20.0f - 10.0f);
            }
            assertCloseF(IntrinsicFloat8.scalarDotF32(pa, pb, n), IntrinsicFloat8.dotF32(pa, pb, n), "unaligned dotF32");
            IntrinsicFloat8.scalarAxpy(1.5f, pa, pb, pr, n);
            IntrinsicFloat8.axpyLoop(1.5f, pa, pb, po, n);
            assertFloatsBitEqual(pr, po, n, "unaligned axpyF32");

            IntrinsicFloat8.scalarScale(-3.0f, pa, pr, n);
            IntrinsicFloat8.scaleLoop(-3.0f, pa, po, n);
            assertFloatsBitEqual(pr, po, n, "unaligned scaleF32");

            IntrinsicFloat8.scalarScale(2.0f, pa, pa, n);
            IntrinsicFloat8.scaleLoop(2.0f, pb, pb, n);
            assertEquals(Float.floatToRawIntBits(IntrinsicFloat8.scalarMinF32(pa, n)),
                    Float.floatToRawIntBits(IntrinsicFloat8.minF32(pa, n)), "unaligned minF32");
            assertEquals(Float.floatToRawIntBits(IntrinsicFloat8.scalarMaxF32(pa, n)),
                    Float.floatToRawIntBits(IntrinsicFloat8.maxF32(pa, n)), "unaligned maxF32");
        } finally {
            Unsafe.freeMemory(aF);
            Unsafe.freeMemory(bF);
            Unsafe.freeMemory(oF);
            Unsafe.freeMemory(rF);
        }

        long bytesD = (long) n * Double.BYTES + pad;
        long aD = Unsafe.allocateMemory(bytesD);
        long bD = Unsafe.allocateMemory(bytesD);
        long oD = Unsafe.allocateMemory(bytesD);
        long rD = Unsafe.allocateMemory(bytesD);
        try {
            long pa = aD + pad;
            long pb = bD + pad;
            long po = oD + pad;
            long pr = rD + pad;
            for (int i = 0; i < n; i++) {
                putDouble(pa, i, rng.nextDouble() * 50.0 - 25.0);
                putDouble(pb, i, rng.nextDouble() * 50.0 - 25.0);
            }
            for (int len : EDGE_LENGTHS) {
                if (len > n) continue;
                IntrinsicDouble4.scalarAxpy(2.25, pa, pb, pr, len);
                IntrinsicDouble4.axpyLoop(2.25, pa, pb, po, len);
                assertDoublesBitEqual(pr, po, len, "unaligned axpyF64 len=" + len);

                IntrinsicDouble4.scalarScale(-0.75, pa, pr, len);
                IntrinsicDouble4.scaleLoop(-0.75, pa, po, len);
                assertDoublesBitEqual(pr, po, len, "unaligned scaleF64 len=" + len);
            }
        } finally {
            Unsafe.freeMemory(aD);
            Unsafe.freeMemory(bD);
            Unsafe.freeMemory(oD);
            Unsafe.freeMemory(rD);
        }
    }

    @Test
    void int8MinMaxI32AcrossEdgeLengthsAndExtremes() {
        assertEquals(Integer.MAX_VALUE, IntrinsicInt8.minI32(0L, 0));
        assertEquals(Integer.MIN_VALUE, IntrinsicInt8.maxI32(0L, 0));

        Random rng = new Random(31415L);
        for (int n : EDGE_LENGTHS) {
            long alloc = (long) n * Integer.BYTES + GUARD_BYTES;
            long a = Unsafe.allocateMemory(alloc);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putIntUnaligned(null, a + (long) i * Integer.BYTES, rng.nextInt());
                }
                for (int g = n; g < n + GUARD_BYTES / Integer.BYTES; g++) {
                    Unsafe.putIntUnaligned(null, a + (long) g * Integer.BYTES, g % 2 == 0 ? Integer.MIN_VALUE : Integer.MAX_VALUE);
                }
                assertEquals(IntrinsicInt8.scalarMinI32(a, n), IntrinsicInt8.minI32(a, n), "minI32 n=" + n);
                assertEquals(IntrinsicInt8.scalarMaxI32(a, n), IntrinsicInt8.maxI32(a, n), "maxI32 n=" + n);
            } finally {
                Unsafe.freeMemory(a);
            }
        }

        int[] extremes = {0, 42, Integer.MAX_VALUE, -1, 7, 99, -55, 12, Integer.MIN_VALUE, 3, -9, 100};
        long buf = Unsafe.allocateMemory((long) extremes.length * Integer.BYTES + 3);
        try {
            long p = buf + 3;
            for (int i = 0; i < extremes.length; i++) {
                Unsafe.putIntUnaligned(null, p + (long) i * Integer.BYTES, extremes[i]);
            }
            assertEquals(Integer.MIN_VALUE, IntrinsicInt8.minI32(p, extremes.length));
            assertEquals(Integer.MAX_VALUE, IntrinsicInt8.maxI32(p, extremes.length));
        } finally {
            Unsafe.freeMemory(buf);
        }
    }

    @Test
    void requantizeHandlesExtremeShiftsAndOverflow() {
        // Directional overlap: safe when out <= in or disjoint, hazard when in < out < in + bytes
        assertTrue(!VectorKernelGenerator.overlaps(100L, 108L, 16L));
        assertTrue(VectorKernelGenerator.overlaps(108L, 100L, 16L));
        assertTrue(!VectorKernelGenerator.overlaps(100L, 100L, 16L));
        assertTrue(!VectorKernelGenerator.overlaps(100L, 116L, 16L));

        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> VectorKernelGenerator.requantize(1, 0, 1, -1, -128, 127));
        assertEquals(0, VectorKernelGenerator.requantize(12345, 0, 100, 63, -128, 127));
        // For any signed 64-bit product, 0 <= prod + 2^63 < 2^64, so rounded floor-shift by 64 is 0.
        assertEquals(0, VectorKernelGenerator.requantize(-12345, 0, 100, 64, -128, 127));
        assertEquals(127, VectorKernelGenerator.requantize(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, 0, -128, 127));
        assertEquals(-128, VectorKernelGenerator.requantize(Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE, 0, -128, 127));
    }

    private static void checkFloatMinMax(float[] values, String label) {
        long buf = Unsafe.allocateMemory((long) values.length * Float.BYTES);
        try {
            for (int i = 0; i < values.length; i++) {
                putFloat(buf, i, values[i]);
            }
            float refMin = IntrinsicFloat8.scalarMinF32(buf, values.length);
            float vecMin = IntrinsicFloat8.minF32(buf, values.length);
            float refMax = IntrinsicFloat8.scalarMaxF32(buf, values.length);
            float vecMax = IntrinsicFloat8.maxF32(buf, values.length);
            if (Float.isNaN(refMin)) {
                assertTrue(Float.isNaN(vecMin), label + " min expected NaN, got " + vecMin);
            } else {
                assertEquals(Float.floatToRawIntBits(refMin), Float.floatToRawIntBits(vecMin), label + " min");
            }
            if (Float.isNaN(refMax)) {
                assertTrue(Float.isNaN(vecMax), label + " max expected NaN, got " + vecMax);
            } else {
                assertEquals(Float.floatToRawIntBits(refMax), Float.floatToRawIntBits(vecMax), label + " max");
            }
        } finally {
            Unsafe.freeMemory(buf);
        }
    }

    private static void putFloat(long base, int idx, float val) {
        Unsafe.putIntUnaligned(null, base + (long) idx * Float.BYTES, Float.floatToRawIntBits(val));
    }

    private static void putDouble(long base, int idx, double val) {
        Unsafe.putLongUnaligned(null, base + (long) idx * Double.BYTES, Double.doubleToRawLongBits(val));
    }

    private static void assertFloatsBitEqual(long ref, long actual, int n, String msg) {
        for (int i = 0; i < n; i++) {
            int rb = Unsafe.getIntUnaligned(null, ref + (long) i * Float.BYTES);
            int ab = Unsafe.getIntUnaligned(null, actual + (long) i * Float.BYTES);
            assertEquals(rb, ab, msg + " at index " + i);
        }
    }

    private static void assertDoublesBitEqual(long ref, long actual, int n, String msg) {
        for (int i = 0; i < n; i++) {
            long rb = Unsafe.getLongUnaligned(null, ref + (long) i * Double.BYTES);
            long ab = Unsafe.getLongUnaligned(null, actual + (long) i * Double.BYTES);
            assertEquals(rb, ab, msg + " at index " + i);
        }
    }

    private static void assertCloseF(float expected, float actual, String msg) {
        float tol = Math.max(1e-3f, Math.abs(expected) * 1e-4f);
        assertEquals(expected, actual, tol, msg);
    }
}
