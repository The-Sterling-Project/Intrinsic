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
 * 8-lane float vector kernel and VectorSupport emitter for off-heap and heap-backed operations.
 */
public final class IntrinsicFloat8 {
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
            throw new IllegalStateException("Float8 VectorSupport payload unavailable", initError);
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
            throw new IllegalStateException("Float8 VectorSupport payload unavailable", initError);
        }
        storeHeapFallback(base, offset, value);
    }

    private static Object loadHeapFallback(Object c, long o, Object s) {
        float[] v = new float[LANES];
        jdk.internal.misc.Unsafe u = jdk.internal.misc.Unsafe.getUnsafe();
        for (int i = 0; i < LANES; i++) {
            v[i] = u.getFloat(c, o + (long) i * Float.BYTES);
        }
        try {
            MethodHandle ctor = PAYLOAD_CTOR;
            if (ctor == null) {
                throw new IllegalStateException("Float8 VectorSupport payload constructor unavailable", initError);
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
                throw new IllegalStateException("Float8 VectorSupport payload vec accessor unavailable", initError);
            }
            float[] arr = (float[]) vecGetter.invoke(v);
            jdk.internal.misc.Unsafe u = jdk.internal.misc.Unsafe.getUnsafe();
            for (int i = 0; i < LANES; i++) {
                u.putFloat(c, o + (long) i * Float.BYTES, arr[i]);
            }
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }
    private static final String PAYLOAD_NAME = "jdk.internal.vm.vector.Float8Payload";
    private static final String MASK_PAYLOAD_NAME = "jdk.internal.vm.vector.Float8MaskPayload";
    private static final String OPS_NAME = "jdk.internal.vm.vector.Float8Ops";
    private static final String LOAD_OP_NAME = "jdk.internal.vm.vector.VectorSupport$LoadOperation";
    private static final String STORE_OP_NAME = "jdk.internal.vm.vector.VectorSupport$StoreVectorOperation";
    private static final String BINARY_OP_NAME = "jdk.internal.vm.vector.VectorSupport$BinaryOperation";
    private static final String TERNARY_OP_NAME = "jdk.internal.vm.vector.VectorSupport$TernaryOperation";
    private static final String REDUCTION_OP_NAME = "jdk.internal.vm.vector.VectorSupport$ReductionOperation";
    private static final String FROM_BITS_OP_NAME = "jdk.internal.vm.vector.VectorSupport$FromBitsCoercedOperation";
    private static final String COMPARE_OP_NAME = "jdk.internal.vm.vector.VectorSupport$VectorCompareOp";
    private static final String BLEND_OP_NAME = "jdk.internal.vm.vector.VectorSupport$VectorBlendOp";
    private static final ClassDesc CD_OBJECT = ConstantDescs.CD_Object;
    private static final ClassDesc CD_CLASS = ConstantDescs.CD_Class;
    private static final ClassDesc CD_INT = ConstantDescs.CD_int;
    private static final ClassDesc CD_LONG = ConstantDescs.CD_long;
    private static final ClassDesc CD_FLOAT = ConstantDescs.CD_float;
    private static final ClassDesc CD_VOID = ConstantDescs.CD_void;
    private static final ClassDesc CD_FLOAT_ARRAY = CD_FLOAT.arrayType();
    private static final ClassDesc CD_BOOL_ARRAY = ConstantDescs.CD_boolean.arrayType();
    private static final ClassDesc CD_FLOAT_WRAPPER = ClassDesc.of("java.lang.Float");
    private static final ClassDesc CD_MATH = ClassDesc.of("java.lang.Math");
    private static final ClassDesc CD_UNSAFE = ClassDesc.of("jdk.internal.misc.Unsafe");
    private static final ClassDesc CD_VS = ClassDesc.of("jdk.internal.vm.vector.VectorSupport");
    private static final ClassDesc CD_VECTOR_PAYLOAD = ClassDesc.of("jdk.internal.vm.vector.VectorSupport$VectorPayload");
    private static final ClassDesc CD_VECTOR = ClassDesc.of("jdk.internal.vm.vector.VectorSupport$Vector");
    private static final ClassDesc CD_VECTOR_MASK = ClassDesc.of("jdk.internal.vm.vector.VectorSupport$VectorMask");
    private static final ClassDesc CD_LOAD_OP = ClassDesc.of(LOAD_OP_NAME);
    private static final ClassDesc CD_STORE_OP = ClassDesc.of(STORE_OP_NAME);
    private static final ClassDesc CD_BINARY_OP = ClassDesc.of(BINARY_OP_NAME);
    private static final ClassDesc CD_TERNARY_OP = ClassDesc.of(TERNARY_OP_NAME);
    private static final ClassDesc CD_REDUCTION_OP = ClassDesc.of(REDUCTION_OP_NAME);
    private static final ClassDesc CD_FROM_BITS_OP = ClassDesc.of(FROM_BITS_OP_NAME);
    private static final ClassDesc CD_COMPARE_OP = ClassDesc.of(COMPARE_OP_NAME);
    private static final ClassDesc CD_BLEND_OP = ClassDesc.of(BLEND_OP_NAME);
    private static final ClassDesc CD_PAYLOAD = ClassDesc.of(PAYLOAD_NAME);
    private static final ClassDesc CD_MASK_PAYLOAD = ClassDesc.of(MASK_PAYLOAD_NAME);
    private static final ClassDesc CD_OPS = ClassDesc.of(OPS_NAME);
    private static final ClassDesc CD_FORCE_INLINE = ClassDesc.of("jdk.internal.vm.annotation.ForceInline");
    private static final ClassDesc CD_STABLE = ClassDesc.of("jdk.internal.vm.annotation.Stable");
    private static final ClassDesc CD_LAMBDA_METAFACTORY = ClassDesc.of("java.lang.invoke.LambdaMetafactory");

    private static final MethodTypeDesc MTD_VOID = MethodTypeDesc.of(CD_VOID);
    private static final MethodTypeDesc MTD_UNSAFE_GET_INT_UNALIGNED = MethodTypeDesc.of(CD_INT, CD_OBJECT, CD_LONG);
    private static final MethodTypeDesc MTD_UNSAFE_PUT_INT_UNALIGNED = MethodTypeDesc.of(CD_VOID, CD_OBJECT, CD_LONG, CD_INT);
    private static final MethodTypeDesc MTD_INT_BITS_TO_FLOAT = MethodTypeDesc.of(CD_FLOAT, CD_INT);
    private static final MethodTypeDesc MTD_FLOAT_TO_RAW_INT_BITS = MethodTypeDesc.of(CD_INT, CD_FLOAT);
    private static final MethodTypeDesc MTD_VECTOR_CTOR = MethodTypeDesc.of(CD_VOID, CD_OBJECT);
    private static final MethodTypeDesc MTD_PAYLOAD_CTOR = MethodTypeDesc.of(CD_VOID, CD_FLOAT_ARRAY);
    private static final MethodTypeDesc MTD_PAYLOAD_VEC = MethodTypeDesc.of(CD_FLOAT_ARRAY);
    private static final MethodTypeDesc MTD_MASK_PAYLOAD_CTOR = MethodTypeDesc.of(CD_VOID, CD_BOOL_ARRAY);
    private static final MethodTypeDesc MTD_MASK_PAYLOAD_ARR = MethodTypeDesc.of(CD_BOOL_ARRAY);
    private static final MethodTypeDesc MTD_MATH_FMA = MethodTypeDesc.of(CD_FLOAT, CD_FLOAT, CD_FLOAT, CD_FLOAT);
    private static final MethodTypeDesc MTD_GET_UNSAFE = MethodTypeDesc.of(CD_UNSAFE);
    private static final MethodTypeDesc MTD_STORE_IMPL = MethodTypeDesc.of(CD_VOID, CD_LONG, CD_INT, CD_OBJECT);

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

    @Stable
    private static final MethodHandle ADD_LOOP;
    @Stable
    private static final MethodHandle SUB_LOOP;
    @Stable
    private static final MethodHandle MUL_LOOP;
    @Stable
    private static final MethodHandle MIN_LOOP;
    @Stable
    private static final MethodHandle MAX_LOOP;
    @Stable
    private static final MethodHandle FMA_LOOP;
    @Stable
    private static final MethodHandle SUM_LOOP;
    @Stable
    private static final MethodHandle DOT_LOOP;
    @Stable
    private static final MethodHandle AXPY_LOOP;
    @Stable
    private static final MethodHandle SCALE_LOOP;
    @Stable
    private static final MethodHandle MIN_F32_LOOP;
    @Stable
    private static final MethodHandle MAX_F32_LOOP;
    private static final boolean AVAILABLE;
    private static final boolean COERCED_REDUCTION_AVAILABLE;
    private static final boolean BROADCAST_AVAILABLE;
    private static final Throwable initError;

    private static final int OP_ADD = 0;
    private static final int OP_SUB = 1;
    private static final int OP_MUL = 2;
    private static final int OP_MIN = 3;
    private static final int OP_MAX = 4;
    private static final int OP_DIV = 5;

    static {
        MethodHandle addLoop = null;
        MethodHandle subLoop = null;
        MethodHandle mulLoop = null;
        MethodHandle minLoop = null;
        MethodHandle maxLoop = null;
        MethodHandle fmaLoop = null;
        MethodHandle sumLoop = null;
        MethodHandle dotLoop = null;
        MethodHandle axpyLoop = null;
        MethodHandle scaleLoop = null;
        MethodHandle minF32Loop = null;
        MethodHandle maxF32Loop = null;
        boolean available = false;
        boolean coercedReduction = false;
        boolean broadcastAvailable = false;
        Throwable error = null;
        try {
            ClassLoader cl = IntrinsicFloat8.class.getClassLoader();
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
            int opDiv = staticIntOrDefault(vectorSupport, "VECTOR_OP_DIV", -1);
            int opMin = staticIntOrDefault(vectorSupport, "VECTOR_OP_MIN", -1);
            int opMax = staticIntOrDefault(vectorSupport, "VECTOR_OP_MAX", -1);
            int opFma = staticInt(vectorSupport, "VECTOR_OP_FMA");
            int opSqrt = staticIntOrDefault(vectorSupport, "VECTOR_OP_SQRT", -1);
            int opAbs = staticIntOrDefault(vectorSupport, "VECTOR_OP_ABS", -1);

            MethodTypeDesc loadDesc = findLoadDescriptor(vectorSupport);
            MethodTypeDesc storeDesc = findStoreDescriptor(vectorSupport);
            MethodTypeDesc binaryDesc = findBinaryDescriptor(vectorSupport);
            MethodTypeDesc ternaryDesc = findTernaryDescriptor(vectorSupport);
            MethodTypeDesc loadSam = findLoadSam();
            MethodTypeDesc storeSam = findStoreSam();
            MethodTypeDesc binarySam = findBinarySam();
            MethodTypeDesc ternarySam = findTernarySam();

            MethodTypeDesc reductionDesc;
            MethodTypeDesc reductionSam;
            try {
                MethodTypeDesc candidateDesc = findReductionDescriptor(vectorSupport);
                MethodTypeDesc candidateSam = findReductionSam();
                reductionDesc = candidateDesc;
                reductionSam = candidateSam;
                coercedReduction = true;
            } catch (Throwable ignored) {
                reductionDesc = null;
                reductionSam = null;
            }

            int modeBroadcast = staticIntOrDefault(vectorSupport, "MODE_BROADCAST", -1);
            MethodTypeDesc fromBitsDesc = null;
            MethodTypeDesc fromBitsSam = null;
            if (modeBroadcast >= 0) {
                try {
                    fromBitsDesc = findFromBitsDescriptor(vectorSupport);
                    fromBitsSam = findFromBitsSam();
                    broadcastAvailable = true;
                } catch (Throwable ignored) {
                    fromBitsDesc = null;
                    fromBitsSam = null;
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

            Class<?> payloadClass = defineOrLoad(vsLookup, PAYLOAD_NAME, generatePayload());
            Class<?> maskPayloadClass = defineOrLoad(vsLookup, MASK_PAYLOAD_NAME, generateMaskPayload());
            Class<?> opsClass = defineOrLoad(vsLookup, OPS_NAME, generateOps(
                    opAdd, opSub, opMul, opDiv, opMin, opMax, opFma, opSqrt, opAbs, modeBroadcast,
                    loadDesc, storeDesc, binaryDesc, ternaryDesc, reductionDesc, fromBitsDesc,
                    compareDesc, blendDesc,
                    loadSam, storeSam, binarySam, ternarySam, reductionSam, fromBitsSam,
                    compareSam, blendSam));
            vsLookup.ensureInitialized(payloadClass);
            vsLookup.ensureInitialized(maskPayloadClass);
            vsLookup.ensureInitialized(opsClass);
            PAYLOAD_CTOR = vsLookup.findConstructor(payloadClass, MethodType.methodType(void.class, float[].class));
            PAYLOAD_VEC = vsLookup.findVirtual(payloadClass, "vec", MethodType.methodType(float[].class));
            PAYLOAD_CLASS = payloadClass;

            MethodHandles.Lookup opsLookup = implLookup.in(opsClass);
            MethodType binType = MethodType.methodType(void.class, long.class, long.class, long.class, int.class);
            addLoop = opsLookup.findStatic(opsClass, "addLoop", binType);
            if (opSub >= 0) subLoop = opsLookup.findStatic(opsClass, "subLoop", binType);
            mulLoop = opsLookup.findStatic(opsClass, "mulLoop", binType);
            if (opMin >= 0) minLoop = opsLookup.findStatic(opsClass, "minLoop", binType);
            if (opMax >= 0) maxLoop = opsLookup.findStatic(opsClass, "maxLoop", binType);
            fmaLoop = opsLookup.findStatic(opsClass, "fmaLoop", MethodType.methodType(void.class, long.class,
                    long.class, long.class, long.class, int.class));
            sumLoop = opsLookup.findStatic(opsClass, "sum", MethodType.methodType(float.class, long.class, int.class));
            dotLoop = opsLookup.findStatic(opsClass, "dot", MethodType.methodType(float.class, long.class, long.class, int.class));
            if (broadcastAvailable) {
                axpyLoop = opsLookup.findStatic(opsClass, "axpyLoop",
                        MethodType.methodType(void.class, float.class, long.class, long.class, long.class, int.class));
                scaleLoop = opsLookup.findStatic(opsClass, "scaleLoop",
                        MethodType.methodType(void.class, float.class, long.class, long.class, int.class));
            }
            if (opMin >= 0) {
                minF32Loop = opsLookup.findStatic(opsClass, "minF32", MethodType.methodType(float.class, long.class, int.class));
            }
            if (opMax >= 0) {
                maxF32Loop = opsLookup.findStatic(opsClass, "maxF32", MethodType.methodType(float.class, long.class, int.class));
            }
            // Payload/Ops succeeded, at least one vector handle is enough to enable VectorSupport.
            available = addLoop != null || subLoop != null || mulLoop != null
                    || minLoop != null || maxLoop != null || fmaLoop != null || sumLoop != null
                    || dotLoop != null || axpyLoop != null || scaleLoop != null
                    || minF32Loop != null || maxF32Loop != null;
        } catch (Throwable t) {
            error = t;
            coercedReduction = false;
            broadcastAvailable = false;
        }
        ADD_LOOP = addLoop;
        SUB_LOOP = subLoop;
        MUL_LOOP = mulLoop;
        MIN_LOOP = minLoop;
        MAX_LOOP = maxLoop;
        FMA_LOOP = fmaLoop;
        SUM_LOOP = sumLoop;
        DOT_LOOP = dotLoop;
        AXPY_LOOP = axpyLoop;
        SCALE_LOOP = scaleLoop;
        MIN_F32_LOOP = minF32Loop;
        MAX_F32_LOOP = maxF32Loop;
        AVAILABLE = available;
        COERCED_REDUCTION_AVAILABLE = coercedReduction;
        BROADCAST_AVAILABLE = broadcastAvailable;
        initError = error;
    }

    private IntrinsicFloat8() {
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
     * Returns whether vectorized add is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedAdd() {
        return ADD_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized sub is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedSub() {
        return SUB_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized mul is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedMul() {
        return MUL_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized min is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedMin() {
        return MIN_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized max is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedMax() {
        return MAX_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized fma is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedFma() {
        return FMA_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized sum is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedSum() {
        return SUM_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized dot is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedDot() {
        return DOT_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized axpy is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedAxpy() {
        return AXPY_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized scale is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedScale() {
        return SCALE_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized min f32 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedMinF32() {
        return MIN_F32_LOOP != null;
    }

    @ForceInline
    /**
     * Returns whether vectorized max f32 is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedMaxF32() {
        return MAX_F32_LOOP != null;
    }

    @ForceInline
    /**
     * Add loop.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void addLoop(long addrA, long addrB, long addrOut, int count) {
        if (count <= 0) return;
        long bytes = (long) count * Float.BYTES;
        if (ADD_LOOP == null || overlaps(addrOut, addrA, bytes) || overlaps(addrOut, addrB, bytes)) {
            scalarAdd(addrA, addrB, addrOut, count);
            return;
        }
        try {
            ADD_LOOP.invokeExact(addrA, addrB, addrOut, count);
        } catch (Throwable t) {
            throw new IllegalStateException("Float8 addLoop failed", t);
        }
    }

    @ForceInline
    /**
     * Sub loop.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void subLoop(long addrA, long addrB, long addrOut, int count) {
        if (count <= 0) return;
        long bytes = (long) count * Float.BYTES;
        if (SUB_LOOP == null || overlaps(addrOut, addrA, bytes) || overlaps(addrOut, addrB, bytes)) {
            scalarSub(addrA, addrB, addrOut, count);
            return;
        }
        try {
            SUB_LOOP.invokeExact(addrA, addrB, addrOut, count);
        } catch (Throwable t) {
            throw new IllegalStateException("Float8 subLoop failed", t);
        }
    }

    @ForceInline
    /**
     * Mul loop.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void mulLoop(long addrA, long addrB, long addrOut, int count) {
        if (count <= 0) return;
        long bytes = (long) count * Float.BYTES;
        if (MUL_LOOP == null || overlaps(addrOut, addrA, bytes) || overlaps(addrOut, addrB, bytes)) {
            scalarMul(addrA, addrB, addrOut, count);
            return;
        }
        try {
            MUL_LOOP.invokeExact(addrA, addrB, addrOut, count);
        } catch (Throwable t) {
            throw new IllegalStateException("Float8 mulLoop failed", t);
        }
    }

    @ForceInline
    /**
     * Min loop.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void minLoop(long addrA, long addrB, long addrOut, int count) {
        if (count <= 0) return;
        long bytes = (long) count * Float.BYTES;
        if (MIN_LOOP == null || overlaps(addrOut, addrA, bytes) || overlaps(addrOut, addrB, bytes)) {
            scalarMin(addrA, addrB, addrOut, count);
            return;
        }
        try {
            MIN_LOOP.invokeExact(addrA, addrB, addrOut, count);
        } catch (Throwable t) {
            throw new IllegalStateException("Float8 minLoop failed", t);
        }
    }

    @ForceInline
    /**
     * Max loop.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void maxLoop(long addrA, long addrB, long addrOut, int count) {
        if (count <= 0) return;
        long bytes = (long) count * Float.BYTES;
        if (MAX_LOOP == null || overlaps(addrOut, addrA, bytes) || overlaps(addrOut, addrB, bytes)) {
            scalarMax(addrA, addrB, addrOut, count);
            return;
        }
        try {
            MAX_LOOP.invokeExact(addrA, addrB, addrOut, count);
        } catch (Throwable t) {
            throw new IllegalStateException("Float8 maxLoop failed", t);
        }
    }

    @ForceInline
    /**
     * Fma loop.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrC the addr c value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void fmaLoop(long addrA, long addrB, long addrC, long addrOut, int count) {
        if (count <= 0) return;
        long bytes = (long) count * Float.BYTES;
        if (FMA_LOOP == null
                || overlaps(addrOut, addrA, bytes)
                || overlaps(addrOut, addrB, bytes)
                || overlaps(addrOut, addrC, bytes)) {
            scalarFma(addrA, addrB, addrC, addrOut, count);
            return;
        }
        try {
            FMA_LOOP.invokeExact(addrA, addrB, addrC, addrOut, count);
        } catch (Throwable t) {
            throw new IllegalStateException("Float8 fmaLoop failed", t);
        }
    }

    @ForceInline
    /**
     * Sum.
     * @param addr the addr value
     * @param count the count value
     * @return the result
     */
    public static float sum(long addr, int count) {
        if (count <= 0) return 0.0f;
        if (SUM_LOOP == null) {
            return scalarSum(addr, count);
        }
        try {
            return (float) SUM_LOOP.invokeExact(addr, count);
        } catch (Throwable t) {
            throw new IllegalStateException("Float8 sum failed", t);
        }
    }

    @ForceInline
    /**
     * Dot f32.
     * @param a the a value
     * @param b the b value
     * @param len the len value
     * @return the result
     */
    public static float dotF32(long a, long b, int len) {
        if (len <= 0) return 0.0f;
        if (DOT_LOOP == null) {
            return scalarDotF32(a, b, len);
        }
        try {
            return (float) DOT_LOOP.invokeExact(a, b, len);
        } catch (Throwable t) {
            throw new IllegalStateException("Float8 dotF32 failed", t);
        }
    }

    @ForceInline
    /**
     * Axpy loop.
     * @param alpha the alpha value
     * @param x the x value
     * @param y the y value
     * @param dst the dst value
     * @param len the len value
     */
    public static void axpyLoop(float alpha, long x, long y, long dst, int len) {
        if (len <= 0) return;
        long bytes = (long) len * Float.BYTES;
        if (AXPY_LOOP == null || overlaps(dst, x, bytes) || overlaps(dst, y, bytes)) {
            scalarAxpy(alpha, x, y, dst, len);
            return;
        }
        try {
            AXPY_LOOP.invokeExact(alpha, x, y, dst, len);
        } catch (Throwable t) {
            throw new IllegalStateException("Float8 axpyLoop failed", t);
        }
    }

    @ForceInline
    /**
     * Scale loop.
     * @param alpha the alpha value
     * @param x the x value
     * @param dst the dst value
     * @param len the len value
     */
    public static void scaleLoop(float alpha, long x, long dst, int len) {
        if (len <= 0) return;
        long bytes = (long) len * Float.BYTES;
        if (SCALE_LOOP == null || overlaps(dst, x, bytes)) {
            scalarScale(alpha, x, dst, len);
            return;
        }
        try {
            SCALE_LOOP.invokeExact(alpha, x, dst, len);
        } catch (Throwable t) {
            throw new IllegalStateException("Float8 scaleLoop failed", t);
        }
    }

    @ForceInline
    /**
     * Min f32.
     * @param a the a value
     * @param len the len value
     * @return the result
     */
    public static float minF32(long a, int len) {
        if (len <= 0) return Float.POSITIVE_INFINITY;
        if (MIN_F32_LOOP == null) {
            return scalarMinF32(a, len);
        }
        try {
            return (float) MIN_F32_LOOP.invokeExact(a, len);
        } catch (Throwable t) {
            throw new IllegalStateException("Float8 minF32 failed", t);
        }
    }

    @ForceInline
    /**
     * Max f32.
     * @param a the a value
     * @param len the len value
     * @return the result
     */
    public static float maxF32(long a, int len) {
        if (len <= 0) return Float.NEGATIVE_INFINITY;
        if (MAX_F32_LOOP == null) {
            return scalarMaxF32(a, len);
        }
        try {
            return (float) MAX_F32_LOOP.invokeExact(a, len);
        } catch (Throwable t) {
            throw new IllegalStateException("Float8 maxF32 failed", t);
        }
    }

    @ForceInline
    private static boolean overlaps(long addrOut, long addrIn, long bytes) {
        return VectorKernelGenerator.overlaps(addrOut, addrIn, bytes);
    }

    @ForceInline
    private static void scalarAdd(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Float.BYTES;
            float value = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrA + offset))
                    + Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrB + offset));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, addrOut + offset, Float.floatToRawIntBits(value));
        }
    }

    @ForceInline
    private static void scalarSub(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Float.BYTES;
            float value = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrA + offset))
                    - Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrB + offset));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, addrOut + offset, Float.floatToRawIntBits(value));
        }
    }

    @ForceInline
    private static void scalarMul(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Float.BYTES;
            float value = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrA + offset))
                    * Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrB + offset));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, addrOut + offset, Float.floatToRawIntBits(value));
        }
    }

    @ForceInline
    private static void scalarMin(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Float.BYTES;
            float value = Math.min(Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrA + offset)),
                    Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrB + offset)));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, addrOut + offset, Float.floatToRawIntBits(value));
        }
    }

    @ForceInline
    private static void scalarMax(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Float.BYTES;
            float value = Math.max(Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrA + offset)),
                    Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrB + offset)));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, addrOut + offset, Float.floatToRawIntBits(value));
        }
    }

    @ForceInline
    private static void scalarFma(long addrA, long addrB, long addrC, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Float.BYTES;
            float value = Math.fma(Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrA + offset)),
                    Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrB + offset)),
                    Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addrC + offset)));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, addrOut + offset, Float.floatToRawIntBits(value));
        }
    }

    @ForceInline
    /**
     * Scalar sum.
     * @param addr the addr value
     * @param count the count value
     * @return the result
     */
    public static float scalarSum(long addr, int count) {
        float acc = 0.0f;
        for (int i = 0; i < count; i++) {
            acc += Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, addr + (long) i * Float.BYTES));
        }
        return acc;
    }

    @ForceInline
    /**
     * Scalar dot f32.
     * @param a the a value
     * @param b the b value
     * @param len the len value
     * @return the result
     */
    public static float scalarDotF32(long a, long b, int len) {
        float acc = 0.0f;
        for (int i = 0; i < len; i++) {
            long offset = (long) i * Float.BYTES;
            float va = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, a + offset));
            float vb = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, b + offset));
            acc += va * vb;
        }
        return acc;
    }

    @ForceInline
    /**
     * Scalar axpy.
     * @param alpha the alpha value
     * @param x the x value
     * @param y the y value
     * @param dst the dst value
     * @param len the len value
     */
    public static void scalarAxpy(float alpha, long x, long y, long dst, int len) {
        for (int i = 0; i < len; i++) {
            long offset = (long) i * Float.BYTES;
            float vx = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, x + offset));
            float vy = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, y + offset));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, dst + offset, Float.floatToRawIntBits(alpha * vx + vy));
        }
    }

    @ForceInline
    /**
     * Scalar scale.
     * @param alpha the alpha value
     * @param x the x value
     * @param dst the dst value
     * @param len the len value
     */
    public static void scalarScale(float alpha, long x, long dst, int len) {
        for (int i = 0; i < len; i++) {
            long offset = (long) i * Float.BYTES;
            float vx = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, x + offset));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, dst + offset, Float.floatToRawIntBits(alpha * vx));
        }
    }

    @ForceInline
    /**
     * Scalar min f32.
     * @param a the a value
     * @param len the len value
     * @return the result
     */
    public static float scalarMinF32(long a, int len) {
        float acc = Float.POSITIVE_INFINITY;
        for (int i = 0; i < len; i++) {
            float v = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, a + (long) i * Float.BYTES));
            acc = Math.min(acc, v);
        }
        return acc;
    }

    @ForceInline
    /**
     * Scalar max f32.
     * @param a the a value
     * @param len the len value
     * @return the result
     */
    public static float scalarMaxF32(long a, int len) {
        float acc = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < len; i++) {
            float v = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, a + (long) i * Float.BYTES));
            acc = Math.max(acc, v);
        }
        return acc;
    }

    @ForceInline
    /**
     * Prefix sum f32.
     * @param inAddr the in addr value
     * @param outAddr the out addr value
     * @param len the len value
     */
    public static void prefixSumF32(long inAddr, long outAddr, int len) {
        if (len <= 0) return;
        if (!AVAILABLE || (outAddr != inAddr && Long.compareUnsigned(outAddr - inAddr, (long) len * Float.BYTES) < 0)) {
            prefixSumF32Seq(inAddr, outAddr, len);
            return;
        }
        float carry = 0.0f;
        int i = 0;
        for (; i + LANES <= len; i += LANES) {
            long base = inAddr + (long) i * Float.BYTES;
            float x0 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base));
            float x1 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 4L));
            float x2 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 8L));
            float x3 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 12L));
            float x4 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 16L));
            float x5 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 20L));
            float x6 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 24L));
            float x7 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 28L));
            float a1 = x1 + x0;
            float a2 = x2 + x1;
            float a3 = x3 + x2;
            float a4 = x4 + x3;
            float a5 = x5 + x4;
            float a6 = x6 + x5;
            float a7 = x7 + x6;
            float b2 = a2 + x0;
            float b3 = a3 + a1;
            float b4 = a4 + a2;
            float b5 = a5 + a3;
            float b6 = a6 + a4;
            float b7 = a7 + a5;
            float c4 = b4 + x0;
            float c5 = b5 + a1;
            float c6 = b6 + b2;
            float c7 = b7 + b3;
            x1 = a1; x2 = b2; x3 = b3; x4 = c4; x5 = c5; x6 = c6; x7 = c7;
            x0 += carry; x1 += carry; x2 += carry; x3 += carry;
            x4 += carry; x5 += carry; x6 += carry; x7 += carry;
            long outBase = outAddr + (long) i * Float.BYTES;
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase, Float.floatToRawIntBits(x0));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 4L, Float.floatToRawIntBits(x1));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 8L, Float.floatToRawIntBits(x2));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 12L, Float.floatToRawIntBits(x3));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 16L, Float.floatToRawIntBits(x4));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 20L, Float.floatToRawIntBits(x5));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 24L, Float.floatToRawIntBits(x6));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 28L, Float.floatToRawIntBits(x7));
            carry = x7;
        }
        for (; i < len; i++) {
            carry += Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, inAddr + (long) i * Float.BYTES));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outAddr + (long) i * Float.BYTES, Float.floatToRawIntBits(carry));
        }
    }

    @ForceInline
    private static void prefixSumF32Seq(long inAddr, long outAddr, int len) {
        float carry = 0.0f;
        for (int i = 0; i < len; i++) {
            carry += Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, inAddr + (long) i * Float.BYTES));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outAddr + (long) i * Float.BYTES, Float.floatToRawIntBits(carry));
        }
    }

    @ForceInline
    /**
     * Prefix sum f32 fallback using an 8-lane Hillis-Steele block scan, matching the association order of {@link #prefixSumF32} when non-overlapping.
     * @param inAddr the in addr value
     * @param outAddr the out addr value
     * @param len the len value
     */
    public static void scalarPrefixSumF32(long inAddr, long outAddr, int len) {
        if (len <= 0) return;
        if (outAddr != inAddr && Long.compareUnsigned(outAddr - inAddr, (long) len * Float.BYTES) < 0) {
            prefixSumF32Seq(inAddr, outAddr, len);
            return;
        }
        float carry = 0.0f;
        int i = 0;
        for (; i + LANES <= len; i += LANES) {
            long base = inAddr + (long) i * Float.BYTES;
            float x0 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base));
            float x1 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 4L));
            float x2 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 8L));
            float x3 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 12L));
            float x4 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 16L));
            float x5 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 20L));
            float x6 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 24L));
            float x7 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 28L));
            float a1 = x1 + x0;
            float a2 = x2 + x1;
            float a3 = x3 + x2;
            float a4 = x4 + x3;
            float a5 = x5 + x4;
            float a6 = x6 + x5;
            float a7 = x7 + x6;
            float b2 = a2 + x0;
            float b3 = a3 + a1;
            float b4 = a4 + a2;
            float b5 = a5 + a3;
            float b6 = a6 + a4;
            float b7 = a7 + a5;
            float c4 = b4 + x0;
            float c5 = b5 + a1;
            float c6 = b6 + b2;
            float c7 = b7 + b3;
            x1 = a1; x2 = b2; x3 = b3; x4 = c4; x5 = c5; x6 = c6; x7 = c7;
            x0 += carry; x1 += carry; x2 += carry; x3 += carry;
            x4 += carry; x5 += carry; x6 += carry; x7 += carry;
            long outBase = outAddr + (long) i * Float.BYTES;
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase, Float.floatToRawIntBits(x0));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 4L, Float.floatToRawIntBits(x1));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 8L, Float.floatToRawIntBits(x2));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 12L, Float.floatToRawIntBits(x3));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 16L, Float.floatToRawIntBits(x4));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 20L, Float.floatToRawIntBits(x5));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 24L, Float.floatToRawIntBits(x6));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 28L, Float.floatToRawIntBits(x7));
            carry = x7;
        }
        for (; i < len; i++) {
            carry += Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, inAddr + (long) i * Float.BYTES));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outAddr + (long) i * Float.BYTES, Float.floatToRawIntBits(carry));
        }
    }

    @ForceInline
    /**
     * Ema f32.
     * @param inAddr the in addr value
     * @param outAddr the out addr value
     * @param len the len value
     * @param alpha the alpha value
     * @param initState the init state value
     */
    public static void emaF32(long inAddr, long outAddr, int len, float alpha, float initState) {
        if (len <= 0) return;
        float beta = 1.0f - alpha;
        if (!AVAILABLE || (outAddr != inAddr && Long.compareUnsigned(outAddr - inAddr, (long) len * Float.BYTES) < 0)) {
            emaF32Seq(inAddr, outAddr, len, alpha, beta, initState);
            return;
        }
        float beta2 = beta * beta;
        float beta4 = beta2 * beta2;
        float b1 = beta;
        float b2p = beta2;
        float b3p = beta2 * beta;
        float b4p = beta4;
        float b5p = beta4 * beta;
        float b6p = beta4 * beta2;
        float b7p = beta4 * beta2 * beta;
        float b8p = beta4 * beta4;
        float carry = initState;
        int i = 0;
        for (; i + LANES <= len; i += LANES) {
            long base = inAddr + (long) i * Float.BYTES;
            float x0 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base));
            float x1 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 4L));
            float x2 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 8L));
            float x3 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 12L));
            float x4 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 16L));
            float x5 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 20L));
            float x6 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 24L));
            float x7 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 28L));
            // step 1, shift right by 1 with beta
            float a1 = x1 + beta * x0;
            float a2 = x2 + beta * x1;
            float a3 = x3 + beta * x2;
            float a4 = x4 + beta * x3;
            float a5 = x5 + beta * x4;
            float a6 = x6 + beta * x5;
            float a7 = x7 + beta * x6;
            // step 2, shift right by 2 with beta^2
            float b2v = a2 + beta2 * x0;
            float b3v = a3 + beta2 * a1;
            float b4v = a4 + beta2 * a2;
            float b5v = a5 + beta2 * a3;
            float b6v = a6 + beta2 * a4;
            float b7v = a7 + beta2 * a5;
            // step 3, shift right by 4 with beta^4
            float c4v = b4v + beta4 * x0;
            float c5v = b5v + beta4 * a1;
            float c6v = b6v + beta4 * b2v;
            float c7v = b7v + beta4 * b3v;
            float y0 = alpha * x0 + b1 * carry;
            float y1 = alpha * a1 + b2p * carry;
            float y2 = alpha * b2v + b3p * carry;
            float y3 = alpha * b3v + b4p * carry;
            float y4 = alpha * c4v + b5p * carry;
            float y5 = alpha * c5v + b6p * carry;
            float y6 = alpha * c6v + b7p * carry;
            float y7 = alpha * c7v + b8p * carry;
            long outBase = outAddr + (long) i * Float.BYTES;
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase, Float.floatToRawIntBits(y0));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 4L, Float.floatToRawIntBits(y1));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 8L, Float.floatToRawIntBits(y2));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 12L, Float.floatToRawIntBits(y3));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 16L, Float.floatToRawIntBits(y4));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 20L, Float.floatToRawIntBits(y5));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 24L, Float.floatToRawIntBits(y6));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 28L, Float.floatToRawIntBits(y7));
            carry = y7;
        }
        for (; i < len; i++) {
            float x = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, inAddr + (long) i * Float.BYTES));
            carry = alpha * x + beta * carry;
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outAddr + (long) i * Float.BYTES, Float.floatToRawIntBits(carry));
        }
    }

    @ForceInline
    private static void emaF32Seq(long inAddr, long outAddr, int len, float alpha, float beta, float initState) {
        float carry = initState;
        for (int i = 0; i < len; i++) {
            float x = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, inAddr + (long) i * Float.BYTES));
            carry = alpha * x + beta * carry;
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outAddr + (long) i * Float.BYTES, Float.floatToRawIntBits(carry));
        }
    }

    @ForceInline
    /**
     * Scalar ema f32.
     * @param inAddr the in addr value
     * @param outAddr the out addr value
     * @param len the len value
     * @param alpha the alpha value
     * @param initState the init state value
     */
    public static void scalarEmaF32(long inAddr, long outAddr, int len, float alpha, float initState) {
        if (len <= 0) return;
        float beta = 1.0f - alpha;
        if (outAddr != inAddr && Long.compareUnsigned(outAddr - inAddr, (long) len * Float.BYTES) < 0) {
            emaF32Seq(inAddr, outAddr, len, alpha, beta, initState);
            return;
        }
        float beta2 = beta * beta;
        float beta4 = beta2 * beta2;
        float b1 = beta;
        float b2p = beta2;
        float b3p = beta2 * beta;
        float b4p = beta4;
        float b5p = beta4 * beta;
        float b6p = beta4 * beta2;
        float b7p = beta4 * beta2 * beta;
        float b8p = beta4 * beta4;
        float carry = initState;
        int i = 0;
        for (; i + LANES <= len; i += LANES) {
            long base = inAddr + (long) i * Float.BYTES;
            float x0 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base));
            float x1 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 4L));
            float x2 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 8L));
            float x3 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 12L));
            float x4 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 16L));
            float x5 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 20L));
            float x6 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 24L));
            float x7 = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, base + 28L));
            float a1 = x1 + beta * x0;
            float a2 = x2 + beta * x1;
            float a3 = x3 + beta * x2;
            float a4 = x4 + beta * x3;
            float a5 = x5 + beta * x4;
            float a6 = x6 + beta * x5;
            float a7 = x7 + beta * x6;
            float b2v = a2 + beta2 * x0;
            float b3v = a3 + beta2 * a1;
            float b4v = a4 + beta2 * a2;
            float b5v = a5 + beta2 * a3;
            float b6v = a6 + beta2 * a4;
            float b7v = a7 + beta2 * a5;
            float c4v = b4v + beta4 * x0;
            float c5v = b5v + beta4 * a1;
            float c6v = b6v + beta4 * b2v;
            float c7v = b7v + beta4 * b3v;
            float y0 = alpha * x0 + b1 * carry;
            float y1 = alpha * a1 + b2p * carry;
            float y2 = alpha * b2v + b3p * carry;
            float y3 = alpha * b3v + b4p * carry;
            float y4 = alpha * c4v + b5p * carry;
            float y5 = alpha * c5v + b6p * carry;
            float y6 = alpha * c6v + b7p * carry;
            float y7 = alpha * c7v + b8p * carry;
            long outBase = outAddr + (long) i * Float.BYTES;
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase, Float.floatToRawIntBits(y0));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 4L, Float.floatToRawIntBits(y1));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 8L, Float.floatToRawIntBits(y2));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 12L, Float.floatToRawIntBits(y3));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 16L, Float.floatToRawIntBits(y4));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 20L, Float.floatToRawIntBits(y5));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 24L, Float.floatToRawIntBits(y6));
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outBase + 28L, Float.floatToRawIntBits(y7));
            carry = y7;
        }
        for (; i < len; i++) {
            float x = Float.intBitsToFloat(intrinsic.internal.misc.Unsafe.getIntUnaligned(null, inAddr + (long) i * Float.BYTES));
            carry = alpha * x + beta * carry;
            intrinsic.internal.misc.Unsafe.putIntUnaligned(null, outAddr + (long) i * Float.BYTES, Float.floatToRawIntBits(carry));
        }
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

    private static byte[] generatePayload() {
        return ClassFile.of().build(CD_PAYLOAD, cb -> {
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
                        code.getstatic(CD_FLOAT_WRAPPER, "TYPE", CD_CLASS);
                        code.putstatic(CD_PAYLOAD, "ETYPE", CD_CLASS);
                        code.return_(TypeKind.VOID);
                    }));

            cb.withMethod("<init>", MTD_PAYLOAD_CTOR, ClassFile.ACC_PUBLIC, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> {
                    code.aload(0);
                    code.aload(1);
                    code.invokespecial(CD_VECTOR, "<init>", MTD_VECTOR_CTOR);
                    code.return_(TypeKind.VOID);
                });
            });

            cb.withMethod("vec", MTD_PAYLOAD_VEC, ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> {
                    code.aload(0);
                    code.invokevirtual(CD_VECTOR_PAYLOAD, "getPayload", MethodTypeDesc.of(CD_OBJECT));
                    code.checkcast(CD_FLOAT_ARRAY);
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
                        code.getstatic(CD_FLOAT_WRAPPER, "TYPE", CD_CLASS);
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
            int opAdd, int opSub, int opMul, int opDiv, int opMin, int opMax, int opFma, int opSqrt, int opAbs, int modeBroadcast,
            MethodTypeDesc loadDesc, MethodTypeDesc storeDesc,
            MethodTypeDesc binaryDesc, MethodTypeDesc ternaryDesc,
            MethodTypeDesc reductionDesc, MethodTypeDesc fromBitsDesc,
            MethodTypeDesc compareDesc, MethodTypeDesc blendDesc,
            MethodTypeDesc loadSam, MethodTypeDesc storeSam,
            MethodTypeDesc binarySam, MethodTypeDesc ternarySam,
            MethodTypeDesc reductionSam, MethodTypeDesc fromBitsSam,
            MethodTypeDesc compareSam, MethodTypeDesc blendSam) {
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
            addIntConstant(cb, "LENGTH", LANES);
            addIntConstant(cb, "VECTOR_OP_ADD", opAdd);
            if (opSub >= 0) addIntConstant(cb, "VECTOR_OP_SUB", opSub);
            addIntConstant(cb, "VECTOR_OP_MUL", opMul);
            if (opDiv >= 0) addIntConstant(cb, "VECTOR_OP_DIV", opDiv);
            if (opMin >= 0) addIntConstant(cb, "VECTOR_OP_MIN", opMin);
            if (opMax >= 0) addIntConstant(cb, "VECTOR_OP_MAX", opMax);
            addIntConstant(cb, "VECTOR_OP_FMA", opFma);
            if (modeBroadcast >= 0) addIntConstant(cb, "MODE_BROADCAST", modeBroadcast);

            cb.withMethod("<clinit>", MTD_VOID, ClassFile.ACC_STATIC, mb ->
                    mb.withCode(code -> {
                        code.invokestatic(CD_UNSAFE, "getUnsafe", MTD_GET_UNSAFE);
                        code.putstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                        code.getstatic(CD_FLOAT_WRAPPER, "TYPE", CD_CLASS);
                        code.putstatic(CD_OPS, "ETYPE", CD_CLASS);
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

            boolean useCoercedReduction = reductionDesc != null && reductionSam != null;
            boolean useBroadcast = modeBroadcast >= 0 && fromBitsDesc != null && fromBitsSam != null;
            IntrinsicEmitter emitter = new VsFloat8Emitter(
                    loadDesc, storeDesc, binaryDesc, ternaryDesc, reductionDesc, fromBitsDesc,
                    compareDesc, blendDesc,
                    loadSam, storeSam, binarySam, ternarySam, reductionSam, fromBitsSam,
                    compareSam, blendSam,
                    useCoercedReduction, useBroadcast);
            EMITTER = emitter;

            addBinaryLoop(cb, "addLoop", KernelKind.BINARY_ADD, emitter);
            if (opSub >= 0) {
                addBinaryLoop(cb, "subLoop", KernelKind.BINARY_SUB, emitter);
            }
            addBinaryLoop(cb, "mulLoop", KernelKind.BINARY_MUL, emitter);
            if (opMin >= 0) {
                addBinaryLoop(cb, "minLoop", KernelKind.BINARY_MIN, emitter);
            }
            if (opMax >= 0) {
                addBinaryLoop(cb, "maxLoop", KernelKind.BINARY_MAX, emitter);
            }

            cb.withMethod("sum", MethodTypeDesc.of(CD_FLOAT, CD_LONG, CD_INT),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                        annotateForceInline(mb);
                        mb.withCode(code -> VectorKernelGenerator.emitSumF32Loop(
                                code, KernelSpec.sumF32(LANES, 2), emitter, 0, 2, 3));
                    });

            cb.withMethod("dot", MethodTypeDesc.of(CD_FLOAT, CD_LONG, CD_LONG, CD_INT),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                        annotateForceInline(mb);
                        mb.withCode(code -> VectorKernelGenerator.emitDotF32Loop(
                                code, KernelSpec.dotF32(LANES, 2), emitter, 0, 2, 4, 5));
                    });

            if (useBroadcast) {
                cb.withMethod("axpyLoop", MethodTypeDesc.of(CD_VOID, CD_FLOAT, CD_LONG, CD_LONG, CD_LONG, CD_INT),
                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                            annotateForceInline(mb);
                            mb.withCode(code -> VectorKernelGenerator.emitAxpyF32Loop(
                                    code, KernelSpec.axpyF32(LANES, 2), emitter, 0, 1, 3, 5, 7, 8));
                        });
                cb.withMethod("scaleLoop", MethodTypeDesc.of(CD_VOID, CD_FLOAT, CD_LONG, CD_LONG, CD_INT),
                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                            annotateForceInline(mb);
                            mb.withCode(code -> VectorKernelGenerator.emitScaleF32Loop(
                                    code, KernelSpec.scaleF32(LANES, 2), emitter, 0, 1, 3, 5, 6));
                        });
            }

            if (opMin >= 0) {
                cb.withMethod("minF32", MethodTypeDesc.of(CD_FLOAT, CD_LONG, CD_INT),
                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                            annotateForceInline(mb);
                            mb.withCode(code -> VectorKernelGenerator.emitMinMaxF32Loop(
                                    code, KernelSpec.reduceMinF32(LANES, 2), emitter, 0, 2, 3, true));
                        });
            }

            if (opMax >= 0) {
                cb.withMethod("maxF32", MethodTypeDesc.of(CD_FLOAT, CD_LONG, CD_INT),
                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                            annotateForceInline(mb);
                            mb.withCode(code -> VectorKernelGenerator.emitMinMaxF32Loop(
                                    code, KernelSpec.reduceMaxF32(LANES, 2), emitter, 0, 2, 3, false));
                        });
            }

            cb.withMethod("fmaLoop", MethodTypeDesc.of(CD_VOID, CD_LONG, CD_LONG, CD_LONG, CD_LONG, CD_INT),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                        annotateForceInline(mb);
                        mb.withCode(code -> VectorKernelGenerator.emitFmaF32Loop(
                                code, KernelSpec.fmaF32(LANES, 2), emitter, 0, 2, 4, 6, 8, 9));
                    });

            addLoadImpl(cb, loadSam);
            addLoadHeapImpl(cb, loadSam);
            addStoreImpl(cb, storeSam);
            addStoreHeapImpl(cb, storeSam);
            addBinaryImpl(cb, "addImpl", binarySam, OP_ADD);
            if (opSub >= 0) addBinaryImpl(cb, "subImpl", binarySam, OP_SUB);
            addBinaryImpl(cb, "mulImpl", binarySam, OP_MUL);
            if (opDiv >= 0) addBinaryImpl(cb, "divImpl", binarySam, OP_DIV);
            if (opMin >= 0) addBinaryImpl(cb, "minImpl", binarySam, OP_MIN);
            if (opMax >= 0) addBinaryImpl(cb, "maxImpl", binarySam, OP_MAX);
            addTernaryImpl(cb, "fmaImpl", ternarySam);
            if (useCoercedReduction) {
                addSumReduceImpl(cb, reductionSam);
                if (opMin >= 0) addMinMaxReduceImpl(cb, "minReduceImpl", reductionSam, true);
                if (opMax >= 0) addMinMaxReduceImpl(cb, "maxReduceImpl", reductionSam, false);
            }
            if (useBroadcast) {
                addBroadcastImpl(cb, fromBitsSam);
            }
            addUnaryF32Impl(cb, "sqrtF32Impl", true);
            addUnaryF32Impl(cb, "absF32Impl", false);
            if (compareDesc != null && blendDesc != null && compareSam != null && blendSam != null) {
                addCompareImpl(cb, compareSam);
                addBlendImpl(cb, blendSam);
            }
            addLoadStridedF32Impl(cb);
            addStoreStridedF32Impl(cb);
            addGatherF32Impl(cb);
        });
    }

    private static void addBinaryLoop(ClassBuilder cb, String methodName, KernelKind kind, IntrinsicEmitter emitter) {
        cb.withMethod(methodName, MethodTypeDesc.of(CD_VOID, CD_LONG, CD_LONG, CD_LONG, CD_INT),
                ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                    annotateForceInline(mb);
                    mb.withCode(code -> VectorKernelGenerator.emitBinaryF32Loop(
                            code, KernelSpec.binaryF32(kind, LANES, 2), emitter, 0, 2, 4, 6, 7));
                });
    }

    private record VsFloat8Emitter(
            MethodTypeDesc loadDesc,
            MethodTypeDesc storeDesc,
            MethodTypeDesc binaryDesc,
            MethodTypeDesc ternaryDesc,
            MethodTypeDesc reductionDesc,
            MethodTypeDesc fromBitsDesc,
            MethodTypeDesc compareDesc,
            MethodTypeDesc blendDesc,
            MethodTypeDesc loadSam,
            MethodTypeDesc storeSam,
            MethodTypeDesc binarySam,
            MethodTypeDesc ternarySam,
            MethodTypeDesc reductionSam,
            MethodTypeDesc fromBitsSam,
            MethodTypeDesc compareSam,
            MethodTypeDesc blendSam,
            boolean useCoercedReduction,
            boolean useBroadcast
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
            throw new UnsupportedOperationException();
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
            throw new UnsupportedOperationException();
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
            throw new UnsupportedOperationException();
        }

        @Override
        /**
         * Emit horizontal sum to i32.
         * @param code the code value
         * @param vecSlot the vec slot value
         * @param scalarAccSlot the scalar acc slot value
         */
        public void emitHorizontalSumToI32(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            throw new UnsupportedOperationException();
        }

        @Override
        /**
         * Emit load f32 vec.
         * @param code the code value
         * @param addrSlot the addr slot value
         * @param offsetSlot the offset slot value
         * @param ptrTmpSlot the ptr tmp slot value
         * @param outVecSlot the out vec slot value
         */
        public void emitLoadF32Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot) {
            emitLoad(code, addrSlot, offsetSlot, ptrTmpSlot, outVecSlot, loadDesc, loadSam);
        }

        @Override
        /**
         * Emit store f32 vec.
         * @param code the code value
         * @param addrSlot the addr slot value
         * @param offsetSlot the offset slot value
         * @param ptrTmpSlot the ptr tmp slot value
         * @param valueVecSlot the value vec slot value
         */
        public void emitStoreF32Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int valueVecSlot) {
            emitStore(code, addrSlot, offsetSlot, ptrTmpSlot, valueVecSlot, storeDesc, storeSam);
        }

        @Override
        /**
         * Emit load f32 vec heap.
         * @param code the code value
         * @param baseObjSlot the base obj slot value
         * @param offsetSlot the offset slot value
         * @param ptrTmpSlot the ptr tmp slot value
         * @param outVecSlot the out vec slot value
         */
        public void emitLoadF32VecHeap(CodeBuilder code, int baseObjSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot) {
            code.ldc(CD_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_FLOAT, "load");
            code.getstatic(CD_OPS, "LENGTH", CD_INT);
            code.aload(baseObjSlot);
            code.lload(offsetSlot);
            code.iconst_0();
            code.aload(baseObjSlot);
            code.lload(offsetSlot);
            code.aconst_null();
            emitLambda(code, "load", CD_LOAD_OP, loadSam, "loadHeapImpl", loadSam);
            code.invokestatic(CD_VS, "load", loadDesc);
            code.checkcast(CD_PAYLOAD);
            code.astore(outVecSlot);
        }

        @Override
        /**
         * Emit store f32 vec heap.
         * @param code the code value
         * @param baseObjSlot the base obj slot value
         * @param offsetSlot the offset slot value
         * @param ptrTmpSlot the ptr tmp slot value
         * @param valueVecSlot the value vec slot value
         */
        public void emitStoreF32VecHeap(CodeBuilder code, int baseObjSlot, int offsetSlot, int ptrTmpSlot, int valueVecSlot) {
            code.ldc(CD_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_FLOAT, "store");
            code.getstatic(CD_OPS, "LENGTH", CD_INT);
            code.aload(baseObjSlot);
            code.lload(offsetSlot);
            code.iconst_0();
            code.aload(valueVecSlot);
            code.aload(baseObjSlot);
            code.lload(offsetSlot);
            emitLambda(code, "store", CD_STORE_OP, storeSam, "storeHeapSam", storeSam);
            code.invokestatic(CD_VS, "store", storeDesc);
        }

        @Override
        /**
         * Emit add f32 vec.
         * @param code the code value
         * @param aSlot the a slot value
         * @param bSlot the b slot value
         * @param outSlot the out slot value
         */
        public void emitAddF32Vec(CodeBuilder code, int aSlot, int bSlot, int outSlot) {
            emitBinary(code, "VECTOR_OP_ADD", aSlot, bSlot, outSlot, binaryDesc, binarySam, "addImpl");
        }

        @Override
        /**
         * Emit binary f32 vec.
         * @param code the code value
         * @param kind the kind value
         * @param aSlot the a slot value
         * @param bSlot the b slot value
         * @param outSlot the out slot value
         */
        public void emitBinaryF32Vec(CodeBuilder code, KernelKind kind, int aSlot, int bSlot, int outSlot) {
            if (kind == KernelKind.BINARY_ADD) {
                emitBinary(code, "VECTOR_OP_ADD", aSlot, bSlot, outSlot, binaryDesc, binarySam, "addImpl");
            } else if (kind == KernelKind.BINARY_SUB) {
                emitBinary(code, "VECTOR_OP_SUB", aSlot, bSlot, outSlot, binaryDesc, binarySam, "subImpl");
            } else if (kind == KernelKind.BINARY_MUL) {
                emitBinary(code, "VECTOR_OP_MUL", aSlot, bSlot, outSlot, binaryDesc, binarySam, "mulImpl");
            } else if (kind == KernelKind.BINARY_DIV) {
                emitBinary(code, "VECTOR_OP_DIV", aSlot, bSlot, outSlot, binaryDesc, binarySam, "divImpl");
            } else if (kind == KernelKind.BINARY_MIN) {
                emitBinary(code, "VECTOR_OP_MIN", aSlot, bSlot, outSlot, binaryDesc, binarySam, "minImpl");
            } else if (kind == KernelKind.BINARY_MAX) {
                emitBinary(code, "VECTOR_OP_MAX", aSlot, bSlot, outSlot, binaryDesc, binarySam, "maxImpl");
            } else {
                throw new IllegalArgumentException("Unexpected F32 binary op: " + kind);
            }
        }

        @Override
        /**
         * Emit ternary fma f32 vec.
         * @param code the code value
         * @param aSlot the a slot value
         * @param bSlot the b slot value
         * @param cSlot the c slot value
         * @param outSlot the out slot value
         */
        public void emitTernaryFmaF32Vec(CodeBuilder code, int aSlot, int bSlot, int cSlot, int outSlot) {
            emitTernary(code, aSlot, bSlot, cSlot, outSlot, ternaryDesc, ternarySam);
        }

        @Override
        /**
         * Emit horizontal sum to f32.
         * @param code the code value
         * @param vecSlot the vec slot value
         * @param scalarAccSlot the scalar acc slot value
         */
        public void emitHorizontalSumToF32(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            if (useCoercedReduction) {
                code.fload(scalarAccSlot);
                code.getstatic(CD_OPS, "VECTOR_OP_ADD", CD_INT);
                code.ldc(CD_PAYLOAD);
                code.aconst_null();
                VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_FLOAT, "reductionCoerced");
                code.getstatic(CD_OPS, "LENGTH", CD_INT);
                code.aload(vecSlot);
                code.aconst_null();
                emitLambda(code, "apply", CD_REDUCTION_OP, reductionSam, "sumReduceImpl", reductionSam);
                code.invokestatic(CD_VS, "reductionCoerced", reductionDesc);
                code.l2i();
                code.invokestatic(CD_FLOAT_WRAPPER, "intBitsToFloat", MTD_INT_BITS_TO_FLOAT);
                code.fadd();
                code.fstore(scalarAccSlot);
            } else {
                code.aload(vecSlot);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(vecSlot);
                for (int lane = 0; lane < LANES; lane++) {
                    code.fload(scalarAccSlot);
                    code.aload(vecSlot);
                    code.loadConstant(lane);
                    code.faload();
                    code.fadd();
                    code.fstore(scalarAccSlot);
                }
            }
        }

        @Override
        /**
         * Emit broadcast f32 vec.
         * @param code the code value
         * @param scalarSlot the scalar slot value
         * @param outVecSlot the out vec slot value
         */
        public void emitBroadcastF32Vec(CodeBuilder code, int scalarSlot, int outVecSlot) {
            if (useBroadcast) {
                code.ldc(CD_PAYLOAD);
                VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_FLOAT, "fromBitsCoerced");
                code.getstatic(CD_OPS, "LENGTH", CD_INT);
                code.fload(scalarSlot);
                code.invokestatic(CD_FLOAT_WRAPPER, "floatToRawIntBits", MTD_FLOAT_TO_RAW_INT_BITS);
                code.i2l();
                code.ldc(0xFFFF_FFFFL);
                code.land();
                code.getstatic(CD_OPS, "MODE_BROADCAST", CD_INT);
                code.aconst_null();
                emitLambda(code, "fromBits", CD_FROM_BITS_OP, fromBitsSam, "broadcastImpl", fromBitsSam);
                code.invokestatic(CD_VS, "fromBitsCoerced", fromBitsDesc);
                code.checkcast(CD_PAYLOAD);
                code.astore(outVecSlot);
            } else {
                code.loadConstant(LANES);
                code.newarray(TypeKind.FLOAT);
                code.astore(outVecSlot);
                for (int lane = 0; lane < LANES; lane++) {
                    code.aload(outVecSlot);
                    code.loadConstant(lane);
                    code.fload(scalarSlot);
                    code.fastore();
                }
                code.new_(CD_PAYLOAD);
                code.dup();
                code.aload(outVecSlot);
                code.invokespecial(CD_PAYLOAD, "<init>", MTD_PAYLOAD_CTOR);
                code.astore(outVecSlot);
            }
        }

        @Override
        /**
         * Emit broadcast f32 bits vec.
         * @param code the code value
         * @param bits the bits value
         * @param outVecSlot the out vec slot value
         */
        public void emitBroadcastF32BitsVec(CodeBuilder code, long bits, int outVecSlot) {
            if (useBroadcast) {
                code.ldc(CD_PAYLOAD);
                VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_FLOAT, "fromBitsCoerced");
                code.getstatic(CD_OPS, "LENGTH", CD_INT);
                code.ldc(bits);
                code.getstatic(CD_OPS, "MODE_BROADCAST", CD_INT);
                code.aconst_null();
                emitLambda(code, "fromBits", CD_FROM_BITS_OP, fromBitsSam, "broadcastImpl", fromBitsSam);
                code.invokestatic(CD_VS, "fromBitsCoerced", fromBitsDesc);
                code.checkcast(CD_PAYLOAD);
                code.astore(outVecSlot);
            } else {
                float val = Float.intBitsToFloat((int) bits);
                code.loadConstant(LANES);
                code.newarray(TypeKind.FLOAT);
                code.astore(outVecSlot);
                for (int lane = 0; lane < LANES; lane++) {
                    code.aload(outVecSlot);
                    code.loadConstant(lane);
                    code.loadConstant(val);
                    code.fastore();
                }
                code.new_(CD_PAYLOAD);
                code.dup();
                code.aload(outVecSlot);
                code.invokespecial(CD_PAYLOAD, "<init>", MTD_PAYLOAD_CTOR);
                code.astore(outVecSlot);
            }
        }

        @Override
        /**
         * Emit sqrt f32 vec.
         * @param code the code value
         * @param srcSlot the src slot value
         * @param outSlot the out slot value
         */
        public void emitSqrtF32Vec(CodeBuilder code, int srcSlot, int outSlot) {
            code.aload(srcSlot);
            code.invokestatic(CD_OPS, "sqrtF32Impl", MethodTypeDesc.of(CD_OBJECT, CD_OBJECT));
            code.checkcast(CD_PAYLOAD);
            code.astore(outSlot);
        }

        @Override
        /**
         * Emit abs f32 vec.
         * @param code the code value
         * @param srcSlot the src slot value
         * @param outSlot the out slot value
         */
        public void emitAbsF32Vec(CodeBuilder code, int srcSlot, int outSlot) {
            code.aload(srcSlot);
            code.invokestatic(CD_OPS, "absF32Impl", MethodTypeDesc.of(CD_OBJECT, CD_OBJECT));
            code.checkcast(CD_PAYLOAD);
            code.astore(outSlot);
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
         * Emit compare f32 vec.
         * @param code the code value
         * @param predTag the pred tag value
         * @param aSlot the a slot value
         * @param bSlot the b slot value
         * @param maskOutSlot the mask out slot value
         */
        public void emitCompareF32Vec(CodeBuilder code, int predTag, int aSlot, int bSlot, int maskOutSlot) {
            if (!hasCompareBlend()) {
                throw new UnsupportedOperationException("compare/blend not supported by this emitter");
            }
            code.loadConstant(predTag);
            code.ldc(CD_PAYLOAD);
            code.ldc(CD_MASK_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_FLOAT, "compare");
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
         * Emit blend f32 vec.
         * @param code the code value
         * @param falseVecSlot the false vec slot value
         * @param trueVecSlot the true vec slot value
         * @param maskSlot the mask slot value
         * @param outSlot the out slot value
         */
        public void emitBlendF32Vec(CodeBuilder code, int falseVecSlot, int trueVecSlot, int maskSlot, int outSlot) {
            if (!hasCompareBlend()) {
                throw new UnsupportedOperationException("compare/blend not supported by this emitter");
            }
            code.ldc(CD_PAYLOAD);
            code.ldc(CD_MASK_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_FLOAT, "blend");
            code.getstatic(CD_OPS, "LENGTH", CD_INT);
            code.aload(falseVecSlot);
            code.aload(trueVecSlot);
            code.aload(maskSlot);
            emitLambda(code, "apply", CD_BLEND_OP, blendSam, "blendImpl", blendSam);
            code.invokestatic(CD_VS, "blend", blendDesc);
            code.checkcast(CD_PAYLOAD);
            code.astore(outSlot);
        }

        @Override
        /**
         * Emit load strided f32 vec.
         * @param code the code value
         * @param addrSlot the addr slot value
         * @param byteOffsetSlot the byte offset slot value
         * @param byteStrideSlot the byte stride slot value
         * @param outVecSlot the out vec slot value
         */
        public void emitLoadStridedF32Vec(CodeBuilder code, int addrSlot, int byteOffsetSlot, int byteStrideSlot, int outVecSlot) {
            code.lload(addrSlot);
            code.lload(byteOffsetSlot);
            code.lload(byteStrideSlot);
            code.invokestatic(CD_OPS, "loadStridedF32", MethodTypeDesc.of(CD_OBJECT, CD_LONG, CD_LONG, CD_LONG));
            code.checkcast(CD_PAYLOAD);
            code.astore(outVecSlot);
        }

        @Override
        /**
         * Emit store strided f32 vec.
         * @param code the code value
         * @param addrSlot the addr slot value
         * @param byteOffsetSlot the byte offset slot value
         * @param byteStrideSlot the byte stride slot value
         * @param valueVecSlot the value vec slot value
         */
        public void emitStoreStridedF32Vec(CodeBuilder code, int addrSlot, int byteOffsetSlot, int byteStrideSlot, int valueVecSlot) {
            code.lload(addrSlot);
            code.lload(byteOffsetSlot);
            code.lload(byteStrideSlot);
            code.aload(valueVecSlot);
            code.invokestatic(CD_OPS, "storeStridedF32", MethodTypeDesc.of(CD_VOID, CD_LONG, CD_LONG, CD_LONG, CD_OBJECT));
        }

        @Override
        /**
         * Emit gather f32 vec.
         * @param code the code value
         * @param baseAddrSlot the base addr slot value
         * @param idxAddrSlot the idx addr slot value
         * @param idxByteOffsetSlot the idx byte offset slot value
         * @param outVecSlot the out vec slot value
         */
        public void emitGatherF32Vec(CodeBuilder code, int baseAddrSlot, int idxAddrSlot, int idxByteOffsetSlot, int outVecSlot) {
            code.lload(baseAddrSlot);
            code.lload(idxAddrSlot);
            code.lload(idxByteOffsetSlot);
            code.invokestatic(CD_OPS, "gatherF32", MethodTypeDesc.of(CD_OBJECT, CD_LONG, CD_LONG, CD_LONG));
            code.checkcast(CD_PAYLOAD);
            code.astore(outVecSlot);
        }

        @Override
        /**
         * Emit horizontal min to f32.
         * @param code the code value
         * @param vecSlot the vec slot value
         * @param scalarAccSlot the scalar acc slot value
         */
        public void emitHorizontalMinToF32(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            emitHorizontalMinMaxToF32(code, vecSlot, scalarAccSlot, true);
        }

        @Override
        /**
         * Emit horizontal max to f32.
         * @param code the code value
         * @param vecSlot the vec slot value
         * @param scalarAccSlot the scalar acc slot value
         */
        public void emitHorizontalMaxToF32(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            emitHorizontalMinMaxToF32(code, vecSlot, scalarAccSlot, false);
        }

        private void emitHorizontalMinMaxToF32(CodeBuilder code, int vecSlot, int scalarAccSlot, boolean isMin) {
            MethodTypeDesc mtdMinMax = MethodTypeDesc.of(CD_FLOAT, CD_FLOAT, CD_FLOAT);
            if (useCoercedReduction) {
                code.fload(scalarAccSlot);
                code.getstatic(CD_OPS, isMin ? "VECTOR_OP_MIN" : "VECTOR_OP_MAX", CD_INT);
                code.ldc(CD_PAYLOAD);
                code.aconst_null();
                VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_FLOAT, "reductionCoerced");
                code.getstatic(CD_OPS, "LENGTH", CD_INT);
                code.aload(vecSlot);
                code.aconst_null();
                emitLambda(code, "apply", CD_REDUCTION_OP, reductionSam,
                        isMin ? "minReduceImpl" : "maxReduceImpl", reductionSam);
                code.invokestatic(CD_VS, "reductionCoerced", reductionDesc);
                code.l2i();
                code.invokestatic(CD_FLOAT_WRAPPER, "intBitsToFloat", MTD_INT_BITS_TO_FLOAT);
                code.invokestatic(CD_MATH, isMin ? "min" : "max", mtdMinMax);
                code.fstore(scalarAccSlot);
            } else {
                code.aload(vecSlot);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(vecSlot);
                for (int lane = 0; lane < LANES; lane++) {
                    code.fload(scalarAccSlot);
                    code.aload(vecSlot);
                    code.loadConstant(lane);
                    code.faload();
                    code.invokestatic(CD_MATH, isMin ? "min" : "max", mtdMinMax);
                    code.fstore(scalarAccSlot);
                }
            }
        }
    }

    private static void emitBinaryScalarOp(CodeBuilder code, int opKind) {
        switch (opKind) {
            case OP_ADD -> code.fadd();
            case OP_SUB -> code.fsub();
            case OP_MUL -> code.fmul();
            case OP_DIV -> code.fdiv();
            case OP_MIN -> code.invokestatic(CD_MATH, "min", MethodTypeDesc.of(CD_FLOAT, CD_FLOAT, CD_FLOAT));
            case OP_MAX -> code.invokestatic(CD_MATH, "max", MethodTypeDesc.of(CD_FLOAT, CD_FLOAT, CD_FLOAT));
            default -> throw new IllegalArgumentException("Unknown opKind: " + opKind);
        }
    }

    private static void emitUnalignedGetFloat(CodeBuilder code) {
        code.invokevirtual(CD_UNSAFE, "getIntUnaligned", MTD_UNSAFE_GET_INT_UNALIGNED);
        code.invokestatic(CD_FLOAT_WRAPPER, "intBitsToFloat", MTD_INT_BITS_TO_FLOAT);
    }

    private static void emitUnalignedPutFloat(CodeBuilder code) {
        code.invokestatic(CD_FLOAT_WRAPPER, "floatToRawIntBits", MTD_FLOAT_TO_RAW_INT_BITS);
        code.invokevirtual(CD_UNSAFE, "putIntUnaligned", MTD_UNSAFE_PUT_INT_UNALIGNED);
    }

    private static void emitLoad(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int outSlot,
                                 MethodTypeDesc vsDesc, MethodTypeDesc samDesc) {
        code.lload(addrSlot);
        code.lload(offsetSlot);
        code.ladd();
        code.lstore(ptrTmpSlot);
        code.ldc(CD_PAYLOAD);
        VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_FLOAT, "load");
        code.getstatic(CD_OPS, "LENGTH", CD_INT);
        code.aconst_null();
        code.lload(ptrTmpSlot);
        code.iconst_0();
        code.aconst_null();
        code.lload(ptrTmpSlot);
        code.aconst_null();
        emitLambda(code, "load", CD_LOAD_OP, samDesc, "loadImpl", samDesc);
        code.invokestatic(CD_VS, "load", vsDesc);
        code.checkcast(CD_PAYLOAD);
        code.astore(outSlot);
    }

    private static void emitStore(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int valueSlot,
                                  MethodTypeDesc vsDesc, MethodTypeDesc samDesc) {
        code.lload(addrSlot);
        code.lload(offsetSlot);
        code.ladd();
        code.lstore(ptrTmpSlot);
        code.ldc(CD_PAYLOAD);
        VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_FLOAT, "store");
        code.getstatic(CD_OPS, "LENGTH", CD_INT);
        code.aconst_null();
        code.lload(ptrTmpSlot);
        code.iconst_0();
        code.aload(valueSlot);
        code.aconst_null();
        code.lload(ptrTmpSlot);
        emitLambda(code, "store", CD_STORE_OP, samDesc, "storeSam", samDesc);
        code.invokestatic(CD_VS, "store", vsDesc);
    }

    private static void emitBinary(CodeBuilder code, String opField, int aSlot, int bSlot, int outSlot,
                                   MethodTypeDesc vsDesc, MethodTypeDesc samDesc, String implName) {
        code.getstatic(CD_OPS, opField, CD_INT);
        code.ldc(CD_PAYLOAD);
        code.aconst_null();
        VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_FLOAT, "binaryOp");
        code.getstatic(CD_OPS, "LENGTH", CD_INT);
        code.aload(aSlot);
        code.aload(bSlot);
        code.aconst_null();
        emitLambda(code, "apply", CD_BINARY_OP, samDesc, implName, samDesc);
        code.invokestatic(CD_VS, "binaryOp", vsDesc);
        code.checkcast(CD_PAYLOAD);
        code.astore(outSlot);
    }

    private static void emitTernary(CodeBuilder code, int aSlot, int bSlot, int cSlot, int outSlot,
                                    MethodTypeDesc vsDesc, MethodTypeDesc samDesc) {
        code.getstatic(CD_OPS, "VECTOR_OP_FMA", CD_INT);
        code.ldc(CD_PAYLOAD);
        code.aconst_null();
        VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_FLOAT, "ternaryOp");
        code.getstatic(CD_OPS, "LENGTH", CD_INT);
        code.aload(aSlot);
        code.aload(bSlot);
        code.aload(cSlot);
        code.aconst_null();
        emitLambda(code, "apply", CD_TERNARY_OP, samDesc, "fmaImpl", samDesc);
        code.invokestatic(CD_VS, "ternaryOp", vsDesc);
        code.checkcast(CD_PAYLOAD);
        code.astore(outSlot);
    }

    private static void addIntConstant(ClassBuilder cb, String name, int value) {
        cb.withField(name, CD_INT, fb -> {
            fb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
            fb.with(ConstantValueAttribute.of(value));
        });
    }

    private static void addLoadHeapImpl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("loadHeapImpl", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.loadConstant(LANES);
                code.newarray(TypeKind.FLOAT);
                code.astore(4);
                for (int i = 0; i < LANES; i++) {
                    code.aload(4);
                    code.loadConstant(i);
                    code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                    code.aload(0);
                    code.lload(1);
                    code.loadConstant((long) i * Float.BYTES);
                    code.ladd();
                    emitUnalignedGetFloat(code);
                    code.fastore();
                }
                code.new_(CD_PAYLOAD);
                code.dup();
                code.aload(4);
                code.invokespecial(CD_PAYLOAD, "<init>", MTD_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }

    private static void addStoreHeapImpl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("storeHeapSam", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(3);
                code.checkcast(CD_PAYLOAD);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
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
                code.loadConstant((long) Float.BYTES);
                code.lmul();
                code.ladd();
                code.aload(4);
                code.iload(5);
                code.faload();
                emitUnalignedPutFloat(code);
                code.iinc(5, 1);
                code.goto_(loop);
                code.labelBinding(done);
                code.return_(TypeKind.VOID);
            });
        });
    }

    private static void addLoadImpl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("loadImpl", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.lload(1);
                code.lstore(4);
                code.loadConstant(LANES);
                code.newarray(TypeKind.FLOAT);
                code.astore(6);
                for (int i = 0; i < LANES; i++) {
                    code.aload(6);
                    code.loadConstant(i);
                    code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                    code.aconst_null();
                    code.lload(4);
                    code.loadConstant((long) i * Float.BYTES);
                    code.ladd();
                    emitUnalignedGetFloat(code);
                    code.fastore();
                }
                code.new_(CD_PAYLOAD);
                code.dup();
                code.aload(6);
                code.invokespecial(CD_PAYLOAD, "<init>", MTD_PAYLOAD_CTOR);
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
                code.checkcast(CD_PAYLOAD);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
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
                code.faload();
                emitUnalignedPutFloat(code);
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
                code.checkcast(CD_PAYLOAD);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(3);
                code.aload(1);
                code.checkcast(CD_PAYLOAD);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(4);
                code.loadConstant(LANES);
                code.newarray(TypeKind.FLOAT);
                code.astore(5);
                for (int i = 0; i < LANES; i++) {
                    code.aload(5);
                    code.loadConstant(i);
                    code.aload(3);
                    code.loadConstant(i);
                    code.faload();
                    code.aload(4);
                    code.loadConstant(i);
                    code.faload();
                    emitBinaryScalarOp(code, opKind);
                    code.fastore();
                }
                code.new_(CD_PAYLOAD);
                code.dup();
                code.aload(5);
                code.invokespecial(CD_PAYLOAD, "<init>", MTD_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }

    private static void addTernaryImpl(ClassBuilder cb, String name, MethodTypeDesc samDesc) {
        cb.withMethod(name, samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(0);
                code.checkcast(CD_PAYLOAD);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(4);
                code.aload(1);
                code.checkcast(CD_PAYLOAD);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(5);
                code.aload(2);
                code.checkcast(CD_PAYLOAD);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(6);
                code.loadConstant(LANES);
                code.newarray(TypeKind.FLOAT);
                code.astore(7);
                for (int i = 0; i < LANES; i++) {
                    code.aload(7);
                    code.loadConstant(i);
                    code.aload(4);
                    code.loadConstant(i);
                    code.faload();
                    code.aload(5);
                    code.loadConstant(i);
                    code.faload();
                    code.aload(6);
                    code.loadConstant(i);
                    code.faload();
                    code.invokestatic(CD_MATH, "fma", MTD_MATH_FMA);
                    code.fastore();
                }
                code.new_(CD_PAYLOAD);
                code.dup();
                code.aload(7);
                code.invokespecial(CD_PAYLOAD, "<init>", MTD_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }

    private static void addSumReduceImpl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("sumReduceImpl", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(0);
                code.checkcast(CD_PAYLOAD);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(2);
                code.fconst_0();
                code.fstore(3);
                for (int i = 0; i < LANES; i++) {
                    code.fload(3);
                    code.aload(2);
                    code.loadConstant(i);
                    code.faload();
                    code.fadd();
                    code.fstore(3);
                }
                code.fload(3);
                code.invokestatic(CD_FLOAT_WRAPPER, "floatToRawIntBits", MTD_FLOAT_TO_RAW_INT_BITS);
                code.i2l();
                code.lreturn();
            });
        });
    }

    private static void addMinMaxReduceImpl(ClassBuilder cb, String name, MethodTypeDesc samDesc, boolean isMin) {
        MethodTypeDesc mtdMinMax = MethodTypeDesc.of(CD_FLOAT, CD_FLOAT, CD_FLOAT);
        cb.withMethod(name, samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(0);
                code.checkcast(CD_PAYLOAD);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(2);
                code.loadConstant(isMin ? Float.POSITIVE_INFINITY : Float.NEGATIVE_INFINITY);
                code.fstore(3);
                for (int i = 0; i < LANES; i++) {
                    code.fload(3);
                    code.aload(2);
                    code.loadConstant(i);
                    code.faload();
                    code.invokestatic(CD_MATH, isMin ? "min" : "max", mtdMinMax);
                    code.fstore(3);
                }
                code.fload(3);
                code.invokestatic(CD_FLOAT_WRAPPER, "floatToRawIntBits", MTD_FLOAT_TO_RAW_INT_BITS);
                code.i2l();
                code.lreturn();
            });
        });
    }

    private static void addBroadcastImpl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("broadcastImpl", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.lload(0);
                code.l2i();
                code.invokestatic(CD_FLOAT_WRAPPER, "intBitsToFloat", MTD_INT_BITS_TO_FLOAT);
                code.fstore(3);
                code.loadConstant(LANES);
                code.newarray(TypeKind.FLOAT);
                code.astore(4);
                for (int i = 0; i < LANES; i++) {
                    code.aload(4);
                    code.loadConstant(i);
                    code.fload(3);
                    code.fastore();
                }
                code.new_(CD_PAYLOAD);
                code.dup();
                code.aload(4);
                code.invokespecial(CD_PAYLOAD, "<init>", MTD_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }


    private static void addUnaryF32Impl(ClassBuilder cb, String name, boolean sqrt) {
        MethodTypeDesc mtd = MethodTypeDesc.of(CD_OBJECT, CD_OBJECT);
        cb.withMethod(name, mtd, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(0);
                code.checkcast(CD_PAYLOAD);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(1);
                code.loadConstant(LANES);
                code.newarray(TypeKind.FLOAT);
                code.astore(2);
                for (int i = 0; i < LANES; i++) {
                    code.aload(2);
                    code.loadConstant(i);
                    code.aload(1);
                    code.loadConstant(i);
                    code.faload();
                    if (sqrt) {
                        code.f2d();
                        code.invokestatic(CD_MATH, "sqrt", MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_double, java.lang.constant.ConstantDescs.CD_double));
                        code.d2f();
                    } else {
                        code.invokestatic(CD_MATH, "abs", MethodTypeDesc.of(CD_FLOAT, CD_FLOAT));
                    }
                    code.fastore();
                }
                code.new_(CD_PAYLOAD);
                code.dup();
                code.aload(2);
                code.invokespecial(CD_PAYLOAD, "<init>", MTD_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }

    private static void addCompareImpl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("compareImpl", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(1);
                code.checkcast(CD_PAYLOAD);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(4);
                code.aload(2);
                code.checkcast(CD_PAYLOAD);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(5);
                code.loadConstant(LANES);
                code.newarray(TypeKind.BOOLEAN);
                code.astore(6);
                for (int i = 0; i < LANES; i++) {
                    Label isTrue = code.newLabel();
                    Label isFalse = code.newLabel();
                    Label next = code.newLabel();
                    Label checkNe = code.newLabel();
                    Label checkLt = code.newLabel();
                    Label checkLe = code.newLabel();
                    Label checkGt = code.newLabel();
                    Label checkGe = code.newLabel();

                    code.iload(0);
                    code.loadConstant(0);
                    code.if_icmpne(checkNe);
                    code.aload(4); code.loadConstant(i); code.faload();
                    code.aload(5); code.loadConstant(i); code.faload();
                    code.fcmpl();
                    code.ifeq(isTrue);
                    code.goto_(isFalse);

                    code.labelBinding(checkNe);
                    code.iload(0);
                    code.loadConstant(4);
                    code.if_icmpne(checkLt);
                    code.aload(4); code.loadConstant(i); code.faload();
                    code.aload(5); code.loadConstant(i); code.faload();
                    code.fcmpl();
                    code.ifne(isTrue);
                    code.goto_(isFalse);

                    code.labelBinding(checkLt);
                    code.iload(0);
                    code.loadConstant(3);
                    code.if_icmpne(checkLe);
                    code.aload(4); code.loadConstant(i); code.faload();
                    code.aload(5); code.loadConstant(i); code.faload();
                    code.fcmpg();
                    code.iflt(isTrue);
                    code.goto_(isFalse);

                    code.labelBinding(checkLe);
                    code.iload(0);
                    code.loadConstant(5);
                    code.if_icmpne(checkGt);
                    code.aload(4); code.loadConstant(i); code.faload();
                    code.aload(5); code.loadConstant(i); code.faload();
                    code.fcmpg();
                    code.ifle(isTrue);
                    code.goto_(isFalse);

                    code.labelBinding(checkGt);
                    code.iload(0);
                    code.loadConstant(1);
                    code.if_icmpne(checkGe);
                    code.aload(4); code.loadConstant(i); code.faload();
                    code.aload(5); code.loadConstant(i); code.faload();
                    code.fcmpl();
                    code.ifgt(isTrue);
                    code.goto_(isFalse);

                    code.labelBinding(checkGe);
                    code.iload(0);
                    code.loadConstant(7);
                    code.if_icmpne(isFalse);
                    code.aload(4); code.loadConstant(i); code.faload();
                    code.aload(5); code.loadConstant(i); code.faload();
                    code.fcmpl();
                    code.ifge(isTrue);
                    code.goto_(isFalse);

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
                code.checkcast(CD_PAYLOAD);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(3);
                code.aload(1);
                code.checkcast(CD_PAYLOAD);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(4);
                code.aload(2);
                code.checkcast(CD_MASK_PAYLOAD);
                code.invokevirtual(CD_MASK_PAYLOAD, "mask", MTD_MASK_PAYLOAD_ARR);
                code.astore(5);
                code.loadConstant(LANES);
                code.newarray(TypeKind.FLOAT);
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
                    code.faload();
                    code.goto_(done);
                    code.labelBinding(pickFalse);
                    code.aload(3);
                    code.loadConstant(i);
                    code.faload();
                    code.labelBinding(done);
                    code.fastore();
                }
                code.new_(CD_PAYLOAD);
                code.dup();
                code.aload(6);
                code.invokespecial(CD_PAYLOAD, "<init>", MTD_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }

    private static void addLoadStridedF32Impl(ClassBuilder cb) {
        cb.withMethod("loadStridedF32", MethodTypeDesc.of(CD_OBJECT, CD_LONG, CD_LONG, CD_LONG),
                ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
                    annotateForceInline(mb);
                    mb.withCode(code -> {
                        code.lload(0);
                        code.lload(2);
                        code.ladd();
                        code.lstore(6);
                        code.loadConstant(LANES);
                        code.newarray(TypeKind.FLOAT);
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
                            emitUnalignedGetFloat(code);
                            code.fastore();
                        }
                        code.new_(CD_PAYLOAD);
                        code.dup();
                        code.aload(8);
                        code.invokespecial(CD_PAYLOAD, "<init>", MTD_PAYLOAD_CTOR);
                        code.areturn();
                    });
                });
    }

    private static void addStoreStridedF32Impl(ClassBuilder cb) {
        cb.withMethod("storeStridedF32", MethodTypeDesc.of(CD_VOID, CD_LONG, CD_LONG, CD_LONG, CD_OBJECT),
                ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
                    annotateForceInline(mb);
                    mb.withCode(code -> {
                        code.lload(0);
                        code.lload(2);
                        code.ladd();
                        code.lstore(7);
                        code.aload(6);
                        code.checkcast(CD_PAYLOAD);
                        code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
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
                            code.faload();
                            emitUnalignedPutFloat(code);
                        }
                        code.return_(TypeKind.VOID);
                    });
                });
    }

    private static void addGatherF32Impl(ClassBuilder cb) {
        cb.withMethod("gatherF32", MethodTypeDesc.of(CD_OBJECT, CD_LONG, CD_LONG, CD_LONG),
                ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
                    annotateForceInline(mb);
                    mb.withCode(code -> {
                        code.lload(2);
                        code.lload(4);
                        code.ladd();
                        code.lstore(6);
                        code.loadConstant(LANES);
                        code.newarray(TypeKind.FLOAT);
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
                            emitUnalignedGetFloat(code);
                            code.fastore();
                        }
                        code.new_(CD_PAYLOAD);
                        code.dup();
                        code.aload(8);
                        code.invokespecial(CD_PAYLOAD, "<init>", MTD_PAYLOAD_CTOR);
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

    private static MethodTypeDesc findTernaryDescriptor(Class<?> owner) throws NoSuchMethodException {
        if (!VectorSupportAbi.hasOp("ternaryOp")) throw new NoSuchMethodException(owner.getName() + "." + "ternaryOp" + " with expected signature");
        return VectorSupportAbi.methodTypeDesc("ternaryOp");
    }

    private static MethodTypeDesc findReductionDescriptor(Class<?> owner) throws NoSuchMethodException {
        if (!VectorSupportAbi.hasOp("reductionCoerced")) throw new NoSuchMethodException(owner.getName() + "." + "reductionCoerced" + " with expected signature");
        return VectorSupportAbi.methodTypeDesc("reductionCoerced");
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

    private static MethodTypeDesc findTernarySam() throws Exception {
        Class<?> owner = Class.forName(TERNARY_OP_NAME, false, null);
        for (Method m : owner.getDeclaredMethods()) {
            if (!m.getName().equals("apply") || m.getParameterCount() != 4 || m.isSynthetic() || m.isBridge()) continue;
            Class<?>[] p = m.getParameterTypes();
            if (!p[0].isPrimitive() && !p[1].isPrimitive() && !p[2].isPrimitive() && !p[3].isPrimitive()
                    && !m.getReturnType().isPrimitive()) {
                return descriptorOf(m);
            }
        }
        throw new NoSuchMethodException(TERNARY_OP_NAME + ".apply/4 with expected signature");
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