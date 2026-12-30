package intrinsic.vm;

import intrinsic.Intrinsic;
import intrinsic.annotation.IntrinsicCandidate;
import intrinsic.internal.misc.Unsafe;
import jdk.internal.vm.annotation.DontInline;
import jdk.internal.vm.annotation.ForceInline;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

// Uses HotSpot VMStructs offsets to read and patch live VM metadata through Unsafe.
// Resolves Class mirrors to InstanceKlass* (supporting compressed oops and compact headers),
// walks InstanceKlass methods and ConstantPool symbols to find a Method's native Method*,
// overwrites Method entry points, intrinsic IDs, and inline flags, and patches @Stable bits in FieldInfo.

public final class HotSpotMetaspace {
    private static final boolean AVAILABLE;
    private static final Throwable INIT_ERROR;
    private static final int KLASS_OFFSET_IN_CLASS;
    private static final long NARROW_KLASS_BASE;
    private static final int NARROW_KLASS_SHIFT;
    private static final long NARROW_KLASS_RANGE;
    private static final boolean COMPACT_OBJECT_HEADERS;
    private static final long KLASS_NAME_OFFSET;
    private static final long SYMBOL_LENGTH_OFFSET;
    private static final long SYMBOL_BODY_OFFSET;
    private static final long INSTANCEKLASS_METHODS_OFFSET;
    private static final long ARRAY_LENGTH_OFFSET;
    private static final long ARRAY_DATA_OFFSET;
    private static final long METHOD_CONSTMETHOD_OFFSET;
    private static final long METHOD_INTRINSIC_ID_OFFSET;
    private static final long METHOD_FROM_COMPILED_ENTRY_OFFSET;
    private static final long METHOD_FROM_INTERPRETED_ENTRY_OFFSET;
    private static final long METHOD_I2I_ENTRY_OFFSET;
    private static final long METHOD_FROM_COMPILED_VALUE_ENTRY_OFFSET;
    private static final long METHOD_FROM_COMPILED_VALUE_RO_ENTRY_OFFSET;
    private static final long METHOD_ADAPTER_OFFSET;
    private static final long CONSTMETHOD_CONSTANTS_OFFSET;
    private static final long CONSTMETHOD_NAME_INDEX_OFFSET;
    private static final long CONSTMETHOD_SIGNATURE_INDEX_OFFSET;
    private static final long CONSTANTPOOL_SIZE;
    private static final long CONSTANTPOOL_LENGTH_OFFSET;
    private static final long CONSTANTPOOL_TAGS_OFFSET;
    private static final long METHOD_FLAGS_STATUS_OFFSET; // -1 if unknown
    private static final int METHOD_FLAGS_FORCE_INLINE_MASK;
    private static final int METHOD_FLAGS_DONT_INLINE_MASK;
    private static final int METHOD_FLAGS_STATUS_SIZE; // 1,2,4 bytes , 0 if unknown

    private static final long INSTANCEKLASS_FIELDINFO_STREAM_OFFSET;
    private static final long INSTANCEKLASS_JAVA_FIELDS_COUNT_OFFSET;
    private static final int FIELDINFO_STABLE_BIT;
    private static final int FIELDINFO_FORMAT; // 0=unknown, 1=packed JDK 24+ stream (Unsigned5)
    private static volatile boolean contendedUnlocked;


    static {
        boolean available = false;
        Throwable error = null;

        int klassOffsetInClass = -1;
        long narrowKlassBase = 0;
        int narrowKlassShift = 0;
        long narrowKlassRange = -1;
        boolean compactObjectHeaders = false;

        long klassNameOffset = -1;
        long symbolLengthOffset = -1;
        long symbolBodyOffset = -1;

        long instanceKlassMethodsOffset = -1;
        long arrayLengthOffset = 0;
        long arrayDataOffset = 8;

        long methodConstMethodOffset = -1;
        long methodIntrinsicIdOffset = -1;
        long methodFromCompiledEntryOffset = -1;
        long methodFromInterpretedEntryOffset = -1;
        long methodI2IEntryOffset = -1;
        long methodFromCompiledValueEntryOffset = -1;
        long methodFromCompiledValueRoEntryOffset = -1;
        long methodAdapterOffset = -1;

        long constMethodConstantsOffset = -1;
        long constMethodNameIndexOffset = -1;
        long constMethodSignatureIndexOffset = -1;

        long constantPoolSize = -1;
        long constantPoolLengthOffset = -1;
        long constantPoolTagsOffset = -1;

        long methodFlagsStatusOffset = -1;
        int methodFlagsForceInlineMask = 0;
        int methodFlagsDontInlineMask = 0;
        int methodFlagsStatusSize = 0;

        long instanceKlassFieldinfoStreamOffset = -1;
        long instanceKlassJavaFieldsCountOffset = -1;
        int fieldInfoStableBit = -1;
        int fieldInfoFormat = 0;


        try {
            Intrinsic.initialize();
            if (!HotSpotVmStructs.isAvailable()) {
                throw new IllegalStateException("HotSpotVmStructs not available", HotSpotVmStructs.initializationError());
            }

            klassOffsetInClass = Unsafe.getInt(HotSpotVmStructs.staticFieldAddress("java_lang_Class", "_klass_offset"));
            validateOffset("java_lang_Class::_klass_offset(static-as-offset?)", klassOffsetInClass);

            narrowKlassBase = readStaticAddress("CompressedKlassPointers", "_base", 0L);
            narrowKlassShift = (int) readStaticInt("CompressedKlassPointers", "_shift", 0);
            narrowKlassRange = readStaticAddress("CompressedKlassPointers", "_klass_range", -1L);
            compactObjectHeaders = detectCompactObjectHeaders();

            klassNameOffset = HotSpotVmStructs.fieldOffset("Klass", "_name");
            symbolLengthOffset = HotSpotVmStructs.fieldOffset("Symbol", "_length");
            symbolBodyOffset = HotSpotVmStructs.fieldOffset("Symbol", "_body");

            instanceKlassMethodsOffset = HotSpotVmStructs.fieldOffset("InstanceKlass", "_methods");
            arrayLengthOffset = resolveFirstFieldOffset(0L, "Array<Method*>", "_length", "Array<Klass*>", "_length", "Array<int>", "_length");
            arrayDataOffset = resolveFirstFieldOffset(8L, "Array<Method*>", "_data", "Array<Klass*>", "_data", "Array<Method*>", "_data[0]", "Array<Klass*>", "_data[0]");

            methodConstMethodOffset = HotSpotVmStructs.fieldOffset("Method", "_constMethod");
            methodIntrinsicIdOffset = HotSpotVmStructs.fieldOffset("Method", "_intrinsic_id");
            methodFromCompiledEntryOffset = HotSpotVmStructs.fieldOffset("Method", "_from_compiled_entry");
            methodFromInterpretedEntryOffset = HotSpotVmStructs.fieldOffset("Method", "_from_interpreted_entry");
            methodI2IEntryOffset = HotSpotVmStructs.fieldOffset("Method", "_i2i_entry");
            methodFromCompiledValueEntryOffset = resolveFirstFieldOffset(-1L, "Method", "_from_compiled_value_entry");
            methodFromCompiledValueRoEntryOffset = resolveFirstFieldOffset(-1L, "Method", "_from_compiled_value_ro_entry");
            methodAdapterOffset = resolveFirstFieldOffset(-1L, "Method", "_adapter");

            constMethodConstantsOffset = HotSpotVmStructs.fieldOffset("ConstMethod", "_constants");
            constMethodNameIndexOffset = HotSpotVmStructs.fieldOffset("ConstMethod", "_name_index");
            constMethodSignatureIndexOffset = HotSpotVmStructs.fieldOffset("ConstMethod", "_signature_index");

            constantPoolSize = HotSpotVmStructs.typeSize("ConstantPool");
            constantPoolLengthOffset = resolveFirstFieldOffset(-1L, "ConstantPool", "_length");
            constantPoolTagsOffset = resolveFirstFieldOffset(-1L, "ConstantPool", "_tags");

            validateOffset("Klass::_name", klassNameOffset);
            validateOffset("Symbol::_length", symbolLengthOffset);
            validateOffset("Symbol::_body", symbolBodyOffset);
            validateOffset("InstanceKlass::_methods", instanceKlassMethodsOffset);
            validateOffset("Array::_length", arrayLengthOffset);
            validateOffset("Array::_data", arrayDataOffset);
            validateOffset("Method::_constMethod", methodConstMethodOffset);
            validateOffset("Method::_intrinsic_id", methodIntrinsicIdOffset);
            validateOffset("Method::_from_compiled_entry", methodFromCompiledEntryOffset);
            validateOffset("Method::_from_interpreted_entry", methodFromInterpretedEntryOffset);
            validateOffset("Method::_i2i_entry", methodI2IEntryOffset);
            validateOffset("ConstMethod::_constants", constMethodConstantsOffset);
            validateOffset("ConstMethod::_name_index", constMethodNameIndexOffset);
            validateOffset("ConstMethod::_signature_index", constMethodSignatureIndexOffset);
            if (constantPoolSize <= 0 || constantPoolSize > 1_000_000) {
                throw new IllegalStateException("Suspicious ConstantPool size: " + constantPoolSize);
            }

            // MethodFlags , try dynamic constants + field offsets , fall back to scanning.
            MethodFlagsResolution flags = resolveMethodFlags(methodConstMethodOffset, constMethodConstantsOffset,
                    constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                    constantPoolLengthOffset, constantPoolTagsOffset,
                    klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                    instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                    klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders);
            methodFlagsStatusOffset = flags.offset;
            methodFlagsForceInlineMask = flags.forceInlineMask;
            methodFlagsDontInlineMask = flags.dontInlineMask;
            methodFlagsStatusSize = flags.size;
            if (methodFlagsStatusOffset >= 0) {
                validateOffset("MethodFlags::_status(or scanned)", methodFlagsStatusOffset);
            }

            // FieldInfo / @Stable resolution (best-effort, self-calibrating)
            try {
                instanceKlassFieldinfoStreamOffset = resolveFirstFieldOffset(-1L,
                        "InstanceKlass", "_fieldinfo_stream",
                        "InstanceKlass", "_fieldinfo_stream$");
                instanceKlassJavaFieldsCountOffset = resolveFirstFieldOffset(-1L,
                        "InstanceKlass", "_java_fields_count");

                FieldStableResolution stable = resolveFieldStableBit(instanceKlassFieldinfoStreamOffset);
                fieldInfoStableBit = stable.stableBit;
                fieldInfoFormat = stable.format;
            } catch (Throwable ignored) {
                // @Stable field flag patching unavailable on this JVM
            }

            available = true;
        } catch (Throwable t) {
            error = new IllegalStateException("HotSpotMetaspace init failed with offsets: "
                    + "KLASS_OFFSET_IN_CLASS=" + klassOffsetInClass
                    + ", NARROW_KLASS_BASE=0x" + Long.toHexString(narrowKlassBase)
                    + ", NARROW_KLASS_SHIFT=" + narrowKlassShift
                    + ", NARROW_KLASS_RANGE=0x" + Long.toHexString(narrowKlassRange)
                    + ", KLASS_NAME_OFFSET=" + klassNameOffset
                    + ", INSTANCEKLASS_METHODS_OFFSET=" + instanceKlassMethodsOffset
                    + ", METHOD_CONSTMETHOD_OFFSET=" + methodConstMethodOffset
                    + ", METHOD_INTRINSIC_ID_OFFSET=" + methodIntrinsicIdOffset
                    + ", METHOD_FROM_COMPILED_ENTRY_OFFSET=" + methodFromCompiledEntryOffset
                    + ", CONSTMETHOD_CONSTANTS_OFFSET=" + constMethodConstantsOffset
                    + ", CONSTMETHOD_NAME_INDEX_OFFSET=" + constMethodNameIndexOffset
                    + ", CONSTMETHOD_SIGNATURE_INDEX_OFFSET=" + constMethodSignatureIndexOffset
                    + ", CONSTANTPOOL_SIZE=" + constantPoolSize
                    + ", METHOD_FLAGS_STATUS_OFFSET=" + methodFlagsStatusOffset
                    + ", ARRAY_LENGTH_OFFSET=" + arrayLengthOffset
                    + ", ARRAY_DATA_OFFSET=" + arrayDataOffset, t);
        }

        AVAILABLE = available;
        INIT_ERROR = error;

        KLASS_OFFSET_IN_CLASS = klassOffsetInClass;
        NARROW_KLASS_BASE = narrowKlassBase;
        NARROW_KLASS_SHIFT = narrowKlassShift;
        NARROW_KLASS_RANGE = narrowKlassRange;
        COMPACT_OBJECT_HEADERS = compactObjectHeaders;

        KLASS_NAME_OFFSET = klassNameOffset;
        SYMBOL_LENGTH_OFFSET = symbolLengthOffset;
        SYMBOL_BODY_OFFSET = symbolBodyOffset;

        INSTANCEKLASS_METHODS_OFFSET = instanceKlassMethodsOffset;
        ARRAY_LENGTH_OFFSET = arrayLengthOffset;
        ARRAY_DATA_OFFSET = arrayDataOffset;

        METHOD_CONSTMETHOD_OFFSET = methodConstMethodOffset;
        METHOD_INTRINSIC_ID_OFFSET = methodIntrinsicIdOffset;
        METHOD_FROM_COMPILED_ENTRY_OFFSET = methodFromCompiledEntryOffset;
        METHOD_FROM_INTERPRETED_ENTRY_OFFSET = methodFromInterpretedEntryOffset;
        METHOD_I2I_ENTRY_OFFSET = methodI2IEntryOffset;
        METHOD_FROM_COMPILED_VALUE_ENTRY_OFFSET = methodFromCompiledValueEntryOffset;
        METHOD_FROM_COMPILED_VALUE_RO_ENTRY_OFFSET = methodFromCompiledValueRoEntryOffset;
        METHOD_ADAPTER_OFFSET = methodAdapterOffset;

        CONSTMETHOD_CONSTANTS_OFFSET = constMethodConstantsOffset;
        CONSTMETHOD_NAME_INDEX_OFFSET = constMethodNameIndexOffset;
        CONSTMETHOD_SIGNATURE_INDEX_OFFSET = constMethodSignatureIndexOffset;

        CONSTANTPOOL_SIZE = constantPoolSize;
        CONSTANTPOOL_LENGTH_OFFSET = constantPoolLengthOffset;
        CONSTANTPOOL_TAGS_OFFSET = constantPoolTagsOffset;

        METHOD_FLAGS_STATUS_OFFSET = methodFlagsStatusOffset;
        METHOD_FLAGS_FORCE_INLINE_MASK = methodFlagsForceInlineMask;
        METHOD_FLAGS_DONT_INLINE_MASK = methodFlagsDontInlineMask;
        METHOD_FLAGS_STATUS_SIZE = methodFlagsStatusSize;

        INSTANCEKLASS_FIELDINFO_STREAM_OFFSET = instanceKlassFieldinfoStreamOffset;
        INSTANCEKLASS_JAVA_FIELDS_COUNT_OFFSET = instanceKlassJavaFieldsCountOffset;
        FIELDINFO_STABLE_BIT = fieldInfoStableBit;
        FIELDINFO_FORMAT = fieldInfoFormat;
    }

    private record MethodFlagsResolution(long offset, int forceInlineMask, int dontInlineMask, int size) {
    }

    private HotSpotMetaspace() {
    }

    public static boolean isAvailable() {
        return AVAILABLE;
    }

