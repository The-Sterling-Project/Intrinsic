package intrinsic.vector;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import intrinsic.vector.VectorKernelGenerator.ElementType;
import intrinsic.vector.VectorKernelGenerator.KernelSpec;
import java.lang.invoke.MethodHandle;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class IntrinsicInt8Test {
    private static final int[] EDGE_LENGTHS = {0, 1, 7, 8, 15, 16, 17, 31, 32, 33, 65, 128, 257};
    private static final int GUARD_BYTES = 32;

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void initializesWithoutError() {
        assertNull(IntrinsicInt8.initializationError(),
                () -> "IntrinsicInt8 init failed: " + IntrinsicInt8.initializationError());
        assertTrue(IntrinsicInt8.isVectorSupportAvailable());
    }

    @Test
    void dotProductsMatchScalarAcrossEdgeLengths() {
        Random rng = new Random(42L);
        for (int n : EDGE_LENGTHS) {
            long bufA = Unsafe.allocateMemory(n + GUARD_BYTES);
            long bufB = Unsafe.allocateMemory(n + GUARD_BYTES);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putByte(bufA + i, (byte) rng.nextInt(256));
                    Unsafe.putByte(bufB + i, (byte) rng.nextInt(256));
                }
                for (int i = n; i < n + GUARD_BYTES; i++) {
                    Unsafe.putByte(bufA + i, (byte) 0x7F);
                    Unsafe.putByte(bufB + i, (byte) 0x80);
                }

                assertEquals(IntrinsicInt8.scalarDotI8I8(bufA, bufB, n),
                        IntrinsicInt8.dotI8I8(bufA, bufB, n), "dotI8I8 mismatch for n=" + n);
                assertEquals(IntrinsicInt8.scalarDotU8U8(bufA, bufB, n),
                        IntrinsicInt8.dotU8U8(bufA, bufB, n), "dotU8U8 mismatch for n=" + n);
                assertEquals(IntrinsicInt8.scalarDotU8I8(bufA, bufB, n),
                        IntrinsicInt8.dotU8I8(bufA, bufB, n), "dotU8I8 mismatch for n=" + n);
            } finally {
                Unsafe.freeMemory(bufA);
                Unsafe.freeMemory(bufB);
            }
        }
    }

    @Test
    void handlesSignedAndUnsignedExtremesWithoutTruncation() {
        int n = 65;
        long a = Unsafe.allocateMemory(n);
        long b = Unsafe.allocateMemory(n);
        try {
            fill(a, n, (byte) -128);
            fill(b, n, (byte) -128);
            assertEquals(n * 16384, IntrinsicInt8.dotI8I8(a, b, n));

            fill(a, n, (byte) -128);
            fill(b, n, (byte) 127);
            assertEquals(n * (-128 * 127), IntrinsicInt8.dotI8I8(a, b, n));

            fill(a, n, (byte) 0xFF);
            fill(b, n, (byte) 127);
            assertEquals(n * (255 * 127), IntrinsicInt8.dotU8I8(a, b, n));

            fill(a, n, (byte) 0xFF);
            fill(b, n, (byte) 0xFF);
            assertEquals(n * (255 * 255), IntrinsicInt8.dotU8U8(a, b, n));

            fill(a, n, (byte) 0xFF);
            fill(b, n, (byte) -128);
            assertEquals(n * (255 * -128), IntrinsicInt8.dotU8I8(a, b, n));
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
        }
    }

    @Test
    void handlesUnalignedOffsetsAndTailSafely() {
        Random rng = new Random(1337L);
        int maxLen = 128;
        int pad = 16;
        long rawA = Unsafe.allocateMemory(maxLen + pad + GUARD_BYTES);
        long rawB = Unsafe.allocateMemory(maxLen + pad + GUARD_BYTES);
        try {
            for (int i = 0; i < maxLen + pad + GUARD_BYTES; i++) {
                Unsafe.putByte(rawA + i, (byte) rng.nextInt(256));
                Unsafe.putByte(rawB + i, (byte) rng.nextInt(256));
            }
            for (int offset : new int[]{1, 3, 5, 7}) {
                for (int n : new int[]{0, 1, 7, 15, 16, 31, 32, 65, 128}) {
                    long pA = rawA + offset;
                    long pB = rawB + offset;
                    assertEquals(IntrinsicInt8.scalarDotI8I8(pA, pB, n),
                            IntrinsicInt8.dotI8I8(pA, pB, n));
                    assertEquals(IntrinsicInt8.scalarDotU8U8(pA, pB, n),
                            IntrinsicInt8.dotU8U8(pA, pB, n));
                    assertEquals(IntrinsicInt8.scalarDotU8I8(pA, pB, n),
                            IntrinsicInt8.dotU8I8(pA, pB, n));
                }
            }
        } finally {
            Unsafe.freeMemory(rawA);
            Unsafe.freeMemory(rawB);
        }
    }

    @Test
    void stridedLoadsAndDotProductsMatchReference() {
        int count = 32;
        int maxStride = 7;
        long a = Unsafe.allocateMemory(count * maxStride);
        long b = Unsafe.allocateMemory(count * maxStride);
        try {
            for (int i = 0; i < count * maxStride; i++) {
                Unsafe.putByte(a + i, (byte) (i * 3 - 40));
                Unsafe.putByte(b + i, (byte) (i * 5 + 11));
            }
            for (int stride : new int[]{1, 2, 3, 4, 7}) {
                int[] loadedI8 = new int[count];
                int[] loadedU8 = new int[count];
                IntrinsicInt8.loadI8Strided(a, stride, count, loadedI8, 0);
                IntrinsicInt8.loadU8Strided(a, stride, count, loadedU8, 0);
                int expectedI8 = 0;
                int expectedU8 = 0;
                for (int i = 0; i < count; i++) {
                    byte ba = Unsafe.getByte(a + (long) i * stride);
                    byte bb = Unsafe.getByte(b + (long) i * stride);
                    assertEquals(ba, loadedI8[i]);
                    assertEquals(ba & 0xFF, loadedU8[i]);
                    expectedI8 += ba * bb;
                    expectedU8 += (ba & 0xFF) * bb;
                }
                assertEquals(expectedI8, IntrinsicInt8.dotI8I8Strided(a, stride, b, stride, count));
                assertEquals(expectedU8, IntrinsicInt8.dotU8I8Strided(a, stride, b, stride, count));
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
        }
    }

    @Test
    void biasAndRequantizationHooksWork() {
        int n = 16;
        long a = Unsafe.allocateMemory(n);
        long b = Unsafe.allocateMemory(n);
        try {
            fill(a, n, (byte) 10);
            fill(b, n, (byte) 5);
            int raw = n * 50;
            assertEquals(raw + 123, IntrinsicInt8.dotI8I8WithBias(a, b, n, 123));
            assertEquals(raw - 77, IntrinsicInt8.dotU8I8WithBias(a, b, n, -77));

            int req = IntrinsicInt8.dotI8I8Requantized(a, b, n,
                    acc -> VectorKernelGenerator.requantize(acc, 0, 1, 3, -128, 127));
            assertEquals(100, req);
            assertEquals(127, VectorKernelGenerator.requantize(5000, 0, 1, 2, -128, 127));
            assertEquals(-128, VectorKernelGenerator.requantize(-5000, 0, 1, 2, -128, 127));
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
        }
    }

    @Test
    void i32LoopsMatchScalarAcrossEdgeLengthsAndOverlap() {
        Random rng = new Random(99L);
        for (int n : EDGE_LENGTHS) {
            long bytes = Math.max(4L, (long) n * Integer.BYTES);
            long a = Unsafe.allocateMemory(bytes);
            long b = Unsafe.allocateMemory(bytes);
            long outVec = Unsafe.allocateMemory(bytes);
            long outRef = Unsafe.allocateMemory(bytes);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putIntUnaligned(null, a + (long) i * Integer.BYTES, rng.nextInt());
                    Unsafe.putIntUnaligned(null, b + (long) i * Integer.BYTES, rng.nextInt());
                }
                assertEquals(IntrinsicInt8.scalarSumI32(a, n), IntrinsicInt8.sumI32(a, n));

                IntrinsicInt8.scalarAddI32(a, b, outRef, n);
                IntrinsicInt8.addI32Loop(a, b, outVec, n);
                assertArrayEquals(readInts(outRef, n), readInts(outVec, n));

                IntrinsicInt8.scalarSubI32(a, b, outRef, n);
                IntrinsicInt8.subI32Loop(a, b, outVec, n);
                assertArrayEquals(readInts(outRef, n), readInts(outVec, n));

                IntrinsicInt8.scalarMulI32(a, b, outRef, n);
                IntrinsicInt8.mulI32Loop(a, b, outVec, n);
                assertArrayEquals(readInts(outRef, n), readInts(outVec, n));
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
                Unsafe.freeMemory(outVec);
                Unsafe.freeMemory(outRef);
            }
        }
    }

    @Test
    void vectorKernelGeneratorUnrollVariantsMatchScalar() throws Throwable {
        int n = 97;
        long a = Unsafe.allocateMemory(n);
        long b = Unsafe.allocateMemory(n);
        Random rng = new Random(7L);
        try {
            for (int i = 0; i < n; i++) {
                Unsafe.putByte(a + i, (byte) rng.nextInt(256));
                Unsafe.putByte(b + i, (byte) rng.nextInt(256));
            }
            int expectedI8 = IntrinsicInt8.scalarDotI8I8(a, b, n);
            int expectedU8I8 = IntrinsicInt8.scalarDotU8I8(a, b, n);

            for (int width : new int[]{4, 8, 16}) {
                for (int unroll : new int[]{1, 2, 4}) {
                    MethodHandle mhI8 = VectorKernelGenerator.generateUnrolledDotKernel(
                            KernelSpec.dot(ElementType.I8, ElementType.I8, width, unroll));
                    assertEquals(expectedI8, (int) mhI8.invokeExact(a, b, n));

                    MethodHandle mhU8I8 = VectorKernelGenerator.generateUnrolledDotKernel(
                            KernelSpec.dotWithBias(ElementType.U8, ElementType.I8, width, unroll));
                    assertEquals(expectedU8I8 + 42, (int) mhU8I8.invokeExact(a, b, n, 42));
                }
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
        }
    }

    private static void fill(long addr, int count, byte value) {
        for (int i = 0; i < count; i++) {
            Unsafe.putByte(addr + i, value);
        }
    }

    private static int[] readInts(long addr, int count) {
        int[] out = new int[count];
        for (int i = 0; i < count; i++) {
            out[i] = Unsafe.getIntUnaligned(null, addr + (long) i * Integer.BYTES);
        }
        return out;
    }
}
