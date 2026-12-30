package intrinsic.vector;

import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Map;

public final class VectorSupportAbi {

    public enum Lane {
        BOOLEAN(boolean.class, "Z", 4),
        CHAR(char.class, "C", 5),
        FLOAT(float.class, "F", 6),
        DOUBLE(double.class, "D", 7),
        BYTE(byte.class, "B", 8),
        SHORT(short.class, "S", 9),
        INT(int.class, "I", 10),
        LONG(long.class, "J", 11);

        final Class<?> primitive;
        final ClassDesc classDesc;
        final int fallbackBt;

        Lane(Class<?> primitive, String desc, int fallbackBt) {
            this.primitive = primitive;
            this.classDesc = primitive == int.class ? ConstantDescs.CD_int
                    : primitive == long.class ? ConstantDescs.CD_long
                    : primitive == float.class ? ConstantDescs.CD_float
                    : primitive == double.class ? ConstantDescs.CD_double
                    : primitive == byte.class ? ConstantDescs.CD_byte
                    : primitive == short.class ? ConstantDescs.CD_short
                    : primitive == char.class ? ConstantDescs.CD_char
                    : ConstantDescs.CD_boolean;
            this.fallbackBt = fallbackBt;
        }
    }

    public static final Lane LANE_BOOLEAN = Lane.BOOLEAN;
    public static final Lane LANE_CHAR = Lane.CHAR;
    public static final Lane LANE_FLOAT = Lane.FLOAT;
    public static final Lane LANE_DOUBLE = Lane.DOUBLE;
    public static final Lane LANE_BYTE = Lane.BYTE;
    public static final Lane LANE_SHORT = Lane.SHORT;
    public static final Lane LANE_INT = Lane.INT;
    public static final Lane LANE_LONG = Lane.LONG;

    private static final ClassDesc CD_VS = ClassDesc.of("jdk.internal.vm.vector.VectorSupport");
    private static final ClassDesc CD_CLASS = ConstantDescs.CD_Class;

    private static final boolean AVAILABLE;
    private static final Throwable INIT_ERROR;
    private static final Map<String, Method> METHODS;
    private static final Map<String, MethodTypeDesc> DESCS;
    private static final Map<String, Boolean> LANE_IS_CLASS;
    private static final int[] BT;

