package intrinsic.vector;

import intrinsic.vector.VectorKernelGenerator.ElementType;
import intrinsic.vector.VectorKernelGenerator.IntrinsicEmitter;
import intrinsic.vector.VectorKernelGenerator.KernelKind;
import intrinsic.vector.VectorKernelGenerator.KernelSpec;
import intrinsic.vector.VectorKernelGenerator.Requantizer;
import java.lang.classfile.Annotation;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.FieldBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.MethodBuilder;
import java.lang.classfile.TypeKind;
import java.lang.classfile.attribute.ConstantValueAttribute;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import jdk.internal.vm.annotation.ForceInline;
import jdk.internal.vm.annotation.Stable;

/**
 * 8-lane int vector kernel and VectorSupport emitter for off-heap and heap-backed operations.
 */
public final class IntrinsicInt8 {
    /**
     * The lanes value.
     */
    public static final int LANES = 8;

    private static volatile VectorKernelGenerator.IntrinsicEmitter EMITTER;
    private static volatile Class<?> PAYLOAD_CLASS;
    private static volatile MethodHandle PAYLOAD_CTOR;
    private static volatile MethodHandle PAYLOAD_VEC;

    /**
     * Emitter.
     * @return the result
     */
    public static VectorKernelGenerator.IntrinsicEmitter emitter() {
        return EMITTER;
    }

    @ForceInline
    /**
     * Load heap.
     * @param base the base value
     * @param offset the offset value
     * @return the result
     */
    public static Object loadHeap(Object base, long offset) {
        if (PAYLOAD_CLASS == null) {
            throw new IllegalStateException("Int8 VectorSupport payload unavailable", initError);
        }
        return loadHeapFallback(base, offset, null);
    }

    @ForceInline
    /**
     * Store heap.
     * @param base the base value
     * @param offset the offset value
     * @param value the value value
     */
    public static void storeHeap(Object base, long offset, Object value) {
        if (PAYLOAD_CLASS == null) {
            throw new IllegalStateException("Int8 VectorSupport payload unavailable", initError);
        }
        storeHeapFallback(base, offset, value);
    }

