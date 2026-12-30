package intrinsic.llvm;

import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

/**
 * Build-time precompiler that turns C kernel sources into LLVM IR resources.
 */
public final class KernelPrecompiler {

    private KernelPrecompiler() {
    }

    public static void precompileDirectory(Path sourceDir, Path outputDir, String... extraFlags) {
        precompileDirectory(sourceDir, outputDir, System.out, extraFlags);
    }

    public static void precompileDirectory(Path sourceDir, Path outputDir, PrintStream reportOut, String... extraFlags) {
        if (sourceDir == null || outputDir == null) {
            throw new IllegalArgumentException("sourceDir and outputDir must not be null");
        }
        if (!Files.isDirectory(sourceDir)) {
            throw new IllegalArgumentException("sourceDir does not exist or is not a directory: " + sourceDir);
        }
        if (!LlvmToBytecodeCompiler.isClangAvailable()) {
            throw new IllegalStateException("clang is required to precompile kernels but was not found on PATH");
        }

        List<Path> sources;
        try (Stream<Path> stream = Files.walk(sourceDir)) {
            sources = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".c"))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to scan source directory: " + sourceDir, e);
        }

        for (Path source : sources) {
            Path relative = sourceDir.relativize(source);
            String fileName = relative.getFileName().toString();
            String llName = fileName.substring(0, fileName.length() - 2) + ".ll";
            Path out = outputDir.resolve(relative).resolveSibling(llName);
            compileOne(source, out, extraFlags);
            reportVectorization(out, reportOut);
        }
    }

    private static void reportVectorization(Path llFile, PrintStream reportOut) {
        if (reportOut == null) {
            return;
        }
        try {
            String ir = Files.readString(llFile, StandardCharsets.UTF_8);
            LlvmIr.IrModule mod = LlvmIrParser.parse(ir);
            mod = intrinsic.llvm.pass.InlinerPass.inlineModule(mod);
            for (LlvmIr.IrFunction fn : mod.functions()) {
                if (fn.blocks().isEmpty()) {
                    continue;
                }
                try {
                    LlvmIr.IrFunction optimized = LlvmIrOptimizer.optimize(fn);
                    HyperLane.Result result = HyperLane.tryVectorize(optimized);
                    HyperLane.Report report = result.report();
                    if (report.vectorized()) {
                        reportOut.println("[SIMD: " + report.pattern() + "] " + fn.name());
                    } else {
                        String hint = report.hint();
                        String msg = "[SCALAR] " + fn.name() + " - " + report.reason();
                        if (hint != null && !hint.isEmpty()) {
                            msg += " (" + hint + ")";
                        }
                        reportOut.println(msg);
                    }
                } catch (Throwable t) {
                    reportOut.println("[SCALAR] " + fn.name() + " - diagnostic failed (" + t + ")");
                }
            }
        } catch (Throwable t) {
            // Diagnostic summary must never fail precompilation
        }
    }

    private static void compileOne(Path source, Path out, String[] extraFlags) {
        try {
            Path parent = out.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }

            List<String> cmd = new ArrayList<>();
            cmd.add("clang");
            cmd.add("-O3");
            cmd.add("-fno-discard-value-names");
            cmd.add("-fno-unroll-loops");
            cmd.add("-fno-vectorize");
            cmd.add("-fno-slp-vectorize");
            cmd.add("-fno-math-errno");
            cmd.add("-fno-trapping-math");
            if (File.separatorChar == '\\') {
                cmd.add("-ffreestanding");
                cmd.add("-fno-builtin");
            }
            cmd.add("-fno-builtin-memcpy");
            cmd.add("-fno-builtin-memset");
            cmd.add("-fno-builtin-memmove");
            if (extraFlags != null) {
                Collections.addAll(cmd, extraFlags);
            }
            cmd.add("-S");
            cmd.add("-emit-llvm");
            cmd.add(source.toAbsolutePath().toString());
            cmd.add("-o");
            cmd.add(out.toAbsolutePath().toString());

            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int exit = p.waitFor();
            if (exit != 0) {
                throw new IllegalStateException("clang failed (exit " + exit + ") for " + source + ":\n" + output);
            }
        } catch (IllegalStateException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("Failed to precompile kernel " + source + " to " + out, t);
        }
    }

    public static void main(String[] args) {
        if (args == null || args.length < 2) {
            throw new IllegalArgumentException("Usage: KernelPrecompiler <sourceDir> <outputDir> [extraFlags...]");
        }
        Path sourceDir = Path.of(args[0]);
        Path outputDir = Path.of(args[1]);
        String[] extraFlags = new String[Math.max(0, args.length - 2)];
        if (extraFlags.length > 0) {
            System.arraycopy(args, 2, extraFlags, 0, extraFlags.length);
        }
        precompileDirectory(sourceDir, outputDir, extraFlags);
    }
}
