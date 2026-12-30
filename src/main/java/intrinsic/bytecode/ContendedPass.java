package intrinsic.bytecode;

import intrinsic.annotation.Contended;
import intrinsic.vm.HotSpotMetaspace;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.attribute.RuntimeInvisibleAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class ContendedPass {
    private static final String CONTENDED_DESC = "L" + Contended.class.getName().replace('.', '/') + ";";
    private static final String JDK_CONTENDED_DESC = "Ljdk/internal/vm/annotation/Contended;";
    private static final ClassDesc JDK_CONTENDED_CD = ClassDesc.ofInternalName("jdk/internal/vm/annotation/Contended");
    private static final int PADDING_LONGS = 16; // 128 bytes

    private ContendedPass() {
    }

    public static boolean needsPadding(byte[] classBytes) {
        if (classBytes == null) {
            return false;
        }
        try {
            ClassModel model = ClassFile.of().parse(classBytes);
            if (hasContendedAnnotation(model)) {
                return true;
            }
            for (FieldModel field : model.fields()) {
                if (hasContendedAnnotation(field)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    public static Optional<byte[]> transform(byte[] classBytes) {
        if (classBytes == null) {
            return Optional.empty();
        }
        try {
            ClassModel model = ClassFile.of().parse(classBytes);
            boolean classContended = hasContendedAnnotation(model);

            List<FieldModel> instanceFields = new ArrayList<>();
            List<FieldModel> staticFields = new ArrayList<>();
            List<FieldModel> contendedInstanceFields = new ArrayList<>();
            List<FieldModel> contendedStaticFields = new ArrayList<>();
            for (FieldModel field : model.fields()) {
                if (field.flags().has(AccessFlag.STATIC)) {
                    staticFields.add(field);
                    if (hasContendedAnnotation(field)) {
                        contendedStaticFields.add(field);
                    }
                } else {
                    instanceFields.add(field);
                    if (hasContendedAnnotation(field)) {
                        contendedInstanceFields.add(field);
                    }
                }
            }

            if (!classContended && contendedInstanceFields.isEmpty() && contendedStaticFields.isEmpty()) {
                return Optional.empty();
            }

            HotSpotMetaspace.unlockContended();
            boolean unlocked = HotSpotMetaspace.isContendedUnlocked();
            boolean canPad = !model.findAttribute(Attributes.record()).isPresent()
                    && !model.flags().has(AccessFlag.INTERFACE);
            if (!unlocked && !canPad) {
                // HotSpot ignores @Contended when RestrictContended is locked and records/interfaces cannot receive synthetic padding fields.
                return Optional.empty();
            }
            boolean needsPadding = !unlocked && canPad && (classContended || !contendedInstanceFields.isEmpty());

            if (!needsPadding) {
                return rewriteContendedAnnotations(model);
            }

            return rewriteContendedAnnotationsWithPadding(model, classContended, instanceFields, staticFields);
        } catch (Throwable t) {
            return Optional.empty();
        }
    }

    private static Optional<byte[]> rewriteContendedAnnotationsWithPadding(
            ClassModel model,
            boolean classContended,
            List<FieldModel> instanceFields,
            List<FieldModel> staticFields) {
        boolean[] anyChanged = {true}; // padding is always applied in this path
        byte[] out = ClassFile.of().build(model.thisClass().asSymbol(), clb -> {
            List<java.lang.classfile.Attribute<?>> classAttrs = model.attributes();
            boolean[] classHasJdk = {hasJdkContendedAnnotation(classAttrs)};
            List<Annotation> classPromoted = new ArrayList<>();
            List<Annotation> classMergedVisible = null;
            boolean classSawVisible = false;
            for (var attr : classAttrs) {
                if (attr instanceof RuntimeVisibleAnnotationsAttribute) {
                    classSawVisible = true;
                    break;
                }
            }
            for (ClassElement ce : model) {
                if (ce instanceof FieldModel) {
                    continue;
                }
                if (ce instanceof RuntimeInvisibleAnnotationsAttribute riaa) {
                    RuntimeInvisibleAnnotationsAttribute rewritten = rewriteRuntimeInvisible(riaa, classHasJdk, classPromoted);
                    if (rewritten != riaa) {
                        anyChanged[0] = true;
                    }
                    if (rewritten != null) {
                        clb.with(rewritten);
                    }
                } else if (ce instanceof RuntimeVisibleAnnotationsAttribute rvaa) {
                    RuntimeVisibleAnnotationsAttribute rewritten = rewriteRuntimeVisible(rvaa, classHasJdk);
                    if (rewritten != rvaa) {
                        anyChanged[0] = true;
                    }
                    if (rewritten != null) {
                        if (classMergedVisible == null) {
                            classMergedVisible = new ArrayList<>();
                        }
                        classMergedVisible.addAll(rewritten.annotations());
                    }
                } else {
                    clb.with(ce);
                }
            }
            if (!classPromoted.isEmpty()) {
                if (classMergedVisible == null) {
                    classMergedVisible = new ArrayList<>();
                }
                classMergedVisible.addAll(classPromoted);
                anyChanged[0] = true;
            }
            if (classMergedVisible != null && !classMergedVisible.isEmpty()) {
                clb.with(RuntimeVisibleAnnotationsAttribute.of(classMergedVisible));
            } else if (classSawVisible) {
                anyChanged[0] = true;
            }

            // Keep static fields (rewrite annotations)
            for (FieldModel sf : staticFields) {
                copyFieldWithRewrittenAnnotations(clb, sf, anyChanged);
            }

            if (classContended) {
                emitPaddingFields(clb, "$intrinsic$prePad", PADDING_LONGS);
                for (FieldModel f : instanceFields) {
                    copyFieldWithRewrittenAnnotations(clb, f, anyChanged);
                }
                emitPaddingFields(clb, "$intrinsic$postPad", PADDING_LONGS);
            } else {
                Map<String, List<FieldModel>> groups = new LinkedHashMap<>();
                List<FieldModel> nonContended = new ArrayList<>();
                for (FieldModel f : instanceFields) {
                    String group = contendedGroup(f);
                    if (group == null) {
                        nonContended.add(f);
                    } else {
                        groups.computeIfAbsent(group, k -> new ArrayList<>()).add(f);
                    }
                }

                for (FieldModel f : nonContended) {
                    copyFieldWithRewrittenAnnotations(clb, f, anyChanged);
                }

                java.util.Set<String> usedSuffixes = new java.util.HashSet<>();
                int gi = 0;
                for (Map.Entry<String, List<FieldModel>> e : groups.entrySet()) {
                    int id = gi++;
                    String base = sanitizeSuffix(e.getKey(), id);
                    String suffix = base;
                    int disambig = id;
                    while (!usedSuffixes.add(suffix)) {
                        suffix = base + "$" + (disambig++);
                    }
                    emitPaddingFields(clb, "$intrinsic$prePad$" + suffix + "$", PADDING_LONGS);
                    for (FieldModel f : e.getValue()) {
                        copyFieldWithRewrittenAnnotations(clb, f, anyChanged);
                    }
                    emitPaddingFields(clb, "$intrinsic$postPad$" + suffix + "$", PADDING_LONGS);
                }
            }
        });
        return anyChanged[0] ? Optional.of(out) : Optional.empty();
    }

    private static void copyFieldWithRewrittenAnnotations(java.lang.classfile.ClassBuilder clb, FieldModel field, boolean[] anyChanged) {
        clb.withField(field.fieldName().stringValue(), field.fieldTypeSymbol(), fb -> {
            fb.withFlags(field.flags().flagsMask());
            List<java.lang.classfile.Attribute<?>> fieldAttrs = field.attributes();
            boolean[] fieldHasJdk = {hasJdkContendedAnnotation(fieldAttrs)};
            List<Annotation> fieldPromoted = new ArrayList<>();
            boolean sawFieldVis = false;
            for (var attr : fieldAttrs) {
                if (attr instanceof RuntimeVisibleAnnotationsAttribute) {
                    sawFieldVis = true;
                    break;
                }
            }
            final boolean fieldSawVisible = sawFieldVis;
            List<Annotation> mergedVisible = null;
            for (var attr : fieldAttrs) {
                if (attr instanceof RuntimeInvisibleAnnotationsAttribute riaa) {
                    RuntimeInvisibleAnnotationsAttribute rewritten = rewriteRuntimeInvisible(riaa, fieldHasJdk, fieldPromoted);
                    if (rewritten != riaa) {
                        anyChanged[0] = true;
                    }
                    if (rewritten != null) {
                        fb.with(rewritten);
                    }
                } else if (attr instanceof RuntimeVisibleAnnotationsAttribute rvaa) {
                    RuntimeVisibleAnnotationsAttribute rewritten = rewriteRuntimeVisible(rvaa, fieldHasJdk);
                    if (rewritten != rvaa) {
                        anyChanged[0] = true;
                    }
                    if (rewritten != null) {
                        if (mergedVisible == null) {
                            mergedVisible = new ArrayList<>();
                        }
                        mergedVisible.addAll(rewritten.annotations());
                    }
                } else if (attr instanceof java.lang.classfile.FieldElement fe) {
                    fb.with(fe);
                }
            }
            if (!fieldPromoted.isEmpty()) {
                if (mergedVisible == null) {
                    mergedVisible = new ArrayList<>();
                }
                mergedVisible.addAll(fieldPromoted);
                anyChanged[0] = true;
            }
            if (mergedVisible != null && !mergedVisible.isEmpty()) {
                fb.with(RuntimeVisibleAnnotationsAttribute.of(mergedVisible));
            } else if (fieldSawVisible) {
                anyChanged[0] = true;
            }
        });
    }

    private static void emitPaddingFields(java.lang.classfile.ClassBuilder clb, String prefix, int count) {
        for (int i = 0; i < count; i++) {
            String name = prefix + i;
            clb.withField(name, ConstantDescs.CD_long, fb -> {
                fb.withFlags(AccessFlag.PRIVATE, AccessFlag.TRANSIENT, AccessFlag.SYNTHETIC);
            });
        }
    }

    private static void copyField(java.lang.classfile.ClassBuilder clb, FieldModel field) {
        clb.withField(field.fieldName().stringValue(), field.fieldTypeSymbol(), fb -> {
            fb.withFlags(field.flags().flagsMask());
            for (var attr : field.attributes()) {
                if (attr instanceof java.lang.classfile.FieldElement fe) {
                    fb.with(fe);
                }
            }
        });
    }

    private static Optional<byte[]> rewriteContendedAnnotations(ClassModel model) {
        boolean[] anyChanged = {false};
        byte[] out = ClassFile.of().build(model.thisClass().asSymbol(), clb -> {
            List<java.lang.classfile.Attribute<?>> classAttrs = model.attributes();
            boolean[] classHasJdk = {hasJdkContendedAnnotation(classAttrs)};
            List<Annotation> classPromoted = new ArrayList<>();
            List<Annotation> classMergedVisible = null;
            boolean classSawVisible = false;
            for (var attr : classAttrs) {
                if (attr instanceof RuntimeVisibleAnnotationsAttribute) {
                    classSawVisible = true;
                    break;
                }
            }
            for (ClassElement ce : model) {
                if (ce instanceof FieldModel field) {
                    List<java.lang.classfile.Attribute<?>> fieldAttrs = field.attributes();
                    boolean[] fieldHasJdk = {hasJdkContendedAnnotation(fieldAttrs)};
                    List<Annotation> fieldPromoted = new ArrayList<>();
                    boolean sawFieldVis = false;
                    for (var attr : fieldAttrs) {
                        if (attr instanceof RuntimeVisibleAnnotationsAttribute) {
                            sawFieldVis = true;
                            break;
                        }
                    }
                    final boolean fieldSawVisible = sawFieldVis;
                    clb.withField(field.fieldName().stringValue(), field.fieldTypeSymbol(), fb -> {
                        fb.withFlags(field.flags().flagsMask());
                        List<Annotation> mergedVisible = null;
                        for (var attr : fieldAttrs) {
                            if (attr instanceof RuntimeInvisibleAnnotationsAttribute riaa) {
                                RuntimeInvisibleAnnotationsAttribute rewritten = rewriteRuntimeInvisible(riaa, fieldHasJdk, fieldPromoted);
                                if (rewritten != riaa) {
                                    anyChanged[0] = true;
                                }
                                if (rewritten != null) {
                                    fb.with(rewritten);
                                }
                            } else if (attr instanceof RuntimeVisibleAnnotationsAttribute rvaa) {
                                RuntimeVisibleAnnotationsAttribute rewritten = rewriteRuntimeVisible(rvaa, fieldHasJdk);
                                if (rewritten != rvaa) {
                                    anyChanged[0] = true;
                                }
                                if (rewritten != null) {
                                    if (mergedVisible == null) {
                                        mergedVisible = new ArrayList<>();
                                    }
                                    mergedVisible.addAll(rewritten.annotations());
                                }
                            } else if (attr instanceof java.lang.classfile.FieldElement fe) {
                                fb.with(fe);
                            }
                        }
                        if (!fieldPromoted.isEmpty()) {
                            if (mergedVisible == null) {
                                mergedVisible = new ArrayList<>();
                            }
                            mergedVisible.addAll(fieldPromoted);
                            anyChanged[0] = true;
                        }
                        if (mergedVisible != null && !mergedVisible.isEmpty()) {
                            fb.with(RuntimeVisibleAnnotationsAttribute.of(mergedVisible));
                        } else if (fieldSawVisible) {
                            anyChanged[0] = true;
                        }
                    });
                } else if (ce instanceof RuntimeInvisibleAnnotationsAttribute riaa) {
                    RuntimeInvisibleAnnotationsAttribute rewritten = rewriteRuntimeInvisible(riaa, classHasJdk, classPromoted);
                    if (rewritten != riaa) {
                        anyChanged[0] = true;
                    }
                    if (rewritten != null) {
                        clb.with(rewritten);
                    }
                } else if (ce instanceof RuntimeVisibleAnnotationsAttribute rvaa) {
                    RuntimeVisibleAnnotationsAttribute rewritten = rewriteRuntimeVisible(rvaa, classHasJdk);
                    if (rewritten != rvaa) {
                        anyChanged[0] = true;
                    }
                    if (rewritten != null) {
                        if (classMergedVisible == null) {
                            classMergedVisible = new ArrayList<>();
                        }
                        classMergedVisible.addAll(rewritten.annotations());
                    }
                } else {
                    clb.with(ce);
                }
            }
            if (!classPromoted.isEmpty()) {
                if (classMergedVisible == null) {
                    classMergedVisible = new ArrayList<>();
                }
                classMergedVisible.addAll(classPromoted);
                anyChanged[0] = true;
            }
            if (classMergedVisible != null && !classMergedVisible.isEmpty()) {
                clb.with(RuntimeVisibleAnnotationsAttribute.of(classMergedVisible));
            } else if (classSawVisible) {
                anyChanged[0] = true;
            }
        });
        return anyChanged[0] ? Optional.of(out) : Optional.empty();
    }

    private static boolean hasJdkContendedAnnotation(List<java.lang.classfile.Attribute<?>> attributes) {
        for (var attr : attributes) {
            if (attr instanceof RuntimeVisibleAnnotationsAttribute rvaa) {
                for (Annotation ann : rvaa.annotations()) {
                    if (JDK_CONTENDED_DESC.equals(ann.classSymbol().descriptorString())) {
                        return true;
                    }
                }
            } else if (attr instanceof RuntimeInvisibleAnnotationsAttribute riaa) {
                for (Annotation ann : riaa.annotations()) {
                    if (JDK_CONTENDED_DESC.equals(ann.classSymbol().descriptorString())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static RuntimeVisibleAnnotationsAttribute rewriteRuntimeVisible(RuntimeVisibleAnnotationsAttribute attr, boolean[] hasJdk) {
        boolean changed = false;
        List<Annotation> out = new ArrayList<>(attr.annotations().size());
        for (Annotation ann : attr.annotations()) {
            String desc = ann.classSymbol().descriptorString();
            if (CONTENDED_DESC.equals(desc)) {
                if (!hasJdk[0]) {
                    out.add(Annotation.of(JDK_CONTENDED_CD, ann.elements()));
                    hasJdk[0] = true;
                }
                changed = true;
            } else {
                out.add(ann);
            }
        }
        if (!changed) {
            return attr;
        }
        return out.isEmpty() ? null : RuntimeVisibleAnnotationsAttribute.of(out);
    }

    private static RuntimeInvisibleAnnotationsAttribute rewriteRuntimeInvisible(RuntimeInvisibleAnnotationsAttribute attr,
                                                                                boolean[] hasJdk,
                                                                                List<Annotation> promotedVisible) {
        boolean changed = false;
        List<Annotation> out = new ArrayList<>(attr.annotations().size());
        for (Annotation ann : attr.annotations()) {
            String desc = ann.classSymbol().descriptorString();
            if (CONTENDED_DESC.equals(desc)) {
                if (!hasJdk[0]) {
                    promotedVisible.add(Annotation.of(JDK_CONTENDED_CD, ann.elements()));
                    hasJdk[0] = true;
                }
                changed = true;
            } else {
                out.add(ann);
            }
        }
        if (!changed) {
            return attr;
        }
        return out.isEmpty() ? null : RuntimeInvisibleAnnotationsAttribute.of(out);
    }

    private static boolean hasContendedAnnotation(List<Annotation> annotations) {
        for (Annotation ann : annotations) {
            String desc = ann.classSymbol().descriptorString();
            if (CONTENDED_DESC.equals(desc) || JDK_CONTENDED_DESC.equals(desc)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasContendedAnnotation(ClassModel model) {
        for (RuntimeVisibleAnnotationsAttribute attr : model.findAttributes(Attributes.runtimeVisibleAnnotations())) {
            if (hasContendedAnnotation(attr.annotations())) {
                return true;
            }
        }
        for (RuntimeInvisibleAnnotationsAttribute attr : model.findAttributes(Attributes.runtimeInvisibleAnnotations())) {
            if (hasContendedAnnotation(attr.annotations())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasContendedAnnotation(FieldModel field) {
        for (RuntimeVisibleAnnotationsAttribute attr : field.findAttributes(Attributes.runtimeVisibleAnnotations())) {
            if (hasContendedAnnotation(attr.annotations())) {
                return true;
            }
        }
        for (RuntimeInvisibleAnnotationsAttribute attr : field.findAttributes(Attributes.runtimeInvisibleAnnotations())) {
            if (hasContendedAnnotation(attr.annotations())) {
                return true;
            }
        }
        return false;
    }

    private static String contendedGroup(FieldModel field) {
        for (RuntimeVisibleAnnotationsAttribute attr : field.findAttributes(Attributes.runtimeVisibleAnnotations())) {
            String group = contendedGroup(field, attr.annotations());
            if (group != null) {
                return group;
            }
        }
        for (RuntimeInvisibleAnnotationsAttribute attr : field.findAttributes(Attributes.runtimeInvisibleAnnotations())) {
            String group = contendedGroup(field, attr.annotations());
            if (group != null) {
                return group;
            }
        }
        return null;
    }

    private static String contendedGroup(FieldModel field, List<Annotation> annotations) {
        for (Annotation ann : annotations) {
            String desc = ann.classSymbol().descriptorString();
            if (!CONTENDED_DESC.equals(desc) && !JDK_CONTENDED_DESC.equals(desc)) {
                continue;
            }
            String value = "";
            for (AnnotationElement el : ann.elements()) {
                if ("value".equals(el.name().stringValue())) {
                    AnnotationValue av = el.value();
                    if (av instanceof AnnotationValue.OfString s) {
                        value = s.stringValue();
                    }
                }
            }
            if (value == null || value.isEmpty()) {
                // ungrouped contended field: unique group key that cannot collide with named groups
                return "U:" + field.fieldName().stringValue();
            }
            return "G:" + value;
        }
        return null;
    }

    private static String sanitizeSuffix(String group, int index) {
        if (group == null || group.isEmpty()) {
            return "g" + index;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < group.length(); i++) {
            char c = group.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        if (sb.length() == 0) {
            sb.append("g").append(index);
        }
        return sb.toString();
    }
}
