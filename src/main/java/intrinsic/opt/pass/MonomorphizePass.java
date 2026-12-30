/*
 * Copyright (C) 2026 ExodusCoder9
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License version 3
 * as published by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * -------------------------------------------------------------------------
 * Parts of this file are based on LLVM's code.
 *
 * The guarded devirtualization, uniform constant return folding and
 * trivial no-op target folding logic comes from
 * llvm/lib/Transforms/IPO/WholeProgramDevirt.cpp.
 *
 * The same-receiver call chain threading idea is inspired by
 * llvm/lib/Transforms/Scalar/JumpThreading.cpp.
 *
 * Part of the LLVM Project, under the Apache License v2.0 with LLVM Exceptions.
 * See https://llvm.org/LICENSE.txt for license information.
 * SPDX-License-Identifier: Apache-2.0 WITH LLVM-exception
 */

package intrinsic.opt.pass;

import intrinsic.annotation.Calls;
import intrinsic.annotation.Monomorphize;
import intrinsic.annotation.TypeHint;
import intrinsic.opt.BytecodePass;
import intrinsic.vm.HotSpotMetaspace;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.IncrementInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.NewMultiArrayInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.*;

public final class MonomorphizePass implements BytecodePass {

    private static final ClassDesc CD_OBJECT = ClassDesc.of("java.lang.Object");
    private static final ClassDesc CD_CLASS = ClassDesc.of("java.lang.Class");

    @Override
    public boolean appliesTo(Class<?> owner, Method method) {
        return method.getAnnotation(Monomorphize.class) != null && Modifier.isStatic(method.getModifiers());
    }

    @Override
    public Optional<byte[]> transform(Class<?> owner, byte[] classBytes, Method method) {
        Monomorphize mono = method.getAnnotation(Monomorphize.class);
        if (mono == null || !Modifier.isStatic(method.getModifiers())) {
            return Optional.empty();
        }

        ClassModel model = ClassFile.of().parse(classBytes);
        List<CallSitePlan> plans = analyze(owner, method, model, mono);
        if (plans.isEmpty()) {
            return Optional.empty();
        }

        byte[] transformed = transformClassBytes(model, method, plans);
        if (mono.forceInlineTargets()) {
            forceInlineTargets(plans);
        }

        return Optional.of(transformed);
    }

