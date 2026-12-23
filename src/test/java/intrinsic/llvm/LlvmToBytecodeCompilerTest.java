package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import intrinsic.llvm.LlvmIr.*;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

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

                // sum requires reassoc/fast on the accumulating fadd (strict IEEE-754 parity)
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
                    #include \"config.h\"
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
        // skipSide branches to exit, but exit phi only lists the loop edge (no skip incoming).
        // Vectorization must be skipped cleanly (no crash in emitPhiCopies).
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
        // HyperLane tracks noalias params in IR, but auto-vectorization is also allowed for standard C-style
        // pointer kernels; callers must satisfy the documented non-overlap / exact-in-place buffer contract.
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
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(out);
        }
    }

    @Test
    void hyperLaneHandlesWindowsStyleI64WidenedInductionLoop() throws Throwable {
        // Windows/x64 clang can widen induction to i64 with a preheader zext of the trip count.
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
        // LLVM 22/23 can canonicalize float GEPs to i8 byte GEP + shl/mul index scaling.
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
}
