package intrinsic.vector;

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

public final class IntrinsicFloat8 {
    private static final int LANES = 8;
    private static final ClassDesc CD_OBJECT = ConstantDescs.CD_Object;
    private static final ClassDesc CD_CLASS = ConstantDescs.CD_Class;
    private static final ClassDesc CD_INT = ConstantDescs.CD_int;
    private static final ClassDesc CD_LONG = ConstantDescs.CD_long;
    private static final ClassDesc CD_FLOAT = ConstantDescs.CD_float;
    private static final ClassDesc CD_VOID = ConstantDescs.CD_void;
    private static final ClassDesc CD_FLOAT_ARRAY = CD_FLOAT.arrayType();
    private static final ClassDesc CD_FLOAT_WRAPPER = ClassDesc.of("java.lang.Float");
    private static final ClassDesc CD_MATH = ClassDesc.of("java.lang.Math");
    private static final ClassDesc CD_UNSAFE = ClassDesc.of("jdk.internal.misc.Unsafe");
    private static final ClassDesc CD_VS = ClassDesc.of("jdk.internal.vm.vector.VectorSupport");
    private static final ClassDesc CD_VECTOR_PAYLOAD = ClassDesc.of("jdk.internal.vm.vector.VectorSupport$VectorPayload");
    private static final ClassDesc CD_VECTOR = ClassDesc.of("jdk.internal.vm.vector.VectorSupport$Vector");
    private static final ClassDesc CD_LOAD_OP = ClassDesc.of("jdk.internal.vm.vector.VectorSupport$LoadOperation");
    private static final ClassDesc CD_STORE_OP = ClassDesc.of("jdk.internal.vm.vector.VectorSupport$StoreVectorOperation");
    private static final ClassDesc CD_BINARY_OP = ClassDesc.of("jdk.internal.vm.vector.VectorSupport$BinaryOperation");
    private static final ClassDesc CD_TERNARY_OP = ClassDesc.of("jdk.internal.vm.vector.VectorSupport$TernaryOperation");
    private static final ClassDesc CD_PAYLOAD = ClassDesc.of("jdk.internal.vm.vector.Float8Payload");
    private static final ClassDesc CD_OPS = ClassDesc.of("jdk.internal.vm.vector.Float8Ops");
    private static final ClassDesc CD_FORCE_INLINE = ClassDesc.of("jdk.internal.vm.annotation.ForceInline");
    private static final ClassDesc CD_STABLE = ClassDesc.of("jdk.internal.vm.annotation.Stable");
    private static final ClassDesc CD_LAMBDA_METAFACTORY = ClassDesc.of("java.lang.invoke.LambdaMetafactory");
    private static final MethodTypeDesc MTD_VOID = MethodTypeDesc.of(CD_VOID);
    private static final MethodTypeDesc MTD_INT = MethodTypeDesc.of(CD_INT);
    private static final MethodTypeDesc MTD_UNSAFE_GET_FLOAT = MethodTypeDesc.of(CD_FLOAT, CD_LONG);
    private static final MethodTypeDesc MTD_UNSAFE_PUT_FLOAT = MethodTypeDesc.of(CD_VOID, CD_LONG, CD_FLOAT);
    private static final MethodTypeDesc MTD_VECTOR_CTOR = MethodTypeDesc.of(CD_VOID, CD_OBJECT);
    private static final MethodTypeDesc MTD_PAYLOAD_CTOR = MethodTypeDesc.of(CD_VOID, CD_FLOAT_ARRAY);
    private static final MethodTypeDesc MTD_PAYLOAD_VEC = MethodTypeDesc.of(CD_FLOAT_ARRAY);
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
    private static final boolean AVAILABLE;
    private static volatile Throwable initError;

    private static final int OP_ADD = 0;
    private static final int OP_SUB = 1;
    private static final int OP_MUL = 2;
    private static final int OP_MIN = 3;
    private static final int OP_MAX = 4;

