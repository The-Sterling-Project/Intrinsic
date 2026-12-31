package intrinsic.gen;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class UnsafeWrapperGenerator {
    private static final String UNSAFE_CLASS = "jdk.internal.misc.Unsafe";
    private static final String DEFAULT_OUTPUT = "src/main/java/intrinsic/internal/misc/Unsafe.java";

    private UnsafeWrapperGenerator() {
    }

    public static void main(String[] args) throws Exception {
        Path output = Path.of(args.length > 0 ? args[0] : DEFAULT_OUTPUT);
        String source = generate();
        Path parent = output.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(output, source, StandardCharsets.UTF_8);
    }

    public static String generate() throws Exception {
        Class<?> unsafeClass = Class.forName(UNSAFE_CLASS);
        List<Method> methods = new ArrayList<>();
        for (Method method : unsafeClass.getDeclaredMethods()) {
            if (isIncluded(method)) {
                methods.add(method);
            }
        }
        methods.sort(Comparator.comparing(UnsafeWrapperGenerator::signatureKey));

        List<Field> constants = new ArrayList<>();
        for (Field field : unsafeClass.getDeclaredFields()) {
            if (isIncludedConstant(field)) {
                constants.add(field);
            }
        }
        constants.sort(Comparator.comparing(Field::getName));

        StringBuilder out = new StringBuilder();
        out.append("/*\n");
        out.append(" * Copyright (C) 2026 ExodusCoder9\n");
        out.append(" * SPDX-License-Identifier: LGPL-3.0-only\n");
        out.append(" *\n");
        out.append(" * MACHINE GENERATED FILE, DO NOT EDIT\n");
        out.append(" */\n\n");
        out.append("package intrinsic.internal.misc;\n\n");
        out.append("import java.lang.invoke.MethodHandle;\n");
        out.append("import java.lang.invoke.MethodHandles;\n");
        out.append("import java.lang.invoke.MethodType;\n");
        out.append("import java.lang.reflect.Field;\n");
        out.append("import jdk.internal.vm.annotation.ForceInline;\n\n");
        out.append("/**\n");
        out.append(" * Exposes static ForceInline wrappers around {@code jdk.internal.misc.Unsafe}.\n");
        out.append(" */\n");
        out.append("public final class Unsafe {\n");
        out.append("    private static final jdk.internal.misc.Unsafe U;\n\n");
        for (Field constant : constants) {
            out.append("    public static final ");
            out.append(typeName(constant.getType()));
            out.append(' ');
            out.append(constant.getName());
            out.append(";\n");
        }
        out.append("    public static final int PAGE_SIZE;\n");
        out.append('\n');
        out.append("    static {\n");
        // Export before any bytecode resolves jdk.internal.misc.Unsafe so this wrapper works
        // from any custom ClassLoader unnamed module regardless of initialization order
        out.append("        exportJdkInternalMisc();\n");
        out.append("        try {\n");
        out.append("            Class<?> jdkUnsafe = Class.forName(\"jdk.internal.misc.Unsafe\", false, null);\n");
        out.append("            MethodHandles.Lookup lookup = implLookup();\n");
        out.append("            if (lookup == null) throw new IllegalStateException(\"IMPL_LOOKUP unavailable\");\n");
        out.append("            U = (jdk.internal.misc.Unsafe) lookup.findStatic(jdkUnsafe, \"getUnsafe\",\n");
        out.append("                    MethodType.methodType(jdkUnsafe)).invokeWithArguments();\n");
        for (Field constant : constants) {
            out.append("            ").append(constant.getName()).append(" = (")
                    .append(typeName(constant.getType())).append(") lookup.findStaticGetter(jdkUnsafe, \"")
                    .append(constant.getName()).append("\", ").append(constant.getType().getName())
                    .append(".class).invokeWithArguments();\n");
        }
        out.append("            PAGE_SIZE = U.pageSize();\n");
        out.append("        } catch (Throwable t) {\n");
        out.append("            throw new ExceptionInInitializerError(t);\n");
        out.append("        }\n");
        out.append("    }\n\n");
        out.append("    private static void exportJdkInternalMisc() {\n");
        out.append("        MethodHandles.Lookup lookup = implLookup();\n");
        out.append("        if (lookup == null) return;\n");
        out.append("        try {\n");
        out.append("            MethodHandle addExports = lookup.findVirtual(Module.class, \"implAddExports\",\n");
        out.append("                    MethodType.methodType(void.class, String.class, Module.class));\n");
        out.append("            addExports.invoke(Object.class.getModule(), \"jdk.internal.misc\", Unsafe.class.getModule());\n");
        out.append("        } catch (Throwable ignored) {\n");
        out.append("        }\n");
        out.append("    }\n\n");
        out.append("    private static MethodHandles.Lookup implLookup() {\n");
        out.append("        try {\n");
        out.append("            Class<?> sunUnsafeClass = Class.forName(\"sun.misc.Unsafe\");\n");
        out.append("            Field theUnsafe = sunUnsafeClass.getDeclaredField(\"theUnsafe\");\n");
        out.append("            theUnsafe.setAccessible(true);\n");
        out.append("            Object sunUnsafe = theUnsafe.get(null);\n");
        out.append("            Field implField = MethodHandles.Lookup.class.getDeclaredField(\"IMPL_LOOKUP\");\n");
        out.append("            Object base = sunUnsafeClass.getMethod(\"staticFieldBase\", Field.class).invoke(sunUnsafe, implField);\n");
        out.append("            long offset = (long) sunUnsafeClass.getMethod(\"staticFieldOffset\", Field.class).invoke(sunUnsafe, implField);\n");
        out.append("            return (MethodHandles.Lookup) sunUnsafeClass.getMethod(\"getObject\", Object.class, long.class)\n");
        out.append("                    .invoke(sunUnsafe, base, offset);\n");
        out.append("        } catch (Throwable ignored) {\n");
        out.append("            return null;\n");
        out.append("        }\n");
        out.append("    }\n\n");
        out.append("    private Unsafe() {\n");
        out.append("    }\n");
        for (Method method : methods) {
            out.append('\n');
            appendMethod(out, method);
        }
        out.append("}\n");
        return out.toString();
    }

    private static boolean isIncludedConstant(Field field) {
        int modifiers = field.getModifiers();
        return Modifier.isPublic(modifiers)
                && Modifier.isStatic(modifiers)
                && Modifier.isFinal(modifiers)
                && !field.isSynthetic()
                && field.getType().isPrimitive();
    }

    private static boolean isIncluded(Method method) {
        int modifiers = method.getModifiers();
        if (!Modifier.isPublic(modifiers) || Modifier.isStatic(modifiers)) {
            return false;
        }
        if (method.isSynthetic() || method.isBridge()) {
            return false;
        }
        if (method.getDeclaringClass() == Object.class) {
            return false;
        }
        String name = method.getName();
        if ("getReference".equals(name) || "putReference".equals(name)) {
            return false;
        }
        for (Annotation annotation : method.getDeclaredAnnotations()) {
            if (annotation.annotationType().getName().endsWith(".CallerSensitive")) {
                return false;
            }
        }
        Deprecated deprecated = method.getAnnotation(Deprecated.class);
        if (deprecated != null && deprecated.forRemoval()) {
            return false;
        }
        if (!isAllowedType(method.getReturnType())) {
            return false;
        }
        for (Class<?> parameter : method.getParameterTypes()) {
            if (!isAllowedType(parameter)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isAllowedType(Class<?> type) {
        if (type.isPrimitive()) {
            return true;
        }
        if (type.isArray()) {
            return isAllowedType(type.getComponentType());
        }
        return type == Object.class
                || type == Class.class
                || type == Field.class
                || type == String.class;
    }

    private static String signatureKey(Method method) {
        StringBuilder key = new StringBuilder(method.getName()).append('(');
        for (Class<?> parameter : method.getParameterTypes()) {
            key.append(parameter.getName()).append(';');
        }
        key.append(')');
        return key.toString();
    }

    private static void appendMethod(StringBuilder out, Method method) {
        Class<?>[] parameters = method.getParameterTypes();
        Class<?>[] exceptions = method.getExceptionTypes();
        out.append("    /**\n");
        out.append("     * Delegates to {@code ").append(UNSAFE_CLASS).append('#')
                .append(method.getName()).append("}.\n");
        if (parameters.length > 0) {
            out.append("     *\n");
            for (int i = 0; i < parameters.length; i++) {
                out.append("     * @param p").append(i).append(" parameter ").append(i)
                        .append(" forwarded to {@code ").append(method.getName()).append("}\n");
            }
        }
        if (method.getReturnType() != void.class) {
            out.append("     *\n");
            out.append("     * @return the value returned by {@code ").append(method.getName()).append("}\n");
        }
        if (exceptions.length > 0) {
            out.append("     *\n");
            for (Class<?> exception : exceptions) {
                out.append("     * @throws ").append(typeName(exception))
                        .append(" if thrown by {@code ").append(method.getName()).append("}\n");
            }
        }
        out.append("     */\n");
        out.append("    @ForceInline\n");
        out.append("    public static ");
        out.append(typeName(method.getReturnType()));
        out.append(' ');
        out.append(method.getName());
        out.append('(');
        for (int i = 0; i < parameters.length; i++) {
            if (i > 0) {
                out.append(", ");
            }
            out.append(typeName(parameters[i])).append(" p").append(i);
        }
        out.append(')');
        if (exceptions.length > 0) {
            out.append(" throws ");
            for (int i = 0; i < exceptions.length; i++) {
                if (i > 0) {
                    out.append(", ");
                }
                out.append(typeName(exceptions[i]));
            }
        }
        out.append(" {\n");
        out.append("        ");
        if (method.getReturnType() != void.class) {
            out.append("return ");
        }
        out.append("U.").append(method.getName()).append('(');
        for (int i = 0; i < parameters.length; i++) {
            if (i > 0) {
                out.append(", ");
            }
            out.append('p').append(i);
        }
        out.append(");\n");
        out.append("    }\n");
    }

    private static String typeName(Class<?> type) {
        if (type.isArray()) {
            return typeName(type.getComponentType()) + "[]";
        }
        if (type == Object.class) {
            return "Object";
        }
        if (type == Class.class) {
            return "Class<?>";
        }
        if (type == String.class) {
            return "String";
        }
        if (type == Field.class) {
            return "Field";
        }
        return type.getName();
    }
}
