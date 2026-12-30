package intrinsic.vm;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;

// Reads HotSpot VM metadata from libjvm symbols exposed to the process.
// Resolves gHotSpotVMStructs, gHotSpotVMTypes, gHotSpotVMFlags, and int/long constant tables.
// Parses entries using exported stride/offset symbols with 64-bit defaults when missing.
// Exposes field offsets, static field addresses, type sizes, constants, and flag addresses.
// When a flag is absent from the table, scans readable libjvm memory for a matching JVMFlag shape.
public final class HotSpotVmStructs {

    public record StructField(String typeName, String fieldName, String typeString,
                              boolean isStatic, long offset, long address) {
    }

    public record VmType(String typeName, String superclassName, boolean isOop,
                         boolean isInteger, boolean isUnsigned, long size) {
    }

    public record VmFlag(String name, String type, long addr) {
    }

    private static final boolean AVAILABLE;
    private static final Throwable INIT_ERROR;
    private static final Map<String, StructField> FIELDS;
    private static final Map<String, VmType> TYPES;
    private static final Map<String, VmFlag> FLAGS;
    private static final Map<String, Long> INT_CONSTANTS;
    private static final Map<String, Long> SCANNED_FLAGS = new ConcurrentHashMap<>();

    static {
        boolean available = false;
        Throwable error = null;
        Map<String, StructField> fields = Map.of();
        Map<String, VmType> types = Map.of();
        Map<String, VmFlag> flags = Map.of();
        Map<String, Long> intConstants = Map.of();
        try {
            Intrinsic.bootstrapUnsafe();
            SymbolLookup lookup = resolveLibjvm();

            long structsSym = findSymbol(lookup, "gHotSpotVMStructs");
            if (structsSym == 0L) {
                throw new IllegalStateException("gHotSpotVMStructs symbol not found");
            }
            long structs = readAddressIfReadable(structsSym);
            if (structs == 0L) {
                throw new IllegalStateException("gHotSpotVMStructs pointer is null or unreadable");
            }

            long typesSym = findSymbol(lookup, "gHotSpotVMTypes");
            if (typesSym == 0L) {
                throw new IllegalStateException("gHotSpotVMTypes symbol not found");
            }
            long typesAddr = readAddressIfReadable(typesSym);
            if (typesAddr == 0L) {
                throw new IllegalStateException("gHotSpotVMTypes pointer is null or unreadable");
            }

            fields = Collections.unmodifiableMap(parseStructs(structs, lookup));
            types = Collections.unmodifiableMap(parseTypes(typesAddr, lookup));

            long flagsSym = findSymbol(lookup, "gHotSpotVMFlags");
            long flagsAddr = flagsSym == 0L ? 0L : readAddressIfReadable(flagsSym);
            flags = Collections.unmodifiableMap(parseFlags(flagsAddr, lookup));

            intConstants = Collections.unmodifiableMap(parseConstants(lookup));
            available = true;
        } catch (Throwable t) {
            error = t;
        }
        AVAILABLE = available;
        INIT_ERROR = error;
        FIELDS = fields;
        TYPES = types;
        FLAGS = flags;
        INT_CONSTANTS = intConstants;
    }

    private HotSpotVmStructs() {
    }

    public static boolean isAvailable() {
        return AVAILABLE;
    }

    public static Throwable initializationError() {
        return INIT_ERROR;
    }

    public static boolean hasField(String typeName, String fieldName) {
        ensureAvailable();
        return FIELDS.containsKey(key(typeName, fieldName));
    }

    public static long fieldOffset(String typeName, String fieldName) {
        ensureAvailable();
        StructField f = FIELDS.get(key(typeName, fieldName));
        if (f == null) {
            throw new IllegalStateException("VM struct field not found: " + typeName + "::" + fieldName);
        }
        if (f.isStatic()) {
            throw new IllegalStateException("VM struct field is static (use staticFieldAddress): " + typeName + "::" + fieldName);
        }
        long offset = f.offset();
        if (offset < 0 || offset >= 65536) {
            throw new IllegalStateException("VM struct field offset out of range: " + typeName + "::" + fieldName + " = " + offset);
        }
        return offset;
    }

    public static long firstFieldOffset(String... typeAndFieldPairs) {
        ensureAvailable();
        if (typeAndFieldPairs == null || (typeAndFieldPairs.length % 2) != 0) {
            throw new IllegalArgumentException("typeAndFieldPairs must be non-null and even-sized (typeName, fieldName, ...)");
        }
        for (int i = 0; i < typeAndFieldPairs.length; i += 2) {
            StructField f = FIELDS.get(key(typeAndFieldPairs[i], typeAndFieldPairs[i + 1]));
            if (f == null || f.isStatic()) continue;
            long offset = f.offset();
            if (offset >= 0 && offset < 65536) {
                return offset;
            }
        }
        StringBuilder sb = new StringBuilder("No usable non-static VM struct field found among: ");
        for (int i = 0; i < typeAndFieldPairs.length; i += 2) {
            if (i > 0) sb.append(", ");
            sb.append(typeAndFieldPairs[i]).append("::").append(typeAndFieldPairs[i + 1]);
        }
        throw new IllegalStateException(sb.toString());
    }

    public static long staticFieldAddress(String typeName, String fieldName) {
        ensureAvailable();
        StructField f = FIELDS.get(key(typeName, fieldName));
        if (f == null) {
            throw new IllegalStateException("VM struct field not found: " + typeName + "::" + fieldName);
        }
        if (!f.isStatic()) {
            throw new IllegalStateException("VM struct field is not static: " + typeName + "::" + fieldName);
        }
        return f.address();
    }

    public static long typeSize(String typeName) {
        ensureAvailable();
        VmType t = TYPES.get(typeName);
        if (t == null) {
            throw new IllegalStateException("VM type not found: " + typeName);
        }
        return t.size();
    }

    public static OptionalLong flagAddress(String flagName) {
        ensureAvailable();
        VmFlag f = FLAGS.get(flagName);
        if (f != null) {
            return OptionalLong.of(f.addr());
        }
        Long scanned = SCANNED_FLAGS.get(flagName);
        if (scanned != null) {
            return OptionalLong.of(scanned);
        }
        long addr = scanFlagAddress(flagName);
        if (addr != 0L) {
            SCANNED_FLAGS.put(flagName, addr);
            return OptionalLong.of(addr);
        }
        return OptionalLong.empty();
    }

    private record MemoryRange(long lo, long hi) {
    }