    private static Object loadHeapFallback(Object c, long o, Object s) {
        int[] v = new int[LANES];
        jdk.internal.misc.Unsafe u = jdk.internal.misc.Unsafe.getUnsafe();
        for (int i = 0; i < LANES; i++) {
            v[i] = u.getInt(c, o + (long) i * Integer.BYTES);
        }
        try {
            MethodHandle ctor = PAYLOAD_CTOR;
            if (ctor == null) {
                throw new IllegalStateException("Int8 VectorSupport payload constructor unavailable", initError);
            }
            return ctor.invoke(v);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private static void storeHeapFallback(Object c, long o, Object v) {
        try {
            MethodHandle vecGetter = PAYLOAD_VEC;
            if (vecGetter == null) {
                throw new IllegalStateException("Int8 VectorSupport payload vec accessor unavailable", initError);
            }
            int[] arr = (int[]) vecGetter.invoke(v);
            jdk.internal.misc.Unsafe u = jdk.internal.misc.Unsafe.getUnsafe();
            for (int i = 0; i < LANES; i++) {
                u.putInt(c, o + (long) i * Integer.BYTES, arr[i]);
            }
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }
    /**
     * The default unroll value.
     */
    public static final int DEFAULT_UNROLL = 2;

    private static final String INT8_PAYLOAD_NAME = "jdk.internal.vm.vector.Int8Payload";
    private static final String BYTE8_PAYLOAD_NAME = "jdk.internal.vm.vector.Byte8Payload";
    private static final String MASK_PAYLOAD_NAME = "jdk.internal.vm.vector.Int8MaskPayload";
    private static final String OPS_NAME = "jdk.internal.vm.vector.Int8Ops";
    private static final String LOAD_OP_NAME = "jdk.internal.vm.vector.VectorSupport$LoadOperation";
    private static final String STORE_OP_NAME = "jdk.internal.vm.vector.VectorSupport$StoreVectorOperation";
    private static final String BINARY_OP_NAME = "jdk.internal.vm.vector.VectorSupport$BinaryOperation";
    private static final String REDUCTION_OP_NAME = "jdk.internal.vm.vector.VectorSupport$ReductionOperation";
    private static final String FROM_BITS_OP_NAME = "jdk.internal.vm.vector.VectorSupport$FromBitsCoercedOperation";
    private static final String CONVERT_OP_NAME = "jdk.internal.vm.vector.VectorSupport$VectorConvertOp";
    private static final String COMPARE_OP_NAME = "jdk.internal.vm.vector.VectorSupport$VectorCompareOp";
    private static final String BLEND_OP_NAME = "jdk.internal.vm.vector.VectorSupport$VectorBlendOp";

    private static final ClassDesc CD_OBJECT = ConstantDescs.CD_Object;
    private static final ClassDesc CD_CLASS = ConstantDescs.CD_Class;
    private static final ClassDesc CD_BYTE = ConstantDescs.CD_byte;
    private static final ClassDesc CD_INT = ConstantDescs.CD_int;
    private static final ClassDesc CD_LONG = ConstantDescs.CD_long;
    private static final ClassDesc CD_VOID = ConstantDescs.CD_void;
    private static final ClassDesc CD_BYTE_ARRAY = CD_BYTE.arrayType();
    private static final ClassDesc CD_INT_ARRAY = CD_INT.arrayType();
    private static final ClassDesc CD_BOOL_ARRAY = ConstantDescs.CD_boolean.arrayType();
    private static final ClassDesc CD_BYTE_WRAPPER = ClassDesc.of("java.lang.Byte");
    private static final ClassDesc CD_INT_WRAPPER = ClassDesc.of("java.lang.Integer");
    private static final ClassDesc CD_MATH = ClassDesc.of("java.lang.Math");
    private static final ClassDesc CD_UNSAFE = ClassDesc.of("jdk.internal.misc.Unsafe");
    private static final ClassDesc CD_VS = ClassDesc.of("jdk.internal.vm.vector.VectorSupport");
    private static final ClassDesc CD_VECTOR_PAYLOAD = ClassDesc.of("jdk.internal.vm.vector.VectorSupport$VectorPayload");
    private static final ClassDesc CD_VECTOR = ClassDesc.of("jdk.internal.vm.vector.VectorSupport$Vector");
    private static final ClassDesc CD_VECTOR_MASK = ClassDesc.of("jdk.internal.vm.vector.VectorSupport$VectorMask");
    private static final ClassDesc CD_LOAD_OP = ClassDesc.of(LOAD_OP_NAME);
    private static final ClassDesc CD_STORE_OP = ClassDesc.of(STORE_OP_NAME);
    private static final ClassDesc CD_BINARY_OP = ClassDesc.of(BINARY_OP_NAME);
    private static final ClassDesc CD_REDUCTION_OP = ClassDesc.of(REDUCTION_OP_NAME);
    private static final ClassDesc CD_FROM_BITS_OP = ClassDesc.of(FROM_BITS_OP_NAME);
    private static final ClassDesc CD_CONVERT_OP = ClassDesc.of(CONVERT_OP_NAME);
    private static final ClassDesc CD_COMPARE_OP = ClassDesc.of(COMPARE_OP_NAME);
    private static final ClassDesc CD_BLEND_OP = ClassDesc.of(BLEND_OP_NAME);
    private static final ClassDesc CD_INT8_PAYLOAD = ClassDesc.of(INT8_PAYLOAD_NAME);
    private static final ClassDesc CD_BYTE8_PAYLOAD = ClassDesc.of(BYTE8_PAYLOAD_NAME);
    private static final ClassDesc CD_MASK_PAYLOAD = ClassDesc.of(MASK_PAYLOAD_NAME);
    private static final ClassDesc CD_OPS = ClassDesc.of(OPS_NAME);
    private static final ClassDesc CD_FORCE_INLINE = ClassDesc.of("jdk.internal.vm.annotation.ForceInline");
    private static final ClassDesc CD_STABLE = ClassDesc.of("jdk.internal.vm.annotation.Stable");
    private static final ClassDesc CD_LAMBDA_METAFACTORY = ClassDesc.of("java.lang.invoke.LambdaMetafactory");

    private static final MethodTypeDesc MTD_VOID = MethodTypeDesc.of(CD_VOID);
    private static final MethodTypeDesc MTD_GET_UNSAFE = MethodTypeDesc.of(CD_UNSAFE);
    private static final MethodTypeDesc MTD_UNSAFE_GET_BYTE = MethodTypeDesc.of(CD_BYTE, CD_OBJECT, CD_LONG);
    private static final MethodTypeDesc MTD_UNSAFE_GET_INT_UNALIGNED = MethodTypeDesc.of(CD_INT, CD_OBJECT, CD_LONG);
    private static final MethodTypeDesc MTD_UNSAFE_PUT_INT_UNALIGNED = MethodTypeDesc.of(CD_VOID, CD_OBJECT, CD_LONG, CD_INT);
    private static final MethodTypeDesc MTD_VECTOR_CTOR = MethodTypeDesc.of(CD_VOID, CD_OBJECT);
    private static final MethodTypeDesc MTD_INT_PAYLOAD_CTOR = MethodTypeDesc.of(CD_VOID, CD_INT_ARRAY);
    private static final MethodTypeDesc MTD_INT_PAYLOAD_VEC = MethodTypeDesc.of(CD_INT_ARRAY);
    private static final MethodTypeDesc MTD_BYTE_PAYLOAD_CTOR = MethodTypeDesc.of(CD_VOID, CD_BYTE_ARRAY);
    private static final MethodTypeDesc MTD_BYTE_PAYLOAD_VEC = MethodTypeDesc.of(CD_BYTE_ARRAY);
    private static final MethodTypeDesc MTD_MASK_PAYLOAD_CTOR = MethodTypeDesc.of(CD_VOID, CD_BOOL_ARRAY);
    private static final MethodTypeDesc MTD_MASK_PAYLOAD_ARR = MethodTypeDesc.of(CD_BOOL_ARRAY);
    private static final MethodTypeDesc MTD_STORE_IMPL = MethodTypeDesc.of(CD_VOID, CD_LONG, CD_INT, CD_OBJECT);
    private static final MethodTypeDesc MTD_MATH_MIN_I = MethodTypeDesc.of(CD_INT, CD_INT, CD_INT);
    private static final MethodTypeDesc MTD_MATH_MAX_I = MethodTypeDesc.of(CD_INT, CD_INT, CD_INT);

    private static final DirectMethodHandleDesc BSM_METAFACTORY = MethodHandleDesc.ofMethod(
            DirectMethodHandleDesc.Kind.STATIC,
            CD_LAMBDA_METAFACTORY,
            "metafactory",
            MethodTypeDesc.of(
                    ConstantDescs.CD_CallSite,
                    ConstantDescs.CD_MethodHandles_Lookup,
                    ConstantDescs.CD_String,
                    ConstantDescs.CD_MethodType,
                    ConstantDescs.CD_MethodType,
                    ConstantDescs.CD_MethodHandle,
                    ConstantDescs.CD_MethodType));

    private static final int OP_ADD = 0;
    private static final int OP_SUB = 1;
    private static final int OP_MUL = 2;
    private static final int OP_MIN = 3;
    private static final int OP_MAX = 4;
    private static final int OP_AND = 5;
    private static final int OP_OR = 6;
    private static final int OP_XOR = 7;

    @Stable private static final MethodHandle DOT_I8_I8;
    @Stable private static final MethodHandle DOT_U8_U8;
    @Stable private static final MethodHandle DOT_U8_I8;
    @Stable private static final MethodHandle SUM_I32;
    @Stable private static final MethodHandle MIN_I32;
    @Stable private static final MethodHandle MAX_I32;
    @Stable private static final MethodHandle ADD_I32_LOOP;
    @Stable private static final MethodHandle SUB_I32_LOOP;
    @Stable private static final MethodHandle MUL_I32_LOOP;
    private static final boolean AVAILABLE;
    private static final boolean COERCED_REDUCTION_AVAILABLE;
    private static final Throwable initError;

    static {
        MethodHandle dotI8I8 = null;
        MethodHandle dotU8U8 = null;
        MethodHandle dotU8I8 = null;
        MethodHandle sumI32 = null;
        MethodHandle minI32 = null;
        MethodHandle maxI32 = null;
        MethodHandle addI32 = null;
        MethodHandle subI32 = null;
        MethodHandle mulI32 = null;
        boolean available = false;
        boolean coercedReduction = false;
        Throwable error = null;
        try {
            ClassLoader cl = IntrinsicInt8.class.getClassLoader();
            if (cl != null) {
                Class.forName("intrinsic.Intrinsic", true, cl).getMethod("initialize").invoke(null);
            }
            Field implField = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
            MethodHandles.Lookup implLookup = (MethodHandles.Lookup) intrinsic.internal.misc.Unsafe.getReferenceVolatile(
                    intrinsic.internal.misc.Unsafe.staticFieldBase(implField),
                    intrinsic.internal.misc.Unsafe.staticFieldOffset(implField));
            Class<?> vectorSupport = Class.forName("jdk.internal.vm.vector.VectorSupport", false, null);
            MethodHandles.Lookup vsLookup = implLookup.in(vectorSupport);

            int opAdd = staticInt(vectorSupport, "VECTOR_OP_ADD");
            int opSub = staticIntOrDefault(vectorSupport, "VECTOR_OP_SUB", -1);
            int opMul = staticInt(vectorSupport, "VECTOR_OP_MUL");
            int opMin = staticIntOrDefault(vectorSupport, "VECTOR_OP_MIN", -1);
            int opMax = staticIntOrDefault(vectorSupport, "VECTOR_OP_MAX", -1);
            int opAnd = staticIntOrDefault(vectorSupport, "VECTOR_OP_AND", -1);
            int opOr = staticIntOrDefault(vectorSupport, "VECTOR_OP_OR", -1);
            int opXor = staticIntOrDefault(vectorSupport, "VECTOR_OP_XOR", -1);
            int opCast = staticIntOrDefault(vectorSupport, "VECTOR_OP_CAST", -1);
            int opUcast = staticIntOrDefault(vectorSupport, "VECTOR_OP_UCAST", -1);
            int modeBroadcast = staticIntOrDefault(vectorSupport, "MODE_BROADCAST", -1);

            MethodTypeDesc loadDesc = findLoadDescriptor(vectorSupport);
            MethodTypeDesc storeDesc = findStoreDescriptor(vectorSupport);
            MethodTypeDesc binaryDesc = findBinaryDescriptor(vectorSupport);
            MethodTypeDesc loadSam = findLoadSam();
            MethodTypeDesc storeSam = findStoreSam();
            MethodTypeDesc binarySam = findBinarySam();

            MethodTypeDesc reductionDesc = null;
            MethodTypeDesc reductionSam = null;
            try {
                reductionDesc = findReductionDescriptor(vectorSupport);
                reductionSam = findReductionSam();
                coercedReduction = true;
            } catch (Throwable ignored) {
                coercedReduction = false;
            }

            MethodTypeDesc fromBitsDesc = null;
            MethodTypeDesc fromBitsSam = null;
            if (modeBroadcast >= 0) {
                try {
                    fromBitsDesc = findFromBitsDescriptor(vectorSupport);
                    fromBitsSam = findFromBitsSam();
                } catch (Throwable ignored) {
                    fromBitsDesc = null;
                    fromBitsSam = null;
                }
            }

            MethodTypeDesc convertDesc = null;
            MethodTypeDesc convertSam = null;
            if (opCast >= 0) {
                try {
                    convertDesc = findConvertDescriptor(vectorSupport);
                    convertSam = findConvertSam();
                } catch (Throwable ignored) {
                    convertDesc = null;
                    convertSam = null;
                }
            }

            MethodTypeDesc compareDesc = null;
            MethodTypeDesc blendDesc = null;
            MethodTypeDesc compareSam = null;
            MethodTypeDesc blendSam = null;
            try {
                compareDesc = findCompareDescriptor(vectorSupport);
                blendDesc = findBlendDescriptor(vectorSupport);
                compareSam = findCompareSam();
                blendSam = findBlendSam();
            } catch (Throwable ignored) {
                compareDesc = null;
                blendDesc = null;
                compareSam = null;
                blendSam = null;
            }

            Class<?> intPayloadClass = defineOrLoad(vsLookup, INT8_PAYLOAD_NAME,
                    generatePayload(CD_INT8_PAYLOAD, CD_INT_WRAPPER, CD_INT_ARRAY, MTD_INT_PAYLOAD_CTOR, MTD_INT_PAYLOAD_VEC));
            Class<?> bytePayloadClass = defineOrLoad(vsLookup, BYTE8_PAYLOAD_NAME,
                    generatePayload(CD_BYTE8_PAYLOAD, CD_BYTE_WRAPPER, CD_BYTE_ARRAY, MTD_BYTE_PAYLOAD_CTOR, MTD_BYTE_PAYLOAD_VEC));
            Class<?> maskPayloadClass = defineOrLoad(vsLookup, MASK_PAYLOAD_NAME, generateMaskPayload());
            Class<?> opsClass = defineOrLoad(vsLookup, OPS_NAME, generateOps(
                    opAdd, opSub, opMul, opMin, opMax, opAnd, opOr, opXor, opCast, opUcast, modeBroadcast,
                    loadDesc, storeDesc, binaryDesc, reductionDesc, fromBitsDesc, convertDesc, compareDesc, blendDesc,
                    loadSam, storeSam, binarySam, reductionSam, fromBitsSam, convertSam, compareSam, blendSam));
            vsLookup.ensureInitialized(intPayloadClass);
            vsLookup.ensureInitialized(bytePayloadClass);
            vsLookup.ensureInitialized(maskPayloadClass);
            vsLookup.ensureInitialized(opsClass);
            PAYLOAD_CTOR = vsLookup.findConstructor(intPayloadClass, MethodType.methodType(void.class, int[].class));
            PAYLOAD_VEC = vsLookup.findVirtual(intPayloadClass, "vec", MethodType.methodType(int[].class));
            PAYLOAD_CLASS = intPayloadClass;

            MethodHandles.Lookup opsLookup = implLookup.in(opsClass);
            MethodType dotType = MethodType.methodType(int.class, long.class, long.class, int.class);
            MethodType sumType = MethodType.methodType(int.class, long.class, int.class);
            MethodType binType = MethodType.methodType(void.class, long.class, long.class, long.class, int.class);

            dotI8I8 = opsLookup.findStatic(opsClass, "dotI8I8", dotType);
            dotU8U8 = opsLookup.findStatic(opsClass, "dotU8U8", dotType);
            dotU8I8 = opsLookup.findStatic(opsClass, "dotU8I8", dotType);
            sumI32 = opsLookup.findStatic(opsClass, "sumI32", sumType);
            if (opMin >= 0) {
                minI32 = opsLookup.findStatic(opsClass, "minI32", sumType);
            }
            if (opMax >= 0) {
                maxI32 = opsLookup.findStatic(opsClass, "maxI32", sumType);
            }
            addI32 = opsLookup.findStatic(opsClass, "addI32Loop", binType);
            if (opSub >= 0) {
                subI32 = opsLookup.findStatic(opsClass, "subI32Loop", binType);
            }
            mulI32 = opsLookup.findStatic(opsClass, "mulI32Loop", binType);

            available = dotI8I8 != null || dotU8U8 != null || dotU8I8 != null
                    || sumI32 != null || minI32 != null || maxI32 != null
                    || addI32 != null || subI32 != null || mulI32 != null;
        } catch (Throwable t) {
            error = t;
            coercedReduction = false;
        }
        DOT_I8_I8 = dotI8I8;
        DOT_U8_U8 = dotU8U8;
        DOT_U8_I8 = dotU8I8;
        SUM_I32 = sumI32;
        MIN_I32 = minI32;
        MAX_I32 = maxI32;
        ADD_I32_LOOP = addI32;
        SUB_I32_LOOP = subI32;
        MUL_I32_LOOP = mulI32;
        AVAILABLE = available;
        COERCED_REDUCTION_AVAILABLE = coercedReduction;
        initError = error;
    }

    private IntrinsicInt8() {
    }

    /**
     * Initialization error.
     * @return the result
     */
    public static Throwable initializationError() {
        return initError;
    }

    @ForceInline
    /**
     * Returns whether vector support available.
     * @return {@code true} if the condition holds
     */
    public static boolean isVectorSupportAvailable() {
        return AVAILABLE;
    }

    @ForceInline
    /**
     * Returns whether coerced reduction is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasCoercedReduction() {
        return COERCED_REDUCTION_AVAILABLE;
    }

    @ForceInline
    /**
     * Returns whether vectorized dot i8 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedDotI8() {
        return DOT_I8_I8 != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized dot u8 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedDotU8() {
        return DOT_U8_U8 != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized dot u8 i8 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedDotU8I8() {
        return DOT_U8_I8 != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized sum i32 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedSumI32() {
        return SUM_I32 != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized min i32 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedMinI32() {
        return MIN_I32 != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized max i32 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedMaxI32() {
        return MAX_I32 != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized add i32 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedAddI32() {
        return ADD_I32_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized sub i32 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedSubI32() {
        return SUB_I32_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized mul i32 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedMulI32() {
        return MUL_I32_LOOP != null;
    }

    /**
     * Load i8.
     * @param addr the addr value
     * @param count the count value
     * @param dst the dst value
     * @param dstOffset the dst offset value
     */
    public static void loadI8(long addr, int count, int[] dst, int dstOffset) {
        for (int i = 0; i < count; i++) {
            dst[dstOffset + i] = intrinsic.internal.misc.Unsafe.getByte(null, addr + i);
        }
    }

    /**
     * Load u8.
     * @param addr the addr value
     * @param count the count value
     * @param dst the dst value
     * @param dstOffset the dst offset value
     */
    public static void loadU8(long addr, int count, int[] dst, int dstOffset) {
        for (int i = 0; i < count; i++) {
            dst[dstOffset + i] = intrinsic.internal.misc.Unsafe.getByte(null, addr + i) & 0xFF;
        }
    }

    /**
     * Load i8 strided.
     * @param addr the addr value
     * @param strideBytes the stride bytes value
     * @param count the count value
     * @param dst the dst value
     * @param dstOffset the dst offset value
     */
    public static void loadI8Strided(long addr, long strideBytes, int count, int[] dst, int dstOffset) {
        long cur = addr;
        for (int i = 0; i < count; i++) {
            dst[dstOffset + i] = intrinsic.internal.misc.Unsafe.getByte(null, cur);
            cur += strideBytes;
        }
    }

    /**
     * Load u8 strided.
     * @param addr the addr value
     * @param strideBytes the stride bytes value
     * @param count the count value
     * @param dst the dst value
     * @param dstOffset the dst offset value
     */
    public static void loadU8Strided(long addr, long strideBytes, int count, int[] dst, int dstOffset) {
        long cur = addr;
        for (int i = 0; i < count; i++) {
            dst[dstOffset + i] = intrinsic.internal.misc.Unsafe.getByte(null, cur) & 0xFF;
            cur += strideBytes;
        }
    }

    @ForceInline
    /**
     * Dot i8 i8.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param count the count value
     * @return the result
     */
    public static int dotI8I8(long addrA, long addrB, int count) {
        if (count <= 0) return 0;
        if (DOT_I8_I8 == null) {
            return scalarDotI8I8(addrA, addrB, count);
        }
        try {
            return (int) DOT_I8_I8.invokeExact(addrA, addrB, count);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt8.dotI8I8 failed", t);
        }
    }

    @ForceInline
    /**
     * Dot u8 u8.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param count the count value
     * @return the result
     */
    public static int dotU8U8(long addrA, long addrB, int count) {
        if (count <= 0) return 0;
        if (DOT_U8_U8 == null) {
            return scalarDotU8U8(addrA, addrB, count);
        }
        try {
            return (int) DOT_U8_U8.invokeExact(addrA, addrB, count);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt8.dotU8U8 failed", t);
        }
    }

    @ForceInline
    /**
     * Dot u8 i8.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param count the count value
     * @return the result
     */
    public static int dotU8I8(long addrA, long addrB, int count) {
        if (count <= 0) return 0;
        if (DOT_U8_I8 == null) {
            return scalarDotU8I8(addrA, addrB, count);
        }
        try {
            return (int) DOT_U8_I8.invokeExact(addrA, addrB, count);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt8.dotU8I8 failed", t);
        }
    }

    @ForceInline
    /**
     * Dot i8 i8 with bias.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param count the count value
     * @param bias the bias value
     * @return the result
     */
    public static int dotI8I8WithBias(long addrA, long addrB, int count, int bias) {
        return dotI8I8(addrA, addrB, count) + bias;
    }

    @ForceInline
    /**
     * Dot u8 i8 with bias.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param count the count value
     * @param bias the bias value
     * @return the result
     */
    public static int dotU8I8WithBias(long addrA, long addrB, int count, int bias) {
        return dotU8I8(addrA, addrB, count) + bias;
    }

    @ForceInline
    /**
     * Dot i8 i8 requantized.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param count the count value
     * @param requantizer the requantizer value
     * @return the result
     */
    public static int dotI8I8Requantized(long addrA, long addrB, int count, Requantizer requantizer) {
        java.util.Objects.requireNonNull(requantizer, "requantizer");
        return requantizer.apply(dotI8I8(addrA, addrB, count));
    }

    /**
     * Returns whether vectorized dot strided is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedDotStrided() {
        return false;
    }

    /**
     * Returns whether vectorized sum i8 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedSumI8() {
        return false;
    }

    /**
     * Returns whether vectorized sum u8 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedSumU8() {
        return false;
    }

    /**
     * Dot i8 i8 strided.
     * @param addrA the addr a value
     * @param strideA the stride a value
     * @param addrB the addr b value
     * @param strideB the stride b value
     * @param count the count value
     * @return the result
     */
    public static int dotI8I8Strided(long addrA, long strideA, long addrB, long strideB, int count) {
        if (count <= 0) return 0;
        int acc = 0;
        long pA = addrA;
        long pB = addrB;
        for (int i = 0; i < count; i++) {
            int a = intrinsic.internal.misc.Unsafe.getByte(null, pA);
            int b = intrinsic.internal.misc.Unsafe.getByte(null, pB);
            acc += a * b;
            pA += strideA;
            pB += strideB;
        }
        return acc;
    }

    /**
     * Dot u8 i8 strided.
     * @param addrA the addr a value
     * @param strideA the stride a value
     * @param addrB the addr b value
     * @param strideB the stride b value
     * @param count the count value
     * @return the result
     */
    public static int dotU8I8Strided(long addrA, long strideA, long addrB, long strideB, int count) {
        if (count <= 0) return 0;
        int acc = 0;
        long pA = addrA;
        long pB = addrB;
        for (int i = 0; i < count; i++) {
            int a = intrinsic.internal.misc.Unsafe.getByte(null, pA) & 0xFF;
            int b = intrinsic.internal.misc.Unsafe.getByte(null, pB);
            acc += a * b;
            pA += strideA;
            pB += strideB;
        }
        return acc;
    }

    /**
     * Sum i8.
     * @param addr the addr value
     * @param count the count value
     * @return the result
     */
    public static int sumI8(long addr, int count) {
        int acc = 0;
        for (int i = 0; i < count; i++) {
            acc += intrinsic.internal.misc.Unsafe.getByte(null, addr + i);
        }
        return acc;
    }

    /**
     * Sum u8.
     * @param addr the addr value
     * @param count the count value
     * @return the result
     */
    public static int sumU8(long addr, int count) {
        int acc = 0;
        for (int i = 0; i < count; i++) {
            acc += intrinsic.internal.misc.Unsafe.getByte(null, addr + i) & 0xFF;
        }
        return acc;
    }

    @ForceInline
    /**
     * Sum i32.
     * @param addr the addr value
     * @param count the count value
     * @return the result
     */
    public static int sumI32(long addr, int count) {
        if (count <= 0) return 0;
        if (SUM_I32 == null) {
            return scalarSumI32(addr, count);
        }
        try {
            return (int) SUM_I32.invokeExact(addr, count);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt8.sumI32 failed", t);
        }
    }

    @ForceInline
    /**
     * Min i32.
     * @param a the a value
     * @param len the len value
     * @return the result
     */
    public static int minI32(long a, int len) {
        if (len <= 0) return Integer.MAX_VALUE;
        if (MIN_I32 == null) {
            return scalarMinI32(a, len);
        }
        try {
            return (int) MIN_I32.invokeExact(a, len);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt8.minI32 failed", t);
        }
    }

    @ForceInline
    /**
     * Max i32.
     * @param a the a value
     * @param len the len value
     * @return the result
     */
    public static int maxI32(long a, int len) {
        if (len <= 0) return Integer.MIN_VALUE;
        if (MAX_I32 == null) {
            return scalarMaxI32(a, len);
        }
        try {
            return (int) MAX_I32.invokeExact(a, len);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt8.maxI32 failed", t);
        }
    }

    @ForceInline
    /**
     * Add i32 loop.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void addI32Loop(long addrA, long addrB, long addrOut, int count) {
        if (count <= 0) return;
        long bytes = (long) count * Integer.BYTES;
        if (ADD_I32_LOOP == null || overlaps(addrOut, addrA, bytes) || overlaps(addrOut, addrB, bytes)) {
            scalarAddI32(addrA, addrB, addrOut, count);
            return;
        }
        try {
            ADD_I32_LOOP.invokeExact(addrA, addrB, addrOut, count);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt8.addI32Loop failed", t);
        }
    }

    @ForceInline
    /**
     * Sub i32 loop.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void subI32Loop(long addrA, long addrB, long addrOut, int count) {
        if (count <= 0) return;
        long bytes = (long) count * Integer.BYTES;
        if (SUB_I32_LOOP == null || overlaps(addrOut, addrA, bytes) || overlaps(addrOut, addrB, bytes)) {
            scalarSubI32(addrA, addrB, addrOut, count);
            return;
        }
        try {
            SUB_I32_LOOP.invokeExact(addrA, addrB, addrOut, count);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt8.subI32Loop failed", t);
        }
    }

    @ForceInline
    /**
     * Mul i32 loop.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void mulI32Loop(long addrA, long addrB, long addrOut, int count) {
        if (count <= 0) return;
        long bytes = (long) count * Integer.BYTES;
        if (MUL_I32_LOOP == null || overlaps(addrOut, addrA, bytes) || overlaps(addrOut, addrB, bytes)) {
            scalarMulI32(addrA, addrB, addrOut, count);
            return;
        }
        try {
            MUL_I32_LOOP.invokeExact(addrA, addrB, addrOut, count);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt8.mulI32Loop failed", t);
        }
    }

    /**
     * Scalar dot i8 i8.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param count the count value
     * @return the result
     */
    public static int scalarDotI8I8(long addrA, long addrB, int count) {
        int acc = 0;
        for (int i = 0; i < count; i++) {
            int a = intrinsic.internal.misc.Unsafe.getByte(null, addrA + i);
            int b = intrinsic.internal.misc.Unsafe.getByte(null, addrB + i);
            acc += a * b;
        }
        return acc;
    }

    /**
     * Scalar dot u8 u8.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param count the count value
     * @return the result
     */
    public static int scalarDotU8U8(long addrA, long addrB, int count) {
        int acc = 0;
        for (int i = 0; i < count; i++) {
            int a = intrinsic.internal.misc.Unsafe.getByte(null, addrA + i) & 0xFF;
            int b = intrinsic.internal.misc.Unsafe.getByte(null, addrB + i) & 0xFF;
            acc += a * b;
        }
        return acc;
    }

    /**
     * Scalar dot u8 i8.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param count the count value
     * @return the result
     */
    public static int scalarDotU8I8(long addrA, long addrB, int count) {
        int acc = 0;
        for (int i = 0; i < count; i++) {
            int a = intrinsic.internal.misc.Unsafe.getByte(null, addrA + i) & 0xFF;
            int b = intrinsic.internal.misc.Unsafe.getByte(null, addrB + i);
            acc += a * b;
        }
        return acc;
    }

    /**
     * Scalar sum i32.
     * @param addr the addr value
     * @param count the count value
     * @return the result
     */
    public static int scalarSumI32(long addr, int count) {
        int acc = 0;
        for (int i = 0; i < count; i++) {
            acc += intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addr + (long) i * Integer.BYTES);
        }
        return acc;
    }

    /**
     * Scalar min i32.
     * @param a the a value
     * @param len the len value
     * @return the result
     */
    public static int scalarMinI32(long a, int len) {
        int acc = Integer.MAX_VALUE;
        for (int i = 0; i < len; i++) {
            int v = intrinsic.internal.misc.Unsafe.getIntUnaligned(null, a + (long) i * Integer.BYTES);
            acc = Math.min(acc, v);
        }
        return acc;
    }

    /**
     * Scalar max i32.
     * @param a the a value
     * @param len the len value
     * @return the result
     */
    public static int scalarMaxI32(long a, int len) {
        int acc = Integer.MIN_VALUE;
        for (int i = 0; i < len; i++) {
            int v = intrinsic.internal.misc.Unsafe.getIntUnaligned(null, a + (long) i * Integer.BYTES);
            acc = Math.max(acc, v);
        }
        return acc;
    }

    /**
     * Scalar add i32.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void scalarAddI32(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long off = (long) i * Integer.BYTES;
            int v = intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrA + off)
                    + intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrB + off);
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, addrOut + off, v);
        }
    }

    /**
     * Scalar sub i32.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void scalarSubI32(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long off = (long) i * Integer.BYTES;
            int v = intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrA + off)
                    - intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrB + off);
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, addrOut + off, v);
        }
    }

    /**
     * Scalar mul i32.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void scalarMulI32(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long off = (long) i * Integer.BYTES;
            int v = intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrA + off)
                    * intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrB + off);
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, addrOut + off, v);
        }
    }

    @ForceInline
    /**
     * Prefix sum i32.
     * @param inAddr the in addr value
     * @param outAddr the out addr value
     * @param len the len value
     */
    public static void prefixSumI32(long inAddr, long outAddr, int len) {
        if (len <= 0) return;
        if (!AVAILABLE || (outAddr != inAddr && Long.compareUnsigned(outAddr - inAddr, (long) len * Integer.BYTES) < 0)) {
            scalarPrefixSumI32(inAddr, outAddr, len);
            return;
        }
        int carry = 0;
        int i = 0;
        for (; i + LANES <= len; i += LANES) {
            long base = inAddr + (long) i * Integer.BYTES;
            int x0 = intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base);
            int x1 = intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 4L);
            int x2 = intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 8L);
            int x3 = intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 12L);
            int x4 = intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 16L);
            int x5 = intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 20L);
            int x6 = intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 24L);
            int x7 = intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 28L);
            // Hillis-Steele step 1, shift right by 1 lane
            int a1 = x1 + x0;
            int a2 = x2 + x1;
            int a3 = x3 + x2;
            int a4 = x4 + x3;
            int a5 = x5 + x4;
            int a6 = x6 + x5;
            int a7 = x7 + x6;
            // Hillis-Steele step 2, shift right by 2 lanes
            int b2 = a2 + x0;
            int b3 = a3 + a1;
            int b4 = a4 + a2;
            int b5 = a5 + a3;
            int b6 = a6 + a4;
            int b7 = a7 + a5;
            // Hillis-Steele step 3, shift right by 4 lanes
            int c4 = b4 + x0;
            int c5 = b5 + a1;
            int c6 = b6 + b2;
            int c7 = b7 + b3;
            x1 = a1;
            x2 = b2;
            x3 = b3;
            x4 = c4;
            x5 = c5;
            x6 = c6;
            x7 = c7;
            x0 += carry;
            x1 += carry;
            x2 += carry;
            x3 += carry;
            x4 += carry;
            x5 += carry;
            x6 += carry;
            x7 += carry;
            long outBase = outAddr + (long) i * Integer.BYTES;
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase, x0);
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 4L, x1);
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 8L, x2);
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 12L, x3);
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 16L, x4);
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 20L, x5);
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 24L, x6);
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 28L, x7);
            carry = x7;
        }
        for (; i < len; i++) {
            carry += intrinsic.internal.misc.Unsafe.getIntUnaligned(null, inAddr + (long) i * Integer.BYTES);
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outAddr + (long) i * Integer.BYTES, carry);
        }
    }

    @ForceInline
    /**
     * Scalar prefix sum i32.
     * @param inAddr the in addr value
     * @param outAddr the out addr value
     * @param len the len value
     */
    public static void scalarPrefixSumI32(long inAddr, long outAddr, int len) {
        int carry = 0;
        for (int i = 0; i < len; i++) {
            carry += intrinsic.internal.misc.Unsafe.getIntUnaligned(null, inAddr + (long) i * Integer.BYTES);
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outAddr + (long) i * Integer.BYTES, carry);
        }
    }

    @ForceInline
    private static boolean overlaps(long addrOut, long addrIn, long bytes) {
        return VectorKernelGenerator.overlaps(addrOut, addrIn, bytes);
    }

    private static Class<?> defineOrLoad(MethodHandles.Lookup vsLookup, String className, byte[] bytes)
            throws IllegalAccessException {
        try {
            return Class.forName(className, false, null);
        } catch (ClassNotFoundException ignored) {
            try {
                return vsLookup.defineClass(bytes);
            } catch (LinkageError le) {
                try {
                    return Class.forName(className, false, null);
                } catch (ClassNotFoundException cnfe) {
                    le.addSuppressed(cnfe);
                    throw le;
                }
            }
        }
    }

    private static void annotateForceInline(MethodBuilder mb) {
        mb.with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(CD_FORCE_INLINE)));
    }

    private static void annotateField(FieldBuilder fb, ClassDesc... annotations) {
        Annotation[] values = new Annotation[annotations.length];
        for (int i = 0; i < annotations.length; i++) {
            values[i] = Annotation.of(annotations[i]);
        }
        fb.with(RuntimeVisibleAnnotationsAttribute.of(values));
    }

    private static byte[] generatePayload(ClassDesc payloadDesc, ClassDesc elemWrapper, ClassDesc arrDesc,
                                          MethodTypeDesc ctorDesc, MethodTypeDesc vecDesc) {
        return ClassFile.of().build(payloadDesc, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            cb.withSuperclass(CD_VECTOR);

            cb.withField("ETYPE", CD_CLASS, fb -> {
                fb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
                annotateField(fb, CD_STABLE);
            });
            cb.withField("VLENGTH", CD_INT, fb -> {
                fb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
                fb.with(ConstantValueAttribute.of(LANES));
                annotateField(fb, CD_STABLE);
            });

            cb.withMethod("<clinit>", MTD_VOID, ClassFile.ACC_STATIC, mb ->
                    mb.withCode(code -> {
                        code.getstatic(elemWrapper, "TYPE", CD_CLASS);
                        code.putstatic(payloadDesc, "ETYPE", CD_CLASS);
                        code.return_(TypeKind.VOID);
                    }));

            cb.withMethod("<init>", ctorDesc, ClassFile.ACC_PUBLIC, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> {
                    code.aload(0);
                    code.aload(1);
                    code.invokespecial(CD_VECTOR, "<init>", MTD_VECTOR_CTOR);
                    code.return_(TypeKind.VOID);
                });
            });

            cb.withMethod("vec", vecDesc, ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> {
                    code.aload(0);
                    code.invokevirtual(CD_VECTOR_PAYLOAD, "getPayload", MethodTypeDesc.of(CD_OBJECT));
                    code.checkcast(arrDesc);
                    code.areturn();
                });
            });
        });
    }

    private static byte[] generateMaskPayload() {
        return ClassFile.of().build(CD_MASK_PAYLOAD, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            cb.withSuperclass(CD_VECTOR_MASK);

            cb.withField("ETYPE", CD_CLASS, fb -> {
                fb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
                annotateField(fb, CD_STABLE);
            });
            cb.withField("VLENGTH", CD_INT, fb -> {
                fb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
                fb.with(ConstantValueAttribute.of(LANES));
                annotateField(fb, CD_STABLE);
            });

            cb.withMethod("<clinit>", MTD_VOID, ClassFile.ACC_STATIC, mb ->
                    mb.withCode(code -> {
                        code.getstatic(CD_INT_WRAPPER, "TYPE", CD_CLASS);
                        code.putstatic(CD_MASK_PAYLOAD, "ETYPE", CD_CLASS);
                        code.return_(TypeKind.VOID);
                    }));

            cb.withMethod("<init>", MTD_MASK_PAYLOAD_CTOR, ClassFile.ACC_PUBLIC, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> {
                    code.aload(0);
                    code.aload(1);
                    code.invokespecial(CD_VECTOR_MASK, "<init>", MTD_VECTOR_CTOR);
                    code.return_(TypeKind.VOID);
                });
            });

            cb.withMethod("mask", MTD_MASK_PAYLOAD_ARR, ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> {
                    code.aload(0);
                    code.invokevirtual(CD_VECTOR_PAYLOAD, "getPayload", MethodTypeDesc.of(CD_OBJECT));
                    code.checkcast(CD_BOOL_ARRAY);
                    code.areturn();
                });
            });
        });
    }

    private static byte[] generateOps(
            int opAdd, int opSub, int opMul, int opMin, int opMax,
            int opAnd, int opOr, int opXor, int opCast, int opUcast, int modeBroadcast,
            MethodTypeDesc loadDesc, MethodTypeDesc storeDesc,
            MethodTypeDesc binaryDesc, MethodTypeDesc reductionDesc,
            MethodTypeDesc fromBitsDesc, MethodTypeDesc convertDesc,
            MethodTypeDesc compareDesc, MethodTypeDesc blendDesc,
            MethodTypeDesc loadSam, MethodTypeDesc storeSam,
            MethodTypeDesc binarySam, MethodTypeDesc reductionSam,
            MethodTypeDesc fromBitsSam, MethodTypeDesc convertSam,
            MethodTypeDesc compareSam, MethodTypeDesc blendSam) {

        boolean useCoercedReduction = reductionDesc != null && reductionSam != null;
        boolean useBroadcast = modeBroadcast >= 0 && fromBitsDesc != null && fromBitsSam != null;
        boolean useConvert = opCast >= 0 && convertDesc != null && convertSam != null;
        boolean useUcast = useConvert && opUcast >= 0;
        IntrinsicEmitter emitter = new VsInt8Emitter(
                loadDesc, storeDesc, binaryDesc, reductionDesc, fromBitsDesc, convertDesc, compareDesc, blendDesc,
                loadSam, storeSam, binarySam, reductionSam, fromBitsSam, convertSam, compareSam, blendSam,
                useCoercedReduction, useBroadcast, useConvert, useUcast);
        EMITTER = emitter;

        return ClassFile.of().build(CD_OPS, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            cb.withSuperclass(CD_OBJECT);

            cb.withField("UNSAFE", CD_UNSAFE, fb -> {
                fb.withFlags(ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
                annotateField(fb, CD_STABLE);
            });
            cb.withField("ETYPE", CD_CLASS, fb -> {
                fb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
                annotateField(fb, CD_STABLE);
            });
            cb.withField("BYTE_ETYPE", CD_CLASS, fb -> {
                fb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
                annotateField(fb, CD_STABLE);
            });
            addIntConstant(cb, "LENGTH", LANES);
            addIntConstant(cb, "VECTOR_OP_ADD", opAdd);
            if (opSub >= 0) addIntConstant(cb, "VECTOR_OP_SUB", opSub);
            addIntConstant(cb, "VECTOR_OP_MUL", opMul);
            if (opMin >= 0) addIntConstant(cb, "VECTOR_OP_MIN", opMin);
            if (opMax >= 0) addIntConstant(cb, "VECTOR_OP_MAX", opMax);
            if (opAnd >= 0) addIntConstant(cb, "VECTOR_OP_AND", opAnd);
            if (opOr >= 0) addIntConstant(cb, "VECTOR_OP_OR", opOr);
            if (opXor >= 0) addIntConstant(cb, "VECTOR_OP_XOR", opXor);
            if (opCast >= 0) addIntConstant(cb, "VECTOR_OP_CAST", opCast);
            if (opUcast >= 0) addIntConstant(cb, "VECTOR_OP_UCAST", opUcast);
            if (modeBroadcast >= 0) addIntConstant(cb, "MODE_BROADCAST", modeBroadcast);

            cb.withMethod("<clinit>", MTD_VOID, ClassFile.ACC_STATIC, mb ->
                    mb.withCode(code -> {
                        code.invokestatic(CD_UNSAFE, "getUnsafe", MTD_GET_UNSAFE);
                        code.putstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                        code.getstatic(CD_INT_WRAPPER, "TYPE", CD_CLASS);
                        code.putstatic(CD_OPS, "ETYPE", CD_CLASS);
                        code.getstatic(CD_BYTE_WRAPPER, "TYPE", CD_CLASS);
                        code.putstatic(CD_OPS, "BYTE_ETYPE", CD_CLASS);
                        code.return_(TypeKind.VOID);
                    }));

            cb.withMethod("<init>", MTD_VOID, ClassFile.ACC_PRIVATE, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> {
                    code.aload(0);
                    code.invokespecial(CD_OBJECT, "<init>", MTD_VOID);
                    code.return_(TypeKind.VOID);
                });
            });

            MethodTypeDesc dotMtd = MethodTypeDesc.of(CD_INT, CD_LONG, CD_LONG, CD_INT);
            emitDotMethod(cb, "dotI8I8", dotMtd,
                    KernelSpec.dot(ElementType.I8, ElementType.I8, LANES, DEFAULT_UNROLL), emitter);
            emitDotMethod(cb, "dotU8U8", dotMtd,
                    KernelSpec.dot(ElementType.U8, ElementType.U8, LANES, DEFAULT_UNROLL), emitter);
            emitDotMethod(cb, "dotU8I8", dotMtd,
                    KernelSpec.dot(ElementType.U8, ElementType.I8, LANES, DEFAULT_UNROLL), emitter);

            cb.withMethod("sumI32", MethodTypeDesc.of(CD_INT, CD_LONG, CD_INT),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                        annotateForceInline(mb);
                        mb.withCode(code -> VectorKernelGenerator.emitSumI32Loop(
                                code, KernelSpec.sumI32(LANES, DEFAULT_UNROLL), emitter, 0, 2, 3));
                    });
            if (opMin >= 0) {
                cb.withMethod("minI32", MethodTypeDesc.of(CD_INT, CD_LONG, CD_INT),
                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                            annotateForceInline(mb);
                            mb.withCode(code -> VectorKernelGenerator.emitMinMaxI32Loop(
                                    code, KernelSpec.reduceMinI32(LANES, DEFAULT_UNROLL), emitter, 0, 2, 3, true));
                        });
            }
            if (opMax >= 0) {
                cb.withMethod("maxI32", MethodTypeDesc.of(CD_INT, CD_LONG, CD_INT),
                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                            annotateForceInline(mb);
                            mb.withCode(code -> VectorKernelGenerator.emitMinMaxI32Loop(
                                    code, KernelSpec.reduceMaxI32(LANES, DEFAULT_UNROLL), emitter, 0, 2, 3, false));
                        });
            }

            MethodTypeDesc binMtd = MethodTypeDesc.of(CD_VOID, CD_LONG, CD_LONG, CD_LONG, CD_INT);
            cb.withMethod("addI32Loop", binMtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> VectorKernelGenerator.emitBinaryI32Loop(
                        code, KernelSpec.binaryI32(KernelKind.BINARY_ADD, LANES, DEFAULT_UNROLL),
                        emitter, 0, 2, 4, 6, 7));
            });
            if (opSub >= 0) {
                cb.withMethod("subI32Loop", binMtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                    annotateForceInline(mb);
                    mb.withCode(code -> VectorKernelGenerator.emitBinaryI32Loop(
                            code, KernelSpec.binaryI32(KernelKind.BINARY_SUB, LANES, DEFAULT_UNROLL),
                            emitter, 0, 2, 4, 6, 7));
                });
            }
            cb.withMethod("mulI32Loop", binMtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> VectorKernelGenerator.emitBinaryI32Loop(
                        code, KernelSpec.binaryI32(KernelKind.BINARY_MUL, LANES, DEFAULT_UNROLL),
                        emitter, 0, 2, 4, 6, 7));
            });

            addLoadI32Impl(cb, loadSam);
            addLoadHeapI32Impl(cb, loadSam);
            addLoadByteImpl(cb, loadSam);
            addLoadI8WidenedImpl(cb, "loadI8Impl", loadSam, true);
            addLoadI8WidenedImpl(cb, "loadU8Impl", loadSam, false);
            if (useConvert) {
                addCastByteToI32Impl(cb, "castI8ToI32Impl", convertSam, true);
                addCastByteToI32Impl(cb, "castU8ToI32Impl", convertSam, false);
            }
            addStoreImpl(cb, storeSam);
            addStoreHeapI32Impl(cb, storeSam);
            addBinaryImpl(cb, "addImpl", binarySam, OP_ADD);
            if (opSub >= 0) addBinaryImpl(cb, "subImpl", binarySam, OP_SUB);
            addBinaryImpl(cb, "mulImpl", binarySam, OP_MUL);
            if (opMin >= 0) addBinaryImpl(cb, "minImpl", binarySam, OP_MIN);
            if (opMax >= 0) addBinaryImpl(cb, "maxImpl", binarySam, OP_MAX);
            if (opAnd >= 0) addBinaryImpl(cb, "andImpl", binarySam, OP_AND);
            if (opOr >= 0) addBinaryImpl(cb, "orImpl", binarySam, OP_OR);
            if (opXor >= 0) addBinaryImpl(cb, "xorImpl", binarySam, OP_XOR);
            if (useCoercedReduction) {
                addSumReduceImpl(cb, reductionSam);
                if (opMin >= 0) addMinMaxReduceImpl(cb, "minReduceImpl", reductionSam, true);
                if (opMax >= 0) addMinMaxReduceImpl(cb, "maxReduceImpl", reductionSam, false);
            }
            if (useBroadcast) {
                addBroadcastI32Impl(cb, fromBitsSam);
            }
            if (compareDesc != null && blendDesc != null && compareSam != null && blendSam != null) {
                addCompareImpl(cb, compareSam);
                addBlendImpl(cb, blendSam);
            }
            addLoadStridedI32Impl(cb);
            addStoreStridedI32Impl(cb);
            addGatherI32Impl(cb);
        });
    }

    private static void emitDotMethod(ClassBuilder cb, String name, MethodTypeDesc mtd,
                                      KernelSpec spec, IntrinsicEmitter emitter) {
        cb.withMethod(name, mtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> VectorKernelGenerator.emitDotProductLoop(
                    code, spec, emitter, 0, 2, 4, -1, 5));
        });
    }

    private record VsInt8Emitter(
            MethodTypeDesc loadDesc,
            MethodTypeDesc storeDesc,
            MethodTypeDesc binaryDesc,
            MethodTypeDesc reductionDesc,
            MethodTypeDesc fromBitsDesc,
            MethodTypeDesc convertDesc,
            MethodTypeDesc compareDesc,
            MethodTypeDesc blendDesc,
            MethodTypeDesc loadSam,
            MethodTypeDesc storeSam,
            MethodTypeDesc binarySam,
            MethodTypeDesc reductionSam,
            MethodTypeDesc fromBitsSam,
            MethodTypeDesc convertSam,
            MethodTypeDesc compareSam,
            MethodTypeDesc blendSam,
            boolean useCoercedReduction,
            boolean useBroadcast,
            boolean useConvert,
            boolean useUcast
    ) implements IntrinsicEmitter {
        @Override
        /**
         * Emit unsafe ref.
         * @param code the code value
         */
        public void emitUnsafeRef(CodeBuilder code) {
            code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
        }

        @Override
        /**
         * Emit load i32 vec.
         * @param code the code value
         * @param addrSlot the addr slot value
         * @param offsetSlot the offset slot value
         * @param ptrTmpSlot the ptr tmp slot value
         * @param outVecSlot the out vec slot value
         */
        public void emitLoadI32Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot) {
            emitLoad(code, addrSlot, offsetSlot, ptrTmpSlot, outVecSlot, "loadI32Impl");
        }

        @Override
        public void emitLoadWidenedToI32(CodeBuilder code, ElementType srcType, int addrSlot, int offsetSlot,
                                         int ptrTmpSlot, int outVecSlot) {
            // Use if/else to avoid synthetic enum switch map classes inside the bootstrap module
            if (srcType == ElementType.I32) {
                emitLoad(code, addrSlot, offsetSlot, ptrTmpSlot, outVecSlot, "loadI32Impl");
            } else if (srcType == ElementType.I8) {
                if (useConvert) {
                    emitLoadByte(code, addrSlot, offsetSlot, ptrTmpSlot, outVecSlot);
                    emitConvertByteToI32(code, "VECTOR_OP_CAST", outVecSlot, outVecSlot, "castI8ToI32Impl");
                } else {
                    emitLoad(code, addrSlot, offsetSlot, ptrTmpSlot, outVecSlot, "loadI8Impl");
                }
            } else if (srcType == ElementType.U8) {
                if (useConvert && useUcast) {
                    emitLoadByte(code, addrSlot, offsetSlot, ptrTmpSlot, outVecSlot);
                    emitConvertByteToI32(code, "VECTOR_OP_UCAST", outVecSlot, outVecSlot, "castU8ToI32Impl");
                } else {
                    emitLoad(code, addrSlot, offsetSlot, ptrTmpSlot, outVecSlot, "loadU8Impl");
                }
            } else {
                throw new UnsupportedOperationException("Unsupported widened load type: " + srcType);
            }
        }

        private void emitLoadByte(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot) {
            code.lload(addrSlot);
            code.lload(offsetSlot);
            code.ladd();
            code.lstore(ptrTmpSlot);
            code.ldc(CD_BYTE8_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_BYTE, "load");
            code.getstatic(CD_OPS, "LENGTH", CD_INT);
            code.aconst_null();
            code.lload(ptrTmpSlot);
            code.iconst_0();
            code.aconst_null();
            code.lload(ptrTmpSlot);
            code.aconst_null();
            emitLambda(code, "load", CD_LOAD_OP, loadSam, "loadByteImpl", loadSam);
            code.invokestatic(CD_VS, "load", loadDesc);
            code.checkcast(CD_BYTE8_PAYLOAD);
            code.astore(outVecSlot);
        }

        private void emitConvertByteToI32(CodeBuilder code, String opField, int inSlot, int outSlot, String implName) {
            code.getstatic(CD_OPS, opField, CD_INT);
            code.ldc(CD_BYTE8_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_BYTE, "convert");
            code.getstatic(CD_OPS, "LENGTH", CD_INT);
            code.ldc(CD_INT8_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_INT, "convert");
            code.getstatic(CD_OPS, "LENGTH", CD_INT);
            code.aload(inSlot);
            code.aconst_null();
            emitLambda(code, "apply", CD_CONVERT_OP, convertSam, implName, convertSam);
            code.invokestatic(CD_VS, "convert", convertDesc);
            code.checkcast(CD_INT8_PAYLOAD);
            code.astore(outSlot);
        }

        private void emitLoad(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot,
                              String implName) {
            code.lload(addrSlot);
            code.lload(offsetSlot);
            code.ladd();
            code.lstore(ptrTmpSlot);
            code.ldc(CD_INT8_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_INT, "load");
            code.getstatic(CD_OPS, "LENGTH", CD_INT);
            code.aconst_null();
            code.lload(ptrTmpSlot);
            code.iconst_0();
            code.aconst_null();
            code.lload(ptrTmpSlot);
            code.aconst_null();
            emitLambda(code, "load", CD_LOAD_OP, loadSam, implName, loadSam);
            code.invokestatic(CD_VS, "load", loadDesc);
            code.checkcast(CD_INT8_PAYLOAD);
            code.astore(outVecSlot);
        }

        @Override
        /**
         * Emit store i32 vec.
         * @param code the code value
         * @param addrSlot the addr slot value
         * @param offsetSlot the offset slot value
         * @param ptrTmpSlot the ptr tmp slot value
         * @param valueVecSlot the value vec slot value
         */
        public void emitStoreI32Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int valueVecSlot) {
            code.lload(addrSlot);
            code.lload(offsetSlot);
            code.ladd();
            code.lstore(ptrTmpSlot);
            code.ldc(CD_INT8_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_INT, "store");
            code.getstatic(CD_OPS, "LENGTH", CD_INT);
            code.aconst_null();
            code.lload(ptrTmpSlot);
            code.iconst_0();
            code.aload(valueVecSlot);
            code.aconst_null();
            code.lload(ptrTmpSlot);
            emitLambda(code, "store", CD_STORE_OP, storeSam, "storeSam", storeSam);
            code.invokestatic(CD_VS, "store", storeDesc);
        }

        @Override
        /**
         * Emit load i32 vec heap.
         * @param code the code value
         * @param baseObjSlot the base obj slot value
         * @param offsetSlot the offset slot value
         * @param ptrTmpSlot the ptr tmp slot value
         * @param outVecSlot the out vec slot value
         */
        public void emitLoadI32VecHeap(CodeBuilder code, int baseObjSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot) {
            code.ldc(CD_INT8_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_INT, "load");
            code.getstatic(CD_OPS, "LENGTH", CD_INT);
            code.aload(baseObjSlot);
            code.lload(offsetSlot);
            code.iconst_0();
            code.aload(baseObjSlot);
            code.lload(offsetSlot);
            code.aconst_null();
            emitLambda(code, "load", CD_LOAD_OP, loadSam, "loadHeapI32Impl", loadSam);
            code.invokestatic(CD_VS, "load", loadDesc);
            code.checkcast(CD_INT8_PAYLOAD);
            code.astore(outVecSlot);
        }

        @Override
        /**
         * Emit store i32 vec heap.
         * @param code the code value
         * @param baseObjSlot the base obj slot value
         * @param offsetSlot the offset slot value
         * @param ptrTmpSlot the ptr tmp slot value
         * @param valueVecSlot the value vec slot value
         */
        public void emitStoreI32VecHeap(CodeBuilder code, int baseObjSlot, int offsetSlot, int ptrTmpSlot, int valueVecSlot) {
            code.ldc(CD_INT8_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_INT, "store");
            code.getstatic(CD_OPS, "LENGTH", CD_INT);
            code.aload(baseObjSlot);
            code.lload(offsetSlot);
            code.iconst_0();
            code.aload(valueVecSlot);
            code.aload(baseObjSlot);
            code.lload(offsetSlot);
            emitLambda(code, "store", CD_STORE_OP, storeSam, "storeHeapI32Sam", storeSam);
            code.invokestatic(CD_VS, "store", storeDesc);
        }

        @Override
        /**
         * Emit add i32 vec.
         * @param code the code value
         * @param aSlot the a slot value
         * @param bSlot the b slot value
         * @param outSlot the out slot value
         */
        public void emitAddI32Vec(CodeBuilder code, int aSlot, int bSlot, int outSlot) {
            emitBinary(code, "VECTOR_OP_ADD", aSlot, bSlot, outSlot, "addImpl");
        }

        @Override
        /**
         * Emit binary i32 vec.
         * @param code the code value
         * @param kind the kind value
         * @param aSlot the a slot value
         * @param bSlot the b slot value
         * @param outSlot the out slot value
         */
        public void emitBinaryI32Vec(CodeBuilder code, KernelKind kind, int aSlot, int bSlot, int outSlot) {
            // Use if/else to avoid synthetic enum switch map classes inside the bootstrap module
            if (kind == KernelKind.BINARY_ADD) {
                emitBinary(code, "VECTOR_OP_ADD", aSlot, bSlot, outSlot, "addImpl");
            } else if (kind == KernelKind.BINARY_SUB) {
                emitBinary(code, "VECTOR_OP_SUB", aSlot, bSlot, outSlot, "subImpl");
            } else if (kind == KernelKind.BINARY_MUL) {
                emitBinary(code, "VECTOR_OP_MUL", aSlot, bSlot, outSlot, "mulImpl");
            } else if (kind == KernelKind.BINARY_AND) {
                emitBinary(code, "VECTOR_OP_AND", aSlot, bSlot, outSlot, "andImpl");
            } else if (kind == KernelKind.BINARY_OR) {
                emitBinary(code, "VECTOR_OP_OR", aSlot, bSlot, outSlot, "orImpl");
            } else if (kind == KernelKind.BINARY_XOR) {
                emitBinary(code, "VECTOR_OP_XOR", aSlot, bSlot, outSlot, "xorImpl");
            } else {
                throw new IllegalArgumentException("Not a binary op: " + kind);
            }
        }

        @Override
        /**
         * Emit mul acc i32 vec.
         * @param code the code value
         * @param aSlot the a slot value
         * @param bSlot the b slot value
         * @param accSlot the acc slot value
         * @param tmpVecSlot the tmp vec slot value
         */
        public void emitMulAccI32Vec(CodeBuilder code, int aSlot, int bSlot, int accSlot, int tmpVecSlot) {
            emitBinary(code, "VECTOR_OP_MUL", aSlot, bSlot, tmpVecSlot, "mulImpl");
            emitBinary(code, "VECTOR_OP_ADD", accSlot, tmpVecSlot, accSlot, "addImpl");
        }

        private void emitBinary(CodeBuilder code, String opField, int aSlot, int bSlot, int outSlot, String implName) {
            code.getstatic(CD_OPS, opField, CD_INT);
            code.ldc(CD_INT8_PAYLOAD);
            code.aconst_null();
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_INT, "binaryOp");
            code.getstatic(CD_OPS, "LENGTH", CD_INT);
            code.aload(aSlot);
            code.aload(bSlot);
            code.aconst_null();
            emitLambda(code, "apply", CD_BINARY_OP, binarySam, implName, binarySam);
            code.invokestatic(CD_VS, "binaryOp", binaryDesc);
            code.checkcast(CD_INT8_PAYLOAD);
            code.astore(outSlot);
        }

        @Override
        /**
         * Emit broadcast i32 vec.
         * @param code the code value
         * @param scalarSlot the scalar slot value
         * @param outVecSlot the out vec slot value
         */
        public void emitBroadcastI32Vec(CodeBuilder code, int scalarSlot, int outVecSlot) {
            if (useBroadcast) {
                code.ldc(CD_INT8_PAYLOAD);
                VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_INT, "fromBitsCoerced");
                code.getstatic(CD_OPS, "LENGTH", CD_INT);
                code.iload(scalarSlot);
                code.i2l();
                code.ldc(0xFFFF_FFFFL);
                code.land();
                code.getstatic(CD_OPS, "MODE_BROADCAST", CD_INT);
                code.aconst_null();
                emitLambda(code, "fromBits", CD_FROM_BITS_OP, fromBitsSam, "broadcastI32Impl", fromBitsSam);
                code.invokestatic(CD_VS, "fromBitsCoerced", fromBitsDesc);
                code.checkcast(CD_INT8_PAYLOAD);
                code.astore(outVecSlot);
            } else {
                code.loadConstant(LANES);
                code.newarray(TypeKind.INT);
                code.astore(outVecSlot);
                for (int lane = 0; lane < LANES; lane++) {
                    code.aload(outVecSlot);
                    code.loadConstant(lane);
                    code.iload(scalarSlot);
                    code.iastore();
                }
                code.new_(CD_INT8_PAYLOAD);
                code.dup();
                code.aload(outVecSlot);
                code.invokespecial(CD_INT8_PAYLOAD, "<init>", MTD_INT_PAYLOAD_CTOR);
                code.astore(outVecSlot);
            }
        }

        @Override
        /**
         * Emit broadcast i32 bits vec.
         * @param code the code value
         * @param bits the bits value
         * @param outVecSlot the out vec slot value
         */
        public void emitBroadcastI32BitsVec(CodeBuilder code, long bits, int outVecSlot) {
            if (useBroadcast) {
                code.ldc(CD_INT8_PAYLOAD);
                VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_INT, "fromBitsCoerced");
                code.getstatic(CD_OPS, "LENGTH", CD_INT);
                code.ldc(bits & 0xFFFF_FFFFL);
                code.getstatic(CD_OPS, "MODE_BROADCAST", CD_INT);
                code.aconst_null();
                emitLambda(code, "fromBits", CD_FROM_BITS_OP, fromBitsSam, "broadcastI32Impl", fromBitsSam);
                code.invokestatic(CD_VS, "fromBitsCoerced", fromBitsDesc);
                code.checkcast(CD_INT8_PAYLOAD);
                code.astore(outVecSlot);
            } else {
                int val = (int) bits;
                code.loadConstant(LANES);
                code.newarray(TypeKind.INT);
                code.astore(outVecSlot);
                for (int lane = 0; lane < LANES; lane++) {
                    code.aload(outVecSlot);
                    code.loadConstant(lane);
                    code.loadConstant(val);
                    code.iastore();
                }
                code.new_(CD_INT8_PAYLOAD);
                code.dup();
                code.aload(outVecSlot);
                code.invokespecial(CD_INT8_PAYLOAD, "<init>", MTD_INT_PAYLOAD_CTOR);
                code.astore(outVecSlot);
            }
        }

        @Override
        /**
         * Returns whether compare blend is available.
         * @return {@code true} if the condition holds
         */
        public boolean hasCompareBlend() {
            return compareDesc != null && blendDesc != null && compareSam != null && blendSam != null;
        }

        @Override
        /**
         * Emit compare i32 vec.
         * @param code the code value
         * @param predTag the pred tag value
         * @param aSlot the a slot value
         * @param bSlot the b slot value
         * @param maskOutSlot the mask out slot value
         */
        public void emitCompareI32Vec(CodeBuilder code, int predTag, int aSlot, int bSlot, int maskOutSlot) {
            if (!hasCompareBlend()) {
                throw new UnsupportedOperationException("compare/blend not supported by this emitter");
            }
            code.loadConstant(predTag);
            code.ldc(CD_INT8_PAYLOAD);
            code.ldc(CD_MASK_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_INT, "compare");
            code.getstatic(CD_OPS, "LENGTH", CD_INT);
            code.aload(aSlot);
            code.aload(bSlot);
            code.aconst_null();
            emitLambda(code, "apply", CD_COMPARE_OP, compareSam, "compareImpl", compareSam);
            code.invokestatic(CD_VS, "compare", compareDesc);
            code.checkcast(CD_MASK_PAYLOAD);
            code.astore(maskOutSlot);
        }

        @Override
        /**
         * Emit blend i32 vec.
         * @param code the code value
         * @param falseVecSlot the false vec slot value
         * @param trueVecSlot the true vec slot value
         * @param maskSlot the mask slot value
         * @param outSlot the out slot value
         */
        public void emitBlendI32Vec(CodeBuilder code, int falseVecSlot, int trueVecSlot, int maskSlot, int outSlot) {
            if (!hasCompareBlend()) {
                throw new UnsupportedOperationException("compare/blend not supported by this emitter");
            }
            code.ldc(CD_INT8_PAYLOAD);
            code.ldc(CD_MASK_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_INT, "blend");
            code.getstatic(CD_OPS, "LENGTH", CD_INT);
            code.aload(falseVecSlot);
            code.aload(trueVecSlot);
            code.aload(maskSlot);
            emitLambda(code, "apply", CD_BLEND_OP, blendSam, "blendImpl", blendSam);
            code.invokestatic(CD_VS, "blend", blendDesc);
            code.checkcast(CD_INT8_PAYLOAD);
            code.astore(outSlot);
        }

        @Override
        /**
         * Emit load strided i32 vec.
         * @param code the code value
         * @param addrSlot the addr slot value
         * @param byteOffsetSlot the byte offset slot value
         * @param byteStrideSlot the byte stride slot value
         * @param outVecSlot the out vec slot value
         */
        public void emitLoadStridedI32Vec(CodeBuilder code, int addrSlot, int byteOffsetSlot, int byteStrideSlot, int outVecSlot) {
            code.lload(addrSlot);
            code.lload(byteOffsetSlot);
            code.lload(byteStrideSlot);
            code.invokestatic(CD_OPS, "loadStridedI32", MethodTypeDesc.of(CD_OBJECT, CD_LONG, CD_LONG, CD_LONG));
            code.checkcast(CD_INT8_PAYLOAD);
            code.astore(outVecSlot);
        }

        @Override
        /**
         * Emit store strided i32 vec.
         * @param code the code value
         * @param addrSlot the addr slot value
         * @param byteOffsetSlot the byte offset slot value
         * @param byteStrideSlot the byte stride slot value
         * @param valueVecSlot the value vec slot value
         */
        public void emitStoreStridedI32Vec(CodeBuilder code, int addrSlot, int byteOffsetSlot, int byteStrideSlot, int valueVecSlot) {
            code.lload(addrSlot);
            code.lload(byteOffsetSlot);
            code.lload(byteStrideSlot);
            code.aload(valueVecSlot);
            code.invokestatic(CD_OPS, "storeStridedI32", MethodTypeDesc.of(CD_VOID, CD_LONG, CD_LONG, CD_LONG, CD_OBJECT));
        }

        @Override
        /**
         * Emit gather i32 vec.
         * @param code the code value
         * @param baseAddrSlot the base addr slot value
         * @param idxAddrSlot the idx addr slot value
         * @param idxByteOffsetSlot the idx byte offset slot value
         * @param outVecSlot the out vec slot value
         */
        public void emitGatherI32Vec(CodeBuilder code, int baseAddrSlot, int idxAddrSlot, int idxByteOffsetSlot, int outVecSlot) {
            code.lload(baseAddrSlot);
            code.lload(idxAddrSlot);
            code.lload(idxByteOffsetSlot);
            code.invokestatic(CD_OPS, "gatherI32", MethodTypeDesc.of(CD_OBJECT, CD_LONG, CD_LONG, CD_LONG));
            code.checkcast(CD_INT8_PAYLOAD);
            code.astore(outVecSlot);
        }

        @Override
        /**
         * Emit horizontal sum to i32.
         * @param code the code value
         * @param vecSlot the vec slot value
         * @param scalarAccSlot the scalar acc slot value
         */
        public void emitHorizontalSumToI32(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            if (useCoercedReduction) {
                code.iload(scalarAccSlot);
                code.getstatic(CD_OPS, "VECTOR_OP_ADD", CD_INT);
                code.ldc(CD_INT8_PAYLOAD);
                code.aconst_null();
                VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_INT, "reductionCoerced");
                code.getstatic(CD_OPS, "LENGTH", CD_INT);
                code.aload(vecSlot);
                code.aconst_null();
                emitLambda(code, "apply", CD_REDUCTION_OP, reductionSam, "sumReduceImpl", reductionSam);
                code.invokestatic(CD_VS, "reductionCoerced", reductionDesc);
                code.l2i();
                code.iadd();
                code.istore(scalarAccSlot);
            } else {
                code.aload(vecSlot);
                code.invokevirtual(CD_INT8_PAYLOAD, "vec", MTD_INT_PAYLOAD_VEC);
                code.astore(vecSlot);
                for (int lane = 0; lane < LANES; lane++) {
                    code.iload(scalarAccSlot);
                    code.aload(vecSlot);
                    code.loadConstant(lane);
                    code.iaload();
                    code.iadd();
                    code.istore(scalarAccSlot);
                }
            }
        }

        @Override
        /**
         * Emit min i32 vec.
         * @param code the code value
         * @param aSlot the a slot value
         * @param bSlot the b slot value
         * @param outSlot the out slot value
         */
        public void emitMinI32Vec(CodeBuilder code, int aSlot, int bSlot, int outSlot) {
            emitBinary(code, "VECTOR_OP_MIN", aSlot, bSlot, outSlot, "minImpl");
        }

        @Override
        /**
         * Emit max i32 vec.
         * @param code the code value
         * @param aSlot the a slot value
         * @param bSlot the b slot value
         * @param outSlot the out slot value
         */
        public void emitMaxI32Vec(CodeBuilder code, int aSlot, int bSlot, int outSlot) {
            emitBinary(code, "VECTOR_OP_MAX", aSlot, bSlot, outSlot, "maxImpl");
        }

        @Override
        /**
         * Emit horizontal min to i32.
         * @param code the code value
         * @param vecSlot the vec slot value
         * @param scalarAccSlot the scalar acc slot value
         */
        public void emitHorizontalMinToI32(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            emitHorizontalMinMaxToI32(code, vecSlot, scalarAccSlot, true);
        }

        @Override
        /**
         * Emit horizontal max to i32.
         * @param code the code value
         * @param vecSlot the vec slot value
         * @param scalarAccSlot the scalar acc slot value
         */
        public void emitHorizontalMaxToI32(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            emitHorizontalMinMaxToI32(code, vecSlot, scalarAccSlot, false);
        }

        private void emitHorizontalMinMaxToI32(CodeBuilder code, int vecSlot, int scalarAccSlot, boolean isMin) {
            if (useCoercedReduction) {
                code.iload(scalarAccSlot);
                code.getstatic(CD_OPS, isMin ? "VECTOR_OP_MIN" : "VECTOR_OP_MAX", CD_INT);
                code.ldc(CD_INT8_PAYLOAD);
                code.aconst_null();
                VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_INT, "reductionCoerced");
                code.getstatic(CD_OPS, "LENGTH", CD_INT);
                code.aload(vecSlot);
                code.aconst_null();
                emitLambda(code, "apply", CD_REDUCTION_OP, reductionSam,
                        isMin ? "minReduceImpl" : "maxReduceImpl", reductionSam);
                code.invokestatic(CD_VS, "reductionCoerced", reductionDesc);
                code.l2i();
                code.invokestatic(CD_MATH, isMin ? "min" : "max", isMin ? MTD_MATH_MIN_I : MTD_MATH_MAX_I);
                code.istore(scalarAccSlot);
            } else {
                code.aload(vecSlot);
                code.invokevirtual(CD_INT8_PAYLOAD, "vec", MTD_INT_PAYLOAD_VEC);
                code.astore(vecSlot);
                for (int lane = 0; lane < LANES; lane++) {
                    code.iload(scalarAccSlot);
                    code.aload(vecSlot);
                    code.loadConstant(lane);
                    code.iaload();
                    code.invokestatic(CD_MATH, isMin ? "min" : "max", isMin ? MTD_MATH_MIN_I : MTD_MATH_MAX_I);
                    code.istore(scalarAccSlot);
                }
            }
        }
    }

    private static void addIntConstant(ClassBuilder cb, String name, int value) {
        cb.withField(name, CD_INT, fb -> {
            fb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
            fb.with(ConstantValueAttribute.of(value));
        });
    }

    private static void addLoadHeapI32Impl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("loadHeapI32Impl", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.loadConstant(LANES);
                code.newarray(TypeKind.INT);
                code.astore(4);
                for (int i = 0; i < LANES; i++) {
                    code.aload(4);
                    code.loadConstant(i);
                    code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                    code.aload(0);
                    code.lload(1);
                    code.loadConstant((long) i * Integer.BYTES);
                    code.ladd();
                    code.invokevirtual(CD_UNSAFE, "getIntUnaligned", MTD_UNSAFE_GET_INT_UNALIGNED);
                    code.iastore();
                }
                code.new_(CD_INT8_PAYLOAD);
                code.dup();
                code.aload(4);
                code.invokespecial(CD_INT8_PAYLOAD, "<init>", MTD_INT_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }

    private static void addLoadI32Impl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("loadI32Impl", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.lload(1);
                code.lstore(4);
                code.loadConstant(LANES);
                code.newarray(TypeKind.INT);
                code.astore(6);
                for (int i = 0; i < LANES; i++) {
                    code.aload(6);
                    code.loadConstant(i);
                    code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                    code.aconst_null();
                    code.lload(4);
                    code.loadConstant((long) i * Integer.BYTES);
                    code.ladd();
                    code.invokevirtual(CD_UNSAFE, "getIntUnaligned", MTD_UNSAFE_GET_INT_UNALIGNED);
                    code.iastore();
                }
                code.new_(CD_INT8_PAYLOAD);
                code.dup();
                code.aload(6);
                code.invokespecial(CD_INT8_PAYLOAD, "<init>", MTD_INT_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }

    private static void addLoadByteImpl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("loadByteImpl", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.lload(1);
                code.lstore(4);
                code.loadConstant(LANES);
                code.newarray(TypeKind.BYTE);
                code.astore(6);
                for (int i = 0; i < LANES; i++) {
                    code.aload(6);
                    code.loadConstant(i);
                    code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                    code.aconst_null();
                    code.lload(4);
                    code.loadConstant((long) i);
                    code.ladd();
                    code.invokevirtual(CD_UNSAFE, "getByte", MTD_UNSAFE_GET_BYTE);
                    code.bastore();
                }
                code.new_(CD_BYTE8_PAYLOAD);
                code.dup();
                code.aload(6);
                code.invokespecial(CD_BYTE8_PAYLOAD, "<init>", MTD_BYTE_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }

    private static void addCastByteToI32Impl(ClassBuilder cb, String name, MethodTypeDesc samDesc, boolean signed) {
        cb.withMethod(name, samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(0);
                code.checkcast(CD_BYTE8_PAYLOAD);
                code.invokevirtual(CD_BYTE8_PAYLOAD, "vec", MTD_BYTE_PAYLOAD_VEC);
                code.astore(2);
                code.loadConstant(LANES);
                code.newarray(TypeKind.INT);
                code.astore(3);
                for (int i = 0; i < LANES; i++) {
                    code.aload(3);
                    code.loadConstant(i);
                    code.aload(2);
                    code.loadConstant(i);
                    code.baload();
                    if (!signed) {
                        code.sipush(0xFF);
                        code.iand();
                    }
                    code.iastore();
                }
                code.new_(CD_INT8_PAYLOAD);
                code.dup();
                code.aload(3);
                code.invokespecial(CD_INT8_PAYLOAD, "<init>", MTD_INT_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }

    private static void addBroadcastI32Impl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("broadcastI32Impl", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.lload(0);
                code.l2i();
                code.istore(3);
                code.loadConstant(LANES);
                code.newarray(TypeKind.INT);
                code.astore(4);
                for (int i = 0; i < LANES; i++) {
                    code.aload(4);
                    code.loadConstant(i);
                    code.iload(3);
                    code.iastore();
                }
                code.new_(CD_INT8_PAYLOAD);
                code.dup();
                code.aload(4);
                code.invokespecial(CD_INT8_PAYLOAD, "<init>", MTD_INT_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }

    private static MethodTypeDesc findFromBitsDescriptor(Class<?> owner) throws NoSuchMethodException {
        if (!VectorSupportAbi.hasOp("fromBitsCoerced")) throw new NoSuchMethodException(owner.getName() + "." + "fromBitsCoerced" + " with expected signature");
        return VectorSupportAbi.methodTypeDesc("fromBitsCoerced");
    }

    private static MethodTypeDesc findFromBitsSam() throws Exception {
        Class<?> owner = Class.forName(FROM_BITS_OP_NAME, false, null);
        for (Method m : owner.getDeclaredMethods()) {
            if (!m.getName().equals("fromBits") || m.getParameterCount() != 2 || m.isSynthetic() || m.isBridge()) continue;
            Class<?>[] p = m.getParameterTypes();
            if (p[0] == long.class && !p[1].isPrimitive() && !m.getReturnType().isPrimitive()) {
                return descriptorOf(m);
            }
        }
        throw new NoSuchMethodException(FROM_BITS_OP_NAME + ".fromBits/2 with expected signature");
    }

    private static MethodTypeDesc findConvertDescriptor(Class<?> owner) throws NoSuchMethodException {
        if (!VectorSupportAbi.hasOp("convert")) throw new NoSuchMethodException(owner.getName() + "." + "convert" + " with expected signature");
        return VectorSupportAbi.methodTypeDesc("convert");
    }

    private static MethodTypeDesc findConvertSam() throws Exception {
        Class<?> owner = Class.forName(CONVERT_OP_NAME, false, null);
        for (Method m : owner.getDeclaredMethods()) {
            if (!m.getName().equals("apply") || m.getParameterCount() != 2 || m.isSynthetic() || m.isBridge()) continue;
            Class<?>[] p = m.getParameterTypes();
            if (!p[0].isPrimitive() && !p[1].isPrimitive() && !m.getReturnType().isPrimitive()) {
                return descriptorOf(m);
            }
        }
        throw new NoSuchMethodException(CONVERT_OP_NAME + ".apply/2 with expected signature");
    }

    private static void addLoadI8WidenedImpl(ClassBuilder cb, String name, MethodTypeDesc samDesc, boolean signed) {
        cb.withMethod(name, samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.lload(1);
                code.lstore(4);
                code.loadConstant(LANES);
                code.newarray(TypeKind.INT);
                code.astore(6);
                for (int i = 0; i < LANES; i++) {
                    code.aload(6);
                    code.loadConstant(i);
                    code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                    code.aconst_null();
                    code.lload(4);
                    code.loadConstant((long) i);
                    code.ladd();
                    code.invokevirtual(CD_UNSAFE, "getByte", MTD_UNSAFE_GET_BYTE);
                    if (!signed) {
                        code.sipush(0xFF);
                        code.iand();
                    }
                    code.iastore();
                }
                code.new_(CD_INT8_PAYLOAD);
                code.dup();
                code.aload(6);
                code.invokespecial(CD_INT8_PAYLOAD, "<init>", MTD_INT_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }

    private static void addStoreHeapI32Impl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("storeHeapI32Sam", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(3);
                code.checkcast(CD_INT8_PAYLOAD);
                code.invokevirtual(CD_INT8_PAYLOAD, "vec", MTD_INT_PAYLOAD_VEC);
                code.astore(4);
                code.iconst_0();
                code.istore(5);
                Label loop = code.newLabel();
                Label done = code.newLabel();
                code.labelBinding(loop);
                code.iload(5);
                code.loadConstant(LANES);
                code.if_icmpge(done);
                code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                code.aload(0);
                code.lload(1);
                code.iload(5);
                code.i2l();
                code.loadConstant((long) Integer.BYTES);
                code.lmul();
                code.ladd();
                code.aload(4);
                code.iload(5);
                code.iaload();
                code.invokevirtual(CD_UNSAFE, "putIntUnaligned", MTD_UNSAFE_PUT_INT_UNALIGNED);
                code.iinc(5, 1);
                code.goto_(loop);
                code.labelBinding(done);
                code.return_(TypeKind.VOID);
            });
        });
    }

    private static void addStoreImpl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("storeSam", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.lload(1);
                code.loadConstant(LANES);
                code.aload(3);
                code.invokestatic(CD_OPS, "storeImpl", MTD_STORE_IMPL);
                code.return_(TypeKind.VOID);
            });
        });
        cb.withMethod("storeImpl", MTD_STORE_IMPL, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                Label loop = code.newLabel();
                Label done = code.newLabel();
                code.aload(3);
                code.checkcast(CD_INT8_PAYLOAD);
                code.invokevirtual(CD_INT8_PAYLOAD, "vec", MTD_INT_PAYLOAD_VEC);
                code.astore(4);
                code.iconst_0();
                code.istore(5);
                code.labelBinding(loop);
                code.iload(5);
                code.iload(2);
                code.if_icmpge(done);
                code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                code.aconst_null();
                code.lload(0);
                code.iload(5);
                code.i2l();
                code.iconst_2();
                code.lshl();
                code.ladd();
                code.aload(4);
                code.iload(5);
                code.iaload();
                code.invokevirtual(CD_UNSAFE, "putIntUnaligned", MTD_UNSAFE_PUT_INT_UNALIGNED);
                code.iinc(5, 1);
                code.goto_(loop);
                code.labelBinding(done);
                code.return_(TypeKind.VOID);
            });
        });
    }

    private static void addBinaryImpl(ClassBuilder cb, String name, MethodTypeDesc samDesc, int opKind) {
        cb.withMethod(name, samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(0);
                code.checkcast(CD_INT8_PAYLOAD);
                code.invokevirtual(CD_INT8_PAYLOAD, "vec", MTD_INT_PAYLOAD_VEC);
                code.astore(3);
                code.aload(1);
                code.checkcast(CD_INT8_PAYLOAD);
                code.invokevirtual(CD_INT8_PAYLOAD, "vec", MTD_INT_PAYLOAD_VEC);
                code.astore(4);
                code.loadConstant(LANES);
                code.newarray(TypeKind.INT);
                code.astore(5);
                for (int i = 0; i < LANES; i++) {
                    code.aload(5);
                    code.loadConstant(i);
                    code.aload(3);
                    code.loadConstant(i);
                    code.iaload();
                    code.aload(4);
                    code.loadConstant(i);
                    code.iaload();
                    switch (opKind) {
                        case OP_ADD -> code.iadd();
                        case OP_SUB -> code.isub();
                        case OP_MUL -> code.imul();
                        case OP_MIN -> code.invokestatic(CD_MATH, "min", MTD_MATH_MIN_I);
                        case OP_MAX -> code.invokestatic(CD_MATH, "max", MTD_MATH_MAX_I);
                        case OP_AND -> code.iand();
                        case OP_OR -> code.ior();
                        case OP_XOR -> code.ixor();
                        default -> throw new IllegalArgumentException("Unknown opKind: " + opKind);
                    }
                    code.iastore();
                }
                code.new_(CD_INT8_PAYLOAD);
                code.dup();
                code.aload(5);
                code.invokespecial(CD_INT8_PAYLOAD, "<init>", MTD_INT_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }

    private static void addSumReduceImpl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("sumReduceImpl", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(0);
                code.checkcast(CD_INT8_PAYLOAD);
                code.invokevirtual(CD_INT8_PAYLOAD, "vec", MTD_INT_PAYLOAD_VEC);
                code.astore(2);
                code.iconst_0();
                code.istore(3);
                for (int i = 0; i < LANES; i++) {
                    code.iload(3);
                    code.aload(2);
                    code.loadConstant(i);
                    code.iaload();
                    code.iadd();
                    code.istore(3);
                }
                code.iload(3);
                code.i2l();
                code.lreturn();
            });
        });
    }

    private static void addMinMaxReduceImpl(ClassBuilder cb, String name, MethodTypeDesc samDesc, boolean isMin) {
        cb.withMethod(name, samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(0);
                code.checkcast(CD_INT8_PAYLOAD);
                code.invokevirtual(CD_INT8_PAYLOAD, "vec", MTD_INT_PAYLOAD_VEC);
                code.astore(2);
                code.loadConstant(isMin ? Integer.MAX_VALUE : Integer.MIN_VALUE);
                code.istore(3);
                for (int i = 0; i < LANES; i++) {
                    code.iload(3);
                    code.aload(2);
                    code.loadConstant(i);
                    code.iaload();
                    code.invokestatic(CD_MATH, isMin ? "min" : "max", isMin ? MTD_MATH_MIN_I : MTD_MATH_MAX_I);
                    code.istore(3);
                }
                code.iload(3);
                code.i2l();
                code.lreturn();
            });
        });
    }

    private static void addCompareImpl(ClassBuilder cb, MethodTypeDesc samDesc) {
        MethodTypeDesc cmpUnsignedMtd = MethodTypeDesc.of(CD_INT, CD_INT, CD_INT);
        cb.withMethod("compareImpl", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(1);
                code.checkcast(CD_INT8_PAYLOAD);
                code.invokevirtual(CD_INT8_PAYLOAD, "vec", MTD_INT_PAYLOAD_VEC);
                code.astore(4);
                code.aload(2);
                code.checkcast(CD_INT8_PAYLOAD);
                code.invokevirtual(CD_INT8_PAYLOAD, "vec", MTD_INT_PAYLOAD_VEC);
                code.astore(5);
                code.loadConstant(LANES);
                code.newarray(TypeKind.BOOLEAN);
                code.astore(6);
                for (int i = 0; i < LANES; i++) {
                    Label isTrue = code.newLabel();
                    Label isFalse = code.newLabel();
                    Label next = code.newLabel();
                    Label cNe = code.newLabel();
                    Label cLt = code.newLabel();
                    Label cLe = code.newLabel();
                    Label cGt = code.newLabel();
                    Label cGe = code.newLabel();
                    Label cUlt = code.newLabel();
                    Label cUle = code.newLabel();
                    Label cUgt = code.newLabel();
                    Label cUge = code.newLabel();

                    code.iload(0); code.loadConstant(0); code.if_icmpne(cNe);
                    code.aload(4); code.loadConstant(i); code.iaload();
                    code.aload(5); code.loadConstant(i); code.iaload();
                    code.if_icmpeq(isTrue); code.goto_(isFalse);

                    code.labelBinding(cNe);
                    code.iload(0); code.loadConstant(4); code.if_icmpne(cLt);
                    code.aload(4); code.loadConstant(i); code.iaload();
                    code.aload(5); code.loadConstant(i); code.iaload();
                    code.if_icmpne(isTrue); code.goto_(isFalse);

                    code.labelBinding(cLt);
                    code.iload(0); code.loadConstant(3); code.if_icmpne(cLe);
                    code.aload(4); code.loadConstant(i); code.iaload();
                    code.aload(5); code.loadConstant(i); code.iaload();
                    code.if_icmplt(isTrue); code.goto_(isFalse);

                    code.labelBinding(cLe);
                    code.iload(0); code.loadConstant(5); code.if_icmpne(cGt);
                    code.aload(4); code.loadConstant(i); code.iaload();
                    code.aload(5); code.loadConstant(i); code.iaload();
                    code.if_icmple(isTrue); code.goto_(isFalse);

                    code.labelBinding(cGt);
                    code.iload(0); code.loadConstant(1); code.if_icmpne(cGe);
                    code.aload(4); code.loadConstant(i); code.iaload();
                    code.aload(5); code.loadConstant(i); code.iaload();
                    code.if_icmpgt(isTrue); code.goto_(isFalse);

                    code.labelBinding(cGe);
                    code.iload(0); code.loadConstant(7); code.if_icmpne(cUlt);
                    code.aload(4); code.loadConstant(i); code.iaload();
                    code.aload(5); code.loadConstant(i); code.iaload();
                    code.if_icmpge(isTrue); code.goto_(isFalse);

                    code.labelBinding(cUlt);
                    code.iload(0); code.loadConstant(19); code.if_icmpne(cUle);
                    code.aload(4); code.loadConstant(i); code.iaload();
                    code.aload(5); code.loadConstant(i); code.iaload();
                    code.invokestatic(CD_INT_WRAPPER, "compareUnsigned", cmpUnsignedMtd);
                    code.iflt(isTrue); code.goto_(isFalse);

                    code.labelBinding(cUle);
                    code.iload(0); code.loadConstant(21); code.if_icmpne(cUgt);
                    code.aload(4); code.loadConstant(i); code.iaload();
                    code.aload(5); code.loadConstant(i); code.iaload();
                    code.invokestatic(CD_INT_WRAPPER, "compareUnsigned", cmpUnsignedMtd);
                    code.ifle(isTrue); code.goto_(isFalse);

                    code.labelBinding(cUgt);
                    code.iload(0); code.loadConstant(17); code.if_icmpne(cUge);
                    code.aload(4); code.loadConstant(i); code.iaload();
                    code.aload(5); code.loadConstant(i); code.iaload();
                    code.invokestatic(CD_INT_WRAPPER, "compareUnsigned", cmpUnsignedMtd);
                    code.ifgt(isTrue); code.goto_(isFalse);

                    code.labelBinding(cUge);
                    code.iload(0); code.loadConstant(23); code.if_icmpne(isFalse);
                    code.aload(4); code.loadConstant(i); code.iaload();
                    code.aload(5); code.loadConstant(i); code.iaload();
                    code.invokestatic(CD_INT_WRAPPER, "compareUnsigned", cmpUnsignedMtd);
                    code.ifge(isTrue); code.goto_(isFalse);

                    code.labelBinding(isTrue);
                    code.aload(6); code.loadConstant(i); code.iconst_1(); code.bastore();
                    code.goto_(next);
                    code.labelBinding(isFalse);
                    code.aload(6); code.loadConstant(i); code.iconst_0(); code.bastore();
                    code.labelBinding(next);
                }
                code.new_(CD_MASK_PAYLOAD);
                code.dup();
                code.aload(6);
                code.invokespecial(CD_MASK_PAYLOAD, "<init>", MTD_MASK_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }

    private static void addBlendImpl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("blendImpl", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(0);
                code.checkcast(CD_INT8_PAYLOAD);
                code.invokevirtual(CD_INT8_PAYLOAD, "vec", MTD_INT_PAYLOAD_VEC);
                code.astore(3);
                code.aload(1);
                code.checkcast(CD_INT8_PAYLOAD);
                code.invokevirtual(CD_INT8_PAYLOAD, "vec", MTD_INT_PAYLOAD_VEC);
                code.astore(4);
                code.aload(2);
                code.checkcast(CD_MASK_PAYLOAD);
                code.invokevirtual(CD_MASK_PAYLOAD, "mask", MTD_MASK_PAYLOAD_ARR);
                code.astore(5);
                code.loadConstant(LANES);
                code.newarray(TypeKind.INT);
                code.astore(6);
                for (int i = 0; i < LANES; i++) {
                    Label pickFalse = code.newLabel();
                    Label done = code.newLabel();
                    code.aload(6);
                    code.loadConstant(i);
                    code.aload(5);
                    code.loadConstant(i);
                    code.baload();
                    code.ifeq(pickFalse);
                    code.aload(4);
                    code.loadConstant(i);
                    code.iaload();
                    code.goto_(done);
                    code.labelBinding(pickFalse);
                    code.aload(3);
                    code.loadConstant(i);
                    code.iaload();
                    code.labelBinding(done);
                    code.iastore();
                }
                code.new_(CD_INT8_PAYLOAD);
                code.dup();
                code.aload(6);
                code.invokespecial(CD_INT8_PAYLOAD, "<init>", MTD_INT_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }

    private static void addLoadStridedI32Impl(ClassBuilder cb) {
        cb.withMethod("loadStridedI32", MethodTypeDesc.of(CD_OBJECT, CD_LONG, CD_LONG, CD_LONG),
                ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
                    annotateForceInline(mb);
                    mb.withCode(code -> {
                        code.lload(0);
                        code.lload(2);
                        code.ladd();
                        code.lstore(6);
                        code.loadConstant(LANES);
                        code.newarray(TypeKind.INT);
                        code.astore(8);
                        for (int i = 0; i < LANES; i++) {
                            code.aload(8);
                            code.loadConstant(i);
                            code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                            code.aconst_null();
                            code.lload(6);
                            if (i != 0) {
                                code.lload(4);
                                if (i != 1) {
                                    code.ldc((long) i);
                                    code.lmul();
                                }
                                code.ladd();
                            }
                            code.invokevirtual(CD_UNSAFE, "getIntUnaligned", MTD_UNSAFE_GET_INT_UNALIGNED);
                            code.iastore();
                        }
                        code.new_(CD_INT8_PAYLOAD);
                        code.dup();
                        code.aload(8);
                        code.invokespecial(CD_INT8_PAYLOAD, "<init>", MTD_INT_PAYLOAD_CTOR);
                        code.areturn();
                    });
                });
    }

    private static void addStoreStridedI32Impl(ClassBuilder cb) {
        cb.withMethod("storeStridedI32", MethodTypeDesc.of(CD_VOID, CD_LONG, CD_LONG, CD_LONG, CD_OBJECT),
                ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
                    annotateForceInline(mb);
                    mb.withCode(code -> {
                        code.lload(0);
                        code.lload(2);
                        code.ladd();
                        code.lstore(7);
                        code.aload(6);
                        code.checkcast(CD_INT8_PAYLOAD);
                        code.invokevirtual(CD_INT8_PAYLOAD, "vec", MTD_INT_PAYLOAD_VEC);
                        code.astore(9);
                        for (int i = 0; i < LANES; i++) {
                            code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                            code.aconst_null();
                            code.lload(7);
                            if (i != 0) {
                                code.lload(4);
                                if (i != 1) {
                                    code.ldc((long) i);
                                    code.lmul();
                                }
                                code.ladd();
                            }
                            code.aload(9);
                            code.loadConstant(i);
                            code.iaload();
                            code.invokevirtual(CD_UNSAFE, "putIntUnaligned", MTD_UNSAFE_PUT_INT_UNALIGNED);
                        }
                        code.return_(TypeKind.VOID);
                    });
                });
    }

    private static void addGatherI32Impl(ClassBuilder cb) {
        cb.withMethod("gatherI32", MethodTypeDesc.of(CD_OBJECT, CD_LONG, CD_LONG, CD_LONG),
                ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
                    annotateForceInline(mb);
                    mb.withCode(code -> {
                        code.lload(2);
                        code.lload(4);
                        code.ladd();
                        code.lstore(6);
                        code.loadConstant(LANES);
                        code.newarray(TypeKind.INT);
                        code.astore(8);
                        for (int i = 0; i < LANES; i++) {
                            code.aload(8);
                            code.loadConstant(i);
                            code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                            code.aconst_null();
                            code.lload(0);
                            code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                            code.aconst_null();
                            code.lload(6);
                            if (i != 0) {
                                code.ldc((long) i * 4L);
                                code.ladd();
                            }
                            code.invokevirtual(CD_UNSAFE, "getIntUnaligned", MTD_UNSAFE_GET_INT_UNALIGNED);
                            code.i2l();
                            code.ldc(4L);
                            code.lmul();
                            code.ladd();
                            code.invokevirtual(CD_UNSAFE, "getIntUnaligned", MTD_UNSAFE_GET_INT_UNALIGNED);
                            code.iastore();
                        }
                        code.new_(CD_INT8_PAYLOAD);
                        code.dup();
                        code.aload(8);
                        code.invokespecial(CD_INT8_PAYLOAD, "<init>", MTD_INT_PAYLOAD_CTOR);
                        code.areturn();
                    });
                });
    }

    private static MethodTypeDesc findCompareDescriptor(Class<?> owner) throws NoSuchMethodException {
        if (!VectorSupportAbi.hasOp("compare")) throw new NoSuchMethodException(owner.getName() + "." + "compare" + " with expected signature");
        return VectorSupportAbi.methodTypeDesc("compare");
    }

    private static MethodTypeDesc findBlendDescriptor(Class<?> owner) throws NoSuchMethodException {
        if (!VectorSupportAbi.hasOp("blend")) throw new NoSuchMethodException(owner.getName() + "." + "blend" + " with expected signature");
        return VectorSupportAbi.methodTypeDesc("blend");
    }

    private static MethodTypeDesc findCompareSam() throws Exception {
        Class<?> owner = Class.forName(COMPARE_OP_NAME, false, null);
        for (Method m : owner.getDeclaredMethods()) {
            if (!m.getName().equals("apply") || m.getParameterCount() != 4 || m.isSynthetic() || m.isBridge()) continue;
            Class<?>[] p = m.getParameterTypes();
            if (p[0] == int.class && !p[1].isPrimitive() && !p[2].isPrimitive() && !p[3].isPrimitive()
                    && !m.getReturnType().isPrimitive()) {
                return descriptorOf(m);
            }
        }
        throw new NoSuchMethodException(COMPARE_OP_NAME + ".apply/4 with expected signature");
    }

    private static MethodTypeDesc findBlendSam() throws Exception {
        Class<?> owner = Class.forName(BLEND_OP_NAME, false, null);
        for (Method m : owner.getDeclaredMethods()) {
            if (!m.getName().equals("apply") || m.getParameterCount() != 3 || m.isSynthetic() || m.isBridge()) continue;
            Class<?>[] p = m.getParameterTypes();
            if (!p[0].isPrimitive() && !p[1].isPrimitive() && !p[2].isPrimitive()
                    && !m.getReturnType().isPrimitive()) {
                return descriptorOf(m);
            }
        }
        throw new NoSuchMethodException(BLEND_OP_NAME + ".apply/3 with expected signature");
    }

    private static void emitLambda(CodeBuilder code, String samName, ClassDesc ifaceDesc,
                                   MethodTypeDesc samDesc, String implName, MethodTypeDesc implDesc) {
        DirectMethodHandleDesc impl = MethodHandleDesc.ofMethod(
                DirectMethodHandleDesc.Kind.STATIC, CD_OPS, implName, implDesc);
        DynamicCallSiteDesc callSite = DynamicCallSiteDesc.of(
                BSM_METAFACTORY,
                samName,
                MethodTypeDesc.of(ifaceDesc),
                samDesc,
                impl,
                samDesc);
        code.invokedynamic(callSite);
    }

    private static int staticInt(Class<?> owner, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        return intrinsic.internal.misc.Unsafe.getInt(
                intrinsic.internal.misc.Unsafe.staticFieldBase(field),
                intrinsic.internal.misc.Unsafe.staticFieldOffset(field));
    }

    private static int staticIntOrDefault(Class<?> owner, String name, int fallback) {
        try {
            return staticInt(owner, name);
        } catch (NoSuchFieldException ignored) {
            return fallback;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to read " + owner.getName() + "." + name, e);
        }
    }

    private static MethodTypeDesc findLoadDescriptor(Class<?> owner) throws NoSuchMethodException {
        if (!VectorSupportAbi.hasOp("load")) throw new NoSuchMethodException(owner.getName() + "." + "load" + " with expected signature");
        return VectorSupportAbi.methodTypeDesc("load");
    }

    private static MethodTypeDesc findStoreDescriptor(Class<?> owner) throws NoSuchMethodException {
        if (!VectorSupportAbi.hasOp("store")) throw new NoSuchMethodException(owner.getName() + "." + "store" + " with expected signature");
        return VectorSupportAbi.methodTypeDesc("store");
    }

    private static MethodTypeDesc findBinaryDescriptor(Class<?> owner) throws NoSuchMethodException {
        if (!VectorSupportAbi.hasOp("binaryOp")) throw new NoSuchMethodException(owner.getName() + "." + "binaryOp" + " with expected signature");
        return VectorSupportAbi.methodTypeDesc("binaryOp");
    }

    private static MethodTypeDesc findReductionDescriptor(Class<?> owner) throws NoSuchMethodException {
        if (!VectorSupportAbi.hasOp("reductionCoerced")) throw new NoSuchMethodException(owner.getName() + "." + "reductionCoerced" + " with expected signature");
        return VectorSupportAbi.methodTypeDesc("reductionCoerced");
    }

    private static MethodTypeDesc findLoadSam() throws Exception {
        Class<?> owner = Class.forName(LOAD_OP_NAME, false, null);
        for (Method m : owner.getDeclaredMethods()) {
            if (!m.getName().equals("load") || m.getParameterCount() != 3 || m.isSynthetic() || m.isBridge()) continue;
            Class<?>[] p = m.getParameterTypes();
            if (!p[0].isPrimitive() && p[1] == long.class
                    && p[2] != long.class && p[2] != double.class && p[2] != void.class
                    && !m.getReturnType().isPrimitive()) {
                return descriptorOf(m);
            }
        }
        throw new NoSuchMethodException(LOAD_OP_NAME + ".load/3 with expected signature");
    }

    private static MethodTypeDesc findStoreSam() throws Exception {
        Class<?> owner = Class.forName(STORE_OP_NAME, false, null);
        for (Method m : owner.getDeclaredMethods()) {
            if (!m.getName().equals("store") || m.getParameterCount() != 3 || m.isSynthetic() || m.isBridge()) continue;
            Class<?>[] p = m.getParameterTypes();
            if (!p[0].isPrimitive() && p[1] == long.class && !p[2].isPrimitive()
                    && m.getReturnType() == void.class) {
                return descriptorOf(m);
            }
        }
        throw new NoSuchMethodException(STORE_OP_NAME + ".store/3 with expected signature");
    }

    private static MethodTypeDesc findBinarySam() throws Exception {
        Class<?> owner = Class.forName(BINARY_OP_NAME, false, null);
        for (Method m : owner.getDeclaredMethods()) {
            if (!m.getName().equals("apply") || m.getParameterCount() != 3 || m.isSynthetic() || m.isBridge()) continue;
            Class<?>[] p = m.getParameterTypes();
            if (!p[0].isPrimitive() && !p[1].isPrimitive() && !p[2].isPrimitive()
                    && !m.getReturnType().isPrimitive()) {
                return descriptorOf(m);
            }
        }
        throw new NoSuchMethodException(BINARY_OP_NAME + ".apply/3 with expected signature");
    }

    private static MethodTypeDesc findReductionSam() throws Exception {
        Class<?> owner = Class.forName(REDUCTION_OP_NAME, false, null);
        for (Method m : owner.getDeclaredMethods()) {
            if (!m.getName().equals("apply") || m.getParameterCount() != 2 || m.isSynthetic() || m.isBridge()) continue;
            Class<?>[] p = m.getParameterTypes();
            if (!p[0].isPrimitive() && !p[1].isPrimitive() && m.getReturnType() == long.class) {
                return descriptorOf(m);
            }
        }
        throw new NoSuchMethodException(REDUCTION_OP_NAME + ".apply/2 with expected signature");
    }

    private static MethodTypeDesc descriptorOf(Method method) {
        Class<?>[] parameters = method.getParameterTypes();
        ClassDesc[] parameterDescs = new ClassDesc[parameters.length];
        for (int i = 0; i < parameters.length; i++) {
            parameterDescs[i] = ClassDesc.ofDescriptor(parameters[i].descriptorString());
        }
        return MethodTypeDesc.of(ClassDesc.ofDescriptor(method.getReturnType().descriptorString()), parameterDescs);
    }
}
