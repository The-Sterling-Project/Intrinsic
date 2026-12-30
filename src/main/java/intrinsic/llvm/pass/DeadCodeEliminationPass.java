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
 */
package intrinsic.llvm.pass;

import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.Unreachable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class DeadCodeEliminationPass {
    private DeadCodeEliminationPass() {
    }

    public static List<IrBlock> eliminateDeadCode(List<IrBlock> blocks) {
        Map<String, IrPhi> phiDefs = new HashMap<>();
        Map<String, IrInst> instDefs = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (IrBlock b : blocks) {
            for (IrPhi phi : b.phis()) {
                if (phiDefs.putIfAbsent(phi.dest(), phi) != null) {
                    ambiguous.add(phi.dest());
                }
            }
            for (IrInst inst : b.instructions()) {
                if (!IrPassContext.isPure(inst)) continue;
                String dest = IrPassContext.pureDest(inst);
                if (dest != null && (instDefs.putIfAbsent(dest, inst) != null || phiDefs.containsKey(dest))) {
                    ambiguous.add(dest);
                }
            }
        }
        for (String name : phiDefs.keySet()) {
            if (instDefs.containsKey(name)) {
                ambiguous.add(name);
            }
        }

        Set<String> live = new HashSet<>(ambiguous);
        Deque<String> work = new ArrayDeque<>();
        for (IrBlock b : blocks) {
            if (!ambiguous.isEmpty()) {
                for (IrPhi phi : b.phis()) {
                    if (ambiguous.contains(phi.dest())) {
                        for (IrIncoming inc : phi.incomings()) {
                            IrPassContext.enqueueOperand(inc.value(), live, work);
                        }
                    }
                }
            }
            for (IrInst inst : b.instructions()) {
                if (!IrPassContext.isPure(inst) || (!ambiguous.isEmpty() && ambiguous.contains(IrPassContext.pureDest(inst)))) {
                    IrPassContext.enqueueInstOperands(inst, live, work);
                }
            }
            switch (b.terminator()) {
                case Ret r -> IrPassContext.enqueueOperand(r.value(), live, work);
                case CondBr cbr -> IrPassContext.enqueueOperand(cbr.cond(), live, work);
                case Switch sw -> IrPassContext.enqueueOperand(sw.value(), live, work);
                case Br ignored -> {}
                case Unreachable ignored -> {}
            }
        }

        while (!work.isEmpty()) {
            String name = work.removeFirst();
            if (ambiguous.contains(name)) continue;
            IrPhi phi = phiDefs.get(name);
            if (phi != null) {
                for (IrIncoming inc : phi.incomings()) {
                    IrPassContext.enqueueOperand(inc.value(), live, work);
                }
                continue;
            }
            IrInst inst = instDefs.get(name);
            if (inst != null) {
                IrPassContext.enqueueInstOperands(inst, live, work);
            }
        }

        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            List<IrPhi> livePhis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                if (live.contains(phi.dest())) {
                    livePhis.add(phi);
                }
            }
            List<IrInst> liveInsts = new ArrayList<>(b.instructions().size());
            for (IrInst inst : b.instructions()) {
                if (IrPassContext.isPure(inst)) {
                    String dest = IrPassContext.pureDest(inst);
                    if (dest != null && !live.contains(dest)) {
                        continue;
                    }
                }
                liveInsts.add(inst);
            }
            out.add(new IrBlock(b.label(), livePhis, liveInsts, b.terminator()));
        }
        return out;
    }
}
