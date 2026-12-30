package intrinsic.jvmci;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.ValueLayout;
import java.lang.reflect.Method;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.*;

class JvmciNativeInstallerTest {

    @BeforeAll
    static void requireClang() {
        Assumptions.assumeTrue(clangAvailable(), "clang not available");
    }

    private static boolean clangAvailable() {
        try {
            Process p = new ProcessBuilder("clang", "--version").redirectErrorStream(true).start();
            boolean ok = p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0;
            if (!ok && p.isAlive()) p.destroyForcibly();
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    private static int addMul(int a, int b, int c) {
        return -999;
    }

    private static float scaleSum(long addr, int len, float scale) {
        return -999.0f;
    }

    @Test
    void installsCCodeBlobWhenJvmciAvailable() throws Exception {
        Assumptions.assumeTrue(JvmciNativeInstaller.isAvailable(),
                "JVMCI not available: " + JvmciNativeInstaller.initializationError());

        Method target = JvmciNativeInstallerTest.class.getDeclaredMethod("addMul", int.class, int.class, int.class);
        String cSource = """
                \
                int add_mul(int a, int b, int c) {
                    return a * b + c;
                }
                """;

        JvmciNativeInstaller.InstallResult result = JvmciNativeInstaller.installC(cSource, "add_mul", target);
        assertNotNull(result);
        assertTrue(result.codeSize() > 0);
        assertNotNull(result.symbol());
    }

    @Test
    void bindsFloatPointerKernelThroughFfmCritical() throws Throwable {
        String cSource = """
                \
                #include <stdint.h>
                float scale_sum(uint64_t data_addr, long long len, float scale) {
                    const float* data = (const float*)(uintptr_t)data_addr;
                    float sum = 0.0f;
                    for (long long i = 0; i < len; i++) {
                        sum += data[i];
                    }
                    return sum * scale;
                }
                """;

        JvmciNativeInstaller.BindResult bind = JvmciNativeInstaller.bindSharedLibraryC(
                cSource,
                "scale_sum",
                FunctionDescriptor.of(ValueLayout.JAVA_FLOAT, ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG, ValueLayout.JAVA_FLOAT));
        assertNotNull(bind);
        assertNotNull(bind.handle());
        assertNotNull(bind.libraryFile());
        if (!System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
            assertFalse(Files.exists(bind.libraryFile()), "loaded temp library should be unlinked on POSIX");
        }

        int count = 8;
        long bytes = (long) count * Float.BYTES;
        long mem = intrinsic.internal.misc.Unsafe.allocateMemory(bytes);
        try {
            float expectedSum = 0.0f;
            for (int i = 0; i < count; i++) {
                float v = i + 0.5f;
                intrinsic.internal.misc.Unsafe.putFloat(mem + (long) i * Float.BYTES, v);
                expectedSum += v;
            }
            float got = (float) bind.handle().invoke(mem, (long) count, 2.0f);
            assertEquals(expectedSum * 2.0f, got, 0.0001f);
        } finally {
            intrinsic.internal.misc.Unsafe.freeMemory(mem);
        }
    }

    @Test
    void fallsBackToFfmBindingWhenJvmciUnavailable() throws Throwable {
        String cSource = """
                \
                int add_mul(int a, int b, int c) {
                    return a * b + c;
                }
                """;
        JvmciNativeInstaller.BindResult bind = JvmciNativeInstaller.bindSharedLibraryC(
                cSource,
                "add_mul",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
        assertNotNull(bind);
        assertNotNull(bind.handle());
        if (!System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
            assertFalse(Files.exists(bind.libraryFile()), "loaded temp library should be unlinked on POSIX");
        }
        int out = (int) bind.handle().invoke(3, 4, 5);
        assertEquals(17, out);
    }

    @Test
    void installOrBindUsesFfmWhenJvmciUnavailable() throws Throwable {
        String cSource = """
                \
                int add_mul(int a, int b, int c) {
                    return a * b + c;
                }
                """;
        Method target = JvmciNativeInstallerTest.class.getDeclaredMethod("addMul", int.class, int.class, int.class);
        JvmciNativeInstaller.BindResult bind = JvmciNativeInstaller.installOrBindC(
                cSource,
                "add_mul",
                target,
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
        assertNotNull(bind);
        if (bind.handle() != null) {
            if (!System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
                assertFalse(Files.exists(bind.libraryFile()), "loaded temp library should be unlinked on POSIX");
            }
            int out = (int) bind.handle().invoke(3, 4, 5);
            assertEquals(17, out);
        }
    }

    interface CMath {
        @intrinsic.nativeaccess.NativeIntrinsic(
                c = "int add_mul(int a, int b, int c) { return a * b + c; }",
                symbol = "add_mul")
        int addMul(int a, int b, int c);
    }

    static final class CMathBind {
        @intrinsic.nativeaccess.NativeIntrinsic(
                c = "int add_mul(int a, int b, int c) { return a * b + c; }",
                symbol = "add_mul")
        static int addMul(int a, int b, int c) {
            throw new UnsupportedOperationException("not bound");
        }
    }

    static final class CMathFallback {
        @intrinsic.nativeaccess.NativeIntrinsic(
                c = "int broken( { this is not valid C",
                symbol = "broken",
                fallback = "fallback")
        static int broken(int x) {
            throw new UnsupportedOperationException("not bound");
        }

        static int fallback(int x) {
            return x + 42;
        }
    }

    @Test
    void nativeIntrinsicInlineCWorksWithCreate() throws Throwable {
        CMath math = intrinsic.nativeaccess.NativeIntrinsicBinder.create(CMath.class);
        assertEquals(17, math.addMul(3, 4, 5));
        assertEquals(-7, math.addMul(2, -5, 3));
    }

    @Test
    void nativeIntrinsicInlineCWorksWithBind() throws Throwable {
        java.lang.invoke.MethodHandle mh = intrinsic.nativeaccess.NativeIntrinsicBinder.bind(CMathBind.class, "addMul");
        int out = (int) mh.invoke(3, 4, 5);
        assertEquals(17, out);
    }

    @Test
    void nativeIntrinsicSourceFallsBackWhenCompilationFails() throws Throwable {
        java.lang.invoke.MethodHandle mh = intrinsic.nativeaccess.NativeIntrinsicBinder.bind(CMathFallback.class, "broken");
        int out = (int) mh.invoke(8);
        assertEquals(50, out);
    }
}