    static {
        boolean available = false;
        Throwable error = null;
        Map<String, Method> methods = new HashMap<>();
        Map<String, MethodTypeDesc> descs = new HashMap<>();
        Map<String, Boolean> laneIsClass = new HashMap<>();
        int[] bt = new int[Lane.values().length];
        for (Lane lane : Lane.values()) {
            bt[lane.ordinal()] = lane.fallbackBt;
        }
        try {
            // Reflectively discover JDK-internal VectorSupport and snapshot the ABI shape used by codegen.
            // Lane type IDs prefer live T_* fields, falling back to hardcoded basic type values when unavailable.
            Class<?> vs = Class.forName("jdk.internal.vm.vector.VectorSupport");
            resolveBasicTypes(vs, bt);
            for (Method m : vs.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers())) continue;
                String name = m.getName();
                switch (name) {
                    case "load", "store", "binaryOp", "ternaryOp", "reductionCoerced",
                            "convert", "fromBitsCoerced", "broadcastCoerced", "compare", "blend",
                            "indexVector", "rearrangeOp", "shuffleToVector" -> {
                        methods.putIfAbsent(name, m);
                    }
                    default -> {
                    }
                }
            }
            // capture preferred overloads by known shapes
            putIfMatch(vs, methods, descs, laneIsClass, "load", 10);
            putIfMatch(vs, methods, descs, laneIsClass, "store", 10);
            putIfMatch(vs, methods, descs, laneIsClass, "binaryOp", 9);
            putIfMatch(vs, methods, descs, laneIsClass, "ternaryOp", 10);
            putIfMatch(vs, methods, descs, laneIsClass, "reductionCoerced", 8);
            putIfMatch(vs, methods, descs, laneIsClass, "convert", 10);
            putIfMatch(vs, methods, descs, laneIsClass, "fromBitsCoerced", 7);
            putIfMatch(vs, methods, descs, laneIsClass, "broadcastCoerced", -1);
            putIfMatch(vs, methods, descs, laneIsClass, "compare", 9);
            putIfMatch(vs, methods, descs, laneIsClass, "blend", 8);
            putIfMatch(vs, methods, descs, laneIsClass, "indexVector", 7);
            putIfMatch(vs, methods, descs, laneIsClass, "rearrangeOp", 9);
            putIfMatch(vs, methods, descs, laneIsClass, "shuffleToVector", 6);
            // Availability is gated on load/store because kernel emission depends on them.
            available = descs.containsKey("load") && descs.containsKey("store");
        } catch (Throwable t) {
            error = t;
        }
        AVAILABLE = available;
        INIT_ERROR = error;
        METHODS = Map.copyOf(methods);
        DESCS = Map.copyOf(descs);
        LANE_IS_CLASS = Map.copyOf(laneIsClass);
        BT = bt;
    }

    private static void resolveBasicTypes(Class<?> vs, int[] bt) {
        for (Lane lane : Lane.values()) {
            String fieldName = "T_" + (lane == Lane.BOOLEAN ? "BOOLEAN"
                    : lane == Lane.CHAR ? "CHAR"
                    : lane == Lane.FLOAT ? "FLOAT"
                    : lane == Lane.DOUBLE ? "DOUBLE"
                    : lane == Lane.BYTE ? "BYTE"
                    : lane == Lane.SHORT ? "SHORT"
                    : lane == Lane.INT ? "INT" : "LONG");
            try {
                java.lang.reflect.Field f = vs.getDeclaredField(fieldName);
                f.setAccessible(true);
                bt[lane.ordinal()] = f.getInt(null);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void putIfMatch(Class<?> vs, Map<String, Method> methods, Map<String, MethodTypeDesc> descs,
            Map<String, Boolean> laneIsClass, String name, int arity) {
        Method best = null;
        int bestScore = Integer.MIN_VALUE;
        for (Method m : vs.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers())) continue;
            if (!m.getName().equals(name)) continue;
            if (arity >= 0 && m.getParameterCount() != arity) continue;
            // Prefer the overload shape this codegen knows how to emit, then break ties by descriptor for stability.
            int score = overloadPreferenceScore(name, m);
            if (best == null || score > bestScore
                    || (score == bestScore && descriptorOf(m).descriptorString().compareTo(descriptorOf(best).descriptorString()) < 0)) {
                best = m;
                bestScore = score;
            }
        }
        if (best == null) return;
        methods.put(name, best);
        MethodTypeDesc desc = descriptorOf(best);
        descs.put(name, desc);
        laneIsClass.put(name, laneParamIsClass(best, desc));
    }

    private static int overloadPreferenceScore(String name, Method m) {
        int score = 0;
        if (laneParamIsClass(m)) score += 4;
        if (arityMatchesPreferred(name, m.getParameterCount())) score += 2;
        if (Modifier.isPublic(m.getModifiers())) score += 1;
        return score;
    }

    private static boolean arityMatchesPreferred(String name, int count) {
        return switch (name) {
            case "load", "store", "ternaryOp", "convert" -> count == 10;
            case "binaryOp", "compare" -> count == 9;
            case "reductionCoerced", "blend" -> count == 8;
            case "fromBitsCoerced" -> count == 7;
            case "indexVector" -> count == 7;
            case "rearrangeOp" -> count == 9;
            case "shuffleToVector" -> count == 6;
            case "broadcastCoerced" -> count == 6 || count == 7;
            default -> false;
        };
    }

    private static boolean laneParamIsClass(Method m) {
        return laneParamIsClass(m, descriptorOf(m));
    }

    private static boolean laneParamIsClass(Method m, MethodTypeDesc desc) {
        String name = m.getName();
        Class<?>[] p = m.getParameterTypes();
        int idx = switch (name) {
            case "load", "store" -> 1;
            case "binaryOp", "ternaryOp", "reductionCoerced", "compare" -> 3;
            case "blend" -> 2;
            case "fromBitsCoerced", "broadcastCoerced", "indexVector", "shuffleToVector" -> 1;
            case "rearrangeOp" -> 3;
            case "convert" -> 2;
            default -> -1;
        };
        if (idx < 0 || p.length <= idx) return false;
        // JDK 27+ may pass lane as an int basic type instead of Class<?> for load/store and related intrinsics.
        if (desc != null && idx < desc.parameterCount()) {
            ClassDesc pd = desc.parameterType(idx);
            if (ConstantDescs.CD_int.equals(pd)) return false;
            if (CD_CLASS.equals(pd)) return true;
        }
        return p[idx] == Class.class;
    }

    private VectorSupportAbi() {
    }

    public static boolean isAvailable() {
        return AVAILABLE;
    }

    public static Throwable initializationError() {
        return INIT_ERROR;
    }

    public static boolean hasOp(String name) {
        return DESCS.containsKey(name);
    }

    public static MethodTypeDesc methodTypeDesc(String name) {
        MethodTypeDesc d = DESCS.get(name);
        if (d == null) throw new IllegalStateException("VectorSupport op not available: " + name);
        return d;
    }

    public static boolean laneTypeIsClass(String opName) {
        Boolean v = LANE_IS_CLASS.get(opName);
        return v != null && v;
    }

    public static int basicType(Lane lane) {
        return BT[lane.ordinal()];
    }

    public static void emitLaneType(CodeBuilder cb, Lane lane, String opName) {
        // Some JDK builds pass lane kind as Class, others as the VM basic type int constant.
        if (laneTypeIsClass(opName)) {
            cb.ldc(lane.classDesc);
        } else {
            emitIntConstant(cb, basicType(lane));
        }
    }

    public static void emitLaneType(CodeBuilder cb, Lane lane) {
        // Use the lane encoding implied by discovered overloads when no specific op is given.
        if (usesClassLaneType()) {
            cb.ldc(lane.classDesc);
        } else {
            emitIntConstant(cb, basicType(lane));
        }
    }

    private static boolean usesClassLaneType() {
        for (String op : new String[]{"load", "store", "binaryOp", "ternaryOp", "reductionCoerced", "fromBitsCoerced", "compare", "blend"}) {
            Boolean v = LANE_IS_CLASS.get(op);
            if (v != null) return v;
        }
        return true;
    }

    public static void emitIntConstant(CodeBuilder cb, int value) {
        if (value >= -1 && value <= 5) {
            switch (value) {
                case -1 -> cb.iconst_m1();
                case 0 -> cb.iconst_0();
                case 1 -> cb.iconst_1();
                case 2 -> cb.iconst_2();
                case 3 -> cb.iconst_3();
                case 4 -> cb.iconst_4();
                case 5 -> cb.iconst_5();
                default -> cb.iconst_0();
            }
        } else if (value >= Byte.MIN_VALUE && value <= Byte.MAX_VALUE) {
            cb.bipush(value);
        } else if (value >= Short.MIN_VALUE && value <= Short.MAX_VALUE) {
            cb.sipush(value);
        } else {
            cb.ldc(value);
        }
    }

    public static void emitVectorSupportCall(CodeBuilder cb, String opName) {
        cb.invokestatic(CD_VS, opName, methodTypeDesc(opName));
    }

    public static ClassDesc vsClassDesc() {
        return CD_VS;
    }

    public static Lane laneFor(Class<?> type) {
        if (type == float.class) return LANE_FLOAT;
        if (type == double.class) return LANE_DOUBLE;
        if (type == int.class) return LANE_INT;
        if (type == long.class) return LANE_LONG;
        if (type == byte.class) return LANE_BYTE;
        if (type == short.class) return LANE_SHORT;
        if (type == char.class) return LANE_CHAR;
        if (type == boolean.class) return LANE_BOOLEAN;
        throw new IllegalArgumentException("Unsupported lane type: " + type);
    }

    private static MethodTypeDesc descriptorOf(Method m) {
        Class<?>[] params = m.getParameterTypes();
        ClassDesc[] p = new ClassDesc[params.length];
        for (int i = 0; i < params.length; i++) {
            p[i] = classDescOf(params[i]);
        }
        return MethodTypeDesc.of(classDescOf(m.getReturnType()), p);
    }

    private static ClassDesc classDescOf(Class<?> c) {
        if (c == void.class) return ConstantDescs.CD_void;
        if (c == boolean.class) return ConstantDescs.CD_boolean;
        if (c == byte.class) return ConstantDescs.CD_byte;
        if (c == char.class) return ConstantDescs.CD_char;
        if (c == short.class) return ConstantDescs.CD_short;
        if (c == int.class) return ConstantDescs.CD_int;
        if (c == long.class) return ConstantDescs.CD_long;
        if (c == float.class) return ConstantDescs.CD_float;
        if (c == double.class) return ConstantDescs.CD_double;
        if (c.isArray()) return ClassDesc.ofDescriptor(c.descriptorString());
        return ClassDesc.of(c.getName());
    }
}