    static {
        MethodHandle addLoop = null;
        MethodHandle subLoop = null;
        MethodHandle mulLoop = null;
        MethodHandle minLoop = null;
        MethodHandle maxLoop = null;
        MethodHandle fmaLoop = null;
        MethodHandle sumLoop = null;
        boolean available = false;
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
            int opMin = staticIntOrDefault(vectorSupport, "VECTOR_OP_MIN", -1);
            int opMax = staticIntOrDefault(vectorSupport, "VECTOR_OP_MAX", -1);
            int opFma = staticInt(vectorSupport, "VECTOR_OP_FMA");
            MethodTypeDesc loadDesc = findDescriptor(vectorSupport, "load", 10);
            MethodTypeDesc storeDesc = findDescriptor(vectorSupport, "store", 10);
            MethodTypeDesc binaryDesc = findDescriptor(vectorSupport, "binaryOp", 9);
            MethodTypeDesc ternaryDesc = findDescriptor(vectorSupport, "ternaryOp", 10);
            MethodTypeDesc loadSam = findSam("jdk.internal.vm.vector.VectorSupport$LoadOperation", "load", 3);
            MethodTypeDesc storeSam = findSam("jdk.internal.vm.vector.VectorSupport$StoreVectorOperation", "store", 3);
            MethodTypeDesc binarySam = findSam("jdk.internal.vm.vector.VectorSupport$BinaryOperation", "apply", 3);
            MethodTypeDesc ternarySam = findSam("jdk.internal.vm.vector.VectorSupport$TernaryOperation", "apply", 4);
            Class<?> payloadClass = vsLookup.defineClass(generatePayload());
            Class<?> opsClass = vsLookup.defineClass(generateOps(
                    opAdd, opSub, opMul, opMin, opMax, opFma,
                    loadDesc, storeDesc, binaryDesc, ternaryDesc,
                    loadSam, storeSam, binarySam, ternarySam));
            vsLookup.ensureInitialized(payloadClass);
            vsLookup.ensureInitialized(opsClass);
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
            available = true;
        } catch (Throwable t) {
            error = t;
        }
        ADD_LOOP = addLoop;
        SUB_LOOP = subLoop;
        MUL_LOOP = mulLoop;
        MIN_LOOP = minLoop;
        MAX_LOOP = maxLoop;
        FMA_LOOP = fmaLoop;
        SUM_LOOP = sumLoop;
        AVAILABLE = available;
        initError = error;
    }

    private IntrinsicFloat8() {
    }

    public static Throwable initializationError() {
        return initError;
    }

    
    @ForceInline
    public static boolean isVectorSupportAvailable() {
        return AVAILABLE;
    }

    
    @ForceInline
    public static void addLoop(long addrA, long addrB, long addrOut, int count) {
        if (ADD_LOOP == null) {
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
    public static void subLoop(long addrA, long addrB, long addrOut, int count) {
        if (SUB_LOOP == null) {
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
    public static void mulLoop(long addrA, long addrB, long addrOut, int count) {
        if (MUL_LOOP == null) {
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
    public static void minLoop(long addrA, long addrB, long addrOut, int count) {
        if (MIN_LOOP == null) {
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
    public static void maxLoop(long addrA, long addrB, long addrOut, int count) {
        if (MAX_LOOP == null) {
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
    public static void fmaLoop(long addrA, long addrB, long addrC, long addrOut, int count) {
        if (FMA_LOOP == null) {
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
    public static float sum(long addr, int count) {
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
    private static void scalarAdd(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Float.BYTES;
            float value = intrinsic.internal.misc.Unsafe.getFloat(addrA + offset)
                    + intrinsic.internal.misc.Unsafe.getFloat(addrB + offset);
            intrinsic.internal.misc.Unsafe.putFloat(addrOut + offset, value);
        }
    }

    @ForceInline
    private static void scalarSub(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Float.BYTES;
            float value = intrinsic.internal.misc.Unsafe.getFloat(addrA + offset)
                    - intrinsic.internal.misc.Unsafe.getFloat(addrB + offset);
            intrinsic.internal.misc.Unsafe.putFloat(addrOut + offset, value);
        }
    }

    @ForceInline
    private static void scalarMul(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Float.BYTES;
            float value = intrinsic.internal.misc.Unsafe.getFloat(addrA + offset)
                    * intrinsic.internal.misc.Unsafe.getFloat(addrB + offset);
            intrinsic.internal.misc.Unsafe.putFloat(addrOut + offset, value);
        }
    }

    @ForceInline
    private static void scalarMin(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Float.BYTES;
            float value = Math.min(intrinsic.internal.misc.Unsafe.getFloat(addrA + offset),
                    intrinsic.internal.misc.Unsafe.getFloat(addrB + offset));
            intrinsic.internal.misc.Unsafe.putFloat(addrOut + offset, value);
        }
    }

    @ForceInline
    private static void scalarMax(long addrA, long addrB, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Float.BYTES;
            float value = Math.max(intrinsic.internal.misc.Unsafe.getFloat(addrA + offset),
                    intrinsic.internal.misc.Unsafe.getFloat(addrB + offset));
            intrinsic.internal.misc.Unsafe.putFloat(addrOut + offset, value);
        }
    }

    @ForceInline
    private static void scalarFma(long addrA, long addrB, long addrC, long addrOut, int count) {
        for (int i = 0; i < count; i++) {
            long offset = (long) i * Float.BYTES;
            float value = Math.fma(intrinsic.internal.misc.Unsafe.getFloat(addrA + offset),
                    intrinsic.internal.misc.Unsafe.getFloat(addrB + offset),
                    intrinsic.internal.misc.Unsafe.getFloat(addrC + offset));
            intrinsic.internal.misc.Unsafe.putFloat(addrOut + offset, value);
        }
    }

    @ForceInline
    private static float scalarSum(long addr, int count) {
        float acc = 0.0f;
        for (int i = 0; i < count; i++) {
            acc += intrinsic.internal.misc.Unsafe.getFloat(addr + (long) i * Float.BYTES);
        }
        return acc;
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

            cb.withMethod("<clinit>", MTD_VOID, ClassFile.ACC_STATIC, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> {
                    code.getstatic(CD_FLOAT_WRAPPER, "TYPE", CD_CLASS);
                    code.putstatic(CD_PAYLOAD, "ETYPE", CD_CLASS);
                    code.return_(TypeKind.VOID);
                });
            });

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

    private static byte[] generateOps(
            int opAdd, int opSub, int opMul, int opMin, int opMax, int opFma,
            MethodTypeDesc loadDesc, MethodTypeDesc storeDesc,
            MethodTypeDesc binaryDesc, MethodTypeDesc ternaryDesc,
            MethodTypeDesc loadSam, MethodTypeDesc storeSam,
            MethodTypeDesc binarySam, MethodTypeDesc ternarySam) {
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
            addIntConstant(cb, "LENGTH", LANES);
            addIntConstant(cb, "VECTOR_OP_ADD", opAdd);
            if (opSub >= 0) addIntConstant(cb, "VECTOR_OP_SUB", opSub);
            addIntConstant(cb, "VECTOR_OP_MUL", opMul);
            if (opMin >= 0) addIntConstant(cb, "VECTOR_OP_MIN", opMin);
            if (opMax >= 0) addIntConstant(cb, "VECTOR_OP_MAX", opMax);
            addIntConstant(cb, "VECTOR_OP_FMA", opFma);

            cb.withMethod("<clinit>", MTD_VOID, ClassFile.ACC_STATIC, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> {
                    code.invokestatic(CD_UNSAFE, "getUnsafe", MTD_GET_UNSAFE);
                    code.putstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                    code.getstatic(CD_FLOAT_WRAPPER, "TYPE", CD_CLASS);
                    code.putstatic(CD_OPS, "ETYPE", CD_CLASS);
                    code.return_(TypeKind.VOID);
                });
            });

            cb.withMethod("<init>", MTD_VOID, ClassFile.ACC_PRIVATE, mb -> {
                annotateForceInline(mb);
                mb.withCode(code -> {
                    code.aload(0);
                    code.invokespecial(CD_OBJECT, "<init>", MTD_VOID);
                    code.return_(TypeKind.VOID);
                });
            });

            addBinaryLoop(cb, "addLoop", "VECTOR_OP_ADD", "addImpl", OP_ADD, loadDesc, storeDesc, binaryDesc, loadSam, storeSam, binarySam);
            if (opSub >= 0) {
                addBinaryLoop(cb, "subLoop", "VECTOR_OP_SUB", "subImpl", OP_SUB, loadDesc, storeDesc, binaryDesc, loadSam, storeSam, binarySam);
            }
            addBinaryLoop(cb, "mulLoop", "VECTOR_OP_MUL", "mulImpl", OP_MUL, loadDesc, storeDesc, binaryDesc, loadSam, storeSam, binarySam);
            if (opMin >= 0) {
                addBinaryLoop(cb, "minLoop", "VECTOR_OP_MIN", "minImpl", OP_MIN, loadDesc, storeDesc, binaryDesc, loadSam, storeSam, binarySam);
            }
            if (opMax >= 0) {
                addBinaryLoop(cb, "maxLoop", "VECTOR_OP_MAX", "maxImpl", OP_MAX, loadDesc, storeDesc, binaryDesc, loadSam, storeSam, binarySam);
            }

            cb.withMethod("sum", MethodTypeDesc.of(CD_FLOAT, CD_LONG, CD_INT),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                        annotateForceInline(mb);
                        mb.withCode(code -> {
                            Label noVec = code.newLabel();
                            Label vecLoop = code.newLabel();
                            Label vecDone = code.newLabel();
                            Label tailLoop = code.newLabel();
                            Label done = code.newLabel();

                            code.iconst_0();
                            code.istore(3);
                            code.fconst_0();
                            code.fstore(4);
                            code.iload(2);
                            code.loadConstant(LANES);
                            code.if_icmplt(noVec);

                            code.lconst_0();
                            code.lstore(5);
                            emitLoad(code, 0, 5, 7, loadDesc, loadSam);
                            code.loadConstant(LANES);
                            code.istore(3);

                            code.labelBinding(vecLoop);
                            code.iload(2);
                            code.iload(3);
                            code.isub();
                            code.loadConstant(LANES);
                            code.if_icmplt(vecDone);
                            emitIndexOffset(code, 3, 5);
                            emitLoad(code, 0, 5, 8, loadDesc, loadSam);
                            emitBinary(code, "VECTOR_OP_ADD", 7, 8, 7, binaryDesc, binarySam, "addImpl");
                            code.iinc(3, LANES);
                            code.goto_(vecLoop);

                            code.labelBinding(vecDone);
                            code.aload(7);
                            code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                            code.astore(9);
                            for (int lane = 0; lane < LANES; lane++) {
                                code.fload(4);
                                code.aload(9);
                                code.loadConstant(lane);
                                code.faload();
                                code.fadd();
                                code.fstore(4);
                            }

                            code.labelBinding(noVec);
                            code.labelBinding(tailLoop);
                            code.iload(3);
                            code.iload(2);
                            code.if_icmpge(done);
                            code.fload(4);
                            emitScalarAddress(code, 0, 3);
                            code.invokevirtual(CD_UNSAFE, "getFloat", MTD_UNSAFE_GET_FLOAT);
                            code.fadd();
                            code.fstore(4);
                            code.iinc(3, 1);
                            code.goto_(tailLoop);

                            code.labelBinding(done);
                            code.fload(4);
                            code.freturn();
                        });
                    });

            cb.withMethod("fmaLoop", MethodTypeDesc.of(CD_VOID, CD_LONG, CD_LONG, CD_LONG, CD_LONG, CD_INT),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                        annotateForceInline(mb);
                        mb.withCode(code -> {
                            Label vectorLoop = code.newLabel();
                            Label tailStart = code.newLabel();
                            Label done = code.newLabel();
                            code.iconst_0();
                            code.istore(9);
                            code.labelBinding(vectorLoop);
                            code.iload(8);
                            code.iload(9);
                            code.isub();
                            code.loadConstant(LANES);
                            code.if_icmplt(tailStart);
                            emitIndexOffset(code, 9, 10);
                            emitLoad(code, 0, 10, 12, loadDesc, loadSam);
                            emitLoad(code, 2, 10, 13, loadDesc, loadSam);
                            emitLoad(code, 4, 10, 14, loadDesc, loadSam);
                            emitTernary(code, 12, 13, 14, 15, ternaryDesc, ternarySam);
                            emitStore(code, 6, 10, 15, storeDesc, storeSam);
                            code.iinc(9, LANES);
                            code.goto_(vectorLoop);
                            code.labelBinding(tailStart);
                            Label tailLoop = code.newLabel();
                            code.labelBinding(tailLoop);
                            code.iload(9);
                            code.iload(8);
                            code.if_icmpge(done);
                            emitScalarAddress(code, 6, 9);
                            emitScalarAddress(code, 0, 9);
                            code.invokevirtual(CD_UNSAFE, "getFloat", MTD_UNSAFE_GET_FLOAT);
                            code.fstore(16);
                            emitScalarAddress(code, 2, 9);
                            code.invokevirtual(CD_UNSAFE, "getFloat", MTD_UNSAFE_GET_FLOAT);
                            code.fstore(17);
                            emitScalarAddress(code, 4, 9);
                            code.invokevirtual(CD_UNSAFE, "getFloat", MTD_UNSAFE_GET_FLOAT);
                            code.fstore(18);
                            code.fload(16);
                            code.fload(17);
                            code.fload(18);
                            code.invokestatic(CD_MATH, "fma", MTD_MATH_FMA);
                            code.invokevirtual(CD_UNSAFE, "putFloat", MTD_UNSAFE_PUT_FLOAT);
                            code.iinc(9, 1);
                            code.goto_(tailLoop);
                            code.labelBinding(done);
                            code.return_(TypeKind.VOID);
                        });
                    });

            addLoadImpl(cb, loadSam);
            addStoreImpl(cb, storeSam);
            addBinaryImpl(cb, "addImpl", binarySam, OP_ADD);
            if (opSub >= 0) addBinaryImpl(cb, "subImpl", binarySam, OP_SUB);
            addBinaryImpl(cb, "mulImpl", binarySam, OP_MUL);
            if (opMin >= 0) addBinaryImpl(cb, "minImpl", binarySam, OP_MIN);
            if (opMax >= 0) addBinaryImpl(cb, "maxImpl", binarySam, OP_MAX);
            addTernaryImpl(cb, "fmaImpl", ternarySam);
        });
    }

    private static void addBinaryLoop(ClassBuilder cb, String methodName, String opField, String implName, int opKind,
                                      MethodTypeDesc loadDesc, MethodTypeDesc storeDesc, MethodTypeDesc binaryDesc,
                                      MethodTypeDesc loadSam, MethodTypeDesc storeSam, MethodTypeDesc binarySam) {
        cb.withMethod(methodName, MethodTypeDesc.of(CD_VOID, CD_LONG, CD_LONG, CD_LONG, CD_INT),
                ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> {
                    annotateForceInline(mb);
                    mb.withCode(code -> {
                        Label vectorLoop = code.newLabel();
                        Label tailStart = code.newLabel();
                        Label done = code.newLabel();
                        code.iconst_0();
                        code.istore(7);
                        code.labelBinding(vectorLoop);
                        code.iload(6);
                        code.iload(7);
                        code.isub();
                        code.loadConstant(LANES);
                        code.if_icmplt(tailStart);
                        emitIndexOffset(code, 7, 8);
                        emitLoad(code, 0, 8, 10, loadDesc, loadSam);
                        emitLoad(code, 2, 8, 11, loadDesc, loadSam);
                        emitBinary(code, opField, 10, 11, 12, binaryDesc, binarySam, implName);
                        emitStore(code, 4, 8, 12, storeDesc, storeSam);
                        code.iinc(7, LANES);
                        code.goto_(vectorLoop);
                        code.labelBinding(tailStart);
                        Label tailLoop = code.newLabel();
                        code.labelBinding(tailLoop);
                        code.iload(7);
                        code.iload(6);
                        code.if_icmpge(done);
                        emitScalarAddress(code, 4, 7);
                        emitScalarAddress(code, 0, 7);
                        code.invokevirtual(CD_UNSAFE, "getFloat", MTD_UNSAFE_GET_FLOAT);
                        emitScalarAddress(code, 2, 7);
                        code.invokevirtual(CD_UNSAFE, "getFloat", MTD_UNSAFE_GET_FLOAT);
                        emitBinaryScalarOp(code, opKind);
                        code.invokevirtual(CD_UNSAFE, "putFloat", MTD_UNSAFE_PUT_FLOAT);
                        code.iinc(7, 1);
                        code.goto_(tailLoop);
                        code.labelBinding(done);
                        code.return_(TypeKind.VOID);
                    });
                });
    }

    private static void emitBinaryScalarOp(CodeBuilder code, int opKind) {
        switch (opKind) {
            case OP_ADD -> code.fadd();
            case OP_SUB -> code.fsub();
            case OP_MUL -> code.fmul();
            case OP_MIN -> code.invokestatic(CD_MATH, "min", MethodTypeDesc.of(CD_FLOAT, CD_FLOAT, CD_FLOAT));
            case OP_MAX -> code.invokestatic(CD_MATH, "max", MethodTypeDesc.of(CD_FLOAT, CD_FLOAT, CD_FLOAT));
            default -> throw new IllegalArgumentException("Unknown opKind: " + opKind);
        }
    }

    private static void emitIndexOffset(CodeBuilder code, int indexSlot, long offsetSlot) {
        code.iload(indexSlot);
        code.i2l();
        code.loadConstant(2);
        code.lshl();
        code.lstore((int) offsetSlot);
    }

    private static void emitScalarAddress(CodeBuilder code, int addrSlot, int indexSlot) {
        code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
        code.lload(addrSlot);
        code.iload(indexSlot);
        code.i2l();
        code.loadConstant(2);
        code.lshl();
        code.ladd();
    }

    private static void emitLoad(CodeBuilder code, int addrSlot, long offsetSlot, int outSlot,
                                 MethodTypeDesc vsDesc, MethodTypeDesc samDesc) {
        code.ldc(CD_PAYLOAD);
        code.getstatic(CD_OPS, "ETYPE", CD_CLASS);
        code.getstatic(CD_OPS, "LENGTH", CD_INT);
        code.aconst_null();
        code.lload(addrSlot);
        code.lload((int) offsetSlot);
        code.ladd();
        code.iconst_0();
        code.aconst_null();
        code.lload(addrSlot);
        code.lload((int) offsetSlot);
        code.ladd();
        code.aconst_null();
        emitLambda(code, "load", CD_LOAD_OP, samDesc, "loadImpl", samDesc);
        code.invokestatic(CD_VS, "load", vsDesc);
        code.checkcast(CD_PAYLOAD);
        code.astore(outSlot);
    }

    private static void emitStore(CodeBuilder code, int addrSlot, long offsetSlot, int valueSlot,
                                  MethodTypeDesc vsDesc, MethodTypeDesc samDesc) {
        code.ldc(CD_PAYLOAD);
        code.getstatic(CD_OPS, "ETYPE", CD_CLASS);
        code.getstatic(CD_OPS, "LENGTH", CD_INT);
        code.aconst_null();
        code.lload(addrSlot);
        code.lload((int) offsetSlot);
        code.ladd();
        code.iconst_0();
        code.aload(valueSlot);
        code.aconst_null();
        code.lload(addrSlot);
        code.lload((int) offsetSlot);
        code.ladd();
        emitLambda(code, "store", CD_STORE_OP, samDesc, "storeSam", samDesc);
        code.invokestatic(CD_VS, "store", vsDesc);
    }

    private static void emitBinary(CodeBuilder code, String opField, int aSlot, int bSlot, int outSlot,
                                   MethodTypeDesc vsDesc, MethodTypeDesc samDesc, String implName) {
        code.getstatic(CD_OPS, opField, CD_INT);
        code.ldc(CD_PAYLOAD);
        code.aconst_null();
        code.getstatic(CD_OPS, "ETYPE", CD_CLASS);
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
        code.getstatic(CD_OPS, "ETYPE", CD_CLASS);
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
            annotateField(fb, CD_STABLE);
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
                    code.lload(4);
                    code.loadConstant((long) i * Float.BYTES);
                    code.ladd();
                    code.invokevirtual(CD_UNSAFE, "getFloat", MTD_UNSAFE_GET_FLOAT);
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
                code.aload(3);
                code.checkcast(CD_PAYLOAD);
                code.invokevirtual(CD_PAYLOAD, "vec", MTD_PAYLOAD_VEC);
                code.astore(4);
                for (int i = 0; i < LANES; i++) {
                    code.getstatic(CD_OPS, "UNSAFE", CD_UNSAFE);
                    code.lload(0);
                    code.loadConstant((long) i * Float.BYTES);
                    code.ladd();
                    code.aload(4);
                    code.loadConstant(i);
                    code.faload();
                    code.invokevirtual(CD_UNSAFE, "putFloat", MTD_UNSAFE_PUT_FLOAT);
                }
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
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static MethodTypeDesc findDescriptor(Class<?> owner, String name, int paramCount)
            throws NoSuchMethodException {
        for (Method method : owner.getDeclaredMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == paramCount) {
                return descriptorOf(method);
            }
        }
        throw new NoSuchMethodException(owner.getName() + "." + name + "/" + paramCount);
    }

    private static MethodTypeDesc findSam(String className, String name, int paramCount) throws Exception {
        Class<?> owner = Class.forName(className, false, null);
        for (Method method : owner.getDeclaredMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == paramCount
                    && !method.isSynthetic() && !method.isBridge()) {
                return descriptorOf(method);
            }
        }
        throw new NoSuchMethodException(className + "." + name + "/" + paramCount);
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
