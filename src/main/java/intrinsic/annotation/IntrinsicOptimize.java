package intrinsic.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a method or class for Intrinsic optimization.
 *
 * <p>When {@code value} is empty, Intrinsic lowers the Java bytecode to LLVM IR, optimizes it, and caches the compiled
 * {@code MethodHandle}. External C or LLVM IR resource binding via {@code value} is reserved and not currently
 * implemented.
 *
 * <p>Applied at the method level, only that method is optimized. Applied at the class level, all eligible
 * {@code static} methods in the class are lowered and optimized when registered with
 * {@code Intrinsic.optimize(lookup, MyClass.class)}.
 *
 * <p>Examples:
 * <pre>{@code
 * @IntrinsicOptimize
 * static void saxpy(float[] x, float[] y, float[] out, float a, int n) {
 *     for (int i = 0; i < n; i++) {
 *         out[i] = a * x[i] + y[i];
 *     }
 * }
 *
 * @IntrinsicOptimize
 * static final class Kernels {
 *     static float dot(float[] a, float[] b, int n) { ... }
 *     static void scale(float[] x, float a, int n) { ... }
 * }
 * }</pre>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface IntrinsicOptimize {
    /**
     * Optional external source reference reserved for future use.
     *
     * @return the external source reference, or an empty string when using bytecode lowering
     */
    String value() default "";
}
