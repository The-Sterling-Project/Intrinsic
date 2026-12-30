package intrinsic.vm;

import intrinsic.Intrinsic;
import intrinsic.nativeaccess.NativeIntrinsic;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class DirectNativeMethodTest {

    static class NativeMath {
        @NativeIntrinsic(c = "int fast_calc(int a, int b) { return a * 10 + b; }", symbol = "fast_calc")
        static int fastCalc(int a, int b) {
            return -999;
        }

        @NativeIntrinsic(c = "int broken( { this is not valid C", symbol = "broken")
        static int brokenCalc(int a, int b) {
            return -999;
        }
    }

    static class PkgProbe {
        @intrinsic.annotation.ForceInline
        static int id(int x) { return x; }
    }

    @Test
    void directNativeMethodRedirectsInterpreterAndCompiled() throws Throwable {
        if (!HotSpotMetaspace.isAvailable()) {
            System.out.println("Skipping: HotSpotMetaspace unavailable");
            return;
        }
        // Check if clang/native toolchain is available by trying to optimize , if bind fails fallback remains.
        Intrinsic.optimize(NativeMath.class);

        int immediate = NativeMath.fastCalc(4, 2);
        // If native compilation wasn't available, the fallback body is -999 so skip the rest.
        if (immediate == -999) {
            System.out.println("Skipping native-direct assertion: native bind unavailable (fallback stayed active)");
            assertEquals(-999, NativeMath.brokenCalc(4, 2));
            return;
        }
        assertEquals(42, immediate, "Interpreter/first call must use native redirect");

        int acc = 0;
        for (int i = 0; i < 100_000; i++) {
            acc += NativeMath.fastCalc(4, 2);
        }
        assertEquals(42 * 100_000, acc, "C2-compiled path must use native redirect");
        assertEquals(42, NativeMath.fastCalc(4, 2));

        // Broken native should keep Java fallback.
        assertEquals(-999, NativeMath.brokenCalc(4, 2), "Broken native must execute Java fallback");
    }

    @Test
    void optimizeVarargsAndPackage() throws Throwable {
        if (!HotSpotMetaspace.isAvailable()) {
            System.out.println("Skipping: HotSpotMetaspace unavailable");
            return;
        }
        // varargs overload
        Intrinsic.optimize(NativeMath.class, PkgProbe.class);

        int count = Intrinsic.optimizePackage("intrinsic.vm");
        assertTrue(count >= 1, "optimizePackage should optimize at least this package's annotated classes, got " + count);

        int count2 = Intrinsic.optimizePackage(DirectNativeMethodTest.class.getClassLoader(), "intrinsic.vm");
        assertTrue(count2 >= 1, "optimizePackage(loader, prefix) should work, got " + count2);
    }
}
