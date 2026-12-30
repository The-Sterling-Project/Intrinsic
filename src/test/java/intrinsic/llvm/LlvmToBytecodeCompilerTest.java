package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrType;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class LlvmToBytecodeCompilerTest {
    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void compilesArithmeticAndPhiSwap() throws Throwable {
        String ir = """
                define i32 @fib(i32 %n) {
                entry:
                  br label %loop
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %a = phi i32 [ 0, %entry ], [ %b, %loop ]
                  %b = phi i32 [ 1, %entry ], [ %sum, %loop ]
                  %sum = add i32 %a, %b
                  %i.next = add i32 %i, 1
                  %cond = icmp slt i32 %i.next, %n
                  br i1 %cond, label %loop, label %done
                done:
                  ret i32 %b
                }
                """;
        MethodHandle fib = LlvmToBytecodeCompiler.compileIr(ir, "fib");
        assertEquals(1, (int) fib.invokeExact(1));
        assertEquals(1, (int) fib.invokeExact(2));
        assertEquals(2, (int) fib.invokeExact(3));
        assertEquals(5, (int) fib.invokeExact(5));
        assertEquals(55, (int) fib.invokeExact(10));
    }

    @Test
    void compilesCriticalEdgePhiAndSelect() throws Throwable {
        String ir = """
                define i32 @abs_sum(i32 %n) {
                entry:
                  %pos = icmp sgt i32 %n, 0
                  br i1 %pos, label %merge, label %neg
                neg:
                  %flipped = sub i32 0, %n
                  br label %merge
                merge:
                  %res = phi i32 [ %n, %entry ], [ %flipped, %neg ]
                  ret i32 %res
                }
                """;
        MethodHandle absSum = LlvmToBytecodeCompiler.compileIr(ir, "abs_sum");
        assertEquals(7, (int) absSum.invokeExact(7));
        assertEquals(7, (int) absSum.invokeExact(-7));
        assertEquals(0, (int) absSum.invokeExact(0));
    }

    @Test
    void compilesSaxpyAndIntrinsics() throws Throwable {
        String ir = """
                define void @saxpy(float %alpha, ptr %x, ptr %y, ptr %out, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %idx = sext i32 %i to i64
                  %px = getelementptr inbounds float, ptr %x, i64 %idx
                  %py = getelementptr inbounds float, ptr %y, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %vx = load float, ptr %px, align 4
                  %vy = load float, ptr %py, align 4
                  %r = call float @llvm.fma.f32(float %alpha, float %vx, float %vy)
                  store float %r, ptr %po, align 4
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle saxpy = LlvmToBytecodeCompiler.compileIr(ir, "saxpy");
        int n = 16;
        long bytes = (long) n * Float.BYTES;
        long x = Unsafe.allocateMemory(bytes);
        long y = Unsafe.allocateMemory(bytes);
        long out = Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(x + (long) i * Float.BYTES, i);
                Unsafe.putFloat(y + (long) i * Float.BYTES, i * 0.5f);
            }
            saxpy.invokeExact(2.0f, x, y, out, n);
            for (int i = 0; i < n; i++) {
                assertEquals(2.5f * i, Unsafe.getFloat(out + (long) i * Float.BYTES), 1e-6f);
            }
        } finally {
            Unsafe.freeMemory(x);
            Unsafe.freeMemory(y);
            Unsafe.freeMemory(out);
        }
    }

    @Test
    void specializesConstantsAndPrunesDeadBranches() throws Throwable {
        String ir = """
                define i32 @dispatch(i32 %flag, i32 %x) {
                entry:
                  %isFast = icmp eq i32 %flag, 1
                  br i1 %isFast, label %fast, label %slow
                fast:
                  %scaled = mul i32 %x, 4
                  %kept = add i32 %scaled, 0
                  br label %merge
                slow:
                  %heavy = mul i32 %x, 17
                  %dead = add i32 %heavy, 99
                  br label %merge
                merge:
                  %res = phi i32 [ %kept, %fast ], [ %dead, %slow ]
                  ret i32 %res
                }
                """;
        IrFunction opt = LlvmIrOptimizer.specializeAndOptimize(
                LlvmIrParser.parse(ir).functions().get(0),
                Map.of("%flag", new IntConst(1L, IrType.I32)));
        assertEquals(1, opt.params().size());
        assertEquals(1, opt.blocks().size());
        assertTrue(opt.blocks().get(0).phis().isEmpty());

        MethodHandle fastOnly = LlvmToBytecodeCompiler.compileIrSpecialized(
                ir, "dispatch", Map.of("%flag", new IntConst(1L, IrType.I32)));
        assertEquals(20, (int) fastOnly.invokeExact(5));

        MethodHandle slowOnly = LlvmToBytecodeCompiler.compileIrSpecialized(
                ir, "dispatch", Map.of("%flag", new IntConst(0L, IrType.I32)));
        assertEquals(184, (int) slowOnly.invokeExact(5));
    }

    @Test
    void hyperLaneAutoVectorizesClangFloatLoops() throws Throwable {
        Assumptions.assumeTrue(LlvmToBytecodeCompiler.isClangAvailable(), "clang not installed");
        Path cFile = Files.createTempFile("intrinsic-hyperlane-", ".c");
        try {
            Files.writeString(cFile, """
                    float sum_f32(const float* a, int n) {
                        float acc = 0.0f;
                        for (int i = 0; i < n; i++) {
                            acc += a[i];
                        }
                        return acc;
                    }

                    void add_f32(const float* __restrict a, const float* __restrict b, float* __restrict out, int n) {
                        for (int i = 0; i < n; i++) {
                            out[i] = a[i] + b[i];
                        }
                    }

                    void mul_f32(const float* __restrict a, const float* __restrict b, float* __restrict out, int n) {
                        for (int i = 0; i < n; i++) {
                            out[i] = a[i] * b[i];
                        }
                    }

                    void fma_f32(const float* __restrict a, const float* __restrict b, const float* __restrict c, float* __restrict out, int n) {
                        for (int i = 0; i < n; i++) {
                            out[i] = a[i] * b[i] + c[i];
                        }
                    }
                    """);
            int n = 67;
            long bytes = (long) n * Float.BYTES;
            long a = Unsafe.allocateMemory(bytes);
            long b = Unsafe.allocateMemory(bytes);
            long c = Unsafe.allocateMemory(bytes);
            long out = Unsafe.allocateMemory(bytes);
            try {
                float expectedSum = 0.0f;
                for (int i = 0; i < n; i++) {
                    float va = i + 1.0f;
                    float vb = (i % 7) + 0.5f;
                    float vc = 0.25f * i;
                    Unsafe.putFloat(a + (long) i * Float.BYTES, va);
                    Unsafe.putFloat(b + (long) i * Float.BYTES, vb);
                    Unsafe.putFloat(c + (long) i * Float.BYTES, vc);
                    expectedSum += va;
                }

                MethodHandle sumNoFastMath = LlvmToBytecodeCompiler.compileC(cFile, "sum_f32");
                assertFalse(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized(),
                        "sum_f32 without fast-math flags must not auto-vectorize");
                assertEquals(expectedSum, (float) sumNoFastMath.invokeExact(a, n), 1e-3f);

                MethodHandle sum = LlvmToBytecodeCompiler.compileC(cFile, "sum_f32",
                        "-fassociative-math", "-fno-signed-zeros");
                assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
                assertEquals("sum", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());
                assertEquals(expectedSum, (float) sum.invokeExact(a, n), 1e-3f);

                MethodHandle add = LlvmToBytecodeCompiler.compileC(cFile, "add_f32");
                assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
                assertEquals("addLoop", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());
                add.invokeExact(a, b, out, n);
                for (int i = 0; i < n; i++) {
                    assertEquals((i + 1.0f) + ((i % 7) + 0.5f), Unsafe.getFloat(out + (long) i * Float.BYTES), 1e-5f);
                }

                MethodHandle mul = LlvmToBytecodeCompiler.compileC(cFile, "mul_f32");
                assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
                assertEquals("mulLoop", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());
                mul.invokeExact(a, b, out, n);
                for (int i = 0; i < n; i++) {
                    assertEquals((i + 1.0f) * ((i % 7) + 0.5f), Unsafe.getFloat(out + (long) i * Float.BYTES), 1e-5f);
                }

                MethodHandle fma = LlvmToBytecodeCompiler.compileC(cFile, "fma_f32");
                assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
                assertEquals("fmaLoop", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());
                fma.invokeExact(a, b, c, out, n);
                for (int i = 0; i < n; i++) {
                    float expected = (i + 1.0f) * ((i % 7) + 0.5f) + (0.25f * i);
                    assertEquals(expected, Unsafe.getFloat(out + (long) i * Float.BYTES), 1e-4f);
                }
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
                Unsafe.freeMemory(c);
                Unsafe.freeMemory(out);
            }
        } finally {
            Files.deleteIfExists(cFile);
        }
    }

    @Test
    void hyperLaneRejectsWrongOperandOrderAndChecksEdgeCases() throws Throwable {
        String subRevIr = """
                define void @sub_rev(ptr %a, ptr %b, ptr %out, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i64 [ 0, %entry ], [ %i.next, %loop ]
                  %pa = getelementptr inbounds float, ptr %a, i64 %i
                  %pb = getelementptr inbounds float, ptr %b, i64 %i
                  %po = getelementptr inbounds float, ptr %out, i64 %i
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %r = fsub float %vb, %va
                  store float %r, ptr %po, align 4
                  %i.next = add i64 %i, 1
                  %ext = zext i32 %n to i64
                  %cont = icmp slt i64 %i.next, %ext
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle subRev = LlvmToBytecodeCompiler.compileIr(subRevIr, "sub_rev");
        assertFalse(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());

        String fmaSwappedIr = """
                define void @fma_bad(ptr %a, ptr %b, ptr %c, ptr %out, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i64 [ 0, %entry ], [ %i.next, %loop ]
                  %pa = getelementptr inbounds float, ptr %a, i64 %i
                  %pb = getelementptr inbounds float, ptr %b, i64 %i
                  %pc = getelementptr inbounds float, ptr %c, i64 %i
                  %po = getelementptr inbounds float, ptr %out, i64 %i
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %vc = load float, ptr %pc, align 4
                  %r = call float @llvm.fma.f32(float %va, float %vc, float %vb)
                  store float %r, ptr %po, align 4
                  %i.next = add i64 %i, 1
                  %ext = zext i32 %n to i64
                  %cont = icmp slt i64 %i.next, %ext
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        LlvmToBytecodeCompiler.compileIr(fmaSwappedIr, "fma_bad");
        assertFalse(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());

        String uitoFpIr = """
                define double @u32_to_f64(i32 %x) {
                entry:
                  %d = uitofp i32 %x to double
                  ret double %d
                }
                """;
        MethodHandle u2d = LlvmToBytecodeCompiler.compileIr(uitoFpIr, "u32_to_f64");
        assertEquals(4294967295.0, (double) u2d.invokeExact(-1), 0.0);

        String fcmpIr = """
                define i32 @fcmp_one(float %a, float %b) {
                entry:
                  %c = fcmp one float %a, %b
                  %r = zext i1 %c to i32
                  ret i32 %r
                }
                define i32 @fcmp_ueq(float %a, float %b) {
                entry:
                  %c = fcmp ueq float %a, %b
                  %r = zext i1 %c to i32
                  ret i32 %r
                }
                """;
        MethodHandle fone = LlvmToBytecodeCompiler.compileIr(fcmpIr, "fcmp_one");
        MethodHandle fueq = LlvmToBytecodeCompiler.compileIr(fcmpIr, "fcmp_ueq");
        assertEquals(0, (int) fone.invokeExact(Float.NaN, 1.0f));
        assertEquals(0, (int) fone.invokeExact(1.0f, 1.0f));
        assertEquals(1, (int) fone.invokeExact(2.0f, 1.0f));
        assertEquals(1, (int) fone.invokeExact(0.5f, 1.0f));
        assertEquals(1, (int) fueq.invokeExact(Float.NaN, 1.0f));
        assertEquals(1, (int) fueq.invokeExact(1.0f, 1.0f));
        assertEquals(0, (int) fueq.invokeExact(2.0f, 1.0f));
        assertEquals(0, (int) fueq.invokeExact(0.5f, 1.0f));

        long bytes = 4L * Float.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long out = Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < 4; i++) {
                Unsafe.putFloat(a + (long) i * Float.BYTES, 1.0f);
                Unsafe.putFloat(b + (long) i * Float.BYTES, 10.0f);
            }
            subRev.invokeExact(a, b, out, 4);
            for (int i = 0; i < 4; i++) {
                assertEquals(9.0f, Unsafe.getFloat(out + (long) i * Float.BYTES), 1e-6f);
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(out);
        }
    }

    @Test
    void minnumRequiresNnanForHyperLaneAndPreservesNaNSemantics() throws Throwable {
        String irNoNnan = """
                define void @min_nonnan(ptr %a, ptr %b, ptr %out, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i64 [ 0, %entry ], [ %i.next, %loop ]
                  %pa = getelementptr inbounds float, ptr %a, i64 %i
                  %pb = getelementptr inbounds float, ptr %b, i64 %i
                  %po = getelementptr inbounds float, ptr %out, i64 %i
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %r = call float @llvm.minnum.f32(float %va, float %vb)
                  store float %r, ptr %po, align 4
                  %i.next = add i64 %i, 1
                  %ext = zext i32 %n to i64
                  %cont = icmp slt i64 %i.next, %ext
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                declare float @llvm.minnum.f32(float, float)
                """;
        MethodHandle minNoNnan = LlvmToBytecodeCompiler.compileIr(irNoNnan, "min_nonnan");
        assertFalse(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());

        String irNnan = irNoNnan
                .replace("@min_nonnan", "@min_nnan")
                .replace("call float @llvm.minnum.f32", "call nnan float @llvm.minnum.f32");
        LlvmToBytecodeCompiler.compileIr(irNnan, "min_nnan");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
        assertEquals("minLoop", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

        long bytes = 4L * Float.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long out = Unsafe.allocateMemory(bytes);
        try {
            Unsafe.putFloat(a, Float.NaN);
            Unsafe.putFloat(b, 7.0f);
            minNoNnan.invokeExact(a, b, out, 1);
            assertEquals(7.0f, Unsafe.getFloat(out));
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(out);
        }
    }

    @Test
    void unreachableAndGlobalAndQuotedIdentifiers() throws Throwable {
        String quotedIr = """
                define i32 @"my fn"(i32 %x) {
                entry:
                  br i1 true, label %ok, label %bad
                ok:
                  ret i32 %x
                bad:
                  unreachable
                }
                """;
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(quotedIr, "my fn");
        assertEquals(17, (int) fn.invokeExact(17));

        String unreachableIr = """
                define i32 @always_unreachable(i32 %x) {
                entry:
                  unreachable
                }
                """;
        MethodHandle u = LlvmToBytecodeCompiler.compileIr(unreachableIr, "always_unreachable");
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> u.invoke(1));
        assertTrue(ex.getMessage().contains("Reached LLVM unreachable"));

        String globalIr = """
                define i32 @reads_global() {
                entry:
                  %v = load i32, ptr @my_global, align 4
                  ret i32 %v
                }
                """;
        assertThrows(IllegalArgumentException.class, () -> LlvmToBytecodeCompiler.compileIr(globalIr, "reads_global"));
    }

    @Test
    void compilesRealCWithClang() throws Throwable {
        Assumptions.assumeTrue(LlvmToBytecodeCompiler.isClangAvailable(), "clang not installed");
        Path cFile = Files.createTempFile("intrinsic-c2c2-", ".c");
        try {
            Files.writeString(cFile, """
                    int add_i32(int a, int b) {
                        return a + b;
                    }

                    float dot_f32(const float* a, const float* b, int n) {
                        float acc = 0.0f;
                        for (int i = 0; i < n; i++) {
                            acc += a[i] * b[i];
                        }
                        return acc;
                    }

                    void saxpy_f32(float alpha, const float* x, const float* y, float* out, int n) {
                        for (int i = 0; i < n; i++) {
                            out[i] = alpha * x[i] + y[i];
                        }
                    }
                    """);
            MethodHandle add = LlvmToBytecodeCompiler.compileC(cFile, "add_i32");
            assertEquals(42, (int) add.invokeExact(20, 22));

            MethodHandle dot = LlvmToBytecodeCompiler.compileC(cFile, "dot_f32");
            MethodHandle saxpy = LlvmToBytecodeCompiler.compileC(cFile, "saxpy_f32");
            int n = 32;
            long bytes = (long) n * Float.BYTES;
            long a = Unsafe.allocateMemory(bytes);
            long b = Unsafe.allocateMemory(bytes);
            long out = Unsafe.allocateMemory(bytes);
            try {
                float expectedDot = 0.0f;
                for (int i = 0; i < n; i++) {
                    float va = i + 1.0f;
                    float vb = 0.5f * i;
                    Unsafe.putFloat(a + (long) i * Float.BYTES, va);
                    Unsafe.putFloat(b + (long) i * Float.BYTES, vb);
                    expectedDot += va * vb;
                }
                assertEquals(expectedDot, (float) dot.invokeExact(a, b, n), 1e-4f);
                saxpy.invokeExact(3.0f, a, b, out, n);
                for (int i = 0; i < n; i++) {
                    float expected = 3.0f * (i + 1.0f) + (0.5f * i);
                    assertEquals(expected, Unsafe.getFloat(out + (long) i * Float.BYTES), 1e-5f);
                }
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
                Unsafe.freeMemory(out);
            }
        } finally {
            Files.deleteIfExists(cFile);
        }
    }

    @Test
    void compileCMetaCacheSeparatesSameNamedSourcesInDifferentDirectories() throws Throwable {
        Assumptions.assumeTrue(LlvmToBytecodeCompiler.isClangAvailable(), "clang not installed");
        Path dirA = Files.createTempDirectory("intrinsic-c-cache-a-");
        Path dirB = Files.createTempDirectory("intrinsic-c-cache-b-");
        Path cA = dirA.resolve("kernel.c");
        Path cB = dirB.resolve("kernel.c");
        Path hA = dirA.resolve("config.h");
        Path hB = dirB.resolve("config.h");
        try {
            Files.writeString(hA, "#define KVAL 7\n");
            Files.writeString(hB, "#define KVAL 42\n");
            String src = """
                    #include "config.h"
                    int get_val(void) { return KVAL; }
                    """;
            Files.writeString(cA, src);
            Files.writeString(cB, src);

            MethodHandle a = LlvmToBytecodeCompiler.compileC(cA, "get_val");
            MethodHandle b = LlvmToBytecodeCompiler.compileC(cB, "get_val");
            assertEquals(7, (int) a.invokeExact());
            assertEquals(42, (int) b.invokeExact());
        } finally {
            Files.deleteIfExists(cA);
            Files.deleteIfExists(hA);
            Files.deleteIfExists(cB);
            Files.deleteIfExists(hB);
            Files.deleteIfExists(dirA);
            Files.deleteIfExists(dirB);
        }
    }

    @Test
    void uitofpI64HighBitConvertsUnsigned() throws Throwable {
        String ir = """
                define double @u64_to_d(i64 %x) {
                entry:
                  %r = uitofp i64 %x to double
                  ret double %r
                }
                define float @u64_to_f(i64 %x) {
                entry:
                  %r = uitofp i64 %x to float
                  ret float %r
                }
                """;
        MethodHandle toD = LlvmToBytecodeCompiler.compileIr(ir, "u64_to_d");
        MethodHandle toF = LlvmToBytecodeCompiler.compileIr(ir, "u64_to_f");

        assertEquals(18446744073709551616.0d, (double) toD.invokeExact(-1L), 0.0d);
        assertEquals(9223372036854775808.0d, (double) toD.invokeExact(Long.MIN_VALUE), 0.0d);
        assertEquals(42.0d, (double) toD.invokeExact(42L), 0.0d);

        assertEquals((float) 18446744073709551616.0d, (float) toF.invokeExact(-1L), 0.0f);
        assertEquals((float) 9223372036854775808.0d, (float) toF.invokeExact(Long.MIN_VALUE), 0.0f);
        assertEquals(42.0f, (float) toF.invokeExact(42L), 0.0f);
    }

    @Test
    void narrowIntegerNormalizationAndComparisons() throws Throwable {
        String ir = """
                define i32 @add_i8_wrap() {
                entry:
                  %r = add i8 100, 100
                  %w = sext i8 %r to i32
                  ret i32 %w
                }
                define i32 @slt_i8() {
                entry:
                  %r = icmp slt i8 -1, 1
                  %z = zext i1 %r to i32
                  ret i32 %z
                }
                define i32 @ult_i8() {
                entry:
                  %r = icmp ult i8 -1, 1
                  %z = zext i1 %r to i32
                  ret i32 %z
                }
                define i32 @lshr_i8() {
                entry:
                  %r = lshr i8 -1, 4
                  %z = zext i8 %r to i32
                  ret i32 %z
                }
                define i32 @sext_i1() {
                entry:
                  %r = sext i1 1 to i32
                  ret i32 %r
                }
                define i32 @zext_i1() {
                entry:
                  %r = zext i1 1 to i32
                  ret i32 %r
                }
                define i32 @slt_i1() {
                entry:
                  %r = icmp slt i1 1, 0
                  %z = zext i1 %r to i32
                  ret i32 %z
                }
                define i32 @sdiv_i1_neg1_1() {
                entry:
                  %r = sdiv i1 -1, 1
                  %s = sext i1 %r to i32
                  ret i32 %s
                }
                define i32 @sdiv_i1_var(i32 %x) {
                entry:
                  %t = trunc i32 %x to i1
                  %r = sdiv i1 %t, 1
                  %s = sext i1 %r to i32
                  ret i32 %s
                }
                define i32 @udiv_i1_var(i32 %x) {
                entry:
                  %t = trunc i32 %x to i1
                  %r = udiv i1 %t, 1
                  %z = zext i1 %r to i32
                  ret i32 %z
                }
                define i32 @urem_i1_var(i32 %x) {
                entry:
                  %t = trunc i32 %x to i1
                  %r = urem i1 %t, 1
                  %z = zext i1 %r to i32
                  ret i32 %z
                }
                define i32 @srem_i1_neg1_1() {
                entry:
                  %r = srem i1 -1, 1
                  %s = sext i1 %r to i32
                  ret i32 %s
                }
                """;

        assertEquals(-56, (int) LlvmToBytecodeCompiler.compileIr(ir, "add_i8_wrap").invokeExact());
        assertEquals(1, (int) LlvmToBytecodeCompiler.compileIr(ir, "slt_i8").invokeExact());
        assertEquals(0, (int) LlvmToBytecodeCompiler.compileIr(ir, "ult_i8").invokeExact());
        assertEquals(15, (int) LlvmToBytecodeCompiler.compileIr(ir, "lshr_i8").invokeExact());
        assertEquals(-1, (int) LlvmToBytecodeCompiler.compileIr(ir, "sext_i1").invokeExact());
        assertEquals(1, (int) LlvmToBytecodeCompiler.compileIr(ir, "zext_i1").invokeExact());
        assertEquals(1, (int) LlvmToBytecodeCompiler.compileIr(ir, "slt_i1").invokeExact());

        assertEquals(-1, (int) LlvmToBytecodeCompiler.compileIr(ir, "sdiv_i1_neg1_1").invokeExact());
        assertEquals(-1, (int) LlvmToBytecodeCompiler.compileIr(ir, "sdiv_i1_var").invokeExact(1));
        assertEquals(0, (int) LlvmToBytecodeCompiler.compileIr(ir, "sdiv_i1_var").invokeExact(0));
        assertEquals(1, (int) LlvmToBytecodeCompiler.compileIr(ir, "udiv_i1_var").invokeExact(1));
        assertEquals(0, (int) LlvmToBytecodeCompiler.compileIr(ir, "udiv_i1_var").invokeExact(0));
        assertEquals(0, (int) LlvmToBytecodeCompiler.compileIr(ir, "urem_i1_var").invokeExact(1));
        assertEquals(0, (int) LlvmToBytecodeCompiler.compileIr(ir, "urem_i1_var").invokeExact(0));
        assertEquals(0, (int) LlvmToBytecodeCompiler.compileIr(ir, "srem_i1_neg1_1").invokeExact());
    }

    @Test
    void missingBranchTargetReportsFunctionName() {
        String ir = """
                define i32 @bad() {
                entry:
                  br label %does_not_exist
                }
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> LlvmToBytecodeCompiler.compileIr(ir, "bad"));
        assertTrue(ex.getMessage().contains("%does_not_exist"));
        assertTrue(ex.getMessage().contains("@bad"));
    }

    @Test
    void hyperLaneSkipsExitPhiThatOnlyListsLoopEdge() throws Throwable {
        String ir = """
                define float @sum_bad_exit_phi(ptr %a, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
                  %i.ext = sext i32 %i to i64
                  %ptr = getelementptr inbounds float, ptr %a, i64 %i.ext
                  %v = load float, ptr %ptr, align 4
                  %acc.next = fadd reassoc float %acc, %v
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  %r = phi float [ %acc.next, %loop ]
                  ret float %r
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "sum_bad_exit_phi");
        assertFalse(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());

        int n = 9;
        long bytes = (long) n * Float.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        try {
            float expected = 0.0f;
            for (int i = 0; i < n; i++) {
                float v = i + 1.0f;
                Unsafe.putFloat(a + (long) i * Float.BYTES, v);
                expected += v;
            }
            assertEquals(expected, (float) mh.invokeExact(a, n), 1e-4f);
        } finally {
            Unsafe.freeMemory(a);
        }
    }

    @Test
    void hyperLaneVectorizesNoaliasAndStandardPointerKernels() throws Throwable {
        String noNoalias = """
                define void @add_plain(ptr %a, ptr %b, ptr %out, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %pb = getelementptr inbounds float, ptr %b, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %r = fadd float %va, %vb
                  store float %r, ptr %po, align 4
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle plainMh = LlvmToBytecodeCompiler.compileIr(noNoalias, "add_plain");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
        assertEquals("addLoop", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

        String noAlias = noNoalias.replace(
                "define void @add_plain(ptr %a, ptr %b, ptr %out, i32 %n) {",
                "define void @add_noalias(ptr noalias %a, ptr noalias %b, ptr noalias %out, i32 %n) {");
        MethodHandle noAliasMh = LlvmToBytecodeCompiler.compileIr(noAlias, "add_noalias");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
        assertEquals("addLoop", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

        int n = 33;
        long bytes = (long) n * Float.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long out = Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(a + (long) i * Float.BYTES, i + 1.0f);
                Unsafe.putFloat(b + (long) i * Float.BYTES, 0.5f * i);
            }
            plainMh.invokeExact(a, b, out, n);
            for (int i = 0; i < n; i++) {
                assertEquals((i + 1.0f) + (0.5f * i), Unsafe.getFloat(out + (long) i * Float.BYTES), 1e-5f);
            }
            noAliasMh.invokeExact(a, b, out, n);
            for (int i = 0; i < n; i++) {
                assertEquals((i + 1.0f) + (0.5f * i), Unsafe.getFloat(out + (long) i * Float.BYTES), 1e-5f);
            }

            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(a + (long) i * Float.BYTES, i + 1.0f);
                Unsafe.putFloat(b + (long) i * Float.BYTES, 0.5f * i);
                Unsafe.putFloat(out + (long) i * Float.BYTES, 0.0f);
            }
            plainMh.invokeExact(a, b, a, n);
            for (int i = 0; i < n; i++) {
                assertEquals((i + 1.0f) + (0.5f * i), Unsafe.getFloat(a + (long) i * Float.BYTES), 1e-5f);
            }

            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(a + (long) i * Float.BYTES, i + 1.0f);
                Unsafe.putFloat(b + (long) i * Float.BYTES, 0.5f * i);
            }
            int overlapN = n - 1;
            float[] expected = new float[overlapN];
            float[] seqA = new float[n];
            float[] seqB = new float[n];
            for (int i = 0; i < n; i++) {
                seqA[i] = i + 1.0f;
                seqB[i] = 0.5f * i;
            }
            for (int i = 0; i < overlapN; i++) {
                expected[i] = seqA[i] + seqB[i];
                seqA[i + 1] = expected[i];
            }
            plainMh.invokeExact(a, b, a + Float.BYTES, overlapN);
            for (int i = 0; i < overlapN; i++) {
                assertEquals(expected[i], Unsafe.getFloat(a + Float.BYTES + (long) i * Float.BYTES), 1e-5f,
                        "overlap mismatch at " + i);
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(out);
        }
    }

    @Test
    void hyperLaneHandlesWindowsStyleI64WidenedInductionLoop() throws Throwable {
        String ir = """
                define void @add_i64_ind(ptr noalias %a, ptr noalias %b, ptr noalias %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  %wide.trip = zext i32 %n to i64
                  br i1 %cmp, label %loop, label %done
                loop:
                  %i = phi i64 [ 0, %entry ], [ %i.next, %loop ]
                  %pa = getelementptr inbounds float, ptr %a, i64 %i
                  %pb = getelementptr inbounds float, ptr %b, i64 %i
                  %po = getelementptr inbounds float, ptr %out, i64 %i
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %r = fadd float %va, %vb
                  store float %r, ptr %po, align 4
                  %i.next = add i64 %i, 1
                  %cont = icmp slt i64 %i.next, %wide.trip
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "add_i64_ind");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
        assertEquals("addLoop", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

        int n = 40;
        long bytes = (long) n * Float.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long out = Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(a + (long) i * Float.BYTES, i);
                Unsafe.putFloat(b + (long) i * Float.BYTES, 10.0f);
            }
            mh.invokeExact(a, b, out, n);
            for (int i = 0; i < n; i++) {
                assertEquals(i + 10.0f, Unsafe.getFloat(out + (long) i * Float.BYTES), 1e-5f);
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(out);
        }
    }

    @Test
    void parsesLlvm23FloatLiterals() throws Throwable {
        String ir = """
                define double @f0x_const() {
                entry:
                  ret double f0x3FF0000000000000
                }

                define float @nan_inf(float %x) {
                entry:
                  %p = fcmp uno float %x, %x
                  br i1 %p, label %isnan, label %notnan
                isnan:
                  ret float nan
                notnan:
                  %g = fcmp ogt float %x, 0.0
                  br i1 %g, label %pinf, label %ninf
                pinf:
                  ret float inf
                ninf:
                  ret float -inf
                }
                """;
        MethodHandle f0x = LlvmToBytecodeCompiler.compileIr(ir, "f0x_const");
        assertEquals(1.0d, (double) f0x.invokeExact(), 0.0d);

        MethodHandle nanInf = LlvmToBytecodeCompiler.compileIr(ir, "nan_inf");
        assertTrue(Float.isNaN((float) nanInf.invokeExact(Float.NaN)));
        assertEquals(Float.POSITIVE_INFINITY, (float) nanInf.invokeExact(1.0f));
        assertEquals(Float.NEGATIVE_INFINITY, (float) nanInf.invokeExact(-1.0f));
    }

    @Test
    void supportsUitofpNnanPtrtoaddrAndLlvm23Attrs() throws Throwable {
        String ir = """
                define float @casty(i32 noipa nooutline %x) {
                entry:
                  %f = uitofp nnan i32 %x to float
                  ret float %f
                }

                define i64 @ptr_roundtrip(ptr nofreeobj %p) {
                entry:
                  %i = ptrtoaddr ptr %p to i64
                  %p2 = inttoptr i64 %i to ptr
                  %i2 = ptrtoint ptr %p2 to i64
                  ret i64 %i2
                }
                """;
        MethodHandle casty = LlvmToBytecodeCompiler.compileIr(ir, "casty");
        assertEquals(42.0f, (float) casty.invokeExact(42), 0.0f);

        MethodHandle roundtrip = LlvmToBytecodeCompiler.compileIr(ir, "ptr_roundtrip");
        assertEquals(123456L, (long) roundtrip.invokeExact(123456L));
    }

    @Test
    void hyperLaneHandlesCanonicalizedI8GepWithShl() throws Throwable {
        String ir = """
                define void @add_i8_gep(ptr noalias %a, ptr noalias %b, ptr noalias %out, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %idx = sext i32 %i to i64
                  %off = shl i64 %idx, 2
                  %pa = getelementptr inbounds i8, ptr %a, i64 %off
                  %pb = getelementptr inbounds i8, ptr %b, i64 %off
                  %po = getelementptr inbounds i8, ptr %out, i64 %off
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %r = fadd float %va, %vb
                  store float %r, ptr %po, align 4
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "add_i8_gep");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
        assertEquals("addLoop", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

        int n = 40;
        long bytes = (long) n * Float.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long out = Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(a + (long) i * Float.BYTES, i);
                Unsafe.putFloat(b + (long) i * Float.BYTES, 2.0f);
            }
            mh.invokeExact(a, b, out, n);
            for (int i = 0; i < n; i++) {
                assertEquals(i + 2.0f, Unsafe.getFloat(out + (long) i * Float.BYTES), 1e-5f);
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(out);
        }
    }

    @Test
    void supportsFreezeVariableAndConstants() throws Throwable {
        String ir = """
                define i32 @freeze_var(i32 %x) {
                entry:
                  %f = freeze i32 %x
                  %r = add i32 %f, 7
                  ret i32 %r
                }

                define i32 @freeze_const() {
                entry:
                  %f = freeze i32 42
                  ret i32 %f
                }

                define i32 @freeze_poison() {
                entry:
                  %f = freeze i32 poison
                  ret i32 %f
                }
                """;
        MethodHandle varFn = LlvmToBytecodeCompiler.compileIr(ir, "freeze_var");
        MethodHandle constFn = LlvmToBytecodeCompiler.compileIr(ir, "freeze_const");
        MethodHandle poisonFn = LlvmToBytecodeCompiler.compileIr(ir, "freeze_poison");

        assertEquals(17, (int) varFn.invokeExact(10));
        assertEquals(-3, (int) varFn.invokeExact(-10));
        assertEquals(42, (int) constFn.invokeExact());
        assertEquals(0, (int) poisonFn.invokeExact());
    }

    @Test
    void supportsSwitchI32WithPhiMergesAndSpecialization() throws Throwable {
        String ir = """
                define i32 @switch_i32(i32 %x) {
                entry:
                  switch i32 %x, label %def [
                    i32 10, label %c10
                    i32 -5, label %cm5
                    i32 2, label %c2
                    i32 3, label %merge
                  ]
                c10:
                  br label %merge
                cm5:
                  br label %merge
                c2:
                  br label %merge
                def:
                  br label %merge
                merge:
                  %res = phi i32 [ 100, %c10 ], [ -50, %cm5 ], [ 20, %c2 ], [ 30, %entry ], [ -1, %def ]
                  ret i32 %res
                }
                """;
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "switch_i32");
        assertEquals(100, (int) fn.invokeExact(10));
        assertEquals(-50, (int) fn.invokeExact(-5));
        assertEquals(20, (int) fn.invokeExact(2));
        assertEquals(30, (int) fn.invokeExact(3));
        assertEquals(-1, (int) fn.invokeExact(99));

        IrFunction opt = LlvmIrOptimizer.specializeAndOptimize(
                LlvmIrParser.parse(ir).functions().get(0),
                Map.of("%x", new IntConst(10L, IrType.I32)));
        assertEquals(1, opt.blocks().size());

        MethodHandle specialized = LlvmToBytecodeCompiler.compileIrSpecialized(
                ir, "switch_i32", Map.of("%x", new IntConst(10L, IrType.I32)));
        assertEquals(100, (int) specialized.invokeExact());
    }

    @Test
    void supportsSwitchI64AndNarrowI8() throws Throwable {
        String ir = """
                define i64 @switch_i64(i64 %x) {
                entry:
                  switch i64 %x, label %def [
                    i64 5000000000, label %big
                    i64 -5000000000, label %neg
                    i64 0, label %merge
                  ]
                big:
                  br label %merge
                neg:
                  br label %merge
                def:
                  br label %merge
                merge:
                  %r = phi i64 [ 11, %big ], [ 22, %neg ], [ 33, %entry ], [ 99, %def ]
                  ret i64 %r
                }

                define i32 @switch_i8(i8 %x) {
                entry:
                  switch i8 %x, label %def [
                    i8 -1, label %neg1
                    i8 127, label %maxb
                  ]
                neg1:
                  ret i32 1
                maxb:
                  ret i32 2
                def:
                  ret i32 0
                }
                """;
        MethodHandle sw64 = LlvmToBytecodeCompiler.compileIr(ir, "switch_i64");
        assertEquals(11L, (long) sw64.invokeExact(5_000_000_000L));
        assertEquals(22L, (long) sw64.invokeExact(-5_000_000_000L));
        assertEquals(33L, (long) sw64.invokeExact(0L));
        assertEquals(99L, (long) sw64.invokeExact(42L));

        MethodHandle sw8 = LlvmToBytecodeCompiler.compileIr(ir, "switch_i8");
        assertEquals(1, (int) sw8.invokeExact(0xFF));
        assertEquals(1, (int) sw8.invokeExact(-1));
        assertEquals(2, (int) sw8.invokeExact(127));
        assertEquals(0, (int) sw8.invokeExact(5));
    }

    @Test
    void supportsAssumeOperandBundlesAndHintIntrinsics() throws Throwable {
        String ir = """
                define i32 @assume_bundle(ptr %p, i32 %n) {
                entry:
                  %ok = icmp sgt i32 %n, 0
                  call void @llvm.assume(i1 %ok) [ "align"(ptr %p, i64 16), "nonnull"(ptr %p) ]
                  call void @llvm.experimental.noalias.scope.decl(metadata !0)
                  call void @llvm.lifetime.start.p0(i64 4, ptr %p)
                  %r = add i32 %n, 1
                  call void @llvm.lifetime.end.p0(i64 4, ptr %p)
                  ret i32 %r
                }
                """;
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "assume_bundle");
        assertEquals(42, (int) fn.invokeExact(0L, 41));
    }

    @Test
    void supportsSignedAndUnsignedMinMaxAndAbsIntrinsics() throws Throwable {
        String ir = """
                define i8 @smax8(i8 %a, i8 %b) {
                entry:
                  %r = call i8 @llvm.smax.i8(i8 %a, i8 %b)
                  ret i8 %r
                }

                define i16 @smin16(i16 %a, i16 %b) {
                entry:
                  %r = call i16 @llvm.smin.i16(i16 %a, i16 %b)
                  ret i16 %r
                }

                define i32 @smax32(i32 %a, i32 %b) {
                entry:
                  %r = call i32 @llvm.smax.i32(i32 %a, i32 %b)
                  ret i32 %r
                }

                define i32 @smin32(i32 %a, i32 %b) {
                entry:
                  %r = call i32 @llvm.smin.i32(i32 %a, i32 %b)
                  ret i32 %r
                }

                define i64 @smax64(i64 %a, i64 %b) {
                entry:
                  %r = call i64 @llvm.smax.i64(i64 %a, i64 %b)
                  ret i64 %r
                }

                define i64 @smin64(i64 %a, i64 %b) {
                entry:
                  %r = call i64 @llvm.smin.i64(i64 %a, i64 %b)
                  ret i64 %r
                }

                define i8 @umax8(i8 %a, i8 %b) {
                entry:
                  %r = call i8 @llvm.umax.i8(i8 %a, i8 %b)
                  ret i8 %r
                }

                define i8 @umin8(i8 %a, i8 %b) {
                entry:
                  %r = call i8 @llvm.umin.i8(i8 %a, i8 %b)
                  ret i8 %r
                }

                define i16 @umax16(i16 %a, i16 %b) {
                entry:
                  %r = call i16 @llvm.umax.i16(i16 %a, i16 %b)
                  ret i16 %r
                }

                define i16 @umin16(i16 %a, i16 %b) {
                entry:
                  %r = call i16 @llvm.umin.i16(i16 %a, i16 %b)
                  ret i16 %r
                }

                define i32 @umax32(i32 %a, i32 %b) {
                entry:
                  %r = call i32 @llvm.umax.i32(i32 %a, i32 %b)
                  ret i32 %r
                }

                define i32 @umin32(i32 %a, i32 %b) {
                entry:
                  %r = call i32 @llvm.umin.i32(i32 %a, i32 %b)
                  ret i32 %r
                }

                define i64 @umax64(i64 %a, i64 %b) {
                entry:
                  %r = call i64 @llvm.umax.i64(i64 %a, i64 %b)
                  ret i64 %r
                }

                define i64 @umin64(i64 %a, i64 %b) {
                entry:
                  %r = call i64 @llvm.umin.i64(i64 %a, i64 %b)
                  ret i64 %r
                }

                define i8 @abs8(i8 %a) {
                entry:
                  %r = call i8 @llvm.abs.i8(i8 %a, i1 false)
                  ret i8 %r
                }

                define i16 @abs16(i16 %a) {
                entry:
                  %r = call i16 @llvm.abs.i16(i16 %a, i1 true)
                  ret i16 %r
                }

                define i32 @abs32(i32 %a) {
                entry:
                  %r = call i32 @llvm.abs.i32(i32 %a, i1 false)
                  ret i32 %r
                }

                define i64 @abs64(i64 %a) {
                entry:
                  %r = call i64 @llvm.abs.i64(i64 %a, i1 false)
                  ret i64 %r
                }
                """;
        assertEquals(5, (int) LlvmToBytecodeCompiler.compileIr(ir, "smax8").invokeExact(-10, 5));
        assertEquals(-100, (int) LlvmToBytecodeCompiler.compileIr(ir, "smin16").invokeExact(-100, 50));
        assertEquals(3, (int) LlvmToBytecodeCompiler.compileIr(ir, "smax32").invokeExact(-5, 3));
        assertEquals(-5, (int) LlvmToBytecodeCompiler.compileIr(ir, "smin32").invokeExact(-5, 3));
        assertEquals(200L, (long) LlvmToBytecodeCompiler.compileIr(ir, "smax64").invokeExact(-100L, 200L));
        assertEquals(-100L, (long) LlvmToBytecodeCompiler.compileIr(ir, "smin64").invokeExact(-100L, 200L));

        assertEquals(-1, (int) LlvmToBytecodeCompiler.compileIr(ir, "umax8").invokeExact(-1, 10));
        assertEquals(10, (int) LlvmToBytecodeCompiler.compileIr(ir, "umin8").invokeExact(-1, 10));
        assertEquals(-1, (int) LlvmToBytecodeCompiler.compileIr(ir, "umax16").invokeExact(-1, 100));
        assertEquals(100, (int) LlvmToBytecodeCompiler.compileIr(ir, "umin16").invokeExact(-1, 100));
        assertEquals(-1, (int) LlvmToBytecodeCompiler.compileIr(ir, "umax32").invokeExact(-1, 5));
        assertEquals(5, (int) LlvmToBytecodeCompiler.compileIr(ir, "umin32").invokeExact(-1, 5));
        assertEquals(-1L, (long) LlvmToBytecodeCompiler.compileIr(ir, "umax64").invokeExact(-1L, 5L));
        assertEquals(5L, (long) LlvmToBytecodeCompiler.compileIr(ir, "umin64").invokeExact(-1L, 5L));

        assertEquals(42, (int) LlvmToBytecodeCompiler.compileIr(ir, "abs8").invokeExact(-42));
        assertEquals(1234, (int) LlvmToBytecodeCompiler.compileIr(ir, "abs16").invokeExact(-1234));
        assertEquals(99999, (int) LlvmToBytecodeCompiler.compileIr(ir, "abs32").invokeExact(-99999));
        assertEquals(9_000_000_000L, (long) LlvmToBytecodeCompiler.compileIr(ir, "abs64").invokeExact(-9_000_000_000L));
    }

    @Test
    void supportsFunnelShiftAndBitreverseIntrinsics() throws Throwable {
        String ir = """
                define i8 @fshl8(i8 %a, i8 %b, i8 %s) {
                entry:
                  %r = call i8 @llvm.fshl.i8(i8 %a, i8 %b, i8 %s)
                  ret i8 %r
                }

                define i8 @fshr8(i8 %a, i8 %b, i8 %s) {
                entry:
                  %r = call i8 @llvm.fshr.i8(i8 %a, i8 %b, i8 %s)
                  ret i8 %r
                }

                define i16 @fshl16(i16 %a, i16 %b, i16 %s) {
                entry:
                  %r = call i16 @llvm.fshl.i16(i16 %a, i16 %b, i16 %s)
                  ret i16 %r
                }

                define i32 @rotl32(i32 %a, i32 %s) {
                entry:
                  %r = call i32 @llvm.fshl.i32(i32 %a, i32 %a, i32 %s)
                  ret i32 %r
                }

                define i32 @fshl32(i32 %a, i32 %b, i32 %s) {
                entry:
                  %r = call i32 @llvm.fshl.i32(i32 %a, i32 %b, i32 %s)
                  ret i32 %r
                }

                define i32 @fshr32(i32 %a, i32 %b, i32 %s) {
                entry:
                  %r = call i32 @llvm.fshr.i32(i32 %a, i32 %b, i32 %s)
                  ret i32 %r
                }

                define i64 @rotr64(i64 %a, i64 %s) {
                entry:
                  %r = call i64 @llvm.fshr.i64(i64 %a, i64 %a, i64 %s)
                  ret i64 %r
                }

                define i64 @fshl64(i64 %a, i64 %b, i64 %s) {
                entry:
                  %r = call i64 @llvm.fshl.i64(i64 %a, i64 %b, i64 %s)
                  ret i64 %r
                }

                define i64 @fshr64(i64 %a, i64 %b, i64 %s) {
                entry:
                  %r = call i64 @llvm.fshr.i64(i64 %a, i64 %b, i64 %s)
                  ret i64 %r
                }

                define i8 @bitrev8(i8 %x) {
                entry:
                  %r = call i8 @llvm.bitreverse.i8(i8 %x)
                  ret i8 %r
                }

                define i16 @bitrev16(i16 %x) {
                entry:
                  %r = call i16 @llvm.bitreverse.i16(i16 %x)
                  ret i16 %r
                }

                define i32 @bitrev32(i32 %x) {
                entry:
                  %r = call i32 @llvm.bitreverse.i32(i32 %x)
                  ret i32 %r
                }

                define i64 @bitrev64(i64 %x) {
                entry:
                  %r = call i64 @llvm.bitreverse.i64(i64 %x)
                  ret i64 %r
                }
                """;
        MethodHandle fshl8 = LlvmToBytecodeCompiler.compileIr(ir, "fshl8");
        assertEquals(0x23, (int) fshl8.invokeExact(0x12, 0x34, 4));
        assertEquals(0x12, (int) fshl8.invokeExact(0x12, 0x34, 0));

        MethodHandle fshr8 = LlvmToBytecodeCompiler.compileIr(ir, "fshr8");
        assertEquals(0x23, (int) fshr8.invokeExact(0x12, 0x34, 4));
        assertEquals(0x34, (int) fshr8.invokeExact(0x12, 0x34, 0));

        MethodHandle fshl16 = LlvmToBytecodeCompiler.compileIr(ir, "fshl16");
        assertEquals((short) 0x2345, (int) fshl16.invokeExact(0x1234, 0x5678, 4));

        MethodHandle rotl32 = LlvmToBytecodeCompiler.compileIr(ir, "rotl32");
        assertEquals(Integer.rotateLeft(0x12345678, 8), (int) rotl32.invokeExact(0x12345678, 8));

        MethodHandle fshl32 = LlvmToBytecodeCompiler.compileIr(ir, "fshl32");
        assertEquals(0x3456789A, (int) fshl32.invokeExact(0x12345678, 0x9ABCDEF0, 8));
        assertEquals(0x12345678, (int) fshl32.invokeExact(0x12345678, 0x9ABCDEF0, 0));

        MethodHandle fshr32 = LlvmToBytecodeCompiler.compileIr(ir, "fshr32");
        assertEquals(0x789ABCDE, (int) fshr32.invokeExact(0x12345678, 0x9ABCDEF0, 8));
        assertEquals(0x9ABCDEF0, (int) fshr32.invokeExact(0x12345678, 0x9ABCDEF0, 0));

        MethodHandle rotr64 = LlvmToBytecodeCompiler.compileIr(ir, "rotr64");
        assertEquals(Long.rotateRight(0x0123456789ABCDEFL, 12), (long) rotr64.invokeExact(0x0123456789ABCDEFL, 12L));

        MethodHandle fshl64 = LlvmToBytecodeCompiler.compileIr(ir, "fshl64");
        assertEquals(0x23456789ABCDEF01L, (long) fshl64.invokeExact(0x0123456789ABCDEFL, 0x0100000000000000L, 8L));
        assertEquals(0x0123456789ABCDEFL, (long) fshl64.invokeExact(0x0123456789ABCDEFL, 0xFEDCBA9876543210L, 0L));

        MethodHandle fshr64 = LlvmToBytecodeCompiler.compileIr(ir, "fshr64");
        assertEquals(0xEFFEDCBA98765432L, (long) fshr64.invokeExact(0x0123456789ABCDEFL, 0xFEDCBA9876543210L, 8L));
        assertEquals(0xFEDCBA9876543210L, (long) fshr64.invokeExact(0x0123456789ABCDEFL, 0xFEDCBA9876543210L, 0L));

        assertEquals((byte) 0x80, (int) LlvmToBytecodeCompiler.compileIr(ir, "bitrev8").invokeExact(0x01));
        assertEquals((short) 0x8000, (int) LlvmToBytecodeCompiler.compileIr(ir, "bitrev16").invokeExact(0x0001));
        assertEquals(Integer.reverse(0x12345678), (int) LlvmToBytecodeCompiler.compileIr(ir, "bitrev32").invokeExact(0x12345678));
        assertEquals(Long.reverse(0x0123456789ABCDEFL), (long) LlvmToBytecodeCompiler.compileIr(ir, "bitrev64").invokeExact(0x0123456789ABCDEFL));
    }

    @Test
    void supportsFloatMathIntrinsics() throws Throwable {
        String ir = """
                define float @floor32(float %x) {
                entry:
                  %r = call float @llvm.floor.f32(float %x)
                  ret float %r
                }

                define double @ceil64(double %x) {
                entry:
                  %r = call double @llvm.ceil.f64(double %x)
                  ret double %r
                }

                define float @trunc32(float %x) {
                entry:
                  %r = call float @llvm.trunc.f32(float %x)
                  ret float %r
                }

                define double @round64(double %x) {
                entry:
                  %r = call double @llvm.round.f64(double %x)
                  ret double %r
                }

                define double @rint64(double %x) {
                entry:
                  %r = call double @llvm.rint.f64(double %x)
                  ret double %r
                }

                define float @nearbyint32(float %x) {
                entry:
                  %r = call float @llvm.nearbyint.f32(float %x)
                  ret float %r
                }

                define float @copysign32(float %a, float %b) {
                entry:
                  %r = call float @llvm.copysign.f32(float %a, float %b)
                  ret float %r
                }

                define double @sin64(double %x) {
                entry:
                  %r = call double @llvm.sin.f64(double %x)
                  ret double %r
                }

                define float @cos32(float %x) {
                entry:
                  %r = call float @llvm.cos.f32(float %x)
                  ret float %r
                }

                define double @exp64(double %x) {
                entry:
                  %r = call double @llvm.exp.f64(double %x)
                  ret double %r
                }

                define double @exp2_64(double %x) {
                entry:
                  %r = call double @llvm.exp2.f64(double %x)
                  ret double %r
                }

                define double @log64(double %x) {
                entry:
                  %r = call double @llvm.log.f64(double %x)
                  ret double %r
                }

                define double @log2_64(double %x) {
                entry:
                  %r = call double @llvm.log2.f64(double %x)
                  ret double %r
                }

                define float @pow32(float %a, float %b) {
                entry:
                  %r = call float @llvm.pow.f32(float %a, float %b)
                  ret float %r
                }

                define double @pow64(double %a, double %b) {
                entry:
                  %r = call double @llvm.pow.f64(double %a, double %b)
                  ret double %r
                }

                define float @minimum32(float %a, float %b) {
                entry:
                  %r = call float @llvm.minimum.f32(float %a, float %b)
                  ret float %r
                }
                """;
        assertEquals(2.0f, (float) LlvmToBytecodeCompiler.compileIr(ir, "floor32").invokeExact(2.9f));
        assertEquals(-3.0f, (float) LlvmToBytecodeCompiler.compileIr(ir, "floor32").invokeExact(-2.1f));

        assertEquals(3.0, (double) LlvmToBytecodeCompiler.compileIr(ir, "ceil64").invokeExact(2.1));
        assertEquals(-2.0, (double) LlvmToBytecodeCompiler.compileIr(ir, "ceil64").invokeExact(-2.9));

        MethodHandle trunc32 = LlvmToBytecodeCompiler.compileIr(ir, "trunc32");
        assertEquals(2.0f, (float) trunc32.invokeExact(2.9f));
        assertEquals(-2.0f, (float) trunc32.invokeExact(-2.9f));

        MethodHandle round64 = LlvmToBytecodeCompiler.compileIr(ir, "round64");
        assertEquals(3.0, (double) round64.invokeExact(2.5));
        assertEquals(-3.0, (double) round64.invokeExact(-2.5));

        assertEquals(2.0, (double) LlvmToBytecodeCompiler.compileIr(ir, "rint64").invokeExact(2.5));
        assertEquals(4.0f, (float) LlvmToBytecodeCompiler.compileIr(ir, "nearbyint32").invokeExact(3.5f));

        MethodHandle copysign32 = LlvmToBytecodeCompiler.compileIr(ir, "copysign32");
        assertEquals(-3.5f, (float) copysign32.invokeExact(3.5f, -1.0f));
        assertEquals(3.5f, (float) copysign32.invokeExact(-3.5f, 1.0f));

        assertEquals(Math.sin(1.2), (double) LlvmToBytecodeCompiler.compileIr(ir, "sin64").invokeExact(1.2), 1e-12);
        assertEquals((float) Math.cos(0.75), (float) LlvmToBytecodeCompiler.compileIr(ir, "cos32").invokeExact(0.75f), 1e-6f);
        assertEquals(Math.exp(1.5), (double) LlvmToBytecodeCompiler.compileIr(ir, "exp64").invokeExact(1.5), 1e-12);
        assertEquals(8.0, (double) LlvmToBytecodeCompiler.compileIr(ir, "exp2_64").invokeExact(3.0), 1e-12);
        assertEquals(Math.log(5.0), (double) LlvmToBytecodeCompiler.compileIr(ir, "log64").invokeExact(5.0), 1e-12);
        assertEquals(3.0, (double) LlvmToBytecodeCompiler.compileIr(ir, "log2_64").invokeExact(8.0), 1e-12);
        assertEquals(8.0f, (float) LlvmToBytecodeCompiler.compileIr(ir, "pow32").invokeExact(2.0f, 3.0f), 1e-6f);
        assertEquals(Math.pow(2.5, 3.5), (double) LlvmToBytecodeCompiler.compileIr(ir, "pow64").invokeExact(2.5, 3.5), 1e-12);

        MethodHandle min32 = LlvmToBytecodeCompiler.compileIr(ir, "minimum32");
        assertTrue(Float.isNaN((float) min32.invokeExact(Float.NaN, 5.0f)));
        assertEquals(2.0f, (float) min32.invokeExact(2.0f, 5.0f));
    }

    @Test
    void minimumMaximumVectorizeAndPreserveIeee754Semantics() throws Throwable {
        String minIr = """
                define void @min_loop(ptr %a, ptr %b, ptr %out, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i64 [ 0, %entry ], [ %i.next, %loop ]
                  %pa = getelementptr inbounds float, ptr %a, i64 %i
                  %pb = getelementptr inbounds float, ptr %b, i64 %i
                  %po = getelementptr inbounds float, ptr %out, i64 %i
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %r = call float @llvm.minimum.f32(float %va, float %vb)
                  store float %r, ptr %po, align 4
                  %i.next = add i64 %i, 1
                  %ext = zext i32 %n to i64
                  %cont = icmp slt i64 %i.next, %ext
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                declare float @llvm.minimum.f32(float, float)
                """;
        String maxIr = minIr
                .replace("@min_loop", "@max_loop")
                .replace("@llvm.minimum.f32", "@llvm.maximum.f32");

        MethodHandle min = LlvmToBytecodeCompiler.compileIr(minIr, "min_loop");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
        assertEquals("minLoop", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

        MethodHandle max = LlvmToBytecodeCompiler.compileIr(maxIr, "max_loop");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
        assertEquals("maxLoop", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

        int n = 11; // 0..7 SIMD body, 8..10 scalar tail
        long bytes = (long) n * Float.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long out = Unsafe.allocateMemory(bytes);
        try {
            float[] av = new float[n];
            float[] bv = new float[n];
            // Vectorized lanes (0..7)
            av[0] = Float.NaN;     bv[0] = 3.0f;       // NaN propagation
            av[1] = 4.0f;           bv[1] = Float.NaN;  // NaN propagation (other side)
            av[2] = -0.0f;          bv[2] = 0.0f;       // signed zero
            av[3] = 0.0f;           bv[3] = -0.0f;      // signed zero (other side)
            av[4] = 5.0f;           bv[4] = 2.0f;
            av[5] = -3.0f;          bv[5] = -1.0f;
            av[6] = 1.25f;          bv[6] = 1.25f;
            av[7] = Float.POSITIVE_INFINITY; bv[7] = 9.0f;
            // Scalar tail (8..10)
            av[8] = Float.NaN;      bv[8] = -7.0f;      // NaN propagation in tail
            av[9] = -0.0f;          bv[9] = 0.0f;       // signed zero in tail
            av[10] = 6.0f;          bv[10] = -2.0f;

            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(a + (long) i * Float.BYTES, av[i]);
                Unsafe.putFloat(b + (long) i * Float.BYTES, bv[i]);
            }

            min.invokeExact(a, b, out, n);
            for (int i = 0; i < n; i++) {
                float res = Unsafe.getFloat(out + (long) i * Float.BYTES);
                if (Float.isNaN(av[i]) || Float.isNaN(bv[i])) {
                    assertTrue(Float.isNaN(res), "minimum NaN propagation at index " + i);
                } else if (av[i] == 0.0f && bv[i] == 0.0f) {
                    assertEquals(Float.floatToRawIntBits(-0.0f), Float.floatToRawIntBits(res),
                            "minimum -0.0f vs +0.0f at index " + i);
                } else {
                    assertEquals(Math.min(av[i], bv[i]), res, 0.0f, "minimum normal at index " + i);
                }
            }

            max.invokeExact(a, b, out, n);
            for (int i = 0; i < n; i++) {
                float res = Unsafe.getFloat(out + (long) i * Float.BYTES);
                if (Float.isNaN(av[i]) || Float.isNaN(bv[i])) {
                    assertTrue(Float.isNaN(res), "maximum NaN propagation at index " + i);
                } else if (av[i] == 0.0f && bv[i] == 0.0f) {
                    assertEquals(Float.floatToRawIntBits(0.0f), Float.floatToRawIntBits(res),
                            "maximum -0.0f vs +0.0f at index " + i);
                } else {
                    assertEquals(Math.max(av[i], bv[i]), res, 0.0f, "maximum normal at index " + i);
                }
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(out);
        }

        // llvm.fminimumnum/fmaximumnum: no nnan => not vectorized, scalar NaN fallback
        String minNumNoNnan = """
                define void @minnum_loop(ptr %a, ptr %b, ptr %out, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i64 [ 0, %entry ], [ %i.next, %loop ]
                  %pa = getelementptr inbounds float, ptr %a, i64 %i
                  %pb = getelementptr inbounds float, ptr %b, i64 %i
                  %po = getelementptr inbounds float, ptr %out, i64 %i
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %r = call float @llvm.fminimumnum.f32(float %va, float %vb)
                  store float %r, ptr %po, align 4
                  %i.next = add i64 %i, 1
                  %ext = zext i32 %n to i64
                  %cont = icmp slt i64 %i.next, %ext
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                declare float @llvm.fminimumnum.f32(float, float)
                """;
        String maxNumNoNnan = minNumNoNnan
                .replace("@minnum_loop", "@maxnum_loop")
                .replace("@llvm.fminimumnum.f32", "@llvm.fmaximumnum.f32");

        MethodHandle minNumScalar = LlvmToBytecodeCompiler.compileIr(minNumNoNnan, "minnum_loop");
        assertFalse(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
        MethodHandle maxNumScalar = LlvmToBytecodeCompiler.compileIr(maxNumNoNnan, "maxnum_loop");
        assertFalse(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());

        long a2 = Unsafe.allocateMemory(bytes);
        long b2 = Unsafe.allocateMemory(bytes);
        long out2 = Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(a2 + (long) i * Float.BYTES, (i % 2 == 0) ? Float.NaN : (float) i);
                Unsafe.putFloat(b2 + (long) i * Float.BYTES, (i % 2 == 0) ? (float) (i + 10) : Float.NaN);
                Unsafe.putFloat(out2 + (long) i * Float.BYTES, 0.0f);
            }

            minNumScalar.invokeExact(a2, b2, out2, n);
            for (int i = 0; i < n; i++) {
                float res = Unsafe.getFloat(out2 + (long) i * Float.BYTES);
                float expected = (i % 2 == 0) ? (float) (i + 10) : (float) i;
                assertEquals(expected, res, 0.0f, "fminimumnum scalar NaN fallback at index " + i);
            }

            maxNumScalar.invokeExact(a2, b2, out2, n);
            for (int i = 0; i < n; i++) {
                float res = Unsafe.getFloat(out2 + (long) i * Float.BYTES);
                float expected = (i % 2 == 0) ? (float) (i + 10) : (float) i;
                assertEquals(expected, res, 0.0f, "fmaximumnum scalar NaN fallback at index " + i);
            }

            // nnan => vectorized, exact results on finite inputs across 0..10
            String minNumNnan = minNumNoNnan
                    .replace("@minnum_loop", "@minnum_nnan_loop")
                    .replace("call float @llvm.fminimumnum.f32", "call nnan float @llvm.fminimumnum.f32");
            String maxNumNnan = maxNumNoNnan
                    .replace("@maxnum_loop", "@maxnum_nnan_loop")
                    .replace("call float @llvm.fmaximumnum.f32", "call nnan float @llvm.fmaximumnum.f32");

            MethodHandle minNumNnanH = LlvmToBytecodeCompiler.compileIr(minNumNnan, "minnum_nnan_loop");
            assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
            assertEquals("minLoop", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

            MethodHandle maxNumNnanH = LlvmToBytecodeCompiler.compileIr(maxNumNnan, "maxnum_nnan_loop");
            assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
            assertEquals("maxLoop", LlvmToBytecodeCompiler.lastHyperLaneReport().pattern());

            for (int i = 0; i < n; i++) {
                Unsafe.putFloat(a2 + (long) i * Float.BYTES, (float) (i * 3 - 7));
                Unsafe.putFloat(b2 + (long) i * Float.BYTES, (float) (10 - i * 2));
            }

            minNumNnanH.invokeExact(a2, b2, out2, n);
            for (int i = 0; i < n; i++) {
                float av2 = (float) (i * 3 - 7);
                float bv2 = (float) (10 - i * 2);
                assertEquals(Math.min(av2, bv2), Unsafe.getFloat(out2 + (long) i * Float.BYTES), 0.0f,
                        "fminimumnum nnan at index " + i);
            }

            maxNumNnanH.invokeExact(a2, b2, out2, n);
            for (int i = 0; i < n; i++) {
                float av2 = (float) (i * 3 - 7);
                float bv2 = (float) (10 - i * 2);
                assertEquals(Math.max(av2, bv2), Unsafe.getFloat(out2 + (long) i * Float.BYTES), 0.0f,
                        "fmaximumnum nnan at index " + i);
            }
        } finally {
            Unsafe.freeMemory(a2);
            Unsafe.freeMemory(b2);
            Unsafe.freeMemory(out2);
        }
    }
}