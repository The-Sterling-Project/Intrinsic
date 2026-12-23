package intrinsic.nativeaccess;

import intrinsic.stable.StableValue;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import static org.junit.jupiter.api.Assertions.*;

public class NativeIntrinsicCIntegrationTest {
    private static final StableValue<MethodHandle> DOT = new StableValue<>();
    private static final StableValue<MethodHandle> CULL = new StableValue<>();
    private static final StableValue<MethodHandle> XOR = new StableValue<>();
    private static Path loadedLibrary;

    static class Native {
        @NativeIntrinsic(library = "", symbol = "dot_add_i32", critical = true, allowHeapAccess = true, fallback = "dotAddFallback")
        static int dot_add_i32(int[] a, int[] b, int[] out, int count) { return dotAddFallback(a, b, out, count); }

        static int dotAddFallback(int[] a, int[] b, int[] out, int count) {
            int sum = 0;
            for (int i = 0; i < count; i++) { out[i] = a[i] + b[i]; sum += out[i]; }
            return sum;
        }

        @NativeIntrinsic(library = "", symbol = "cull_sections_test", critical = true, allowHeapAccess = true, fallback = "cullFallback")
        static int cull_sections_test(float[] planes30, float[] cx, float[] cy, float[] cz, float halfExtent, int[] outVisible, int count) {
            return cullFallback(planes30, cx, cy, cz, halfExtent, outVisible, count);
        }

        static int cullFallback(float[] planes30, float[] cx, float[] cy, float[] cz, float halfExtent, int[] outVisible, int count) {
            return javaCull(planes30, cx, cy, cz, halfExtent, outVisible, count);
        }

        @NativeIntrinsic(library = "", symbol = "offheap_xor_sum", critical = true, allowHeapAccess = false)
        static long offheap_xor_sum(MemorySegment ptr, long len) { return -1; }

        @NativeIntrinsic(library = "missing_intrinsic_native_lib_zzz", symbol = "dot_add_i32", critical = true, allowHeapAccess = true, fallback = "dotAddFallback")
        static int missingLib(int[] a, int[] b, int[] out, int count) { return -99; }

        @NativeIntrinsic(library = "", symbol = "offheap_xor_sum", critical = true, allowHeapAccess = false)
        static long offheap_bad_heap(int[] heap, long len) { return -1; }
    }

