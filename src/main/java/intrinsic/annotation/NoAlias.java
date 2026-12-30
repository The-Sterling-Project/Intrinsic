package intrinsic.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Promises that a primitive-array or off-heap pointer parameter does not alias any other array or pointer argument.
 *
 * <p>When present, Intrinsic's bytecode-to-LLVM lowering marks the parameter as {@code noalias} (equivalent to C
 * {@code restrict}) and skips the runtime overlap guard for vectorized loops. When omitted, Intrinsic keeps
 * {@code noalias} disabled and emits a runtime alias check to preserve correctness.
 *
 * <p>Example:
 * <pre>{@code
 * @IntrinsicOptimize
 * static void saxpy(@NoAlias float[] x, @NoAlias float[] y, @NoAlias float[] out, float a, int n) {
 *     for (int i = 0; i < n; i++) {
 *         out[i] = a * x[i] + y[i];
 *     }
 * }
 * }</pre>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface NoAlias {
}