    private static long scanFlagAddress(String flagName) {
        if (flagName == null || flagName.isEmpty()) {
            return 0L;
        }
        try {
            List<MemoryRange> scanRanges = new ArrayList<>();
            List<MemoryRange> readableRanges = new ArrayList<>();
            if (!collectScanRanges(scanRanges, readableRanges)) {
                return 0L;
            }
            if (scanRanges.isEmpty()) {
                return 0L;
            }
            int nameLen = flagName.length();
            for (MemoryRange r : scanRanges) {
                long start = (r.lo + 7L) & ~7L;
                if (Long.compareUnsigned(start, r.lo) < 0) {
                    continue;
                }
                if (Long.compareUnsigned(r.lo, -8L) > 0) {
                    continue;
                }
                if (Long.compareUnsigned(start, r.lo + 8L) < 0) {
                    if (Long.compareUnsigned(start, -8L) > 0) {
                        continue;
                    }
                    start += 8L;
                }
                for (long p = start; (r.hi == 0L || Long.compareUnsigned(p, r.hi) < 0) && Long.compareUnsigned(r.hi - p, 16L) >= 0; p += 8L) {
                    long nameAddr = Unsafe.getLong(p);
                    if (!inReadableRange(readableRanges, nameAddr, nameLen + 1L)) {
                        if (Long.compareUnsigned(p, -8L) >= 0) {
                            break;
                        }
                        continue;
                    }
                    if (!matchesCString(nameAddr, flagName, nameLen)) {
                        if (Long.compareUnsigned(p, -8L) >= 0) {
                            break;
                        }
                        continue;
                    }
                    // JVMFlag on JDK 25+: _addr at -8, _name at 0, _flags at +8, _type at +12
                    int flags = Unsafe.getInt(p + 8L);
                    int type = Unsafe.getInt(p + 12L);
                    if (type != 0 || (flags & 0x10) == 0) {
                        if (Long.compareUnsigned(p, -8L) >= 0) {
                            break;
                        }
                        continue;
                    }
                    long flagAddr = Unsafe.getLong(p - 8L);
                    if (!inReadableRange(readableRanges, flagAddr, 1L)) {
                        if (Long.compareUnsigned(p, -8L) >= 0) {
                            break;
                        }
                        continue;
                    }
                    byte val = Unsafe.getByte(flagAddr);
                    if (val == 0 || val == 1) {
                        return flagAddr;
                    }
                    if (Long.compareUnsigned(p, -8L) >= 0) {
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return 0L;
    }

    private static boolean collectScanRanges(List<MemoryRange> scanRanges, List<MemoryRange> readableRanges) {
        boolean ok;
        Path maps = Path.of("/proc/self/maps");
        if (Files.isReadable(maps)) {
            ok = collectScanRangesFromProcMaps(scanRanges, readableRanges, maps);
        } else {
            String os = System.getProperty("os.name", "").toLowerCase();
            if (os.contains("mac") || os.contains("darwin")) {
                ok = collectScanRangesFromMachVmRegion(scanRanges, readableRanges);
            } else {
                ok = collectScanRangesFromVirtualQuery(scanRanges, readableRanges);
            }
        }
        if (ok) {
            List<MemoryRange> mergedScan = sortAndMergeRanges(scanRanges);
            if (mergedScan != scanRanges) {
                scanRanges.clear();
                scanRanges.addAll(mergedScan);
            }
            List<MemoryRange> mergedReadable = sortAndMergeRanges(readableRanges);
            if (mergedReadable != readableRanges) {
                readableRanges.clear();
                readableRanges.addAll(mergedReadable);
            }
        }
        return ok;
    }

    private static List<MemoryRange> sortAndMergeRanges(List<MemoryRange> ranges) {
        if (ranges.isEmpty()) {
            return ranges;
        }
        ranges.sort((a, b) -> Long.compareUnsigned(a.lo, b.lo));
        List<MemoryRange> merged = new ArrayList<>(ranges.size());
        for (MemoryRange r : ranges) {
            if (r.lo == 0L && r.hi == 0L) {
                continue;
            }
            if (r.hi != 0L && Long.compareUnsigned(r.hi, r.lo) <= 0) {
                continue;
            }
            if (!merged.isEmpty()) {
                MemoryRange prev = merged.get(merged.size() - 1);
                if (prev.hi == 0L) {
                    continue;
                }
                if (Long.compareUnsigned(r.lo, prev.hi) <= 0) {
                    if (r.hi == 0L || Long.compareUnsigned(r.hi, prev.hi) > 0) {
                        merged.set(merged.size() - 1, new MemoryRange(prev.lo, r.hi));
                    }
                    continue;
                }
            }
            merged.add(r);
        }
        return merged;
    }

    private static boolean collectScanRangesFromProcMaps(List<MemoryRange> scanRanges, List<MemoryRange> readableRanges, Path maps) {
        try {
            for (String line : Files.readAllLines(maps)) {
                String[] fields = line.trim().split("\\s+");
                if (fields.length < 2 || !fields[1].startsWith("r")) {
                    continue;
                }
                String[] bounds = fields[0].split("-");
                if (bounds.length != 2) {
                    continue;
                }
                long lo = Long.parseUnsignedLong(bounds[0], 16);
                long hi = Long.parseUnsignedLong(bounds[1], 16);
                MemoryRange range = new MemoryRange(lo, hi);
                readableRanges.add(range);
                if (line.contains("libjvm") && fields[1].indexOf('x') < 0) {
                    scanRanges.add(range);
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean collectScanRangesFromMachVmRegion(List<MemoryRange> scanRanges, List<MemoryRange> readableRanges) {
        try {
            java.lang.invoke.MethodHandle region = machVmRegion();
            if (region == null) {
                return false;
            }
            int task = machTaskSelfPort();
            if (!machTaskSelfResolved) {
                return false;
            }
            long seedAddr = knownJvmSymbolAddress();
            if (seedAddr == 0L) {
                return false;
            }
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment regionAddrPtr = arena.allocate(java.lang.foreign.ValueLayout.JAVA_LONG);
                MemorySegment regionSizePtr = arena.allocate(java.lang.foreign.ValueLayout.JAVA_LONG);
                MemorySegment infoPtr = arena.allocate(36L, 8L);
                MemorySegment infoCntPtr = arena.allocate(java.lang.foreign.ValueLayout.JAVA_INT);
                MemorySegment objectNamePtr = arena.allocate(java.lang.foreign.ValueLayout.JAVA_INT);

                long maxDistance = 64L * 1024L * 1024L;
                long cur = seedAddr;
                long guard = 0L;
                long maxSteps = 512L;
                while (guard++ < maxSteps) {
                    if (Long.compareUnsigned(cur, seedAddr) > 0
                            && Long.compareUnsigned(cur - seedAddr, maxDistance) > 0) {
                        break;
                    }
                    regionAddrPtr.set(java.lang.foreign.ValueLayout.JAVA_LONG, 0L, cur);
                    infoCntPtr.set(java.lang.foreign.ValueLayout.JAVA_INT, 0L, VM_REGION_BASIC_INFO_COUNT_64);
                    int rc = (int) region.invokeExact(
                            task,
                            regionAddrPtr,
                            regionSizePtr,
                            VM_REGION_BASIC_INFO_64,
                            infoPtr,
                            infoCntPtr,
                            objectNamePtr);
                    long regionAddr = regionAddrPtr.get(java.lang.foreign.ValueLayout.JAVA_LONG, 0L);
                    long regionSize = regionSizePtr.get(java.lang.foreign.ValueLayout.JAVA_LONG, 0L);
                    if (rc != KERN_SUCCESS || regionSize == 0L) {
                        break;
                    }
                    long regionEnd = regionAddr + regionSize;
                    if (regionEnd == 0L || Long.compareUnsigned(regionEnd, regionAddr) < 0) {
                        break;
                    }
                    if (Long.compareUnsigned(regionAddr, seedAddr) > 0
                            && Long.compareUnsigned(regionAddr - seedAddr, maxDistance) > 0) {
                        break;
                    }
                    int protection = infoPtr.get(java.lang.foreign.ValueLayout.JAVA_INT, 0L);
                    if ((protection & VM_PROT_READ) != 0) {
                        MemoryRange range = new MemoryRange(regionAddr, regionEnd);
                        readableRanges.add(range);
                        if ((protection & VM_PROT_EXECUTE) == 0) {
                            scanRanges.add(range);
                        }
                    }
                    // Advance past this region, including across PROT_NONE alignment gaps
                    if (Long.compareUnsigned(regionEnd, cur) <= 0) {
                        break;
                    }
                    cur = regionEnd;
                }

                // Walk backward from the region containing seedAddr to cover module segments before the seed
                regionAddrPtr.set(java.lang.foreign.ValueLayout.JAVA_LONG, 0L, seedAddr);
                infoCntPtr.set(java.lang.foreign.ValueLayout.JAVA_INT, 0L, VM_REGION_BASIC_INFO_COUNT_64);
                int seedRc = (int) region.invokeExact(
                        task,
                        regionAddrPtr,
                        regionSizePtr,
                        VM_REGION_BASIC_INFO_64,
                        infoPtr,
                        infoCntPtr,
                        objectNamePtr);
                long seedRegionAddr = regionAddrPtr.get(java.lang.foreign.ValueLayout.JAVA_LONG, 0L);
                long seedRegionSize = regionSizePtr.get(java.lang.foreign.ValueLayout.JAVA_LONG, 0L);
                if (seedRc == KERN_SUCCESS && seedRegionSize != 0L && seedRegionAddr != 0L) {
                    long pageSize = Math.max(4096L, Unsafe.pageSize());
                    long maxProbeStep = 4L * 1024L * 1024L;
                    long expectedUpper = seedRegionAddr;
                    long probeStep = pageSize;
                    long backCur = seedRegionAddr - 1L;
                    long backGuard = 0L;
                    long maxBackSteps = 256L;
                    while (backGuard++ < maxBackSteps && backCur != 0L) {
                        if (Long.compareUnsigned(backCur, seedAddr) < 0
                                && Long.compareUnsigned(seedAddr - backCur, maxDistance) > 0) {
                            break;
                        }
                        regionAddrPtr.set(java.lang.foreign.ValueLayout.JAVA_LONG, 0L, backCur);
                        infoCntPtr.set(java.lang.foreign.ValueLayout.JAVA_INT, 0L, VM_REGION_BASIC_INFO_COUNT_64);
                        int rc = (int) region.invokeExact(
                                task,
                                regionAddrPtr,
                                regionSizePtr,
                                VM_REGION_BASIC_INFO_64,
                                infoPtr,
                                infoCntPtr,
                                objectNamePtr);
                        long regionAddr = regionAddrPtr.get(java.lang.foreign.ValueLayout.JAVA_LONG, 0L);
                        long regionSize = regionSizePtr.get(java.lang.foreign.ValueLayout.JAVA_LONG, 0L);
                        if (rc != KERN_SUCCESS || regionSize == 0L) {
                            break;
                        }
                        long regionEnd = regionAddr + regionSize;
                        if (regionEnd == 0L || Long.compareUnsigned(regionEnd, regionAddr) < 0) {
                            break;
                        }
                        if (Long.compareUnsigned(regionAddr, expectedUpper) >= 0) {
                            // Probe landed inside an unmapped gap below expectedUpper, step further back exponentially
                            if (Long.compareUnsigned(backCur, probeStep) <= 0) {
                                break;
                            }
                            backCur -= probeStep;
                            if (Long.compareUnsigned(backCur, seedAddr) < 0
                                    && Long.compareUnsigned(seedAddr - backCur, maxDistance) > 0) {
                                break;
                            }
                            probeStep = Math.min(probeStep * 2L, maxProbeStep);
                            continue;
                        }
                        if (Long.compareUnsigned(regionEnd, seedAddr) < 0
                                && Long.compareUnsigned(seedAddr - regionEnd, maxDistance) > 0) {
                            break;
                        }
                        int protection = infoPtr.get(java.lang.foreign.ValueLayout.JAVA_INT, 0L);
                        if ((protection & VM_PROT_READ) != 0) {
                            MemoryRange range = new MemoryRange(regionAddr, regionEnd);
                            readableRanges.add(range);
                            if ((protection & VM_PROT_EXECUTE) == 0) {
                                scanRanges.add(range);
                            }
                        }
                        if (regionAddr == 0L) {
                            break;
                        }
                        expectedUpper = regionAddr;
                        probeStep = pageSize;
                        backCur = regionAddr - 1L;
                    }
                }
                return !scanRanges.isEmpty();
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean collectScanRangesFromVirtualQuery(List<MemoryRange> scanRanges, List<MemoryRange> readableRanges) {
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) {
            return false;
        }
        try {
            java.lang.invoke.MethodHandle vq = virtualQuery();
            if (vq == null) {
                return false;
            }
            long knownJvmAddr = knownJvmSymbolAddress();
            if (knownJvmAddr == 0L) {
                return false;
            }
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment mbi = arena.allocate(48, 8);
                long queried = (long) vq.invokeExact(MemorySegment.ofAddress(knownJvmAddr), mbi, (long) mbi.byteSize());
                if (queried == 0L) {
                    return false;
                }
                long allocationBase = mbi.get(java.lang.foreign.ValueLayout.JAVA_LONG, 8);
                if (allocationBase == 0L) {
                    allocationBase = mbi.get(java.lang.foreign.ValueLayout.JAVA_LONG, 0);
                }
                long cur = allocationBase;
                long guard = 0;
                while (cur != 0L && guard++ < 200_000L) {
                    queried = (long) vq.invokeExact(MemorySegment.ofAddress(cur), mbi, (long) mbi.byteSize());
                    if (queried == 0L) {
                        break;
                    }
                    long regionBase = mbi.get(java.lang.foreign.ValueLayout.JAVA_LONG, 0);
                    long alloc = mbi.get(java.lang.foreign.ValueLayout.JAVA_LONG, 8);
                    long regionSize = mbi.get(java.lang.foreign.ValueLayout.JAVA_LONG, 24);
                    int state = mbi.get(java.lang.foreign.ValueLayout.JAVA_INT, 32);
                    int protect = mbi.get(java.lang.foreign.ValueLayout.JAVA_INT, 36);
                    if (state == MEM_FREE || alloc != allocationBase) {
                        break;
                    }
                    long next = regionBase + regionSize;
                    if (regionSize == 0L || (next != 0L && Long.compareUnsigned(next, regionBase) < 0)) {
                        break;
                    }
                    if (state == MEM_COMMIT && (protect & PAGE_GUARD) == 0 && (protect & PAGE_NOACCESS) == 0
                            && (protect & WINDOWS_READABLE_PROTECT_MASK) != 0 && regionSize != 0L) {
                        MemoryRange range = new MemoryRange(regionBase, next);
                        readableRanges.add(range);
                        boolean executable = (protect & (PAGE_EXECUTE_READ | PAGE_EXECUTE_READWRITE | PAGE_EXECUTE_WRITECOPY)) != 0;
                        if (!executable) {
                            scanRanges.add(range);
                        }
                    }
                    if (Long.compareUnsigned(next, cur) <= 0) {
                        break;
                    }
                    cur = next;
                }
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static long knownJvmSymbolAddress() {
        try {
            SymbolLookup lookup = resolveLibjvm();
            long addr = findSymbol(lookup, "gHotSpotVMStructs");
            if (addr == 0L) addr = findSymbol(lookup, "gHotSpotVMTypes");
            if (addr == 0L) addr = findSymbol(lookup, "gHotSpotVMFlags");
            return addr;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static volatile List<MemoryRange> cachedReadableRanges;
    private static volatile boolean cachedReadableRangesUnavailable;

    private static List<MemoryRange> loadReadableRanges() {
        List<MemoryRange> cached = cachedReadableRanges;
        if (cached != null) {
            return cached;
        }
        if (cachedReadableRangesUnavailable) {
            return null;
        }
        return refreshReadableRanges();
    }

    private static List<MemoryRange> refreshReadableRanges() {
        try {
            Path maps = Path.of("/proc/self/maps");
            if (!Files.isReadable(maps)) {
                cachedReadableRangesUnavailable = true;
                return null;
            }
            List<MemoryRange> ranges = new ArrayList<>();
            for (String line : Files.readAllLines(maps)) {
                String[] fields = line.trim().split("\\s+");
                if (fields.length < 2 || !fields[1].startsWith("r")) {
                    continue;
                }
                String[] bounds = fields[0].split("-");
                if (bounds.length != 2) {
                    continue;
                }
                long lo = Long.parseUnsignedLong(bounds[0], 16);
                long hi = Long.parseUnsignedLong(bounds[1], 16);
                ranges.add(new MemoryRange(lo, hi));
            }
            List<MemoryRange> merged = sortAndMergeRanges(ranges);
            cachedReadableRanges = merged;
            return merged;
        } catch (OutOfMemoryError e) {
            return null;
        } catch (Error e) {
            throw e;
        } catch (Throwable ignored) {
            cachedReadableRangesUnavailable = true;
            return null;
        }
    }

    private static boolean isReadablePtr(long addr) {
        if (addr == 0L) {
            return false;
        }
        List<MemoryRange> ranges = loadReadableRanges();
        if (ranges == null) {
            return isReadableByVirtualQuery(addr, 8L);
        }
        if (inReadableRange(ranges, addr, 8L)) {
            return true;
        }
        List<MemoryRange> fresh = refreshReadableRanges();
        return fresh != null && inReadableRange(fresh, addr, 8L);
    }

    private static long readAddressIfReadable(long addr) {
        if (!isReadableAddress(addr, 8L)) {
            return 0L;
        }
        return Unsafe.getAddress(addr);
    }

    private static boolean isReadableAddress(long addr, long size) {
        if (addr == 0L || size <= 0L) {
            return false;
        }
        if (Long.compareUnsigned(addr + (size - 1L), addr) < 0) {
            return false;
        }
        List<MemoryRange> ranges = loadReadableRanges();
        if (ranges == null) {
            return isReadableByVirtualQuery(addr, size);
        }
        if (inReadableRange(ranges, addr, size)) {
            return true;
        }
        List<MemoryRange> fresh = refreshReadableRanges();
        return fresh != null && inReadableRange(fresh, addr, size);
    }

    private static boolean inReadableRange(List<MemoryRange> ranges, long addr, long size) {
        if (addr == 0L || size <= 0L) {
            return false;
        }
        if (Long.compareUnsigned(addr + (size - 1L), addr) < 0) {
            return false;
        }
        long cur = addr;
        long remaining = size;
        while (remaining > 0L) {
            boolean matched = false;
            for (MemoryRange r : ranges) {
                boolean contains = Long.compareUnsigned(cur, r.lo) >= 0
                        && (r.hi == 0L ? r.lo != 0L : Long.compareUnsigned(cur, r.hi) < 0);
                if (contains) {
                    long covered = r.hi - cur;
                    if (Long.compareUnsigned(covered, remaining) >= 0) {
                        return true;
                    }
                    long next = cur + covered;
                    if (Long.compareUnsigned(next, cur) <= 0) {
                        return false;
                    }
                    cur = next;
                    remaining -= covered;
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                return false;
            }
        }
        return true;
    }

    // Windows fallback when /proc/self/maps is unavailable. Uses kernel32!VirtualQuery.
    private static final int MEM_COMMIT = 0x1000;
    private static final int MEM_FREE = 0x10000;
    private static final int PAGE_NOACCESS = 0x01;
    private static final int PAGE_READONLY = 0x02;
    private static final int PAGE_READWRITE = 0x04;
    private static final int PAGE_WRITECOPY = 0x08;
    private static final int PAGE_EXECUTE_READ = 0x20;
    private static final int PAGE_EXECUTE_READWRITE = 0x40;
    private static final int PAGE_EXECUTE_WRITECOPY = 0x80;
    private static final int PAGE_GUARD = 0x100;
    private static final long WINDOWS_READABLE_PROTECT_MASK =
            PAGE_READONLY | PAGE_READWRITE | PAGE_WRITECOPY
                    | PAGE_EXECUTE_READ | PAGE_EXECUTE_READWRITE | PAGE_EXECUTE_WRITECOPY;
    private static volatile Object virtualQueryHandle;
    private static volatile boolean virtualQueryUnavailable;
    private static final long MAX_MINCORE_PAGES = 4096L;
    private static volatile Object mincoreHandle;
    private static volatile boolean mincoreUnavailable;
    private static final int VM_REGION_BASIC_INFO_64 = 9;
    private static final int VM_REGION_BASIC_INFO_COUNT_64 = 9;
    private static final int VM_PROT_READ = 0x1;
    private static final int VM_PROT_EXECUTE = 0x4;
    private static final int KERN_SUCCESS = 0;
    private static final long MAX_MACH_VM_REGION_STEPS = 64L;
    private static volatile Object machVmRegionHandle;
    private static volatile int machTaskSelfPort;
    private static volatile boolean machTaskSelfResolved;
    private static volatile boolean machVmRegionUnavailable;

    private static boolean isReadableByVirtualQuery(long addr, long size) {
        if (addr == 0L || addr == -1L || size <= 0L) {
            return false;
        }
        if (Long.compareUnsigned(addr + (size - 1L), addr) < 0) {
            return false;
        }
        String os = System.getProperty("os.name", "").toLowerCase();
        boolean mac = os.contains("mac") || os.contains("darwin");
        boolean bsd = os.contains("bsd") && !mac;
        if (!os.contains("win")) {
            if (mac) {
                return isReadableByMachVmRegion(addr, size);
            }
            if (bsd) {
                return isReadableByMincore(addr, size);
            }
            // Non-Windows without /proc/self/maps: conservative coarse fallback.
            return addr != -1L && Long.compareUnsigned(addr, 0x1000L) >= 0;
        }
        if (virtualQueryUnavailable) {
            return false;
        }
        try {
            java.lang.invoke.MethodHandle vq = virtualQuery();
            if (vq == null) {
                return false;
            }
            try (Arena arena = Arena.ofConfined()) {
                // MEMORY_BASIC_INFORMATION is 48 bytes on x64/arm64 Windows.
                MemorySegment mbi = arena.allocate(48, 8);
                long cur = addr;
                long remaining = size;
                while (remaining > 0L) {
                    long queried = (long) vq.invokeExact(MemorySegment.ofAddress(cur), mbi, (long) mbi.byteSize());
                    if (queried == 0L) {
                        return false;
                    }
                    int state = mbi.get(java.lang.foreign.ValueLayout.JAVA_INT, 32);
                    int protect = mbi.get(java.lang.foreign.ValueLayout.JAVA_INT, 36);
                    if (state != MEM_COMMIT) {
                        return false;
                    }
                    if ((protect & PAGE_GUARD) != 0 || (protect & PAGE_NOACCESS) != 0) {
                        return false;
                    }
                    if ((protect & WINDOWS_READABLE_PROTECT_MASK) == 0) {
                        return false;
                    }
                    long regionBase = mbi.get(java.lang.foreign.ValueLayout.JAVA_LONG, 0);
                    long regionSize = mbi.get(java.lang.foreign.ValueLayout.JAVA_LONG, 24);
                    if (Long.compareUnsigned(cur, regionBase) < 0) {
                        return false;
                    }
                    long offset = cur - regionBase;
                    if (Long.compareUnsigned(offset, regionSize) >= 0) {
                        return false;
                    }
                    long covered = regionSize - offset;
                    if (Long.compareUnsigned(covered, remaining) >= 0) {
                        return true;
                    }
                    long next = cur + covered;
                    if (Long.compareUnsigned(next, cur) <= 0) {
                        return false;
                    }
                    cur = next;
                    remaining -= covered;
                }
                return true;
            }
        } catch (OutOfMemoryError e) {
            return false;
        } catch (Error e) {
            throw e;
        } catch (Throwable ignored) {
            virtualQueryUnavailable = true;
            return false;
        }
    }

    private static boolean isReadableByMachVmRegion(long addr, long size) {
        if (addr == 0L || addr == -1L || size <= 0L) {
            return false;
        }
        if (Long.compareUnsigned(addr + (size - 1L), addr) < 0) {
            return false;
        }
        if (machVmRegionUnavailable) {
            return false;
        }
        try {
            java.lang.invoke.MethodHandle region = machVmRegion();
            if (region == null) {
                return false;
            }
            int task = machTaskSelfPort();
            if (!machTaskSelfResolved) {
                return false;
            }
            long lastByte = addr + (size - 1L);
            long cur = addr;
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment regionAddrPtr = arena.allocate(java.lang.foreign.ValueLayout.JAVA_LONG);
                MemorySegment regionSizePtr = arena.allocate(java.lang.foreign.ValueLayout.JAVA_LONG);
                MemorySegment infoPtr = arena.allocate(36L, 8L);
                MemorySegment infoCntPtr = arena.allocate(java.lang.foreign.ValueLayout.JAVA_INT);
                MemorySegment objectNamePtr = arena.allocate(java.lang.foreign.ValueLayout.JAVA_INT);
                for (long step = 0L; step < MAX_MACH_VM_REGION_STEPS; step++) {
                    regionAddrPtr.set(java.lang.foreign.ValueLayout.JAVA_LONG, 0L, cur);
                    infoCntPtr.set(java.lang.foreign.ValueLayout.JAVA_INT, 0L, VM_REGION_BASIC_INFO_COUNT_64);
                    int rc = (int) region.invokeExact(
                            task,
                            regionAddrPtr,
                            regionSizePtr,
                            VM_REGION_BASIC_INFO_64,
                            infoPtr,
                            infoCntPtr,
                            objectNamePtr);
                    long regionAddr = regionAddrPtr.get(java.lang.foreign.ValueLayout.JAVA_LONG, 0L);
                    long regionSize = regionSizePtr.get(java.lang.foreign.ValueLayout.JAVA_LONG, 0L);
                    if (rc != KERN_SUCCESS || regionSize == 0L || Long.compareUnsigned(regionAddr, cur) > 0) {
                        return false;
                    }
                    int protection = infoPtr.get(java.lang.foreign.ValueLayout.JAVA_INT, 0L);
                    if ((protection & VM_PROT_READ) == 0) {
                        return false;
                    }
                    long regionEnd = regionAddr + regionSize;
                    if (regionEnd == 0L) {
                        return true;
                    }
                    if (Long.compareUnsigned(regionEnd, regionAddr) < 0) {
                        return false;
                    }
                    if (Long.compareUnsigned(regionEnd, cur) <= 0) {
                        return false;
                    }
                    if (Long.compareUnsigned(regionEnd - 1L, lastByte) >= 0) {
                        return true;
                    }
                    cur = regionEnd;
                }
                return false;
            }
        } catch (OutOfMemoryError e) {
            return false;
        } catch (Error e) {
            throw e;
        } catch (Throwable ignored) {
            machVmRegionUnavailable = true;
            return false;
        }
    }

    private static java.lang.invoke.MethodHandle machVmRegion() {
        Object cached = machVmRegionHandle;
        if (cached instanceof java.lang.invoke.MethodHandle mh) {
            return mh;
        }
        if (machVmRegionUnavailable) {
            return null;
        }
        synchronized (HotSpotVmStructs.class) {
            cached = machVmRegionHandle;
            if (cached instanceof java.lang.invoke.MethodHandle mh) {
                return mh;
            }
            if (machVmRegionUnavailable) {
                return null;
            }
            try {
                SymbolLookup libc = java.lang.foreign.Linker.nativeLinker().defaultLookup();
                MemorySegment sym = libc.find("mach_vm_region").orElseThrow();
                java.lang.invoke.MethodHandle mh = java.lang.foreign.Linker.nativeLinker().downcallHandle(
                        sym,
                        java.lang.foreign.FunctionDescriptor.of(
                                java.lang.foreign.ValueLayout.JAVA_INT,
                                java.lang.foreign.ValueLayout.JAVA_INT,
                                java.lang.foreign.ValueLayout.ADDRESS,
                                java.lang.foreign.ValueLayout.ADDRESS,
                                java.lang.foreign.ValueLayout.JAVA_INT,
                                java.lang.foreign.ValueLayout.ADDRESS,
                                java.lang.foreign.ValueLayout.ADDRESS,
                                java.lang.foreign.ValueLayout.ADDRESS));
                machVmRegionHandle = mh;
                return mh;
            } catch (OutOfMemoryError e) {
                return null;
            } catch (Error e) {
                throw e;
            } catch (Throwable ignored) {
                machVmRegionUnavailable = true;
                return null;
            }
        }
    }

    private static int machTaskSelfPort() {
        if (machTaskSelfResolved) {
            return machTaskSelfPort;
        }
        if (machVmRegionUnavailable) {
            return 0;
        }
        synchronized (HotSpotVmStructs.class) {
            if (machTaskSelfResolved) {
                return machTaskSelfPort;
            }
            if (machVmRegionUnavailable) {
                return 0;
            }
            try {
                SymbolLookup libc = java.lang.foreign.Linker.nativeLinker().defaultLookup();
                java.util.Optional<MemorySegment> fn = libc.find("mach_task_self");
                if (fn.isPresent()) {
                    java.lang.invoke.MethodHandle mh = java.lang.foreign.Linker.nativeLinker().downcallHandle(
                            fn.get(),
                            java.lang.foreign.FunctionDescriptor.of(java.lang.foreign.ValueLayout.JAVA_INT));
                    machTaskSelfPort = (int) mh.invokeExact();
                    machTaskSelfResolved = true;
                    return machTaskSelfPort;
                }
                MemorySegment sym = libc.find("mach_task_self_").orElseThrow();
                machTaskSelfPort = sym.reinterpret(4L).get(java.lang.foreign.ValueLayout.JAVA_INT, 0L);
                machTaskSelfResolved = true;
                return machTaskSelfPort;
            } catch (OutOfMemoryError e) {
                return 0;
            } catch (Error e) {
                throw e;
            } catch (Throwable ignored) {
                machVmRegionUnavailable = true;
                return 0;
            }
        }
    }

    private static boolean isReadableByMincore(long addr, long size) {
        if (addr == 0L || addr == -1L || size <= 0L) {
            return false;
        }
        if (Long.compareUnsigned(addr + (size - 1L), addr) < 0) {
            return false;
        }
        if (mincoreUnavailable) {
            return false;
        }
        try {
            java.lang.invoke.MethodHandle mc = mincore();
            if (mc == null) {
                return false;
            }
            long pageSize = Unsafe.pageSize();
            if (pageSize <= 0L || (pageSize & (pageSize - 1L)) != 0L) {
                return false;
            }
            long start = addr & -pageSize;
            long end = addr + size;
            long alignedEnd = ((end - 1L) | (pageSize - 1L)) + 1L;
            if (Long.compareUnsigned(alignedEnd, start) < 0) {
                return false;
            }
            long span = alignedEnd - start;
            long pages = span / pageSize;
            if (pages <= 0L) {
                return false;
            }
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment vec = arena.allocate(Math.min(pages, MAX_MINCORE_PAGES));
                long cur = start;
                long remaining = pages;
                while (remaining > 0L) {
                    long chunkPages = Math.min(remaining, MAX_MINCORE_PAGES);
                    long chunkSpan = chunkPages * pageSize;
                    int rc = (int) mc.invokeExact(MemorySegment.ofAddress(cur), chunkSpan, vec);
                    if (rc != 0) {
                        return false;
                    }
                    remaining -= chunkPages;
                    cur += chunkSpan;
                }
                return true;
            }
        } catch (OutOfMemoryError e) {
            return false;
        } catch (Error e) {
            throw e;
        } catch (Throwable ignored) {
            mincoreUnavailable = true;
            return false;
        }
    }

    private static java.lang.invoke.MethodHandle mincore() {
        Object cached = mincoreHandle;
        if (cached instanceof java.lang.invoke.MethodHandle mh) {
            return mh;
        }
        if (mincoreUnavailable) {
            return null;
        }
        synchronized (HotSpotVmStructs.class) {
            cached = mincoreHandle;
            if (cached instanceof java.lang.invoke.MethodHandle mh) {
                return mh;
            }
            if (mincoreUnavailable) {
                return null;
            }
            try {
                SymbolLookup libc = java.lang.foreign.Linker.nativeLinker().defaultLookup();
                MemorySegment sym = libc.find("mincore").orElseThrow();
                java.lang.invoke.MethodHandle mh = java.lang.foreign.Linker.nativeLinker().downcallHandle(
                        sym,
                        java.lang.foreign.FunctionDescriptor.of(
                                java.lang.foreign.ValueLayout.JAVA_INT,
                                java.lang.foreign.ValueLayout.ADDRESS,
                                java.lang.foreign.ValueLayout.JAVA_LONG,
                                java.lang.foreign.ValueLayout.ADDRESS));
                mincoreHandle = mh;
                return mh;
            } catch (OutOfMemoryError e) {
                throw e;
            } catch (Exception | LinkageError ignored) {
                mincoreUnavailable = true;
                return null;
            }
        }
    }

    private static java.lang.invoke.MethodHandle virtualQuery() {
        Object cached = virtualQueryHandle;
        if (cached instanceof java.lang.invoke.MethodHandle mh) {
            return mh;
        }
        if (virtualQueryUnavailable) {
            return null;
        }
        synchronized (HotSpotVmStructs.class) {
            cached = virtualQueryHandle;
            if (cached instanceof java.lang.invoke.MethodHandle mh) {
                return mh;
            }
            if (virtualQueryUnavailable) {
                return null;
            }
            try {
                SymbolLookup kernel32 = SymbolLookup.libraryLookup("kernel32.dll", Arena.global());
                MemorySegment sym = kernel32.find("VirtualQuery").orElseThrow();
                java.lang.invoke.MethodHandle mh = java.lang.foreign.Linker.nativeLinker().downcallHandle(
                        sym,
                        java.lang.foreign.FunctionDescriptor.of(
                                java.lang.foreign.ValueLayout.JAVA_LONG,
                                java.lang.foreign.ValueLayout.ADDRESS,
                                java.lang.foreign.ValueLayout.ADDRESS,
                                java.lang.foreign.ValueLayout.JAVA_LONG));
                virtualQueryHandle = mh;
                return mh;
            } catch (OutOfMemoryError e) {
                return null;
            } catch (Error e) {
                throw e;
            } catch (Throwable ignored) {
                virtualQueryUnavailable = true;
                return null;
            }
        }
    }

    private static boolean matchesCString(long addr, String name, int len) {
        try {
            for (int i = 0; i < len; i++) {
                if ((Unsafe.getByte(addr + i) & 0xFF) != name.charAt(i)) {
                    return false;
                }
            }
            return Unsafe.getByte(addr + len) == 0;
        } catch (Throwable t) {
            return false;
        }
    }

    public static OptionalLong vmIntConstant(String name) {
        ensureAvailable();
        Long v = INT_CONSTANTS.get(name);
        return v == null ? OptionalLong.empty() : OptionalLong.of(v);
    }

    public static Map<String, Long> vmIntConstants() {
        ensureAvailable();
        return INT_CONSTANTS;
    }

    private static void ensureAvailable() {
        if (!AVAILABLE) {
            IllegalStateException e = new IllegalStateException("HotSpot VM structs not available");
            if (INIT_ERROR != null) {
                e.initCause(INIT_ERROR);
            }
            throw e;
        }
    }

    private static String key(String typeName, String fieldName) {
        return typeName + "::" + fieldName;
    }

    private static SymbolLookup resolveLibjvm() {
        SymbolLookup loader = SymbolLookup.loaderLookup();
        if (loader.find("gHotSpotVMStructs").isPresent()) {
            return loader;
        }

        Path javaHome = Path.of(System.getProperty("java.home"));
        String libName = System.mapLibraryName("jvm");

        Path libServer = javaHome.resolve("lib").resolve("server").resolve(libName);
        if (libServer.toFile().exists()) {
            return SymbolLookup.libraryLookup(libServer, Arena.global());
        }

        Path binServer = javaHome.resolve("bin").resolve("server").resolve(libName);
        if (binServer.toFile().exists()) {
            return SymbolLookup.libraryLookup(binServer, Arena.global());
        }

        return loader;
    }

    private static long findSymbol(SymbolLookup lookup, String name) {
        return lookup.find(name).map(MemorySegment::address).orElse(0L);
    }

    private static int readIntSymbol(SymbolLookup lookup, String name, int defaultValue) {
        long sym = findSymbol(lookup, name);
        if (sym == 0L) {
            return defaultValue;
        }
        if (!isReadableAddress(sym, 4L)) {
            return defaultValue;
        }
        // VM metadata stride/offset symbols are 4-byte ints, read 4 bytes to avoid overread across page boundaries.
        return Unsafe.getInt(sym);
    }

    private static String readCString(long addr) {
        if (addr == 0L) {
            return null;
        }
        byte[] bytes = new byte[4096];
        int i = 0;
        while (i < bytes.length) {
            long chunkStart = addr + i;
            if (Long.compareUnsigned(chunkStart, addr) < 0) {
                return null;
            }
            int chunkSize = Math.min(64, bytes.length - i);
            int readableLen;
            if (isReadableAddress(chunkStart, 64L)) {
                readableLen = chunkSize;
            } else {
                readableLen = 0;
                for (int j = 0; j < chunkSize; j++) {
                    long p = chunkStart + j;
                    if (Long.compareUnsigned(p, chunkStart) < 0 || !isReadableAddress(p, 1L)) {
                        break;
                    }
                    readableLen++;
                }
                if (readableLen == 0) {
                    return null;
                }
            }
            for (int j = 0; j < readableLen; j++) {
                byte b = Unsafe.getByte(chunkStart + j);
                if (b == 0) {
                    return new String(bytes, 0, i + j, StandardCharsets.UTF_8);
                }
                bytes[i + j] = b;
            }
            if (readableLen < chunkSize) {
                return null;
            }
            i += readableLen;
        }
        throw new IllegalStateException("C string too long at 0x" + Long.toHexString(addr));
    }

    private static int sanitizeStride(int value, int defaultValue) {
        // Strides must be large enough to hold a pointer so reject nonsense.
        if (value < 8 || value > 1024) {
            return defaultValue;
        }
        return value;
    }

    private static Map<String, StructField> parseStructs(long base, SymbolLookup lookup) {
        Map<String, StructField> map = new LinkedHashMap<>();
        // VMStructEntry defaults (64-bit HotSpot): stride 48
        final int stride = sanitizeStride(readIntSymbol(lookup, "gHotSpotVMStructEntryArrayStride", 48), 48);
        final int typeNameOff = readIntSymbol(lookup, "gHotSpotVMStructEntryTypeNameOffset", 0);
        final int fieldNameOff = readIntSymbol(lookup, "gHotSpotVMStructEntryFieldNameOffset", 8);
        final int typeStringOff = readIntSymbol(lookup, "gHotSpotVMStructEntryTypeStringOffset", 16);
        final int isStaticOff = readIntSymbol(lookup, "gHotSpotVMStructEntryIsStaticOffset", 24);
        final int offsetOff = readIntSymbol(lookup, "gHotSpotVMStructEntryOffsetOffset", 32);
        final int addressOff = readIntSymbol(lookup, "gHotSpotVMStructEntryAddressOffset", 40);
        if (typeNameOff < 0 || fieldNameOff < 0 || typeStringOff < 0
                || isStaticOff < 0 || offsetOff < 0 || addressOff < 0
                || typeNameOff > stride - 8 || fieldNameOff > stride - 8
                || typeStringOff > stride - 8 || isStaticOff > stride - 4
                || offsetOff > stride - 8 || addressOff > stride - 8) {
            return map;
        }
        final int maxEntrySpan = Math.max(addressOff + 8, Math.max(offsetOff + 8, Math.max(isStaticOff + 4, Math.max(typeStringOff + 8, Math.max(fieldNameOff + 8, typeNameOff + 8)))));

        final int maxEntries = 200_000;
        for (int i = 0; i < maxEntries; i++) {
            long addr = base + (long) i * stride;
            if (Long.compareUnsigned(addr, base) < 0) {
                break;
            }
            if (!isReadableAddress(addr, maxEntrySpan)) {
                break;
            }
            long typeNameAddr = Unsafe.getAddress(addr + typeNameOff);
            long fieldNameAddr = Unsafe.getAddress(addr + fieldNameOff);
            long typeStringAddr = Unsafe.getAddress(addr + typeStringOff);
            int isStatic = Unsafe.getInt(addr + isStaticOff);
            long offset = Unsafe.getLong(addr + offsetOff);
            long address = Unsafe.getAddress(addr + addressOff);

            String typeName = readCString(typeNameAddr);
            String fieldName = readCString(fieldNameAddr);
            if (typeName == null && fieldName == null) {
                break;
            }
            if (typeName == null || fieldName == null) {
                continue;
            }
            String typeString = readCString(typeStringAddr);
            map.put(key(typeName, fieldName),
                    new StructField(typeName, fieldName, typeString, isStatic != 0, offset, address));
        }
        return map;
    }

    private static Map<String, VmType> parseTypes(long base, SymbolLookup lookup) {
        Map<String, VmType> map = new LinkedHashMap<>();
        // VMTypeEntry defaults (64-bit HotSpot): stride 40
        final int stride = sanitizeStride(readIntSymbol(lookup, "gHotSpotVMTypeEntryArrayStride", 40), 40);
        final int typeNameOff = readIntSymbol(lookup, "gHotSpotVMTypeEntryTypeNameOffset", 0);
        final int superclassNameOff = readIntSymbol(lookup, "gHotSpotVMTypeEntrySuperclassNameOffset", 8);
        final int isOopTypeOff = readIntSymbol(lookup, "gHotSpotVMTypeEntryIsOopTypeOffset", 16);
        final int isIntegerTypeOff = readIntSymbol(lookup, "gHotSpotVMTypeEntryIsIntegerTypeOffset", 20);
        final int isUnsignedOff = readIntSymbol(lookup, "gHotSpotVMTypeEntryIsUnsignedOffset", 24);
        final int sizeOff = readIntSymbol(lookup, "gHotSpotVMTypeEntrySizeOffset", 32);
        if (typeNameOff < 0 || superclassNameOff < 0 || isOopTypeOff < 0
                || isIntegerTypeOff < 0 || isUnsignedOff < 0 || sizeOff < 0
                || typeNameOff > stride - 8 || superclassNameOff > stride - 8
                || isOopTypeOff > stride - 4 || isIntegerTypeOff > stride - 4
                || isUnsignedOff > stride - 4 || sizeOff > stride - 8) {
            return map;
        }
        final int maxEntrySpan = Math.max(sizeOff + 8, Math.max(isUnsignedOff + 4, Math.max(isIntegerTypeOff + 4, Math.max(isOopTypeOff + 4, Math.max(superclassNameOff + 8, typeNameOff + 8)))));

        final int maxEntries = 100_000;
        for (int i = 0; i < maxEntries; i++) {
            long addr = base + (long) i * stride;
            if (Long.compareUnsigned(addr, base) < 0) {
                break;
            }
            if (!isReadableAddress(addr, maxEntrySpan)) {
                break;
            }
            long typeNameAddr = Unsafe.getAddress(addr + typeNameOff);
            long superclassNameAddr = Unsafe.getAddress(addr + superclassNameOff);
            int isOop = Unsafe.getInt(addr + isOopTypeOff);
            int isInteger = Unsafe.getInt(addr + isIntegerTypeOff);
            int isUnsigned = Unsafe.getInt(addr + isUnsignedOff);
            long size = Unsafe.getLong(addr + sizeOff);

            String typeName = readCString(typeNameAddr);
            if (typeName == null) {
                break;
            }
            String superclassName = readCString(superclassNameAddr);
            map.put(typeName, new VmType(typeName, superclassName, isOop != 0, isInteger != 0, isUnsigned != 0, size));
        }
        return map;
    }

    private static Map<String, VmFlag> parseFlags(long base, SymbolLookup lookup) {
        if (base == 0L) {
            return Map.of();
        }
        Map<String, VmFlag> map = new LinkedHashMap<>();
        final int stride = sanitizeStride(readIntSymbol(lookup, "gHotSpotVMFlagEntryArrayStride", 32), 32);
        final int defaultAddrOff = readIntSymbol(lookup, "gHotSpotVMFlagEntryAddressOffset", 16);
        final int defaultNameOff = readIntSymbol(lookup, "gHotSpotVMFlagEntryNameOffset", -1);
        final int defaultTypeOff = readIntSymbol(lookup, "gHotSpotVMFlagEntryTypeOffset", -1);
        int nameOff;
        int typeOff;
        int addrOff = defaultAddrOff;
        if (defaultNameOff >= 0 && defaultTypeOff >= 0) {
            nameOff = defaultNameOff;
            typeOff = defaultTypeOff;
        } else {
            // Layout varies across JDKs when offsets are not exported, detect (type, name) vs (name, type)
            if (!isReadableAddress(base, 16L)) {
                return Map.of();
            }
            long p0 = Unsafe.getAddress(base);
            long p1 = Unsafe.getAddress(base + 8L);
            boolean r0 = isReadableAddress(p0, 1L);
            boolean r1 = isReadableAddress(p1, 1L);
            String s0 = r0 ? readCString(p0) : null;
            String s1 = r1 ? readCString(p1) : null;
            if (s0 == null && s1 == null) {
                return Map.of();
            }
            if (looksLikeFlagType(s0) && !looksLikeFlagType(s1)) {
                typeOff = 0;
                nameOff = 8;
            } else {
                nameOff = 0;
                typeOff = 8;
            }
        }
        if (nameOff < 0 || typeOff < 0 || addrOff < 0
                || nameOff > stride - 8 || typeOff > stride - 8 || addrOff > stride - 8) {
            return Map.of();
        }

        final int maxFlagSpan = Math.max(nameOff + 8, Math.max(typeOff + 8, addrOff + 8));
        final int maxEntries = 100_000;
        for (int i = 0; i < maxEntries; i++) {
            long addr = base + (long) i * stride;
            if (Long.compareUnsigned(addr, base) < 0) {
                break;
            }
            if (!isReadableAddress(addr, maxFlagSpan)) {
                break;
            }
            long nameAddr = Unsafe.getAddress(addr + nameOff);
            long typeAddr = Unsafe.getAddress(addr + typeOff);
            long flagAddr = Unsafe.getAddress(addr + addrOff);
            String name = readCString(nameAddr);
            String type = readCString(typeAddr);
            if (name == null && type == null) {
                break;
            }
            if (name == null) {
                continue;
            }
            map.put(name, new VmFlag(name, type, flagAddr));
        }
        return map;
    }

    private static boolean looksLikeFlagType(String s) {
        if (s == null) return false;
        return switch (s) {
            case "bool", "int", "uint", "intx", "uintx", "uint64_t", "size_t",
                 "ccstr", "ccstrlist", "double", "string" -> true;
            default -> false;
        };
    }

    private static Map<String, Long> parseConstants(SymbolLookup lookup) {
        Map<String, Long> map = new LinkedHashMap<>();

        long intSym = findSymbol(lookup, "gHotSpotVMIntConstants");
        if (intSym != 0L) {
            long intBase = readAddressIfReadable(intSym);
            if (intBase != 0L) {
                // VMIntConstantEntry: const char* name, int32_t value;
                final int stride = sanitizeStride(readIntSymbol(lookup, "gHotSpotVMIntConstantEntryArrayStride", 16), 16);
                final int nameOff = readIntSymbol(lookup, "gHotSpotVMIntConstantEntryNameOffset", 0);
                final int valueOff = readIntSymbol(lookup, "gHotSpotVMIntConstantEntryValueOffset", 8);
                if (nameOff >= 0 && valueOff >= 0 && nameOff <= stride - 8 && valueOff <= stride - 4) {
                    final int maxEntrySpan = Math.max(nameOff + 8, valueOff + 4);
                    final int maxEntries = 200_000;
                    for (int i = 0; i < maxEntries; i++) {
                        long addr = intBase + (long) i * stride;
                        if (Long.compareUnsigned(addr, intBase) < 0) {
                            break;
                        }
                        if (!isReadableAddress(addr, maxEntrySpan)) {
                            break;
                        }
                        String name = readCString(Unsafe.getAddress(addr + nameOff));
                        if (name == null) {
                            break;
                        }
                        int value = Unsafe.getInt(addr + valueOff);
                        map.put(name, (long) value);
                    }
                }
            }
        }

        long longSym = findSymbol(lookup, "gHotSpotVMLongConstants");
        if (longSym != 0L) {
            long longBase = readAddressIfReadable(longSym);
            if (longBase != 0L) {
                // VMLongConstantEntry: const char* name , uint64_t value;
                final int stride = sanitizeStride(readIntSymbol(lookup, "gHotSpotVMLongConstantEntryArrayStride", 16), 16);
                final int nameOff = readIntSymbol(lookup, "gHotSpotVMLongConstantEntryNameOffset", 0);
                final int valueOff = readIntSymbol(lookup, "gHotSpotVMLongConstantEntryValueOffset", 8);
                if (nameOff >= 0 && valueOff >= 0 && nameOff <= stride - 8 && valueOff <= stride - 8) {
                    final int maxEntrySpan = Math.max(nameOff + 8, valueOff + 8);
                    final int maxEntries = 200_000;
                    for (int i = 0; i < maxEntries; i++) {
                        long addr = longBase + (long) i * stride;
                        if (Long.compareUnsigned(addr, longBase) < 0) {
                            break;
                        }
                        if (!isReadableAddress(addr, maxEntrySpan)) {
                            break;
                        }
                        String name = readCString(Unsafe.getAddress(addr + nameOff));
                        if (name == null) {
                            break;
                        }
                        long value = Unsafe.getLong(addr + valueOff);
                        map.put(name, value);
                    }
                }
            }
        }
        return map;
    }
}
