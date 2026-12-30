package intrinsic.opt;

import intrinsic.Intrinsic;
import intrinsic.opt.pass.MonomorphizePass;
import intrinsic.opt.pass.ScalarReplacePass;
import intrinsic.vm.HotSpotMetaspace;
import java.io.InputStream;
import java.lang.classfile.BootstrapMethodEntry;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeElement;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ConstantDynamicEntry;
import java.lang.classfile.constantpool.LoadableConstantEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.MethodHandleEntry;
import java.lang.classfile.instruction.ConstantInstruction.LoadConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Runs registered bytecode passes over a method and installs the rewritten version.
 */
public final class BytecodePatcher {
    private static final List<BytecodePass> PASSES = new CopyOnWriteArrayList<>();

    static {
        registerPass(new MonomorphizePass());
        registerPass(new ScalarReplacePass());
    }

    private BytecodePatcher() {
    }

    /**
     * Registers a pass so it can be considered during method optimization.
     */
    public static void registerPass(BytecodePass pass) {
        if (pass != null) {
            PASSES.add(pass);
        }
    }

    /**
     * Returns whether any registered pass applies to the given method.
     */
    public static boolean hasApplicablePass(Method method) {
        if (method == null || !java.lang.reflect.Modifier.isStatic(method.getModifiers())) {
            return false;
        }
        Class<?> owner = method.getDeclaringClass();
        for (BytecodePass pass : PASSES) {
            try {
                if (pass.appliesTo(owner, method)) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /**
     * Applies all matching passes to a method and redirects the original method to the rewritten copy.
     */
    public static void optimizeMethod(Class<?> owner, Method method) {
        if (owner == null || method == null || !java.lang.reflect.Modifier.isStatic(method.getModifiers())
                || java.lang.reflect.Modifier.isSynchronized(method.getModifiers())) {
            return;
        }
        try {
            byte[] current = classBytes(owner);
            if (current == null) {
                return;
            }

            boolean changed = false;
            for (BytecodePass pass : PASSES) {
                try {
                    if (!pass.appliesTo(owner, method)) {
                        continue;
                    }
                    Optional<byte[]> transformed = pass.transform(owner, current, method);
                    if (transformed.isPresent()) {
                        current = transformed.get();
                        changed = true;
                    }
                } catch (Throwable t) {
                    System.err.println("[Intrinsic] Bytecode pass failed for " + method + ": " + t);
                }
            }

            if (!changed) {
                return;
            }

            if (accessesOwnerPrivateMember(owner, current, method)) {
                return;
            }

            byte[] stripped = stripClassInitializer(current);
            Class.forName(owner.getName(), true, owner.getClassLoader());

            MethodHandles.Lookup specializedLookup = Intrinsic.definePrivilegedHiddenClass(owner, stripped);
            if (specializedLookup == null) {
                return;
            }

            Class<?> specializedClass = specializedLookup.lookupClass();
            Method specialized = specializedClass.getDeclaredMethod(method.getName(), method.getParameterTypes());
            try {
                HotSpotMetaspace.setForceInline(specialized, true);
            } catch (IllegalStateException ignored) {
                // MethodFlags may be unavailable on some JVMs, still redirect
            }
            HotSpotMetaspace.redirectMethod(method, specialized);
        } catch (Throwable t) {
            System.err.println("[Intrinsic] Bytecode patch failed for " + method + ": " + t);
        }
    }

    private static byte[] stripClassInitializer(byte[] classBytes) {
        ClassModel cm = ClassFile.of().parse(classBytes);
        return ClassFile.of().transformClass(cm, ClassTransform.dropping(
                el -> el instanceof MethodModel mm && "<clinit>".equals(mm.methodName().stringValue())));
    }

    private static boolean accessesOwnerPrivateMember(Class<?> owner, byte[] classBytes, Method method) {
        ClassModel cm = ClassFile.of().parse(classBytes);
        String ownerInternal = owner.getName().replace('.', '/');
        Map<String, Set<String>> privateFieldsByOwner = new HashMap<>();
        Map<String, Set<String>> privateMethodsByOwner = new HashMap<>();
        for (FieldModel fm : cm.fields()) {
            if (fm.flags().has(AccessFlag.PRIVATE)) {
                privateFieldsByOwner.computeIfAbsent(ownerInternal, _ -> new HashSet<>())
                        .add(fm.fieldName().stringValue() + ":" + fm.fieldType().stringValue());
            }
        }
        for (MethodModel mm : cm.methods()) {
            if (mm.flags().has(AccessFlag.PRIVATE)) {
                privateMethodsByOwner.computeIfAbsent(ownerInternal, _ -> new HashSet<>())
                        .add(mm.methodName().stringValue() + mm.methodType().stringValue());
            }
        }
        Class<?>[] nestMembers;
        try {
            nestMembers = owner.getNestMembers();
        } catch (Throwable ignored) {
            nestMembers = new Class<?>[]{owner};
        }
        for (Class<?> mate : nestMembers) {
            if (mate == null || mate == owner) {
                continue;
            }
            String mateInternal = mate.getName().replace('.', '/');
            try {
                for (Field f : mate.getDeclaredFields()) {
                    if (Modifier.isPrivate(f.getModifiers())) {
                        privateFieldsByOwner.computeIfAbsent(mateInternal, _ -> new HashSet<>())
                                .add(f.getName() + ":" + f.getType().descriptorString());
                    }
                }
                for (Method m : mate.getDeclaredMethods()) {
                    if (Modifier.isPrivate(m.getModifiers())) {
                        String desc = java.lang.invoke.MethodType
                                .methodType(m.getReturnType(), m.getParameterTypes())
                                .toMethodDescriptorString();
                        privateMethodsByOwner.computeIfAbsent(mateInternal, _ -> new HashSet<>())
                                .add(m.getName() + desc);
                    }
                }
                for (Constructor<?> c : mate.getDeclaredConstructors()) {
                    if (Modifier.isPrivate(c.getModifiers())) {
                        String desc = java.lang.invoke.MethodType
                                .methodType(void.class, c.getParameterTypes())
                                .toMethodDescriptorString();
                        privateMethodsByOwner.computeIfAbsent(mateInternal, _ -> new HashSet<>())
                                .add("<init>" + desc);
                    }
                }
            } catch (LinkageError | SecurityException ignored) {
                // Fail closed when nestmate metadata cannot be inspected
                return true;
            }
        }
        if (privateFieldsByOwner.isEmpty() && privateMethodsByOwner.isEmpty()) {
            return false;
        }
        String targetDesc = java.lang.invoke.MethodType.methodType(method.getReturnType(), method.getParameterTypes()).toMethodDescriptorString();
        for (MethodModel mm : cm.methods()) {
            if (!mm.methodName().stringValue().equals(method.getName()) || !mm.methodType().stringValue().equals(targetDesc)) {
                continue;
            }
            var codeOpt = mm.code();
            if (codeOpt.isEmpty()) {
                return false;
            }
            Set<LoadableConstantEntry> visitedConstants = Collections.newSetFromMap(new IdentityHashMap<>());
            for (CodeElement el : codeOpt.get()) {
                if (el instanceof FieldInstruction fi) {
                    Set<String> fields = privateFieldsByOwner.get(fi.owner().asInternalName());
                    String key = fi.name().stringValue() + ":" + fi.type().stringValue();
                    if (fields != null && fields.contains(key)) {
                        return true;
                    }
                } else if (el instanceof InvokeInstruction ii) {
                    Set<String> methods = privateMethodsByOwner.get(ii.owner().asInternalName());
                    String key = ii.name().stringValue() + ii.type().stringValue();
                    if (methods != null && methods.contains(key)) {
                        return true;
                    }
                } else if (el instanceof InvokeDynamicInstruction idi) {
                    BootstrapMethodEntry bsm = idi.invokedynamic().bootstrap();
                    if (referencesOwnerPrivateMember(bsm.bootstrapMethod(), privateFieldsByOwner, privateMethodsByOwner, visitedConstants)) {
                        return true;
                    }
                    for (LoadableConstantEntry arg : bsm.arguments()) {
                        if (referencesOwnerPrivateMember(arg, privateFieldsByOwner, privateMethodsByOwner, visitedConstants)) {
                            return true;
                        }
                    }
                } else if (el instanceof LoadConstantInstruction lci) {
                    if (referencesOwnerPrivateMember(lci.constantEntry(), privateFieldsByOwner, privateMethodsByOwner, visitedConstants)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean referencesOwnerPrivateMember(
            LoadableConstantEntry entry,
            Map<String, Set<String>> privateFieldsByOwner,
            Map<String, Set<String>> privateMethodsByOwner,
            Set<LoadableConstantEntry> visited) {
        if (entry == null || !visited.add(entry)) {
            return false;
        }
        if (entry instanceof MethodHandleEntry mh) {
            MemberRefEntry ref = mh.reference();
            String refOwner = ref.owner().asInternalName();
            Set<String> fields = privateFieldsByOwner.get(refOwner);
            Set<String> methods = privateMethodsByOwner.get(refOwner);
            String fieldKey = ref.name().stringValue() + ":" + ref.type().stringValue();
            String methodKey = ref.name().stringValue() + ref.type().stringValue();
            return (fields != null && fields.contains(fieldKey)) || (methods != null && methods.contains(methodKey));
        }
        if (entry instanceof ConstantDynamicEntry condy) {
            BootstrapMethodEntry bsm = condy.bootstrap();
            if (referencesOwnerPrivateMember(bsm.bootstrapMethod(), privateFieldsByOwner, privateMethodsByOwner, visited)) {
                return true;
            }
            for (LoadableConstantEntry arg : bsm.arguments()) {
                if (referencesOwnerPrivateMember(arg, privateFieldsByOwner, privateMethodsByOwner, visited)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static byte[] classBytes(Class<?> owner) {
        String resource = "/" + owner.getName().replace('.', '/') + ".class";
        try (InputStream in = owner.getResourceAsStream(resource)) {
            if (in == null) {
                return null;
            }
            return in.readAllBytes();
        } catch (Throwable t) {
            return null;
        }
    }
}
