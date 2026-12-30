package intrinsic.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Replaces local object allocations with plain values when the object never escapes the method.
 *
 * <p>When the pass can prove an allocation stays local, it stores each field in its own slot and removes
 * the allocation. This can also clean up merge points and nested temporary objects.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ScalarReplace {
    /**
     * Limits replacement to these types. When empty, any provably non escaping local allocation may be promoted.
     */
    Class<?>[] types() default {};

    /**
     * The maximum number of passes to run when one replacement exposes another nested allocation.
     */
    int maxIterations() default 4;
}
