package intrinsic;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.invoke.MethodHandles;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

final class NativeBootstrap {
    private static volatile MethodHandles.Lookup cachedLookup;
    private static volatile Throwable lastFailureCause;
    private static final java.util.concurrent.atomic.AtomicLong EXTRACT_ID = new java.util.concurrent.atomic.AtomicLong();

    private NativeBootstrap() {
    }

    static Throwable lastFailureCause() {
        return lastFailureCause;
    }

    static MethodHandles.Lookup loadImplLookup() throws Throwable {
        MethodHandles.Lookup lookup = cachedLookup;
        if (lookup != null) {
            return lookup;
        }
        synchronized (NativeBootstrap.class) {
            lookup = cachedLookup;
            if (lookup != null) {
                return lookup;
            }
            Path loadedPath = ensureLoadedLibrary();
            if (loadedPath == null) {
                if (lastFailureCause == null) {
                    lastFailureCause = new IllegalStateException("Native bootstrap library unavailable");
                }
                return null;
            }
            lookup = getImplLookup();
            if (lookup == null) {
                IllegalStateException cause = new IllegalStateException("Native bootstrap getImplLookup returned null after loading " + loadedPath);
                Throwable prior = lastFailureCause;
                if (prior != null && prior != cause) {
                    cause.addSuppressed(prior);
                }
                lastFailureCause = cause;
                return null;
            }
            lastFailureCause = null;
            cachedLookup = lookup;
            return lookup;
        }
    }

    private static native MethodHandles.Lookup getImplLookup();

    private static Path ensureLoadedLibrary() throws Exception {
        String explicit = System.getProperty("intrinsic.nativeBootstrap");
        if (explicit != null && !explicit.isBlank()) {
            Path path = Path.of(explicit);
            if (!Files.isRegularFile(path)) {
                IOException cause = new IOException("Explicit native bootstrap library does not exist: " + path);
                lastFailureCause = cause;
                throw cause;
            }
            loadLibrary(path);
            return path;
        }

        Path cacheDir = resolveCacheDir();
        Files.createDirectories(cacheDir);

        String libName = System.mapLibraryName("intrinsic_bootstrap");
        String os = normalizeOs(System.getProperty("os.name", ""));
        String arch = normalizeArch(System.getProperty("os.arch", ""));
        String platform = os + "-" + arch;

        Path prebuilt = extractBundledPrebuilt(cacheDir, platform, libName);
        if (prebuilt != null) {
            loadLibrary(prebuilt);
            return prebuilt;
        }

        boolean clangAvailable = isClangAvailable();
        if (clangAvailable) {
            Path compiled = compileFromSource(cacheDir, platform, libName, os);
            if (compiled != null) {
                loadLibrary(compiled);
                return compiled;
            }
        }

        String reason = "Bundled native bootstrap library unavailable for " + platform
                + " and clang fallback " + (clangAvailable ? "failed to compile" : "is unavailable");
        IllegalStateException cause = new IllegalStateException(reason);
        Throwable prior = lastFailureCause;
        if (prior != null && prior != cause) {
            cause.addSuppressed(prior);
        }
        lastFailureCause = cause;
        return null;
    }

    private static void loadLibrary(Path path) throws IOException {
        if (path == null) {
            throw new IOException("Native library path is null");
        }
        String absolute = path.toAbsolutePath().toString();
        try {
            System.load(absolute);
        } catch (UnsatisfiedLinkError e) {
            lastFailureCause = e;
            String msg = e.getMessage();
            if (msg == null || !(msg.contains("already loaded") || msg.contains("Loaded in another classloader"))) {
                throw e;
            }
            try {
                Path copy = copyForLoader(path);
                sweepOldLoaderCopies(copy.getParent(), path.getFileName().toString(), copy.getFileName().toString());
                System.load(copy.toAbsolutePath().toString());
                lastFailureCause = null;
            } catch (Throwable second) {
                if (second != e) {
                    e.addSuppressed(second);
                }
                lastFailureCause = e;
                throw e;
            }
        }
    }

