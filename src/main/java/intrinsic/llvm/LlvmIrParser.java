package intrinsic.llvm;

import intrinsic.llvm.LlvmIr.AtomicOrdering;
import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.Call;
import intrinsic.llvm.LlvmIr.Cast;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.FCmp;
import intrinsic.llvm.LlvmIr.FNeg;
import intrinsic.llvm.LlvmIr.FastMath;
import intrinsic.llvm.LlvmIr.FloatConst;
import intrinsic.llvm.LlvmIr.Gep;
import intrinsic.llvm.LlvmIr.ICmp;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrModule;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrTerminator;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.NullPtr;
import intrinsic.llvm.LlvmIr.OpFlags;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.TailKind;
import intrinsic.llvm.LlvmIr.Unreachable;
import intrinsic.llvm.LlvmIr.Var;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class LlvmIrParser {
    private static final Pattern DEFINE_PATTERN = Pattern.compile(
            "^define\\b.*?\\b(void|i1|i8|i16|i32|i64|float|double|ptr)(?:\\s+addrspace\\(\\d+\\))?\\s+@(\"(?:[^\"\\\\]|\\\\.)*\"|[A-Za-z0-9_.$\\-]+)\\s*\\(");
    private static final Pattern LABEL_PATTERN = Pattern.compile("^(\"(?:[^\"\\\\]|\\\\.)*\"|[A-Za-z0-9_.$\\-]+):$");
    private static final Pattern ASSIGN_PATTERN = Pattern.compile("^(%(?:\"(?:[^\"\\\\]|\\\\.)*\"|[A-Za-z0-9_.$\\-]+))\\s*=\\s*(.+)$");
    private static final Pattern PHI_ENTRY_PATTERN = Pattern.compile("\\[\\s*([^,\\]]+?)\\s*,\\s*(%(?:\"(?:[^\"\\\\]|\\\\.)*\"|[A-Za-z0-9_.$\\-]+))\\s*]");

    private LlvmIrParser() {
    }

    public static IrModule parse(String llvmIr) {
        if (llvmIr == null || llvmIr.isBlank()) {
            throw new IllegalArgumentException("LLVM IR is empty");
        }
        String[] lines = llvmIr.split("\\R");
        List<IrFunction> functions = new ArrayList<>();
        int i = 0;
        while (i < lines.length) {
            String line = stripComment(lines[i]).trim();
            if (line.startsWith("define ")) {
                int endHeader = i;
                while (endHeader < lines.length && findOutsideQuotes(stripComment(lines[endHeader]), '{') < 0) {
                    endHeader++;
                }
                if (endHeader >= lines.length) {
                    throw new IllegalArgumentException("Unterminated function definition: " + line);
                }
                StringBuilder header = new StringBuilder();
                for (int k = i; k <= endHeader; k++) {
                    header.append(' ').append(stripComment(lines[k]).trim());
                }
                String fullHeader = header.toString().trim();
                int braceIdx = findOutsideQuotes(fullHeader, '{');
                String headerStr = fullHeader.substring(0, braceIdx).trim();
                String trailing = fullHeader.substring(braceIdx + 1).trim();

                Matcher dm = DEFINE_PATTERN.matcher(headerStr);
                if (!dm.find()) {
                    throw new IllegalArgumentException("Unsupported function signature: " + headerStr);
                }
                IrType retType = IrType.parse(dm.group(1));
                String fnName = unquoteIdentifier(dm.group(2));
                int openIdx = dm.end() - 1;
                int closeIdx = findMatchingParen(headerStr, openIdx);
                if (closeIdx < 0) {
                    throw new IllegalArgumentException("Malformed parameter list: " + headerStr);
                }
                String paramStr = headerStr.substring(openIdx + 1, closeIdx);
                List<IrParam> params = parseParams(paramStr);

                List<String> bodyLines = new ArrayList<>();
                i = endHeader + 1;
                boolean closed = false;
                if (!trailing.isEmpty()) {
                    int closeBrace = findOutsideQuotes(trailing, '}');
                    if (closeBrace >= 0) {
                        String before = trailing.substring(0, closeBrace).trim();
                        if (!before.isEmpty()) {
                            bodyLines.add(before);
                        }
                        closed = true;
                    } else {
                        bodyLines.add(trailing);
                    }
                }
                while (!closed && i < lines.length) {
                    String bLine = stripComment(lines[i]).trim();
                    i++;
                    if (bLine.equals("}")) {
                        closed = true;
                        break;
                    }
                    int closeBrace = findOutsideQuotes(bLine, '}');
                    if (closeBrace >= 0) {
                        String before = bLine.substring(0, closeBrace).trim();
                        if (!before.isEmpty()) {
                            bodyLines.add(before);
                        }
                        closed = true;
                        break;
                    }
                    if (!bLine.isEmpty()) {
                        bodyLines.add(bLine);
                    }
                }
                if (!closed) {
                    throw new IllegalArgumentException("Unterminated function body for @" + fnName);
                }
                functions.add(parseFunctionBody(fnName, retType, params, bodyLines));
                continue;
            }
            i++;
        }
        return new IrModule(functions);
    }

    private static List<IrParam> parseParams(String paramList) {
        List<IrParam> params = new ArrayList<>();
        String trimmed = paramList.trim();
        if (trimmed.isEmpty()) {
            return params;
        }
        int autoIdx = 0;
        for (String raw : splitTopLevelCommas(trimmed)) {
            List<String> rawToks = tokenize(raw.trim());
            boolean noalias = false;
            for (String t : rawToks) {
                if (t.equals("noalias")) {
                    noalias = true;
                    break;
                }
            }
            List<String> toks = filterAttrs(rawToks);
            if (toks.isEmpty()) continue;
            IrType type = IrType.parse(toks.get(0));
            String name = null;
            for (int i = toks.size() - 1; i >= 1; i--) {
                if (toks.get(i).startsWith("%")) {
                    name = toks.get(i);
                    break;
                }
            }
            if (name == null) {
                name = "%" + (autoIdx++);
            }
            params.add(new IrParam(type, name, noalias));
        }
        return params;
    }

    private static IrFunction parseFunctionBody(String name, IrType retType, List<IrParam> params, List<String> lines) {
        List<IrBlock> blocks = new ArrayList<>();
        String currentLabel = "entry";
        List<IrPhi> phis = new ArrayList<>();
        List<IrInst> insts = new ArrayList<>();
        IrTerminator terminator = null;

        List<String> logicalLines = joinContinuationLines(lines);
        for (String rawLine : logicalLines) {
            String line = stripMetadata(rawLine).trim();
            if (line.isEmpty()) continue;

            Matcher lm = LABEL_PATTERN.matcher(line);
            if (lm.matches()) {
                if (terminator != null || !phis.isEmpty() || !insts.isEmpty() || !blocks.isEmpty()) {
                    if (terminator == null) {
                        throw new IllegalArgumentException("Block '" + currentLabel + "' in @" + name + " missing terminator");
                    }
                    blocks.add(new IrBlock(currentLabel, phis, insts, terminator));
                    phis = new ArrayList<>();
                    insts = new ArrayList<>();
                    terminator = null;
                }
                currentLabel = unquoteIdentifier(lm.group(1));
                continue;
            }

            if (terminator != null) {
                throw new IllegalArgumentException("Block '" + currentLabel + "' in @" + name + " already has a terminator");
            }
            if (line.startsWith("ret ")) {
                terminator = parseRet(line.substring(4).trim());
                continue;
            }
            if (line.startsWith("br ")) {
                terminator = parseBr(line.substring(3).trim());
                continue;
            }
            if (line.startsWith("unreachable")) {
                terminator = new Unreachable();
                continue;
            }
            if (line.startsWith("store ")) {
                insts.add(parseStore(line.substring(6).trim()));
                continue;
            }
            if (startsWithCall(line)) {
                insts.add(parseCall(null, line));
                continue;
            }

            Matcher am = ASSIGN_PATTERN.matcher(line);
            if (am.matches()) {
                String dest = am.group(1);
                String rhs = am.group(2).trim();
                if (rhs.startsWith("phi ")) {
                    phis.add(parsePhi(dest, rhs.substring(4).trim()));
                } else if (rhs.startsWith("load ")) {
                    insts.add(parseLoad(dest, rhs.substring(5).trim()));
                } else if (rhs.startsWith("getelementptr ")) {
                    insts.addAll(parseGep(dest, rhs.substring(14).trim()));
                } else if (rhs.startsWith("icmp ")) {
                    insts.add(parseCmp(dest, rhs.substring(5).trim(), false));
                } else if (rhs.startsWith("fcmp ")) {
                    insts.add(parseCmp(dest, rhs.substring(5).trim(), true));
                } else if (rhs.startsWith("select ")) {
                    insts.add(parseSelect(dest, rhs.substring(7).trim()));
                } else if (rhs.startsWith("fneg ")) {
                    insts.add(parseFNeg(dest, rhs.substring(5).trim()));
                } else if (startsWithCall(rhs)) {
                    insts.add(parseCall(dest, rhs));
                } else if (isCastOp(firstToken(rhs))) {
                    insts.add(parseCast(dest, rhs));
                } else {
                    insts.add(parseBinOp(dest, rhs));
                }
                continue;
            }

            throw new IllegalArgumentException("Unsupported LLVM IR instruction in @" + name + ": " + line);
        }

        if (terminator != null) {
            blocks.add(new IrBlock(currentLabel, phis, insts, terminator));
        } else if (!phis.isEmpty() || !insts.isEmpty()) {
            throw new IllegalArgumentException("Final block '" + currentLabel + "' in @" + name + " missing terminator");
        }
        return new IrFunction(name, retType, params, blocks);
    }

    private static IrTerminator parseRet(String rest) {
        String trimmed = rest.trim();
        if (trimmed.equals("void")) {
            return new Ret(IrType.VOID, null);
        }
        List<String> toks = filterAttrs(tokenize(trimmed));
        if (toks.size() < 2) {
            throw new IllegalArgumentException("Invalid ret instruction: ret " + rest);
        }
        IrType type = IrType.parse(toks.get(0));
        IrOperand val = parseOperand(toks.get(toks.size() - 1), type);
        return new Ret(type, val);
    }

    private static IrTerminator parseBr(String rest) {
        if (rest.startsWith("label ")) {
            return new Br(unquoteIdentifier(stripPercent(rest.substring(6).trim())));
        }
        List<String> parts = splitTopLevelCommas(rest);
        if (parts.size() != 3) {
            throw new IllegalArgumentException("Invalid br instruction: br " + rest);
        }
        List<String> condToks = filterAttrs(tokenize(parts.get(0).trim()));
        if (condToks.isEmpty()) {
            throw new IllegalArgumentException("Invalid br condition: br " + rest);
        }
        IrOperand cond = parseOperand(condToks.get(condToks.size() - 1), IrType.I1);
        String tLabel = unquoteIdentifier(stripPercent(parts.get(1).trim().replaceFirst("^label\\s+", "")));
        String fLabel = unquoteIdentifier(stripPercent(parts.get(2).trim().replaceFirst("^label\\s+", "")));
        return new CondBr(cond, tLabel, fLabel);
    }

    private static IrPhi parsePhi(String dest, String rest) {
        int firstBracket = findOutsideQuotes(rest, '[');
        if (firstBracket < 0) {
            throw new IllegalArgumentException("Invalid phi: " + rest);
        }
        List<String> prefixToks = tokenize(rest.substring(0, firstBracket).trim());
        int fmf = FastMath.NONE;
        String typeStr = null;
        for (String t : prefixToks) {
            int bit = FastMath.parseBit(t);
            if (bit != FastMath.NONE) {
                fmf |= bit;
            } else {
                typeStr = t;
            }
        }
        if (typeStr == null) {
            throw new IllegalArgumentException("Missing phi type: " + rest);
        }
        IrType type = IrType.parse(typeStr);
        List<IrIncoming> incomings = new ArrayList<>();
        String entries = rest.substring(firstBracket);
        Matcher m = PHI_ENTRY_PATTERN.matcher(entries);
        int lastEnd = 0;
        boolean any = false;
        while (m.find()) {
            String gap = entries.substring(lastEnd, m.start());
            if (!any) {
                if (!gap.trim().isEmpty()) {
                    throw new IllegalArgumentException("Invalid phi entry gap: " + rest);
                }
            } else {
                if (!gap.trim().equals(",")) {
                    throw new IllegalArgumentException("Invalid phi entry separator: " + rest);
                }
            }
            any = true;
            IrOperand val = parseOperand(m.group(1).trim(), type);
            String pred = unquoteIdentifier(stripPercent(m.group(2).trim()));
            incomings.add(new IrIncoming(val, pred));
            lastEnd = m.end();
        }
        String tail = entries.substring(lastEnd);
        if (!tail.trim().isEmpty()) {
            throw new IllegalArgumentException("Invalid trailing phi content: " + rest);
        }
        if (incomings.isEmpty()) {
            throw new IllegalArgumentException("Phi has no incoming entries: " + rest);
        }
        return new IrPhi(dest, type, incomings, fmf);
    }

    private static IrInst parseLoad(String dest, String rest) {
        List<String> parts = splitTopLevelCommas(rest);
        if (parts.size() < 2) {
            throw new IllegalArgumentException("Invalid load instruction: load " + rest);
        }
        boolean isVolatile = false;
        boolean isAtomic = false;
        String typeToken = null;
        for (String t : tokenize(parts.get(0).trim())) {
            if (t.equals("volatile")) {
                isVolatile = true;
            } else if (t.equals("atomic")) {
                isAtomic = true;
            } else if (!isAttrToken(t)) {
                typeToken = t;
            }
        }
        if (typeToken == null) {
            throw new IllegalArgumentException("Missing load type: load " + rest);
        }
        IrType type = IrType.parse(typeToken);

        List<String> ptrToks = tokenize(parts.get(1).trim());
        IrOperand addr = null;
        AtomicOrdering ordering = AtomicOrdering.NONE;
        int idx = 0;
        if (idx < ptrToks.size() && ptrToks.get(idx).equals("ptr")) {
            idx++;
        }
        while (idx < ptrToks.size()) {
            String t = ptrToks.get(idx);
            if (t.startsWith("syncscope(")) {
                idx++;
                continue;
            }
            AtomicOrdering parsedOrd = AtomicOrdering.tryParse(t);
            if (parsedOrd != null) {
                ordering = parsedOrd;
                idx++;
                continue;
            }
            if ((t.equals("align") || t.equals("addrspace")) && idx + 1 < ptrToks.size() && isUnsignedInt(ptrToks.get(idx + 1))) {
                idx += 2;
                continue;
            }
            if (isAttrToken(t)) {
                idx++;
                continue;
            }
            if (addr == null) {
                addr = parseOperand(t, IrType.PTR);
            }
            idx++;
        }
        if (addr == null) {
            throw new IllegalArgumentException("Missing load address: load " + rest);
        }
        if (isAtomic && ordering == AtomicOrdering.NONE) {
            throw new IllegalArgumentException("Atomic load missing ordering: load " + rest);
        }
        int align = parseTrailingAlign(parts, 2);
        return new Load(dest, type, addr, isVolatile, ordering, align);
    }

    private static IrInst parseStore(String rest) {
        List<String> parts = splitTopLevelCommas(rest);
        if (parts.size() < 2) {
            throw new IllegalArgumentException("Invalid store instruction: store " + rest);
        }
        boolean isVolatile = false;
        boolean isAtomic = false;
        List<String> valToks = new ArrayList<>();
        for (String t : tokenize(parts.get(0).trim())) {
            if (t.equals("volatile")) {
                isVolatile = true;
            } else if (t.equals("atomic")) {
                isAtomic = true;
            } else if (!isAttrToken(t)) {
                valToks.add(t);
            }
        }
        if (valToks.size() < 2) {
            throw new IllegalArgumentException("Invalid store value: store " + rest);
        }
        IrType type = IrType.parse(valToks.get(0));
        IrOperand value = parseOperand(valToks.get(valToks.size() - 1), type);

        List<String> ptrToks = tokenize(parts.get(1).trim());
        IrOperand addr = null;
        AtomicOrdering ordering = AtomicOrdering.NONE;
        int idx = 0;
        if (idx < ptrToks.size() && ptrToks.get(idx).equals("ptr")) {
            idx++;
        }
        while (idx < ptrToks.size()) {
            String t = ptrToks.get(idx);
            if (t.startsWith("syncscope(")) {
                idx++;
                continue;
            }
            AtomicOrdering parsedOrd = AtomicOrdering.tryParse(t);
            if (parsedOrd != null) {
                ordering = parsedOrd;
                idx++;
                continue;
            }
            if ((t.equals("align") || t.equals("addrspace")) && idx + 1 < ptrToks.size() && isUnsignedInt(ptrToks.get(idx + 1))) {
                idx += 2;
                continue;
            }
            if (isAttrToken(t)) {
                idx++;
                continue;
            }
            if (addr == null) {
                addr = parseOperand(t, IrType.PTR);
            }
            idx++;
        }
        if (addr == null) {
            throw new IllegalArgumentException("Missing store address: store " + rest);
        }
        if (isAtomic && ordering == AtomicOrdering.NONE) {
            throw new IllegalArgumentException("Atomic store missing ordering: store " + rest);
        }
        int align = parseTrailingAlign(parts, 2);
        return new Store(type, value, addr, isVolatile, ordering, align);
    }

    private static int parseTrailingAlign(List<String> parts, int startIdx) {
        int align = 0;
        for (int i = startIdx; i < parts.size(); i++) {
            List<String> toks = tokenize(parts.get(i).trim());
            for (int j = 0; j < toks.size(); j++) {
                if (toks.get(j).equals("align") && j + 1 < toks.size()) {
                    align = Integer.parseInt(toks.get(j + 1));
                    j++;
                }
            }
        }
        return align;
    }

    private static List<IrInst> parseGep(String dest, String rest) {
        List<String> parts = splitTopLevelCommas(rest);
        if (parts.size() < 2) {
            throw new IllegalArgumentException("Invalid getelementptr: " + rest);
        }
        int flags = OpFlags.NONE;
        String elemTypeToken = null;
        for (String t : tokenize(parts.get(0).trim())) {
            int bit = OpFlags.parseBit(t);
            if (bit != OpFlags.NONE) {
                flags |= bit;
            } else if (!isAttrToken(t)) {
                elemTypeToken = t;
            }
        }
        if (elemTypeToken == null) {
            throw new IllegalArgumentException("Missing getelementptr element type: " + rest);
        }
        int strideBytes = parseByteStride(elemTypeToken);
        List<String> baseToks = filterAttrs(tokenize(parts.get(1).trim()));
        if (baseToks.isEmpty()) {
            throw new IllegalArgumentException("Missing getelementptr base pointer: " + rest);
        }
        IrOperand base = parseOperand(baseToks.get(baseToks.size() - 1), IrType.PTR);
        if (parts.size() < 3) {
            return List.of(new Gep(dest, strideBytes, base, new IntConst(0L, IrType.I64), flags));
        }

        List<IrInst> out = new ArrayList<>();
        IrOperand curAddr = base;
        String curType = elemTypeToken;
        for (int k = 2; k < parts.size(); k++) {
            List<String> it = filterAttrs(tokenize(parts.get(k).trim()));
            if (it.size() < 2) {
                throw new IllegalArgumentException("Invalid getelementptr index: " + parts.get(k));
            }
            IrType idxType = IrType.parse(it.get(0));
            IrOperand idx = parseOperand(it.get(it.size() - 1), idxType);
            int st = parseByteStride(curType);
            String nested = nestedArrayElemType(curType);
            if (idx instanceof IntConst c && c.value() == 0L) {
                if (nested != null) curType = nested;
                continue;
            }
            String stepDest = dest + "_gep" + k;
            out.add(new Gep(stepDest, st, curAddr, idx, flags));
            curAddr = new Var(stepDest, IrType.PTR);
            if (nested != null) curType = nested;
        }
        if (out.isEmpty()) {
            out.add(new Gep(dest, strideBytes, base, new IntConst(0L, IrType.I64), flags));
        } else {
            Gep last = (Gep) out.get(out.size() - 1);
            if (!last.dest().equals(dest)) {
                out.set(out.size() - 1, new Gep(dest, last.strideBytes(), last.base(), last.index(), last.flags()));
            }
        }
        return out;
    }

    private static int parseByteStride(String typeToken) {
        String t = typeToken.trim();
        if (t.startsWith("[") && t.endsWith("]")) {
            String inner = t.substring(1, t.length() - 1).trim();
            int xIdx = findArrayCountSeparator(inner);
            if (xIdx > 0) {
                int count = Integer.parseInt(inner.substring(0, xIdx).trim());
                String elem = inner.substring(xIdx + 1).trim();
                return count * parseByteStride(elem);
            }
        }
        return IrType.parse(t).byteSize;
    }

    private static String nestedArrayElemType(String typeToken) {
        String t = typeToken.trim();
        if (t.startsWith("[") && t.endsWith("]")) {
            String inner = t.substring(1, t.length() - 1).trim();
            int xIdx = findArrayCountSeparator(inner);
            if (xIdx > 0) {
                return inner.substring(xIdx + 1).trim();
            }
        }
        return null;
    }

    private static int findArrayCountSeparator(String inner) {
        int depth = 0;
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (c == '[') depth++;
            else if (c == ']') depth--;
            else if (depth == 0 && c == 'x') {
                boolean leftOk = i == 0 || Character.isWhitespace(inner.charAt(i - 1));
                boolean rightOk = i + 1 >= inner.length() || Character.isWhitespace(inner.charAt(i + 1));
                if (leftOk && rightOk) return i;
            }
        }
        return -1;
    }

    private static IrInst parseBinOp(String dest, String rhs) {
        List<String> parts = splitTopLevelCommas(rhs);
        if (parts.size() != 2) {
            throw new IllegalArgumentException("Invalid binary op: " + rhs);
        }
        List<String> leftToks = tokenize(parts.get(0).trim());
        if (leftToks.size() < 3) {
            throw new IllegalArgumentException("Invalid binary op: " + rhs);
        }
        String op = leftToks.get(0);
        int typeIdx = 1;
        while (typeIdx < leftToks.size()
                && (OpFlags.parseBit(leftToks.get(typeIdx)) != OpFlags.NONE
                || FastMath.parseBit(leftToks.get(typeIdx)) != FastMath.NONE)) {
            typeIdx++;
        }
        if (typeIdx >= leftToks.size() - 1) {
            throw new IllegalArgumentException("Invalid binary op: " + rhs);
        }
        IrType type = IrType.parse(leftToks.get(typeIdx));
        int flags = 0;
        for (int i = 1; i < typeIdx; i++) {
            String tok = leftToks.get(i);
            flags |= type.isFloat() ? FastMath.parseBit(tok) : OpFlags.parseBit(tok);
        }
        IrOperand lhs = parseOperand(leftToks.get(leftToks.size() - 1), type);
        IrOperand rhsOp = parseOperand(parts.get(1).trim(), type);
        return new BinOp(dest, op, type, lhs, rhsOp, flags);
    }

    private static IrInst parseFNeg(String dest, String rest) {
        List<String> toks = tokenize(rest);
        int fmf = FastMath.NONE;
        int idx = 0;
        while (idx < toks.size()) {
            int bit = FastMath.parseBit(toks.get(idx));
            if (bit == FastMath.NONE) break;
            fmf |= bit;
            idx++;
        }
        if (idx + 1 >= toks.size()) {
            throw new IllegalArgumentException("Invalid fneg: fneg " + rest);
        }
        IrType type = IrType.parse(toks.get(idx));
        IrOperand op = parseOperand(toks.get(toks.size() - 1), type);
        return new FNeg(dest, type, op, fmf);
    }

    private static IrInst parseCmp(String dest, String rest, boolean isFloat) {
        List<String> parts = splitTopLevelCommas(rest);
        if (parts.size() != 2) {
            throw new IllegalArgumentException("Invalid cmp instruction: " + rest);
        }
        List<String> leftToks = tokenize(parts.get(0).trim());
        int idx = 0;
        int flags = 0;
        while (idx < leftToks.size()) {
            int bit = isFloat ? FastMath.parseBit(leftToks.get(idx)) : OpFlags.parseBit(leftToks.get(idx));
            if (bit == 0) break;
            flags |= bit;
            idx++;
        }
        if (idx + 2 >= leftToks.size()) {
            throw new IllegalArgumentException("Invalid cmp instruction: " + rest);
        }
        String pred = leftToks.get(idx++);
        IrType type = IrType.parse(leftToks.get(idx));
        IrOperand lhs = parseOperand(leftToks.get(leftToks.size() - 1), type);
        IrOperand rhs = parseOperand(parts.get(1).trim(), type);
        return isFloat ? new FCmp(dest, pred, type, lhs, rhs, flags) : new ICmp(dest, pred, type, lhs, rhs, flags);
    }

    private static IrInst parseCast(String dest, String rhs) {
        List<String> toks = tokenize(rhs);
        if (toks.size() < 5) {
            throw new IllegalArgumentException("Invalid cast instruction: " + rhs);
        }
        String op = toks.get(0);
        int idx = 1;
        int flags = OpFlags.NONE;
        while (idx < toks.size()) {
            int bit = OpFlags.parseBit(toks.get(idx));
            int fmfBit = FastMath.parseBit(toks.get(idx));
            if (bit == OpFlags.NONE && fmfBit == FastMath.NONE) break;
            flags |= bit;
            idx++;
        }
        if (idx + 3 >= toks.size()) {
            throw new IllegalArgumentException("Invalid cast instruction: " + rhs);
        }
        IrType srcType = IrType.parse(toks.get(idx++));
        IrOperand val = parseOperand(toks.get(idx++), srcType);
        while (idx < toks.size() && !toks.get(idx).equals("to")) {
            idx++;
        }
        if (idx + 1 >= toks.size()) {
            throw new IllegalArgumentException("Missing destination type in cast: " + rhs);
        }
        IrType dstType = IrType.parse(toks.get(idx + 1));
        return new Cast(dest, op, srcType, val, dstType, flags);
    }

    private static IrInst parseSelect(String dest, String rest) {
        List<String> parts = splitTopLevelCommas(rest);
        if (parts.size() != 3) {
            throw new IllegalArgumentException("Invalid select instruction: select " + rest);
        }
        List<String> rawCond = tokenize(parts.get(0).trim());
        int fmf = FastMath.NONE;
        for (String t : rawCond) {
            fmf |= FastMath.parseBit(t);
        }
        List<String> cToks = filterAttrs(rawCond);
        List<String> tToks = filterAttrs(tokenize(parts.get(1).trim()));
        List<String> fToks = filterAttrs(tokenize(parts.get(2).trim()));
        if (cToks.isEmpty() || tToks.size() < 2 || fToks.size() < 2) {
            throw new IllegalArgumentException("Invalid select instruction: select " + rest);
        }
        IrOperand cond = parseOperand(cToks.get(cToks.size() - 1), IrType.I1);
        IrType type = IrType.parse(tToks.get(0));
        IrOperand trueVal = parseOperand(tToks.get(tToks.size() - 1), type);
        IrOperand falseVal = parseOperand(fToks.get(fToks.size() - 1), type);
        return new Select(dest, type, cond, trueVal, falseVal, fmf);
    }

    private static IrInst parseCall(String dest, String rhs) {
        TailKind tailKind = TailKind.NONE;
        String rest = rhs.trim();
        if (rest.startsWith("musttail call ")) {
            tailKind = TailKind.MUSTTAIL;
            rest = rest.substring("musttail call ".length()).trim();
        } else if (rest.startsWith("tail call ")) {
            tailKind = TailKind.TAIL;
            rest = rest.substring("tail call ".length()).trim();
        } else if (rest.startsWith("notail call ")) {
            tailKind = TailKind.NOTAIL;
            rest = rest.substring("notail call ".length()).trim();
        } else if (rest.startsWith("call ")) {
            rest = rest.substring("call ".length()).trim();
        } else {
            throw new IllegalArgumentException("Invalid call instruction: " + rhs);
        }

        int atIdx = findOutsideQuotes(rest, '@');
        if (atIdx < 0) {
            throw new IllegalArgumentException("Unsupported indirect call: " + rhs);
        }
        int searchOpen = atIdx + 1;
        if (searchOpen < rest.length() && rest.charAt(searchOpen) == '"') {
            searchOpen++;
            while (searchOpen < rest.length()) {
                char c = rest.charAt(searchOpen);
                if (c == '\\' && searchOpen + 1 < rest.length()) {
                    searchOpen += 2;
                    continue;
                }
                searchOpen++;
                if (c == '"') break;
            }
        }
        int openParen = rest.indexOf('(', searchOpen);
        if (openParen < 0) {
            throw new IllegalArgumentException("Malformed call: " + rhs);
        }
        int closeParen = findMatchingParen(rest, openParen);
        if (closeParen < 0) {
            throw new IllegalArgumentException("Malformed call: " + rhs);
        }

        List<String> rawPrefix = tokenize(rest.substring(0, atIdx).trim());
        int fmf = FastMath.NONE;
        for (String t : rawPrefix) {
            fmf |= FastMath.parseBit(t);
        }
        List<String> prefixToks = filterAttrs(rawPrefix);
        if (prefixToks.isEmpty()) {
            throw new IllegalArgumentException("Missing return type in call: " + rhs);
        }
        IrType retType = IrType.parse(prefixToks.get(prefixToks.size() - 1));
        String callee = unquoteIdentifier(rest.substring(atIdx + 1, openParen).trim());
        String argsStr = rest.substring(openParen + 1, closeParen).trim();
        List<IrOperand> args = new ArrayList<>();
        if (!argsStr.isEmpty()) {
            for (String rawArg : splitTopLevelCommas(argsStr)) {
                List<String> toks = filterAttrs(tokenize(rawArg.trim()));
                if (toks.isEmpty()) continue;
                IrType aType = IrType.parse(toks.get(0));
                args.add(parseOperand(toks.get(toks.size() - 1), aType));
            }
        }
        return new Call(dest, retType, callee, args, fmf, tailKind);
    }

    private static String unquoteIdentifier(String id) {
        if (id == null || id.length() < 2 || id.charAt(0) != '"' || id.charAt(id.length() - 1) != '"') {
            return id;
        }
        String inner = id.substring(1, id.length() - 1);
        StringBuilder out = new StringBuilder(inner.length());
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (c != '\\' || i + 1 >= inner.length()) {
                out.append(c);
                continue;
            }
            char n = inner.charAt(++i);
            if (n == 'n') out.append('\n');
            else if (n == 't') out.append('\t');
            else if (n == 'r') out.append('\r');
            else if (n == '"' || n == '\\') out.append(n);
            else if (isHex(n) && i + 1 < inner.length() && isHex(inner.charAt(i + 1))) {
                out.append((char) Integer.parseInt(inner.substring(i, i + 2), 16));
                i++;
            } else {
                out.append(n);
            }
        }
        return out.toString();
    }

    private static boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static IrOperand parseOperand(String tok, IrType type) {
        if (tok.startsWith("@")) {
            throw new IllegalArgumentException("Global symbols are not supported: " + tok);
        }
        if (tok.startsWith("%")) {
            return new Var(tok, type);
        }
        if (tok.equals("null")) {
            return NullPtr.INSTANCE;
        }
        if (tok.equals("true")) {
            return new IntConst(1L, type);
        }
        if (tok.equals("false")) {
            return new IntConst(0L, type);
        }
        if (tok.equals("zeroinitializer") || tok.equals("poison") || tok.equals("undef")) {
            return defaultConst(type);
        }
        if (type.isFloat()) {
            String lower = tok.toLowerCase();
            if (lower.equals("inf") || lower.equals("+inf")) {
                return new FloatConst(Double.POSITIVE_INFINITY, type);
            }
            if (lower.equals("-inf")) {
                return new FloatConst(Double.NEGATIVE_INFINITY, type);
            }
            if (lower.equals("nan") || lower.startsWith("nan(")) {
                return new FloatConst(Double.NaN, type);
            }
            if (lower.startsWith("f0x")) {
                String hex = tok.substring(3);
                long bits = Long.parseUnsignedLong(hex, 16);
                double d = Double.longBitsToDouble(bits);
                return new FloatConst(type == IrType.F32 ? (float) d : d, type);
            }
            if (tok.startsWith("0x") || tok.startsWith("0X") || tok.startsWith("-0x") || tok.startsWith("-0X")
                    || tok.startsWith("+0x") || tok.startsWith("+0X")) {
                boolean hasBinaryExp = lower.indexOf('p') >= 0;
                if (hasBinaryExp) {
                    double d = type == IrType.F32 ? Float.parseFloat(tok) : Double.parseDouble(tok);
                    return new FloatConst(d, type);
                }
                String hex = tok;
                if (hex.startsWith("+")) hex = hex.substring(1);
                boolean neg = hex.startsWith("-");
                if (neg) hex = hex.substring(1);
                hex = hex.substring(2); // strip 0x
                if (!hex.isEmpty()) {
                    char c0 = hex.charAt(0);
                    if (c0 == 'H' || c0 == 'K' || c0 == 'L' || c0 == 'M' || c0 == 'R') {
                        throw new IllegalArgumentException("Unsupported float hex format: " + tok);
                    }
                }
                long bits = Long.parseUnsignedLong(hex, 16);
                double d = Double.longBitsToDouble(bits);
                if (neg) d = -d;
                return new FloatConst(type == IrType.F32 ? (float) d : d, type);
            }
            double d = type == IrType.F32 ? Float.parseFloat(tok) : Double.parseDouble(tok);
            return new FloatConst(d, type);
        }
        long v = tok.startsWith("-") ? Long.parseLong(tok) : Long.parseUnsignedLong(tok);
        long normalized = type == IrType.I1 ? (v & 1L) : type.narrowSigned(v);
        return new IntConst(normalized, type);
    }

    private static IrOperand defaultConst(IrType type) {
        if (type == IrType.PTR) return NullPtr.INSTANCE;
        if (type.isFloat()) return new FloatConst(0.0, type);
        return new IntConst(0L, type);
    }

    private static List<String> joinContinuationLines(List<String> lines) {
        List<String> out = new ArrayList<>(lines.size());
        StringBuilder cur = new StringBuilder();
        int parenDepth = 0;
        int bracketDepth = 0;
        boolean inQuotes = false;
        boolean inBlock = false;
        for (String rawLine : lines) {
            String line = stripComment(rawLine).trim();
            if (line.isEmpty()) continue;
            if (!inBlock) {
                cur.setLength(0);
                cur.append(line);
                inBlock = true;
            } else {
                cur.append(' ').append(line);
            }
            parenDepth = 0;
            bracketDepth = 0;
            inQuotes = false;
            for (int i = 0; i < cur.length(); i++) {
                char c = cur.charAt(i);
                if (inQuotes) {
                    if (c == '\\' && i + 1 < cur.length()) {
                        i++;
                        continue;
                    }
                    if (c == '"') inQuotes = false;
                } else {
                    if (c == '"') inQuotes = true;
                    else if (c == '(') parenDepth++;
                    else if (c == ')' && parenDepth > 0) parenDepth--;
                    else if (c == '[') bracketDepth++;
                    else if (c == ']' && bracketDepth > 0) bracketDepth--;
                }
            }
            if (!inQuotes && parenDepth == 0 && bracketDepth == 0) {
                out.add(cur.toString());
                inBlock = false;
                cur.setLength(0);
            }
        }
        if (inBlock && cur.length() > 0) {
            out.add(cur.toString());
        }
        return out;
    }

    private static List<String> splitTopLevelCommas(String s) {
        List<String> out = new ArrayList<>();
        int parenDepth = 0;
        int bracketDepth = 0;
        boolean inQuotes = false;
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inQuotes) {
                if (c == '\\' && i + 1 < s.length()) {
                    i++;
                    continue;
                }
                if (c == '"') inQuotes = false;
            } else {
                if (c == '"') inQuotes = true;
                else if (c == '(') parenDepth++;
                else if (c == ')' && parenDepth > 0) parenDepth--;
                else if (c == '[') bracketDepth++;
                else if (c == ']' && bracketDepth > 0) bracketDepth--;
                else if (c == ',' && parenDepth == 0 && bracketDepth == 0) {
                    out.add(s.substring(start, i));
                    start = i + 1;
                }
            }
        }
        out.add(s.substring(start));
        return out;
    }

    private static List<String> tokenize(String s) {
        List<String> out = new ArrayList<>();
        int n = s.length();
        int i = 0;
        while (i < n) {
            while (i < n && Character.isWhitespace(s.charAt(i))) i++;
            if (i >= n) break;
            int start = i;
            int parenDepth = 0;
            int bracketDepth = 0;
            boolean inQuotes = false;
            while (i < n) {
                char c = s.charAt(i);
                if (inQuotes) {
                    if (c == '\\' && i + 1 < n) {
                        i += 2;
                        continue;
                    }
                    if (c == '"') inQuotes = false;
                } else {
                    if (c == '"') inQuotes = true;
                    else if (c == '(') parenDepth++;
                    else if (c == ')' && parenDepth > 0) parenDepth--;
                    else if (c == '[') bracketDepth++;
                    else if (c == ']' && bracketDepth > 0) bracketDepth--;
                    else if (parenDepth == 0 && bracketDepth == 0 && Character.isWhitespace(c)) break;
                }
                i++;
            }
            out.add(s.substring(start, i));
        }
        return out;
    }

    private static List<String> filterAttrs(List<String> toks) {
        List<String> out = new ArrayList<>(toks.size());
        for (int i = 0; i < toks.size(); i++) {
            String t = toks.get(i);
            if ((t.equals("align") || t.equals("alignstack") || t.equals("addrspace"))
                    && i + 1 < toks.size() && isUnsignedInt(toks.get(i + 1))) {
                i++;
                continue;
            }
            if (isAttrToken(t)) {
                continue;
            }
            out.add(t);
        }
        return out;
    }

    private static int findMatchingParen(String s, int openIdx) {
        int depth = 0;
        boolean inQuotes = false;
        for (int i = openIdx; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inQuotes) {
                if (c == '\\' && i + 1 < s.length()) {
                    i++;
                    continue;
                }
                if (c == '"') inQuotes = false;
            } else {
                if (c == '"') inQuotes = true;
                else if (c == '(') depth++;
                else if (c == ')') {
                    depth--;
                    if (depth == 0) return i;
                }
            }
        }
        return -1;
    }

    private static int findOutsideQuotes(String s, char target) {
        boolean inQuotes = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inQuotes) {
                if (c == '\\' && i + 1 < s.length()) {
                    i++;
                    continue;
                }
                if (c == '"') inQuotes = false;
            } else {
                if (c == '"') inQuotes = true;
                else if (c == target) return i;
            }
        }
        return -1;
    }

    private static String stripComment(String line) {
        int sc = findOutsideQuotes(line, ';');
        return sc >= 0 ? line.substring(0, sc) : line;
    }

    private static String stripMetadata(String line) {
        int parenDepth = 0;
        int bracketDepth = 0;
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inQuotes) {
                if (c == '\\' && i + 1 < line.length()) {
                    i++;
                    continue;
                }
                if (c == '"') inQuotes = false;
            } else {
                if (c == '"') inQuotes = true;
                else if (c == '(') parenDepth++;
                else if (c == ')' && parenDepth > 0) parenDepth--;
                else if (c == '[') bracketDepth++;
                else if (c == ']' && bracketDepth > 0) bracketDepth--;
                else if (c == ',' && parenDepth == 0 && bracketDepth == 0) {
                    int j = i + 1;
                    while (j < line.length() && Character.isWhitespace(line.charAt(j))) j++;
                    if (j < line.length() && line.charAt(j) == '!') {
                        return line.substring(0, i);
                    }
                }
            }
        }
        return line;
    }

    private static String stripPercent(String label) {
        return label.startsWith("%") ? label.substring(1) : label;
    }

    private static String firstToken(String s) {
        int sp = s.indexOf(' ');
        return sp >= 0 ? s.substring(0, sp) : s;
    }

    private static boolean startsWithCall(String s) {
        return s.startsWith("call ")
                || s.startsWith("tail call ")
                || s.startsWith("musttail call ")
                || s.startsWith("notail call ");
    }

    private static boolean isCastOp(String op) {
        return switch (op) {
            case "sext", "zext", "trunc", "bitcast", "sitofp", "uitofp", "fptosi", "fpext", "fptrunc",
                 "ptrtoaddr", "ptrtoint", "inttoptr" -> true;
            default -> false;
        };
    }

    private static boolean isUnsignedInt(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static boolean isAttrToken(String tok) {
        if (OpFlags.parseBit(tok) != OpFlags.NONE || FastMath.parseBit(tok) != FastMath.NONE) {
            return true;
        }
        return switch (tok) {
            case "call", "tail", "musttail", "notail", "signext", "zeroext", "noundef", "nonnull",
                 "readonly", "writeonly", "readnone", "noalias", "nocapture", "nofree", "nosync",
                 "willreturn", "nounwind", "immarg", "returned", "nest", "swiftself", "swifterror",
                 "inreg", "writable", "allocalign", "allocptr", "dead_on_unwind", "dead_on_return",
                 "nooutline", "noipa", "nofreeobj",
                 "ccc", "fastcc", "coldcc", "tailcc", "swiftcc", "swifttailcc", "win64cc",
                 "x86_64_sysvcc", "x86_thiscallcc", "preserve_mostcc", "preserve_allcc",
                 "volatile", "atomic" -> true;
            default -> tok.startsWith("dereferenceable(")
                    || tok.startsWith("dereferenceable_or_null(")
                    || tok.startsWith("range(")
                    || tok.startsWith("captures(")
                    || tok.startsWith("inrange(")
                    || tok.startsWith("nofpclass(")
                    || tok.startsWith("initializes(")
                    || tok.startsWith("addrspace(")
                    || tok.startsWith("align(")
                    || tok.startsWith("alignstack(")
                    || tok.startsWith("byval(")
                    || tok.startsWith("sret(")
                    || tok.startsWith("elementtype(")
                    || tok.startsWith("syncscope(")
                    || tok.startsWith("memory(")
                    || tok.startsWith("denormal_fpenv(");
        };
    }
}