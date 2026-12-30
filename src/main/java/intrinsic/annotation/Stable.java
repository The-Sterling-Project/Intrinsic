package intrinsic.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a field as stable so its non-null or non-zero value can be treated as a constant
 * after initialization.
 * <p>
 * Use with {@code Intrinsic.optimize(Class<?>)} (or package optimization) on ordinary classes
 * to apply this annotation at runtime.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface Stable {
}
