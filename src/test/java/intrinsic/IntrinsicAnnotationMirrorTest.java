package intrinsic;

import java.lang.annotation.Annotation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class IntrinsicAnnotationMirrorTest {
    @intrinsic.annotation.Contended("group")
    static final class Template {
        @intrinsic.annotation.Stable
        static int value = 41;

        @intrinsic.annotation.ForceInline
        static int addOne(int value) {
            return value + 1;
        }
    }

    @intrinsic.annotation.Contended
    static final class DefaultContended {
        @intrinsic.annotation.Stable
        static Object ref;
    }

    static final class NestedAnnotationTemplate {
        @intrinsic.annotation.Stable
        @Deprecated(forRemoval = false, since = "1.2")
        static int value = 7;

        @intrinsic.annotation.ForceInline
        static int get() { return value; }
    }

    @Test
    void mirrorsAreRewrittenToJdkAnnotations() throws Throwable {
        MethodHandles.Lookup lookup = Intrinsic.defineInJavaBase(Template.class);
        assertNotNull(lookup);
        Class<?> hidden = lookup.lookupClass();

        @SuppressWarnings("unchecked")
        Class<? extends Annotation> contended = (Class<? extends Annotation>) Class.forName("jdk.internal.vm.annotation.Contended");
        Annotation classAnn = hidden.getAnnotation(contended);
        assertNotNull(classAnn);
        Method value = classAnn.annotationType().getMethod("value");
        assertEquals("group", value.invoke(classAnn));

        @SuppressWarnings("unchecked")
        Class<? extends Annotation> stable = (Class<? extends Annotation>) Class.forName("jdk.internal.vm.annotation.Stable");
        Field f = hidden.getDeclaredField("value");
        assertNotNull(f.getAnnotation(stable));

        @SuppressWarnings("unchecked")
        Class<? extends Annotation> forceInline = (Class<? extends Annotation>) Class.forName("jdk.internal.vm.annotation.ForceInline");
        Method m = hidden.getDeclaredMethod("addOne", int.class);
        assertNotNull(m.getAnnotation(forceInline));

        MethodHandle mh = lookup.findStatic(hidden, "addOne", MethodType.methodType(int.class, int.class));
        assertEquals(42, (int) mh.invokeExact(41));
    }

    @Test
    void contendedDefaultValueAndStableObjectMirror() throws Throwable {
        MethodHandles.Lookup lookup = Intrinsic.defineInJavaBase(DefaultContended.class);
        assertNotNull(lookup);
        Class<?> hidden = lookup.lookupClass();

        @SuppressWarnings("unchecked")
        Class<? extends Annotation> contended = (Class<? extends Annotation>) Class.forName("jdk.internal.vm.annotation.Contended");
        Annotation classAnn = hidden.getAnnotation(contended);
        assertNotNull(classAnn);
        Method value = classAnn.annotationType().getMethod("value");
        assertEquals("", value.invoke(classAnn));

        @SuppressWarnings("unchecked")
        Class<? extends Annotation> stable = (Class<? extends Annotation>) Class.forName("jdk.internal.vm.annotation.Stable");
        Field f = hidden.getDeclaredField("ref");
        assertNotNull(f.getAnnotation(stable));
    }

    @Test
    void unrelatedAnnotationsAndElementsArePreserved() throws Throwable {
        MethodHandles.Lookup lookup = Intrinsic.defineInJavaBase(NestedAnnotationTemplate.class);
        assertNotNull(lookup);
        Class<?> hidden = lookup.lookupClass();

        Field f = hidden.getDeclaredField("value");
        Deprecated dep = f.getAnnotation(Deprecated.class);
        assertNotNull(dep);
        assertEquals("1.2", dep.since());
        assertFalse(dep.forRemoval());
        @SuppressWarnings("unchecked")
        Class<? extends Annotation> stable = (Class<? extends Annotation>) Class.forName("jdk.internal.vm.annotation.Stable");
        assertNotNull(f.getAnnotation(stable));

        Method m = hidden.getDeclaredMethod("get");
        @SuppressWarnings("unchecked")
        Class<? extends Annotation> forceInline = (Class<? extends Annotation>) Class.forName("jdk.internal.vm.annotation.ForceInline");
        assertNotNull(m.getAnnotation(forceInline));
    }

    @Test
    void loadPrivilegedRewritesMirrors() throws Throwable {
        Class<?> hidden = Intrinsic.loadPrivileged(Template.class);
        assertNotNull(hidden);

        @SuppressWarnings("unchecked")
        Class<? extends Annotation> contended = (Class<? extends Annotation>) Class.forName("jdk.internal.vm.annotation.Contended");
        assertNotNull(hidden.getAnnotation(contended));

        @SuppressWarnings("unchecked")
        Class<? extends Annotation> stable = (Class<? extends Annotation>) Class.forName("jdk.internal.vm.annotation.Stable");
        assertNotNull(hidden.getDeclaredField("value").getAnnotation(stable));

        @SuppressWarnings("unchecked")
        Class<? extends Annotation> forceInline = (Class<? extends Annotation>) Class.forName("jdk.internal.vm.annotation.ForceInline");
        assertNotNull(hidden.getDeclaredMethod("addOne", int.class).getAnnotation(forceInline));
    }
}
