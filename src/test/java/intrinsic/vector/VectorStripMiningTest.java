package intrinsic.vector;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import intrinsic.llvm.HyperLane;
import java.lang.invoke.MethodHandle;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class VectorStripMiningTest {
    private static final int[] LENGTHS = {1023, 1024, 1025, 4095, 4096, 4097, 8191, 8192, 8193, 16385, 65537};
    private static final int GUARD_BYTES = 128;

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void f32BinaryAndTernaryMatchScalarAcrossStripBoundaries() {
        Random rng = new Random(101L);
        for (int n : LENGTHS) {
            long bytes = (long) n * Float.BYTES;
            long a = Unsafe.allocateMemory(bytes);
            assertTrue(a != 0L);
            long b = Unsafe.allocateMemory(bytes);
            assertTrue(b != 0L);
            long c = Unsafe.allocateMemory(bytes);
            assertTrue(c != 0L);
            long outVec = Unsafe.allocateMemory(bytes);
            assertTrue(outVec != 0L);
            long outRef = Unsafe.allocateMemory(bytes);
            assertTrue(outRef != 0L);
            try {
                for (int i = 0; i < n; i++) {
                    putF(a, i, (rng.nextFloat() - 0.5f) * 200.0f);
                    putF(b, i, (rng.nextFloat() - 0.5f) * 200.0f);
                    putF(c, i, (rng.nextFloat() - 0.5f) * 200.0f);
                }
                scalarAddF32(a, b, outRef, n);
                IntrinsicFloat8.addLoop(a, b, outVec, n);
                assertFloats(outRef, outVec, n, "f32 add n=" + n);

                scalarMulF32(a, b, outRef, n);
                IntrinsicFloat8.mulLoop(a, b, outVec, n);
                assertFloats(outRef, outVec, n, "f32 mul n=" + n);

                scalarFmaF32(a, b, c, outRef, n);
                IntrinsicFloat8.fmaLoop(a, b, c, outVec, n);
                assertFloats(outRef, outVec, n, "f32 fma n=" + n);

                IntrinsicFloat8.scalarScale(1.25f, a, outRef, n);
                IntrinsicFloat8.scaleLoop(1.25f, a, outVec, n);
                assertFloats(outRef, outVec, n, "f32 scale n=" + n);

                IntrinsicFloat8.scalarAxpy(-0.75f, a, b, outRef, n);
                IntrinsicFloat8.axpyLoop(-0.75f, a, b, outVec, n);
                assertFloats(outRef, outVec, n, "f32 axpy n=" + n);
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
    void f32ReductionsMatchScalarAcrossStripBoundaries() {
        Random rng = new Random(102L);
        for (int n : LENGTHS) {
            long bytes = (long) n * Float.BYTES;
            long a = Unsafe.allocateMemory(bytes);
            assertTrue(a != 0L);
            long b = Unsafe.allocateMemory(bytes);
            assertTrue(b != 0L);
            try {
                for (int i = 0; i < n; i++) {
                    putF(a, i, (rng.nextFloat() - 0.5f) * 10.0f);
                    putF(b, i, (rng.nextFloat() - 0.5f) * 10.0f);
                }
                assertFloatNear(IntrinsicFloat8.scalarSum(a, n), IntrinsicFloat8.sum(a, n), "f32 sum n=" + n);
                assertFloatNear(IntrinsicFloat8.scalarDotF32(a, b, n), IntrinsicFloat8.dotF32(a, b, n), "f32 dot n=" + n);
                assertEquals(Float.floatToRawIntBits(IntrinsicFloat8.scalarMinF32(a, n)),
                        Float.floatToRawIntBits(IntrinsicFloat8.minF32(a, n)), "f32 min n=" + n);
                assertEquals(Float.floatToRawIntBits(IntrinsicFloat8.scalarMaxF32(a, n)),
                        Float.floatToRawIntBits(IntrinsicFloat8.maxF32(a, n)), "f32 max n=" + n);
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
            }
        }
    }

    @Test
    void f64BinaryAndReductionsMatchScalarAcrossStripBoundaries() {
        Random rng = new Random(103L);
        for (int n : LENGTHS) {
            long bytes = (long) n * Double.BYTES;
            long a = Unsafe.allocateMemory(bytes);
            assertTrue(a != 0L);
            long b = Unsafe.allocateMemory(bytes);
            assertTrue(b != 0L);
            long c = Unsafe.allocateMemory(bytes);
            assertTrue(c != 0L);
            long outVec = Unsafe.allocateMemory(bytes);
            assertTrue(outVec != 0L);
            long outRef = Unsafe.allocateMemory(bytes);
            assertTrue(outRef != 0L);
            try {
                for (int i = 0; i < n; i++) {
                    putD(a, i, (rng.nextDouble() - 0.5d) * 100.0d);
                    putD(b, i, (rng.nextDouble() - 0.5d) * 100.0d);
                    putD(c, i, (rng.nextDouble() - 0.5d) * 100.0d);
                }
                scalarAddF64(a, b, outRef, n);
                IntrinsicDouble4.addLoop(a, b, outVec, n);
                assertDoubles(outRef, outVec, n, "f64 add n=" + n);

                scalarMulF64(a, b, outRef, n);
                IntrinsicDouble4.mulLoop(a, b, outVec, n);
                assertDoubles(outRef, outVec, n, "f64 mul n=" + n);

                scalarFmaF64(a, b, c, outRef, n);
                IntrinsicDouble4.fmaLoop(a, b, c, outVec, n);
                assertDoubles(outRef, outVec, n, "f64 fma n=" + n);

                assertDoubleNear(IntrinsicDouble4.scalarSum(a, n), IntrinsicDouble4.sum(a, n), "f64 sum n=" + n);
                assertDoubleNear(IntrinsicDouble4.scalarDot(a, b, n), IntrinsicDouble4.dot(a, b, n), "f64 dot n=" + n);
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
    void i32BinaryAndReductionsMatchScalarAcrossStripBoundaries() {
        Random rng = new Random(104L);
        for (int n : LENGTHS) {
            long bytes = (long) n * Integer.BYTES;
            long a = Unsafe.allocateMemory(bytes);
            assertTrue(a != 0L);
            long b = Unsafe.allocateMemory(bytes);
            assertTrue(b != 0L);
            long outVec = Unsafe.allocateMemory(bytes);
            assertTrue(outVec != 0L);
            long outRef = Unsafe.allocateMemory(bytes);
            assertTrue(outRef != 0L);
            try {
                for (int i = 0; i < n; i++) {
                    putI(a, i, rng.nextInt());
                    putI(b, i, rng.nextInt());
                }
                IntrinsicInt8.scalarAddI32(a, b, outRef, n);
                IntrinsicInt8.addI32Loop(a, b, outVec, n);
                assertInts(outRef, outVec, n, "i32 add n=" + n);

                IntrinsicInt8.scalarMulI32(a, b, outRef, n);
                IntrinsicInt8.mulI32Loop(a, b, outVec, n);
                assertInts(outRef, outVec, n, "i32 mul n=" + n);

                assertEquals(IntrinsicInt8.scalarSumI32(a, n), IntrinsicInt8.sumI32(a, n), "i32 sum n=" + n);
                assertEquals(IntrinsicInt8.scalarMinI32(a, n), IntrinsicInt8.minI32(a, n), "i32 min n=" + n);
                assertEquals(IntrinsicInt8.scalarMaxI32(a, n), IntrinsicInt8.maxI32(a, n), "i32 max n=" + n);
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
                Unsafe.freeMemory(outVec);
                Unsafe.freeMemory(outRef);
            }
        }
    }

    @Test
    void i64BinaryAndReductionsMatchScalarAcrossStripBoundaries() {
        Random rng = new Random(105L);
        for (int n : LENGTHS) {
            long bytes = (long) n * Long.BYTES;
            long a = Unsafe.allocateMemory(bytes);
            assertTrue(a != 0L);
            long b = Unsafe.allocateMemory(bytes);
            assertTrue(b != 0L);
            long outVec = Unsafe.allocateMemory(bytes);
            assertTrue(outVec != 0L);
            long outRef = Unsafe.allocateMemory(bytes);
            assertTrue(outRef != 0L);
            try {
                for (int i = 0; i < n; i++) {
                    putL(a, i, rng.nextLong());
                    putL(b, i, rng.nextLong());
                }
                IntrinsicLong4.scalarAddI64(a, b, outRef, n);
                IntrinsicLong4.addI64Loop(a, b, outVec, n);
                assertLongs(outRef, outVec, n, "i64 add n=" + n);

                IntrinsicLong4.scalarMulI64(a, b, outRef, n);
                IntrinsicLong4.mulI64Loop(a, b, outVec, n);
                assertLongs(outRef, outVec, n, "i64 mul n=" + n);

                assertEquals(IntrinsicLong4.scalarSumI64(a, n), IntrinsicLong4.sumI64(a, n), "i64 sum n=" + n);
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
                Unsafe.freeMemory(outVec);
                Unsafe.freeMemory(outRef);
            }
        }
    }

    @Test
    void i16BinaryAndReductionsMatchScalarAcrossStripBoundaries() {
        Random rng = new Random(106L);
        for (int n : LENGTHS) {
            long bytes = (long) n * Short.BYTES;
            long a = Unsafe.allocateMemory(bytes);
            assertTrue(a != 0L);
            long b = Unsafe.allocateMemory(bytes);
            assertTrue(b != 0L);
            long outVec = Unsafe.allocateMemory(bytes);
            assertTrue(outVec != 0L);
            long outRef = Unsafe.allocateMemory(bytes);
            assertTrue(outRef != 0L);
            try {
                for (int i = 0; i < n; i++) {
                    putS(a, i, (short) rng.nextInt());
                    putS(b, i, (short) rng.nextInt());
                }
                IntrinsicInt16.scalarAddI16(a, b, outRef, n);
                IntrinsicInt16.addI16Loop(a, b, outVec, n);
                assertShorts(outRef, outVec, n, "i16 add n=" + n);

                IntrinsicInt16.scalarMulI16(a, b, outRef, n);
                IntrinsicInt16.mulI16Loop(a, b, outVec, n);
                assertShorts(outRef, outVec, n, "i16 mul n=" + n);

                assertEquals(IntrinsicInt16.scalarDotI16I16(a, b, n), IntrinsicInt16.dotI16I16(a, b, n), "i16 dot n=" + n);
                assertEquals(IntrinsicInt16.scalarSumI16(a, n), IntrinsicInt16.sumI16(a, n), "i16 sum n=" + n);
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
                Unsafe.freeMemory(outVec);
                Unsafe.freeMemory(outRef);
            }
        }
    }

    @Test
    void i8ReductionsMatchScalarAcrossStripBoundaries() {
        Random rng = new Random(107L);
        for (int n : LENGTHS) {
            long a = Unsafe.allocateMemory(n);
            assertTrue(a != 0L);
            long b = Unsafe.allocateMemory(n);
            assertTrue(b != 0L);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putByte(null, a + i, (byte) rng.nextInt());
                    Unsafe.putByte(null, b + i, (byte) rng.nextInt());
                }
                assertEquals(IntrinsicInt8.scalarDotI8I8(a, b, n), IntrinsicInt8.dotI8I8(a, b, n), "i8 dot n=" + n);
                assertEquals(scalarSumI8(a, n), IntrinsicInt8.sumI8(a, n), "i8 sum n=" + n);
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
            }
        }
    }

    @Test
    void guardBytesAndUnalignedOffsetsArePreserved() {
        Random rng = new Random(108L);
        int n = 8193;
        for (int misalign : new int[] {1, 3, 7}) {
            long total = GUARD_BYTES + misalign + (long) n * Float.BYTES + GUARD_BYTES;
            long base = 0L;
            long outBase = 0L;
            long refBase = 0L;
            try {
                base = Unsafe.allocateMemory(total);
                outBase = Unsafe.allocateMemory(total);
                refBase = Unsafe.allocateMemory(total);
                assertTrue(base != 0L);
                assertTrue(outBase != 0L);
                assertTrue(refBase != 0L);
                fillBytes(base, total, (byte) 0x5A);
                fillBytes(outBase, total, (byte) 0x33);
                fillBytes(refBase, total, (byte) 0x33);
                long a = base + GUARD_BYTES + misalign;
                long out = outBase + GUARD_BYTES + misalign;
                long ref = refBase + GUARD_BYTES + misalign;
                for (int i = 0; i < n; i++) {
                    putF(a, i, (rng.nextFloat() - 0.5f) * 50.0f);
                }
                IntrinsicFloat8.scalarScale(2.0f, a, ref, n);
                IntrinsicFloat8.scaleLoop(2.0f, a, out, n);
                assertFloats(ref, out, n, "unaligned scale misalign=" + misalign);
                assertGuardBytes(outBase, GUARD_BYTES + misalign, (long) n * Float.BYTES, (byte) 0x33);
            } finally {
                if (base != 0L) {
                    Unsafe.freeMemory(base);
                }
                if (outBase != 0L) {
                    Unsafe.freeMemory(outBase);
                }
                if (refBase != 0L) {
                    Unsafe.freeMemory(refBase);
                }
            }
        }
    }

    @Test
    void multiStripReductionsAndIntegerBinaryLoopsPreserveGuards() {
        int[] lens = {4097, 8192, 16385, 65537};
        for (int n : lens) {
            checkI32BinaryGuards(n);
            checkI64BinaryGuards(n);
            checkI16BinaryGuards(n);
            checkF32ReductionGuards(n);
            checkF64ReductionGuards(n);
            checkI8DotGuards(n);
            checkI16DotGuards(n);
            checkF64FmaGuards(n);
            checkF64AxpyGuards(n);
            checkI32SumGuards(n);
            checkI64SumGuards(n);
        }
    }

    @Test
    void hyperLaneEndToEndOnMultiStripBuffer() throws Throwable {
        Intrinsic.initialize();
        int n = 20000;
        long bytes = (long) n * Float.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        assertTrue(a != 0L);
        long b = Unsafe.allocateMemory(bytes);
        assertTrue(b != 0L);
        long out = Unsafe.allocateMemory(bytes);
        assertTrue(out != 0L);
        long ref = Unsafe.allocateMemory(bytes);
        assertTrue(ref != 0L);
        try {
            Random rng = new Random(109L);
            for (int i = 0; i < n; i++) {
                putF(a, i, (rng.nextFloat() - 0.5f) * 100.0f);
                putF(b, i, (rng.nextFloat() - 0.5f) * 100.0f);
            }
            MethodHandle add = HyperLane.vectorHandleForPattern("addLoop");
            assertNotNull(add);
            scalarAddF32(a, b, ref, n);
            add.invokeExact(a, b, out, n);
            assertFloats(ref, out, n, "hyperlane add n=" + n);

            MethodHandle dot = HyperLane.vectorHandleForPattern("dotF32");
            assertNotNull(dot);
            float refDot = IntrinsicFloat8.scalarDotF32(a, b, n);
            float gotDot = (float) dot.invokeExact(a, b, n);
            assertFloatNear(refDot, gotDot, "hyperlane dot n=" + n);
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(out);
            Unsafe.freeMemory(ref);
        }
    }


    private static void scalarAddF32(long a, long b, long out, int n) {
        for (int i = 0; i < n; i++) {
            float va = Float.intBitsToFloat(Unsafe.getIntUnaligned(null, a + (long) i * Float.BYTES));
            float vb = Float.intBitsToFloat(Unsafe.getIntUnaligned(null, b + (long) i * Float.BYTES));
            Unsafe.putIntUnaligned(null, out + (long) i * Float.BYTES, Float.floatToRawIntBits(va + vb));
        }
    }

    private static void scalarMulF32(long a, long b, long out, int n) {
        for (int i = 0; i < n; i++) {
            float va = Float.intBitsToFloat(Unsafe.getIntUnaligned(null, a + (long) i * Float.BYTES));
            float vb = Float.intBitsToFloat(Unsafe.getIntUnaligned(null, b + (long) i * Float.BYTES));
            Unsafe.putIntUnaligned(null, out + (long) i * Float.BYTES, Float.floatToRawIntBits(va * vb));
        }
    }

    private static void scalarFmaF32(long a, long b, long c, long out, int n) {
        for (int i = 0; i < n; i++) {
            float va = Float.intBitsToFloat(Unsafe.getIntUnaligned(null, a + (long) i * Float.BYTES));
            float vb = Float.intBitsToFloat(Unsafe.getIntUnaligned(null, b + (long) i * Float.BYTES));
            float vc = Float.intBitsToFloat(Unsafe.getIntUnaligned(null, c + (long) i * Float.BYTES));
            Unsafe.putIntUnaligned(null, out + (long) i * Float.BYTES, Float.floatToRawIntBits(Math.fma(va, vb, vc)));
        }
    }

    private static void scalarAddF64(long a, long b, long out, int n) {
        for (int i = 0; i < n; i++) {
            double va = Double.longBitsToDouble(Unsafe.getLongUnaligned(null, a + (long) i * Double.BYTES));
            double vb = Double.longBitsToDouble(Unsafe.getLongUnaligned(null, b + (long) i * Double.BYTES));
            Unsafe.putLongUnaligned(null, out + (long) i * Double.BYTES, Double.doubleToRawLongBits(va + vb));
        }
    }

    private static void scalarMulF64(long a, long b, long out, int n) {
        for (int i = 0; i < n; i++) {
            double va = Double.longBitsToDouble(Unsafe.getLongUnaligned(null, a + (long) i * Double.BYTES));
            double vb = Double.longBitsToDouble(Unsafe.getLongUnaligned(null, b + (long) i * Double.BYTES));
            Unsafe.putLongUnaligned(null, out + (long) i * Double.BYTES, Double.doubleToRawLongBits(va * vb));
        }
    }

    private static void scalarFmaF64(long a, long b, long c, long out, int n) {
        for (int i = 0; i < n; i++) {
            double va = Double.longBitsToDouble(Unsafe.getLongUnaligned(null, a + (long) i * Double.BYTES));
            double vb = Double.longBitsToDouble(Unsafe.getLongUnaligned(null, b + (long) i * Double.BYTES));
            double vc = Double.longBitsToDouble(Unsafe.getLongUnaligned(null, c + (long) i * Double.BYTES));
            Unsafe.putLongUnaligned(null, out + (long) i * Double.BYTES, Double.doubleToRawLongBits(Math.fma(va, vb, vc)));
        }
    }

    private static void checkI32BinaryGuards(int n) {
        long bytes = (long) n * Integer.BYTES;
        long total = GUARD_BYTES + bytes + GUARD_BYTES;
        long aB = 0L;
        long bB = 0L;
        long oB = 0L;
        long rB = 0L;
        try {
            aB = Unsafe.allocateMemory(total);
            bB = Unsafe.allocateMemory(total);
            oB = Unsafe.allocateMemory(total);
            rB = Unsafe.allocateMemory(total);
            assertTrue(aB != 0L);
            assertTrue(bB != 0L);
            assertTrue(oB != 0L);
            assertTrue(rB != 0L);
            fillBytes(aB, total, (byte) 0x11);
            fillBytes(bB, total, (byte) 0x22);
            fillBytes(oB, total, (byte) 0x33);
            fillBytes(rB, total, (byte) 0x33);
            long a = aB + GUARD_BYTES;
            long b = bB + GUARD_BYTES;
            long o = oB + GUARD_BYTES;
            long r = rB + GUARD_BYTES;
            Random rng = new Random(200L + n);
            for (int i = 0; i < n; i++) {
                putI(a, i, rng.nextInt());
                putI(b, i, rng.nextInt());
            }
            IntrinsicInt8.scalarAddI32(a, b, r, n);
            IntrinsicInt8.addI32Loop(a, b, o, n);
            assertInts(r, o, n, "i32 add n=" + n);
            assertGuardBytes(oB, GUARD_BYTES, bytes, (byte) 0x33);
        } finally {
            freeIf(aB);
            freeIf(bB);
            freeIf(oB);
            freeIf(rB);
        }
    }

    private static void checkI64BinaryGuards(int n) {
        long bytes = (long) n * Long.BYTES;
        long total = GUARD_BYTES + bytes + GUARD_BYTES;
        long aB = 0L;
        long bB = 0L;
        long oB = 0L;
        long rB = 0L;
        try {
            aB = Unsafe.allocateMemory(total);
            bB = Unsafe.allocateMemory(total);
            oB = Unsafe.allocateMemory(total);
            rB = Unsafe.allocateMemory(total);
            assertTrue(aB != 0L);
            assertTrue(bB != 0L);
            assertTrue(oB != 0L);
            assertTrue(rB != 0L);
            fillBytes(aB, total, (byte) 0x11);
            fillBytes(bB, total, (byte) 0x22);
            fillBytes(oB, total, (byte) 0x33);
            fillBytes(rB, total, (byte) 0x33);
            long a = aB + GUARD_BYTES;
            long b = bB + GUARD_BYTES;
            long o = oB + GUARD_BYTES;
            long r = rB + GUARD_BYTES;
            Random rng = new Random(300L + n);
            for (int i = 0; i < n; i++) {
                putL(a, i, rng.nextLong());
                putL(b, i, rng.nextLong());
            }
            IntrinsicLong4.scalarAddI64(a, b, r, n);
            IntrinsicLong4.addI64Loop(a, b, o, n);
            assertLongs(r, o, n, "i64 add n=" + n);
            assertGuardBytes(oB, GUARD_BYTES, bytes, (byte) 0x33);
        } finally {
            freeIf(aB);
            freeIf(bB);
            freeIf(oB);
            freeIf(rB);
        }
    }

    private static void checkI16BinaryGuards(int n) {
        long bytes = (long) n * Short.BYTES;
        long total = GUARD_BYTES + bytes + GUARD_BYTES;
        long aB = 0L;
        long bB = 0L;
        long oB = 0L;
        long rB = 0L;
        try {
            aB = Unsafe.allocateMemory(total);
            bB = Unsafe.allocateMemory(total);
            oB = Unsafe.allocateMemory(total);
            rB = Unsafe.allocateMemory(total);
            assertTrue(aB != 0L);
            assertTrue(bB != 0L);
            assertTrue(oB != 0L);
            assertTrue(rB != 0L);
            fillBytes(aB, total, (byte) 0x11);
            fillBytes(bB, total, (byte) 0x22);
            fillBytes(oB, total, (byte) 0x33);
            fillBytes(rB, total, (byte) 0x33);
            long a = aB + GUARD_BYTES;
            long b = bB + GUARD_BYTES;
            long o = oB + GUARD_BYTES;
            long r = rB + GUARD_BYTES;
            Random rng = new Random(400L + n);
            for (int i = 0; i < n; i++) {
                putS(a, i, (short) rng.nextInt());
                putS(b, i, (short) rng.nextInt());
            }
            IntrinsicInt16.scalarAddI16(a, b, r, n);
            IntrinsicInt16.addI16Loop(a, b, o, n);
            assertShorts(r, o, n, "i16 add n=" + n);
            assertGuardBytes(oB, GUARD_BYTES, bytes, (byte) 0x33);
        } finally {
            freeIf(aB);
            freeIf(bB);
            freeIf(oB);
            freeIf(rB);
        }
    }

    private static void checkF32ReductionGuards(int n) {
        long bytes = (long) n * Float.BYTES;
        long total = GUARD_BYTES + bytes + GUARD_BYTES;
        long aB = 0L;
        long bB = 0L;
        try {
            aB = Unsafe.allocateMemory(total);
            bB = Unsafe.allocateMemory(total);
            assertTrue(aB != 0L);
            assertTrue(bB != 0L);
            fillBytes(aB, total, (byte) 0x44);
            fillBytes(bB, total, (byte) 0x55);
            long a = aB + GUARD_BYTES;
            long b = bB + GUARD_BYTES;
            Random rng = new Random(500L + n);
            for (int i = 0; i < n; i++) {
                putF(a, i, (rng.nextFloat() - 0.5f) * 10.0f);
                putF(b, i, (rng.nextFloat() - 0.5f) * 10.0f);
            }
            assertFloatNear(IntrinsicFloat8.scalarSum(a, n), IntrinsicFloat8.sum(a, n), "f32 sum n=" + n);
            assertFloatNear(IntrinsicFloat8.scalarDotF32(a, b, n), IntrinsicFloat8.dotF32(a, b, n), "f32 dot n=" + n);
            assertGuardBytes(aB, GUARD_BYTES, bytes, (byte) 0x44);
            assertGuardBytes(bB, GUARD_BYTES, bytes, (byte) 0x55);
        } finally {
            freeIf(aB);
            freeIf(bB);
        }
    }

    private static void checkF64ReductionGuards(int n) {
        long bytes = (long) n * Double.BYTES;
        long total = GUARD_BYTES + bytes + GUARD_BYTES;
        long aB = 0L;
        long bB = 0L;
        try {
            aB = Unsafe.allocateMemory(total);
            bB = Unsafe.allocateMemory(total);
            assertTrue(aB != 0L);
            assertTrue(bB != 0L);
            fillBytes(aB, total, (byte) 0x44);
            fillBytes(bB, total, (byte) 0x55);
            long a = aB + GUARD_BYTES;
            long b = bB + GUARD_BYTES;
            Random rng = new Random(600L + n);
            for (int i = 0; i < n; i++) {
                putD(a, i, (rng.nextDouble() - 0.5d) * 100.0d);
                putD(b, i, (rng.nextDouble() - 0.5d) * 100.0d);
            }
            assertDoubleNear(IntrinsicDouble4.scalarSum(a, n), IntrinsicDouble4.sum(a, n), "f64 sum n=" + n);
            assertDoubleNear(IntrinsicDouble4.scalarDot(a, b, n), IntrinsicDouble4.dot(a, b, n), "f64 dot n=" + n);
            assertGuardBytes(aB, GUARD_BYTES, bytes, (byte) 0x44);
            assertGuardBytes(bB, GUARD_BYTES, bytes, (byte) 0x55);
        } finally {
            freeIf(aB);
            freeIf(bB);
        }
    }

    private static void checkI8DotGuards(int n) {
        long total = GUARD_BYTES + n + GUARD_BYTES;
        long aB = 0L;
        long bB = 0L;
        try {
            aB = Unsafe.allocateMemory(total);
            bB = Unsafe.allocateMemory(total);
            assertTrue(aB != 0L);
            assertTrue(bB != 0L);
            fillBytes(aB, total, (byte) 0x66);
            fillBytes(bB, total, (byte) 0x77);
            long a = aB + GUARD_BYTES;
            long b = bB + GUARD_BYTES;
            Random rng = new Random(700L + n);
            for (int i = 0; i < n; i++) {
                Unsafe.putByte(null, a + i, (byte) rng.nextInt());
                Unsafe.putByte(null, b + i, (byte) rng.nextInt());
            }
            assertEquals(IntrinsicInt8.scalarDotI8I8(a, b, n), IntrinsicInt8.dotI8I8(a, b, n), "i8 dot n=" + n);
            assertGuardBytes(aB, GUARD_BYTES, n, (byte) 0x66);
            assertGuardBytes(bB, GUARD_BYTES, n, (byte) 0x77);
        } finally {
            freeIf(aB);
            freeIf(bB);
        }
    }

    private static void checkI16DotGuards(int n) {
        long bytes = (long) n * Short.BYTES;
        long total = GUARD_BYTES + bytes + GUARD_BYTES;
        long aB = 0L;
        long bB = 0L;
        try {
            aB = Unsafe.allocateMemory(total);
            bB = Unsafe.allocateMemory(total);
            assertTrue(aB != 0L);
            assertTrue(bB != 0L);
            fillBytes(aB, total, (byte) 0x66);
            fillBytes(bB, total, (byte) 0x77);
            long a = aB + GUARD_BYTES;
            long b = bB + GUARD_BYTES;
            Random rng = new Random(800L + n);
            for (int i = 0; i < n; i++) {
                putS(a, i, (short) rng.nextInt());
                putS(b, i, (short) rng.nextInt());
            }
            assertEquals(IntrinsicInt16.scalarDotI16I16(a, b, n), IntrinsicInt16.dotI16I16(a, b, n), "i16 dot n=" + n);
            assertGuardBytes(aB, GUARD_BYTES, bytes, (byte) 0x66);
            assertGuardBytes(bB, GUARD_BYTES, bytes, (byte) 0x77);
        } finally {
            freeIf(aB);
            freeIf(bB);
        }
    }

    private static void checkF64FmaGuards(int n) {
        long bytes = (long) n * Double.BYTES;
        long total = GUARD_BYTES + bytes + GUARD_BYTES;
        long aB = 0L;
        long bB = 0L;
        long cB = 0L;
        long oB = 0L;
        long rB = 0L;
        try {
            aB = Unsafe.allocateMemory(total);
            bB = Unsafe.allocateMemory(total);
            cB = Unsafe.allocateMemory(total);
            oB = Unsafe.allocateMemory(total);
            rB = Unsafe.allocateMemory(total);
            assertTrue(aB != 0L);
            assertTrue(bB != 0L);
            assertTrue(cB != 0L);
            assertTrue(oB != 0L);
            assertTrue(rB != 0L);
            fillBytes(aB, total, (byte) 0x11);
            fillBytes(bB, total, (byte) 0x22);
            fillBytes(cB, total, (byte) 0x44);
            fillBytes(oB, total, (byte) 0x33);
            fillBytes(rB, total, (byte) 0x33);
            long a = aB + GUARD_BYTES;
            long b = bB + GUARD_BYTES;
            long c = cB + GUARD_BYTES;
            long o = oB + GUARD_BYTES;
            long r = rB + GUARD_BYTES;
            Random rng = new Random(950L + n);
            for (int i = 0; i < n; i++) {
                putD(a, i, (rng.nextDouble() - 0.5d) * 100.0d);
                putD(b, i, (rng.nextDouble() - 0.5d) * 100.0d);
                putD(c, i, (rng.nextDouble() - 0.5d) * 100.0d);
            }
            scalarFmaF64(a, b, c, r, n);
            IntrinsicDouble4.fmaLoop(a, b, c, o, n);
            assertDoubles(r, o, n, "f64 fma n=" + n);
            assertGuardBytes(oB, GUARD_BYTES, bytes, (byte) 0x33);
        } finally {
            freeIf(aB);
            freeIf(bB);
            freeIf(cB);
            freeIf(oB);
            freeIf(rB);
        }
    }

    private static void checkF64AxpyGuards(int n) {
        long bytes = (long) n * Double.BYTES;
        long total = GUARD_BYTES + bytes + GUARD_BYTES;
        long aB = 0L;
        long bB = 0L;
        long oB = 0L;
        long rB = 0L;
        try {
            aB = Unsafe.allocateMemory(total);
            bB = Unsafe.allocateMemory(total);
            oB = Unsafe.allocateMemory(total);
            rB = Unsafe.allocateMemory(total);
            assertTrue(aB != 0L);
            assertTrue(bB != 0L);
            assertTrue(oB != 0L);
            assertTrue(rB != 0L);
            fillBytes(aB, total, (byte) 0x11);
            fillBytes(bB, total, (byte) 0x22);
            fillBytes(oB, total, (byte) 0x33);
            fillBytes(rB, total, (byte) 0x33);
            long a = aB + GUARD_BYTES;
            long b = bB + GUARD_BYTES;
            long o = oB + GUARD_BYTES;
            long r = rB + GUARD_BYTES;
            Random rng = new Random(900L + n);
            for (int i = 0; i < n; i++) {
                putD(a, i, (rng.nextDouble() - 0.5d) * 100.0d);
                putD(b, i, (rng.nextDouble() - 0.5d) * 100.0d);
            }
            IntrinsicDouble4.scalarAxpy(-0.75d, a, b, r, n);
            IntrinsicDouble4.axpyLoop(-0.75d, a, b, o, n);
            assertDoubles(r, o, n, "f64 axpy n=" + n);
            assertGuardBytes(oB, GUARD_BYTES, bytes, (byte) 0x33);
        } finally {
            freeIf(aB);
            freeIf(bB);
            freeIf(oB);
            freeIf(rB);
        }
    }

    private static void checkI32SumGuards(int n) {
        long bytes = (long) n * Integer.BYTES;
        long total = GUARD_BYTES + bytes + GUARD_BYTES;
        long aB = 0L;
        try {
            aB = Unsafe.allocateMemory(total);
            assertTrue(aB != 0L);
            fillBytes(aB, total, (byte) 0x44);
            long a = aB + GUARD_BYTES;
            Random rng = new Random(910L + n);
            for (int i = 0; i < n; i++) {
                putI(a, i, rng.nextInt());
            }
            assertEquals(IntrinsicInt8.scalarSumI32(a, n), IntrinsicInt8.sumI32(a, n), "i32 sum n=" + n);
            assertGuardBytes(aB, GUARD_BYTES, bytes, (byte) 0x44);
        } finally {
            freeIf(aB);
        }
    }

    private static void checkI64SumGuards(int n) {
        long bytes = (long) n * Long.BYTES;
        long total = GUARD_BYTES + bytes + GUARD_BYTES;
        long aB = 0L;
        try {
            aB = Unsafe.allocateMemory(total);
            assertTrue(aB != 0L);
            fillBytes(aB, total, (byte) 0x44);
            long a = aB + GUARD_BYTES;
            Random rng = new Random(920L + n);
            for (int i = 0; i < n; i++) {
                putL(a, i, rng.nextLong());
            }
            assertEquals(IntrinsicLong4.scalarSumI64(a, n), IntrinsicLong4.sumI64(a, n), "i64 sum n=" + n);
            assertGuardBytes(aB, GUARD_BYTES, bytes, (byte) 0x44);
        } finally {
            freeIf(aB);
        }
    }

    private static void freeIf(long addr) {
        if (addr != 0L) {
            Unsafe.freeMemory(addr);
        }
    }
    private static int scalarSumI8(long addr, int count) {
        int sum = 0;
        for (int i = 0; i < count; i++) {
            sum += Unsafe.getByte(null, addr + i);
        }
        return sum;
    }

    private static void assertFloats(long expectedAddr, long actualAddr, int n, String msg) {
        for (int i = 0; i < n; i++) {
            int e = Unsafe.getIntUnaligned(null, expectedAddr + (long) i * Float.BYTES);
            int a = Unsafe.getIntUnaligned(null, actualAddr + (long) i * Float.BYTES);
            assertEquals(e, a, msg + " idx=" + i);
        }
    }

    private static void assertDoubles(long expectedAddr, long actualAddr, int n, String msg) {
        for (int i = 0; i < n; i++) {
            long e = Unsafe.getLongUnaligned(null, expectedAddr + (long) i * Double.BYTES);
            long a = Unsafe.getLongUnaligned(null, actualAddr + (long) i * Double.BYTES);
            assertEquals(e, a, msg + " idx=" + i);
        }
    }

    private static void assertInts(long expectedAddr, long actualAddr, int n, String msg) {
        for (int i = 0; i < n; i++) {
            int e = Unsafe.getIntUnaligned(null, expectedAddr + (long) i * Integer.BYTES);
            int a = Unsafe.getIntUnaligned(null, actualAddr + (long) i * Integer.BYTES);
            assertEquals(e, a, msg + " idx=" + i);
        }
    }

    private static void assertLongs(long expectedAddr, long actualAddr, int n, String msg) {
        for (int i = 0; i < n; i++) {
            long e = Unsafe.getLongUnaligned(null, expectedAddr + (long) i * Long.BYTES);
            long a = Unsafe.getLongUnaligned(null, actualAddr + (long) i * Long.BYTES);
            assertEquals(e, a, msg + " idx=" + i);
        }
    }

    private static void assertShorts(long expectedAddr, long actualAddr, int n, String msg) {
        for (int i = 0; i < n; i++) {
            short e = Unsafe.getShortUnaligned(null, expectedAddr + (long) i * Short.BYTES);
            short a = Unsafe.getShortUnaligned(null, actualAddr + (long) i * Short.BYTES);
            assertEquals(e, a, msg + " idx=" + i);
        }
    }

    private static void assertCloseF(float expected, float actual, String msg) {
        assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(actual), msg);
    }

    private static void assertCloseD(double expected, double actual, String msg) {
        assertEquals(Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(actual), msg);
    }

    private static void assertFloatNear(float expected, float actual, String msg) {
        if (Float.isNaN(expected)) {
            assertTrue(Float.isNaN(actual), msg);
            return;
        }
        float tol = Math.max(1e-3f, Math.abs(expected) * 1e-4f);
        assertEquals(expected, actual, tol, msg);
    }

    private static void assertDoubleNear(double expected, double actual, String msg) {
        if (Double.isNaN(expected)) {
            assertTrue(Double.isNaN(actual), msg);
            return;
        }
        double tol = Math.max(1e-9d, Math.abs(expected) * 1e-10d);
        assertEquals(expected, actual, tol, msg);
    }

    private static void assertGuardBytes(long base, int prefixBytes, long payloadBytes, byte sentinel) {
        for (int i = 0; i < prefixBytes; i++) {
            assertEquals(sentinel, Unsafe.getByte(null, base + i), "prefix guard idx=" + i);
        }
        long start = base + prefixBytes + payloadBytes;
        for (int i = 0; i < GUARD_BYTES; i++) {
            assertEquals(sentinel, Unsafe.getByte(null, start + i), "suffix guard idx=" + i);
        }
    }

    private static void fillBytes(long addr, long len, byte value) {
        for (long i = 0; i < len; i++) {
            Unsafe.putByte(null, addr + i, value);
        }
    }

    private static void putF(long base, int index, float value) {
        Unsafe.putIntUnaligned(null, base + (long) index * Float.BYTES, Float.floatToRawIntBits(value));
    }

    private static void putD(long base, int index, double value) {
        Unsafe.putLongUnaligned(null, base + (long) index * Double.BYTES, Double.doubleToRawLongBits(value));
    }

    private static void putI(long base, int index, int value) {
        Unsafe.putIntUnaligned(null, base + (long) index * Integer.BYTES, value);
    }

    private static void putL(long base, int index, long value) {
        Unsafe.putLongUnaligned(null, base + (long) index * Long.BYTES, value);
    }

    private static void putS(long base, int index, short value) {
        Unsafe.putShortUnaligned(null, base + (long) index * Short.BYTES, value);
    }
}
