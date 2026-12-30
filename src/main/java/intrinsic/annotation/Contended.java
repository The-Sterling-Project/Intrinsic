package intrinsic.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Requests cache-line padding to reduce false sharing on a field or on a whole type.
 * <p>
 * On non HotSpot JVMs where RestrictContended cannot be unlocked, ClassPatcher
 * falls back to injecting 128-byte synthetic long padding fields (best-effort, since
 * ordinary fields may still be reordered by the VM).
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.TYPE})
public @interface Contended {
    /**
     * An optional contention group name, fields with the same non-empty group name
     * are placed in the same padded block.
     */
    String value() default "";
}
