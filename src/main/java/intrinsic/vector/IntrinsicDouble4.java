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
 * 4-lane double vector kernel and VectorSupport emitter for off-heap and heap-backed operations.
 */
public final class IntrinsicDouble4 {
    /**
     * The lanes value.
     */
    public static final int LANES = 4;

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
            throw new IllegalStateException("Double4 VectorSupport payload unavailable", initError);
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
            throw new IllegalStateException("Double4 VectorSupport payload unavailable", initError);
        }
        storeHeapFallback(base, offset, value);
    }

    private static Object loadHeapFallback(Object c, long o, Object s) {
        double[] v = new double[LANES];
        jdk.internal.misc.Unsafe u = jdk.internal.misc.Unsafe.getUnsafe();
        for (int i = 0; i < LANES; i++) {
            v[i] = u.getDouble(c, o + (long) i * Double.BYTES);
        }
        try {
            MethodHandle ctor = PAYLOAD_CTOR;
            if (ctor == null) {
                throw new IllegalStateException("Double4 VectorSupport payload constructor unavailable", initError);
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
                throw new IllegalStateException("Double4 VectorSupport payload vec accessor unavailable", initError);
            }
            double[] arr = (double[]) vecGetter.invoke(v);
            jdk.internal.misc.Unsafe u = jdk.internal.misc.Unsafe.getUnsafe();
            for (int i = 0; i < LANES; i++) {
                u.putDouble(c, o + (long) i * Double.BYTES, arr[i]);
            }
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }
    /**
     * The default unroll value.
     */
    public static final int DEFAULT_UNROLL = 2;
    private static final String PAYLOAD_NAME = "jdk.internal.vm.vector.Double4Payload";
    private static final String MASK_PAYLOAD_NAME = "jdk.internal.vm.vector.Double4MaskPayload";
    private static final String OPS_NAME = "jdk.internal.vm.vector.Double4Ops";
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
    private static final ClassDesc CD_DOUBLE = ConstantDescs.CD_double;
    private static final ClassDesc CD_VOID = ConstantDescs.CD_void;
    private static final ClassDesc CD_DOUBLE_ARRAY = CD_DOUBLE.arrayType();
    private static final ClassDesc CD_BOOL_ARRAY = ConstantDescs.CD_boolean.arrayType();
    private static final ClassDesc CD_DOUBLE_WRAPPER = ClassDesc.of("java.lang.Double");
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
    private static final MethodTypeDesc MTD_UNSAFE_GET_LONG_UNALIGNED = MethodTypeDesc.of(CD_LONG, CD_OBJECT, CD_LONG);
    private static final MethodTypeDesc MTD_UNSAFE_PUT_LONG_UNALIGNED = MethodTypeDesc.of(CD_VOID, CD_OBJECT, CD_LONG, CD_LONG);
    private static final MethodTypeDesc MTD_LONG_BITS_TO_DOUBLE = MethodTypeDesc.of(CD_DOUBLE, CD_LONG);
    private static final MethodTypeDesc MTD_DOUBLE_TO_RAW_LONG_BITS = MethodTypeDesc.of(CD_LONG, CD_DOUBLE);
    private static final MethodTypeDesc MTD_VECTOR_CTOR = MethodTypeDesc.of(CD_VOID, CD_OBJECT);
    private static final MethodTypeDesc MTD_PAYLOAD_CTOR = MethodTypeDesc.of(CD_VOID, CD_DOUBLE_ARRAY);
    private static final MethodTypeDesc MTD_PAYLOAD_VEC = MethodTypeDesc.of(CD_DOUBLE_ARRAY);
    private static final MethodTypeDesc MTD_MASK_PAYLOAD_CTOR = MethodTypeDesc.of(CD_VOID, CD_BOOL_ARRAY);
    private static final MethodTypeDesc MTD_MASK_PAYLOAD_ARR = MethodTypeDesc.of(CD_BOOL_ARRAY);
    private static final MethodTypeDesc MTD_MATH_MIN_D = MethodTypeDesc.of(CD_DOUBLE, CD_DOUBLE, CD_DOUBLE);
    private static final MethodTypeDesc MTD_MATH_MAX_D = MethodTypeDesc.of(CD_DOUBLE, CD_DOUBLE, CD_DOUBLE);
    private static final MethodTypeDesc MTD_MATH_FMA_D = MethodTypeDesc.of(CD_DOUBLE, CD_DOUBLE, CD_DOUBLE, CD_DOUBLE);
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
    private static final MethodHandle DIV_LOOP;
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
    private static final boolean AVAILABLE;
    private static final boolean COERCED_REDUCTION_AVAILABLE;
    private static final boolean BROADCAST_AVAILABLE;
    private static final Throwable initError;

    private static final int OP_ADD = 0;
    private static final int OP_SUB = 1;
    private static final int OP_MUL = 2;
    private static final int OP_DIV = 3;
    private static final int OP_MIN = 4;
    private static final int OP_MAX = 5;

    static {
        MethodHandle addLoop = null;
        MethodHandle subLoop = null;
        MethodHandle mulLoop = null;
        MethodHandle divLoop = null;
        MethodHandle minLoop = null;
        MethodHandle maxLoop = null;
        MethodHandle fmaLoop = null;
        MethodHandle sumLoop = null;
        MethodHandle dotLoop = null;
        MethodHandle axpyLoop = null;
        MethodHandle scaleLoop = null;
        boolean available = false;
        boolean coercedReduction = false;
        boolean broadcastAvailable = false;
        Throwable error = null;
        try {
            ClassLoader cl = IntrinsicDouble4.class.getClassLoader();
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
                    opAdd, opSub, opMul, opDiv, opMin, opMax, opFma, modeBroadcast,
                    loadDesc, storeDesc, binaryDesc, ternaryDesc, reductionDesc, fromBitsDesc,
                    compareDesc, blendDesc,
                    loadSam, storeSam, binarySam, ternarySam, reductionSam, fromBitsSam,
                    compareSam, blendSam));
            vsLookup.ensureInitialized(payloadClass);
            vsLookup.ensureInitialized(maskPayloadClass);
            vsLookup.ensureInitialized(opsClass);
            PAYLOAD_CTOR = vsLookup.findConstructor(payloadClass, MethodType.methodType(void.class, double[].class));
            PAYLOAD_VEC = vsLookup.findVirtual(payloadClass, "vec", MethodType.methodType(double[].class));
            PAYLOAD_CLASS = payloadClass;

            MethodHandles.Lookup opsLookup = implLookup.in(opsClass);
            MethodType binType = MethodType.methodType(void.class, long.class, long.class, long.class, int.class);
            addLoop = opsLookup.findStatic(opsClass, "addLoop", binType);
            if (opSub >= 0) subLoop = opsLookup.findStatic(opsClass, "subLoop", binType);
            mulLoop = opsLookup.findStatic(opsClass, "mulLoop", binType);
            if (opDiv >= 0) divLoop = opsLookup.findStatic(opsClass, "divLoop", binType);
            if (opMin >= 0) minLoop = opsLookup.findStatic(opsClass, "minLoop", binType);
            if (opMax >= 0) maxLoop = opsLookup.findStatic(opsClass, "maxLoop", binType);
            fmaLoop = opsLookup.findStatic(opsClass, "fmaLoop", MethodType.methodType(void.class, long.class,
                    long.class, long.class, long.class, int.class));
            sumLoop = opsLookup.findStatic(opsClass, "sum", MethodType.methodType(double.class, long.class, int.class));
            dotLoop = opsLookup.findStatic(opsClass, "dot", MethodType.methodType(double.class, long.class, long.class, int.class));
            if (broadcastAvailable) {
                axpyLoop = opsLookup.findStatic(opsClass, "axpyLoop",
                        MethodType.methodType(void.class, double.class, long.class, long.class, long.class, int.class));
                scaleLoop = opsLookup.findStatic(opsClass, "scaleLoop",
                        MethodType.methodType(void.class, double.class, long.class, long.class, int.class));
            }
            available = addLoop != null || subLoop != null || mulLoop != null || divLoop != null
                    || minLoop != null || maxLoop != null || fmaLoop != null || sumLoop != null
                    || dotLoop != null || axpyLoop != null || scaleLoop != null;
        } catch (Throwable t) {
            error = t;
            coercedReduction = false;
            broadcastAvailable = false;
        }
        ADD_LOOP = addLoop;
        SUB_LOOP = subLoop;
        MUL_LOOP = mulLoop;
        DIV_LOOP = divLoop;
        MIN_LOOP = minLoop;
        MAX_LOOP = maxLoop;
        FMA_LOOP = fmaLoop;
        SUM_LOOP = sumLoop;
        DOT_LOOP = dotLoop;
        AXPY_LOOP = axpyLoop;
        SCALE_LOOP = scaleLoop;
        AVAILABLE = available;
        COERCED_REDUCTION_AVAILABLE = coercedReduction;
        BROADCAST_AVAILABLE = broadcastAvailable;
        initError = error;
    }

    private IntrinsicDouble4() {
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
     * Returns whether vectorized div is available.
     * @return {@code true} if the condition holds
     */
    public static boolean hasVectorizedDiv() {
        return DIV_LOOP != null;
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
     * Add loop.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void addLoop(long addrA, long addrB, long addrOut, int count) {
        if (count <= 0) return;
        long bytes = (long) count * Double.BYTES;
        if (ADD_LOOP == null || overlaps(addrOut, addrA, bytes) || overlaps(addrOut, addrB, bytes)) {
            scalarAdd(addrA, addrB, addrOut, count);
            return;
        }
        try {
            ADD_LOOP.invokeExact(addrA, addrB, addrOut, count);
        } catch (Throwable t) {
            throw new IllegalStateException("Double4 addLoop failed", t);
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
        long bytes = (long) count * Double.BYTES;
        if (SUB_LOOP == null || overlaps(addrOut, addrA, bytes) || overlaps(addrOut, addrB, bytes)) {
            scalarSub(addrA, addrB, addrOut, count);
            return;
        }
        try {
            SUB_LOOP.invokeExact(addrA, addrB, addrOut, count);
        } catch (Throwable t) {
            throw new IllegalStateException("Double4 subLoop failed", t);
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
        long bytes = (long) count * Double.BYTES;
        if (MUL_LOOP == null || overlaps(addrOut, addrA, bytes) || overlaps(addrOut, addrB, bytes)) {
            scalarMul(addrA, addrB, addrOut, count);
            return;
        }
        try {
            MUL_LOOP.invokeExact(addrA, addrB, addrOut, count);
        } catch (Throwable t) {
            throw new IllegalStateException("Double4 mulLoop failed", t);
        }
    }

    @ForceInline
    /**
     * Div loop.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void divLoop(long addrA, long addrB, long addrOut, int count) {
        if (count <= 0) return;
        long bytes = (long) count * Double.BYTES;
        if (DIV_LOOP == null || overlaps(addrOut, addrA, bytes) || overlaps(addrOut, addrB, bytes)) {
            scalarDiv(addrA, addrB, addrOut, count);
            return;
        }
        try {
            DIV_LOOP.invokeExact(addrA, addrB, addrOut, count);
        } catch (Throwable t) {
            throw new IllegalStateException("Double4 divLoop failed", t);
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
        long bytes = (long) count * Double.BYTES;
        if (MIN_LOOP == null || overlaps(addrOut, addrA, bytes) || overlaps(addrOut, addrB, bytes)) {
            scalarMin(addrA, addrB, addrOut, count);
            return;
        }
        try {
            MIN_LOOP.invokeExact(addrA, addrB, addrOut, count);
        } catch (Throwable t) {
            throw new IllegalStateException("Double4 minLoop failed", t);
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
        long bytes = (long) count * Double.BYTES;
        if (MAX_LOOP == null || overlaps(addrOut, addrA, bytes) || overlaps(addrOut, addrB, bytes)) {
            scalarMax(addrA, addrB, addrOut, count);
            return;
        }
        try {
            MAX_LOOP.invokeExact(addrA, addrB, addrOut, count);
        } catch (Throwable t) {
            throw new IllegalStateException("Double4 maxLoop failed", t);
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
        long bytes = (long) count * Double.BYTES;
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
            throw new IllegalStateException("Double4 fmaLoop failed", t);
        }
    }

    @ForceInline
    /**
     * Sum.
     * @param addr the addr value
     * @param count the count value
     * @return the result
     */
    public static double sum(long addr, int count) {
        if (count <= 0) return 0.0;
        if (SUM_LOOP == null) {
            return scalarSum(addr, count);
        }
        try {
            return (double) SUM_LOOP.invokeExact(addr, count);
        } catch (Throwable t) {
            throw new IllegalStateException("Double4 sum failed", t);
        }
    }

    @ForceInline
    /**
     * Dot.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param count the count value
     * @return the result
     */
    public static double dot(long addrA, long addrB, int count) {
        if (count <= 0) return 0.0;
        if (DOT_LOOP == null) {
            return scalarDot(addrA, addrB, count);
        }
        try {
            return (double) DOT_LOOP.invokeExact(addrA, addrB, count);
        } catch (Throwable t) {
            throw new IllegalStateException("Double4 dot failed", t);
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
    public static void axpyLoop(double alpha, long x, long y, long dst, int len) {
        if (len <= 0) return;
        long bytes = (long) len * Double.BYTES;
        if (AXPY_LOOP == null || overlaps(dst, x, bytes) || overlaps(dst, y, bytes)) {
            scalarAxpy(alpha, x, y, dst, len);
            return;
        }
        try {
            AXPY_LOOP.invokeExact(alpha, x, y, dst, len);
        } catch (Throwable t) {
            throw new IllegalStateException("Double4 axpyLoop failed", t);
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
    public static void scaleLoop(double alpha, long x, long dst, int len) {
        if (len <= 0) return;
        long bytes = (long) len * Double.BYTES;
        if (SCALE_LOOP == null || overlaps(dst, x, bytes)) {
            scalarScale(alpha, x, dst, len);
            return;
        }
        try {
            SCALE_LOOP.invokeExact(alpha, x, dst, len);
        } catch (Throwable t) {
            throw new IllegalStateException("Double4 scaleLoop failed", t);
        }
    }

    @ForceInline
    private static boolean overlaps(long addrOut, long addrIn, long bytes) {
        return VectorKernelGenerator.overlaps(addrOut, addrIn, bytes);
    }

    @ForceInline
    /**
     * Scalar add.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void scalarAdd(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Double.BYTES;
            double value = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addrA + offset))
                    + Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addrB + offset));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, addrOut + offset, Double.doubleToRawLongBits(value));
        }
    }

    @ForceInline
    /**
     * Scalar sub.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void scalarSub(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Double.BYTES;
            double value = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addrA + offset))
                    - Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addrB + offset));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, addrOut + offset, Double.doubleToRawLongBits(value));
        }
    }

    @ForceInline
    /**
     * Scalar mul.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void scalarMul(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Double.BYTES;
            double value = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addrA + offset))
                    * Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addrB + offset));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, addrOut + offset, Double.doubleToRawLongBits(value));
        }
    }

    @ForceInline
    /**
     * Scalar div.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void scalarDiv(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Double.BYTES;
            double value = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addrA + offset))
                    / Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addrB + offset));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, addrOut + offset, Double.doubleToRawLongBits(value));
        }
    }

    @ForceInline
    /**
     * Scalar min.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void scalarMin(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Double.BYTES;
            double value = Math.min(
                    Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addrA + offset)),
                    Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addrB + offset)));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, addrOut + offset, Double.doubleToRawLongBits(value));
        }
    }

    @ForceInline
    /**
     * Scalar max.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void scalarMax(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Double.BYTES;
            double value = Math.max(
                    Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addrA + offset)),
                    Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addrB + offset)));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, addrOut + offset, Double.doubleToRawLongBits(value));
        }
    }

    @ForceInline
    /**
     * Scalar fma.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param addrC the addr c value
     * @param addrOut the addr out value
     * @param count the count value
     */
    public static void scalarFma(long addrA, long addrB, long addrC, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Double.BYTES;
            double value = Math.fma(
                    Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addrA + offset)),
                    Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addrB + offset)),
                    Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addrC + offset)));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, addrOut + offset, Double.doubleToRawLongBits(value));
        }
    }

    @ForceInline
    /**
     * Scalar sum.
     * @param addr the addr value
     * @param count the count value
     * @return the result
     */
    public static double scalarSum(long addr, int count) {
        double acc = 0.0;
        for (int i = 0; i < count; i++) {
            acc += Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addr + (long) i * Double.BYTES));
        }
        return acc;
    }

    @ForceInline
    /**
     * Scalar dot.
     * @param addrA the addr a value
     * @param addrB the addr b value
     * @param count the count value
     * @return the result
     */
    public static double scalarDot(long addrA, long addrB, int count) {
        double acc = 0.0;
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Double.BYTES;
            double a = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addrA + offset));
            double b = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, addrB + offset));
            acc += a * b;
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
    public static void scalarAxpy(double alpha, long x, long y, long dst, int len) {
        for (int i = 0; i < len; i++) {
            long offset = (long) i * Double.BYTES;
            double vx = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, x + offset));
            double vy = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, y + offset));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, dst + offset, Double.doubleToRawLongBits(alpha * vx + vy));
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
    public static void scalarScale(double alpha, long x, long dst, int len) {
        for (int i = 0; i < len; i++) {
            long offset = (long) i * Double.BYTES;
            double vx = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, x + offset));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, dst + offset, Double.doubleToRawLongBits(alpha * vx));
        }
    }

    @ForceInline
    private static void prefixSumF64Seq(long inAddr, long outAddr, int len) {
        double carry = 0.0d;
        for (int i = 0; i < len; i++) {
            carry += Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, inAddr + (long) i * Double.BYTES));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outAddr + (long) i * Double.BYTES, Double.doubleToRawLongBits(carry));
        }
    }

    @ForceInline
    /**
     * Prefix sum f64.
     * @param inAddr the in addr value
     * @param outAddr the out addr value
     * @param len the len value
     */
    public static void prefixSumF64(long inAddr, long outAddr, int len) {
        if (len <= 0) return;
        if (!AVAILABLE || (outAddr != inAddr && Long.compareUnsigned(outAddr - inAddr, (long) len * Double.BYTES) < 0)) {
            prefixSumF64Seq(inAddr, outAddr, len);
            return;
        }
        double carry = 0.0d;
        int i = 0;
        for (; i + LANES <= len; i += LANES) {
            long base = inAddr + (long) i * Double.BYTES;
            double x0 = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, base));
            double x1 = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, base + 8L));
            double x2 = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, base + 16L));
            double x3 = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, base + 24L));
            double y1 = x1 + x0;
            double y2 = x2 + x1;
            double y3 = x3 + x2;
            double z2 = y2 + x0;
            double z3 = y3 + y1;
            x1 = y1; x2 = z2; x3 = z3;
            x0 += carry; x1 += carry; x2 += carry; x3 += carry;
            long outBase = outAddr + (long) i * Double.BYTES;
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outBase, Double.doubleToRawLongBits(x0));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outBase + 8L, Double.doubleToRawLongBits(x1));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outBase + 16L, Double.doubleToRawLongBits(x2));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outBase + 24L, Double.doubleToRawLongBits(x3));
            carry = x3;
        }
        for (; i < len; i++) {
            carry += Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, inAddr + (long) i * Double.BYTES));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outAddr + (long) i * Double.BYTES, Double.doubleToRawLongBits(carry));
        }
    }

    @ForceInline
    /**
     * Prefix sum f64 fallback using a 4-lane Hillis-Steele block scan, matching the association order of {@link #prefixSumF64} when non-overlapping.
     * @param inAddr the in addr value
     * @param outAddr the out addr value
     * @param len the len value
     */
    public static void scalarPrefixSumF64(long inAddr, long outAddr, int len) {
        if (len <= 0) return;
        if (outAddr != inAddr && Long.compareUnsigned(outAddr - inAddr, (long) len * Double.BYTES) < 0) {
            prefixSumF64Seq(inAddr, outAddr, len);
            return;
        }
        double carry = 0.0d;
        int i = 0;
        for (; i + LANES <= len; i += LANES) {
            long base = inAddr + (long) i * Double.BYTES;
            double x0 = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, base));
            double x1 = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, base + 8L));
            double x2 = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, base + 16L));
            double x3 = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, base + 24L));
            double y1 = x1 + x0;
            double y2 = x2 + x1;
            double y3 = x3 + x2;
            double z2 = y2 + x0;
            double z3 = y3 + y1;
            x1 = y1; x2 = z2; x3 = z3;
            x0 += carry; x1 += carry; x2 += carry; x3 += carry;
            long outBase = outAddr + (long) i * Double.BYTES;
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outBase, Double.doubleToRawLongBits(x0));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outBase + 8L, Double.doubleToRawLongBits(x1));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outBase + 16L, Double.doubleToRawLongBits(x2));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outBase + 24L, Double.doubleToRawLongBits(x3));
            carry = x3;
        }
        for (; i < len; i++) {
            carry += Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, inAddr + (long) i * Double.BYTES));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outAddr + (long) i * Double.BYTES, Double.doubleToRawLongBits(carry));
        }
    }

    @ForceInline
    private static void emaF64Seq(long inAddr, long outAddr, int len, double alpha, double beta, double initState) {
        double carry = initState;
        for (int i = 0; i < len; i++) {
            double x = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, inAddr + (long) i * Double.BYTES));
            carry = alpha * x + beta * carry;
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outAddr + (long) i * Double.BYTES, Double.doubleToRawLongBits(carry));
        }
    }

    @ForceInline
    /**
     * Ema f64.
     * @param inAddr the in addr value
     * @param outAddr the out addr value
     * @param len the len value
     * @param alpha the alpha value
     * @param initState the init state value
     */
    public static void emaF64(long inAddr, long outAddr, int len, double alpha, double initState) {
        if (len <= 0) return;
        double beta = 1.0d - alpha;
        if (!AVAILABLE || (outAddr != inAddr && Long.compareUnsigned(outAddr - inAddr, (long) len * Double.BYTES) < 0)) {
            emaF64Seq(inAddr, outAddr, len, alpha, beta, initState);
            return;
        }
        double beta2 = beta * beta;
        double b1 = beta;
        double b2p = beta2;
        double b3p = beta2 * beta;
        double b4p = beta2 * beta2;
        double carry = initState;
        int i = 0;
        for (; i + LANES <= len; i += LANES) {
            long base = inAddr + (long) i * Double.BYTES;
            double x0 = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, base));
            double x1 = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, base + 8L));
            double x2 = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, base + 16L));
            double x3 = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, base + 24L));
            double a1 = x1 + beta * x0;
            double a2 = x2 + beta * x1;
            double a3 = x3 + beta * x2;
            double b2v = a2 + beta2 * x0;
            double b3v = a3 + beta2 * a1;
            double y0 = alpha * x0 + b1 * carry;
            double y1 = alpha * a1 + b2p * carry;
            double y2 = alpha * b2v + b3p * carry;
            double y3 = alpha * b3v + b4p * carry;
            long outBase = outAddr + (long) i * Double.BYTES;
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outBase, Double.doubleToRawLongBits(y0));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outBase + 8L, Double.doubleToRawLongBits(y1));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outBase + 16L, Double.doubleToRawLongBits(y2));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outBase + 24L, Double.doubleToRawLongBits(y3));
            carry = y3;
        }
        for (; i < len; i++) {
            double x = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, inAddr + (long) i * Double.BYTES));
            carry = alpha * x + beta * carry;
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outAddr + (long) i * Double.BYTES, Double.doubleToRawLongBits(carry));
        }
    }

    @ForceInline
    /**
     * Scalar ema f64.
     * @param inAddr the in addr value
     * @param outAddr the out addr value
     * @param len the len value
     * @param alpha the alpha value
     * @param initState the init state value
     */
    public static void scalarEmaF64(long inAddr, long outAddr, int len, double alpha, double initState) {
        if (len <= 0) return;
        double beta = 1.0d - alpha;
        if (outAddr != inAddr && Long.compareUnsigned(outAddr - inAddr, (long) len * Double.BYTES) < 0) {
            emaF64Seq(inAddr, outAddr, len, alpha, beta, initState);
            return;
        }
        double beta2 = beta * beta;
        double b1 = beta;
        double b2p = beta2;
        double b3p = beta2 * beta;
        double b4p = beta2 * beta2;
        double carry = initState;
        int i = 0;
        for (; i + LANES <= len; i += LANES) {
            long base = inAddr + (long) i * Double.BYTES;
            double x0 = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, base));
            double x1 = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, base + 8L));
            double x2 = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, base + 16L));
            double x3 = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, base + 24L));
            double a1 = x1 + beta * x0;
            double a2 = x2 + beta * x1;
            double a3 = x3 + beta * x2;
            double b2v = a2 + beta2 * x0;
            double b3v = a3 + beta2 * a1;
            double y0 = alpha * x0 + b1 * carry;
            double y1 = alpha * a1 + b2p * carry;
            double y2 = alpha * b2v + b3p * carry;
            double y3 = alpha * b3v + b4p * carry;
            long outBase = outAddr + (long) i * Double.BYTES;
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outBase, Double.doubleToRawLongBits(y0));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outBase + 8L, Double.doubleToRawLongBits(y1));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outBase + 16L, Double.doubleToRawLongBits(y2));
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outBase + 24L, Double.doubleToRawLongBits(y3));
            carry = y3;
        }
        for (; i < len; i++) {
            double x = Double.longBitsToDouble(intrinsic.internal.misc.Unsafe.getLongUnaligned(null, inAddr + (long) i * Double.BYTES));
            carry = alpha * x + beta * carry;
            intrinsic.internal.misc.Unsafe.putLongUnaligned(null, outAddr + (long) i * Double.BYTES, Double.doubleToRawLongBits(carry));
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
                        code.getstatic(CD_DOUBLE_WRAPPER, "TYPE", CD_CLASS);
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
                    code.checkcast(CD_DOUBLE_ARRAY);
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
                        code.getstatic(CD_DOUBLE_WRAPPER, "TYPE", CD_CLASS);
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
            int opAdd, int opSub, int opMul, int opDiv, int opMin, int opMax, int opFma, int modeBroadcast,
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
                        code.getstatic(CD_DOUBLE_WRAPPER, "TYPE", CD_CLASS);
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
            IntrinsicEmitter emitter = new VsDouble4Emitter(
                    loadDesc, storeDesc, binaryDesc, ternaryDesc, reductionDesc, fromBitsDesc,
                    compareDesc, blendDesc,
                    loadSam, storeSam, binarySam, ternarySam, reductionSam, fromBitsSam,
                    compareSam, blendSam,
                    useCoercedReduction, useBroadcast);
            EMITTER = emitter;

            addBinaryLoop(cb, "addLoop", KernelKind.BINARY_ADD, emitter);
            if (opSub >= 0) addBinaryLoop(cb, "subLoop", KernelKind.BINARY_SUB, emitter);
            addBinaryLoop(cb, "mulLoop", KernelKind.BINARY_MUL, emitter);
            if (opDiv >= 0) addBinaryLoop(cb, "divLoop", KernelKind.BINARY_DIV, emitter);
            if (opMin >= 0) addBinaryLoop(cb, "minLoop", KernelKind.BINARY_MIN, emitter);
            if (opMax >= 0) addBinaryLoop(cb, "maxLoop", KernelKind.BINARY_MAX, emitter);

            cb.withMethod("sum", MethodTypeDesc.of(CD_DOUBLE, CD_LONG, CD_INT),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                        annotateForceInline(mb);
                        mb.withCode(code -> VectorKernelGenerator.emitSumF64Loop(
                                code, KernelSpec.sumF64(LANES, DEFAULT_UNROLL), emitter, 0, 2, 3));
                    });

            cb.withMethod("dot", MethodTypeDesc.of(CD_DOUBLE, CD_LONG, CD_LONG, CD_INT),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                        annotateForceInline(mb);
                        mb.withCode(code -> VectorKernelGenerator.emitDotF64Loop(
                                code, KernelSpec.dotF64(LANES, DEFAULT_UNROLL), emitter, 0, 2, 4, 5));
                    });

            if (useBroadcast) {
                cb.withMethod("axpyLoop", MethodTypeDesc.of(CD_VOID, CD_DOUBLE, CD_LONG, CD_LONG, CD_LONG, CD_INT),
                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                            annotateForceInline(mb);
                            mb.withCode(code -> VectorKernelGenerator.emitAxpyF64Loop(
                                    code, KernelSpec.axpyF64(LANES, DEFAULT_UNROLL), emitter, 0, 2, 4, 6, 8, 9));
                        });
                cb.withMethod("scaleLoop", MethodTypeDesc.of(CD_VOID, CD_DOUBLE, CD_LONG, CD_LONG, CD_INT),
                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                            annotateForceInline(mb);
                            mb.withCode(code -> VectorKernelGenerator.emitScaleF64Loop(
                                    code, KernelSpec.scaleF64(LANES, DEFAULT_UNROLL), emitter, 0, 2, 4, 6, 7));
                        });
            }

            cb.withMethod("fmaLoop", MethodTypeDesc.of(CD_VOID, CD_LONG, CD_LONG, CD_LONG, CD_LONG, CD_INT),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                        annotateForceInline(mb);
                        mb.withCode(code -> VectorKernelGenerator.emitFmaF64Loop(
                                code, KernelSpec.fmaF64(LANES, DEFAULT_UNROLL), emitter, 0, 2, 4, 6, 8, 9));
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
            addUnaryF64Impl(cb, "sqrtF64Impl", true);
            addUnaryF64Impl(cb, "absF64Impl", false);
            if (compareDesc != null && blendDesc != null && compareSam != null && blendSam != null) {
                addCompareImpl(cb, compareSam);
                addBlendImpl(cb, blendSam);
            }
            addLoadStridedF64Impl(cb);
            addStoreStridedF64Impl(cb);
            addGatherF64Impl(cb);
        });
    }

    private static void addBinaryLoop(ClassBuilder cb, String methodName, KernelKind kind, IntrinsicEmitter emitter) {
        cb.withMethod(methodName, MethodTypeDesc.of(CD_VOID, CD_LONG, CD_LONG, CD_LONG, CD_INT),
                ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                    annotateForceInline(mb);
                    mb.withCode(code -> VectorKernelGenerator.emitBinaryF64Loop(
                            code, KernelSpec.binaryF64(kind, LANES, DEFAULT_UNROLL), emitter, 0, 2, 4, 6, 7));
                });
    }

    private record VsDouble4Emitter(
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
         * Emit load f64 vec.
         * @param code the code value
         * @param addrSlot the addr slot value
         * @param offsetSlot the offset slot value
         * @param ptrTmpSlot the ptr tmp slot value
         * @param outVecSlot the out vec slot value
         */
        public void emitLoadF64Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot) {
            emitLoad(code, addrSlot, offsetSlot, ptrTmpSlot, outVecSlot, loadDesc, loadSam);
        }

        @Override
        /**
         * Emit store f64 vec.
         * @param code the code value
         * @param addrSlot the addr slot value
         * @param offsetSlot the offset slot value
         * @param ptrTmpSlot the ptr tmp slot value
         * @param valueVecSlot the value vec slot value
         */
        public void emitStoreF64Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int valueVecSlot) {
            emitStore(code, addrSlot, offsetSlot, ptrTmpSlot, valueVecSlot, storeDesc, storeSam);
        }

        @Override
        /**
         * Emit load f64 vec heap.
         * @param code the code value
         * @param baseObjSlot the base obj slot value
         * @param offsetSlot the offset slot value
         * @param ptrTmpSlot the ptr tmp slot value
         * @param outVecSlot the out vec slot value
         */
        public void emitLoadF64VecHeap(CodeBuilder code, int baseObjSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot) {
            code.ldc(CD_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_DOUBLE, "load");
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
         * Emit store f64 vec heap.
         * @param code the code value
         * @param baseObjSlot the base obj slot value
         * @param offsetSlot the offset slot value
         * @param ptrTmpSlot the ptr tmp slot value
         * @param valueVecSlot the value vec slot value
         */
        public void emitStoreF64VecHeap(CodeBuilder code, int baseObjSlot, int offsetSlot, int ptrTmpSlot, int valueVecSlot) {
            code.ldc(CD_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_DOUBLE, "store");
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
         * Emit add f64 vec.
         * @param code the code value
         * @param aSlot the a slot value
         * @param bSlot the b slot value
         * @param outSlot the out slot value
         */
        public void emitAddF64Vec(CodeBuilder code, int aSlot, int bSlot, int outSlot) {
            emitBinary(code, "VECTOR_OP_ADD", aSlot, bSlot, outSlot, binaryDesc, binarySam, "addImpl");
        }

        @Override
        /**
         * Emit binary f64 vec.
         * @param code the code value
         * @param kind the kind value
         * @param aSlot the a slot value
         * @param bSlot the b slot value
         * @param outSlot the out slot value
         */
        public void emitBinaryF64Vec(CodeBuilder code, KernelKind kind, int aSlot, int bSlot, int outSlot) {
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
                throw new IllegalArgumentException("Unexpected F64 binary op: " + kind);
            }
        }

        @Override
        /**
         * Emit ternary fma f64 vec.
         * @param code the code value
         * @param aSlot the a slot value
         * @param bSlot the b slot value
         * @param cSlot the c slot value
         * @param outSlot the out slot value
         */
        public void emitTernaryFmaF64Vec(CodeBuilder code, int aSlot, int bSlot, int cSlot, int outSlot) {
            emitTernary(code, aSlot, bSlot, cSlot, outSlot, ternaryDesc, ternarySam);
        }

        @Override
        /**
         * Emit horizontal sum to f64.
         * @param code the code value
         * @param vecSlot the vec slot value
         * @param scalarAccSlot the scalar acc slot value
         */
        public void emitHorizontalSumToF64(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            if (useCoercedReduction) {
                code.dload(scalarAccSlot);
                code.getstatic(CD_OPS, "VECTOR_OP_ADD", CD_INT);
                code.ldc(CD_PAYLOAD);
                code.aconst_null();
                VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_DOUBLE, "reductionCoerced");
                code.getstatic(CD_OPS, "LENGTH", CD_INT);
                code.aload(vecSlot);
                code.aconst_null();
                emitLambda(code, "apply", CD_REDUCTION_OP, reductionSam, "sumReduceImpl", reductionSam);
                code.invokestatic(CD_VS, "reductionCoerced", reductionDesc);
                code.invokestatic(CD_DOUBLE_WRAPPER, "longBitsToDouble", MTD_LONG_BITS_TO_DOUBLE);
                code.dadd();
                code.dstore(scalarAccSlot);
            } else {
                code.aload(vecSlot);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(vecSlot);
                for (int lane = 0; lane < LANES; lane++) {
                    code.dload(scalarAccSlot);
                    code.aload(vecSlot);
                    code.loadConstant(lane);
                    code.daload();
                    code.dadd();
                    code.dstore(scalarAccSlot);
                }
            }
        }

        @Override
        /**
         * Emit horizontal min to f64.
         * @param code the code value
         * @param vecSlot the vec slot value
         * @param scalarAccSlot the scalar acc slot value
         */
        public void emitHorizontalMinToF64(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            emitHorizontalMinMaxToF64(code, vecSlot, scalarAccSlot, true);
        }

        @Override
        /**
         * Emit horizontal max to f64.
         * @param code the code value
         * @param vecSlot the vec slot value
         * @param scalarAccSlot the scalar acc slot value
         */
        public void emitHorizontalMaxToF64(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            emitHorizontalMinMaxToF64(code, vecSlot, scalarAccSlot, false);
        }

        private void emitHorizontalMinMaxToF64(CodeBuilder code, int vecSlot, int scalarAccSlot, boolean isMin) {
            if (useCoercedReduction) {
                code.dload(scalarAccSlot);
                code.getstatic(CD_OPS, isMin ? "VECTOR_OP_MIN" : "VECTOR_OP_MAX", CD_INT);
                code.ldc(CD_PAYLOAD);
                code.aconst_null();
                VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_DOUBLE, "reductionCoerced");
                code.getstatic(CD_OPS, "LENGTH", CD_INT);
                code.aload(vecSlot);
                code.aconst_null();
                emitLambda(code, "apply", CD_REDUCTION_OP, reductionSam,
                        isMin ? "minReduceImpl" : "maxReduceImpl", reductionSam);
                code.invokestatic(CD_VS, "reductionCoerced", reductionDesc);
                code.invokestatic(CD_DOUBLE_WRAPPER, "longBitsToDouble", MTD_LONG_BITS_TO_DOUBLE);
                code.invokestatic(CD_MATH, isMin ? "min" : "max", isMin ? MTD_MATH_MIN_D : MTD_MATH_MAX_D);
                code.dstore(scalarAccSlot);
            } else {
                code.aload(vecSlot);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(vecSlot);
                for (int lane = 0; lane < LANES; lane++) {
                    code.dload(scalarAccSlot);
                    code.aload(vecSlot);
                    code.loadConstant(lane);
                    code.daload();
                    code.invokestatic(CD_MATH, isMin ? "min" : "max", isMin ? MTD_MATH_MIN_D : MTD_MATH_MAX_D);
                    code.dstore(scalarAccSlot);
                }
            }
        }

        @Override
        /**
         * Emit broadcast f64 vec.
         * @param code the code value
         * @param scalarSlot the scalar slot value
         * @param outVecSlot the out vec slot value
         */
        public void emitBroadcastF64Vec(CodeBuilder code, int scalarSlot, int outVecSlot) {
            if (useBroadcast) {
                code.ldc(CD_PAYLOAD);
                VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_DOUBLE, "fromBitsCoerced");
                code.getstatic(CD_OPS, "LENGTH", CD_INT);
                code.dload(scalarSlot);
                code.invokestatic(CD_DOUBLE_WRAPPER, "doubleToRawLongBits", MTD_DOUBLE_TO_RAW_LONG_BITS);
                code.getstatic(CD_OPS, "MODE_BROADCAST", CD_INT);
                code.aconst_null();
                emitLambda(code, "fromBits", CD_FROM_BITS_OP, fromBitsSam, "broadcastImpl", fromBitsSam);
                code.invokestatic(CD_VS, "fromBitsCoerced", fromBitsDesc);
                code.checkcast(CD_PAYLOAD);
                code.astore(outVecSlot);
            } else {
                code.loadConstant(LANES);
                code.newarray(TypeKind.DOUBLE);
                code.astore(outVecSlot);
                for (int lane = 0; lane < LANES; lane++) {
                    code.aload(outVecSlot);
                    code.loadConstant(lane);
                    code.dload(scalarSlot);
                    code.dastore();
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
         * Emit broadcast f64 bits vec.
         * @param code the code value
         * @param bits the bits value
         * @param outVecSlot the out vec slot value
         */
        public void emitBroadcastF64BitsVec(CodeBuilder code, long bits, int outVecSlot) {
            if (useBroadcast) {
                code.ldc(CD_PAYLOAD);
                VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_DOUBLE, "fromBitsCoerced");
                code.getstatic(CD_OPS, "LENGTH", CD_INT);
                code.ldc(bits);
                code.getstatic(CD_OPS, "MODE_BROADCAST", CD_INT);
                code.aconst_null();
                emitLambda(code, "fromBits", CD_FROM_BITS_OP, fromBitsSam, "broadcastImpl", fromBitsSam);
                code.invokestatic(CD_VS, "fromBitsCoerced", fromBitsDesc);
                code.checkcast(CD_PAYLOAD);
                code.astore(outVecSlot);
            } else {
                double val = Double.longBitsToDouble(bits);
                code.loadConstant(LANES);
                code.newarray(TypeKind.DOUBLE);
                code.astore(outVecSlot);
                for (int lane = 0; lane < LANES; lane++) {
                    code.aload(outVecSlot);
                    code.loadConstant(lane);
                    code.loadConstant(val);
                    code.dastore();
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
         * Emit sqrt f64 vec.
         * @param code the code value
         * @param srcSlot the src slot value
         * @param outSlot the out slot value
         */
        public void emitSqrtF64Vec(CodeBuilder code, int srcSlot, int outSlot) {
            code.aload(srcSlot);
            code.invokestatic(CD_OPS, "sqrtF64Impl", MethodTypeDesc.of(CD_OBJECT, CD_OBJECT));
            code.checkcast(CD_PAYLOAD);
            code.astore(outSlot);
        }

        @Override
        /**
         * Emit abs f64 vec.
         * @param code the code value
         * @param srcSlot the src slot value
         * @param outSlot the out slot value
         */
        public void emitAbsF64Vec(CodeBuilder code, int srcSlot, int outSlot) {
            code.aload(srcSlot);
            code.invokestatic(CD_OPS, "absF64Impl", MethodTypeDesc.of(CD_OBJECT, CD_OBJECT));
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
         * Emit compare f64 vec.
         * @param code the code value
         * @param predTag the pred tag value
         * @param aSlot the a slot value
         * @param bSlot the b slot value
         * @param maskOutSlot the mask out slot value
         */
        public void emitCompareF64Vec(CodeBuilder code, int predTag, int aSlot, int bSlot, int maskOutSlot) {
            if (!hasCompareBlend()) {
                throw new UnsupportedOperationException("compare/blend not supported by this emitter");
            }
            code.loadConstant(predTag);
            code.ldc(CD_PAYLOAD);
            code.ldc(CD_MASK_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_DOUBLE, "compare");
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
         * Emit blend f64 vec.
         * @param code the code value
         * @param falseVecSlot the false vec slot value
         * @param trueVecSlot the true vec slot value
         * @param maskSlot the mask slot value
         * @param outSlot the out slot value
         */
        public void emitBlendF64Vec(CodeBuilder code, int falseVecSlot, int trueVecSlot, int maskSlot, int outSlot) {
            if (!hasCompareBlend()) {
                throw new UnsupportedOperationException("compare/blend not supported by this emitter");
            }
            code.ldc(CD_PAYLOAD);
            code.ldc(CD_MASK_PAYLOAD);
            VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_DOUBLE, "blend");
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
         * Emit load strided f64 vec.
         * @param code the code value
         * @param addrSlot the addr slot value
         * @param byteOffsetSlot the byte offset slot value
         * @param byteStrideSlot the byte stride slot value
         * @param outVecSlot the out vec slot value
         */
        public void emitLoadStridedF64Vec(CodeBuilder code, int addrSlot, int byteOffsetSlot, int byteStrideSlot, int outVecSlot) {
            code.lload(addrSlot);
            code.lload(byteOffsetSlot);
            code.lload(byteStrideSlot);
            code.invokestatic(CD_OPS, "loadStridedF64", MethodTypeDesc.of(CD_OBJECT, CD_LONG, CD_LONG, CD_LONG));
            code.checkcast(CD_PAYLOAD);
            code.astore(outVecSlot);
        }

        @Override
        /**
         * Emit store strided f64 vec.
         * @param code the code value
         * @param addrSlot the addr slot value
         * @param byteOffsetSlot the byte offset slot value
         * @param byteStrideSlot the byte stride slot value
         * @param valueVecSlot the value vec slot value
         */
        public void emitStoreStridedF64Vec(CodeBuilder code, int addrSlot, int byteOffsetSlot, int byteStrideSlot, int valueVecSlot) {
            code.lload(addrSlot);
            code.lload(byteOffsetSlot);
            code.lload(byteStrideSlot);
            code.aload(valueVecSlot);
            code.invokestatic(CD_OPS, "storeStridedF64", MethodTypeDesc.of(CD_VOID, CD_LONG, CD_LONG, CD_LONG, CD_OBJECT));
        }

        @Override
        /**
         * Emit gather f64 vec.
         * @param code the code value
         * @param baseAddrSlot the base addr slot value
         * @param idxAddrSlot the idx addr slot value
         * @param idxByteOffsetSlot the idx byte offset slot value
         * @param outVecSlot the out vec slot value
         */
        public void emitGatherF64Vec(CodeBuilder code, int baseAddrSlot, int idxAddrSlot, int idxByteOffsetSlot, int outVecSlot) {
            code.lload(baseAddrSlot);
            code.lload(idxAddrSlot);
            code.lload(idxByteOffsetSlot);
            code.invokestatic(CD_OPS, "gatherF64", MethodTypeDesc.of(CD_OBJECT, CD_LONG, CD_LONG, CD_LONG));
            code.checkcast(CD_PAYLOAD);
            code.astore(outVecSlot);
        }
    }

    private static void emitBinaryScalarOp(CodeBuilder code, int opKind) {
        if (opKind == OP_ADD) {
            code.dadd();
        } else if (opKind == OP_SUB) {
            code.dsub();
        } else if (opKind == OP_MUL) {
            code.dmul();
        } else if (opKind == OP_DIV) {
            code.ddiv();
        } else if (opKind == OP_MIN) {
            code.invokestatic(CD_MATH, "min", MTD_MATH_MIN_D);
        } else if (opKind == OP_MAX) {
            code.invokestatic(CD_MATH, "max", MTD_MATH_MAX_D);
        } else {
            throw new IllegalArgumentException("Unknown opKind: " + opKind);
        }
    }

    private static void emitUnalignedGetDouble(CodeBuilder code) {
        code.invokevirtual(CD_UNSAFE, "getLongUnaligned", MTD_UNSAFE_GET_LONG_UNALIGNED);
        code.invokestatic(CD_DOUBLE_WRAPPER, "longBitsToDouble", MTD_LONG_BITS_TO_DOUBLE);
    }

    private static void emitUnalignedPutDouble(CodeBuilder code) {
        code.invokestatic(CD_DOUBLE_WRAPPER, "doubleToRawLongBits", MTD_DOUBLE_TO_RAW_LONG_BITS);
        code.invokevirtual(CD_UNSAFE, "putLongUnaligned", MTD_UNSAFE_PUT_LONG_UNALIGNED);
    }

    private static void emitLoad(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int outSlot,
                                 MethodTypeDesc vsDesc, MethodTypeDesc samDesc) {
        code.lload(addrSlot);
        code.lload(offsetSlot);
        code.ladd();
        code.lstore(ptrTmpSlot);
        code.ldc(CD_PAYLOAD);
        VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_DOUBLE, "load");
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
        VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_DOUBLE, "store");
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
        VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_DOUBLE, "binaryOp");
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
        VectorSupportAbi.emitLaneType(code, VectorSupportAbi.LANE_DOUBLE, "ternaryOp");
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
                code.newarray(TypeKind.DOUBLE);
                code.astore(4);
                for (int i = 0; i < LANES; i++) {
                    code.aload(4);
                    code.loadConstant(i);
                    code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                    code.aload(0);
                    code.lload(1);
                    code.loadConstant((long) i * Double.BYTES);
                    code.ladd();
                    code.invokevirtual(CD_UNSAFE, "getDouble", MethodTypeDesc.of(CD_DOUBLE, CD_OBJECT, CD_LONG));
                    code.dastore();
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
                code.loadConstant((long) Double.BYTES);
                code.lmul();
                code.ladd();
                code.aload(4);
                code.iload(5);
                code.daload();
                code.invokevirtual(CD_UNSAFE, "putDouble", MethodTypeDesc.of(CD_VOID, CD_OBJECT, CD_LONG, CD_DOUBLE));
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
                code.newarray(TypeKind.DOUBLE);
                code.astore(6);
                for (int i = 0; i < LANES; i++) {
                    code.aload(6);
                    code.loadConstant(i);
                    code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                    code.aconst_null();
                    code.lload(4);
                    code.loadConstant((long) i * Double.BYTES);
                    code.ladd();
                    emitUnalignedGetDouble(code);
                    code.dastore();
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
                code.iconst_3();
                code.lshl();
                code.ladd();
                code.aload(4);
                code.iload(5);
                code.daload();
                emitUnalignedPutDouble(code);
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
                code.newarray(TypeKind.DOUBLE);
                code.astore(5);
                for (int i = 0; i < LANES; i++) {
                    code.aload(5);
                    code.loadConstant(i);
                    code.aload(3);
                    code.loadConstant(i);
                    code.daload();
                    code.aload(4);
                    code.loadConstant(i);
                    code.daload();
                    emitBinaryScalarOp(code, opKind);
                    code.dastore();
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
                code.newarray(TypeKind.DOUBLE);
                code.astore(7);
                for (int i = 0; i < LANES; i++) {
                    code.aload(7);
                    code.loadConstant(i);
                    code.aload(4);
                    code.loadConstant(i);
                    code.daload();
                    code.aload(5);
                    code.loadConstant(i);
                    code.daload();
                    code.aload(6);
                    code.loadConstant(i);
                    code.daload();
                    code.invokestatic(CD_MATH, "fma", MTD_MATH_FMA_D);
                    code.dastore();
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
                code.dconst_0();
                code.dstore(3);
                for (int i = 0; i < LANES; i++) {
                    code.dload(3);
                    code.aload(2);
                    code.loadConstant(i);
                    code.daload();
                    code.dadd();
                    code.dstore(3);
                }
                code.dload(3);
                code.invokestatic(CD_DOUBLE_WRAPPER, "doubleToRawLongBits", MTD_DOUBLE_TO_RAW_LONG_BITS);
                code.lreturn();
            });
        });
    }

    private static void addMinMaxReduceImpl(ClassBuilder cb, String name, MethodTypeDesc samDesc, boolean isMin) {
        cb.withMethod(name, samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(0);
                code.checkcast(CD_PAYLOAD);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(2);
                code.loadConstant(isMin ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY);
                code.dstore(3);
                for (int i = 0; i < LANES; i++) {
                    code.dload(3);
                    code.aload(2);
                    code.loadConstant(i);
                    code.daload();
                    code.invokestatic(CD_MATH, isMin ? "min" : "max", isMin ? MTD_MATH_MIN_D : MTD_MATH_MAX_D);
                    code.dstore(3);
                }
                code.dload(3);
                code.invokestatic(CD_DOUBLE_WRAPPER, "doubleToRawLongBits", MTD_DOUBLE_TO_RAW_LONG_BITS);
                code.lreturn();
            });
        });
    }

    private static void addBroadcastImpl(ClassBuilder cb, MethodTypeDesc samDesc) {
        cb.withMethod("broadcastImpl", samDesc, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.lload(0);
                code.invokestatic(CD_DOUBLE_WRAPPER, "longBitsToDouble", MTD_LONG_BITS_TO_DOUBLE);
                code.dstore(3);
                code.loadConstant(LANES);
                code.newarray(TypeKind.DOUBLE);
                code.astore(5);
                for (int i = 0; i < LANES; i++) {
                    code.aload(5);
                    code.loadConstant(i);
                    code.dload(3);
                    code.dastore();
                }
                code.new_(CD_PAYLOAD);
                code.dup();
                code.aload(5);
                code.invokespecial(CD_PAYLOAD, "<init>", MTD_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }


    private static void addUnaryF64Impl(ClassBuilder cb, String name, boolean sqrt) {
        MethodTypeDesc mtd = MethodTypeDesc.of(CD_OBJECT, CD_OBJECT);
        cb.withMethod(name, mtd, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
            annotateForceInline(mb);
            mb.withCode(code -> {
                code.aload(0);
                code.checkcast(CD_PAYLOAD);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(1);
                code.loadConstant(LANES);
                code.newarray(TypeKind.DOUBLE);
                code.astore(2);
                for (int i = 0; i < LANES; i++) {
                    code.aload(2);
                    code.loadConstant(i);
                    code.aload(1);
                    code.loadConstant(i);
                    code.daload();
                    if (sqrt) {
                        code.invokestatic(CD_MATH, "sqrt", MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_double, java.lang.constant.ConstantDescs.CD_double));
                    } else {
                        code.invokestatic(CD_MATH, "abs", MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_double, java.lang.constant.ConstantDescs.CD_double));
                    }
                    code.dastore();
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
                    code.aload(4); code.loadConstant(i); code.daload();
                    code.aload(5); code.loadConstant(i); code.daload();
                    code.dcmpl();
                    code.ifeq(isTrue);
                    code.goto_(isFalse);

                    code.labelBinding(checkNe);
                    code.iload(0);
                    code.loadConstant(4);
                    code.if_icmpne(checkLt);
                    code.aload(4); code.loadConstant(i); code.daload();
                    code.aload(5); code.loadConstant(i); code.daload();
                    code.dcmpl();
                    code.ifne(isTrue);
                    code.goto_(isFalse);

                    code.labelBinding(checkLt);
                    code.iload(0);
                    code.loadConstant(3);
                    code.if_icmpne(checkLe);
                    code.aload(4); code.loadConstant(i); code.daload();
                    code.aload(5); code.loadConstant(i); code.daload();
                    code.dcmpg();
                    code.iflt(isTrue);
                    code.goto_(isFalse);

                    code.labelBinding(checkLe);
                    code.iload(0);
                    code.loadConstant(5);
                    code.if_icmpne(checkGt);
                    code.aload(4); code.loadConstant(i); code.daload();
                    code.aload(5); code.loadConstant(i); code.daload();
                    code.dcmpg();
                    code.ifle(isTrue);
                    code.goto_(isFalse);

                    code.labelBinding(checkGt);
                    code.iload(0);
                    code.loadConstant(1);
                    code.if_icmpne(checkGe);
                    code.aload(4); code.loadConstant(i); code.daload();
                    code.aload(5); code.loadConstant(i); code.daload();
                    code.dcmpl();
                    code.ifgt(isTrue);
                    code.goto_(isFalse);

                    code.labelBinding(checkGe);
                    code.iload(0);
                    code.loadConstant(7);
                    code.if_icmpne(isFalse);
                    code.aload(4); code.loadConstant(i); code.daload();
                    code.aload(5); code.loadConstant(i); code.daload();
                    code.dcmpl();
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
                code.newarray(TypeKind.DOUBLE);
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
                    code.daload();
                    code.goto_(done);
                    code.labelBinding(pickFalse);
                    code.aload(3);
                    code.loadConstant(i);
                    code.daload();
                    code.labelBinding(done);
                    code.dastore();
                }
                code.new_(CD_PAYLOAD);
                code.dup();
                code.aload(6);
                code.invokespecial(CD_PAYLOAD, "<init>", MTD_PAYLOAD_CTOR);
                code.areturn();
            });
        });
    }

    private static void addLoadStridedF64Impl(ClassBuilder cb) {
        cb.withMethod("loadStridedF64", MethodTypeDesc.of(CD_OBJECT, CD_LONG, CD_LONG, CD_LONG),
                ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
                    annotateForceInline(mb);
                    mb.withCode(code -> {
                        code.lload(0);
                        code.lload(2);
                        code.ladd();
                        code.lstore(6);
                        code.loadConstant(LANES);
                        code.newarray(TypeKind.DOUBLE);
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
                            emitUnalignedGetDouble(code);
                            code.dastore();
                        }
                        code.new_(CD_PAYLOAD);
                        code.dup();
                        code.aload(8);
                        code.invokespecial(CD_PAYLOAD, "<init>", MTD_PAYLOAD_CTOR);
                        code.areturn();
                    });
                });
    }

    private static void addStoreStridedF64Impl(ClassBuilder cb) {
        cb.withMethod("storeStridedF64", MethodTypeDesc.of(CD_VOID, CD_LONG, CD_LONG, CD_LONG, CD_OBJECT),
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
                            code.daload();
                            emitUnalignedPutDouble(code);
                        }
                        code.return_(TypeKind.VOID);
                    });
                });
    }

    private static void addGatherF64Impl(ClassBuilder cb) {
        MethodTypeDesc mtdGetInt = MethodTypeDesc.of(CD_INT, CD_OBJECT, CD_LONG);
        cb.withMethod("gatherF64", MethodTypeDesc.of(CD_OBJECT, CD_LONG, CD_LONG, CD_LONG),
                ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, mb -> {
                    annotateForceInline(mb);
                    mb.withCode(code -> {
                        code.lload(2);
                        code.lload(4);
                        code.ladd();
                        code.lstore(6);
                        code.loadConstant(LANES);
                        code.newarray(TypeKind.DOUBLE);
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
                            code.invokevirtual(CD_UNSAFE, "getIntUnaligned", mtdGetInt);
                            code.i2l();
                            code.ldc(8L);
                            code.lmul();
                            code.ladd();
                            emitUnalignedGetDouble(code);
                            code.dastore();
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