    private static Path copyForLoader(Path path) throws IOException {
        String name = path.getFileName().toString();
        String unique = name + ".loader-" + ProcessHandle.current().pid() + "-" + System.nanoTime();
        Path copy = path.resolveSibling(unique);
        try {
            Files.copy(path, copy, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException readOnlyFallback) {
            Path cacheDir = resolveCacheDir();
            Files.createDirectories(cacheDir);
            copy = cacheDir.resolve(unique);
            Files.copy(path, copy, StandardCopyOption.REPLACE_EXISTING);
        }
        copy.toFile().deleteOnExit();
        return copy;
    }

    private static void sweepOldLoaderCopies(Path dir, String baseName, String excludeName) {
        if (dir == null) {
            return;
        }
        String currentPidPrefix = baseName + ".loader-" + ProcessHandle.current().pid() + "-";
        try (java.util.stream.Stream<Path> stream = Files.list(dir)) {
            List<Path> copies = stream
                    .filter(p -> {
                        String n = p.getFileName().toString();
                        if (!n.startsWith(baseName + ".loader-") || n.equals(excludeName)) {
                            return false;
                        }
                        // Never delete active loader copies belonging to this process
                        if (n.startsWith(currentPidPrefix)) {
                            return false;
                        }
                        String suffix = n.substring((baseName + ".loader-").length());
                        int dash = suffix.indexOf('-');
                        if (dash > 0) {
                            try {
                                long otherPid = Long.parseLong(suffix.substring(0, dash));
                                if (ProcessHandle.of(otherPid).map(ProcessHandle::isAlive).orElse(false)) {
                                    return false;
                                }
                            } catch (NumberFormatException ignored) {
                                // Unparseable PID suffix, leave eligible for cleanup
                            }
                        }
                        return true;
                    })
                    .toList();
            for (Path copy : copies) {
                try {
                    Files.deleteIfExists(copy);
                } catch (IOException ignored) {
                    // Locked files are expected on Windows when another loader still has them mapped
                }
            }
        } catch (IOException ignored) {
            // Best effort cleanup
        }
    }

    private static Path extractBundledPrebuilt(Path cacheDir, String platform, String libName) throws Exception {
        String resource = "/META-INF/native/" + platform + "/" + libName;
        try (InputStream in = NativeBootstrap.class.getResourceAsStream(resource)) {
            if (in == null) {
                return null;
            }
            byte[] bytes = in.readAllBytes();
            String hash = sha256Hex(bytes);
            Path target = cacheDir.resolve(hash + "-" + platform + "-" + libName);
            boolean replaceExisting = false;
            if (Files.exists(target)) {
                try {
                    if (sha256Hex(Files.readAllBytes(target)).equals(hash)) {
                        return target;
                    }
                    replaceExisting = true;
                } catch (IOException ignored) {
                    replaceExisting = true;
                }
            }
            Path tmp = Files.createTempFile(cacheDir, "intrinsic-bootstrap-", "-" + libName);
            try {
                Files.write(tmp, bytes);
                if (Files.size(tmp) != bytes.length) {
                    throw new IOException("Incomplete native bootstrap write: " + tmp);
                }
                try {
                    if (replaceExisting) {
                        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    } else {
                        Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
                    }
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                } catch (java.nio.file.FileAlreadyExistsException ignored) {
                    // Concurrent JVM launch won the race, verify the existing file below
                } catch (java.nio.file.AccessDeniedException e) {
                    if (!Files.exists(target)) {
                        throw e;
                    }
                    try {
                        if (Files.isRegularFile(target) && sha256Hex(Files.readAllBytes(target)).equals(hash)) {
                            return target;
                        }
                    } catch (IOException ignored) {
                        // Existing target is locked or unreadable, extract to a unique file instead
                    }
                    Path uniqueTarget = cacheDir.resolve(hash + "-" + platform + "-"
                            + ProcessHandle.current().pid() + "-" + EXTRACT_ID.incrementAndGet() + "-" + libName);
                    Files.move(tmp, uniqueTarget, StandardCopyOption.REPLACE_EXISTING);
                    uniqueTarget.toFile().deleteOnExit();
                    return uniqueTarget;
                }
                if (!Files.isRegularFile(target) || !sha256Hex(Files.readAllBytes(target)).equals(hash)) {
                    throw new IOException("Existing native bootstrap file failed hash verification: " + target);
                }
            } finally {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // Best effort cleanup
                }
            }
            return target;
        }
    }

