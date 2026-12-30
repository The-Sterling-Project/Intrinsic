package intrinsic.llvm;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LlvmExplainAndPrecompilerReportTest {

    private static final String VECTOR_ADD_IR = """
            define void @add_f32(ptr %a, ptr %b, ptr %out, i32 %n) {
            entry:
              %cmp = icmp sgt i32 %n, 0
              br i1 %cmp, label %loop, label %exit
            loop:
              %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
              %i64 = sext i32 %i to i64
              %pa = getelementptr float, ptr %a, i64 %i64
              %pb = getelementptr float, ptr %b, i64 %i64
              %po = getelementptr float, ptr %out, i64 %i64
              %va = load float, ptr %pa, align 4
              %vb = load float, ptr %pb, align 4
              %sum = fadd float %va, %vb
              store float %sum, ptr %po, align 4
              %i.next = add i32 %i, 1
              %cond = icmp slt i32 %i.next, %n
              br i1 %cond, label %loop, label %exit
            exit:
              ret void
            }
            """;

    private static final String STRICT_SUM_IR = """
            define float @sum_f32(ptr %a, i32 %n) {
            entry:
              %cmp = icmp sgt i32 %n, 0
              br i1 %cmp, label %loop, label %exit
            loop:
              %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
              %acc = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
              %i64 = sext i32 %i to i64
              %ptr = getelementptr float, ptr %a, i64 %i64
              %val = load float, ptr %ptr, align 4
              %acc.next = fadd float %acc, %val
              %i.next = add i32 %i, 1
              %cond = icmp slt i32 %i.next, %n
              br i1 %cond, label %loop, label %exit
            exit:
              %result = phi float [ 0.0, %entry ], [ %acc.next, %loop ]
              ret float %result
            }
            """;

    @Test
    void explainIrReportsVectorizedAndScalarHints() {
        HyperLane.Report before = LlvmToBytecodeCompiler.lastHyperLaneReport();

        String vectorized = LlvmToBytecodeCompiler.explainIr(VECTOR_ADD_IR, "add_f32");
        assertTrue(vectorized.contains("VECTORIZED"), vectorized);
        assertTrue(vectorized.contains("add_f32"), vectorized);
        assertTrue(vectorized.contains("pattern:"), vectorized);

        String resourceReport = LlvmToBytecodeCompiler.explainIrResource(
                LlvmExplainAndPrecompilerReportTest.class,
                "/intrinsic/llvm/add_f32.ll",
                "add_f32");
        assertTrue(resourceReport.contains("VECTORIZED"), resourceReport);
        assertTrue(resourceReport.contains("add_f32"), resourceReport);

        String scalar = LlvmToBytecodeCompiler.explainIr(STRICT_SUM_IR, "sum_f32");
        assertTrue(scalar.contains("SCALAR"), scalar);
        assertTrue(scalar.contains("-fassociative-math"), scalar);

        String missingFn = LlvmToBytecodeCompiler.explainIr(VECTOR_ADD_IR, "nope");
        assertTrue(missingFn.contains("not found"), missingFn);
        assertTrue(missingFn.contains("add_f32"), missingFn);

        String missingResource = LlvmToBytecodeCompiler.explainIrResource(
                LlvmExplainAndPrecompilerReportTest.class,
                "/nope.ll",
                "add_f32");
        assertTrue(missingResource.contains("missing LLVM IR resource"), missingResource);

        assertSame(before, LlvmToBytecodeCompiler.lastHyperLaneReport(), "explainIr should preserve lastHyperLaneReport");
    }

    @Test
    void kernelPrecompilerWritesVectorizationReport(@TempDir Path tempDir) throws Exception {
        Assumptions.assumeTrue(LlvmToBytecodeCompiler.isClangAvailable(), "clang not available");

        Path srcDir = tempDir.resolve("src");
        Path outDir = tempDir.resolve("out");
        Files.createDirectories(srcDir);
        Files.writeString(srcDir.resolve("add.c"), """
                void add_f32(float* a, float* b, float* out, int n) {
                    for (int i = 0; i < n; i++) {
                        out[i] = a[i] + b[i];
                    }
                }
                """);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos, true, StandardCharsets.UTF_8);
        KernelPrecompiler.precompileDirectory(srcDir, outDir, ps);

        String report = baos.toString(StandardCharsets.UTF_8);
        assertTrue(report.contains("add_f32"), report);
        assertTrue(report.contains("[SIMD:") || report.contains("[SCALAR]"), report);
        assertTrue(Files.exists(outDir.resolve("add.ll")));
    }
}
