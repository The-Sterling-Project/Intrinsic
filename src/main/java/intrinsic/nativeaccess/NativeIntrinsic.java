package intrinsic.nativeaccess;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Binds a Java method to a native implementation or to native code compiled from an inline source.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface NativeIntrinsic {
    /**
     * The native library name or path to load when binding an existing symbol.
     */
    String library() default "";

    /**
     * The native symbol name. When empty, the Java method name is used.
     */
    String symbol() default "";

    /**
     * Whether the downcall should use the critical calling convention when possible.
     */
    boolean critical() default true;

    /**
     * Whether a critical call may access heap memory.
     */
    boolean allowHeapAccess() default true;

    /**
     * An optional Java fallback method name to call when native binding is unavailable.
     */
    String fallback() default "";

    /**
     * Inline C source to compile and bind.
     */
    String c() default "";

    /**
     * Inline C++ source to compile and bind.
     */
    String cpp() default "";

    /**
     * A source file to compile and bind instead of inline source.
     */
    String file() default "";

    /**
     * Extra compiler flags passed to the native toolchain.
     */
    String[] flags() default {};
}
