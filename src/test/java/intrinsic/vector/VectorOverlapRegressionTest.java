package intrinsic.vector;

import intrinsic.internal.misc.Unsafe;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class VectorOverlapRegressionTest {

    private static final int LEN = 37;

    @Test
    void float8LoopsMatchSequentialSemanticsOnForwardOverlap() {
        long bytes = (long) (LEN + 8) * 4L;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long c = Unsafe.allocateMemory(bytes);
        long ref = Unsafe.allocateMemory(bytes);
        long buf = Unsafe.allocateMemory(bytes);
        long bufB = Unsafe.allocateMemory(bytes);
        long bufC = Unsafe.allocateMemory(bytes);
        try {
            fillFloat(a, LEN + 8, 1.5f, 0.25f);
            fillFloat(b, LEN + 8, -2.0f, 0.5f);
            fillFloat(c, LEN + 8, 3.0f, -0.125f);

            // addLoop forward overlap: out = buf + 4
            Unsafe.copyMemory(a, ref, bytes);
            Unsafe.copyMemory(a, buf, bytes);
            for (int i = 0; i < LEN; i++) {
                float va = Float.intBitsToFloat(Unsafe.getInt(ref + (long) i * 4L));
                float vb = Float.intBitsToFloat(Unsafe.getInt(b + (long) i * 4L));
                Unsafe.putInt(ref + (long) (i + 1) * 4L, Float.floatToRawIntBits(va + vb));
            }
            IntrinsicFloat8.addLoop(buf, b, buf + 4L, LEN);
            assertFloatEquals(ref + 4L, buf + 4L, LEN, "float8 addLoop forward");

            // subLoop forward overlap
            Unsafe.copyMemory(a, ref, bytes);
            Unsafe.copyMemory(a, buf, bytes);
            for (int i = 0; i < LEN; i++) {
                float va = Float.intBitsToFloat(Unsafe.getInt(ref + (long) i * 4L));
                float vb = Float.intBitsToFloat(Unsafe.getInt(b + (long) i * 4L));
                Unsafe.putInt(ref + (long) (i + 1) * 4L, Float.floatToRawIntBits(va - vb));
            }
            IntrinsicFloat8.subLoop(buf, b, buf + 4L, LEN);
            assertFloatEquals(ref + 4L, buf + 4L, LEN, "float8 subLoop forward");

            // mulLoop forward overlap
            Unsafe.copyMemory(a, ref, bytes);
            Unsafe.copyMemory(a, buf, bytes);
            for (int i = 0; i < LEN; i++) {
                float va = Float.intBitsToFloat(Unsafe.getInt(ref + (long) i * 4L));
                float vb = Float.intBitsToFloat(Unsafe.getInt(b + (long) i * 4L));
                Unsafe.putInt(ref + (long) (i + 1) * 4L, Float.floatToRawIntBits(va * vb));
            }
            IntrinsicFloat8.mulLoop(buf, b, buf + 4L, LEN);
            assertFloatEquals(ref + 4L, buf + 4L, LEN, "float8 mulLoop forward");

            // fmaLoop forward overlap on 3rd operand
            Unsafe.copyMemory(c, ref, bytes);
            Unsafe.copyMemory(c, bufC, bytes);
            for (int i = 0; i < LEN; i++) {
                float va = Float.intBitsToFloat(Unsafe.getInt(a + (long) i * 4L));
                float vb = Float.intBitsToFloat(Unsafe.getInt(b + (long) i * 4L));
                float vc = Float.intBitsToFloat(Unsafe.getInt(ref + (long) i * 4L));
                Unsafe.putInt(ref + (long) (i + 1) * 4L, Float.floatToRawIntBits(Math.fma(va, vb, vc)));
            }
            IntrinsicFloat8.fmaLoop(a, b, bufC, bufC + 4L, LEN);
            assertFloatEquals(ref + 4L, bufC + 4L, LEN, "float8 fmaLoop forward");

            // axpyLoop forward overlap
            Unsafe.copyMemory(a, ref, bytes);
            Unsafe.copyMemory(a, buf, bytes);
            Unsafe.copyMemory(b, bufB, bytes);
            for (int i = 0; i < LEN; i++) {
                float vx = Float.intBitsToFloat(Unsafe.getInt(ref + (long) i * 4L));
                float vy = Float.intBitsToFloat(Unsafe.getInt(bufB + (long) i * 4L));
                Unsafe.putInt(ref + (long) (i + 1) * 4L, Float.floatToRawIntBits(2.5f * vx + vy));
            }
            IntrinsicFloat8.axpyLoop(2.5f, buf, bufB, buf + 4L, LEN);
            assertFloatEquals(ref + 4L, buf + 4L, LEN, "float8 axpyLoop forward");

            // scaleLoop forward overlap, backward overlap, and in-place
            Unsafe.copyMemory(a, ref, bytes);
            Unsafe.copyMemory(a, buf, bytes);
            for (int i = 0; i < LEN; i++) {
                float vx = Float.intBitsToFloat(Unsafe.getInt(ref + (long) i * 4L));
                Unsafe.putInt(ref + (long) (i + 1) * 4L, Float.floatToRawIntBits(3.0f * vx));
            }
            IntrinsicFloat8.scaleLoop(3.0f, buf, buf + 4L, LEN);
            assertFloatEquals(ref + 4L, buf + 4L, LEN, "float8 scaleLoop forward");

            Unsafe.copyMemory(a, buf, bytes);
            IntrinsicFloat8.scaleLoop(3.0f, buf + 4L, buf, LEN);
            IntrinsicFloat8.scaleLoop(3.0f, a + 4L, ref, LEN);
            assertFloatEquals(ref, buf, LEN, "float8 scaleLoop backward");

            Unsafe.copyMemory(a, buf, bytes);
            IntrinsicFloat8.scaleLoop(3.0f, buf, buf, LEN);
            IntrinsicFloat8.scaleLoop(3.0f, a, ref, LEN);
            assertFloatEquals(ref, buf, LEN, "float8 scaleLoop in-place");

            // prefixSumF32 & scalarPrefixSumF32 forward overlap
            Unsafe.copyMemory(a, ref, bytes);
            float pCarry = 0.0f;
            for (int i = 0; i < LEN; i++) {
                pCarry += Float.intBitsToFloat(Unsafe.getInt(ref + (long) i * 4L));
                Unsafe.putInt(ref + (long) (i + 1) * 4L, Float.floatToRawIntBits(pCarry));
            }
            Unsafe.copyMemory(a, buf, bytes);
            IntrinsicFloat8.prefixSumF32(buf, buf + 4L, LEN);
            assertFloatEquals(ref + 4L, buf + 4L, LEN, "float8 prefixSumF32 forward");

            Unsafe.copyMemory(a, buf, bytes);
            IntrinsicFloat8.scalarPrefixSumF32(buf, buf + 4L, LEN);
            assertFloatEquals(ref + 4L, buf + 4L, LEN, "float8 scalarPrefixSumF32 forward");

            // emaF32 & scalarEmaF32 forward overlap
            Unsafe.copyMemory(a, ref, bytes);
            float eAlpha = 0.3f;
            float eBeta = 1.0f - eAlpha;
            float eCarry = 1.0f;
            for (int i = 0; i < LEN; i++) {
                float vx = Float.intBitsToFloat(Unsafe.getInt(ref + (long) i * 4L));
                eCarry = eAlpha * vx + eBeta * eCarry;
                Unsafe.putInt(ref + (long) (i + 1) * 4L, Float.floatToRawIntBits(eCarry));
            }
            Unsafe.copyMemory(a, buf, bytes);
            IntrinsicFloat8.emaF32(buf, buf + 4L, LEN, eAlpha, 1.0f);
            assertFloatEquals(ref + 4L, buf + 4L, LEN, "float8 emaF32 forward");

            Unsafe.copyMemory(a, buf, bytes);
            IntrinsicFloat8.scalarEmaF32(buf, buf + 4L, LEN, eAlpha, 1.0f);
            assertFloatEquals(ref + 4L, buf + 4L, LEN, "float8 scalarEmaF32 forward");
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(c);
            Unsafe.freeMemory(ref);
            Unsafe.freeMemory(buf);
            Unsafe.freeMemory(bufB);
            Unsafe.freeMemory(bufC);
        }
    }

    @Test
    void double4LoopsMatchSequentialSemanticsOnForwardOverlap() {
        long bytes = (long) (LEN + 4) * 8L;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long ref = Unsafe.allocateMemory(bytes);
        long buf = Unsafe.allocateMemory(bytes);
        try {
            fillDouble(a, LEN + 4, 2.0, 0.125);
            fillDouble(b, LEN + 4, 1.25, 0.25);

            Unsafe.copyMemory(a, ref, bytes);
            Unsafe.copyMemory(a, buf, bytes);
            IntrinsicDouble4.scalarAdd(ref, b, ref + 8L, LEN);
            IntrinsicDouble4.addLoop(buf, b, buf + 8L, LEN);
            assertDoubleEquals(ref + 8L, buf + 8L, LEN, "double4 addLoop forward");

            Unsafe.copyMemory(a, ref, bytes);
            Unsafe.copyMemory(a, buf, bytes);
            IntrinsicDouble4.scalarDiv(ref, b, ref + 8L, LEN);
            IntrinsicDouble4.divLoop(buf, b, buf + 8L, LEN);
            assertDoubleEquals(ref + 8L, buf + 8L, LEN, "double4 divLoop forward");

            Unsafe.copyMemory(a, ref, bytes);
            Unsafe.copyMemory(a, buf, bytes);
            IntrinsicDouble4.scalarScale(2.25, ref, ref + 8L, LEN);
            IntrinsicDouble4.scaleLoop(2.25, buf, buf + 8L, LEN);
            assertDoubleEquals(ref + 8L, buf + 8L, LEN, "double4 scaleLoop forward");

            Unsafe.copyMemory(a, ref, bytes);
            double pCarry = 0.0;
            for (int i = 0; i < LEN; i++) {
                pCarry += Double.longBitsToDouble(Unsafe.getLong(ref + (long) i * 8L));
                Unsafe.putLong(ref + (long) (i + 1) * 8L, Double.doubleToRawLongBits(pCarry));
            }
            Unsafe.copyMemory(a, buf, bytes);
            IntrinsicDouble4.prefixSumF64(buf, buf + 8L, LEN);
            assertDoubleEquals(ref + 8L, buf + 8L, LEN, "double4 prefixSumF64 forward");

            Unsafe.copyMemory(a, buf, bytes);
            IntrinsicDouble4.scalarPrefixSumF64(buf, buf + 8L, LEN);
            assertDoubleEquals(ref + 8L, buf + 8L, LEN, "double4 scalarPrefixSumF64 forward");

            Unsafe.copyMemory(a, ref, bytes);
            double eAlpha = 0.2;
            double eBeta = 1.0 - eAlpha;
            double eCarry = 0.5;
            for (int i = 0; i < LEN; i++) {
                double vx = Double.longBitsToDouble(Unsafe.getLong(ref + (long) i * 8L));
                eCarry = eAlpha * vx + eBeta * eCarry;
                Unsafe.putLong(ref + (long) (i + 1) * 8L, Double.doubleToRawLongBits(eCarry));
            }
            Unsafe.copyMemory(a, buf, bytes);
            IntrinsicDouble4.emaF64(buf, buf + 8L, LEN, eAlpha, 0.5);
            assertDoubleEquals(ref + 8L, buf + 8L, LEN, "double4 emaF64 forward");

            Unsafe.copyMemory(a, buf, bytes);
            IntrinsicDouble4.scalarEmaF64(buf, buf + 8L, LEN, eAlpha, 0.5);
            assertDoubleEquals(ref + 8L, buf + 8L, LEN, "double4 scalarEmaF64 forward");
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(ref);
            Unsafe.freeMemory(buf);
        }
    }

    @Test
    void int8Int16Long4LoopsMatchSequentialSemanticsOnForwardOverlap() {
        long i32Bytes = (long) (LEN + 4) * 4L;
        long a32 = Unsafe.allocateMemory(i32Bytes);
        long b32 = Unsafe.allocateMemory(i32Bytes);
        long ref32 = Unsafe.allocateMemory(i32Bytes);
        long buf32 = Unsafe.allocateMemory(i32Bytes);

        long i16Bytes = (long) (LEN + 4) * 2L;
        long a16 = Unsafe.allocateMemory(i16Bytes);
        long b16 = Unsafe.allocateMemory(i16Bytes);
        long ref16 = Unsafe.allocateMemory(i16Bytes);
        long buf16 = Unsafe.allocateMemory(i16Bytes);

        long i64Bytes = (long) (LEN + 4) * 8L;
        long a64 = Unsafe.allocateMemory(i64Bytes);
        long b64 = Unsafe.allocateMemory(i64Bytes);
        long ref64 = Unsafe.allocateMemory(i64Bytes);
        long buf64 = Unsafe.allocateMemory(i64Bytes);
        try {
            for (int i = 0; i < LEN + 4; i++) {
                Unsafe.putInt(a32 + (long) i * 4L, i * 3 + 1);
                Unsafe.putInt(b32 + (long) i * 4L, i * 5 - 7);
                Unsafe.putShort(a16 + (long) i * 2L, (short) (i * 7 + 3));
                Unsafe.putShort(b16 + (long) i * 2L, (short) (i * 11 - 5));
                Unsafe.putLong(a64 + (long) i * 8L, i * 17L + 1L);
                Unsafe.putLong(b64 + (long) i * 8L, i * 23L - 9L);
            }

            Unsafe.copyMemory(a32, ref32, i32Bytes);
            Unsafe.copyMemory(a32, buf32, i32Bytes);
            IntrinsicInt8.scalarAddI32(ref32, b32, ref32 + 4L, LEN);
            IntrinsicInt8.addI32Loop(buf32, b32, buf32 + 4L, LEN);
            assertIntEquals(ref32 + 4L, buf32 + 4L, LEN, "int8 addI32Loop forward");

            Unsafe.copyMemory(a32, ref32, i32Bytes);
            Unsafe.copyMemory(a32, buf32, i32Bytes);
            IntrinsicInt8.scalarPrefixSumI32(ref32, ref32 + 4L, LEN);
            IntrinsicInt8.prefixSumI32(buf32, buf32 + 4L, LEN);
            assertIntEquals(ref32 + 4L, buf32 + 4L, LEN, "int8 prefixSumI32 forward");

            Unsafe.copyMemory(a16, ref16, i16Bytes);
            Unsafe.copyMemory(a16, buf16, i16Bytes);
            IntrinsicInt16.scalarAddI16(ref16, b16, ref16 + 2L, LEN);
            IntrinsicInt16.addI16Loop(buf16, b16, buf16 + 2L, LEN);
            assertShortEquals(ref16 + 2L, buf16 + 2L, LEN, "int16 addI16Loop forward");

            Unsafe.copyMemory(a16, ref16, i16Bytes);
            Unsafe.copyMemory(a16, buf16, i16Bytes);
            IntrinsicInt16.scalarXorI16(ref16, b16, ref16 + 2L, LEN);
            IntrinsicInt16.xorI16Loop(buf16, b16, buf16 + 2L, LEN);
            assertShortEquals(ref16 + 2L, buf16 + 2L, LEN, "int16 xorI16Loop forward");

            Unsafe.copyMemory(a64, ref64, i64Bytes);
            Unsafe.copyMemory(a64, buf64, i64Bytes);
            IntrinsicLong4.scalarAddI64(ref64, b64, ref64 + 8L, LEN);
            IntrinsicLong4.addI64Loop(buf64, b64, buf64 + 8L, LEN);
            assertLongEquals(ref64 + 8L, buf64 + 8L, LEN, "long4 addI64Loop forward");

            Unsafe.copyMemory(a64, ref64, i64Bytes);
            Unsafe.copyMemory(a64, buf64, i64Bytes);
            IntrinsicLong4.scalarPrefixSumI64(ref64, ref64 + 8L, LEN);
            IntrinsicLong4.prefixSumI64(buf64, buf64 + 8L, LEN);
            assertLongEquals(ref64 + 8L, buf64 + 8L, LEN, "long4 prefixSumI64 forward");
        } finally {
            Unsafe.freeMemory(a32);
            Unsafe.freeMemory(b32);
            Unsafe.freeMemory(ref32);
            Unsafe.freeMemory(buf32);
            Unsafe.freeMemory(a16);
            Unsafe.freeMemory(b16);
            Unsafe.freeMemory(ref16);
            Unsafe.freeMemory(buf16);
            Unsafe.freeMemory(a64);
            Unsafe.freeMemory(b64);
            Unsafe.freeMemory(ref64);
            Unsafe.freeMemory(buf64);
        }
    }

    private static void fillFloat(long addr, int count, float start, float step) {
        for (int i = 0; i < count; i++) {
            Unsafe.putInt(addr + (long) i * 4L, Float.floatToRawIntBits(start + i * step));
        }
    }

    private static void fillDouble(long addr, int count, double start, double step) {
        for (int i = 0; i < count; i++) {
            Unsafe.putLong(addr + (long) i * 8L, Double.doubleToRawLongBits(start + i * step));
        }
    }

    private static void assertFloatEquals(long expected, long actual, int count, String label) {
        for (int i = 0; i < count; i++) {
            final int idx = i;
            int eb = Unsafe.getInt(expected + (long) i * 4L);
            int ab = Unsafe.getInt(actual + (long) i * 4L);
            assertEquals(eb, ab, () -> label + " mismatch at index " + idx);
        }
    }

    private static void assertDoubleEquals(long expected, long actual, int count, String label) {
        for (int i = 0; i < count; i++) {
            final int idx = i;
            long eb = Unsafe.getLong(expected + (long) i * 8L);
            long ab = Unsafe.getLong(actual + (long) i * 8L);
            assertEquals(eb, ab, () -> label + " mismatch at index " + idx);
        }
    }

    private static void assertIntEquals(long expected, long actual, int count, String label) {
        for (int i = 0; i < count; i++) {
            final int idx = i;
            int ev = Unsafe.getInt(expected + (long) i * 4L);
            int av = Unsafe.getInt(actual + (long) i * 4L);
            assertEquals(ev, av, () -> label + " mismatch at index " + idx);
        }
    }

    private static void assertShortEquals(long expected, long actual, int count, String label) {
        for (int i = 0; i < count; i++) {
            final int idx = i;
            short ev = Unsafe.getShort(expected + (long) i * 2L);
            short av = Unsafe.getShort(actual + (long) i * 2L);
            assertEquals(ev, av, () -> label + " mismatch at index " + idx);
        }
    }

    private static void assertLongEquals(long expected, long actual, int count, String label) {
        for (int i = 0; i < count; i++) {
            final int idx = i;
            long ev = Unsafe.getLong(expected + (long) i * 8L);
            long av = Unsafe.getLong(actual + (long) i * 8L);
            assertEquals(ev, av, () -> label + " mismatch at index " + idx);
        }
    }
}