    public static void unlockContended() {
        if (contendedUnlocked) {
            return;
        }
        synchronized (HotSpotMetaspace.class) {
            if (contendedUnlocked) {
                return;
            }
            try {
                if (!HotSpotVmStructs.isAvailable()) {
                    return;
                }
                OptionalLong flag = HotSpotVmStructs.flagAddress("RestrictContended");
                if (flag.isEmpty()) {
                    return;
                }
                long addr = flag.getAsLong();
                if (!isReadableByte(addr)) {
                    return;
                }
                if (Unsafe.getByte(addr) != 0) {
                    Unsafe.putByte(addr, (byte) 0);
                    Unsafe.storeFence();
                }
                contendedUnlocked = Unsafe.getByte(addr) == 0;
            } catch (Throwable _) {
            }
        }
    }

    public static boolean isContendedUnlocked() {
        return contendedUnlocked;
    }

    public static boolean isCompactObjectHeaders() {
        return COMPACT_OBJECT_HEADERS;
    }

    public static Throwable initializationError() {
        return INIT_ERROR;
    }

    private static void ensureAvailable() {
        if (!AVAILABLE) {
            IllegalStateException e = new IllegalStateException("HotSpotMetaspace not available");
            if (INIT_ERROR != null) e.initCause(INIT_ERROR);
            throw e;
        }
    }

    private static long readStaticAddress(String type, String field, long def) {
        try {
            long addr = HotSpotVmStructs.staticFieldAddress(type, field);
            return Unsafe.getAddress(addr);
        } catch (Throwable t) {
            return def;
        }
    }

    private static long readStaticInt(String type, String field, long def) {
        try {
            long addr = HotSpotVmStructs.staticFieldAddress(type, field);
            return Unsafe.getInt(addr);
        } catch (Throwable t) {
            return def;
        }
    }

    private static long resolveFirstFieldOffset(long def, String... pairs) {
        try {
            return HotSpotVmStructs.firstFieldOffset(pairs);
        } catch (Throwable t) {
            return def;
        }
    }

    private static void validateOffset(String name, long offset) {
        if (offset < 0 || offset >= 65536) {
            throw new IllegalStateException("Invalid/resolved offset for " + name + ": " + offset);
        }
    }

    private static final class HeaderProbe {
        int value;
    }

