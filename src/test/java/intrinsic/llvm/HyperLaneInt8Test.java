package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import intrinsic.vector.IntrinsicInt8;
import java.lang.invoke.MethodHandle;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class HyperLaneInt8Test {
    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void vectorizesDotI8I8() throws Throwable {
        String ir = """
                define i32 @dot_i8(ptr %a, ptr %b, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi i32 [ 0, %entry ], [ %acc.next, %loop ]
                  %pa = getelementptr inbounds i8, ptr %a, i32 %i
                  %pb = getelementptr inbounds i8, ptr %b, i32 %i
                  %va = load i8, ptr %pa, align 1
                  %vb = load i8, ptr %pb, align 1
                  %ea = sext i8 %va to i32
                  %eb = sext i8 %vb to i32
                  %prod = mul i32 %ea, %eb
                  %acc.next = add i32 %acc, %prod
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  %res = phi i32 [ %acc.next, %loop ]
                  br label %done
                done:
                  %final = phi i32 [ 0, %entry ], [ %res, %exit ]
                  ret i32 %final
                }
                """;
        MethodHandle dot = LlvmToBytecodeCompiler.compileIr(ir, "dot_i8");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("dotI8I8", report.pattern());

        verifyDot(dot, false, false);
    }

    @Test
    void vectorizesDotU8U8() throws Throwable {
        String ir = """
                define i32 @dot_u8(ptr %a, ptr %b, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %zero
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi i32 [ 0, %entry ], [ %acc.next, %loop ]
                  %pa = getelementptr inbounds i8, ptr %a, i32 %i
                  %pb = getelementptr inbounds i8, ptr %b, i32 %i
                  %va = load i8, ptr %pa, align 1
                  %vb = load i8, ptr %pb, align 1
                  %ea = zext i8 %va to i32
                  %eb = zext i8 %vb to i32
                  %prod = mul i32 %ea, %eb
                  %acc.next = add i32 %acc, %prod
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret i32 %acc.next
                zero:
                  ret i32 0
                }
                """;
        MethodHandle dot = LlvmToBytecodeCompiler.compileIr(ir, "dot_u8");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("dotU8U8", report.pattern());

        verifyDot(dot, true, true);
    }

    @Test
    void vectorizesDotU8I8() throws Throwable {
        String ir = """
                define i32 @dot_u8_i8(ptr %a, ptr %b, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %zero
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi i32 [ 0, %entry ], [ %acc.next, %loop ]
                  %pa = getelementptr inbounds i8, ptr %a, i32 %i
                  %pb = getelementptr inbounds i8, ptr %b, i32 %i
                  %va = load i8, ptr %pa, align 1
                  %vb = load i8, ptr %pb, align 1
                  %ea = zext i8 %va to i32
                  %eb = sext i8 %vb to i32
                  %prod = mul i32 %ea, %eb
                  %acc.next = add i32 %acc, %prod
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret i32 %acc.next
                zero:
                  ret i32 0
                }
                """;
        MethodHandle dot = LlvmToBytecodeCompiler.compileIr(ir, "dot_u8_i8");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("dotU8I8", report.pattern());

        verifyDot(dot, true, false);
    }

    @Test
    void vectorizesSumI32() throws Throwable {
        String ir = """
                define i32 @sum_i32(ptr %a, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %zero
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi i32 [ 0, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds i32, ptr %a, i64 %idx
                  %va = load i32, ptr %pa, align 4
                  %acc.next = add i32 %acc, %va
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret i32 %acc.next
                zero:
                  ret i32 0
                }
                """;
        MethodHandle sum = LlvmToBytecodeCompiler.compileIr(ir, "sum_i32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("sumI32", report.pattern());

        Random rng = new Random(123L);
        for (int n : new int[]{0, 1, 7, 15, 16, 31, 32, 65, 128}) {
            long bytes = Math.max(4L, (long) n * Integer.BYTES);
            long a = Unsafe.allocateMemory(bytes);
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putIntUnaligned(null, a + (long) i * Integer.BYTES, rng.nextInt());
                }
                assertEquals(IntrinsicInt8.scalarSumI32(a, n), (int) sum.invokeExact(a, n));
            } finally {
                Unsafe.freeMemory(a);
            }
        }
    }

    @Test
    void vectorizesAddI32Loop() throws Throwable {
        String ir = """
                define void @add_i32(ptr noalias %a, ptr noalias %b, ptr noalias %out, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds i32, ptr %a, i64 %idx
                  %pb = getelementptr inbounds i32, ptr %b, i64 %idx
                  %po = getelementptr inbounds i32, ptr %out, i64 %idx
                  %va = load i32, ptr %pa, align 4
                  %vb = load i32, ptr %pb, align 4
                  %sum = add i32 %va, %vb
                  store i32 %sum, ptr %po, align 4
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle add = LlvmToBytecodeCompiler.compileIr(ir, "add_i32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("addI32Loop", report.pattern());

        int n = 65;
        long bytes = (long) n * Integer.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long out = Unsafe.allocateMemory(bytes);
        long ref = Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < n; i++) {
                Unsafe.putIntUnaligned(null, a + (long) i * Integer.BYTES, i * 17 - 500);
                Unsafe.putIntUnaligned(null, b + (long) i * Integer.BYTES, i * -3 + 123);
            }
            add.invokeExact(a, b, out, n);
            IntrinsicInt8.scalarAddI32(a, b, ref, n);
            int[] actual = new int[n];
            int[] expected = new int[n];
            for (int i = 0; i < n; i++) {
                actual[i] = Unsafe.getIntUnaligned(null, out + (long) i * Integer.BYTES);
                expected[i] = Unsafe.getIntUnaligned(null, ref + (long) i * Integer.BYTES);
            }
            assertArrayEquals(expected, actual);
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(out);
            Unsafe.freeMemory(ref);
        }
    }

    private static void verifyDot(MethodHandle dot, boolean unsignedA, boolean unsignedB) throws Throwable {
        Random rng = new Random(555L);
        for (int n : new int[]{0, 1, 7, 15, 16, 31, 32, 65, 128}) {
            long a = Unsafe.allocateMemory(Math.max(1, n));
            long b = Unsafe.allocateMemory(Math.max(1, n));
            try {
                for (int i = 0; i < n; i++) {
                    Unsafe.putByte(a + i, (byte) rng.nextInt(256));
                    Unsafe.putByte(b + i, (byte) rng.nextInt(256));
                }
                int expected;
                if (!unsignedA && !unsignedB) expected = IntrinsicInt8.scalarDotI8I8(a, b, n);
                else if (unsignedA && unsignedB) expected = IntrinsicInt8.scalarDotU8U8(a, b, n);
                else expected = IntrinsicInt8.scalarDotU8I8(a, b, n);
                assertEquals(expected, (int) dot.invokeExact(a, b, n), "mismatch for n=" + n);
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
            }
        }
    }
}