    private static Path compileFromSource(Path cacheDir, String platform, String libName, String os) throws Exception {
        Path javaHome = Path.of(System.getProperty("java.home", ""));
        Path include = javaHome.resolve("include");
        Path jniHeader = include.resolve("jni.h");
        if (!Files.isRegularFile(jniHeader)) {
            return null;
        }

        Path platformInclude = include.resolve(platformIncludeDir(os));
        if (!Files.isDirectory(platformInclude)) {
            return null;
        }

        byte[] sourceBytes = readBootstrapSource();
        if (sourceBytes == null) {
            return null;
        }

        String keyInput = System.getProperty("java.version", "")
                + "\0" + System.getProperty("os.arch", "")
                + "\0" + javaHome.toAbsolutePath().normalize()
                + "\0";
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        md.update(keyInput.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        md.update(sourceBytes);
        String hash = java.util.HexFormat.of().formatHex(md.digest());
        Path target = cacheDir.resolve(hash + "-" + platform + "-" + libName);
        Path hashFile = cacheDir.resolve(hash + "-" + platform + "-" + libName + ".sha256");
        boolean replaceExisting = false;
        if (Files.exists(target)) {
            if (Files.exists(hashFile)) {
                try {
                    String expected = Files.readString(hashFile, java.nio.charset.StandardCharsets.UTF_8).trim();
                    if (sha256Hex(Files.readAllBytes(target)).equals(expected)) {
                        return target;
                    }
                } catch (IOException ignored) {
                    // Recompile if verification fails
                }
            }
            replaceExisting = true;
        }

        Path tmpC = Files.createTempFile(cacheDir, "intrinsic-bootstrap-", ".c");
        Path tmpOut = Files.createTempFile(cacheDir, "intrinsic-bootstrap-", "-" + libName);
        try {
            Files.write(tmpC, sourceBytes);
            Files.deleteIfExists(tmpOut);

            List<String> cmd = new ArrayList<>();
            cmd.add("clang");
            cmd.add("-std=c11");
            cmd.add("-O2");
            cmd.add("-fno-unwind-tables");
            cmd.add("-fno-asynchronous-unwind-tables");
            if ("macos".equals(os)) {
                cmd.add("-fPIC");
                cmd.add("-dynamiclib");
            } else if ("linux".equals(os)) {
                cmd.add("-fPIC");
                cmd.add("-shared");
            } else {
                cmd.add("-shared");
            }
            cmd.add("-I");
            cmd.add(include.toAbsolutePath().toString());
            cmd.add("-I");
            cmd.add(platformInclude.toAbsolutePath().toString());
            cmd.add("-o");
            cmd.add(tmpOut.toAbsolutePath().toString());
            cmd.add(tmpC.toAbsolutePath().toString());

            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            waitForProcessWithDrain(p, cmd, 60L, java.util.concurrent.TimeUnit.SECONDS);

            boolean wonRace = false;
            try {
                if (replaceExisting) {
                    Files.move(tmpOut, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } else {
                    Files.move(tmpOut, target, StandardCopyOption.ATOMIC_MOVE);
                }
                wonRace = true;
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmpOut, target, StandardCopyOption.REPLACE_EXISTING);
                wonRace = true;
            } catch (java.nio.file.FileAlreadyExistsException ignored) {
                // Concurrent JVM launch won the race, verify the existing file below
            } catch (java.nio.file.AccessDeniedException e) {
                if (!Files.exists(target)) {
                    throw e;
                }
            }
            if (!Files.isRegularFile(target)) {
                throw new IOException("Compiled native bootstrap file missing after move: " + target);
            }
            if (wonRace) {
                Path tmpHash = Files.createTempFile(target.getParent(), ".hash-", ".tmp");
                try {
                    Files.writeString(tmpHash, sha256Hex(Files.readAllBytes(target)), java.nio.charset.StandardCharsets.UTF_8);
                    try {
                        Files.move(tmpHash, hashFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException e) {
                        Files.move(tmpHash, hashFile, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (IOException ignored) {
                    // Best effort integrity sidecar
                } finally {
                    try {
                        Files.deleteIfExists(tmpHash);
                    } catch (IOException ignored) {
                    }
                }
            }
            return target;
        } finally {
            try {
                Files.deleteIfExists(tmpC);
            } catch (IOException ignored) {
                // Best effort cleanup
            }
            try {
                Files.deleteIfExists(tmpOut);
            } catch (IOException ignored) {
                // Best effort cleanup
            }
        }
    }

    private static byte[] readBootstrapSource() throws IOException {
        try (InputStream in = NativeBootstrap.class.getResourceAsStream("/META-INF/native/intrinsic_bootstrap.c")) {
            if (in != null) {
                return in.readAllBytes();
            }
        }
        Path dev = Path.of("src/main/c/intrinsic_bootstrap.c");
        if (Files.isRegularFile(dev)) {
            return Files.readAllBytes(dev);
        }
        return null;
    }

    private static boolean isClangAvailable() {
        try {
            Process p = new ProcessBuilder("clang", "--version")
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            p.getOutputStream().close();
            boolean finished = p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Path resolveCacheDir() {
        String userHome = System.getProperty("user.home");
        if (userHome != null && !userHome.isBlank()) {
            Path homeCache = Path.of(userHome, ".cache", "intrinsic-bootstrap");
            try {
                Files.createDirectories(homeCache);
                if (Files.isDirectory(homeCache) && Files.isWritable(homeCache)) {
                    return homeCache;
                }
            } catch (Throwable ignored) {
                // Fall back to java.io.tmpdir
            }
        }
        String tmp = System.getProperty("java.io.tmpdir");
        if (tmp == null || tmp.isBlank()) {
            tmp = ".";
        }
        String user = System.getProperty("user.name", "unknown").replaceAll("[^A-Za-z0-9._-]", "_");
        Path dir = Path.of(tmp, "intrinsic-bootstrap-" + user);
        try {
            Files.createDirectories(dir);
            try {
                java.nio.file.attribute.UserPrincipal owner = Files.getOwner(dir);
                String expectedUser = System.getProperty("user.name");
                if (expectedUser != null && !expectedUser.isBlank() && owner != null && owner.getName() != null) {
                    String ownerName = owner.getName();
                    int slash = ownerName.lastIndexOf('\\');
                    String shortOwner = slash >= 0 ? ownerName.substring(slash + 1) : ownerName;
                    boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
                    boolean matches = windows ? expectedUser.equalsIgnoreCase(shortOwner) : expectedUser.equals(shortOwner);
                    if (!matches || shortOwner.isBlank()) {
                        return Files.createTempDirectory("intrinsic-bootstrap-");
                    }
                }
                if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
                    Files.setPosixFilePermissions(dir, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
                }
            } catch (UnsupportedOperationException ignored) {
                // Non-POSIX filesystem
            } catch (IOException ignored) {
                try {
                    return Files.createTempDirectory("intrinsic-bootstrap-");
                } catch (IOException ignored2) {
                    // Best effort
                }
            }
        } catch (IOException ignored) {
            try {
                return Files.createTempDirectory("intrinsic-bootstrap-");
            } catch (IOException ignored2) {
                // Best effort
            }
        }
        return dir;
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

    private static String platformIncludeDir(String os) {
        if ("linux".equals(os)) {
            return "linux";
        }
        if ("windows".equals(os)) {
            return "win32";
        }
        if ("macos".equals(os)) {
            return "darwin";
        }
        return os;
    }

    static byte[] waitForProcessWithDrain(Process p, List<String> cmd, long timeout, java.util.concurrent.TimeUnit unit) throws IOException {
        try {
            p.getOutputStream().close();
        } catch (IOException ignored) {
        }
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        Thread drainer = new Thread(() -> {
            try (InputStream in = p.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    synchronized (captured) {
                        captured.write(buf, 0, n);
                    }
                }
            } catch (IOException ignored) {
            }
        }, "intrinsic-bootstrap-proc-drain");
        drainer.setDaemon(true);
        drainer.start();

        int exit;
        try {
            if (!p.waitFor(timeout, unit)) {
                p.destroyForcibly();
                p.waitFor(1L, java.util.concurrent.TimeUnit.SECONDS);
                try {
                    drainer.join(200L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                String text;
                synchronized (captured) {
                    text = new String(captured.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                }
                throw new IOException("Command timed out: " + String.join(" ", cmd) + "\n" + text);
            }
            try {
                drainer.join(1_000L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            exit = p.exitValue();
        } catch (InterruptedException e) {
            p.destroyForcibly();
            try {
                drainer.join(200L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            Thread.currentThread().interrupt();
            throw new IOException("Command interrupted: " + String.join(" ", cmd), e);
        }
        byte[] output;
        synchronized (captured) {
            output = captured.toByteArray();
        }
        if (exit != 0) {
            throw new IllegalStateException("clang failed (exit " + exit + "): " + new String(output, java.nio.charset.StandardCharsets.UTF_8));
        }
        return output;
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(md.digest(bytes));
    }
}
