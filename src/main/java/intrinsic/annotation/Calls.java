package intrinsic.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Describes likely receiver targets for a call made by the annotated method.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@Repeatable(CallsList.class)
public @interface Calls {
    /**
     * The declared owner of the invoked method.
     */
    Class<?> owner();
    /**
     * The invoked method name. Leave empty to match by owner and descriptor context.
     */
    String method() default "";
    /**
     * Concrete receiver types to prefer when building guarded fast paths.
     */
    Class<?>[] targets();
}
