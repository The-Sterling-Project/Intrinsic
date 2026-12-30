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
 * The basic pointer alias analysis and underlying object offset logic
 * comes from llvm/lib/Analysis/BasicAliasAnalysis.cpp.
 *
 * Part of the LLVM Project, under the Apache License v2.0 with LLVM Exceptions.
 * See https://llvm.org/LICENSE.txt for license information.
 * SPDX-License-Identifier: Apache-2.0 WITH LLVM-exception
 */
package intrinsic.llvm.pass;

import intrinsic.llvm.LlvmIr.Alloca;
import intrinsic.llvm.LlvmIr.Cast;
import intrinsic.llvm.LlvmIr.Gep;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.NullPtr;
import intrinsic.llvm.LlvmIr.Var;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class BasicAA {

    public enum AliasResult {
        NO_ALIAS,
        MUST_ALIAS,
        MAY_ALIAS
    }

    public record PointerLoc(IrOperand base, long offsetBytes, boolean hasConstantOffset) {}

    private final Map<String, IrInst> defs;
    private final Set<String> allocas;
    private final Map<String, IrParam> paramsByName;
    private final Map<String, IrOperand> subst;

    public BasicAA(List<IrBlock> blocks, List<IrParam> params, Map<String, IrOperand> subst) {
        this.defs = new HashMap<>();
        this.allocas = new HashSet<>();
        this.paramsByName = new HashMap<>();
        this.subst = subst != null ? subst : Map.of();

        for (IrParam p : params) {
            this.paramsByName.put(p.name(), p);
        }
        for (IrBlock b : blocks) {
            for (IrInst inst : b.instructions()) {
                String d = IrPassContext.destOf(inst);
                if (d != null) {
                    this.defs.put(d, inst);
                }
                if (inst instanceof Alloca a) {
                    this.allocas.add(a.dest());
                }
            }
        }
    }

    public static AliasResult alias(IrOperand p1, int size1, IrOperand p2, int size2,
                                    List<IrBlock> blocks, List<IrParam> params,
                                    Map<String, IrOperand> subst) {
        return new BasicAA(blocks, params, subst).alias(p1, size1, p2, size2);
    }

    public AliasResult alias(IrOperand p1, int size1, IrOperand p2, int size2) {
        PointerLoc loc1 = resolvePointer(p1);
        PointerLoc loc2 = resolvePointer(p2);
        IrOperand b1 = loc1.base();
        IrOperand b2 = loc2.base();

        if (b1.equals(b2)) {
            if (loc1.hasConstantOffset() && loc2.hasConstantOffset()) {
                long off1 = loc1.offsetBytes();
                long off2 = loc2.offsetBytes();
                if (off1 == off2 && size1 == size2 && size1 > 0) {
                    return AliasResult.MUST_ALIAS;
                }
                if (size1 > 0 && size2 > 0 && rangesDisjoint(off1, size1, off2, size2)) {
                    return AliasResult.NO_ALIAS;
                }
            }
            return AliasResult.MAY_ALIAS;
        }

        boolean a1 = isAlloca(b1);
        boolean a2 = isAlloca(b2);
        if (a1 && a2) {
            return AliasResult.NO_ALIAS;
        }

        IrParam param1 = paramOf(b1);
        IrParam param2 = paramOf(b2);
        if ((a1 && param2 != null) || (a2 && param1 != null)) {
            return AliasResult.NO_ALIAS;
        }

        if (param1 != null && param2 != null && (param1.noalias() || param2.noalias())) {
            return AliasResult.NO_ALIAS;
        }

        if ((a1 && b2 instanceof NullPtr) || (a2 && b1 instanceof NullPtr)) {
            return AliasResult.NO_ALIAS;
        }

        return AliasResult.MAY_ALIAS;
    }

    public PointerLoc resolvePointer(IrOperand ptr) {
        IrOperand cur = IrPassContext.resolve(ptr, subst);
        long offset = 0L;
        boolean hasConstOffset = true;
        Set<String> seen = null;
        int steps = 0;

        while (cur instanceof Var v) {
            if (++steps > 8) {
                if (seen == null) {
                    seen = new HashSet<>();
                }
                if (!seen.add(v.name())) {
                    break;
                }
            }
            IrInst def = defs.get(v.name());
            if (def instanceof Gep g) {
                IrOperand idx = IrPassContext.resolve(g.index(), subst);
                if (hasConstOffset && idx instanceof IntConst ic) {
                    try {
                        long delta = Math.multiplyExact(ic.type().narrowSigned(ic.value()), (long) g.strideBytes());
                        offset = Math.addExact(offset, delta);
                    } catch (ArithmeticException overflow) {
                        hasConstOffset = false;
                    }
                } else {
                    hasConstOffset = false;
                }
                cur = IrPassContext.resolve(g.base(), subst);
            } else if (def instanceof Cast c && "bitcast".equals(c.op())) {
                cur = IrPassContext.resolve(c.value(), subst);
            } else {
                break;
            }
        }
        return new PointerLoc(cur, offset, hasConstOffset);
    }

    private boolean isAlloca(IrOperand op) {
        return op instanceof Var v && allocas.contains(v.name());
    }

    private IrParam paramOf(IrOperand op) {
        return op instanceof Var v ? paramsByName.get(v.name()) : null;
    }

    private static boolean rangesDisjoint(long off1, int size1, long off2, int size2) {
        if (off1 < off2) {
            return Long.compareUnsigned(off2 - off1, size1) >= 0;
        }
        if (off2 < off1) {
            return Long.compareUnsigned(off1 - off2, size2) >= 0;
        }
        return false;
    }
}
