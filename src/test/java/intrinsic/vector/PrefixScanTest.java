package intrinsic.vector;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

public class PrefixScanTest {
    private static final int[] LENGTHS = {0, 1, 2, 3, 4, 7, 8, 9, 15, 16, 17, 63, 64, 65, 4097, 16385};

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void prefixSumI32MatchesScalarOutOfPlaceAndInPlace() {
        Random rng = new Random(101L);
        for (int n : LENGTHS) {
            int[] in = new int[Math.max(1, n)];
            for (int i = 0; i < n; i++) in[i] = rng.nextInt(200001) - 100000;
            int[] ref = javaPrefixSumI32(in, n);

            long inAddr = allocInts(in, n);
            long outAddr = Unsafe.allocateMemory((long) Math.max(1, n) * Integer.BYTES);
            try {
                IntrinsicInt8.prefixSumI32(inAddr, outAddr, n);
                assertArrayEquals(ref, readInts(outAddr, n), "i32 out-of-place n=" + n);
            } finally {
                Unsafe.freeMemory(inAddr);
                Unsafe.freeMemory(outAddr);
            }

            long inPlace = allocInts(in, n);
            try {
                IntrinsicInt8.prefixSumI32(inPlace, inPlace, n);
                assertArrayEquals(ref, readInts(inPlace, n), "i32 in-place n=" + n);
            } finally {
                Unsafe.freeMemory(inPlace);
            }
        }
    }

    @Test
    void prefixSumI64MatchesScalarOutOfPlaceAndInPlace() {
        Random rng = new Random(102L);
        for (int n : LENGTHS) {
            long[] in = new long[Math.max(1, n)];
            for (int i = 0; i < n; i++) in[i] = rng.nextLong() / 4;
            long[] ref = javaPrefixSumI64(in, n);

            long inAddr = allocLongs(in, n);
            long outAddr = Unsafe.allocateMemory((long) Math.max(1, n) * Long.BYTES);
            try {
                IntrinsicLong4.prefixSumI64(inAddr, outAddr, n);
                assertArrayEquals(ref, readLongs(outAddr, n), "i64 out-of-place n=" + n);
            } finally {
                Unsafe.freeMemory(inAddr);
                Unsafe.freeMemory(outAddr);
            }

            long inPlace = allocLongs(in, n);
            try {
                IntrinsicLong4.prefixSumI64(inPlace, inPlace, n);
                assertArrayEquals(ref, readLongs(inPlace, n), "i64 in-place n=" + n);
            } finally {
                Unsafe.freeMemory(inPlace);
            }
        }
    }

    @Test
    void prefixSumF32MatchesScalarOutOfPlaceAndInPlace() {
        Random rng = new Random(103L);
        for (int n : LENGTHS) {
            float[] in = new float[Math.max(1, n)];
            for (int i = 0; i < n; i++) in[i] = (rng.nextInt(2001) - 1000) / 10.0f;
            float[] ref = scalarPrefixSumF32Ref(in, n);

            long inAddr = allocFloats(in, n);
            long outAddr = Unsafe.allocateMemory((long) Math.max(1, n) * Float.BYTES);
            try {
                IntrinsicFloat8.prefixSumF32(inAddr, outAddr, n);
                assertFloatArraysEqual(ref, readFloats(outAddr, n), "f32 out-of-place n=" + n);
            } finally {
                Unsafe.freeMemory(inAddr);
                Unsafe.freeMemory(outAddr);
            }

            long inPlace = allocFloats(in, n);
            try {
                IntrinsicFloat8.prefixSumF32(inPlace, inPlace, n);
                assertFloatArraysEqual(ref, readFloats(inPlace, n), "f32 in-place n=" + n);
            } finally {
                Unsafe.freeMemory(inPlace);
            }
        }
    }

