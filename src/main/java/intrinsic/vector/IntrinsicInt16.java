package intrinsic.vector;

import intrinsic.vector.VectorKernelGenerator.IntrinsicEmitter;
import intrinsic.vector.VectorKernelGenerator.KernelKind;
import intrinsic.vector.VectorKernelGenerator.KernelSpec;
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
 * 16-lane short vector kernel and VectorSupport emitter for off-heap and heap-backed operations.
 */
public final class IntrinsicInt16 {
    /**
     * The lanes value.
     */
    public static final int LANES = 16;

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
            throw new IllegalStateException("Int16 VectorSupport payload unavailable", initError);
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
            throw new IllegalStateException("Int16 VectorSupport payload unavailable", initError);
        }
        storeHeapFallback(base, offset, value);
    }

    private static Object loadHeapFallback(Object c, long o, Object s) {
        short[] v = new short[LANES];
        jdk.internal.misc.Unsafe u = jdk.internal.misc.Unsafe.getUnsafe();
        for (int i = 0; i < LANES; i++) {
            v[i] = u.getShort(c, o + (long) i * Short.BYTES);
        }
        try {
            MethodHandle ctor = PAYLOAD_CTOR;
            if (ctor == null) {
                throw new IllegalStateException("Int16 VectorSupport payload constructor unavailable", initError);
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
                throw new IllegalStateException("Int16 VectorSupport payload vec accessor unavailable", initError);
            }
            short[] arr = (short[]) vecGetter.invoke(v);
            jdk.internal.misc.Unsafe u = jdk.internal.misc.Unsafe.getUnsafe();
            for (int i = 0; i < LANES; i++) {
                u.putShort(c, o + (long) i * Short.BYTES, arr[i]);
            }
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private static final int I32_LANES = 8;
    /**
     * The default unroll value.
     */
    public static final int DEFAULT_UNROLL = 2;
    private static final String SHORT16_PAYLOAD_NAME = "jdk.internal.vm.vector.Short16Payload";
    private static final String SHORT8_PAYLOAD_NAME = "jdk.internal.vm.vector.Short8Payload";
    private static final String INT8_PAYLOAD_NAME = "jdk.internal.vm.vector.Int8Payload";
    private static final String OPS_NAME = "jdk.internal.vm.vector.Short16Ops";
    private static final String LOAD_OP_NAME = "jdk.internal.vm.vector.VectorSupport$LoadOperation";
    private static final String STORE_OP_NAME = "jdk.internal.vm.vector.VectorSupport$StoreVectorOperation";
    private static final String BINARY_OP_NAME = "jdk.internal.vm.vector.VectorSupport$BinaryOperation";
    private static final String REDUCTION_OP_NAME = "jdk.internal.vm.vector.VectorSupport$ReductionOperation";
    private static final String FROM_BITS_OP_NAME = "jdk.internal.vm.vector.VectorSupport$FromBitsCoercedOperation";
    private static final String CONVERT_OP_NAME = "jdk.internal.vm.vector.VectorSupport$VectorConvertOp";
    private static final ClassDesc CD_OBJECT = ConstantDescs.CD_Object;
    private static final ClassDesc CD_CLASS = ConstantDescs.CD_Class;
    private static final ClassDesc CD_SHORT = ConstantDescs.CD_short;
    private static final ClassDesc CD_INT = ConstantDescs.CD_int;
    private static final ClassDesc CD_LONG = ConstantDescs.CD_long;
    private static final ClassDesc CD_VOID = ConstantDescs.CD_void;
    private static final ClassDesc CD_SHORT_ARRAY = CD_SHORT.arrayType();
    private static final ClassDesc CD_INT_ARRAY = CD_INT.arrayType();
    private static final ClassDesc CD_SHORT_WRAPPER = ClassDesc.of("java.lang.Short");
    private static final ClassDesc CD_INT_WRAPPER = ClassDesc.of("java.lang.Integer");
    private static final ClassDesc CD_UNSAFE = ClassDesc.of("jdk.internal.misc.Unsafe");
    private static final ClassDesc CD_VS = ClassDesc.of("jdk.internal.vm.vector.VectorSupport");
    private static final ClassDesc CD_VECTOR_PAYLOAD = ClassDesc.of("jdk.internal.vm.vector.VectorSupport$VectorPayload");
    private static final ClassDesc CD_VECTOR = ClassDesc.of("jdk.internal.vm.vector.VectorSupport$Vector");
    private static final ClassDesc CD_LOAD_OP = ClassDesc.of(LOAD_OP_NAME);
    private static final ClassDesc CD_STORE_OP = ClassDesc.of(STORE_OP_NAME);
    private static final ClassDesc CD_BINARY_OP = ClassDesc.of(BINARY_OP_NAME);
    private static final ClassDesc CD_REDUCTION_OP = ClassDesc.of(REDUCTION_OP_NAME);
    private static final ClassDesc CD_FROM_BITS_OP = ClassDesc.of(FROM_BITS_OP_NAME);
    private static final ClassDesc CD_CONVERT_OP = ClassDesc.of(CONVERT_OP_NAME);
    private static final ClassDesc CD_SHORT16_PAYLOAD = ClassDesc.of(SHORT16_PAYLOAD_NAME);
    private static final ClassDesc CD_SHORT8_PAYLOAD = ClassDesc.of(SHORT8_PAYLOAD_NAME);
    private static final ClassDesc CD_INT8_PAYLOAD = ClassDesc.of(INT8_PAYLOAD_NAME);
    private static final ClassDesc CD_OPS = ClassDesc.of(OPS_NAME);
    private static final ClassDesc CD_FORCE_INLINE = ClassDesc.of("jdk.internal.vm.annotation.ForceInline");
    private static final ClassDesc CD_STABLE = ClassDesc.of("jdk.internal.vm.annotation.Stable");
    private static final ClassDesc CD_LAMBDA_METAFACTORY = ClassDesc.of("java.lang.invoke.LambdaMetafactory");

    private static final MethodTypeDesc MTD_VOID = MethodTypeDesc.of(CD_VOID);
    private static final MethodTypeDesc MTD_GET_UNSAFE = MethodTypeDesc.of(CD_UNSAFE);
    private static final MethodTypeDesc MTD_UNSAFE_GET_SHORT_UNALIGNED = MethodTypeDesc.of(CD_SHORT, CD_OBJECT, CD_LONG);
    private static final MethodTypeDesc MTD_UNSAFE_PUT_SHORT_UNALIGNED = MethodTypeDesc.of(CD_VOID, CD_OBJECT, CD_LONG, CD_SHORT);
    private static final MethodTypeDesc MTD_VECTOR_CTOR = MethodTypeDesc.of(CD_VOID, CD_OBJECT);
    private static final MethodTypeDesc MTD_SHORT_PAYLOAD_CTOR = MethodTypeDesc.of(CD_VOID, CD_SHORT_ARRAY);
    private static final MethodTypeDesc MTD_SHORT_PAYLOAD_VEC = MethodTypeDesc.of(CD_SHORT_ARRAY);
    private static final MethodTypeDesc MTD_INT_PAYLOAD_CTOR = MethodTypeDesc.of(CD_VOID, CD_INT_ARRAY);
    private static final MethodTypeDesc MTD_INT_PAYLOAD_VEC = MethodTypeDesc.of(CD_INT_ARRAY);
    private static final MethodTypeDesc MTD_STORE_IMPL = MethodTypeDesc.of(CD_VOID, CD_LONG, CD_INT, CD_OBJECT);
    private static final MethodTypeDesc MTD_WIDEN_ADD = MethodTypeDesc.of(CD_INT8_PAYLOAD, CD_SHORT16_PAYLOAD, CD_INT8_PAYLOAD);
    private static final MethodTypeDesc MTD_WIDEN_MUL_ACC = MethodTypeDesc.of(
            CD_INT8_PAYLOAD, CD_SHORT16_PAYLOAD, CD_SHORT16_PAYLOAD, CD_INT8_PAYLOAD);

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
    private static final int OP_AND = 3;
    private static final int OP_OR = 4;
    private static final int OP_XOR = 5;

    @Stable private static final MethodHandle DOT_I16_I16;
    @Stable private static final MethodHandle DOT_U16_U16;
    @Stable private static final MethodHandle DOT_U16_I16;
    @Stable private static final MethodHandle DOT_I16_I16_BIAS;
    @Stable private static final MethodHandle DOT_U16_I16_BIAS;
    @Stable private static final MethodHandle SUM_I16;
    @Stable private static final MethodHandle SUM_U16;
    @Stable private static final MethodHandle ADD_I16_LOOP;
    @Stable private static final MethodHandle SUB_I16_LOOP;
    @Stable private static final MethodHandle MUL_I16_LOOP;
    @Stable private static final MethodHandle AND_I16_LOOP;
    @Stable private static final MethodHandle OR_I16_LOOP;
    @Stable private static final MethodHandle XOR_I16_LOOP;
    private static final boolean AVAILABLE;
    private static final boolean COERCED_REDUCTION_AVAILABLE;
    private static final Throwable initError;

    static {
        MethodHandle dotI16I16 = null;
        MethodHandle dotU16U16 = null;
        MethodHandle dotU16I16 = null;
        MethodHandle dotI16I16Bias = null;
        MethodHandle dotU16I16Bias = null;
        MethodHandle sumI16 = null;
        MethodHandle sumU16 = null;
        MethodHandle addI16 = null;
        MethodHandle subI16 = null;
        MethodHandle mulI16 = null;
        MethodHandle andI16 = null;
        MethodHandle orI16 = null;
        MethodHandle xorI16 = null;
        boolean available = false;
        boolean coercedReduction = false;
        Throwable error = null;
        try {
            ClassLoader cl = IntrinsicInt16.class.getClassLoader();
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

            Class<?> shortPayloadClass = defineOrLoad(vsLookup, SHORT16_PAYLOAD_NAME,
                    generatePayload(CD_SHORT16_PAYLOAD, CD_SHORT_WRAPPER, CD_SHORT_ARRAY,
                            MTD_SHORT_PAYLOAD_CTOR, MTD_SHORT_PAYLOAD_VEC, LANES));
            Class<?> short8PayloadClass = defineOrLoad(vsLookup, SHORT8_PAYLOAD_NAME,
                    generatePayload(CD_SHORT8_PAYLOAD, CD_SHORT_WRAPPER, CD_SHORT_ARRAY,
                            MTD_SHORT_PAYLOAD_CTOR, MTD_SHORT_PAYLOAD_VEC, I32_LANES));
            Class<?> intPayloadClass = defineOrLoad(vsLookup, INT8_PAYLOAD_NAME,
                    generatePayload(CD_INT8_PAYLOAD, CD_INT_WRAPPER, CD_INT_ARRAY,
                            MTD_INT_PAYLOAD_CTOR, MTD_INT_PAYLOAD_VEC, I32_LANES));
            Class<?> opsClass = defineOrLoad(vsLookup, OPS_NAME, generateOps(
                    opAdd, opSub, opMul, opAnd, opOr, opXor, opCast, opUcast, modeBroadcast,
                    loadDesc, storeDesc, binaryDesc, reductionDesc, fromBitsDesc, convertDesc,
                    loadSam, storeSam, binarySam, reductionSam, fromBitsSam, convertSam));
            vsLookup.ensureInitialized(shortPayloadClass);
            vsLookup.ensureInitialized(short8PayloadClass);
            vsLookup.ensureInitialized(intPayloadClass);
            vsLookup.ensureInitialized(opsClass);
            PAYLOAD_CTOR = vsLookup.findConstructor(shortPayloadClass, MethodType.methodType(void.class, short[].class));
            PAYLOAD_VEC = vsLookup.findVirtual(shortPayloadClass, "vec", MethodType.methodType(short[].class));
            PAYLOAD_CLASS = shortPayloadClass;

            MethodHandles.Lookup opsLookup = implLookup.in(opsClass);
            MethodType dotType = MethodType.methodType(int.class, long.class, long.class, int.class);
            MethodType dotBiasType = MethodType.methodType(int.class, long.class, long.class, int.class, int.class);
            MethodType sumType = MethodType.methodType(int.class, long.class, int.class);
            MethodType binType = MethodType.methodType(void.class, long.class, long.class, long.class, int.class);

            dotI16I16 = opsLookup.findStatic(opsClass, "dotI16I16", dotType);
            dotU16U16 = opsLookup.findStatic(opsClass, "dotU16U16", dotType);
            dotU16I16 = opsLookup.findStatic(opsClass, "dotU16I16", dotType);
            dotI16I16Bias = opsLookup.findStatic(opsClass, "dotI16I16WithBias", dotBiasType);
            dotU16I16Bias = opsLookup.findStatic(opsClass, "dotU16I16WithBias", dotBiasType);
            sumI16 = opsLookup.findStatic(opsClass, "sumI16", sumType);
            sumU16 = opsLookup.findStatic(opsClass, "sumU16", sumType);
            addI16 = opsLookup.findStatic(opsClass, "addI16Loop", binType);
            if (opSub >= 0) subI16 = opsLookup.findStatic(opsClass, "subI16Loop", binType);
            mulI16 = opsLookup.findStatic(opsClass, "mulI16Loop", binType);
            if (opAnd >= 0) andI16 = opsLookup.findStatic(opsClass, "andI16Loop", binType);
            if (opOr >= 0) orI16 = opsLookup.findStatic(opsClass, "orI16Loop", binType);
            if (opXor >= 0) xorI16 = opsLookup.findStatic(opsClass, "xorI16Loop", binType);

            available = dotI16I16 != null || dotU16U16 != null || dotU16I16 != null
                    || dotI16I16Bias != null || dotU16I16Bias != null
                    || sumI16 != null || sumU16 != null
                    || addI16 != null || subI16 != null || mulI16 != null
                    || andI16 != null || orI16 != null || xorI16 != null;
        } catch (Throwable t) {
            error = t;
            coercedReduction = false;
        }
        DOT_I16_I16 = dotI16I16;
        DOT_U16_U16 = dotU16U16;
        DOT_U16_I16 = dotU16I16;
        DOT_I16_I16_BIAS = dotI16I16Bias;
        DOT_U16_I16_BIAS = dotU16I16Bias;
        SUM_I16 = sumI16;
        SUM_U16 = sumU16;
        ADD_I16_LOOP = addI16;
        SUB_I16_LOOP = subI16;
        MUL_I16_LOOP = mulI16;
        AND_I16_LOOP = andI16;
        OR_I16_LOOP = orI16;
        XOR_I16_LOOP = xorI16;
        AVAILABLE = available;
        COERCED_REDUCTION_AVAILABLE = coercedReduction;
        initError = error;
    }

    private IntrinsicInt16() {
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
     * Returns whether vectorized dot i16 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedDotI16() {
        return DOT_I16_I16 != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized dot u16 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedDotU16() {
        return DOT_U16_U16 != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized dot u16 i16 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedDotU16I16() {
        return DOT_U16_I16 != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized sum i16 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedSumI16() {
        return SUM_I16 != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized sum u16 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedSumU16() {
        return SUM_U16 != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized add i16 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedAddI16() {
        return ADD_I16_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized sub i16 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedSubI16() {
        return SUB_I16_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized mul i16 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedMulI16() {
        return MUL_I16_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized and i16 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedAndI16() {
        return AND_I16_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized or i16 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedOrI16() {
        return OR_I16_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized xor i16 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedXorI16() {
        return XOR_I16_LOOP != null;
    }

    @ForceInline
    /**
     * Dot i16 i16.
     * @param a the a value
     * @param b the b value
     * @param len the len value
     * @return the result
     */
    public static int dotI16I16(long a, long b, int len) {
        if (len <= 0) return 0;
        if (DOT_I16_I16 == null) {
            return scalarDotI16I16(a, b, len);
        }
        try {
            return (int) DOT_I16_I16.invokeExact(a, b, len);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt16.dotI16I16 failed", t);
        }
    }

    @ForceInline
    /**
     * Dot u16 u16.
     * @param a the a value
     * @param b the b value
     * @param len the len value
     * @return the result
     */
    public static int dotU16U16(long a, long b, int len) {
        if (len <= 0) return 0;
        if (DOT_U16_U16 == null) {
            return scalarDotU16U16(a, b, len);
        }
        try {
            return (int) DOT_U16_U16.invokeExact(a, b, len);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt16.dotU16U16 failed", t);
        }
    }

    @ForceInline
    /**
     * Dot u16 i16.
     * @param a the a value
     * @param b the b value
     * @param len the len value
     * @return the result
     */
    public static int dotU16I16(long a, long b, int len) {
        if (len <= 0) return 0;
        if (DOT_U16_I16 == null) {
            return scalarDotU16I16(a, b, len);
        }
        try {
            return (int) DOT_U16_I16.invokeExact(a, b, len);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt16.dotU16I16 failed", t);
        }
    }

    @ForceInline
    /**
     * Dot i16 i16 with bias.
     * @param a the a value
     * @param b the b value
     * @param len the len value
     * @param bias the bias value
     * @return the result
     */
    public static int dotI16I16WithBias(long a, long b, int len, int bias) {
        if (len <= 0) return bias;
        if (DOT_I16_I16_BIAS == null) {
            return scalarDotI16I16(a, b, len) + bias;
        }
        try {
            return (int) DOT_I16_I16_BIAS.invokeExact(a, b, len, bias);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt16.dotI16I16WithBias failed", t);
        }
    }

    @ForceInline
    /**
     * Dot u16 i16 with bias.
     * @param a the a value
     * @param b the b value
     * @param len the len value
     * @param bias the bias value
     * @return the result
     */
    public static int dotU16I16WithBias(long a, long b, int len, int bias) {
        if (len <= 0) return bias;
        if (DOT_U16_I16_BIAS == null) {
            return scalarDotU16I16(a, b, len) + bias;
        }
        try {
            return (int) DOT_U16_I16_BIAS.invokeExact(a, b, len, bias);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt16.dotU16I16WithBias failed", t);
        }
    }

    @ForceInline
    /**
     * Sum i16.
     * @param a the a value
     * @param len the len value
     * @return the result
     */
    public static int sumI16(long a, int len) {
        if (len <= 0) return 0;
        if (SUM_I16 == null) {
            return scalarSumI16(a, len);
        }
        try {
            return (int) SUM_I16.invokeExact(a, len);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt16.sumI16 failed", t);
        }
    }

    @ForceInline
    /**
     * Sum u16.
     * @param a the a value
     * @param len the len value
     * @return the result
     */
    public static int sumU16(long a, int len) {
        if (len <= 0) return 0;
        if (SUM_U16 == null) {
            return scalarSumU16(a, len);
        }
        try {
            return (int) SUM_U16.invokeExact(a, len);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt16.sumU16 failed", t);
        }
    }

    @ForceInline
    /**
     * Add i16 loop.
     * @param a the a value
     * @param b the b value
     * @param dst the dst value
     * @param len the len value
     */
    public static void addI16Loop(long a, long b, long dst, int len) {
        if (len <= 0) return;
        long bytes = (long) len * Short.BYTES;
        if (ADD_I16_LOOP == null || overlaps(dst, a, bytes) || overlaps(dst, b, bytes)) {
            scalarAddI16(a, b, dst, len);
            return;
        }
        try {
            ADD_I16_LOOP.invokeExact(a, b, dst, len);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt16.addI16Loop failed", t);
        }
    }

    @ForceInline
    /**
     * Sub i16 loop.
     * @param a the a value
     * @param b the b value
     * @param dst the dst value
     * @param len the len value
     */
    public static void subI16Loop(long a, long b, long dst, int len) {
        if (len <= 0) return;
        long bytes = (long) len * Short.BYTES;
        if (SUB_I16_LOOP == null || overlaps(dst, a, bytes) || overlaps(dst, b, bytes)) {
            scalarSubI16(a, b, dst, len);
            return;
        }
        try {
            SUB_I16_LOOP.invokeExact(a, b, dst, len);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt16.subI16Loop failed", t);
        }
    }

    @ForceInline
    /**
     * Mul i16 loop.
     * @param a the a value
     * @param b the b value
     * @param dst the dst value
     * @param len the len value
     */
    public static void mulI16Loop(long a, long b, long dst, int len) {
        if (len <= 0) return;
        long bytes = (long) len * Short.BYTES;
        if (MUL_I16_LOOP == null || overlaps(dst, a, bytes) || overlaps(dst, b, bytes)) {
            scalarMulI16(a, b, dst, len);
            return;
        }
        try {
            MUL_I16_LOOP.invokeExact(a, b, dst, len);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt16.mulI16Loop failed", t);
        }
    }

    @ForceInline
    /**
     * And i16 loop.
     * @param a the a value
     * @param b the b value
     * @param dst the dst value
     * @param len the len value
     */
    public static void andI16Loop(long a, long b, long dst, int len) {
        if (len <= 0) return;
        long bytes = (long) len * Short.BYTES;
        if (AND_I16_LOOP == null || overlaps(dst, a, bytes) || overlaps(dst, b, bytes)) {
            scalarAndI16(a, b, dst, len);
            return;
        }
        try {
            AND_I16_LOOP.invokeExact(a, b, dst, len);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt16.andI16Loop failed", t);
        }
    }

    @ForceInline
    /**
     * Or i16 loop.
     * @param a the a value
     * @param b the b value
     * @param dst the dst value
     * @param len the len value
     */
    public static void orI16Loop(long a, long b, long dst, int len) {
        if (len <= 0) return;
        long bytes = (long) len * Short.BYTES;
        if (OR_I16_LOOP == null || overlaps(dst, a, bytes) || overlaps(dst, b, bytes)) {
            scalarOrI16(a, b, dst, len);
            return;
        }
        try {
            OR_I16_LOOP.invokeExact(a, b, dst, len);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt16.orI16Loop failed", t);
        }
    }

    @ForceInline
    /**
     * Xor i16 loop.
     * @param a the a value
     * @param b the b value
     * @param dst the dst value
     * @param len the len value
     */
    public static void xorI16Loop(long a, long b, long dst, int len) {
        if (len <= 0) return;
        long bytes = (long) len * Short.BYTES;
        if (XOR_I16_LOOP == null || overlaps(dst, a, bytes) || overlaps(dst, b, bytes)) {
            scalarXorI16(a, b, dst, len);
            return;
        }
        try {
            XOR_I16_LOOP.invokeExact(a, b, dst, len);
        } catch (Throwable t) {
            throw new IllegalStateException("IntrinsicInt16.xorI16Loop failed", t);
        }
    }

    @ForceInline
    /**
     * Scalar dot i16 i16.
     * @param a the a value
     * @param b the b value
     * @param len the len value
     * @return the result
     */
    public static int scalarDotI16I16(long a, long b, int len) {
        int acc = 0;
        for (int i = 0; i < len; i++) {
            long off = (long) i * Short.BYTES;
            int va = intrinsic.internal.misc.Unsafe.getShortUnaligned(null, a + off);
            int vb = intrinsic.internal.misc.Unsafe.getShortUnaligned(null, b + off);
            acc += va * vb;
        }
        return acc;
    }

    @ForceInline
    /**
     * Scalar dot u16 u16.
     * @param a the a value
     * @param b the b value
     * @param len the len value
     * @return the result
     */
    public static int scalarDotU16U16(long a, long b, int len) {
        int acc = 0;
        for (int i = 0; i < len; i++) {
            long off = (long) i * Short.BYTES;
            int va = intrinsic.internal.misc.Unsafe.getShortUnaligned(null, a + off) & 0xFFFF;
            int vb = intrinsic.internal.misc.Unsafe.getShortUnaligned(null, b + off) & 0xFFFF;
            acc += va * vb;
        }
        return acc;
    }

    @ForceInline
    /**
     * Scalar dot u16 i16.
     * @param a the a value
     * @param b the b value
     * @param len the len value
     * @return the result
     */
    public static int scalarDotU16I16(long a, long b, int len) {
        int acc = 0;
        for (int i = 0; i < len; i++) {
            long off = (long) i * Short.BYTES;
            int va = intrinsic.internal.misc.Unsafe.getShortUnaligned(null, a + off) & 0xFFFF;
            int vb = intrinsic.internal.misc.Unsafe.getShortUnaligned(null, b + off);
            acc += va * vb;
        }
        return acc;
    }

    @ForceInline
    /**
     * Scalar sum i16.
     * @param a the a value
     * @param len the len value
     * @return the result
     */
    public static int scalarSumI16(long a, int len) {
        int acc = 0;
        for (int i = 0; i < len; i++) {
            acc += intrinsic.internal.misc.Unsafe.getShortUnaligned(null, a + (long) i * Short.BYTES);
        }
        return acc;
    }

    @ForceInline
    /**
     * Scalar sum u16.
     * @param a the a value
     * @param len the len value
     * @return the result
     */
    public static int scalarSumU16(long a, int len) {
        int acc = 0;
        for (int i = 0; i < len; i++) {
            acc += intrinsic.internal.misc.Unsafe.getShortUnaligned(null, a + (long) i * Short.BYTES) & 0xFFFF;
        }
        return acc;
    }

    @ForceInline
    /**
     * Scalar add i16.
     * @param a the a value
     * @param b the b value
     * @param dst the dst value
     * @param len the len value
     */
    public static void scalarAddI16(long a, long b, long dst, int len) {
        for (int i = 0; i < len; i++) {
            long off = (long) i * Short.BYTES;
            short v = (short) (intrinsic.internal.misc.Unsafe.getShortUnaligned(null, a + off)
                    + intrinsic.internal.misc.Unsafe.getShortUnaligned(null, b + off));
            intrinsic.internal.misc.Unsafe.putShortUnaligned(null, dst + off, v);
        }
    }

    @ForceInline
    /**
     * Scalar sub i16.
     * @param a the a value
     * @param b the b value
     * @param dst the dst value
     * @param len the len value
     */
    public static void scalarSubI16(long a, long b, long dst, int len) {
        for (int i = 0; i < len; i++) {
            long off = (long) i * Short.BYTES;
            short v = (short) (intrinsic.internal.misc.Unsafe.getShortUnaligned(null, a + off)
                    - intrinsic.internal.misc.Unsafe.getShortUnaligned(null, b + off));
            intrinsic.internal.misc.Unsafe.putShortUnaligned(null, dst + off, v);
        }
    }

    @ForceInline
    /**
     * Scalar mul i16.
     * @param a the a value
     * @param b the b value
     * @param dst the dst value
     * @param len the len value
     */
    public static void scalarMulI16(long a, long b, long dst, int len) {
        for (int i = 0; i < len; i++) {
            long off = (long) i * Short.BYTES;
            short v = (short) (intrinsic.internal.misc.Unsafe.getShortUnaligned(null, a + off)
                    * intrinsic.internal.misc.Unsafe.getShortUnaligned(null, b + off));
            intrinsic.internal.misc.Unsafe.putShortUnaligned(null, dst + off, v);
        }
    }

    @ForceInline
    /**
     * Scalar and i16.
     * @param a the a value
     * @param b the b value
     * @param dst the dst value
     * @param len the len value
     */
    public static void scalarAndI16(long a, long b, long dst, int len) {
        for (int i = 0; i < len; i++) {
            long off = (long) i * Short.BYTES;
            short v = (short) (intrinsic.internal.misc.Unsafe.getShortUnaligned(null, a + off)
                    & intrinsic.internal.misc.Unsafe.getShortUnaligned(null, b + off));
            intrinsic.internal.misc.Unsafe.putShortUnaligned(null, dst + off, v);
        }
    }

    @ForceInline
    /**
     * Scalar or i16.
     * @param a the a value
     * @param b the b value
     * @param dst the dst value
     * @param len the len value
     */
    public static void scalarOrI16(long a, long b, long dst, int len) {
        for (int i = 0; i < len; i++) {
            long off = (long) i * Short.BYTES;
            short v = (short) (intrinsic.internal.misc.Unsafe.getShortUnaligned(null, a + off)
                    | intrinsic.internal.misc.Unsafe.getShortUnaligned(null, b + off));
            intrinsic.internal.misc.Unsafe.putShortUnaligned(null, dst + off, v);
        }
    }

    @ForceInline
    /**
     * Scalar xor i16.
     * @param a the a value
     * @param b the b value
     * @param dst the dst value
     * @param len the len value
     */
    public static void scalarXorI16(long a, long b, long dst, int len) {
        for (int i = 0; i < len; i++) {
            long off = (long) i * Short.BYTES;
            short v = (short) (intrinsic.internal.misc.Unsafe.getShortUnaligned(null, a + off)
                    ^ intrinsic.internal.misc.Unsafe.getShortUnaligned(null, b + off));
            intrinsic.internal.misc.Unsafe.putShortUnaligned(null, dst + off, v);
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
                                          MethodTypeDesc ctorDesc, MethodTypeDesc vecDesc, int lanes) {
        return ClassFile.of().build(payloadDesc, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            cb.withSuperclass(CD_VECTOR);

            cb.withField("ETYPE", CD_CLASS, fb -> {
                fb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
                annotateField(fb, CD_STABLE);
            });
            cb.withField("VLENGTH", CD_INT, fb -> {
                fb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
                fb.with(ConstantValueAttribute.of(lanes));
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

    private static byte[] generateOps(
            int opAdd, int opSub, int opMul, int opAnd, int opOr, int opXor,
            int opCast, int opUcast, int modeBroadcast,
            MethodTypeDesc loadDesc, MethodTypeDesc storeDesc,
            MethodTypeDesc binaryDesc, MethodTypeDesc reductionDesc,
            MethodTypeDesc fromBitsDesc, MethodTypeDesc convertDesc,
            MethodTypeDesc loadSam, MethodTypeDesc storeSam,
            MethodTypeDesc binarySam, MethodTypeDesc reductionSam,
            MethodTypeDesc fromBitsSam, MethodTypeDesc convertSam) {

        boolean useCoercedReduction = reductionDesc != null && reductionSam != null;
        boolean useBroadcast = modeBroadcast >= 0 && fromBitsDesc != null && fromBitsSam != null;
        boolean useConvert = opCast >= 0 && opUcast >= 0 && convertDesc != null && convertSam != null;
        IntrinsicEmitter emitter = new VsInt16Emitter(
                loadDesc, storeDesc, binaryDesc, reductionDesc, fromBitsDesc, convertDesc,
                loadSam, storeSam, binarySam, reductionSam, fromBitsSam, convertSam,
                useCoercedReduction, useBroadcast, useConvert);
        EMITTER = emitter;

        return ClassFile.of().build(CD_OPS, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            cb.withSuperclass(CD_OBJECT);

            cb.withField("UNSAFE", CD_UNSAFE, fb -> {
                fb.withFlags(ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
                annotateField(fb, CD_STABLE);
            });
            cb.withField("ETYPE", CD_CLASS, fb -> {
                fb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
                annotateField(fb, CD_STABLE);
            });
            cb.withField("I32_ETYPE", CD_CLASS, fb -> {
                fb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
                annotateField(fb, CD_STABLE);
            });
            cb.withField("ZERO_I32", CD_INT8_PAYLOAD, fb -> {
                fb.withFlags(ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
                annotateField(fb, CD_STABLE);
            });
            addIntConstant(cb, "LENGTH", LANES);
            addIntConstant(cb, "I32_LENGTH", I32_LANES);
            addIntConstant(cb, "VECTOR_OP_ADD", opAdd);
            if (opSub >= 0) addIntConstant(cb, "VECTOR_OP_SUB", opSub);
            addIntConstant(cb, "VECTOR_OP_MUL", opMul);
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
                        code.getstatic(CD_SHORT_WRAPPER, "TYPE", CD_CLASS);
                        code.putstatic(CD_OPS, "ETYPE", CD_CLASS);
                        code.getstatic(CD_INT_WRAPPER, "TYPE", CD_CLASS);
                        code.putstatic(CD_OPS, "I32_ETYPE", CD_CLASS);
                        code.new_(CD_INT8_PAYLOAD);
                        code.dup();
                        code.loadConstant(I32_LANES);
                        code.newarray(TypeKind.INT);
                        code.invokespecial(CD_INT8_PAYLOAD, "<init>", MTD_INT_PAYLOAD_CTOR);
                        code.putstatic(CD_OPS, "ZERO_I32", CD_INT8_PAYLOAD);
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
            MethodTypeDesc dotBiasMtd = MethodTypeDesc.of(CD_INT, CD_LONG, CD_LONG, CD_INT, CD_INT);
            cb.withMethod("dotI16I16", dotMtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> VectorKernelGenerator.emitDotI16Loop(
                        code, KernelSpec.dotI16I16(LANES, DEFAULT_UNROLL), emitter, 0, 2, 4, -1, 5));
            });
            cb.withMethod("dotU16U16", dotMtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> VectorKernelGenerator.emitDotI16Loop(
                        code, KernelSpec.dotU16U16(LANES, DEFAULT_UNROLL), emitter, 0, 2, 4, -1, 5));
            });
            cb.withMethod("dotU16I16", dotMtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> VectorKernelGenerator.emitDotI16Loop(
                        code, KernelSpec.dotU16I16(LANES, DEFAULT_UNROLL), emitter, 0, 2, 4, -1, 5));
            });
            cb.withMethod("dotI16I16WithBias", dotBiasMtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> VectorKernelGenerator.emitDotI16Loop(
                        code, KernelSpec.dotI16I16WithBias(LANES, DEFAULT_UNROLL), emitter, 0, 2, 4, 5, 6));
            });
            cb.withMethod("dotU16I16WithBias", dotBiasMtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> VectorKernelGenerator.emitDotI16Loop(
                        code, KernelSpec.dotU16I16WithBias(LANES, DEFAULT_UNROLL), emitter, 0, 2, 4, 5, 6));
            });

            MethodTypeDesc sumMtd = MethodTypeDesc.of(CD_INT, CD_LONG, CD_INT);
            cb.withMethod("sumI16", sumMtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> VectorKernelGenerator.emitSumI16Loop(
                        code, KernelSpec.sumI16(LANES, DEFAULT_UNROLL), emitter, 0, 2, 3));
            });
            cb.withMethod("sumU16", sumMtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> VectorKernelGenerator.emitSumI16Loop(
                        code, KernelSpec.sumU16(LANES, DEFAULT_UNROLL), emitter, 0, 2, 3));
            });

            addBinaryLoop(cb, "addI16Loop", KernelKind.BINARY_ADD, emitter);
            if (opSub >= 0) addBinaryLoop(cb, "subI16Loop", KernelKind.BINARY_SUB, emitter);
            addBinaryLoop(cb, "mulI16Loop", KernelKind.BINARY_MUL, emitter);
            if (opAnd >= 0) addBinaryLoop(cb, "andI16Loop", KernelKind.BINARY_AND, emitter);
            if (opOr >= 0) addBinaryLoop(cb, "orI16Loop", KernelKind.BINARY_OR, emitter);
            if (opXor >= 0) addBinaryLoop(cb, "xorI16Loop", KernelKind.BINARY_XOR, emitter);

            addLoadImpl(cb, loadSam);
            addStoreImpl(cb, storeSam);
            addShortBinaryImpl(cb, "addI16Impl", binarySam, OP_ADD);
            if (opSub >= 0) addShortBinaryImpl(cb, "subI16Impl", binarySam, OP_SUB);
            addShortBinaryImpl(cb, "mulI16Impl", binarySam, OP_MUL);
            if (opAnd >= 0) addShortBinaryImpl(cb, "andI16Impl", binarySam, OP_AND);
            if (opOr >= 0) addShortBinaryImpl(cb, "orI16Impl", binarySam, OP_OR);
            if (opXor >= 0) addShortBinaryImpl(cb, "xorI16Impl", binarySam, OP_XOR);

            addIntBinaryImpl(cb, "addI32Impl", binarySam, OP_ADD);
            addIntBinaryImpl(cb, "mulI32Impl", binarySam, OP_MUL);
            if (useCoercedReduction) {
                addSumReduceI32Impl(cb, reductionSam);
            }
            if (useBroadcast) {
                addBroadcastI32Impl(cb, fromBitsSam);
            }
            if (useConvert) {
                addLoadShort8Impl(cb, loadSam);
                addCastShortToI32Impl(cb, "castI16ToI32Impl", convertSam, true);
                addCastShortToI32Impl(cb, "castU16ToI32Impl", convertSam, false);
            }

            addWidenAddHelper(cb, "widenAddI16Low", true, 0, binaryDesc, binarySam);
            addWidenAddHelper(cb, "widenAddI16High", true, I32_LANES, binaryDesc, binarySam);
            addWidenAddHelper(cb, "widenAddU16Low", false, 0, binaryDesc, binarySam);
            addWidenAddHelper(cb, "widenAddU16High", false, I32_LANES, binaryDesc, binarySam);

            addWidenMulAccHelper(cb, "widenMulAccI16I16Low", true, true, 0, binaryDesc, binarySam);
            addWidenMulAccHelper(cb, "widenMulAccI16I16High", true, true, I32_LANES, binaryDesc, binarySam);
            addWidenMulAccHelper(cb, "widenMulAccU16U16Low", false, false, 0, binaryDesc, binarySam);
            addWidenMulAccHelper(cb, "widenMulAccU16U16High", false, false, I32_LANES, binaryDesc, binarySam);
            addWidenMulAccHelper(cb, "widenMulAccU16I16Low", false, true, 0, binaryDesc, binarySam);
            addWidenMulAccHelper(cb, "widenMulAccU16I16High", false, true, I32_LANES, binaryDesc, binarySam);
        });
    }

    private static void addBinaryLoop(ClassBuilder cb, String name, KernelKind kind, IntrinsicEmitter emitter) {
        cb.withMethod(name, MethodTypeDesc.of(CD_VOID, CD_LONG, CD_LONG, CD_LONG, CD_INT),
                ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                    annotateForceInline(mb);
                    mb.withCode(code -> VectorKernelGenerator.emitBinaryI16Loop(
                            code, KernelSpec.binaryI16(kind, LANES, DEFAULT_UNROLL), emitter, 0, 2, 4, 6, 7));
                });
    }

    private record VsInt16Emitter(
            MethodTypeDesc loadDesc,
            MethodTypeDesc storeDesc,
            MethodTypeDesc binaryDesc,
            MethodTypeDesc reductionDesc,
            MethodTypeDesc fromBitsDesc,
            MethodTypeDesc convertDesc,
            MethodTypeDesc loadSam,
            MethodTypeDesc storeSam,
            MethodTypeDesc binarySam,
            MethodTypeDesc reductionSam,
            MethodTypeDesc fromBitsSam,
            MethodTypeDesc convertSam,
            boolean useCoercedReduction,
            boolean useBroadcast,
            boolean useConvert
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
            throw new UnsupportedOperationException();
        }

        @Override
        public void emitLoadWidenedToI32(CodeBuilder code, VectorKernelGenerator.ElementType srcType,
                                         int addrSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot) {
            throw new UnsupportedOperationException();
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
            throw new UnsupportedOperationException();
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
            emitBinaryI32(code, "VECTOR_OP_ADD", aSlot, bSlot, outSlot, binaryDesc, binarySam, "addI32Impl");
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
                emitBinaryI32(code, "VECTOR_OP_ADD", aSlot, bSlot, outSlot, binaryDesc, binarySam, "addI32Impl");
            } else if (kind == KernelKind.BINARY_MUL) {
                emitBinaryI32(code, "VECTOR_OP_MUL", aSlot, bSlot, outSlot, binaryDesc, binarySam, "mulI32Impl");
            } else {
                throw new IllegalArgumentException("Unexpected I32 binary op: " + kind);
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
            emitBinaryI32(code, "VECTOR_OP_MUL", aSlot, bSlot, tmpVecSlot, binaryDesc, binarySam, "mulI32Impl");
            emitBinaryI32(code, "VECTOR_OP_ADD", accSlot, tmpVecSlot, accSlot, binaryDesc, binarySam, "addI32Impl");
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
                code.getstatic(CD_OPS, "I32_LENGTH", CD_INT);
                code.aload(vecSlot);
                code.aconst_null();
                emitLambda(code, "apply", CD_REDUCTION_OP, reductionSam, "sumReduceI32Impl", reductionSam);
                code.invokestatic(CD_VS, "reductionCoerced", reductionDesc);
                code.l2i();
                code.iadd();
                code.istore(scalarAccSlot);
            } else {
                code.aload(vecSlot);
                code.invokevirtual(CD_INT8_PAYLOAD, "vec", MTD_INT_PAYLOAD_VEC);
                code.astore(vecSlot);
                for (int lane = 0; lane < I32_LANES; lane++) {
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
         * Emit load i16 vec.
         * @param code the code value
         * @param addrSlot the addr slot value
         * @param offsetSlot the offset slot value
         * @param ptrTmpSlot the ptr tmp slot value
         * @param outVecSlot the out vec slot value
         */
        public void emitLoadI16Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot) {
            code.lload(addrSlot);
            code.lload(offsetSlot);
            code.ladd();
            code.lstore(ptrTmpSlot);
            code.ldc(CD_SHORT16_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_SHORT, "load");
            code.getstatic(CD_OPS, "LENGTH", CD_INT);
            code.aconst_null();
            code.lload(ptrTmpSlot);
            code.iconst_0();
            code.aconst_null();
            code.lload(ptrTmpSlot);
            code.aconst_null();
            emitLambda(code, "load", CD_LOAD_OP, loadSam, "loadImpl", loadSam);
            code.invokestatic(CD_VS, "load", loadDesc);
            code.checkcast(CD_SHORT16_PAYLOAD);
            code.astore(outVecSlot);
        }

        @Override
        /**
         * Emit store i16 vec.
         * @param code the code value
         * @param addrSlot the addr slot value
         * @param offsetSlot the offset slot value
         * @param ptrTmpSlot the ptr tmp slot value
         * @param valueVecSlot the value vec slot value
         */
        public void emitStoreI16Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int valueVecSlot) {
            code.lload(addrSlot);
            code.lload(offsetSlot);
            code.ladd();
            code.lstore(ptrTmpSlot);
            code.ldc(CD_SHORT16_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_SHORT, "store");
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
         * Emit binary i16 vec.
         * @param code the code value
         * @param kind the kind value
         * @param aSlot the a slot value
         * @param bSlot the b slot value
         * @param outSlot the out slot value
         */
        public void emitBinaryI16Vec(CodeBuilder code, KernelKind kind, int aSlot, int bSlot, int outSlot) {
            // Use if/else to avoid synthetic enum switch map classes inside the bootstrap module
            if (kind == KernelKind.BINARY_ADD) {
                emitBinaryI16(code, "VECTOR_OP_ADD", aSlot, bSlot, outSlot, binaryDesc, binarySam, "addI16Impl");
            } else if (kind == KernelKind.BINARY_SUB) {
                emitBinaryI16(code, "VECTOR_OP_SUB", aSlot, bSlot, outSlot, binaryDesc, binarySam, "subI16Impl");
            } else if (kind == KernelKind.BINARY_MUL) {
                emitBinaryI16(code, "VECTOR_OP_MUL", aSlot, bSlot, outSlot, binaryDesc, binarySam, "mulI16Impl");
            } else if (kind == KernelKind.BINARY_AND) {
                emitBinaryI16(code, "VECTOR_OP_AND", aSlot, bSlot, outSlot, binaryDesc, binarySam, "andI16Impl");
            } else if (kind == KernelKind.BINARY_OR) {
                emitBinaryI16(code, "VECTOR_OP_OR", aSlot, bSlot, outSlot, binaryDesc, binarySam, "orI16Impl");
            } else if (kind == KernelKind.BINARY_XOR) {
                emitBinaryI16(code, "VECTOR_OP_XOR", aSlot, bSlot, outSlot, binaryDesc, binarySam, "xorI16Impl");
            } else {
                throw new IllegalArgumentException("Unexpected I16 binary op: " + kind);
            }
        }

        @Override
        /**
         * Returns whether widened short load is available.
         * @return {@code true} if the condition holds
         */
        public boolean hasWidenedShortLoad() {
            return useConvert;
        }

        @Override
        public void emitLoadWidenedShortToI32(CodeBuilder code, VectorKernelGenerator.ElementType srcType,
                                              int addrSlot, int offsetSlot, long extraByteOffset,
                                              int ptrTmpSlot, int outVecSlot) {
            boolean signed = srcType == VectorKernelGenerator.ElementType.I16;
            code.lload(addrSlot);
            code.lload(offsetSlot);
            code.ladd();
            if (extraByteOffset != 0L) {
                code.ldc(extraByteOffset);
                code.ladd();
            }
            code.lstore(ptrTmpSlot);
            code.ldc(CD_SHORT8_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_SHORT, "load");
            code.getstatic(CD_OPS, "I32_LENGTH", CD_INT);
            code.aconst_null();
            code.lload(ptrTmpSlot);
            code.iconst_0();
            code.aconst_null();
            code.lload(ptrTmpSlot);
            code.aconst_null();
            emitLambda(code, "load", CD_LOAD_OP, loadSam, "loadShort8Impl", loadSam);
            code.invokestatic(CD_VS, "load", loadDesc);
            code.checkcast(CD_SHORT8_PAYLOAD);
            code.astore(outVecSlot);

            code.getstatic(CD_OPS, signed ? "VECTOR_OP_CAST" : "VECTOR_OP_UCAST", CD_INT);
            code.ldc(CD_SHORT8_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_SHORT, "convert");
            code.getstatic(CD_OPS, "I32_LENGTH", CD_INT);
            code.ldc(CD_INT8_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_INT, "convert");
            code.getstatic(CD_OPS, "I32_LENGTH", CD_INT);
            code.aload(outVecSlot);
            code.aconst_null();
            emitLambda(code, "apply", CD_CONVERT_OP, convertSam,
                    signed ? "castI16ToI32Impl" : "castU16ToI32Impl", convertSam);
            code.invokestatic(CD_VS, "convert", convertDesc);
            code.checkcast(CD_INT8_PAYLOAD);
            code.astore(outVecSlot);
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
                code.getstatic(CD_OPS, "I32_LENGTH", CD_INT);
                code.ldc(bits & 0xFFFF_FFFFL);
                code.getstatic(CD_OPS, "MODE_BROADCAST", CD_INT);
                code.aconst_null();
                emitLambda(code, "fromBits", CD_FROM_BITS_OP, fromBitsSam, "broadcastI32Impl", fromBitsSam);
                code.invokestatic(CD_VS, "fromBitsCoerced", fromBitsDesc);
                code.checkcast(CD_INT8_PAYLOAD);
                code.astore(outVecSlot);
            } else if (bits == 0L) {
                code.getstatic(CD_OPS, "ZERO_I32", CD_INT8_PAYLOAD);
                code.astore(outVecSlot);
            } else {
                int val = (int) bits;
                code.loadConstant(I32_LANES);
                code.newarray(TypeKind.INT);
                code.astore(outVecSlot);
                for (int lane = 0; lane < I32_LANES; lane++) {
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
         * Emit zero i32 vec.
         * @param code the code value
         * @param outVecSlot the out vec slot value
         */
        public void emitZeroI32Vec(CodeBuilder code, int outVecSlot) {
            emitBroadcastI32BitsVec(code, 0L, outVecSlot);
        }

        @Override
        /**
         * Emit widen add i16 to i32.
         * @param code the code value
         * @param shortVecSlot the short vec slot value
         * @param i32AccLowSlot the i32 acc low slot value
         * @param i32AccHighSlot the i32 acc high slot value
         */
        public void emitWidenAddI16ToI32(CodeBuilder code, int shortVecSlot, int i32AccLowSlot, int i32AccHighSlot) {
            code.aload(shortVecSlot);
            code.aload(i32AccLowSlot);
            code.invokestatic(CD_OPS, "widenAddI16Low", MTD_WIDEN_ADD);
            code.astore(i32AccLowSlot);
            code.aload(shortVecSlot);
            code.aload(i32AccHighSlot);
            code.invokestatic(CD_OPS, "widenAddI16High", MTD_WIDEN_ADD);
            code.astore(i32AccHighSlot);
        }

        @Override
        /**
         * Emit widen add u16 to i32.
         * @param code the code value
         * @param shortVecSlot the short vec slot value
         * @param i32AccLowSlot the i32 acc low slot value
         * @param i32AccHighSlot the i32 acc high slot value
         */
        public void emitWidenAddU16ToI32(CodeBuilder code, int shortVecSlot, int i32AccLowSlot, int i32AccHighSlot) {
            code.aload(shortVecSlot);
            code.aload(i32AccLowSlot);
            code.invokestatic(CD_OPS, "widenAddU16Low", MTD_WIDEN_ADD);
            code.astore(i32AccLowSlot);
            code.aload(shortVecSlot);
            code.aload(i32AccHighSlot);
            code.invokestatic(CD_OPS, "widenAddU16High", MTD_WIDEN_ADD);
            code.astore(i32AccHighSlot);
        }

        @Override
        public void emitWidenMulAccI16I16ToI32(CodeBuilder code, int aShortVecSlot, int bShortVecSlot,
                                                int i32AccLowSlot, int i32AccHighSlot) {
            code.aload(aShortVecSlot);
            code.aload(bShortVecSlot);
            code.aload(i32AccLowSlot);
            code.invokestatic(CD_OPS, "widenMulAccI16I16Low", MTD_WIDEN_MUL_ACC);
            code.astore(i32AccLowSlot);
            code.aload(aShortVecSlot);
            code.aload(bShortVecSlot);
            code.aload(i32AccHighSlot);
            code.invokestatic(CD_OPS, "widenMulAccI16I16High", MTD_WIDEN_MUL_ACC);
            code.astore(i32AccHighSlot);
        }

        @Override
        public void emitWidenMulAccU16U16ToI32(CodeBuilder code, int aShortVecSlot, int bShortVecSlot,
                                                int i32AccLowSlot, int i32AccHighSlot) {
            code.aload(aShortVecSlot);
            code.aload(bShortVecSlot);
            code.aload(i32AccLowSlot);
            code.invokestatic(CD_OPS, "widenMulAccU16U16Low", MTD_WIDEN_MUL_ACC);
            code.astore(i32AccLowSlot);
            code.aload(aShortVecSlot);
            code.aload(bShortVecSlot);
            code.aload(i32AccHighSlot);
            code.invokestatic(CD_OPS, "widenMulAccU16U16High", MTD_WIDEN_MUL_ACC);
            code.astore(i32AccHighSlot);
        }

        @Override
        public void emitWidenMulAccU16I16ToI32(CodeBuilder code, int aShortVecSlot, int bShortVecSlot,
                                                int i32AccLowSlot, int i32AccHighSlot) {
            code.aload(aShortVecSlot);
            code.aload(bShortVecSlot);
            code.aload(i32AccLowSlot);
            code.invokestatic(CD_OPS, "widenMulAccU16I16Low", MTD_WIDEN_MUL_ACC);
            code.astore(i32AccLowSlot);
            code.aload(aShortVecSlot);
            code.aload(bShortVecSlot);
            code.aload(i32AccHighSlot);
            code.invokestatic(CD_OPS, "widenMulAccU16I16High", MTD_WIDEN_MUL_ACC);
            code.astore(i32AccHighSlot);
        }
    }

    private static void emitBinaryI16(CodeBuilder code, String opField, int aSlot, int bSlot, int outSlot,
                                      MethodTypeDesc vsDesc, MethodTypeDesc samDesc, String implName) {
        code.getstatic(CD_OPS, opField, CD_INT);
        code.ldc(CD_SHORT16_PAYLOAD);
        code.aconst_null();
        VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_SHORT, "binaryOp");
        code.getstatic(CD_OPS, "LENGTH", CD_INT);
        code.aload(aSlot);
        code.aload(bSlot);
        code.aconst_null();
        emitLambda(code, "apply", CD_BINARY_OP, samDesc, implName, samDesc);
        code.invokestatic(CD_VS, "binaryOp", vsDesc);
        code.checkcast(CD_SHORT16_PAYLOAD);
        code.astore(outSlot);
    }

    private static void emitBinaryI32(CodeBuilder code, String opField, int aSlot, int bSlot, int outSlot,
                                      MethodTypeDesc vsDesc, MethodTypeDesc samDesc, String implName) {
        code.getstatic(CD_OPS, opField, CD_INT);
        code.ldc(CD_INT8_PAYLOAD);
        code.aconst_null();
        VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_INT, "binaryOp");
        code.getstatic(CD_OPS, "I32_LENGTH", CD_INT);
        code.aload(aSlot);
        code.aload(bSlot);
        code.aconst_null();
        emitLambda(code, "apply", CD_BINARY_OP, samDesc, implName, samDesc);
        code.invokestatic(CD_VS, "binaryOp", vsDesc);
        code.checkcast(CD_INT8_PAYLOAD);
        code.astore(outSlot);
    }

    private static void emitIntBinaryScalarOp(CodeBuilder code, int opKind) {
        if (opKind == OP_ADD) {
            code.iadd();
        } else if (opKind == OP_SUB) {
            code.isub();
        } else if (opKind == OP_MUL) {
            code.imul();
        } else if (opKind == OP_AND) {
            code.iand();
        } else if (opKind == OP_OR) {
            code.ior();
        } else if (opKind == OP_XOR) {
            code.ixor();
        } else {
            throw new IllegalArgumentException("Unknown opKind: " + opKind);
        }
    }

    private static void addIntConstant(ClassBuilder cb, String name, int value) {
        cb.withField(name, CD_INT, fb -> {
            fb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
            fb.with(ConstantValueAttribute.of(value));
        });
    }

    private static void addLoadImpl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("loadImpl", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.lload(1);
                code.lstore(4);
                code.loadConstant(LANES);
                code.newarray(TypeKind.SHORT);
                code.astore(6);
                for (int i = 0; i < LANES; i++) {
                    code.aload(6);
                    code.loadConstant(i);
                    code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                    code.aconst_null();
                    code.lload(4);
                    code.loadConstant((long) i * Short.BYTES);
                    code.ladd();
                    code.invokevirtual(CD_UNSAFE, "getShortUnaligned", MTD_UNSAFE_GET_SHORT_UNALIGNED);
                    code.sastore();
                }
                code.new_(CD_SHORT16_PAYLOAD);
                code.dup();
                code.aload(6);
                code.invokespecial(CD_SHORT16_PAYLOAD, "<init>", MTD_SHORT_PAYLOAD_CTOR);
                code.areturn();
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
                code.checkcast(CD_SHORT16_PAYLOAD);
                code.invokevirtual(CD_SHORT16_PAYLOAD, "vec", MTD_SHORT_PAYLOAD_VEC);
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
                code.iconst_1();
                code.lshl();
                code.ladd();
                code.aload(4);
                code.iload(5);
                code.saload();
                code.invokevirtual(CD_UNSAFE, "putShortUnaligned", MTD_UNSAFE_PUT_SHORT_UNALIGNED);
                code.iinc(5, 1);
                code.goto_(loop);
                code.labelBinding(done);
                code.return_(TypeKind.VOID);
            });
        });
    }

    private static void addShortBinaryImpl(ClassBuilder cb, String name, MethodTypeDesc samDesc, int opKind) {
        cb.withMethod(name, samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(0);
                code.checkcast(CD_SHORT16_PAYLOAD);
                code.invokevirtual(CD_SHORT16_PAYLOAD, "vec", MTD_SHORT_PAYLOAD_VEC);
                code.astore(3);
                code.aload(1);
                code.checkcast(CD_SHORT16_PAYLOAD);
                code.invokevirtual(CD_SHORT16_PAYLOAD, "vec", MTD_SHORT_PAYLOAD_VEC);
                code.astore(4);
                code.loadConstant(LANES);
                code.newarray(TypeKind.SHORT);
                code.astore(5);
                for (int i = 0; i < LANES; i++) {
                    code.aload(5);
                    code.loadConstant(i);
                    code.aload(3);
                    code.loadConstant(i);
                    code.saload();
                    code.aload(4);
                    code.loadConstant(i);
                    code.saload();
                    emitIntBinaryScalarOp(code, opKind);
                    code.i2s();
                    code.sastore();
                }
                code.new_(CD_SHORT16_PAYLOAD);
                code.dup();
                code.aload(5);
                code.invokespecial(CD_SHORT16_PAYLOAD, "<init>", MTD_SHORT_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }

    private static void addIntBinaryImpl(ClassBuilder cb, String name, MethodTypeDesc samDesc, int opKind) {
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
                code.loadConstant(I32_LANES);
                code.newarray(TypeKind.INT);
                code.astore(5);
                for (int i = 0; i < I32_LANES; i++) {
                    code.aload(5);
                    code.loadConstant(i);
                    code.aload(3);
                    code.loadConstant(i);
                    code.iaload();
                    code.aload(4);
                    code.loadConstant(i);
                    code.iaload();
                    emitIntBinaryScalarOp(code, opKind);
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

    private static void addSumReduceI32Impl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("sumReduceI32Impl", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(0);
                code.checkcast(CD_INT8_PAYLOAD);
                code.invokevirtual(CD_INT8_PAYLOAD, "vec", MTD_INT_PAYLOAD_VEC);
                code.astore(2);
                code.iconst_0();
                code.istore(3);
                for (int i = 0; i < I32_LANES; i++) {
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

    private static void addBroadcastI32Impl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("broadcastI32Impl", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.lload(0);
                code.l2i();
                code.istore(3);
                code.loadConstant(I32_LANES);
                code.newarray(TypeKind.INT);
                code.astore(4);
                for (int i = 0; i < I32_LANES; i++) {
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

    private static void addLoadShort8Impl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("loadShort8Impl", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.lload(1);
                code.lstore(4);
                code.loadConstant(I32_LANES);
                code.newarray(TypeKind.SHORT);
                code.astore(6);
                for (int i = 0; i < I32_LANES; i++) {
                    code.aload(6);
                    code.loadConstant(i);
                    code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                    code.aconst_null();
                    code.lload(4);
                    code.loadConstant((long) i * Short.BYTES);
                    code.ladd();
                    code.invokevirtual(CD_UNSAFE, "getShortUnaligned", MTD_UNSAFE_GET_SHORT_UNALIGNED);
                    code.sastore();
                }
                code.new_(CD_SHORT8_PAYLOAD);
                code.dup();
                code.aload(6);
                code.invokespecial(CD_SHORT8_PAYLOAD, "<init>", MTD_SHORT_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }

    private static void addCastShortToI32Impl(ClassBuilder cb, String name, MethodTypeDesc samDesc, boolean signed) {
        cb.withMethod(name, samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(0);
                code.checkcast(CD_SHORT8_PAYLOAD);
                code.invokevirtual(CD_SHORT8_PAYLOAD, "vec", MTD_SHORT_PAYLOAD_VEC);
                code.astore(2);
                code.loadConstant(I32_LANES);
                code.newarray(TypeKind.INT);
                code.astore(3);
                for (int i = 0; i < I32_LANES; i++) {
                    code.aload(3);
                    code.loadConstant(i);
                    code.aload(2);
                    code.loadConstant(i);
                    code.saload();
                    if (!signed) {
                        code.ldc(0xFFFF);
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

    private static void addWidenAddHelper(ClassBuilder cb, String name, boolean signed, int baseLane,
                                          MethodTypeDesc binaryDesc, MethodTypeDesc binarySam) {
        cb.withMethod(name, MTD_WIDEN_ADD, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(0);
                code.invokevirtual(CD_SHORT16_PAYLOAD, "vec", MTD_SHORT_PAYLOAD_VEC);
                code.astore(2);
                code.loadConstant(I32_LANES);
                code.newarray(TypeKind.INT);
                code.astore(3);
                for (int i = 0; i < I32_LANES; i++) {
                    code.aload(3);
                    code.loadConstant(i);
                    code.aload(2);
                    code.loadConstant(baseLane + i);
                    code.saload();
                    if (!signed) {
                        code.ldc(0xFFFF);
                        code.iand();
                    }
                    code.iastore();
                }
                code.new_(CD_INT8_PAYLOAD);
                code.dup();
                code.aload(3);
                code.invokespecial(CD_INT8_PAYLOAD, "<init>", MTD_INT_PAYLOAD_CTOR);
                code.astore(4);
                emitBinaryI32(code, "VECTOR_OP_ADD", 1, 4, 4, binaryDesc, binarySam, "addI32Impl");
                code.aload(4);
                code.areturn();
            });
        });
    }

    private static void addWidenMulAccHelper(ClassBuilder cb, String name, boolean signedA, boolean signedB,
                                             int baseLane, MethodTypeDesc binaryDesc, MethodTypeDesc binarySam) {
        cb.withMethod(name, MTD_WIDEN_MUL_ACC, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(0);
                code.invokevirtual(CD_SHORT16_PAYLOAD, "vec", MTD_SHORT_PAYLOAD_VEC);
                code.astore(3);
                code.aload(1);
                code.invokevirtual(CD_SHORT16_PAYLOAD, "vec", MTD_SHORT_PAYLOAD_VEC);
                code.astore(4);
                code.loadConstant(I32_LANES);
                code.newarray(TypeKind.INT);
                code.astore(5);
                code.loadConstant(I32_LANES);
                code.newarray(TypeKind.INT);
                code.astore(6);
                for (int i = 0; i < I32_LANES; i++) {
                    code.aload(5);
                    code.loadConstant(i);
                    code.aload(3);
                    code.loadConstant(baseLane + i);
                    code.saload();
                    if (!signedA) {
                        code.ldc(0xFFFF);
                        code.iand();
                    }
                    code.iastore();

                    code.aload(6);
                    code.loadConstant(i);
                    code.aload(4);
                    code.loadConstant(baseLane + i);
                    code.saload();
                    if (!signedB) {
                        code.ldc(0xFFFF);
                        code.iand();
                    }
                    code.iastore();
                }
                code.new_(CD_INT8_PAYLOAD);
                code.dup();
                code.aload(5);
                code.invokespecial(CD_INT8_PAYLOAD, "<init>", MTD_INT_PAYLOAD_CTOR);
                code.astore(7);
                code.new_(CD_INT8_PAYLOAD);
                code.dup();
                code.aload(6);
                code.invokespecial(CD_INT8_PAYLOAD, "<init>", MTD_INT_PAYLOAD_CTOR);
                code.astore(8);
                emitBinaryI32(code, "VECTOR_OP_MUL", 7, 8, 7, binaryDesc, binarySam, "mulI32Impl");
                emitBinaryI32(code, "VECTOR_OP_ADD", 2, 7, 7, binaryDesc, binarySam, "addI32Impl");
                code.aload(7);
                code.areturn();
            });
        });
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
