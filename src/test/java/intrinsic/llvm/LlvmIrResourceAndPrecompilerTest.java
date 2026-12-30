package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LlvmIrResourceAndPrecompilerTest {

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void compileIrResourceLoadsBundledLlAndVectorizesWithoutClang() throws Throwable {
        MethodHandle fn = LlvmToBytecodeCompiler.compileIrResource(
                LlvmIrResourceAndPrecompilerTest.class,
                "/intrinsic/llvm/add_f32.ll",
                "add_f32");

        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected HyperLane vectorization, got: " + report);
        assertEquals("addLoop", report.pattern());

        Random rng = new Random(7L);
        for (int n : new int[]{0, 1, 7, 8, 9, 31, 128}) {
            long bytes = Math.max(4L, (long) n * Float.BYTES);
            long a = Unsafe.allocateMemory(bytes);
            long b = Unsafe.allocateMemory(bytes);
            long out = Unsafe.allocateMemory(bytes);
            try {
                float[] expected = new float[n];
                for (int i = 0; i < n; i++) {
                    float av = rng.nextFloat() * 20.0f - 10.0f;
                    float bv = rng.nextFloat() * 20.0f - 10.0f;
                    putFloat(a, i, av);
                    putFloat(b, i, bv);
                    expected[i] = av + bv;
                }

                fn.invokeExact(a, b, out, n);
                for (int i = 0; i < n; i++) {
                    assertEquals(expected[i], getFloat(out, i), 1e-6f, "n=" + n + " i=" + i);
                }
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
                Unsafe.freeMemory(out);
            }
        }
    }

    @Test
    void kernelPrecompilerEmitsLlResources(@TempDir Path tempDir) throws Throwable {
        Assumptions.assumeTrue(LlvmToBytecodeCompiler.isClangAvailable(), "clang not available");

        Path srcDir = tempDir.resolve("src");
        Path outDir = tempDir.resolve("out");
        Path nested = srcDir.resolve("nested");
        Files.createDirectories(nested);

        Path cFile = nested.resolve("add_f32.c");
        Files.writeString(cFile,
                """
                void add_f32(const float* a, const float* b, float* out, int n) {
                    for (int i = 0; i < n; i++) {
                        out[i] = a[i] + b[i];
                    }
                }
                """);

        KernelPrecompiler.precompileDirectory(srcDir, outDir);

        Path llFile = outDir.resolve("nested/add_f32.ll");
        assertTrue(Files.isRegularFile(llFile), "Expected precompiled .ll resource");

        String ir = Files.readString(llFile);
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "add_f32");

        long a = Unsafe.allocateMemory(4L * Float.BYTES);
        long b = Unsafe.allocateMemory(4L * Float.BYTES);
        long out = Unsafe.allocateMemory(4L * Float.BYTES);
        try {
            putFloat(a, 0, 1.5f);
            putFloat(a, 1, 2.0f);
            putFloat(a, 2, -3.0f);
            putFloat(a, 3, 4.25f);
            putFloat(b, 0, 10.0f);
            putFloat(b, 1, 0.5f);
            putFloat(b, 2, 8.0f);
            putFloat(b, 3, -1.25f);

            fn.invokeExact(a, b, out, 4);

            assertEquals(11.5f, getFloat(out, 0), 1e-6f);
            assertEquals(2.5f, getFloat(out, 1), 1e-6f);
            assertEquals(5.0f, getFloat(out, 2), 1e-6f);
            assertEquals(3.0f, getFloat(out, 3), 1e-6f);
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(out);
        }
    }

    private static void putFloat(long addr, int index, float value) {
        Unsafe.putIntUnaligned(null, addr + (long) index * Float.BYTES, Float.floatToRawIntBits(value));
    }

    private static float getFloat(long addr, int index) {
        return Float.intBitsToFloat(Unsafe.getIntUnaligned(null, addr + (long) index * Float.BYTES));
    }
}