    private static void forceInlineTargets(List<CallSitePlan> plans) {
        for (CallSitePlan plan : plans) {
            for (TargetPlan target : plan.targets) {
                if (!(target.action instanceof TargetAction.DirectInvoke)) {
                    continue;
                }
                try {
                    Method impl = resolveImplMethod(target.targetClass, plan.invoke.name().stringValue(), plan.invoke.typeSymbol());
                    if (impl != null) {
                        HotSpotMetaspace.setForceInline(impl, true);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static byte[] transformClassBytes(ClassModel model, Method method, List<CallSitePlan> plans) {
        String methodName = method.getName();
        String methodDesc = MethodType.methodType(method.getReturnType(), method.getParameterTypes()).descriptorString();
        List<CodeElement> originalElements = findCodeElements(model, methodName, methodDesc);

        Map<Integer, CallSitePlan> plansByIndex = indexPlansByIndex(plans);
        List<FusionGroup> groups = buildFusionGroups(originalElements, plansByIndex);
        Map<Integer, FusionGroup> groupByStartIndex = new HashMap<>();
        Set<Integer> skipIndices = new HashSet<>();
        for (FusionGroup g : groups) {
            groupByStartIndex.put(g.calls().get(0).startIndex(), g);
            for (CallSlot slot : g.calls()) {
                for (int k = slot.startIndex(); k < slot.endIndexExclusive(); k++) {
                    CodeElement orig = originalElements.get(k);
                    if (orig instanceof Instruction || orig instanceof java.lang.classfile.instruction.LineNumber) {
                        skipIndices.add(k);
                    }
                }
            }
        }

        int[] cursor = {0};
        return ClassFile.of().transformClass(model, ClassTransform.transformingMethodBodies(
                mm -> mm.methodName().stringValue().equals(methodName)
                        && mm.methodTypeSymbol().descriptorString().equals(methodDesc),
                (cb, element) -> {
                    int idx = cursor[0]++;
                    FusionGroup group = groupByStartIndex.get(idx);
                    if (group != null) {
                        emitFusionGroup(cb, group, originalElements);
                        return;
                    }
                    if (skipIndices.contains(idx)) {
                        return;
                    }
                    if (element instanceof InvokeInstruction invoke) {
                        CallSitePlan plan = plansByIndex.get(idx);
                        if (plan != null) {
                            emitGuardedInvoke(cb, invoke, plan);
                            return;
                        }
                    }
                    cb.with(element);
                }));
    }

    private static List<CodeElement> findCodeElements(ClassModel model, String methodName, String methodDesc) {
        for (MethodModel mm : model.methods()) {
            if (mm.methodName().stringValue().equals(methodName)
                    && mm.methodTypeSymbol().descriptorString().equals(methodDesc)) {
                Optional<CodeModel> codeOpt = mm.code();
                if (codeOpt.isPresent()) {
                    return codeOpt.get().elementList();
                }
            }
        }
        return List.of();
    }

    private static void emitGuardedInvoke(CodeBuilder cb, InvokeInstruction invoke, CallSitePlan plan) {
        MethodTypeDesc invokeType = invoke.typeSymbol();
        boolean hasReceiver = invoke.opcode() != Opcode.INVOKESTATIC;
        if (!hasReceiver) {
            cb.with(invoke);
            return;
        }

        List<TypeKind> kinds = parameterKinds(invokeType, true);
        int[] locals = allocateAndSpill(cb, kinds);

        int classLocal = cb.allocateLocal(TypeKind.REFERENCE);
        cb.loadLocal(TypeKind.REFERENCE, locals[0]);
        cb.invokevirtual(CD_OBJECT, "getClass", MethodTypeDesc.of(CD_CLASS));
        cb.storeLocal(TypeKind.REFERENCE, classLocal);

        Label end = cb.newLabel();

        for (TargetPlan target : plan.targets) {
            Label next = cb.newLabel();
            ClassDesc targetDesc = ClassDesc.of(target.targetClass.getName());

            cb.loadLocal(TypeKind.REFERENCE, classLocal);
            cb.ldc(targetDesc);
            cb.if_acmpne(next);

            emitTargetAction(cb, invoke, target, locals, kinds, end);

            cb.labelBinding(next);
        }

        emitOriginalCall(cb, invoke, locals, kinds);
        cb.labelBinding(end);
    }

    private static void emitFusionGroup(CodeBuilder cb, FusionGroup group, List<CodeElement> elements) {
        CallSlot first = group.calls.get(0);
        int receiverLocal = cb.allocateLocal(TypeKind.REFERENCE);
        cb.loadLocal(TypeKind.REFERENCE, first.receiverSlot());
        cb.storeLocal(TypeKind.REFERENCE, receiverLocal);

        int classLocal = cb.allocateLocal(TypeKind.REFERENCE);
        cb.loadLocal(TypeKind.REFERENCE, receiverLocal);
        cb.invokevirtual(CD_OBJECT, "getClass", MethodTypeDesc.of(CD_CLASS));
        cb.storeLocal(TypeKind.REFERENCE, classLocal);

        Label end = cb.newLabel();

        // All calls in a fused group share the same target set (same receiver type and compatible hints)
        List<TargetPlan> targets = first.plan.targets;
        for (TargetPlan target : targets) {
            Label next = cb.newLabel();
            ClassDesc targetDesc = ClassDesc.of(target.targetClass.getName());
            cb.loadLocal(TypeKind.REFERENCE, classLocal);
            cb.ldc(targetDesc);
            cb.if_acmpne(next);

            for (int i = 0; i < group.calls.size(); i++) {
                CallSlot slot = group.calls.get(i);
                TargetPlan targetPlan = slot.plan.targets.get(findTargetIndex(slot.plan, target.targetClass));
                emitFusedTargetAction(cb, elements, slot, targetPlan, receiverLocal, targetDesc);
                emitIntervening(cb, elements, slot.invokeIndex + 1, slot.endIndexExclusive);
            }
            cb.goto_(end);
            cb.labelBinding(next);
        }

        // Fallback, execute original invokes in order
        for (int i = 0; i < group.calls.size(); i++) {
            CallSlot slot = group.calls.get(i);
            cb.loadLocal(TypeKind.REFERENCE, receiverLocal);
            emitArgSetup(cb, elements, slot);
            cb.invoke(slot.plan.invoke.opcode(), slot.plan.invoke.owner().asSymbol(), slot.plan.invoke.name().stringValue(), slot.plan.invoke.typeSymbol(), slot.plan.invoke.isInterface());
            emitIntervening(cb, elements, slot.invokeIndex + 1, slot.endIndexExclusive);
        }
        cb.labelBinding(end);
    }

    private static void emitFusedTargetAction(CodeBuilder cb, List<CodeElement> elements, CallSlot slot,
                                              TargetPlan targetPlan, int receiverLocal, ClassDesc targetDesc) {
        TargetAction action = targetPlan.action;
        if (action instanceof TargetAction.DirectInvoke) {
            cb.loadLocal(TypeKind.REFERENCE, receiverLocal);
            cb.checkcast(targetDesc);
            emitArgSetup(cb, elements, slot);
            cb.invokevirtual(targetDesc, slot.plan.invoke.name().stringValue(), slot.plan.invoke.typeSymbol());
            return;
        }
        if (action instanceof TargetAction.ConstantReturn cr) {
            emitConstant(cb, cr);
        }
    }

    private static void emitArgSetup(CodeBuilder cb, List<CodeElement> elements, CallSlot slot) {
        for (int k = slot.startIndex + 1; k < slot.invokeIndex; k++) {
            CodeElement e = elements.get(k);
            if (e instanceof Instruction || e instanceof java.lang.classfile.instruction.LineNumber) {
                cb.with(e);
            }
        }
    }

    private static void emitIntervening(CodeBuilder cb, List<CodeElement> elements, int from, int toExclusive) {
        for (int i = from; i < toExclusive; i++) {
            CodeElement e = elements.get(i);
            if (e instanceof Instruction || e instanceof java.lang.classfile.instruction.LineNumber) {
                cb.with(e);
            }
        }
    }

    private static void emitTargetAction(CodeBuilder cb, InvokeInstruction invoke,
                                         TargetPlan target, int[] locals, List<TypeKind> kinds, Label end) {
        TargetAction action = target.action;
        if (action instanceof TargetAction.NoOpVoid) {
            if (end != null) {
                cb.goto_(end);
            }
            return;
        }
        if (action instanceof TargetAction.ConstantReturn cr) {
            emitConstant(cb, cr);
            if (end != null) {
                cb.goto_(end);
            }
            return;
        }

        ClassDesc targetDesc = ClassDesc.of(target.targetClass.getName());
        cb.loadLocal(TypeKind.REFERENCE, locals[0]);
        cb.checkcast(targetDesc);
        for (int i = 1; i < kinds.size(); i++) {
            cb.loadLocal(kinds.get(i), locals[i]);
        }
        cb.invokevirtual(targetDesc, invoke.name().stringValue(), invoke.typeSymbol());
        if (end != null) {
            cb.goto_(end);
        }
    }

    private static void emitOriginalCall(CodeBuilder cb, InvokeInstruction invoke, int[] locals, List<TypeKind> kinds) {
        for (int i = 0; i < kinds.size(); i++) {
            cb.loadLocal(kinds.get(i), locals[i]);
        }
        cb.invoke(invoke.opcode(), invoke.owner().asSymbol(), invoke.name().stringValue(), invoke.typeSymbol(), invoke.isInterface());
    }

    private static void emitConstant(CodeBuilder cb, TargetAction.ConstantReturn cr) {
        if (cr.kind == ConstantKind.NULL) {
            cb.aconst_null();
            return;
        }
        ConstantDesc value = cr.value;
        if (value instanceof Integer i) {
            cb.ldc(i);
        } else if (value instanceof Long l) {
            cb.ldc(l);
        } else if (value instanceof Float f) {
            cb.ldc(f);
        } else if (value instanceof Double d) {
            cb.ldc(d);
        } else if (value instanceof String s) {
            cb.ldc(s);
        } else if (value instanceof ClassDesc cd) {
            cb.ldc(cd);
        }
    }

    private static List<TypeKind> parameterKinds(MethodTypeDesc invokeType, boolean includeReceiver) {
        List<TypeKind> kinds = new ArrayList<>();
        if (includeReceiver) {
            kinds.add(TypeKind.REFERENCE);
        }
        for (ClassDesc p : invokeType.parameterList()) {
            kinds.add(TypeKind.from(p));
        }
        return kinds;
    }

    private static int[] allocateAndSpill(CodeBuilder cb, List<TypeKind> kinds) {
        int[] locals = new int[kinds.size()];
        for (int i = 0; i < kinds.size(); i++) {
            locals[i] = cb.allocateLocal(kinds.get(i));
        }
        for (int i = kinds.size() - 1; i >= 0; i--) {
            cb.storeLocal(kinds.get(i), locals[i]);
        }
        return locals;
    }

    private enum ConstantKind {
        INT,
        LONG,
        FLOAT,
        DOUBLE,
        NULL,
        REFERENCE
    }

    private sealed interface TargetAction {
        record DirectInvoke() implements TargetAction {}
        record NoOpVoid() implements TargetAction {}
        record ConstantReturn(ConstantKind kind, ConstantDesc value) implements TargetAction {}
    }

    private record TargetPlan(Class<?> targetClass, TargetAction action) {
    }

    private record CallSitePlan(int elementIndex, InvokeInstruction invoke, List<TargetPlan> targets) {
    }

    private record CallSlot(CallSitePlan plan, int startIndex, int invokeIndex, int receiverSlot, int endIndexExclusive) {
    }

    private record FusionGroup(List<CallSlot> calls) {
    }

    private static List<FusionGroup> buildFusionGroups(List<CodeElement> elements, Map<Integer, CallSitePlan> plansByIndex) {
        List<CallSlot> slots = new ArrayList<>();
        // collect slots in order, but only keep those we can place in a block
        // we also need to respect block boundaries
        List<Integer> blockStarts = new ArrayList<>();
        blockStarts.add(0);
        for (int i = 0; i < elements.size(); i++) {
            CodeElement e = elements.get(i);
            if (e instanceof LabelTarget) {
                if (i > 0 && blockStarts.get(blockStarts.size() - 1) != i) {
                    blockStarts.add(i);
                }
            } else if (isBlockBoundary(e)) {
                blockStarts.add(i + 1);
            }
        }

        // map from element index to block id
        int[] blockId = new int[elements.size()];
        int currentBlock = 0;
        int nextBoundaryPos = 1;
        for (int i = 0; i < elements.size(); i++) {
            while (nextBoundaryPos < blockStarts.size() && i >= blockStarts.get(nextBoundaryPos)) {
                currentBlock = nextBoundaryPos;
                nextBoundaryPos++;
            }
            // A LabelTarget itself starts a new block
            if (elements.get(i) instanceof LabelTarget) {
                // find its block start position
                for (int b = 0; b < blockStarts.size(); b++) {
                    if (blockStarts.get(b) == i) {
                        currentBlock = b;
                        nextBoundaryPos = b + 1;
                        break;
                    }
                }
            }
            blockId[i] = currentBlock;
            // if this is a terminator, following elements (until label) are in a new block
            if (isTerminator(elements.get(i)) && !(elements.get(i) instanceof LabelTarget)) {
                currentBlock++;
            }
        }

        for (int i = 0; i < elements.size(); i++) {
            CodeElement e = elements.get(i);
            if (!(e instanceof InvokeInstruction invoke)) {
                continue;
            }
            CallSitePlan plan = plansByIndex.get(i);
            if (plan == null) {
                continue;
            }
            OptionalInt receiverSlot = receiverLocalSlot(elements, i, plan);
            if (receiverSlot.isEmpty()) {
                continue;
            }
            int start = receiverLoadIndex(elements, i, plan);
            if (start < 0) {
                continue;
            }
            if (!sameBlock(blockId, start, i)) {
                continue;
            }
            if (!isSimpleSetup(elements, start, i)) {
                continue;
            }
            slots.add(new CallSlot(plan, start, i, receiverSlot.getAsInt(), i + 1));
        }

        List<FusionGroup> groups = new ArrayList<>();
        int sIdx = 0;
        while (sIdx < slots.size()) {
            int e = sIdx + 1;
            while (e < slots.size()) {
                CallSlot prev = slots.get(e - 1);
                CallSlot cur = slots.get(e);
                if (prev.receiverSlot != cur.receiverSlot) {
                    break;
                }
                if (!sameBlock(blockId, prev.invokeIndex, cur.startIndex)) {
                    break;
                }
                if (storesLocal(elements, prev.invokeIndex + 1, cur.startIndex, prev.receiverSlot)) {
                    break;
                }
                if (hasBlockBoundaryBetween(elements, prev.invokeIndex + 1, cur.startIndex)) {
                    break;
                }
                if (!isStackNeutralIntervening(elements, prev, cur)) {
                    break;
                }
                if (setupReadsLocalStoredInIntervening(elements, prev, cur)) {
                    break;
                }
                if (!sameTargets(prev.plan, cur.plan)) {
                    break;
                }
                e++;
            }
            if (e - sIdx >= 2) {
                List<CallSlot> groupSlots = new ArrayList<>();
                for (int k = sIdx; k < e; k++) {
                    CallSlot slot = slots.get(k);
                    int endExclusive = (k + 1 < e) ? slots.get(k + 1).startIndex : slot.invokeIndex + 1;
                    groupSlots.add(new CallSlot(slot.plan, slot.startIndex, slot.invokeIndex, slot.receiverSlot, endExclusive));
                }
                groups.add(new FusionGroup(List.copyOf(groupSlots)));
            }
            sIdx = e;
        }
        return groups;
    }

    private static boolean isStackNeutralIntervening(List<CodeElement> elements, CallSlot prev, CallSlot cur) {
        int depth = TypeKind.from(prev.plan.invoke.typeSymbol().returnType()).slotSize();
        for (int i = prev.invokeIndex + 1; i < cur.startIndex; i++) {
            CodeElement e = elements.get(i);
            if (e instanceof ExceptionCatch || e instanceof LabelTarget) {
                return false;
            }
            if (!(e instanceof Instruction ins)) {
                continue;
            }
            Opcode op = ins.opcode();
            if (op == Opcode.SWAP || op == Opcode.DUP_X1 || op == Opcode.DUP_X2
                    || op == Opcode.DUP2_X1 || op == Opcode.DUP2_X2) {
                return false;
            }
            StackEffect effect = stackEffect(ins);
            if (effect == null) {
                return false;
            }
            depth -= effect.popSlots();
            if (depth < 0) {
                return false;
            }
            depth += effect.pushSlots();
        }
        return depth == 0;
    }

    private static boolean setupReadsLocalStoredInIntervening(List<CodeElement> elements, CallSlot prev, CallSlot cur) {
        Set<Integer> stored = new HashSet<>();
        for (int i = prev.invokeIndex + 1; i < cur.startIndex; i++) {
            CodeElement e = elements.get(i);
            if (e instanceof Instruction ins) {
                int slot = storedLocalSlot(ins);
                if (slot >= 0) {
                    stored.add(slot);
                    Opcode op = ins.opcode();
                    if (op == Opcode.LSTORE || op == Opcode.LSTORE_W || op == Opcode.DSTORE || op == Opcode.DSTORE_W
                            || (op.ordinal() >= Opcode.LSTORE_0.ordinal() && op.ordinal() <= Opcode.LSTORE_3.ordinal())
                            || (op.ordinal() >= Opcode.DSTORE_0.ordinal() && op.ordinal() <= Opcode.DSTORE_3.ordinal())) {
                        stored.add(slot + 1);
                    }
                }
            }
        }
        if (stored.isEmpty()) {
            return false;
        }
        for (int i = cur.startIndex; i < cur.invokeIndex; i++) {
            CodeElement e = elements.get(i);
            if (!(e instanceof Instruction ins)) {
                continue;
            }
            int loaded = loadedLocalSlot(ins);
            if (loaded >= 0 && stored.contains(loaded)) {
                return true;
            }
            if (loaded >= 0) {
                Opcode op = ins.opcode();
                if (op == Opcode.LLOAD || op == Opcode.LLOAD_W || op == Opcode.DLOAD || op == Opcode.DLOAD_W
                        || (op.ordinal() >= Opcode.LLOAD_0.ordinal() && op.ordinal() <= Opcode.LLOAD_3.ordinal())
                        || (op.ordinal() >= Opcode.DLOAD_0.ordinal() && op.ordinal() <= Opcode.DLOAD_3.ordinal())) {
                    if (stored.contains(loaded + 1)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static int loadedLocalSlot(Instruction ins) {
        Opcode op = ins.opcode();
        if (ins instanceof LoadInstruction li) {
            return li.slot();
        }
        if (op == Opcode.ALOAD_0) return 0;
        if (op == Opcode.ALOAD_1) return 1;
        if (op == Opcode.ALOAD_2) return 2;
        if (op == Opcode.ALOAD_3) return 3;
        if (op == Opcode.ILOAD_0) return 0;
        if (op == Opcode.ILOAD_1) return 1;
        if (op == Opcode.ILOAD_2) return 2;
        if (op == Opcode.ILOAD_3) return 3;
        if (op == Opcode.LLOAD_0) return 0;
        if (op == Opcode.LLOAD_1) return 1;
        if (op == Opcode.LLOAD_2) return 2;
        if (op == Opcode.LLOAD_3) return 3;
        if (op == Opcode.FLOAD_0) return 0;
        if (op == Opcode.FLOAD_1) return 1;
        if (op == Opcode.FLOAD_2) return 2;
        if (op == Opcode.FLOAD_3) return 3;
        if (op == Opcode.DLOAD_0) return 0;
        if (op == Opcode.DLOAD_1) return 1;
        if (op == Opcode.DLOAD_2) return 2;
        if (op == Opcode.DLOAD_3) return 3;
        return -1;
    }

    private static boolean sameTargets(CallSitePlan a, CallSitePlan b) {
        if (a.targets.size() != b.targets.size()) {
            return false;
        }
        for (int i = 0; i < a.targets.size(); i++) {
            if (!a.targets.get(i).targetClass.equals(b.targets.get(i).targetClass)) {
                return false;
            }
        }
        return true;
    }

    private static int findTargetIndex(CallSitePlan plan, Class<?> targetClass) {
        for (int i = 0; i < plan.targets.size(); i++) {
            if (plan.targets.get(i).targetClass.equals(targetClass)) {
                return i;
            }
        }
        return 0;
    }

    private static boolean isBlockBoundary(CodeElement e) {
        if (e instanceof LabelTarget) {
            return true;
        }
        if (e instanceof ExceptionCatch) {
            return true;
        }
        if (e instanceof Instruction ins) {
            Opcode op = ins.opcode();
            if (op == Opcode.MONITORENTER || op == Opcode.MONITOREXIT) {
                return true;
            }
        }
        return isTerminator(e);
    }

    private static boolean isTerminator(CodeElement e) {
        if (!(e instanceof Instruction ins)) {
            return false;
        }
        if (ins instanceof BranchInstruction) {
            return true;
        }

        Opcode op = ins.opcode();
        return op == Opcode.GOTO || op == Opcode.GOTO_W
                || op == Opcode.ATHROW
                || op == Opcode.RETURN || op == Opcode.IRETURN || op == Opcode.LRETURN
                || op == Opcode.FRETURN || op == Opcode.DRETURN || op == Opcode.ARETURN
                || op == Opcode.JSR || op == Opcode.JSR_W || op == Opcode.RET
                || op == Opcode.TABLESWITCH || op == Opcode.LOOKUPSWITCH;
    }

    private static boolean sameBlock(int[] blockId, int from, int to) {
        if (from < 0 || to < 0 || from > to || from >= blockId.length || to >= blockId.length) {
            return false;
        }
        int id = blockId[from];
        for (int i = from; i <= to; i++) {
            if (blockId[i] != id) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasBlockBoundaryBetween(List<CodeElement> elements, int from, int toExclusive) {
        for (int i = from; i < toExclusive; i++) {
            if (isBlockBoundary(elements.get(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean storesLocal(List<CodeElement> elements, int from, int toExclusive, int localSlot) {
        for (int i = from; i < toExclusive; i++) {
            CodeElement e = elements.get(i);
            if (!(e instanceof Instruction ins)) {
                continue;
            }
            int stored = storedLocalSlot(ins);
            if (stored == localSlot) {
                return true;
            }
            // A wide store or category-2 store can overlap the slot, conservatively reject on unknown overlap
            if (stored >= 0 && (stored == localSlot - 1 || stored == localSlot + 1)) {
                Opcode op = ins.opcode();
                if (op == Opcode.LSTORE || op == Opcode.LSTORE_W || op == Opcode.DSTORE || op == Opcode.DSTORE_W
                        || (op.ordinal() >= Opcode.LSTORE_0.ordinal() && op.ordinal() <= Opcode.LSTORE_3.ordinal())
                        || (op.ordinal() >= Opcode.DSTORE_0.ordinal() && op.ordinal() <= Opcode.DSTORE_3.ordinal())) {
                    if (stored == localSlot - 1) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static int storedLocalSlot(Instruction ins) {
        if (ins instanceof IncrementInstruction inc) {
            return inc.slot();
        }
        Opcode op = ins.opcode();
        if (ins instanceof StoreInstruction si) {
            return si.slot();
        }
        if (op == Opcode.ASTORE_0) return 0;
        if (op == Opcode.ASTORE_1) return 1;
        if (op == Opcode.ASTORE_2) return 2;
        if (op == Opcode.ASTORE_3) return 3;
        if (op == Opcode.ISTORE_0) return 0;
        if (op == Opcode.ISTORE_1) return 1;
        if (op == Opcode.ISTORE_2) return 2;
        if (op == Opcode.ISTORE_3) return 3;
        if (op == Opcode.LSTORE_0) return 0;
        if (op == Opcode.LSTORE_1) return 1;
        if (op == Opcode.LSTORE_2) return 2;
        if (op == Opcode.LSTORE_3) return 3;
        if (op == Opcode.FSTORE_0) return 0;
        if (op == Opcode.FSTORE_1) return 1;
        if (op == Opcode.FSTORE_2) return 2;
        if (op == Opcode.FSTORE_3) return 3;
        if (op == Opcode.DSTORE_0) return 0;
        if (op == Opcode.DSTORE_1) return 1;
        if (op == Opcode.DSTORE_2) return 2;
        if (op == Opcode.DSTORE_3) return 3;
        return -1;
    }

    private static OptionalInt receiverLocalSlot(List<CodeElement> elements, int invokeIndex, CallSitePlan plan) {
        int start = receiverLoadIndex(elements, invokeIndex, plan);
        if (start < 0 || start >= elements.size()) {
            return OptionalInt.empty();
        }
        CodeElement e = elements.get(start);
        if (!(e instanceof Instruction ins)) {
            return OptionalInt.empty();
        }
        int slot = aloadSlot(ins);
        return slot >= 0 ? OptionalInt.of(slot) : OptionalInt.empty();
    }

    private static int receiverLoadIndex(List<CodeElement> elements, int invokeIndex, CallSitePlan plan) {
        if (!(elements.get(invokeIndex) instanceof InvokeInstruction invoke)) {
            return -1;
        }
        int needed = argSlots(invoke.typeSymbol());
        int i = invokeIndex - 1;
        while (i >= 0) {
            CodeElement e = elements.get(i);
            if (!(e instanceof Instruction ins)) {
                i--;
                continue;
            }
            StackEffect effect = stackEffect(ins);
            if (effect == null) {
                return -1;
            }
            if (needed < effect.pushSlots) {
                // this instruction produces the receiver
                if (needed == 0 && effect.pushSlots == 1 && aloadSlot(ins) >= 0) {
                    return i;
                }
                return -1;
            }
            needed = needed - effect.pushSlots + effect.popSlots;
            if (needed < 0) {
                return -1;
            }
            i--;
        }
        return -1;
    }

    private static boolean isSimpleSetup(List<CodeElement> elements, int startIndex, int invokeIndex) {
        // All setup instructions must have no side effects so they can be safely skipped during fused emission
        // The actual stack values were already spilled before the guard
        for (int i = startIndex; i < invokeIndex; i++) {
            CodeElement e = elements.get(i);
            if (e instanceof ExceptionCatch || e instanceof LabelTarget) {
                return false;
            }
            if (!(e instanceof Instruction ins)) {
                continue;
            }
            if (!isSideEffectFreeSetup(ins)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSideEffectFreeSetup(Instruction ins) {
        return switch (ins.opcode()) {
            case ALOAD, ALOAD_W,
                 ILOAD, ILOAD_W, LLOAD, LLOAD_W, FLOAD, FLOAD_W, DLOAD, DLOAD_W,
                 ALOAD_0, ALOAD_1, ALOAD_2, ALOAD_3,
                 ILOAD_0, ILOAD_1, ILOAD_2, ILOAD_3,
                 LLOAD_0, LLOAD_1, LLOAD_2, LLOAD_3,
                 FLOAD_0, FLOAD_1, FLOAD_2, FLOAD_3,
                 DLOAD_0, DLOAD_1, DLOAD_2, DLOAD_3,
                 ACONST_NULL,
                 ICONST_M1, ICONST_0, ICONST_1, ICONST_2, ICONST_3, ICONST_4, ICONST_5,
                 LCONST_0, LCONST_1,
                 FCONST_0, FCONST_1, FCONST_2,
                 DCONST_0, DCONST_1,
                 BIPUSH, SIPUSH -> true;
            case LDC, LDC_W, LDC2_W -> ins instanceof ConstantInstruction ci && isSideEffectFreeConstant(ci.constantValue());
            default -> false;
        };
    }

    private static boolean isSideEffectFreeConstant(ConstantDesc value) {
        return value instanceof Integer
                || value instanceof Long
                || value instanceof Float
                || value instanceof Double
                || value instanceof String;
    }

    private static int aloadSlot(Instruction ins) {
        Opcode op = ins.opcode();
        if (ins instanceof LoadInstruction li && (op == Opcode.ALOAD || op == Opcode.ALOAD_W)) {
            return li.slot();
        }
        if (op == Opcode.ALOAD_0) return 0;
        if (op == Opcode.ALOAD_1) return 1;
        if (op == Opcode.ALOAD_2) return 2;
        if (op == Opcode.ALOAD_3) return 3;
        return -1;
    }

    private static int argSlots(MethodTypeDesc desc) {
        int slots = 0;
        for (ClassDesc p : desc.parameterList()) {
            slots += TypeKind.from(p).slotSize();
        }
        return slots;
    }

    private record StackEffect(int popSlots, int pushSlots) {}

    private static StackEffect stackEffect(Instruction ins) {
        Opcode op = ins.opcode();
        if (ins instanceof LoadInstruction li) {
            TypeKind k = loadKind(op);
            return k == null ? null : new StackEffect(0, k.slotSize());
        }
        if (ins instanceof StoreInstruction si) {
            TypeKind k = storeKind(op);
            return k == null ? null : new StackEffect(k.slotSize(), 0);
        }
        if (op == Opcode.ACONST_NULL) return new StackEffect(0, 1);
        if (op == Opcode.ICONST_M1 || (op.ordinal() >= Opcode.ICONST_0.ordinal() && op.ordinal() <= Opcode.ICONST_5.ordinal())) return new StackEffect(0, 1);
        if (op == Opcode.LCONST_0 || op == Opcode.LCONST_1) return new StackEffect(0, 2);
        if (op == Opcode.FCONST_0 || op == Opcode.FCONST_1 || op == Opcode.FCONST_2) return new StackEffect(0, 1);
        if (op == Opcode.DCONST_0 || op == Opcode.DCONST_1) return new StackEffect(0, 2);
        if (op == Opcode.BIPUSH || op == Opcode.SIPUSH) return new StackEffect(0, 1);
        if (op == Opcode.LDC || op == Opcode.LDC_W) return new StackEffect(0, 1);
        if (op == Opcode.LDC2_W) return new StackEffect(0, 2);
        if (op == Opcode.POP) return new StackEffect(1, 0);
        if (op == Opcode.POP2) return new StackEffect(2, 0);
        if (op == Opcode.DUP) return new StackEffect(1, 2);
        if (op == Opcode.DUP_X1) return new StackEffect(2, 3);
        if (op == Opcode.DUP_X2) return new StackEffect(3, 4);
        if (op == Opcode.DUP2) return new StackEffect(2, 4);
        if (op == Opcode.DUP2_X1) return new StackEffect(3, 5);
        if (op == Opcode.DUP2_X2) return new StackEffect(4, 6);
        if (op == Opcode.SWAP) return new StackEffect(2, 2);
        if (ins instanceof IncrementInstruction) return new StackEffect(0, 0);
        if (op == Opcode.ARRAYLENGTH) return new StackEffect(1, 1);
        if (op == Opcode.INSTANCEOF) return new StackEffect(1, 1);
        if (op == Opcode.IALOAD || op == Opcode.FALOAD || op == Opcode.AALOAD
                || op == Opcode.BALOAD || op == Opcode.CALOAD || op == Opcode.SALOAD) return new StackEffect(2, 1);
        if (op == Opcode.LALOAD || op == Opcode.DALOAD) return new StackEffect(2, 2);
        if (op == Opcode.IASTORE || op == Opcode.FASTORE || op == Opcode.AASTORE
                || op == Opcode.BASTORE || op == Opcode.CASTORE || op == Opcode.SASTORE) return new StackEffect(3, 0);
        if (op == Opcode.LASTORE || op == Opcode.DASTORE) return new StackEffect(4, 0);
        if (op == Opcode.NEW) return new StackEffect(0, 1);
        if (op == Opcode.NEWARRAY || op == Opcode.ANEWARRAY) return new StackEffect(1, 1);
        if (ins instanceof NewMultiArrayInstruction nma) return new StackEffect(nma.dimensions(), 1);
        if (op == Opcode.GETSTATIC) {
            if (ins instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                return new StackEffect(0, TypeKind.fromDescriptor(fi.type().stringValue()).slotSize());
            }
            return null;
        }
        if (op == Opcode.PUTSTATIC) {
            if (ins instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                return new StackEffect(TypeKind.fromDescriptor(fi.type().stringValue()).slotSize(), 0);
            }
            return null;
        }
        if (op == Opcode.GETFIELD) {
            if (ins instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                return new StackEffect(1, TypeKind.fromDescriptor(fi.type().stringValue()).slotSize());
            }
            return null;
        }
        if (op == Opcode.PUTFIELD) {
            if (ins instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                return new StackEffect(1 + TypeKind.fromDescriptor(fi.type().stringValue()).slotSize(), 0);
            }
            return null;
        }
        if (ins instanceof InvokeInstruction ii) {
            int pop = argSlots(ii.typeSymbol());
            if (ii.opcode() != Opcode.INVOKESTATIC) {
                pop += 1;
            }
            int push = TypeKind.from(ii.typeSymbol().returnType()).slotSize();
            return new StackEffect(pop, push);
        }
        if (ins instanceof InvokeDynamicInstruction indy) {
            return new StackEffect(argSlots(indy.typeSymbol()), TypeKind.from(indy.typeSymbol().returnType()).slotSize());
        }
        if (op == Opcode.CHECKCAST) return new StackEffect(1, 1);
        if (op == Opcode.I2L || op == Opcode.I2D || op == Opcode.F2L || op == Opcode.F2D) return new StackEffect(1, 2);
        if (op == Opcode.L2I || op == Opcode.L2F || op == Opcode.D2I || op == Opcode.D2F) return new StackEffect(2, 1);
        if (op == Opcode.I2F || op == Opcode.I2B || op == Opcode.I2C || op == Opcode.I2S || op == Opcode.F2I) return new StackEffect(1, 1);
        if (op == Opcode.L2D || op == Opcode.D2L) return new StackEffect(2, 2);
        if (op == Opcode.INEG || op == Opcode.FNEG) return new StackEffect(1, 1);
        if (op == Opcode.LNEG || op == Opcode.DNEG) return new StackEffect(2, 2);
        if (op == Opcode.IADD || op == Opcode.ISUB || op == Opcode.IMUL || op == Opcode.IDIV || op == Opcode.IREM
                || op == Opcode.IAND || op == Opcode.IOR || op == Opcode.IXOR
                || op == Opcode.FADD || op == Opcode.FSUB || op == Opcode.FMUL || op == Opcode.FDIV || op == Opcode.FREM) return new StackEffect(2, 1);
        if (op == Opcode.LADD || op == Opcode.LSUB || op == Opcode.LMUL || op == Opcode.LDIV || op == Opcode.LREM
                || op == Opcode.LAND || op == Opcode.LOR || op == Opcode.LXOR
                || op == Opcode.DADD || op == Opcode.DSUB || op == Opcode.DMUL || op == Opcode.DDIV || op == Opcode.DREM) return new StackEffect(4, 2);
        if (op == Opcode.ISHL || op == Opcode.ISHR || op == Opcode.IUSHR) return new StackEffect(2, 1);
        if (op == Opcode.LSHL || op == Opcode.LSHR || op == Opcode.LUSHR) return new StackEffect(3, 2);
        if (op == Opcode.LCMP) return new StackEffect(4, 1);
        if (op == Opcode.FCMPL || op == Opcode.FCMPG) return new StackEffect(2, 1);
        if (op == Opcode.DCMPL || op == Opcode.DCMPG) return new StackEffect(4, 1);
        return null;
    }

    private static TypeKind loadKind(Opcode op) {
        return switch (op) {
            case ILOAD, ILOAD_0, ILOAD_1, ILOAD_2, ILOAD_3, ILOAD_W -> TypeKind.INT;
            case LLOAD, LLOAD_0, LLOAD_1, LLOAD_2, LLOAD_3, LLOAD_W -> TypeKind.LONG;
            case FLOAD, FLOAD_0, FLOAD_1, FLOAD_2, FLOAD_3, FLOAD_W -> TypeKind.FLOAT;
            case DLOAD, DLOAD_0, DLOAD_1, DLOAD_2, DLOAD_3, DLOAD_W -> TypeKind.DOUBLE;
            case ALOAD, ALOAD_0, ALOAD_1, ALOAD_2, ALOAD_3, ALOAD_W -> TypeKind.REFERENCE;
            default -> null;
        };
    }

    private static TypeKind storeKind(Opcode op) {
        return switch (op) {
            case ISTORE, ISTORE_0, ISTORE_1, ISTORE_2, ISTORE_3, ISTORE_W -> TypeKind.INT;
            case LSTORE, LSTORE_0, LSTORE_1, LSTORE_2, LSTORE_3, LSTORE_W -> TypeKind.LONG;
            case FSTORE, FSTORE_0, FSTORE_1, FSTORE_2, FSTORE_3, FSTORE_W -> TypeKind.FLOAT;
            case DSTORE, DSTORE_0, DSTORE_1, DSTORE_2, DSTORE_3, DSTORE_W -> TypeKind.DOUBLE;
            case ASTORE, ASTORE_0, ASTORE_1, ASTORE_2, ASTORE_3, ASTORE_W -> TypeKind.REFERENCE;
            default -> null;
        };
    }

    private static Map<Integer, CallSitePlan> indexPlansByIndex(List<CallSitePlan> plans) {
        Map<Integer, CallSitePlan> map = new HashMap<>();
        for (CallSitePlan p : plans) {
            map.put(p.elementIndex, p);
        }
        return map;
    }

    private static List<CallSitePlan> analyze(Class<?> owner, Method method, ClassModel model, Monomorphize mono) {
        List<CallSitePlan> plans = new ArrayList<>();
        Optional<MethodModel> mmOpt = model.methods().stream()
                .filter(mm -> mm.methodName().stringValue().equals(method.getName())
                        && mm.methodTypeSymbol().descriptorString().equals(MethodType.methodType(method.getReturnType(), method.getParameterTypes()).descriptorString()))
                .findFirst();
        if (mmOpt.isEmpty()) {
            return plans;
        }

        Optional<CodeModel> codeOpt = mmOpt.get().code();
        if (codeOpt.isEmpty()) {
            return plans;
        }

        Map<String, List<Calls>> callsByOwner = new HashMap<>();
        for (Calls c : method.getAnnotationsByType(Calls.class)) {
            callsByOwner.computeIfAbsent(c.owner().getName().replace('.', '/'), _ -> new ArrayList<>()).add(c);
        }

        Map<String, LinkedHashSet<Class<?>>> typeHintsByParamType = new HashMap<>();
        java.lang.annotation.Annotation[][] paramAnns = method.getParameterAnnotations();
        Class<?>[] paramTypes = method.getParameterTypes();
        for (int i = 0; i < paramAnns.length; i++) {
            for (java.lang.annotation.Annotation a : paramAnns[i]) {
                if (a instanceof TypeHint th) {
                    LinkedHashSet<Class<?>> merged = typeHintsByParamType.computeIfAbsent(paramTypes[i].getName().replace('.', '/'), _ -> new LinkedHashSet<>());
                    merged.addAll(Arrays.asList(th.value()));
                    Class<?> componentType = paramTypes[i].isArray() ? paramTypes[i].getComponentType() : null;
                    while (componentType != null && componentType.isArray()) {
                        componentType = componentType.getComponentType();
                    }
                    if (componentType != null && !componentType.isPrimitive()) {
                        LinkedHashSet<Class<?>> componentMerged = typeHintsByParamType.computeIfAbsent(componentType.getName().replace('.', '/'), _ -> new LinkedHashSet<>());
                        componentMerged.addAll(Arrays.asList(th.value()));
                    }
                }
            }
        }
        TypeHint methodHint = method.getAnnotation(TypeHint.class);

        List<CodeElement> elements = codeOpt.get().elementList();
        for (int elementIndex = 0; elementIndex < elements.size(); elementIndex++) {
            CodeElement e = elements.get(elementIndex);
            if (!(e instanceof InvokeInstruction invoke)) {
                continue;
            }
            if (invoke.opcode() != java.lang.classfile.Opcode.INVOKEVIRTUAL && invoke.opcode() != java.lang.classfile.Opcode.INVOKEINTERFACE) {
                continue;
            }

            String ownerName = invoke.owner().asInternalName();
            List<Calls> callsList = callsByOwner.get(ownerName);
            Class<?>[] targets = null;
            if (callsList != null) {
                Calls calls = null;
                Calls wildcard = null;
                String invokedName = invoke.name().stringValue();
                for (Calls candidate : callsList) {
                    if (candidate.method() == null || candidate.method().isEmpty()) {
                        if (wildcard == null) {
                            wildcard = candidate;
                        }
                    } else if (candidate.method().equals(invokedName)) {
                        calls = candidate;
                        break;
                    }
                }
                if (calls == null) {
                    calls = wildcard;
                }
                if (calls != null) {
                    targets = calls.targets();
                }
            }
            if (targets == null) {
                if (typeHintsByParamType.containsKey(ownerName)) {
                    targets = typeHintsByParamType.get(ownerName).toArray(new Class<?>[0]);
                } else if (methodHint != null && !isJavaLangObjectCall(ownerName, invoke.name().stringValue())) {
                    targets = methodHint.value();
                }
            }
            if (targets == null || targets.length == 0) {
                continue;
            }
            java.util.LinkedHashSet<Class<?>> uniqueTargets = new java.util.LinkedHashSet<>();
            boolean hasNullTarget = false;
            for (Class<?> t : targets) {
                if (t == null) {
                    hasNullTarget = true;
                    break;
                }
                uniqueTargets.add(t);
            }
            if (hasNullTarget || uniqueTargets.isEmpty() || uniqueTargets.size() > mono.maxBranches()) {
                continue;
            }

            List<TargetPlan> valid = new ArrayList<>();
            boolean ok = true;
            for (Class<?> t : uniqueTargets) {
                if (t == null || t.isArray() || t.isInterface() || t.isHidden() || Modifier.isAbstract(t.getModifiers()) || !isAssignableTo(t, ownerName)) {
                    ok = false;
                    break;
                }
                if (!isAccessibleFromOwnerPackage(owner, t)) {
                    ok = false;
                    break;
                }
                if (!isVisibleToOwnerClassLoader(owner, t)) {
                    ok = false;
                    break;
                }
                Method impl = resolveImplMethod(t, invoke.name().stringValue(), invoke.typeSymbol());
                if (impl == null || Modifier.isAbstract(impl.getModifiers()) || Modifier.isNative(impl.getModifiers())) {
                    ok = false;
                    break;
                }
                if (!isMethodAccessibleFromOwnerPackage(owner, t, impl)) {
                    ok = false;
                    break;
                }
                valid.add(new TargetPlan(t, classifyTargetAction(impl, invoke.typeSymbol())));
            }
            if (!ok || valid.isEmpty()) {
                continue;
            }
            plans.add(new CallSitePlan(elementIndex, invoke, List.copyOf(valid)));
        }
        return plans;
    }

    private static TargetAction classifyTargetAction(Method impl, MethodTypeDesc invokeType) {
        if (Modifier.isSynchronized(impl.getModifiers())) {
            return new TargetAction.DirectInvoke();
        }
        byte[] bytes = readClassBytes(impl.getDeclaringClass().getName().replace('.', '/'), impl.getDeclaringClass().getClassLoader());
        if (bytes == null) {
            return new TargetAction.DirectInvoke();
        }
        try {
            ClassModel cm = ClassFile.of().parse(bytes);
            String name = impl.getName();
            String desc = MethodType.methodType(impl.getReturnType(), impl.getParameterTypes()).descriptorString();
            for (MethodModel mm : cm.methods()) {
                if (!mm.methodName().stringValue().equals(name) || !mm.methodTypeSymbol().descriptorString().equals(desc)) {
                    continue;
                }
                Optional<CodeModel> codeOpt = mm.code();
                if (codeOpt.isEmpty()) {
                    return new TargetAction.DirectInvoke();
                }
                return classifyCode(codeOpt.get());
            }
        } catch (Throwable ignored) {
        }
        return new TargetAction.DirectInvoke();
    }

    private static TargetAction classifyCode(CodeModel code) {
        List<Instruction> real = new ArrayList<>();
        for (CodeElement e : code.elementList()) {
            if (e instanceof java.lang.classfile.PseudoInstruction) {
                continue;
            }
            if (e instanceof Instruction ins) {
                real.add(ins);
            }
        }
        if (real.size() == 1 && real.get(0).opcode() == Opcode.RETURN) {
            return new TargetAction.NoOpVoid();
        }
        if (real.size() == 2) {
            Instruction first = real.get(0);
            Instruction second = real.get(1);
            ConstantReturn constant = constantReturn(first, second.opcode());
            if (constant != null) {
                return new TargetAction.ConstantReturn(constant.kind, constant.value);
            }
        }
        return new TargetAction.DirectInvoke();
    }

    private record ConstantReturn(ConstantKind kind, ConstantDesc value) {}

    private static ConstantReturn constantReturn(Instruction push, Opcode retOp) {
        Opcode op = push.opcode();
        if (retOp == Opcode.IRETURN) {
            Integer value = readIntConstant(push);
            if (value != null) {
                return new ConstantReturn(ConstantKind.INT, value);
            }
            return null;
        }
        if (retOp == Opcode.LRETURN) {
            if (op == Opcode.LCONST_0) return new ConstantReturn(ConstantKind.LONG, 0L);
            if (op == Opcode.LCONST_1) return new ConstantReturn(ConstantKind.LONG, 1L);
            if (push instanceof ConstantInstruction ci && ci.constantValue() instanceof Long l) {
                return new ConstantReturn(ConstantKind.LONG, l);
            }
            return null;
        }
        if (retOp == Opcode.FRETURN) {
            if (op == Opcode.FCONST_0) return new ConstantReturn(ConstantKind.FLOAT, 0.0f);
            if (op == Opcode.FCONST_1) return new ConstantReturn(ConstantKind.FLOAT, 1.0f);
            if (op == Opcode.FCONST_2) return new ConstantReturn(ConstantKind.FLOAT, 2.0f);
            if (push instanceof ConstantInstruction ci && ci.constantValue() instanceof Float f) {
                return new ConstantReturn(ConstantKind.FLOAT, f);
            }
            return null;
        }
        if (retOp == Opcode.DRETURN) {
            if (op == Opcode.DCONST_0) return new ConstantReturn(ConstantKind.DOUBLE, 0.0d);
            if (op == Opcode.DCONST_1) return new ConstantReturn(ConstantKind.DOUBLE, 1.0d);
            if (push instanceof ConstantInstruction ci && ci.constantValue() instanceof Double d) {
                return new ConstantReturn(ConstantKind.DOUBLE, d);
            }
            return null;
        }
        if (retOp == Opcode.ARETURN) {
            if (op == Opcode.ACONST_NULL) {
                return new ConstantReturn(ConstantKind.NULL, null);
            }
            if (push instanceof ConstantInstruction ci) {
                Object v = ci.constantValue();
                if (v instanceof String s) {
                    return new ConstantReturn(ConstantKind.REFERENCE, s);
                }
                if (v instanceof ClassDesc cd && !cd.isPrimitive()) {
                    return new ConstantReturn(ConstantKind.REFERENCE, cd);
                }
            }
            return null;
        }
        return null;
    }

    private static Integer readIntConstant(Instruction ins) {
        Opcode op = ins.opcode();
        if (op == Opcode.ICONST_M1) return -1;
        if (op == Opcode.ICONST_0) return 0;
        if (op == Opcode.ICONST_1) return 1;
        if (op == Opcode.ICONST_2) return 2;
        if (op == Opcode.ICONST_3) return 3;
        if (op == Opcode.ICONST_4) return 4;
        if (op == Opcode.ICONST_5) return 5;
        if (ins instanceof ConstantInstruction ci && ci.constantValue() instanceof Integer i) {
            // covers BIPUSH, SIPUSH and LDC int
            if (op == Opcode.BIPUSH || op == Opcode.SIPUSH || op == Opcode.LDC || op == Opcode.LDC_W) {
                return i;
            }
        }
        return null;
    }

    private static byte[] readClassBytes(String internalName, ClassLoader preferredLoader) {
        String resourceName = internalName + ".class";
        String resource = "/" + resourceName;
        if (preferredLoader != null) {
            try (var in = preferredLoader.getResourceAsStream(resourceName)) {
                if (in != null) {
                    return in.readAllBytes();
                }
            } catch (Throwable ignored) {
            }
        }
        try (var in = MonomorphizePass.class.getResourceAsStream(resource)) {
            if (in != null) {
                return in.readAllBytes();
            }
        } catch (Throwable ignored) {
        }
        ClassLoader scl = ClassLoader.getSystemClassLoader();
        if (scl != null) {
            try (var in = scl.getResourceAsStream(resourceName)) {
                if (in != null) {
                    return in.readAllBytes();
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            ClassLoader context = Thread.currentThread().getContextClassLoader();
            if (context != null && context != preferredLoader && context != scl) {
                try (var in = context.getResourceAsStream(resourceName)) {
                    if (in != null) {
                        return in.readAllBytes();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean isAccessibleFromOwnerPackage(Class<?> owner, Class<?> target) {
        if (target.isHidden()) {
            return false;
        }
        Class<?> cur = target;
        while (cur != null) {
            if (!Modifier.isPublic(cur.getModifiers())) {
                return false;
            }
            cur = cur.getEnclosingClass();
        }
        return true;
    }

    private static boolean isVisibleToOwnerClassLoader(Class<?> owner, Class<?> target) {
        if (target.getClassLoader() != null && target.getClassLoader() != owner.getClassLoader()) {
            try {
                Class<?> resolved = Class.forName(target.getName(), false, owner.getClassLoader());
                if (resolved != target) {
                    return false;
                }
            } catch (Throwable t) {
                return false;
            }
        }
        Module ownerMod = owner.getModule();
        Module targetMod = target.getModule();
        if (targetMod.isNamed() && targetMod != ownerMod) {
            if (!ownerMod.canRead(targetMod)) {
                return false;
            }
            if (!targetMod.isExported(target.getPackageName(), ownerMod)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isMethodAccessibleFromOwnerPackage(Class<?> owner, Class<?> target, Method impl) {
        return Modifier.isPublic(impl.getModifiers());
    }

    private static boolean isJavaLangObjectCall(String ownerName, String methodName) {
        return "java/lang/Object".equals(ownerName)
                && ("toString".equals(methodName) || "hashCode".equals(methodName) || "equals".equals(methodName));
    }

    private static boolean isAssignableTo(Class<?> target, String internalOwnerName) {
        try {
            Class<?> owner = Class.forName(internalOwnerName.replace('/', '.'), false, target.getClassLoader());
            return owner.isAssignableFrom(target);
        } catch (Throwable t) {
            try {
                Class<?> owner = Class.forName(internalOwnerName.replace('/', '.'), false, Thread.currentThread().getContextClassLoader());
                return owner.isAssignableFrom(target);
            } catch (Throwable t2) {
                return false;
            }
        }
    }

    private static Method resolveImplMethod(Class<?> target, String name, MethodTypeDesc desc) {
        try {
            List<ClassDesc> pdescs = desc.parameterList();
            Class<?>[] params = new Class<?>[pdescs.size()];
            for (int i = 0; i < pdescs.size(); i++) {
                params[i] = classFor(pdescs.get(i), target.getClassLoader());
            }
            Class<?> returnType = classFor(desc.returnType(), target.getClassLoader());
            Class<?> c = target;
            while (c != null) {
                try {
                    Method m = c.getDeclaredMethod(name, params);
                    if (!Modifier.isStatic(m.getModifiers()) && m.getReturnType().equals(returnType)) {
                        return m;
                    }
                } catch (NoSuchMethodException ignored) {
                }
                for (Method m : c.getDeclaredMethods()) {
                    if (!Modifier.isStatic(m.getModifiers()) && m.getName().equals(name)
                            && m.getReturnType().equals(returnType)
                            && Arrays.equals(m.getParameterTypes(), params)) {
                        return m;
                    }
                }
                c = c.getSuperclass();
            }
            Method ifaceMethod = findInterfaceMethod(target, name, params, returnType, new HashSet<>());
            if (ifaceMethod != null) {
                return ifaceMethod;
            }
            try {
                Method m = Objects.requireNonNull(target).getMethod(name, params);
                if (!Modifier.isStatic(m.getModifiers()) && m.getReturnType().equals(returnType)) {
                    return m;
                }
            } catch (NoSuchMethodException ignored) {
            }
            for (Method m : target.getMethods()) {
                if (!Modifier.isStatic(m.getModifiers()) && m.getName().equals(name)
                        && m.getReturnType().equals(returnType)
                        && Arrays.equals(m.getParameterTypes(), params)) {
                    return m;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Method findInterfaceMethod(Class<?> type, String name, Class<?>[] params, Class<?> returnType, Set<Class<?>> seen) {
        if (type == null || !seen.add(type)) {
            return null;
        }
        for (Class<?> iface : type.getInterfaces()) {
            try {
                Method m = iface.getDeclaredMethod(name, params);
                if (!Modifier.isStatic(m.getModifiers()) && !Modifier.isPrivate(m.getModifiers())
                        && m.getReturnType().equals(returnType)) {
                    return m;
                }
            } catch (NoSuchMethodException ignored) {
            }
            for (Method m : iface.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers()) && !Modifier.isPrivate(m.getModifiers())
                        && m.getName().equals(name) && m.getReturnType().equals(returnType)
                        && Arrays.equals(m.getParameterTypes(), params)) {
                    return m;
                }
            }
            Method nested = findInterfaceMethod(iface, name, params, returnType, seen);
            if (nested != null) {
                return nested;
            }
        }
        Class<?> superclass = type.getSuperclass();
        if (superclass != null) {
            Method fromSuper = findInterfaceMethod(superclass, name, params, returnType, seen);
            if (fromSuper != null) {
                return fromSuper;
            }
        }
        return null;
    }

    private static Class<?> classFor(ClassDesc d, ClassLoader fallbackLoader) throws ClassNotFoundException {
        String desc = d.descriptorString();
        return switch (desc) {
            case "V" -> void.class;
            case "Z" -> boolean.class;
            case "B" -> byte.class;
            case "C" -> char.class;
            case "S" -> short.class;
            case "I" -> int.class;
            case "J" -> long.class;
            case "F" -> float.class;
            case "D" -> double.class;
            default -> {
                String name = desc.startsWith("L")
                        ? desc.substring(1, desc.length() - 1).replace('/', '.')
                        : desc.replace('/', '.');
                ClassLoader context = Thread.currentThread().getContextClassLoader();
                ClassLoader primary = fallbackLoader != null ? fallbackLoader : context;
                try {
                    yield Class.forName(name, false, primary);
                } catch (Throwable t) {
                    if (context != null && context != primary) {
                        yield Class.forName(name, false, context);
                    }
                    throw t;
                }
            }
        };
    }
}
