package intrinsic.llvm;

import intrinsic.llvm.LlvmIr.Alloca;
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
import intrinsic.llvm.LlvmIr.Freeze;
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
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.SwitchCase;
import intrinsic.llvm.LlvmIr.TailKind;
import intrinsic.llvm.LlvmIr.Unreachable;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.pass.VectorScalarizerPass;
import intrinsic.llvm.pass.VectorScalarizerPass.VecType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class LlvmIrParser {
    private static final Pattern DEFINE_PATTERN = Pattern.compile(
            "^define\\b.*?\\b(void|i1|i8|i16|i32|i64|float|double|ptr)(?:\\s+addrspace\\(\\d+\\))?\\s+@(\"(?:[^\"\\\\]|\\\\.)*\"|[A-Za-z0-9_.$\\-]+)\\s*\\(");
    private static final Pattern LABEL_PATTERN = Pattern.compile("^(\"(?:[^\"\\\\]|\\\\.)*\"|[A-Za-z0-9_.$\\-]+):$");
    private static final Pattern ASSIGN_PATTERN = Pattern.compile("^(%(?:\"(?:[^\"\\\\]|\\\\.)*\"|[A-Za-z0-9_.$\\-]+))\\s*=\\s*(.+)$");
    private static final Pattern PHI_ENTRY_PATTERN = Pattern.compile("\\[\\s*([^,\\]]+?)\\s*,\\s*(%(?:\"(?:[^\"\\\\]|\\\\.)*\"|[A-Za-z0-9_.$\\-]+))\\s*]");
    private static final Pattern TYPE_DEF_PATTERN = Pattern.compile("^(%(?:\"(?:[^\"\\\\]|\\\\.)*\"|[A-Za-z0-9_.$\\-]+))\\s*=\\s*type\\s+(.+)$");
    private static final Pattern ATTR_GROUP_PATTERN = Pattern.compile("^attributes\\s+#(\\d+)\\s*=\\s*\\{(.*)\\}\\s*$");
    private static final Pattern ATTR_REF_PATTERN = Pattern.compile("#(\\d+)");

    private static final class ParseCtx {
        final Map<String, String> namedTypes;
        final List<IrInst> prelude = new ArrayList<>();
        final Map<String, List<IrInst>> pendingPredInsts = new HashMap<>();
        final VectorScalarizerPass.FunctionState vecState = new VectorScalarizerPass.FunctionState();
        int synthId;

        ParseCtx(Map<String, String> namedTypes) {
            this.namedTypes = namedTypes;
        }

        String freshTmp(String prefix) {
            return "%__intrinsic_" + prefix + "_" + (synthId++);
        }

        void flushTo(List<IrInst> insts) {
            if (!prelude.isEmpty()) {
                insts.addAll(prelude);
                prelude.clear();
            }
        }

        void flushToPred(String predLabel) {
            if (!prelude.isEmpty()) {
                pendingPredInsts.computeIfAbsent(predLabel, k -> new ArrayList<>()).addAll(prelude);
                prelude.clear();
            }
        }
    }

    private LlvmIrParser() {
    }

    public static IrModule parse(String llvmIr) {
        if (llvmIr == null || llvmIr.isBlank()) {
            throw new IllegalArgumentException("LLVM IR is empty");
        }
        String[] lines = llvmIr.split("\\R");
        Map<String, String> namedTypes = new HashMap<>();
        Map<String, String> attrGroups = new HashMap<>();
        for (String rawLine : lines) {
            String stripped = stripComment(rawLine).trim();
            Matcher tm = TYPE_DEF_PATTERN.matcher(stripped);
            if (tm.matches()) {
                namedTypes.put(tm.group(1), tm.group(2).trim());
                continue;
            }
            Matcher am = ATTR_GROUP_PATTERN.matcher(stripped);
            if (am.matches()) {
                attrGroups.put(am.group(1), am.group(2).trim());
            }
        }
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
                int braceDepth = 1;
                if (!trailing.isEmpty()) {
                    int closeBrace = findFunctionCloseBrace(trailing, braceDepth);
                    if (closeBrace >= 0) {
                        String before = trailing.substring(0, closeBrace).trim();
                        if (!before.isEmpty()) {
                            bodyLines.add(before);
                        }
                        closed = true;
                    } else {
                        braceDepth = updateBraceDepth(trailing, braceDepth);
                        bodyLines.add(trailing);
                    }
                }
                while (!closed && i < lines.length) {
                    String bLine = stripComment(lines[i]).trim();
                    i++;
                    if (bLine.equals("}") && braceDepth == 1) {
                        closed = true;
                        break;
                    }
                    int closeBrace = findFunctionCloseBrace(bLine, braceDepth);
                    if (closeBrace >= 0) {
                        String before = bLine.substring(0, closeBrace).trim();
                        if (!before.isEmpty()) {
                            bodyLines.add(before);
                        }
                        closed = true;
                        break;
                    }
                    braceDepth = updateBraceDepth(bLine, braceDepth);
                    if (!bLine.isEmpty()) {
                        bodyLines.add(bLine);
                    }
                }
                if (!closed) {
                    throw new IllegalArgumentException("Unterminated function body for @" + fnName);
                }
                String fnAttrs = headerStr.substring(closeIdx + 1);
                boolean alwaysInline = hasFnAttr(fnAttrs, "alwaysinline", attrGroups);
                boolean inlineHint = hasFnAttr(fnAttrs, "inlinehint", attrGroups);
                boolean noInline = hasFnAttr(fnAttrs, "noinline", attrGroups);
                functions.add(parseFunctionBody(fnName, retType, params, bodyLines, namedTypes, alwaysInline, inlineHint, noInline));
                continue;
            }
            i++;
        }
        return new IrModule(functions);
    }


    private static boolean hasFnAttr(String header, String attr, Map<String, String> attrGroups) {
        String padded = " " + header + " ";
        if (padded.contains(" " + attr + " ")) {
            return true;
        }
        Matcher m = ATTR_REF_PATTERN.matcher(header);
        while (m.find()) {
            String group = attrGroups.get(m.group(1));
            if (group != null && (" " + group + " ").contains(" " + attr + " ")) {
                return true;
            }
        }
        return false;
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

    private static IrFunction parseFunctionBody(String name, IrType retType, List<IrParam> params,
                                              List<String> lines, Map<String, String> namedTypes) {
        return parseFunctionBody(name, retType, params, lines, namedTypes, false, false, false);
    }

    private static IrFunction parseFunctionBody(String name, IrType retType, List<IrParam> params,
                                              List<String> lines, Map<String, String> namedTypes,
                                              boolean alwaysInline, boolean inlineHint, boolean noInline) {
        ParseCtx ctx = new ParseCtx(namedTypes);
        List<IrBlock> blocks = new ArrayList<>();
        String currentLabel = "entry";
        List<IrPhi> phis = new ArrayList<>();
        List<IrInst> insts = new ArrayList<>();
        IrTerminator terminator = null;

        List<String> logicalLines = joinContinuationLines(lines);
        for (String rawLine : logicalLines) {
            String line = stripMetadata(rawLine).trim();
            if (line.isEmpty() || line.startsWith("#dbg_")) continue;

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
                IrTerminator t = parseRet(line.substring(4).trim(), ctx);
                ctx.flushTo(insts);
                terminator = t;
                continue;
            }
            if (line.startsWith("br ")) {
                IrTerminator t = parseBr(line.substring(3).trim(), ctx);
                ctx.flushTo(insts);
                terminator = t;
                continue;
            }
            if (line.startsWith("switch ")) {
                IrTerminator t = parseSwitch(line.substring(7).trim(), ctx);
                ctx.flushTo(insts);
                terminator = t;
                continue;
            }
            if (line.startsWith("unreachable")) {
                terminator = new Unreachable();
                continue;
            }
            if (line.startsWith("store ")) {
                if (tryParseVectorStore(line.substring(6).trim(), ctx, insts)) {
                    ctx.flushTo(insts);
                } else {
                    IrInst st = parseStore(line.substring(6).trim(), ctx);
                    ctx.flushTo(insts);
                    insts.add(st);
                }
                continue;
            }
            if (startsWithCall(line)) {
                IrInst c = parseCall(null, line, ctx);
                ctx.flushTo(insts);
                insts.add(c);
                continue;
            }

            Matcher am = ASSIGN_PATTERN.matcher(line);
            if (am.matches()) {
                String dest = am.group(1);
                String rhs = am.group(2).trim();
                if (rhs.startsWith("phi ")) {
                    if (tryParseVectorPhi(dest, rhs.substring(4).trim(), ctx, phis)) {
                        ctx.flushTo(insts);
                    } else {
                        IrPhi phi = parsePhi(dest, rhs.substring(4).trim(), ctx);
                        ctx.flushTo(insts);
                        phis.add(phi);
                    }
                } else if (rhs.startsWith("alloca ")) {
                    insts.add(parseAlloca(dest, rhs.substring(7).trim(), ctx));
                } else if (rhs.startsWith("load ")) {
                    if (tryParseVectorLoad(dest, rhs.substring(5).trim(), ctx, insts)) {
                        ctx.flushTo(insts);
                    } else {
                        IrInst ld = parseLoad(dest, rhs.substring(5).trim(), ctx);
                        ctx.flushTo(insts);
                        insts.add(ld);
                    }
                } else if (rhs.startsWith("extractelement ")) {
                    parseExtractElement(dest, rhs.substring(15).trim(), ctx, insts);
                    ctx.flushTo(insts);
                } else if (rhs.startsWith("insertelement ")) {
                    parseInsertElement(dest, rhs.substring(14).trim(), ctx, insts);
                    ctx.flushTo(insts);
                } else if (rhs.startsWith("shufflevector ")) {
                    parseShuffleVector(dest, rhs.substring(14).trim(), ctx);
                    ctx.flushTo(insts);
                } else if (rhs.startsWith("getelementptr ")) {
                    List<IrInst> gepInsts = parseGep(dest, rhs.substring(14).trim(), ctx);
                    ctx.flushTo(insts);
                    insts.addAll(gepInsts);
                } else if (rhs.startsWith("icmp ")) {
                    if (tryParseVectorCmp(dest, rhs.substring(5).trim(), false, ctx, insts)) {
                        ctx.flushTo(insts);
                    } else {
                        IrInst cmp = parseCmp(dest, rhs.substring(5).trim(), false, ctx);
                        ctx.flushTo(insts);
                        insts.add(cmp);
                    }
                } else if (rhs.startsWith("fcmp ")) {
                    if (tryParseVectorCmp(dest, rhs.substring(5).trim(), true, ctx, insts)) {
                        ctx.flushTo(insts);
                    } else {
                        IrInst cmp = parseCmp(dest, rhs.substring(5).trim(), true, ctx);
                        ctx.flushTo(insts);
                        insts.add(cmp);
                    }
                } else if (rhs.startsWith("select ")) {
                    if (tryParseVectorSelect(dest, rhs.substring(7).trim(), ctx, insts)) {
                        ctx.flushTo(insts);
                    } else {
                        IrInst sel = parseSelect(dest, rhs.substring(7).trim(), ctx);
                        ctx.flushTo(insts);
                        insts.add(sel);
                    }
                } else if (rhs.startsWith("fneg ")) {
                    if (tryParseVectorFNeg(dest, rhs.substring(5).trim(), ctx, insts)) {
                        ctx.flushTo(insts);
                    } else {
                        IrInst fn = parseFNeg(dest, rhs.substring(5).trim(), ctx);
                        ctx.flushTo(insts);
                        insts.add(fn);
                    }
                } else if (rhs.startsWith("freeze ")) {
                    if (tryParseVectorFreeze(dest, rhs.substring(7).trim(), ctx, insts)) {
                        ctx.flushTo(insts);
                    } else {
                        IrInst fr = parseFreeze(dest, rhs.substring(7).trim(), ctx);
                        ctx.flushTo(insts);
                        insts.add(fr);
                    }
                } else if (startsWithCall(rhs)) {
                    if (tryParseVectorCall(dest, rhs, ctx, insts)) {
                        ctx.flushTo(insts);
                    } else {
                        IrInst c = parseCall(dest, rhs, ctx);
                        ctx.flushTo(insts);
                        insts.add(c);
                    }
                } else if (isCastOp(firstToken(rhs))) {
                    if (tryParseVectorCast(dest, rhs, ctx, insts)) {
                        ctx.flushTo(insts);
                    } else {
                        IrInst cast = parseCast(dest, rhs, ctx);
                        ctx.flushTo(insts);
                        insts.add(cast);
                    }
                } else {
                    if (tryParseVectorBinOp(dest, rhs, ctx, insts)) {
                        ctx.flushTo(insts);
                    } else {
                        IrInst bin = parseBinOp(dest, rhs, ctx);
                        ctx.flushTo(insts);
                        insts.add(bin);
                    }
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
        if (!ctx.pendingPredInsts.isEmpty()) {
            List<IrBlock> updated = new ArrayList<>(blocks.size());
            Set<String> seenPreds = new java.util.HashSet<>();
            for (IrBlock b : blocks) {
                List<IrInst> extra = ctx.pendingPredInsts.get(b.label());
                if (extra != null && !extra.isEmpty()) {
                    seenPreds.add(b.label());
                    List<IrInst> merged = new ArrayList<>(b.instructions().size() + extra.size());
                    merged.addAll(b.instructions());
                    merged.addAll(extra);
                    updated.add(new IrBlock(b.label(), b.phis(), merged, b.terminator()));
                } else {
                    updated.add(b);
                }
            }
            // Fall back to entry block if a referenced predecessor label was missing
            List<IrInst> orphaned = new ArrayList<>();
            for (Map.Entry<String, List<IrInst>> e : ctx.pendingPredInsts.entrySet()) {
                if (!seenPreds.contains(e.getKey())) {
                    orphaned.addAll(e.getValue());
                }
            }
            if (!orphaned.isEmpty() && !updated.isEmpty()) {
                IrBlock first = updated.get(0);
                List<IrInst> merged = new ArrayList<>(orphaned.size() + first.instructions().size());
                merged.addAll(first.instructions());
                merged.addAll(orphaned);
                updated.set(0, new IrBlock(first.label(), first.phis(), merged, first.terminator()));
            }
            blocks = updated;
        }
        blocks = VectorScalarizerPass.finishFunction(blocks, ctx.vecState);
        return new IrFunction(name, retType, params, blocks, alwaysInline, inlineHint, noInline);
    }

    private static IrTerminator parseRet(String rest, ParseCtx ctx) {
        String trimmed = rest.trim();
        if (trimmed.equals("void")) {
            return new Ret(IrType.VOID, null);
        }
        List<String> toks = filterAttrs(tokenize(trimmed));
        if (toks.size() < 2) {
            throw new IllegalArgumentException("Invalid ret instruction: ret " + rest);
        }
        IrType type = IrType.parse(toks.get(0));
        IrOperand val = parseOperand(joinOperandTokens(toks, 1), type, ctx);
        return new Ret(type, val);
    }

    private static IrTerminator parseBr(String rest, ParseCtx ctx) {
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
        IrOperand cond = parseOperand(condToks.get(condToks.size() - 1), IrType.I1, ctx);
        String tLabel = unquoteIdentifier(stripPercent(parts.get(1).trim().replaceFirst("^label\\s+", "")));
        String fLabel = unquoteIdentifier(stripPercent(parts.get(2).trim().replaceFirst("^label\\s+", "")));
        return new CondBr(cond, tLabel, fLabel);
    }

    private static IrTerminator parseSwitch(String rest, ParseCtx ctx) {
        int open = findOutsideQuotes(rest, '[');
        int close = open >= 0 ? findMatchingBracket(rest, open) : -1;
        if (open < 0 || close < 0 || !rest.substring(close + 1).trim().isEmpty()) {
            throw new IllegalArgumentException("Invalid switch instruction: switch " + rest);
        }
        String head = rest.substring(0, open).trim();
        List<String> headParts = splitTopLevelCommas(head);
        if (headParts.size() != 2) {
            throw new IllegalArgumentException("Invalid switch instruction: switch " + rest);
        }
        List<String> valToks = filterAttrs(tokenize(headParts.get(0).trim()));
        if (valToks.size() < 2) {
            throw new IllegalArgumentException("Invalid switch value: switch " + rest);
        }
        IrType type = IrType.parse(valToks.get(0));
        IrOperand value = parseOperand(joinOperandTokens(valToks, 1), type, ctx);
        String defaultTarget = unquoteIdentifier(stripPercent(headParts.get(1).trim().replaceFirst("^label\\s+", "")));

        String body = rest.substring(open + 1, close).trim();
        List<SwitchCase> cases = new ArrayList<>();
        if (!body.isEmpty()) {
            List<String> toks = tokenizeSwitchBody(body);
            if ((toks.size() % 4) != 0) {
                throw new IllegalArgumentException("Invalid switch case list: switch " + rest);
            }
            for (int i = 0; i < toks.size(); i += 4) {
                IrType caseType = IrType.parse(toks.get(i));
                if (caseType != type) {
                    throw new IllegalArgumentException("Switch case type mismatch: " + caseType + " vs " + type);
                }
                IrOperand cval = parseOperand(toks.get(i + 1), caseType, ctx);
                if (!(cval instanceof IntConst ic)) {
                    throw new IllegalArgumentException("Switch case must be integer constant: " + toks.get(i + 1));
                }
                if (!toks.get(i + 2).equals("label")) {
                    throw new IllegalArgumentException("Expected 'label' in switch case: switch " + rest);
                }
                String target = unquoteIdentifier(stripPercent(toks.get(i + 3)));
                cases.add(new SwitchCase(ic.value(), target));
            }
        }
        return new Switch(type, value, defaultTarget, cases);
    }

    private static List<String> tokenizeSwitchBody(String s) {
        List<String> out = new ArrayList<>();
        int n = s.length();
        int i = 0;
        while (i < n) {
            while (i < n && (Character.isWhitespace(s.charAt(i)) || s.charAt(i) == ',')) i++;
            if (i >= n) break;
            int start = i;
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
                    else if (Character.isWhitespace(c) || c == ',') break;
                }
                i++;
            }
            out.add(s.substring(start, i));
        }
        return out;
    }

    private static IrPhi parsePhi(String dest, String rest, ParseCtx ctx) {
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
        int i = 0;
        int n = entries.length();
        boolean any = false;
        while (i < n) {
            int gapStart = i;
            while (i < n && Character.isWhitespace(entries.charAt(i))) i++;
            if (i >= n) break;
            if (any) {
                if (entries.charAt(i) != ',') {
                    throw new IllegalArgumentException("Invalid phi entry separator: " + rest);
                }
                i++;
                while (i < n && Character.isWhitespace(entries.charAt(i))) i++;
            } else if (i != gapStart && !entries.substring(gapStart, i).trim().isEmpty()) {
                throw new IllegalArgumentException("Invalid phi entry gap: " + rest);
            }
            if (i >= n || entries.charAt(i) != '[') {
                throw new IllegalArgumentException("Invalid phi entry gap: " + rest);
            }
            int close = findMatchingBracket(entries, i);
            if (close < 0) {
                throw new IllegalArgumentException("Unterminated phi entry: " + rest);
            }
            String inside = entries.substring(i + 1, close).trim();
            List<String> pair = splitTopLevelCommas(inside);
            if (pair.size() != 2) {
                throw new IllegalArgumentException("Invalid phi entry pair: " + rest);
            }
            String rawVal = pair.get(0).trim();
            String rawPred = pair.get(1).trim();
            if (!rawPred.startsWith("%")) {
                throw new IllegalArgumentException("Invalid phi predecessor label: " + rawPred);
            }
            IrOperand val = parseOperand(rawVal, type, ctx);
            String pred = unquoteIdentifier(stripPercent(rawPred));
            ctx.flushToPred(pred);
            incomings.add(new IrIncoming(val, pred));
            any = true;
            i = close + 1;
        }
        if (incomings.isEmpty()) {
            throw new IllegalArgumentException("Phi has no incoming entries: " + rest);
        }
        return new IrPhi(dest, type, incomings, fmf);
    }

    private static IrInst parseAlloca(String dest, String rest, ParseCtx ctx) {
        List<String> parts = splitTopLevelCommas(rest);
        if (parts.isEmpty()) {
            throw new IllegalArgumentException("Invalid alloca instruction: alloca " + rest);
        }
        List<String> headToks = tokenize(parts.get(0).trim());
        int typeStart = 0;
        while (typeStart < headToks.size() && isAttrToken(headToks.get(typeStart))) {
            typeStart++;
        }
        if (typeStart >= headToks.size()) {
            throw new IllegalArgumentException("Missing alloca type: alloca " + rest);
        }
        String typeToken = joinTokens(headToks, typeStart);
        int arrayCount = 1;
        int alignStartIdx = 1;
        if (parts.size() >= 2) {
            List<String> secondToks = tokenize(parts.get(1).trim());
            if (secondToks.size() >= 2 && !secondToks.get(0).equals("align") && !secondToks.get(0).equals("addrspace")) {
                IrType countType = IrType.parse(secondToks.get(0));
                IrOperand countOp = parseOperand(secondToks.get(1), countType, ctx);
                if (!(countOp instanceof IntConst ic) || ic.value() < 1 || ic.value() > Integer.MAX_VALUE) {
                    throw new IllegalArgumentException("Dynamic or invalid alloca count: alloca " + rest);
                }
                arrayCount = (int) ic.value();
                alignStartIdx = 2;
            }
        }
        int align = parseTrailingAlign(parts, alignStartIdx);
        String resolved = resolveTypeToken(typeToken, ctx.namedTypes);
        VecType vecAlloc = VectorScalarizerPass.tryParseVecType(resolved);
        if (vecAlloc != null) {
            return new Alloca(dest, vecAlloc.elemType(), vecAlloc.lanes() * arrayCount, align);
        }
        if (resolved.startsWith("[") && resolved.endsWith("]")) {
            String inner = resolved.substring(1, resolved.length() - 1).trim();
            int xIdx = findArrayCountSeparator(inner);
            if (xIdx > 0) {
                int count = Integer.parseInt(inner.substring(0, xIdx).trim());
                String elem = resolveTypeToken(inner.substring(xIdx + 1).trim(), ctx.namedTypes);
                if (isScalarTypeToken(elem)) {
                    return new Alloca(dest, IrType.parse(elem), Math.multiplyExact(count, arrayCount), align);
                }
                int totalBytes = Math.multiplyExact(parseByteStride(resolved, ctx.namedTypes), arrayCount);
                return new Alloca(dest, IrType.I8, Math.max(1, totalBytes), align);
            }
        }
        if (isStructTypeToken(resolved)) {
            List<String> fields = parseStructFields(resolved);
            if (!fields.isEmpty()) {
                String first = resolveTypeToken(fields.get(0), ctx.namedTypes);
                boolean allSameScalar = isScalarTypeToken(first);
                if (allSameScalar) {
                    for (int i = 1; i < fields.size(); i++) {
                        if (!resolveTypeToken(fields.get(i), ctx.namedTypes).equals(first)) {
                            allSameScalar = false;
                            break;
                        }
                    }
                }
                if (allSameScalar) {
                    return new Alloca(dest, IrType.parse(first), Math.multiplyExact(fields.size(), arrayCount), align);
                }
            }
            int totalBytes = Math.multiplyExact(parseByteStride(resolved, ctx.namedTypes), arrayCount);
            return new Alloca(dest, IrType.I8, Math.max(1, totalBytes), align);
        }
        return new Alloca(dest, IrType.parse(resolved), arrayCount, align);
    }

    private static IrInst parseLoad(String dest, String rest, ParseCtx ctx) {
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

        String ptrPart = parts.get(1).trim();
        IrOperand addr = null;
        AtomicOrdering ordering = AtomicOrdering.NONE;
        if (ptrPart.startsWith("ptr ")) {
            ptrPart = ptrPart.substring(4).trim();
        }
        if (isConstExprStart(ptrPart)) {
            addr = expandConstExpr(ptrPart, IrType.PTR, ctx);
        } else {
            List<String> ptrToks = tokenize(ptrPart);
            int idx = 0;
            while (idx < ptrToks.size()) {
                String t = ptrToks.get(idx);
                if (t.startsWith("syncscope(")) {
                    idx++;
                    continue;
                }
                if (addr == null && t.startsWith("%")) {
                    addr = parseOperand(t, IrType.PTR, ctx);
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
                    addr = parseOperand(joinOperandTokens(ptrToks, idx), IrType.PTR, ctx);
                    break;
                }
                idx++;
            }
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

    private static IrInst parseStore(String rest, ParseCtx ctx) {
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
        IrOperand value = parseOperand(joinOperandTokens(valToks, 1), type, ctx);

        String ptrPart = parts.get(1).trim();
        IrOperand addr = null;
        AtomicOrdering ordering = AtomicOrdering.NONE;
        if (ptrPart.startsWith("ptr ")) {
            ptrPart = ptrPart.substring(4).trim();
        }
        if (isConstExprStart(ptrPart)) {
            addr = expandConstExpr(ptrPart, IrType.PTR, ctx);
        } else {
            List<String> ptrToks = tokenize(ptrPart);
            int idx = 0;
            while (idx < ptrToks.size()) {
                String t = ptrToks.get(idx);
                if (t.startsWith("syncscope(")) {
                    idx++;
                    continue;
                }
                if (addr == null && t.startsWith("%")) {
                    addr = parseOperand(t, IrType.PTR, ctx);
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
                    addr = parseOperand(joinOperandTokens(ptrToks, idx), IrType.PTR, ctx);
                    break;
                }
                idx++;
            }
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

    private static List<IrInst> parseGep(String dest, String rest, ParseCtx ctx) {
        List<String> parts = splitTopLevelCommas(rest);
        if (parts.size() < 2) {
            throw new IllegalArgumentException("Invalid getelementptr: " + rest);
        }
        int flags = OpFlags.NONE;
        List<String> elemToks = new ArrayList<>();
        for (String t : tokenize(parts.get(0).trim())) {
            int bit = OpFlags.parseBit(t);
            if (bit != OpFlags.NONE) {
                flags |= bit;
            } else if (!isAttrToken(t)) {
                elemToks.add(t);
            }
        }
        if (elemToks.isEmpty()) {
            throw new IllegalArgumentException("Missing getelementptr element type: " + rest);
        }
        String elemTypeToken = resolveTypeToken(joinTokens(elemToks, 0), ctx.namedTypes);
        int strideBytes = parseByteStride(elemTypeToken, ctx.namedTypes);
        List<String> baseToks = filterAttrs(tokenize(parts.get(1).trim()));
        if (baseToks.isEmpty()) {
            throw new IllegalArgumentException("Missing getelementptr base pointer: " + rest);
        }
        IrOperand base = parseOperand(joinOperandTokens(baseToks, Math.min(1, baseToks.size() - 1)), IrType.PTR, ctx);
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
            IrOperand idx = parseOperand(joinOperandTokens(it, 1), idxType, ctx);
            String resolvedCur = resolveTypeToken(curType, ctx.namedTypes);
            if (k > 2) {
                if (isStructTypeToken(resolvedCur)) {
                    if (!(idx instanceof IntConst fic)) {
                        throw new IllegalArgumentException("Non-constant struct GEP index: " + parts.get(k));
                    }
                    List<String> fields = parseStructFields(resolvedCur);
                    long rawIdx = fic.value();
                    if (rawIdx < 0L || rawIdx >= fields.size()) {
                        throw new IllegalArgumentException("Struct GEP field index out of bounds: " + rawIdx);
                    }
                    int fieldIdx = (int) rawIdx;
                    int fieldOff = structFieldOffset(resolvedCur, fieldIdx, ctx.namedTypes);
                    if (fieldOff != 0) {
                        String stepDest = dest + ".__intrinsic_gep" + k;
                        out.add(new Gep(stepDest, 1, curAddr, new IntConst(fieldOff, IrType.I64), flags));
                        curAddr = new Var(stepDest, IrType.PTR);
                    }
                    curType = resolveTypeToken(fields.get(fieldIdx), ctx.namedTypes);
                    continue;
                }
                VecType vt = VectorScalarizerPass.tryParseVecType(resolvedCur);
                if (vt != null) {
                    resolvedCur = switch (vt.elemType()) {
                        case I1 -> "i1";
                        case I8 -> "i8";
                        case I16 -> "i16";
                        case I32 -> "i32";
                        case I64 -> "i64";
                        case F32 -> "float";
                        case F64 -> "double";
                        case PTR -> "ptr";
                        default -> throw new IllegalArgumentException("Unsupported vector element type in GEP: " + resolvedCur);
                    };
                    curType = resolvedCur;
                } else {
                    String nested = nestedArrayElemType(resolvedCur);
                    if (nested != null) {
                        resolvedCur = resolveTypeToken(nested, ctx.namedTypes);
                        curType = resolvedCur;
                    }
                }
            }
            int st = parseByteStride(resolvedCur, ctx.namedTypes);
            if (idx instanceof IntConst c && c.value() == 0L) {
                continue;
            }
            String stepDest = dest + ".__intrinsic_gep" + k;
            out.add(new Gep(stepDest, st, curAddr, idx, flags));
            curAddr = new Var(stepDest, IrType.PTR);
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

    private static String resolveTypeToken(String typeToken, Map<String, String> namedTypes) {
        String t = typeToken.trim();
        for (int depth = 0; depth < 8 && t.startsWith("%"); depth++) {
            String mapped = namedTypes.get(t);
            if (mapped == null) break;
            t = mapped.trim();
        }
        return t;
    }

    private static boolean isScalarTypeToken(String t) {
        return switch (t) {
            case "i1", "i8", "i16", "i32", "i64", "float", "double", "ptr" -> true;
            default -> false;
        };
    }

    private static boolean isStructTypeToken(String t) {
        return (t.startsWith("{") && t.endsWith("}"))
                || (t.startsWith("<{") && t.endsWith("}>"));
    }

    private static boolean isPackedStruct(String t) {
        return t.startsWith("<{") && t.endsWith("}>");
    }

    private static List<String> parseStructFields(String structToken) {
        String inner = isPackedStruct(structToken)
                ? structToken.substring(2, structToken.length() - 2).trim()
                : structToken.substring(1, structToken.length() - 1).trim();
        if (inner.isEmpty()) return List.of();
        List<String> fields = new ArrayList<>();
        for (String part : splitTopLevelCommas(inner)) {
            String p = part.trim();
            if (!p.isEmpty()) fields.add(p);
        }
        return fields;
    }

    private static int typeAlign(String typeToken, Map<String, String> namedTypes) {
        String t = resolveTypeToken(typeToken, namedTypes);
        VecType vt = VectorScalarizerPass.tryParseVecType(t);
        if (vt != null) {
            int size = Math.max(1, vt.byteSize());
            int hi = Integer.highestOneBit(size);
            return hi == size ? size : (hi << 1);
        }
        if (t.startsWith("[") && t.endsWith("]")) {
            String elem = nestedArrayElemType(t);
            return elem != null ? typeAlign(elem, namedTypes) : 1;
        }
        if (isStructTypeToken(t)) {
            if (isPackedStruct(t)) return 1;
            int maxAlign = 1;
            for (String f : parseStructFields(t)) {
                int a = typeAlign(f, namedTypes);
                if (a > maxAlign) maxAlign = a;
            }
            return maxAlign;
        }
        return Math.max(1, IrType.parse(t).byteSize);
    }

    private static int alignUp(int offset, int align) {
        if (align <= 1) return offset;
        try {
            int rem = Math.floorMod(offset, align);
            return rem == 0 ? offset : Math.addExact(offset, align - rem);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Integer overflow computing alignment", e);
        }
    }

    private static int structFieldOffset(String structToken, int targetField, Map<String, String> namedTypes) {
        boolean packed = isPackedStruct(structToken);
        List<String> fields = parseStructFields(structToken);
        int off = 0;
        try {
            for (int i = 0; i < targetField; i++) {
                String f = resolveTypeToken(fields.get(i), namedTypes);
                if (!packed) {
                    off = alignUp(off, typeAlign(f, namedTypes));
                }
                off = Math.addExact(off, parseByteStride(f, namedTypes));
            }
            if (!packed && targetField < fields.size()) {
                off = alignUp(off, typeAlign(fields.get(targetField), namedTypes));
            }
            return off;
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Integer overflow computing struct field offset", e);
        }
    }

    private static int parseByteStride(String typeToken, Map<String, String> namedTypes) {
        String t = resolveTypeToken(typeToken, namedTypes);
        VecType vt = VectorScalarizerPass.tryParseVecType(t);
        if (vt != null) {
            return vt.byteSize();
        }
        if (t.startsWith("[") && t.endsWith("]")) {
            String inner = t.substring(1, t.length() - 1).trim();
            int xIdx = findArrayCountSeparator(inner);
            if (xIdx > 0) {
                int count = Integer.parseInt(inner.substring(0, xIdx).trim());
                if (count < 0) {
                    throw new IllegalArgumentException("Negative array count: " + count);
                }
                String elem = inner.substring(xIdx + 1).trim();
                try {
                    return Math.multiplyExact(count, parseByteStride(elem, namedTypes));
                } catch (ArithmeticException e) {
                    throw new IllegalArgumentException("Integer overflow computing array stride", e);
                }
            }
        }
        if (isStructTypeToken(t)) {
            boolean packed = isPackedStruct(t);
            List<String> fields = parseStructFields(t);
            int off = 0;
            int maxAlign = 1;
            try {
                for (String rawField : fields) {
                    String f = resolveTypeToken(rawField, namedTypes);
                    int a = packed ? 1 : typeAlign(f, namedTypes);
                    if (a > maxAlign) maxAlign = a;
                    if (!packed) off = alignUp(off, a);
                    off = Math.addExact(off, parseByteStride(f, namedTypes));
                }
                return packed ? off : alignUp(off, maxAlign);
            } catch (ArithmeticException e) {
                throw new IllegalArgumentException("Integer overflow computing struct stride", e);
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

    private static IrInst parseBinOp(String dest, String rhs, ParseCtx ctx) {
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
        IrOperand lhs = parseOperand(joinOperandTokens(leftToks, typeIdx + 1), type, ctx);
        IrOperand rhsOp = parseOperand(parts.get(1).trim(), type, ctx);
        return new BinOp(dest, op, type, lhs, rhsOp, flags);
    }

    private static IrInst parseFNeg(String dest, String rest, ParseCtx ctx) {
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
        IrOperand op = parseOperand(joinOperandTokens(toks, idx + 1), type, ctx);
        return new FNeg(dest, type, op, fmf);
    }

    private static IrInst parseFreeze(String dest, String rest, ParseCtx ctx) {
        List<String> toks = filterAttrs(tokenize(rest));
        if (toks.size() < 2) {
            throw new IllegalArgumentException("Invalid freeze: freeze " + rest);
        }
        IrType type = IrType.parse(toks.get(0));
        IrOperand val = parseOperand(joinOperandTokens(toks, 1), type, ctx);
        return new Freeze(dest, type, val);
    }

    private static IrInst parseCmp(String dest, String rest, boolean isFloat, ParseCtx ctx) {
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
        IrOperand lhs = parseOperand(joinOperandTokens(leftToks, idx + 1), type, ctx);
        IrOperand rhs = parseOperand(parts.get(1).trim(), type, ctx);
        return isFloat ? new FCmp(dest, pred, type, lhs, rhs, flags) : new ICmp(dest, pred, type, lhs, rhs, flags);
    }

    private static IrInst parseCast(String dest, String rhs, ParseCtx ctx) {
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
        int toIdx = idx;
        while (toIdx < toks.size() && !toks.get(toIdx).equals("to")) {
            toIdx++;
        }
        if (toIdx + 1 >= toks.size() || toIdx == idx) {
            throw new IllegalArgumentException("Missing destination type in cast: " + rhs);
        }
        IrOperand val = parseOperand(joinTokens(toks, idx, toIdx), srcType, ctx);
        IrType dstType = IrType.parse(toks.get(toIdx + 1));
        return new Cast(dest, op, srcType, val, dstType, flags);
    }

    private static IrInst parseSelect(String dest, String rest, ParseCtx ctx) {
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
        IrOperand cond = parseOperand(joinOperandTokens(cToks, Math.min(1, cToks.size() - 1)), IrType.I1, ctx);
        IrType type = IrType.parse(tToks.get(0));
        IrOperand trueVal = parseOperand(joinOperandTokens(tToks, 1), type, ctx);
        IrOperand falseVal = parseOperand(joinOperandTokens(fToks, 1), type, ctx);
        return new Select(dest, type, cond, trueVal, falseVal, fmf);
    }

    private static IrInst parseCall(String dest, String rhs, ParseCtx ctx) {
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

        String trailing = rest.substring(closeParen + 1).trim();
        if (!trailing.isEmpty()) {
            validateCallTrailing(trailing, rhs);
        }

        List<String> rawPrefix = tokenize(rest.substring(0, atIdx).trim());
        int fmf = FastMath.NONE;
        for (String t : rawPrefix) {
            fmf |= FastMath.parseBit(t);
        }
        List<String> prefixToks = new ArrayList<>();
        for (String t : filterAttrs(rawPrefix)) {
            if (!(t.startsWith("(") && t.endsWith(")"))) {
                prefixToks.add(t);
            }
        }
        if (prefixToks.isEmpty()) {
            throw new IllegalArgumentException("Missing return type in call: " + rhs);
        }
        IrType retType = IrType.parse(prefixToks.get(prefixToks.size() - 1));
        String callee = unquoteIdentifier(rest.substring(atIdx + 1, openParen).trim());
        String argsStr = rest.substring(openParen + 1, closeParen).trim();
        boolean allowMetadataArgs = callee.startsWith("llvm.dbg.") || callee.equals("llvm.experimental.noalias.scope.decl");
        List<IrOperand> args = new ArrayList<>();
        if (!argsStr.isEmpty()) {
            for (String rawArg : splitTopLevelCommas(argsStr)) {
                List<String> toks = filterAttrs(tokenize(rawArg.trim()));
                if (toks.isEmpty()) continue;
                if (allowMetadataArgs && toks.get(0).equals("metadata")) continue;
                IrType aType = IrType.parse(toks.get(0));
                args.add(parseOperand(joinOperandTokens(toks, 1), aType, ctx));
            }
        }
        return new Call(dest, retType, callee, args, fmf, tailKind);
    }

    private static void validateCallTrailing(String trailing, String fullCall) {
        int i = 0;
        int n = trailing.length();
        while (i < n) {
            while (i < n && Character.isWhitespace(trailing.charAt(i))) i++;
            if (i >= n) break;
            if (trailing.charAt(i) == '[') {
                int close = findMatchingBracket(trailing, i);
                if (close < 0) {
                    throw new IllegalArgumentException("Malformed operand bundle in call: " + fullCall);
                }
                i = close + 1;
                continue;
            }
            int start = i;
            int parenDepth = 0;
            boolean inQuotes = false;
            while (i < n) {
                char c = trailing.charAt(i);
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
                    else if (parenDepth == 0 && (Character.isWhitespace(c) || c == '[')) break;
                }
                i++;
            }
            String tok = trailing.substring(start, i);
            if (!tok.startsWith("#") && !isAttrToken(tok)) {
                throw new IllegalArgumentException("Unexpected trailing call token '" + tok + "': " + fullCall);
            }
        }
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

    private static String joinTokens(List<String> toks, int start) {
        return joinTokens(toks, start, toks.size());
    }

    private static String joinTokens(List<String> toks, int start, int end) {
        if (end - start <= 1) {
            return start < end ? toks.get(start) : "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < end; i++) {
            if (i > start) sb.append(' ');
            sb.append(toks.get(i));
        }
        return sb.toString();
    }

    private static String joinOperandTokens(List<String> toks, int start) {
        return joinTokens(toks, start, toks.size());
    }

    private static boolean isConstExprStart(String s) {
        String t = s.trim();
        return t.startsWith("getelementptr ")
                || t.startsWith("getelementptr(")
                || t.startsWith("bitcast ")
                || t.startsWith("bitcast(")
                || t.startsWith("ptrtoint ")
                || t.startsWith("ptrtoint(")
                || t.startsWith("inttoptr ")
                || t.startsWith("inttoptr(");
    }

    private static IrOperand expandConstExpr(String raw, IrType expectedType, ParseCtx ctx) {
        String s = raw.trim();
        int openParen = findOutsideQuotes(s, '(');
        if (openParen < 0) {
            throw new IllegalArgumentException("Malformed constant expression: " + s);
        }
        int closeParen = findMatchingParen(s, openParen);
        if (closeParen < 0) {
            throw new IllegalArgumentException("Unterminated constant expression: " + s);
        }
        String head = s.substring(0, openParen).trim();
        String inner = s.substring(openParen + 1, closeParen).trim();
        if (head.startsWith("getelementptr")) {
            String flagsPart = head.substring("getelementptr".length()).trim();
            String gepRest = flagsPart.isEmpty() ? inner : (flagsPart + " " + inner);
            String tmp = ctx.freshTmp("ce_gep");
            List<IrInst> expanded = parseGep(tmp, gepRest, ctx);
            ctx.prelude.addAll(expanded);
            return new Var(tmp, IrType.PTR);
        }
        if (head.startsWith("bitcast") || head.startsWith("ptrtoint") || head.startsWith("inttoptr")) {
            String op = firstToken(head);
            String tmp = ctx.freshTmp("ce_" + op);
            IrInst cast = parseCast(tmp, op + " " + inner, ctx);
            ctx.prelude.add(cast);
            return new Var(tmp, expectedType);
        }
        throw new IllegalArgumentException("Unsupported constant expression: " + s);
    }

    private static IrOperand parseOperand(String tok, IrType type, ParseCtx ctx) {
        String trimmed = tok.trim();
        if (isConstExprStart(trimmed)) {
            return expandConstExpr(trimmed, type, ctx);
        }
        return parseOperand(trimmed, type);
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
                hex = hex.substring(2);
                if (!hex.isEmpty()) {
                    char c0 = hex.charAt(0);
                    if (c0 == 'H' || c0 == 'K' || c0 == 'L' || c0 == 'M' || c0 == 'R') {
                        throw new IllegalArgumentException("Unsupported float hex format: " + tok);
                    }
                }
                long bits = Long.parseUnsignedLong(hex, 16);
                double d = Double.longBitsToDouble(bits);
                if (neg) d = -Math.abs(d);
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

    private static IrOperand[] parseVectorOperand(String raw, VecType vt, ParseCtx ctx, boolean allowDeferred) {
        String s = raw.trim();
        if (s.equals("zeroinitializer") || s.equals("poison") || s.equals("undef")) {
            return VectorScalarizerPass.defaultLanes(vt);
        }
        if (s.startsWith("splat")) {
            int open = findOutsideQuotes(s, '(');
            int close = open >= 0 ? findMatchingParen(s, open) : -1;
            if (open >= 0 && close > open) {
                List<String> innerToks = filterAttrs(tokenize(s.substring(open + 1, close).trim()));
                if (innerToks.size() >= 2) {
                    IrType elem = IrType.parse(innerToks.get(0));
                    IrOperand scalar = ctx.vecState.resolveScalar(parseOperand(joinOperandTokens(innerToks, 1), elem, ctx));
                    return VectorScalarizerPass.splatLanes(vt.lanes(), scalar);
                }
            }
            throw new IllegalArgumentException("Malformed vector splat constant: " + raw);
        }
        if (s.startsWith("<") && s.endsWith(">")) {
            String inner = s.substring(1, s.length() - 1).trim();
            List<String> elems = splitTopLevelCommas(inner);
            if (elems.size() != vt.lanes()) {
                throw new IllegalArgumentException("Vector constant lane count mismatch: expected "
                        + vt.lanes() + ", got " + elems.size() + " in " + raw);
            }
            IrOperand[] out = new IrOperand[vt.lanes()];
            for (int i = 0; i < elems.size(); i++) {
                List<String> toks = filterAttrs(tokenize(elems.get(i).trim()));
                if (toks.size() < 2) {
                    throw new IllegalArgumentException("Malformed vector constant element: " + elems.get(i));
                }
                IrType et = IrType.parse(toks.get(0));
                out[i] = ctx.vecState.resolveScalar(parseOperand(joinOperandTokens(toks, 1), et, ctx));
            }
            return out;
        }
        if (s.startsWith("%")) {
            return ctx.vecState.resolveVecRef(s, vt, allowDeferred);
        }
        throw new IllegalArgumentException("Unsupported vector operand: " + raw);
    }

    private static int[] parseShuffleMask(String maskStr, int expectedLen, ParseCtx ctx) {
        String s = maskStr.trim();
        if (s.equals("zeroinitializer")) {
            return new int[expectedLen];
        }
        if (s.equals("poison") || s.equals("undef")) {
            int[] mask = new int[expectedLen];
            java.util.Arrays.fill(mask, -1);
            return mask;
        }
        if (s.startsWith("splat")) {
            int open = findOutsideQuotes(s, '(');
            int close = open >= 0 ? findMatchingParen(s, open) : -1;
            if (open >= 0 && close > open) {
                List<String> innerToks = filterAttrs(tokenize(s.substring(open + 1, close).trim()));
                if (innerToks.size() >= 2) {
                    String valTok = innerToks.get(1);
                    int idx = (valTok.equals("poison") || valTok.equals("undef")) ? -1 : Integer.parseInt(valTok);
                    int[] mask = new int[expectedLen];
                    java.util.Arrays.fill(mask, idx);
                    return mask;
                }
            }
            throw new IllegalArgumentException("Malformed shuffle splat mask: " + maskStr);
        }
        if (s.startsWith("<") && s.endsWith(">")) {
            String inner = s.substring(1, s.length() - 1).trim();
            List<String> elems = splitTopLevelCommas(inner);
            if (elems.size() != expectedLen) {
                throw new IllegalArgumentException("Shuffle mask length mismatch: expected "
                        + expectedLen + ", got " + elems.size() + " in " + maskStr);
            }
            int[] mask = new int[elems.size()];
            for (int i = 0; i < elems.size(); i++) {
                List<String> toks = filterAttrs(tokenize(elems.get(i).trim()));
                if (toks.size() < 2) {
                    throw new IllegalArgumentException("Malformed shuffle mask element: " + elems.get(i));
                }
                String v = toks.get(1);
                if (v.equals("poison") || v.equals("undef")) {
                    mask[i] = -1;
                } else {
                    mask[i] = Integer.parseInt(v);
                }
            }
            return mask;
        }
        throw new IllegalArgumentException("Unsupported shuffle mask: " + maskStr);
    }

    private static boolean tryParseVectorPhi(String dest, String rest, ParseCtx ctx, List<IrPhi> outPhis) {
        int firstBracket = findOutsideQuotes(rest, '[');
        if (firstBracket < 0) {
            return false;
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
        VecType vt = VectorScalarizerPass.tryParseVecType(typeStr);
        if (vt == null) {
            return false;
        }
        List<IrOperand[]> incomingLanes = new ArrayList<>();
        List<String> predLabels = new ArrayList<>();
        String entries = rest.substring(firstBracket);
        int i = 0;
        int n = entries.length();
        while (i < n) {
            while (i < n && (Character.isWhitespace(entries.charAt(i)) || entries.charAt(i) == ',')) {
                i++;
            }
            if (i >= n) break;
            if (entries.charAt(i) != '[') {
                throw new IllegalArgumentException("Invalid vector phi entry: " + rest);
            }
            int close = findMatchingBracket(entries, i);
            if (close < 0) {
                throw new IllegalArgumentException("Unterminated vector phi entry: " + rest);
            }
            String inside = entries.substring(i + 1, close).trim();
            List<String> pair = splitTopLevelCommas(inside);
            if (pair.size() != 2) {
                throw new IllegalArgumentException("Invalid vector phi pair: " + inside);
            }
            String rawPred = pair.get(1).trim();
            if (!rawPred.startsWith("%")) {
                throw new IllegalArgumentException("Invalid vector phi predecessor label: " + rawPred);
            }
            String pred = unquoteIdentifier(stripPercent(rawPred));
            incomingLanes.add(parseVectorOperand(pair.get(0).trim(), vt, ctx, true));
            predLabels.add(pred);
            ctx.flushToPred(pred);
            i = close + 1;
        }
        if (incomingLanes.isEmpty()) {
            throw new IllegalArgumentException("Vector phi has no incoming entries: " + rest);
        }
        VectorScalarizerPass.scalarizePhi(dest, vt, incomingLanes, predLabels, fmf, ctx.vecState, outPhis);
        return true;
    }

    private static boolean tryParseVectorLoad(String dest, String rest, ParseCtx ctx, List<IrInst> outInsts) {
        List<String> parts = splitTopLevelCommas(rest);
        if (parts.size() < 2) {
            return false;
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
        VecType vt = VectorScalarizerPass.tryParseVecType(typeToken);
        if (vt == null || vt.elemType() == IrType.I1) {
            return false;
        }
        String ptrPart = parts.get(1).trim();
        if (ptrPart.startsWith("ptr ")) {
            ptrPart = ptrPart.substring(4).trim();
        }
        IrOperand addr = null;
        AtomicOrdering ordering = AtomicOrdering.NONE;
        if (isConstExprStart(ptrPart)) {
            addr = expandConstExpr(ptrPart, IrType.PTR, ctx);
        } else {
            List<String> ptrToks = tokenize(ptrPart);
            int idx = 0;
            while (idx < ptrToks.size()) {
                String t = ptrToks.get(idx);
                if (t.startsWith("syncscope(")) {
                    idx++;
                    continue;
                }
                if (addr == null && t.startsWith("%")) {
                    addr = parseOperand(t, IrType.PTR, ctx);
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
                    addr = parseOperand(joinOperandTokens(ptrToks, idx), IrType.PTR, ctx);
                    break;
                }
                idx++;
            }
        }
        if (addr == null) {
            throw new IllegalArgumentException("Missing vector load address: load " + rest);
        }
        if (isAtomic && ordering == AtomicOrdering.NONE) {
            throw new IllegalArgumentException("Atomic vector load missing ordering: load " + rest);
        }
        int align = parseTrailingAlign(parts, 2);
        VectorScalarizerPass.scalarizeLoad(dest, vt, addr, isVolatile, ordering, align, ctx.vecState, outInsts);
        return true;
    }

    private static boolean tryParseVectorStore(String rest, ParseCtx ctx, List<IrInst> outInsts) {
        List<String> parts = splitTopLevelCommas(rest);
        if (parts.size() < 2) {
            return false;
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
            return false;
        }
        VecType vt = VectorScalarizerPass.tryParseVecType(valToks.get(0));
        if (vt == null || vt.elemType() == IrType.I1) {
            return false;
        }
        IrOperand[] valLanes = parseVectorOperand(joinOperandTokens(valToks, 1), vt, ctx, false);
        String ptrPart = parts.get(1).trim();
        if (ptrPart.startsWith("ptr ")) {
            ptrPart = ptrPart.substring(4).trim();
        }
        IrOperand addr = null;
        AtomicOrdering ordering = AtomicOrdering.NONE;
        if (isConstExprStart(ptrPart)) {
            addr = expandConstExpr(ptrPart, IrType.PTR, ctx);
        } else {
            List<String> ptrToks = tokenize(ptrPart);
            int idx = 0;
            while (idx < ptrToks.size()) {
                String t = ptrToks.get(idx);
                if (t.startsWith("syncscope(")) {
                    idx++;
                    continue;
                }
                if (addr == null && t.startsWith("%")) {
                    addr = parseOperand(t, IrType.PTR, ctx);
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
                    addr = parseOperand(joinOperandTokens(ptrToks, idx), IrType.PTR, ctx);
                    break;
                }
                idx++;
            }
        }
        if (addr == null) {
            throw new IllegalArgumentException("Missing vector store address: store " + rest);
        }
        if (isAtomic && ordering == AtomicOrdering.NONE) {
            throw new IllegalArgumentException("Atomic vector store missing ordering: store " + rest);
        }
        int align = parseTrailingAlign(parts, 2);
        VectorScalarizerPass.scalarizeStore(vt, valLanes, addr, isVolatile, ordering, align, ctx.vecState, outInsts);
        return true;
    }

    private static void parseExtractElement(String dest, String rest, ParseCtx ctx, List<IrInst> outInsts) {
        List<String> parts = splitTopLevelCommas(rest);
        if (parts.size() != 2) {
            throw new IllegalArgumentException("Invalid extractelement: " + rest);
        }
        List<String> vecToks = filterAttrs(tokenize(parts.get(0).trim()));
        List<String> idxToks = filterAttrs(tokenize(parts.get(1).trim()));
        if (vecToks.size() < 2 || idxToks.size() < 2) {
            throw new IllegalArgumentException("Invalid extractelement: " + rest);
        }
        VecType vt = VectorScalarizerPass.tryParseVecType(vecToks.get(0));
        if (vt == null) {
            throw new IllegalArgumentException("Expected vector type in extractelement: " + rest);
        }
        IrOperand[] lanes = parseVectorOperand(joinOperandTokens(vecToks, 1), vt, ctx, false);
        IrType idxType = IrType.parse(idxToks.get(0));
        IrOperand index = parseOperand(joinOperandTokens(idxToks, 1), idxType, ctx);
        VectorScalarizerPass.scalarizeExtractElement(dest, vt, lanes, index, ctx.vecState, outInsts);
    }

    private static void parseInsertElement(String dest, String rest, ParseCtx ctx, List<IrInst> outInsts) {
        List<String> parts = splitTopLevelCommas(rest);
        if (parts.size() != 3) {
            throw new IllegalArgumentException("Invalid insertelement: " + rest);
        }
        List<String> vecToks = filterAttrs(tokenize(parts.get(0).trim()));
        List<String> eltToks = filterAttrs(tokenize(parts.get(1).trim()));
        List<String> idxToks = filterAttrs(tokenize(parts.get(2).trim()));
        if (vecToks.size() < 2 || eltToks.size() < 2 || idxToks.size() < 2) {
            throw new IllegalArgumentException("Invalid insertelement: " + rest);
        }
        VecType vt = VectorScalarizerPass.tryParseVecType(vecToks.get(0));
        if (vt == null) {
            throw new IllegalArgumentException("Expected vector type in insertelement: " + rest);
        }
        IrOperand[] lanes = parseVectorOperand(joinOperandTokens(vecToks, 1), vt, ctx, false);
        IrOperand elt = parseOperand(joinOperandTokens(eltToks, 1), vt.elemType(), ctx);
        IrType idxType = IrType.parse(idxToks.get(0));
        IrOperand index = parseOperand(joinOperandTokens(idxToks, 1), idxType, ctx);
        VectorScalarizerPass.scalarizeInsertElement(dest, vt, lanes, elt, index, ctx.vecState, outInsts);
    }

    private static void parseShuffleVector(String dest, String rest, ParseCtx ctx) {
        List<String> parts = splitTopLevelCommas(rest);
        if (parts.size() != 3) {
            throw new IllegalArgumentException("Invalid shufflevector: " + rest);
        }
        List<String> v1Toks = filterAttrs(tokenize(parts.get(0).trim()));
        List<String> v2Toks = filterAttrs(tokenize(parts.get(1).trim()));
        List<String> mToks = filterAttrs(tokenize(parts.get(2).trim()));
        if (v1Toks.size() < 2 || v2Toks.size() < 2 || mToks.size() < 2) {
            throw new IllegalArgumentException("Invalid shufflevector: " + rest);
        }
        VecType srcVt = VectorScalarizerPass.tryParseVecType(v1Toks.get(0));
        VecType maskVt = VectorScalarizerPass.tryParseVecType(mToks.get(0));
        if (srcVt == null || maskVt == null) {
            throw new IllegalArgumentException("Expected vector types in shufflevector: " + rest);
        }
        IrOperand[] v1 = parseVectorOperand(joinOperandTokens(v1Toks, 1), srcVt, ctx, false);
        IrOperand[] v2 = parseVectorOperand(joinOperandTokens(v2Toks, 1), srcVt, ctx, false);
        int[] mask = parseShuffleMask(joinOperandTokens(mToks, 1), maskVt.lanes(), ctx);
        VectorScalarizerPass.scalarizeShuffleVector(dest, srcVt, v1, v2, mask, ctx.vecState);
    }

    private static boolean tryParseVectorBinOp(String dest, String rhs, ParseCtx ctx, List<IrInst> outInsts) {
        List<String> parts = splitTopLevelCommas(rhs);
        if (parts.size() != 2) {
            return false;
        }
        List<String> leftToks = tokenize(parts.get(0).trim());
        if (leftToks.size() < 3) {
            return false;
        }
        String op = leftToks.get(0);
        int typeIdx = 1;
        while (typeIdx < leftToks.size()
                && (OpFlags.parseBit(leftToks.get(typeIdx)) != OpFlags.NONE
                || FastMath.parseBit(leftToks.get(typeIdx)) != FastMath.NONE)) {
            typeIdx++;
        }
        if (typeIdx >= leftToks.size() - 1) {
            return false;
        }
        VecType vt = VectorScalarizerPass.tryParseVecType(leftToks.get(typeIdx));
        if (vt == null) {
            return false;
        }
        int flags = 0;
        for (int i = 1; i < typeIdx; i++) {
            String tok = leftToks.get(i);
            flags |= vt.elemType().isFloat() ? FastMath.parseBit(tok) : OpFlags.parseBit(tok);
        }
        IrOperand[] lhs = parseVectorOperand(joinOperandTokens(leftToks, typeIdx + 1), vt, ctx, false);
        IrOperand[] rhsOp = parseVectorOperand(parts.get(1).trim(), vt, ctx, false);
        VectorScalarizerPass.scalarizeBinOp(dest, op, vt, lhs, rhsOp, flags, ctx.vecState, outInsts);
        return true;
    }

    private static boolean tryParseVectorFNeg(String dest, String rest, ParseCtx ctx, List<IrInst> outInsts) {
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
            return false;
        }
        VecType vt = VectorScalarizerPass.tryParseVecType(toks.get(idx));
        if (vt == null) {
            return false;
        }
        IrOperand[] op = parseVectorOperand(joinOperandTokens(toks, idx + 1), vt, ctx, false);
        VectorScalarizerPass.scalarizeFNeg(dest, vt, op, fmf, ctx.vecState, outInsts);
        return true;
    }

    private static boolean tryParseVectorFreeze(String dest, String rest, ParseCtx ctx, List<IrInst> outInsts) {
        List<String> toks = filterAttrs(tokenize(rest));
        if (toks.size() < 2) {
            return false;
        }
        VecType vt = VectorScalarizerPass.tryParseVecType(toks.get(0));
        if (vt == null) {
            return false;
        }
        IrOperand[] val = parseVectorOperand(joinOperandTokens(toks, 1), vt, ctx, false);
        VectorScalarizerPass.scalarizeFreeze(dest, vt, val, ctx.vecState, outInsts);
        return true;
    }

    private static boolean tryParseVectorCmp(String dest, String rest, boolean isFloat, ParseCtx ctx, List<IrInst> outInsts) {
        List<String> parts = splitTopLevelCommas(rest);
        if (parts.size() != 2) {
            return false;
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
            return false;
        }
        String pred = leftToks.get(idx++);
        VecType vt = VectorScalarizerPass.tryParseVecType(leftToks.get(idx));
        if (vt == null) {
            return false;
        }
        IrOperand[] lhs = parseVectorOperand(joinOperandTokens(leftToks, idx + 1), vt, ctx, false);
        IrOperand[] rhs = parseVectorOperand(parts.get(1).trim(), vt, ctx, false);
        VectorScalarizerPass.scalarizeCmp(dest, pred, isFloat, vt, lhs, rhs, flags, ctx.vecState, outInsts);
        return true;
    }

    private static boolean tryParseVectorCast(String dest, String rhs, ParseCtx ctx, List<IrInst> outInsts) {
        List<String> toks = tokenize(rhs);
        if (toks.size() < 5) {
            return false;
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
            return false;
        }
        VecType srcVt = VectorScalarizerPass.tryParseVecType(toks.get(idx));
        if (srcVt == null) {
            return false;
        }
        idx++;
        int toIdx = idx;
        while (toIdx < toks.size() && !toks.get(toIdx).equals("to")) {
            toIdx++;
        }
        if (toIdx + 1 >= toks.size() || toIdx == idx) {
            throw new IllegalArgumentException("Missing destination type in vector cast: " + rhs);
        }
        VecType dstVt = VectorScalarizerPass.tryParseVecType(toks.get(toIdx + 1));
        if (dstVt == null) {
            throw new IllegalArgumentException("Expected vector destination type in cast: " + rhs);
        }
        IrOperand[] val = parseVectorOperand(joinTokens(toks, idx, toIdx), srcVt, ctx, false);
        VectorScalarizerPass.scalarizeCast(dest, op, srcVt, val, dstVt, flags, ctx.vecState, outInsts);
        return true;
    }

    private static boolean tryParseVectorSelect(String dest, String rest, ParseCtx ctx, List<IrInst> outInsts) {
        List<String> parts = splitTopLevelCommas(rest);
        if (parts.size() != 3) {
            return false;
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
            return false;
        }
        VecType vt = VectorScalarizerPass.tryParseVecType(tToks.get(0));
        if (vt == null) {
            return false;
        }
        IrOperand[] condLanes;
        VecType condVt = VectorScalarizerPass.tryParseVecType(cToks.get(0));
        if (condVt != null) {
            if (condVt.lanes() != vt.lanes()) {
                throw new IllegalArgumentException("Vector select lane count mismatch: cond has "
                        + condVt.lanes() + " lanes, values have " + vt.lanes());
            }
            condLanes = parseVectorOperand(joinOperandTokens(cToks, 1), condVt, ctx, false);
        } else {
            IrOperand scalarCond = parseOperand(joinOperandTokens(cToks, Math.min(1, cToks.size() - 1)), IrType.I1, ctx);
            condLanes = VectorScalarizerPass.splatLanes(vt.lanes(), scalarCond);
        }
        IrOperand[] trueLanes = parseVectorOperand(joinOperandTokens(tToks, 1), vt, ctx, false);
        IrOperand[] falseLanes = parseVectorOperand(joinOperandTokens(fToks, 1), vt, ctx, false);
        VectorScalarizerPass.scalarizeSelect(dest, vt, condLanes, trueLanes, falseLanes, fmf, ctx.vecState, outInsts);
        return true;
    }

    private static boolean tryParseVectorCall(String dest, String rhs, ParseCtx ctx, List<IrInst> outInsts) {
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
            return false;
        }
        int atIdx = findOutsideQuotes(rest, '@');
        if (atIdx < 0) {
            return false;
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
            return false;
        }
        int closeParen = findMatchingParen(rest, openParen);
        if (closeParen < 0) {
            return false;
        }
        List<String> rawPrefix = tokenize(rest.substring(0, atIdx).trim());
        int fmf = FastMath.NONE;
        for (String t : rawPrefix) {
            fmf |= FastMath.parseBit(t);
        }
        List<String> prefixToks = new ArrayList<>();
        for (String t : filterAttrs(rawPrefix)) {
            if (!(t.startsWith("(") && t.endsWith(")"))) {
                prefixToks.add(t);
            }
        }
        if (prefixToks.isEmpty()) {
            return false;
        }
        String retTypeTok = prefixToks.get(prefixToks.size() - 1);
        String callee = unquoteIdentifier(rest.substring(atIdx + 1, openParen).trim());
        VecType retVt = VectorScalarizerPass.tryParseVecType(retTypeTok);
        boolean isReduce = VectorScalarizerPass.isReductionIntrinsic(callee);
        if (retVt == null && !isReduce) {
            return false;
        }
        String argsStr = rest.substring(openParen + 1, closeParen).trim();
        List<String> rawArgs = argsStr.isEmpty() ? List.of() : splitTopLevelCommas(argsStr);
        if (isReduce) {
            IrType retType = IrType.parse(retTypeTok);
            IrOperand startVal = null;
            IrOperand[] vecLanes = null;
            for (String rawArg : rawArgs) {
                List<String> toks = filterAttrs(tokenize(rawArg.trim()));
                if (toks.size() < 2) continue;
                VecType argVt = VectorScalarizerPass.tryParseVecType(toks.get(0));
                if (argVt != null) {
                    vecLanes = parseVectorOperand(joinOperandTokens(toks, 1), argVt, ctx, false);
                } else {
                    IrType aType = IrType.parse(toks.get(0));
                    startVal = parseOperand(joinOperandTokens(toks, 1), aType, ctx);
                }
            }
            if (vecLanes == null) {
                throw new IllegalArgumentException("Vector reduction missing vector operand: " + rhs);
            }
            VectorScalarizerPass.scalarizeReductionCall(dest, retType, callee, vecLanes, startVal, fmf, ctx.vecState, outInsts);
            return true;
        }
        List<IrOperand[]> argsPerParam = new ArrayList<>(rawArgs.size());
        for (String rawArg : rawArgs) {
            List<String> toks = filterAttrs(tokenize(rawArg.trim()));
            if (toks.size() < 2) continue;
            VecType argVt = VectorScalarizerPass.tryParseVecType(toks.get(0));
            if (argVt != null) {
                argsPerParam.add(parseVectorOperand(joinOperandTokens(toks, 1), argVt, ctx, false));
            } else {
                IrType aType = IrType.parse(toks.get(0));
                IrOperand scalar = parseOperand(joinOperandTokens(toks, 1), aType, ctx);
                argsPerParam.add(new IrOperand[]{scalar});
            }
        }
        VectorScalarizerPass.scalarizeElementwiseCall(dest, retVt, callee, argsPerParam, fmf, tailKind, ctx.vecState, outInsts);
        return true;
    }

    private static List<String> joinContinuationLines(List<String> lines) {
        List<String> out = new ArrayList<>(lines.size());
        StringBuilder cur = new StringBuilder();
        int parenDepth = 0;
        int bracketDepth = 0;
        int braceDepth = 0;
        boolean inQuotes = false;
        boolean inBlock = false;
        for (String rawLine : lines) {
            String line = stripComment(rawLine).trim();
            if (line.isEmpty()) continue;
            if (!inBlock) {
                cur.setLength(0);
                cur.append(line);
                inBlock = true;
                parenDepth = 0;
                bracketDepth = 0;
                braceDepth = 0;
                inQuotes = false;
            } else {
                cur.append(' ').append(line);
            }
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
                    else if (c == '{') braceDepth++;
                    else if (c == '}' && braceDepth > 0) braceDepth--;
                }
            }
            if (!inQuotes && parenDepth == 0 && bracketDepth == 0 && braceDepth == 0) {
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
        int braceDepth = 0;
        int angleDepth = 0;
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
                else if (c == '{') braceDepth++;
                else if (c == '}' && braceDepth > 0) braceDepth--;
                else if (c == '<') angleDepth++;
                else if (c == '>' && angleDepth > 0) angleDepth--;
                else if (c == ',' && parenDepth == 0 && bracketDepth == 0 && braceDepth == 0 && angleDepth == 0) {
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
            int braceDepth = 0;
            int angleDepth = 0;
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
                    else if (c == '{') braceDepth++;
                    else if (c == '}' && braceDepth > 0) braceDepth--;
                    else if (c == '<') angleDepth++;
                    else if (c == '>' && angleDepth > 0) angleDepth--;
                    else if (parenDepth == 0 && bracketDepth == 0 && braceDepth == 0 && angleDepth == 0 && Character.isWhitespace(c)) break;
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

    private static int findMatchingBracket(String s, int openIdx) {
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
                else if (c == '[') depth++;
                else if (c == ']') {
                    depth--;
                    if (depth == 0) return i;
                }
            }
        }
        return -1;
    }

    private static int findFunctionCloseBrace(String s, int initialDepth) {
        int depth = initialDepth;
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
                else if (c == '{') depth++;
                else if (c == '}') {
                    depth--;
                    if (depth == 0) return i;
                }
            }
        }
        return -1;
    }

    private static int updateBraceDepth(String s, int initialDepth) {
        int depth = initialDepth;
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
                else if (c == '{') depth++;
                else if (c == '}' && depth > 0) depth--;
            }
        }
        return depth;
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
        int braceDepth = 0;
        int angleDepth = 0;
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
                else if (c == '{') braceDepth++;
                else if (c == '}' && braceDepth > 0) braceDepth--;
                else if (c == '<') angleDepth++;
                else if (c == '>' && angleDepth > 0) angleDepth--;
                else if (c == ',' && parenDepth == 0 && bracketDepth == 0 && braceDepth == 0 && angleDepth == 0) {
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
                 "dead_on_free", "nooutline", "noipa", "nofreeobj", "inalloca", "inrange",
                 "convergent", "speculatable", "cold", "hot", "optnone", "optsize", "minsize",
                 "noduplicate", "nobuiltin", "strictfp",
                 "ccc", "fastcc", "coldcc", "tailcc", "swiftcc", "swifttailcc", "win64cc",
                 "x86_64_sysvcc", "x86_thiscallcc", "preserve_mostcc", "preserve_allcc",
                 "volatile", "atomic", "..." -> true;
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
                    || tok.startsWith("byref(")
                    || tok.startsWith("inalloca(")
                    || tok.startsWith("preallocated(")
                    || tok.startsWith("sret(")
                    || tok.startsWith("elementtype(")
                    || tok.startsWith("syncscope(")
                    || tok.startsWith("memory(")
                    || tok.startsWith("dead_on_return(")
                    || tok.startsWith("denormal_fpenv(");
        };
    }
}