    @Test
    void prefixSumF64MatchesScalarOutOfPlaceAndInPlace() {
        Random rng = new Random(104L);
        for (int n : LENGTHS) {
            double[] in = new double[Math.max(1, n)];
            for (int i = 0; i < n; i++) in[i] = (rng.nextInt(2001) - 1000) / 10.0d;
            double[] ref = scalarPrefixSumF64Ref(in, n);

            long inAddr = allocDoubles(in, n);
            long outAddr = Unsafe.allocateMemory((long) Math.max(1, n) * Double.BYTES);
            try {
                IntrinsicDouble4.prefixSumF64(inAddr, outAddr, n);
                assertDoubleArraysEqual(ref, readDoubles(outAddr, n), "f64 out-of-place n=" + n);
            } finally {
                Unsafe.freeMemory(inAddr);
                Unsafe.freeMemory(outAddr);
            }

            long inPlace = allocDoubles(in, n);
            try {
                IntrinsicDouble4.prefixSumF64(inPlace, inPlace, n);
                assertDoubleArraysEqual(ref, readDoubles(inPlace, n), "f64 in-place n=" + n);
            } finally {
                Unsafe.freeMemory(inPlace);
            }
        }
    }

    @Test
    void emaF32MatchesScalarOutOfPlaceAndInPlace() {
        Random rng = new Random(105L);
        float alpha = 0.2f;
        float init = 3.5f;
        for (int n : LENGTHS) {
            float[] in = new float[Math.max(1, n)];
            for (int i = 0; i < n; i++) in[i] = (rng.nextInt(2001) - 1000) / 7.0f;
            float[] ref = scalarEmaF32Ref(in, n, alpha, init);

            long inAddr = allocFloats(in, n);
            long outAddr = Unsafe.allocateMemory((long) Math.max(1, n) * Float.BYTES);
            try {
                IntrinsicFloat8.emaF32(inAddr, outAddr, n, alpha, init);
                assertFloatArraysEqual(ref, readFloats(outAddr, n), "ema f32 out-of-place n=" + n);
            } finally {
                Unsafe.freeMemory(inAddr);
                Unsafe.freeMemory(outAddr);
            }

            long inPlace = allocFloats(in, n);
            try {
                IntrinsicFloat8.emaF32(inPlace, inPlace, n, alpha, init);
                assertFloatArraysEqual(ref, readFloats(inPlace, n), "ema f32 in-place n=" + n);
            } finally {
                Unsafe.freeMemory(inPlace);
            }
        }
    }

    @Test
    void emaF64MatchesScalarOutOfPlaceAndInPlace() {
        Random rng = new Random(106L);
        double alpha = 0.15d;
        double init = -2.25d;
        for (int n : LENGTHS) {
            double[] in = new double[Math.max(1, n)];
            for (int i = 0; i < n; i++) in[i] = (rng.nextInt(2001) - 1000) / 7.0d;
            double[] ref = scalarEmaF64Ref(in, n, alpha, init);

            long inAddr = allocDoubles(in, n);
            long outAddr = Unsafe.allocateMemory((long) Math.max(1, n) * Double.BYTES);
            try {
                IntrinsicDouble4.emaF64(inAddr, outAddr, n, alpha, init);
                assertDoubleArraysEqual(ref, readDoubles(outAddr, n), "ema f64 out-of-place n=" + n);
            } finally {
                Unsafe.freeMemory(inAddr);
                Unsafe.freeMemory(outAddr);
            }

            long inPlace = allocDoubles(in, n);
            try {
                IntrinsicDouble4.emaF64(inPlace, inPlace, n, alpha, init);
                assertDoubleArraysEqual(ref, readDoubles(inPlace, n), "ema f64 in-place n=" + n);
            } finally {
                Unsafe.freeMemory(inPlace);
            }
        }
    }

    private static int[] javaPrefixSumI32(int[] in, int n) {
        int[] out = new int[n];
        int carry = 0;
        for (int i = 0; i < n; i++) {
            carry += in[i];
            out[i] = carry;
        }
        return out;
    }

    private static long[] javaPrefixSumI64(long[] in, int n) {
        long[] out = new long[n];
        long carry = 0L;
        for (int i = 0; i < n; i++) {
            carry += in[i];
            out[i] = carry;
        }
        return out;
    }

    private static float[] scalarPrefixSumF32Ref(float[] in, int n) {
        long inAddr = allocFloats(in, n);
        long outAddr = Unsafe.allocateMemory((long) Math.max(1, n) * Float.BYTES);
        try {
            IntrinsicFloat8.scalarPrefixSumF32(inAddr, outAddr, n);
            return readFloats(outAddr, n);
        } finally {
            Unsafe.freeMemory(inAddr);
            Unsafe.freeMemory(outAddr);
        }
    }

