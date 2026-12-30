package intrinsic.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Permits floating-point reassociation for the annotated method or for all static methods in an annotated class.
 *
 * <p>When present, Intrinsic's bytecode-to-LLVM lowering attaches fast-math flags ({@code reassoc}, {@code nnan},
 * {@code nsz}) to floating-point {@code fadd}, {@code fsub}, {@code fmul}, {@code fdiv}, and {@code @llvm.fma.*}
 * operations. This allows horizontal reductions such as {@code sum += a[i]} and dot products to be vectorized across
 * SIMD lanes.
 *
 * <p>Example:
 * <pre>{@code
 * @IntrinsicOptimize
 * @FastMath
 * static float dot(float[] a, float[] b, int n) {
 *     float sum = 0.0f;
 *     for (int i = 0; i < n; i++) {
 *         sum += a[i] * b[i];
 *     }
 *     return sum;
 * }
 * }</pre>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface FastMath {
}
