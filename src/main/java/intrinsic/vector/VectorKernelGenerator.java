package intrinsic.vector;

import java.lang.classfile.Annotation;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.TypeKind;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Objects;

public final class VectorKernelGenerator {
    
    private static final ClassDesc CD_OBJECT = ConstantDescs.CD_Object;
    private static final ClassDesc CD_INT = ConstantDescs.CD_int;
    private static final ClassDesc CD_LONG = ConstantDescs.CD_long;
    private static final ClassDesc CD_FLOAT = ConstantDescs.CD_float;
    private static final ClassDesc CD_DOUBLE = ConstantDescs.CD_double;
    private static final ClassDesc CD_VOID = ConstantDescs.CD_void;
    private static final ClassDesc CD_FLOAT_WRAPPER = ClassDesc.of("java.lang.Float");
    private static final ClassDesc CD_DOUBLE_WRAPPER = ClassDesc.of("java.lang.Double");
    private static final ClassDesc CD_MATH = ClassDesc.of("java.lang.Math");
    private static final ClassDesc CD_UNSAFE = ClassDesc.of("jdk.internal.misc.Unsafe");
    private static final ClassDesc CD_PUBLIC_UNSAFE = ClassDesc.of("intrinsic.internal.misc.Unsafe");
    private static final ClassDesc CD_FORCE_INLINE = ClassDesc.of("jdk.internal.vm.annotation.ForceInline");
    private static final MethodTypeDesc MTD_GET_BYTE = MethodTypeDesc.of(ConstantDescs.CD_byte, CD_OBJECT, CD_LONG);
    private static final MethodTypeDesc MTD_GET_SHORT_UNALIGNED = MethodTypeDesc.of(ConstantDescs.CD_short, CD_OBJECT, CD_LONG);
    private static final MethodTypeDesc MTD_PUT_SHORT_UNALIGNED = MethodTypeDesc.of(CD_VOID, CD_OBJECT, CD_LONG, ConstantDescs.CD_short);
    private static final MethodTypeDesc MTD_GET_INT_UNALIGNED = MethodTypeDesc.of(CD_INT, CD_OBJECT, CD_LONG);
    private static final MethodTypeDesc MTD_PUT_INT_UNALIGNED = MethodTypeDesc.of(CD_VOID, CD_OBJECT, CD_LONG, CD_INT);
    private static final MethodTypeDesc MTD_GET_LONG_UNALIGNED = MethodTypeDesc.of(CD_LONG, CD_OBJECT, CD_LONG);
    private static final MethodTypeDesc MTD_PUT_LONG_UNALIGNED = MethodTypeDesc.of(CD_VOID, CD_OBJECT, CD_LONG, CD_LONG);
    private static final MethodTypeDesc MTD_INT_BITS_TO_FLOAT = MethodTypeDesc.of(CD_FLOAT, CD_INT);
    private static final MethodTypeDesc MTD_FLOAT_TO_RAW_INT_BITS = MethodTypeDesc.of(CD_INT, CD_FLOAT);
    private static final MethodTypeDesc MTD_LONG_BITS_TO_DOUBLE = MethodTypeDesc.of(CD_DOUBLE, CD_LONG);
    private static final MethodTypeDesc MTD_DOUBLE_TO_RAW_LONG_BITS = MethodTypeDesc.of(CD_LONG, CD_DOUBLE);
    private static final MethodTypeDesc MTD_MATH_MIN_I = MethodTypeDesc.of(CD_INT, CD_INT, CD_INT);
    private static final MethodTypeDesc MTD_MATH_MAX_I = MethodTypeDesc.of(CD_INT, CD_INT, CD_INT);
    private static final MethodTypeDesc MTD_MATH_MIN_F = MethodTypeDesc.of(CD_FLOAT, CD_FLOAT, CD_FLOAT);
    private static final MethodTypeDesc MTD_MATH_MAX_F = MethodTypeDesc.of(CD_FLOAT, CD_FLOAT, CD_FLOAT);
    private static final MethodTypeDesc MTD_MATH_FMA_F = MethodTypeDesc.of(CD_FLOAT, CD_FLOAT, CD_FLOAT, CD_FLOAT);
    private static final MethodTypeDesc MTD_MATH_MIN_D = MethodTypeDesc.of(CD_DOUBLE, CD_DOUBLE, CD_DOUBLE);
    private static final MethodTypeDesc MTD_MATH_MAX_D = MethodTypeDesc.of(CD_DOUBLE, CD_DOUBLE, CD_DOUBLE);
    private static final MethodTypeDesc MTD_MATH_FMA_D = MethodTypeDesc.of(CD_DOUBLE, CD_DOUBLE, CD_DOUBLE, CD_DOUBLE);

    public enum ElementType {
        I8(1, true, true),
        U8(1, false, true),
        I16(2, true, true),
        U16(2, false, true),
        I32(4, true, true),
        F32(4, true, false),
        F64(8, true, false),
        I64(8, true, true);

        public final int byteSize;
        public final boolean signed;
        public final boolean integer;

        ElementType(int byteSize, boolean signed, boolean integer) {
            this.byteSize = byteSize;
            this.signed = signed;
            this.integer = integer;
        }
    }

    public enum KernelKind {
        DOT_PRODUCT,
        DOT_F32,
        DOT_I16_I16,
        DOT_U16_U16,
        DOT_U16_I16,
        REDUCE_SUM,
        SUM_I16,
        SUM_U16,
        REDUCE_MIN_F32,
        REDUCE_MAX_F32,
        REDUCE_MIN_I32,
        REDUCE_MAX_I32,
        BINARY_I16,
        BINARY_ADD,
        BINARY_SUB,
        BINARY_MUL,
        BINARY_DIV,
        BINARY_MIN,
        BINARY_MAX,
        BINARY_AND,
        BINARY_OR,
        BINARY_XOR,
        TERNARY_FMA,
        AXPY_F32,
        AXPY_F64,
        SCALE_F32,
        SCALE_F64
    }

    public static final int DEFAULT_STRIP_SIZE = 4096;
    private static final int CACHED_L1D_BYTES = resolveL1dBytes();

    private static int resolveL1dBytes() {
        try {
            ClassLoader cl = VectorKernelGenerator.class.getClassLoader();
            Class<?> profileClass = null;
            if (cl != null) {
                try {
                    profileClass = Class.forName("intrinsic.eval.ProfitabilityModel$HardwareProfile", false, cl);
                } catch (Throwable ignored) {
                    profileClass = null;
                }
            }
            if (profileClass == null) {
                ClassLoader system = ClassLoader.getSystemClassLoader();
                if (system != null) {
                    try {
                        profileClass = Class.forName("intrinsic.eval.ProfitabilityModel$HardwareProfile", false, system);
                    } catch (Throwable ignored) {
                        profileClass = null;
                    }
                }
            }
            if (profileClass == null) {
                return 0;
            }
            Object profile = profileClass.getField("DEFAULT_PROFILE").get(null);
            Object value = profileClass.getMethod("l1Bytes").invoke(profile);
            if (value instanceof Integer) {
                return (Integer) value;
            }
            return 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public static int stripSizeFor(ElementType elemType, int activeBuffers) {
        int l1d = CACHED_L1D_BYTES;
        if (l1d <= 0) {
            return DEFAULT_STRIP_SIZE;
        }
        int buffers = Math.max(1, activeBuffers);
        int bytes = Math.max(1, elemType.byteSize);
        int targetBytes = (l1d * 3) / 4;
        int elems = targetBytes / (buffers * bytes);
        int aligned = (elems / 64) * 64;
        if (aligned < 1024) {
            aligned = 1024;
        }
        if (aligned > 16384) {
            aligned = 16384;
        }
        return aligned;
    }

    private static Class<?> forNameWithFallback(String className) throws ClassNotFoundException {
        ClassLoader cl = VectorKernelGenerator.class.getClassLoader();
        if (cl != null) {
            try {
                return Class.forName(className, false, cl);
            } catch (Throwable ignored) {
            }
        }
        ClassLoader system = ClassLoader.getSystemClassLoader();
        if (system != null) {
            try {
                return Class.forName(className, false, system);
            } catch (Throwable ignored) {
            }
        }
        return Class.forName(className);
    }

    private static int recommendedUnroll(KernelKind kind, ElementType inputAType, int vectorWidth, int requestedUnroll, boolean hasAliasGuard) {
        try {
            Class<?> pm = forNameWithFallback("intrinsic.eval.ProfitabilityModel");
            @SuppressWarnings({"rawtypes", "unchecked"})
            Class<? extends Enum> elemEnum = (Class<? extends Enum>) forNameWithFallback("intrinsic.eval.ProfitabilityModel$ElementClass");
            @SuppressWarnings({"rawtypes", "unchecked"})
            Class<? extends Enum> opEnum = (Class<? extends Enum>) forNameWithFallback("intrinsic.eval.ProfitabilityModel$OpClass");
            Class<?> specClass = forNameWithFallback("intrinsic.eval.ProfitabilityModel$VectorKernelSpec");
            Object elem = Enum.valueOf(elemEnum, toEvalElementName(inputAType));
            Object op = Enum.valueOf(opEnum, toEvalOpClassName(kind));
            // vectorWidth is passed as lane count by all Intrinsic* callers
            int lanes = Math.max(1, vectorWidth);
            int bytesMoved = bytesMovedPerElem(kind, inputAType);
            int ops = opsPerElem(kind);
            int liveIn = liveInputVecs(kind);
            int liveConst = liveConstVecs(kind);
            boolean reduction = isReductionKind(kind);
            Object spec = specClass.getConstructor(
                    elemEnum, opEnum, int.class, int.class, int.class, int.class, int.class, int.class, boolean.class, boolean.class, int.class)
                    .newInstance(elem, op, lanes, requestedUnroll, Math.max(1, ops), Math.max(1, bytesMoved), liveIn, liveConst, hasAliasGuard, reduction, -1);
            Object estimate = pm.getMethod("evaluateVectorKernel", specClass).invoke(null, spec);
            int rec = (int) estimate.getClass().getMethod("recommendedUnroll").invoke(estimate);
            double ai = (double) estimate.getClass().getMethod("arithmeticIntensity").invoke(estimate);
            if ("STREAMING_ALU".equals(op.toString()) && ai < 0.15 && rec > 2) {
                rec = 2;
            }
            if (rec < 1) rec = 1;
            if (rec > requestedUnroll) rec = requestedUnroll;
            return rec;
        } catch (Throwable ignored) {
            return requestedUnroll;
        }
    }

    private static String toEvalElementName(ElementType type) {
        if (type == ElementType.I8) return "I8";
        if (type == ElementType.U8) return "U8";
        if (type == ElementType.I16) return "I16";
        if (type == ElementType.U16) return "U16";
        if (type == ElementType.I32) return "I32";
        if (type == ElementType.I64) return "I64";
        if (type == ElementType.F32) return "F32";
        return "F64";
    }

    private static String toEvalOpClassName(KernelKind kind) {
        if (kind == KernelKind.DOT_PRODUCT) return "REDUCTION_ADD_DOT";
        if (kind == KernelKind.DOT_F32) return "REDUCTION_ADD_DOT";
        if (kind == KernelKind.DOT_I16_I16) return "WIDENING_DOT";
        if (kind == KernelKind.DOT_U16_U16) return "WIDENING_DOT";
        if (kind == KernelKind.DOT_U16_I16) return "WIDENING_DOT";
        if (kind == KernelKind.REDUCE_SUM) return "REDUCTION_ADD_DOT";
        if (kind == KernelKind.SUM_I16) return "REDUCTION_ADD_DOT";
        if (kind == KernelKind.SUM_U16) return "REDUCTION_ADD_DOT";
        if (kind == KernelKind.REDUCE_MIN_F32) return "REDUCTION_MIN_MAX";
        if (kind == KernelKind.REDUCE_MAX_F32) return "REDUCTION_MIN_MAX";
        if (kind == KernelKind.REDUCE_MIN_I32) return "REDUCTION_MIN_MAX";
        if (kind == KernelKind.REDUCE_MAX_I32) return "REDUCTION_MIN_MAX";
        if (kind == KernelKind.TERNARY_FMA) return "FMA_TERNARY";
        if (kind == KernelKind.AXPY_F32) return "FMA_TERNARY";
        if (kind == KernelKind.AXPY_F64) return "FMA_TERNARY";
        if (kind == KernelKind.SCALE_F32) return "STREAMING_ALU";
        if (kind == KernelKind.SCALE_F64) return "STREAMING_ALU";
        return "STREAMING_ALU";
    }

    private static boolean isReductionKind(KernelKind kind) {
        if (kind == KernelKind.DOT_PRODUCT) return true;
        if (kind == KernelKind.DOT_F32) return true;
        if (kind == KernelKind.DOT_I16_I16) return true;
        if (kind == KernelKind.DOT_U16_U16) return true;
        if (kind == KernelKind.DOT_U16_I16) return true;
        if (kind == KernelKind.REDUCE_SUM) return true;
        if (kind == KernelKind.SUM_I16) return true;
        if (kind == KernelKind.SUM_U16) return true;
        if (kind == KernelKind.REDUCE_MIN_F32) return true;
        if (kind == KernelKind.REDUCE_MAX_F32) return true;
        if (kind == KernelKind.REDUCE_MIN_I32) return true;
        if (kind == KernelKind.REDUCE_MAX_I32) return true;
        return false;
    }

    private static int opsPerElem(KernelKind kind) {
        if (kind == KernelKind.DOT_PRODUCT || kind == KernelKind.DOT_F32
                || kind == KernelKind.DOT_I16_I16 || kind == KernelKind.DOT_U16_U16 || kind == KernelKind.DOT_U16_I16
                || kind == KernelKind.TERNARY_FMA || kind == KernelKind.AXPY_F32 || kind == KernelKind.AXPY_F64) {
            return 2;
        }
        return 1;
    }

    private static int bytesMovedPerElem(KernelKind kind, ElementType inputAType) {
        int s = Math.max(1, inputAType.byteSize);
        if (kind == KernelKind.DOT_PRODUCT || kind == KernelKind.DOT_F32
                || kind == KernelKind.DOT_I16_I16 || kind == KernelKind.DOT_U16_U16 || kind == KernelKind.DOT_U16_I16) {
            return s + s;
        }
        if (kind == KernelKind.REDUCE_SUM || kind == KernelKind.SUM_I16 || kind == KernelKind.SUM_U16
                || kind == KernelKind.REDUCE_MIN_F32 || kind == KernelKind.REDUCE_MAX_F32
                || kind == KernelKind.REDUCE_MIN_I32 || kind == KernelKind.REDUCE_MAX_I32) {
            return s;
        }
        if (kind == KernelKind.TERNARY_FMA) {
            return s * 4;
        }
        if (kind == KernelKind.AXPY_F32 || kind == KernelKind.AXPY_F64) {
            return s * 3;
        }
        if (kind == KernelKind.SCALE_F32 || kind == KernelKind.SCALE_F64) {
            return s * 2;
        }
        return s * 3;
    }

    private static int liveInputVecs(KernelKind kind) {
        if (kind == KernelKind.TERNARY_FMA) return 3;
        if (kind == KernelKind.AXPY_F32 || kind == KernelKind.AXPY_F64) return 2;
        if (kind == KernelKind.SCALE_F32 || kind == KernelKind.SCALE_F64) return 1;
        if (kind == KernelKind.REDUCE_SUM || kind == KernelKind.SUM_I16 || kind == KernelKind.SUM_U16
                || kind == KernelKind.REDUCE_MIN_F32 || kind == KernelKind.REDUCE_MAX_F32
                || kind == KernelKind.REDUCE_MIN_I32 || kind == KernelKind.REDUCE_MAX_I32) {
            return 1;
        }
        return 2;
    }

    private static int liveConstVecs(KernelKind kind) {
        if (kind == KernelKind.SCALE_F32 || kind == KernelKind.SCALE_F64) return 1;
        return 0;
    }


    public static final int EXPR_ADD = 1;
    public static final int EXPR_SUB = 2;
    public static final int EXPR_MUL = 3;
    public static final int EXPR_DIV = 4;
    public static final int EXPR_AND = 5;
    public static final int EXPR_OR = 6;
    public static final int EXPR_XOR = 7;
    public static final int EXPR_FMA = 8;
    public static final int EXPR_SQRT = 9;
    public static final int EXPR_ABS = 10;
    public static final int EXPR_MIN = 11;
    public static final int EXPR_MAX = 12;

    public static final int REDUCE_NONE = 0;
    public static final int REDUCE_SUM = 1;
    public static final int REDUCE_MIN = 2;
    public static final int REDUCE_MAX = 3;

    public static final int SCALAR_F32_PARAM = 1;
    public static final int SCALAR_F64_PARAM = 2;
    public static final int SCALAR_I32_PARAM = 3;
    public static final int SCALAR_I64_PARAM = 4;
    public static final int SCALAR_F32_CONST = 5;
    public static final int SCALAR_F64_CONST = 6;
    public static final int SCALAR_I32_CONST = 7;
    public static final int SCALAR_I64_CONST = 8;

    public static final int PT_LONG = 0;
    public static final int PT_INT = 1;
    public static final int PT_FLOAT = 2;
    public static final int PT_DOUBLE = 3;

    public record KernelSpec(
            KernelKind kind,
            int vectorWidth,
            int unrollFactor,
            ElementType inputAType,
            ElementType inputBType,
            ElementType accumulatorType,
            ElementType outputType,
            boolean strided,
            boolean hasBias
    ) {
        public KernelSpec {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(inputAType, "inputAType");
            Objects.requireNonNull(inputBType, "inputBType");
            Objects.requireNonNull(accumulatorType, "accumulatorType");
            Objects.requireNonNull(outputType, "outputType");
            if (vectorWidth <= 0 || (vectorWidth & (vectorWidth - 1)) != 0) {
                throw new IllegalArgumentException("vectorWidth must be a positive power of two: " + vectorWidth);
            }
            if (unrollFactor <= 0 || unrollFactor > 8) {
                throw new IllegalArgumentException("unrollFactor must be in [1, 8]: " + unrollFactor);
            }
        }

        public int mainStep() {
            return vectorWidth * unrollFactor;
        }

        public long vectorBytesA() {
            return (long) vectorWidth * inputAType.byteSize;
        }

        public long vectorBytesB() {
            return (long) vectorWidth * inputBType.byteSize;
        }

        public static KernelSpec dot(ElementType a, ElementType b, int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.DOT_PRODUCT, vectorWidth, recommendedUnroll(KernelKind.DOT_PRODUCT, a, vectorWidth, unrollFactor, false),
                    a, b, ElementType.I32, ElementType.I32, false, false);
        }

        public static KernelSpec dotWithBias(ElementType a, ElementType b, int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.DOT_PRODUCT, vectorWidth, recommendedUnroll(KernelKind.DOT_PRODUCT, a, vectorWidth, unrollFactor, false),
                    a, b, ElementType.I32, ElementType.I32, false, true);
        }

        public static KernelSpec sumI32(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.REDUCE_SUM, vectorWidth, recommendedUnroll(KernelKind.REDUCE_SUM, ElementType.I32, vectorWidth, unrollFactor, false),
                    ElementType.I32, ElementType.I32, ElementType.I32, ElementType.I32, false, false);
        }

        public static KernelSpec binaryI32(KernelKind kind, int vectorWidth, int unrollFactor) {
            if (kind != KernelKind.BINARY_ADD && kind != KernelKind.BINARY_SUB && kind != KernelKind.BINARY_MUL) {
                throw new IllegalArgumentException("Not a binary kernel kind: " + kind);
            }
            return new KernelSpec(kind, vectorWidth, recommendedUnroll(kind, ElementType.I32, vectorWidth, unrollFactor, false),
                    ElementType.I32, ElementType.I32, ElementType.I32, ElementType.I32, false, false);
        }

        public static KernelSpec sumF32(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.REDUCE_SUM, vectorWidth, recommendedUnroll(KernelKind.REDUCE_SUM, ElementType.F32, vectorWidth, unrollFactor, false),
                    ElementType.F32, ElementType.F32, ElementType.F32, ElementType.F32, false, false);
        }

        public static KernelSpec binaryF32(KernelKind kind, int vectorWidth, int unrollFactor) {
            return new KernelSpec(kind, vectorWidth, recommendedUnroll(kind, ElementType.F32, vectorWidth, unrollFactor, false),
                    ElementType.F32, ElementType.F32, ElementType.F32, ElementType.F32, false, false);
        }

        public static KernelSpec fmaF32(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.TERNARY_FMA, vectorWidth, recommendedUnroll(KernelKind.TERNARY_FMA, ElementType.F32, vectorWidth, unrollFactor, false),
                    ElementType.F32, ElementType.F32, ElementType.F32, ElementType.F32, false, false);
        }

        public static KernelSpec dotF32(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.DOT_F32, vectorWidth, recommendedUnroll(KernelKind.DOT_F32, ElementType.F32, vectorWidth, unrollFactor, false),
                    ElementType.F32, ElementType.F32, ElementType.F32, ElementType.F32, false, false);
        }

        public static KernelSpec axpyF32(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.AXPY_F32, vectorWidth, recommendedUnroll(KernelKind.AXPY_F32, ElementType.F32, vectorWidth, unrollFactor, false),
                    ElementType.F32, ElementType.F32, ElementType.F32, ElementType.F32, false, false);
        }

        public static KernelSpec scaleF32(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.SCALE_F32, vectorWidth, recommendedUnroll(KernelKind.SCALE_F32, ElementType.F32, vectorWidth, unrollFactor, false),
                    ElementType.F32, ElementType.F32, ElementType.F32, ElementType.F32, false, false);
        }

        public static KernelSpec reduceMinF32(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.REDUCE_MIN_F32, vectorWidth, recommendedUnroll(KernelKind.REDUCE_MIN_F32, ElementType.F32, vectorWidth, unrollFactor, false),
                    ElementType.F32, ElementType.F32, ElementType.F32, ElementType.F32, false, false);
        }

        public static KernelSpec reduceMaxF32(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.REDUCE_MAX_F32, vectorWidth, recommendedUnroll(KernelKind.REDUCE_MAX_F32, ElementType.F32, vectorWidth, unrollFactor, false),
                    ElementType.F32, ElementType.F32, ElementType.F32, ElementType.F32, false, false);
        }

        public static KernelSpec reduceMinI32(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.REDUCE_MIN_I32, vectorWidth, recommendedUnroll(KernelKind.REDUCE_MIN_I32, ElementType.I32, vectorWidth, unrollFactor, false),
                    ElementType.I32, ElementType.I32, ElementType.I32, ElementType.I32, false, false);
        }

        public static KernelSpec reduceMaxI32(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.REDUCE_MAX_I32, vectorWidth, recommendedUnroll(KernelKind.REDUCE_MAX_I32, ElementType.I32, vectorWidth, unrollFactor, false),
                    ElementType.I32, ElementType.I32, ElementType.I32, ElementType.I32, false, false);
        }

        public static KernelSpec axpyF64(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.AXPY_F64, vectorWidth, recommendedUnroll(KernelKind.AXPY_F64, ElementType.F64, vectorWidth, unrollFactor, false),
                    ElementType.F64, ElementType.F64, ElementType.F64, ElementType.F64, false, false);
        }

        public static KernelSpec scaleF64(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.SCALE_F64, vectorWidth, recommendedUnroll(KernelKind.SCALE_F64, ElementType.F64, vectorWidth, unrollFactor, false),
                    ElementType.F64, ElementType.F64, ElementType.F64, ElementType.F64, false, false);
        }

        public static KernelSpec sumF64(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.REDUCE_SUM, vectorWidth, recommendedUnroll(KernelKind.REDUCE_SUM, ElementType.F64, vectorWidth, unrollFactor, false),
                    ElementType.F64, ElementType.F64, ElementType.F64, ElementType.F64, false, false);
        }

        public static KernelSpec dotF64(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.DOT_PRODUCT, vectorWidth, recommendedUnroll(KernelKind.DOT_PRODUCT, ElementType.F64, vectorWidth, unrollFactor, false),
                    ElementType.F64, ElementType.F64, ElementType.F64, ElementType.F64, false, false);
        }

        public static KernelSpec binaryF64(KernelKind kind, int vectorWidth, int unrollFactor) {
            return new KernelSpec(kind, vectorWidth, recommendedUnroll(kind, ElementType.F64, vectorWidth, unrollFactor, false),
                    ElementType.F64, ElementType.F64, ElementType.F64, ElementType.F64, false, false);
        }

        public static KernelSpec fmaF64(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.TERNARY_FMA, vectorWidth, recommendedUnroll(KernelKind.TERNARY_FMA, ElementType.F64, vectorWidth, unrollFactor, false),
                    ElementType.F64, ElementType.F64, ElementType.F64, ElementType.F64, false, false);
        }

        public static KernelSpec sumI64(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.REDUCE_SUM, vectorWidth, recommendedUnroll(KernelKind.REDUCE_SUM, ElementType.I64, vectorWidth, unrollFactor, false),
                    ElementType.I64, ElementType.I64, ElementType.I64, ElementType.I64, false, false);
        }

        public static KernelSpec binaryI64(KernelKind kind, int vectorWidth, int unrollFactor) {
            if (kind != KernelKind.BINARY_ADD && kind != KernelKind.BINARY_SUB
                    && kind != KernelKind.BINARY_MUL && kind != KernelKind.BINARY_AND
                    && kind != KernelKind.BINARY_OR && kind != KernelKind.BINARY_XOR) {
                throw new IllegalArgumentException("Not a binary I64 kernel kind: " + kind);
            }
            return new KernelSpec(kind, vectorWidth, recommendedUnroll(kind, ElementType.I64, vectorWidth, unrollFactor, false),
                    ElementType.I64, ElementType.I64, ElementType.I64, ElementType.I64, false, false);
        }

        public static KernelSpec dotI16I16(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.DOT_I16_I16, vectorWidth, recommendedUnroll(KernelKind.DOT_I16_I16, ElementType.I16, vectorWidth, unrollFactor, false),
                    ElementType.I16, ElementType.I16, ElementType.I32, ElementType.I32, false, false);
        }

        public static KernelSpec dotU16U16(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.DOT_U16_U16, vectorWidth, recommendedUnroll(KernelKind.DOT_U16_U16, ElementType.U16, vectorWidth, unrollFactor, false),
                    ElementType.U16, ElementType.U16, ElementType.I32, ElementType.I32, false, false);
        }

        public static KernelSpec dotU16I16(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.DOT_U16_I16, vectorWidth, recommendedUnroll(KernelKind.DOT_U16_I16, ElementType.U16, vectorWidth, unrollFactor, false),
                    ElementType.U16, ElementType.I16, ElementType.I32, ElementType.I32, false, false);
        }

        public static KernelSpec dotI16I16WithBias(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.DOT_I16_I16, vectorWidth, recommendedUnroll(KernelKind.DOT_I16_I16, ElementType.I16, vectorWidth, unrollFactor, false),
                    ElementType.I16, ElementType.I16, ElementType.I32, ElementType.I32, false, true);
        }

        public static KernelSpec dotU16I16WithBias(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.DOT_U16_I16, vectorWidth, recommendedUnroll(KernelKind.DOT_U16_I16, ElementType.U16, vectorWidth, unrollFactor, false),
                    ElementType.U16, ElementType.I16, ElementType.I32, ElementType.I32, false, true);
        }

        public static KernelSpec sumI16(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.SUM_I16, vectorWidth, recommendedUnroll(KernelKind.SUM_I16, ElementType.I16, vectorWidth, unrollFactor, false),
                    ElementType.I16, ElementType.I16, ElementType.I32, ElementType.I32, false, false);
        }

        public static KernelSpec sumU16(int vectorWidth, int unrollFactor) {
            return new KernelSpec(KernelKind.SUM_U16, vectorWidth, recommendedUnroll(KernelKind.SUM_U16, ElementType.U16, vectorWidth, unrollFactor, false),
                    ElementType.U16, ElementType.U16, ElementType.I32, ElementType.I32, false, false);
        }

        public static KernelSpec binaryI16(KernelKind kind, int vectorWidth, int unrollFactor) {
            if (kind != KernelKind.BINARY_ADD && kind != KernelKind.BINARY_SUB
                    && kind != KernelKind.BINARY_MUL && kind != KernelKind.BINARY_AND
                    && kind != KernelKind.BINARY_OR && kind != KernelKind.BINARY_XOR) {
                throw new IllegalArgumentException("Not a binary I16 kernel kind: " + kind);
            }
            return new KernelSpec(kind, vectorWidth, recommendedUnroll(kind, ElementType.I16, vectorWidth, unrollFactor, false),
                    ElementType.I16, ElementType.I16, ElementType.I16, ElementType.I16, false, false);
        }
    }

    @FunctionalInterface
    public interface Requantizer {
        int apply(int accumulator);
    }

    public interface IntrinsicEmitter {
        void emitUnsafeRef(CodeBuilder code);

        void emitLoadI32Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot);

        void emitLoadWidenedToI32(CodeBuilder code, ElementType srcType, int addrSlot, int offsetSlot,
                                  int ptrTmpSlot, int outVecSlot);

        void emitStoreI32Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int valueVecSlot);

        void emitAddI32Vec(CodeBuilder code, int aSlot, int bSlot, int outSlot);

        void emitBinaryI32Vec(CodeBuilder code, KernelKind kind, int aSlot, int bSlot, int outSlot);

        void emitMulAccI32Vec(CodeBuilder code, int aSlot, int bSlot, int accSlot, int tmpVecSlot);

        void emitHorizontalSumToI32(CodeBuilder code, int vecSlot, int scalarAccSlot);

        default void emitMinI32Vec(CodeBuilder code, int aSlot, int bSlot, int outSlot) {
            throw new UnsupportedOperationException("I32 min not supported by this emitter");
        }

        default void emitMaxI32Vec(CodeBuilder code, int aSlot, int bSlot, int outSlot) {
            throw new UnsupportedOperationException("I32 max not supported by this emitter");
        }

        default void emitHorizontalMinToI32(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            throw new UnsupportedOperationException("I32 horizontal min not supported by this emitter");
        }

        default void emitHorizontalMaxToI32(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            throw new UnsupportedOperationException("I32 horizontal max not supported by this emitter");
        }

        default void emitLoadF32Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot) {
            throw new UnsupportedOperationException("F32 load not supported by this emitter");
        }

        default void emitStoreF32Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int valueVecSlot) {
            throw new UnsupportedOperationException("F32 store not supported by this emitter");
        }

        default void emitLoadF32VecHeap(CodeBuilder code, int baseObjSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot) {
            throw new UnsupportedOperationException("F32 heap load not supported by this emitter");
        }

        default void emitStoreF32VecHeap(CodeBuilder code, int baseObjSlot, int offsetSlot, int ptrTmpSlot, int valueVecSlot) {
            throw new UnsupportedOperationException("F32 heap store not supported by this emitter");
        }

        default void emitLoadF64VecHeap(CodeBuilder code, int baseObjSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot) {
            throw new UnsupportedOperationException("F64 heap load not supported by this emitter");
        }

        default void emitStoreF64VecHeap(CodeBuilder code, int baseObjSlot, int offsetSlot, int ptrTmpSlot, int valueVecSlot) {
            throw new UnsupportedOperationException("F64 heap store not supported by this emitter");
        }

        default void emitLoadI32VecHeap(CodeBuilder code, int baseObjSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot) {
            throw new UnsupportedOperationException("I32 heap load not supported by this emitter");
        }

        default void emitStoreI32VecHeap(CodeBuilder code, int baseObjSlot, int offsetSlot, int ptrTmpSlot, int valueVecSlot) {
            throw new UnsupportedOperationException("I32 heap store not supported by this emitter");
        }

        default void emitLoadI64VecHeap(CodeBuilder code, int baseObjSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot) {
            throw new UnsupportedOperationException("I64 heap load not supported by this emitter");
        }

        default void emitStoreI64VecHeap(CodeBuilder code, int baseObjSlot, int offsetSlot, int ptrTmpSlot, int valueVecSlot) {
            throw new UnsupportedOperationException("I64 heap store not supported by this emitter");
        }

        default void emitAddF32Vec(CodeBuilder code, int aSlot, int bSlot, int outSlot) {
            throw new UnsupportedOperationException("F32 add not supported by this emitter");
        }

        default void emitBinaryF32Vec(CodeBuilder code, KernelKind kind, int aSlot, int bSlot, int outSlot) {
            throw new UnsupportedOperationException("F32 binary op not supported by this emitter: " + kind);
        }

        default void emitTernaryFmaF32Vec(CodeBuilder code, int aSlot, int bSlot, int cSlot, int outSlot) {
            throw new UnsupportedOperationException("F32 FMA not supported by this emitter");
        }

        default void emitHorizontalSumToF32(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            throw new UnsupportedOperationException("F32 horizontal sum not supported by this emitter");
        }

        default void emitBroadcastF32Vec(CodeBuilder code, int scalarSlot, int outVecSlot) {
            throw new UnsupportedOperationException("F32 broadcast not supported by this emitter");
        }

        default void emitMulAccF32Vec(CodeBuilder code, int aSlot, int bSlot, int accSlot, int tmpVecSlot) {
            emitBinaryF32Vec(code, KernelKind.BINARY_MUL, aSlot, bSlot, tmpVecSlot);
            emitAddF32Vec(code, accSlot, tmpVecSlot, accSlot);
        }

        default void emitMinF32Vec(CodeBuilder code, int aSlot, int bSlot, int outSlot) {
            emitBinaryF32Vec(code, KernelKind.BINARY_MIN, aSlot, bSlot, outSlot);
        }

        default void emitMaxF32Vec(CodeBuilder code, int aSlot, int bSlot, int outSlot) {
            emitBinaryF32Vec(code, KernelKind.BINARY_MAX, aSlot, bSlot, outSlot);
        }

        default void emitHorizontalMinToF32(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            throw new UnsupportedOperationException("F32 horizontal min not supported by this emitter");
        }

        default void emitHorizontalMaxToF32(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            throw new UnsupportedOperationException("F32 horizontal max not supported by this emitter");
        }

        default void emitLoadF64Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot) {
            throw new UnsupportedOperationException("F64 load not supported by this emitter");
        }

        default void emitStoreF64Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int valueVecSlot) {
            throw new UnsupportedOperationException("F64 store not supported by this emitter");
        }

        default void emitAddF64Vec(CodeBuilder code, int aSlot, int bSlot, int outSlot) {
            throw new UnsupportedOperationException("F64 add not supported by this emitter");
        }

        default void emitBinaryF64Vec(CodeBuilder code, KernelKind kind, int aSlot, int bSlot, int outSlot) {
            throw new UnsupportedOperationException("F64 binary op not supported by this emitter: " + kind);
        }

        default void emitTernaryFmaF64Vec(CodeBuilder code, int aSlot, int bSlot, int cSlot, int outSlot) {
            throw new UnsupportedOperationException("F64 FMA not supported by this emitter");
        }

        default void emitMulAccF64Vec(CodeBuilder code, int aSlot, int bSlot, int accSlot, int tmpVecSlot) {
            emitBinaryF64Vec(code, KernelKind.BINARY_MUL, aSlot, bSlot, tmpVecSlot);
            emitAddF64Vec(code, accSlot, tmpVecSlot, accSlot);
        }

        default void emitHorizontalSumToF64(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            throw new UnsupportedOperationException("F64 horizontal sum not supported by this emitter");
        }

        default void emitHorizontalMinToF64(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            throw new UnsupportedOperationException("F64 horizontal min not supported by this emitter");
        }

        default void emitHorizontalMaxToF64(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            throw new UnsupportedOperationException("F64 horizontal max not supported by this emitter");
        }

        default void emitBroadcastF64Vec(CodeBuilder code, int scalarSlot, int outVecSlot) {
            throw new UnsupportedOperationException("F64 broadcast not supported by this emitter");
        }

        default void emitBroadcastI32Vec(CodeBuilder code, int scalarSlot, int outVecSlot) {
            throw new UnsupportedOperationException("I32 broadcast not supported by this emitter");
        }

        default void emitBroadcastI64Vec(CodeBuilder code, int scalarSlot, int outVecSlot) {
            throw new UnsupportedOperationException("I64 broadcast not supported by this emitter");
        }

        default void emitSqrtF32Vec(CodeBuilder code, int srcSlot, int outSlot) {
            throw new UnsupportedOperationException("F32 sqrt not supported by this emitter");
        }

        default void emitAbsF32Vec(CodeBuilder code, int srcSlot, int outSlot) {
            throw new UnsupportedOperationException("F32 abs not supported by this emitter");
        }

        default void emitSqrtF64Vec(CodeBuilder code, int srcSlot, int outSlot) {
            throw new UnsupportedOperationException("F64 sqrt not supported by this emitter");
        }

        default void emitAbsF64Vec(CodeBuilder code, int srcSlot, int outSlot) {
            throw new UnsupportedOperationException("F64 abs not supported by this emitter");
        }

        default boolean hasCompareBlend() {
            return false;
        }

        default void emitCompareF32Vec(CodeBuilder code, int predTag, int aSlot, int bSlot, int maskOutSlot) {
            throw new UnsupportedOperationException("F32 compare not supported by this emitter");
        }

        default void emitBlendF32Vec(CodeBuilder code, int falseVecSlot, int trueVecSlot, int maskSlot, int outSlot) {
            throw new UnsupportedOperationException("F32 blend not supported by this emitter");
        }

        default void emitCompareF64Vec(CodeBuilder code, int predTag, int aSlot, int bSlot, int maskOutSlot) {
            throw new UnsupportedOperationException("F64 compare not supported by this emitter");
        }

        default void emitBlendF64Vec(CodeBuilder code, int falseVecSlot, int trueVecSlot, int maskSlot, int outSlot) {
            throw new UnsupportedOperationException("F64 blend not supported by this emitter");
        }

        default void emitCompareI32Vec(CodeBuilder code, int predTag, int aSlot, int bSlot, int maskOutSlot) {
            throw new UnsupportedOperationException("I32 compare not supported by this emitter");
        }

        default void emitBlendI32Vec(CodeBuilder code, int falseVecSlot, int trueVecSlot, int maskSlot, int outSlot) {
            throw new UnsupportedOperationException("I32 blend not supported by this emitter");
        }

        default void emitCompareI64Vec(CodeBuilder code, int predTag, int aSlot, int bSlot, int maskOutSlot) {
            throw new UnsupportedOperationException("I64 compare not supported by this emitter");
        }

        default void emitBlendI64Vec(CodeBuilder code, int falseVecSlot, int trueVecSlot, int maskSlot, int outSlot) {
            throw new UnsupportedOperationException("I64 blend not supported by this emitter");
        }

        default void emitLoadStridedF32Vec(CodeBuilder code, int addrSlot, int byteOffsetSlot, int byteStrideSlot, int outVecSlot) {
            throw new UnsupportedOperationException("F32 strided load not supported by this emitter");
        }

        default void emitStoreStridedF32Vec(CodeBuilder code, int addrSlot, int byteOffsetSlot, int byteStrideSlot, int valueVecSlot) {
            throw new UnsupportedOperationException("F32 strided store not supported by this emitter");
        }

        default void emitGatherF32Vec(CodeBuilder code, int baseAddrSlot, int idxAddrSlot, int idxByteOffsetSlot, int outVecSlot) {
            throw new UnsupportedOperationException("F32 gather not supported by this emitter");
        }

        default void emitLoadStridedF64Vec(CodeBuilder code, int addrSlot, int byteOffsetSlot, int byteStrideSlot, int outVecSlot) {
            throw new UnsupportedOperationException("F64 strided load not supported by this emitter");
        }

        default void emitStoreStridedF64Vec(CodeBuilder code, int addrSlot, int byteOffsetSlot, int byteStrideSlot, int valueVecSlot) {
            throw new UnsupportedOperationException("F64 strided store not supported by this emitter");
        }

        default void emitGatherF64Vec(CodeBuilder code, int baseAddrSlot, int idxAddrSlot, int idxByteOffsetSlot, int outVecSlot) {
            throw new UnsupportedOperationException("F64 gather not supported by this emitter");
        }

        default void emitLoadStridedI32Vec(CodeBuilder code, int addrSlot, int byteOffsetSlot, int byteStrideSlot, int outVecSlot) {
            throw new UnsupportedOperationException("I32 strided load not supported by this emitter");
        }

        default void emitStoreStridedI32Vec(CodeBuilder code, int addrSlot, int byteOffsetSlot, int byteStrideSlot, int valueVecSlot) {
            throw new UnsupportedOperationException("I32 strided store not supported by this emitter");
        }

        default void emitGatherI32Vec(CodeBuilder code, int baseAddrSlot, int idxAddrSlot, int idxByteOffsetSlot, int outVecSlot) {
            throw new UnsupportedOperationException("I32 gather not supported by this emitter");
        }

        default void emitLoadStridedI64Vec(CodeBuilder code, int addrSlot, int byteOffsetSlot, int byteStrideSlot, int outVecSlot) {
            throw new UnsupportedOperationException("I64 strided load not supported by this emitter");
        }

        default void emitStoreStridedI64Vec(CodeBuilder code, int addrSlot, int byteOffsetSlot, int byteStrideSlot, int valueVecSlot) {
            throw new UnsupportedOperationException("I64 strided store not supported by this emitter");
        }

        default void emitGatherI64Vec(CodeBuilder code, int baseAddrSlot, int idxAddrSlot, int idxByteOffsetSlot, int outVecSlot) {
            throw new UnsupportedOperationException("I64 gather not supported by this emitter");
        }

        default void emitLoadI64Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot) {
            throw new UnsupportedOperationException("I64 load not supported by this emitter");
        }

        default void emitStoreI64Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int valueVecSlot) {
            throw new UnsupportedOperationException("I64 store not supported by this emitter");
        }

        default void emitAddI64Vec(CodeBuilder code, int aSlot, int bSlot, int outSlot) {
            throw new UnsupportedOperationException("I64 add not supported by this emitter");
        }

        default void emitBinaryI64Vec(CodeBuilder code, KernelKind kind, int aSlot, int bSlot, int outSlot) {
            throw new UnsupportedOperationException("I64 binary op not supported by this emitter: " + kind);
        }

        default void emitHorizontalSumToI64(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            throw new UnsupportedOperationException("I64 horizontal sum not supported by this emitter");
        }

        default void emitHorizontalMinToI64(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            throw new UnsupportedOperationException("I64 horizontal min not supported by this emitter");
        }

        default void emitHorizontalMaxToI64(CodeBuilder code, int vecSlot, int scalarAccSlot) {
            throw new UnsupportedOperationException("I64 horizontal max not supported by this emitter");
        }

        default void emitLoadI16Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int outVecSlot) {
            throw new UnsupportedOperationException("I16 load not supported by this emitter");
        }

        default void emitStoreI16Vec(CodeBuilder code, int addrSlot, int offsetSlot, int ptrTmpSlot, int valueVecSlot) {
            throw new UnsupportedOperationException("I16 store not supported by this emitter");
        }

        default void emitBinaryI16Vec(CodeBuilder code, KernelKind kind, int aSlot, int bSlot, int outSlot) {
            throw new UnsupportedOperationException("I16 binary op not supported by this emitter: " + kind);
        }

        default void emitBroadcastF32BitsVec(CodeBuilder code, long bits, int outVecSlot) {
            throw new UnsupportedOperationException("F32 bit broadcast not supported by this emitter");
        }

        default void emitBroadcastF64BitsVec(CodeBuilder code, long bits, int outVecSlot) {
            throw new UnsupportedOperationException("F64 bit broadcast not supported by this emitter");
        }

        default void emitBroadcastI32BitsVec(CodeBuilder code, long bits, int outVecSlot) {
            throw new UnsupportedOperationException("I32 bit broadcast not supported by this emitter");
        }

        default void emitBroadcastI64BitsVec(CodeBuilder code, long bits, int outVecSlot) {
            throw new UnsupportedOperationException("I64 bit broadcast not supported by this emitter");
        }

        default boolean hasWidenedShortLoad() {
            return false;
        }

        default void emitLoadWidenedShortToI32(CodeBuilder code, ElementType srcType, int addrSlot, int offsetSlot,
                                               long extraByteOffset, int ptrTmpSlot, int outVecSlot) {
            throw new UnsupportedOperationException("Widened short load not supported by this emitter");
        }

        default void emitZeroI32Vec(CodeBuilder code, int outVecSlot) {
            throw new UnsupportedOperationException("I32 zero vector not supported by this emitter");
        }

        default void emitWidenAddI16ToI32(CodeBuilder code, int shortVecSlot, int i32AccLowSlot, int i32AccHighSlot) {
            throw new UnsupportedOperationException("I16 widen add not supported by this emitter");
        }

        default void emitWidenAddU16ToI32(CodeBuilder code, int shortVecSlot, int i32AccLowSlot, int i32AccHighSlot) {
            throw new UnsupportedOperationException("U16 widen add not supported by this emitter");
        }

        default void emitWidenMulAccI16I16ToI32(CodeBuilder code, int aShortVecSlot, int bShortVecSlot,
                                                 int i32AccLowSlot, int i32AccHighSlot) {
            throw new UnsupportedOperationException("I16xI16 widen mul-acc not supported by this emitter");
        }

        default void emitWidenMulAccU16U16ToI32(CodeBuilder code, int aShortVecSlot, int bShortVecSlot,
                                                 int i32AccLowSlot, int i32AccHighSlot) {
            throw new UnsupportedOperationException("U16xU16 widen mul-acc not supported by this emitter");
        }

        default void emitWidenMulAccU16I16ToI32(CodeBuilder code, int aShortVecSlot, int bShortVecSlot,
                                                 int i32AccLowSlot, int i32AccHighSlot) {
            throw new UnsupportedOperationException("U16xI16 widen mul-acc not supported by this emitter");
        }
    }

    public record LoopLayout(
            int indVarSlot,
            int scalarAccSlot,
            int offsetASlot,
            int offsetBSlot,
            int ptrTmpSlot,
            int vecASlot,
            int vecBSlot,
            int vecTmpSlot,
            int[] accSlots
    ) {
        public static LoopLayout forDot(int firstScratchSlot, int unrollFactor) {
            int s = firstScratchSlot;
            int ind = s++;
            int scalarAcc = s++;
            int offA = s;
            s += 2;
            int offB = s;
            s += 2;
            int ptrTmp = s;
            s += 2;
            int vecA = s++;
            int vecB = s++;
            int vecTmp = s++;
            int[] accs = new int[unrollFactor];
            for (int i = 0; i < unrollFactor; i++) {
                accs[i] = s++;
            }
            return new LoopLayout(ind, scalarAcc, offA, offB, ptrTmp, vecA, vecB, vecTmp, accs);
        }
    }

    private VectorKernelGenerator() {
    }

    public static boolean overlaps(long addrOut, long addrIn, long bytes) {
        // Forward SIMD loops only hazard when addrOut falls strictly inside (addrIn, addrIn + bytes)
        if (bytes <= 0L || addrOut == addrIn) return false;
        return Long.compareUnsigned(addrOut - addrIn, bytes) < 0;
    }

    public static int requantize(int acc, int bias, int multiplier, int shift, int minVal, int maxVal) {
        if (shift < 0) {
            throw new IllegalArgumentException("shift must be non-negative: " + shift);
        }
        long biased = (long) acc + (long) bias;
        long prod;
        try {
            prod = Math.multiplyExact(biased, (long) multiplier);
        } catch (ArithmeticException overflow) {
            boolean negative = (biased < 0) ^ (multiplier < 0);
            return negative ? minVal : maxVal;
        }
        long shifted;
        if (shift >= 64) {
            // For any signed 64-bit prod, 0 <= prod + 2^(shift-1) < 2^shift, so rounded floor-shift is 0.
            shifted = 0L;
        } else if (shift > 0) {
            long rounding = 1L << (shift - 1);
            long sum = prod + rounding;
            // Signed overflow can only occur for prod > 0 since rounding > 0;
            // the wrapped bit pattern then equals the exact unsigned sum in [2^63, 2^64).
            shifted = (prod > 0 && sum < 0) ? (sum >>> shift) : (sum >> shift);
        } else {
            shifted = prod;
        }
        if (shifted < minVal) return minVal;
        if (shifted > maxVal) return maxVal;
        return (int) shifted;
    }

    public static void emitDotProductLoop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrASlot,
            int addrBSlot,
            int countSlot,
            int biasSlot,
            int firstScratchSlot) {
        if (spec.kind() != KernelKind.DOT_PRODUCT) {
            throw new IllegalArgumentException("Expected DOT_PRODUCT spec, got: " + spec.kind());
        }
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytesA = spec.vectorBytesA();
        long vecBytesB = spec.vectorBytesB();

        LoopLayout layout = LoopLayout.forDot(firstScratchSlot, unroll);

        Label mainLoop = code.newLabel();
        Label combineAccs = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label horizontalReduce = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();

        code.iconst_0();
        code.istore(layout.indVarSlot());
        code.iconst_0();
        code.istore(layout.scalarAccSlot());
        code.lconst_0();
        code.lstore(layout.offsetASlot());
        code.lconst_0();
        code.lstore(layout.offsetBSlot());

        code.iload(countSlot);
        code.loadConstant(width);
        code.if_icmplt(tailLoop);

        // Initialize accumulators with broadcastCoerced so loop Phis share VectorBox inputs
        for (int u = 0; u < unroll; u++) {
            emitter.emitBroadcastI32BitsVec(code, 0L, layout.accSlots()[u]);
        }

        code.labelBinding(mainLoop);
        code.iload(countSlot);
        code.iload(layout.indVarSlot());
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(combineAccs);

        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadWidenedToI32(code, spec.inputAType(), addrASlot, layout.offsetASlot(),
                    layout.ptrTmpSlot(), layout.vecASlot());
            emitter.emitLoadWidenedToI32(code, spec.inputBType(), addrBSlot, layout.offsetBSlot(),
                    layout.ptrTmpSlot(), layout.vecBSlot());
            emitter.emitMulAccI32Vec(code, layout.vecASlot(), layout.vecBSlot(),
                    layout.accSlots()[u], layout.vecTmpSlot());
            incrementOffset(code, layout.offsetASlot(), vecBytesA);
            incrementOffset(code, layout.offsetBSlot(), vecBytesB);
        }
        code.iinc(layout.indVarSlot(), mainStep);
        code.goto_(mainLoop);

        code.labelBinding(combineAccs);
        for (int step = 1; step < unroll; step <<= 1) {
            for (int u = 0; u + step < unroll; u += step * 2) {
                emitter.emitAddI32Vec(code, layout.accSlots()[u], layout.accSlots()[u + step], layout.accSlots()[u]);
            }
        }

        code.labelBinding(singleVecLoop);
        code.iload(countSlot);
        code.iload(layout.indVarSlot());
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(horizontalReduce);
        emitter.emitLoadWidenedToI32(code, spec.inputAType(), addrASlot, layout.offsetASlot(),
                layout.ptrTmpSlot(), layout.vecASlot());
        emitter.emitLoadWidenedToI32(code, spec.inputBType(), addrBSlot, layout.offsetBSlot(),
                layout.ptrTmpSlot(), layout.vecBSlot());
        emitter.emitMulAccI32Vec(code, layout.vecASlot(), layout.vecBSlot(),
                layout.accSlots()[0], layout.vecTmpSlot());
        incrementOffset(code, layout.offsetASlot(), vecBytesA);
        incrementOffset(code, layout.offsetBSlot(), vecBytesB);
        code.iinc(layout.indVarSlot(), width);
        code.goto_(singleVecLoop);

        code.labelBinding(horizontalReduce);
        emitter.emitHorizontalSumToI32(code, layout.accSlots()[0], layout.scalarAccSlot());

        code.labelBinding(tailLoop);
        code.iload(layout.indVarSlot());
        code.iload(countSlot);
        code.if_icmpge(done);
        code.iload(layout.scalarAccSlot());
        emitScalarLoadElement(code, emitter, spec.inputAType(), addrASlot, layout.offsetASlot());
        emitScalarLoadElement(code, emitter, spec.inputBType(), addrBSlot, layout.offsetBSlot());
        code.imul();
        code.iadd();
        code.istore(layout.scalarAccSlot());
        incrementOffset(code, layout.offsetASlot(), spec.inputAType().byteSize);
        incrementOffset(code, layout.offsetBSlot(), spec.inputBType().byteSize);
        code.iinc(layout.indVarSlot(), 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.iload(layout.scalarAccSlot());
        if (spec.hasBias()) {
            code.iload(biasSlot);
            code.iadd();
        }
        code.ireturn();
    }

    public static void emitSumI32Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrSlot,
            int countSlot,
            int firstScratchSlot) {
        if (spec.kind() != KernelKind.REDUCE_SUM) {
            throw new IllegalArgumentException("Expected REDUCE_SUM spec, got: " + spec.kind());
        }
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = spec.vectorBytesA();

        int s = firstScratchSlot;
        int ind = s++;
        int scalarAcc = s++;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int vecTmp = s++;
        int[] accs = new int[unroll];
        for (int i = 0; i < unroll; i++) {
            accs[i] = s++;
        }

        Label mainLoop = code.newLabel();
        Label combineAccs = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label horizontalReduce = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();

        code.iconst_0();
        code.istore(ind);
        code.iconst_0();
        code.istore(scalarAcc);
        code.lconst_0();
        code.lstore(off);

        code.iload(countSlot);
        code.loadConstant(width);
        code.if_icmplt(tailLoop);

        for (int u = 0; u < unroll; u++) {
            emitter.emitBroadcastI32BitsVec(code, 0L, accs[u]);
        }

        code.labelBinding(mainLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(combineAccs);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadI32Vec(code, addrSlot, off, ptrTmp, vecTmp);
            emitter.emitAddI32Vec(code, accs[u], vecTmp, accs[u]);
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(combineAccs);
        for (int step = 1; step < unroll; step <<= 1) {
            for (int u = 0; u + step < unroll; u += step * 2) {
                emitter.emitAddI32Vec(code, accs[u], accs[u + step], accs[u]);
            }
        }

        code.labelBinding(singleVecLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(horizontalReduce);
        emitter.emitLoadI32Vec(code, addrSlot, off, ptrTmp, vecTmp);
        emitter.emitAddI32Vec(code, accs[0], vecTmp, accs[0]);
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(horizontalReduce);
        emitter.emitHorizontalSumToI32(code, accs[0], scalarAcc);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(countSlot);
        code.if_icmpge(done);
        code.iload(scalarAcc);
        emitScalarLoadElement(code, emitter, ElementType.I32, addrSlot, off);
        code.iadd();
        code.istore(scalarAcc);
        incrementOffset(code, off, ElementType.I32.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.iload(scalarAcc);
        code.ireturn();
    }

    public static void emitBinaryI32Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrASlot,
            int addrBSlot,
            int addrOutSlot,
            int countSlot,
            int firstScratchSlot) {
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = (long) width * ElementType.I32.byteSize;
        int strip = stripSizeFor(ElementType.I32, 3);

        int s = firstScratchSlot;
        int ind = s++;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int vecA = s++;
        int vecB = s++;
        int vecOut = s++;
        int remaining = s++;
        int limit = s++;

        Label outerStrip = code.newLabel();
        Label stripBody = code.newLabel();
        Label mainLoop = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();
        Label useStrip = code.newLabel();
        Label doneReturn = code.newLabel();

        code.lconst_0();
        code.lstore(off);
        code.iload(countSlot);
        code.ifle(doneReturn);
        code.iload(countSlot);
        code.istore(remaining);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpgt(outerStrip);
        code.iload(remaining);
        code.istore(limit);
        code.iconst_0();
        code.istore(remaining);
        code.goto_(stripBody);

        code.labelBinding(outerStrip);
        code.loadConstant(strip);
        code.istore(limit);

        code.labelBinding(stripBody);
        code.iconst_0();
        code.istore(ind);

        code.labelBinding(mainLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(singleVecLoop);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadI32Vec(code, addrASlot, off, ptrTmp, vecA);
            emitter.emitLoadI32Vec(code, addrBSlot, off, ptrTmp, vecB);
            emitter.emitBinaryI32Vec(code, spec.kind(), vecA, vecB, vecOut);
            emitter.emitStoreI32Vec(code, addrOutSlot, off, ptrTmp, vecOut);
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(singleVecLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(tailLoop);
        emitter.emitLoadI32Vec(code, addrASlot, off, ptrTmp, vecA);
        emitter.emitLoadI32Vec(code, addrBSlot, off, ptrTmp, vecB);
        emitter.emitBinaryI32Vec(code, spec.kind(), vecA, vecB, vecOut);
        emitter.emitStoreI32Vec(code, addrOutSlot, off, ptrTmp, vecOut);
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(limit);
        code.if_icmpge(done);
        emitter.emitUnsafeRef(code);
        code.aconst_null();
        code.lload(addrOutSlot);
        code.lload(off);
        code.ladd();
        emitScalarLoadElement(code, emitter, ElementType.I32, addrASlot, off);
        emitScalarLoadElement(code, emitter, ElementType.I32, addrBSlot, off);
        switch (spec.kind()) {
            case BINARY_ADD -> code.iadd();
            case BINARY_SUB -> code.isub();
            case BINARY_MUL -> code.imul();
            case BINARY_AND -> code.iand();
            case BINARY_OR -> code.ior();
            case BINARY_XOR -> code.ixor();
            case BINARY_MIN -> code.invokestatic(CD_MATH, "min", MTD_MATH_MIN_I);
            case BINARY_MAX -> code.invokestatic(CD_MATH, "max", MTD_MATH_MAX_I);
            default -> throw new IllegalArgumentException("Unexpected binary I32 kind: " + spec.kind());
        }
        code.invokevirtual(CD_UNSAFE, "putIntUnaligned", MTD_PUT_INT_UNALIGNED);
        incrementOffset(code, off, ElementType.I32.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.iload(remaining);
        code.iload(limit);
        code.isub();
        code.istore(remaining);
        code.iload(remaining);
        code.ifle(doneReturn);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpge(useStrip);
        code.iload(remaining);
        code.istore(limit);
        code.goto_(stripBody);
        code.labelBinding(useStrip);
        code.loadConstant(strip);
        code.istore(limit);
        code.goto_(stripBody);

        code.labelBinding(doneReturn);
        code.return_(TypeKind.VOID);
    }
    public static void emitSumF32Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrSlot,
            int countSlot,
            int firstScratchSlot) {
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = spec.vectorBytesA();

        int s = firstScratchSlot;
        int ind = s++;
        int scalarAcc = s++;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int vecTmp = s++;
        int[] accs = new int[unroll];
        for (int i = 0; i < unroll; i++) {
            accs[i] = s++;
        }

        Label mainLoop = code.newLabel();
        Label combineAccs = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label horizontalReduce = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();

        code.iconst_0();
        code.istore(ind);
        code.fconst_0();
        code.fstore(scalarAcc);
        code.lconst_0();
        code.lstore(off);

        code.iload(countSlot);
        code.loadConstant(width);
        code.if_icmplt(tailLoop);

        for (int u = 0; u < unroll; u++) {
            emitter.emitBroadcastF32BitsVec(code, 0L, accs[u]);
        }

        code.labelBinding(mainLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(combineAccs);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadF32Vec(code, addrSlot, off, ptrTmp, vecTmp);
            emitter.emitAddF32Vec(code, accs[u], vecTmp, accs[u]);
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(combineAccs);
        for (int step = 1; step < unroll; step <<= 1) {
            for (int u = 0; u + step < unroll; u += step * 2) {
                emitter.emitAddF32Vec(code, accs[u], accs[u + step], accs[u]);
            }
        }

        code.labelBinding(singleVecLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(horizontalReduce);
        emitter.emitLoadF32Vec(code, addrSlot, off, ptrTmp, vecTmp);
        emitter.emitAddF32Vec(code, accs[0], vecTmp, accs[0]);
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(horizontalReduce);
        emitter.emitHorizontalSumToF32(code, accs[0], scalarAcc);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(countSlot);
        code.if_icmpge(done);
        code.fload(scalarAcc);
        emitScalarLoadF32(code, emitter, addrSlot, off);
        code.fadd();
        code.fstore(scalarAcc);
        incrementOffset(code, off, ElementType.F32.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.fload(scalarAcc);
        code.freturn();
    }
    public static void emitBinaryF32Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrASlot,
            int addrBSlot,
            int addrOutSlot,
            int countSlot,
            int firstScratchSlot) {
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = (long) width * ElementType.F32.byteSize;
        int strip = stripSizeFor(ElementType.F32, 3);

        int s = firstScratchSlot;
        int ind = s++;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int vecA = s++;
        int vecB = s++;
        int vecOut = s++;
        int remaining = s++;
        int limit = s++;

        Label outerStrip = code.newLabel();
        Label stripBody = code.newLabel();
        Label mainLoop = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();
        Label useStrip = code.newLabel();
        Label doneReturn = code.newLabel();

        code.lconst_0();
        code.lstore(off);
        code.iload(countSlot);
        code.ifle(doneReturn);
        code.iload(countSlot);
        code.istore(remaining);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpgt(outerStrip);
        code.iload(remaining);
        code.istore(limit);
        code.iconst_0();
        code.istore(remaining);
        code.goto_(stripBody);

        code.labelBinding(outerStrip);
        code.loadConstant(strip);
        code.istore(limit);

        code.labelBinding(stripBody);
        code.iconst_0();
        code.istore(ind);

        code.labelBinding(mainLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(singleVecLoop);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadF32Vec(code, addrASlot, off, ptrTmp, vecA);
            emitter.emitLoadF32Vec(code, addrBSlot, off, ptrTmp, vecB);
            emitter.emitBinaryF32Vec(code, spec.kind(), vecA, vecB, vecOut);
            emitter.emitStoreF32Vec(code, addrOutSlot, off, ptrTmp, vecOut);
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(singleVecLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(tailLoop);
        emitter.emitLoadF32Vec(code, addrASlot, off, ptrTmp, vecA);
        emitter.emitLoadF32Vec(code, addrBSlot, off, ptrTmp, vecB);
        emitter.emitBinaryF32Vec(code, spec.kind(), vecA, vecB, vecOut);
        emitter.emitStoreF32Vec(code, addrOutSlot, off, ptrTmp, vecOut);
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(limit);
        code.if_icmpge(done);
        emitter.emitUnsafeRef(code);
        code.aconst_null();
        code.lload(addrOutSlot);
        code.lload(off);
        code.ladd();
        emitScalarLoadF32(code, emitter, addrASlot, off);
        emitScalarLoadF32(code, emitter, addrBSlot, off);
        switch (spec.kind()) {
            case BINARY_ADD -> code.fadd();
            case BINARY_SUB -> code.fsub();
            case BINARY_MUL -> code.fmul();
            case BINARY_MIN -> code.invokestatic(CD_MATH, "min", MTD_MATH_MIN_F);
            case BINARY_MAX -> code.invokestatic(CD_MATH, "max", MTD_MATH_MAX_F);
            default -> throw new IllegalArgumentException("Unexpected binary F32 kind: " + spec.kind());
        }
        code.invokestatic(CD_FLOAT_WRAPPER, "floatToRawIntBits", MTD_FLOAT_TO_RAW_INT_BITS);
        code.invokevirtual(CD_UNSAFE, "putIntUnaligned", MTD_PUT_INT_UNALIGNED);
        incrementOffset(code, off, ElementType.F32.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.iload(remaining);
        code.iload(limit);
        code.isub();
        code.istore(remaining);
        code.iload(remaining);
        code.ifle(doneReturn);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpge(useStrip);
        code.iload(remaining);
        code.istore(limit);
        code.goto_(stripBody);
        code.labelBinding(useStrip);
        code.loadConstant(strip);
        code.istore(limit);
        code.goto_(stripBody);

        code.labelBinding(doneReturn);
        code.return_(TypeKind.VOID);
    }

    public static void emitFmaF32Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrASlot,
            int addrBSlot,
            int addrCSlot,
            int addrOutSlot,
            int countSlot,
            int firstScratchSlot) {
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = (long) width * ElementType.F32.byteSize;
        int strip = stripSizeFor(ElementType.F32, 4);

        int s = firstScratchSlot;
        int ind = s++;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int vecA = s++;
        int vecB = s++;
        int vecC = s++;
        int vecOut = s++;
        int remaining = s++;
        int limit = s++;

        Label outerStrip = code.newLabel();
        Label stripBody = code.newLabel();
        Label mainLoop = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();
        Label useStrip = code.newLabel();
        Label doneReturn = code.newLabel();

        code.lconst_0();
        code.lstore(off);
        code.iload(countSlot);
        code.ifle(doneReturn);
        code.iload(countSlot);
        code.istore(remaining);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpgt(outerStrip);
        code.iload(remaining);
        code.istore(limit);
        code.iconst_0();
        code.istore(remaining);
        code.goto_(stripBody);

        code.labelBinding(outerStrip);
        code.loadConstant(strip);
        code.istore(limit);

        code.labelBinding(stripBody);
        code.iconst_0();
        code.istore(ind);

        code.labelBinding(mainLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(singleVecLoop);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadF32Vec(code, addrASlot, off, ptrTmp, vecA);
            emitter.emitLoadF32Vec(code, addrBSlot, off, ptrTmp, vecB);
            emitter.emitLoadF32Vec(code, addrCSlot, off, ptrTmp, vecC);
            emitter.emitTernaryFmaF32Vec(code, vecA, vecB, vecC, vecOut);
            emitter.emitStoreF32Vec(code, addrOutSlot, off, ptrTmp, vecOut);
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(singleVecLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(tailLoop);
        emitter.emitLoadF32Vec(code, addrASlot, off, ptrTmp, vecA);
        emitter.emitLoadF32Vec(code, addrBSlot, off, ptrTmp, vecB);
        emitter.emitLoadF32Vec(code, addrCSlot, off, ptrTmp, vecC);
        emitter.emitTernaryFmaF32Vec(code, vecA, vecB, vecC, vecOut);
        emitter.emitStoreF32Vec(code, addrOutSlot, off, ptrTmp, vecOut);
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(limit);
        code.if_icmpge(done);
        emitter.emitUnsafeRef(code);
        code.aconst_null();
        code.lload(addrOutSlot);
        code.lload(off);
        code.ladd();
        emitScalarLoadF32(code, emitter, addrASlot, off);
        emitScalarLoadF32(code, emitter, addrBSlot, off);
        emitScalarLoadF32(code, emitter, addrCSlot, off);
        code.invokestatic(CD_MATH, "fma", MTD_MATH_FMA_F);
        code.invokestatic(CD_FLOAT_WRAPPER, "floatToRawIntBits", MTD_FLOAT_TO_RAW_INT_BITS);
        code.invokevirtual(CD_UNSAFE, "putIntUnaligned", MTD_PUT_INT_UNALIGNED);
        incrementOffset(code, off, ElementType.F32.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.iload(remaining);
        code.iload(limit);
        code.isub();
        code.istore(remaining);
        code.iload(remaining);
        code.ifle(doneReturn);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpge(useStrip);
        code.iload(remaining);
        code.istore(limit);
        code.goto_(stripBody);
        code.labelBinding(useStrip);
        code.loadConstant(strip);
        code.istore(limit);
        code.goto_(stripBody);

        code.labelBinding(doneReturn);
        code.return_(TypeKind.VOID);
    }

    private static void emitScalarLoadF32(CodeBuilder code, IntrinsicEmitter emitter, int addrSlot, int offsetSlot) {
        emitter.emitUnsafeRef(code);
        code.aconst_null();
        code.lload(addrSlot);
        code.lload(offsetSlot);
        code.ladd();
        code.invokevirtual(CD_UNSAFE, "getIntUnaligned", MTD_GET_INT_UNALIGNED);
        code.invokestatic(CD_FLOAT_WRAPPER, "intBitsToFloat", MTD_INT_BITS_TO_FLOAT);
    }

    public static void emitDotF32Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrASlot,
            int addrBSlot,
            int countSlot,
            int firstScratchSlot) {
        if (spec.kind() != KernelKind.DOT_F32) {
            throw new IllegalArgumentException("Expected DOT_F32 spec, got: " + spec.kind());
        }
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytesA = spec.vectorBytesA();
        long vecBytesB = spec.vectorBytesB();

        int s = firstScratchSlot;
        int ind = s++;
        int scalarAcc = s++;
        int offA = s;
        s += 2;
        int offB = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int vecA = s++;
        int vecB = s++;
        int vecTmp = s++;
        int[] accs = new int[unroll];
        for (int i = 0; i < unroll; i++) {
            accs[i] = s++;
        }

        Label mainLoop = code.newLabel();
        Label combineAccs = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label horizontalReduce = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();

        code.iconst_0();
        code.istore(ind);
        code.fconst_0();
        code.fstore(scalarAcc);
        code.lconst_0();
        code.lstore(offA);
        code.lconst_0();
        code.lstore(offB);

        code.iload(countSlot);
        code.loadConstant(width);
        code.if_icmplt(tailLoop);

        for (int u = 0; u < unroll; u++) {
            emitter.emitBroadcastF32BitsVec(code, 0L, accs[u]);
        }

        code.labelBinding(mainLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(combineAccs);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadF32Vec(code, addrASlot, offA, ptrTmp, vecA);
            emitter.emitLoadF32Vec(code, addrBSlot, offB, ptrTmp, vecB);
            emitter.emitMulAccF32Vec(code, vecA, vecB, accs[u], vecTmp);
            incrementOffset(code, offA, vecBytesA);
            incrementOffset(code, offB, vecBytesB);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(combineAccs);
        for (int step = 1; step < unroll; step <<= 1) {
            for (int u = 0; u + step < unroll; u += step * 2) {
                emitter.emitAddF32Vec(code, accs[u], accs[u + step], accs[u]);
            }
        }

        code.labelBinding(singleVecLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(horizontalReduce);
        emitter.emitLoadF32Vec(code, addrASlot, offA, ptrTmp, vecA);
        emitter.emitLoadF32Vec(code, addrBSlot, offB, ptrTmp, vecB);
        emitter.emitMulAccF32Vec(code, vecA, vecB, accs[0], vecTmp);
        incrementOffset(code, offA, vecBytesA);
        incrementOffset(code, offB, vecBytesB);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(horizontalReduce);
        emitter.emitHorizontalSumToF32(code, accs[0], scalarAcc);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(countSlot);
        code.if_icmpge(done);
        code.fload(scalarAcc);
        emitScalarLoadF32(code, emitter, addrASlot, offA);
        emitScalarLoadF32(code, emitter, addrBSlot, offB);
        code.fmul();
        code.fadd();
        code.fstore(scalarAcc);
        incrementOffset(code, offA, ElementType.F32.byteSize);
        incrementOffset(code, offB, ElementType.F32.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.fload(scalarAcc);
        code.freturn();
    }
    public static void emitAxpyF32Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int alphaSlot,
            int addrXSlot,
            int addrYSlot,
            int addrDstSlot,
            int countSlot,
            int firstScratchSlot) {
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = (long) width * ElementType.F32.byteSize;
        int strip = stripSizeFor(ElementType.F32, 3);

        int s = firstScratchSlot;
        int ind = s++;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int alphaVec = s++;
        int vecX = s++;
        int vecY = s++;
        int vecOut = s++;
        int remaining = s++;
        int limit = s++;

        Label outerStrip = code.newLabel();
        Label stripBody = code.newLabel();
        Label mainLoop = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();
        Label useStrip = code.newLabel();
        Label doneReturn = code.newLabel();

        code.lconst_0();
        code.lstore(off);
        code.iload(countSlot);
        code.ifle(doneReturn);
        code.iload(countSlot);
        code.istore(remaining);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpgt(outerStrip);
        code.iload(remaining);
        code.istore(limit);
        code.iconst_0();
        code.istore(remaining);
        code.goto_(stripBody);

        code.labelBinding(outerStrip);
        code.loadConstant(strip);
        code.istore(limit);

        code.labelBinding(stripBody);
        code.iconst_0();
        code.istore(ind);
        emitter.emitBroadcastF32Vec(code, alphaSlot, alphaVec);

        code.labelBinding(mainLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(singleVecLoop);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadF32Vec(code, addrXSlot, off, ptrTmp, vecX);
            emitter.emitLoadF32Vec(code, addrYSlot, off, ptrTmp, vecY);
            emitter.emitBinaryF32Vec(code, KernelKind.BINARY_MUL, alphaVec, vecX, vecOut);
            emitter.emitAddF32Vec(code, vecOut, vecY, vecOut);
            emitter.emitStoreF32Vec(code, addrDstSlot, off, ptrTmp, vecOut);
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(singleVecLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(tailLoop);
        emitter.emitLoadF32Vec(code, addrXSlot, off, ptrTmp, vecX);
        emitter.emitLoadF32Vec(code, addrYSlot, off, ptrTmp, vecY);
        emitter.emitBinaryF32Vec(code, KernelKind.BINARY_MUL, alphaVec, vecX, vecOut);
        emitter.emitAddF32Vec(code, vecOut, vecY, vecOut);
        emitter.emitStoreF32Vec(code, addrDstSlot, off, ptrTmp, vecOut);
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(limit);
        code.if_icmpge(done);
        emitter.emitUnsafeRef(code);
        code.aconst_null();
        code.lload(addrDstSlot);
        code.lload(off);
        code.ladd();
        code.fload(alphaSlot);
        emitScalarLoadF32(code, emitter, addrXSlot, off);
        code.fmul();
        emitScalarLoadF32(code, emitter, addrYSlot, off);
        code.fadd();
        code.invokestatic(CD_FLOAT_WRAPPER, "floatToRawIntBits", MTD_FLOAT_TO_RAW_INT_BITS);
        code.invokevirtual(CD_UNSAFE, "putIntUnaligned", MTD_PUT_INT_UNALIGNED);
        incrementOffset(code, off, ElementType.F32.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.iload(remaining);
        code.iload(limit);
        code.isub();
        code.istore(remaining);
        code.iload(remaining);
        code.ifle(doneReturn);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpge(useStrip);
        code.iload(remaining);
        code.istore(limit);
        code.goto_(stripBody);
        code.labelBinding(useStrip);
        code.loadConstant(strip);
        code.istore(limit);
        code.goto_(stripBody);

        code.labelBinding(doneReturn);
        code.return_(TypeKind.VOID);
    }

    public static void emitScaleF32Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int alphaSlot,
            int addrXSlot,
            int addrDstSlot,
            int countSlot,
            int firstScratchSlot) {
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = (long) width * ElementType.F32.byteSize;
        int strip = stripSizeFor(ElementType.F32, 2);

        int s = firstScratchSlot;
        int ind = s++;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int alphaVec = s++;
        int vecX = s++;
        int vecOut = s++;
        int remaining = s++;
        int limit = s++;

        Label outerStrip = code.newLabel();
        Label stripBody = code.newLabel();
        Label mainLoop = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();
        Label useStrip = code.newLabel();
        Label doneReturn = code.newLabel();

        code.lconst_0();
        code.lstore(off);
        code.iload(countSlot);
        code.ifle(doneReturn);
        code.iload(countSlot);
        code.istore(remaining);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpgt(outerStrip);
        code.iload(remaining);
        code.istore(limit);
        code.iconst_0();
        code.istore(remaining);
        code.goto_(stripBody);

        code.labelBinding(outerStrip);
        code.loadConstant(strip);
        code.istore(limit);

        code.labelBinding(stripBody);
        code.iconst_0();
        code.istore(ind);
        emitter.emitBroadcastF32Vec(code, alphaSlot, alphaVec);

        code.labelBinding(mainLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(singleVecLoop);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadF32Vec(code, addrXSlot, off, ptrTmp, vecX);
            emitter.emitBinaryF32Vec(code, KernelKind.BINARY_MUL, alphaVec, vecX, vecOut);
            emitter.emitStoreF32Vec(code, addrDstSlot, off, ptrTmp, vecOut);
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(singleVecLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(tailLoop);
        emitter.emitLoadF32Vec(code, addrXSlot, off, ptrTmp, vecX);
        emitter.emitBinaryF32Vec(code, KernelKind.BINARY_MUL, alphaVec, vecX, vecOut);
        emitter.emitStoreF32Vec(code, addrDstSlot, off, ptrTmp, vecOut);
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(limit);
        code.if_icmpge(done);
        emitter.emitUnsafeRef(code);
        code.aconst_null();
        code.lload(addrDstSlot);
        code.lload(off);
        code.ladd();
        code.fload(alphaSlot);
        emitScalarLoadF32(code, emitter, addrXSlot, off);
        code.fmul();
        code.invokestatic(CD_FLOAT_WRAPPER, "floatToRawIntBits", MTD_FLOAT_TO_RAW_INT_BITS);
        code.invokevirtual(CD_UNSAFE, "putIntUnaligned", MTD_PUT_INT_UNALIGNED);
        incrementOffset(code, off, ElementType.F32.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.iload(remaining);
        code.iload(limit);
        code.isub();
        code.istore(remaining);
        code.iload(remaining);
        code.ifle(doneReturn);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpge(useStrip);
        code.iload(remaining);
        code.istore(limit);
        code.goto_(stripBody);
        code.labelBinding(useStrip);
        code.loadConstant(strip);
        code.istore(limit);
        code.goto_(stripBody);

        code.labelBinding(doneReturn);
        code.return_(TypeKind.VOID);
    }

    public static void emitMinMaxF32Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrSlot,
            int countSlot,
            int firstScratchSlot,
            boolean isMin) {
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = spec.vectorBytesA();
        float identity = isMin ? Float.POSITIVE_INFINITY : Float.NEGATIVE_INFINITY;
        long identityBits = Float.floatToRawIntBits(identity) & 0xFFFF_FFFFL;

        int s = firstScratchSlot;
        int ind = s++;
        int scalarAcc = s++;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int vecTmp = s++;
        int[] accs = new int[unroll];
        for (int i = 0; i < unroll; i++) {
            accs[i] = s++;
        }

        Label mainLoop = code.newLabel();
        Label combineAccs = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label horizontalReduce = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();

        code.iconst_0();
        code.istore(ind);
        code.loadConstant(identity);
        code.fstore(scalarAcc);
        code.lconst_0();
        code.lstore(off);

        code.iload(countSlot);
        code.loadConstant(width);
        code.if_icmplt(tailLoop);

        for (int u = 0; u < unroll; u++) {
            emitter.emitBroadcastF32BitsVec(code, identityBits, accs[u]);
        }

        code.labelBinding(mainLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(combineAccs);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadF32Vec(code, addrSlot, off, ptrTmp, vecTmp);
            if (isMin) {
                emitter.emitMinF32Vec(code, accs[u], vecTmp, accs[u]);
            } else {
                emitter.emitMaxF32Vec(code, accs[u], vecTmp, accs[u]);
            }
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(combineAccs);
        for (int step = 1; step < unroll; step <<= 1) {
            for (int u = 0; u + step < unroll; u += step * 2) {
                if (isMin) {
                    emitter.emitMinF32Vec(code, accs[u], accs[u + step], accs[u]);
                } else {
                    emitter.emitMaxF32Vec(code, accs[u], accs[u + step], accs[u]);
                }
            }
        }

        code.labelBinding(singleVecLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(horizontalReduce);
        emitter.emitLoadF32Vec(code, addrSlot, off, ptrTmp, vecTmp);
        if (isMin) {
            emitter.emitMinF32Vec(code, accs[0], vecTmp, accs[0]);
        } else {
            emitter.emitMaxF32Vec(code, accs[0], vecTmp, accs[0]);
        }
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(horizontalReduce);
        if (isMin) {
            emitter.emitHorizontalMinToF32(code, accs[0], scalarAcc);
        } else {
            emitter.emitHorizontalMaxToF32(code, accs[0], scalarAcc);
        }

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(countSlot);
        code.if_icmpge(done);
        code.fload(scalarAcc);
        emitScalarLoadF32(code, emitter, addrSlot, off);
        code.invokestatic(CD_MATH, isMin ? "min" : "max", isMin ? MTD_MATH_MIN_F : MTD_MATH_MAX_F);
        code.fstore(scalarAcc);
        incrementOffset(code, off, ElementType.F32.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.fload(scalarAcc);
        code.freturn();
    }

    public static void emitMinMaxI32Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrSlot,
            int countSlot,
            int firstScratchSlot,
            boolean isMin) {
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = spec.vectorBytesA();
        int identity = isMin ? Integer.MAX_VALUE : Integer.MIN_VALUE;
        long identityBits = identity & 0xFFFF_FFFFL;

        int s = firstScratchSlot;
        int ind = s++;
        int scalarAcc = s++;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int vecTmp = s++;
        int[] accs = new int[unroll];
        for (int i = 0; i < unroll; i++) {
            accs[i] = s++;
        }

        Label mainLoop = code.newLabel();
        Label combineAccs = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label horizontalReduce = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();

        code.iconst_0();
        code.istore(ind);
        code.loadConstant(identity);
        code.istore(scalarAcc);
        code.lconst_0();
        code.lstore(off);

        code.iload(countSlot);
        code.loadConstant(width);
        code.if_icmplt(tailLoop);

        for (int u = 0; u < unroll; u++) {
            emitter.emitBroadcastI32BitsVec(code, identityBits, accs[u]);
        }

        code.labelBinding(mainLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(combineAccs);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadI32Vec(code, addrSlot, off, ptrTmp, vecTmp);
            if (isMin) {
                emitter.emitMinI32Vec(code, accs[u], vecTmp, accs[u]);
            } else {
                emitter.emitMaxI32Vec(code, accs[u], vecTmp, accs[u]);
            }
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(combineAccs);
        for (int step = 1; step < unroll; step <<= 1) {
            for (int u = 0; u + step < unroll; u += step * 2) {
                if (isMin) {
                    emitter.emitMinI32Vec(code, accs[u], accs[u + step], accs[u]);
                } else {
                    emitter.emitMaxI32Vec(code, accs[u], accs[u + step], accs[u]);
                }
            }
        }

        code.labelBinding(singleVecLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(horizontalReduce);
        emitter.emitLoadI32Vec(code, addrSlot, off, ptrTmp, vecTmp);
        if (isMin) {
            emitter.emitMinI32Vec(code, accs[0], vecTmp, accs[0]);
        } else {
            emitter.emitMaxI32Vec(code, accs[0], vecTmp, accs[0]);
        }
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(horizontalReduce);
        if (isMin) {
            emitter.emitHorizontalMinToI32(code, accs[0], scalarAcc);
        } else {
            emitter.emitHorizontalMaxToI32(code, accs[0], scalarAcc);
        }

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(countSlot);
        code.if_icmpge(done);
        code.iload(scalarAcc);
        emitScalarLoadElement(code, emitter, ElementType.I32, addrSlot, off);
        code.invokestatic(CD_MATH, isMin ? "min" : "max", isMin ? MTD_MATH_MIN_I : MTD_MATH_MAX_I);
        code.istore(scalarAcc);
        incrementOffset(code, off, ElementType.I32.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.iload(scalarAcc);
        code.ireturn();
    }

    public static void emitSumF64Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrSlot,
            int countSlot,
            int firstScratchSlot) {
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = spec.vectorBytesA();

        int s = firstScratchSlot;
        int ind = s++;
        int scalarAcc = s;
        s += 2;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int vecTmp = s++;
        int[] accs = new int[unroll];
        for (int i = 0; i < unroll; i++) {
            accs[i] = s++;
        }

        Label mainLoop = code.newLabel();
        Label combineAccs = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label horizontalReduce = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();

        code.iconst_0();
        code.istore(ind);
        code.dconst_0();
        code.dstore(scalarAcc);
        code.lconst_0();
        code.lstore(off);

        code.iload(countSlot);
        code.loadConstant(width);
        code.if_icmplt(tailLoop);

        for (int u = 0; u < unroll; u++) {
            emitter.emitBroadcastF64BitsVec(code, 0L, accs[u]);
        }

        code.labelBinding(mainLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(combineAccs);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadF64Vec(code, addrSlot, off, ptrTmp, vecTmp);
            emitter.emitAddF64Vec(code, accs[u], vecTmp, accs[u]);
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(combineAccs);
        for (int step = 1; step < unroll; step <<= 1) {
            for (int u = 0; u + step < unroll; u += step * 2) {
                emitter.emitAddF64Vec(code, accs[u], accs[u + step], accs[u]);
            }
        }

        code.labelBinding(singleVecLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(horizontalReduce);
        emitter.emitLoadF64Vec(code, addrSlot, off, ptrTmp, vecTmp);
        emitter.emitAddF64Vec(code, accs[0], vecTmp, accs[0]);
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(horizontalReduce);
        emitter.emitHorizontalSumToF64(code, accs[0], scalarAcc);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(countSlot);
        code.if_icmpge(done);
        code.dload(scalarAcc);
        emitScalarLoadF64(code, emitter, addrSlot, off);
        code.dadd();
        code.dstore(scalarAcc);
        incrementOffset(code, off, ElementType.F64.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.dload(scalarAcc);
        code.dreturn();
    }

    public static void emitDotF64Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrASlot,
            int addrBSlot,
            int countSlot,
            int firstScratchSlot) {
        if (spec.kind() != KernelKind.DOT_PRODUCT) {
            throw new IllegalArgumentException("Expected DOT_PRODUCT spec, got: " + spec.kind());
        }
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytesA = spec.vectorBytesA();
        long vecBytesB = spec.vectorBytesB();

        int s = firstScratchSlot;
        int ind = s++;
        int scalarAcc = s;
        s += 2;
        int offA = s;
        s += 2;
        int offB = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int vecA = s++;
        int vecB = s++;
        int vecTmp = s++;
        int[] accs = new int[unroll];
        for (int i = 0; i < unroll; i++) {
            accs[i] = s++;
        }

        Label mainLoop = code.newLabel();
        Label combineAccs = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label horizontalReduce = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();

        code.iconst_0();
        code.istore(ind);
        code.dconst_0();
        code.dstore(scalarAcc);
        code.lconst_0();
        code.lstore(offA);
        code.lconst_0();
        code.lstore(offB);

        code.iload(countSlot);
        code.loadConstant(width);
        code.if_icmplt(tailLoop);

        for (int u = 0; u < unroll; u++) {
            emitter.emitBroadcastF64BitsVec(code, 0L, accs[u]);
        }

        code.labelBinding(mainLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(combineAccs);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadF64Vec(code, addrASlot, offA, ptrTmp, vecA);
            emitter.emitLoadF64Vec(code, addrBSlot, offB, ptrTmp, vecB);
            emitter.emitMulAccF64Vec(code, vecA, vecB, accs[u], vecTmp);
            incrementOffset(code, offA, vecBytesA);
            incrementOffset(code, offB, vecBytesB);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(combineAccs);
        for (int step = 1; step < unroll; step <<= 1) {
            for (int u = 0; u + step < unroll; u += step * 2) {
                emitter.emitAddF64Vec(code, accs[u], accs[u + step], accs[u]);
            }
        }

        code.labelBinding(singleVecLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(horizontalReduce);
        emitter.emitLoadF64Vec(code, addrASlot, offA, ptrTmp, vecA);
        emitter.emitLoadF64Vec(code, addrBSlot, offB, ptrTmp, vecB);
        emitter.emitMulAccF64Vec(code, vecA, vecB, accs[0], vecTmp);
        incrementOffset(code, offA, vecBytesA);
        incrementOffset(code, offB, vecBytesB);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(horizontalReduce);
        emitter.emitHorizontalSumToF64(code, accs[0], scalarAcc);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(countSlot);
        code.if_icmpge(done);
        code.dload(scalarAcc);
        emitScalarLoadF64(code, emitter, addrASlot, offA);
        emitScalarLoadF64(code, emitter, addrBSlot, offB);
        code.dmul();
        code.dadd();
        code.dstore(scalarAcc);
        incrementOffset(code, offA, ElementType.F64.byteSize);
        incrementOffset(code, offB, ElementType.F64.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.dload(scalarAcc);
        code.dreturn();
    }

    public static void emitBinaryF64Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrASlot,
            int addrBSlot,
            int addrOutSlot,
            int countSlot,
            int firstScratchSlot) {
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = (long) width * ElementType.F64.byteSize;
        int strip = stripSizeFor(ElementType.F64, 3);

        int s = firstScratchSlot;
        int ind = s++;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int vecA = s++;
        int vecB = s++;
        int vecOut = s++;
        int remaining = s++;
        int limit = s++;

        Label outerStrip = code.newLabel();
        Label stripBody = code.newLabel();
        Label mainLoop = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();
        Label useStrip = code.newLabel();
        Label doneReturn = code.newLabel();

        code.lconst_0();
        code.lstore(off);
        code.iload(countSlot);
        code.ifle(doneReturn);
        code.iload(countSlot);
        code.istore(remaining);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpgt(outerStrip);
        code.iload(remaining);
        code.istore(limit);
        code.iconst_0();
        code.istore(remaining);
        code.goto_(stripBody);

        code.labelBinding(outerStrip);
        code.loadConstant(strip);
        code.istore(limit);

        code.labelBinding(stripBody);
        code.iconst_0();
        code.istore(ind);

        code.labelBinding(mainLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(singleVecLoop);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadF64Vec(code, addrASlot, off, ptrTmp, vecA);
            emitter.emitLoadF64Vec(code, addrBSlot, off, ptrTmp, vecB);
            emitter.emitBinaryF64Vec(code, spec.kind(), vecA, vecB, vecOut);
            emitter.emitStoreF64Vec(code, addrOutSlot, off, ptrTmp, vecOut);
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(singleVecLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(tailLoop);
        emitter.emitLoadF64Vec(code, addrASlot, off, ptrTmp, vecA);
        emitter.emitLoadF64Vec(code, addrBSlot, off, ptrTmp, vecB);
        emitter.emitBinaryF64Vec(code, spec.kind(), vecA, vecB, vecOut);
        emitter.emitStoreF64Vec(code, addrOutSlot, off, ptrTmp, vecOut);
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(limit);
        code.if_icmpge(done);
        emitter.emitUnsafeRef(code);
        code.aconst_null();
        code.lload(addrOutSlot);
        code.lload(off);
        code.ladd();
        emitScalarLoadF64(code, emitter, addrASlot, off);
        emitScalarLoadF64(code, emitter, addrBSlot, off);
        switch (spec.kind()) {
            case BINARY_ADD -> code.dadd();
            case BINARY_SUB -> code.dsub();
            case BINARY_MUL -> code.dmul();
            case BINARY_DIV -> code.ddiv();
            case BINARY_MIN -> code.invokestatic(CD_MATH, "min", MTD_MATH_MIN_D);
            case BINARY_MAX -> code.invokestatic(CD_MATH, "max", MTD_MATH_MAX_D);
            default -> throw new IllegalArgumentException("Unexpected binary F64 kind: " + spec.kind());
        }
        code.invokestatic(CD_DOUBLE_WRAPPER, "doubleToRawLongBits", MTD_DOUBLE_TO_RAW_LONG_BITS);
        code.invokevirtual(CD_UNSAFE, "putLongUnaligned", MTD_PUT_LONG_UNALIGNED);
        incrementOffset(code, off, ElementType.F64.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.iload(remaining);
        code.iload(limit);
        code.isub();
        code.istore(remaining);
        code.iload(remaining);
        code.ifle(doneReturn);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpge(useStrip);
        code.iload(remaining);
        code.istore(limit);
        code.goto_(stripBody);
        code.labelBinding(useStrip);
        code.loadConstant(strip);
        code.istore(limit);
        code.goto_(stripBody);

        code.labelBinding(doneReturn);
        code.return_(TypeKind.VOID);
    }

    public static void emitFmaF64Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrASlot,
            int addrBSlot,
            int addrCSlot,
            int addrOutSlot,
            int countSlot,
            int firstScratchSlot) {
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = (long) width * ElementType.F64.byteSize;
        int strip = stripSizeFor(ElementType.F64, 4);

        int s = firstScratchSlot;
        int ind = s++;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int vecA = s++;
        int vecB = s++;
        int vecC = s++;
        int vecOut = s++;
        int remaining = s++;
        int limit = s++;

        Label outerStrip = code.newLabel();
        Label stripBody = code.newLabel();
        Label mainLoop = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();
        Label useStrip = code.newLabel();
        Label doneReturn = code.newLabel();

        code.lconst_0();
        code.lstore(off);
        code.iload(countSlot);
        code.ifle(doneReturn);
        code.iload(countSlot);
        code.istore(remaining);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpgt(outerStrip);
        code.iload(remaining);
        code.istore(limit);
        code.iconst_0();
        code.istore(remaining);
        code.goto_(stripBody);

        code.labelBinding(outerStrip);
        code.loadConstant(strip);
        code.istore(limit);

        code.labelBinding(stripBody);
        code.iconst_0();
        code.istore(ind);

        code.labelBinding(mainLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(singleVecLoop);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadF64Vec(code, addrASlot, off, ptrTmp, vecA);
            emitter.emitLoadF64Vec(code, addrBSlot, off, ptrTmp, vecB);
            emitter.emitLoadF64Vec(code, addrCSlot, off, ptrTmp, vecC);
            emitter.emitTernaryFmaF64Vec(code, vecA, vecB, vecC, vecOut);
            emitter.emitStoreF64Vec(code, addrOutSlot, off, ptrTmp, vecOut);
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(singleVecLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(tailLoop);
        emitter.emitLoadF64Vec(code, addrASlot, off, ptrTmp, vecA);
        emitter.emitLoadF64Vec(code, addrBSlot, off, ptrTmp, vecB);
        emitter.emitLoadF64Vec(code, addrCSlot, off, ptrTmp, vecC);
        emitter.emitTernaryFmaF64Vec(code, vecA, vecB, vecC, vecOut);
        emitter.emitStoreF64Vec(code, addrOutSlot, off, ptrTmp, vecOut);
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(limit);
        code.if_icmpge(done);
        emitter.emitUnsafeRef(code);
        code.aconst_null();
        code.lload(addrOutSlot);
        code.lload(off);
        code.ladd();
        emitScalarLoadF64(code, emitter, addrASlot, off);
        emitScalarLoadF64(code, emitter, addrBSlot, off);
        emitScalarLoadF64(code, emitter, addrCSlot, off);
        code.invokestatic(CD_MATH, "fma", MTD_MATH_FMA_D);
        code.invokestatic(CD_DOUBLE_WRAPPER, "doubleToRawLongBits", MTD_DOUBLE_TO_RAW_LONG_BITS);
        code.invokevirtual(CD_UNSAFE, "putLongUnaligned", MTD_PUT_LONG_UNALIGNED);
        incrementOffset(code, off, ElementType.F64.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.iload(remaining);
        code.iload(limit);
        code.isub();
        code.istore(remaining);
        code.iload(remaining);
        code.ifle(doneReturn);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpge(useStrip);
        code.iload(remaining);
        code.istore(limit);
        code.goto_(stripBody);
        code.labelBinding(useStrip);
        code.loadConstant(strip);
        code.istore(limit);
        code.goto_(stripBody);

        code.labelBinding(doneReturn);
        code.return_(TypeKind.VOID);
    }

    private static void emitScalarLoadF64(CodeBuilder code, IntrinsicEmitter emitter, int addrSlot, int offsetSlot) {
        emitter.emitUnsafeRef(code);
        code.aconst_null();
        code.lload(addrSlot);
        code.lload(offsetSlot);
        code.ladd();
        code.invokevirtual(CD_UNSAFE, "getLongUnaligned", MTD_GET_LONG_UNALIGNED);
        code.invokestatic(CD_DOUBLE_WRAPPER, "longBitsToDouble", MTD_LONG_BITS_TO_DOUBLE);
    }

    public static void emitAxpyF64Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int alphaSlot,
            int addrXSlot,
            int addrYSlot,
            int addrDstSlot,
            int countSlot,
            int firstScratchSlot) {
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = (long) width * ElementType.F64.byteSize;
        int strip = stripSizeFor(ElementType.F64, 3);

        int s = firstScratchSlot;
        int ind = s++;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int alphaVec = s++;
        int vecX = s++;
        int vecY = s++;
        int vecOut = s++;
        int remaining = s++;
        int limit = s++;

        Label outerStrip = code.newLabel();
        Label stripBody = code.newLabel();
        Label mainLoop = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();
        Label useStrip = code.newLabel();
        Label doneReturn = code.newLabel();

        code.lconst_0();
        code.lstore(off);
        code.iload(countSlot);
        code.ifle(doneReturn);
        code.iload(countSlot);
        code.istore(remaining);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpgt(outerStrip);
        code.iload(remaining);
        code.istore(limit);
        code.iconst_0();
        code.istore(remaining);
        code.goto_(stripBody);

        code.labelBinding(outerStrip);
        code.loadConstant(strip);
        code.istore(limit);

        code.labelBinding(stripBody);
        code.iconst_0();
        code.istore(ind);
        emitter.emitBroadcastF64Vec(code, alphaSlot, alphaVec);

        code.labelBinding(mainLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(singleVecLoop);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadF64Vec(code, addrXSlot, off, ptrTmp, vecX);
            emitter.emitLoadF64Vec(code, addrYSlot, off, ptrTmp, vecY);
            emitter.emitBinaryF64Vec(code, KernelKind.BINARY_MUL, alphaVec, vecX, vecOut);
            emitter.emitAddF64Vec(code, vecOut, vecY, vecOut);
            emitter.emitStoreF64Vec(code, addrDstSlot, off, ptrTmp, vecOut);
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(singleVecLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(tailLoop);
        emitter.emitLoadF64Vec(code, addrXSlot, off, ptrTmp, vecX);
        emitter.emitLoadF64Vec(code, addrYSlot, off, ptrTmp, vecY);
        emitter.emitBinaryF64Vec(code, KernelKind.BINARY_MUL, alphaVec, vecX, vecOut);
        emitter.emitAddF64Vec(code, vecOut, vecY, vecOut);
        emitter.emitStoreF64Vec(code, addrDstSlot, off, ptrTmp, vecOut);
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(limit);
        code.if_icmpge(done);
        emitter.emitUnsafeRef(code);
        code.aconst_null();
        code.lload(addrDstSlot);
        code.lload(off);
        code.ladd();
        code.dload(alphaSlot);
        emitScalarLoadF64(code, emitter, addrXSlot, off);
        code.dmul();
        emitScalarLoadF64(code, emitter, addrYSlot, off);
        code.dadd();
        code.invokestatic(CD_DOUBLE_WRAPPER, "doubleToRawLongBits", MTD_DOUBLE_TO_RAW_LONG_BITS);
        code.invokevirtual(CD_UNSAFE, "putLongUnaligned", MTD_PUT_LONG_UNALIGNED);
        incrementOffset(code, off, ElementType.F64.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.iload(remaining);
        code.iload(limit);
        code.isub();
        code.istore(remaining);
        code.iload(remaining);
        code.ifle(doneReturn);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpge(useStrip);
        code.iload(remaining);
        code.istore(limit);
        code.goto_(stripBody);
        code.labelBinding(useStrip);
        code.loadConstant(strip);
        code.istore(limit);
        code.goto_(stripBody);

        code.labelBinding(doneReturn);
        code.return_(TypeKind.VOID);
    }

    public static void emitScaleF64Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int alphaSlot,
            int addrXSlot,
            int addrDstSlot,
            int countSlot,
            int firstScratchSlot) {
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = (long) width * ElementType.F64.byteSize;
        int strip = stripSizeFor(ElementType.F64, 2);

        int s = firstScratchSlot;
        int ind = s++;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int alphaVec = s++;
        int vecX = s++;
        int vecOut = s++;
        int remaining = s++;
        int limit = s++;

        Label outerStrip = code.newLabel();
        Label stripBody = code.newLabel();
        Label mainLoop = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();
        Label useStrip = code.newLabel();
        Label doneReturn = code.newLabel();

        code.lconst_0();
        code.lstore(off);
        code.iload(countSlot);
        code.ifle(doneReturn);
        code.iload(countSlot);
        code.istore(remaining);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpgt(outerStrip);
        code.iload(remaining);
        code.istore(limit);
        code.iconst_0();
        code.istore(remaining);
        code.goto_(stripBody);

        code.labelBinding(outerStrip);
        code.loadConstant(strip);
        code.istore(limit);

        code.labelBinding(stripBody);
        code.iconst_0();
        code.istore(ind);
        emitter.emitBroadcastF64Vec(code, alphaSlot, alphaVec);

        code.labelBinding(mainLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(singleVecLoop);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadF64Vec(code, addrXSlot, off, ptrTmp, vecX);
            emitter.emitBinaryF64Vec(code, KernelKind.BINARY_MUL, alphaVec, vecX, vecOut);
            emitter.emitStoreF64Vec(code, addrDstSlot, off, ptrTmp, vecOut);
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(singleVecLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(tailLoop);
        emitter.emitLoadF64Vec(code, addrXSlot, off, ptrTmp, vecX);
        emitter.emitBinaryF64Vec(code, KernelKind.BINARY_MUL, alphaVec, vecX, vecOut);
        emitter.emitStoreF64Vec(code, addrDstSlot, off, ptrTmp, vecOut);
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(limit);
        code.if_icmpge(done);
        emitter.emitUnsafeRef(code);
        code.aconst_null();
        code.lload(addrDstSlot);
        code.lload(off);
        code.ladd();
        code.dload(alphaSlot);
        emitScalarLoadF64(code, emitter, addrXSlot, off);
        code.dmul();
        code.invokestatic(CD_DOUBLE_WRAPPER, "doubleToRawLongBits", MTD_DOUBLE_TO_RAW_LONG_BITS);
        code.invokevirtual(CD_UNSAFE, "putLongUnaligned", MTD_PUT_LONG_UNALIGNED);
        incrementOffset(code, off, ElementType.F64.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.iload(remaining);
        code.iload(limit);
        code.isub();
        code.istore(remaining);
        code.iload(remaining);
        code.ifle(doneReturn);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpge(useStrip);
        code.iload(remaining);
        code.istore(limit);
        code.goto_(stripBody);
        code.labelBinding(useStrip);
        code.loadConstant(strip);
        code.istore(limit);
        code.goto_(stripBody);

        code.labelBinding(doneReturn);
        code.return_(TypeKind.VOID);
    }

    public static void emitSumI64Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrSlot,
            int countSlot,
            int firstScratchSlot) {
        if (spec.kind() != KernelKind.REDUCE_SUM) {
            throw new IllegalArgumentException("Expected REDUCE_SUM spec, got: " + spec.kind());
        }
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = spec.vectorBytesA();

        int s = firstScratchSlot;
        int ind = s++;
        int scalarAcc = s;
        s += 2;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int vecTmp = s++;
        int[] accs = new int[unroll];
        for (int i = 0; i < unroll; i++) {
            accs[i] = s++;
        }

        Label mainLoop = code.newLabel();
        Label combineAccs = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label horizontalReduce = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();

        code.iconst_0();
        code.istore(ind);
        code.lconst_0();
        code.lstore(scalarAcc);
        code.lconst_0();
        code.lstore(off);

        code.iload(countSlot);
        code.loadConstant(width);
        code.if_icmplt(tailLoop);

        for (int u = 0; u < unroll; u++) {
            emitter.emitBroadcastI64BitsVec(code, 0L, accs[u]);
        }

        code.labelBinding(mainLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(combineAccs);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadI64Vec(code, addrSlot, off, ptrTmp, vecTmp);
            emitter.emitAddI64Vec(code, accs[u], vecTmp, accs[u]);
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(combineAccs);
        for (int step = 1; step < unroll; step <<= 1) {
            for (int u = 0; u + step < unroll; u += step * 2) {
                emitter.emitAddI64Vec(code, accs[u], accs[u + step], accs[u]);
            }
        }

        code.labelBinding(singleVecLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(horizontalReduce);
        emitter.emitLoadI64Vec(code, addrSlot, off, ptrTmp, vecTmp);
        emitter.emitAddI64Vec(code, accs[0], vecTmp, accs[0]);
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(horizontalReduce);
        emitter.emitHorizontalSumToI64(code, accs[0], scalarAcc);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(countSlot);
        code.if_icmpge(done);
        code.lload(scalarAcc);
        emitScalarLoadI64(code, emitter, addrSlot, off);
        code.ladd();
        code.lstore(scalarAcc);
        incrementOffset(code, off, ElementType.I64.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.lload(scalarAcc);
        code.lreturn();
    }
    public static void emitBinaryI64Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrASlot,
            int addrBSlot,
            int addrOutSlot,
            int countSlot,
            int firstScratchSlot) {
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = (long) width * ElementType.I64.byteSize;
        int strip = stripSizeFor(ElementType.I64, 3);

        int s = firstScratchSlot;
        int ind = s++;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int vecA = s++;
        int vecB = s++;
        int vecOut = s++;
        int remaining = s++;
        int limit = s++;

        Label outerStrip = code.newLabel();
        Label stripBody = code.newLabel();
        Label mainLoop = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();
        Label useStrip = code.newLabel();
        Label doneReturn = code.newLabel();

        code.lconst_0();
        code.lstore(off);
        code.iload(countSlot);
        code.ifle(doneReturn);
        code.iload(countSlot);
        code.istore(remaining);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpgt(outerStrip);
        code.iload(remaining);
        code.istore(limit);
        code.iconst_0();
        code.istore(remaining);
        code.goto_(stripBody);

        code.labelBinding(outerStrip);
        code.loadConstant(strip);
        code.istore(limit);

        code.labelBinding(stripBody);
        code.iconst_0();
        code.istore(ind);

        code.labelBinding(mainLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(singleVecLoop);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadI64Vec(code, addrASlot, off, ptrTmp, vecA);
            emitter.emitLoadI64Vec(code, addrBSlot, off, ptrTmp, vecB);
            emitter.emitBinaryI64Vec(code, spec.kind(), vecA, vecB, vecOut);
            emitter.emitStoreI64Vec(code, addrOutSlot, off, ptrTmp, vecOut);
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(singleVecLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(tailLoop);
        emitter.emitLoadI64Vec(code, addrASlot, off, ptrTmp, vecA);
        emitter.emitLoadI64Vec(code, addrBSlot, off, ptrTmp, vecB);
        emitter.emitBinaryI64Vec(code, spec.kind(), vecA, vecB, vecOut);
        emitter.emitStoreI64Vec(code, addrOutSlot, off, ptrTmp, vecOut);
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(limit);
        code.if_icmpge(done);
        emitter.emitUnsafeRef(code);
        code.aconst_null();
        code.lload(addrOutSlot);
        code.lload(off);
        code.ladd();
        emitScalarLoadI64(code, emitter, addrASlot, off);
        emitScalarLoadI64(code, emitter, addrBSlot, off);
        switch (spec.kind()) {
            case BINARY_ADD -> code.ladd();
            case BINARY_SUB -> code.lsub();
            case BINARY_MUL -> code.lmul();
            case BINARY_AND -> code.land();
            case BINARY_OR -> code.lor();
            case BINARY_XOR -> code.lxor();
            default -> throw new IllegalArgumentException("Unexpected binary I64 kind: " + spec.kind());
        }
        code.invokevirtual(CD_UNSAFE, "putLongUnaligned", MTD_PUT_LONG_UNALIGNED);
        incrementOffset(code, off, ElementType.I64.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.iload(remaining);
        code.iload(limit);
        code.isub();
        code.istore(remaining);
        code.iload(remaining);
        code.ifle(doneReturn);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpge(useStrip);
        code.iload(remaining);
        code.istore(limit);
        code.goto_(stripBody);
        code.labelBinding(useStrip);
        code.loadConstant(strip);
        code.istore(limit);
        code.goto_(stripBody);

        code.labelBinding(doneReturn);
        code.return_(TypeKind.VOID);
    }
    private static void emitScalarLoadI64(CodeBuilder code, IntrinsicEmitter emitter, int addrSlot, int offsetSlot) {
        emitter.emitUnsafeRef(code);
        code.aconst_null();
        code.lload(addrSlot);
        code.lload(offsetSlot);
        code.ladd();
        code.invokevirtual(CD_UNSAFE, "getLongUnaligned", MTD_GET_LONG_UNALIGNED);
    }

    public static void emitDotI16Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrASlot,
            int addrBSlot,
            int countSlot,
            int biasSlot,
            int firstScratchSlot) {
        KernelKind kind = spec.kind();
        if (kind != KernelKind.DOT_I16_I16 && kind != KernelKind.DOT_U16_U16 && kind != KernelKind.DOT_U16_I16) {
            throw new IllegalArgumentException("Expected I16 dot spec, got: " + kind);
        }
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = (long) width * ElementType.I16.byteSize;
        boolean widenedShort = emitter.hasWidenedShortLoad();

        int s = firstScratchSlot;
        int ind = s++;
        int scalarAcc = s++;
        int offA = s;
        s += 2;
        int offB = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int vecA = s++;
        int vecB = s++;
        int vecTmp = s++;
        int[] accLows = new int[unroll];
        int[] accHighs = new int[unroll];
        for (int i = 0; i < unroll; i++) {
            accLows[i] = s++;
            accHighs[i] = s++;
        }

        Label mainLoop = code.newLabel();
        Label combineAccs = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label horizontalReduce = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();

        code.iconst_0();
        code.istore(ind);
        code.iconst_0();
        code.istore(scalarAcc);
        code.lconst_0();
        code.lstore(offA);
        code.lconst_0();
        code.lstore(offB);

        code.iload(countSlot);
        code.loadConstant(width);
        code.if_icmplt(tailLoop);

        for (int u = 0; u < unroll; u++) {
            emitter.emitZeroI32Vec(code, accLows[u]);
            emitter.emitZeroI32Vec(code, accHighs[u]);
        }

        code.labelBinding(mainLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(combineAccs);
        for (int u = 0; u < unroll; u++) {
            if (widenedShort) {
                emitter.emitLoadWidenedShortToI32(code, spec.inputAType(), addrASlot, offA, 0L, ptrTmp, vecA);
                emitter.emitLoadWidenedShortToI32(code, spec.inputBType(), addrBSlot, offB, 0L, ptrTmp, vecB);
                emitter.emitMulAccI32Vec(code, vecA, vecB, accLows[u], vecTmp);
                emitter.emitLoadWidenedShortToI32(code, spec.inputAType(), addrASlot, offA, 16L, ptrTmp, vecA);
                emitter.emitLoadWidenedShortToI32(code, spec.inputBType(), addrBSlot, offB, 16L, ptrTmp, vecB);
                emitter.emitMulAccI32Vec(code, vecA, vecB, accHighs[u], vecTmp);
            } else {
                emitter.emitLoadI16Vec(code, addrASlot, offA, ptrTmp, vecA);
                emitter.emitLoadI16Vec(code, addrBSlot, offB, ptrTmp, vecB);
                emitWidenMulAccI16(code, emitter, kind, vecA, vecB, accLows[u], accHighs[u]);
            }
            incrementOffset(code, offA, vecBytes);
            incrementOffset(code, offB, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(combineAccs);
        for (int step = 1; step < unroll; step <<= 1) {
            for (int u = 0; u + step < unroll; u += step * 2) {
                emitter.emitAddI32Vec(code, accLows[u], accLows[u + step], accLows[u]);
                emitter.emitAddI32Vec(code, accHighs[u], accHighs[u + step], accHighs[u]);
            }
        }

        code.labelBinding(singleVecLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(horizontalReduce);
        if (widenedShort) {
            emitter.emitLoadWidenedShortToI32(code, spec.inputAType(), addrASlot, offA, 0L, ptrTmp, vecA);
            emitter.emitLoadWidenedShortToI32(code, spec.inputBType(), addrBSlot, offB, 0L, ptrTmp, vecB);
            emitter.emitMulAccI32Vec(code, vecA, vecB, accLows[0], vecTmp);
            emitter.emitLoadWidenedShortToI32(code, spec.inputAType(), addrASlot, offA, 16L, ptrTmp, vecA);
            emitter.emitLoadWidenedShortToI32(code, spec.inputBType(), addrBSlot, offB, 16L, ptrTmp, vecB);
            emitter.emitMulAccI32Vec(code, vecA, vecB, accHighs[0], vecTmp);
        } else {
            emitter.emitLoadI16Vec(code, addrASlot, offA, ptrTmp, vecA);
            emitter.emitLoadI16Vec(code, addrBSlot, offB, ptrTmp, vecB);
            emitWidenMulAccI16(code, emitter, kind, vecA, vecB, accLows[0], accHighs[0]);
        }
        incrementOffset(code, offA, vecBytes);
        incrementOffset(code, offB, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(horizontalReduce);
        emitter.emitHorizontalSumToI32(code, accLows[0], scalarAcc);
        emitter.emitHorizontalSumToI32(code, accHighs[0], scalarAcc);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(countSlot);
        code.if_icmpge(done);
        code.iload(scalarAcc);
        emitScalarLoadElement(code, emitter, spec.inputAType(), addrASlot, offA);
        emitScalarLoadElement(code, emitter, spec.inputBType(), addrBSlot, offB);
        code.imul();
        code.iadd();
        code.istore(scalarAcc);
        incrementOffset(code, offA, ElementType.I16.byteSize);
        incrementOffset(code, offB, ElementType.I16.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.iload(scalarAcc);
        if (spec.hasBias()) {
            code.iload(biasSlot);
            code.iadd();
        }
        code.ireturn();
    }

    private static void emitWidenMulAccI16(
            CodeBuilder code, IntrinsicEmitter emitter, KernelKind kind,
            int vecASlot, int vecBSlot, int accLowSlot, int accHighSlot) {
        if (kind == KernelKind.DOT_I16_I16) {
            emitter.emitWidenMulAccI16I16ToI32(code, vecASlot, vecBSlot, accLowSlot, accHighSlot);
        } else if (kind == KernelKind.DOT_U16_U16) {
            emitter.emitWidenMulAccU16U16ToI32(code, vecASlot, vecBSlot, accLowSlot, accHighSlot);
        } else if (kind == KernelKind.DOT_U16_I16) {
            emitter.emitWidenMulAccU16I16ToI32(code, vecASlot, vecBSlot, accLowSlot, accHighSlot);
        } else {
            throw new IllegalArgumentException("Unexpected I16 dot kind: " + kind);
        }
    }

    public static void emitSumI16Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrSlot,
            int countSlot,
            int firstScratchSlot) {
        KernelKind kind = spec.kind();
        if (kind != KernelKind.SUM_I16 && kind != KernelKind.SUM_U16) {
            throw new IllegalArgumentException("Expected I16 sum spec, got: " + kind);
        }
        boolean signed = kind == KernelKind.SUM_I16;
        ElementType srcType = signed ? ElementType.I16 : ElementType.U16;
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = (long) width * ElementType.I16.byteSize;
        boolean widenedShort = emitter.hasWidenedShortLoad();

        int s = firstScratchSlot;
        int ind = s++;
        int scalarAcc = s++;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int vecTmp = s++;
        int[] accLows = new int[unroll];
        int[] accHighs = new int[unroll];
        for (int i = 0; i < unroll; i++) {
            accLows[i] = s++;
            accHighs[i] = s++;
        }

        Label mainLoop = code.newLabel();
        Label combineAccs = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label horizontalReduce = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();

        code.iconst_0();
        code.istore(ind);
        code.iconst_0();
        code.istore(scalarAcc);
        code.lconst_0();
        code.lstore(off);

        code.iload(countSlot);
        code.loadConstant(width);
        code.if_icmplt(tailLoop);

        for (int u = 0; u < unroll; u++) {
            emitter.emitZeroI32Vec(code, accLows[u]);
            emitter.emitZeroI32Vec(code, accHighs[u]);
        }

        code.labelBinding(mainLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(combineAccs);
        for (int u = 0; u < unroll; u++) {
            if (widenedShort) {
                emitter.emitLoadWidenedShortToI32(code, srcType, addrSlot, off, 0L, ptrTmp, vecTmp);
                emitter.emitAddI32Vec(code, accLows[u], vecTmp, accLows[u]);
                emitter.emitLoadWidenedShortToI32(code, srcType, addrSlot, off, 16L, ptrTmp, vecTmp);
                emitter.emitAddI32Vec(code, accHighs[u], vecTmp, accHighs[u]);
            } else {
                emitter.emitLoadI16Vec(code, addrSlot, off, ptrTmp, vecTmp);
                if (signed) {
                    emitter.emitWidenAddI16ToI32(code, vecTmp, accLows[u], accHighs[u]);
                } else {
                    emitter.emitWidenAddU16ToI32(code, vecTmp, accLows[u], accHighs[u]);
                }
            }
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(combineAccs);
        for (int step = 1; step < unroll; step <<= 1) {
            for (int u = 0; u + step < unroll; u += step * 2) {
                emitter.emitAddI32Vec(code, accLows[u], accLows[u + step], accLows[u]);
                emitter.emitAddI32Vec(code, accHighs[u], accHighs[u + step], accHighs[u]);
            }
        }

        code.labelBinding(singleVecLoop);
        code.iload(countSlot);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(horizontalReduce);
        if (widenedShort) {
            emitter.emitLoadWidenedShortToI32(code, srcType, addrSlot, off, 0L, ptrTmp, vecTmp);
            emitter.emitAddI32Vec(code, accLows[0], vecTmp, accLows[0]);
            emitter.emitLoadWidenedShortToI32(code, srcType, addrSlot, off, 16L, ptrTmp, vecTmp);
            emitter.emitAddI32Vec(code, accHighs[0], vecTmp, accHighs[0]);
        } else {
            emitter.emitLoadI16Vec(code, addrSlot, off, ptrTmp, vecTmp);
            if (signed) {
                emitter.emitWidenAddI16ToI32(code, vecTmp, accLows[0], accHighs[0]);
            } else {
                emitter.emitWidenAddU16ToI32(code, vecTmp, accLows[0], accHighs[0]);
            }
        }
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(horizontalReduce);
        emitter.emitHorizontalSumToI32(code, accLows[0], scalarAcc);
        emitter.emitHorizontalSumToI32(code, accHighs[0], scalarAcc);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(countSlot);
        code.if_icmpge(done);
        code.iload(scalarAcc);
        emitScalarLoadElement(code, emitter, srcType, addrSlot, off);
        code.iadd();
        code.istore(scalarAcc);
        incrementOffset(code, off, ElementType.I16.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.iload(scalarAcc);
        code.ireturn();
    }

    public static void emitBinaryI16Loop(
            CodeBuilder code,
            KernelSpec spec,
            IntrinsicEmitter emitter,
            int addrASlot,
            int addrBSlot,
            int addrOutSlot,
            int countSlot,
            int firstScratchSlot) {
        int width = spec.vectorWidth();
        int unroll = spec.unrollFactor();
        int mainStep = spec.mainStep();
        long vecBytes = (long) width * ElementType.I16.byteSize;
        int strip = stripSizeFor(ElementType.I16, 3);

        int s = firstScratchSlot;
        int ind = s++;
        int off = s;
        s += 2;
        int ptrTmp = s;
        s += 2;
        int vecA = s++;
        int vecB = s++;
        int vecOut = s++;
        int remaining = s++;
        int limit = s++;

        Label outerStrip = code.newLabel();
        Label stripBody = code.newLabel();
        Label mainLoop = code.newLabel();
        Label singleVecLoop = code.newLabel();
        Label tailLoop = code.newLabel();
        Label done = code.newLabel();
        Label useStrip = code.newLabel();
        Label doneReturn = code.newLabel();

        code.lconst_0();
        code.lstore(off);
        code.iload(countSlot);
        code.ifle(doneReturn);
        code.iload(countSlot);
        code.istore(remaining);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpgt(outerStrip);
        code.iload(remaining);
        code.istore(limit);
        code.iconst_0();
        code.istore(remaining);
        code.goto_(stripBody);

        code.labelBinding(outerStrip);
        code.loadConstant(strip);
        code.istore(limit);

        code.labelBinding(stripBody);
        code.iconst_0();
        code.istore(ind);

        code.labelBinding(mainLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(mainStep);
        code.if_icmplt(singleVecLoop);
        for (int u = 0; u < unroll; u++) {
            emitter.emitLoadI16Vec(code, addrASlot, off, ptrTmp, vecA);
            emitter.emitLoadI16Vec(code, addrBSlot, off, ptrTmp, vecB);
            emitter.emitBinaryI16Vec(code, spec.kind(), vecA, vecB, vecOut);
            emitter.emitStoreI16Vec(code, addrOutSlot, off, ptrTmp, vecOut);
            incrementOffset(code, off, vecBytes);
        }
        code.iinc(ind, mainStep);
        code.goto_(mainLoop);

        code.labelBinding(singleVecLoop);
        code.iload(limit);
        code.iload(ind);
        code.isub();
        code.loadConstant(width);
        code.if_icmplt(tailLoop);
        emitter.emitLoadI16Vec(code, addrASlot, off, ptrTmp, vecA);
        emitter.emitLoadI16Vec(code, addrBSlot, off, ptrTmp, vecB);
        emitter.emitBinaryI16Vec(code, spec.kind(), vecA, vecB, vecOut);
        emitter.emitStoreI16Vec(code, addrOutSlot, off, ptrTmp, vecOut);
        incrementOffset(code, off, vecBytes);
        code.iinc(ind, width);
        code.goto_(singleVecLoop);

        code.labelBinding(tailLoop);
        code.iload(ind);
        code.iload(limit);
        code.if_icmpge(done);
        emitter.emitUnsafeRef(code);
        code.aconst_null();
        code.lload(addrOutSlot);
        code.lload(off);
        code.ladd();
        emitScalarLoadElement(code, emitter, ElementType.I16, addrASlot, off);
        emitScalarLoadElement(code, emitter, ElementType.I16, addrBSlot, off);
        switch (spec.kind()) {
            case BINARY_ADD -> code.iadd();
            case BINARY_SUB -> code.isub();
            case BINARY_MUL -> code.imul();
            case BINARY_AND -> code.iand();
            case BINARY_OR -> code.ior();
            case BINARY_XOR -> code.ixor();
            default -> throw new IllegalArgumentException("Unexpected binary I16 kind: " + spec.kind());
        }
        code.i2s();
        code.invokevirtual(CD_UNSAFE, "putShortUnaligned", MTD_PUT_SHORT_UNALIGNED);
        incrementOffset(code, off, ElementType.I16.byteSize);
        code.iinc(ind, 1);
        code.goto_(tailLoop);

        code.labelBinding(done);
        code.iload(remaining);
        code.iload(limit);
        code.isub();
        code.istore(remaining);
        code.iload(remaining);
        code.ifle(doneReturn);
        code.iload(remaining);
        code.loadConstant(strip);
        code.if_icmpge(useStrip);
        code.iload(remaining);
        code.istore(limit);
        code.goto_(stripBody);
        code.labelBinding(useStrip);
        code.loadConstant(strip);
        code.istore(limit);
        code.goto_(stripBody);

        code.labelBinding(doneReturn);
        code.return_(TypeKind.VOID);
    }
    public static MethodHandle generateUnrolledDotKernel(KernelSpec spec) {
        if (spec.kind() != KernelKind.DOT_PRODUCT) {
            throw new IllegalArgumentException("Expected DOT_PRODUCT spec, got: " + spec.kind());
        }
        String internalName = VectorKernelGenerator.class.getPackageName().replace('.', '/')
                + "/GeneratedDotKernel$$" + System.nanoTime();
        ClassDesc owner = ClassDesc.ofInternalName(internalName);
        MethodTypeDesc mtd = spec.hasBias()
                ? MethodTypeDesc.of(CD_INT, CD_LONG, CD_LONG, CD_INT, CD_INT)
                : MethodTypeDesc.of(CD_INT, CD_LONG, CD_LONG, CD_INT);
        int unroll = spec.unrollFactor();
        int width = spec.vectorWidth();
        int mainStep = spec.mainStep();
        int biasSlot = spec.hasBias() ? 5 : -1;
        int firstScratch = spec.hasBias() ? 6 : 5;

        byte[] bytes = ClassFile.of().build(owner, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            cb.withSuperclass(CD_OBJECT);
            cb.withMethod("dot", mtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                mb.with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(CD_FORCE_INLINE)));
                mb.withCode(code -> {
                    int ind = firstScratch;
                    int offA = ind + 1;
                    int offB = offA + 2;
                    int accBase = offB + 2;
                    int accCount = Math.max(1, unroll);

                    Label singleVecCheck = code.newLabel();
                    Label mainLoop = code.newLabel();
                    Label combine = code.newLabel();
                    Label tailLoop = code.newLabel();
                    Label done = code.newLabel();

                    code.iconst_0();
                    code.istore(ind);
                    code.lconst_0();
                    code.lstore(offA);
                    code.lconst_0();
                    code.lstore(offB);
                    for (int a = 0; a < accCount; a++) {
                        code.iconst_0();
                        code.istore(accBase + a);
                    }

                    code.iload(4);
                    code.loadConstant(mainStep);
                    code.if_icmplt(singleVecCheck);

                    code.labelBinding(mainLoop);
                    code.iload(4);
                    code.iload(ind);
                    code.isub();
                    code.loadConstant(mainStep);
                    code.if_icmplt(combine);
                    for (int u = 0; u < unroll; u++) {
                        for (int lane = 0; lane < width; lane++) {
                            int accSlot = accBase + u;
                            code.iload(accSlot);
                            emitRawScalarLoadAt(code, owner, spec.inputAType(), 0, offA, (long) (u * width + lane) * spec.inputAType().byteSize);
                            emitRawScalarLoadAt(code, owner, spec.inputBType(), 2, offB, (long) (u * width + lane) * spec.inputBType().byteSize);
                            code.imul();
                            code.iadd();
                            code.istore(accSlot);
                        }
                    }
                    incrementOffset(code, offA, (long) mainStep * spec.inputAType().byteSize);
                    incrementOffset(code, offB, (long) mainStep * spec.inputBType().byteSize);
                    code.iinc(ind, mainStep);
                    code.goto_(mainLoop);

                    code.labelBinding(combine);
                    for (int a = 1; a < accCount; a++) {
                        code.iload(accBase);
                        code.iload(accBase + a);
                        code.iadd();
                        code.istore(accBase);
                    }
                    code.goto_(tailLoop);

                    code.labelBinding(singleVecCheck);
                    code.labelBinding(tailLoop);
                    code.iload(ind);
                    code.iload(4);
                    code.if_icmpge(done);
                    code.iload(accBase);
                    emitRawScalarLoadAt(code, owner, spec.inputAType(), 0, offA, 0L);
                    emitRawScalarLoadAt(code, owner, spec.inputBType(), 2, offB, 0L);
                    code.imul();
                    code.iadd();
                    code.istore(accBase);
                    incrementOffset(code, offA, spec.inputAType().byteSize);
                    incrementOffset(code, offB, spec.inputBType().byteSize);
                    code.iinc(ind, 1);
                    code.goto_(tailLoop);

                    code.labelBinding(done);
                    code.iload(accBase);
                    if (spec.hasBias()) {
                        code.iload(biasSlot);
                        code.iadd();
                    }
                    code.ireturn();
                });
            });
        });

        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup().defineHiddenClass(bytes, true);
            MethodType mt = spec.hasBias()
                    ? MethodType.methodType(int.class, long.class, long.class, int.class, int.class)
                    : MethodType.methodType(int.class, long.class, long.class, int.class);
            return lookup.findStatic(lookup.lookupClass(), "dot", mt);
        } catch (Throwable t) {
            throw new IllegalStateException("Failed to generate dot kernel for " + spec, t);
        }
    }

    private static void emitRawScalarLoadAt(CodeBuilder code, ClassDesc owner, ElementType type,
                                            int addrSlot, int offsetSlot, long extraBytes) {
        code.aconst_null();
        code.lload(addrSlot);
        code.lload(offsetSlot);
        code.ladd();
        if (extraBytes != 0L) {
            code.loadConstant(extraBytes);
            code.ladd();
        }
        switch (type) {
            case I8 -> code.invokestatic(CD_PUBLIC_UNSAFE, "getByte", MTD_GET_BYTE);
            case U8 -> {
                code.invokestatic(CD_PUBLIC_UNSAFE, "getByte", MTD_GET_BYTE);
                code.sipush(0xFF);
                code.iand();
            }
            case I16 -> code.invokestatic(CD_PUBLIC_UNSAFE, "getShortUnaligned", MTD_GET_SHORT_UNALIGNED);
            case U16 -> {
                code.invokestatic(CD_PUBLIC_UNSAFE, "getShortUnaligned", MTD_GET_SHORT_UNALIGNED);
                code.ldc(0xFFFF);
                code.iand();
            }
            case I32 -> code.invokestatic(CD_PUBLIC_UNSAFE, "getIntUnaligned", MTD_GET_INT_UNALIGNED);
            default -> throw new UnsupportedOperationException("Unsupported element type: " + type);
        }
    }

    private static void emitScalarLoadElement(CodeBuilder code, IntrinsicEmitter emitter,
                                              ElementType type, int addrSlot, int offsetSlot) {
        emitter.emitUnsafeRef(code);
        code.aconst_null();
        code.lload(addrSlot);
        code.lload(offsetSlot);
        code.ladd();
        switch (type) {
            case I8 -> code.invokevirtual(CD_UNSAFE, "getByte", MTD_GET_BYTE);
            case U8 -> {
                code.invokevirtual(CD_UNSAFE, "getByte", MTD_GET_BYTE);
                code.sipush(0xFF);
                code.iand();
            }
            case I16 -> code.invokevirtual(CD_UNSAFE, "getShortUnaligned", MTD_GET_SHORT_UNALIGNED);
            case U16 -> {
                code.invokevirtual(CD_UNSAFE, "getShortUnaligned", MTD_GET_SHORT_UNALIGNED);
                code.ldc(0xFFFF);
                code.iand();
            }
            case I32 -> code.invokevirtual(CD_UNSAFE, "getIntUnaligned", MTD_GET_INT_UNALIGNED);
            default -> throw new UnsupportedOperationException("Unsupported scalar element type: " + type);
        }
    }

    private static void incrementOffset(CodeBuilder code, int offsetSlot, long delta) {
        code.lload(offsetSlot);
        code.loadConstant(delta);
        code.ladd();
        code.lstore(offsetSlot);
    }

    public static boolean overlaps(long aAddr, long aLenBytes, long bAddr, long bLenBytes) {
        if (aLenBytes < 0L || bLenBytes < 0L) {
            return true;
        }
        if (aLenBytes == 0L || bLenBytes == 0L) {
            return false;
        }
        if (Long.compareUnsigned(aAddr, bAddr) <= 0) {
            return Long.compareUnsigned(bAddr - aAddr, aLenBytes) < 0;
        }
        return Long.compareUnsigned(aAddr - bAddr, bLenBytes) < 0;
    }

    private static void annotateForceInline(java.lang.classfile.MethodBuilder mb) {
        mb.with(java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute.of(
                java.lang.classfile.Annotation.of(ClassDesc.of("jdk.internal.vm.annotation.ForceInline"))));
    }

    private static void collectTopo(ExprNode node, java.util.IdentityHashMap<ExprNode, Boolean> seen, java.util.ArrayList<ExprNode> out) {
        if (node == null || seen.put(node, Boolean.TRUE) != null) {
            return;
        }
        collectTopo(node.a, seen, out);
        collectTopo(node.b, seen, out);
        collectTopo(node.c, seen, out);
        out.add(node);
    }

    private static int exprDepth(ExprNode node, java.util.IdentityHashMap<ExprNode, Integer> memo) {
        if (node == null) {
            return 0;
        }
        Integer cached = memo.get(node);
        if (cached != null) {
            return cached;
        }
        int d = 0;
        if (node.isLoad || node.isScalar || node.isConst) {
            d = 1;
        } else {
            int da = exprDepth(node.a, memo);
            int db = exprDepth(node.b, memo);
            int dc = exprDepth(node.c, memo);
            int m = da;
            if (db > m) m = db;
            if (dc > m) m = dc;
            d = m + 1;
        }
        memo.put(node, d);
        return d;
    }

    private static boolean isHeapParam(String[] heapDescs, int i) {
        return heapDescs != null && i >= 0 && i < heapDescs.length && heapDescs[i] != null;
    }

    private static long arrayBaseOffsetBytes(String desc) {
        if (desc == null) return 0L;
        return switch (desc) {
            case "[Z" -> (long) jdk.internal.misc.Unsafe.ARRAY_BOOLEAN_BASE_OFFSET;
            case "[B" -> (long) jdk.internal.misc.Unsafe.ARRAY_BYTE_BASE_OFFSET;
            case "[S" -> (long) jdk.internal.misc.Unsafe.ARRAY_SHORT_BASE_OFFSET;
            case "[C" -> (long) jdk.internal.misc.Unsafe.ARRAY_CHAR_BASE_OFFSET;
            case "[I" -> (long) jdk.internal.misc.Unsafe.ARRAY_INT_BASE_OFFSET;
            case "[J" -> (long) jdk.internal.misc.Unsafe.ARRAY_LONG_BASE_OFFSET;
            case "[F" -> (long) jdk.internal.misc.Unsafe.ARRAY_FLOAT_BASE_OFFSET;
            case "[D" -> (long) jdk.internal.misc.Unsafe.ARRAY_DOUBLE_BASE_OFFSET;
            default -> 16L;
        };
    }

    private static int paramSlot(int[] tags, int paramIndex) {
        return paramSlot(tags, paramIndex, null);
    }

    private static int paramSlot(int[] tags, int paramIndex, String[] heapDescs) {
        int slot = 0;
        for (int i = 0; i < paramIndex; i++) {
            if (isHeapParam(heapDescs, i)) {
                slot += 1;
            } else if (tags[i] == PT_LONG || tags[i] == PT_DOUBLE) {
                slot += 2;
            } else {
                slot += 1;
            }
        }
        return slot;
    }

    private static int totalParamSlots(int[] tags) {
        return totalParamSlots(tags, null);
    }

    private static int totalParamSlots(int[] tags, String[] heapDescs) {
        int slot = 0;
        for (int i = 0; i < tags.length; i++) {
            if (isHeapParam(heapDescs, i)) {
                slot += 1;
            } else if (tags[i] == PT_LONG || tags[i] == PT_DOUBLE) {
                slot += 2;
            } else {
                slot += 1;
            }
        }
        return slot;
    }

    private static int vectorWidthFor(ElementType elemType) {
        if (elemType == ElementType.F64 || elemType == ElementType.I64) {
            return 4;
        }
        return 8;
    }

    private static void emitLoadElem(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType,
                                     int addrSlot, int offsetSlot, int ptrTmpSlot, int outSlot) {
        if (elemType == ElementType.F32) {
            emitter.emitLoadF32Vec(code, addrSlot, offsetSlot, ptrTmpSlot, outSlot);
        } else if (elemType == ElementType.F64) {
            emitter.emitLoadF64Vec(code, addrSlot, offsetSlot, ptrTmpSlot, outSlot);
        } else if (elemType == ElementType.I32) {
            emitter.emitLoadI32Vec(code, addrSlot, offsetSlot, ptrTmpSlot, outSlot);
        } else if (elemType == ElementType.I64) {
            emitter.emitLoadI64Vec(code, addrSlot, offsetSlot, ptrTmpSlot, outSlot);
        } else {
            throw new UnsupportedOperationException("Unsupported element type for expr kernel: " + elemType);
        }
    }

    private static void emitLoadElemHeap(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType,
                                         int baseObjSlot, int offsetSlot, int outSlot) {
        if (elemType == ElementType.F32) {
            emitter.emitLoadF32VecHeap(code, baseObjSlot, offsetSlot, -1, outSlot);
        } else if (elemType == ElementType.F64) {
            emitter.emitLoadF64VecHeap(code, baseObjSlot, offsetSlot, -1, outSlot);
        } else if (elemType == ElementType.I32) {
            emitter.emitLoadI32VecHeap(code, baseObjSlot, offsetSlot, -1, outSlot);
        } else if (elemType == ElementType.I64) {
            emitter.emitLoadI64VecHeap(code, baseObjSlot, offsetSlot, -1, outSlot);
        } else {
            throw new UnsupportedOperationException("Unsupported heap element type for expr kernel: " + elemType);
        }
    }

    private static void emitStoreElemHeap(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType,
                                          int baseObjSlot, int offsetSlot, int valueSlot) {
        if (elemType == ElementType.F32) {
            emitter.emitStoreF32VecHeap(code, baseObjSlot, offsetSlot, -1, valueSlot);
        } else if (elemType == ElementType.F64) {
            emitter.emitStoreF64VecHeap(code, baseObjSlot, offsetSlot, -1, valueSlot);
        } else if (elemType == ElementType.I32) {
            emitter.emitStoreI32VecHeap(code, baseObjSlot, offsetSlot, -1, valueSlot);
        } else if (elemType == ElementType.I64) {
            emitter.emitStoreI64VecHeap(code, baseObjSlot, offsetSlot, -1, valueSlot);
        } else {
            throw new UnsupportedOperationException("Unsupported heap element type for expr kernel: " + elemType);
        }
    }

    private static void emitStoreElem(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType,
                                      int addrSlot, int offsetSlot, int ptrTmpSlot, int valueSlot) {
        if (elemType == ElementType.F32) {
            emitter.emitStoreF32Vec(code, addrSlot, offsetSlot, ptrTmpSlot, valueSlot);
        } else if (elemType == ElementType.F64) {
            emitter.emitStoreF64Vec(code, addrSlot, offsetSlot, ptrTmpSlot, valueSlot);
        } else if (elemType == ElementType.I32) {
            emitter.emitStoreI32Vec(code, addrSlot, offsetSlot, ptrTmpSlot, valueSlot);
        } else if (elemType == ElementType.I64) {
            emitter.emitStoreI64Vec(code, addrSlot, offsetSlot, ptrTmpSlot, valueSlot);
        } else {
            throw new UnsupportedOperationException("Unsupported element type for expr kernel: " + elemType);
        }
    }

    private static void emitLoadStridedElem(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType,
                                            int addrSlot, int byteOffsetSlot, int byteStrideSlot, int outSlot) {
        if (elemType == ElementType.F32) {
            emitter.emitLoadStridedF32Vec(code, addrSlot, byteOffsetSlot, byteStrideSlot, outSlot);
        } else if (elemType == ElementType.F64) {
            emitter.emitLoadStridedF64Vec(code, addrSlot, byteOffsetSlot, byteStrideSlot, outSlot);
        } else if (elemType == ElementType.I32) {
            emitter.emitLoadStridedI32Vec(code, addrSlot, byteOffsetSlot, byteStrideSlot, outSlot);
        } else if (elemType == ElementType.I64) {
            emitter.emitLoadStridedI64Vec(code, addrSlot, byteOffsetSlot, byteStrideSlot, outSlot);
        } else {
            throw new UnsupportedOperationException("Unsupported strided load type: " + elemType);
        }
    }

    private static void emitStoreStridedElem(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType,
                                             int addrSlot, int byteOffsetSlot, int byteStrideSlot, int valueSlot) {
        if (elemType == ElementType.F32) {
            emitter.emitStoreStridedF32Vec(code, addrSlot, byteOffsetSlot, byteStrideSlot, valueSlot);
        } else if (elemType == ElementType.F64) {
            emitter.emitStoreStridedF64Vec(code, addrSlot, byteOffsetSlot, byteStrideSlot, valueSlot);
        } else if (elemType == ElementType.I32) {
            emitter.emitStoreStridedI32Vec(code, addrSlot, byteOffsetSlot, byteStrideSlot, valueSlot);
        } else if (elemType == ElementType.I64) {
            emitter.emitStoreStridedI64Vec(code, addrSlot, byteOffsetSlot, byteStrideSlot, valueSlot);
        } else {
            throw new UnsupportedOperationException("Unsupported strided store type: " + elemType);
        }
    }

    private static void emitGatherElem(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType,
                                       int baseAddrSlot, int idxAddrSlot, int idxByteOffsetSlot, int outSlot) {
        if (elemType == ElementType.F32) {
            emitter.emitGatherF32Vec(code, baseAddrSlot, idxAddrSlot, idxByteOffsetSlot, outSlot);
        } else if (elemType == ElementType.F64) {
            emitter.emitGatherF64Vec(code, baseAddrSlot, idxAddrSlot, idxByteOffsetSlot, outSlot);
        } else if (elemType == ElementType.I32) {
            emitter.emitGatherI32Vec(code, baseAddrSlot, idxAddrSlot, idxByteOffsetSlot, outSlot);
        } else if (elemType == ElementType.I64) {
            emitter.emitGatherI64Vec(code, baseAddrSlot, idxAddrSlot, idxByteOffsetSlot, outSlot);
        } else {
            throw new UnsupportedOperationException("Unsupported gather type: " + elemType);
        }
    }

    private static void emitComputeStrideSlots(CodeBuilder code, int[] tags, int iSlot, int elemDelta,
                                               int byteSize, int constStride, int strideParamIndex, int constOffset,
                                               int outByteOffsetSlot, int outByteStrideSlot) {
        // byteStride = (long) stride * byteSize
        if (strideParamIndex >= 0) {
            code.iload(paramSlot(tags, strideParamIndex));
            code.i2l();
        } else {
            code.ldc((long) constStride);
        }
        code.ldc((long) byteSize);
        code.lmul();
        code.lstore(outByteStrideSlot);

        // byteOffset = ((long) (i + elemDelta) * stride + constOffset) * byteSize
        code.iload(iSlot);
        if (elemDelta != 0) {
            code.ldc(elemDelta);
            code.iadd();
        }
        code.i2l();
        if (strideParamIndex >= 0) {
            code.iload(paramSlot(tags, strideParamIndex));
            code.i2l();
        } else {
            code.ldc((long) constStride);
        }
        code.lmul();
        if (constOffset != 0) {
            code.ldc((long) constOffset);
            code.ladd();
        }
        code.ldc((long) byteSize);
        code.lmul();
        code.lstore(outByteOffsetSlot);
    }

    private static void emitComputeSpanBounds(CodeBuilder code, int[] tags, int basePtrSlot, int lenSlot,
                                              int byteSize, int constStride, int strideParamIndex, int constOffset,
                                              int outMinAddrSlot, int outSpanBytesSlot) {
        // firstOff = (long) constOffset * byteSize (stored in outMinAddrSlot temporarily)
        code.ldc((long) constOffset * (long) byteSize);
        code.lstore(outMinAddrSlot);

        // lastOff = ((long) (len - 1) * stride + constOffset) * byteSize (in outSpanBytesSlot temporarily)
        code.iload(lenSlot);
        code.iconst_1();
        code.isub();
        code.i2l();
        if (strideParamIndex >= 0) {
            code.iload(paramSlot(tags, strideParamIndex));
            code.i2l();
        } else {
            code.ldc((long) constStride);
        }
        code.lmul();
        if (constOffset != 0) {
            code.ldc((long) constOffset);
            code.ladd();
        }
        code.ldc((long) byteSize);
        code.lmul();
        code.lstore(outSpanBytesSlot);

        Label firstLeLast = code.newLabel();
        Label done = code.newLabel();
        code.lload(outMinAddrSlot);
        code.lload(outSpanBytesSlot);
        code.lcmp();
        code.ifle(firstLeLast);

        // lastOff < firstOff: min = base + lastOff, span = firstOff - lastOff + byteSize
        code.lload(outMinAddrSlot);
        code.lload(outSpanBytesSlot);
        code.lsub();
        code.ldc((long) byteSize);
        code.ladd();
        code.lload(basePtrSlot);
        code.lload(outSpanBytesSlot);
        code.ladd();
        code.lstore(outMinAddrSlot);
        code.lstore(outSpanBytesSlot);
        code.goto_(done);

        // firstOff <= lastOff: min = base + firstOff, span = lastOff - firstOff + byteSize
        code.labelBinding(firstLeLast);
        code.lload(outSpanBytesSlot);
        code.lload(outMinAddrSlot);
        code.lsub();
        code.ldc((long) byteSize);
        code.ladd();
        code.lstore(outSpanBytesSlot);
        code.lload(basePtrSlot);
        code.lload(outMinAddrSlot);
        code.ladd();
        code.lstore(outMinAddrSlot);

        code.labelBinding(done);
    }

    private static void emitBinaryElem(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType,
                                       int op, int aSlot, int bSlot, int outSlot) {
        if (elemType == ElementType.F32) {
            if (op == EXPR_ADD) {
                emitter.emitBinaryF32Vec(code, KernelKind.BINARY_ADD, aSlot, bSlot, outSlot);
            } else if (op == EXPR_SUB) {
                emitter.emitBinaryF32Vec(code, KernelKind.BINARY_SUB, aSlot, bSlot, outSlot);
            } else if (op == EXPR_MUL) {
                emitter.emitBinaryF32Vec(code, KernelKind.BINARY_MUL, aSlot, bSlot, outSlot);
            } else if (op == EXPR_DIV) {
                emitter.emitBinaryF32Vec(code, KernelKind.BINARY_DIV, aSlot, bSlot, outSlot);
            } else if (op == EXPR_MIN) {
                emitter.emitBinaryF32Vec(code, KernelKind.BINARY_MIN, aSlot, bSlot, outSlot);
            } else if (op == EXPR_MAX) {
                emitter.emitBinaryF32Vec(code, KernelKind.BINARY_MAX, aSlot, bSlot, outSlot);
            } else {
                throw new UnsupportedOperationException("Unsupported F32 op: " + op);
            }
        } else if (elemType == ElementType.F64) {
            if (op == EXPR_ADD) {
                emitter.emitBinaryF64Vec(code, KernelKind.BINARY_ADD, aSlot, bSlot, outSlot);
            } else if (op == EXPR_SUB) {
                emitter.emitBinaryF64Vec(code, KernelKind.BINARY_SUB, aSlot, bSlot, outSlot);
            } else if (op == EXPR_MUL) {
                emitter.emitBinaryF64Vec(code, KernelKind.BINARY_MUL, aSlot, bSlot, outSlot);
            } else if (op == EXPR_DIV) {
                emitter.emitBinaryF64Vec(code, KernelKind.BINARY_DIV, aSlot, bSlot, outSlot);
            } else if (op == EXPR_MIN) {
                emitter.emitBinaryF64Vec(code, KernelKind.BINARY_MIN, aSlot, bSlot, outSlot);
            } else if (op == EXPR_MAX) {
                emitter.emitBinaryF64Vec(code, KernelKind.BINARY_MAX, aSlot, bSlot, outSlot);
            } else {
                throw new UnsupportedOperationException("Unsupported F64 op: " + op);
            }
        } else if (elemType == ElementType.I32) {
            if (op == EXPR_ADD) {
                emitter.emitBinaryI32Vec(code, KernelKind.BINARY_ADD, aSlot, bSlot, outSlot);
            } else if (op == EXPR_SUB) {
                emitter.emitBinaryI32Vec(code, KernelKind.BINARY_SUB, aSlot, bSlot, outSlot);
            } else if (op == EXPR_MUL) {
                emitter.emitBinaryI32Vec(code, KernelKind.BINARY_MUL, aSlot, bSlot, outSlot);
            } else if (op == EXPR_AND) {
                emitter.emitBinaryI32Vec(code, KernelKind.BINARY_AND, aSlot, bSlot, outSlot);
            } else if (op == EXPR_OR) {
                emitter.emitBinaryI32Vec(code, KernelKind.BINARY_OR, aSlot, bSlot, outSlot);
            } else if (op == EXPR_XOR) {
                emitter.emitBinaryI32Vec(code, KernelKind.BINARY_XOR, aSlot, bSlot, outSlot);
            } else {
                throw new UnsupportedOperationException("Unsupported I32 op: " + op);
            }
        } else if (elemType == ElementType.I64) {
            if (op == EXPR_ADD) {
                emitter.emitBinaryI64Vec(code, KernelKind.BINARY_ADD, aSlot, bSlot, outSlot);
            } else if (op == EXPR_SUB) {
                emitter.emitBinaryI64Vec(code, KernelKind.BINARY_SUB, aSlot, bSlot, outSlot);
            } else if (op == EXPR_MUL) {
                emitter.emitBinaryI64Vec(code, KernelKind.BINARY_MUL, aSlot, bSlot, outSlot);
            } else if (op == EXPR_AND) {
                emitter.emitBinaryI64Vec(code, KernelKind.BINARY_AND, aSlot, bSlot, outSlot);
            } else if (op == EXPR_OR) {
                emitter.emitBinaryI64Vec(code, KernelKind.BINARY_OR, aSlot, bSlot, outSlot);
            } else if (op == EXPR_XOR) {
                emitter.emitBinaryI64Vec(code, KernelKind.BINARY_XOR, aSlot, bSlot, outSlot);
            } else {
                throw new UnsupportedOperationException("Unsupported I64 op: " + op);
            }
        } else {
            throw new UnsupportedOperationException("Unsupported element type: " + elemType);
        }
    }

    private static void emitUnaryElem(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType,
                                      int op, int srcSlot, int outSlot) {
        if (elemType == ElementType.F32) {
            if (op == EXPR_SQRT) {
                emitter.emitSqrtF32Vec(code, srcSlot, outSlot);
            } else if (op == EXPR_ABS) {
                emitter.emitAbsF32Vec(code, srcSlot, outSlot);
            } else {
                throw new UnsupportedOperationException("Unsupported F32 unary op: " + op);
            }
        } else if (elemType == ElementType.F64) {
            if (op == EXPR_SQRT) {
                emitter.emitSqrtF64Vec(code, srcSlot, outSlot);
            } else if (op == EXPR_ABS) {
                emitter.emitAbsF64Vec(code, srcSlot, outSlot);
            } else {
                throw new UnsupportedOperationException("Unsupported F64 unary op: " + op);
            }
        } else {
            throw new UnsupportedOperationException("Unary op not supported for type: " + elemType);
        }
    }

    private static void emitCompareElem(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType,
                                        int predTag, int aSlot, int bSlot, int maskOutSlot) {
        if (!emitter.hasCompareBlend()) throw new UnsupportedOperationException("compare/blend not supported by this emitter");
        if (elemType == ElementType.F32) {
            emitter.emitCompareF32Vec(code, predTag, aSlot, bSlot, maskOutSlot);
        } else if (elemType == ElementType.F64) {
            emitter.emitCompareF64Vec(code, predTag, aSlot, bSlot, maskOutSlot);
        } else if (elemType == ElementType.I32) {
            emitter.emitCompareI32Vec(code, predTag, aSlot, bSlot, maskOutSlot);
        } else if (elemType == ElementType.I64) {
            emitter.emitCompareI64Vec(code, predTag, aSlot, bSlot, maskOutSlot);
        } else {
            throw new UnsupportedOperationException("Compare not supported for type: " + elemType);
        }
    }

    private static void emitBlendElem(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType,
                                      int falseVecSlot, int trueVecSlot, int maskSlot, int outSlot) {
        if (!emitter.hasCompareBlend()) throw new UnsupportedOperationException("compare/blend not supported by this emitter");
        if (elemType == ElementType.F32) {
            emitter.emitBlendF32Vec(code, falseVecSlot, trueVecSlot, maskSlot, outSlot);
        } else if (elemType == ElementType.F64) {
            emitter.emitBlendF64Vec(code, falseVecSlot, trueVecSlot, maskSlot, outSlot);
        } else if (elemType == ElementType.I32) {
            emitter.emitBlendI32Vec(code, falseVecSlot, trueVecSlot, maskSlot, outSlot);
        } else if (elemType == ElementType.I64) {
            emitter.emitBlendI64Vec(code, falseVecSlot, trueVecSlot, maskSlot, outSlot);
        } else {
            throw new UnsupportedOperationException("Blend not supported for type: " + elemType);
        }
    }

    private static boolean exprTreeUsesCompareOrSelect(ExprNode root) {
        if (root == null) return false;
        java.util.ArrayDeque<ExprNode> work = new java.util.ArrayDeque<>();
        java.util.IdentityHashMap<ExprNode, Boolean> seen = new java.util.IdentityHashMap<>();
        work.push(root);
        while (!work.isEmpty()) {
            ExprNode n = work.pop();
            if (n == null || seen.put(n, Boolean.TRUE) != null) continue;
            if (n.isCmp || n.isSelect) return true;
            if (n.a != null) work.push(n.a);
            if (n.b != null) work.push(n.b);
            if (n.c != null) work.push(n.c);
        }
        return false;
    }

    private static boolean slpTreeUsesCompareOrSelect(SlpNode root) {
        if (root == null) return false;
        java.util.ArrayDeque<SlpNode> work = new java.util.ArrayDeque<>();
        java.util.IdentityHashMap<SlpNode, Boolean> seen = new java.util.IdentityHashMap<>();
        work.push(root);
        while (!work.isEmpty()) {
            SlpNode n = work.pop();
            if (n == null || seen.put(n, Boolean.TRUE) != null) continue;
            if (n.kind == SlpNode.KIND_CMP || n.kind == SlpNode.KIND_SELECT) return true;
            if (n.a != null) work.push(n.a);
            if (n.b != null) work.push(n.b);
            if (n.c != null) work.push(n.c);
            if (n.laneNodes != null) {
                for (SlpNode child : n.laneNodes) {
                    if (child != null) work.push(child);
                }
            }
        }
        return false;
    }

    private static void emitScalarCompare(CodeBuilder code, ElementType t, int predTag) {
        Label isTrue = code.newLabel();
        Label done = code.newLabel();
        if (t == ElementType.F32) {
            if (predTag == ExprNode.CMP_EQ) {
                code.fcmpl();
                code.ifeq(isTrue);
            } else if (predTag == ExprNode.CMP_NE) {
                code.fcmpl();
                code.ifne(isTrue);
            } else if (predTag == ExprNode.CMP_LT) {
                code.fcmpg();
                code.iflt(isTrue);
            } else if (predTag == ExprNode.CMP_LE) {
                code.fcmpg();
                code.ifle(isTrue);
            } else if (predTag == ExprNode.CMP_GT) {
                code.fcmpl();
                code.ifgt(isTrue);
            } else if (predTag == ExprNode.CMP_GE) {
                code.fcmpl();
                code.ifge(isTrue);
            } else {
                throw new UnsupportedOperationException("Unsupported F32 compare pred: " + predTag);
            }
        } else if (t == ElementType.F64) {
            if (predTag == ExprNode.CMP_EQ) {
                code.dcmpl();
                code.ifeq(isTrue);
            } else if (predTag == ExprNode.CMP_NE) {
                code.dcmpl();
                code.ifne(isTrue);
            } else if (predTag == ExprNode.CMP_LT) {
                code.dcmpg();
                code.iflt(isTrue);
            } else if (predTag == ExprNode.CMP_LE) {
                code.dcmpg();
                code.ifle(isTrue);
            } else if (predTag == ExprNode.CMP_GT) {
                code.dcmpl();
                code.ifgt(isTrue);
            } else if (predTag == ExprNode.CMP_GE) {
                code.dcmpl();
                code.ifge(isTrue);
            } else {
                throw new UnsupportedOperationException("Unsupported F64 compare pred: " + predTag);
            }
        } else if (t == ElementType.I32) {
            if (predTag == ExprNode.CMP_EQ) {
                code.if_icmpeq(isTrue);
            } else if (predTag == ExprNode.CMP_NE) {
                code.if_icmpne(isTrue);
            } else if (predTag == ExprNode.CMP_LT) {
                code.if_icmplt(isTrue);
            } else if (predTag == ExprNode.CMP_LE) {
                code.if_icmple(isTrue);
            } else if (predTag == ExprNode.CMP_GT) {
                code.if_icmpgt(isTrue);
            } else if (predTag == ExprNode.CMP_GE) {
                code.if_icmpge(isTrue);
            } else if (predTag == ExprNode.CMP_ULT) {
                code.invokestatic(ClassDesc.of("java.lang.Integer"), "compareUnsigned", MethodTypeDesc.of(CD_INT, CD_INT, CD_INT));
                code.iflt(isTrue);
            } else if (predTag == ExprNode.CMP_ULE) {
                code.invokestatic(ClassDesc.of("java.lang.Integer"), "compareUnsigned", MethodTypeDesc.of(CD_INT, CD_INT, CD_INT));
                code.ifle(isTrue);
            } else if (predTag == ExprNode.CMP_UGT) {
                code.invokestatic(ClassDesc.of("java.lang.Integer"), "compareUnsigned", MethodTypeDesc.of(CD_INT, CD_INT, CD_INT));
                code.ifgt(isTrue);
            } else if (predTag == ExprNode.CMP_UGE) {
                code.invokestatic(ClassDesc.of("java.lang.Integer"), "compareUnsigned", MethodTypeDesc.of(CD_INT, CD_INT, CD_INT));
                code.ifge(isTrue);
            } else {
                throw new UnsupportedOperationException("Unsupported I32 compare pred: " + predTag);
            }
        } else if (t == ElementType.I64) {
            if (predTag == ExprNode.CMP_EQ) {
                code.lcmp();
                code.ifeq(isTrue);
            } else if (predTag == ExprNode.CMP_NE) {
                code.lcmp();
                code.ifne(isTrue);
            } else if (predTag == ExprNode.CMP_LT) {
                code.lcmp();
                code.iflt(isTrue);
            } else if (predTag == ExprNode.CMP_LE) {
                code.lcmp();
                code.ifle(isTrue);
            } else if (predTag == ExprNode.CMP_GT) {
                code.lcmp();
                code.ifgt(isTrue);
            } else if (predTag == ExprNode.CMP_GE) {
                code.lcmp();
                code.ifge(isTrue);
            } else if (predTag == ExprNode.CMP_ULT) {
                code.invokestatic(ClassDesc.of("java.lang.Long"), "compareUnsigned", MethodTypeDesc.of(CD_INT, CD_LONG, CD_LONG));
                code.iflt(isTrue);
            } else if (predTag == ExprNode.CMP_ULE) {
                code.invokestatic(ClassDesc.of("java.lang.Long"), "compareUnsigned", MethodTypeDesc.of(CD_INT, CD_LONG, CD_LONG));
                code.ifle(isTrue);
            } else if (predTag == ExprNode.CMP_UGT) {
                code.invokestatic(ClassDesc.of("java.lang.Long"), "compareUnsigned", MethodTypeDesc.of(CD_INT, CD_LONG, CD_LONG));
                code.ifgt(isTrue);
            } else if (predTag == ExprNode.CMP_UGE) {
                code.invokestatic(ClassDesc.of("java.lang.Long"), "compareUnsigned", MethodTypeDesc.of(CD_INT, CD_LONG, CD_LONG));
                code.ifge(isTrue);
            } else {
                throw new UnsupportedOperationException("Unsupported I64 compare pred: " + predTag);
            }
        } else {
            throw new UnsupportedOperationException("Unsupported scalar compare type: " + t);
        }
        code.iconst_0();
        code.goto_(done);
        code.labelBinding(isTrue);
        code.iconst_1();
        code.labelBinding(done);
    }


    private static void emitScalarLoad(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType, int addrSlot, int offsetSlot) {
        emitScalarLoad(code, emitter, elemType, addrSlot, offsetSlot, -1);
    }

    private static void emitScalarLoad(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType, int addrOrBaseSlot, int offsetSlot, int baseObjSlotOrMinusOne) {
        emitter.emitUnsafeRef(code);
        if (baseObjSlotOrMinusOne >= 0) {
            code.aload(baseObjSlotOrMinusOne);
            code.lload(offsetSlot);
        } else {
            code.aconst_null();
            code.lload(addrOrBaseSlot);
            code.lload(offsetSlot);
            code.ladd();
        }
        if (elemType == ElementType.F32) {
            code.invokevirtual(CD_UNSAFE, "getFloat", MethodTypeDesc.of(CD_FLOAT, CD_OBJECT, CD_LONG));
        } else if (elemType == ElementType.F64) {
            code.invokevirtual(CD_UNSAFE, "getDouble", MethodTypeDesc.of(CD_DOUBLE, CD_OBJECT, CD_LONG));
        } else if (elemType == ElementType.I32) {
            code.invokevirtual(CD_UNSAFE, "getInt", MethodTypeDesc.of(CD_INT, CD_OBJECT, CD_LONG));
        } else if (elemType == ElementType.I64) {
            code.invokevirtual(CD_UNSAFE, "getLong", MethodTypeDesc.of(CD_LONG, CD_OBJECT, CD_LONG));
        } else {
            throw new UnsupportedOperationException("Unsupported scalar load type: " + elemType);
        }
    }

    private static void emitScalarStore(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType, int addrSlot, int offsetSlot, int valueSlot) {
        emitScalarStore(code, emitter, elemType, addrSlot, offsetSlot, valueSlot, -1);
    }

    private static void emitScalarStore(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType, int addrOrBaseSlot, int offsetSlot, int valueSlot, int baseObjSlotOrMinusOne) {
        emitter.emitUnsafeRef(code);
        if (baseObjSlotOrMinusOne >= 0) {
            code.aload(baseObjSlotOrMinusOne);
            code.lload(offsetSlot);
        } else {
            code.aconst_null();
            code.lload(addrOrBaseSlot);
            code.lload(offsetSlot);
            code.ladd();
        }
        if (elemType == ElementType.F32) {
            code.fload(valueSlot);
            code.invokevirtual(CD_UNSAFE, "putFloat", MethodTypeDesc.of(CD_VOID, CD_OBJECT, CD_LONG, CD_FLOAT));
        } else if (elemType == ElementType.F64) {
            code.dload(valueSlot);
            code.invokevirtual(CD_UNSAFE, "putDouble", MethodTypeDesc.of(CD_VOID, CD_OBJECT, CD_LONG, CD_DOUBLE));
        } else if (elemType == ElementType.I32) {
            code.iload(valueSlot);
            code.invokevirtual(CD_UNSAFE, "putInt", MethodTypeDesc.of(CD_VOID, CD_OBJECT, CD_LONG, CD_INT));
        } else if (elemType == ElementType.I64) {
            code.lload(valueSlot);
            code.invokevirtual(CD_UNSAFE, "putLong", MethodTypeDesc.of(CD_VOID, CD_OBJECT, CD_LONG, CD_LONG));
        } else {
            throw new UnsupportedOperationException("Unsupported scalar store type: " + elemType);
        }
    }

    private static int scalarSlotSize(ElementType t) {
        if (t == ElementType.F64 || t == ElementType.I64) {
            return 2;
        }
        return 1;
    }

    private static void emitScalarLoadLocal(CodeBuilder code, ElementType t, int slot) {
        if (t == ElementType.F32) {
            code.fload(slot);
        } else if (t == ElementType.F64) {
            code.dload(slot);
        } else if (t == ElementType.I32) {
            code.iload(slot);
        } else if (t == ElementType.I64) {
            code.lload(slot);
        } else {
            throw new UnsupportedOperationException("Unsupported type: " + t);
        }
    }

    private static void emitScalarStoreLocal(CodeBuilder code, ElementType t, int slot) {
        if (t == ElementType.F32) {
            code.fstore(slot);
        } else if (t == ElementType.F64) {
            code.dstore(slot);
        } else if (t == ElementType.I32) {
            code.istore(slot);
        } else if (t == ElementType.I64) {
            code.lstore(slot);
        } else {
            throw new UnsupportedOperationException("Unsupported type: " + t);
        }
    }

    private static void emitScalarConst(CodeBuilder code, ElementType t, long bits) {
        if (t == ElementType.F32) {
            code.ldc(Float.intBitsToFloat((int) bits));
        } else if (t == ElementType.F64) {
            code.ldc(Double.longBitsToDouble(bits));
        } else if (t == ElementType.I32) {
            code.ldc((int) bits);
        } else if (t == ElementType.I64) {
            code.ldc(bits);
        } else {
            throw new UnsupportedOperationException("Unsupported type: " + t);
        }
    }

    private static void emitScalarBinary(CodeBuilder code, ElementType t, int op) {
        if (t == ElementType.F32) {
            if (op == EXPR_ADD) { code.fadd(); return; }
            if (op == EXPR_SUB) { code.fsub(); return; }
            if (op == EXPR_MUL) { code.fmul(); return; }
            if (op == EXPR_DIV) { code.fdiv(); return; }
            if (op == EXPR_MIN) { code.invokestatic(CD_MATH, "min", MTD_MATH_MIN_F); return; }
            if (op == EXPR_MAX) { code.invokestatic(CD_MATH, "max", MTD_MATH_MAX_F); return; }
            throw new UnsupportedOperationException("Unsupported F32 scalar op: " + op);
        }
        if (t == ElementType.F64) {
            if (op == EXPR_ADD) { code.dadd(); return; }
            if (op == EXPR_SUB) { code.dsub(); return; }
            if (op == EXPR_MUL) { code.dmul(); return; }
            if (op == EXPR_DIV) { code.ddiv(); return; }
            if (op == EXPR_MIN) { code.invokestatic(CD_MATH, "min", MTD_MATH_MIN_D); return; }
            if (op == EXPR_MAX) { code.invokestatic(CD_MATH, "max", MTD_MATH_MAX_D); return; }
            throw new UnsupportedOperationException("Unsupported F64 scalar op: " + op);
        }
        if (t == ElementType.I32) {
            if (op == EXPR_ADD) { code.iadd(); return; }
            if (op == EXPR_SUB) { code.isub(); return; }
            if (op == EXPR_MUL) { code.imul(); return; }
            if (op == EXPR_AND) { code.iand(); return; }
            if (op == EXPR_OR)  { code.ior(); return; }
            if (op == EXPR_XOR) { code.ixor(); return; }
            throw new UnsupportedOperationException("Unsupported I32 scalar op: " + op);
        }
        if (t == ElementType.I64) {
            if (op == EXPR_ADD) { code.ladd(); return; }
            if (op == EXPR_SUB) { code.lsub(); return; }
            if (op == EXPR_MUL) { code.lmul(); return; }
            if (op == EXPR_AND) { code.land(); return; }
            if (op == EXPR_OR)  { code.lor(); return; }
            if (op == EXPR_XOR) { code.lxor(); return; }
            throw new UnsupportedOperationException("Unsupported I64 scalar op: " + op);
        }
        throw new UnsupportedOperationException("Unsupported scalar type: " + t);
    }

    private static void emitScalarUnary(CodeBuilder code, ElementType t, int op) {
        if (t == ElementType.F32) {
            if (op == EXPR_SQRT) {
                code.f2d();
                code.invokestatic(CD_MATH, "sqrt", MethodTypeDesc.of(CD_DOUBLE, CD_DOUBLE));
                code.d2f();
                return;
            }
            if (op == EXPR_ABS) {
                code.invokestatic(CD_MATH, "abs", MethodTypeDesc.of(CD_FLOAT, CD_FLOAT));
                return;
            }
        } else if (t == ElementType.F64) {
            if (op == EXPR_SQRT) {
                code.invokestatic(CD_MATH, "sqrt", MethodTypeDesc.of(CD_DOUBLE, CD_DOUBLE));
                return;
            }
            if (op == EXPR_ABS) {
                code.invokestatic(CD_MATH, "abs", MethodTypeDesc.of(CD_DOUBLE, CD_DOUBLE));
                return;
            }
        }
        throw new UnsupportedOperationException("Unsupported unary scalar op: " + op);
    }

    private static void emitScalarFma(CodeBuilder code, ElementType t) {
        if (t == ElementType.F32) {
            code.invokestatic(CD_MATH, "fma", MTD_MATH_FMA_F);
            return;
        }
        if (t == ElementType.F64) {
            code.invokestatic(CD_MATH, "fma", MTD_MATH_FMA_D);
            return;
        }
        throw new UnsupportedOperationException("FMA only for float types");
    }


    private static void emitExprNodeVector(CodeBuilder code, ExprNode node,
                                           java.util.IdentityHashMap<ExprNode, Integer> nodeSlots,
                                           ElementType elemType, IntrinsicEmitter emitter,
                                           int[] tags, int[] inputPtrSlots, int outPtrSlot,
                                           int iSlot, int elemDelta,
                                           int offsetLongSlot, int ptrTmpSlot, int strideLongSlot,
                                           int[] scalarVecSlots,
                                           String[] heapDescs, int[] inputPtrParamIndices, int outPtrParamIndex) {
        Integer dst = nodeSlots.get(node);
        if (dst == null) {
            throw new IllegalStateException("Missing node slot");
        }
        int outSlot = dst;
        if (node.isLoad) {
            int addrSlot = inputPtrSlots[node.inputIndex];
            int inputParam = inputPtrParamIndices == null ? -1 : inputPtrParamIndices[node.inputIndex];
            boolean heap = isHeapParam(heapDescs, inputParam);
            if (node.strideKind == ExprNode.STRIDE_AFFINE) {
                if (node.strideParamIndex < 0 && node.constStride == 1 && (!heap || node.constOffset >= 0)) {
                    code.iload(iSlot);
                    if (elemDelta != 0) {
                        code.ldc(elemDelta);
                        code.iadd();
                    }
                    code.i2l();
                    if (node.constOffset != 0) {
                        code.ldc((long) node.constOffset);
                        code.ladd();
                    }
                    code.ldc((long) elemType.byteSize);
                    code.lmul();
                    if (heap) {
                        code.ldc(arrayBaseOffsetBytes(heapDescs[inputParam]));
                        code.ladd();
                    }
                    code.lstore(strideLongSlot);
                    if (heap) {
                        emitLoadElemHeap(code, emitter, elemType, addrSlot, strideLongSlot, outSlot);
                    } else {
                        emitLoadElem(code, emitter, elemType, addrSlot, strideLongSlot, ptrTmpSlot, outSlot);
                    }
                } else {
                    emitComputeStrideSlots(code, tags, iSlot, elemDelta, elemType.byteSize,
                            node.constStride, node.strideParamIndex, node.constOffset, ptrTmpSlot, strideLongSlot);
                    emitLoadStridedElem(code, emitter, elemType, addrSlot, ptrTmpSlot, strideLongSlot, outSlot);
                }
            } else if (node.strideKind == ExprNode.STRIDE_GATHER) {
                int idxAddrSlot = inputPtrSlots[node.indexInputIndex];
                code.iload(iSlot);
                if (elemDelta != 0) {
                    code.ldc(elemDelta);
                    code.iadd();
                }
                code.i2l();
                code.ldc(4L);
                code.lmul();
                code.lstore(strideLongSlot);
                emitGatherElem(code, emitter, elemType, addrSlot, idxAddrSlot, strideLongSlot, outSlot);
            } else {
                if (heap) {
                    emitLoadElemHeap(code, emitter, elemType, addrSlot, offsetLongSlot, outSlot);
                } else {
                    emitLoadElem(code, emitter, elemType, addrSlot, offsetLongSlot, ptrTmpSlot, outSlot);
                }
            }
            return;
        }
        if (node.isScalar || node.isConst) {
            if (node.isConst && node.scalarSlotIndex < 0) {
                if (elemType == ElementType.F32) {
                    emitter.emitBroadcastF32BitsVec(code, node.constBits, outSlot);
                } else if (elemType == ElementType.F64) {
                    emitter.emitBroadcastF64BitsVec(code, node.constBits, outSlot);
                } else if (elemType == ElementType.I32) {
                    emitter.emitBroadcastI32BitsVec(code, node.constBits, outSlot);
                } else if (elemType == ElementType.I64) {
                    emitter.emitBroadcastI64BitsVec(code, node.constBits, outSlot);
                } else {
                    throw new UnsupportedOperationException("Unsupported const broadcast type: " + elemType);
                }
                return;
            }
            code.aload(scalarVecSlots[node.scalarSlotIndex]);
            code.astore(outSlot);
            return;
        }
        if (node.isCmp) {
            int a = nodeSlots.get(node.a);
            int b = nodeSlots.get(node.b);
            emitCompareElem(code, emitter, elemType, node.predTag, a, b, outSlot);
            return;
        }
        if (node.isSelect) {
            int mask = nodeSlots.get(node.a);
            int trueVec = nodeSlots.get(node.b);
            int falseVec = nodeSlots.get(node.c);
            emitBlendElem(code, emitter, elemType, falseVec, trueVec, mask, outSlot);
            return;
        }
        if (node.op == EXPR_FMA) {
            int a = nodeSlots.get(node.a);
            int b = nodeSlots.get(node.b);
            int c = nodeSlots.get(node.c);
            if (elemType == ElementType.F32) {
                emitter.emitTernaryFmaF32Vec(code, a, b, c, outSlot);
            } else if (elemType == ElementType.F64) {
                emitter.emitTernaryFmaF64Vec(code, a, b, c, outSlot);
            } else {
                throw new UnsupportedOperationException("FMA only supported for float types");
            }
            return;
        }
        if (node.op == EXPR_SQRT || node.op == EXPR_ABS) {
            int a = nodeSlots.get(node.a);
            emitUnaryElem(code, emitter, elemType, node.op, a, outSlot);
            return;
        }
        int a = nodeSlots.get(node.a);
        int b = nodeSlots.get(node.b);
        emitBinaryElem(code, emitter, elemType, node.op, a, b, outSlot);
    }

    private static void emitExprNodeScalar(CodeBuilder code, IntrinsicEmitter emitter, ExprNode node,
                                           java.util.IdentityHashMap<ExprNode, Integer> nodeScalarSlots,
                                           ElementType elemType,
                                           int[] tags, int[] inputPtrSlots,
                                           int iSlot, int offsetLongSlot, int ptrTmpSlot, int strideLongSlot,
                                           int[] scalarParamSlots, ScalarBinding[] scalars,
                                           String[] heapDescs, int[] inputPtrParamIndices) {
        Integer dst = nodeScalarSlots.get(node);
        if (dst == null) {
            throw new IllegalStateException("Missing scalar node slot");
        }
        int outSlot = dst;
        if (node.isLoad) {
            int addrSlot = inputPtrSlots[node.inputIndex];
            int inputParam = inputPtrParamIndices == null ? -1 : inputPtrParamIndices[node.inputIndex];
            boolean heap = isHeapParam(heapDescs, inputParam);
            if (node.strideKind == ExprNode.STRIDE_AFFINE) {
                if (node.strideParamIndex < 0 && node.constStride == 1 && (!heap || node.constOffset >= 0)) {
                    code.iload(iSlot);
                    code.i2l();
                    if (node.constOffset != 0) {
                        code.ldc((long) node.constOffset);
                        code.ladd();
                    }
                    code.ldc((long) elemType.byteSize);
                    code.lmul();
                    if (heap) {
                        code.ldc(arrayBaseOffsetBytes(heapDescs[inputParam]));
                        code.ladd();
                    }
                    code.lstore(ptrTmpSlot);
                    if (heap) {
                        emitScalarLoad(code, emitter, elemType, addrSlot, ptrTmpSlot, addrSlot);
                    } else {
                        emitScalarLoad(code, emitter, elemType, addrSlot, ptrTmpSlot);
                    }
                } else {
                    emitComputeStrideSlots(code, tags, iSlot, 0, elemType.byteSize,
                            node.constStride, node.strideParamIndex, node.constOffset, ptrTmpSlot, strideLongSlot);
                    if (heap) {
                        emitScalarLoad(code, emitter, elemType, addrSlot, ptrTmpSlot, addrSlot);
                    } else {
                        emitScalarLoad(code, emitter, elemType, addrSlot, ptrTmpSlot);
                    }
                }
            } else if (node.strideKind == ExprNode.STRIDE_GATHER) {
                int idxAddrSlot = inputPtrSlots[node.indexInputIndex];
                emitter.emitUnsafeRef(code);
                code.aconst_null();
                code.lload(idxAddrSlot);
                code.iload(iSlot);
                code.i2l();
                code.ldc(4L);
                code.lmul();
                code.ladd();
                code.invokevirtual(CD_UNSAFE, "getInt", MethodTypeDesc.of(CD_INT, CD_OBJECT, CD_LONG));
                code.i2l();
                code.ldc((long) elemType.byteSize);
                code.lmul();
                code.lstore(ptrTmpSlot);
                if (heap) {
                    emitScalarLoad(code, emitter, elemType, addrSlot, ptrTmpSlot, addrSlot);
                } else {
                    emitScalarLoad(code, emitter, elemType, addrSlot, ptrTmpSlot);
                }
            } else {
                if (heap) {
                    emitScalarLoad(code, emitter, elemType, addrSlot, offsetLongSlot, addrSlot);
                } else {
                    emitScalarLoad(code, emitter, elemType, addrSlot, offsetLongSlot);
                }
            }
            emitScalarStoreLocal(code, elemType, outSlot);
            return;
        }
        if (node.isScalar) {
            ScalarBinding sb = scalars[node.scalarSlotIndex];
            if (sb.kind() == SCALAR_F32_PARAM) {
                code.fload(scalarParamSlots[node.scalarSlotIndex]);
            } else if (sb.kind() == SCALAR_F64_PARAM) {
                code.dload(scalarParamSlots[node.scalarSlotIndex]);
            } else if (sb.kind() == SCALAR_I32_PARAM) {
                code.iload(scalarParamSlots[node.scalarSlotIndex]);
            } else if (sb.kind() == SCALAR_I64_PARAM) {
                code.lload(scalarParamSlots[node.scalarSlotIndex]);
            } else if (sb.kind() == SCALAR_F32_CONST || sb.kind() == SCALAR_F64_CONST || sb.kind() == SCALAR_I32_CONST || sb.kind() == SCALAR_I64_CONST) {
                ElementType ct = (sb.kind() == SCALAR_F32_CONST) ? ElementType.F32 : (sb.kind() == SCALAR_F64_CONST ? ElementType.F64 : (sb.kind() == SCALAR_I32_CONST ? ElementType.I32 : ElementType.I64));
                emitScalarConst(code, ct, sb.constBits());
            } else {
                throw new UnsupportedOperationException("Unknown scalar kind: " + sb.kind());
            }
            emitScalarStoreLocal(code, elemType, outSlot);
            return;
        }
        if (node.isConst) {
            emitScalarConst(code, elemType, node.constBits);
            emitScalarStoreLocal(code, elemType, outSlot);
            return;
        }
        if (node.isCmp) {
            int a = nodeScalarSlots.get(node.a);
            int b = nodeScalarSlots.get(node.b);
            emitScalarLoadLocal(code, elemType, a);
            emitScalarLoadLocal(code, elemType, b);
            emitScalarCompare(code, elemType, node.predTag);
            code.istore(outSlot);
            return;
        }
        if (node.isSelect) {
            int mask = nodeScalarSlots.get(node.a);
            int trueSlot = nodeScalarSlots.get(node.b);
            int falseSlot = nodeScalarSlots.get(node.c);
            Label pickFalse = code.newLabel();
            Label done = code.newLabel();
            code.iload(mask);
            code.ifeq(pickFalse);
            emitScalarLoadLocal(code, elemType, trueSlot);
            code.goto_(done);
            code.labelBinding(pickFalse);
            emitScalarLoadLocal(code, elemType, falseSlot);
            code.labelBinding(done);
            emitScalarStoreLocal(code, elemType, outSlot);
            return;
        }
        if (node.op == EXPR_FMA) {
            int a = nodeScalarSlots.get(node.a);
            int b = nodeScalarSlots.get(node.b);
            int c = nodeScalarSlots.get(node.c);
            emitScalarLoadLocal(code, elemType, a);
            emitScalarLoadLocal(code, elemType, b);
            emitScalarLoadLocal(code, elemType, c);
            emitScalarFma(code, elemType);
            emitScalarStoreLocal(code, elemType, outSlot);
            return;
        }
        if (node.op == EXPR_SQRT || node.op == EXPR_ABS) {
            int a = nodeScalarSlots.get(node.a);
            emitScalarLoadLocal(code, elemType, a);
            emitScalarUnary(code, elemType, node.op);
            emitScalarStoreLocal(code, elemType, outSlot);
            return;
        }
        int a = nodeScalarSlots.get(node.a);
        int b = nodeScalarSlots.get(node.b);
        emitScalarLoadLocal(code, elemType, a);
        emitScalarLoadLocal(code, elemType, b);
        emitScalarBinary(code, elemType, node.op);
        emitScalarStoreLocal(code, elemType, outSlot);
    }


    private static void emitBroadcastI32ConstOrParam(CodeBuilder code, IntrinsicEmitter emitter,
                                                      int scalarParamSlot, int outVecSlot,
                                                      boolean isParam, long constBits, int tmpIntSlot) {
        if (isParam) {
            emitter.emitBroadcastI32Vec(code, scalarParamSlot, outVecSlot);
        } else {
            code.ldc((int) constBits);
            code.istore(tmpIntSlot);
            emitter.emitBroadcastI32Vec(code, tmpIntSlot, outVecSlot);
        }
    }

    private static void emitBroadcastI64ConstOrParam(CodeBuilder code, IntrinsicEmitter emitter,
                                                      int scalarParamSlot, int outVecSlot,
                                                      boolean isParam, long constBits, int tmpLongSlot) {
        if (isParam) {
            emitter.emitBroadcastI64Vec(code, scalarParamSlot, outVecSlot);
        } else {
            code.ldc(constBits);
            code.lstore(tmpLongSlot);
            emitter.emitBroadcastI64Vec(code, tmpLongSlot, outVecSlot);
        }
    }

    private static void emitScalarLoop(CodeBuilder code, IntrinsicEmitter emitter, ExprKernelSpec spec,
                                       java.util.ArrayList<ExprNode> topo,
                                       java.util.IdentityHashMap<ExprNode, Integer> nodeScalarSlots,
                                       int[] inputPtrSlots, int outPtrSlot, int lenSlot,
                                       int ptrTmpSlot, int strideLongSlot, int iSlot, int offsetLongSlot, int tailResultSlot,
                                       int[] scalarParamSlots) {
        Label loopEnd = code.newLabel();
        Label loopStart = code.newLabel();
        code.iconst_0();
        code.istore(iSlot);
        code.labelBinding(loopStart);
        code.iload(iSlot);
        code.iload(lenSlot);
        code.if_icmpge(loopEnd);

        code.iload(iSlot);
        code.i2l();
        code.ldc((long) spec.elemType().byteSize);
        code.lmul();
        {
            String[] hd = spec.paramHeapArrayDescs();
            if (hd != null) {
                long bo = 0L;
                for (int hi = 0; hi < hd.length; hi++) { if (hd[hi] != null) { bo = arrayBaseOffsetBytes(hd[hi]); break; } }
                code.ldc(bo);
                code.ladd();
            }
        }
        code.lstore(offsetLongSlot);

        for (int ni = 0; ni < topo.size(); ni++) {
            emitExprNodeScalar(code, emitter, topo.get(ni), nodeScalarSlots, spec.elemType(),
                    spec.paramTypeTags(), inputPtrSlots, iSlot, offsetLongSlot, ptrTmpSlot, strideLongSlot,
                    scalarParamSlots, spec.scalars(), spec.paramHeapArrayDescs(), spec.inputPtrParamIndices());
        }
        Integer rootSlot = nodeScalarSlots.get(spec.root());
        emitScalarLoadLocal(code, spec.elemType(), rootSlot);
        emitScalarStoreLocal(code, spec.elemType(), tailResultSlot);
        boolean outContigOffset = spec.outStrideKind() == ExprNode.STRIDE_AFFINE
                && spec.outStrideParamIndex() < 0
                && spec.outConstStride() == 1
                && (!isHeapParam(spec.paramHeapArrayDescs(), spec.outPtrParamIndex()) || spec.outConstOffset() >= 0);
        if (spec.outStrideKind() == ExprNode.STRIDE_AFFINE && !outContigOffset) {
            emitComputeStrideSlots(code, spec.paramTypeTags(), iSlot, 0, spec.elemType().byteSize,
                    spec.outConstStride(), spec.outStrideParamIndex(), spec.outConstOffset(), ptrTmpSlot, strideLongSlot);
            if (isHeapParam(spec.paramHeapArrayDescs(), spec.outPtrParamIndex())) {
                emitScalarStore(code, emitter, spec.elemType(), outPtrSlot, ptrTmpSlot, tailResultSlot, outPtrSlot);
            } else {
                emitScalarStore(code, emitter, spec.elemType(), outPtrSlot, ptrTmpSlot, tailResultSlot);
            }
        } else if (outContigOffset) {
            code.iload(iSlot);
            code.i2l();
            if (spec.outConstOffset() != 0) {
                code.ldc((long) spec.outConstOffset());
                code.ladd();
            }
            code.ldc((long) spec.elemType().byteSize);
            code.lmul();
            {
                String[] hd = spec.paramHeapArrayDescs();
                if (hd != null) {
                    long bo = 0L;
                    for (int hi = 0; hi < hd.length; hi++) { if (hd[hi] != null) { bo = arrayBaseOffsetBytes(hd[hi]); break; } }
                    code.ldc(bo);
                    code.ladd();
                }
            }
            code.lstore(ptrTmpSlot);
            if (isHeapParam(spec.paramHeapArrayDescs(), spec.outPtrParamIndex())) {
                emitScalarStore(code, emitter, spec.elemType(), outPtrSlot, ptrTmpSlot, tailResultSlot, outPtrSlot);
            } else {
                emitScalarStore(code, emitter, spec.elemType(), outPtrSlot, ptrTmpSlot, tailResultSlot);
            }
        } else {
            if (isHeapParam(spec.paramHeapArrayDescs(), spec.outPtrParamIndex())) {
                emitScalarStore(code, emitter, spec.elemType(), outPtrSlot, offsetLongSlot, tailResultSlot, outPtrSlot);
            } else {
                emitScalarStore(code, emitter, spec.elemType(), outPtrSlot, offsetLongSlot, tailResultSlot);
            }
        }

        code.iinc(iSlot, 1);
        code.goto_(loopStart);
        code.labelBinding(loopEnd);
    }

    private static void emitScalarTail(CodeBuilder code, IntrinsicEmitter emitter, ExprKernelSpec spec,
                                       java.util.ArrayList<ExprNode> topo,
                                       java.util.IdentityHashMap<ExprNode, Integer> nodeScalarSlots,
                                       int[] inputPtrSlots, int outPtrSlot, int lenSlot,
                                       int ptrTmpSlot, int strideLongSlot, int iSlot, int offsetLongSlot, int tailResultSlot,
                                       int[] scalarParamSlots) {
        Label loopEnd = code.newLabel();
        Label loopStart = code.newLabel();
        code.labelBinding(loopStart);
        code.iload(iSlot);
        code.iload(lenSlot);
        code.if_icmpge(loopEnd);

        code.iload(iSlot);
        code.i2l();
        code.ldc((long) spec.elemType().byteSize);
        code.lmul();
        {
            String[] hd = spec.paramHeapArrayDescs();
            if (hd != null) {
                long bo = 0L;
                for (int hi = 0; hi < hd.length; hi++) { if (hd[hi] != null) { bo = arrayBaseOffsetBytes(hd[hi]); break; } }
                code.ldc(bo);
                code.ladd();
            }
        }
        code.lstore(offsetLongSlot);

        for (int ni = 0; ni < topo.size(); ni++) {
            emitExprNodeScalar(code, emitter, topo.get(ni), nodeScalarSlots, spec.elemType(),
                    spec.paramTypeTags(), inputPtrSlots, iSlot, offsetLongSlot, ptrTmpSlot, strideLongSlot,
                    scalarParamSlots, spec.scalars(), spec.paramHeapArrayDescs(), spec.inputPtrParamIndices());
        }
        Integer rootSlot = nodeScalarSlots.get(spec.root());
        emitScalarLoadLocal(code, spec.elemType(), rootSlot);
        emitScalarStoreLocal(code, spec.elemType(), tailResultSlot);
        boolean outContigOffset = spec.outStrideKind() == ExprNode.STRIDE_AFFINE
                && spec.outStrideParamIndex() < 0
                && spec.outConstStride() == 1
                && (!isHeapParam(spec.paramHeapArrayDescs(), spec.outPtrParamIndex()) || spec.outConstOffset() >= 0);
        if (spec.outStrideKind() == ExprNode.STRIDE_AFFINE && !outContigOffset) {
            emitComputeStrideSlots(code, spec.paramTypeTags(), iSlot, 0, spec.elemType().byteSize,
                    spec.outConstStride(), spec.outStrideParamIndex(), spec.outConstOffset(), ptrTmpSlot, strideLongSlot);
            if (isHeapParam(spec.paramHeapArrayDescs(), spec.outPtrParamIndex())) {
                emitScalarStore(code, emitter, spec.elemType(), outPtrSlot, ptrTmpSlot, tailResultSlot, outPtrSlot);
            } else {
                emitScalarStore(code, emitter, spec.elemType(), outPtrSlot, ptrTmpSlot, tailResultSlot);
            }
        } else if (outContigOffset) {
            code.iload(iSlot);
            code.i2l();
            if (spec.outConstOffset() != 0) {
                code.ldc((long) spec.outConstOffset());
                code.ladd();
            }
            code.ldc((long) spec.elemType().byteSize);
            code.lmul();
            {
                String[] hd = spec.paramHeapArrayDescs();
                if (hd != null) {
                    long bo = 0L;
                    for (int hi = 0; hi < hd.length; hi++) { if (hd[hi] != null) { bo = arrayBaseOffsetBytes(hd[hi]); break; } }
                    code.ldc(bo);
                    code.ladd();
                }
            }
            code.lstore(ptrTmpSlot);
            if (isHeapParam(spec.paramHeapArrayDescs(), spec.outPtrParamIndex())) {
                emitScalarStore(code, emitter, spec.elemType(), outPtrSlot, ptrTmpSlot, tailResultSlot, outPtrSlot);
            } else {
                emitScalarStore(code, emitter, spec.elemType(), outPtrSlot, ptrTmpSlot, tailResultSlot);
            }
        } else {
            if (isHeapParam(spec.paramHeapArrayDescs(), spec.outPtrParamIndex())) {
                emitScalarStore(code, emitter, spec.elemType(), outPtrSlot, offsetLongSlot, tailResultSlot, outPtrSlot);
            } else {
                emitScalarStore(code, emitter, spec.elemType(), outPtrSlot, offsetLongSlot, tailResultSlot);
            }
        }

        code.iinc(iSlot, 1);
        code.goto_(loopStart);
        code.labelBinding(loopEnd);
    }

    private static MethodType methodTypeFromDesc(MethodTypeDesc desc) {
        Class<?>[] params = new Class<?>[desc.parameterCount()];
        for (int i = 0; i < params.length; i++) {
            params[i] = classForDesc(desc.parameterType(i));
        }
        return MethodType.methodType(classForDesc(desc.returnType()), params);
    }

    private static Class<?> classForDesc(ClassDesc desc) {
        if (desc.equals(ConstantDescs.CD_void)) return void.class;
        if (desc.equals(ConstantDescs.CD_int)) return int.class;
        if (desc.equals(ConstantDescs.CD_long)) return long.class;
        if (desc.equals(ConstantDescs.CD_float)) return float.class;
        if (desc.equals(ConstantDescs.CD_double)) return double.class;
        if (desc.equals(ConstantDescs.CD_boolean)) return boolean.class;
        try {
            return (Class<?>) java.lang.invoke.MethodType.fromMethodDescriptorString("(" + desc.descriptorString() + ")V", ClassLoader.getSystemClassLoader()).parameterType(0);
        } catch (Throwable t) {
            throw new IllegalArgumentException("Unsupported desc: " + desc, t);
        }
    }

    private static long reductionIdentityBits(ElementType elemType, int reductionKind) {
        if (reductionKind == REDUCE_SUM) {
            return 0L;
        }
        if (reductionKind == REDUCE_MIN) {
            if (elemType == ElementType.F32) return Float.floatToRawIntBits(Float.POSITIVE_INFINITY) & 0xFFFF_FFFFL;
            if (elemType == ElementType.F64) return Double.doubleToRawLongBits(Double.POSITIVE_INFINITY);
            if (elemType == ElementType.I32) return Integer.MAX_VALUE & 0xFFFF_FFFFL;
            if (elemType == ElementType.I64) return Long.MAX_VALUE;
        } else if (reductionKind == REDUCE_MAX) {
            if (elemType == ElementType.F32) return Float.floatToRawIntBits(Float.NEGATIVE_INFINITY) & 0xFFFF_FFFFL;
            if (elemType == ElementType.F64) return Double.doubleToRawLongBits(Double.NEGATIVE_INFINITY);
            if (elemType == ElementType.I32) return Integer.MIN_VALUE & 0xFFFF_FFFFL;
            if (elemType == ElementType.I64) return Long.MIN_VALUE;
        }
        throw new IllegalArgumentException("Unsupported reduction: " + elemType + " kind=" + reductionKind);
    }

    private static void emitReductionInitScalar(CodeBuilder code, ElementType elemType, int reductionKind, int accSlot) {
        if (elemType == ElementType.F32) {
            float v = reductionKind == REDUCE_SUM ? 0.0f
                    : (reductionKind == REDUCE_MIN ? Float.POSITIVE_INFINITY : Float.NEGATIVE_INFINITY);
            code.loadConstant(v);
            code.fstore(accSlot);
        } else if (elemType == ElementType.F64) {
            double v = reductionKind == REDUCE_SUM ? 0.0d
                    : (reductionKind == REDUCE_MIN ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY);
            code.loadConstant(v);
            code.dstore(accSlot);
        } else if (elemType == ElementType.I32) {
            int v = reductionKind == REDUCE_SUM ? 0
                    : (reductionKind == REDUCE_MIN ? Integer.MAX_VALUE : Integer.MIN_VALUE);
            code.loadConstant(v);
            code.istore(accSlot);
        } else if (elemType == ElementType.I64) {
            long v = reductionKind == REDUCE_SUM ? 0L
                    : (reductionKind == REDUCE_MIN ? Long.MAX_VALUE : Long.MIN_VALUE);
            code.loadConstant(v);
            code.lstore(accSlot);
        } else {
            throw new IllegalArgumentException("Unsupported reduction element type: " + elemType);
        }
    }

    private static void emitReductionInitVec(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType, int reductionKind, int outVecSlot) {
        long bits = reductionIdentityBits(elemType, reductionKind);
        if (elemType == ElementType.F32) {
            emitter.emitBroadcastF32BitsVec(code, bits, outVecSlot);
        } else if (elemType == ElementType.F64) {
            emitter.emitBroadcastF64BitsVec(code, bits, outVecSlot);
        } else if (elemType == ElementType.I32) {
            emitter.emitBroadcastI32BitsVec(code, bits, outVecSlot);
        } else if (elemType == ElementType.I64) {
            emitter.emitBroadcastI64BitsVec(code, bits, outVecSlot);
        } else {
            throw new IllegalArgumentException("Unsupported reduction element type: " + elemType);
        }
    }

    private static void emitReductionCombineVec(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType, int reductionKind, int accSlot, int valSlot) {
        KernelKind kind = reductionKind == REDUCE_SUM ? KernelKind.BINARY_ADD
                : (reductionKind == REDUCE_MIN ? KernelKind.BINARY_MIN : KernelKind.BINARY_MAX);
        if (elemType == ElementType.F32) {
            if (reductionKind == REDUCE_SUM) emitter.emitAddF32Vec(code, accSlot, valSlot, accSlot);
            else if (reductionKind == REDUCE_MIN) emitter.emitMinF32Vec(code, accSlot, valSlot, accSlot);
            else emitter.emitMaxF32Vec(code, accSlot, valSlot, accSlot);
        } else if (elemType == ElementType.F64) {
            if (reductionKind == REDUCE_SUM) emitter.emitAddF64Vec(code, accSlot, valSlot, accSlot);
            else emitter.emitBinaryF64Vec(code, kind, accSlot, valSlot, accSlot);
        } else if (elemType == ElementType.I32) {
            if (reductionKind == REDUCE_SUM) emitter.emitAddI32Vec(code, accSlot, valSlot, accSlot);
            else if (reductionKind == REDUCE_MIN) emitter.emitMinI32Vec(code, accSlot, valSlot, accSlot);
            else emitter.emitMaxI32Vec(code, accSlot, valSlot, accSlot);
        } else if (elemType == ElementType.I64) {
            if (reductionKind == REDUCE_SUM) emitter.emitAddI64Vec(code, accSlot, valSlot, accSlot);
            else emitter.emitBinaryI64Vec(code, kind, accSlot, valSlot, accSlot);
        } else {
            throw new IllegalArgumentException("Unsupported reduction element type: " + elemType);
        }
    }

    private static void emitReductionHorizontal(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType, int reductionKind, int vecSlot, int scalarAccSlot) {
        if (elemType == ElementType.F32) {
            if (reductionKind == REDUCE_SUM) emitter.emitHorizontalSumToF32(code, vecSlot, scalarAccSlot);
            else if (reductionKind == REDUCE_MIN) emitter.emitHorizontalMinToF32(code, vecSlot, scalarAccSlot);
            else emitter.emitHorizontalMaxToF32(code, vecSlot, scalarAccSlot);
        } else if (elemType == ElementType.F64) {
            if (reductionKind == REDUCE_SUM) emitter.emitHorizontalSumToF64(code, vecSlot, scalarAccSlot);
            else if (reductionKind == REDUCE_MIN) emitter.emitHorizontalMinToF64(code, vecSlot, scalarAccSlot);
            else emitter.emitHorizontalMaxToF64(code, vecSlot, scalarAccSlot);
        } else if (elemType == ElementType.I32) {
            if (reductionKind == REDUCE_SUM) emitter.emitHorizontalSumToI32(code, vecSlot, scalarAccSlot);
            else if (reductionKind == REDUCE_MIN) emitter.emitHorizontalMinToI32(code, vecSlot, scalarAccSlot);
            else emitter.emitHorizontalMaxToI32(code, vecSlot, scalarAccSlot);
        } else if (elemType == ElementType.I64) {
            if (reductionKind == REDUCE_SUM) emitter.emitHorizontalSumToI64(code, vecSlot, scalarAccSlot);
            else if (reductionKind == REDUCE_MIN) emitter.emitHorizontalMinToI64(code, vecSlot, scalarAccSlot);
            else emitter.emitHorizontalMaxToI64(code, vecSlot, scalarAccSlot);
        } else {
            throw new IllegalArgumentException("Unsupported reduction element type: " + elemType);
        }
    }

    private static void emitReductionCombineScalar(CodeBuilder code, ElementType elemType, int reductionKind, int accSlot, int valSlot) {
        emitScalarLoadLocal(code, elemType, accSlot);
        emitScalarLoadLocal(code, elemType, valSlot);
        if (elemType == ElementType.F32) {
            if (reductionKind == REDUCE_SUM) code.fadd();
            else if (reductionKind == REDUCE_MIN) code.invokestatic(CD_MATH, "min", MTD_MATH_MIN_F);
            else code.invokestatic(CD_MATH, "max", MTD_MATH_MAX_F);
        } else if (elemType == ElementType.F64) {
            if (reductionKind == REDUCE_SUM) code.dadd();
            else if (reductionKind == REDUCE_MIN) code.invokestatic(CD_MATH, "min", MTD_MATH_MIN_D);
            else code.invokestatic(CD_MATH, "max", MTD_MATH_MAX_D);
        } else if (elemType == ElementType.I32) {
            if (reductionKind == REDUCE_SUM) code.iadd();
            else if (reductionKind == REDUCE_MIN) code.invokestatic(CD_MATH, "min", MTD_MATH_MIN_I);
            else code.invokestatic(CD_MATH, "max", MTD_MATH_MAX_I);
        } else if (elemType == ElementType.I64) {
            if (reductionKind == REDUCE_SUM) code.ladd();
            else if (reductionKind == REDUCE_MIN) code.invokestatic(CD_MATH, "min", MethodTypeDesc.of(CD_LONG, CD_LONG, CD_LONG));
            else code.invokestatic(CD_MATH, "max", MethodTypeDesc.of(CD_LONG, CD_LONG, CD_LONG));
        } else {
            throw new IllegalArgumentException("Unsupported reduction element type: " + elemType);
        }
        emitScalarStoreLocal(code, elemType, accSlot);
    }

    private static void emitScalarReturn(CodeBuilder code, ElementType elemType, int accSlot) {
        emitScalarLoadLocal(code, elemType, accSlot);
        if (elemType == ElementType.F32) code.freturn();
        else if (elemType == ElementType.F64) code.dreturn();
        else if (elemType == ElementType.I32) code.ireturn();
        else if (elemType == ElementType.I64) code.lreturn();
        else throw new IllegalArgumentException("Unsupported return type: " + elemType);
    }

    private static void emitScalarReductionLoop(CodeBuilder code, IntrinsicEmitter emitter, ExprKernelSpec spec,
                                                java.util.ArrayList<ExprNode> topo,
                                                java.util.IdentityHashMap<ExprNode, Integer> nodeScalarSlots,
                                                int[] inputPtrSlots, int lenSlot,
                                                int ptrTmpSlot, int strideLongSlot, int iSlot, int offsetLongSlot,
                                                int scalarAccSlot, int[] scalarParamSlots, boolean resetIndex) {
        Label loopEnd = code.newLabel();
        Label loopStart = code.newLabel();
        if (resetIndex) {
            code.iconst_0();
            code.istore(iSlot);
        }
        code.labelBinding(loopStart);
        code.iload(iSlot);
        code.iload(lenSlot);
        code.if_icmpge(loopEnd);

        code.iload(iSlot);
        code.i2l();
        code.ldc((long) spec.elemType().byteSize);
        code.lmul();
        {
            String[] hd = spec.paramHeapArrayDescs();
            if (hd != null) {
                long bo = 0L;
                for (int hi = 0; hi < hd.length; hi++) { if (hd[hi] != null) { bo = arrayBaseOffsetBytes(hd[hi]); break; } }
                code.ldc(bo);
                code.ladd();
            }
        }
        code.lstore(offsetLongSlot);

        for (int ni = 0; ni < topo.size(); ni++) {
            emitExprNodeScalar(code, emitter, topo.get(ni), nodeScalarSlots, spec.elemType(),
                    spec.paramTypeTags(), inputPtrSlots, iSlot, offsetLongSlot, ptrTmpSlot, strideLongSlot,
                    scalarParamSlots, spec.scalars(), spec.paramHeapArrayDescs(), spec.inputPtrParamIndices());
        }
        Integer rootSlot = nodeScalarSlots.get(spec.root());
        emitReductionCombineScalar(code, spec.elemType(), spec.reductionKind(), scalarAccSlot, rootSlot);

        code.iinc(iSlot, 1);
        code.goto_(loopStart);
        code.labelBinding(loopEnd);
    }

    public static MethodHandle emitExpressionTreeKernel(ExprKernelSpec spec, IntrinsicEmitter emitter) {
        if (!emitter.hasCompareBlend() && exprTreeUsesCompareOrSelect(spec.root())) {
            return null;
        }
        MethodTypeDesc methodDesc = methodDescForExpr(spec);
        return emitExpressionTreeKernel0(spec, methodDesc, emitter, false);
    }

    public static MethodHandle emitExpressionTreeKernelObject(Object spec, Object emitter) {
        return emitExpressionTreeKernel((ExprKernelSpec) spec, (IntrinsicEmitter) emitter);
    }

    public static MethodHandle emitExpressionTreeScalarKernelObject(Object spec, Object methodDesc, Object emitter) {
        return emitExpressionTreeScalarKernel((ExprKernelSpec) spec, (MethodTypeDesc) methodDesc, (IntrinsicEmitter) emitter);
    }

    public static MethodHandle emitExpressionTreeScalarKernel(ExprKernelSpec spec, MethodTypeDesc methodDesc, IntrinsicEmitter emitter) {
        return emitExpressionTreeKernel0(spec, methodDesc, emitter, true);
    }

    private static MethodTypeDesc methodDescForExpr(ExprKernelSpec spec) {
        ClassDesc ret = CD_VOID;
        if (spec.isReduction()) {
            ElementType elemType = spec.elemType();
            if (elemType == ElementType.F32) ret = CD_FLOAT;
            else if (elemType == ElementType.F64) ret = CD_DOUBLE;
            else if (elemType == ElementType.I32) ret = CD_INT;
            else if (elemType == ElementType.I64) ret = CD_LONG;
            else throw new IllegalArgumentException("Unsupported reduction element type: " + elemType);
        }
        int[] tags = spec.paramTypeTags();
        String[] heap = spec.paramHeapArrayDescs();
        ClassDesc[] params = new ClassDesc[tags.length];
        for (int i = 0; i < tags.length; i++) {
            if (isHeapParam(heap, i)) params[i] = ClassDesc.ofDescriptor(heap[i]);
            else if (tags[i] == PT_LONG) params[i] = CD_LONG;
            else if (tags[i] == PT_INT) params[i] = CD_INT;
            else if (tags[i] == PT_FLOAT) params[i] = CD_FLOAT;
            else if (tags[i] == PT_DOUBLE) params[i] = CD_DOUBLE;
            else throw new IllegalArgumentException("Unknown tag: " + tags[i]);
        }
        return MethodTypeDesc.of(ret, params);
    }

    private static MethodTypeDesc methodDescFromTags(int[] tags) {
        ClassDesc[] params = new ClassDesc[tags.length];
        for (int i = 0; i < tags.length; i++) {
            if (tags[i] == PT_LONG) params[i] = CD_LONG;
            else if (tags[i] == PT_INT) params[i] = CD_INT;
            else if (tags[i] == PT_FLOAT) params[i] = CD_FLOAT;
            else if (tags[i] == PT_DOUBLE) params[i] = CD_DOUBLE;
            else throw new IllegalArgumentException("Unknown tag: " + tags[i]);
        }
        return MethodTypeDesc.of(CD_VOID, params);
    }

    private static MethodHandle emitExpressionTreeKernel0(ExprKernelSpec spec, MethodTypeDesc methodDesc, IntrinsicEmitter emitter, boolean scalarOnly) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(methodDesc, "methodDesc");
        Objects.requireNonNull(emitter, "emitter");
        if (!scalarOnly && !emitter.hasCompareBlend() && exprTreeUsesCompareOrSelect(spec.root())) {
            return null;
        }

        java.util.ArrayList<ExprNode> topo = new java.util.ArrayList<>();
        java.util.IdentityHashMap<ExprNode, Boolean> seen = new java.util.IdentityHashMap<>();
        collectTopo(spec.root(), seen, topo);

        java.util.IdentityHashMap<ExprNode, Integer> nodeSlots = new java.util.IdentityHashMap<>();
        java.util.IdentityHashMap<ExprNode, Integer> nodeScalarSlots = new java.util.IdentityHashMap<>();

        int[] tags = spec.paramTypeTags();
        String[] heapDescs = spec.paramHeapArrayDescs();
        boolean anyHeap = false;
        boolean allHeap = true;
        long heapBaseOffset = 0L;
        if (heapDescs != null) {
            if (!spec.isReduction()) {
                if (isHeapParam(heapDescs, spec.outPtrParamIndex())) {
                    anyHeap = true;
                    heapBaseOffset = arrayBaseOffsetBytes(heapDescs[spec.outPtrParamIndex()]);
                } else {
                    allHeap = false;
                }
            }
            for (int ip : spec.inputPtrParamIndices()) {
                if (isHeapParam(heapDescs, ip)) {
                    long bo = arrayBaseOffsetBytes(heapDescs[ip]);
                    if (!anyHeap) {
                        anyHeap = true;
                        heapBaseOffset = bo;
                    } else if (heapBaseOffset != bo) {
                        // Mixed array base offsets are not supported by a single shared offset slot
                        return null;
                    }
                } else {
                    allHeap = false;
                }
            }
            if (anyHeap && !allHeap) {
                // Do not add heapBaseOffset to raw off-heap pointers in vector/scalar loops
                return null;
            }
            if (anyHeap) {
                // no heap support for specialized strided/gather sub-modes
                if (spec.outStrideKind() != ExprNode.STRIDE_UNIT || spec.outConstOffset() != 0) {
                    return null;
                }
                java.util.ArrayList<ExprNode> topoCheck = new java.util.ArrayList<>();
                collectTopo(spec.root(), new java.util.IdentityHashMap<>(), topoCheck);
                for (ExprNode n : topoCheck) {
                    if (n.isLoad && (n.strideKind == ExprNode.STRIDE_AFFINE || n.strideKind == ExprNode.STRIDE_GATHER)) {
                        return null;
                    }
                }
            }
        }
        final long fHeapBaseOffset = heapBaseOffset;
        final boolean fAnyHeap = anyHeap;
        int base = totalParamSlots(tags, heapDescs);

        int iSlot = base;
        int stripEndSlot = iSlot + 1;
        int limitSlot = stripEndSlot + 1;
        int offsetLongSlot = limitSlot + 1;
        int ptrTmpSlot = offsetLongSlot + 2;
        int strideLongSlot = ptrTmpSlot + 2;

        int next = strideLongSlot + 2;
        int[] scalarVecSlots = new int[spec.scalars().length];
        for (int i = 0; i < spec.scalars().length; i++) {
            scalarVecSlots[i] = next++;
        }

        for (int i = 0; i < topo.size(); i++) {
            nodeSlots.put(topo.get(i), next++);
        }

        // scalar locals for tail/fallback evaluation
        int[] scalarParamSlots = new int[spec.scalars().length];
        for (int i = 0; i < spec.scalars().length; i++) {
            scalarParamSlots[i] = paramSlot(tags, spec.scalars()[i].paramIndex(), heapDescs);
        }
        int tailISlot = next++;
        int tailOffsetSlot = next;
        next += 2;
        for (int i = 0; i < topo.size(); i++) {
            ExprNode n = topo.get(i);
            nodeScalarSlots.put(n, next);
            next += n.isCmp ? 1 : scalarSlotSize(spec.elemType());
        }
        int tailResultSlot = next;
        next += scalarSlotSize(spec.elemType());

        final boolean isReduction = spec.isReduction();
        int vectorWidth = vectorWidthFor(spec.elemType());
        int unroll = spec.recommendedUnroll();
        int liveMasks = 0;
        for (int i = 0; i < topo.size(); i++) {
            if (topo.get(i).isCmp) liveMasks++;
        }
        if (liveMasks >= 4) {
            unroll = 1;
        } else if (liveMasks >= 2 && unroll > 2) {
            unroll = 2;
        }
        if (isReduction && unroll < 4 && liveMasks < 2) {
            unroll = 4;
        }
        if (unroll < 1) unroll = 1;
        if (unroll > 4) unroll = 4;
        final int fUnroll = unroll;
        final int fVectorWidth = vectorWidth;
        final int byteSize = spec.elemType().byteSize;
        final int mainStep = vectorWidth * unroll;
        final int stripSize = stripSizeFor(spec.elemType(), spec.inputPtrParamIndices().length + (isReduction ? 0 : 1));

        final int[] accVecSlots = new int[isReduction ? fUnroll : 0];
        for (int i = 0; i < accVecSlots.length; i++) {
            accVecSlots[i] = next++;
        }
        final int scalarAccSlot = next;
        if (isReduction) {
            next += scalarSlotSize(spec.elemType());
        }

        final int fNext = next;
        final int fISlot = iSlot;
        final int fStripEndSlot = stripEndSlot;
        final int fLimitSlot = limitSlot;
        final int fOffsetLongSlot = offsetLongSlot;
        final int fPtrTmpSlot = ptrTmpSlot;
        final int fStrideLongSlot = strideLongSlot;
        final int fTailISlot = tailISlot;
        final int fTailOffsetSlot = tailOffsetSlot;
        final int fTailResultSlot = tailResultSlot;

        int[] inputPtrSlots = new int[spec.inputPtrParamIndices().length];
        for (int i = 0; i < spec.inputPtrParamIndices().length; i++) {
            inputPtrSlots[i] = paramSlot(tags, spec.inputPtrParamIndices()[i], heapDescs);
        }
        final int outPtrSlot = isReduction ? -1 : paramSlot(tags, spec.outPtrParamIndex(), heapDescs);
        final int lenSlot = paramSlot(tags, spec.lenParamIndex(), heapDescs);

        final java.util.ArrayList<ExprNode> fTopo = topo;

        final ClassDesc kernelOwner = ClassDesc.of("jdk.internal.vm.vector", "ExprKernel");
        final MethodTypeDesc overlapsMtd = MethodTypeDesc.of(ConstantDescs.CD_boolean, CD_LONG, CD_LONG, CD_LONG, CD_LONG);
        final MethodTypeDesc overlapsDirMtd = MethodTypeDesc.of(ConstantDescs.CD_boolean, CD_LONG, CD_LONG, CD_LONG);

        byte[] bytes = ClassFile.of().build(kernelOwner,
                classBuilder -> {
                    classBuilder.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
                    if (!isReduction) {
                        classBuilder.withMethod("overlapsDir", overlapsDirMtd,
                                ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL,
                                methodBuilder -> methodBuilder.withCode(codeBuilder -> {
                                    // True only when bytes > 0 and addrOut lies strictly inside (addrIn, addrIn + bytes)
                                    Label retFalse = codeBuilder.newLabel();
                                    codeBuilder.lload(4);
                                    codeBuilder.lconst_0();
                                    codeBuilder.lcmp();
                                    codeBuilder.ifle(retFalse);
                                    codeBuilder.lload(0);
                                    codeBuilder.lload(2);
                                    codeBuilder.lcmp();
                                    codeBuilder.ifeq(retFalse);
                                    codeBuilder.lload(0);
                                    codeBuilder.lload(2);
                                    codeBuilder.lsub();
                                    codeBuilder.lload(4);
                                    codeBuilder.invokestatic(ConstantDescs.CD_Long, "compareUnsigned",
                                            MethodTypeDesc.of(ConstantDescs.CD_int, CD_LONG, CD_LONG));
                                    codeBuilder.ifge(retFalse);
                                    codeBuilder.iconst_1();
                                    codeBuilder.ireturn();
                                    codeBuilder.labelBinding(retFalse);
                                    codeBuilder.iconst_0();
                                    codeBuilder.ireturn();
                                }));
                        classBuilder.withMethod("overlaps", overlapsMtd,
                                ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL,
                                methodBuilder -> methodBuilder.withCode(codeBuilder -> {
                                    Label retFalse = codeBuilder.newLabel();
                                    Label retTrue = codeBuilder.newLabel();
                                    Label aAfterB = codeBuilder.newLabel();
                                    codeBuilder.lload(2);
                                    codeBuilder.lconst_0();
                                    codeBuilder.lcmp();
                                    codeBuilder.iflt(retTrue);
                                    codeBuilder.lload(6);
                                    codeBuilder.lconst_0();
                                    codeBuilder.lcmp();
                                    codeBuilder.iflt(retTrue);
                                    codeBuilder.lload(2);
                                    codeBuilder.lconst_0();
                                    codeBuilder.lcmp();
                                    codeBuilder.ifeq(retFalse);
                                    codeBuilder.lload(6);
                                    codeBuilder.lconst_0();
                                    codeBuilder.lcmp();
                                    codeBuilder.ifeq(retFalse);
                                    codeBuilder.lload(0);
                                    codeBuilder.lload(4);
                                    codeBuilder.invokestatic(ConstantDescs.CD_Long, "compareUnsigned",
                                            MethodTypeDesc.of(ConstantDescs.CD_int, CD_LONG, CD_LONG));
                                    codeBuilder.ifgt(aAfterB);
                                    codeBuilder.lload(4);
                                    codeBuilder.lload(0);
                                    codeBuilder.lsub();
                                    codeBuilder.lload(2);
                                    codeBuilder.invokestatic(ConstantDescs.CD_Long, "compareUnsigned",
                                            MethodTypeDesc.of(ConstantDescs.CD_int, CD_LONG, CD_LONG));
                                    codeBuilder.ifge(retFalse);
                                    codeBuilder.iconst_1();
                                    codeBuilder.ireturn();
                                    codeBuilder.labelBinding(aAfterB);
                                    codeBuilder.lload(0);
                                    codeBuilder.lload(4);
                                    codeBuilder.lsub();
                                    codeBuilder.lload(6);
                                    codeBuilder.invokestatic(ConstantDescs.CD_Long, "compareUnsigned",
                                            MethodTypeDesc.of(ConstantDescs.CD_int, CD_LONG, CD_LONG));
                                    codeBuilder.ifge(retFalse);
                                    codeBuilder.iconst_1();
                                    codeBuilder.ireturn();
                                    codeBuilder.labelBinding(retTrue);
                                    codeBuilder.iconst_1();
                                    codeBuilder.ireturn();
                                    codeBuilder.labelBinding(retFalse);
                                    codeBuilder.iconst_0();
                                    codeBuilder.ireturn();
                                }));
                    }
                    classBuilder.withMethod("run", methodDesc,
                            ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL,
                            methodBuilder -> {
                                annotateForceInline(methodBuilder);
                                methodBuilder.withCode(codeBuilder -> {

                                    if (isReduction) {
                                        emitReductionInitScalar(codeBuilder, spec.elemType(), spec.reductionKind(), scalarAccSlot);
                                        Label lenOk = codeBuilder.newLabel();
                                        codeBuilder.iload(lenSlot);
                                        codeBuilder.ifgt(lenOk);
                                        emitScalarReturn(codeBuilder, spec.elemType(), scalarAccSlot);
                                        codeBuilder.labelBinding(lenOk);
                                        if (scalarOnly) {
                                            emitScalarReductionLoop(codeBuilder, emitter, spec, fTopo, nodeScalarSlots, inputPtrSlots, lenSlot,
                                                    fPtrTmpSlot, fStrideLongSlot, fTailISlot, fTailOffsetSlot, scalarAccSlot, scalarParamSlots, true);
                                            emitScalarReturn(codeBuilder, spec.elemType(), scalarAccSlot);
                                            return;
                                        }

                                        for (int si = 0; si < spec.scalars().length; si++) {
                                            ScalarBinding sb = spec.scalars()[si];
                                            if (sb.kind() == SCALAR_F32_PARAM) {
                                                emitter.emitBroadcastF32Vec(codeBuilder, scalarParamSlots[si], scalarVecSlots[si]);
                                            } else if (sb.kind() == SCALAR_F64_PARAM) {
                                                emitter.emitBroadcastF64Vec(codeBuilder, scalarParamSlots[si], scalarVecSlots[si]);
                                            } else if (sb.kind() == SCALAR_I32_PARAM) {
                                                emitBroadcastI32ConstOrParam(codeBuilder, emitter, scalarParamSlots[si], scalarVecSlots[si], true, sb.constBits(), fTailISlot);
                                            } else if (sb.kind() == SCALAR_I64_PARAM) {
                                                emitBroadcastI64ConstOrParam(codeBuilder, emitter, scalarParamSlots[si], scalarVecSlots[si], true, sb.constBits(), fTailOffsetSlot);
                                            } else if (sb.kind() == SCALAR_F32_CONST) {
                                                codeBuilder.ldc(Float.intBitsToFloat((int) sb.constBits()));
                                                codeBuilder.fstore(fTailISlot);
                                                emitter.emitBroadcastF32Vec(codeBuilder, fTailISlot, scalarVecSlots[si]);
                                            } else if (sb.kind() == SCALAR_F64_CONST) {
                                                codeBuilder.ldc(Double.longBitsToDouble(sb.constBits()));
                                                codeBuilder.dstore(fTailOffsetSlot);
                                                emitter.emitBroadcastF64Vec(codeBuilder, fTailOffsetSlot, scalarVecSlots[si]);
                                            } else if (sb.kind() == SCALAR_I32_CONST) {
                                                emitBroadcastI32ConstOrParam(codeBuilder, emitter, -1, scalarVecSlots[si], false, sb.constBits(), fTailISlot);
                                            } else if (sb.kind() == SCALAR_I64_CONST) {
                                                emitBroadcastI64ConstOrParam(codeBuilder, emitter, -1, scalarVecSlots[si], false, sb.constBits(), fTailOffsetSlot);
                                            } else {
                                                throw new UnsupportedOperationException("Unknown scalar kind: " + sb.kind());
                                            }
                                        }

                                        for (int u = 0; u < fUnroll; u++) {
                                            emitReductionInitVec(codeBuilder, emitter, spec.elemType(), spec.reductionKind(), accVecSlots[u]);
                                        }

                                        codeBuilder.iconst_0();
                                        codeBuilder.istore(fISlot);

                                        // Single counted main vector loop so C2 scalarizes all accumulators into YMM registers
                                        codeBuilder.iload(lenSlot);
                                        codeBuilder.ldc(mainStep);
                                        codeBuilder.isub();
                                        codeBuilder.ldc(1);
                                        codeBuilder.iadd();
                                        codeBuilder.istore(fLimitSlot);

                                        Label mainEnd = codeBuilder.newLabel();
                                        Label mainLoop = codeBuilder.newLabel();
                                        codeBuilder.labelBinding(mainLoop);
                                        codeBuilder.iload(fISlot);
                                        codeBuilder.iload(fLimitSlot);
                                        codeBuilder.if_icmpge(mainEnd);

                                        for (int u = 0; u < fUnroll; u++) {
                                            int elemOffset = u * fVectorWidth * byteSize;
                                            codeBuilder.iload(fISlot);
                                            codeBuilder.i2l();
                                            codeBuilder.ldc((long) byteSize);
                                            codeBuilder.lmul();
                                            if (elemOffset != 0) {
                                                codeBuilder.ldc((long) elemOffset);
                                                codeBuilder.ladd();
                                            }
                                            if (fAnyHeap) {
                                                codeBuilder.ldc(fHeapBaseOffset);
                                                codeBuilder.ladd();
                                            }
                                            codeBuilder.lstore(fOffsetLongSlot);

                                            for (int ni = 0; ni < fTopo.size(); ni++) {
                                                emitExprNodeVector(codeBuilder, fTopo.get(ni), nodeSlots, spec.elemType(), emitter,
                                                        tags, inputPtrSlots, -1, fISlot, u * fVectorWidth,
                                                        fOffsetLongSlot, fPtrTmpSlot, fStrideLongSlot, scalarVecSlots,
                                                        heapDescs, spec.inputPtrParamIndices(), spec.outPtrParamIndex());
                                            }
                                            Integer rootSlot = nodeSlots.get(spec.root());
                                            emitReductionCombineVec(codeBuilder, emitter, spec.elemType(), spec.reductionKind(), accVecSlots[u], rootSlot);
                                        }

                                        codeBuilder.iload(fISlot);
                                        codeBuilder.ldc(mainStep);
                                        codeBuilder.iadd();
                                        codeBuilder.istore(fISlot);
                                        codeBuilder.goto_(mainLoop);
                                        codeBuilder.labelBinding(mainEnd);

                                        if (fUnroll == 4) {
                                            emitReductionCombineVec(codeBuilder, emitter, spec.elemType(), spec.reductionKind(), accVecSlots[0], accVecSlots[1]);
                                            emitReductionCombineVec(codeBuilder, emitter, spec.elemType(), spec.reductionKind(), accVecSlots[2], accVecSlots[3]);
                                            emitReductionCombineVec(codeBuilder, emitter, spec.elemType(), spec.reductionKind(), accVecSlots[0], accVecSlots[2]);
                                        } else {
                                            for (int u = 1; u < fUnroll; u++) {
                                                emitReductionCombineVec(codeBuilder, emitter, spec.elemType(), spec.reductionKind(), accVecSlots[0], accVecSlots[u]);
                                            }
                                        }

                                        // 1x single-vector cleanup loop
                                        codeBuilder.iload(lenSlot);
                                        codeBuilder.ldc(fVectorWidth);
                                        codeBuilder.isub();
                                        codeBuilder.ldc(1);
                                        codeBuilder.iadd();
                                        codeBuilder.istore(fLimitSlot);

                                        Label cleanupEnd = codeBuilder.newLabel();
                                        Label cleanupLoop = codeBuilder.newLabel();
                                        codeBuilder.labelBinding(cleanupLoop);
                                        codeBuilder.iload(fISlot);
                                        codeBuilder.iload(fLimitSlot);
                                        codeBuilder.if_icmpge(cleanupEnd);

                                        codeBuilder.iload(fISlot);
                                        codeBuilder.i2l();
                                        codeBuilder.ldc((long) byteSize);
                                        codeBuilder.lmul();
                                        if (fAnyHeap) {
                                            codeBuilder.ldc(fHeapBaseOffset);
                                            codeBuilder.ladd();
                                        }
                                        codeBuilder.lstore(fOffsetLongSlot);

                                        for (int ni = 0; ni < fTopo.size(); ni++) {
                                            emitExprNodeVector(codeBuilder, fTopo.get(ni), nodeSlots, spec.elemType(), emitter,
                                                    tags, inputPtrSlots, -1, fISlot, 0,
                                                    fOffsetLongSlot, fPtrTmpSlot, fStrideLongSlot, scalarVecSlots,
                                                    heapDescs, spec.inputPtrParamIndices(), spec.outPtrParamIndex());
                                        }
                                        Integer rootSlot2 = nodeSlots.get(spec.root());
                                        emitReductionCombineVec(codeBuilder, emitter, spec.elemType(), spec.reductionKind(), accVecSlots[0], rootSlot2);

                                        codeBuilder.iload(fISlot);
                                        codeBuilder.ldc(fVectorWidth);
                                        codeBuilder.iadd();
                                        codeBuilder.istore(fISlot);
                                        codeBuilder.goto_(cleanupLoop);
                                        codeBuilder.labelBinding(cleanupEnd);

                                        emitReductionHorizontal(codeBuilder, emitter, spec.elemType(), spec.reductionKind(), accVecSlots[0], scalarAccSlot);

                                        emitScalarReductionLoop(codeBuilder, emitter, spec, fTopo, nodeScalarSlots, inputPtrSlots, lenSlot,
                                                fPtrTmpSlot, fStrideLongSlot, fISlot, fTailOffsetSlot, scalarAccSlot, scalarParamSlots, false);

                                        emitScalarReturn(codeBuilder, spec.elemType(), scalarAccSlot);
                                        return;
                                    }

                                    Label nonRedLenOk = codeBuilder.newLabel();
                                    codeBuilder.iload(lenSlot);
                                    codeBuilder.ifgt(nonRedLenOk);
                                    codeBuilder.return_();
                                    codeBuilder.labelBinding(nonRedLenOk);

                                    boolean forceScalarForGather = false;
                                    for (int ni = 0; ni < fTopo.size(); ni++) {
                                        ExprNode n = fTopo.get(ni);
                                        if (n.isLoad && n.strideKind == ExprNode.STRIDE_GATHER) {
                                            // Gather table length is unknown at runtime, so aliasing with out cannot be disproved in O(1).
                                            // Intrinsic gather emitters are already scalar loops, so falling back to scalar is sound and avoids boxing.
                                            forceScalarForGather = true;
                                            break;
                                        }
                                    }

                                    if (scalarOnly || forceScalarForGather) {
                                        emitScalarLoop(codeBuilder, emitter, spec, fTopo, nodeScalarSlots, inputPtrSlots, outPtrSlot, lenSlot,
                                                fPtrTmpSlot, fStrideLongSlot, fTailISlot, fTailOffsetSlot, fTailResultSlot, scalarParamSlots);
                                        codeBuilder.return_();
                                        return;
                                    }

                                    // alias guard, check every distinct load span (including gather index buffer)
                                    java.util.ArrayList<ExprNode> checkLoads = new java.util.ArrayList<>();
                                    java.util.HashSet<String> seenSpans = new java.util.HashSet<>();
                                    for (int ni = 0; ni < fTopo.size(); ni++) {
                                        ExprNode n = fTopo.get(ni);
                                        if (n.isLoad) {
                                            String key = n.inputIndex + ":" + n.strideKind + ":" + n.constStride
                                                    + ":" + n.strideParamIndex + ":" + n.constOffset + ":" + n.indexInputIndex;
                                            if (seenSpans.add(key)) {
                                                checkLoads.add(n);
                                            }
                                        }
                                    }

                                    Label aliasOk = codeBuilder.newLabel();
                                    if (!checkLoads.isEmpty()) {
                                        Label doScalar = codeBuilder.newLabel();
                                        if (fAnyHeap) {
                                            boolean outHeap = isHeapParam(heapDescs, spec.outPtrParamIndex());
                                            for (int ci = 0; ci < checkLoads.size(); ci++) {
                                                ExprNode ld = checkLoads.get(ci);
                                                int inParam = spec.inputPtrParamIndices()[ld.inputIndex];
                                                boolean inHeap = isHeapParam(heapDescs, inParam);
                                                if (outHeap && inHeap) {
                                                    codeBuilder.aload(outPtrSlot);
                                                    codeBuilder.aload(inputPtrSlots[ld.inputIndex]);
                                                    Label heapNotSame = codeBuilder.newLabel();
                                                    codeBuilder.if_acmpne(heapNotSame);
                                                    boolean inContigOffset = ld.strideKind == ExprNode.STRIDE_UNIT
                                                            || (ld.strideKind == ExprNode.STRIDE_AFFINE && ld.strideParamIndex < 0 && ld.constStride == 1);
                                                    boolean outContigOffset = spec.outStrideKind() == ExprNode.STRIDE_UNIT
                                                            || (spec.outStrideKind() == ExprNode.STRIDE_AFFINE && spec.outStrideParamIndex() < 0 && spec.outConstStride() == 1);
                                                    int inConstOffset = (ld.strideKind == ExprNode.STRIDE_AFFINE) ? ld.constOffset : 0;
                                                    int outConstOffset = (spec.outStrideKind() == ExprNode.STRIDE_AFFINE) ? spec.outConstOffset() : 0;
                                                    if (inContigOffset && outContigOffset && inConstOffset >= outConstOffset) {
                                                        // forward-safe same-base contiguous/constant-offset access
                                                    } else {
                                                        codeBuilder.goto_(doScalar);
                                                    }
                                                    codeBuilder.labelBinding(heapNotSame);
                                                } else if (outHeap != inHeap) {
                                                    codeBuilder.goto_(doScalar);
                                                }
                                                if (ld.strideKind == ExprNode.STRIDE_GATHER) {
                                                    int idxParam = spec.inputPtrParamIndices()[ld.indexInputIndex];
                                                    boolean idxHeap = isHeapParam(heapDescs, idxParam);
                                                    if (outHeap && idxHeap) {
                                                        codeBuilder.aload(outPtrSlot);
                                                        codeBuilder.aload(inputPtrSlots[ld.indexInputIndex]);
                                                        codeBuilder.if_acmpeq(doScalar);
                                                    } else if (outHeap != idxHeap) {
                                                        codeBuilder.goto_(doScalar);
                                                    }
                                                }
                                            }
                                        } else {
                                            boolean outStrided = spec.outStrideKind() == ExprNode.STRIDE_AFFINE
                                                    && (spec.outConstStride() != 1 || spec.outStrideParamIndex() >= 0);
                                            for (int ci = 0; ci < checkLoads.size(); ci++) {
                                                ExprNode ld = checkLoads.get(ci);
                                                if (ld.strideKind == ExprNode.STRIDE_GATHER) {
                                                    continue;
                                                }
                                                int in = ld.inputIndex;
                                                boolean inStrided = ld.strideKind == ExprNode.STRIDE_AFFINE
                                                        && (ld.constStride != 1 || ld.strideParamIndex >= 0);
                                                if (!outStrided && !inStrided) {
                                                    int inConstOffset = (ld.strideKind == ExprNode.STRIDE_AFFINE) ? ld.constOffset : 0;
                                                    int outConstOffset = (spec.outStrideKind() == ExprNode.STRIDE_AFFINE) ? spec.outConstOffset() : 0;
                                                    codeBuilder.lload(outPtrSlot);
                                                    codeBuilder.lload(inputPtrSlots[in]);
                                                    codeBuilder.lcmp();
                                                    Label notSameBase = codeBuilder.newLabel();
                                                    Label sameBaseDone = codeBuilder.newLabel();
                                                    codeBuilder.ifne(notSameBase);
                                                    if (inConstOffset < outConstOffset) {
                                                        codeBuilder.goto_(doScalar);
                                                    } else {
                                                        codeBuilder.goto_(sameBaseDone);
                                                    }
                                                    codeBuilder.labelBinding(notSameBase);
                                                    codeBuilder.lload(outPtrSlot);
                                                    if (outConstOffset != 0) {
                                                        codeBuilder.ldc((long) outConstOffset * (long) byteSize);
                                                        codeBuilder.ladd();
                                                    }
                                                    codeBuilder.lload(inputPtrSlots[in]);
                                                    if (inConstOffset != 0) {
                                                        codeBuilder.ldc((long) inConstOffset * (long) byteSize);
                                                        codeBuilder.ladd();
                                                    }
                                                    codeBuilder.iload(lenSlot);
                                                    codeBuilder.i2l();
                                                    codeBuilder.ldc((long) byteSize);
                                                    codeBuilder.lmul();
                                                    codeBuilder.invokestatic(kernelOwner, "overlapsDir", overlapsDirMtd);
                                                    codeBuilder.ifne(doScalar);
                                                    codeBuilder.labelBinding(sameBaseDone);
                                                } else {
                                                    if (spec.outStrideKind() == ExprNode.STRIDE_AFFINE) {
                                                        emitComputeSpanBounds(codeBuilder, tags, outPtrSlot, lenSlot, byteSize,
                                                                spec.outConstStride(), spec.outStrideParamIndex(), spec.outConstOffset(),
                                                                fOffsetLongSlot, fPtrTmpSlot);
                                                    } else {
                                                        codeBuilder.lload(outPtrSlot);
                                                        codeBuilder.lstore(fOffsetLongSlot);
                                                        codeBuilder.iload(lenSlot);
                                                        codeBuilder.i2l();
                                                        codeBuilder.ldc((long) byteSize);
                                                        codeBuilder.lmul();
                                                        codeBuilder.lstore(fPtrTmpSlot);
                                                    }
                                                    if (ld.strideKind == ExprNode.STRIDE_AFFINE) {
                                                        emitComputeSpanBounds(codeBuilder, tags, inputPtrSlots[in], lenSlot, byteSize,
                                                                ld.constStride, ld.strideParamIndex, ld.constOffset,
                                                                fStrideLongSlot, fTailOffsetSlot);
                                                    } else {
                                                        codeBuilder.lload(inputPtrSlots[in]);
                                                        codeBuilder.lstore(fStrideLongSlot);
                                                        codeBuilder.iload(lenSlot);
                                                        codeBuilder.i2l();
                                                        codeBuilder.ldc((long) byteSize);
                                                        codeBuilder.lmul();
                                                        codeBuilder.lstore(fTailOffsetSlot);
                                                    }
                                                    codeBuilder.lload(fOffsetLongSlot);
                                                    codeBuilder.lload(fPtrTmpSlot);
                                                    codeBuilder.lload(fStrideLongSlot);
                                                    codeBuilder.lload(fTailOffsetSlot);
                                                    codeBuilder.invokestatic(kernelOwner, "overlaps", overlapsMtd);
                                                    codeBuilder.ifne(doScalar);
                                                }
                                            }
                                        }
                                        codeBuilder.goto_(aliasOk);

                                        codeBuilder.labelBinding(doScalar);
                                        emitScalarLoop(codeBuilder, emitter, spec, fTopo, nodeScalarSlots, inputPtrSlots, outPtrSlot, lenSlot,
                                                fPtrTmpSlot, fStrideLongSlot, fTailISlot, fTailOffsetSlot, fTailResultSlot, scalarParamSlots);
                                        codeBuilder.return_();

                                        codeBuilder.labelBinding(aliasOk);
                                    }

                                    // broadcast scalars
                                    for (int si = 0; si < spec.scalars().length; si++) {
                                        ScalarBinding sb = spec.scalars()[si];
                                        if (sb.kind() == SCALAR_F32_PARAM) {
                                            emitter.emitBroadcastF32Vec(codeBuilder, scalarParamSlots[si], scalarVecSlots[si]);
                                        } else if (sb.kind() == SCALAR_F64_PARAM) {
                                            emitter.emitBroadcastF64Vec(codeBuilder, scalarParamSlots[si], scalarVecSlots[si]);
                                        } else if (sb.kind() == SCALAR_I32_PARAM) {
                                            emitBroadcastI32ConstOrParam(codeBuilder, emitter, scalarParamSlots[si], scalarVecSlots[si], true, sb.constBits(), fTailISlot);
                                        } else if (sb.kind() == SCALAR_I64_PARAM) {
                                            emitBroadcastI64ConstOrParam(codeBuilder, emitter, scalarParamSlots[si], scalarVecSlots[si], true, sb.constBits(), fTailOffsetSlot);
                                        } else if (sb.kind() == SCALAR_F32_CONST) {
                                            codeBuilder.ldc(Float.intBitsToFloat((int) sb.constBits()));
                                            codeBuilder.fstore(fTailISlot);
                                            emitter.emitBroadcastF32Vec(codeBuilder, fTailISlot, scalarVecSlots[si]);
                                        } else if (sb.kind() == SCALAR_F64_CONST) {
                                            codeBuilder.ldc(Double.longBitsToDouble(sb.constBits()));
                                            codeBuilder.dstore(fTailOffsetSlot);
                                            emitter.emitBroadcastF64Vec(codeBuilder, fTailOffsetSlot, scalarVecSlots[si]);
                                        } else if (sb.kind() == SCALAR_I32_CONST) {
                                            emitBroadcastI32ConstOrParam(codeBuilder, emitter, -1, scalarVecSlots[si], false, sb.constBits(), fTailISlot);
                                        } else if (sb.kind() == SCALAR_I64_CONST) {
                                            emitBroadcastI64ConstOrParam(codeBuilder, emitter, -1, scalarVecSlots[si], false, sb.constBits(), fTailOffsetSlot);
                                        } else {
                                            throw new UnsupportedOperationException("Unknown scalar kind: " + sb.kind());
                                        }
                                    }

                                    codeBuilder.iconst_0();
                                    codeBuilder.istore(fISlot);

                                    int limit = -1; // dynamic
                                    // limit = len - mainStep + 1
                                    codeBuilder.iload(lenSlot);
                                    codeBuilder.ldc(mainStep);
                                    codeBuilder.isub();
                                    codeBuilder.ldc(1);
                                    codeBuilder.iadd();
                                    codeBuilder.istore(fLimitSlot);

                                    Label outerEnd = codeBuilder.newLabel();
                                    Label outerLoop = codeBuilder.newLabel();
                                    codeBuilder.labelBinding(outerLoop);
                                    codeBuilder.iload(fISlot);
                                    codeBuilder.iload(fLimitSlot);
                                    codeBuilder.if_icmpge(outerEnd);

                                    // stripEnd = (limit - i > stripSize) ? i + stripSize : limit
                                    Label stripUseLimit = codeBuilder.newLabel();
                                    Label stripEndReady = codeBuilder.newLabel();
                                    codeBuilder.iload(fLimitSlot);
                                    codeBuilder.iload(fISlot);
                                    codeBuilder.isub();
                                    codeBuilder.ldc(stripSize);
                                    codeBuilder.if_icmple(stripUseLimit);
                                    codeBuilder.iload(fISlot);
                                    codeBuilder.ldc(stripSize);
                                    codeBuilder.iadd();
                                    codeBuilder.istore(fStripEndSlot);
                                    codeBuilder.goto_(stripEndReady);
                                    codeBuilder.labelBinding(stripUseLimit);
                                    codeBuilder.iload(fLimitSlot);
                                    codeBuilder.istore(fStripEndSlot);
                                    codeBuilder.labelBinding(stripEndReady);

                                    Label innerEnd = codeBuilder.newLabel();
                                    Label innerLoop = codeBuilder.newLabel();
                                    codeBuilder.labelBinding(innerLoop);
                                    codeBuilder.iload(fISlot);
                                    codeBuilder.iload(fStripEndSlot);
                                    codeBuilder.if_icmpge(innerEnd);

                                    for (int u = 0; u < fUnroll; u++) {
                                        int elemOffset = u * fVectorWidth * byteSize;
                                        // offsetLong = (long)(i * byteSize + elemOffset)
                                        codeBuilder.iload(fISlot);
                                        codeBuilder.i2l();
                                        codeBuilder.ldc((long) byteSize);
                                        codeBuilder.lmul();
                                        if (elemOffset != 0) {
                                            codeBuilder.ldc((long) elemOffset);
                                            codeBuilder.ladd();
                                        }
                                        if (fAnyHeap) {
                                            codeBuilder.ldc(fHeapBaseOffset);
                                            codeBuilder.ladd();
                                        }
                                        codeBuilder.lstore(fOffsetLongSlot);

                                        for (int ni = 0; ni < fTopo.size(); ni++) {
                                            emitExprNodeVector(codeBuilder, fTopo.get(ni), nodeSlots, spec.elemType(), emitter,
                                                    tags, inputPtrSlots, outPtrSlot, fISlot, u * fVectorWidth,
                                                    fOffsetLongSlot, fPtrTmpSlot, fStrideLongSlot, scalarVecSlots,
                                                    heapDescs, spec.inputPtrParamIndices(), spec.outPtrParamIndex());
                                        }
                                        Integer rootSlot = nodeSlots.get(spec.root());
                                        boolean outContigOffset = spec.outStrideKind() == ExprNode.STRIDE_AFFINE
                                                && spec.outStrideParamIndex() < 0
                                                && spec.outConstStride() == 1
                                                && (!isHeapParam(heapDescs, spec.outPtrParamIndex()) || spec.outConstOffset() >= 0);
                                        if (spec.outStrideKind() == ExprNode.STRIDE_AFFINE && !outContigOffset) {
                                            emitComputeStrideSlots(codeBuilder, tags, fISlot, u * fVectorWidth, byteSize,
                                                    spec.outConstStride(), spec.outStrideParamIndex(), spec.outConstOffset(),
                                                    fPtrTmpSlot, fStrideLongSlot);
                                            emitStoreStridedElem(codeBuilder, emitter, spec.elemType(), outPtrSlot,
                                                    fPtrTmpSlot, fStrideLongSlot, rootSlot);
                                        } else if (outContigOffset) {
                                            codeBuilder.iload(fISlot);
                                            if (u * fVectorWidth != 0) {
                                                codeBuilder.ldc(u * fVectorWidth);
                                                codeBuilder.iadd();
                                            }
                                            codeBuilder.i2l();
                                            if (spec.outConstOffset() != 0) {
                                                codeBuilder.ldc((long) spec.outConstOffset());
                                                codeBuilder.ladd();
                                            }
                                            codeBuilder.ldc((long) byteSize);
                                            codeBuilder.lmul();
                                            if (fAnyHeap) {
                                                codeBuilder.ldc(fHeapBaseOffset);
                                                codeBuilder.ladd();
                                            }
                                            codeBuilder.lstore(fStrideLongSlot);
                                            if (isHeapParam(heapDescs, spec.outPtrParamIndex())) {
                                                emitStoreElemHeap(codeBuilder, emitter, spec.elemType(), outPtrSlot, fStrideLongSlot, rootSlot);
                                            } else {
                                                emitStoreElem(codeBuilder, emitter, spec.elemType(), outPtrSlot, fStrideLongSlot, fPtrTmpSlot, rootSlot);
                                            }
                                        } else {
                                            if (isHeapParam(heapDescs, spec.outPtrParamIndex())) {
                                                emitStoreElemHeap(codeBuilder, emitter, spec.elemType(), outPtrSlot, fOffsetLongSlot, rootSlot);
                                            } else {
                                                emitStoreElem(codeBuilder, emitter, spec.elemType(), outPtrSlot, fOffsetLongSlot, fPtrTmpSlot, rootSlot);
                                            }
                                        }
                                    }

                                    codeBuilder.iload(fISlot);
                                    codeBuilder.ldc(mainStep);
                                    codeBuilder.iadd();
                                    codeBuilder.istore(fISlot);
                                    codeBuilder.goto_(innerLoop);
                                    codeBuilder.labelBinding(innerEnd);

                                    codeBuilder.goto_(outerLoop);
                                    codeBuilder.labelBinding(outerEnd);

                                    // cleanup single-vector loop
                                    int cleanupLimit = fLimitSlot; // reuse as cleanup limit = len - vectorWidth + 1
                                    codeBuilder.iload(lenSlot);
                                    codeBuilder.ldc(fVectorWidth);
                                    codeBuilder.isub();
                                    codeBuilder.ldc(1);
                                    codeBuilder.iadd();
                                    codeBuilder.istore(cleanupLimit);

                                    Label cleanupEnd = codeBuilder.newLabel();
                                    Label cleanupLoop = codeBuilder.newLabel();
                                    codeBuilder.labelBinding(cleanupLoop);
                                    codeBuilder.iload(fISlot);
                                    codeBuilder.iload(cleanupLimit);
                                    codeBuilder.if_icmpge(cleanupEnd);

                                    codeBuilder.iload(fISlot);
                                    codeBuilder.i2l();
                                    codeBuilder.ldc((long) byteSize);
                                    codeBuilder.lmul();
                                    if (fAnyHeap) {
                                        codeBuilder.ldc(fHeapBaseOffset);
                                        codeBuilder.ladd();
                                    }
                                    codeBuilder.lstore(fOffsetLongSlot);

                                    for (int ni = 0; ni < fTopo.size(); ni++) {
                                        emitExprNodeVector(codeBuilder, fTopo.get(ni), nodeSlots, spec.elemType(), emitter,
                                                tags, inputPtrSlots, outPtrSlot, fISlot, 0,
                                                fOffsetLongSlot, fPtrTmpSlot, fStrideLongSlot, scalarVecSlots,
                                                heapDescs, spec.inputPtrParamIndices(), spec.outPtrParamIndex());
                                    }
                                    Integer rootSlot2 = nodeSlots.get(spec.root());
                                    boolean outContigOffset = spec.outStrideKind() == ExprNode.STRIDE_AFFINE
                                            && spec.outStrideParamIndex() < 0
                                            && spec.outConstStride() == 1
                                            && (!isHeapParam(heapDescs, spec.outPtrParamIndex()) || spec.outConstOffset() >= 0);
                                    if (spec.outStrideKind() == ExprNode.STRIDE_AFFINE && !outContigOffset) {
                                        emitComputeStrideSlots(codeBuilder, tags, fISlot, 0, byteSize,
                                                spec.outConstStride(), spec.outStrideParamIndex(), spec.outConstOffset(),
                                                fPtrTmpSlot, fStrideLongSlot);
                                        emitStoreStridedElem(codeBuilder, emitter, spec.elemType(), outPtrSlot,
                                                fPtrTmpSlot, fStrideLongSlot, rootSlot2);
                                    } else if (outContigOffset) {
                                        codeBuilder.iload(fISlot);
                                        codeBuilder.i2l();
                                        if (spec.outConstOffset() != 0) {
                                            codeBuilder.ldc((long) spec.outConstOffset());
                                            codeBuilder.ladd();
                                        }
                                        codeBuilder.ldc((long) byteSize);
                                        codeBuilder.lmul();
                                        if (fAnyHeap) {
                                            codeBuilder.ldc(fHeapBaseOffset);
                                            codeBuilder.ladd();
                                        }
                                        codeBuilder.lstore(fStrideLongSlot);
                                        if (isHeapParam(heapDescs, spec.outPtrParamIndex())) {
                                            emitStoreElemHeap(codeBuilder, emitter, spec.elemType(), outPtrSlot, fStrideLongSlot, rootSlot2);
                                        } else {
                                            emitStoreElem(codeBuilder, emitter, spec.elemType(), outPtrSlot, fStrideLongSlot, fPtrTmpSlot, rootSlot2);
                                        }
                                    } else {
                                        if (isHeapParam(heapDescs, spec.outPtrParamIndex())) {
                                            emitStoreElemHeap(codeBuilder, emitter, spec.elemType(), outPtrSlot, fOffsetLongSlot, rootSlot2);
                                        } else {
                                            emitStoreElem(codeBuilder, emitter, spec.elemType(), outPtrSlot, fOffsetLongSlot, fPtrTmpSlot, rootSlot2);
                                        }
                                    }

                                    codeBuilder.iload(fISlot);
                                    codeBuilder.ldc(fVectorWidth);
                                    codeBuilder.iadd();
                                    codeBuilder.istore(fISlot);
                                    codeBuilder.goto_(cleanupLoop);
                                    codeBuilder.labelBinding(cleanupEnd);

                                    // scalar tail
                                    emitScalarTail(codeBuilder, emitter, spec, fTopo, nodeScalarSlots, inputPtrSlots, outPtrSlot, lenSlot,
                                            fPtrTmpSlot, fStrideLongSlot, fISlot, fTailOffsetSlot, fTailResultSlot, scalarParamSlots);

                                    codeBuilder.return_();
                                });
                            });
                });

        try {
            java.lang.reflect.Field implField = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
            MethodHandles.Lookup implLookup = (MethodHandles.Lookup) intrinsic.internal.misc.Unsafe.getReferenceVolatile(
                    intrinsic.internal.misc.Unsafe.staticFieldBase(implField),
                    intrinsic.internal.misc.Unsafe.staticFieldOffset(implField));
            String opsName;
            if (spec.elemType() == ElementType.F32) {
                opsName = "jdk.internal.vm.vector.Float8Ops";
            } else if (spec.elemType() == ElementType.F64) {
                opsName = "jdk.internal.vm.vector.Double4Ops";
            } else if (spec.elemType() == ElementType.I32) {
                opsName = "jdk.internal.vm.vector.Int8Ops";
            } else if (spec.elemType() == ElementType.I64) {
                opsName = "jdk.internal.vm.vector.Long4Ops";
            } else {
                opsName = "jdk.internal.vm.vector.VectorSupport";
            }
            Class<?> opsClass = Class.forName(opsName, false, null);
            MethodHandles.Lookup opsLookup = implLookup.in(opsClass);
            MethodHandles.Lookup hidden = opsLookup.defineHiddenClass(bytes, true, MethodHandles.Lookup.ClassOption.NESTMATE);
            MethodType mt = methodTypeFromDesc(methodDesc);
            return hidden.findStatic(hidden.lookupClass(), "run", mt);
        } catch (Throwable t) {
            throw new RuntimeException("Failed to emit expression tree kernel", t);
        }
    }

    public static MethodHandle emitSlpKernelObject(Object spec, Object emitter) {
        return emitSlpKernel((SlpKernelSpec) spec, (IntrinsicEmitter) emitter);
    }

    public static MethodHandle emitSlpKernel(SlpKernelSpec spec, IntrinsicEmitter emitter) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(emitter, "emitter");
        if (!emitter.hasCompareBlend()) {
            SlpStorePack[] slpStores = spec.stores() == null ? new SlpStorePack[0] : spec.stores();
            for (SlpStorePack sp : slpStores) {
                if (sp != null && slpTreeUsesCompareOrSelect(sp.root())) {
                    return null;
                }
            }
            if (slpTreeUsesCompareOrSelect(spec.returnNode())) {
                return null;
            }
        }

        int[] tags = spec.paramTypeTags();
        MethodTypeDesc methodDesc = methodDescFromTagsWithRet(tags, spec.retTypeTag());
        ElementType elemType = spec.elemType();
        int fullWidth = vectorWidthFor(elemType);
        int byteSize = elemType.byteSize;

        java.util.ArrayList<SlpNode> topo = new java.util.ArrayList<>();
        java.util.IdentityHashMap<SlpNode, Boolean> seen = new java.util.IdentityHashMap<>();
        SlpStorePack[] stores = spec.stores() == null ? new SlpStorePack[0] : spec.stores();
        for (int i = 0; i < stores.length; i++) {
            collectSlpTopo(stores[i].root(), seen, topo);
        }
        if (spec.returnNode() != null) {
            collectSlpTopo(spec.returnNode(), seen, topo);
        }

        int base = totalParamSlots(tags);
        int offsetLongSlot = base;
        int ptrTmpSlot = offsetLongSlot + 2;
        int arrTmpSlot = ptrTmpSlot + 2;
        int scalarTmpSlot = arrTmpSlot + 1;
        int next = scalarTmpSlot + scalarSlotSize(elemType);

        java.util.IdentityHashMap<SlpNode, Integer> nodeSlots = new java.util.IdentityHashMap<>();
        for (int i = 0; i < topo.size(); i++) {
            SlpNode n = topo.get(i);
            nodeSlots.put(n, next);
            if (n.producesScalar()) {
                next += scalarSlotSize(elemType);
            } else {
                next += 1;
            }
        }

        final int fOffsetLongSlot = offsetLongSlot;
        final int fPtrTmpSlot = ptrTmpSlot;
        final int fArrTmpSlot = arrTmpSlot;
        final int fScalarTmpSlot = scalarTmpSlot;
        final int fFullWidth = fullWidth;
        final int fByteSize = byteSize;
        final ClassDesc payloadCd = slpPayloadClassDesc(elemType);
        final ClassDesc arrayCd = slpArrayClassDesc(elemType);
        final MethodTypeDesc payloadCtor = MethodTypeDesc.of(CD_VOID, arrayCd);
        final MethodTypeDesc payloadVec = MethodTypeDesc.of(arrayCd);

        String className = "jdk/internal/vm/vector/SlpKernel_" + Integer.toUnsignedString(System.identityHashCode(spec), 16);
        byte[] bytes = ClassFile.of().build(ClassDesc.ofInternalName(className), cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            cb.withMethod("run", methodDesc, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> mb.withCode(code -> {
                for (int ni = 0; ni < topo.size(); ni++) {
                    SlpNode n = topo.get(ni);
                    int outSlot = nodeSlots.get(n);
                    emitSlpNode(code, n, outSlot, nodeSlots, elemType, emitter, tags,
                            fFullWidth, fByteSize, fOffsetLongSlot, fPtrTmpSlot, fArrTmpSlot, fScalarTmpSlot,
                            payloadCd, payloadCtor, payloadVec);
                }

                // emit stores only after all loads and compute finish so in-place ops remain safe
                for (int si = 0; si < stores.length; si++) {
                    SlpStorePack sp = stores[si];
                    int outPtrSlot = paramSlot(tags, sp.outPtrParamIndex());
                    int rootSlot = nodeSlots.get(sp.root());
                    if (sp.lanes() == fFullWidth) {
                        code.ldc(sp.baseByteOffset());
                        code.lstore(fOffsetLongSlot);
                        emitStoreElem(code, emitter, elemType, outPtrSlot, fOffsetLongSlot, fPtrTmpSlot, rootSlot);
                    } else {
                        emitSlpPartialStore(code, emitter, elemType, outPtrSlot, sp.baseByteOffset(),
                                sp.lanes(), rootSlot, fArrTmpSlot, payloadCd, payloadVec);
                    }
                }

                if (spec.returnNode() != null) {
                    int retSlot = nodeSlots.get(spec.returnNode());
                    if (spec.retTypeTag() == PT_FLOAT) {
                        code.fload(retSlot);
                        code.freturn();
                    } else if (spec.retTypeTag() == PT_DOUBLE) {
                        code.dload(retSlot);
                        code.dreturn();
                    } else if (spec.retTypeTag() == PT_INT) {
                        code.iload(retSlot);
                        code.ireturn();
                    } else if (spec.retTypeTag() == PT_LONG) {
                        code.lload(retSlot);
                        code.lreturn();
                    } else {
                        code.return_();
                    }
                } else {
                    code.return_();
                }
            }));
        });

        try {
            java.lang.reflect.Field implField = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
            MethodHandles.Lookup implLookup = (MethodHandles.Lookup) intrinsic.internal.misc.Unsafe.getReferenceVolatile(
                    intrinsic.internal.misc.Unsafe.staticFieldBase(implField),
                    intrinsic.internal.misc.Unsafe.staticFieldOffset(implField));
            String opsName;
            if (elemType == ElementType.F32) {
                opsName = "jdk.internal.vm.vector.Float8Ops";
            } else if (elemType == ElementType.F64) {
                opsName = "jdk.internal.vm.vector.Double4Ops";
            } else if (elemType == ElementType.I32) {
                opsName = "jdk.internal.vm.vector.Int8Ops";
            } else if (elemType == ElementType.I64) {
                opsName = "jdk.internal.vm.vector.Long4Ops";
            } else {
                opsName = "jdk.internal.vm.vector.VectorSupport";
            }
            Class<?> opsClass = Class.forName(opsName, false, null);
            MethodHandles.Lookup opsLookup = implLookup.in(opsClass);
            MethodHandles.Lookup hidden = opsLookup.defineHiddenClass(bytes, true, MethodHandles.Lookup.ClassOption.NESTMATE);
            MethodType mt = methodTypeFromDesc(methodDesc);
            return hidden.findStatic(hidden.lookupClass(), "run", mt);
        } catch (Throwable t) {
            throw new RuntimeException("Failed to emit SLP kernel", t);
        }
    }

    private static MethodTypeDesc methodDescFromTagsWithRet(int[] tags, int retTypeTag) {
        ClassDesc[] params = new ClassDesc[tags.length];
        for (int i = 0; i < tags.length; i++) {
            if (tags[i] == PT_LONG) params[i] = CD_LONG;
            else if (tags[i] == PT_INT) params[i] = CD_INT;
            else if (tags[i] == PT_FLOAT) params[i] = CD_FLOAT;
            else if (tags[i] == PT_DOUBLE) params[i] = CD_DOUBLE;
            else throw new IllegalArgumentException("Unknown tag: " + tags[i]);
        }
        ClassDesc ret = CD_VOID;
        if (retTypeTag == PT_FLOAT) ret = CD_FLOAT;
        else if (retTypeTag == PT_DOUBLE) ret = CD_DOUBLE;
        else if (retTypeTag == PT_INT) ret = CD_INT;
        else if (retTypeTag == PT_LONG) ret = CD_LONG;
        return MethodTypeDesc.of(ret, params);
    }

    private static void collectSlpTopo(SlpNode n, java.util.IdentityHashMap<SlpNode, Boolean> seen,
                                       java.util.ArrayList<SlpNode> out) {
        if (n == null || seen.containsKey(n)) {
            return;
        }
        seen.put(n, Boolean.TRUE);
        if (n.a != null) collectSlpTopo(n.a, seen, out);
        if (n.b != null) collectSlpTopo(n.b, seen, out);
        if (n.c != null) collectSlpTopo(n.c, seen, out);
        if (n.laneNodes != null) {
            for (int i = 0; i < n.laneNodes.length; i++) {
                collectSlpTopo(n.laneNodes[i], seen, out);
            }
        }
        out.add(n);
    }

    private static ClassDesc slpPayloadClassDesc(ElementType elemType) {
        if (elemType == ElementType.F32) return ClassDesc.of("jdk.internal.vm.vector.Float8Payload");
        if (elemType == ElementType.F64) return ClassDesc.of("jdk.internal.vm.vector.Double4Payload");
        if (elemType == ElementType.I32) return ClassDesc.of("jdk.internal.vm.vector.Int8Payload");
        if (elemType == ElementType.I64) return ClassDesc.of("jdk.internal.vm.vector.Long4Payload");
        throw new UnsupportedOperationException("Unsupported SLP element type: " + elemType);
    }

    private static ClassDesc slpArrayClassDesc(ElementType elemType) {
        if (elemType == ElementType.F32) return CD_FLOAT.arrayType();
        if (elemType == ElementType.F64) return CD_DOUBLE.arrayType();
        if (elemType == ElementType.I32) return CD_INT.arrayType();
        if (elemType == ElementType.I64) return CD_LONG.arrayType();
        throw new UnsupportedOperationException("Unsupported SLP element type: " + elemType);
    }

    private static TypeKind slpArrayTypeKind(ElementType elemType) {
        if (elemType == ElementType.F32) return TypeKind.FLOAT;
        if (elemType == ElementType.F64) return TypeKind.DOUBLE;
        if (elemType == ElementType.I32) return TypeKind.INT;
        if (elemType == ElementType.I64) return TypeKind.LONG;
        throw new UnsupportedOperationException("Unsupported SLP element type: " + elemType);
    }

    private static void emitSlpNode(CodeBuilder code, SlpNode n, int outSlot,
                                    java.util.IdentityHashMap<SlpNode, Integer> nodeSlots,
                                    ElementType elemType, IntrinsicEmitter emitter, int[] tags,
                                    int fullWidth, int byteSize, int offsetLongSlot, int ptrTmpSlot,
                                    int arrTmpSlot, int scalarTmpSlot,
                                    ClassDesc payloadCd, MethodTypeDesc payloadCtor, MethodTypeDesc payloadVec) {
        if (n.kind == SlpNode.KIND_LOAD_CONTIG) {
            int addrSlot = paramSlot(tags, n.ptrParamIndex);
            if (n.lanes == fullWidth) {
                code.ldc(n.baseByteOffset);
                code.lstore(offsetLongSlot);
                emitLoadElem(code, emitter, elemType, addrSlot, offsetLongSlot, ptrTmpSlot, outSlot);
            } else {
                emitSlpPartialLoad(code, emitter, elemType, addrSlot, n.baseByteOffset, n.lanes,
                        fullWidth, byteSize, arrTmpSlot, outSlot, payloadCd, payloadCtor);
            }
            return;
        }
        if (n.kind == SlpNode.KIND_GATHER_CONST) {
            code.ldc(fullWidth);
            code.newarray(slpArrayTypeKind(elemType));
            code.astore(arrTmpSlot);
            for (int lane = 0; lane < n.lanes; lane++) {
                int addrSlot = paramSlot(tags, n.gatherPtrParams[lane]);
                code.aload(arrTmpSlot);
                code.ldc(lane);
                emitSlpScalarLoadAt(code, emitter, elemType, addrSlot, n.gatherByteOffsets[lane]);
                emitSlpArrayStore(code, elemType);
            }
            emitSlpWrapPayload(code, arrTmpSlot, outSlot, payloadCd, payloadCtor);
            return;
        }
        if (n.kind == SlpNode.KIND_PACK_SCALARS) {
            code.ldc(fullWidth);
            code.newarray(slpArrayTypeKind(elemType));
            code.astore(arrTmpSlot);
            for (int lane = 0; lane < n.lanes; lane++) {
                int laneSlot = nodeSlots.get(n.laneNodes[lane]);
                code.aload(arrTmpSlot);
                code.ldc(lane);
                emitScalarLoadLocal(code, elemType, laneSlot);
                emitSlpArrayStore(code, elemType);
            }
            emitSlpWrapPayload(code, arrTmpSlot, outSlot, payloadCd, payloadCtor);
            return;
        }
        if (n.kind == SlpNode.KIND_BROADCAST_CONST) {
            if (elemType == ElementType.F32) {
                code.ldc(Float.intBitsToFloat((int) n.constBits));
                code.fstore(scalarTmpSlot);
                emitter.emitBroadcastF32Vec(code, scalarTmpSlot, outSlot);
            } else if (elemType == ElementType.F64) {
                code.ldc(Double.longBitsToDouble(n.constBits));
                code.dstore(scalarTmpSlot);
                emitter.emitBroadcastF64Vec(code, scalarTmpSlot, outSlot);
            } else if (elemType == ElementType.I32) {
                code.ldc((int) n.constBits);
                code.istore(scalarTmpSlot);
                emitter.emitBroadcastI32Vec(code, scalarTmpSlot, outSlot);
            } else if (elemType == ElementType.I64) {
                code.ldc(n.constBits);
                code.lstore(scalarTmpSlot);
                emitter.emitBroadcastI64Vec(code, scalarTmpSlot, outSlot);
            }
            return;
        }
        if (n.kind == SlpNode.KIND_BROADCAST_PARAM) {
            int pSlot = paramSlot(tags, n.scalarParamIndex);
            if (elemType == ElementType.F32) {
                emitter.emitBroadcastF32Vec(code, pSlot, outSlot);
            } else if (elemType == ElementType.F64) {
                emitter.emitBroadcastF64Vec(code, pSlot, outSlot);
            } else if (elemType == ElementType.I32) {
                emitter.emitBroadcastI32Vec(code, pSlot, outSlot);
            } else if (elemType == ElementType.I64) {
                emitter.emitBroadcastI64Vec(code, pSlot, outSlot);
            }
            return;
        }
        if (n.kind == SlpNode.KIND_UNARY) {
            int aSlot = nodeSlots.get(n.a);
            emitUnaryElem(code, emitter, elemType, n.op, aSlot, outSlot);
            return;
        }
        if (n.kind == SlpNode.KIND_BINARY) {
            int aSlot = nodeSlots.get(n.a);
            int bSlot = nodeSlots.get(n.b);
            emitBinaryElem(code, emitter, elemType, n.op, aSlot, bSlot, outSlot);
            return;
        }
        if (n.kind == SlpNode.KIND_FMA) {
            int aSlot = nodeSlots.get(n.a);
            int bSlot = nodeSlots.get(n.b);
            int cSlot = nodeSlots.get(n.c);
            if (elemType == ElementType.F32) {
                emitter.emitTernaryFmaF32Vec(code, aSlot, bSlot, cSlot, outSlot);
            } else if (elemType == ElementType.F64) {
                emitter.emitTernaryFmaF64Vec(code, aSlot, bSlot, cSlot, outSlot);
            } else {
                throw new UnsupportedOperationException("SLP FMA only supported for float types");
            }
            return;
        }
        if (n.kind == SlpNode.KIND_CMP) {
            int aSlot = nodeSlots.get(n.a);
            int bSlot = nodeSlots.get(n.b);
            emitCompareElem(code, emitter, elemType, n.predTag, aSlot, bSlot, outSlot);
            return;
        }
        if (n.kind == SlpNode.KIND_SELECT) {
            int condSlot = nodeSlots.get(n.a);
            int trueSlot = nodeSlots.get(n.b);
            int falseSlot = nodeSlots.get(n.c);
            emitBlendElem(code, emitter, elemType, falseSlot, trueSlot, condSlot, outSlot);
            return;
        }
        if (n.kind == SlpNode.KIND_REDUCE) {
            int aSlot = nodeSlots.get(n.a);
            emitSlpReduce(code, elemType, n.op, n.lanes, aSlot, arrTmpSlot, outSlot, payloadCd, payloadVec);
            return;
        }
        throw new IllegalArgumentException("Unknown SLP node kind: " + n.kind);
    }

    private static void emitSlpPartialLoad(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType,
                                           int addrSlot, long baseByteOffset, int lanes, int fullWidth,
                                           int byteSize, int arrTmpSlot, int outSlot,
                                           ClassDesc payloadCd, MethodTypeDesc payloadCtor) {
        code.ldc(fullWidth);
        code.newarray(slpArrayTypeKind(elemType));
        code.astore(arrTmpSlot);
        for (int lane = 0; lane < lanes; lane++) {
            code.aload(arrTmpSlot);
            code.ldc(lane);
            emitSlpScalarLoadAt(code, emitter, elemType, addrSlot, baseByteOffset + (long) lane * byteSize);
            emitSlpArrayStore(code, elemType);
        }
        emitSlpWrapPayload(code, arrTmpSlot, outSlot, payloadCd, payloadCtor);
    }

    private static void emitSlpPartialStore(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType,
                                            int addrSlot, long baseByteOffset, int lanes, int valueSlot,
                                            int arrTmpSlot, ClassDesc payloadCd, MethodTypeDesc payloadVec) {
        code.aload(valueSlot);
        code.checkcast(payloadCd);
        code.invokevirtual(payloadCd, "vec", payloadVec);
        code.astore(arrTmpSlot);
        int byteSize = elemType.byteSize;
        for (int lane = 0; lane < lanes; lane++) {
            emitter.emitUnsafeRef(code);
            code.aconst_null();
            code.lload(addrSlot);
            code.ldc(baseByteOffset + (long) lane * byteSize);
            code.ladd();
            code.aload(arrTmpSlot);
            code.ldc(lane);
            emitSlpArrayLoad(code, elemType);
            if (elemType == ElementType.F32) {
                code.invokestatic(ClassDesc.of("java.lang.Float"), "floatToRawIntBits", MethodTypeDesc.of(CD_INT, CD_FLOAT));
                code.invokevirtual(CD_UNSAFE, "putIntUnaligned", MTD_PUT_INT_UNALIGNED);
            } else if (elemType == ElementType.I32) {
                code.invokevirtual(CD_UNSAFE, "putIntUnaligned", MTD_PUT_INT_UNALIGNED);
            } else if (elemType == ElementType.F64) {
                code.invokestatic(ClassDesc.of("java.lang.Double"), "doubleToRawLongBits", MethodTypeDesc.of(CD_LONG, CD_DOUBLE));
                code.invokevirtual(CD_UNSAFE, "putLongUnaligned", MTD_PUT_LONG_UNALIGNED);
            } else if (elemType == ElementType.I64) {
                code.invokevirtual(CD_UNSAFE, "putLongUnaligned", MTD_PUT_LONG_UNALIGNED);
            }
        }
    }

    private static void emitSlpScalarLoadAt(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType,
                                            int addrSlot, long byteOffset) {
        emitter.emitUnsafeRef(code);
        code.aconst_null();
        code.lload(addrSlot);
        if (byteOffset != 0L) {
            code.ldc(byteOffset);
            code.ladd();
        }
        if (elemType == ElementType.F32) {
            code.invokevirtual(CD_UNSAFE, "getIntUnaligned", MTD_GET_INT_UNALIGNED);
            code.invokestatic(ClassDesc.of("java.lang.Float"), "intBitsToFloat", MethodTypeDesc.of(CD_FLOAT, CD_INT));
        } else if (elemType == ElementType.I32) {
            code.invokevirtual(CD_UNSAFE, "getIntUnaligned", MTD_GET_INT_UNALIGNED);
        } else if (elemType == ElementType.F64) {
            code.invokevirtual(CD_UNSAFE, "getLongUnaligned", MTD_GET_LONG_UNALIGNED);
            code.invokestatic(ClassDesc.of("java.lang.Double"), "longBitsToDouble", MethodTypeDesc.of(CD_DOUBLE, CD_LONG));
        } else if (elemType == ElementType.I64) {
            code.invokevirtual(CD_UNSAFE, "getLongUnaligned", MTD_GET_LONG_UNALIGNED);
        }
    }

    private static void emitSlpArrayStore(CodeBuilder code, ElementType elemType) {
        if (elemType == ElementType.F32) code.fastore();
        else if (elemType == ElementType.F64) code.dastore();
        else if (elemType == ElementType.I32) code.iastore();
        else if (elemType == ElementType.I64) code.lastore();
    }

    private static void emitSlpArrayLoad(CodeBuilder code, ElementType elemType) {
        if (elemType == ElementType.F32) code.faload();
        else if (elemType == ElementType.F64) code.daload();
        else if (elemType == ElementType.I32) code.iaload();
        else if (elemType == ElementType.I64) code.laload();
    }

    private static void emitSlpWrapPayload(CodeBuilder code, int arrTmpSlot, int outSlot,
                                           ClassDesc payloadCd, MethodTypeDesc payloadCtor) {
        code.new_(payloadCd);
        code.dup();
        code.aload(arrTmpSlot);
        code.invokespecial(payloadCd, "<init>", payloadCtor);
        code.astore(outSlot);
    }

    private static void emitSlpReduce(CodeBuilder code, ElementType elemType, int reduceOp, int lanes,
                                      int vecSlot, int arrTmpSlot, int outSlot,
                                      ClassDesc payloadCd, MethodTypeDesc payloadVec) {
        code.aload(vecSlot);
        code.checkcast(payloadCd);
        code.invokevirtual(payloadCd, "vec", payloadVec);
        code.astore(arrTmpSlot);

        code.aload(arrTmpSlot);
        code.iconst_0();
        emitSlpArrayLoad(code, elemType);
        for (int lane = 1; lane < lanes; lane++) {
            code.aload(arrTmpSlot);
            code.ldc(lane);
            emitSlpArrayLoad(code, elemType);
            if (elemType == ElementType.F32) {
                if (reduceOp == EXPR_ADD) code.fadd();
                else if (reduceOp == EXPR_MUL) code.fmul();
                else if (reduceOp == EXPR_MIN) code.invokestatic(ClassDesc.of("java.lang.Math"), "min", MethodTypeDesc.of(CD_FLOAT, CD_FLOAT, CD_FLOAT));
                else if (reduceOp == EXPR_MAX) code.invokestatic(ClassDesc.of("java.lang.Math"), "max", MethodTypeDesc.of(CD_FLOAT, CD_FLOAT, CD_FLOAT));
                else throw new UnsupportedOperationException("Unsupported SLP F32 reduce op: " + reduceOp);
            } else if (elemType == ElementType.F64) {
                if (reduceOp == EXPR_ADD) code.dadd();
                else if (reduceOp == EXPR_MUL) code.dmul();
                else if (reduceOp == EXPR_MIN) code.invokestatic(ClassDesc.of("java.lang.Math"), "min", MethodTypeDesc.of(CD_DOUBLE, CD_DOUBLE, CD_DOUBLE));
                else if (reduceOp == EXPR_MAX) code.invokestatic(ClassDesc.of("java.lang.Math"), "max", MethodTypeDesc.of(CD_DOUBLE, CD_DOUBLE, CD_DOUBLE));
                else throw new UnsupportedOperationException("Unsupported SLP F64 reduce op: " + reduceOp);
            } else if (elemType == ElementType.I32) {
                if (reduceOp == EXPR_ADD) code.iadd();
                else if (reduceOp == EXPR_MUL) code.imul();
                else if (reduceOp == EXPR_MIN) code.invokestatic(ClassDesc.of("java.lang.Math"), "min", MethodTypeDesc.of(CD_INT, CD_INT, CD_INT));
                else if (reduceOp == EXPR_MAX) code.invokestatic(ClassDesc.of("java.lang.Math"), "max", MethodTypeDesc.of(CD_INT, CD_INT, CD_INT));
                else throw new UnsupportedOperationException("Unsupported SLP I32 reduce op: " + reduceOp);
            } else if (elemType == ElementType.I64) {
                if (reduceOp == EXPR_ADD) code.ladd();
                else if (reduceOp == EXPR_MUL) code.lmul();
                else if (reduceOp == EXPR_MIN) code.invokestatic(ClassDesc.of("java.lang.Math"), "min", MethodTypeDesc.of(CD_LONG, CD_LONG, CD_LONG));
                else if (reduceOp == EXPR_MAX) code.invokestatic(ClassDesc.of("java.lang.Math"), "max", MethodTypeDesc.of(CD_LONG, CD_LONG, CD_LONG));
                else throw new UnsupportedOperationException("Unsupported SLP I64 reduce op: " + reduceOp);
            }
        }
        emitScalarStoreLocal(code, elemType, outSlot);
    }

    private static MethodHandle defineOpsHiddenClass(byte[] bytes, ElementType elemType, MethodTypeDesc methodDesc, String label) {
        try {
            java.lang.reflect.Field implField = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
            MethodHandles.Lookup implLookup = (MethodHandles.Lookup) intrinsic.internal.misc.Unsafe.getReferenceVolatile(
                    intrinsic.internal.misc.Unsafe.staticFieldBase(implField),
                    intrinsic.internal.misc.Unsafe.staticFieldOffset(implField));
            String opsName;
            if (elemType == ElementType.F32) {
                opsName = "jdk.internal.vm.vector.Float8Ops";
            } else if (elemType == ElementType.F64) {
                opsName = "jdk.internal.vm.vector.Double4Ops";
            } else if (elemType == ElementType.I32) {
                opsName = "jdk.internal.vm.vector.Int8Ops";
            } else if (elemType == ElementType.I64) {
                opsName = "jdk.internal.vm.vector.Long4Ops";
            } else {
                opsName = "jdk.internal.vm.vector.VectorSupport";
            }
            Class<?> opsClass = Class.forName(opsName, false, null);
            MethodHandles.Lookup opsLookup = implLookup.in(opsClass);
            MethodHandles.Lookup hidden = opsLookup.defineHiddenClass(bytes, true, MethodHandles.Lookup.ClassOption.NESTMATE);
            MethodType mt = methodTypeFromDesc(methodDesc);
            return hidden.findStatic(hidden.lookupClass(), "run", mt);
        } catch (Throwable t) {
            throw new RuntimeException("Failed to emit " + label, t);
        }
    }

    private static void emitCheckOverlap(CodeBuilder code, int addrASlot, int addrBSlot, int bytesASlot, int bytesBSlot, Label overlapLabel) {
        Label noOverlap = code.newLabel();
        Label aAfterB = code.newLabel();
        code.lload(bytesASlot);
        code.lconst_0();
        code.lcmp();
        code.iflt(overlapLabel);
        code.lload(bytesASlot);
        code.lconst_0();
        code.lcmp();
        code.ifeq(noOverlap);
        code.lload(bytesBSlot);
        code.lconst_0();
        code.lcmp();
        code.iflt(overlapLabel);
        code.lload(bytesBSlot);
        code.lconst_0();
        code.lcmp();
        code.ifeq(noOverlap);
        code.lload(addrASlot);
        code.lload(addrBSlot);
        code.invokestatic(ConstantDescs.CD_Long, "compareUnsigned",
                MethodTypeDesc.of(ConstantDescs.CD_int, CD_LONG, CD_LONG));
        code.ifgt(aAfterB);
        code.lload(addrBSlot);
        code.lload(addrASlot);
        code.lsub();
        code.lload(bytesASlot);
        code.invokestatic(ConstantDescs.CD_Long, "compareUnsigned",
                MethodTypeDesc.of(ConstantDescs.CD_int, CD_LONG, CD_LONG));
        code.iflt(overlapLabel);
        code.goto_(noOverlap);
        code.labelBinding(aAfterB);
        code.lload(addrASlot);
        code.lload(addrBSlot);
        code.lsub();
        code.lload(bytesBSlot);
        code.invokestatic(ConstantDescs.CD_Long, "compareUnsigned",
                MethodTypeDesc.of(ConstantDescs.CD_int, CD_LONG, CD_LONG));
        code.iflt(overlapLabel);
        code.labelBinding(noOverlap);
    }

    private static void emitBroadcastScalarLocal(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType,
                                                 int scalarLocalSlot, int outVecSlot) {
        if (elemType == ElementType.F32) {
            emitter.emitBroadcastF32Vec(code, scalarLocalSlot, outVecSlot);
        } else if (elemType == ElementType.F64) {
            emitter.emitBroadcastF64Vec(code, scalarLocalSlot, outVecSlot);
        } else if (elemType == ElementType.I32) {
            emitter.emitBroadcastI32Vec(code, scalarLocalSlot, outVecSlot);
        } else if (elemType == ElementType.I64) {
            emitter.emitBroadcastI64Vec(code, scalarLocalSlot, outVecSlot);
        }
    }

    private static void emitLoadRowPtr(CodeBuilder code, int basePtrSlot, int rowSlot, int ldSlot, int byteSize, int outRowPtrSlot) {
        code.lload(basePtrSlot);
        code.iload(rowSlot);
        code.i2l();
        code.iload(ldSlot);
        code.i2l();
        code.lmul();
        code.ldc((long) byteSize);
        code.lmul();
        code.ladd();
        code.lstore(outRowPtrSlot);
    }

    public static MethodHandle emit2DElementwiseKernel(Elementwise2DKernelSpec spec, IntrinsicEmitter emitter) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(emitter, "emitter");
        if (!emitter.hasCompareBlend() && exprTreeUsesCompareOrSelect(spec.root())) {
            return null;
        }

        int[] tags = spec.paramTypeTags();
        String[] heapDescs = null;
        ElementType elemType = spec.elemType();
        int vecWidth = vectorWidthFor(elemType);
        int byteSize = elemType.byteSize;
        MethodTypeDesc methodDesc = methodDescFromTags(tags);

        java.util.ArrayList<ExprNode> topo = new java.util.ArrayList<>();
        java.util.IdentityHashMap<ExprNode, Boolean> seen = new java.util.IdentityHashMap<>();
        collectTopo(spec.root(), seen, topo);

        int rowsSlot = paramSlot(tags, spec.rowsParamIndex());
        int colsSlot = paramSlot(tags, spec.colsParamIndex());
        int outBaseSlot = paramSlot(tags, spec.outPtrParamIndex(), heapDescs);
        int outLdSlot = paramSlot(tags, spec.outLdParamIndex());
        int numInputs = spec.inputPtrParamIndices().length;
        int[] inBaseSlots = new int[numInputs];
        int[] inLdSlots = new int[numInputs];
        for (int k = 0; k < numInputs; k++) {
            inBaseSlots[k] = paramSlot(tags, spec.inputPtrParamIndices()[k]);
            inLdSlots[k] = paramSlot(tags, spec.inputLdParamIndices()[k]);
        }
        int[] scalarParamSlots = new int[spec.scalars().length];
        for (int k = 0; k < spec.scalars().length; k++) {
            int pIdx = spec.scalars()[k].paramIndex();
            scalarParamSlots[k] = pIdx >= 0 ? paramSlot(tags, pIdx) : -1;
        }

        int next = totalParamSlots(tags);
        int rowSlot = next++;
        int colSlot = next++;
        int limitSlot = next++;
        int totalSlot = next++;
        int outRowPtrSlot = next;
        next += 2;
        int offsetLongSlot = next;
        next += 2;
        int ptrTmpSlot = next;
        next += 2;
        int strideTmpSlot = next;
        next += 2;
        int outBytesSlot = next;
        next += 2;
        int inBytesSlot = next;
        next += 2;
        int[] inRowPtrSlots = new int[numInputs];
        for (int k = 0; k < numInputs; k++) {
            inRowPtrSlots[k] = next;
            next += 2;
        }
        int[] scalarVecSlots = new int[spec.scalars().length];
        for (int k = 0; k < spec.scalars().length; k++) {
            scalarVecSlots[k] = next++;
        }
        java.util.IdentityHashMap<ExprNode, Integer> nodeSlots = new java.util.IdentityHashMap<>();
        java.util.IdentityHashMap<ExprNode, Integer> nodeScalarSlots = new java.util.IdentityHashMap<>();
        for (int k = 0; k < topo.size(); k++) {
            ExprNode n = topo.get(k);
            nodeSlots.put(n, next++);
        }
        for (int k = 0; k < topo.size(); k++) {
            ExprNode n = topo.get(k);
            nodeScalarSlots.put(n, next);
            next += n.isCmp ? 1 : scalarSlotSize(elemType);
        }

        String className = "jdk/internal/vm/vector/Elem2DKernel_" + Integer.toUnsignedString(System.identityHashCode(spec), 16);
        byte[] bytes = ClassFile.of().build(ClassDesc.ofInternalName(className), cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            cb.withMethod("run", methodDesc, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                mb.withCode(code -> {
                    Label done = code.newLabel();
                    Label scalarFallback = code.newLabel();
                    Label paddedPath = code.newLabel();

                    code.iload(rowsSlot);
                    code.ifle(done);
                    code.iload(colsSlot);
                    code.ifle(done);
                    code.iload(outLdSlot);
                    code.ifle(done);
                    for (int k = 0; k < numInputs; k++) {
                        code.iload(inLdSlots[k]);
                        code.ifle(done);
                    }

                    // alias overlap check across spanned matrix bytes
                    code.iload(rowsSlot);
                    code.iconst_1();
                    code.isub();
                    code.i2l();
                    code.iload(outLdSlot);
                    code.i2l();
                    code.lmul();
                    code.iload(colsSlot);
                    code.i2l();
                    code.ladd();
                    code.ldc((long) byteSize);
                    code.lmul();
                    code.lstore(outBytesSlot);

                    for (int k = 0; k < numInputs; k++) {
                        code.iload(rowsSlot);
                        code.iconst_1();
                        code.isub();
                        code.i2l();
                        code.iload(inLdSlots[k]);
                        code.i2l();
                        code.lmul();
                        code.iload(colsSlot);
                        code.i2l();
                        code.ladd();
                        code.ldc((long) byteSize);
                        code.lmul();
                        code.lstore(inBytesSlot);
                        emitCheckOverlap(code, outBaseSlots(outBaseSlot), inBaseSlots[k], outBytesSlot, inBytesSlot, scalarFallback);
                    }

                    // broadcast scalars and constants once
                    for (int k = 0; k < spec.scalars().length; k++) {
                        ScalarBinding sb = spec.scalars()[k];
                        emitScalarBroadcast(code, emitter, elemType, sb, scalarParamSlots[k], scalarVecSlots[k], ptrTmpSlot);
                    }

                    // specialize contiguous matrices into one flattened 1D pass when all ld == cols and rows * cols fits in int
                    code.iload(outLdSlot);
                    code.iload(colsSlot);
                    code.if_icmpne(paddedPath);
                    for (int k = 0; k < numInputs; k++) {
                        code.iload(inLdSlots[k]);
                        code.iload(colsSlot);
                        code.if_icmpne(paddedPath);
                    }
                    code.iload(rowsSlot);
                    code.i2l();
                    code.iload(colsSlot);
                    code.i2l();
                    code.lmul();
                    code.ldc((long) Integer.MAX_VALUE);
                    code.lcmp();
                    code.ifgt(paddedPath);

                    code.iload(rowsSlot);
                    code.iload(colsSlot);
                    code.imul();
                    code.istore(totalSlot);
                    code.iload(totalSlot);
                    code.ldc(vecWidth);
                    code.isub();
                    code.ldc(1);
                    code.iadd();
                    code.istore(limitSlot);
                    code.iconst_0();
                    code.istore(colSlot);

                    Label flatVecLoop = code.newLabel();
                    Label flatVecEnd = code.newLabel();
                    code.labelBinding(flatVecLoop);
                    code.iload(colSlot);
                    code.iload(limitSlot);
                    code.if_icmpge(flatVecEnd);
                    code.iload(colSlot);
                    code.i2l();
                    code.ldc((long) byteSize);
                    code.lmul();
                    code.lstore(offsetLongSlot);
                    for (int ni = 0; ni < topo.size(); ni++) {
                        emitExprNodeVector(code, topo.get(ni), nodeSlots, elemType, emitter, tags,
                                inBaseSlots, outBaseSlot, colSlot, 0, offsetLongSlot, ptrTmpSlot, strideTmpSlot, scalarVecSlots,
                                null, null, -1);
                    }
                    int rootSlot = nodeSlots.get(spec.root());
                    emitStoreElem(code, emitter, elemType, outBaseSlot, offsetLongSlot, ptrTmpSlot, rootSlot);
                    code.iload(colSlot);
                    code.ldc(vecWidth);
                    code.iadd();
                    code.istore(colSlot);
                    code.goto_(flatVecLoop);
                    code.labelBinding(flatVecEnd);

                    Label flatTailLoop = code.newLabel();
                    Label flatTailEnd = code.newLabel();
                    code.labelBinding(flatTailLoop);
                    code.iload(colSlot);
                    code.iload(totalSlot);
                    code.if_icmpge(flatTailEnd);
                    code.iload(colSlot);
                    code.i2l();
                    code.ldc((long) byteSize);
                    code.lmul();
                    code.lstore(offsetLongSlot);
                    for (int ni = 0; ni < topo.size(); ni++) {
                        emitExprNodeScalar(code, emitter, topo.get(ni), nodeScalarSlots, elemType, tags,
                                inBaseSlots, colSlot, offsetLongSlot, ptrTmpSlot, strideTmpSlot, scalarParamSlots, spec.scalars(), null, null);
                    }
                    int tailRoot = nodeScalarSlots.get(spec.root()).intValue();
                    emitScalarStore(code, emitter, elemType, outBaseSlot, offsetLongSlot, tailRoot);
                    code.iinc(colSlot, 1);
                    code.goto_(flatTailLoop);
                    code.labelBinding(flatTailEnd);
                    code.return_();

                    // padded 2D path: outer row loop with contiguous vectorized inner column loop
                    code.labelBinding(paddedPath);
                    code.iload(colsSlot);
                    code.ldc(vecWidth);
                    code.isub();
                    code.ldc(1);
                    code.iadd();
                    code.istore(limitSlot);
                    code.iconst_0();
                    code.istore(rowSlot);

                    Label rowLoop = code.newLabel();
                    Label rowEnd = code.newLabel();
                    code.labelBinding(rowLoop);
                    code.iload(rowSlot);
                    code.iload(rowsSlot);
                    code.if_icmpge(rowEnd);

                    emitLoadRowPtr(code, outBaseSlot, rowSlot, outLdSlot, byteSize, outRowPtrSlot);
                    for (int k = 0; k < numInputs; k++) {
                        emitLoadRowPtr(code, inBaseSlots[k], rowSlot, inLdSlots[k], byteSize, inRowPtrSlots[k]);
                    }

                    code.iconst_0();
                    code.istore(colSlot);
                    Label colVecLoop = code.newLabel();
                    Label colVecEnd = code.newLabel();
                    code.labelBinding(colVecLoop);
                    code.iload(colSlot);
                    code.iload(limitSlot);
                    code.if_icmpge(colVecEnd);
                    code.iload(colSlot);
                    code.i2l();
                    code.ldc((long) byteSize);
                    code.lmul();
                    code.lstore(offsetLongSlot);
                    for (int ni = 0; ni < topo.size(); ni++) {
                        emitExprNodeVector(code, topo.get(ni), nodeSlots, elemType, emitter, tags,
                                inRowPtrSlots, outRowPtrSlot, colSlot, 0, offsetLongSlot, ptrTmpSlot, strideTmpSlot, scalarVecSlots,
                                null, null, -1);
                    }
                    emitStoreElem(code, emitter, elemType, outRowPtrSlot, offsetLongSlot, ptrTmpSlot, rootSlot);
                    code.iload(colSlot);
                    code.ldc(vecWidth);
                    code.iadd();
                    code.istore(colSlot);
                    code.goto_(colVecLoop);
                    code.labelBinding(colVecEnd);

                    Label colTailLoop = code.newLabel();
                    Label colTailEnd = code.newLabel();
                    code.labelBinding(colTailLoop);
                    code.iload(colSlot);
                    code.iload(colsSlot);
                    code.if_icmpge(colTailEnd);
                    code.iload(colSlot);
                    code.i2l();
                    code.ldc((long) byteSize);
                    code.lmul();
                    code.lstore(offsetLongSlot);
                    for (int ni = 0; ni < topo.size(); ni++) {
                        emitExprNodeScalar(code, emitter, topo.get(ni), nodeScalarSlots, elemType, tags,
                                inRowPtrSlots, colSlot, offsetLongSlot, ptrTmpSlot, strideTmpSlot, scalarParamSlots, spec.scalars(), null, null);
                    }
                    emitScalarStore(code, emitter, elemType, outRowPtrSlot, offsetLongSlot, tailRoot);
                    code.iinc(colSlot, 1);
                    code.goto_(colTailLoop);
                    code.labelBinding(colTailEnd);

                    code.iinc(rowSlot, 1);
                    code.goto_(rowLoop);
                    code.labelBinding(rowEnd);
                    code.return_();

                    // alias overlap scalar fallback
                    code.labelBinding(scalarFallback);
                    code.iconst_0();
                    code.istore(rowSlot);
                    Label fbRowLoop = code.newLabel();
                    Label fbRowEnd = code.newLabel();
                    code.labelBinding(fbRowLoop);
                    code.iload(rowSlot);
                    code.iload(rowsSlot);
                    code.if_icmpge(fbRowEnd);
                    emitLoadRowPtr(code, outBaseSlot, rowSlot, outLdSlot, byteSize, outRowPtrSlot);
                    for (int k = 0; k < numInputs; k++) {
                        emitLoadRowPtr(code, inBaseSlots[k], rowSlot, inLdSlots[k], byteSize, inRowPtrSlots[k]);
                    }
                    code.iconst_0();
                    code.istore(colSlot);
                    Label fbColLoop = code.newLabel();
                    Label fbColEnd = code.newLabel();
                    code.labelBinding(fbColLoop);
                    code.iload(colSlot);
                    code.iload(colsSlot);
                    code.if_icmpge(fbColEnd);
                    code.iload(colSlot);
                    code.i2l();
                    code.ldc((long) byteSize);
                    code.lmul();
                    code.lstore(offsetLongSlot);
                    for (int ni = 0; ni < topo.size(); ni++) {
                        emitExprNodeScalar(code, emitter, topo.get(ni), nodeScalarSlots, elemType, tags,
                                inRowPtrSlots, colSlot, offsetLongSlot, ptrTmpSlot, strideTmpSlot, scalarParamSlots, spec.scalars(), null, null);
                    }
                    emitScalarStore(code, emitter, elemType, outRowPtrSlot, offsetLongSlot, tailRoot);
                    code.iinc(colSlot, 1);
                    code.goto_(fbColLoop);
                    code.labelBinding(fbColEnd);
                    code.iinc(rowSlot, 1);
                    code.goto_(fbRowLoop);
                    code.labelBinding(fbRowEnd);

                    code.labelBinding(done);
                    code.return_();
                });
            });
        });

        return defineOpsHiddenClass(bytes, elemType, methodDesc, "2D elementwise kernel");
    }

    private static int outBaseSlots(int slot) {
        return slot;
    }

    private static void emitScalarBroadcast(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType,
                                            ScalarBinding sb, int paramSlotIdx, int outVecSlot, int tmpSlot) {
        int kind = sb.kind();
        if (kind == SCALAR_F32_PARAM) {
            emitter.emitBroadcastF32Vec(code, paramSlotIdx, outVecSlot);
        } else if (kind == SCALAR_F64_PARAM) {
            emitter.emitBroadcastF64Vec(code, paramSlotIdx, outVecSlot);
        } else if (kind == SCALAR_I32_PARAM) {
            emitter.emitBroadcastI32Vec(code, paramSlotIdx, outVecSlot);
        } else if (kind == SCALAR_I64_PARAM) {
            emitter.emitBroadcastI64Vec(code, paramSlotIdx, outVecSlot);
        } else if (kind == SCALAR_F32_CONST) {
            code.ldc(Float.intBitsToFloat((int) sb.constBits()));
            code.fstore(tmpSlot);
            emitter.emitBroadcastF32Vec(code, tmpSlot, outVecSlot);
        } else if (kind == SCALAR_F64_CONST) {
            code.ldc(Double.longBitsToDouble(sb.constBits()));
            code.dstore(tmpSlot);
            emitter.emitBroadcastF64Vec(code, tmpSlot, outVecSlot);
        } else if (kind == SCALAR_I32_CONST) {
            code.ldc((int) sb.constBits());
            code.istore(tmpSlot);
            emitter.emitBroadcastI32Vec(code, tmpSlot, outVecSlot);
        } else if (kind == SCALAR_I64_CONST) {
            code.ldc(sb.constBits());
            code.lstore(tmpSlot);
            emitter.emitBroadcastI64Vec(code, tmpSlot, outVecSlot);
        }
    }

    public static MethodHandle emit2DStencilKernel(Stencil2DKernelSpec spec, IntrinsicEmitter emitter) {
        return emit2DStencilKernel(spec, emitter, true);
    }

    public static MethodHandle emit2DStencilKernel(Stencil2DKernelSpec spec, IntrinsicEmitter emitter, boolean fuseFma) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(emitter, "emitter");

        int[] tags = spec.paramTypeTags();
        String[] heapDescs = null;
        ElementType elemType = spec.elemType();
        if (elemType != ElementType.F32 && elemType != ElementType.F64) {
            throw new UnsupportedOperationException("2D stencil supports F32 and F64 only: " + elemType);
        }
        int vecWidth = vectorWidthFor(elemType);
        int byteSize = elemType.byteSize;
        int numTaps = spec.tapDy().length;
        MethodTypeDesc methodDesc = methodDescFromTags(tags);

        int inPtrSlot = paramSlot(tags, spec.inPtrParamIndex());
        int inStrideSlot = paramSlot(tags, spec.inStrideParamIndex());
        int outPtrSlot = paramSlot(tags, spec.outPtrParamIndex(), heapDescs);
        int outStrideSlot = paramSlot(tags, spec.outStrideParamIndex(), heapDescs);

        int minDy = 0;
        int maxDy = 0;
        int minDx = 0;
        int maxDx = 0;
        for (int t = 0; t < numTaps; t++) {
            minDy = Math.min(minDy, spec.tapDy()[t]);
            maxDy = Math.max(maxDy, spec.tapDy()[t]);
            minDx = Math.min(minDx, spec.tapDx()[t]);
            maxDx = Math.max(maxDx, spec.tapDx()[t]);
        }
        final int fMinDy = minDy;
        final int fMaxDy = maxDy;
        final int fMinDx = minDx;
        final int fMaxDx = maxDx;

        int next = totalParamSlots(tags);
        int yStartSlot = next++;
        int yEndSlot = next++;
        int xStartSlot = next++;
        int xEndSlot = next++;
        int ySlot = next++;
        int xSlot = next++;
        int xLimitSlot = next++;
        int offsetLongSlot = next;
        next += 2;
        int ptrTmpSlot = next;
        next += 2;
        int outRowPtrSlot = next;
        next += 2;
        int inBytesSlot = next;
        next += 2;
        int outBytesSlot = next;
        next += 2;
        int accVecSlot = next++;
        int tapVecSlot = next++;
        int tmpVecSlot = next++;
        int scalarTmpSlot = next;
        next += scalarSlotSize(elemType);
        int scalarAccSlot = next;
        next += scalarSlotSize(elemType);
        int[] tapRowPtrSlots = new int[numTaps];
        int[] weightVecSlots = new int[numTaps];
        for (int t = 0; t < numTaps; t++) {
            tapRowPtrSlots[t] = next;
            next += 2;
            weightVecSlots[t] = next++;
        }

        String className = "jdk/internal/vm/vector/Stencil2DKernel_" + Integer.toUnsignedString(System.identityHashCode(spec), 16);
        byte[] bytes = ClassFile.of().build(ClassDesc.ofInternalName(className), cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            cb.withMethod("run", methodDesc, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> mb.withCode(code -> {
                Label done = code.newLabel();
                Label scalarFallback = code.newLabel();

                emitLoadBound(code, tags, spec.yStartParam(), spec.constYStart(), yStartSlot);
                emitLoadBound(code, tags, spec.yEndParam(), spec.constYEnd(), yEndSlot);
                emitLoadBound(code, tags, spec.xStartParam(), spec.constXStart(), xStartSlot);
                emitLoadBound(code, tags, spec.xEndParam(), spec.constXEnd(), xEndSlot);

                code.iload(yStartSlot);
                code.iload(yEndSlot);
                code.if_icmpge(done);
                code.iload(xStartSlot);
                code.iload(xEndSlot);
                code.if_icmpge(done);

                // conservative overlap guard spanning input (including negative dy/dx halo) and output bounds
                code.iload(inStrideSlot);
                code.ifle(done);
                code.iload(outStrideSlot);
                code.ifle(done);

                int loDy = Math.min(0, fMinDy);
                int hiDy = Math.max(0, fMaxDy);
                int loDx = Math.min(0, fMinDx);
                int hiDx = Math.max(0, fMaxDx);

                // inLowPtr = inPtr + (((yStart + loDy) * inStride) + (xStart + loDx)) * byteSize
                code.lload(inPtrSlot);
                code.iload(yStartSlot);
                code.i2l();
                if (loDy != 0) {
                    code.ldc((long) loDy);
                    code.ladd();
                }
                code.iload(inStrideSlot);
                code.i2l();
                code.lmul();
                code.iload(xStartSlot);
                code.i2l();
                if (loDx != 0) {
                    code.ldc((long) loDx);
                    code.ladd();
                }
                code.ladd();
                code.ldc((long) byteSize);
                code.lmul();
                code.ladd();
                code.lstore(ptrTmpSlot);

                // inBytes = (((yEnd - 1 + hiDy) - (yStart + loDy)) * inStride + ((xEnd + hiDx) - (xStart + loDx))) * byteSize
                code.iload(yEndSlot);
                code.i2l();
                code.ldc((long) (hiDy - 1 - loDy));
                code.ladd();
                code.iload(yStartSlot);
                code.i2l();
                code.lsub();
                code.iload(inStrideSlot);
                code.i2l();
                code.lmul();
                code.iload(xEndSlot);
                code.i2l();
                code.ldc((long) (hiDx - loDx));
                code.ladd();
                code.iload(xStartSlot);
                code.i2l();
                code.lsub();
                code.ladd();
                code.ldc((long) byteSize);
                code.lmul();
                code.lstore(inBytesSlot);

                // outLowPtr = outPtr + (yStart * outStride + xStart) * byteSize
                code.lload(outPtrSlot);
                code.iload(yStartSlot);
                code.i2l();
                code.iload(outStrideSlot);
                code.i2l();
                code.lmul();
                code.iload(xStartSlot);
                code.i2l();
                code.ladd();
                code.ldc((long) byteSize);
                code.lmul();
                code.ladd();
                code.lstore(outRowPtrSlot);

                // outBytes = (((yEnd - 1) - yStart) * outStride + (xEnd - xStart)) * byteSize
                code.iload(yEndSlot);
                code.i2l();
                code.lconst_1();
                code.lsub();
                code.iload(yStartSlot);
                code.i2l();
                code.lsub();
                code.iload(outStrideSlot);
                code.i2l();
                code.lmul();
                code.iload(xEndSlot);
                code.i2l();
                code.iload(xStartSlot);
                code.i2l();
                code.lsub();
                code.ladd();
                code.ldc((long) byteSize);
                code.lmul();
                code.lstore(outBytesSlot);
                emitCheckOverlap(code, outRowPtrSlot, ptrTmpSlot, outBytesSlot, inBytesSlot, scalarFallback);

                // broadcast tap weights once outside loops
                for (int t = 0; t < numTaps; t++) {
                    int wp = spec.tapWeightParamIndices()[t];
                    if (wp >= 0) {
                        emitBroadcastScalarLocal(code, emitter, elemType, paramSlot(tags, wp), weightVecSlots[t]);
                    } else if (elemType == ElementType.F32) {
                        code.ldc(Float.intBitsToFloat((int) spec.tapWeightBits()[t]));
                        code.fstore(scalarTmpSlot);
                        emitter.emitBroadcastF32Vec(code, scalarTmpSlot, weightVecSlots[t]);
                    } else {
                        code.ldc(Double.longBitsToDouble(spec.tapWeightBits()[t]));
                        code.dstore(scalarTmpSlot);
                        emitter.emitBroadcastF64Vec(code, scalarTmpSlot, weightVecSlots[t]);
                    }
                }

                Label xLimitUnderflow = code.newLabel();
                Label xLimitReady = code.newLabel();
                code.iload(xEndSlot);
                code.ldc(Integer.MIN_VALUE + vecWidth);
                code.if_icmplt(xLimitUnderflow);
                code.iload(xEndSlot);
                code.ldc(vecWidth);
                code.isub();
                code.ldc(1);
                code.iadd();
                code.istore(xLimitSlot);
                code.goto_(xLimitReady);
                code.labelBinding(xLimitUnderflow);
                code.iload(xStartSlot);
                code.istore(xLimitSlot);
                code.labelBinding(xLimitReady);

                code.iload(yStartSlot);
                code.istore(ySlot);
                Label yLoop = code.newLabel();
                Label yEnd = code.newLabel();
                code.labelBinding(yLoop);
                code.iload(ySlot);
                code.iload(yEndSlot);
                code.if_icmpge(yEnd);

                emitLoadRowPtr(code, outPtrSlot, ySlot, outStrideSlot, byteSize, outRowPtrSlot);
                for (int t = 0; t < numTaps; t++) {
                    code.lload(inPtrSlot);
                    code.iload(ySlot);
                    code.i2l();
                    if (spec.tapDy()[t] != 0) {
                        code.ldc((long) spec.tapDy()[t]);
                        code.ladd();
                    }
                    code.iload(inStrideSlot);
                    code.i2l();
                    code.lmul();
                    if (spec.tapDx()[t] != 0) {
                        code.ldc((long) spec.tapDx()[t]);
                        code.ladd();
                    }
                    code.ldc((long) byteSize);
                    code.lmul();
                    code.ladd();
                    code.lstore(tapRowPtrSlots[t]);
                }

                code.iload(xStartSlot);
                code.istore(xSlot);
                Label xVecLoop = code.newLabel();
                Label xVecEnd = code.newLabel();
                code.labelBinding(xVecLoop);
                code.iload(xSlot);
                code.iload(xLimitSlot);
                code.if_icmpge(xVecEnd);

                code.iload(xSlot);
                code.i2l();
                code.ldc((long) byteSize);
                code.lmul();
                code.lstore(offsetLongSlot);

                emitLoadElem(code, emitter, elemType, tapRowPtrSlots[0], offsetLongSlot, ptrTmpSlot, tapVecSlot);
                emitBinaryElem(code, emitter, elemType, EXPR_MUL, tapVecSlot, weightVecSlots[0], accVecSlot);
                for (int t = 1; t < numTaps; t++) {
                    emitLoadElem(code, emitter, elemType, tapRowPtrSlots[t], offsetLongSlot, ptrTmpSlot, tapVecSlot);
                    if (fuseFma) {
                        if (elemType == ElementType.F32) {
                            emitter.emitTernaryFmaF32Vec(code, tapVecSlot, weightVecSlots[t], accVecSlot, accVecSlot);
                        } else {
                            emitter.emitTernaryFmaF64Vec(code, tapVecSlot, weightVecSlots[t], accVecSlot, accVecSlot);
                        }
                    } else {
                        emitBinaryElem(code, emitter, elemType, EXPR_MUL, tapVecSlot, weightVecSlots[t], tmpVecSlot);
                        emitBinaryElem(code, emitter, elemType, EXPR_ADD, accVecSlot, tmpVecSlot, accVecSlot);
                    }
                }
                emitStoreElem(code, emitter, elemType, outRowPtrSlot, offsetLongSlot, ptrTmpSlot, accVecSlot);

                code.iload(xSlot);
                code.ldc(vecWidth);
                code.iadd();
                code.istore(xSlot);
                code.goto_(xVecLoop);
                code.labelBinding(xVecEnd);

                // scalar x tail
                Label xTailLoop = code.newLabel();
                Label xTailEnd = code.newLabel();
                code.labelBinding(xTailLoop);
                code.iload(xSlot);
                code.iload(xEndSlot);
                code.if_icmpge(xTailEnd);
                emitStencilScalarPoint(code, emitter, spec, tags, elemType, byteSize, xSlot,
                        tapRowPtrSlots, outRowPtrSlot, offsetLongSlot, ptrTmpSlot, scalarAccSlot);
                code.iinc(xSlot, 1);
                code.goto_(xTailLoop);
                code.labelBinding(xTailEnd);

                code.iinc(ySlot, 1);
                code.goto_(yLoop);
                code.labelBinding(yEnd);
                code.return_();

                // alias overlap scalar fallback
                code.labelBinding(scalarFallback);
                code.iload(yStartSlot);
                code.istore(ySlot);
                Label fbYLoop = code.newLabel();
                Label fbYEnd = code.newLabel();
                code.labelBinding(fbYLoop);
                code.iload(ySlot);
                code.iload(yEndSlot);
                code.if_icmpge(fbYEnd);
                emitLoadRowPtr(code, outPtrSlot, ySlot, outStrideSlot, byteSize, outRowPtrSlot);
                for (int t = 0; t < numTaps; t++) {
                    code.lload(inPtrSlot);
                    code.iload(ySlot);
                    code.i2l();
                    if (spec.tapDy()[t] != 0) {
                        code.ldc((long) spec.tapDy()[t]);
                        code.ladd();
                    }
                    code.iload(inStrideSlot);
                    code.i2l();
                    code.lmul();
                    if (spec.tapDx()[t] != 0) {
                        code.ldc((long) spec.tapDx()[t]);
                        code.ladd();
                    }
                    code.ldc((long) byteSize);
                    code.lmul();
                    code.ladd();
                    code.lstore(tapRowPtrSlots[t]);
                }
                code.iload(xStartSlot);
                code.istore(xSlot);
                Label fbXLoop = code.newLabel();
                Label fbXEnd = code.newLabel();
                code.labelBinding(fbXLoop);
                code.iload(xSlot);
                code.iload(xEndSlot);
                code.if_icmpge(fbXEnd);
                emitStencilScalarPoint(code, emitter, spec, tags, elemType, byteSize, xSlot,
                        tapRowPtrSlots, outRowPtrSlot, offsetLongSlot, ptrTmpSlot, scalarAccSlot);
                code.iinc(xSlot, 1);
                code.goto_(fbXLoop);
                code.labelBinding(fbXEnd);
                code.iinc(ySlot, 1);
                code.goto_(fbYLoop);
                code.labelBinding(fbYEnd);

                code.labelBinding(done);
                code.return_();
            }));
        });

        return defineOpsHiddenClass(bytes, elemType, methodDesc, "2D stencil kernel");
    }

    private static void emitLoadBound(CodeBuilder code, int[] tags, int paramIndex, int constVal, int dstSlot) {
        if (paramIndex >= 0) {
            code.iload(paramSlot(tags, paramIndex));
        } else {
            code.ldc(constVal);
        }
        code.istore(dstSlot);
    }

    private static void emitStencilScalarPoint(CodeBuilder code, IntrinsicEmitter emitter, Stencil2DKernelSpec spec,
                                               int[] tags, ElementType elemType, int byteSize, int xSlot,
                                               int[] tapRowPtrSlots, int outRowPtrSlot, int offsetLongSlot,
                                               int ptrTmpSlot, int scalarAccSlot) {
        code.iload(xSlot);
        code.i2l();
        code.ldc((long) byteSize);
        code.lmul();
        code.lstore(offsetLongSlot);

        for (int t = 0; t < spec.tapDy().length; t++) {
            emitScalarLoad(code, emitter, elemType, tapRowPtrSlots[t], offsetLongSlot);
            int wp = spec.tapWeightParamIndices()[t];
            if (elemType == ElementType.F32) {
                if (wp >= 0) code.fload(paramSlot(tags, wp));
                else code.ldc(Float.intBitsToFloat((int) spec.tapWeightBits()[t]));
                code.fmul();
                if (t > 0) {
                    code.fload(scalarAccSlot);
                    code.fadd();
                }
                code.fstore(scalarAccSlot);
            } else {
                if (wp >= 0) code.dload(paramSlot(tags, wp));
                else code.ldc(Double.longBitsToDouble(spec.tapWeightBits()[t]));
                code.dmul();
                if (t > 0) {
                    code.dload(scalarAccSlot);
                    code.dadd();
                }
                code.dstore(scalarAccSlot);
            }
        }
        emitScalarStore(code, emitter, elemType, outRowPtrSlot, offsetLongSlot, scalarAccSlot);
    }

    public static MethodHandle emitTiledGemmKernel(GemmKernelSpec spec, IntrinsicEmitter emitter) {
        return emitTiledGemmKernel(spec, emitter, true);
    }

    public static MethodHandle emitTiledGemmKernel(GemmKernelSpec spec, IntrinsicEmitter emitter, boolean fuseFma) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(emitter, "emitter");

        ElementType elemType = spec.elemType();
        if (elemType != ElementType.F32 && elemType != ElementType.F64) {
            throw new UnsupportedOperationException("GEMM supports F32 and F64 only: " + elemType);
        }
        int[] tags = spec.paramTypeTags();
        int vecWidth = vectorWidthFor(elemType);
        int byteSize = elemType.byteSize;
        int nr = 2 * vecWidth;
        int tileM = Math.max(4, spec.tileM());
        int tileN = Math.max(nr, spec.tileN());
        int tileK = Math.max(4, spec.tileK());
        boolean accumulate = spec.accumulate();
        MethodTypeDesc methodDesc = methodDescFromTags(tags);

        int aPtrSlot = paramSlot(tags, spec.aPtrParam());
        int bPtrSlot = paramSlot(tags, spec.bPtrParam());
        int cPtrSlot = paramSlot(tags, spec.cPtrParam());
        int mSlot = paramSlot(tags, spec.mParam());
        int nSlot = paramSlot(tags, spec.nParam());
        int kSlot = paramSlot(tags, spec.kParam());
        int ldaSlot = paramSlot(tags, spec.ldaParam());
        int ldbSlot = paramSlot(tags, spec.ldbParam());
        int ldcSlot = paramSlot(tags, spec.ldcParam());

        int next = totalParamSlots(tags);
        int iiSlot = next++;
        int kkSlot = next++;
        int jjSlot = next++;
        int iEndSlot = next++;
        int kEndSlot = next++;
        int jEndSlot = next++;
        int iSlot = next++;
        int jSlot = next++;
        int kIdxSlot = next++;
        int savedEdgeJSlot = next++;
        int off0Slot = next;
        next += 2;
        int off1Slot = next;
        next += 2;
        int aKOffSlot = next;
        next += 2;
        int ptrTmpSlot = next;
        next += 2;
        int aBytesSlot = next;
        next += 2;
        int bBytesSlot = next;
        next += 2;
        int cBytesSlot = next;
        next += 2;
        int aRow0 = next; next += 2;
        int aRow1 = next; next += 2;
        int aRow2 = next; next += 2;
        int aRow3 = next; next += 2;
        int cRow0 = next; next += 2;
        int cRow1 = next; next += 2;
        int cRow2 = next; next += 2;
        int cRow3 = next; next += 2;
        int bRowPtr = next; next += 2;
        int b0Vec = next++;
        int b1Vec = next++;
        int aBroadcastVec = next++;
        int c00 = next++; int c01 = next++;
        int c10 = next++; int c11 = next++;
        int c20 = next++; int c21 = next++;
        int c30 = next++; int c31 = next++;
        int zeroVecSlot = next++;
        int scalarTmpSlot = next; next += scalarSlotSize(elemType);
        int scalarAccSlot = next; next += scalarSlotSize(elemType);
        int tmpVecSlot = next++;
        int[] aRowSlots = {aRow0, aRow1, aRow2, aRow3};
        int[] cRowSlots = {cRow0, cRow1, cRow2, cRow3};
        int[] cVec0 = {c00, c10, c20, c30};
        int[] cVec1 = {c01, c11, c21, c31};

        String className = "jdk/internal/vm/vector/GemmKernel_" + Integer.toUnsignedString(System.identityHashCode(spec), 16);
        byte[] bytes = ClassFile.of().build(ClassDesc.ofInternalName(className), cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            cb.withMethod("run", methodDesc, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> mb.withCode(code -> {
                Label done = code.newLabel();
                Label scalarFallback = code.newLabel();

                code.iload(mSlot);
                code.ifle(done);
                code.iload(nSlot);
                code.ifle(done);
                code.iload(kSlot);
                if (accumulate) {
                    code.ifle(done);
                } else {
                    code.iflt(done);
                }
                code.iload(ldaSlot);
                code.ifle(done);
                code.iload(ldbSlot);
                code.ifle(done);
                code.iload(ldcSlot);
                code.ifle(done);
                if (!accumulate) {
                    code.iload(kSlot);
                    code.ifeq(scalarFallback);
                }

                // runtime alias overlap guard across A, B, C spans
                emitMatrixSpanBytes(code, mSlot, kSlot, ldaSlot, byteSize, aBytesSlot);
                emitMatrixSpanBytes(code, kSlot, nSlot, ldbSlot, byteSize, bBytesSlot);
                emitMatrixSpanBytes(code, mSlot, nSlot, ldcSlot, byteSize, cBytesSlot);
                emitCheckOverlap(code, cPtrSlot, aPtrSlot, cBytesSlot, aBytesSlot, scalarFallback);
                emitCheckOverlap(code, cPtrSlot, bPtrSlot, cBytesSlot, bBytesSlot, scalarFallback);

                if (!accumulate) {
                    if (elemType == ElementType.F32) {
                        code.fconst_0();
                        code.fstore(scalarTmpSlot);
                        emitter.emitBroadcastF32Vec(code, scalarTmpSlot, zeroVecSlot);
                    } else {
                        code.dconst_0();
                        code.dstore(scalarTmpSlot);
                        emitter.emitBroadcastF64Vec(code, scalarTmpSlot, zeroVecSlot);
                    }
                }

                // outer cache-tiled loops: ii -> kk -> jj
                code.iconst_0();
                code.istore(iiSlot);
                Label iiLoop = code.newLabel();
                Label iiEnd = code.newLabel();
                code.labelBinding(iiLoop);
                code.iload(iiSlot);
                code.iload(mSlot);
                code.if_icmpge(iiEnd);
                emitTileEnd(code, iiSlot, tileM, mSlot, iEndSlot);

                code.iconst_0();
                code.istore(kkSlot);
                Label kkLoop = code.newLabel();
                Label kkEnd = code.newLabel();
                code.labelBinding(kkLoop);
                code.iload(kkSlot);
                code.iload(kSlot);
                code.if_icmpge(kkEnd);
                emitTileEnd(code, kkSlot, tileK, kSlot, kEndSlot);

                code.iconst_0();
                code.istore(jjSlot);
                Label jjLoop = code.newLabel();
                Label jjEnd = code.newLabel();
                code.labelBinding(jjLoop);
                code.iload(jjSlot);
                code.iload(nSlot);
                code.if_icmpge(jjEnd);
                emitTileEnd(code, jjSlot, tileN, nSlot, jEndSlot);

                // 4 x 2W micro-kernel over i in [ii, iEnd)
                code.iload(iiSlot);
                code.istore(iSlot);
                Label i4Loop = code.newLabel();
                Label i4End = code.newLabel();
                code.labelBinding(i4Loop);
                code.iload(iEndSlot);
                code.iload(iSlot);
                code.isub();
                code.iconst_4();
                code.if_icmplt(i4End);

                for (int mr = 0; mr < 4; mr++) {
                    code.iload(iSlot);
                    if (mr > 0) {
                        code.ldc(mr);
                        code.iadd();
                    }
                    code.i2l();
                    code.iload(ldaSlot);
                    code.i2l();
                    code.lmul();
                    code.ldc((long) byteSize);
                    code.lmul();
                    code.lload(aPtrSlot);
                    code.ladd();
                    code.lstore(aRowSlots[mr]);

                    code.iload(iSlot);
                    if (mr > 0) {
                        code.ldc(mr);
                        code.iadd();
                    }
                    code.i2l();
                    code.iload(ldcSlot);
                    code.i2l();
                    code.lmul();
                    code.ldc((long) byteSize);
                    code.lmul();
                    code.lload(cPtrSlot);
                    code.ladd();
                    code.lstore(cRowSlots[mr]);
                }

                code.iload(jjSlot);
                code.istore(jSlot);
                Label j2wLoop = code.newLabel();
                Label j2wEnd = code.newLabel();
                code.labelBinding(j2wLoop);
                code.iload(jEndSlot);
                code.iload(jSlot);
                code.isub();
                code.ldc(nr);
                code.if_icmplt(j2wEnd);

                code.iload(jSlot);
                code.i2l();
                code.ldc((long) byteSize);
                code.lmul();
                code.lstore(off0Slot);
                code.lload(off0Slot);
                code.ldc((long) vecWidth * byteSize);
                code.ladd();
                code.lstore(off1Slot);

                if (accumulate) {
                    for (int mr = 0; mr < 4; mr++) {
                        emitLoadElem(code, emitter, elemType, cRowSlots[mr], off0Slot, ptrTmpSlot, cVec0[mr]);
                        emitLoadElem(code, emitter, elemType, cRowSlots[mr], off1Slot, ptrTmpSlot, cVec1[mr]);
                    }
                } else {
                    Label loadPrevC = code.newLabel();
                    Label initCDone = code.newLabel();
                    code.iload(kkSlot);
                    code.ifne(loadPrevC);
                    for (int mr = 0; mr < 4; mr++) {
                        code.aload(zeroVecSlot);
                        code.astore(cVec0[mr]);
                        code.aload(zeroVecSlot);
                        code.astore(cVec1[mr]);
                    }
                    code.goto_(initCDone);
                    code.labelBinding(loadPrevC);
                    for (int mr = 0; mr < 4; mr++) {
                        emitLoadElem(code, emitter, elemType, cRowSlots[mr], off0Slot, ptrTmpSlot, cVec0[mr]);
                        emitLoadElem(code, emitter, elemType, cRowSlots[mr], off1Slot, ptrTmpSlot, cVec1[mr]);
                    }
                    code.labelBinding(initCDone);
                }

                code.iload(kkSlot);
                code.istore(kIdxSlot);
                Label kMicroLoop = code.newLabel();
                Label kMicroEnd = code.newLabel();
                code.labelBinding(kMicroLoop);
                code.iload(kIdxSlot);
                code.iload(kEndSlot);
                code.if_icmpge(kMicroEnd);

                emitLoadRowPtr(code, bPtrSlot, kIdxSlot, ldbSlot, byteSize, bRowPtr);
                emitLoadElem(code, emitter, elemType, bRowPtr, off0Slot, ptrTmpSlot, b0Vec);
                emitLoadElem(code, emitter, elemType, bRowPtr, off1Slot, ptrTmpSlot, b1Vec);

                code.iload(kIdxSlot);
                code.i2l();
                code.ldc((long) byteSize);
                code.lmul();
                code.lstore(aKOffSlot);

                for (int mr = 0; mr < 4; mr++) {
                    emitScalarLoad(code, emitter, elemType, aRowSlots[mr], aKOffSlot);
                    emitScalarStoreLocal(code, elemType, scalarTmpSlot);
                    emitBroadcastScalarLocal(code, emitter, elemType, scalarTmpSlot, aBroadcastVec);
                    if (fuseFma) {
                        if (elemType == ElementType.F32) {
                            emitter.emitTernaryFmaF32Vec(code, aBroadcastVec, b0Vec, cVec0[mr], cVec0[mr]);
                            emitter.emitTernaryFmaF32Vec(code, aBroadcastVec, b1Vec, cVec1[mr], cVec1[mr]);
                        } else {
                            emitter.emitTernaryFmaF64Vec(code, aBroadcastVec, b0Vec, cVec0[mr], cVec0[mr]);
                            emitter.emitTernaryFmaF64Vec(code, aBroadcastVec, b1Vec, cVec1[mr], cVec1[mr]);
                        }
                    } else {
                        emitBinaryElem(code, emitter, elemType, EXPR_MUL, aBroadcastVec, b0Vec, tmpVecSlot);
                        emitBinaryElem(code, emitter, elemType, EXPR_ADD, cVec0[mr], tmpVecSlot, cVec0[mr]);
                        emitBinaryElem(code, emitter, elemType, EXPR_MUL, aBroadcastVec, b1Vec, tmpVecSlot);
                        emitBinaryElem(code, emitter, elemType, EXPR_ADD, cVec1[mr], tmpVecSlot, cVec1[mr]);
                    }
                }

                code.iinc(kIdxSlot, 1);
                code.goto_(kMicroLoop);
                code.labelBinding(kMicroEnd);

                for (int mr = 0; mr < 4; mr++) {
                    emitStoreElem(code, emitter, elemType, cRowSlots[mr], off0Slot, ptrTmpSlot, cVec0[mr]);
                    emitStoreElem(code, emitter, elemType, cRowSlots[mr], off1Slot, ptrTmpSlot, cVec1[mr]);
                }

                code.iload(jSlot);
                code.ldc(nr);
                code.iadd();
                code.istore(jSlot);
                code.goto_(j2wLoop);
                code.labelBinding(j2wEnd);

                // edge columns for the 4-row block
                code.iload(jSlot);
                code.istore(savedEdgeJSlot);
                for (int mr = 0; mr < 4; mr++) {
                    code.iload(savedEdgeJSlot);
                    code.istore(jSlot);
                    emitGemmRowTail(code, emitter, elemType, vecWidth, byteSize, accumulate,
                            aRowSlots[mr], cRowSlots[mr], bPtrSlot, ldbSlot,
                            kkSlot, kEndSlot, jSlot, jEndSlot, kIdxSlot, off0Slot, aKOffSlot, ptrTmpSlot,
                            bRowPtr, b0Vec, aBroadcastVec, c00, zeroVecSlot, scalarTmpSlot, scalarAccSlot, tmpVecSlot, fuseFma);
                }

                code.iload(iSlot);
                code.iconst_4();
                code.iadd();
                code.istore(iSlot);
                code.goto_(i4Loop);
                code.labelBinding(i4End);

                // edge rows i in [iSlot, iEnd)
                Label iEdgeLoop = code.newLabel();
                Label iEdgeEnd = code.newLabel();
                code.labelBinding(iEdgeLoop);
                code.iload(iSlot);
                code.iload(iEndSlot);
                code.if_icmpge(iEdgeEnd);
                emitLoadRowPtr(code, aPtrSlot, iSlot, ldaSlot, byteSize, aRow0);
                emitLoadRowPtr(code, cPtrSlot, iSlot, ldcSlot, byteSize, cRow0);
                code.iload(jjSlot);
                code.istore(jSlot);
                emitGemmRowTail(code, emitter, elemType, vecWidth, byteSize, accumulate,
                        aRow0, cRow0, bPtrSlot, ldbSlot,
                        kkSlot, kEndSlot, jSlot, jEndSlot, kIdxSlot, off0Slot, aKOffSlot, ptrTmpSlot,
                        bRowPtr, b0Vec, aBroadcastVec, c00, zeroVecSlot, scalarTmpSlot, scalarAccSlot, tmpVecSlot, fuseFma);
                code.iinc(iSlot, 1);
                code.goto_(iEdgeLoop);
                code.labelBinding(iEdgeEnd);

                code.iload(jEndSlot);
                code.istore(jjSlot);
                code.goto_(jjLoop);
                code.labelBinding(jjEnd);

                code.iload(kEndSlot);
                code.istore(kkSlot);
                code.goto_(kkLoop);
                code.labelBinding(kkEnd);

                code.iload(iEndSlot);
                code.istore(iiSlot);
                code.goto_(iiLoop);
                code.labelBinding(iiEnd);
                code.return_();

                // exact scalar i-j-k fallback for overlapping buffers
                code.labelBinding(scalarFallback);
                code.iconst_0();
                code.istore(iSlot);
                Label fbILoop = code.newLabel();
                Label fbIEnd = code.newLabel();
                code.labelBinding(fbILoop);
                code.iload(iSlot);
                code.iload(mSlot);
                code.if_icmpge(fbIEnd);
                emitLoadRowPtr(code, aPtrSlot, iSlot, ldaSlot, byteSize, aRow0);
                emitLoadRowPtr(code, cPtrSlot, iSlot, ldcSlot, byteSize, cRow0);
                code.iconst_0();
                code.istore(jSlot);
                Label fbJLoop = code.newLabel();
                Label fbJEnd = code.newLabel();
                code.labelBinding(fbJLoop);
                code.iload(jSlot);
                code.iload(nSlot);
                code.if_icmpge(fbJEnd);
                code.iload(jSlot);
                code.i2l();
                code.ldc((long) byteSize);
                code.lmul();
                code.lstore(off0Slot);
                if (accumulate) {
                    emitScalarLoad(code, emitter, elemType, cRow0, off0Slot);
                } else if (elemType == ElementType.F32) {
                    code.fconst_0();
                } else {
                    code.dconst_0();
                }
                emitScalarStoreLocal(code, elemType, scalarAccSlot);
                code.iconst_0();
                code.istore(kIdxSlot);
                Label fbKLoop = code.newLabel();
                Label fbKEnd = code.newLabel();
                code.labelBinding(fbKLoop);
                code.iload(kIdxSlot);
                code.iload(kSlot);
                code.if_icmpge(fbKEnd);
                code.iload(kIdxSlot);
                code.i2l();
                code.ldc((long) byteSize);
                code.lmul();
                code.lstore(off1Slot);
                emitScalarLoad(code, emitter, elemType, aRow0, off1Slot);
                emitLoadRowPtr(code, bPtrSlot, kIdxSlot, ldbSlot, byteSize, bRowPtr);
                emitScalarLoad(code, emitter, elemType, bRowPtr, off0Slot);
                if (fuseFma) {
                    if (elemType == ElementType.F32) {
                        code.fload(scalarAccSlot);
                        code.invokestatic(CD_MATH, "fma", MTD_MATH_FMA_F);
                        code.fstore(scalarAccSlot);
                    } else {
                        code.dload(scalarAccSlot);
                        code.invokestatic(CD_MATH, "fma", MTD_MATH_FMA_D);
                        code.dstore(scalarAccSlot);
                    }
                } else {
                    if (elemType == ElementType.F32) {
                        code.fmul();
                        code.fload(scalarAccSlot);
                        code.fadd();
                        code.fstore(scalarAccSlot);
                    } else {
                        code.dmul();
                        code.dload(scalarAccSlot);
                        code.dadd();
                        code.dstore(scalarAccSlot);
                    }
                }
                code.iinc(kIdxSlot, 1);
                code.goto_(fbKLoop);
                code.labelBinding(fbKEnd);
                emitScalarStore(code, emitter, elemType, cRow0, off0Slot, scalarAccSlot);
                code.iinc(jSlot, 1);
                code.goto_(fbJLoop);
                code.labelBinding(fbJEnd);
                code.iinc(iSlot, 1);
                code.goto_(fbILoop);
                code.labelBinding(fbIEnd);

                code.labelBinding(done);
                code.return_();
            }));
        });

        return defineOpsHiddenClass(bytes, elemType, methodDesc, "tiled GEMM kernel");
    }

    private static void emitMatrixSpanBytes(CodeBuilder code, int rowsSlot, int colsSlot, int ldSlot, int byteSize, int dstSlot) {
        code.iload(rowsSlot);
        code.iconst_1();
        code.isub();
        code.i2l();
        code.iload(ldSlot);
        code.i2l();
        code.lmul();
        code.iload(colsSlot);
        code.i2l();
        code.ladd();
        code.ldc((long) byteSize);
        code.lmul();
        code.lstore(dstSlot);
    }

    private static void emitTileEnd(CodeBuilder code, int startSlot, int tileSize, int maxSlot, int dstSlot) {
        code.iload(startSlot);
        code.i2l();
        code.ldc((long) tileSize);
        code.ladd();
        code.iload(maxSlot);
        code.i2l();
        code.invokestatic(CD_MATH, "min", MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_long, ConstantDescs.CD_long));
        code.l2i();
        code.istore(dstSlot);
    }

    private static void emitGemmRowTail(CodeBuilder code, IntrinsicEmitter emitter, ElementType elemType,
                                        int vecWidth, int byteSize, boolean accumulate,
                                        int aRowSlot, int cRowSlot, int bPtrSlot, int ldbSlot,
                                        int kkSlot, int kEndSlot, int jStartSlot, int jEndSlot,
                                        int kIdxSlot, int off0Slot, int aKOffSlot, int ptrTmpSlot, int bRowPtr,
                                        int bVecSlot, int aVecSlot, int cVecSlot, int zeroVecSlot,
                                        int scalarTmpSlot, int scalarAccSlot, int tmpVecSlot, boolean fuseFma) {
        Label vecLoop = code.newLabel();
        Label vecEnd = code.newLabel();
        Label tailLoop = code.newLabel();
        Label tailEnd = code.newLabel();
        code.labelBinding(vecLoop);
        code.iload(jEndSlot);
        code.iload(jStartSlot);
        code.isub();
        code.ldc(vecWidth);
        code.if_icmplt(vecEnd);

        code.iload(jStartSlot);
        code.i2l();
        code.ldc((long) byteSize);
        code.lmul();
        code.lstore(off0Slot);

        if (accumulate) {
            emitLoadElem(code, emitter, elemType, cRowSlot, off0Slot, ptrTmpSlot, cVecSlot);
        } else {
            Label loadPrev = code.newLabel();
            Label initDone = code.newLabel();
            code.iload(kkSlot);
            code.ifne(loadPrev);
            code.aload(zeroVecSlot);
            code.astore(cVecSlot);
            code.goto_(initDone);
            code.labelBinding(loadPrev);
            emitLoadElem(code, emitter, elemType, cRowSlot, off0Slot, ptrTmpSlot, cVecSlot);
            code.labelBinding(initDone);
        }

        code.iload(kkSlot);
        code.istore(kIdxSlot);
        Label kvLoop = code.newLabel();
        Label kvEnd = code.newLabel();
        code.labelBinding(kvLoop);
        code.iload(kIdxSlot);
        code.iload(kEndSlot);
        code.if_icmpge(kvEnd);
        emitLoadRowPtr(code, bPtrSlot, kIdxSlot, ldbSlot, byteSize, bRowPtr);
        emitLoadElem(code, emitter, elemType, bRowPtr, off0Slot, ptrTmpSlot, bVecSlot);
        code.iload(kIdxSlot);
        code.i2l();
        code.ldc((long) byteSize);
        code.lmul();
        code.lstore(aKOffSlot);
        emitScalarLoad(code, emitter, elemType, aRowSlot, aKOffSlot);
        emitScalarStoreLocal(code, elemType, scalarTmpSlot);
        emitBroadcastScalarLocal(code, emitter, elemType, scalarTmpSlot, aVecSlot);
        if (fuseFma) {
            if (elemType == ElementType.F32) {
                emitter.emitTernaryFmaF32Vec(code, aVecSlot, bVecSlot, cVecSlot, cVecSlot);
            } else {
                emitter.emitTernaryFmaF64Vec(code, aVecSlot, bVecSlot, cVecSlot, cVecSlot);
            }
        } else {
            emitBinaryElem(code, emitter, elemType, EXPR_MUL, aVecSlot, bVecSlot, tmpVecSlot);
            emitBinaryElem(code, emitter, elemType, EXPR_ADD, cVecSlot, tmpVecSlot, cVecSlot);
        }
        code.iinc(kIdxSlot, 1);
        code.goto_(kvLoop);
        code.labelBinding(kvEnd);

        emitStoreElem(code, emitter, elemType, cRowSlot, off0Slot, ptrTmpSlot, cVecSlot);
        code.iload(jStartSlot);
        code.ldc(vecWidth);
        code.iadd();
        code.istore(jStartSlot);
        code.goto_(vecLoop);
        code.labelBinding(vecEnd);

        code.labelBinding(tailLoop);
        code.iload(jStartSlot);
        code.iload(jEndSlot);
        code.if_icmpge(tailEnd);
        code.iload(jStartSlot);
        code.i2l();
        code.ldc((long) byteSize);
        code.lmul();
        code.lstore(off0Slot);
        if (accumulate) {
            emitScalarLoad(code, emitter, elemType, cRowSlot, off0Slot);
        } else {
            Label loadPrev = code.newLabel();
            Label initDone = code.newLabel();
            code.iload(kkSlot);
            code.ifne(loadPrev);
            if (elemType == ElementType.F32) code.fconst_0();
            else code.dconst_0();
            code.goto_(initDone);
            code.labelBinding(loadPrev);
            emitScalarLoad(code, emitter, elemType, cRowSlot, off0Slot);
            code.labelBinding(initDone);
        }
        emitScalarStoreLocal(code, elemType, scalarAccSlot);
        code.iload(kkSlot);
        code.istore(kIdxSlot);
        Label ktLoop = code.newLabel();
        Label ktEnd = code.newLabel();
        code.labelBinding(ktLoop);
        code.iload(kIdxSlot);
        code.iload(kEndSlot);
        code.if_icmpge(ktEnd);
        code.iload(kIdxSlot);
        code.i2l();
        code.ldc((long) byteSize);
        code.lmul();
        code.lstore(aKOffSlot);
        emitScalarLoad(code, emitter, elemType, aRowSlot, aKOffSlot);
        emitLoadRowPtr(code, bPtrSlot, kIdxSlot, ldbSlot, byteSize, bRowPtr);
        emitScalarLoad(code, emitter, elemType, bRowPtr, off0Slot);
        if (fuseFma) {
            if (elemType == ElementType.F32) {
                code.fload(scalarAccSlot);
                code.invokestatic(CD_MATH, "fma", MTD_MATH_FMA_F);
                code.fstore(scalarAccSlot);
            } else {
                code.dload(scalarAccSlot);
                code.invokestatic(CD_MATH, "fma", MTD_MATH_FMA_D);
                code.dstore(scalarAccSlot);
            }
        } else {
            if (elemType == ElementType.F32) {
                code.fmul();
                code.fload(scalarAccSlot);
                code.fadd();
                code.fstore(scalarAccSlot);
            } else {
                code.dmul();
                code.dload(scalarAccSlot);
                code.dadd();
                code.dstore(scalarAccSlot);
            }
        }
        code.iinc(kIdxSlot, 1);
        code.goto_(ktLoop);
        code.labelBinding(ktEnd);
        emitScalarStore(code, emitter, elemType, cRowSlot, off0Slot, scalarAccSlot);
        code.iinc(jStartSlot, 1);
        code.goto_(tailLoop);
        code.labelBinding(tailEnd);
    }

}
