package intrinsic.eval;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import jdk.internal.vm.annotation.Stable;

/**
 * Heuristic cost model for vectorization and optimization decisions.
 */
public final class ProfitabilityModel {

    /**
     * Supported element classes for vector kernel estimates.
     */
    public enum ElementClass {
        I8(1),
        U8(1),
        I16(2),
        U16(2),
        I32(4),
        I64(8),
        F32(4),
        F64(8);

        private final int byteSize;

        ElementClass(int byteSize) {
            this.byteSize = byteSize;
        }

        /**
         * Byte size.
         * @return the result
         */
        public int byteSize() {
            return byteSize;
        }
    }

    /**
     * Supported operation classes for vector kernel estimates.
     */
    public enum OpClass {
        STREAMING_ALU,
        FMA_TERNARY,
        REDUCTION_ADD_DOT,
        REDUCTION_MIN_MAX,
        WIDENING_DOT,
        DIV_SQRT,
        STRIDED_GATHER,
        PREFIX_SCAN,
        SLP_PACK
    }

    /**
     * Describes a vector kernel for profitability evaluation.
     *
     * @param elemType the element type
     * @param opClass the operation class
     * @param lanes the lane count
     * @param requestedUnroll the requested unroll factor
     * @param opsPerElem the operation count per element
     * @param bytesMovedPerElem the bytes moved per element
     * @param liveInputVecs the number of live input vectors
     * @param liveConstVecs the number of live constant vectors
     * @param hasAliasGuard whether an alias guard is present
     * @param hasHorizontalReduction whether a horizontal reduction is present
     * @param knownTripCount the known trip count, or {@code -1} when unknown
     */
    public record VectorKernelSpec(
            ElementClass elemType,
            OpClass opClass,
            int lanes,
            int requestedUnroll,
            int opsPerElem,
            int bytesMovedPerElem,
            int liveInputVecs,
            int liveConstVecs,
            boolean hasAliasGuard,
            boolean hasHorizontalReduction,
            int knownTripCount
    ) {
        public VectorKernelSpec {
            if (elemType == null) {
                throw new IllegalArgumentException("elemType is required");
            }
            if (opClass == null) {
                throw new IllegalArgumentException("opClass is required");
            }
            if (lanes <= 0) {
                throw new IllegalArgumentException("lanes must be positive");
            }
            if (requestedUnroll <= 0) {
                throw new IllegalArgumentException("requestedUnroll must be positive");
            }
            if (opsPerElem <= 0) {
                throw new IllegalArgumentException("opsPerElem must be positive");
            }
            if (bytesMovedPerElem <= 0) {
                throw new IllegalArgumentException("bytesMovedPerElem must be positive");
            }
            if (liveInputVecs < 0 || liveConstVecs < 0) {
                throw new IllegalArgumentException("live vector counts must not be negative");
            }
        }
    }

    /**
     * Result of a vector kernel profitability evaluation.
     *
     * @param profitable whether the vector form is profitable
     * @param breakEvenN the estimated break-even length
     * @param arithmeticIntensity the estimated arithmetic intensity
     * @param recommendedUnroll the recommended unroll factor
     * @param estimatedSpeedup the estimated speedup
     * @param cacheTier the limiting cache tier
     * @param peakLiveVecRegs the estimated peak live vector registers
     * @param reason the decision reason
     */
    public record VectorProfitEstimate(
            boolean profitable,
            int breakEvenN,
            double arithmeticIntensity,
            int recommendedUnroll,
            double estimatedSpeedup,
            String cacheTier,
            int peakLiveVecRegs,
            String reason
    ) {
    }

