package intrinsic.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a method as a candidate for Intrinsic's JVM intrinsic and metadata hooks.
 */
@Target({ElementType.METHOD, ElementType.CONSTRUCTOR})
@Retention(RetentionPolicy.RUNTIME)
public @interface IntrinsicCandidate {
    /**
     * An optional symbolic name for the intrinsic.
     */
    String value() default "";
}
