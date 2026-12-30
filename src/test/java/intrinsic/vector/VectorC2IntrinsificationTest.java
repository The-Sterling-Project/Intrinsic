package intrinsic.vector;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class VectorC2IntrinsificationTest {
    private static final int[] LENGTHS = {
            0, 1, 7, 8, 15, 16, 31, 32, 63, 64, 255, 256, 1024, 4095, 4096, 4097, 8192, 16384, 65536
    };
    private static final int WARMUP_ITERS = 30_000;
    private static final int MAX_LEN = 65_536;
    private static final int GUARD_BYTES = 128;

    private static volatile long sink;

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void int8DotProductsStayBitExactUnderC2() {
        long total = GUARD_BYTES + MAX_LEN + GUARD_BYTES;
        long aBase = allocGuard(total, (byte) 0x5A);
        long bBase = allocGuard(total, (byte) 0x3C);
        long a = aBase + GUARD_BYTES;
        long b = bBase + GUARD_BYTES;
        try {
            Random rng = new Random(0xC2_08L);
            for (int i = 0; i < MAX_LEN; i++) {
                Unsafe.putByte(null, a + i, (byte) rng.nextInt(256));
                Unsafe.putByte(null, b + i, (byte) rng.nextInt(256));
            }

            int acc = 0;
            for (int i = 0; i < WARMUP_ITERS; i++) {
                acc ^= IntrinsicInt8.dotI8I8(a, b, 4096);
                acc ^= IntrinsicInt8.dotU8I8(a, b, 4096);
            }
            sink = acc;

            for (int n : LENGTHS) {
                int refI8 = IntrinsicInt8.scalarDotI8I8(a, b, n);
                int gotI8 = IntrinsicInt8.dotI8I8(a, b, n);
                assertEquals(refI8, gotI8, "dotI8I8 mismatch under C2 for n=" + n);

                int refU8I8 = IntrinsicInt8.scalarDotU8I8(a, b, n);
                int gotU8I8 = IntrinsicInt8.dotU8I8(a, b, n);
                assertEquals(refU8I8, gotU8I8, "dotU8I8 mismatch under C2 for n=" + n);
            }
            assertGuardsIntact(aBase, GUARD_BYTES, MAX_LEN, (byte) 0x5A);
            assertGuardsIntact(bBase, GUARD_BYTES, MAX_LEN, (byte) 0x3C);
        } finally {
            Unsafe.freeMemory(aBase);
            Unsafe.freeMemory(bBase);
        }
    }

    @Test
    void float32ReductionsAndPrefixScanMatchUnderC2() {
        long bytes = (long) MAX_LEN * Float.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long out = Unsafe.allocateMemory(bytes);
        long ref = Unsafe.allocateMemory(bytes);
        try {
            Random rng = new Random(0xC2_32L);
            for (int i = 0; i < MAX_LEN; i++) {
                Unsafe.putIntUnaligned(null, a + (long) i * Float.BYTES,
                        Float.floatToRawIntBits((rng.nextFloat() - 0.5f) * 4.0f));
                Unsafe.putIntUnaligned(null, b + (long) i * Float.BYTES,
                        Float.floatToRawIntBits((rng.nextFloat() - 0.5f) * 4.0f));
            }

            float acc = 0.0f;
            for (int i = 0; i < WARMUP_ITERS; i++) {
                acc += IntrinsicFloat8.dotF32(a, b, 1024);
                acc += IntrinsicFloat8.sum(a, 1024);
                if (i < 5_000) {
                    IntrinsicFloat8.prefixSumF32(a, out, 1024);
                    acc += Float.intBitsToFloat(Unsafe.getIntUnaligned(null, out + 1023L * Float.BYTES));
                }
            }
            sink = Float.floatToRawIntBits(acc);

            for (int n : LENGTHS) {
                float refDot = IntrinsicFloat8.scalarDotF32(a, b, n);
                float gotDot = IntrinsicFloat8.dotF32(a, b, n);
                assertNear(refDot, gotDot, 1e-2f, "dotF32 mismatch under C2 for n=" + n);

                float refSum = IntrinsicFloat8.scalarSum(a, n);
                float gotSum = IntrinsicFloat8.sum(a, n);
                assertNear(refSum, gotSum, 1e-2f, "sum mismatch under C2 for n=" + n);

                IntrinsicFloat8.scalarPrefixSumF32(a, ref, n);
                IntrinsicFloat8.prefixSumF32(a, out, n);
                for (int i = 0; i < n; i++) {
                    long off = (long) i * Float.BYTES;
                    assertEquals(
                            Unsafe.getIntUnaligned(null, ref + off),
                            Unsafe.getIntUnaligned(null, out + off),
                            "prefixSumF32 mismatch under C2 for n=" + n + " i=" + i);
                }
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(out);
            Unsafe.freeMemory(ref);
        }
    }

    @Test
    void double4DotInt16DotAndLong4SumMatchUnderC2() {
        long dBytes = (long) MAX_LEN * Double.BYTES;
        long sBytes = (long) MAX_LEN * Short.BYTES;
        long lBytes = (long) MAX_LEN * Long.BYTES;
        long da = Unsafe.allocateMemory(dBytes);
        long db = Unsafe.allocateMemory(dBytes);
        long sa = Unsafe.allocateMemory(sBytes);
        long sb = Unsafe.allocateMemory(sBytes);
        long la = Unsafe.allocateMemory(lBytes);
        try {
            Random rng = new Random(0xC2_64L);
            for (int i = 0; i < MAX_LEN; i++) {
                Unsafe.putLongUnaligned(null, da + (long) i * Double.BYTES,
                        Double.doubleToRawLongBits((rng.nextDouble() - 0.5d) * 8.0d));
                Unsafe.putLongUnaligned(null, db + (long) i * Double.BYTES,
                        Double.doubleToRawLongBits((rng.nextDouble() - 0.5d) * 8.0d));
                Unsafe.putShortUnaligned(null, sa + (long) i * Short.BYTES, (short) (rng.nextInt(2000) - 1000));
                Unsafe.putShortUnaligned(null, sb + (long) i * Short.BYTES, (short) (rng.nextInt(2000) - 1000));
                Unsafe.putLongUnaligned(null, la + (long) i * Long.BYTES, rng.nextLong());
            }

            double dAcc = 0.0d;
            int sAcc = 0;
            long lAcc = 0L;
            for (int i = 0; i < WARMUP_ITERS; i++) {
                dAcc += IntrinsicDouble4.dot(da, db, 1024);
                sAcc ^= IntrinsicInt16.dotI16I16(sa, sb, 1024);
                lAcc += IntrinsicLong4.sumI64(la, 1024);
            }
            sink = Double.doubleToRawLongBits(dAcc) ^ sAcc ^ lAcc;

            for (int n : LENGTHS) {
                double refDot = IntrinsicDouble4.scalarDot(da, db, n);
                double gotDot = IntrinsicDouble4.dot(da, db, n);
                assertNear(refDot, gotDot, 1e-9d, "dotF64 mismatch under C2 for n=" + n);

                int refI16 = IntrinsicInt16.scalarDotI16I16(sa, sb, n);
                int gotI16 = IntrinsicInt16.dotI16I16(sa, sb, n);
                assertEquals(refI16, gotI16, "dotI16I16 mismatch under C2 for n=" + n);

                long refI64 = IntrinsicLong4.scalarSumI64(la, n);
                long gotI64 = IntrinsicLong4.sumI64(la, n);
                assertEquals(refI64, gotI64, "sumI64 mismatch under C2 for n=" + n);
            }
        } finally {
            Unsafe.freeMemory(da);
            Unsafe.freeMemory(db);
            Unsafe.freeMemory(sa);
            Unsafe.freeMemory(sb);
            Unsafe.freeMemory(la);
        }
    }

    private static long allocGuard(long bytes, byte sentinel) {
        long base = Unsafe.allocateMemory(bytes);
        assertTrue(base != 0L);
        for (long i = 0; i < bytes; i++) {
            Unsafe.putByte(null, base + i, sentinel);
        }
        return base;
    }

    private static void assertGuardsIntact(long base, int prefix, int dataBytes, byte sentinel) {
        for (int i = 0; i < prefix; i++) {
            assertEquals(sentinel, Unsafe.getByte(null, base + i));
        }
        long after = base + prefix + dataBytes;
        for (int i = 0; i < prefix; i++) {
            assertEquals(sentinel, Unsafe.getByte(null, after + i));
        }
    }

    private static void assertNear(double expected, double actual, double tol, String msg) {
        double scale = Math.max(1.0d, Math.abs(expected));
        assertTrue(Math.abs(expected - actual) <= tol * scale,
                msg + " expected=" + expected + " actual=" + actual);
    }
}