    private static double[] scalarPrefixSumF64Ref(double[] in, int n) {
        long inAddr = allocDoubles(in, n);
        long outAddr = Unsafe.allocateMemory((long) Math.max(1, n) * Double.BYTES);
        try {
            IntrinsicDouble4.scalarPrefixSumF64(inAddr, outAddr, n);
            return readDoubles(outAddr, n);
        } finally {
            Unsafe.freeMemory(inAddr);
            Unsafe.freeMemory(outAddr);
        }
    }

    private static float[] scalarEmaF32Ref(float[] in, int n, float alpha, float init) {
        long inAddr = allocFloats(in, n);
        long outAddr = Unsafe.allocateMemory((long) Math.max(1, n) * Float.BYTES);
        try {
            IntrinsicFloat8.scalarEmaF32(inAddr, outAddr, n, alpha, init);
            return readFloats(outAddr, n);
        } finally {
            Unsafe.freeMemory(inAddr);
            Unsafe.freeMemory(outAddr);
        }
    }

    private static double[] scalarEmaF64Ref(double[] in, int n, double alpha, double init) {
        long inAddr = allocDoubles(in, n);
        long outAddr = Unsafe.allocateMemory((long) Math.max(1, n) * Double.BYTES);
        try {
            IntrinsicDouble4.scalarEmaF64(inAddr, outAddr, n, alpha, init);
            return readDoubles(outAddr, n);
        } finally {
            Unsafe.freeMemory(inAddr);
            Unsafe.freeMemory(outAddr);
        }
    }

    private static long allocInts(int[] values, int n) {
        long addr = Unsafe.allocateMemory((long) Math.max(1, n) * Integer.BYTES);
        for (int i = 0; i < n; i++) {
            Unsafe.putIntUnaligned(null, addr + (long) i * Integer.BYTES, values[i]);
        }
        return addr;
    }

    private static long allocLongs(long[] values, int n) {
        long addr = Unsafe.allocateMemory((long) Math.max(1, n) * Long.BYTES);
        for (int i = 0; i < n; i++) {
            Unsafe.putLongUnaligned(null, addr + (long) i * Long.BYTES, values[i]);
        }
        return addr;
    }

    private static long allocFloats(float[] values, int n) {
        long addr = Unsafe.allocateMemory((long) Math.max(1, n) * Float.BYTES);
        for (int i = 0; i < n; i++) {
            Unsafe.putIntUnaligned(null, addr + (long) i * Float.BYTES, Float.floatToRawIntBits(values[i]));
        }
        return addr;
    }

    private static long allocDoubles(double[] values, int n) {
        long addr = Unsafe.allocateMemory((long) Math.max(1, n) * Double.BYTES);
        for (int i = 0; i < n; i++) {
            Unsafe.putLongUnaligned(null, addr + (long) i * Double.BYTES, Double.doubleToRawLongBits(values[i]));
        }
        return addr;
    }

    private static int[] readInts(long addr, int n) {
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            out[i] = Unsafe.getIntUnaligned(null, addr + (long) i * Integer.BYTES);
        }
        return out;
    }

    private static long[] readLongs(long addr, int n) {
        long[] out = new long[n];
        for (int i = 0; i < n; i++) {
            out[i] = Unsafe.getLongUnaligned(null, addr + (long) i * Long.BYTES);
        }
        return out;
    }

    private static float[] readFloats(long addr, int n) {
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            out[i] = Float.intBitsToFloat(Unsafe.getIntUnaligned(null, addr + (long) i * Float.BYTES));
        }
        return out;
    }

    private static double[] readDoubles(long addr, int n) {
        double[] out = new double[n];
        for (int i = 0; i < n; i++) {
            out[i] = Double.longBitsToDouble(Unsafe.getLongUnaligned(null, addr + (long) i * Double.BYTES));
        }
        return out;
    }

    private static void assertFloatArraysEqual(float[] expected, float[] actual, String msg) {
        assertEquals(expected.length, actual.length, msg + " length");
        for (int i = 0; i < expected.length; i++) {
            assertEquals(Float.floatToRawIntBits(expected[i]), Float.floatToRawIntBits(actual[i]), msg + " idx=" + i);
        }
    }

    private static void assertDoubleArraysEqual(double[] expected, double[] actual, String msg) {
        assertEquals(expected.length, actual.length, msg + " length");
        for (int i = 0; i < expected.length; i++) {
            assertEquals(Double.doubleToRawLongBits(expected[i]), Double.doubleToRawLongBits(actual[i]), msg + " idx=" + i);
        }
    }
}
