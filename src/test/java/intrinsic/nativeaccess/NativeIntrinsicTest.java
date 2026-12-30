package intrinsic.nativeaccess;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class NativeIntrinsicTest {
    static class FallbackTarget {
        @NativeIntrinsic(symbol = "definitely_missing_symbol_intrinsic_xyz", fallback = "scalarFallback")
        static int missing(int a) {
            return -999;
        }

        static int scalarFallback(int a) {
            return a + 1;
        }
    }

    static class MissingNoFallback {
        @NativeIntrinsic(symbol = "definitely_missing_symbol_intrinsic_xyz", fallback = "")
        static int missing(int a) { return 0; }
    }

    @Test
    void enableNativeAccessDoesNotThrow() {
        NativeIntrinsicBinder.enableNativeAccess(NativeIntrinsicTest.class.getModule());
        assertNotNull(NativeIntrinsicTest.class.getModule());
    }

    @Test
    void fallbackRoutesWhenSymbolMissing() throws Throwable {
        MethodHandle mh = NativeIntrinsicBinder.bind(FallbackTarget.class, "missing",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
        int r = (int) mh.invokeExact(41);
        assertEquals(42, r);
    }

    @Test
    void missingSymbolWithoutFallbackThrows() {
        RuntimeException e = assertThrows(RuntimeException.class, () -> NativeIntrinsicBinder.bind(MissingNoFallback.class, "missing",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)));
        assertTrue(e.getMessage().contains("definitely_missing_symbol_intrinsic_xyz") || e.getCause() != null);
    }

    @Test
    void bindDefaultLookupSymbolAndCall() throws Throwable {
        Optional<MemorySegment> strlen = Linker.nativeLinker().defaultLookup().find("strlen");
        if (strlen.isEmpty()) strlen = SymbolLookup.loaderLookup().find("strlen");
        if (strlen.isEmpty()) {
            return;
        }
        MethodHandle mh = Linker.nativeLinker().downcallHandle(strlen.get(),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS),
                Linker.Option.critical(false));
        try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
            MemorySegment cstr = arena.allocateFrom("hello");
            long len = (long) mh.invokeExact(cstr);
            assertEquals(5L, len);
        }
    }

    static class BadOptions {
        @NativeIntrinsic(symbol = "strlen", critical = false, allowHeapAccess = true)
        static long bad(byte[] s) { return -1; }
    }

    static class ByteArrayBind {
        @NativeIntrinsic(symbol = "strlen", critical = true, allowHeapAccess = true)
        static long strlen(byte[] s) { return -1; }
    }

    @Test
    void invalidCriticalHeapComboByAnnotationValidation() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> NativeIntrinsicBinder.bind(BadOptions.class, "bad", FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS)));
        assertTrue(e.getMessage().contains("allowHeapAccess"));
        IllegalArgumentException e2 = assertThrows(IllegalArgumentException.class,
                () -> NativeIntrinsicBinder.bindMachineCode(new byte[]{(byte)0xC3}, FunctionDescriptor.ofVoid(), false, true));
        assertTrue(e2.getMessage().contains("allowHeapAccess"));
    }

    @Test
    void primitiveArrayParameterAdaptationWorks() throws Throwable {
        Optional<MemorySegment> strlen = Linker.nativeLinker().defaultLookup().find("strlen");
        if (strlen.isEmpty()) strlen = SymbolLookup.loaderLookup().find("strlen");
        if (strlen.isEmpty()) return;
        MethodHandle mh = NativeIntrinsicBinder.bind(ByteArrayBind.class, "strlen",
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
        long len = (long) mh.invokeExact(new byte[]{'h','e','l','l','o',0});
        assertEquals(5L, len);
    }

    @Test
    void bindMachineCodeExecutesPlatformAddStub() throws Throwable {
        String os = System.getProperty("os.name", "").toLowerCase();
        String arch = System.getProperty("os.arch", "").toLowerCase();
        boolean windows = os.contains("win");
        boolean arm64 = arch.contains("aarch64") || arch.contains("arm64");
        byte[] code;
        if (arm64) {
            code = new byte[] { 0x00, 0x00, 0x01, 0x0b, (byte) 0xc0, 0x03, 0x5f, (byte) 0xd6 };
        } else if (windows) {
            code = new byte[] { (byte) 0x8d, 0x04, 0x11, (byte) 0xc3 };
        } else {
            code = new byte[] { (byte) 0x8d, 0x04, 0x37, (byte) 0xc3 };
        }
        MethodHandle mh = NativeIntrinsicBinder.bindMachineCode(code,
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT),
                false, false);
        int r = (int) mh.invokeExact(20, 22);
        assertEquals(42, r);
    }

    public interface MissingFallbackOps {
        @NativeIntrinsic(symbol = "definitely_missing_symbol_intrinsic_xyz", fallback = "scalarFallback")
        int missing(int a);

        static int scalarFallback(int a) {
            return a + 100;
        }
    }

    public interface BadSpecNoAnnotation {
        int nope(int a);
    }

    @Test
    void createRoutesMissingLibraryToInterfaceFallback() {
        MissingFallbackOps ops = NativeIntrinsicBinder.create(MissingFallbackOps.class);
        assertEquals(142, ops.missing(42));
        Class<?> impl = ops.getClass();
        assertTrue(impl.isHidden());
        assertTrue(MissingFallbackOps.class.isAssignableFrom(impl));
        try {
            Class<?> base = NativeIntrinsicBinder.baseInvokerFor(ops);
            assertNotNull(base);
            assertTrue(base.isHidden());
            assertEquals("java.lang.invoke", base.getPackageName());
            assertNotNull(base.getDeclaredField("TARGETS").getAnnotation(jdk.internal.vm.annotation.Stable.class));
            assertNotNull(base.getDeclaredMethod("invoke0", int.class).getAnnotation(jdk.internal.vm.annotation.ForceInline.class));
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    @Test
    void createRejectsInvalidSpec() {
        assertThrows(IllegalArgumentException.class, () -> NativeIntrinsicBinder.create(null));
        assertThrows(IllegalArgumentException.class, () -> NativeIntrinsicBinder.create(String.class));
        assertThrows(IllegalArgumentException.class, () -> NativeIntrinsicBinder.create(BadSpecNoAnnotation.class));
    }

    static class PrivateFallbackBind {
        @NativeIntrinsic(library = "missing_explicit_intrinsic_lib_zzz", symbol = "strlen", critical = true, allowHeapAccess = true, fallback = "privFallback")
        static long strlen(byte[] s) { return -1; }

        private static long privFallback(byte[] s) { return 777L; }
    }

    static class OverloadedBind {
        @NativeIntrinsic(library = "missing_explicit_intrinsic_lib_zzz", symbol = "nope", fallback = "fbInt")
        static int call(int x) { return -1; }

        @NativeIntrinsic(library = "missing_explicit_intrinsic_lib_zzz", symbol = "nope", fallback = "fbLong")
        static long call(long x) { return -1L; }

        private static int fbInt(int x) { return x + 1; }
        private static long fbLong(long x) { return x + 2L; }
    }

    public interface DefaultMethodOps {
        @NativeIntrinsic(symbol = "definitely_missing_symbol_intrinsic_xyz", fallback = "fb")
        int base(int a);

        default int doubled(int a) {
            return base(a) * 2;
        }

        static int fb(int a) {
            return a + 5;
        }
    }

    @Test
    void explicitMissingLibraryDoesNotFallBackToLibcAndAllowsPrivateFallback() throws Throwable {
        MethodHandle mh = NativeIntrinsicBinder.bind(PrivateFallbackBind.class, "strlen",
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
        assertEquals(777L, (long) mh.invokeExact(new byte[]{'h', 'i', 0}));
    }

    @Test
    void bindSupportsOverloadedMethodsViaMethodType() throws Throwable {
        MethodHandle intMh = NativeIntrinsicBinder.bind(OverloadedBind.class, "call",
                java.lang.invoke.MethodType.methodType(int.class, int.class),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
        MethodHandle longMh = NativeIntrinsicBinder.bind(OverloadedBind.class, "call",
                java.lang.invoke.MethodType.methodType(long.class, long.class),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG));
        assertEquals(11, (int) intMh.invokeExact(10));
        assertEquals(12L, (long) longMh.invokeExact(10L));
        assertThrows(IllegalArgumentException.class, () -> NativeIntrinsicBinder.bind(OverloadedBind.class, "call",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)));
    }

    @Test
    void createPreservesInterfaceDefaultMethods() {
        DefaultMethodOps ops = NativeIntrinsicBinder.create(DefaultMethodOps.class);
        assertEquals(15, ops.base(10));
        assertEquals(30, ops.doubled(10));
    }

    static class BoolArrayParamBind {
        @NativeIntrinsic(symbol = "nope_bool_arr", fallback = "fb", critical = true, allowHeapAccess = true)
        static int bad(boolean[] x) { return -1; }
        static int fb(boolean[] x) { return x == null ? -1 : x.length; }
    }

    static class IntArrayReturnBind {
        @NativeIntrinsic(symbol = "nope_arr_ret", fallback = "fb")
        static int[] bad(int x) { return null; }
        static int[] fb(int x) { return new int[]{x}; }
    }

    interface BoolArrayParamOps {
        @NativeIntrinsic(symbol = "nope_bool_arr", fallback = "fb", critical = true, allowHeapAccess = true)
        int bad(boolean[] x);
        static int fb(boolean[] x) { return x == null ? -1 : x.length; }
    }

    interface IntArrayReturnOps {
        @NativeIntrinsic(symbol = "nope_arr_ret", fallback = "fb")
        int[] bad(int x);
        static int[] fb(int x) { return new int[]{x}; }
    }

    interface PrimitiveArrayOps {
        @NativeIntrinsic(symbol = "nope_b", fallback = "fbB", critical = true, allowHeapAccess = true)
        int b(byte[] a);
        @NativeIntrinsic(symbol = "nope_s", fallback = "fbS", critical = true, allowHeapAccess = true)
        int s(short[] a);
        @NativeIntrinsic(symbol = "nope_c", fallback = "fbC", critical = true, allowHeapAccess = true)
        int c(char[] a);
        @NativeIntrinsic(symbol = "nope_i", fallback = "fbI", critical = true, allowHeapAccess = true)
        int i(int[] a);
        @NativeIntrinsic(symbol = "nope_l", fallback = "fbL", critical = true, allowHeapAccess = true)
        int l(long[] a);
        @NativeIntrinsic(symbol = "nope_f", fallback = "fbF", critical = true, allowHeapAccess = true)
        int f(float[] a);
        @NativeIntrinsic(symbol = "nope_d", fallback = "fbD", critical = true, allowHeapAccess = true)
        int d(double[] a);
        static int fbB(byte[] a) { return a.length; }
        static int fbS(short[] a) { return a.length; }
        static int fbC(char[] a) { return a.length; }
        static int fbI(int[] a) { return a.length; }
        static int fbL(long[] a) { return a.length; }
        static int fbF(float[] a) { return a.length; }
        static int fbD(double[] a) { return a.length; }
    }

    @Test
    void rejectsBooleanArrayParamsAndArrayReturnTypes() {
        assertThrows(IllegalArgumentException.class,
                () -> NativeIntrinsicBinder.bind(BoolArrayParamBind.class, "bad",
                        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS)));
        assertThrows(IllegalArgumentException.class, () -> NativeIntrinsicBinder.create(BoolArrayParamOps.class));

        assertThrows(IllegalArgumentException.class,
                () -> NativeIntrinsicBinder.bind(IntArrayReturnBind.class, "bad",
                        FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_INT)));
        assertThrows(IllegalArgumentException.class, () -> NativeIntrinsicBinder.create(IntArrayReturnOps.class));
    }

    static class BlankSymbolBind {
        @NativeIntrinsic(fallback = "fb")
        static int abs(int x) { return -999; }
        static int fb(int x) { return -1; }
    }

    @Test
    void blankSymbolDefaultsToMethodNameAndRecognizesCppExtensions() throws Throwable {
        var m = BlankSymbolBind.class.getDeclaredMethod("abs", int.class);
        NativeIntrinsic ann = m.getAnnotation(NativeIntrinsic.class);
        assertEquals("abs", NativeIntrinsicBinder.resolvedSymbolName(m, ann));

        assertTrue(NativeIntrinsicBinder.isCppFile("kernel.cpp"));
        assertTrue(NativeIntrinsicBinder.isCppFile("kernel.cc"));
        assertTrue(NativeIntrinsicBinder.isCppFile("kernel.cxx"));
        assertTrue(NativeIntrinsicBinder.isCppFile("kernel.C"));
        assertTrue(!NativeIntrinsicBinder.isCppFile("kernel.c"));
    }

    @Test
    void primitiveArrayParameterTypesStillWork() {
        PrimitiveArrayOps ops = NativeIntrinsicBinder.create(PrimitiveArrayOps.class);
        assertEquals(2, ops.b(new byte[]{1, 2}));
        assertEquals(2, ops.s(new short[]{1, 2}));
        assertEquals(2, ops.c(new char[]{'a', 'b'}));
        assertEquals(2, ops.i(new int[]{1, 2}));
        assertEquals(2, ops.l(new long[]{1L, 2L}));
        assertEquals(2, ops.f(new float[]{1f, 2f}));
        assertEquals(2, ops.d(new double[]{1d, 2d}));
    }
}
