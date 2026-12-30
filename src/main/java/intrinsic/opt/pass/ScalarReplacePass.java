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
 * The scalar replacement of aggregates, slice analysis and field
 * promotion logic comes from llvm/lib/Transforms/Scalar/SROA.cpp.
 *
 * Part of the LLVM Project, under the Apache License v2.0 with LLVM Exceptions.
 * See https://llvm.org/LICENSE.txt for license information.
 * SPDX-License-Identifier: Apache-2.0 WITH LLVM-exception
 */

package intrinsic.opt.pass;

import intrinsic.annotation.ScalarReplace;
import intrinsic.opt.BytecodePass;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class ScalarReplacePass implements BytecodePass {

    @Override
    public boolean appliesTo(Class<?> owner, Method method) {
        return method.getAnnotation(ScalarReplace.class) != null && Modifier.isStatic(method.getModifiers());
    }

    @Override
    public Optional<byte[]> transform(Class<?> owner, byte[] classBytes, Method method) {
        ScalarReplace ann = method.getAnnotation(ScalarReplace.class);
        if (ann == null || !Modifier.isStatic(method.getModifiers())) {
            return Optional.empty();
        }
        Set<String> whitelist = new HashSet<>();
        for (Class<?> t : ann.types()) {
            if (t != null) {
                whitelist.add(t.getName().replace('.', '/'));
            }
        }
        int maxIterations = Math.max(1, ann.maxIterations());

        String methodName = method.getName();
        String methodDesc = MethodType.methodType(method.getReturnType(), method.getParameterTypes()).descriptorString();

        byte[] current = classBytes;
        boolean changedAny = false;
        for (int iter = 0; iter < maxIterations; iter++) {
            ClassModel model = ClassFile.of().parse(current);
            Optional<MethodModel> mmOpt = findMethod(model, methodName, methodDesc);
            if (mmOpt.isEmpty()) {
                break;
            }
            MethodModel mm = mmOpt.get();
            Optional<CodeModel> codeOpt = mm.code();
            if (codeOpt.isEmpty()) {
                break;
            }
            CodeModel code = codeOpt.get();
            Analysis analysis = analyze(owner, code, whitelist);
            if (analysis.promotableGroups.isEmpty()) {
                break;
            }
            byte[] rewritten = rewrite(model, methodName, methodDesc, analysis);
            if (rewritten == null || Arrays.equals(rewritten, current)) {
                break;
            }
            current = rewritten;
            changedAny = true;
        }

        return changedAny ? Optional.of(current) : Optional.empty();
    }

    private static Optional<MethodModel> findMethod(ClassModel model, String name, String desc) {
        for (MethodModel mm : model.methods()) {
            if (mm.methodName().stringValue().equals(name)
                    && mm.methodTypeSymbol().descriptorString().equals(desc)) {
                return Optional.of(mm);
            }
        }
        return Optional.empty();
    }

    private static final int V_UNKNOWN = -1;
    private static final int V_NULL = -2;
    private static final int V_UNINIT = -3;

    private static final class AllocSite {
        final int id;
        final String ownerInternal;
        final int newIndex;
        boolean escaping;
        int groupId = -1;
        FieldLayout layout;
        InitInfo init;

        AllocSite(int id, String ownerInternal, int newIndex) {
            this.id = id;
            this.ownerInternal = ownerInternal;
            this.newIndex = newIndex;
        }
    }

    private record FieldLayout(String ownerInternal, List<FieldDesc> fields) {
    }

    private record FieldDesc(String ownerInternal, String name, String desc, TypeKind kind) {
        FieldDesc(String ownerInternal, String name, String desc) {
            this(ownerInternal, name, desc, TypeKind.fromDescriptor(desc));
        }
    }

    private record InitInfo(MethodTypeDesc desc, List<InitAction> actions) {
    }

    private interface InitAction {
    }

    private record PutFieldAction(FieldDesc field, int argIndex, ConstValue constValue) implements InitAction {
    }

    private record SuperInitAction(String owner, MethodTypeDesc desc) implements InitAction {
    }

    private record ConstValue(TypeKind kind, Object value) {
    }

    private static final class AllocationGroup {
        final int id;
        final String ownerInternal;
        final List<Integer> members = new ArrayList<>();
        boolean escaping;
        FieldLayout layout;

        AllocationGroup(int id, String ownerInternal) {
            this.id = id;
            this.ownerInternal = ownerInternal;
        }
    }

    private record Analysis(List<CodeElement> elements, Map<Integer, AllocSite> allocs,
                            Map<Integer, AllocationGroup> groups, Map<Integer, Integer> newIndexToAllocId,
                            Map<Integer, Integer> initInvokeIndexToAllocId,
                            Map<Integer, Integer> fieldAccessIndexToAllocId,
                            Map<Integer, Integer> refOnlyInstructionToAllocId, List<AllocationGroup> promotableGroups,
                            Map<Integer, AllocationGroup> allocIdToGroup, Map<Label, Integer> labelIndex,
                            IdentityHashMap<CodeElement, Integer> indexOf) {
    }

    private static final class SimState {
        final int[] locals;
        int[] stack;
        int sp;

        SimState(int maxLocals, int maxStack, int paramSlots) {
            this.locals = new int[maxLocals];
            Arrays.fill(this.locals, V_UNINIT);
            int filled = Math.clamp(paramSlots, 0, maxLocals);
            Arrays.fill(this.locals, 0, filled, V_UNKNOWN);
            this.stack = new int[Math.max(1, maxStack)];
            this.sp = 0;
        }

        SimState(int[] locals, int[] stack, int sp) {
            this.locals = locals;
            this.stack = stack;
            this.sp = sp;
        }

        SimState copy() {
            return new SimState(locals.clone(), stack.clone(), sp);
        }
    }

    private static Analysis analyze(Class<?> lookupOwner, CodeModel code, Set<String> whitelist) {
        List<CodeElement> elements = code.elementList();
        IdentityHashMap<CodeElement, Integer> indexOf = new IdentityHashMap<>();
        Map<Label, Integer> labelIndex = new HashMap<>();
        for (int i = 0; i < elements.size(); i++) {
            CodeElement e = elements.get(i);
            indexOf.put(e, i);
            if (e instanceof LabelTarget lt) {
                labelIndex.put(lt.label(), i);
            }
        }

        Map<Integer, AllocSite> allocs = new LinkedHashMap<>();
        Map<Integer, Integer> newIndexToAllocId = new HashMap<>();
        int nextAllocId = 0;
        for (int i = 0; i < elements.size(); i++) {
            CodeElement e = elements.get(i);
            if (e instanceof NewObjectInstruction neo) {
                String owner = neo.className().asInternalName();
                if (whitelist.isEmpty() || whitelist.contains(owner)) {
                    AllocSite site = new AllocSite(nextAllocId, owner, i);
                    allocs.put(nextAllocId, site);
                    newIndexToAllocId.put(i, nextAllocId);
                    nextAllocId++;
                }
            }
        }

        if (allocs.isEmpty()) {
            return new Analysis(elements, allocs, Map.of(), newIndexToAllocId, Map.of(), Map.of(), Map.of(), List.of(), Map.of(), labelIndex, indexOf);
        }
        // Bail out when exception handlers exist because the worklist only follows normal edges
        if (!code.exceptionHandlers().isEmpty()) {
            for (AllocSite site : allocs.values()) {
                site.escaping = true;
            }
            return new Analysis(elements, allocs, Map.of(), newIndexToAllocId, Map.of(), Map.of(), Map.of(), List.of(), Map.of(), labelIndex, indexOf);
        }

        for (AllocSite site : allocs.values()) {
            site.layout = resolveLayout(lookupOwner, site.ownerInternal);
            if (site.layout == null) {
                site.escaping = true;
                continue;
            }
            if (hasClassInitializerInHierarchy(lookupOwner, site.ownerInternal)) {
                site.escaping = true;
                continue;
            }
            site.init = null;
        }

        int maxLocals = code.parent().orElseThrow().findAttribute(java.lang.classfile.Attributes.code()).map(java.lang.classfile.attribute.CodeAttribute::maxLocals).orElse(256);
        int maxStack = code.parent().orElseThrow().findAttribute(java.lang.classfile.Attributes.code()).map(java.lang.classfile.attribute.CodeAttribute::maxStack).orElse(256);
        SimState[] inStates = new SimState[elements.size()];
        int paramSlots = 0;
        if (code.parent().isPresent()) {
            MethodModel mm = code.parent().get();
            if ((mm.flags().flagsMask() & ClassFile.ACC_STATIC) == 0) {
                paramSlots = 1;
            }
            for (var p : mm.methodTypeSymbol().parameterList()) {
                paramSlots += TypeKind.from(p).slotSize();
            }
        }
        SimState entry = new SimState(maxLocals, maxStack, paramSlots);
        inStates[0] = entry;

        Map<Integer, Integer> initInvokeIndexToAllocId = new HashMap<>();
        Map<Integer, Integer> fieldAccessIndexToAllocId = new HashMap<>();
        Map<Integer, Integer> refOnlyInstructionToAllocId = new HashMap<>();
        Set<Integer> escapingAllocIds = new HashSet<>();
        UnionFind uf = new UnionFind(nextAllocId);

        ArrayDeque<Integer> work = new ArrayDeque<>();
        work.add(0);

        int guard = 0;
        int guardLimit = elements.size() * 20 + 1000;
        while (!work.isEmpty()) {
            if (++guard > guardLimit) {
                for (AllocSite s : allocs.values()) s.escaping = true;
                break;
            }
            int i = work.pollFirst();
            if (i < 0 || i >= elements.size()) continue;
            SimState in = inStates[i];
            if (in == null) continue;

            SimResult res = simulate(elements, i, in, allocs, newIndexToAllocId, lookupOwner,
                    initInvokeIndexToAllocId, fieldAccessIndexToAllocId, refOnlyInstructionToAllocId, escapingAllocIds, labelIndex);
            if (res.bailout()) {
                for (AllocSite s : allocs.values()) s.escaping = true;
                break;
            }
            for (int succ : res.successors()) {
                if (succ < 0 || succ >= elements.size()) continue;
                MergeResult merged = mergeState(inStates[succ], res.out(), maxLocals, uf, allocs);
                if (merged.changed()) {
                    inStates[succ] = merged.state();
                    work.add(succ);
                } else if (inStates[succ] == null) {
                    inStates[succ] = merged.state();
                    work.add(succ);
                }
            }
        }

        // Reject merged groups when a different member from the group is still live at a NEW
        for (Map.Entry<Integer, Integer> entryNew : newIndexToAllocId.entrySet()) {
            int idx = entryNew.getKey();
            int allocId = entryNew.getValue();
            SimState st = inStates[idx];
            if (st == null) continue;
            int newRoot = uf.find(allocId);
            boolean aliasesLive = false;
            for (int localSlot = 0; localSlot < st.locals.length; localSlot++) {
                int v = st.locals[localSlot];
                if (isAllocRef(v) && uf.find(v) == newRoot
                        && isLocalLiveAfter(elements, labelIndex, idx + 1, localSlot)) {
                    aliasesLive = true;
                    break;
                }
            }
            if (!aliasesLive) {
                for (int k = 0; k < st.sp; k++) {
                    int v = st.stack[k];
                    if (isAllocRef(v) && uf.find(v) == newRoot) {
                        aliasesLive = true;
                        break;
                    }
                }
            }
            if (aliasesLive) {
                markEscaping(allocs, uf, newRoot);
            }
        }
        for (int bad : escapingAllocIds) {
            markEscaping(allocs, uf, bad);
        }
        for (AllocSite s : allocs.values()) {
            if (s.escaping) markEscaping(allocs, uf, s.id);
        }
        for (AllocSite s : allocs.values()) {
            if (s.layout == null) markEscaping(allocs, uf, s.id);
        }
        Map<Integer, AllocationGroup> groups = new LinkedHashMap<>();
        Map<Integer, AllocationGroup> allocIdToGroup = new HashMap<>();
        for (AllocSite s : allocs.values()) {
            int root = uf.find(s.id);
            AllocationGroup g = groups.get(root);
            if (g == null) {
                g = new AllocationGroup(root, s.ownerInternal);
                g.layout = s.layout;
                groups.put(root, g);
            }
            g.members.add(s.id);
            s.groupId = root;
            allocIdToGroup.put(s.id, g);
            if (s.escaping) g.escaping = true;
            if (!g.ownerInternal.equals(s.ownerInternal)) {
                g.escaping = true;
            }
            if (g.layout == null && s.layout != null) g.layout = s.layout;
        }

        List<AllocationGroup> promotable = new ArrayList<>();
        for (AllocationGroup g : groups.values()) {
            if (g.escaping || g.layout == null) continue;
            boolean ok = true;
            for (int member : g.members) {
                AllocSite s = allocs.get(member);
                if (s == null || s.escaping || s.layout == null || s.init == null) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                promotable.add(g);
            } else {
                g.escaping = true;
            }
        }

        return new Analysis(elements, allocs, groups, newIndexToAllocId, initInvokeIndexToAllocId,
                fieldAccessIndexToAllocId, refOnlyInstructionToAllocId, promotable, allocIdToGroup, labelIndex, indexOf);
    }

    private record UnionFind(int[] parent) {
            UnionFind(int n) {
                this(new int[n]);
                for (int i = 0; i < n; i++) {
                    parent[i] = i;
                }
            }
    
            int find(int x) {
                if (x < 0 || x >= parent.length) {
                    return x;
                }
                int p = parent[x];
                if (p == x) {
                    return x;
                }
                p = find(p);
                parent[x] = p;
                return p;
            }
    
            void union(int a, int b) {
                int ra = find(a);
                int rb = find(b);
                if (ra == rb) {
                    return;
                }
                if (ra < rb) {
                    parent[rb] = ra;
                } else {
                    parent[ra] = rb;
                }
            }
        }

    private record SimResult(SimState out, int[] successors, boolean bailout) {
    }

    private record MergeResult(SimState state, boolean changed) {
    }

    private static void markEscaping(Map<Integer, AllocSite> allocs, UnionFind uf, int allocId) {
        if (allocId < 0) {
            return;
        }
        int root = uf.find(allocId);
        for (AllocSite s : allocs.values()) {
            if (uf.find(s.id) == root) {
                s.escaping = true;
            }
        }
        AllocSite self = allocs.get(allocId);
        if (self != null) {
            self.escaping = true;
        }
    }

    private static SimResult simulate(
            List<CodeElement> elements,
            int index,
            SimState in,
            Map<Integer, AllocSite> allocs,
            Map<Integer, Integer> newIndexToAllocId,
            Class<?> lookupOwner,
            Map<Integer, Integer> initInvokeIndexToAllocId,
            Map<Integer, Integer> fieldAccessIndexToAllocId,
            Map<Integer, Integer> refOnlyInstructionToAllocId,
            Set<Integer> escapingAllocIds,
            Map<Label, Integer> labelIndex) {

        CodeElement el = elements.get(index);
        SimState out = in.copy();
        int next = index + 1;

        if (!(el instanceof Instruction ins)) {
            if (el instanceof LabelTarget) {
                return new SimResult(out, new int[]{next}, false);
            }
            return new SimResult(out, new int[]{next}, false);
        }

        Opcode op = ins.opcode();
        try {
            if (op == Opcode.ACONST_NULL) {
                push(out, V_NULL);
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.ALOAD || op == Opcode.ALOAD_W) {
                int slot = ((LoadInstruction) ins).slot();
                int v = loadLocal(out, slot);
                push(out, v);
                if (isAllocRef(v)) {
                    refOnlyInstructionToAllocId.put(index, v);
                }
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.ALOAD_0 || op == Opcode.ALOAD_1 || op == Opcode.ALOAD_2 || op == Opcode.ALOAD_3) {
                int slot = op.ordinal() - Opcode.ALOAD_0.ordinal();
                int v = loadLocal(out, slot);
                push(out, v);
                if (isAllocRef(v)) {
                    refOnlyInstructionToAllocId.put(index, v);
                }
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.ASTORE || op == Opcode.ASTORE_W) {
                int slot = ((StoreInstruction) ins).slot();
                int v = pop(out);
                storeLocal(out, slot, v);
                if (isAllocRef(v)) {
                    refOnlyInstructionToAllocId.put(index, v);
                }
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.ASTORE_0 || op == Opcode.ASTORE_1 || op == Opcode.ASTORE_2 || op == Opcode.ASTORE_3) {
                int slot = op.ordinal() - Opcode.ASTORE_0.ordinal();
                int v = pop(out);
                storeLocal(out, slot, v);
                if (isAllocRef(v)) {
                    refOnlyInstructionToAllocId.put(index, v);
                }
                return new SimResult(out, new int[]{next}, false);
            }
            if (isLoadOp(op)) {
                handleLoad(op, out);
                return new SimResult(out, new int[]{next}, false);
            }
            if (isStoreOp(op)) {
                handleStore(op, ins, out);
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.DUP) {
                int v = pop(out);
                push(out, v);
                push(out, v);
                if (isAllocRef(v)) {
                    refOnlyInstructionToAllocId.put(index, v);
                }
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.POP) {
                int v = pop(out);
                if (isAllocRef(v)) {
                    refOnlyInstructionToAllocId.put(index, v);
                }
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.POP2) {
                int v2 = pop(out);
                int v1 = pop(out);
                if (isAllocRef(v1) || isAllocRef(v2)) {
                    return new SimResult(out, new int[0], true);
                }
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.DUP_X1 || op == Opcode.DUP_X2 || op == Opcode.DUP2 || op == Opcode.DUP2_X1 || op == Opcode.DUP2_X2 || op == Opcode.SWAP) {
                return new SimResult(out, new int[0], true);
            }
            if (op == Opcode.NEW) {
                Integer allocId = newIndexToAllocId.get(index);
                if (allocId != null) {
                    push(out, allocId);
                    refOnlyInstructionToAllocId.put(index, allocId);
                } else {
                    push(out, V_UNKNOWN);
                }
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.GETFIELD) {
                FieldInstruction fi = (FieldInstruction) ins;
                int receiver = pop(out);
                if (isAllocRef(receiver)) {
                    if (isAllowedFieldAccess(lookupOwner, allocs, receiver, fi.owner().asInternalName(), fi.name().stringValue(), fi.type().stringValue())) {
                        fieldAccessIndexToAllocId.put(index, receiver);
                        refOnlyInstructionToAllocId.put(index, receiver);
                    } else {
                        escapingAllocIds.add(receiver);
                    }
                }
                pushType(out, TypeKind.fromDescriptor(fi.type().stringValue()));
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.PUTFIELD) {
                FieldInstruction fi = (FieldInstruction) ins;
                TypeKind kind = TypeKind.fromDescriptor(fi.type().stringValue());
                int value = popType(out, kind);
                int receiver = pop(out);
                if (isAllocRef(receiver)) {
                    if (isAllowedFieldAccess(lookupOwner, allocs, receiver, fi.owner().asInternalName(), fi.name().stringValue(), fi.type().stringValue()) && !isAllocRef(value)) {
                        fieldAccessIndexToAllocId.put(index, receiver);
                        refOnlyInstructionToAllocId.put(index, receiver);
                    } else {
                        escapingAllocIds.add(receiver);
                        if (isAllocRef(value)) {
                            escapingAllocIds.add(value);
                        }
                    }
                } else if (isAllocRef(value)) {
                    escapingAllocIds.add(value);
                }
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.GETSTATIC) {
                FieldInstruction fi = (FieldInstruction) ins;
                pushType(out, TypeKind.fromDescriptor(fi.type().stringValue()));
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.PUTSTATIC) {
                FieldInstruction fi = (FieldInstruction) ins;
                TypeKind kind = TypeKind.fromDescriptor(fi.type().stringValue());
                int v = popType(out, kind);
                if (isAllocRef(v)) {
                    escapingAllocIds.add(v);
                }
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.INVOKESPECIAL || op == Opcode.INVOKEVIRTUAL || op == Opcode.INVOKEINTERFACE || op == Opcode.INVOKESTATIC) {
                InvokeInstruction ii = (InvokeInstruction) ins;
                MethodTypeDesc mtd = ii.typeSymbol();
                List<TypeKind> argKinds = new ArrayList<>();
                for (var p : mtd.parameterList()) {
                    argKinds.add(TypeKind.from(p));
                }
                int[] argVals = new int[argKinds.size()];
                for (int k = argKinds.size() - 1; k >= 0; k--) {
                    argVals[k] = popType(out, argKinds.get(k));
                }
                if (op != Opcode.INVOKESTATIC) {
                    int receiver = pop(out);
                    if (isAllocRef(receiver)) {
                        if (isAllowedInit(allocs, receiver, ii, op)) {
                            if (verifyAndRecordInit(lookupOwner, allocs, receiver, ii)) {
                                initInvokeIndexToAllocId.put(index, receiver);
                                refOnlyInstructionToAllocId.put(index, receiver);
                            } else {
                                escapingAllocIds.add(receiver);
                            }
                        } else {
                            escapingAllocIds.add(receiver);
                        }
                    }
                }
                for (int v : argVals) {
                    if (isAllocRef(v)) {
                        // Inlined init still pops every argument into temp slots, so args must stay materialized
                        escapingAllocIds.add(v);
                    }
                }
                TypeKind ret = TypeKind.from(mtd.returnType());
                if (ret != TypeKind.VOID) {
                    pushType(out, ret);
                }
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.INVOKEDYNAMIC) {
                return new SimResult(out, new int[0], true);
            }
            if (op == Opcode.IFNULL || op == Opcode.IFNONNULL) {
                int v = pop(out);
                if (isAllocRef(v)) {
                    refOnlyInstructionToAllocId.put(index, v);
                }
                int target = labelIndex.getOrDefault(((BranchInstruction) ins).target(), -1);
                return new SimResult(out, new int[]{next, target}, false);
            }
            if (op == Opcode.IFEQ || op == Opcode.IFNE || op == Opcode.IFLT || op == Opcode.IFGE || op == Opcode.IFGT || op == Opcode.IFLE) {
                pop(out);
                int target = labelIndex.getOrDefault(((BranchInstruction) ins).target(), -1);
                return new SimResult(out, new int[]{next, target}, false);
            }
            if (op == Opcode.IF_ICMPEQ || op == Opcode.IF_ICMPNE || op == Opcode.IF_ICMPLT || op == Opcode.IF_ICMPGE || op == Opcode.IF_ICMPGT || op == Opcode.IF_ICMPLE
                    || op == Opcode.IF_ACMPEQ || op == Opcode.IF_ACMPNE) {
                int b = pop(out);
                int a = pop(out);
                if ((op == Opcode.IF_ACMPEQ || op == Opcode.IF_ACMPNE) && (isAllocRef(a) || isAllocRef(b))) {
                    if (isAllocRef(a)) escapingAllocIds.add(a);
                    if (isAllocRef(b)) escapingAllocIds.add(b);
                }
                int target = labelIndex.getOrDefault(((BranchInstruction) ins).target(), -1);
                return new SimResult(out, new int[]{next, target}, false);
            }
            if (op == Opcode.GOTO || op == Opcode.GOTO_W) {
                int target = labelIndex.getOrDefault(((BranchInstruction) ins).target(), -1);
                return new SimResult(out, new int[]{target}, false);
            }
            if (op == Opcode.RETURN) {
                return new SimResult(out, new int[0], false);
            }
            if (op == Opcode.IRETURN || op == Opcode.FRETURN || op == Opcode.ARETURN) {
                int v = pop(out);
                if (op == Opcode.ARETURN && isAllocRef(v)) {
                    escapingAllocIds.add(v);
                }
                return new SimResult(out, new int[0], false);
            }
            if (op == Opcode.LRETURN || op == Opcode.DRETURN) {
                pop(out);
                pop(out);
                return new SimResult(out, new int[0], false);
            }
            if (op == Opcode.ATHROW) {
                int v = pop(out);
                if (isAllocRef(v)) {
                    escapingAllocIds.add(v);
                }
                return new SimResult(out, new int[0], false);
            }
            if (op == Opcode.CHECKCAST) {
                int v = pop(out);
                if (isAllocRef(v)) {
                    escapingAllocIds.add(v);
                }
                push(out, v);
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.INSTANCEOF) {
                int v = pop(out);
                if (isAllocRef(v)) {
                    escapingAllocIds.add(v);
                }
                push(out, V_UNKNOWN);
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.ARRAYLENGTH) {
                int v = pop(out);
                if (isAllocRef(v)) {
                    escapingAllocIds.add(v);
                }
                push(out, V_UNKNOWN);
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.MONITORENTER || op == Opcode.MONITOREXIT) {
                int v = pop(out);
                if (isAllocRef(v)) {
                    escapingAllocIds.add(v);
                }
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.AASTORE) {
                int value = pop(out);
                pop(out);
                int arr = pop(out);
                if (isAllocRef(value)) escapingAllocIds.add(value);
                if (isAllocRef(arr)) escapingAllocIds.add(arr);
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.AALOAD) {
                pop(out);
                int arr = pop(out);
                if (isAllocRef(arr)) escapingAllocIds.add(arr);
                push(out, V_UNKNOWN);
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.ANEWARRAY) {
                pop(out);
                push(out, V_UNKNOWN);
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.NEWARRAY) {
                pop(out);
                push(out, V_UNKNOWN);
                return new SimResult(out, new int[]{next}, false);
            }
            if (op == Opcode.MULTIANEWARRAY) {
                return new SimResult(out, new int[0], true);
            }

            if (op == Opcode.TABLESWITCH || op == Opcode.LOOKUPSWITCH) {
                List<Integer> targets = new ArrayList<>();
                if (ins instanceof TableSwitchInstruction sw) {
                    for (var c : sw.cases()) {
                        targets.add(labelIndex.getOrDefault(c.target(), -1));
                    }
                    targets.add(labelIndex.getOrDefault(sw.defaultTarget(), -1));
                } else if (ins instanceof LookupSwitchInstruction sw) {
                    for (var c : sw.cases()) {
                        targets.add(labelIndex.getOrDefault(c.target(), -1));
                    }
                    targets.add(labelIndex.getOrDefault(sw.defaultTarget(), -1));
                } else {
                    return new SimResult(out, new int[0], true);
                }
                pop(out);
                int[] arr = new int[targets.size()];
                for (int t = 0; t < targets.size(); t++) arr[t] = targets.get(t);
                return new SimResult(out, arr, false);
            }

            if (handleSimpleStackOp(op, out)) {
                return new SimResult(out, new int[]{next}, false);
            }

            return new SimResult(out, new int[0], true);
        } catch (Throwable t) {
            return new SimResult(out, new int[0], true);
        }
    }

    private static boolean isLocalLiveAfter(List<CodeElement> elements, Map<Label, Integer> labelIndex,
                                            int startIdx, int targetSlot) {
        if (startIdx < 0 || startIdx >= elements.size()) return false;
        boolean[] visited = new boolean[elements.size()];
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        queue.add(startIdx);
        while (!queue.isEmpty()) {
            int i = queue.pollFirst();
            if (i < 0 || i >= elements.size() || visited[i]) continue;
            visited[i] = true;
            CodeElement el = elements.get(i);
            if (!(el instanceof Instruction ins)) {
                queue.add(i + 1);
                continue;
            }
            if (ins instanceof LoadInstruction li && li.slot() == targetSlot) {
                return true;
            }
            if (ins instanceof StoreInstruction si && si.slot() == targetSlot) {
                continue;
            }
            if (ins instanceof StoreInstruction si && si.slot() == targetSlot - 1
                    && (si.opcode() == Opcode.LSTORE || si.opcode() == Opcode.LSTORE_0
                    || si.opcode() == Opcode.LSTORE_1 || si.opcode() == Opcode.LSTORE_2
                    || si.opcode() == Opcode.LSTORE_3 || si.opcode() == Opcode.LSTORE_W
                    || si.opcode() == Opcode.DSTORE || si.opcode() == Opcode.DSTORE_0
                    || si.opcode() == Opcode.DSTORE_1 || si.opcode() == Opcode.DSTORE_2
                    || si.opcode() == Opcode.DSTORE_3 || si.opcode() == Opcode.DSTORE_W)) {
                continue;
            }
            Opcode op = ins.opcode();
            if (op == Opcode.RETURN || op == Opcode.IRETURN || op == Opcode.LRETURN
                    || op == Opcode.FRETURN || op == Opcode.DRETURN || op == Opcode.ARETURN
                    || op == Opcode.ATHROW) {
                continue;
            }
            if (ins instanceof BranchInstruction bi) {
                Integer target = labelIndex.get(bi.target());
                if (target != null) queue.add(target);
                if (op != Opcode.GOTO && op != Opcode.GOTO_W) {
                    queue.add(i + 1);
                }
                continue;
            }
            if (ins instanceof LookupSwitchInstruction ls) {
                Integer def = labelIndex.get(ls.defaultTarget());
                if (def != null) queue.add(def);
                for (var sc : ls.cases()) {
                    Integer t = labelIndex.get(sc.target());
                    if (t != null) queue.add(t);
                }
                continue;
            }
            if (ins instanceof TableSwitchInstruction ts) {
                Integer def = labelIndex.get(ts.defaultTarget());
                if (def != null) queue.add(def);
                for (var sc : ts.cases()) {
                    Integer t = labelIndex.get(sc.target());
                    if (t != null) queue.add(t);
                }
                continue;
            }
            queue.add(i + 1);
        }
        return false;
    }

    private static boolean isAllocRef(int v) {
        return v >= 0;
    }

        private static void push(SimState s, int v) {
        if (s.sp >= s.stack.length) {
            int newCap = Math.max(s.stack.length * 2, s.sp + 1);
            if (newCap > 65536) {
                throw new IllegalStateException("ScalarReplacePass simulated stack overflow");
            }
            s.stack = Arrays.copyOf(s.stack, newCap);
        }
        s.stack[s.sp++] = v;
    }

    private static int pop(SimState s) {
        if (s.sp <= 0) {
            return V_UNKNOWN;
        }
        return s.stack[--s.sp];
    }

    private static int loadLocal(SimState s, int slot) {
        if (slot < 0 || slot >= s.locals.length) {
            return V_UNKNOWN;
        }
        return s.locals[slot];
    }

    private static void storeLocal(SimState s, int slot, int v) {
        if (slot < 0 || slot >= s.locals.length) {
            return;
        }
        s.locals[slot] = v;
    }

    private static void pushType(SimState s, TypeKind kind) {
        if (kind == TypeKind.VOID) {
            return;
        }
        push(s, V_UNKNOWN);
        if (kind.slotSize() == 2) {
            push(s, V_UNKNOWN);
        }
    }

    private static int popType(SimState s, TypeKind kind) {
        if (kind == TypeKind.VOID) {
            return V_UNKNOWN;
        }
        if (kind.slotSize() == 2) {
            pop(s);
            return pop(s);
        }
        return pop(s);
    }

    private static boolean isLoadOp(Opcode op) {
        return op == Opcode.ILOAD || op == Opcode.ILOAD_W
                || op == Opcode.LLOAD || op == Opcode.LLOAD_W
                || op == Opcode.FLOAD || op == Opcode.FLOAD_W
                || op == Opcode.DLOAD || op == Opcode.DLOAD_W
                || (op.ordinal() >= Opcode.ILOAD_0.ordinal() && op.ordinal() <= Opcode.ILOAD_3.ordinal())
                || (op.ordinal() >= Opcode.LLOAD_0.ordinal() && op.ordinal() <= Opcode.LLOAD_3.ordinal())
                || (op.ordinal() >= Opcode.FLOAD_0.ordinal() && op.ordinal() <= Opcode.FLOAD_3.ordinal())
                || (op.ordinal() >= Opcode.DLOAD_0.ordinal() && op.ordinal() <= Opcode.DLOAD_3.ordinal());
    }

    private static boolean isStoreOp(Opcode op) {
        return op == Opcode.ISTORE || op == Opcode.ISTORE_W
                || op == Opcode.LSTORE || op == Opcode.LSTORE_W
                || op == Opcode.FSTORE || op == Opcode.FSTORE_W
                || op == Opcode.DSTORE || op == Opcode.DSTORE_W
                || (op.ordinal() >= Opcode.ISTORE_0.ordinal() && op.ordinal() <= Opcode.ISTORE_3.ordinal())
                || (op.ordinal() >= Opcode.LSTORE_0.ordinal() && op.ordinal() <= Opcode.LSTORE_3.ordinal())
                || (op.ordinal() >= Opcode.FSTORE_0.ordinal() && op.ordinal() <= Opcode.FSTORE_3.ordinal())
                || (op.ordinal() >= Opcode.DSTORE_0.ordinal() && op.ordinal() <= Opcode.DSTORE_3.ordinal());
    }

    private static void handleLoad(Opcode op, SimState out) {
        if (op == Opcode.ILOAD || op == Opcode.ILOAD_W || op == Opcode.FLOAD || op == Opcode.FLOAD_W) {
            push(out, V_UNKNOWN);
            return;
        }
        if (op == Opcode.LLOAD || op == Opcode.LLOAD_W || op == Opcode.DLOAD || op == Opcode.DLOAD_W) {
            push(out, V_UNKNOWN);
            push(out, V_UNKNOWN);
            return;
        }
        if (op.ordinal() >= Opcode.ILOAD_0.ordinal() && op.ordinal() <= Opcode.ILOAD_3.ordinal()) {
            push(out, V_UNKNOWN);
            return;
        }
        if (op.ordinal() >= Opcode.FLOAD_0.ordinal() && op.ordinal() <= Opcode.FLOAD_3.ordinal()) {
            push(out, V_UNKNOWN);
            return;
        }
        if (op.ordinal() >= Opcode.LLOAD_0.ordinal() && op.ordinal() <= Opcode.LLOAD_3.ordinal()) {
            push(out, V_UNKNOWN);
            push(out, V_UNKNOWN);
            return;
        }
        if (op.ordinal() >= Opcode.DLOAD_0.ordinal() && op.ordinal() <= Opcode.DLOAD_3.ordinal()) {
            push(out, V_UNKNOWN);
            push(out, V_UNKNOWN);
        }
    }

    private static void handleStore(Opcode op, Instruction ins, SimState out) {
        int slot;
        if (ins instanceof StoreInstruction si) {
            slot = si.slot();
        } else {
            slot = inferSlot(op);
        }
        if (op == Opcode.ISTORE || op == Opcode.ISTORE_W || op == Opcode.FSTORE || op == Opcode.FSTORE_W
                || (op.ordinal() >= Opcode.ISTORE_0.ordinal() && op.ordinal() <= Opcode.ISTORE_3.ordinal())
                || (op.ordinal() >= Opcode.FSTORE_0.ordinal() && op.ordinal() <= Opcode.FSTORE_3.ordinal())) {
            pop(out);
            storeLocal(out, slot, V_UNKNOWN);
            return;
        }
        if (op == Opcode.LSTORE || op == Opcode.LSTORE_W || op == Opcode.DSTORE || op == Opcode.DSTORE_W
                || (op.ordinal() >= Opcode.LSTORE_0.ordinal() && op.ordinal() <= Opcode.LSTORE_3.ordinal())
                || (op.ordinal() >= Opcode.DSTORE_0.ordinal() && op.ordinal() <= Opcode.DSTORE_3.ordinal())) {
            pop(out);
            pop(out);
            storeLocal(out, slot, V_UNKNOWN);
            storeLocal(out, slot + 1, V_UNKNOWN);
        }
    }

    private static int inferSlot(Opcode op) {
        if (op.ordinal() >= Opcode.ISTORE_0.ordinal() && op.ordinal() <= Opcode.ISTORE_3.ordinal()) {
            return op.ordinal() - Opcode.ISTORE_0.ordinal();
        }
        if (op.ordinal() >= Opcode.LSTORE_0.ordinal() && op.ordinal() <= Opcode.LSTORE_3.ordinal()) {
            return op.ordinal() - Opcode.LSTORE_0.ordinal();
        }
        if (op.ordinal() >= Opcode.FSTORE_0.ordinal() && op.ordinal() <= Opcode.FSTORE_3.ordinal()) {
            return op.ordinal() - Opcode.FSTORE_0.ordinal();
        }
        if (op.ordinal() >= Opcode.DSTORE_0.ordinal() && op.ordinal() <= Opcode.DSTORE_3.ordinal()) {
            return op.ordinal() - Opcode.DSTORE_0.ordinal();
        }
        return 0;
    }

    private static boolean handleSimpleStackOp(Opcode op, SimState out) {
        switch (op) {
            case NOP -> {
                return true;
            }
            case ACONST_NULL -> {
                push(out, V_NULL);
                return true;
            }
            case ICONST_M1, ICONST_0, ICONST_1, ICONST_2, ICONST_3, ICONST_4, ICONST_5,
                 BIPUSH, SIPUSH -> {
                push(out, V_UNKNOWN);
                return true;
            }
            case LCONST_0, LCONST_1 -> {
                push(out, V_UNKNOWN);
                push(out, V_UNKNOWN);
                return true;
            }
            case FCONST_0, FCONST_1, FCONST_2 -> {
                push(out, V_UNKNOWN);
                return true;
            }
            case DCONST_0, DCONST_1 -> {
                push(out, V_UNKNOWN);
                push(out, V_UNKNOWN);
                return true;
            }
            case LDC, LDC_W -> {
                push(out, V_UNKNOWN);
                return true;
            }
            case LDC2_W -> {
                push(out, V_UNKNOWN);
                push(out, V_UNKNOWN);
                return true;
            }
            case IALOAD, BALOAD, CALOAD, SALOAD, FALOAD -> {
                pop(out);
                pop(out);
                push(out, V_UNKNOWN);
                return true;
            }
            case LALOAD, DALOAD -> {
                pop(out);
                pop(out);
                push(out, V_UNKNOWN);
                push(out, V_UNKNOWN);
                return true;
            }
            case IASTORE, BASTORE, CASTORE, SASTORE, FASTORE -> {
                pop(out);
                pop(out);
                pop(out);
                return true;
            }
            case LASTORE, DASTORE -> {
                pop(out);
                pop(out);
                pop(out);
                pop(out);
                return true;
            }
            case IADD, ISUB, IMUL, IDIV, IREM, IAND, IOR, IXOR, ISHL, ISHR, IUSHR,
                 FADD, FSUB, FMUL, FDIV, FREM -> {
                pop(out);
                pop(out);
                push(out, V_UNKNOWN);
                return true;
            }
            case LADD, LSUB, LMUL, LDIV, LREM, LAND, LOR, LXOR,
                 DADD, DSUB, DMUL, DDIV, DREM -> {
                pop(out); pop(out); pop(out); pop(out);
                push(out, V_UNKNOWN); push(out, V_UNKNOWN);
                return true;
            }
            case LSHL, LSHR, LUSHR -> {
                pop(out);
                pop(out); pop(out);
                push(out, V_UNKNOWN); push(out, V_UNKNOWN);
                return true;
            }
            case INEG, FNEG -> {
                pop(out);
                push(out, V_UNKNOWN);
                return true;
            }
            case LNEG, DNEG -> {
                pop(out); pop(out);
                push(out, V_UNKNOWN); push(out, V_UNKNOWN);
                return true;
            }
            case IINC -> {
                return true;
            }
            case I2L, I2D, F2L, F2D -> {
                pop(out);
                push(out, V_UNKNOWN); push(out, V_UNKNOWN);
                return true;
            }
            case L2I, L2F, D2I, D2F -> {
                pop(out); pop(out);
                push(out, V_UNKNOWN);
                return true;
            }
            case I2F, I2B, I2C, I2S, F2I -> {
                pop(out);
                push(out, V_UNKNOWN);
                return true;
            }
            case L2D, D2L -> {
                pop(out); pop(out);
                push(out, V_UNKNOWN); push(out, V_UNKNOWN);
                return true;
            }
            case LCMP -> {
                pop(out); pop(out); pop(out); pop(out);
                push(out, V_UNKNOWN);
                return true;
            }
            case FCMPL, FCMPG -> {
                pop(out); pop(out);
                push(out, V_UNKNOWN);
                return true;
            }
            case DCMPL, DCMPG -> {
                pop(out); pop(out); pop(out); pop(out);
                push(out, V_UNKNOWN);
                return true;
            }
            default -> {
                return false;
            }
        }
    }


    private static MergeResult mergeState(SimState existing, SimState incoming, int maxLocals,
                                          UnionFind uf, Map<Integer, AllocSite> allocs) {
        if (existing == null) {
            return new MergeResult(incoming.copy(), true);
        }
        boolean changed = false;
        int[] locals = existing.locals.clone();
        int[] stack = existing.stack.clone();
        int sp = existing.sp;

        if (incoming.sp != sp) {
            for (int i = 0; i < sp && i < stack.length; i++) {
                if (isAllocRef(stack[i])) {
                    AllocSite s = allocs.get(stack[i]);
                    if (s != null) s.escaping = true;
                }
            }
            for (int i = 0; i < incoming.sp && i < incoming.stack.length; i++) {
                if (isAllocRef(incoming.stack[i])) {
                    AllocSite s = allocs.get(incoming.stack[i]);
                    if (s != null) s.escaping = true;
                }
            }
            return new MergeResult(existing, false);
        }

        for (int i = 0; i < maxLocals; i++) {
            int a = locals[i];
            int b = incoming.locals[i];
            int m = mergeValue(a, b, uf, allocs);
            if (m != a) {
                locals[i] = m;
                changed = true;
            }
        }
        for (int i = 0; i < sp; i++) {
            int a = stack[i];
            int b = incoming.stack[i];
            int m = mergeValue(a, b, uf, allocs);
            if (m != a) {
                stack[i] = m;
                changed = true;
            }
        }
        if (!changed) {
            return new MergeResult(existing, false);
        }
        return new MergeResult(new SimState(locals, stack, sp), true);
    }

    private static int mergeValue(int a, int b, UnionFind uf, Map<Integer, AllocSite> allocs) {
        if (a == b) {
            return a;
        }
        if (a == V_UNINIT) {
            return b;
        }
        if (b == V_UNINIT) {
            return a;
        }
        if (isAllocRef(a) && isAllocRef(b)) {
            AllocSite sa = allocs.get(a);
            AllocSite sb = allocs.get(b);
            if (sa != null && sb != null && sa.ownerInternal.equals(sb.ownerInternal) && sa.layout != null && sb.layout != null) {
                uf.union(a, b);
                return uf.find(a);
            }
            if (sa != null) sa.escaping = true;
            if (sb != null) sb.escaping = true;
            return V_UNKNOWN;
        }
        if (isAllocRef(a) || isAllocRef(b)) {
            int ref = isAllocRef(a) ? a : b;
            AllocSite s = allocs.get(ref);
            if (s != null) {
                s.escaping = true;
            }
            return V_UNKNOWN;
        }
        if (a == V_NULL || b == V_NULL) {
            return V_UNKNOWN;
        }
        return V_UNKNOWN;
    }

    private static boolean isAllowedFieldAccess(Class<?> lookupOwner, Map<Integer, AllocSite> allocs, int receiverAllocId,
                                                String ownerInternal, String name, String desc) {
        AllocSite site = allocs.get(receiverAllocId);
        if (site == null || site.layout == null) {
            return false;
        }
        for (FieldDesc f : site.layout.fields()) {
            if (f.name().equals(name) && f.desc().equals(desc) && isSameOrSuper(lookupOwner, ownerInternal, site.ownerInternal)) {
                if (f.ownerInternal().equals(ownerInternal)) {
                    return true;
                }
            }
        }
        for (FieldDesc f : site.layout.fields()) {
            if (f.name().equals(name) && f.desc().equals(desc) && f.ownerInternal().equals(ownerInternal)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSameOrSuper(Class<?> lookupOwner, String ownerInternal, String allocOwnerInternal) {
        return ownerInternal.equals(allocOwnerInternal) || isSuperOf(lookupOwner, ownerInternal, allocOwnerInternal);
    }

    private static boolean isSuperOf(Class<?> lookupOwner, String maybeSuper, String subInternal) {
        Class<?> sub = tryLoadClass(lookupOwner, subInternal);
        if (sub == null) {
            return false;
        }
        Class<?> sup = sub.getSuperclass();
        while (sup != null && sup != Object.class) {
            if (sup.getName().replace('.', '/').equals(maybeSuper)) {
                return true;
            }
            sup = sup.getSuperclass();
        }
        return false;
    }

    private static boolean isAllowedInit(Map<Integer, AllocSite> allocs, int receiverAllocId, InvokeInstruction ii, Opcode op) {
        if (op != Opcode.INVOKESPECIAL) {
            return false;
        }
        if (!ii.name().stringValue().equals("<init>")) {
            return false;
        }
        AllocSite site = allocs.get(receiverAllocId);
        if (site == null) {
            return false;
        }
        String owner = ii.owner().asInternalName();
        return owner.equals(site.ownerInternal);
    }

    private static Class<?> tryLoadClass(Class<?> lookupOwner, String internalName) {
        String name = internalName.replace('/', '.');
        if (lookupOwner != null && lookupOwner.getClassLoader() != null) {
            try {
                return Class.forName(name, false, lookupOwner.getClassLoader());
            } catch (Throwable ignored) {
            }
        }
        try {
            return Class.forName(name, false, Thread.currentThread().getContextClassLoader());
        } catch (Throwable ignored) {
        }
        try {
            return Class.forName(name, false, ScalarReplacePass.class.getClassLoader());
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static byte[] readClassBytes(Class<?> lookupOwner, String internalName) {
        String resource = "/" + internalName + ".class";
        try (var in = ScalarReplacePass.class.getResourceAsStream(resource)) {
            if (in != null) {
                return in.readAllBytes();
            }
        } catch (Throwable ignored) {
        }
        if (lookupOwner != null) {
            try (var in = lookupOwner.getResourceAsStream(resource)) {
                if (in != null) {
                    return in.readAllBytes();
                }
            } catch (Throwable ignored) {
            }
            ClassLoader cl = lookupOwner.getClassLoader();
            if (cl != null) {
                try (var in = cl.getResourceAsStream(internalName + ".class")) {
                    if (in != null) {
                        return in.readAllBytes();
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        ClassLoader scl = ClassLoader.getSystemClassLoader();
        if (scl != null) {
            try (var in = scl.getResourceAsStream(internalName + ".class")) {
                if (in != null) {
                    return in.readAllBytes();
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean hasClassInitializerInHierarchy(Class<?> lookupOwner, String ownerInternal) {
        ArrayDeque<String> queue = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        queue.add(ownerInternal);
        while (!queue.isEmpty()) {
            String current = queue.pollFirst();
            if (current == null || "java/lang/Object".equals(current) || !seen.add(current)) {
                continue;
            }
            byte[] bytes = readClassBytes(lookupOwner, current);
            if (bytes == null) {
                return true;
            }
            try {
                ClassModel cm = ClassFile.of().parse(bytes);
                for (MethodModel mm : cm.methods()) {
                    if ("<clinit>".equals(mm.methodName().stringValue())) {
                        return true;
                    }
                }
                cm.superclass().map(ClassEntry::asInternalName).ifPresent(queue::add);
                for (ClassEntry iface : cm.interfaces()) {
                    queue.add(iface.asInternalName());
                }
            } catch (Throwable t) {
                return true;
            }
        }
        return false;
    }

    private static FieldLayout resolveLayout(Class<?> lookupOwner, String ownerInternal) {
        byte[] bytes = readClassBytes(lookupOwner, ownerInternal);
        if (bytes == null) {
            return null;
        }
        try {
            ClassModel cm = ClassFile.of().parse(bytes);
            String superName = cm.superclass().map(ClassEntry::asInternalName).orElse("java/lang/Object");
            List<FieldDesc> fields = new ArrayList<>();
            if (!"java/lang/Object".equals(superName)) {
                FieldLayout superLayout = resolveLayout(lookupOwner, superName);
                if (superLayout == null) {
                    return null;
                }
                fields.addAll(superLayout.fields);
            }
            for (FieldModel fm : cm.fields()) {
                int flags = fm.flags().flagsMask();
                if ((flags & java.lang.reflect.Modifier.STATIC) != 0) {
                    continue;
                }
                fields.add(new FieldDesc(ownerInternal, fm.fieldName().stringValue(), fm.fieldTypeSymbol().descriptorString()));
            }
            return new FieldLayout(ownerInternal, List.copyOf(fields));
        } catch (Throwable t) {
            return null;
        }
    }

    private static final int V_SELF = -100;
    private static final int V_ARG_BASE = -1000;

    private static boolean verifyAndRecordInit(Class<?> lookupOwner, Map<Integer, AllocSite> allocs, int receiverAllocId, InvokeInstruction invoke) {
        AllocSite site = allocs.get(receiverAllocId);
        if (site == null || site.layout == null) {
            return false;
        }
        if (site.init != null) {
            return site.init.desc().descriptorString().equals(invoke.typeSymbol().descriptorString());
        }
        byte[] bytes = readClassBytes(lookupOwner, site.ownerInternal);
        if (bytes == null) {
            return false;
        }
        try {
            ClassModel cm = ClassFile.of().parse(bytes);
            MethodModel ctor = null;
            for (MethodModel mm : cm.methods()) {
                if (mm.methodName().stringValue().equals("<init>")
                        && mm.methodTypeSymbol().descriptorString().equals(invoke.typeSymbol().descriptorString())) {
                    ctor = mm;
                    break;
                }
            }
            if (ctor == null) {
                return false;
            }
            Optional<CodeModel> codeOpt = ctor.code();
            if (codeOpt.isEmpty()) {
                return false;
            }
            CodeModel code = codeOpt.get();
            if (!code.exceptionHandlers().isEmpty()) {
                return false;
            }

            List<CodeElement> elements = code.elementList();
            List<InitAction> actions = new ArrayList<>();
            boolean sawSuperInit = false;
            String superName = cm.superclass().map(ClassEntry::asInternalName).orElse("java/lang/Object");

            int[] locals = new int[Math.max(1, code.parent().orElseThrow().findAttribute(java.lang.classfile.Attributes.code()).map(java.lang.classfile.attribute.CodeAttribute::maxLocals).orElse(256))];
            Arrays.fill(locals, V_UNKNOWN);
            locals[0] = V_SELF;
            List<TypeKind> argKinds = new ArrayList<>();
            int slot = 1;
            for (var p : invoke.typeSymbol().parameterList()) {
                TypeKind k = TypeKind.from(p);
                argKinds.add(k);
                if (slot < locals.length) {
                    locals[slot] = V_ARG_BASE - (argKinds.size() - 1);
                }
                slot += k.slotSize();
            }

            int[] stack = new int[Math.max(1, code.parent().orElseThrow().findAttribute(java.lang.classfile.Attributes.code()).map(java.lang.classfile.attribute.CodeAttribute::maxStack).orElse(256))];
            int sp = 0;

            for (CodeElement el : elements) {
                if (!(el instanceof Instruction ins)) {
                    if (el instanceof LabelTarget) {
                        continue;
                    }
                    continue;
                }
                Opcode op = ins.opcode();
                if (op == Opcode.ALOAD || op == Opcode.ALOAD_W) {
                    int ls = ((LoadInstruction) ins).slot();
                    stack[sp++] = (ls >= 0 && ls < locals.length) ? locals[ls] : V_UNKNOWN;
                    continue;
                }
                if (op == Opcode.ALOAD_0 || op == Opcode.ALOAD_1 || op == Opcode.ALOAD_2 || op == Opcode.ALOAD_3) {
                    int s = op.ordinal() - Opcode.ALOAD_0.ordinal();
                    stack[sp++] = (s < locals.length) ? locals[s] : V_UNKNOWN;
                    continue;
                }
                if (op == Opcode.ILOAD || op == Opcode.ILOAD_W || op == Opcode.FLOAD || op == Opcode.FLOAD_W) {
                    int ls = ((LoadInstruction) ins).slot();
                    stack[sp++] = (ls >= 0 && ls < locals.length) ? locals[ls] : V_UNKNOWN;
                    continue;
                }
                if (op.ordinal() >= Opcode.ILOAD_0.ordinal() && op.ordinal() <= Opcode.ILOAD_3.ordinal()) {
                    int s = op.ordinal() - Opcode.ILOAD_0.ordinal();
                    stack[sp++] = (s < locals.length) ? locals[s] : V_UNKNOWN;
                    continue;
                }
                if (op.ordinal() >= Opcode.FLOAD_0.ordinal() && op.ordinal() <= Opcode.FLOAD_3.ordinal()) {
                    int s = op.ordinal() - Opcode.FLOAD_0.ordinal();
                    stack[sp++] = (s < locals.length) ? locals[s] : V_UNKNOWN;
                    continue;
                }
                if (op == Opcode.LLOAD || op == Opcode.LLOAD_W || op == Opcode.DLOAD || op == Opcode.DLOAD_W) {
                    int ls = ((LoadInstruction) ins).slot();
                    int v = (ls >= 0 && ls < locals.length) ? locals[ls] : V_UNKNOWN;
                    stack[sp++] = v;
                    stack[sp++] = V_UNKNOWN;
                    continue;
                }
                if (op.ordinal() >= Opcode.LLOAD_0.ordinal() && op.ordinal() <= Opcode.LLOAD_3.ordinal()) {
                    int s = op.ordinal() - Opcode.LLOAD_0.ordinal();
                    int v = (s < locals.length) ? locals[s] : V_UNKNOWN;
                    stack[sp++] = v;
                    stack[sp++] = V_UNKNOWN;
                    continue;
                }
                if (op.ordinal() >= Opcode.DLOAD_0.ordinal() && op.ordinal() <= Opcode.DLOAD_3.ordinal()) {
                    int s = op.ordinal() - Opcode.DLOAD_0.ordinal();
                    int v = (s < locals.length) ? locals[s] : V_UNKNOWN;
                    stack[sp++] = v;
                    stack[sp++] = V_UNKNOWN;
                    continue;
                }
                if (op == Opcode.ICONST_M1 || op == Opcode.ICONST_0 || op == Opcode.ICONST_1 || op == Opcode.ICONST_2
                        || op == Opcode.ICONST_3 || op == Opcode.ICONST_4 || op == Opcode.ICONST_5) {
                    int val = switch (op) {
                        case ICONST_M1 -> -1;
                        case ICONST_0 -> 0;
                        case ICONST_1 -> 1;
                        case ICONST_2 -> 2;
                        case ICONST_3 -> 3;
                        case ICONST_4 -> 4;
                        case ICONST_5 -> 5;
                        default -> throw new AssertionError(op);
                    };
                    stack[sp++] = encodeConstInt(val);
                    continue;
                }
                if (op == Opcode.BIPUSH || op == Opcode.SIPUSH) {
                    if (ins instanceof java.lang.classfile.instruction.ConstantInstruction ci && ci.constantValue() instanceof Integer iv) {
                        stack[sp++] = encodeConstInt(iv);
                    } else {
                        stack[sp++] = V_UNKNOWN;
                    }
                    continue;
                }
                if (op == Opcode.LCONST_0 || op == Opcode.LCONST_1) {
                    stack[sp++] = V_UNKNOWN;
                    stack[sp++] = V_UNKNOWN;
                    continue;
                }
                if (op == Opcode.FCONST_0 || op == Opcode.FCONST_1 || op == Opcode.FCONST_2) {
                    stack[sp++] = V_UNKNOWN;
                    continue;
                }
                if (op == Opcode.DCONST_0 || op == Opcode.DCONST_1) {
                    stack[sp++] = V_UNKNOWN;
                    stack[sp++] = V_UNKNOWN;
                    continue;
                }
                if (op == Opcode.LDC || op == Opcode.LDC_W || op == Opcode.LDC2_W) {
                    if (ins instanceof java.lang.classfile.instruction.ConstantInstruction ci) {
                        Object cv = ci.constantValue();
                        if (cv instanceof Integer iv) {
                            stack[sp++] = encodeConstInt(iv);
                            continue;
                        }
                        if (cv instanceof Long || cv instanceof Double) {
                            stack[sp++] = V_UNKNOWN;
                            stack[sp++] = V_UNKNOWN;
                            continue;
                        }
                        if (cv instanceof Float) {
                            stack[sp++] = V_UNKNOWN;
                            continue;
                        }
                        if (cv instanceof String) {
                            stack[sp++] = V_UNKNOWN;
                            continue;
                        }
                    }
                    if (op == Opcode.LDC2_W) {
                        stack[sp++] = V_UNKNOWN;
                        stack[sp++] = V_UNKNOWN;
                    } else {
                        stack[sp++] = V_UNKNOWN;
                    }
                    continue;
                }
                if (op == Opcode.INVOKESPECIAL) {
                    InvokeInstruction ii = (InvokeInstruction) ins;
                    MethodTypeDesc mtd = ii.typeSymbol();
                    int argCount = mtd.parameterCount();
                    int[] argVals = new int[argCount];
                    for (int k = argCount - 1; k >= 0; k--) {
                        TypeKind ak = TypeKind.from(mtd.parameterList().get(k));
                        if (ak.slotSize() == 2) { sp--; }
                        argVals[k] = stack[--sp];
                    }
                    int receiver = stack[--sp];
                    if (receiver != V_SELF) {
                        return false;
                    }
                    if (!ii.name().stringValue().equals("<init>")) {
                        return false;
                    }
                    String initOwner = ii.owner().asInternalName();
                    if (initOwner.equals(superName)) {
                        if (sawSuperInit) {
                            return false;
                        }
                        if (!initOwner.equals("java/lang/Object") || argCount != 0) {
                            return false;
                        }
                        actions.add(new SuperInitAction(initOwner, mtd));
                        sawSuperInit = true;
                        continue;
                    }
                    return false;
                }
                if (op == Opcode.PUTFIELD) {
                    FieldInstruction fi = (FieldInstruction) ins;
                    TypeKind fk = TypeKind.fromDescriptor(fi.type().stringValue());
                    int value;
                    if (fk.slotSize() == 2) {
                        sp--;
                        value = stack[--sp];
                    } else {
                        value = stack[--sp];
                    }
                    int receiver = stack[--sp];
                    if (receiver != V_SELF) {
                        return false;
                    }
                    FieldDesc fd = findField(site.layout, fi.owner().asInternalName(), fi.name().stringValue(), fi.type().stringValue());
                    if (fd == null) {
                        return false;
                    }
                    if (isArg(value)) {
                        int argIndex = decodeArg(value);
                        if (argIndex < 0 || argIndex >= argKinds.size()) {
                            return false;
                        }
                        actions.add(new PutFieldAction(fd, argIndex, null));
                        continue;
                    }
                    if (isConstIntEncoded(value) && (fk == TypeKind.INT || fk == TypeKind.SHORT || fk == TypeKind.BYTE || fk == TypeKind.CHAR || fk == TypeKind.BOOLEAN)) {
                        actions.add(new PutFieldAction(fd, -100, new ConstValue(TypeKind.INT, decodeConstInt(value))));
                        continue;
                    }
                    return false;
                }
                if (op == Opcode.RETURN) {
                    if (!sawSuperInit) {
                        return false;
                    }
                    site.init = new InitInfo(invoke.typeSymbol(), List.copyOf(actions));
                    return true;
                }
                if (op == Opcode.DUP) {
                    return false;
                }
                return false;
            }

            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static final int CONST_INT_BASE = 100000;
    private static final int CONST_INT_MIN = -32768;
    private static final int CONST_INT_MAX = 32767;

    private static int encodeConstInt(int value) {
        if (value < CONST_INT_MIN || value > CONST_INT_MAX) {
            return V_UNKNOWN;
        }
        return CONST_INT_BASE + value;
    }

    private static boolean isConstIntEncoded(int v) {
        return v >= CONST_INT_BASE + CONST_INT_MIN && v <= CONST_INT_BASE + CONST_INT_MAX;
    }

    private static int decodeConstInt(int v) {
        return v - CONST_INT_BASE;
    }

    private static boolean isArg(int v) {
        return v <= V_ARG_BASE;
    }

    private static int decodeArg(int v) {
        return V_ARG_BASE - v;
    }

    private static FieldDesc findField(FieldLayout layout, String ownerInternal, String name, String desc) {
        for (FieldDesc f : layout.fields()) {
            if (f.ownerInternal().equals(ownerInternal) && f.name().equals(name) && f.desc().equals(desc)) {
                return f;
            }
        }
        return null;
    }

    private static byte[] rewrite(ClassModel model, String methodName, String methodDesc, Analysis analysis) {
        Map<Integer, AllocationGroup> promotableByAlloc = new HashMap<>();
        for (AllocationGroup g : analysis.promotableGroups()) {
            for (int member : g.members) {
                promotableByAlloc.put(member, g);
            }
        }
        if (promotableByAlloc.isEmpty()) {
            return null;
        }

        final Map<String, Integer> fieldSlots = new HashMap<>();
        final List<CodeElement> elements = analysis.elements();

        return ClassFile.of().transformClass(model, ClassTransform.transformingMethodBodies(
                mm -> mm.methodName().stringValue().equals(methodName)
                        && mm.methodTypeSymbol().descriptorString().equals(methodDesc),
                CodeTransform.ofStateful(() -> new CodeTransform() {
                    boolean done;

                    @Override
                    public void accept(CodeBuilder cb, CodeElement element) {
                        if (done) {
                            return;
                        }
                        done = true;

                        for (AllocationGroup g : analysis.promotableGroups()) {
                            if (g.layout == null) {
                                continue;
                            }
                            for (FieldDesc f : g.layout.fields()) {
                                fieldSlot(cb, fieldSlots, g, f);
                            }
                        }

                        for (int index = 0; index < elements.size(); index++) {
                            CodeElement el = elements.get(index);

                            if (analysis.newIndexToAllocId().containsKey(index)) {
                                int allocId = analysis.newIndexToAllocId().get(index);
                                if (promotableByAlloc.containsKey(allocId)) {
                                    continue;
                                }
                                cb.with(el);
                                continue;
                            }

                            Integer initAlloc = analysis.initInvokeIndexToAllocId().get(index);
                            if (initAlloc != null && promotableByAlloc.containsKey(initAlloc)) {
                                emitInlinedInit(cb, fieldSlots, (InvokeInstruction) el, initAlloc, analysis, promotableByAlloc);
                                continue;
                            }

                            Integer fieldAlloc = analysis.fieldAccessIndexToAllocId().get(index);
                            if (fieldAlloc != null && promotableByAlloc.containsKey(fieldAlloc)) {
                                emitFieldAccess(cb, fieldSlots, (FieldInstruction) el, fieldAlloc, promotableByAlloc);
                                continue;
                            }

                            Integer refAlloc = analysis.refOnlyInstructionToAllocId().get(index);
                            if (refAlloc != null && promotableByAlloc.containsKey(refAlloc)) {
                                emitRefOnly(cb, (Instruction) el);
                                continue;
                            }

                            cb.with(el);
                        }
                    }
                })));
    }

    private static String fieldKey(AllocationGroup g, FieldDesc f) {
        return g.id + "|" + f.ownerInternal() + "|" + f.name() + "|" + f.desc();
    }

    private static int fieldSlot(CodeBuilder cb, Map<String, Integer> slots, AllocationGroup g, FieldDesc f) {
        String key = fieldKey(g, f);
        Integer existing = slots.get(key);
        if (existing != null) {
            return existing;
        }
        int slot = cb.allocateLocal(f.kind());
        slots.put(key, slot);
        emitDefault(cb, f.kind());
        cb.storeLocal(f.kind(), slot);
        return slot;
    }

    private static void emitDefault(CodeBuilder cb, TypeKind kind) {
        switch (kind) {
            case INT, SHORT, BYTE, CHAR, BOOLEAN -> cb.iconst_0();
            case LONG -> cb.lconst_0();
            case FLOAT -> cb.fconst_0();
            case DOUBLE -> cb.dconst_0();
            case REFERENCE -> cb.aconst_null();
            default -> cb.aconst_null();
        }
    }

    private static void emitRefOnly(CodeBuilder cb, Instruction element) {
        Opcode op = element.opcode();
        if (op == Opcode.IFNULL) {
            return;
        }
        if (op == Opcode.IFNONNULL) {
            BranchInstruction bi = (BranchInstruction) element;
            cb.goto_(bi.target());
        }
    }

    private static void emitFieldAccess(CodeBuilder cb, Map<String, Integer> fieldSlots,
                                        FieldInstruction fi, int allocId,
                                        Map<Integer, AllocationGroup> promotableByAlloc) {
        AllocationGroup g = promotableByAlloc.get(allocId);
        if (g == null || g.layout == null) {
            cb.with(fi);
            return;
        }
        FieldDesc fd = findField(g.layout, fi.owner().asInternalName(), fi.name().stringValue(), fi.type().stringValue());
        if (fd == null) {
            fd = findFieldByNameDesc(g.layout, fi.name().stringValue(), fi.type().stringValue());
        }
        if (fd == null) {
            cb.with(fi);
            return;
        }
        int slot = fieldSlot(cb, fieldSlots, g, fd);
        if (fi.opcode() == Opcode.GETFIELD) {
            cb.loadLocal(fd.kind(), slot);
        } else if (fi.opcode() == Opcode.PUTFIELD) {
            cb.storeLocal(fd.kind(), slot);
        } else {
            cb.with(fi);
        }
    }

    private static FieldDesc findFieldByNameDesc(FieldLayout layout, String name, String desc) {
        FieldDesc match = null;
        for (FieldDesc f : layout.fields()) {
            if (f.name().equals(name) && f.desc().equals(desc)) {
                if (match != null) {
                    // Ambiguous due to field shadowing; refuse fallback to avoid picking the wrong slot.
                    return null;
                }
                match = f;
            }
        }
        return match;
    }

    private static void emitInlinedInit(CodeBuilder cb, Map<String, Integer> fieldSlots,
                                        InvokeInstruction invoke, int allocId,
                                        Analysis analysis, Map<Integer, AllocationGroup> promotableByAlloc) {
        AllocationGroup g = promotableByAlloc.get(allocId);
        AllocSite site = analysis.allocs.get(allocId);
        if (g == null || site == null || site.init == null || g.layout == null) {
            cb.with(invoke);
            return;
        }

        MethodTypeDesc mtd = invoke.typeSymbol();
        List<TypeKind> argKinds = new ArrayList<>();
        for (var p : mtd.parameterList()) {
            argKinds.add(TypeKind.from(p));
        }

        int[] tempSlots = new int[argKinds.size()];
        for (int i = argKinds.size() - 1; i >= 0; i--) {
            TypeKind k = argKinds.get(i);
            int tmp = cb.allocateLocal(k);
            tempSlots[i] = tmp;
            cb.storeLocal(k, tmp);
        }

        Set<String> assignedKeys = new HashSet<>();
        for (InitAction action : site.init.actions()) {
            if (action instanceof SuperInitAction) {
                continue;
            }
            if (action instanceof PutFieldAction(FieldDesc field, int argIndex, ConstValue constValue)) {
                FieldDesc fd = findField(g.layout, field.ownerInternal(), field.name(), field.desc());
                if (fd == null) {
                    fd = findFieldByNameDesc(g.layout, field.name(), field.desc());
                }
                if (fd == null) {
                    continue;
                }
                assignedKeys.add(fieldKey(g, fd));
                int targetSlot = fieldSlot(cb, fieldSlots, g, fd);
                if (argIndex >= 0 && argIndex < tempSlots.length) {
                    TypeKind k = argKinds.get(argIndex);
                    cb.loadLocal(k, tempSlots[argIndex]);
                    if (k != fd.kind()) {
                        emitCoerce(cb, k, fd.kind());
                    }
                    cb.storeLocal(fd.kind(), targetSlot);
                } else if (constValue != null) {
                    emitConst(cb, constValue, fd.kind());
                    cb.storeLocal(fd.kind(), targetSlot);
                } else {
                    emitDefault(cb, fd.kind());
                    cb.storeLocal(fd.kind(), targetSlot);
                }
            }
        }
        // Reset omitted fields on every allocation site so loop iterations never see stale values
        for (FieldDesc fd : g.layout.fields()) {
            if (!assignedKeys.contains(fieldKey(g, fd))) {
                int targetSlot = fieldSlot(cb, fieldSlots, g, fd);
                emitDefault(cb, fd.kind());
                cb.storeLocal(fd.kind(), targetSlot);
            }
        }
    }

    private static void emitConst(CodeBuilder cb, ConstValue cv, TypeKind targetKind) {
        if (cv.value() instanceof Integer iv) {
            cb.ldc(iv);
            if (targetKind == TypeKind.LONG) cb.i2l();
            else if (targetKind == TypeKind.FLOAT) cb.i2f();
            else if (targetKind == TypeKind.DOUBLE) cb.i2d();
            return;
        }
        emitDefault(cb, targetKind);
    }

    private static void emitCoerce(CodeBuilder cb, TypeKind from, TypeKind to) {
        if (from == to) {
            return;
        }
        if (from == TypeKind.INT && to == TypeKind.LONG) {
            cb.i2l();
        } else if (from == TypeKind.INT && to == TypeKind.FLOAT) {
            cb.i2f();
        } else if (from == TypeKind.INT && to == TypeKind.DOUBLE) {
            cb.i2d();
        } else if (from == TypeKind.LONG && to == TypeKind.INT) {
            cb.l2i();
        } else if (from == TypeKind.FLOAT && to == TypeKind.DOUBLE) {
            cb.f2d();
        } else if (from == TypeKind.DOUBLE && to == TypeKind.FLOAT) {
            cb.d2f();
        } else if (from == TypeKind.INT && to == TypeKind.BYTE) {
            cb.i2b();
        } else if (from == TypeKind.INT && to == TypeKind.SHORT) {
            cb.i2s();
        } else if (from == TypeKind.INT && to == TypeKind.CHAR) {
            cb.i2c();
        } else if (from == TypeKind.INT && to == TypeKind.BOOLEAN) {
            cb.iconst_1();
            cb.iand();
        }
    }
}
