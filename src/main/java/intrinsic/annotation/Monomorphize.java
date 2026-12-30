package intrinsic.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Rewrites hot virtual or interface calls into guarded direct calls for known receiver types.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Monomorphize {
    /**
     * The maximum number of receiver type checks to emit before falling back to the original call.
     */
    int maxBranches() default 6;
    /**
     * Whether resolved target methods should also be marked for inlining.
     */
    boolean forceInlineTargets() default true;
}
