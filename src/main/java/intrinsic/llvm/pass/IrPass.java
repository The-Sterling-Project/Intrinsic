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

import intrinsic.llvm.LlvmIr.IrBlock;
import java.util.List;

public interface IrPass {
    List<IrBlock> run(List<IrBlock> blocks, IrPassContext ctx);
}
