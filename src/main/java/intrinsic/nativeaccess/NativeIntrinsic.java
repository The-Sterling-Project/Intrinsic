package intrinsic.nativeaccess;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface NativeIntrinsic {
    /** Library name or path , empty means default/process lookup. */
    String library() default "";

    /** Exported native symbol name. */
    String symbol();

    /** Use Linker.Option.critical(...). */
    boolean critical() default true;

    /** Allow heap segments for critical downcalls. Requires critical=true. */
    boolean allowHeapAccess() default true;

    /** Optional static fallback method name on the same class (same signature). */
    String fallback() default "";
}
