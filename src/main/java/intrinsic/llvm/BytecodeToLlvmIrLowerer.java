/*
 * This project is licensed under the GNU Lesser General Public License v3.0.
 *
 * This file is additionally licensed under the Apache License, Version 2.0.
 * See intrinsic/llvm/LICENSE-APACHE-2.0.txt for the Apache 2.0 terms.
 */
package intrinsic.llvm;

import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.Call;
import intrinsic.llvm.LlvmIr.Cast;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.FCmp;
import intrinsic.llvm.LlvmIr.FloatConst;
import intrinsic.llvm.LlvmIr.Gep;
import intrinsic.llvm.LlvmIr.ICmp;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrModule;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrTerminator;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.SwitchCase;
import intrinsic.llvm.LlvmIr.Var;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.ArrayLoadInstruction;
import java.lang.classfile.instruction.ArrayStoreInstruction;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ConvertInstruction;
import java.lang.classfile.instruction.IncrementInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.NewPrimitiveArrayInstruction;
import java.lang.classfile.instruction.OperatorInstruction;
import java.lang.classfile.instruction.StackInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleParameterAnnotationsAttribute;
import java.lang.classfile.Attributes;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class BytecodeToLlvmIrLowerer {
    private BytecodeToLlvmIrLowerer() {
    }

    public static final class LowerResult {
        private final boolean supported;
        private final String reason;
        private final IrModule module;
        private final List<Integer> heapArrayParamIndices;

        private LowerResult(boolean supported, String reason, IrModule module, List<Integer> heapArrayParamIndices) {
            this.supported = supported;
            this.reason = reason;
            this.module = module;
            this.heapArrayParamIndices = heapArrayParamIndices == null ? List.of() : List.copyOf(heapArrayParamIndices);
        }

        public static LowerResult unsupported(String reason) {
            return new LowerResult(false, reason, null, List.of());
        }

        public static LowerResult ok(IrModule module, List<Integer> heapArrayParamIndices) {
            return new LowerResult(true, null, module, heapArrayParamIndices);
        }

        public boolean supported() {
            return supported;
        }

        public String reason() {
            return reason;
        }

        public IrModule irModule() {
            return module;
        }

        public IrModule module() {
            return module;
        }

        public List<Integer> heapArrayParamIndices() {
            return heapArrayParamIndices;
        }
    }

    public static LowerResult lower(Class<?> owner, String methodName, MethodType methodType) {
        try {
            Set<String> usedIrNames = new HashSet<>();
            usedIrNames.add(methodName);
            return lower0(owner, methodName, methodName, methodType, new LinkedHashMap<>(), usedIrNames, new HashSet<>(), 0);
        } catch (UnsupportedOperationException e) {
            return LowerResult.unsupported(e.getMessage());
        } catch (Throwable t) {
            return LowerResult.unsupported("lowering failed: " + t);
        }
    }

    private static LowerResult lower0(Class<?> owner, String methodName, String irName, MethodType methodType,
                                      Map<String, IrFunction> helpers, Set<String> usedIrNames,
                                      Set<String> inProgressHelpers, int depth) {
        String selfKey = helperKey(owner, methodName, methodType);
        if (!inProgressHelpers.add(selfKey)) {
            return LowerResult.unsupported("recursive helper is not supported: " + methodName);
        }
        try {
            byte[] bytes = readClassBytes(owner);
            if (bytes == null) return LowerResult.unsupported("class bytes not found for " + owner.getName());
            ClassModel cm = ClassFile.of().parse(bytes);
            MethodModel mm = findStaticMethod(cm, methodName, methodType);
            if (mm == null) return LowerResult.unsupported("static method not found: " + methodName + methodType);
            if (!mm.flags().has(java.lang.reflect.AccessFlag.STATIC)) {
                return LowerResult.unsupported("instance methods are not supported");
            }
            if (mm.code().isEmpty()) return LowerResult.unsupported("method has no code: " + methodName);
            CodeModel code = mm.code().get();
            if (!code.exceptionHandlers().isEmpty()) {
                return LowerResult.unsupported("exception handlers are not supported");
            }

            boolean fastMath = hasAnnotation(cm, "Lintrinsic/annotation/FastMath;") || hasAnnotation(mm, "Lintrinsic/annotation/FastMath;");
            int fastMathFlags = fastMath ? (LlvmIr.FastMath.REASSOC | LlvmIr.FastMath.NNAN | LlvmIr.FastMath.NSZ) : LlvmIr.FastMath.NONE;
            boolean[] noAliasParams = readNoAliasParams(mm, methodType.parameterCount());

            List<IrParam> params = new ArrayList<>();
            List<Integer> heapArrayParamIndices = new ArrayList<>();
            Class<?>[] ptypes = methodType.parameterArray();
            for (int i = 0; i < ptypes.length; i++) {
                Class<?> pt = ptypes[i];
                boolean noAlias = i < noAliasParams.length && noAliasParams[i];
                if (pt.isPrimitive()) {
                    IrType t = irTypeOfPrimitive(pt);
                    if (t == null) return LowerResult.unsupported("unsupported parameter type: " + pt.getName());
                    params.add(new IrParam(t, "arg" + i, noAlias));
                } else if (pt.isArray() && pt.getComponentType().isPrimitive()) {
                    String desc = pt.descriptorString();
                    params.add(new IrParam(IrType.PTR, "arg" + i, noAlias, desc));
                    heapArrayParamIndices.add(i);
                } else {
                    return LowerResult.unsupported("unsupported parameter type: " + pt.getName());
                }
            }
            IrType retType = irReturnType(methodType.returnType());
            if (retType == null)
                return LowerResult.unsupported("unsupported return type: " + methodType.returnType().getName());

            MethodLowerer ml = new MethodLowerer(owner, cm, irName, methodType, code, params, retType, helpers, usedIrNames, inProgressHelpers, depth, fastMathFlags);
            IrFunction fn = ml.lower();
            helpers.put(selfKey, fn);
            List<IrFunction> funcs = new ArrayList<>();
            funcs.add(fn);
            Set<String> added = new HashSet<>();
            added.add(fn.name());
            for (IrFunction hf : helpers.values()) {
                if (added.add(hf.name())) {
                    funcs.add(hf);
                }
            }
            return LowerResult.ok(new IrModule(funcs), heapArrayParamIndices);
        } finally {
            inProgressHelpers.remove(selfKey);
        }
    }

    private static IrType irReturnType(Class<?> rt) {
        if (rt == void.class) return IrType.VOID;
        return irTypeOfPrimitive(rt);
    }

    private static IrType irTypeOfPrimitive(Class<?> pt) {
        if (pt == boolean.class || pt == byte.class || pt == short.class || pt == char.class || pt == int.class)
            return IrType.I32;
        if (pt == long.class) return IrType.I64;
        if (pt == float.class) return IrType.F32;
        if (pt == double.class) return IrType.F64;
        return null;
    }

    private static String helperKey(Class<?> owner, String name, MethodType type) {
        return owner.getName() + "#" + name + type.toMethodDescriptorString();
    }

    private static MethodModel findStaticMethod(ClassModel cm, String methodName, MethodType methodType) {
        String desc = methodType.toMethodDescriptorString();
        for (MethodModel mm : cm.methods()) {
            if (mm.methodName().stringValue().equals(methodName)
                    && mm.methodTypeSymbol().descriptorString().equals(desc)
                    && mm.flags().has(java.lang.reflect.AccessFlag.STATIC)) {
                return mm;
            }
        }
        return null;
    }

    private static boolean hasAnnotation(ClassModel cm, String descriptor) {
        for (RuntimeVisibleAnnotationsAttribute attr : cm.findAttributes(Attributes.runtimeVisibleAnnotations())) {
            for (java.lang.classfile.Annotation ann : attr.annotations()) {
                if (ann.classSymbol().descriptorString().equals(descriptor)) return true;
            }
        }
        return false;
    }

    private static boolean hasAnnotation(MethodModel mm, String descriptor) {
        for (RuntimeVisibleAnnotationsAttribute attr : mm.findAttributes(Attributes.runtimeVisibleAnnotations())) {
            for (java.lang.classfile.Annotation ann : attr.annotations()) {
                if (ann.classSymbol().descriptorString().equals(descriptor)) return true;
            }
        }
        return false;
    }

    private static boolean[] readNoAliasParams(MethodModel mm, int paramCount) {
        boolean[] out = new boolean[paramCount];
        for (RuntimeVisibleParameterAnnotationsAttribute attr : mm.findAttributes(Attributes.runtimeVisibleParameterAnnotations())) {
            List<List<java.lang.classfile.Annotation>> lists = attr.parameterAnnotations();
            for (int i = 0; i < lists.size() && i < paramCount; i++) {
                for (java.lang.classfile.Annotation ann : lists.get(i)) {
                    if (ann.classSymbol().descriptorString().equals("Lintrinsic/annotation/NoAlias;")) {
                        out[i] = true;
                        break;
                    }
                }
            }
        }
        return out;
    }

    private static byte[] readClassBytes(Class<?> owner) {
        String internal = owner.getName().replace('.', '/');
        String res = "/" + internal + ".class";
        try (InputStream in = owner.getResourceAsStream(res)) {
            if (in != null) return in.readAllBytes();
        } catch (Throwable ignored) {
        }
        ClassLoader cl = owner.getClassLoader();
        try (InputStream in = (cl != null ? cl.getResourceAsStream(internal + ".class") : ClassLoader.getSystemResourceAsStream(internal + ".class"))) {
            if (in != null) return in.readAllBytes();
        } catch (Throwable ignored) {
        }
        try (InputStream in = ClassLoader.getSystemResourceAsStream(internal + ".class")) {
            if (in != null) return in.readAllBytes();
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static final class UnsupportedOperationException extends RuntimeException {
        UnsupportedOperationException(String message) {
            super(message);
        }
    }

    private record SlotValue(IrType type, IrOperand op, boolean cat2) {
    }

    private static final class MethodLowerer {
        final Class<?> owner;
        final ClassModel classModel;
        final String methodName;
        final MethodType methodType;
        final CodeModel code;
        final List<IrParam> params;
        final IrType retType;
        final Map<String, IrFunction> helpers;
        final Set<String> usedIrNames;
        final Set<String> inProgressHelpers;
        final int depth;
        final int fastMathFlags;

        final List<CodeElement> elements = new ArrayList<>();
        final Map<Label, Integer> labelIndex = new HashMap<>();
        final Map<Integer, String> blockNameByIndex = new LinkedHashMap<>();
        final Map<Integer, List<SlotValue>> entryStacks = new HashMap<>();
        final Map<Integer, String[]> stackMergeAllocas = new HashMap<>();
        final Set<Integer> leaders = new HashSet<>();

        final Map<Integer, IrType> localTypes = new HashMap<>();
        final Map<String, String> localAllocaNames = new HashMap<>();
        final List<IrInst> entryInsts = new ArrayList<>();
        final Map<String, IrBlock> builtBlocks = new LinkedHashMap<>();
        final Map<Integer, List<IrBlock>> extraBlocksByIndex = new HashMap<>();
        int temp = 0;
        int blockTemp = 0;

        MethodLowerer(Class<?> owner, ClassModel classModel, String methodName, MethodType methodType,
                      CodeModel code, List<IrParam> params, IrType retType,
                      Map<String, IrFunction> helpers, Set<String> usedIrNames,
                      Set<String> inProgressHelpers, int depth, int fastMathFlags) {
            this.owner = owner;
            this.classModel = classModel;
            this.methodName = methodName;
            this.methodType = methodType;
            this.code = code;
            this.params = params;
            this.retType = retType;
            this.helpers = helpers;
            this.usedIrNames = usedIrNames;
            this.inProgressHelpers = inProgressHelpers;
            this.depth = depth;
            this.fastMathFlags = fastMathFlags;
        }

        IrFunction lower() {
            for (CodeElement e : code.elementList()) {
                elements.add(e);
            }
            for (int i = 0; i < elements.size(); i++) {
                CodeElement e = elements.get(i);
                if (e instanceof java.lang.classfile.instruction.LabelTarget lt) labelIndex.put(lt.label(), i);
            }
            leaders.add(0);
            for (int i = 0; i < elements.size(); i++) {
                CodeElement e = elements.get(i);
                if (e instanceof BranchInstruction br) {
                    leaders.add(indexOf(br.target()));
                    leaders.add(nextInstructionIndex(i + 1));
                } else if (e instanceof TableSwitchInstruction sw) {
                    leaders.add(indexOf(sw.defaultTarget()));
                    for (var c : sw.cases()) leaders.add(indexOf(c.target()));
                    leaders.add(nextInstructionIndex(i + 1));
                } else if (e instanceof LookupSwitchInstruction sw) {
                    leaders.add(indexOf(sw.defaultTarget()));
                    for (var c : sw.cases()) leaders.add(indexOf(c.target()));
                    leaders.add(nextInstructionIndex(i + 1));
                } else if (e instanceof java.lang.classfile.instruction.ReturnInstruction
                        || e instanceof java.lang.classfile.instruction.ThrowInstruction
                        || e instanceof java.lang.classfile.instruction.DiscontinuedInstruction.JsrInstruction) {
                    leaders.add(nextInstructionIndex(i + 1));
                }
                if (e instanceof java.lang.classfile.instruction.LabelTarget) leaders.add(i);
            }
            leaders.remove(-1);
            for (int leader : leaders) {
                if (leader >= 0 && leader < elements.size()) blockNameByIndex.put(leader, "B" + leader);
            }
            // ensure entry exists
            blockNameByIndex.putIfAbsent(0, "B0");

            initLocals();

            // Build blocks in order
            List<Integer> ordered = new ArrayList<>(blockNameByIndex.keySet());
            ordered.sort(Integer::compareTo);
            // First pass: build all blocks with empty incoming stack assumption
            // Pre-seed entry stack
            entryStacks.put(0, List.of());
            // compute stack states by iterative DFS
            Deque<Integer> work = new ArrayDeque<>();
            work.add(0);
            Set<Integer> visitedStackStates = new HashSet<>();
            boolean b0IsBranchTarget = false;
            while (!work.isEmpty()) {
                int idx = work.poll();
                if (!visitedStackStates.add(idx)) continue;
                List<SlotValue> stack = entryStacks.getOrDefault(idx, List.of());
                BlockBuildResult br = simulateBlock(idx, new ArrayList<>(stack), false);
                for (Edge edge : br.edges) {
                    if (edge.targetIndex == 0) b0IsBranchTarget = true;
                    List<SlotValue> existing = entryStacks.get(edge.targetIndex);
                    if (existing == null) {
                        entryStacks.put(edge.targetIndex, edge.stack);
                        work.add(edge.targetIndex);
                    } else {
                        if (!stacksCompatible(existing, edge.stack)) {
                            throw new UnsupportedOperationException("unsupported stack merge at block B" + edge.targetIndex);
                        }
                    }
                }
            }

            // Allocate spill slots for any reachable block entered with a non-empty operand stack
            // so merged SSA values flow through allocas (promoted to phis by Mem2RegPass).
            for (int idx : ordered) {
                if (!visitedStackStates.contains(idx)) continue;
                List<SlotValue> stack = entryStacks.getOrDefault(idx, List.of());
                if (!stack.isEmpty()) {
                    String[] allocas = new String[stack.size()];
                    for (int k = 0; k < stack.size(); k++) {
                        SlotValue sv = stack.get(k);
                        String alloca = "%stk_" + idx + "_" + k;
                        allocas[k] = alloca;
                        entryInsts.add(new LlvmIr.Alloca(alloca, sv.type));
                        entryInsts.add(new Store(sv.type, defaultValue(sv.type), new Var(alloca, IrType.PTR)));
                    }
                    stackMergeAllocas.put(idx, allocas);
                }
            }

            // Real emission pass (reachable blocks only)
            builtBlocks.clear();
            extraBlocksByIndex.clear();
            temp = 0;
            blockTemp = 0;
            for (int idx : ordered) {
                if (!visitedStackStates.contains(idx)) continue;
                List<SlotValue> stack = entryStacks.getOrDefault(idx, List.of());
                BlockBuildResult br = simulateBlock(idx, new ArrayList<>(stack), true);
                if (br.extraBlocks.isEmpty()) {
                    builtBlocks.put(blockName(idx), br.block);
                } else {
                    builtBlocks.put(blockName(idx), br.extraBlocks.get(0));
                    List<IrBlock> tail = new ArrayList<>(br.extraBlocks.subList(1, br.extraBlocks.size()));
                    tail.add(br.block);
                    extraBlocksByIndex.put(idx, tail);
                }
            }

            // Ensure all reachable blocks exist
            for (int idx : ordered) {
                if (!visitedStackStates.contains(idx)) continue;
                builtBlocks.putIfAbsent(blockName(idx), new IrBlock(blockName(idx), List.of(), List.of(), new Ret(retType, defaultValue(retType))));
            }

            List<IrBlock> blocks = new ArrayList<>();
            // entry block must be first and contain allocas, if B0 is branched to, isolate entryInsts in a separate block.
            IrBlock first = builtBlocks.get(blockName(0));
            if (b0IsBranchTarget) {
                String entryLabel = builtBlocks.containsKey("entry") ? "__entry" : "entry";
                blocks.add(new IrBlock(entryLabel, List.of(), entryInsts, new Br(blockName(0))));
                blocks.add(first);
            } else {
                List<IrInst> firstInsts = new ArrayList<>(entryInsts);
                firstInsts.addAll(first.instructions());
                blocks.add(new IrBlock(first.label(), first.phis(), firstInsts, first.terminator()));
            }
            blocks.addAll(extraBlocksByIndex.getOrDefault(0, List.of()));
            for (int idx : ordered) {
                if (idx == 0 || !visitedStackStates.contains(idx)) continue;
                blocks.add(builtBlocks.get(blockName(idx)));
                blocks.addAll(extraBlocksByIndex.getOrDefault(idx, List.of()));
            }
            return new IrFunction(methodName, retType, params, blocks, true, false, false);
        }

        final Map<Integer, String> directHeapLocalParam = new HashMap<>();

        void initLocals() {
            int localIndex = 0;
            for (int i = 0; i < params.size(); i++) {
                IrParam p = params.get(i);
                IrType t = p.type();
                localTypes.put(localIndex, t);
                if (p.isHeapArray()) {
                    directHeapLocalParam.put(localIndex, p.name());
                } else {
                    String alloca = "%l" + localIndex + "_" + t.name().toLowerCase();
                    localAllocaNames.put(localKey(localIndex, t), alloca);
                    entryInsts.add(new LlvmIr.Alloca(alloca, t));
                    entryInsts.add(new Store(t, new Var(p.name(), t), new Var(alloca, IrType.PTR)));
                }
                localIndex += (t == IrType.I64 || t == IrType.F64) ? 2 : 1;
            }
        }

        private static String localKey(int slot, IrType type) {
            return slot + "#" + type.name();
        }

        static boolean stacksCompatible(List<SlotValue> a, List<SlotValue> b) {
            if (a.size() != b.size()) return false;
            for (int i = 0; i < a.size(); i++) {
                if (a.get(i).type != b.get(i).type || a.get(i).cat2 != b.get(i).cat2) return false;
            }
            return true;
        }

        String blockName(int index) {
            return blockNameByIndex.computeIfAbsent(index, i -> "B" + i);
        }

        int indexOf(Label label) {
            Integer idx = labelIndex.get(label);
            if (idx == null) throw new UnsupportedOperationException("unknown label target");
            return idx;
        }

        int nextInstructionIndex(int start) {
            for (int i = start; i < elements.size(); i++) {
                CodeElement e = elements.get(i);
                if (!(e instanceof java.lang.classfile.instruction.LabelTarget) && !(e instanceof java.lang.classfile.instruction.LineNumber)
                        && !(e instanceof java.lang.classfile.instruction.LocalVariable)
                        && !(e instanceof java.lang.classfile.instruction.LocalVariableType)
                        && !(e instanceof java.lang.classfile.instruction.CharacterRange)
                        && !(e instanceof java.lang.classfile.PseudoInstruction)) {
                    return i;
                }
                if (e instanceof java.lang.classfile.instruction.LabelTarget) return i;
            }
            return -1;
        }

        IrOperand defaultValue(IrType t) {
            return switch (t) {
                case F32 -> new FloatConst(0.0f, IrType.F32);
                case F64 -> new FloatConst(0.0, IrType.F64);
                case PTR -> LlvmIr.NullPtr.INSTANCE;
                default -> new IntConst(0, t);
            };
        }

        String fresh(String prefix) {
            return "%" + prefix + (temp++);
        }

        String freshBlockLabel(String prefix) {
            String candidate;
            do {
                candidate = prefix + "_" + (blockTemp++);
            } while (blockNameByIndex.containsValue(candidate) || "entry".equals(candidate) || "__entry".equals(candidate));
            return candidate;
        }

        SlotValue pop(List<SlotValue> stack) {
            if (stack.isEmpty()) throw new UnsupportedOperationException("stack underflow");
            return stack.remove(stack.size() - 1);
        }

        SlotValue peek(List<SlotValue> stack, int depthFromTop) {
            int idx = stack.size() - 1 - depthFromTop;
            if (idx < 0) throw new UnsupportedOperationException("stack underflow");
            return stack.get(idx);
        }

        void push(List<SlotValue> stack, SlotValue v) {
            stack.add(v);
        }

        void storeLocal(List<IrInst> insts, int slot, IrType type, IrOperand value, boolean emit) {
            if (directHeapLocalParam.containsKey(slot)) {
                throw new UnsupportedOperationException("storing to heap array local is not supported");
            }
            if (!emit) return;
            localTypes.put(slot, type);
            String key = localKey(slot, type);
            String alloca = localAllocaNames.get(key);
            if (alloca == null) {
                alloca = "%l" + slot + "_" + type.name().toLowerCase();
                localAllocaNames.put(key, alloca);
                entryInsts.add(new LlvmIr.Alloca(alloca, type));
            }
            insts.add(new Store(type, value, new Var(alloca, IrType.PTR)));
        }

        IrOperand loadLocal(List<IrInst> insts, int slot, IrType expected, boolean emit) {
            String direct = directHeapLocalParam.get(slot);
            if (direct != null) {
                return new Var(direct, IrType.PTR);
            }
            if (!emit) {
                return defaultValue(expected);
            }
            String key = localKey(slot, expected);
            String alloca = localAllocaNames.get(key);
            if (alloca == null) {
                alloca = "%l" + slot + "_" + expected.name().toLowerCase();
                localAllocaNames.put(key, alloca);
                entryInsts.add(new LlvmIr.Alloca(alloca, expected));
                entryInsts.add(new Store(expected, defaultValue(expected), new Var(alloca, IrType.PTR)));
            }
            String dest = fresh("ld");
            insts.add(new Load(dest, expected, new Var(alloca, IrType.PTR)));
            return new Var(dest, expected);
        }

        void emitStackSpills(int targetIdx, List<SlotValue> stack, List<IrInst> insts, boolean emit) {
            if (!emit) return;
            String[] allocas = stackMergeAllocas.get(targetIdx);
            if (allocas == null) return;
            for (int k = 0; k < allocas.length; k++) {
                SlotValue sv = stack.get(k);
                insts.add(new Store(sv.type, sv.op, new Var(allocas[k], IrType.PTR)));
            }
        }

        record Edge(int targetIndex, List<SlotValue> stack) {
        }

        record BlockBuildResult(IrBlock block, List<Edge> edges, List<IrBlock> extraBlocks) {
        }

        BlockBuildResult simulateBlock(int start, List<SlotValue> stack, boolean emit) {
            List<IrInst> insts = new ArrayList<>();
            List<Edge> edges = new ArrayList<>();
            List<IrBlock> extraBlocks = new ArrayList<>();
            String label = blockName(start);
            if (emit && stackMergeAllocas.containsKey(start)) {
                String[] allocas = stackMergeAllocas.get(start);
                List<SlotValue> loaded = new ArrayList<>(allocas.length);
                for (int k = 0; k < allocas.length; k++) {
                    SlotValue template = stack.get(k);
                    String d = fresh("stkld");
                    insts.add(new Load(d, template.type, new Var(allocas[k], IrType.PTR)));
                    loaded.add(new SlotValue(template.type, new Var(d, template.type), template.cat2));
                }
                stack = loaded;
            }
            int i = start;
            boolean terminated = false;
            while (i < elements.size()) {
                if (i != start && leaders.contains(i) && blockNameByIndex.containsKey(i)) {
                    // fallthrough to next block
                    if (!terminated) {
                        edges.add(new Edge(i, copyStack(stack)));
                        emitStackSpills(i, stack, insts, emit);
                        terminated = true;
                        if (emit) return new BlockBuildResult(new IrBlock(label, List.of(), insts, new Br(blockName(i))), edges, extraBlocks);
                    }
                    break;
                }
                CodeElement e = elements.get(i);
                i++;
                if (e instanceof java.lang.classfile.instruction.LabelTarget || e instanceof java.lang.classfile.PseudoInstruction) continue;
                if (e instanceof ConstantInstruction ci) {
                    Object v = ci.constantValue();
                    if (v instanceof Integer iv) push(stack, new SlotValue(IrType.I32, new IntConst(iv, IrType.I32), false));
                    else if (v instanceof Long lv) push(stack, new SlotValue(IrType.I64, new IntConst(lv, IrType.I64), true));
                    else if (v instanceof Float fv) push(stack, new SlotValue(IrType.F32, new FloatConst(fv, IrType.F32), false));
                    else if (v instanceof Double dv) push(stack, new SlotValue(IrType.F64, new FloatConst(dv, IrType.F64), true));
                    else throw new UnsupportedOperationException("unsupported constant: " + v);
                    continue;
                }
                if (e instanceof LoadInstruction li) {
                    TypeKind tk = li.typeKind();
                    int slot = li.slot();
                    IrType t = irTypeOfTypeKind(tk);
                    IrOperand v = loadLocal(insts, slot, t, emit);
                    push(stack, new SlotValue(t, v, t == IrType.I64 || t == IrType.F64));
                    continue;
                }
                if (e instanceof StoreInstruction si) {
                    TypeKind tk = si.typeKind();
                    int slot = si.slot();
                    IrType t = irTypeOfTypeKind(tk);
                    SlotValue v = pop(stack);
                    v = coerce(insts, v, t);
                    storeLocal(insts, slot, t, v.op, emit);
                    if (emit && (t == IrType.I64 || t == IrType.F64)) {
                        localTypes.put(slot + 1, IrType.VOID); // occupied
                    }
                    continue;
                }
                if (e instanceof IncrementInstruction ii) {
                    IrOperand cur = loadLocal(insts, ii.slot(), IrType.I32, emit);
                    String dest = fresh("iinc");
                    insts.add(new BinOp(dest, "add", IrType.I32, cur, new IntConst(ii.constant(), IrType.I32)));
                    storeLocal(insts, ii.slot(), IrType.I32, new Var(dest, IrType.I32), emit);
                    continue;
                }
                if (e instanceof OperatorInstruction oi) {
                    SplitState splitState = handleOperator(oi, stack, insts, label, extraBlocks, emit);
                    label = splitState.label;
                    insts = splitState.insts;
                    continue;
                }
                if (e instanceof ConvertInstruction ci) {
                    handleConvert(ci, stack, insts);
                    continue;
                }
                if (e instanceof StackInstruction si) {
                    handleStack(si, stack);
                    continue;
                }
                if (e instanceof ArrayLoadInstruction ali) {
                    handleArrayLoad(ali, stack, insts);
                    continue;
                }
                if (e instanceof ArrayStoreInstruction asi) {
                    handleArrayStore(asi, stack, insts);
                    continue;
                }
                if (e instanceof NewPrimitiveArrayInstruction) {
                    throw new UnsupportedOperationException("new primitive array is not supported");
                }
                if (e instanceof BranchInstruction br) {
                    terminated = true;
                    handleBranch(br, stack, insts, edges, emit, label, i);
                    if (emit) return new BlockBuildResult(new IrBlock(label, List.of(), insts, pendingTerminator), edges, extraBlocks);
                    return new BlockBuildResult(new IrBlock(label, List.of(), List.of(), new Br(blockName(indexOf(br.target())))), edges, List.of());
                }
                if (e instanceof TableSwitchInstruction sw) {
                    terminated = true;
                    SlotValue v = pop(stack);
                    v = coerce(insts, v, IrType.I32);
                    List<SwitchCase> cases = new ArrayList<>();
                    Set<Integer> spilled = new HashSet<>();
                    for (var c : sw.cases()) {
                        int target = indexOf(c.target());
                        edges.add(new Edge(target, copyStack(stack)));
                        if (spilled.add(target)) emitStackSpills(target, stack, insts, emit);
                        cases.add(new SwitchCase(c.caseValue(), blockName(target)));
                    }
                    int def = indexOf(sw.defaultTarget());
                    edges.add(new Edge(def, copyStack(stack)));
                    if (spilled.add(def)) emitStackSpills(def, stack, insts, emit);
                    if (emit) return new BlockBuildResult(new IrBlock(label, List.of(), insts, new Switch(IrType.I32, v.op, blockName(def), cases)), edges, extraBlocks);
                    return new BlockBuildResult(new IrBlock(label, List.of(), List.of(), new Br(blockName(def))), edges, List.of());
                }
                if (e instanceof LookupSwitchInstruction sw) {
                    terminated = true;
                    SlotValue v = pop(stack);
                    v = coerce(insts, v, IrType.I32);
                    List<SwitchCase> cases = new ArrayList<>();
                    Set<Integer> spilled = new HashSet<>();
                    for (var c : sw.cases()) {
                        int target = indexOf(c.target());
                        edges.add(new Edge(target, copyStack(stack)));
                        if (spilled.add(target)) emitStackSpills(target, stack, insts, emit);
                        cases.add(new SwitchCase(c.caseValue(), blockName(target)));
                    }
                    int def = indexOf(sw.defaultTarget());
                    edges.add(new Edge(def, copyStack(stack)));
                    if (spilled.add(def)) emitStackSpills(def, stack, insts, emit);
                    if (emit) return new BlockBuildResult(new IrBlock(label, List.of(), insts, new Switch(IrType.I32, v.op, blockName(def), cases)), edges, extraBlocks);
                    return new BlockBuildResult(new IrBlock(label, List.of(), List.of(), new Br(blockName(def))), edges, List.of());
                }
                if (e instanceof InvokeInstruction inv) {
                    handleInvoke(inv, stack, insts);
                    continue;
                }
                // return instructions
                if (e instanceof java.lang.classfile.instruction.ReturnInstruction ri) {
                    terminated = true;
                    if (emit) {
                        TypeKind tk = ri.typeKind();
                        if (tk == TypeKind.VOID) {
                            return new BlockBuildResult(new IrBlock(label, List.of(), insts, new Ret(IrType.VOID, null)), edges, extraBlocks);
                        }
                        IrType t = irTypeOfTypeKind(tk);
                        SlotValue v = pop(stack);
                        v = coerce(insts, v, t);
                        return new BlockBuildResult(new IrBlock(label, List.of(), insts, new Ret(t, v.op)), edges, extraBlocks);
                    }
                    return new BlockBuildResult(new IrBlock(label, List.of(), List.of(), new Ret(retType, defaultValue(retType))), edges, List.of());
                }
                if (e instanceof java.lang.classfile.instruction.ThrowInstruction) {
                    throw new UnsupportedOperationException("throw is not supported");
                }
                if (e instanceof java.lang.classfile.instruction.MonitorInstruction) {
                    throw new UnsupportedOperationException("monitor instructions are not supported");
                }
                if (e instanceof java.lang.classfile.instruction.NewObjectInstruction
                        || e instanceof java.lang.classfile.instruction.NewReferenceArrayInstruction
                        || e instanceof java.lang.classfile.instruction.NewMultiArrayInstruction
                        || e instanceof java.lang.classfile.instruction.InvokeDynamicInstruction) {
                    throw new UnsupportedOperationException("unsupported instruction: " + e.getClass().getSimpleName());
                }
                if (e instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                    throw new UnsupportedOperationException("field access is not supported: " + fi.name().stringValue());
                }
                if (e instanceof java.lang.classfile.instruction.TypeCheckInstruction) {
                    throw new UnsupportedOperationException("type checks are not supported");
                }
                if (e instanceof java.lang.classfile.instruction.NopInstruction) continue;
                // ignore unknown pseudo/line etc, fail on real unsupported
                String s = e.getClass().getName();
                if (s.contains("LineNumber") || s.contains("LocalVariable") || s.contains("CharacterRange")) continue;
                throw new UnsupportedOperationException("unsupported instruction: " + e.getClass().getSimpleName());
            }
            if (!terminated) {
                // fell off end
                if (emit) {
                    if (retType == IrType.VOID) {
                        return new BlockBuildResult(new IrBlock(label, List.of(), insts, new Ret(IrType.VOID, null)), edges, extraBlocks);
                    }
                    return new BlockBuildResult(new IrBlock(label, List.of(), insts, new Ret(retType, defaultValue(retType))), edges, extraBlocks);
                }
                return new BlockBuildResult(new IrBlock(label, List.of(), List.of(), new Ret(retType, retType == IrType.VOID ? null : defaultValue(retType))), edges, List.of());
            }
            if (emit) return new BlockBuildResult(new IrBlock(label, List.of(), insts, new Ret(retType, defaultValue(retType))), edges, extraBlocks);
            return new BlockBuildResult(new IrBlock(label, List.of(), List.of(), new Ret(retType, defaultValue(retType))), edges, List.of());
        }

        IrBlock lastBlock(String label, List<IrInst> insts) {
            // should not happen, but keep safe
            return new IrBlock(label, List.of(), insts, new Ret(retType, retType == IrType.VOID ? null : defaultValue(retType)));
        }

        List<SlotValue> copyStack(List<SlotValue> stack) {
            return new ArrayList<>(stack);
        }

        IrType irTypeOfTypeKind(TypeKind tk) {
            return switch (tk) {
                case BOOLEAN -> IrType.I1;
                case BYTE -> IrType.I8;
                case SHORT, CHAR -> IrType.I16;
                case INT -> IrType.I32;
                case LONG -> IrType.I64;
                case FLOAT -> IrType.F32;
                case DOUBLE -> IrType.F64;
                case REFERENCE -> IrType.PTR;
                case VOID -> IrType.VOID;
            };
        }

        SlotValue coerce(List<IrInst> insts, SlotValue v, IrType target) {
            if (v.type == target) return v;
            if (v.type == IrType.PTR || target == IrType.PTR) {
                throw new UnsupportedOperationException("incompatible coercion: " + v.type + " -> " + target);
            }
            if (v.type.isIntLike && target.isIntLike) {
                String d = fresh("c");
                String castOp = target.bitWidth < v.type.bitWidth
                        ? "trunc"
                        : (v.type == IrType.I1 ? "zext" : "sext");
                insts.add(new Cast(d, castOp, v.type, v.op, target));
                return new SlotValue(target, new Var(d, target), target.isCategory2);
            }
            throw new UnsupportedOperationException("incompatible coercion: " + v.type + " -> " + target);
        }

        record SplitState(String label, List<IrInst> insts) {
        }

        SplitState handleOperator(OperatorInstruction oi, List<SlotValue> stack, List<IrInst> insts,
                                  String label, List<IrBlock> extraBlocks, boolean emit) {
            Opcode op = oi.opcode();
            switch (op) {
                case IADD, ISUB, IMUL, IDIV, IREM, IAND, IOR, IXOR -> {
                    SlotValue b = pop(stack); SlotValue a = pop(stack);
                    String dest = fresh("i");
                    boolean isDivRem = op == Opcode.IDIV || op == Opcode.IREM;
                    if (emit && isDivRem && b.op instanceof IntConst ic && ic.value() == 0L) {
                        throw new UnsupportedOperationException("division by zero is not supported");
                    }
                    if (emit && isDivRem && !(b.op instanceof IntConst)) {
                        String isZero = fresh("dz");
                        String divZeroLabel = freshBlockLabel("div_zero");
                        String divOkLabel = freshBlockLabel("div_ok");
                        insts.add(new ICmp(isZero, "eq", IrType.I32, b.op, new IntConst(0, IrType.I32)));
                        extraBlocks.add(new IrBlock(label, List.of(), insts,
                                new CondBr(new Var(isZero, IrType.I1), divZeroLabel, divOkLabel)));
                        extraBlocks.add(new IrBlock(divZeroLabel, List.of(),
                                List.of(new Call(null, IrType.VOID, "llvm.jvm.throw_div_by_zero", List.of())),
                                new LlvmIr.Unreachable()));
                        label = divOkLabel;
                        insts = new ArrayList<>();
                    }
                    boolean divisorKnownNotNegOne = b.op instanceof IntConst ic && ic.value() != -1L;
                    if (isDivRem && !divisorKnownNotNegOne) {
                        String isMin = fresh("idiv");
                        String isNeg1 = fresh("idiv");
                        String ovf = fresh("idiv");
                        String safeRhs = fresh("idiv");
                        String raw = fresh("i");
                        insts.add(new ICmp(isMin, "eq", IrType.I32, a.op, new IntConst(Integer.MIN_VALUE, IrType.I32)));
                        insts.add(new ICmp(isNeg1, "eq", IrType.I32, b.op, new IntConst(-1, IrType.I32)));
                        insts.add(new BinOp(ovf, "and", IrType.I1, new Var(isMin, IrType.I1), new Var(isNeg1, IrType.I1)));
                        insts.add(new Select(safeRhs, IrType.I32, new Var(ovf, IrType.I1), new IntConst(1, IrType.I32), b.op));
                        insts.add(new BinOp(raw, op == Opcode.IDIV ? "sdiv" : "srem", IrType.I32, a.op, new Var(safeRhs, IrType.I32)));
                        IrOperand ovfResult = op == Opcode.IDIV ? a.op : new IntConst(0, IrType.I32);
                        insts.add(new Select(dest, IrType.I32, new Var(ovf, IrType.I1), ovfResult, new Var(raw, IrType.I32)));
                    } else {
                        insts.add(new BinOp(dest, switch (op) {
                            case IADD -> "add"; case ISUB -> "sub"; case IMUL -> "mul"; case IDIV -> "sdiv"; case IREM -> "srem";
                            case IAND -> "and"; case IOR -> "or"; case IXOR -> "xor"; default -> throw new RuntimeException();
                        }, IrType.I32, a.op, b.op));
                    }
                    push(stack, new SlotValue(IrType.I32, new Var(dest, IrType.I32), false));
                }
                case LADD, LSUB, LMUL, LDIV, LREM, LAND, LOR, LXOR -> {
                    SlotValue b = pop(stack); SlotValue a = pop(stack);
                    String dest = fresh("l");
                    boolean isDivRem = op == Opcode.LDIV || op == Opcode.LREM;
                    if (emit && isDivRem && b.op instanceof IntConst ic && ic.value() == 0L) {
                        throw new UnsupportedOperationException("division by zero is not supported");
                    }
                    if (emit && isDivRem && !(b.op instanceof IntConst)) {
                        String isZero = fresh("dz");
                        String divZeroLabel = freshBlockLabel("div_zero");
                        String divOkLabel = freshBlockLabel("div_ok");
                        insts.add(new ICmp(isZero, "eq", IrType.I64, b.op, new IntConst(0L, IrType.I64)));
                        extraBlocks.add(new IrBlock(label, List.of(), insts,
                                new CondBr(new Var(isZero, IrType.I1), divZeroLabel, divOkLabel)));
                        extraBlocks.add(new IrBlock(divZeroLabel, List.of(),
                                List.of(new Call(null, IrType.VOID, "llvm.jvm.throw_div_by_zero", List.of())),
                                new LlvmIr.Unreachable()));
                        label = divOkLabel;
                        insts = new ArrayList<>();
                    }
                    boolean divisorKnownNotNegOne = b.op instanceof IntConst ic && ic.value() != -1L;
                    if (isDivRem && !divisorKnownNotNegOne) {
                        String isMin = fresh("ldiv");
                        String isNeg1 = fresh("ldiv");
                        String ovf = fresh("ldiv");
                        String safeRhs = fresh("ldiv");
                        String raw = fresh("l");
                        insts.add(new ICmp(isMin, "eq", IrType.I64, a.op, new IntConst(Long.MIN_VALUE, IrType.I64)));
                        insts.add(new ICmp(isNeg1, "eq", IrType.I64, b.op, new IntConst(-1L, IrType.I64)));
                        insts.add(new BinOp(ovf, "and", IrType.I1, new Var(isMin, IrType.I1), new Var(isNeg1, IrType.I1)));
                        insts.add(new Select(safeRhs, IrType.I64, new Var(ovf, IrType.I1), new IntConst(1L, IrType.I64), b.op));
                        insts.add(new BinOp(raw, op == Opcode.LDIV ? "sdiv" : "srem", IrType.I64, a.op, new Var(safeRhs, IrType.I64)));
                        IrOperand ovfResult = op == Opcode.LDIV ? a.op : new IntConst(0L, IrType.I64);
                        insts.add(new Select(dest, IrType.I64, new Var(ovf, IrType.I1), ovfResult, new Var(raw, IrType.I64)));
                    } else {
                        insts.add(new BinOp(dest, switch (op) {
                            case LADD -> "add"; case LSUB -> "sub"; case LMUL -> "mul"; case LDIV -> "sdiv"; case LREM -> "srem";
                            case LAND -> "and"; case LOR -> "or"; case LXOR -> "xor"; default -> throw new RuntimeException();
                        }, IrType.I64, a.op, b.op));
                    }
                    push(stack, new SlotValue(IrType.I64, new Var(dest, IrType.I64), true));
                }
                case FADD, FSUB, FMUL, FDIV, FREM -> {
                    SlotValue b = pop(stack); SlotValue a = pop(stack);
                    String dest = fresh("f");
                    String bop = switch (op) {
                        case FADD -> "fadd"; case FSUB -> "fsub"; case FMUL -> "fmul"; case FDIV -> "fdiv"; case FREM -> "frem"; default -> throw new RuntimeException();
                    };
                    int flags = (op != Opcode.FREM) ? fastMathFlags : 0;
                    insts.add(new BinOp(dest, bop, IrType.F32, a.op, b.op, flags));
                    push(stack, new SlotValue(IrType.F32, new Var(dest, IrType.F32), false));
                }
                case DADD, DSUB, DMUL, DDIV, DREM -> {
                    SlotValue b = pop(stack); SlotValue a = pop(stack);
                    String dest = fresh("d");
                    String bop = switch (op) {
                        case DADD -> "fadd"; case DSUB -> "fsub"; case DMUL -> "fmul"; case DDIV -> "fdiv"; case DREM -> "frem"; default -> throw new RuntimeException();
                    };
                    int flags = (op != Opcode.DREM) ? fastMathFlags : 0;
                    insts.add(new BinOp(dest, bop, IrType.F64, a.op, b.op, flags));
                    push(stack, new SlotValue(IrType.F64, new Var(dest, IrType.F64), true));
                }
                case INEG -> { SlotValue a = pop(stack); String d=fresh("i"); insts.add(new BinOp(d,"sub",IrType.I32,new IntConst(0,IrType.I32),a.op)); push(stack,new SlotValue(IrType.I32,new Var(d,IrType.I32),false)); }
                case LNEG -> { SlotValue a = pop(stack); String d=fresh("l"); insts.add(new BinOp(d,"sub",IrType.I64,new IntConst(0,IrType.I64),a.op)); push(stack,new SlotValue(IrType.I64,new Var(d,IrType.I64),true)); }
                case FNEG -> { SlotValue a = pop(stack); String d=fresh("f"); insts.add(new LlvmIr.FNeg(d,IrType.F32,a.op)); push(stack,new SlotValue(IrType.F32,new Var(d,IrType.F32),false)); }
                case DNEG -> { SlotValue a = pop(stack); String d=fresh("d"); insts.add(new LlvmIr.FNeg(d,IrType.F64,a.op)); push(stack,new SlotValue(IrType.F64,new Var(d,IrType.F64),true)); }
                case ISHL, ISHR, IUSHR -> {
                    SlotValue sh = pop(stack); SlotValue v = pop(stack);
                    String masked = fresh("sh");
                    insts.add(new BinOp(masked, "and", IrType.I32, sh.op, new IntConst(31, IrType.I32)));
                    String d = fresh("i");
                    insts.add(new BinOp(d, op == Opcode.ISHL ? "shl" : (op == Opcode.ISHR ? "ashr" : "lshr"), IrType.I32, v.op, new Var(masked, IrType.I32)));
                    push(stack, new SlotValue(IrType.I32, new Var(d, IrType.I32), false));
                }
                case LSHL, LSHR, LUSHR -> {
                    SlotValue sh = pop(stack); SlotValue v = pop(stack);
                    String masked = fresh("sh");
                    insts.add(new BinOp(masked, "and", IrType.I32, sh.op, new IntConst(63, IrType.I32)));
                    String sh64 = fresh("sh64");
                    insts.add(new Cast(sh64, "zext", IrType.I32, new Var(masked, IrType.I32), IrType.I64));
                    String d = fresh("l");
                    insts.add(new BinOp(d, op == Opcode.LSHL ? "shl" : (op == Opcode.LSHR ? "ashr" : "lshr"), IrType.I64, v.op, new Var(sh64, IrType.I64)));
                    push(stack, new SlotValue(IrType.I64, new Var(d, IrType.I64), true));
                }
                case LCMP -> {
                    SlotValue b = pop(stack); SlotValue a = pop(stack);
                    String gt = fresh("gt"); String lt = fresh("lt"); String zextGt=fresh("z"); String zextLt=fresh("z"); String r=fresh("lcmp");
                    insts.add(new ICmp(gt, "sgt", IrType.I64, a.op, b.op));
                    insts.add(new ICmp(lt, "slt", IrType.I64, a.op, b.op));
                    insts.add(new Cast(zextGt, "zext", IrType.I1, new Var(gt, IrType.I1), IrType.I32));
                    insts.add(new Cast(zextLt, "zext", IrType.I1, new Var(lt, IrType.I1), IrType.I32));
                    insts.add(new BinOp(r, "sub", IrType.I32, new Var(zextGt, IrType.I32), new Var(zextLt, IrType.I32)));
                    push(stack, new SlotValue(IrType.I32, new Var(r, IrType.I32), false));
                }
                case FCMPL, FCMPG, DCMPL, DCMPG -> {
                    SlotValue b = pop(stack); SlotValue a = pop(stack);
                    boolean isDouble = (op == Opcode.DCMPL || op == Opcode.DCMPG);
                    IrType t = isDouble ? IrType.F64 : IrType.F32;
                    boolean g = (op == Opcode.FCMPG || op == Opcode.DCMPG);
                    // nan-aware: if unordered -> -1 for cmpl, +1 for cmpg
                    String gt = fresh("cmp"); String lt = fresh("cmp"); String zgt=fresh("z"); String zlt=fresh("z"); String sub=fresh("fcmp");
                    insts.add(new FCmp(gt, "ogt", t, a.op, b.op));
                    insts.add(new FCmp(lt, "olt", t, a.op, b.op));
                    insts.add(new Cast(zgt, "zext", IrType.I1, new Var(gt, IrType.I1), IrType.I32));
                    insts.add(new Cast(zlt, "zext", IrType.I1, new Var(lt, IrType.I1), IrType.I32));
                    insts.add(new BinOp(sub, "sub", IrType.I32, new Var(zgt, IrType.I32), new Var(zlt, IrType.I32)));
                    if (g) {
                        String uno = fresh("uno"); String sel=fresh("sel");
                        insts.add(new FCmp(uno, "uno", t, a.op, b.op));
                        insts.add(new Select(sel, IrType.I32, new Var(uno, IrType.I1), new IntConst(1, IrType.I32), new Var(sub, IrType.I32)));
                        push(stack, new SlotValue(IrType.I32, new Var(sel, IrType.I32), false));
                    } else {
                        String ord = fresh("ord"); String sel=fresh("sel");
                        insts.add(new FCmp(ord, "ord", t, a.op, b.op));
                        insts.add(new Select(sel, IrType.I32, new Var(ord, IrType.I1), new Var(sub, IrType.I32), new IntConst(-1, IrType.I32)));
                        push(stack, new SlotValue(IrType.I32, new Var(sel, IrType.I32), false));
                    }
                }
                case ARRAYLENGTH -> {
                    SlotValue arr = pop(stack);
                    String dest = fresh("len");
                    insts.add(new Call(dest, IrType.I32, "llvm.jvm.arraylength", List.of(arr.op)));
                    push(stack, new SlotValue(IrType.I32, new Var(dest, IrType.I32), false));
                }
                default -> throw new UnsupportedOperationException("unsupported operator: " + op);
            }
            return new SplitState(label, insts);
        }

        void handleConvert(ConvertInstruction ci, List<SlotValue> stack, List<IrInst> insts) {
            Opcode op = ci.opcode();
            SlotValue v = pop(stack);
            switch (op) {
                case I2L -> { String d=fresh("c"); insts.add(new Cast(d,"sext",IrType.I32,v.op,IrType.I64)); push(stack,new SlotValue(IrType.I64,new Var(d,IrType.I64),true)); }
                case L2I -> { String d=fresh("c"); insts.add(new Cast(d,"trunc",IrType.I64,v.op,IrType.I32)); push(stack,new SlotValue(IrType.I32,new Var(d,IrType.I32),false)); }
                case I2F -> { String d=fresh("c"); insts.add(new Cast(d,"sitofp",IrType.I32,v.op,IrType.F32)); push(stack,new SlotValue(IrType.F32,new Var(d,IrType.F32),false)); }
                case I2D -> { String d=fresh("c"); insts.add(new Cast(d,"sitofp",IrType.I32,v.op,IrType.F64)); push(stack,new SlotValue(IrType.F64,new Var(d,IrType.F64),true)); }
                case L2F -> { String d=fresh("c"); insts.add(new Cast(d,"sitofp",IrType.I64,v.op,IrType.F32)); push(stack,new SlotValue(IrType.F32,new Var(d,IrType.F32),false)); }
                case L2D -> { String d=fresh("c"); insts.add(new Cast(d,"sitofp",IrType.I64,v.op,IrType.F64)); push(stack,new SlotValue(IrType.F64,new Var(d,IrType.F64),true)); }
                case F2I -> { IrOperand r = emitSaturatingFpToSi(insts, v.op, IrType.F32, IrType.I32, -2147483648.0f, 2147483648.0f, Integer.MIN_VALUE, Integer.MAX_VALUE); push(stack,new SlotValue(IrType.I32,r,false)); }
                case F2L -> { IrOperand r = emitSaturatingFpToSi(insts, v.op, IrType.F32, IrType.I64, -9223372036854775808.0f, 9223372036854775808.0f, Long.MIN_VALUE, Long.MAX_VALUE); push(stack,new SlotValue(IrType.I64,r,true)); }
                case D2I -> { IrOperand r = emitSaturatingFpToSi(insts, v.op, IrType.F64, IrType.I32, -2147483648.0, 2147483647.0, Integer.MIN_VALUE, Integer.MAX_VALUE); push(stack,new SlotValue(IrType.I32,r,false)); }
                case D2L -> { IrOperand r = emitSaturatingFpToSi(insts, v.op, IrType.F64, IrType.I64, -9223372036854775808.0, 9223372036854775808.0, Long.MIN_VALUE, Long.MAX_VALUE); push(stack,new SlotValue(IrType.I64,r,true)); }
                case F2D -> { String d=fresh("c"); insts.add(new Cast(d,"fpext",IrType.F32,v.op,IrType.F64)); push(stack,new SlotValue(IrType.F64,new Var(d,IrType.F64),true)); }
                case D2F -> { String d=fresh("c"); insts.add(new Cast(d,"fptrunc",IrType.F64,v.op,IrType.F32)); push(stack,new SlotValue(IrType.F32,new Var(d,IrType.F32),false)); }
                case I2B -> { String d=fresh("c"); insts.add(new Cast(d,"trunc",IrType.I32,v.op,IrType.I8)); String e=fresh("c"); insts.add(new Cast(e,"sext",IrType.I8,new Var(d,IrType.I8),IrType.I32)); push(stack,new SlotValue(IrType.I32,new Var(e,IrType.I32),false)); }
                case I2C -> { String d=fresh("c"); insts.add(new BinOp(d,"and",IrType.I32,v.op,new IntConst(0xFFFF,IrType.I32))); push(stack,new SlotValue(IrType.I32,new Var(d,IrType.I32),false)); }
                case I2S -> { String d=fresh("c"); insts.add(new Cast(d,"trunc",IrType.I32,v.op,IrType.I16)); String e=fresh("c"); insts.add(new Cast(e,"sext",IrType.I16,new Var(d,IrType.I16),IrType.I32)); push(stack,new SlotValue(IrType.I32,new Var(e,IrType.I32),false)); }
                default -> throw new UnsupportedOperationException("unsupported conversion: " + op);
            }
        }

        IrOperand emitSaturatingFpToSi(List<IrInst> insts, IrOperand val, IrType srcType, IrType dstType,
                                       double minBound, double maxBound, long minInt, long maxInt) {
            FloatConst minC = new FloatConst(minBound, srcType);
            FloatConst maxC = new FloatConst(maxBound, srcType);
            FloatConst zeroC = new FloatConst(0.0, srcType);
            String gtMin = fresh("fp");
            String ltMax = fresh("fp");
            String inRange = fresh("fp");
            String safeVal = fresh("fp");
            String conv = fresh("c");
            String geMax = fresh("fp");
            String leMin = fresh("fp");
            String clampHi = fresh("sel");
            String clampLo = fresh("sel");
            insts.add(new FCmp(gtMin, "ogt", srcType, val, minC));
            insts.add(new FCmp(ltMax, "olt", srcType, val, maxC));
            insts.add(new BinOp(inRange, "and", IrType.I1, new Var(gtMin, IrType.I1), new Var(ltMax, IrType.I1)));
            insts.add(new Select(safeVal, srcType, new Var(inRange, IrType.I1), val, zeroC));
            insts.add(new Cast(conv, "fptosi", srcType, new Var(safeVal, srcType), dstType));
            insts.add(new FCmp(geMax, "oge", srcType, val, maxC));
            insts.add(new Select(clampHi, dstType, new Var(geMax, IrType.I1), new IntConst(maxInt, dstType), new Var(conv, dstType)));
            insts.add(new FCmp(leMin, "ole", srcType, val, minC));
            insts.add(new Select(clampLo, dstType, new Var(leMin, IrType.I1), new IntConst(minInt, dstType), new Var(clampHi, dstType)));
            return new Var(clampLo, dstType);
        }

        void handleStack(StackInstruction si, List<SlotValue> stack) {
            switch (si.opcode()) {
                case POP -> pop(stack);
                case POP2 -> {
                    SlotValue v = pop(stack);
                    if (!v.cat2) pop(stack);
                }
                case DUP -> { SlotValue v = pop(stack); if (v.cat2) throw new UnsupportedOperationException("dup on cat2"); push(stack,v); push(stack,v); }
                case DUP_X1 -> { SlotValue v1=pop(stack); SlotValue v2=pop(stack); if (v1.cat2||v2.cat2) throw new UnsupportedOperationException("dup_x1 cat2"); push(stack,v1); push(stack,v2); push(stack,v1); }
                case DUP_X2 -> {
                    SlotValue v1=pop(stack); SlotValue v2=pop(stack);
                    if (v1.cat2) throw new UnsupportedOperationException("dup_x2 cat2 form");
                    if (v2.cat2) { push(stack,v1); push(stack,v2); push(stack,v1); }
                    else { SlotValue v3=pop(stack); if (v3.cat2) throw new UnsupportedOperationException("dup_x2 bad form"); push(stack,v1); push(stack,v3); push(stack,v2); push(stack,v1); }
                }
                case DUP2 -> {
                    SlotValue v1=pop(stack);
                    if (v1.cat2) { push(stack,v1); push(stack,v1); }
                    else { SlotValue v2=pop(stack); if (v2.cat2) throw new UnsupportedOperationException("dup2 bad form"); push(stack,v2); push(stack,v1); push(stack,v2); push(stack,v1); }
                }
                case DUP2_X1 -> {
                    SlotValue v1=pop(stack);
                    if (v1.cat2) { SlotValue v2=pop(stack); if (v2.cat2) throw new UnsupportedOperationException("dup2_x1 bad"); push(stack,v1); push(stack,v2); push(stack,v1); }
                    else { SlotValue v2=pop(stack); SlotValue v3=pop(stack); if (v2.cat2||v3.cat2) throw new UnsupportedOperationException("dup2_x1 bad"); push(stack,v2); push(stack,v1); push(stack,v3); push(stack,v2); push(stack,v1); }
                }
                case DUP2_X2 -> {
                    SlotValue v1=pop(stack);
                    if (v1.cat2) { SlotValue v2=pop(stack); if (v2.cat2) { push(stack,v1); push(stack,v2); push(stack,v1); } else { SlotValue v3=pop(stack); if (v3.cat2) throw new UnsupportedOperationException("dup2_x2 bad"); push(stack,v1); push(stack,v3); push(stack,v2); push(stack,v1); } }
                    else { SlotValue v2=pop(stack); SlotValue v3=pop(stack); if (v2.cat2) throw new UnsupportedOperationException("dup2_x2 bad"); if (v3.cat2) { push(stack,v2); push(stack,v1); push(stack,v3); push(stack,v2); push(stack,v1); } else { SlotValue v4=pop(stack); if (v4.cat2) throw new UnsupportedOperationException("dup2_x2 bad"); push(stack,v2); push(stack,v1); push(stack,v4); push(stack,v3); push(stack,v2); push(stack,v1); } }
                }
                case SWAP -> { SlotValue v1=pop(stack); SlotValue v2=pop(stack); if (v1.cat2||v2.cat2) throw new UnsupportedOperationException("swap cat2"); push(stack,v1); push(stack,v2); }
                default -> throw new UnsupportedOperationException("unsupported stack op: " + si.opcode());
            }
        }

        void handleArrayLoad(ArrayLoadInstruction ali, List<SlotValue> stack, List<IrInst> insts) {
            TypeKind tk = ali.typeKind();
            SlotValue idx = pop(stack);
            SlotValue arr = pop(stack);
            IrType elemType = irTypeOfTypeKind(tk);
            if (elemType == IrType.PTR) throw new UnsupportedOperationException("reference array loads are not supported");
            int stride = elemType.byteSize;
            IrOperand off = toLongIndex(insts, idx);
            String gep = fresh("gep");
            insts.add(new Gep(gep, stride, arr.op, off));
            String ld = fresh("ld");
            insts.add(new Load(ld, elemType, new Var(gep, IrType.PTR)));
            IrOperand val = new Var(ld, elemType);
            IrType stackType = (elemType == IrType.I64) ? IrType.I64 : (elemType == IrType.F32 ? IrType.F32 : (elemType == IrType.F64 ? IrType.F64 : IrType.I32));
            if (elemType == IrType.I8 || elemType == IrType.I16) {
                // sign/zero extension behavior: baload is signed byte, caload is unsigned char, saload signed short, iaload int
                // For simplicity treat as sign-extended to i32 (matches JVM for baload/saload; caload unsigned but char arrays rare in test). 
                // Better handle by type kind.
                String ext = fresh("ext");
                if (tk == TypeKind.CHAR) {
                    insts.add(new Cast(ext, "zext", elemType, val, IrType.I32));
                } else {
                    insts.add(new Cast(ext, "sext", elemType, val, IrType.I32));
                }
                val = new Var(ext, IrType.I32);
                stackType = IrType.I32;
            } else if (elemType == IrType.I1) {
                String ext = fresh("ext");
                insts.add(new Cast(ext, "zext", elemType, val, IrType.I32));
                val = new Var(ext, IrType.I32);
                stackType = IrType.I32;
            }
            push(stack, new SlotValue(stackType, val, stackType == IrType.I64 || stackType == IrType.F64));
        }

        void handleArrayStore(ArrayStoreInstruction asi, List<SlotValue> stack, List<IrInst> insts) {
            TypeKind tk = asi.typeKind();
            SlotValue val = pop(stack);
            SlotValue idx = pop(stack);
            SlotValue arr = pop(stack);
            IrType elemType = irTypeOfTypeKind(tk);
            if (elemType == IrType.PTR) throw new UnsupportedOperationException("reference array stores are not supported");
            int stride = elemType.byteSize;
            IrOperand off = toLongIndex(insts, idx);
            String gep = fresh("gep");
            insts.add(new Gep(gep, stride, arr.op, off));
            IrOperand storeVal = val.op;
            if (elemType == IrType.I8 || elemType == IrType.I16 || elemType == IrType.I1) {
                String trunc = fresh("trunc");
                insts.add(new Cast(trunc, "trunc", IrType.I32, val.op, elemType));
                storeVal = new Var(trunc, elemType);
            } else {
                storeVal = coerce(insts, val, elemType).op;
            }
            insts.add(new Store(elemType, storeVal, new Var(gep, IrType.PTR)));
        }

        IrOperand toLongIndex(List<IrInst> insts, SlotValue idx) {
            IrOperand i = idx.op;
            if (idx.type == IrType.I64) return i;
            String ext = fresh("idx");
            insts.add(new Cast(ext, "sext", IrType.I32, i, IrType.I64));
            return new Var(ext, IrType.I64);
        }

        void handleBranch(BranchInstruction br, List<SlotValue> stack, List<IrInst> insts, List<Edge> edges, boolean emit, String label, int nextIndex) {
            Opcode op = br.opcode();
            int target = indexOf(br.target());
            int fallthrough = nextInstructionIndex(nextIndex);
            switch (op) {
                case GOTO, GOTO_W -> {
                    edges.add(new Edge(target, copyStack(stack)));
                    emitStackSpills(target, stack, insts, emit);
                    if (emit) this.pendingTerminator = new Br(blockName(target));
                }
                case IFEQ, IFNE, IFLT, IFGE, IFGT, IFLE -> {
                    SlotValue v = pop(stack);
                    String cmp = fresh("cmp");
                    String pred = switch (op) { case IFEQ -> "eq"; case IFNE -> "ne"; case IFLT -> "slt"; case IFGE -> "sge"; case IFGT -> "sgt"; case IFLE -> "sle"; default -> ""; };
                    insts.add(new ICmp(cmp, pred, IrType.I32, v.op, new IntConst(0, IrType.I32)));
                    emitCondBranch(target, fallthrough, stack, insts, edges, emit, cmp);
                }
                case IFNULL, IFNONNULL -> {
                    SlotValue v = pop(stack);
                    String cmp = fresh("cmp");
                    String pred = op == Opcode.IFNULL ? "eq" : "ne";
                    insts.add(new ICmp(cmp, pred, IrType.PTR, v.op, LlvmIr.NullPtr.INSTANCE));
                    emitCondBranch(target, fallthrough, stack, insts, edges, emit, cmp);
                }
                case IF_ICMPEQ, IF_ICMPNE, IF_ICMPLT, IF_ICMPGE, IF_ICMPGT, IF_ICMPLE -> {
                    SlotValue b = pop(stack); SlotValue a = pop(stack);
                    String cmp = fresh("cmp");
                    String pred = switch (op) { case IF_ICMPEQ -> "eq"; case IF_ICMPNE -> "ne"; case IF_ICMPLT -> "slt"; case IF_ICMPGE -> "sge"; case IF_ICMPGT -> "sgt"; case IF_ICMPLE -> "sle"; default -> ""; };
                    insts.add(new ICmp(cmp, pred, IrType.I32, a.op, b.op));
                    emitCondBranch(target, fallthrough, stack, insts, edges, emit, cmp);
                }
                case IF_ACMPEQ, IF_ACMPNE -> {
                    SlotValue b = pop(stack); SlotValue a = pop(stack);
                    String cmp = fresh("cmp");
                    String pred = op == Opcode.IF_ACMPEQ ? "eq" : "ne";
                    insts.add(new ICmp(cmp, pred, IrType.PTR, a.op, b.op));
                    emitCondBranch(target, fallthrough, stack, insts, edges, emit, cmp);
                }
                default -> throw new UnsupportedOperationException("unsupported branch: " + op);
            }
        }

        IrTerminator pendingTerminator;

        void emitCondBranch(int target, int fallthrough, List<SlotValue> stack, List<IrInst> insts, List<Edge> edges, boolean emit, String cmpName) {
            if (fallthrough < 0) {
                throw new UnsupportedOperationException("conditional branch missing fallthrough target");
            }
            edges.add(new Edge(target, copyStack(stack)));
            emitStackSpills(target, stack, insts, emit);
            edges.add(new Edge(fallthrough, copyStack(stack)));
            if (fallthrough != target) emitStackSpills(fallthrough, stack, insts, emit);
            if (emit) pendingTerminator = new CondBr(new Var(cmpName, IrType.I1), blockName(target), blockName(fallthrough));
        }

        static final int FALLTHROUGH = Integer.MIN_VALUE;

        void handleInvoke(InvokeInstruction inv, List<SlotValue> stack, List<IrInst> insts) {
            if (inv.opcode() != Opcode.INVOKESTATIC) {
                throw new UnsupportedOperationException("only invokestatic is supported");
            }
            String ownerName = inv.owner().asInternalName();
            String name = inv.name().stringValue();
            MethodTypeDesc mtd = inv.typeSymbol();
            List<ClassDesc> argDescs = mtd.parameterList();
            List<SlotValue> args = new ArrayList<>();
            for (int i = argDescs.size() - 1; i >= 0; i--) args.add(0, pop(stack));

            // Math intrinsics
            if (ownerName.equals("java/lang/Math")) {
                handleMathInvoke(name, mtd, args, stack, insts);
                return;
            }
            if (ownerName.equals("java/lang/Integer") && name.equals("bitCount") && argDescs.size() == 1) {
                String d = fresh("ctpop");
                insts.add(new Call(d, IrType.I32, "llvm.ctpop.i32", List.of(args.get(0).op)));
                push(stack, new SlotValue(IrType.I32, new Var(d, IrType.I32), false));
                return;
            }
            if (ownerName.equals("java/lang/Long") && name.equals("bitCount") && argDescs.size() == 1) {
                String d = fresh("ctpop");
                insts.add(new Call(d, IrType.I64, "llvm.ctpop.i64", List.of(args.get(0).op)));
                String t = fresh("trunc");
                insts.add(new Cast(t, "trunc", IrType.I64, new Var(d, IrType.I64), IrType.I32));
                push(stack, new SlotValue(IrType.I32, new Var(t, IrType.I32), false));
                return;
            }
            if (ownerName.equals("java/lang/Float") && name.equals("floatToRawIntBits")) {
                String d=fresh("bc"); insts.add(new Cast(d, "bitcast", IrType.F32, args.get(0).op, IrType.I32)); push(stack,new SlotValue(IrType.I32,new Var(d,IrType.I32),false)); return;
            }
            if (ownerName.equals("java/lang/Float") && name.equals("intBitsToFloat")) {
                String d=fresh("bc"); insts.add(new Cast(d, "bitcast", IrType.I32, args.get(0).op, IrType.F32)); push(stack,new SlotValue(IrType.F32,new Var(d,IrType.F32),false)); return;
            }
            if (ownerName.equals("java/lang/Double") && name.equals("doubleToRawLongBits")) {
                String d=fresh("bc"); insts.add(new Cast(d, "bitcast", IrType.F64, args.get(0).op, IrType.I64)); push(stack,new SlotValue(IrType.I64,new Var(d,IrType.I64),true)); return;
            }
            if (ownerName.equals("java/lang/Double") && name.equals("longBitsToDouble")) {
                String d=fresh("bc"); insts.add(new Cast(d, "bitcast", IrType.I64, args.get(0).op, IrType.F64)); push(stack,new SlotValue(IrType.F64,new Var(d,IrType.F64),true)); return;
            }

            // Helper method lowering (same class or registered helper class)
            if (depth >= 4) throw new UnsupportedOperationException("helper inlining depth exceeded");
            Class<?> targetOwner = resolveOwnerClass(ownerName);
            if (targetOwner == null) throw new UnsupportedOperationException("unsupported invokestatic owner: " + ownerName);
            MethodType mt = methodTypeFromDesc(mtd);
            // only primitive/array params
            for (Class<?> p : mt.parameterArray()) {
                if (!(p.isPrimitive() || (p.isArray() && p.getComponentType().isPrimitive()))) {
                    throw new UnsupportedOperationException("unsupported helper param type: " + p.getName());
                }
            }
            if (!(mt.returnType().isPrimitive() || mt.returnType() == void.class)) {
                throw new UnsupportedOperationException("unsupported helper return type: " + mt.returnType().getName());
            }
            String key = helperKey(targetOwner, name, mt);
            IrFunction callee = helpers.get(key);
            if (callee == null) {
                String calleeIrName = name;
                if (!usedIrNames.add(calleeIrName)) {
                    String base = targetOwner.getSimpleName().replace('$', '_') + "_" + name;
                    int suffix = 0;
                    do {
                        calleeIrName = base + "_" + (suffix++);
                    } while (!usedIrNames.add(calleeIrName));
                }
                if (inProgressHelpers.contains(key)) {
                    throw new UnsupportedOperationException("recursive helper is not supported: " + name);
                }
                LowerResult lr = lower0(targetOwner, name, calleeIrName, mt, helpers, usedIrNames, inProgressHelpers, depth + 1);
                if (!lr.supported()) throw new UnsupportedOperationException("unsupported helper " + name + ": " + lr.reason());
                callee = helpers.get(key);
                if (callee == null) {
                    for (IrFunction f : lr.irModule().functions()) {
                        if (f.name().equals(calleeIrName)) { callee = f; break; }
                    }
                }
                if (callee == null) throw new UnsupportedOperationException("helper not lowered: " + name);
            }
            IrType ret = callee.returnType();
            List<IrOperand> callArgs = new ArrayList<>();
            for (int i = 0; i < args.size(); i++) callArgs.add(args.get(i).op);
            if (ret == IrType.VOID) {
                insts.add(new Call(null, IrType.VOID, callee.name(), callArgs));
            } else {
                String d = fresh("call");
                insts.add(new Call(d, ret, callee.name(), callArgs));
                push(stack, new SlotValue(ret, new Var(d, ret), ret == IrType.I64 || ret == IrType.F64));
            }
        }

        void handleMathInvoke(String name, MethodTypeDesc mtd, List<SlotValue> args, List<SlotValue> stack, List<IrInst> insts) {
            String retDesc = mtd.returnType().descriptorString();
            if (name.equals("sqrt") && args.size() == 1) {
                if (retDesc.equals("D")) { String d=fresh("m"); insts.add(new Call(d,IrType.F64,"llvm.sqrt.f64",List.of(args.get(0).op))); push(stack,new SlotValue(IrType.F64,new Var(d,IrType.F64),true)); return; }
                if (retDesc.equals("F")) { String d=fresh("m"); insts.add(new Call(d,IrType.F32,"llvm.sqrt.f32",List.of(args.get(0).op))); push(stack,new SlotValue(IrType.F32,new Var(d,IrType.F32),false)); return; }
            }
            if (name.equals("abs") && args.size() == 1) {
                if (retDesc.equals("D")) { String d=fresh("m"); insts.add(new Call(d,IrType.F64,"llvm.fabs.f64",List.of(args.get(0).op))); push(stack,new SlotValue(IrType.F64,new Var(d,IrType.F64),true)); return; }
                if (retDesc.equals("F")) { String d=fresh("m"); insts.add(new Call(d,IrType.F32,"llvm.fabs.f32",List.of(args.get(0).op))); push(stack,new SlotValue(IrType.F32,new Var(d,IrType.F32),false)); return; }
                if (retDesc.equals("I")) { String d=fresh("m"); insts.add(new Call(d,IrType.I32,"llvm.abs.i32",List.of(args.get(0).op, new IntConst(0, IrType.I1)))); push(stack,new SlotValue(IrType.I32,new Var(d,IrType.I32),false)); return; }
                if (retDesc.equals("J")) { String d=fresh("m"); insts.add(new Call(d,IrType.I64,"llvm.abs.i64",List.of(args.get(0).op, new IntConst(0, IrType.I1)))); push(stack,new SlotValue(IrType.I64,new Var(d,IrType.I64),true)); return; }
            }
            if (name.equals("min") && args.size() == 2) {
                if (retDesc.equals("I")) { String d=fresh("m"); insts.add(new Call(d,IrType.I32,"llvm.smin.i32",List.of(args.get(0).op,args.get(1).op))); push(stack,new SlotValue(IrType.I32,new Var(d,IrType.I32),false)); return; }
                if (retDesc.equals("J")) { String d=fresh("m"); insts.add(new Call(d,IrType.I64,"llvm.smin.i64",List.of(args.get(0).op,args.get(1).op))); push(stack,new SlotValue(IrType.I64,new Var(d,IrType.I64),true)); return; }
                if (retDesc.equals("F")) { String d=fresh("m"); insts.add(new Call(d,IrType.F32,"llvm.minimum.f32",List.of(args.get(0).op,args.get(1).op))); push(stack,new SlotValue(IrType.F32,new Var(d,IrType.F32),false)); return; }
                if (retDesc.equals("D")) { String d=fresh("m"); insts.add(new Call(d,IrType.F64,"llvm.minimum.f64",List.of(args.get(0).op,args.get(1).op))); push(stack,new SlotValue(IrType.F64,new Var(d,IrType.F64),true)); return; }
            }
            if (name.equals("max") && args.size() == 2) {
                if (retDesc.equals("I")) { String d=fresh("m"); insts.add(new Call(d,IrType.I32,"llvm.smax.i32",List.of(args.get(0).op,args.get(1).op))); push(stack,new SlotValue(IrType.I32,new Var(d,IrType.I32),false)); return; }
                if (retDesc.equals("J")) { String d=fresh("m"); insts.add(new Call(d,IrType.I64,"llvm.smax.i64",List.of(args.get(0).op,args.get(1).op))); push(stack,new SlotValue(IrType.I64,new Var(d,IrType.I64),true)); return; }
                if (retDesc.equals("F")) { String d=fresh("m"); insts.add(new Call(d,IrType.F32,"llvm.maximum.f32",List.of(args.get(0).op,args.get(1).op))); push(stack,new SlotValue(IrType.F32,new Var(d,IrType.F32),false)); return; }
                if (retDesc.equals("D")) { String d=fresh("m"); insts.add(new Call(d,IrType.F64,"llvm.maximum.f64",List.of(args.get(0).op,args.get(1).op))); push(stack,new SlotValue(IrType.F64,new Var(d,IrType.F64),true)); return; }
            }
            if (name.equals("fma") && args.size() == 3) {
                if (retDesc.equals("F")) { String d=fresh("m"); insts.add(new Call(d,IrType.F32,"llvm.fma.f32",List.of(args.get(0).op,args.get(1).op,args.get(2).op), fastMathFlags, LlvmIr.TailKind.NONE)); push(stack,new SlotValue(IrType.F32,new Var(d,IrType.F32),false)); return; }
                if (retDesc.equals("D")) { String d=fresh("m"); insts.add(new Call(d,IrType.F64,"llvm.fma.f64",List.of(args.get(0).op,args.get(1).op,args.get(2).op), fastMathFlags, LlvmIr.TailKind.NONE)); push(stack,new SlotValue(IrType.F64,new Var(d,IrType.F64),true)); return; }
            }
            if (name.equals("floor") && args.size() == 1) {
                if (retDesc.equals("D")) { String d=fresh("m"); insts.add(new Call(d,IrType.F64,"llvm.floor.f64",List.of(args.get(0).op))); push(stack,new SlotValue(IrType.F64,new Var(d,IrType.F64),true)); return; }
            }
            if (name.equals("ceil") && args.size() == 1) {
                if (retDesc.equals("D")) { String d=fresh("m"); insts.add(new Call(d,IrType.F64,"llvm.ceil.f64",List.of(args.get(0).op))); push(stack,new SlotValue(IrType.F64,new Var(d,IrType.F64),true)); return; }
            }
            throw new UnsupportedOperationException("unsupported Math method: " + name + mtd);
        }

        Class<?> resolveOwnerClass(String internalName) {
            String binary = internalName.replace('/', '.');
            if (binary.equals(owner.getName())) return owner;
            try { return Class.forName(binary, false, owner.getClassLoader()); } catch (Throwable ignored) {}
            try { return Class.forName(binary, false, ClassLoader.getSystemClassLoader()); } catch (Throwable ignored) {}
            return null;
        }

        MethodType methodTypeFromDesc(MethodTypeDesc mtd) {
            Class<?> ret = classFromDesc(mtd.returnType());
            List<ClassDesc> ps = mtd.parameterList();
            Class<?>[] args = new Class<?>[ps.size()];
            for (int i = 0; i < ps.size(); i++) args[i] = classFromDesc(ps.get(i));
            return MethodType.methodType(ret, args);
        }

        Class<?> classFromDesc(ClassDesc cd) {
            return switch (cd.descriptorString()) {
                case "V" -> void.class;
                case "Z" -> boolean.class;
                case "B" -> byte.class;
                case "S" -> short.class;
                case "C" -> char.class;
                case "I" -> int.class;
                case "J" -> long.class;
                case "F" -> float.class;
                case "D" -> double.class;
                default -> {
                    String desc = cd.descriptorString();
                    String binaryName;
                    if (desc.startsWith("[")) {
                        binaryName = desc.replace('/', '.');
                    } else if (desc.startsWith("L") && desc.endsWith(";")) {
                        binaryName = desc.substring(1, desc.length() - 1).replace('/', '.');
                    } else {
                        binaryName = cd.packageName().isEmpty() ? cd.displayName() : cd.packageName() + "." + cd.displayName();
                    }
                    try {
                        yield Class.forName(binaryName, false, owner.getClassLoader());
                    } catch (Throwable e) {
                        throw new UnsupportedOperationException("unsupported type desc: " + desc);
                    }
                }
            };
        }
    }
}