    private static boolean detectCompactObjectHeaders() {
        try {
            long off = Unsafe.objectFieldOffset(HeaderProbe.class.getDeclaredField("value"));
            if (off == 8L) {
                return true;
            }
            if (off == 12L || off == 16L) {
                return false;
            }
        } catch (Throwable ignored) {
        }
        try {
            // Fallback for builds where VM structs expose the flag.
            OptionalLong addr = HotSpotVmStructs.flagAddress("UseCompactObjectHeaders");
            if (addr.isPresent()) {
                return Unsafe.getByte(addr.getAsLong()) != 0;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }



    private static volatile long[] readableRanges;
    private static volatile long readableRangesStamp;
    private static volatile boolean readableRangesUnavailable;

    private static long[] loadReadableRanges() {
        try {
            List<long[]> found = new ArrayList<>();
            for (String line : Files.readAllLines(Path.of("/proc/self/maps"))) {
                int sep = line.indexOf(' ');
                if (sep < 2 || sep + 1 >= line.length() || line.charAt(sep + 1) != 'r') {
                    continue;
                }
                String[] bounds = line.substring(0, sep).split("-");
                if (bounds.length != 2) {
                    continue;
                }
                long lo = Long.parseUnsignedLong(bounds[0], 16);
                long hi = Long.parseUnsignedLong(bounds[1], 16);
                if (Long.compareUnsigned(hi, lo) > 0) {
                    found.add(new long[]{lo, hi});
                }
            }
            found.sort((a, b) -> Long.compareUnsigned(a[0], b[0]));
            List<Long> flat = new ArrayList<>(found.size() * 2);
            for (long[] r : found) {
                if (!flat.isEmpty() && Long.compareUnsigned(r[0], flat.get(flat.size() - 1)) <= 0) {
                    if (Long.compareUnsigned(r[1], flat.get(flat.size() - 1)) > 0) {
                        flat.set(flat.size() - 1, r[1]);
                    }
                } else {
                    flat.add(r[0]);
                    flat.add(r[1]);
                }
            }
            long[] result = new long[flat.size()];
            for (int i = 0; i < result.length; i++) {
                result[i] = flat.get(i);
            }
            return result;
        } catch (OutOfMemoryError e) {
            throw e;
        } catch (Error e) {
            throw e;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean inReadableRanges(long[] ranges, long ptr) {
        return inReadableRanges(ranges, ptr, 8L);
    }

    private static boolean inReadableRanges(long[] ranges, long ptr, long byteLen) {
        if (byteLen <= 0L) return false;
        int lo = 0;
        int hi = ranges.length / 2 - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            long start = ranges[mid * 2];
            long end = ranges[mid * 2 + 1];
            if (Long.compareUnsigned(ptr, start) < 0) {
                hi = mid - 1;
            } else if (Long.compareUnsigned(ptr, end) >= 0) {
                lo = mid + 1;
            } else {
                return Long.compareUnsigned(end - ptr, byteLen) >= 0;
            }
        }
        return false;
    }

    private static boolean isReadablePtr(long ptr) {
        if ((ptr & 0x7L) != 0L) return false;
        return isReadableAddress(ptr);
    }

    private static long[] refreshReadableRanges() {
        try {
            long[] fresh = loadReadableRanges();
            if (fresh != null) {
                readableRanges = fresh;
                readableRangesStamp = System.nanoTime();
            } else {
                readableRangesUnavailable = true;
            }
            return fresh;
        } catch (OutOfMemoryError e) {
            return null;
        } catch (Error e) {
            throw e;
        }
    }

    private static boolean isReadableAddress(long ptr) {
        return isReadableBytes(ptr, 8L);
    }

    private static boolean isReadableByte(long ptr) {
        return isReadableBytes(ptr, 1L);
    }

    private static boolean isReadableBytes(long ptr, long byteLen) {
        if (ptr == 0L || ptr == -1L || byteLen <= 0L) return false;
        if (Long.compareUnsigned(ptr + (byteLen - 1L), ptr) < 0) return false;
        if (readableRangesUnavailable) {
            return isReadableByVirtualQuery(ptr, byteLen);
        }
        long[] ranges = readableRanges;
        if (ranges == null || (System.nanoTime() - readableRangesStamp) > 50_000_000L) {
            ranges = refreshReadableRanges();
            if (ranges == null) {
                return isReadableByVirtualQuery(ptr, byteLen);
            }
        }
        if (inReadableRanges(ranges, ptr, byteLen)) return true;
        long[] fresh = refreshReadableRanges();
        return fresh != null && inReadableRanges(fresh, ptr, byteLen);
    }

    // Windows fallback when /proc/self/maps is unavailable. Uses kernel32!VirtualQuery.
    private static final int MEM_COMMIT = 0x1000;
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
    private static final int KERN_SUCCESS = 0;
    private static final long MAX_MACH_VM_REGION_STEPS = 64L;
    private static volatile Object machVmRegionHandle;
    private static volatile int machTaskSelfPort;
    private static volatile boolean machTaskSelfResolved;
    private static volatile boolean machVmRegionUnavailable;

    private static boolean isReadableByVirtualQuery(long ptr, long byteLen) {
        if (ptr == 0L || ptr == -1L || byteLen <= 0L) return false;
        if (Long.compareUnsigned(ptr + (byteLen - 1L), ptr) < 0) return false;
        String os = System.getProperty("os.name", "").toLowerCase();
        boolean mac = os.contains("mac") || os.contains("darwin");
        boolean bsd = os.contains("bsd") && !mac;
        if (!os.contains("win")) {
            if (mac) {
                return isReadableByMachVmRegion(ptr, byteLen);
            }
            if (bsd) {
                return isReadableByMincore(ptr, byteLen);
            }
            // Non-Windows without /proc/self/maps: conservative coarse fallback.
            return (Long.compareUnsigned(ptr, 0x100000000L) >= 0
                    || (Long.compareUnsigned(ptr, 0x10000000L) >= 0 && Long.compareUnsigned(ptr, 0xC0000000L) < 0));
        }
        if (virtualQueryUnavailable) return false;
        try {
            java.lang.invoke.MethodHandle vq = virtualQuery();
            if (vq == null) return false;
            try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
                java.lang.foreign.MemorySegment mbi = arena.allocate(48, 8);
                long cur = ptr;
                long remaining = byteLen;
                while (remaining > 0L) {
                    long queried = (long) vq.invokeExact(java.lang.foreign.MemorySegment.ofAddress(cur), mbi, (long) mbi.byteSize());
                    if (queried == 0L) return false;
                    int state = mbi.get(java.lang.foreign.ValueLayout.JAVA_INT, 32);
                    int protect = mbi.get(java.lang.foreign.ValueLayout.JAVA_INT, 36);
                    if (state != MEM_COMMIT) return false;
                    if ((protect & PAGE_GUARD) != 0 || (protect & PAGE_NOACCESS) != 0) return false;
                    if ((protect & WINDOWS_READABLE_PROTECT_MASK) == 0) return false;
                    long regionBase = mbi.get(java.lang.foreign.ValueLayout.JAVA_LONG, 0);
                    long regionSize = mbi.get(java.lang.foreign.ValueLayout.JAVA_LONG, 24);
                    if (Long.compareUnsigned(cur, regionBase) < 0) return false;
                    long offset = cur - regionBase;
                    if (Long.compareUnsigned(offset, regionSize) >= 0) return false;
                    long covered = regionSize - offset;
                    if (Long.compareUnsigned(covered, remaining) >= 0) return true;
                    long next = cur + covered;
                    if (Long.compareUnsigned(next, cur) <= 0) return false;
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

    private static boolean isReadableByMachVmRegion(long ptr, long byteLen) {
        if (ptr == 0L || ptr == -1L || byteLen <= 0L) return false;
        if (Long.compareUnsigned(ptr + (byteLen - 1L), ptr) < 0) return false;
        if (machVmRegionUnavailable) return false;
        try {
            java.lang.invoke.MethodHandle region = machVmRegion();
            if (region == null) return false;
            int task = machTaskSelfPort();
            if (!machTaskSelfResolved) return false;
            long lastByte = ptr + (byteLen - 1L);
            long cur = ptr;
            try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
                java.lang.foreign.MemorySegment regionAddrPtr = arena.allocate(java.lang.foreign.ValueLayout.JAVA_LONG);
                java.lang.foreign.MemorySegment regionSizePtr = arena.allocate(java.lang.foreign.ValueLayout.JAVA_LONG);
                java.lang.foreign.MemorySegment infoPtr = arena.allocate(36L, 8L);
                java.lang.foreign.MemorySegment infoCntPtr = arena.allocate(java.lang.foreign.ValueLayout.JAVA_INT);
                java.lang.foreign.MemorySegment objectNamePtr = arena.allocate(java.lang.foreign.ValueLayout.JAVA_INT);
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
        if (cached instanceof java.lang.invoke.MethodHandle mh) return mh;
        if (machVmRegionUnavailable) return null;
        synchronized (HotSpotMetaspace.class) {
            cached = machVmRegionHandle;
            if (cached instanceof java.lang.invoke.MethodHandle mh) return mh;
            if (machVmRegionUnavailable) return null;
            try {
                java.lang.foreign.SymbolLookup libc = java.lang.foreign.Linker.nativeLinker().defaultLookup();
                java.lang.foreign.MemorySegment sym = libc.find("mach_vm_region").orElseThrow();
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
        if (machTaskSelfResolved) return machTaskSelfPort;
        if (machVmRegionUnavailable) return 0;
        synchronized (HotSpotMetaspace.class) {
            if (machTaskSelfResolved) return machTaskSelfPort;
            if (machVmRegionUnavailable) return 0;
            try {
                java.lang.foreign.SymbolLookup libc = java.lang.foreign.Linker.nativeLinker().defaultLookup();
                java.util.Optional<java.lang.foreign.MemorySegment> fn = libc.find("mach_task_self");
                if (fn.isPresent()) {
                    java.lang.invoke.MethodHandle mh = java.lang.foreign.Linker.nativeLinker().downcallHandle(
                            fn.get(),
                            java.lang.foreign.FunctionDescriptor.of(java.lang.foreign.ValueLayout.JAVA_INT));
                    machTaskSelfPort = (int) mh.invokeExact();
                    machTaskSelfResolved = true;
                    return machTaskSelfPort;
                }
                java.lang.foreign.MemorySegment sym = libc.find("mach_task_self_").orElseThrow();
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

    private static boolean isReadableByMincore(long ptr, long byteLen) {
        if (ptr == 0L || ptr == -1L || byteLen <= 0L) return false;
        if (Long.compareUnsigned(ptr + (byteLen - 1L), ptr) < 0) return false;
        if (mincoreUnavailable) return false;
        try {
            java.lang.invoke.MethodHandle mc = mincore();
            if (mc == null) return false;
            long pageSize = Unsafe.pageSize();
            if (pageSize <= 0L || (pageSize & (pageSize - 1L)) != 0L) return false;
            long start = ptr & -pageSize;
            long end = ptr + byteLen;
            long alignedEnd = ((end - 1L) | (pageSize - 1L)) + 1L;
            if (Long.compareUnsigned(alignedEnd, start) < 0) return false;
            long span = alignedEnd - start;
            long pages = span / pageSize;
            if (pages <= 0L) return false;
            try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
                java.lang.foreign.MemorySegment vec = arena.allocate(Math.min(pages, MAX_MINCORE_PAGES));
                long cur = start;
                long remaining = pages;
                while (remaining > 0L) {
                    long chunkPages = Math.min(remaining, MAX_MINCORE_PAGES);
                    long chunkSpan = chunkPages * pageSize;
                    int rc = (int) mc.invokeExact(java.lang.foreign.MemorySegment.ofAddress(cur), chunkSpan, vec);
                    if (rc != 0) return false;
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
        if (cached instanceof java.lang.invoke.MethodHandle mh) return mh;
        if (mincoreUnavailable) return null;
        synchronized (HotSpotMetaspace.class) {
            cached = mincoreHandle;
            if (cached instanceof java.lang.invoke.MethodHandle mh) return mh;
            if (mincoreUnavailable) return null;
            try {
                java.lang.foreign.SymbolLookup libc = java.lang.foreign.Linker.nativeLinker().defaultLookup();
                java.lang.foreign.MemorySegment sym = libc.find("mincore").orElseThrow();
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
        if (cached instanceof java.lang.invoke.MethodHandle mh) return mh;
        if (virtualQueryUnavailable) return null;
        synchronized (HotSpotMetaspace.class) {
            cached = virtualQueryHandle;
            if (cached instanceof java.lang.invoke.MethodHandle mh) return mh;
            if (virtualQueryUnavailable) return null;
            try {
                java.lang.foreign.SymbolLookup kernel32 = java.lang.foreign.SymbolLookup.libraryLookup("kernel32.dll", java.lang.foreign.Arena.global());
                java.lang.foreign.MemorySegment sym = kernel32.find("VirtualQuery").orElseThrow();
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

    /**
     * Returns the native InstanceKlass pointer for a loaded class.
     */
    private static long[] klassCandidates(Class<?> clazz, int klassOffsetInClass,
            long narrowKlassBase, int narrowKlassShift, long narrowKlassRange, boolean compactObjectHeaders) {
        int narrow = Unsafe.getInt(clazz, klassOffsetInClass);
        long unsignedNarrow = (long) narrow & 0xFFFFFFFFL;
        int shift = narrowKlassShift;
        long delta = (shift >= 0 && shift <= 31) ? (unsignedNarrow << shift) : -1L;
        long decoded = delta >= 0 ? narrowKlassBase + delta : -1L;
        boolean rangeKnown = narrowKlassRange > 0 && narrowKlassRange <= 0xFFFFFFFFL;
        long raw = (!compactObjectHeaders && narrowKlassBase == 0L && narrowKlassShift == 0 && !rangeKnown)
                ? Unsafe.getAddress(clazz, klassOffsetInClass)
                : 0L;
        boolean directPlausible = unsignedNarrow != 0L
                && (!rangeKnown || Long.compareUnsigned(unsignedNarrow, narrowKlassRange) < 0);
        boolean decodedPlausible = delta >= 0
                && (!rangeKnown || Long.compareUnsigned(delta, narrowKlassRange) < 0);

        List<Long> list = new ArrayList<>(5);
        if (compactObjectHeaders) {
            if (directPlausible) list.add(unsignedNarrow);
            if (decodedPlausible && decoded != unsignedNarrow) list.add(decoded);
        } else {
            if (decodedPlausible && decoded != 0L) list.add(decoded);
            if (directPlausible && !list.contains(unsignedNarrow)) list.add(unsignedNarrow);
        }
        if (raw != 0L && !list.contains(raw) && isReadablePtr(raw)) list.add(raw);
        if (delta >= 0 && delta != 0L && delta != decoded && delta != unsignedNarrow) list.add(delta);

        long[] out = new long[list.size()];
        for (int i = 0; i < out.length; i++) out[i] = list.get(i);
        return out;
    }

    public static long instanceKlassOf(Class<?> clazz) {
        if (clazz == null) throw new NullPointerException("clazz");
        ensureAvailable();
        if (clazz.isPrimitive() || clazz.isArray()) {
            throw new IllegalArgumentException("Not an InstanceKlass: " + clazz.getName());
        }

        for (long candidate : klassCandidates(clazz, KLASS_OFFSET_IN_CLASS,
                NARROW_KLASS_BASE, NARROW_KLASS_SHIFT, NARROW_KLASS_RANGE, COMPACT_OBJECT_HEADERS)) {
            if (matchesKlassName(candidate, clazz)) return candidate;
        }

        throw new IllegalStateException("Failed to resolve InstanceKlass* for " + clazz.getName()
                + " (klassOffset=" + KLASS_OFFSET_IN_CLASS
                + ", base=0x" + Long.toHexString(NARROW_KLASS_BASE)
                + ", shift=" + NARROW_KLASS_SHIFT
                + ", range=0x" + Long.toHexString(NARROW_KLASS_RANGE) + ")");
    }

    private static boolean matchesKlassName(long klass, Class<?> clazz) {
        if (!isReadablePtr(klass)) return false;
        if (KLASS_NAME_OFFSET < 0 || KLASS_NAME_OFFSET >= 65536) return false;
        try {
            long nameAddr = klass + KLASS_NAME_OFFSET;
            if (Long.compareUnsigned(nameAddr, klass) < 0 || !isReadableAddress(nameAddr)) return false;
            long nameSymbol = Unsafe.getAddress(nameAddr);
            if (!isReadablePtr(nameSymbol)) return false;
            String name = readSymbol(nameSymbol);
            if (name == null) return false;
            String internal = internalName(clazz);
            if (name.equals(internal)) return true;
            // Hidden classes: Java name appends /0x... while HotSpot Klass::_name may keep
            // the base name or append +0x... / /0x... / .0x... depending on JDK version.
            if (clazz.isHidden()) {
                return matchesHiddenClassName(name, internal);
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean matchesHiddenClassName(String symbolName, String internal) {
        int slash = internal.lastIndexOf('/');
        if (slash < 0) {
            return false;
        }
        String base = internal.substring(0, slash);
        if (symbolName.equals(base)) {
            return true;
        }
        String suffix = internal.substring(slash + 1);
        return symbolName.equals(base + "+" + suffix)
                || symbolName.equals(base + "/" + suffix)
                || symbolName.equals(base + "." + suffix)
                || symbolName.startsWith(base + "+0x")
                || symbolName.startsWith(base + "/0x")
                || symbolName.startsWith(base + ".0x");
    }

    private static String internalName(Class<?> clazz) {
        return clazz.getName().replace('.', '/');
    }

    private static String readSymbol(long symbolAddr) {
        if (!isReadablePtr(symbolAddr)) return null;
        if (SYMBOL_LENGTH_OFFSET < 0 || SYMBOL_BODY_OFFSET < 0) return null;
        long lenAddr = symbolAddr + SYMBOL_LENGTH_OFFSET;
        long bodyAddr = symbolAddr + SYMBOL_BODY_OFFSET;
        if (Long.compareUnsigned(lenAddr, symbolAddr) < 0
                || Long.compareUnsigned(bodyAddr, symbolAddr) < 0) return null;
        if (!isReadableBytes(lenAddr, 2L)
                || !isReadableByte(bodyAddr)) return null;
        int len = Unsafe.getShort(lenAddr) & 0xFFFF;
        if (len < 0 || len > 4096) return null;
        if (len > 0 && !isReadableBytes(bodyAddr, len)) return null;
        byte[] bytes = new byte[len];
        for (int i = 0; i < len; i++) {
            bytes[i] = Unsafe.getByte(bodyAddr + i);
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * Returns the native Method pointer for a reflected Java method.
     */
    public static long methodOf(Method method) {
        if (method == null) throw new NullPointerException("method");
        long klass = instanceKlassOf(method.getDeclaringClass());
        long methodsArrayAddr = klass + INSTANCEKLASS_METHODS_OFFSET;
        if (INSTANCEKLASS_METHODS_OFFSET < 0 || Long.compareUnsigned(methodsArrayAddr, klass) < 0
                || !isReadableAddress(methodsArrayAddr)) {
            throw new IllegalStateException("InstanceKlass::_methods pointer is not readable for " + method.getDeclaringClass().getName());
        }
        long methodsArray = Unsafe.getAddress(methodsArrayAddr);
        if (!isReadablePtr(methodsArray)) {
            throw new IllegalStateException("InstanceKlass::_methods is invalid for " + method.getDeclaringClass().getName());
        }
        long lengthAddr = methodsArray + ARRAY_LENGTH_OFFSET;
        if (ARRAY_LENGTH_OFFSET < 0 || Long.compareUnsigned(lengthAddr, methodsArray) < 0
                || !isReadableBytes(lengthAddr, 4L)) {
            throw new IllegalStateException("Methods array length is not readable for " + method.getDeclaringClass().getName());
        }
        int length = Unsafe.getInt(lengthAddr);
        if (length < 0 || length > 100000) {
            throw new IllegalStateException("Suspicious methods array length " + length + " for " + method.getDeclaringClass().getName());
        }
        long dataBase = methodsArray + ARRAY_DATA_OFFSET;
        if (ARRAY_DATA_OFFSET < 0 || Long.compareUnsigned(dataBase, methodsArray) < 0) {
            throw new IllegalStateException("Methods array data base is invalid for " + method.getDeclaringClass().getName());
        }

        String expectedName = method.getName();
        String expectedDesc = methodDescriptor(method);

        for (int i = 0; i < length; i++) {
            long methodSlotAddr = dataBase + (long) i * (long) Unsafe.ADDRESS_SIZE;
            if (Long.compareUnsigned(methodSlotAddr, dataBase) < 0 || !isReadableAddress(methodSlotAddr)) continue;
            long methodPtr = Unsafe.getAddress(methodSlotAddr);
            if (!isReadablePtr(methodPtr)) continue;
            long constMethodAddr = methodPtr + METHOD_CONSTMETHOD_OFFSET;
            if (METHOD_CONSTMETHOD_OFFSET < 0 || Long.compareUnsigned(constMethodAddr, methodPtr) < 0
                    || !isReadableAddress(constMethodAddr)) continue;
            long constMethod = Unsafe.getAddress(constMethodAddr);
            if (!isReadablePtr(constMethod)) continue;
            long cpAddr = constMethod + CONSTMETHOD_CONSTANTS_OFFSET;
            if (CONSTMETHOD_CONSTANTS_OFFSET < 0 || Long.compareUnsigned(cpAddr, constMethod) < 0
                    || !isReadableAddress(cpAddr)) continue;
            long constantPool = Unsafe.getAddress(cpAddr);
            if (!isReadablePtr(constantPool)) continue;

            long niAddr = constMethod + CONSTMETHOD_NAME_INDEX_OFFSET;
            if (CONSTMETHOD_NAME_INDEX_OFFSET < 0 || Long.compareUnsigned(niAddr, constMethod) < 0
                    || !isReadableBytes(niAddr, 2L)) continue;
            long siAddr = constMethod + CONSTMETHOD_SIGNATURE_INDEX_OFFSET;
            if (CONSTMETHOD_SIGNATURE_INDEX_OFFSET < 0 || Long.compareUnsigned(siAddr, constMethod) < 0
                    || !isReadableBytes(siAddr, 2L)) continue;

            int nameIndex = Unsafe.getChar(niAddr);
            int sigIndex = Unsafe.getChar(siAddr);

            String name = constantPoolSymbol(constantPool, nameIndex);
            if (!expectedName.equals(name)) continue;
            String sig = constantPoolSymbol(constantPool, sigIndex);
            if (expectedDesc.equals(sig)) {
                return methodPtr;
            }
        }

        throw new IllegalStateException("Method* not found for " + method.getDeclaringClass().getName()
                + "." + expectedName + expectedDesc);
    }

    private static String constantPoolSymbol(long constantPool, int index) {
        // JVM class file constant pool indices are u2 (1..65535), reject anything outside
        // that range up front to make out-of-bounds reads impossible.
        if (!isReadablePtr(constantPool) || index <= 0 || index >= 65536) return null;
        if (CONSTANTPOOL_SIZE < 0) return null;
        if (CONSTANTPOOL_LENGTH_OFFSET >= 0) {
            long cpLengthAddr = constantPool + CONSTANTPOOL_LENGTH_OFFSET;
            if (Long.compareUnsigned(cpLengthAddr, constantPool) < 0
                    || !isReadableBytes(cpLengthAddr, 4L)) return null;
            int length = Unsafe.getInt(cpLengthAddr);
            if (length <= 0 || index >= length) return null;
        }
        // Verify tag is JVM_CONSTANT_Utf8 (1) before treating the slot as a Symbol*,
        // preventing dereferencing non-symbol CP slots (Integer/Class/etc).
        if (CONSTANTPOOL_TAGS_OFFSET >= 0) {
            long tagsArrayPtrAddr = constantPool + CONSTANTPOOL_TAGS_OFFSET;
            if (Long.compareUnsigned(tagsArrayPtrAddr, constantPool) < 0
                    || !isReadableAddress(tagsArrayPtrAddr)) return null;
            long tagsArray = Unsafe.getAddress(tagsArrayPtrAddr);
            if (!isReadablePtr(tagsArray)) return null;
            long tagsLenAddr = tagsArray + ARRAY_LENGTH_OFFSET;
            if (ARRAY_LENGTH_OFFSET < 0 || Long.compareUnsigned(tagsLenAddr, tagsArray) < 0
                    || !isReadableBytes(tagsLenAddr, 4L)) return null;
            int tagsLen = Unsafe.getInt(tagsLenAddr);
            if (tagsLen < 0 || index >= tagsLen) return null;
            long tagsDataAddr = tagsLenAddr + 4L;
            if (Long.compareUnsigned(tagsDataAddr, tagsLenAddr) < 0) return null;
            long tagAddr = tagsDataAddr + index;
            if (Long.compareUnsigned(tagAddr, tagsDataAddr) < 0 || !isReadableByte(tagAddr)) return null;
            byte tag = Unsafe.getByte(tagAddr);
            if (tag != 1 /* JVM_CONSTANT_Utf8 */) return null;
        }
        // ConstantPool entries start after the ConstantPool header: base = cp + sizeof(ConstantPool)
        long base = constantPool + CONSTANTPOOL_SIZE;
        if (Long.compareUnsigned(base, constantPool) < 0) return null;
        long slotAddr = base + (long) index * (long) Unsafe.ADDRESS_SIZE;
        if (Long.compareUnsigned(slotAddr, base) < 0 || !isReadableAddress(slotAddr)) return null;
        long symbolAddr = Unsafe.getAddress(slotAddr);
        symbolAddr &= ~1L; // clear CPSlot low tag bit (e.g. JVM_CONSTANT_Utf8)
        if (!isReadablePtr(symbolAddr)) return null;
        if (SYMBOL_LENGTH_OFFSET < 0) return null;
        long symLenAddr = symbolAddr + SYMBOL_LENGTH_OFFSET;
        if (Long.compareUnsigned(symLenAddr, symbolAddr) < 0 || !isReadableBytes(symLenAddr, 2L)) return null;
        // quick sanity: symbol length must be plausible
        int len = Unsafe.getShort(symLenAddr) & 0xFFFF;
        if (len > 4096) return null;
        return readSymbol(symbolAddr);
    }

    private static String methodDescriptor(Method m) {
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> p : m.getParameterTypes()) {
            sb.append(descriptorOf(p));
        }
        sb.append(')');
        sb.append(descriptorOf(m.getReturnType()));
        return sb.toString();
    }

    private static String descriptorOf(Class<?> c) {
        if (c == void.class) return "V";
        if (c == boolean.class) return "Z";
        if (c == byte.class) return "B";
        if (c == char.class) return "C";
        if (c == short.class) return "S";
        if (c == int.class) return "I";
        if (c == long.class) return "J";
        if (c == float.class) return "F";
        if (c == double.class) return "D";
        if (c.isArray()) return c.getName().replace('.', '/');
        return "L" + c.getName().replace('.', '/') + ";";
    }

    public static short getIntrinsicId(Method method) {
        long methodPtr = methodOf(method);
        return Unsafe.getShort(methodPtr + METHOD_INTRINSIC_ID_OFFSET);
    }

    public static void setIntrinsicId(Method method, short id) {
        long methodPtr = methodOf(method);
        Unsafe.putShort(methodPtr + METHOD_INTRINSIC_ID_OFFSET, id);
    }

    private static volatile java.util.Map<String, Short> KNOWN_INTRINSICS;

    private static java.util.Map<String, Short> knownIntrinsics() {
        java.util.Map<String, Short> map = KNOWN_INTRINSICS;
        if (map != null) return map;
        synchronized (HotSpotMetaspace.class) {
            map = KNOWN_INTRINSICS;
            if (map != null) return map;
            java.util.HashMap<String, Short> m = new java.util.HashMap<>();
            registerIntrinsic(m, "_bitCount_i", Integer.class, "bitCount", int.class);
            registerIntrinsic(m, "_bitCount_l", Long.class, "bitCount", long.class);
            registerIntrinsic(m, "_numberOfLeadingZeros_i", Integer.class, "numberOfLeadingZeros", int.class);
            registerIntrinsic(m, "_numberOfLeadingZeros_l", Long.class, "numberOfLeadingZeros", long.class);
            registerIntrinsic(m, "_numberOfTrailingZeros_i", Integer.class, "numberOfTrailingZeros", int.class);
            registerIntrinsic(m, "_numberOfTrailingZeros_l", Long.class, "numberOfTrailingZeros", long.class);
            registerIntrinsic(m, "_reverseBytes_i", Integer.class, "reverseBytes", int.class);
            registerIntrinsic(m, "_reverseBytes_l", Long.class, "reverseBytes", long.class);
            registerIntrinsic(m, "_reverseBytes_s", Short.class, "reverseBytes", short.class);
            registerIntrinsic(m, "_reverseBytes_c", Character.class, "reverseBytes", char.class);
            registerIntrinsic(m, "_floatToRawIntBits", Float.class, "floatToRawIntBits", float.class);
            registerIntrinsic(m, "_intBitsToFloat", Float.class, "intBitsToFloat", int.class);
            registerIntrinsic(m, "_doubleToRawLongBits", Double.class, "doubleToRawLongBits", double.class);
            registerIntrinsic(m, "_longBitsToDouble", Double.class, "longBitsToDouble", long.class);
            registerIntrinsic(m, "_fmaF", Math.class, "fma", float.class, float.class, float.class);
            registerIntrinsic(m, "_fmaD", Math.class, "fma", double.class, double.class, double.class);
            registerIntrinsic(m, "_dsqrt", Math.class, "sqrt", double.class);
            registerIntrinsic(m, "_dabs", Math.class, "abs", double.class);
            registerIntrinsic(m, "_fabs", Math.class, "abs", float.class);
            registerIntrinsic(m, "_iabs", Math.class, "abs", int.class);
            registerIntrinsic(m, "_labs", Math.class, "abs", long.class);
            registerIntrinsic(m, "_imin", Math.class, "min", int.class, int.class);
            registerIntrinsic(m, "_imax", Math.class, "max", int.class, int.class);
            registerIntrinsic(m, "_lmin", Math.class, "min", long.class, long.class);
            registerIntrinsic(m, "_lmax", Math.class, "max", long.class, long.class);
            registerIntrinsic(m, "_fmin", Math.class, "min", float.class, float.class);
            registerIntrinsic(m, "_fmax", Math.class, "max", float.class, float.class);
            registerIntrinsic(m, "_dmin", Math.class, "min", double.class, double.class);
            registerIntrinsic(m, "_dmax", Math.class, "max", double.class, double.class);
            KNOWN_INTRINSICS = m;
            return m;
        }
    }

    private static void registerIntrinsic(java.util.Map<String, Short> map, String vmName,
            Class<?> owner, String methodName, Class<?>... params) {
        try {
            Method m = owner.getDeclaredMethod(methodName, params);
            short id = getIntrinsicId(m);
            if (id > 0) {
                map.putIfAbsent(vmName, id);
                if (vmName.startsWith("_")) {
                    map.putIfAbsent(vmName.substring(1), id);
                } else {
                    map.putIfAbsent("_" + vmName, id);
                }
            }
        } catch (Throwable ignored) {
            // Not present on this JDK / not resolvable.
        }
    }

    public static java.util.Optional<Short> resolveVmIntrinsicId(String name) {
        if (name == null || name.isEmpty()) return java.util.Optional.empty();

        // Explicit numeric ID.
        try {
            short id = Short.parseShort(name);
            return id > 0 ? java.util.Optional.of(id) : java.util.Optional.empty();
        } catch (NumberFormatException ignored) {
            // Not a numeric ID.
        }

        // Resolve dynamically from live JDK @IntrinsicCandidate methods instead.
        Short known = knownIntrinsics().get(name);
        if (known != null) return java.util.Optional.of(known);
        if (name.startsWith("_")) {
            known = knownIntrinsics().get(name.substring(1));
        } else {
            known = knownIntrinsics().get("_" + name);
        }
        if (known != null) return java.util.Optional.of(known);

        // Fallback, consult gHotSpotVMIntConstants (covers _none / custom builds).
        OptionalLong v = HotSpotVmStructs.vmIntConstant("vmIntrinsics::" + name);
        if (v.isPresent()) return java.util.Optional.of((short) v.getAsLong());
        // Try with/without leading underscore normalization.
        if (name.startsWith("_")) {
            v = HotSpotVmStructs.vmIntConstant("vmIntrinsics::" + name.substring(1));
        } else {
            v = HotSpotVmStructs.vmIntConstant("vmIntrinsics::_" + name);
        }
        if (v.isPresent()) return java.util.Optional.of((short) v.getAsLong());
        // Also try the exact name as given if it already contained prefix.
        v = HotSpotVmStructs.vmIntConstant(name);
        if (v.isPresent()) return java.util.Optional.of((short) v.getAsLong());
        return java.util.Optional.empty();
    }

    /**
     * Reads the current compiled entry pointer for a method.
     */
    public static long getFromCompiledEntry(Method method) {
        long methodPtr = methodOf(method);
        return Unsafe.getAddress(methodPtr + METHOD_FROM_COMPILED_ENTRY_OFFSET);
    }

    /**
     * Overwrites the compiled entry pointer for a method.
     */
    public static void setFromCompiledEntry(Method method, long codeAddr) {
        long methodPtr = methodOf(method);
        Unsafe.putAddress(methodPtr + METHOD_FROM_COMPILED_ENTRY_OFFSET, codeAddr);
    }

    private static final java.util.Set<Object> RETAINED_REDIRECT_OBJECTS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static final ClassValue<java.util.Set<String>> REDIRECTED_METHODS = new ClassValue<>() {
        @Override
        protected java.util.Set<String> computeValue(Class<?> type) {
            return java.util.concurrent.ConcurrentHashMap.newKeySet();
        }
    };

    private static String redirectedMethodKey(Method method) {
        return method.getName() + java.lang.invoke.MethodType
                .methodType(method.getReturnType(), method.getParameterTypes())
                .toMethodDescriptorString();
    }

    public static boolean isRedirected(Method method) {
        if (method == null) return false;
        return REDIRECTED_METHODS.get(method.getDeclaringClass()).contains(redirectedMethodKey(method));
    }

    /**
     * Redirects one Java method to another method's entry points.
     */
    public static void redirectMethod(Method target, Method replacement) {
        if (target == null) throw new NullPointerException("target");
        if (replacement == null) throw new NullPointerException("replacement");
        if (target.equals(replacement)) return;
        ensureAvailable();

        if (!java.lang.reflect.Modifier.isStatic(target.getModifiers()) || !java.lang.reflect.Modifier.isStatic(replacement.getModifiers())) {
            throw new IllegalArgumentException("Only static methods can be redirected: " + target + " -> " + replacement);
        }
        if (!target.getReturnType().equals(replacement.getReturnType())) {
            throw new IllegalArgumentException("Return type mismatch: " + target + " vs " + replacement);
        }
        if (!java.util.Arrays.equals(target.getParameterTypes(), replacement.getParameterTypes())) {
            throw new IllegalArgumentException("Parameter type mismatch: " + target + " vs " + replacement);
        }

        long targetPtr = methodOf(target);
        long replPtr = methodOf(replacement);

        if (METHOD_I2I_ENTRY_OFFSET < 0 || METHOD_FROM_INTERPRETED_ENTRY_OFFSET < 0
                || METHOD_FROM_COMPILED_ENTRY_OFFSET < 0) {
            throw new IllegalStateException("Method entry point offsets are unavailable");
        }
        long replI2iAddr = replPtr + METHOD_I2I_ENTRY_OFFSET;
        long replFromInterpAddr = replPtr + METHOD_FROM_INTERPRETED_ENTRY_OFFSET;
        long replFromCompiledAddr = replPtr + METHOD_FROM_COMPILED_ENTRY_OFFSET;
        long targetI2iAddr = targetPtr + METHOD_I2I_ENTRY_OFFSET;
        long targetFromInterpAddr = targetPtr + METHOD_FROM_INTERPRETED_ENTRY_OFFSET;
        long targetFromCompiledAddr = targetPtr + METHOD_FROM_COMPILED_ENTRY_OFFSET;
        if (Long.compareUnsigned(replI2iAddr, replPtr) < 0 || !isReadableAddress(replI2iAddr)
                || Long.compareUnsigned(replFromInterpAddr, replPtr) < 0 || !isReadableAddress(replFromInterpAddr)
                || Long.compareUnsigned(replFromCompiledAddr, replPtr) < 0 || !isReadableAddress(replFromCompiledAddr)
                || Long.compareUnsigned(targetI2iAddr, targetPtr) < 0 || !isReadableAddress(targetI2iAddr)
                || Long.compareUnsigned(targetFromInterpAddr, targetPtr) < 0 || !isReadableAddress(targetFromInterpAddr)
                || Long.compareUnsigned(targetFromCompiledAddr, targetPtr) < 0 || !isReadableAddress(targetFromCompiledAddr)) {
            throw new IllegalStateException("Method entry point address out of bounds for redirect " + target + " -> " + replacement);
        }

        long replI2i = Unsafe.getAddress(replI2iAddr);
        long replFromInterp = Unsafe.getAddress(replFromInterpAddr);
        long replFromCompiled = Unsafe.getAddress(replFromCompiledAddr);
        if (replI2i == 0L || replFromInterp == 0L || replFromCompiled == 0L) {
            throw new IllegalStateException("Replacement method has unresolved entry points (not linked?): " + replacement
                    + " i2i=0x" + Long.toHexString(replI2i)
                    + " fromInterp=0x" + Long.toHexString(replFromInterp)
                    + " fromCompiled=0x" + Long.toHexString(replFromCompiled));
        }

        long replValueEntry = 0L;
        long targetValueEntryAddr = 0L;
        if (METHOD_FROM_COMPILED_VALUE_ENTRY_OFFSET >= 0) {
            long src = replPtr + METHOD_FROM_COMPILED_VALUE_ENTRY_OFFSET;
            long dst = targetPtr + METHOD_FROM_COMPILED_VALUE_ENTRY_OFFSET;
            if (Long.compareUnsigned(src, replPtr) < 0 || !isReadableAddress(src)
                    || Long.compareUnsigned(dst, targetPtr) < 0 || !isReadableAddress(dst)) {
                throw new IllegalStateException("Value entry point address out of bounds for redirect " + target + " -> " + replacement);
            }
            replValueEntry = Unsafe.getAddress(src);
            targetValueEntryAddr = dst;
        }
        long replValueRoEntry = 0L;
        long targetValueRoEntryAddr = 0L;
        if (METHOD_FROM_COMPILED_VALUE_RO_ENTRY_OFFSET >= 0) {
            long src = replPtr + METHOD_FROM_COMPILED_VALUE_RO_ENTRY_OFFSET;
            long dst = targetPtr + METHOD_FROM_COMPILED_VALUE_RO_ENTRY_OFFSET;
            if (Long.compareUnsigned(src, replPtr) < 0 || !isReadableAddress(src)
                    || Long.compareUnsigned(dst, targetPtr) < 0 || !isReadableAddress(dst)) {
                throw new IllegalStateException("Value RO entry point address out of bounds for redirect " + target + " -> " + replacement);
            }
            replValueRoEntry = Unsafe.getAddress(src);
            targetValueRoEntryAddr = dst;
        }
        long replAdapter = 0L;
        long targetAdapterAddr = 0L;
        if (METHOD_ADAPTER_OFFSET >= 0) {
            long src = replPtr + METHOD_ADAPTER_OFFSET;
            long dst = targetPtr + METHOD_ADAPTER_OFFSET;
            if (Long.compareUnsigned(src, replPtr) < 0 || !isReadableAddress(src)
                    || Long.compareUnsigned(dst, targetPtr) < 0 || !isReadableAddress(dst)) {
                throw new IllegalStateException("Adapter address out of bounds for redirect " + target + " -> " + replacement);
            }
            replAdapter = Unsafe.getAddress(src);
            targetAdapterAddr = dst;
        }

        // Mark the target non-inlinable before touching its entry points so C2 cannot cache stale code
        setForceInline(target, false);
        setDontInline(target, true);

        if (replValueEntry != 0L) {
            Unsafe.putAddress(targetValueEntryAddr, replValueEntry);
        }
        if (replValueRoEntry != 0L) {
            Unsafe.putAddress(targetValueRoEntryAddr, replValueRoEntry);
        }
        if (replAdapter != 0L) {
            Unsafe.putAddress(targetAdapterAddr, replAdapter);
        }
        // Publish adapter/value entries before i2i/compiled, and interpreted entry last.
        Unsafe.storeFence();
        Unsafe.putAddress(targetI2iAddr, replI2i);
        Unsafe.putAddress(targetFromCompiledAddr, replFromCompiled);
        Unsafe.storeFence();
        Unsafe.putAddress(targetFromInterpAddr, replFromInterp);
        Unsafe.storeFence();
        // Retain strong references so GC cannot unload a redirected hidden class while live Method* entries point into it
        RETAINED_REDIRECT_OBJECTS.add(replacement);
        RETAINED_REDIRECT_OBJECTS.add(replacement.getDeclaringClass());
        REDIRECTED_METHODS.get(target.getDeclaringClass()).add(redirectedMethodKey(target));
    }

    /**
     * Toggles HotSpot's force inline flag for a method when supported.
     */
    public static void setForceInline(Method method, boolean enabled) {
        setMethodFlag(method, METHOD_FLAGS_FORCE_INLINE_MASK, enabled, "force_inline");
    }

    /**
     * Toggles HotSpot's don't inline flag for a method when supported.
     */
    public static void setDontInline(Method method, boolean enabled) {
        setMethodFlag(method, METHOD_FLAGS_DONT_INLINE_MASK, enabled, "dont_inline");
    }

    public static boolean isForceInline(Method method) {
        return hasMethodFlag(method, METHOD_FLAGS_FORCE_INLINE_MASK);
    }

    public static boolean isDontInline(Method method) {
        return hasMethodFlag(method, METHOD_FLAGS_DONT_INLINE_MASK);
    }

    private static boolean hasMethodFlag(Method method, int mask) {
        if (method == null || !isAvailable() || METHOD_FLAGS_STATUS_OFFSET < 0 || METHOD_FLAGS_STATUS_SIZE == 0 || mask == 0) {
            return false;
        }
        try {
            long methodPtr = methodOf(method);
            int val = readFlagValue(methodPtr + METHOD_FLAGS_STATUS_OFFSET, METHOD_FLAGS_STATUS_SIZE);
            return (val & mask) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    static String methodFlagsDebug() {
        return "offset=" + METHOD_FLAGS_STATUS_OFFSET
                + " size=" + METHOD_FLAGS_STATUS_SIZE
                + " forceMask=0x" + Integer.toHexString(METHOD_FLAGS_FORCE_INLINE_MASK)
                + " dontMask=0x" + Integer.toHexString(METHOD_FLAGS_DONT_INLINE_MASK);
    }

    private static void setMethodFlag(Method method, int mask, boolean enabled, String name) {
        if (METHOD_FLAGS_STATUS_OFFSET < 0 || METHOD_FLAGS_STATUS_SIZE == 0 || mask == 0) {
            // Best-effort: some JVM builds do not expose MethodFlags layout/masks.
            // Skipping keeps redirect/annotation application usable on such JVMs.
            return;
        }
        long methodPtr = methodOf(method);
        long addr = methodPtr + METHOD_FLAGS_STATUS_OFFSET;
        while (true) {
            int oldVal = readFlagValue(addr, METHOD_FLAGS_STATUS_SIZE);
            int newVal = enabled ? (oldVal | mask) : (oldVal & ~mask);
            if (newVal == oldVal || casFlagValue(addr, METHOD_FLAGS_STATUS_SIZE, oldVal, newVal)) {
                return;
            }
        }
    }

    private static boolean casFlagValue(long addr, int size, int expected, int value) {
        return switch (size) {
            case 1 -> Unsafe.compareAndSetByte(null, addr, (byte) expected, (byte) value);
            case 2 -> Unsafe.compareAndSetShort(null, addr, (short) expected, (short) value);
            case 4 -> Unsafe.compareAndSetInt(null, addr, expected, value);
            default -> throw new IllegalStateException("Unsupported MethodFlags size: " + size);
        };
    }

    private static int readFlagValue(long addr, int size) {
        return switch (size) {
            case 1 -> Unsafe.getByte(addr) & 0xFF;
            case 2 -> Unsafe.getShort(addr) & 0xFFFF;
            case 4 -> Unsafe.getInt(addr);
            default -> throw new IllegalStateException("Unsupported MethodFlags size: " + size);
        };
    }

    private record FieldStableResolution(int format, int stableBit) {
        static FieldStableResolution unavailable() {
            return new FieldStableResolution(0, -1);
        }
    }

    private static final class DecodedFieldInfo {
        final int nameIndex;
        final int sigIndex;
        final int offset;
        final int accessFlags;
        final int fieldFlags;
        final int fieldFlagsByteOffset; // byte offset of the field_flags Unsigned5 in the stream
        final int nextPos;

        DecodedFieldInfo(int nameIndex, int sigIndex, int offset, int accessFlags,
                int fieldFlags, int fieldFlagsByteOffset, int nextPos) {
            this.nameIndex = nameIndex;
            this.sigIndex = sigIndex;
            this.offset = offset;
            this.accessFlags = accessFlags;
            this.fieldFlags = fieldFlags;
            this.fieldFlagsByteOffset = fieldFlagsByteOffset;
            this.nextPos = nextPos;
        }
    }

    private static FieldStableResolution resolveFieldStableBit(long fieldinfoStreamOffset) {
        try {
            // Packed stream format (JDK 24+): Array<u1> with Unsigned5 FieldInfo entries.
            if (fieldinfoStreamOffset >= 0) {
                int feature = 25;
                try {
                    feature = Runtime.version().feature();
                } catch (Throwable ignored) {
                }
                int stableBit = fieldFlagBit("stable", (feature >= 28) ? 0x40 : 0x08);
                return new FieldStableResolution(1, stableBit);
            }
        } catch (Throwable ignored) {
        }
        return FieldStableResolution.unavailable();
    }



    // UNSIGNED5 reader matching HotSpot UNSIGNED5::read_uint (X=1, L=191, H=64, lg_H=6).
    private static int readUnsigned5(long base, int[] posRef) {
        int pos = posRef[0];
        int b0 = Unsafe.getByte(base + pos) & 0xFF;
        pos++;
        if (b0 == 0) {
            posRef[0] = pos;
            return 0;
        }
        int sum = b0 - 1; // X=1
        if (b0 < 192) {  // X+L
            posRef[0] = pos;
            return sum;
        }
        int lgHi = 6;
        for (int i = 1; ; i++) {
            int bi = Unsafe.getByte(base + pos) & 0xFF;
            if (bi == 0) {
                posRef[0] = pos;
                return sum;
            }
            pos++;
            sum += (bi - 1) << lgHi;
            if (bi < 192 || i == 4) {
                posRef[0] = pos;
                return sum;
            }
            lgHi += 6;
        }
    }

    private static int readUnsigned5FromBytes(byte[] data, int[] posRef, int limit) {
        int pos = posRef[0];
        if (pos < 0 || pos >= limit) {
            throw new IndexOutOfBoundsException("u5 pos=" + pos + " limit=" + limit);
        }
        int b0 = data[pos++] & 0xFF;
        if (b0 == 0) {
            posRef[0] = pos;
            return 0;
        }
        int sum = b0 - 1; // X=1
        if (b0 < 192) {  // X+L
            posRef[0] = pos;
            return sum;
        }
        int lgHi = 6;
        for (int i = 1; ; i++) {
            if (pos >= limit) throw new IndexOutOfBoundsException("u5 overrun pos=" + pos + " limit=" + limit);
            int bi = data[pos++] & 0xFF;
            if (bi == 0) {
                posRef[0] = pos - 1;
                return sum;
            }
            sum += (bi - 1) << lgHi;
            if (bi < 192 || i == 4) {
                posRef[0] = pos;
                return sum;
            }
            lgHi += 6;
        }
    }

    /**
     * Decodes one HotSpot {@code FieldInfo} entry from a packed {@code Unsigned5} fieldinfo stream.
     *
     * <pre>
     * Layout (fieldInfo.hpp):
     *   name_index        : Unsigned5
     *   signature_index   : Unsigned5
     *   offset            : Unsigned5
     *   access_flags      : Unsigned5
     *   field_flags       : Unsigned5
     *   [initval_index]   : Unsigned5 (if initialized bit set)
     *   [generic_sig_idx] : Unsigned5 (if generic bit set)
     *   [contended_group] : Unsigned5 (if contended bit set)
     *   [flat]            : Unsigned5 (Valhalla builds, if flat bit set)
     *   [null_marker]     : Unsigned5 (Valhalla builds, if null_marker bit set)
     * </pre>
     *
     * @param stream raw bytes copied from {@code InstanceKlass::_fieldinfo_stream}
     * @param limit  valid byte upper bound ({@code stream.length}) to prevent buffer overruns
     * @param posRef single-element cursor holding the start byte offset, updated in place to the next entry offset
     * @return the decoded field metadata, or {@code null} if the stream is truncated or malformed
     */
    private static DecodedFieldInfo readFieldInfoEntryFromBytes(byte[] stream, int limit, int[] posRef) {
        int pos = posRef[0];
        if (pos < 0 || pos >= limit) return null;
        int[] p = new int[]{pos};
        try {
            int nameIndex = readUnsigned5FromBytes(stream, p, limit);
            int signatureIndex = readUnsigned5FromBytes(stream, p, limit);
            int offset = readUnsigned5FromBytes(stream, p, limit);
            int accessFlags = readUnsigned5FromBytes(stream, p, limit);
            int fieldFlagsByteOffset = p[0];
            int fieldFlags = readUnsigned5FromBytes(stream, p, limit);

            // Conditional trailing Unsigned5 values keyed by field_flags bits.
            boolean valhalla = FIELDINFO_STABLE_BIT == 0x40;
            int initBit = fieldFlagBit("initialized", valhalla ? 0x08 : 0x01);
            int genericBit = fieldFlagBit("generic", valhalla ? 0x20 : 0x04);
            int contendedGroupBit = fieldFlagBit("contended", valhalla ? 0x80 : 0x10);
            if ((fieldFlags & initBit) != 0) { readUnsigned5FromBytes(stream, p, limit); }
            if ((fieldFlags & genericBit) != 0) { readUnsigned5FromBytes(stream, p, limit); }
            if ((fieldFlags & contendedGroupBit) != 0) { readUnsigned5FromBytes(stream, p, limit); }
            if (valhalla) {
                if ((fieldFlags & fieldFlagBit("flat", 0x02)) != 0) { readUnsigned5FromBytes(stream, p, limit); }
                if ((fieldFlags & fieldFlagBit("null_marker", 0x04)) != 0) { readUnsigned5FromBytes(stream, p, limit); }
            }

            int next = p[0];
            if (next <= pos || next > limit) return null;
            posRef[0] = next;
            return new DecodedFieldInfo(nameIndex, signatureIndex, offset, accessFlags,
                    fieldFlags, fieldFlagsByteOffset, next);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int skipNUnsigned5(byte[] stream, int limit, int count) {
        int[] p = new int[]{0};
        try {
            for (int i = 0; i < count; i++) {
                readUnsigned5FromBytes(stream, p, limit);
            }
            return p[0];
        } catch (Throwable t) {
            return -1;
        }
    }

    private static DecodedFieldInfo findFieldInPackedStreamFrom(byte[] stream,
            int wantedOffset, int wantedAccessMods, int startPos) {
        int limit = stream.length;
        if (startPos < 0 || startPos >= limit) return null;
        int[] pos = new int[]{startPos};
        int seen = 0;
        while (pos[0] < limit && seen < 65536) {
            int start = pos[0];
            DecodedFieldInfo e = readFieldInfoEntryFromBytes(stream, limit, pos);
            if (e == null || e.nextPos <= start) break;
            seen++;
            // Match by layout offset + access modifier bits instead of ConstantPool symbol lookup.
            // This is immune to CDS ConstantPool pointer encodings (relative/compressed slots).
            if (e.offset == wantedOffset && (e.accessFlags & 0x001F) == (wantedAccessMods & 0x001F)) {
                return e;
            }
        }
        return null;
    }

    private static DecodedFieldInfo findFieldInPackedStream(byte[] stream, long constantPool,
            java.lang.reflect.Field field) {
        // constantPool is intentionally unused: matching is offset/modifier based to avoid
        // dereferencing CDS ConstantPool symbol pointers.
        int mods = field.getModifiers();
        int wantedOffset = (int) (java.lang.reflect.Modifier.isStatic(mods)
                ? Unsafe.staticFieldOffset(field)
                : Unsafe.objectFieldOffset(field));
        int wantedMods = mods & 0x001F;
        // Standard JDK 24+ header: num_java_fields, num_injected_fields (2 Unsigned5 values).
        // Do not retry with misaligned skip counts (1 or 0), which could match garbage tuples.
        int start = skipNUnsigned5(stream, stream.length, 2);
        return findFieldInPackedStreamFrom(stream, wantedOffset, wantedMods, start);
    }


    private static boolean setStableBitInPackedStream(long klass, java.lang.reflect.Field field, boolean enable) {
        if (FIELDINFO_FORMAT != 1 || FIELDINFO_STABLE_BIT <= 0) return false;
        if (INSTANCEKLASS_FIELDINFO_STREAM_OFFSET < 0) return false;
        try {
            if (!isReadablePtr(klass)) return false;
            long streamPtrAddr = klass + INSTANCEKLASS_FIELDINFO_STREAM_OFFSET;
            if (Long.compareUnsigned(streamPtrAddr, klass) < 0 || !isReadableAddress(streamPtrAddr)) return false;
            long streamArray = Unsafe.getAddress(streamPtrAddr);
            if (!isReadablePtr(streamArray)) return false;
            long lenAddr = streamArray + ARRAY_LENGTH_OFFSET;
            if (ARRAY_LENGTH_OFFSET < 0 || Long.compareUnsigned(lenAddr, streamArray) < 0
                    || !isReadableBytes(lenAddr, 4L)) return false;
            int len = Unsafe.getInt(lenAddr);
            if (len <= 0 || len > 1_000_000) return false;
            long dataBase = lenAddr + 4L;
            if (Long.compareUnsigned(dataBase, lenAddr) < 0 || !isReadableBytes(dataBase, len)) return false;
            byte[] stream = new byte[len];
            for (int i = 0; i < len; i++) {
                stream[i] = Unsafe.getByte(dataBase + i);
            }

            DecodedFieldInfo e = findFieldInPackedStream(stream, 0L, field);
            if (e == null) return false;

            int off = e.fieldFlagsByteOffset;
            if (off < 0 || off >= len) return false;
            int oldByte = stream[off] & 0xFF;
            // field_flags must remain a 1-byte Unsigned5 (X=1: decoded = byte - 1, range 0..190).
            // Values >= 191 need a 2+ byte encoding, which cannot be expanded in place inside
            // HotSpot's Array<u1> fieldinfo stream without an unexported Metaspace allocation.
            if (oldByte <= 0 || oldByte >= 192) return false;
            int oldFlags = oldByte - 1;
            int newFlags = enable ? (oldFlags | FIELDINFO_STABLE_BIT) : (oldFlags & ~FIELDINFO_STABLE_BIT);
            int newByte = newFlags + 1;
            if (newByte <= 0 || newByte >= 192) return false;
            if (newByte == oldByte) return true;
            Unsafe.putByte(dataBase + off, (byte) newByte);
            Unsafe.storeFence();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }



    private static boolean setStableBit(long klass, java.lang.reflect.Field field, boolean enable) {
        if (FIELDINFO_STABLE_BIT <= 0) return false;
        if (FIELDINFO_FORMAT == 1) return setStableBitInPackedStream(klass, field, enable);
        return false;
    }

    private static boolean readStableBit(long klass, java.lang.reflect.Field field) {
        return readFieldFlagBit(klass, field, FIELDINFO_STABLE_BIT);
    }

    private static boolean readFieldFlagBit(long klass, java.lang.reflect.Field field, int bit) {
        if (bit <= 0) return false;
        try {
            if (FIELDINFO_FORMAT == 1 && INSTANCEKLASS_FIELDINFO_STREAM_OFFSET >= 0) {
                if (!isReadablePtr(klass)) return false;
                long streamPtrAddr = klass + INSTANCEKLASS_FIELDINFO_STREAM_OFFSET;
                if (Long.compareUnsigned(streamPtrAddr, klass) < 0 || !isReadableAddress(streamPtrAddr)) return false;
                long streamArray = Unsafe.getAddress(streamPtrAddr);
                if (!isReadablePtr(streamArray)) return false;
                long lenAddr = streamArray + ARRAY_LENGTH_OFFSET;
                if (ARRAY_LENGTH_OFFSET < 0 || Long.compareUnsigned(lenAddr, streamArray) < 0
                        || !isReadableBytes(lenAddr, 4L)) return false;
                int len = Unsafe.getInt(lenAddr);
                if (len <= 0 || len > 1_000_000) return false;
                long dataBase = lenAddr + 4L;
                if (Long.compareUnsigned(dataBase, lenAddr) < 0 || !isReadableBytes(dataBase, len)) return false;
                byte[] stream = new byte[len];
                for (int i = 0; i < len; i++) stream[i] = Unsafe.getByte(dataBase + i);
                DecodedFieldInfo e = findFieldInPackedStream(stream, 0L, field);
                if (e != null) {
                    return (e.fieldFlags & bit) != 0;
                }
                return false;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static boolean isStableAnnotated(java.lang.reflect.Field field) {
        if (field == null) throw new NullPointerException("field");
        ensureAvailable();
        if (FIELDINFO_STABLE_BIT <= 0) return false;
        long klass = instanceKlassOf(field.getDeclaringClass());
        return readStableBit(klass, field);
    }

    public static boolean isContendedAnnotated(java.lang.reflect.Field field) {
        if (field == null) throw new NullPointerException("field");
        ensureAvailable();
        int contendedBit = contendedBit();
        if (contendedBit <= 0) return false;
        long klass = instanceKlassOf(field.getDeclaringClass());
        return readFieldFlagBit(klass, field, contendedBit);
    }

    private static int fieldFlagBit(String name, int fallback) {
        // vmIntConstants exports the FieldFlagBitPosition ordinal, not the bit mask.
        OptionalLong v = HotSpotVmStructs.vmIntConstant("FieldInfo::FieldFlags::_ff_" + name);
        if (v.isEmpty()) v = HotSpotVmStructs.vmIntConstant("FieldFlags::_ff_" + name);
        if (v.isPresent() && v.getAsLong() >= 0 && v.getAsLong() < 31) {
            return 1 << (int) v.getAsLong();
        }
        return fallback;
    }

    private static int contendedBit() {
        int bit = fieldFlagBit("contended", 0);
        if (bit != 0) return bit;
        if (FIELDINFO_STABLE_BIT == 0x40) return 0x80;
        if (FIELDINFO_STABLE_BIT == 0x08) return 0x10;
        return 0;
    }

    static String fieldFlagsDebug() {
        return "format=" + FIELDINFO_FORMAT
                + " stableBit=0x" + Integer.toHexString(FIELDINFO_STABLE_BIT)
                + " fieldinfoStreamOffset=" + INSTANCEKLASS_FIELDINFO_STREAM_OFFSET
                + " javaFieldsCountOffset=" + INSTANCEKLASS_JAVA_FIELDS_COUNT_OFFSET;
    }
    /**
     * Applies Intrinsic annotations and bytecode passes found on the given class.
     */
    public static void applyAnnotations(Class<?> clazz) {
        if (clazz == null) throw new NullPointerException("clazz");
        ensureAvailable();

        long klass = instanceKlassOf(clazz);
        boolean hasMirrorContended = clazz.getAnnotation(intrinsic.annotation.Contended.class) != null;
        boolean hasJdkContended = clazz.getAnnotation(jdk.internal.vm.annotation.Contended.class) != null;
        for (java.lang.reflect.Field f : clazz.getDeclaredFields()) {
            if (f.getAnnotation(intrinsic.annotation.Stable.class) != null
                    || f.getAnnotation(jdk.internal.vm.annotation.Stable.class) != null) {
                try {
                    boolean ok = setStableBit(klass, f, true);
                    if (!ok) {
                        System.err.println("[Intrinsic] @Stable bit not applied for field " + f + " (" + fieldFlagsDebug() + ")");
                    }
                } catch (Throwable t) {
                    System.err.println("[Intrinsic] @Stable apply failed for " + f + ": " + t);
                }
            }
            if (!hasMirrorContended && f.getAnnotation(intrinsic.annotation.Contended.class) != null) {
                hasMirrorContended = true;
            }
            if (!hasJdkContended && f.getAnnotation(jdk.internal.vm.annotation.Contended.class) != null) {
                hasJdkContended = true;
            }
        }
        if (hasMirrorContended || (hasJdkContended && !isContendedUnlocked())) {
            System.err.println("[Intrinsic] @Contended layout padding requires ClassPatcher/ClassFileTransformer load-time transformation for " + clazz.getName() + ". Applying @Stable/@ForceInline/@DontInline immediately.");
        }

        for (Method m : clazz.getDeclaredMethods()) {
            IntrinsicCandidate ic = m.getAnnotation(IntrinsicCandidate.class);
            if (ic != null) {
                String name = ic.value();
                if (name != null && !name.isEmpty()) {
                    java.util.Optional<Short> id = HotSpotMetaspace.resolveVmIntrinsicId(name);
                    if (id.isEmpty()) {
                        throw new IllegalStateException("Unknown vmIntrinsic id for @" + IntrinsicCandidate.class.getSimpleName()
                                + "(\"" + name + "\") on " + m);
                    }
                    HotSpotMetaspace.setIntrinsicId(m, id.get());
                }
            }
            // DontInline takes precedence when both annotations are present on the same method
            boolean dontInline = m.getAnnotation(DontInline.class) != null;
            boolean forceInline = !dontInline && (m.getAnnotation(ForceInline.class) != null
                    || m.getAnnotation(intrinsic.annotation.ForceInline.class) != null);
            if (dontInline) {
                HotSpotMetaspace.setForceInline(m, false);
                HotSpotMetaspace.setDontInline(m, true);
            } else if (forceInline) {
                HotSpotMetaspace.setDontInline(m, false);
                HotSpotMetaspace.setForceInline(m, true);
            }

            intrinsic.nativeaccess.NativeIntrinsic ni = m.getAnnotation(intrinsic.nativeaccess.NativeIntrinsic.class);
            if (ni == null && intrinsic.opt.BytecodePatcher.hasApplicablePass(m)) {
                intrinsic.opt.BytecodePatcher.optimizeMethod(clazz, m);
            }

            if (ni != null) {
                try {
                    redirectNativeIntrinsicMethod(clazz, m);
                } catch (Throwable t) {
                    System.err.println("[Intrinsic] NativeIntrinsic bind failed for " + m + ": " + t);
                }
            }
        }
        // Constructors are not handled (no Method object) , annotation target allows them but no API requested.
    }

    private static final java.util.concurrent.atomic.AtomicLong NATIVE_BRIDGE_SEQ =
            new java.util.concurrent.atomic.AtomicLong();

    private static void redirectNativeIntrinsicMethod(Class<?> owner, Method method) throws Throwable {
        if (!java.lang.reflect.Modifier.isStatic(method.getModifiers())) {
            throw new IllegalArgumentException("@NativeIntrinsic requires static method: " + method);
        }
        java.lang.invoke.MethodType methodType = java.lang.invoke.MethodType.methodType(method.getReturnType(), method.getParameterTypes());
        java.lang.invoke.MethodHandle nativeHandle = intrinsic.nativeaccess.NativeIntrinsicBinder.bind(owner, method.getName(), methodType, null);

        String descHash = Integer.toHexString(methodType.toMethodDescriptorString().hashCode());
        long seq = NATIVE_BRIDGE_SEQ.incrementAndGet();
        String bridgeName = owner.getName().replace('.', '_').replace('$', '_')
                + "$" + method.getName() + "_" + descHash + "_" + seq;
        byte[] bytes = generateNativeBridgeBytes(bridgeName, methodType);
        java.lang.invoke.MethodHandles.Lookup bridgeLookup = Intrinsic.defineInJavaBase(bytes);
        if (bridgeLookup == null) {
            Throwable err = Intrinsic.lastDefineError();
            throw new IllegalStateException("Failed to define native bridge in java.base for " + method, err);
        }
        Class<?> bridgeClass = bridgeLookup.lookupClass();
        bridgeLookup.findStaticSetter(bridgeClass, "TARGET", java.lang.invoke.MethodHandle.class).invoke(nativeHandle);

        Method bridgeMethod = bridgeClass.getDeclaredMethod("invoke", method.getParameterTypes());
        redirectMethod(method, bridgeMethod);
    }

    private static byte[] generateNativeBridgeBytes(String bridgeName, java.lang.invoke.MethodType methodType) {
        final String internalName = "java/lang/invoke/" + bridgeName.replace('.', '/');
        final java.lang.constant.ClassDesc cdClass = java.lang.constant.ClassDesc.ofInternalName(internalName);
        final java.lang.constant.ClassDesc cdMH = java.lang.constant.ClassDesc.of("java.lang.invoke.MethodHandle");
        final java.lang.constant.ClassDesc cdStable = java.lang.constant.ClassDesc.of("jdk.internal.vm.annotation.Stable");
        final java.lang.constant.ClassDesc cdForceInline = java.lang.constant.ClassDesc.of("jdk.internal.vm.annotation.ForceInline");

        final Class<?>[] params = methodType.parameterArray();
        final java.lang.constant.ClassDesc[] paramDescs = new java.lang.constant.ClassDesc[params.length];
        for (int i = 0; i < params.length; i++) paramDescs[i] = descOf(params[i]);
        final java.lang.constant.ClassDesc retDesc = descOf(methodType.returnType());
        final java.lang.constant.MethodTypeDesc invokeDesc = java.lang.constant.MethodTypeDesc.of(retDesc, paramDescs);

        return java.lang.classfile.ClassFile.of().build(cdClass, clb -> {
            clb.withFlags(java.lang.reflect.AccessFlag.PUBLIC, java.lang.reflect.AccessFlag.FINAL, java.lang.reflect.AccessFlag.SYNTHETIC);
            clb.withField("TARGET", cdMH, fb -> fb.withFlags(java.lang.reflect.AccessFlag.STATIC)
                    .with(java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute.of(
                            java.lang.classfile.Annotation.of(cdStable))));
            clb.withMethod("invoke", invokeDesc, java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_STATIC, mb -> {
                mb.with(java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute.of(
                        java.lang.classfile.Annotation.of(cdForceInline)));
                mb.withCode(cb -> {
                    cb.getstatic(cdClass, "TARGET", cdMH);
                    int slot = 0;
                    for (Class<?> p : params) {
                        slot = loadArg(cb, p, slot);
                    }
                    cb.invokevirtual(cdMH, "invokeExact", invokeDesc);
                    returnInsn(cb, methodType.returnType());
                });
            });
        });
    }

    private static java.lang.constant.ClassDesc descOf(Class<?> c) {
        if (c == void.class) return java.lang.constant.ConstantDescs.CD_void;
        if (c == boolean.class) return java.lang.constant.ConstantDescs.CD_boolean;
        if (c == byte.class) return java.lang.constant.ConstantDescs.CD_byte;
        if (c == char.class) return java.lang.constant.ConstantDescs.CD_char;
        if (c == short.class) return java.lang.constant.ConstantDescs.CD_short;
        if (c == int.class) return java.lang.constant.ConstantDescs.CD_int;
        if (c == long.class) return java.lang.constant.ConstantDescs.CD_long;
        if (c == float.class) return java.lang.constant.ConstantDescs.CD_float;
        if (c == double.class) return java.lang.constant.ConstantDescs.CD_double;
        if (c.isArray()) return java.lang.constant.ClassDesc.ofDescriptor(c.descriptorString());
        return java.lang.constant.ClassDesc.of(c.getName());
    }

    private static int loadArg(java.lang.classfile.CodeBuilder cb, Class<?> p, int slot) {
        if (p == int.class || p == boolean.class || p == byte.class || p == short.class || p == char.class) {
            cb.iload(slot); return slot + 1;
        } else if (p == long.class) {
            cb.lload(slot); return slot + 2;
        } else if (p == float.class) {
            cb.fload(slot); return slot + 1;
        } else if (p == double.class) {
            cb.dload(slot); return slot + 2;
        } else {
            cb.aload(slot); return slot + 1;
        }
    }

    private static void returnInsn(java.lang.classfile.CodeBuilder cb, Class<?> r) {
        if (r == void.class) cb.return_();
        else if (r == int.class || r == boolean.class || r == byte.class || r == short.class || r == char.class) cb.ireturn();
        else if (r == long.class) cb.lreturn();
        else if (r == float.class) cb.freturn();
        else if (r == double.class) cb.dreturn();
        else cb.areturn();
    }

    private static HotSpotMetaspace.MethodFlagsResolution resolveMethodFlags(
            long methodConstMethodOffset,
            long constMethodConstantsOffset,
            long constMethodNameIndexOffset,
            long constMethodSignatureIndexOffset,
            long constantPoolSize,
            long constantPoolLengthOffset,
            long constantPoolTagsOffset,
            long klassNameOffset,
            long symbolLengthOffset,
            long symbolBodyOffset,
            long instanceKlassMethodsOffset,
            long arrayLengthOffset,
            long arrayDataOffset,
            int klassOffsetInClass,
            long narrowKlassBase,
            int narrowKlassShift,
            long narrowKlassRange,
            boolean compactObjectHeaders) {

        // MethodFlags::_status is a u4 (see oops/methodFlags.hpp). Its field is
        // Method::_flags (MethodFlags) which sits after _access_flags (u2) and before
        // _intrinsic_id (u2) in oops/method.hpp. vmStructs.cpp does not export
        // Method::_flags / MethodFlags::_status / MethodFlags::_misc_* on JDK 25+,
        // so we must discover offset/masks.
        // JDK 25/26/27 source: force_inline=1<<11, dont_inline=1<<12.
        // JDK 29+/master source from gitHub: force_inline=1<<12, dont_inline=1<<13 (is_not_c1_osr_compilable inserted).
        int forceMask = (int) firstPresentConstant(
                "MethodFlags::_misc_force_inline",
                "MethodFlags::_force_inline",
                "MethodFlags::_forceInline");
        int dontMask = (int) firstPresentConstant(
                "MethodFlags::_misc_dont_inline",
                "MethodFlags::_dont_inline",
                "MethodFlags::_dontInline");

        long offset = -1;
        int size = 0;
        try {
            long methodFlagsOffset = HotSpotVmStructs.fieldOffset("Method", "_flags");
            long statusOffset = 0L;
            try {
                statusOffset = HotSpotVmStructs.fieldOffset("MethodFlags", "_status");
            } catch (Throwable ignored) {
            }
            offset = combineMethodFlagsOffset(methodFlagsOffset, statusOffset);
            size = methodFlagsStatusSize();
        } catch (Throwable ignored) {
            // compute from known fields below
        }

        if (offset < 0) {
            // Method layout (method.hpp): ... _access_flags(u2), _flags(MethodFlags u4), _intrinsic_id(u2), ...
            // When VMStructs doesn't export Method::_flags, derive it exactly from neighboring fields.
            long fromAccessFlags = -1;
            long fromIntrinsicId = -1;
            try {
                long af = HotSpotVmStructs.fieldOffset("Method", "_access_flags");
                if (af >= 0) fromAccessFlags = alignUp(af + 2L, 4L);
            } catch (Throwable ignored) {
            }
            try {
                long iid = HotSpotVmStructs.fieldOffset("Method", "_intrinsic_id");
                if (iid >= 0) fromIntrinsicId = iid - 4L;
            } catch (Throwable ignored) {
            }
            if (fromIntrinsicId >= 0) {
                offset = fromIntrinsicId;
            } else if (fromAccessFlags >= 0) {
                offset = fromAccessFlags;
            }
            if (offset >= 0) {
                size = methodFlagsStatusSize();
            }
        }

        if (offset >= 0 && forceMask == 0) {
            size = (size > 0) ? size : methodFlagsStatusSize();
            // Lightweight mask check: Objects.requireNonNull is @ForceInline on JDK 25+,
            // Integer.parseInt(String) is not. Both are safe to resolve (no CDS probe tricks).
            try {
                boolean validProbe = isForceInlineAnnotated("java.util.Objects", "requireNonNull", "(Ljava/lang/Object;)Ljava/lang/Object;")
                        && !isForceInlineAnnotated("java.lang.Integer", "parseInt", "(Ljava/lang/String;)I");
                long intrinsicIdOff = resolveFieldOffsetOrNeg("Method", "_intrinsic_id");
                long requireNonNull = validProbe ? findMethodRawByName(
                        "java.util.Objects", "requireNonNull", "(Ljava/lang/Object;)Ljava/lang/Object;",
                        klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                        klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                        instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                        methodConstMethodOffset, constMethodConstantsOffset,
                        constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                        constantPoolLengthOffset, constantPoolTagsOffset) : 0L;
                long parseInt = validProbe ? findMethodRawByName(
                        "java.lang.Integer", "parseInt", "(Ljava/lang/String;)I",
                        klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                        klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                        instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                        methodConstMethodOffset, constMethodConstantsOffset,
                        constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                        constantPoolLengthOffset, constantPoolTagsOffset) : 0L;
                boolean nonIntrinsic = requireNonNull != 0L && parseInt != 0L
                        && (intrinsicIdOff < 0
                        || ((Unsafe.getShort(requireNonNull + intrinsicIdOff) & 0xFFFF) == 0
                        && (Unsafe.getShort(parseInt + intrinsicIdOff) & 0xFFFF) == 0));
                if (nonIntrinsic) {
                    int fi = readFlagValue(requireNonNull + offset, size);
                    int pi = readFlagValue(parseInt + offset, size);
                    int diff = fi & ~pi;
                    if ((diff & (1 << 11)) != 0 && (diff & (1 << 12)) == 0) {
                        forceMask = 1 << 11; // JDK 25-28
                    } else if ((diff & (1 << 12)) != 0 && (diff & (1 << 11)) == 0) {
                        forceMask = 1 << 12; // JDK 29+
                    } else {
                        // Fallback: prefer known plausible bits from the diff.
                        int plausible = diff & ((1 << 11) | (1 << 12));
                        if (Integer.bitCount(plausible) == 1) {
                            forceMask = plausible;
                        }
                    }
                    if (forceMask != 0 && dontMask == 0) {
                        // JDK 25+: dont_inline is adjacent to force_inline.
                        dontMask = forceMask << 1;
                    }
                }
            } catch (Throwable ignored) {
            }

            if (forceMask == 0) {
                // Last-resort fallback for unusual layouts.
                int[] masks = scanForForceInlineMask(klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                        klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                        instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                        methodConstMethodOffset, constMethodConstantsOffset,
                        constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                        constantPoolLengthOffset, constantPoolTagsOffset,
                        offset, size);
                if (masks == null || masks.length < 3 || masks[0] == 0) {
                    return new HotSpotMetaspace.MethodFlagsResolution(-1L, 0, 0, 0);
                }
                forceMask = masks[0];
                dontMask = masks[1];
                size = masks[2] > 0 ? masks[2] : size;
                if (dontMask == 0) {
                    return new HotSpotMetaspace.MethodFlagsResolution(-1L, 0, 0, 0);
                }
            }
        }

        if (offset >= 0 && forceMask != 0 && dontMask == 0) {
            size = (size > 0) ? size : methodFlagsStatusSize();
            try {
                long intrinsicIdOff = resolveFieldOffsetOrNeg("Method", "_intrinsic_id");
                long[] plain = findPlainProbePair(klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                        klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                        instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                        methodConstMethodOffset, constMethodConstantsOffset,
                        constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                        constantPoolLengthOffset, constantPoolTagsOffset);
                long dontM = findDontInlineProbe(klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                        klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                        instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                        methodConstMethodOffset, constMethodConstantsOffset,
                        constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                        constantPoolLengthOffset, constantPoolTagsOffset);
                if (plain != null && dontM != 0L
                        && (intrinsicIdOff < 0
                        || ((Unsafe.getShort(plain[0] + intrinsicIdOff) & 0xFFFF) == 0
                        && (Unsafe.getShort(dontM + intrinsicIdOff) & 0xFFFF) == 0))
                        && isReadableBytes(plain[0] + offset, size)
                        && isReadableBytes(dontM + offset, size)) {
                    int p1 = readFlagValue(plain[0] + offset, size);
                    int dv = readFlagValue(dontM + offset, size);
                    int diff = dv & ~p1 & ~forceMask;
                    if (Integer.bitCount(diff) == 1) {
                        dontMask = diff;
                    }
                }
            } catch (Throwable ignored) {
            }
            if (dontMask == 0 && Integer.bitCount(forceMask) == 1) {
                dontMask = forceMask << 1;
            }
        }

        if (offset < 0) {
            // Last resort for unusual runtimes where neither _flags nor _access_flags/_intrinsic_id
            // were exported. Keep the old scan as a fallback.
            HotSpotMetaspace.MethodFlagsResolution scanned = scanForFlagsOffsetAndMask(
                    klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                    klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                    instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                    methodConstMethodOffset, constMethodConstantsOffset,
                    constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                    constantPoolLengthOffset, constantPoolTagsOffset,
                    forceMask, dontMask);
            if (scanned != null) return scanned;
        }

        if (offset < 0 || forceMask == 0 || dontMask == 0 || size <= 0) {
            return new HotSpotMetaspace.MethodFlagsResolution(-1L, 0, 0, 0);
        }

        return new HotSpotMetaspace.MethodFlagsResolution(offset, forceMask, dontMask, size > 0 ? size : methodFlagsStatusSize());
    }

    private static int methodFlagsStatusSize() {
        // MethodFlags::_status is declared as u4 in oops/methodFlags.hpp on JDK 25+
        try {
            long ts = HotSpotVmStructs.typeSize("MethodFlags");
            if (ts == 1 || ts == 2 || ts == 4) return (int) ts;
        } catch (Throwable ignored) {
        }
        return 4;
    }

    private static long firstPresentConstant(String... names) {
        for (String name : names) {
            OptionalLong v = HotSpotVmStructs.vmIntConstant(name);
            if (v.isPresent()) return v.getAsLong();
        }
        return 0L;
    }

    private static int[] scanForForceInlineMask(
            int klassOffsetInClass, long narrowKlassBase, int narrowKlassShift, long narrowKlassRange, boolean compactObjectHeaders,
            long klassNameOffset, long symbolLengthOffset, long symbolBodyOffset,
            long instanceKlassMethodsOffset, long arrayLengthOffset, long arrayDataOffset,
            long methodConstMethodOffset, long constMethodConstantsOffset,
            long constMethodNameIndexOffset, long constMethodSignatureIndexOffset, long constantPoolSize,
            long constantPoolLengthOffset, long constantPoolTagsOffset,
            long offset, int size) {
        try {
            long[] force = findAnyForceInlineProbePair(klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                    klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                    instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                    methodConstMethodOffset, constMethodConstantsOffset,
                    constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                    constantPoolLengthOffset, constantPoolTagsOffset);
            long[] plain = findPlainProbePair(klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                    klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                    instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                    methodConstMethodOffset, constMethodConstantsOffset,
                    constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                    constantPoolLengthOffset, constantPoolTagsOffset);
            if (force == null || plain == null) return new int[]{0, 0, size};
            long intrinsicIdOff = resolveFieldOffsetOrNeg("Method", "_intrinsic_id");
            if (intrinsicIdOff >= 0) {
                if ((Unsafe.getShort(force[0] + intrinsicIdOff) & 0xFFFF) != 0) return new int[]{0, 0, size};
                if ((Unsafe.getShort(force[1] + intrinsicIdOff) & 0xFFFF) != 0) return new int[]{0, 0, size};
                if ((Unsafe.getShort(plain[0] + intrinsicIdOff) & 0xFFFF) != 0) return new int[]{0, 0, size};
                if ((Unsafe.getShort(plain[1] + intrinsicIdOff) & 0xFFFF) != 0) return new int[]{0, 0, size};
            }
            int f1 = readFlagValue(force[0] + offset, size);
            int f2 = readFlagValue(force[1] + offset, size);
            int p1 = readFlagValue(plain[0] + offset, size);
            int p2 = readFlagValue(plain[1] + offset, size);
            int forceMask = (f1 & ~p1) & (f2 & ~p2);
            if (Integer.bitCount(forceMask) != 1) {
                int plausible = forceMask & ((1 << 11) | (1 << 12));
                if (Integer.bitCount(plausible) == 1) forceMask = plausible;
                else return new int[]{0, 0, size};
            }
            int dontMask = 0;
            long dontM = findDontInlineProbe(klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                    klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                    instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                    methodConstMethodOffset, constMethodConstantsOffset,
                    constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                    constantPoolLengthOffset, constantPoolTagsOffset);
            if (dontM != 0L) {
                int dv = readFlagValue(dontM + offset, size);
                int diff = dv & ~p1 & ~forceMask;
                if (Integer.bitCount(diff) == 1) dontMask = diff;
            }
            if (dontMask == 0 && Integer.bitCount(forceMask) == 1) {
                dontMask = forceMask << 1;
            }
            if (dontMask == 0) {
                return new int[]{0, 0, size};
            }
            return new int[]{forceMask, dontMask, size};
        } catch (Throwable t) {
            return new int[]{0, 0, size};
        }
    }

    private static HotSpotMetaspace.MethodFlagsResolution scanForFlagsOffsetAndMask(
            int klassOffsetInClass, long narrowKlassBase, int narrowKlassShift, long narrowKlassRange, boolean compactObjectHeaders,
            long klassNameOffset, long symbolLengthOffset, long symbolBodyOffset,
            long instanceKlassMethodsOffset, long arrayLengthOffset, long arrayDataOffset,
            long methodConstMethodOffset, long constMethodConstantsOffset,
            long constMethodNameIndexOffset, long constMethodSignatureIndexOffset, long constantPoolSize,
            long constantPoolLengthOffset, long constantPoolTagsOffset,
            int knownForceMask, int knownDontMask) {
        try {
            long[] plain = findPlainProbePair(klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                    klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                    instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                    methodConstMethodOffset, constMethodConstantsOffset,
                    constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                    constantPoolLengthOffset, constantPoolTagsOffset);
            if (plain == null) return null;

            long intrinsicIdOff = resolveFieldOffsetOrNeg("Method", "_intrinsic_id");
            long methodSize = 96;
            try { methodSize = HotSpotVmStructs.typeSize("Method"); } catch (Throwable ignored) {}
            if (methodSize <= 0 || methodSize > 4096) methodSize = 96;

            long accessFlagsOff = resolveFieldOffsetOrNeg("Method", "_access_flags");
            long vtableIndexOff = resolveFieldOffsetOrNeg("Method", "_vtable_index");

            // Constrain scan to the true MethodFlags location: after _access_flags (u2) and before _intrinsic_id (u2).
            // Method layout (method.hpp): ... _vtable_index(int), _access_flags(u2), _flags(MethodFlags u4), _intrinsic_id(u2), ...
            long scanStart = 16;
            long scanEnd = methodSize;
            if (accessFlagsOff >= 0) {
                scanStart = Math.max(scanStart, accessFlagsOff + 2);
            }
            if (intrinsicIdOff >= 0) {
                scanEnd = Math.min(scanEnd, intrinsicIdOff);
            }
            if (scanEnd - scanStart < 2) {
                // Fallback to full scan if our layout assumptions don't hold.
                scanStart = 16;
                scanEnd = methodSize;
            }

            long[] pointerFields = new long[] {
                    methodConstMethodOffset,
                    resolveFieldOffsetOrNeg("Method", "_method_data"),
                    resolveFieldOffsetOrNeg("Method", "_method_counters"),
                    resolveFieldOffsetOrNeg("Method", "_adapter"),
                    resolveFieldOffsetOrNeg("Method", "_code"),
                    resolveFieldOffsetOrNeg("Method", "_from_compiled_entry"),
                    resolveFieldOffsetOrNeg("Method", "_from_compiled_value_ro_entry"),
                    resolveFieldOffsetOrNeg("Method", "_from_compiled_value_entry"),
                    resolveFieldOffsetOrNeg("Method", "_from_interpreted_entry"),
                    resolveFieldOffsetOrNeg("Method", "_i2i_entry")
            };

            // Try multiple probe pairs. Only accept pairs where both methods are actually
            // annotated @ForceInline to avoid false positives from unrelated runtime status bits
            String[][] forceCandidates = new String[][]{
                    // JDK 25+ stable @ForceInline methods in java.util.Objects (not intrinsic).
                    {"java.util.Objects", "requireNonNull", "(Ljava/lang/Object;)Ljava/lang/Object;",
                            "java.util.Objects", "checkIndex", "(II)I"},
                    {"java.util.Objects", "requireNonNull", "(Ljava/lang/Object;)Ljava/lang/Object;",
                            "java.util.Objects", "requireNonNull", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;"},
                    {"java.lang.Short", "toUnsignedInt", "(S)I", "java.lang.Byte", "toUnsignedInt", "(B)I"},
                    {"java.lang.String", "checkIndex", "(II)I", "java.lang.String", "checkOffset", "(II)I"},
                    {"java.lang.StringCoding", "hasNegatives", "([BII)Z", "java.lang.StringCoding", "implEncodeAsciiArray", "([CI[BII)I"},
            };

            for (String[] c : forceCandidates) {
                if (!isForceInlineAnnotated(c[0], c[1], c[2]) || !isForceInlineAnnotated(c[3], c[4], c[5])) {
                    continue;
                }
                long inlineM1 = findMethodRawByName(c[0], c[1], c[2],
                        klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                        klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                        instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                        methodConstMethodOffset, constMethodConstantsOffset,
                        constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                        constantPoolLengthOffset, constantPoolTagsOffset);
                long inlineM2 = findMethodRawByName(c[3], c[4], c[5],
                        klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                        klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                        instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                        methodConstMethodOffset, constMethodConstantsOffset,
                        constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                        constantPoolLengthOffset, constantPoolTagsOffset);
                if (inlineM1 == 0L || inlineM2 == 0L || inlineM1 == inlineM2) continue;

                // Probe methods must be non-intrinsic so that we don't mistake _intrinsic_id for MethodFlags.
                if (intrinsicIdOff >= 0) {
                    if ((Unsafe.getShort(inlineM1 + intrinsicIdOff) & 0xFFFF) != 0) continue;
                    if ((Unsafe.getShort(inlineM2 + intrinsicIdOff) & 0xFFFF) != 0) continue;
                }
                long plainM1 = plain[0];
                long plainM2 = plain[1];
                if (intrinsicIdOff >= 0) {
                    if ((Unsafe.getShort(plainM1 + intrinsicIdOff) & 0xFFFF) != 0) continue;
                    if ((Unsafe.getShort(plainM2 + intrinsicIdOff) & 0xFFFF) != 0) continue;
                }

                // Prefer u4 over u2.
                for (int size : new int[]{4, 2}) {
                    long align = (size == 4) ? 4 : 2;
                    long start = alignUp(scanStart, align);
                    for (long off = start; off + size <= scanEnd; off += align) {
                        if (overlaps(off, size, intrinsicIdOff, 2)) continue;
                        if (overlaps(off, size, accessFlagsOff, 2)) continue;
                        if (overlaps(off, size, vtableIndexOff, 4)) continue;
                        boolean skip = false;
                        for (long pf : pointerFields) {
                            if (pf >= 0 && overlaps(off, size, pf, Unsafe.ADDRESS_SIZE)) {
                                skip = true;
                                break;
                            }
                        }
                        if (skip) continue;

                        int inlineVal1 = readFlagValue(inlineM1 + off, size);
                        int inlineVal2 = readFlagValue(inlineM2 + off, size);
                        int plainVal1 = readFlagValue(plainM1 + off, size);
                        int plainVal2 = readFlagValue(plainM2 + off, size);
                        int commonDiff = (inlineVal1 & ~plainVal1) & (inlineVal2 & ~plainVal2);
                        if (commonDiff == 0) continue;
                        // MethodFlags is a small bitfield so , reject obviously unrelated words.
                        // JDK 25 uses up to bit 15 (on_stack_flag=0x8000) , github master uses up to bit 19.
                        int maxExpected = (size == 2) ? 0xFFFF : 0x00FFFFFF;
                        if (unsignedGt(inlineVal1, maxExpected) || unsignedGt(inlineVal2, maxExpected)
                                || unsignedGt(plainVal1, maxExpected) || unsignedGt(plainVal2, maxExpected)) continue;

                        int forceMask = knownForceMask;
                        if (forceMask != 0) {
                            if ((commonDiff & forceMask) != forceMask) continue;
                        } else {
                            if (Integer.bitCount(commonDiff) == 1) {
                                forceMask = commonDiff;
                            } else {
                                // Runtime status bits may also differ.
                                // Prefer known force_inline positions: JDK 25/26/27 = 1<<11, JDK 29+/ github master = 1<<12.
                                int plausible = commonDiff & ((1 << 11) | (1 << 12));
                                if (Integer.bitCount(plausible) == 1) {
                                    forceMask = plausible;
                                } else {
                                    continue;
                                }
                            }
                        }

                        int dontMask = knownDontMask;
                        if (dontMask == 0) {
                            dontMask = (int) firstPresentConstant(
                                    "MethodFlags::_misc_dont_inline",
                                    "MethodFlags::_dont_inline",
                                    "MethodFlags::_dontInline");
                        }
                        if (dontMask == 0) {
                            long dontM = findDontInlineProbe(klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                                    klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                                    instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                                    methodConstMethodOffset, constMethodConstantsOffset,
                                    constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                                    constantPoolLengthOffset, constantPoolTagsOffset);
                            if (dontM != 0L && (intrinsicIdOff < 0 || (Unsafe.getShort(dontM + intrinsicIdOff) & 0xFFFF) == 0)) {
                                int dontVal = readFlagValue(dontM + off, size);
                                int diff = dontVal & ~plainVal1 & ~forceMask;
                                if (Integer.bitCount(diff) == 1) dontMask = diff;
                            }
                        }
                        // JDK 24+: dont_inline is adjacent to force_inline (JDK 24-27: 1<<11/1<<12, JDK 29+/github master: 1<<12/1<<13).
                        if (dontMask == 0 && Integer.bitCount(forceMask) == 1) {
                            dontMask = forceMask << 1;
                        }
                        return new HotSpotMetaspace.MethodFlagsResolution(off, forceMask, dontMask, size);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean unsignedGt(int value, int max) {
        return Integer.compareUnsigned(value, max) > 0;
    }

    private static long alignUp(long value, long align) {
        return ((value + align - 1) / align) * align;
    }

    private static long[] findAnyForceInlineProbePair(
            int klassOffsetInClass, long narrowKlassBase, int narrowKlassShift, long narrowKlassRange, boolean compactObjectHeaders,
            long klassNameOffset, long symbolLengthOffset, long symbolBodyOffset,
            long instanceKlassMethodsOffset, long arrayLengthOffset, long arrayDataOffset,
            long methodConstMethodOffset, long constMethodConstantsOffset,
            long constMethodNameIndexOffset, long constMethodSignatureIndexOffset, long constantPoolSize,
            long constantPoolLengthOffset, long constantPoolTagsOffset) {
        // Probe pairs: two non-intrinsic @ForceInline JDK methods. Different JDK versions
        // annotate different methods so try several stable candidates.
        String[][] candidates = new String[][]{
                // JDK 25+ stable @ForceInline methods in java.util.Objects
                {"java.util.Objects", "requireNonNull", "(Ljava/lang/Object;)Ljava/lang/Object;",
                        "java.util.Objects", "checkIndex", "(II)I"},
                {"java.util.Objects", "requireNonNull", "(Ljava/lang/Object;)Ljava/lang/Object;",
                        "java.util.Objects", "requireNonNull", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;"},
                // examples that are valid on some JDK builds but not @ForceInline on JDK 25).
                {"java.lang.Short", "toUnsignedInt", "(S)I", "java.lang.Byte", "toUnsignedInt", "(B)I"},
                // JDK 25+ @ForceInline in String
                {"java.lang.String", "checkIndex", "(II)I",
                        "java.lang.String", "checkOffset", "(II)I"},
        };
        for (String[] c : candidates) {
            if (!isForceInlineAnnotated(c[0], c[1], c[2]) || !isForceInlineAnnotated(c[3], c[4], c[5])) {
                continue;
            }
            long m1 = findMethodRawByName(c[0], c[1], c[2],
                    klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                    klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                    instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                    methodConstMethodOffset, constMethodConstantsOffset,
                    constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                    constantPoolLengthOffset, constantPoolTagsOffset);
            long m2 = findMethodRawByName(c[3], c[4], c[5],
                    klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                    klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                    instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                    methodConstMethodOffset, constMethodConstantsOffset,
                    constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                    constantPoolLengthOffset, constantPoolTagsOffset);
            if (m1 != 0L && m2 != 0L && m1 != m2) return new long[]{m1, m2};
        }
        return null;
    }

    private static long[] findPlainProbePair(
            int klassOffsetInClass, long narrowKlassBase, int narrowKlassShift, long narrowKlassRange, boolean compactObjectHeaders,
            long klassNameOffset, long symbolLengthOffset, long symbolBodyOffset,
            long instanceKlassMethodsOffset, long arrayLengthOffset, long arrayDataOffset,
            long methodConstMethodOffset, long constMethodConstantsOffset,
            long constMethodNameIndexOffset, long constMethodSignatureIndexOffset, long constantPoolSize,
            long constantPoolLengthOffset, long constantPoolTagsOffset) {
        String[][] candidates = new String[][]{
                {"java.lang.Short", "parseShort", "(Ljava/lang/String;)S", "java.lang.Byte", "parseByte", "(Ljava/lang/String;)B"},
                {"java.lang.Integer", "parseInt", "(Ljava/lang/String;)I", "java.lang.Long", "parseLong", "(Ljava/lang/String;)J"},
        };
        for (String[] c : candidates) {
            long m1 = findMethodRawByName(c[0], c[1], c[2],
                    klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                    klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                    instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                    methodConstMethodOffset, constMethodConstantsOffset,
                    constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                    constantPoolLengthOffset, constantPoolTagsOffset);
            long m2 = findMethodRawByName(c[3], c[4], c[5],
                    klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                    klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                    instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                    methodConstMethodOffset, constMethodConstantsOffset,
                    constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                    constantPoolLengthOffset, constantPoolTagsOffset);
            if (m1 != 0L && m2 != 0L && m1 != m2) return new long[]{m1, m2};
        }
        return null;
    }

    private static long findDontInlineProbe(
            int klassOffsetInClass, long narrowKlassBase, int narrowKlassShift, long narrowKlassRange, boolean compactObjectHeaders,
            long klassNameOffset, long symbolLengthOffset, long symbolBodyOffset,
            long instanceKlassMethodsOffset, long arrayLengthOffset, long arrayDataOffset,
            long methodConstMethodOffset, long constMethodConstantsOffset,
            long constMethodNameIndexOffset, long constMethodSignatureIndexOffset, long constantPoolSize,
            long constantPoolLengthOffset, long constantPoolTagsOffset) {
        String[][] candidates = new String[][]{
                {"java.lang.Throwable", "fillInStackTrace", "(I)Ljava/lang/Throwable;"},
                {"java.lang.Throwable", "fillInStackTrace", "()Ljava/lang/Throwable;"},
        };
        for (String[] c : candidates) {
            long m = findMethodRawByName(c[0], c[1], c[2],
                    klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                    klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                    instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                    methodConstMethodOffset, constMethodConstantsOffset,
                    constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                    constantPoolLengthOffset, constantPoolTagsOffset);
            if (m != 0L) return m;
        }
        return 0L;
    }

    private static long findMethodRawByName(String className, String name, String desc,
            int klassOffsetInClass, long narrowKlassBase, int narrowKlassShift, long narrowKlassRange, boolean compactObjectHeaders,
            long klassNameOffset, long symbolLengthOffset, long symbolBodyOffset,
            long instanceKlassMethodsOffset, long arrayLengthOffset, long arrayDataOffset,
            long methodConstMethodOffset, long constMethodConstantsOffset,
            long constMethodNameIndexOffset, long constMethodSignatureIndexOffset, long constantPoolSize,
            long constantPoolLengthOffset, long constantPoolTagsOffset) {
        try {
            Class<?> declaringClass = Class.forName(className, false, null);
            return findMethodRaw(declaringClass, name, desc,
                    klassOffsetInClass, narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders,
                    klassNameOffset, symbolLengthOffset, symbolBodyOffset,
                    instanceKlassMethodsOffset, arrayLengthOffset, arrayDataOffset,
                    methodConstMethodOffset, constMethodConstantsOffset,
                    constMethodNameIndexOffset, constMethodSignatureIndexOffset, constantPoolSize,
                    constantPoolLengthOffset, constantPoolTagsOffset);
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static boolean isForceInlineAnnotated(String className, String methodName, String desc) {
        try {
            Class<?> declaringClass = Class.forName(className, false, null);
            for (Method m : declaringClass.getDeclaredMethods()) {
                if (!m.getName().equals(methodName)) continue;
                if (!methodDescriptor(m).equals(desc)) continue;
                for (java.lang.annotation.Annotation a : m.getDeclaredAnnotations()) {
                    String n = a.annotationType().getName();
                    if (n.equals("jdk.internal.vm.annotation.ForceInline")
                            || n.endsWith(".ForceInline")) {
                        return true;
                    }
                }
                // Method exists but no visible ForceInline annotation.
                return false;
            }
            // Method not found by reflection , reject the probe candidate
            return false;
        } catch (Throwable t) {
            // Cannot observe annotations , reject the probe candidate
            return false;
        }
    }

    private static boolean overlaps(long off, long size, long fieldOff, long fieldSize) {
        if (fieldOff < 0) return false;
        return off < fieldOff + fieldSize && off + size > fieldOff;
    }

    private static long resolveFieldOffsetOrNeg(String type, String field) {
        try {
            return HotSpotVmStructs.fieldOffset(type, field);
        } catch (Throwable t) {
            return -1L;
        }
    }

    private static long findMethodRaw(Class<?> declaringClass, String name, String desc,
            int klassOffsetInClass, long narrowKlassBase, int narrowKlassShift, long narrowKlassRange, boolean compactObjectHeaders,
            long klassNameOffset, long symbolLengthOffset, long symbolBodyOffset,
            long instanceKlassMethodsOffset, long arrayLengthOffset, long arrayDataOffset,
            long methodConstMethodOffset, long constMethodConstantsOffset,
            long constMethodNameIndexOffset, long constMethodSignatureIndexOffset, long constantPoolSize,
            long constantPoolLengthOffset, long constantPoolTagsOffset) {
        try {
            long klass = 0L;
            for (long candidate : klassCandidates(declaringClass, klassOffsetInClass,
                    narrowKlassBase, narrowKlassShift, narrowKlassRange, compactObjectHeaders)) {
                if (matchesKlassNameRaw(candidate, declaringClass, klassNameOffset, symbolLengthOffset, symbolBodyOffset)) {
                    klass = candidate;
                    break;
                }
            }
            if (klass == 0L) {
                return 0L;
            }
            long methodsArrayAddr = klass + instanceKlassMethodsOffset;
            if (instanceKlassMethodsOffset < 0 || Long.compareUnsigned(methodsArrayAddr, klass) < 0
                    || !isReadableAddress(methodsArrayAddr)) return 0L;
            long methodsArray = Unsafe.getAddress(methodsArrayAddr);
            if (!isReadablePtr(methodsArray)) return 0L;
            long lengthAddr = methodsArray + arrayLengthOffset;
            if (arrayLengthOffset < 0 || Long.compareUnsigned(lengthAddr, methodsArray) < 0
                    || !isReadableBytes(lengthAddr, 4L)) return 0L;
            int length = Unsafe.getInt(lengthAddr);
            if (length < 0 || length > 100000) return 0L;
            long dataBase = methodsArray + arrayDataOffset;
            if (arrayDataOffset < 0 || Long.compareUnsigned(dataBase, methodsArray) < 0) return 0L;
            for (int i = 0; i < length; i++) {
                long methodSlotAddr = dataBase + (long) i * (long) Unsafe.ADDRESS_SIZE;
                if (Long.compareUnsigned(methodSlotAddr, dataBase) < 0 || !isReadableAddress(methodSlotAddr)) continue;
                long methodPtr = Unsafe.getAddress(methodSlotAddr);
                if (!isReadablePtr(methodPtr)) continue;
                long constMethodAddr = methodPtr + methodConstMethodOffset;
                if (methodConstMethodOffset < 0 || Long.compareUnsigned(constMethodAddr, methodPtr) < 0
                        || !isReadableAddress(constMethodAddr)) continue;
                long constMethod = Unsafe.getAddress(constMethodAddr);
                if (!isReadablePtr(constMethod)) continue;
                long cpAddr = constMethod + constMethodConstantsOffset;
                if (constMethodConstantsOffset < 0 || Long.compareUnsigned(cpAddr, constMethod) < 0
                        || !isReadableAddress(cpAddr)) continue;
                long cp = Unsafe.getAddress(cpAddr);
                if (!isReadablePtr(cp)) continue;
                long niAddr = constMethod + constMethodNameIndexOffset;
                if (constMethodNameIndexOffset < 0 || Long.compareUnsigned(niAddr, constMethod) < 0
                        || !isReadableBytes(niAddr, 2L)) continue;
                long siAddr = constMethod + constMethodSignatureIndexOffset;
                if (constMethodSignatureIndexOffset < 0 || Long.compareUnsigned(siAddr, constMethod) < 0
                        || !isReadableBytes(siAddr, 2L)) continue;
                int ni = Unsafe.getChar(niAddr);
                int si = Unsafe.getChar(siAddr);
                String n = readSymbolRaw(cp, ni, constantPoolSize, constantPoolLengthOffset, constantPoolTagsOffset, arrayLengthOffset, symbolLengthOffset, symbolBodyOffset);
                if (!name.equals(n)) continue;
                String s = readSymbolRaw(cp, si, constantPoolSize, constantPoolLengthOffset, constantPoolTagsOffset, arrayLengthOffset, symbolLengthOffset, symbolBodyOffset);
                if (desc.equals(s)) return methodPtr;
            }
        } catch (Throwable ignored) {
        }
        return 0L;
    }

    static long combineMethodFlagsOffset(long methodFlagsOffset, long statusOffset) {
        if (methodFlagsOffset < 0 || statusOffset < 0) {
            return -1L;
        }
        return methodFlagsOffset + statusOffset;
    }

    private static boolean matchesKlassNameRaw(long klass, Class<?> clazz, long klassNameOffset, long symbolLengthOffset, long symbolBodyOffset) {
        if (!isReadablePtr(klass)) return false;
        if (klassNameOffset < 0 || klassNameOffset >= 65536) return false;
        try {
            long nameAddr = klass + klassNameOffset;
            if (Long.compareUnsigned(nameAddr, klass) < 0 || !isReadableAddress(nameAddr)) return false;
            long nameSymbol = Unsafe.getAddress(nameAddr);
            if (!isReadablePtr(nameSymbol)) return false;
            String name = readSymbolRawDirect(nameSymbol, symbolLengthOffset, symbolBodyOffset);
            if (name == null) return false;
            String internal = clazz.getName().replace('.', '/');
            if (name.equals(internal)) return true;
            // Hidden classes: match base name or base + suffix.
            if (clazz.isHidden()) {
                return matchesHiddenClassName(name, internal);
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String readSymbolRaw(long constantPool, int index, long constantPoolSize,
            long constantPoolLengthOffset, long constantPoolTagsOffset, long arrayLengthOffset,
            long symbolLengthOffset, long symbolBodyOffset) {
        if (!isReadablePtr(constantPool) || index <= 0 || index >= 65536) return null;
        if (constantPoolSize < 0) return null;
        if (constantPoolLengthOffset >= 0) {
            long cpLengthAddr = constantPool + constantPoolLengthOffset;
            if (Long.compareUnsigned(cpLengthAddr, constantPool) < 0
                    || !isReadableBytes(cpLengthAddr, 4L)) return null;
            int length = Unsafe.getInt(cpLengthAddr);
            if (length <= 0 || index >= length) return null;
        }
        if (constantPoolTagsOffset >= 0) {
            long tagsArrayPtrAddr = constantPool + constantPoolTagsOffset;
            if (Long.compareUnsigned(tagsArrayPtrAddr, constantPool) < 0
                    || !isReadableAddress(tagsArrayPtrAddr)) return null;
            long tagsArray = Unsafe.getAddress(tagsArrayPtrAddr);
            if (!isReadablePtr(tagsArray)) return null;
            long tagsLenAddr = tagsArray + arrayLengthOffset;
            if (arrayLengthOffset < 0 || Long.compareUnsigned(tagsLenAddr, tagsArray) < 0
                    || !isReadableBytes(tagsLenAddr, 4L)) return null;
            int tagsLen = Unsafe.getInt(tagsLenAddr);
            if (tagsLen < 0 || index >= tagsLen) return null;
            long tagsDataAddr = tagsLenAddr + 4L;
            if (Long.compareUnsigned(tagsDataAddr, tagsLenAddr) < 0) return null;
            long tagAddr = tagsDataAddr + index;
            if (Long.compareUnsigned(tagAddr, tagsDataAddr) < 0 || !isReadableByte(tagAddr)) return null;
            byte tag = Unsafe.getByte(tagAddr);
            if (tag != 1 /* JVM_CONSTANT_Utf8 */) return null;
        }
        long base = constantPool + constantPoolSize;
        if (Long.compareUnsigned(base, constantPool) < 0) return null;
        long slotAddr = base + (long) index * (long) Unsafe.ADDRESS_SIZE;
        if (Long.compareUnsigned(slotAddr, base) < 0 || !isReadableAddress(slotAddr)) return null;
        long symbolAddr = Unsafe.getAddress(slotAddr);
        symbolAddr &= ~1L; // clear CPSlot low tag bit
        if (!isReadablePtr(symbolAddr)) return null;
        return readSymbolRawDirect(symbolAddr, symbolLengthOffset, symbolBodyOffset);
    }

    private static String readSymbolRawDirect(long symbolAddr, long symbolLengthOffset, long symbolBodyOffset) {
        if (!isReadablePtr(symbolAddr)) return null;
        if (symbolLengthOffset < 0 || symbolBodyOffset < 0 || symbolLengthOffset >= 65536 || symbolBodyOffset >= 65536) return null;
        long lenAddr = symbolAddr + symbolLengthOffset;
        long bodyAddr = symbolAddr + symbolBodyOffset;
        if (Long.compareUnsigned(lenAddr, symbolAddr) < 0
                || Long.compareUnsigned(bodyAddr, symbolAddr) < 0) return null;
        if (!isReadableBytes(lenAddr, 2L)
                || !isReadableByte(bodyAddr)) return null;
        int len = Unsafe.getShort(lenAddr) & 0xFFFF;
        if (len < 0 || len > 4096) return null;
        if (len > 0 && !isReadableBytes(bodyAddr, len)) return null;
        byte[] bytes = new byte[len];
        for (int i = 0; i < len; i++) {
            bytes[i] = Unsafe.getByte(bodyAddr + i);
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
