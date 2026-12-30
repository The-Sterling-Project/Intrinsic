package intrinsic;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeBootstrapTest {

    @Test
    void loadImplLookupResolvesUnsafeViaPrivateLookup() throws Throwable {
        Assumptions.assumeTrue(hasBootstrapPath(), "No prebuilt bootstrap stub and clang is unavailable");

        MethodHandles.Lookup lookup = NativeBootstrap.loadImplLookup();
        assertNotNull(lookup, "Native bootstrap should return IMPL_LOOKUP");

        MethodHandles.Lookup privateLookup = MethodHandles.privateLookupIn(jdk.internal.misc.Unsafe.class, lookup);
        MethodHandle getUnsafe = privateLookup.findStatic(
                jdk.internal.misc.Unsafe.class,
                "getUnsafe",
                MethodType.methodType(jdk.internal.misc.Unsafe.class));
        Object unsafe = getUnsafe.invoke();
        assertNotNull(unsafe);
    }

    @Test
    void initializeUsesNativeBootstrapWhenForced() throws Exception {
        Assumptions.assumeTrue(hasBootstrapPath(), "No prebuilt bootstrap stub and clang is unavailable");

        String javaBin = ProcessHandle.current().info().command()
                .orElse(Path.of(System.getProperty("java.home"), "bin", "java").toString());

        List<String> cmd = new ArrayList<>();
        cmd.add(javaBin);
        for (String arg : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (arg.startsWith("-agentlib:") || arg.startsWith("-Xrunjdwp") || arg.startsWith("-Dintrinsic.forceNativeBootstrap")) {
                continue;
            }
            cmd.add(arg);
        }
        cmd.add("-Dintrinsic.forceNativeBootstrap=true");
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.add(NativeBootstrapTest.class.getName());
        cmd.add("child");

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String output = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        boolean finished = p.waitFor(120, TimeUnit.SECONDS);
        if (!finished) {
            p.destroyForcibly();
            fail("Child JVM timed out:\n" + output);
        }
        assertEquals(0, p.exitValue(), "Child JVM failed:\n" + output);
        assertTrue(output.contains("OK"), "Child JVM output:\n" + output);
    }

    public static void main(String[] args) throws Throwable {
        if (args != null && args.length > 0 && "child".equals(args[0])) {
            Intrinsic.initialize();
            MethodHandles.Lookup lookup = Intrinsic.implLookup();
            if (lookup == null) {
                System.out.println("LOOKUP_NULL");
                System.exit(2);
            }
            System.out.println("OK");
            System.exit(0);
        }
    }

    private static boolean hasBootstrapPath() {
        if (hasPrebuiltStub()) {
            return true;
        }
        return isClangAvailable();
    }

    private static boolean hasPrebuiltStub() {
        String os = normalizeOs(System.getProperty("os.name", ""));
        String arch = normalizeArch(System.getProperty("os.arch", ""));
        String lib = System.mapLibraryName("intrinsic_bootstrap");
        return NativeBootstrap.class.getResource("/META-INF/native/" + os + "-" + arch + "/" + lib) != null;
    }

    private static boolean isClangAvailable() {
        try {
            Process p = new ProcessBuilder("clang", "--version").redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            return p.waitFor() == 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String normalizeOs(String osName) {
        String os = osName.toLowerCase(Locale.ROOT);
        if (os.contains("linux")) {
            return "linux";
        }
        if (os.contains("windows")) {
            return "windows";
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return "macos";
        }
        return os.replaceAll("[^a-z0-9]+", "_");
    }

    private static String normalizeArch(String archName) {
        String arch = archName.toLowerCase(Locale.ROOT);
        if (arch.equals("amd64") || arch.equals("x86_64")) {
            return "x86_64";
        }
        if (arch.equals("aarch64") || arch.equals("arm64")) {
            return "aarch64";
        }
        return arch.replaceAll("[^a-z0-9]+", "_");
    }
}