    /**
     * Hardware parameters used by the profitability model.
     *
     * @param arch the normalized architecture name
     * @param physicalVecRegs the number of physical vector registers
     * @param reservedScratchRegs the number of reserved scratch registers
     * @param executionPorts the number of execution ports
     * @param l1Bytes the L1 cache size in bytes
     * @param l1BytesPerCycle the estimated L1 bandwidth in bytes per cycle
     * @param l2Bytes the L2 cache size in bytes
     * @param l2BytesPerCycle the estimated L2 bandwidth in bytes per cycle
     * @param l3Bytes the L3 cache size in bytes
     * @param l3BytesPerCycle the estimated L3 bandwidth in bytes per cycle
     * @param dramBytesPerCycle the estimated DRAM bandwidth in bytes per cycle
     */
    public record HardwareProfile(
            String arch,
            int physicalVecRegs,
            int reservedScratchRegs,
            int executionPorts,
            int l1Bytes,
            double l1BytesPerCycle,
            int l2Bytes,
            double l2BytesPerCycle,
            int l3Bytes,
            double l3BytesPerCycle,
            double dramBytesPerCycle
    ) {
        @Stable
        /**
         * The default profile value.
         */
        public static final HardwareProfile DEFAULT_PROFILE = detectInternal();

        /**
         * Detect.
         * @return the result
         */
        public static HardwareProfile detect() {
            return DEFAULT_PROFILE;
        }

        public static HardwareProfile of(
                String arch,
                int physicalVecRegs,
                int reservedScratchRegs,
                int executionPorts,
                int l1Bytes,
                double l1BytesPerCycle,
                int l2Bytes,
                double l2BytesPerCycle,
                int l3Bytes,
                double l3BytesPerCycle,
                double dramBytesPerCycle) {
            if (physicalVecRegs <= 0) {
                throw new IllegalArgumentException("physicalVecRegs must be positive: " + physicalVecRegs);
            }
            if (reservedScratchRegs < 0) {
                throw new IllegalArgumentException("reservedScratchRegs must not be negative: " + reservedScratchRegs);
            }
            if (executionPorts <= 0) {
                throw new IllegalArgumentException("executionPorts must be positive: " + executionPorts);
            }
            if (l1Bytes <= 0 || l2Bytes <= 0 || l3Bytes <= 0) {
                throw new IllegalArgumentException("cache sizes must be positive");
            }
            if (!Double.isFinite(l1BytesPerCycle) || l1BytesPerCycle <= 0.0
                    || !Double.isFinite(l2BytesPerCycle) || l2BytesPerCycle <= 0.0
                    || !Double.isFinite(l3BytesPerCycle) || l3BytesPerCycle <= 0.0
                    || !Double.isFinite(dramBytesPerCycle) || dramBytesPerCycle <= 0.0) {
                throw new IllegalArgumentException("bandwidth values must be positive and finite");
            }
            return new HardwareProfile(
                    arch,
                    physicalVecRegs,
                    reservedScratchRegs,
                    executionPorts,
                    l1Bytes,
                    l1BytesPerCycle,
                    l2Bytes,
                    l2BytesPerCycle,
                    l3Bytes,
                    l3BytesPerCycle,
                    dramBytesPerCycle);
        }

        private static HardwareProfile detectInternal() {
            String arch = normalizeArch(System.getProperty("os.arch", "unknown"));
            CacheSizes sizes = detectCacheSizes();
            int l1 = sizes.l1Bytes > 0 ? sizes.l1Bytes : 32 * 1024;
            int l2 = sizes.l2Bytes > 0 ? sizes.l2Bytes : 512 * 1024;
            int l3 = sizes.l3Bytes > 0 ? sizes.l3Bytes : Math.max(8 * 1024 * 1024, l2);
            l2 = Math.max(l2, l1);
            l3 = Math.max(l3, l2);
            if ("aarch64".equals(arch)) {
                return new HardwareProfile(
                        arch,
                        32,
                        2,
                        2,
                        l1,
                        64.0,
                        l2,
                        32.0,
                        l3,
                        16.0,
                        6.0);
            }
            boolean avx512 = detectX86Avx512();
            if (avx512) {
                return new HardwareProfile(
                        "x86_64",
                        32,
                        2,
                        2,
                        l1,
                        128.0,
                        l2,
                        32.0,
                        l3,
                        16.0,
                        6.0);
            }
            return new HardwareProfile(
                    "x86_64",
                    16,
                    2,
                    2,
                    l1,
                    64.0,
                    l2,
                    32.0,
                    l3,
                    16.0,
                    6.0);
        }

        private static String normalizeArch(String arch) {
            if (arch == null) {
                return "x86_64";
            }
            String value = arch.toLowerCase();
            if (value.contains("aarch64") || value.contains("arm64")) {
                return "aarch64";
            }
            if (value.contains("amd64") || value.contains("x86_64") || value.contains("x64")) {
                return "x86_64";
            }
            return "x86_64";
        }
    }

    /**
     * Result of a scalar replacement profitability evaluation.
     *
     * @param profitable whether scalar replacement is profitable
     * @param promotedFieldSlots the number of promoted field slots
     * @param savedCycles the estimated saved cycles
     * @param spillPenaltyCycles the estimated spill penalty in cycles
     * @param reason the decision reason
     */
    public record ScalarReplacementEstimate(
            boolean profitable,
            int promotedFieldSlots,
            double savedCycles,
            double spillPenaltyCycles,
            String reason
    ) {
    }

    /**
     * Result of a monomorphization profitability evaluation.
     *
     * @param profitable whether monomorphization is profitable
     * @param targetCount the number of target implementations
     * @param devirtGainCycles the estimated devirtualization gain in cycles
     * @param bloatBytes the estimated code-size growth in bytes
     * @param reason the decision reason
     */
    public record MonomorphizationEstimate(
            boolean profitable,
            int targetCount,
            double devirtGainCycles,
            double bloatBytes,
            String reason
    ) {
    }

    /**
     * Result of a loop-idiom profitability evaluation.
     *
     * @param profitable whether the idiom replacement is profitable
     * @param breakEvenN the estimated break-even length
     * @param reason the decision reason
     */
    public record LoopIdiomEstimate(
            boolean profitable,
            int breakEvenN,
            String reason
    ) {
    }

    /**
     * Result of an expression-tree profitability evaluation.
     *
     * @param profitable whether the rewrite is profitable
     * @param latencySavingsCycles the estimated latency savings in cycles
     * @param reason the decision reason
     */
    public record ExpressionTreeEstimate(
            boolean profitable,
            double latencySavingsCycles,
            String reason
    ) {
    }

    private record CacheSizes(int l1Bytes, int l2Bytes, int l3Bytes) {
    }

    private ProfitabilityModel() {
    }

    /**
     * Parse cache size bytes.
     * @param text the text value
     * @return the result
     */
    public static int parseCacheSizeBytes(String text) {
        if (text == null) {
            return -1;
        }
        String value = text.trim();
        if (value.isEmpty()) {
            return -1;
        }
        int end = 0;
        while (end < value.length() && Character.isDigit(value.charAt(end))) {
            end++;
        }
        if (end == 0) {
            return -1;
        }
        long number;
        try {
            number = Long.parseLong(value.substring(0, end));
        } catch (NumberFormatException e) {
            return -1;
        }
        String suffix = value.substring(end).trim().toUpperCase();
        long multiplier = 1L;
        if (suffix.isEmpty() || "B".equals(suffix)) {
            multiplier = 1L;
        } else if ("K".equals(suffix) || "KB".equals(suffix) || "KIB".equals(suffix)) {
            multiplier = 1024L;
        } else if ("M".equals(suffix) || "MB".equals(suffix) || "MIB".equals(suffix)) {
            multiplier = 1024L * 1024L;
        } else if ("G".equals(suffix) || "GB".equals(suffix) || "GIB".equals(suffix)) {
            multiplier = 1024L * 1024L * 1024L;
        } else if ("T".equals(suffix) || "TB".equals(suffix) || "TIB".equals(suffix)) {
            multiplier = 1024L * 1024L * 1024L * 1024L;
        } else {
            return -1;
        }
        long bytes;
        try {
            bytes = Math.multiplyExact(number, multiplier);
        } catch (ArithmeticException e) {
            return -1;
        }
        if (bytes <= 0L || bytes > Integer.MAX_VALUE) {
            return -1;
        }
        return (int) bytes;
    }

