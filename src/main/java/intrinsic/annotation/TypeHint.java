package intrinsic.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Provides concrete runtime types that a parameter or call site is expected to see.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.PARAMETER, ElementType.METHOD})
public @interface TypeHint {
    /**
     * The expected concrete types, in the order they should be considered.
     */
    Class<?>[] value();
}