    @BeforeAll
    static void compileAndBind() throws Exception {
        Path source = projectPath("src", "test", "native", "intrinsic_native_test.c");
        Assumptions.assumeTrue(Files.exists(source), "Missing C source: " + source);

        String platform = platformDir();
        String libName = libraryFileName();
        Path prebuilt = projectPath("src", "test", "resources", "native", platform, libName);
        Path lib = prebuilt;

        if (!Files.exists(lib)) {
            String compiler = findCompiler();
            Assumptions.assumeTrue(compiler != null, "No prebuilt native test binary for " + platform + " and no C compiler found");
            Path outDir = projectPath("build", "test-native", platform);
            Files.createDirectories(outDir);
            lib = outDir.resolve(libName);
            compile(compiler, source, lib);
        }

        loadedLibrary = lib.toAbsolutePath().normalize();
        System.load(loadedLibrary.toString());

        DOT.orElseSet(() -> NativeIntrinsicBinder.bind(Native.class, "dot_add_i32",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)));
        CULL.orElseSet(() -> NativeIntrinsicBinder.bind(Native.class, "cull_sections_test",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_FLOAT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)));
        XOR.orElseSet(() -> NativeIntrinsicBinder.bind(Native.class, "offheap_xor_sum",
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG)));
    }

    @Test
    void dotAddParityAcrossSizes() throws Throwable {
        Assumptions.assumeTrue(DOT.isSet(), "native library not loaded");
        for (int count : new int[]{0, 1, 17, 4096}) {
            int[] a = makeInts(count, 1);
            int[] b = makeInts(count, 2);
            int[] out = new int[count];
            int[] refOut = new int[count];
            int ref = javaDotAdd(a, b, refOut, count);
            int got = (int) DOT.get().invokeExact(a, b, out, count);
            assertEquals(ref, got);
            assertArrayEquals(refOut, out);
        }
    }

    @Test
    void cullParityAcrossSizes() throws Throwable {
        Assumptions.assumeTrue(CULL.isSet(), "native library not loaded");
        float[] planes30 = makePlanes();
        for (int count : new int[]{0, 1, 17, 4096}) {
            float[] cx = makeFloats(count, 10);
            float[] cy = makeFloats(count, 20);
            float[] cz = makeFloats(count, 30);
            int[] out = new int[count];
            int[] refOut = new int[count];
            int ref = javaCull(planes30, cx, cy, cz, 1.0f, refOut, count);
            int got = (int) CULL.get().invokeExact(planes30, cx, cy, cz, 1.0f, out, count);
            assertEquals(ref, got);
            assertArrayEquals(Arrays.copyOf(refOut, ref), Arrays.copyOf(out, got));
        }
    }

    @Test
    void offheapMemorySegmentWorks() throws Throwable {
        Assumptions.assumeTrue(XOR.isSet(), "native library not loaded");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment seg = arena.allocate(256);
            for (int i = 0; i < 256; i++) seg.set(ValueLayout.JAVA_BYTE, i, (byte) i);
            long ref = javaOffheapXor(seg, 256);
            long got = (long) XOR.get().invokeExact(seg, 256L);
            assertEquals(ref, got);
        }
    }

    @Test
    void allowHeapAccessFalseRejectsHeapArrayBinding() {
        Assumptions.assumeTrue(loadedLibrary != null, "native library not loaded");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> NativeIntrinsicBinder.bind(Native.class, "offheap_bad_heap",
                        FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG)));
        assertTrue(e.getMessage().contains("allowHeapAccess"));
    }

    @Test
    void fallbackRoutesWhenLibraryMissing() throws Throwable {
        MethodHandle mh = NativeIntrinsicBinder.bind(Native.class, "missingLib",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        int[] a = {1, 2, 3};
        int[] b = {4, 5, 6};
        int[] out = new int[3];
        int got = (int) mh.invokeExact(a, b, out, 3);
        assertEquals(21, got);
        assertArrayEquals(new int[]{5, 7, 9}, out);
    }

    public interface TestNativeOps {
        @NativeIntrinsic(library = "", symbol = "dot_add_i32", critical = true, allowHeapAccess = true, fallback = "dotAddFallback")
        int dot_add_i32(int[] a, int[] b, int[] out, int count);

        @NativeIntrinsic(library = "", symbol = "cull_sections_test", critical = true, allowHeapAccess = true, fallback = "cullFallback")
        int cull_sections_test(float[] planes30, float[] cx, float[] cy, float[] cz, float halfExtent, int[] outVisible, int count);

        @NativeIntrinsic(library = "", symbol = "offheap_xor_sum", critical = true, allowHeapAccess = false)
        long offheap_xor_sum(MemorySegment ptr, long len);

        @NativeIntrinsic(library = "missing_intrinsic_native_lib_zzz", symbol = "dot_add_i32", critical = true, allowHeapAccess = true, fallback = "dotAddFallback")
        int missingLib(int[] a, int[] b, int[] out, int count);

        static int dotAddFallback(int[] a, int[] b, int[] out, int count) {
            int sum = 0;
            for (int i = 0; i < count; i++) { out[i] = a[i] + b[i]; sum += out[i]; }
            return sum;
        }

        static int cullFallback(float[] planes30, float[] cx, float[] cy, float[] cz, float halfExtent, int[] outVisible, int count) {
            return javaCull(planes30, cx, cy, cz, halfExtent, outVisible, count);
        }
    }

    @Test
    void createInterfaceImplCallsNativeAndFallback() throws Throwable {
        Assumptions.assumeTrue(loadedLibrary != null, "native library not loaded");
        TestNativeOps ops = NativeIntrinsicBinder.create(TestNativeOps.class);
        Class<?> impl = ops.getClass();
        assertTrue(impl.isHidden());
        assertTrue(TestNativeOps.class.isAssignableFrom(impl));
        Class<?> base = NativeIntrinsicBinder.baseInvokerFor(ops);
        assertNotNull(base);
        assertTrue(base.isHidden());
        assertEquals("java.lang.invoke", base.getPackageName());
        assertNotNull(base.getDeclaredField("TARGETS").getAnnotation(jdk.internal.vm.annotation.Stable.class));
        var cullMethod = Arrays.stream(base.getDeclaredMethods())
                .filter(m -> m.getName().startsWith("invoke") && Arrays.equals(m.getParameterTypes(),
                        new Class<?>[]{float[].class, float[].class, float[].class, float[].class, float.class, int[].class, int.class}))
                .findFirst().orElseThrow();
        var xorMethod = Arrays.stream(base.getDeclaredMethods())
                .filter(m -> m.getName().startsWith("invoke") && Arrays.equals(m.getParameterTypes(),
                        new Class<?>[]{MemorySegment.class, long.class}))
                .findFirst().orElseThrow();
        assertNotNull(cullMethod.getAnnotation(jdk.internal.vm.annotation.ForceInline.class));
        assertNotNull(xorMethod.getAnnotation(jdk.internal.vm.annotation.ForceInline.class));


        for (int count : new int[]{0, 1, 17, 4096}) {
            int[] a = makeInts(count, 1);
            int[] b = makeInts(count, 2);
            int[] out = new int[count];
            int[] refOut = new int[count];
            int ref = javaDotAdd(a, b, refOut, count);
            int got = ops.dot_add_i32(a, b, out, count);
            assertEquals(ref, got);
            assertArrayEquals(refOut, out);
        }

        float[] planes30 = makePlanes();
        for (int count : new int[]{0, 1, 17, 4096}) {
            float[] cx = makeFloats(count, 10);
            float[] cy = makeFloats(count, 20);
            float[] cz = makeFloats(count, 30);
            int[] out = new int[count];
            int[] refOut = new int[count];
            int ref = javaCull(planes30, cx, cy, cz, 1.0f, refOut, count);
            int got = ops.cull_sections_test(planes30, cx, cy, cz, 1.0f, out, count);
            assertEquals(ref, got);
            assertArrayEquals(Arrays.copyOf(refOut, ref), Arrays.copyOf(out, got));
        }

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment seg = arena.allocate(256);
            for (int i = 0; i < 256; i++) seg.set(ValueLayout.JAVA_BYTE, i, (byte) i);
            long ref = javaOffheapXor(seg, 256);
            long got = ops.offheap_xor_sum(seg, 256L);
            assertEquals(ref, got);
        }

        int[] a = {1, 2, 3};
        int[] b = {4, 5, 6};
        int[] out = new int[3];
        int got = ops.missingLib(a, b, out, 3);
        assertEquals(21, got);
        assertArrayEquals(new int[]{5, 7, 9}, out);
    }

    private static int javaDotAdd(int[] a, int[] b, int[] out, int count) {
        int sum = 0;
        for (int i = 0; i < count; i++) { out[i] = a[i] + b[i]; sum += out[i]; }
        return sum;
    }

    private static int javaCull(float[] planes30, float[] cx, float[] cy, float[] cz, float halfExtent, int[] outVisible, int count) {
        int visible = 0;
        for (int i = 0; i < count; i++) {
            boolean inside = true;
            float px = cx[i], py = cy[i], pz = cz[i];
            for (int p = 0; p < 6; p++) {
                int base = p * 5;
                float nx = planes30[base], ny = planes30[base + 1], nz = planes30[base + 2], d = planes30[base + 3];
                float dist = nx * px + ny * py + nz * pz + d;
                float r = halfExtent * (Math.abs(nx) + Math.abs(ny) + Math.abs(nz));
                if (dist + r < 0.0f) { inside = false; break; }
            }
            if (inside) outVisible[visible++] = i;
        }
        return visible;
    }

    private static long javaOffheapXor(MemorySegment seg, int len) {
        long x = 0;
        for (int i = 0; i < len; i++) {
            x ^= (long) (seg.get(ValueLayout.JAVA_BYTE, i) & 0xff);
            x += i;
        }
        return x;
    }

    private static int[] makeInts(int count, int seed) {
        int[] a = new int[count];
        for (int i = 0; i < count; i++) a[i] = (i * 31) ^ (seed - i);
        return a;
    }

    private static float[] makeFloats(int count, int seed) {
        float[] a = new float[count];
        for (int i = 0; i < count; i++) {
            a[i] = ((i % 20) - 10) * 0.25f + (seed * 0.001f);
        }
        if (count > 5) a[5] = 9999f;
        if (count > 9) a[9] = -9999f;
        return a;
    }

    private static float[] makePlanes() {
        return new float[] {
            1,0,0,50,0,  -1,0,0,50,0,
            0,1,0,50,0,  0,-1,0,50,0,
            0,0,1,50,0,  0,0,-1,50,0
        };
    }

    private static Path projectPath(String first, String... more) {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        Path p = cwd.resolve(Path.of(first, more)).normalize();
        if (Files.exists(p)) return p;
        Path here = Path.of(System.getProperty("user.dir", "")).toAbsolutePath().normalize();
        return here.resolve(Path.of(first, more)).normalize();
    }

    private static String platformDir() {
        String os = osName();
        String arch = archName();
        return os + "-" + arch;
    }

    private static String osName() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) return "windows";
        if (os.contains("mac") || os.contains("darwin")) return "macos";
        return "linux";
    }

    private static String archName() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (arch.equals("amd64") || arch.equals("x86_64")) return "x86_64";
        if (arch.equals("aarch64") || arch.equals("arm64")) return "aarch64";
        return arch;
    }

    private static String libraryFileName() {
        String os = osName();
        if (os.equals("windows")) return "intrinsic_native_test.dll";
        if (os.equals("macos")) return "libintrinsic_native_test.dylib";
        return "libintrinsic_native_test.so";
    }

    private static String findCompiler() throws Exception {
        String os = osName();
        if (os.equals("windows")) {
            for (String c : new String[]{"clang", "gcc", "cc"}) {
                if (works(c, "--version")) return c;
            }
            if (works("cl", "/?")) return "cl";
            return null;
        }
        for (String c : new String[]{"cc", "gcc", "clang"}) {
            if (works(c, "--version")) return c;
        }
        if (works("zig", "version")) return "zig";
        return null;
    }

    private static void compile(String compiler, Path source, Path output) throws Exception {
        String os = osName();
        List<String> cmd = new ArrayList<>();
        if (compiler.equals("cl")) {
            cmd.addAll(Arrays.asList("cl", "/nologo", "/O2", "/LD", source.toString(), "/Fe:" + output.toString()));
        } else if (compiler.equals("zig")) {
            cmd.addAll(Arrays.asList("zig", "cc", "-O2", "-shared"));
            if (!os.equals("windows")) cmd.add("-fPIC");
            cmd.addAll(Arrays.asList(source.toString(), "-o", output.toString()));
        } else {
            cmd.addAll(Arrays.asList(compiler, "-O2", "-shared"));
            if (!os.equals("windows")) cmd.add("-fPIC");
            cmd.addAll(Arrays.asList(source.toString(), "-o", output.toString()));
        }
        run(cmd);
        if (!Files.exists(output)) {
            throw new IllegalStateException("Compiler reported success but output missing: " + output);
        }
    }

    private static boolean works(String... cmd) throws Exception {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            return p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static void run(List<String> cmd) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        byte[] out;
        try (InputStream in = p.getInputStream()) { out = in.readAllBytes(); }
        boolean ok = p.waitFor(60, TimeUnit.SECONDS);
        if (!ok || p.exitValue() != 0) {
            throw new IllegalStateException("Command failed " + cmd + "\n" + new String(out, StandardCharsets.UTF_8));
        }
    }
}