    private static CacheSizes detectCacheSizes() {
        CacheSizes linux = detectCacheSizesLinux();
        if (linux.l1Bytes > 0 || linux.l2Bytes > 0 || linux.l3Bytes > 0) {
            return linux;
        }
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("mac") || os.contains("darwin")) {
            CacheSizes mac = detectCacheSizesMac();
            if (mac.l1Bytes > 0 || mac.l2Bytes > 0 || mac.l3Bytes > 0) {
                return mac;
            }
        }
        if (os.contains("windows")) {
            CacheSizes win = detectCacheSizesWindows();
            if (win.l1Bytes > 0 || win.l2Bytes > 0 || win.l3Bytes > 0) {
                return win;
            }
        }
        return new CacheSizes(-1, -1, -1);
    }

    private static CacheSizes detectCacheSizesLinux() {
        int l1 = -1;
        int l2 = -1;
        int l3 = -1;
        for (int index = 0; index < 8; index++) {
            Path base = Path.of("/sys/devices/system/cpu/cpu0/cache/index" + index);
            try {
                if (!Files.isDirectory(base)) {
                    continue;
                }
                String levelText = readSysfsString(base.resolve("level"));
                String typeText = readSysfsString(base.resolve("type"));
                String sizeText = readSysfsString(base.resolve("size"));
                if (levelText == null || sizeText == null) {
                    continue;
                }
                int level = parseIntSafe(levelText.trim());
                int sizeBytes = parseCacheSizeBytes(sizeText);
                if (level <= 0 || sizeBytes <= 0) {
                    continue;
                }
                String type = typeText == null ? "" : typeText.trim().toLowerCase();
                if (level == 1) {
                    if ("data".equals(type) || "unified".equals(type)) {
                        l1 = chooseCacheSize(l1, sizeBytes);
                    } else if (l1 < 0) {
                        // some systems expose only one L1 index, accept as best effort
                        l1 = sizeBytes;
                    }
                } else if (level == 2) {
                    l2 = chooseCacheSize(l2, sizeBytes);
                } else if (level == 3) {
                    l3 = chooseCacheSize(l3, sizeBytes);
                }
            } catch (SecurityException e) {
                return new CacheSizes(-1, -1, -1);
            }
        }
        return new CacheSizes(l1, l2, l3);
    }

    private static CacheSizes detectCacheSizesMac() {
        try {
            int l1 = firstPositiveCacheBytes(
                    sysctlLong("hw.perflevel0.l1dcachesize"),
                    sysctlLong("hw.l1dcachesize"));
            int l2 = firstPositiveCacheBytes(
                    sysctlLong("hw.perflevel0.l2cachesize"),
                    sysctlLong("hw.l2cachesize"));
            int l3 = firstPositiveCacheBytes(
                    sysctlLong("hw.l3cachesize"),
                    sysctlLong("hw.perflevel0.l3cachesize"));
            return new CacheSizes(l1, l2, l3);
        } catch (Throwable t) {
            return new CacheSizes(-1, -1, -1);
        }
    }

    private static CacheSizes detectCacheSizesWindows() {
        try {
            java.lang.foreign.Linker linker = java.lang.foreign.Linker.nativeLinker();
            java.lang.foreign.SymbolLookup kernel32 = java.lang.foreign.SymbolLookup.libraryLookup("kernel32.dll", java.lang.foreign.Arena.global());
            java.lang.foreign.MemorySegment fn = kernel32.find("GetLogicalProcessorInformationEx").orElse(null);
            if (fn == null) {
                return new CacheSizes(-1, -1, -1);
            }
            java.lang.foreign.FunctionDescriptor desc = java.lang.foreign.FunctionDescriptor.of(
                    java.lang.foreign.ValueLayout.JAVA_INT,
                    java.lang.foreign.ValueLayout.JAVA_INT,
                    java.lang.foreign.ValueLayout.ADDRESS,
                    java.lang.foreign.ValueLayout.ADDRESS);
            java.lang.invoke.MethodHandle mh = linker.downcallHandle(fn, desc);

            try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
                java.lang.foreign.MemorySegment lenSeg = arena.allocate(java.lang.foreign.ValueLayout.JAVA_INT);
                lenSeg.set(java.lang.foreign.ValueLayout.JAVA_INT, 0, 0);
                int ignoredRc = (int) mh.invokeExact(2, java.lang.foreign.MemorySegment.NULL, lenSeg);
                int required = lenSeg.get(java.lang.foreign.ValueLayout.JAVA_INT, 0);
                if (required <= 0 || required > 1024 * 1024) {
                    return new CacheSizes(-1, -1, -1);
                }
                java.lang.foreign.MemorySegment buf = arena.allocate(required);
                lenSeg.set(java.lang.foreign.ValueLayout.JAVA_INT, 0, required);
                int rc = (int) mh.invokeExact(2, buf, lenSeg);
                if (rc == 0) {
                    return new CacheSizes(-1, -1, -1);
                }
                int used = lenSeg.get(java.lang.foreign.ValueLayout.JAVA_INT, 0);
                int limit = Math.min(used, required);
                int l1 = -1;
                int l2 = -1;
                int l3 = -1;
                int offset = 0;
                while (offset + 24 <= limit) {
                    int relationship = buf.get(java.lang.foreign.ValueLayout.JAVA_INT, offset);
                    int size = buf.get(java.lang.foreign.ValueLayout.JAVA_INT, offset + 4);
                    if (size < 24 || offset + size > limit) {
                        break;
                    }
                    if (relationship == 2) { // RelationCache
                        int level = Byte.toUnsignedInt(buf.get(java.lang.foreign.ValueLayout.JAVA_BYTE, offset + 8));
                        int cacheSize = buf.get(java.lang.foreign.ValueLayout.JAVA_INT, offset + 12);
                        int type = buf.get(java.lang.foreign.ValueLayout.JAVA_INT, offset + 16);
                        boolean dataOrUnified = (type == 0 || type == 2);
                        if (dataOrUnified && cacheSize > 0) {
                            if (level == 1) {
                                l1 = chooseCacheSize(l1, cacheSize);
                            } else if (level == 2) {
                                l2 = chooseCacheSize(l2, cacheSize);
                            } else if (level == 3) {
                                l3 = chooseCacheSize(l3, cacheSize);
                            }
                        }
                    }
                    offset += size;
                }
                return new CacheSizes(l1, l2, l3);
            }
        } catch (Throwable t) {
            return new CacheSizes(-1, -1, -1);
        }
    }

    private static boolean detectX86Avx512() {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("linux")) {
            return detectAvx512Linux();
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return detectAvx512Mac();
        }
        if (os.contains("windows")) {
            return detectAvx512Windows();
        }
        return false;
    }

    private static boolean detectAvx512Linux() {
        try {
            String text = readFileBounded(Path.of("/proc/cpuinfo"), 256 * 1024);
            if (text == null) {
                return false;
            }
            String[] lines = text.split("\\R");
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                if (line.startsWith("flags") || line.startsWith("Features")) {
                    if (hasCpuFlag(line.toLowerCase(), "avx512f")) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean detectAvx512Mac() {
        try {
            String value = runCommandQuiet(2000L, "sysctl", "-n", "hw.optional.avx512f");
            return value != null && "1".equals(value.trim());
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean detectAvx512Windows() {
        try {
            java.lang.foreign.Linker linker = java.lang.foreign.Linker.nativeLinker();
            java.lang.foreign.SymbolLookup kernel32 = java.lang.foreign.SymbolLookup.libraryLookup("kernel32.dll", java.lang.foreign.Arena.global());
            java.lang.foreign.MemorySegment fn = kernel32.find("IsProcessorFeaturePresent").orElse(null);
            if (fn == null) {
                return false;
            }
            java.lang.foreign.FunctionDescriptor desc = java.lang.foreign.FunctionDescriptor.of(
                    java.lang.foreign.ValueLayout.JAVA_INT,
                    java.lang.foreign.ValueLayout.JAVA_INT);
            java.lang.invoke.MethodHandle mh = linker.downcallHandle(fn, desc);
            int result = (int) mh.invokeExact(40); // PF_AVX512F_INSTRUCTIONS_AVAILABLE
            return result != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static long sysctlLong(String name) {
        try {
            String out = runCommandQuiet(2000L, "sysctl", "-n", name);
            if (out == null) {
                return -1L;
            }
            return Long.parseLong(out.trim());
        } catch (Throwable t) {
            return -1L;
        }
    }

    private static String runCommandQuiet(long timeoutMillis, String... command) {
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            try {
                p.getOutputStream().close();
            } catch (Throwable ignored) {
            }
            byte[][] captured = new byte[1][0];
            Thread drainer = new Thread(() -> {
                try (java.io.InputStream in = p.getInputStream()) {
                    byte[] buf = new byte[4096];
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                    int n;
                    while (out.size() < 4096 && (n = in.read(buf)) >= 0) {
                        out.write(buf, 0, Math.min(n, 4096 - out.size()));
                    }
                    while (in.read(buf) >= 0) {
                        // keep draining so the child never blocks on a full pipe
                    }
                    captured[0] = out.toByteArray();
                } catch (Throwable ignored) {
                }
            }, "intrinsic-proc-drain");
            drainer.setDaemon(true);
            drainer.start();
            boolean finished = p.waitFor(timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!finished) {
                p.destroyForcibly();
                p.waitFor(1000L, java.util.concurrent.TimeUnit.MILLISECONDS);
                try {
                    drainer.join(200L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }
            try {
                drainer.join(1000L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            if (p.exitValue() != 0) {
                return null;
            }
            return new String(captured[0], java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String readFileBounded(Path path, int maxBytes) {
        try (java.io.InputStream in = Files.newInputStream(path)) {
            byte[] bytes = in.readNBytes(maxBytes);
            return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean hasCpuFlag(String lowerFlagsLine, String flag) {
        int idx = lowerFlagsLine.indexOf(flag);
        while (idx >= 0) {
            boolean beforeOk = idx == 0 || !isFlagChar(lowerFlagsLine.charAt(idx - 1));
            int end = idx + flag.length();
            boolean afterOk = end >= lowerFlagsLine.length() || !isFlagChar(lowerFlagsLine.charAt(end));
            if (beforeOk && afterOk) {
                return true;
            }
            idx = lowerFlagsLine.indexOf(flag, idx + 1);
        }
        return false;
    }

    private static boolean isFlagChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static int firstPositiveCacheBytes(long... values) {
        for (int i = 0; i < values.length; i++) {
            long v = values[i];
            if (v > 0L && v <= Integer.MAX_VALUE) {
                return (int) v;
            }
        }
        return -1;
    }

    private static int chooseCacheSize(int current, int candidate) {
        if (candidate <= 0) {
            return current;
        }
        if (current <= 0) {
            return candidate;
        }
        return Math.min(current, candidate);
    }

    private static String readSysfsString(Path path) {
        try {
            if (!Files.exists(path)) {
                return null;
            }
            return Files.readString(path);
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    private static int parseIntSafe(String text) {
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
    /**
     * Evaluate vector kernel.
     * @param spec the spec value
     * @return the result
     */
    public static VectorProfitEstimate evaluateVectorKernel(VectorKernelSpec spec) {
        return evaluateVectorKernel(spec, HardwareProfile.detect());
    }

    /**
     * Evaluate vector kernel.
     * @param spec the spec value
     * @param profile the profile value
     * @return the result
     */
    public static VectorProfitEstimate evaluateVectorKernel(VectorKernelSpec spec, HardwareProfile profile) {
        if (spec == null) {
            throw new IllegalArgumentException("spec is required");
        }
        if (profile == null) {
            throw new IllegalArgumentException("profile is required");
        }

        int nForCost = spec.knownTripCount() >= 0 ? spec.knownTripCount() : 1024;
        long workingSetBytes = (long) Math.max(1, nForCost) * spec.bytesMovedPerElem();
        CacheTier tier = cacheTierFor(workingSetBytes, profile);
        double bandwidthBytesPerCycle = bandwidthFor(tier, profile);
        double memoryCyclesPerElem = (double) spec.bytesMovedPerElem() / bandwidthBytesPerCycle;
        double arithmeticIntensity = (double) spec.opsPerElem() / (double) spec.bytesMovedPerElem();

        int recommendedUnroll = selectUnroll(spec, profile);
        if (tier == CacheTier.DRAM && arithmeticIntensity < 0.15 && recommendedUnroll > 2) {
            recommendedUnroll = 2;
        }

        int safeLanes = Math.max(1, spec.lanes());
        int storeVecs = storeVecsFor(spec.opClass());
        int activeStreams = spec.liveInputVecs() + storeVecs;
        double prefetchScale = activeStreams > 4 ? (1.0 + (0.08 * (activeStreams - 4))) : 1.0;
        double adjustedMemoryCyclesPerElem = memoryCyclesPerElem * prefetchScale;
        if (workingSetBytes > 8 * 1024 * 1024) {
            adjustedMemoryCyclesPerElem += 0.15;
        } else if (workingSetBytes > 256 * 1024) {
            adjustedMemoryCyclesPerElem += 0.04;
        }
        double memPortCyclesPerElem = Math.max(spec.liveInputVecs() / 2.0, storeVecs / 1.0) / safeLanes;

        int peakLiveVecRegs = liveVecRegs(spec, recommendedUnroll);
        int spillRegs = Math.max(0, peakLiveVecRegs - (profile.physicalVecRegs() - profile.reservedScratchRegs()));
        double spillPenaltyPerElem = spillRegs * (2.5 / Math.max(1, spec.lanes()));

        double scalarCyclesPerElem = scalarCyclesPerElem(spec.opClass());
        double vecThroughputCycles = vecThroughputCyclesPerElem(spec.opClass(), spec.lanes(), profile.executionPorts());
        double vecLoopCarriedLatency = vecLoopCarriedLatencyCyclesPerElem(spec.opClass(), spec.lanes(), recommendedUnroll);

        double vecComputeCyclesPerElem = Math.max(vecThroughputCycles, vecLoopCarriedLatency);
        double effectiveVecCyclesPerElem = Math.max(Math.max(vecComputeCyclesPerElem, memPortCyclesPerElem), adjustedMemoryCyclesPerElem) + spillPenaltyPerElem;

        double setupCycles = (spec.hasAliasGuard() ? 3.0 : 0.0)
                + (spec.liveConstVecs() * 1.5)
                + (spec.hasHorizontalReduction() ? 7.0 : 0.0);
        double avgTailCycles = (spec.opClass() == OpClass.SLP_PACK) ? 0.0
                : ((spec.lanes() - 1) / 2.0) * scalarCyclesPerElem
                + (((recommendedUnroll - 1) / 2.0) * spec.lanes()) * vecThroughputCycles;

        int breakEvenN;
        double denominator = scalarCyclesPerElem - effectiveVecCyclesPerElem;
        if (denominator <= 0.05) {
            breakEvenN = Integer.MAX_VALUE;
        } else {
            breakEvenN = (int) Math.ceil((setupCycles + avgTailCycles) / Math.max(0.05, denominator));
            if (breakEvenN < 0) {
                breakEvenN = Integer.MAX_VALUE;
            }
        }

        double speedupN = spec.knownTripCount() >= 0 ? spec.knownTripCount() : 1024;
        double scalarTotal = scalarTotalCycles(speedupN, scalarCyclesPerElem);
        double vectorTotal = vectorTotalCycles(speedupN, effectiveVecCyclesPerElem, setupCycles, avgTailCycles);
        double estimatedSpeedup = scalarTotal / Math.max(0.001, vectorTotal);

        boolean profitable;
        String reason;
        if (spec.knownTripCount() >= 0) {
            double exactScalar = scalarTotalCycles(spec.knownTripCount(), scalarCyclesPerElem);
            double exactVector = vectorTotalCycles(spec.knownTripCount(), effectiveVecCyclesPerElem, setupCycles, avgTailCycles);
            profitable = exactVector < exactScalar;
            if (profitable) {
                reason = "vector wins at known trip count";
            } else {
                reason = "scalar wins at known trip count";
            }
        } else {
            profitable = estimatedSpeedup > 1.10 && breakEvenN != Integer.MAX_VALUE;
            if (profitable) {
                reason = "profitable for steady-state trip count";
            } else {
                reason = "no steady-state speedup";
            }
        }

        if (spillRegs > 0) {
            reason = reason + ", spill pressure";
        }
        if (tier == CacheTier.DRAM && arithmeticIntensity < 0.15) {
            reason = reason + ", dram bandwidth bound";
        }

        return new VectorProfitEstimate(
                profitable,
                breakEvenN,
                arithmeticIntensity,
                recommendedUnroll,
                estimatedSpeedup,
                tier.name(),
                peakLiveVecRegs,
                reason);
    }

    private enum CacheTier {
        L1,
        L2,
        L3,
        DRAM
    }

    private static CacheTier cacheTierFor(long workingSetBytes, HardwareProfile profile) {
        if (workingSetBytes <= profile.l1Bytes()) {
            return CacheTier.L1;
        }
        if (workingSetBytes <= profile.l2Bytes()) {
            return CacheTier.L2;
        }
        if (workingSetBytes <= profile.l3Bytes()) {
            return CacheTier.L3;
        }
        return CacheTier.DRAM;
    }

    private static double bandwidthFor(CacheTier tier, HardwareProfile profile) {
        if (tier == CacheTier.L1) {
            return profile.l1BytesPerCycle();
        }
        if (tier == CacheTier.L2) {
            return profile.l2BytesPerCycle();
        }
        if (tier == CacheTier.L3) {
            return profile.l3BytesPerCycle();
        }
        return profile.dramBytesPerCycle();
    }

    private static int selectUnroll(VectorKernelSpec spec, HardwareProfile profile) {
        int budget = profile.physicalVecRegs() - profile.reservedScratchRegs();
        int requested = normalizeUnrollCandidate(spec.requestedUnroll());
        int candidate = requested;
        while (candidate >= 1) {
            int live = liveVecRegs(spec, candidate);
            if (live <= budget) {
                return candidate;
            }
            if (candidate == 4) {
                candidate = 2;
                continue;
            }
            if (candidate == 2) {
                candidate = 1;
                continue;
            }
            return 1;
        }
        return 1;
    }

    private static int normalizeUnrollCandidate(int requestedUnroll) {
        if (requestedUnroll >= 4) {
            return 4;
        }
        if (requestedUnroll >= 2) {
            return 2;
        }
        return 1;
    }

    private static int liveVecRegs(VectorKernelSpec spec, int unroll) {
        int accumulatorsPerLane = accumulatorsPerLane(spec.opClass());
        return spec.liveInputVecs() + spec.liveConstVecs() + (accumulatorsPerLane * unroll);
    }

    private static int accumulatorsPerLane(OpClass opClass) {
        if (opClass == OpClass.STREAMING_ALU || opClass == OpClass.STRIDED_GATHER) {
            return 0;
        }
        return 1;
    }

    private static int storeVecsFor(OpClass opClass) {
        if (opClass == OpClass.REDUCTION_ADD_DOT
                || opClass == OpClass.REDUCTION_MIN_MAX
                || opClass == OpClass.WIDENING_DOT) {
            return 0;
        }
        // streaming and SLP kernels store results
        return 1;
    }

    private static double scalarCyclesPerElem(OpClass opClass) {
        if (opClass == OpClass.STREAMING_ALU) {
            return 1.0;
        }
        if (opClass == OpClass.FMA_TERNARY) {
            return 2.0;
        }
        if (opClass == OpClass.REDUCTION_ADD_DOT) {
            return 1.0;
        }
        if (opClass == OpClass.REDUCTION_MIN_MAX) {
            return 1.0;
        }
        if (opClass == OpClass.WIDENING_DOT) {
            return 2.0;
        }
        if (opClass == OpClass.DIV_SQRT) {
            return 12.0;
        }
        if (opClass == OpClass.STRIDED_GATHER) {
            return 3.0;
        }
        if (opClass == OpClass.PREFIX_SCAN) {
            return 3.0;
        }
        if (opClass == OpClass.SLP_PACK) {
            return 2.0;
        }
        return 1.0;
    }

    private static double vecThroughputCyclesPerElem(OpClass opClass, int lanes, int executionPorts) {
        int safeLanes = Math.max(1, lanes);
        int ports = Math.max(1, executionPorts);
        if (opClass == OpClass.STREAMING_ALU) {
            return 1.0 / (safeLanes * ports);
        }
        if (opClass == OpClass.FMA_TERNARY) {
            return 1.0 / (safeLanes * ports);
        }
        if (opClass == OpClass.REDUCTION_ADD_DOT) {
            return 1.0 / (safeLanes * ports);
        }
        if (opClass == OpClass.REDUCTION_MIN_MAX) {
            return 1.0 / (safeLanes * ports);
        }
        if (opClass == OpClass.WIDENING_DOT) {
            // widening , unpacks and extra arithmetic reduce effective throughput
            return 1.5 / (safeLanes * ports);
        }
        if (opClass == OpClass.DIV_SQRT) {
            return 12.0 / safeLanes;
        }
        if (opClass == OpClass.STRIDED_GATHER) {
            return 2.0 / safeLanes;
        }
        if (opClass == OpClass.PREFIX_SCAN) {
            return 1.0 / (safeLanes * ports);
        }
        if (opClass == OpClass.SLP_PACK) {
            return 1.0 / (safeLanes * ports);
        }
        return 1.0 / safeLanes;
    }

    private static double vecLoopCarriedLatencyCyclesPerElem(OpClass opClass, int lanes, int unroll) {
        int safeLanes = Math.max(1, lanes);
        int safeUnroll = Math.max(1, unroll);
        if (opClass == OpClass.REDUCTION_ADD_DOT) {
            return 3.5 / (safeLanes * safeUnroll);
        }
        if (opClass == OpClass.FMA_TERNARY) {
            // fma reduction chain latency when used as dependent accumulation
            return 3.5 / (safeLanes * safeUnroll);
        }
        if (opClass == OpClass.REDUCTION_MIN_MAX) {
            return 2.0 / (safeLanes * safeUnroll);
        }
        if (opClass == OpClass.WIDENING_DOT) {
            return 3.5 / (safeLanes * safeUnroll);
        }
        if (opClass == OpClass.DIV_SQRT) {
            return 12.0 / safeLanes;
        }
        if (opClass == OpClass.PREFIX_SCAN) {
            int log2 = log2Ceil(safeLanes);
            // Hillis-Steele cross-lane shuffle latency grows with log2(lanes)
            return (double) log2 / safeLanes;
        }
        return 0.0;
    }

    private static int log2Ceil(int value) {
        int v = Math.max(1, value);
        if (v > (1 << 30)) {
            return 31;
        }
        int log = 0;
        int cur = 1;
        while (cur < v) {
            cur <<= 1;
            log++;
        }
        return log;
    }

    private static double scalarTotalCycles(double n, double scalarCyclesPerElem) {
        return n * scalarCyclesPerElem;
    }

    private static double vectorTotalCycles(double n, double effectiveVecCyclesPerElem, double setupCycles, double avgTailCycles) {
        return setupCycles + (n * effectiveVecCyclesPerElem) + avgTailCycles;
    }

    public static ScalarReplacementEstimate evaluateScalarReplacement(
            int promotedFieldSlots,
            int inlinedAllocSites,
            int maxLoopNestDepth,
            int fieldAccessesPerIter) {
        if (promotedFieldSlots < 0 || inlinedAllocSites < 0 || maxLoopNestDepth < 0 || fieldAccessesPerIter < 0) {
            throw new IllegalArgumentException("scalar replacement inputs must not be negative");
        }

        double savedCycles = (inlinedAllocSites * 18.0) + (fieldAccessesPerIter * 1.5);
        int pressure = promotedFieldSlots * (1 + maxLoopNestDepth);
        double spillPenaltyCycles = pressure > 12 ? (pressure - 12) * 2.5 : 0.0;

        boolean reject = promotedFieldSlots > 12 || pressure > 12;
        boolean profitable = !reject && savedCycles > 0.0;

        String reason;
        if (promotedFieldSlots > 12) {
            reason = "reject, promoted field slots exceed gpr budget";
        } else if (pressure > 12) {
            reason = "reject, deep-loop spill overflow";
        } else if (profitable) {
            reason = "profitable scalar replacement";
        } else {
            reason = "no measurable scalar replacement gain";
        }

        return new ScalarReplacementEstimate(profitable, promotedFieldSlots, savedCycles, spillPenaltyCycles, reason);
    }

    public static MonomorphizationEstimate evaluateMonomorphization(
            int targetCount,
            int avgCalleeBytecodeBytes,
            int callSiteLoopDepth) {
        if (targetCount < 0 || avgCalleeBytecodeBytes < 0 || callSiteLoopDepth < 0) {
            throw new IllegalArgumentException("monomorphization inputs must not be negative");
        }

        double devirtGainCycles = 12.0 + (4.0 * callSiteLoopDepth);
        double bloatBytes = (double) targetCount * (double) avgCalleeBytecodeBytes;
        boolean reject = targetCount > 3 || bloatBytes > 650.0;
        boolean profitable = !reject && targetCount > 0;

        String reason;
        if (targetCount > 3) {
            reason = "reject, polymorphic target count exceeds inline budget";
        } else if (bloatBytes > 650.0) {
            reason = "reject, code bloat exceeds c2 inline budget";
        } else if (profitable) {
            reason = "profitable monomorphization";
        } else {
            reason = "no monomorphization targets";
        }

        return new MonomorphizationEstimate(profitable, targetCount, devirtGainCycles, bloatBytes, reason);
    }

    /**
     * Evaluate loop idiom.
     * @param idiomKind the idiom kind value
     * @param knownTripCount the known trip count value
     * @return the result
     */
    public static LoopIdiomEstimate evaluateLoopIdiom(String idiomKind, int knownTripCount) {
        if (idiomKind == null || idiomKind.isBlank()) {
            throw new IllegalArgumentException("idiomKind is required");
        }

        double intrinsicCallCycles = 3.0;
        double scalarCyclesPerIter = 1.0;

        int breakEvenN;
        if (scalarCyclesPerIter <= 0.0) {
            breakEvenN = Integer.MAX_VALUE;
        } else {
            breakEvenN = (int) Math.ceil(intrinsicCallCycles / scalarCyclesPerIter);
        }

        boolean profitable;
        String reason;
        if (knownTripCount >= 0 && knownTripCount <= 2) {
            profitable = false;
            reason = "reject, trip count too small for intrinsic call overhead";
        } else if (knownTripCount < 0) {
            profitable = true;
            reason = "profitable for dynamic trip count";
        } else {
            double scalarTotal = knownTripCount * scalarCyclesPerIter;
            profitable = intrinsicCallCycles < scalarTotal;
            if (profitable) {
                reason = "profitable loop idiom replacement";
            } else {
                reason = "reject, intrinsic call overhead dominates";
            }
        }

        return new LoopIdiomEstimate(profitable, breakEvenN, reason);
    }

    public static ExpressionTreeEstimate evaluateExpressionTree(
            int nodeCount,
            int originalDepth,
            int balancedDepth,
            int eliminatedNodes) {
        if (nodeCount < 0 || originalDepth < 0 || balancedDepth < 0 || eliminatedNodes < 0) {
            throw new IllegalArgumentException("expression tree inputs must not be negative");
        }
        if (balancedDepth > originalDepth) {
            throw new IllegalArgumentException("balancedDepth must not exceed originalDepth");
        }

        double latencySavingsCycles = ((originalDepth - balancedDepth) * 3.0) + (eliminatedNodes * 1.5);
        boolean profitable = latencySavingsCycles > 0.0;
        String reason;
        if (profitable) {
            reason = "profitable expression tree rewrite";
        } else {
            reason = "no latency savings";
        }
        return new ExpressionTreeEstimate(profitable, latencySavingsCycles, reason);
    }

    public static boolean evaluateSlpBlock(
            ElementClass elem,
            int lanes,
            int packCount,
            int verticalOps,
            int horizontalReductions,
            int aliasGuards) {
        return evaluateSlpBlock(elem, lanes, packCount, verticalOps, 0, horizontalReductions, aliasGuards);
    }

    public static boolean evaluateSlpBlock(
            ElementClass elem,
            int lanes,
            int packCount,
            int verticalOps,
            int memoryPackCount,
            int horizontalReductions,
            int aliasGuards) {
        if (elem == null || lanes < 4 || packCount <= 0 || verticalOps <= 0) {
            return false;
        }
        int safeHorizontal = Math.max(0, horizontalReductions);
        int safeGuards = Math.max(0, aliasGuards);
        int safeMemoryPacks = Math.max(0, memoryPackCount);
        double opCycles = (elem == ElementClass.F64 || elem == ElementClass.I64) ? 1.25 : 1.0;
        double scalarCycles = (double) packCount * lanes * verticalOps * opCycles
                + (double) safeHorizontal * Math.max(0, lanes - 1) * opCycles
                + (double) safeMemoryPacks * lanes * 0.5 * opCycles;
        // Include fixed call/unbox overhead, alias guard cost, and horizontal shuffle cost
        double simdCycles = 12.0
                + (double) safeGuards * 3.0
                + (double) safeHorizontal * 8.0
                + (double) packCount * verticalOps * opCycles
                + (double) safeMemoryPacks * 1.0 * opCycles;
        return scalarCycles >= simdCycles * 1.25;
    }

    public static boolean shouldInlineCallSite(
            int specializedInstCost,
            int callerInstCount,
            int callSiteLoopDepth,
            int prunedBranches,
            int constantArgs,
            int allocaCount,
            boolean alwaysInline,
            boolean inlineHint,
            boolean noInline) {
        if (noInline) {
            return false;
        }
        if (specializedInstCost < 0 || callerInstCount < 0) {
            return false;
        }
        // Hard JVM method size safety cap to prevent exponential DAG inlining growth
        int safeCallerInstCount = Math.max(0, callerInstCount);
        int safeSpecializedCost = Math.max(0, specializedInstCost);
        if (safeCallerInstCount + safeSpecializedCost > 6000) {
            return false;
        }
        if (alwaysInline) {
            return true;
        }

        int safeLoopDepth = Math.max(0, callSiteLoopDepth);
        int safePrunedBranches = Math.max(0, prunedBranches);
        int safeConstantArgs = Math.max(0, constantArgs);
        int safeAllocaCount = Math.max(0, allocaCount);
        int loopMultiplier = Math.min(1 + (safeLoopDepth * 4), 9);

        int callOverheadSaving = 14 * loopMultiplier;
        int constantArgSaving = safeConstantArgs * 3 * loopMultiplier;
        int prunedBranchSaving = safePrunedBranches * 16 * loopMultiplier;
        int allocaSaving = safeAllocaCount * 8;
        int inlineHintBonus = inlineHint ? 8 : 0;

        int benefit = callOverheadSaving + constantArgSaving + prunedBranchSaving + allocaSaving + inlineHintBonus;
        int cost = safeSpecializedCost;

        int threshold = 0;
        if (safeSpecializedCost <= 8) {
            threshold = -2;
        }
        return benefit >= cost + threshold;
    }

    /**
     * Recommend gemm block params.
     * @param profile the profile value
     * @param elemBytes the elem bytes value
     * @param lanes the lanes value
     * @return the result
     */
    public static int[] recommendGemmBlockParams(HardwareProfile profile, int elemBytes, int lanes) {
        if (profile == null) {
            throw new IllegalArgumentException("profile is required");
        }
        if (elemBytes <= 0) {
            throw new IllegalArgumentException("elemBytes must be positive");
        }
        if (lanes <= 0) {
            throw new IllegalArgumentException("lanes must be positive");
        }
        int budget = Math.max(4, profile.physicalVecRegs() - profile.reservedScratchRegs());
        int bestMr = 4;
        int bestNrVecs = 2;
        int bestProduct = -1;
        for (int mr = 2; mr <= budget; mr++) {
            for (int nrVecs = 1; nrVecs <= budget; nrVecs++) {
                int used = (mr * nrVecs) + mr + nrVecs;
                if (used > budget) {
                    continue;
                }
                int product = mr * nrVecs;
                boolean take = false;
                if (product > bestProduct) {
                    take = true;
                } else if (product == bestProduct) {
                    int nrPenalty = (nrVecs >= 2 && nrVecs <= 3) ? 0 : 1;
                    int bestNrPenalty = (bestNrVecs >= 2 && bestNrVecs <= 3) ? 0 : 1;
                    if (nrPenalty != bestNrPenalty) {
                        take = nrPenalty < bestNrPenalty;
                    } else if (mr > bestMr) {
                        take = true;
                    }
                }
                if (take) {
                    bestProduct = product;
                    bestMr = mr;
                    bestNrVecs = nrVecs;
                }
            }
        }

        int l1BudgetBytes = (int) Math.max(4096, (profile.l1Bytes() * 3L) / 4L);
        int nrElems = bestNrVecs * lanes;
        // kc * (mc + nrElems) * elemBytes <= l1BudgetBytes
        // choose kc first: fit A panel (mc*kc) and B panel (kc*nrElems) in L1
        int denomK = Math.max(1, (bestMr + nrElems) * elemBytes);
        int rawKc = l1BudgetBytes / denomK;
        int kc = clampToMultiple(rawKc, 16, 16, 512);
        if (kc < 16) {
            kc = Math.max(4, rawKc);
        }
        int denomM = Math.max(1, kc * elemBytes);
        int rawMc = (l1BudgetBytes / denomM) - nrElems;
        int mc = clampToMultiple(rawMc, bestMr, bestMr, 256);
        if (mc < bestMr) {
            mc = bestMr;
        }
        // ensure the final sizing satisfies the L1 budget
        while (kc > 16 && (long) kc * ((long) mc + nrElems) * elemBytes > l1BudgetBytes) {
            kc -= 16;
        }
        while (mc > bestMr && (long) kc * ((long) mc + nrElems) * elemBytes > l1BudgetBytes) {
            mc -= bestMr;
        }
        return new int[] { bestMr, bestNrVecs, kc, mc };
    }

    private static int clampToMultiple(int value, int multiple, int min, int max) {
        if (multiple <= 0) {
            return Math.max(min, Math.min(max, value));
        }
        int v = (value / multiple) * multiple;
        if (v < min) {
            v = min;
        }
        if (v > max) {
            v = ((max / multiple) * multiple);
            if (v < min) {
                v = min;
            }
        }
        return v;
    }

    public static boolean shouldFullUnrollLoop(
            int tripCount,
            int bodyInstCount,
            int callerInstCount,
            boolean hasMemoryOps,
            boolean containsNestedLoop) {
        if (tripCount <= 0 || containsNestedLoop) {
            return false;
        }
        int maxFullUnrollTripCount = 16;
        if (tripCount > maxFullUnrollTripCount) {
            return false;
        }
        int safeBodyInstCount = Math.max(0, bodyInstCount);
        int safeCallerInstCount = Math.max(0, callerInstCount);
        int unrolledCost = tripCount * safeBodyInstCount;
        int budget = hasMemoryOps ? 192 : 96;
        if (unrolledCost > budget) {
            return false;
        }
        int growth = unrolledCost - safeBodyInstCount;
        int maxGrowth = hasMemoryOps ? 160 : 64;
        if (growth > maxGrowth) {
            return false;
        }
        if (safeCallerInstCount + growth > 6000) {
            return false;
        }
        return true;
    }
}
