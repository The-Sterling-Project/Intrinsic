/*
 * Copyright (C) 2026 ExodusCoder9
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License version 3
 * as published by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 */
package intrinsic.llvm;

import intrinsic.Intrinsic;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditFixes7RegressionTest {

    private static boolean invokeIsLoaded(ClassLoader loader, String className) throws Exception {
        Method m = Intrinsic.class.getDeclaredMethod("isLoaded", ClassLoader.class, String.class);
        m.setAccessible(true);
        return (boolean) m.invoke(null, loader, className);
    }

    private static boolean invokeAllLoaded(ClassLoader loader, String[] classNames) throws Exception {
        Method m = Intrinsic.class.getDeclaredMethod("allLoaded", ClassLoader.class, String[].class);
        m.setAccessible(true);
        return (boolean) m.invoke(null, loader, (Object) classNames);
    }

    private static Class<?> invokeDefineOrResolveBootstrapClass(ClassLoader loader, String className, String resource) throws Exception {
        Method m = Intrinsic.class.getDeclaredMethod("defineOrResolveBootstrapClass", ClassLoader.class, String.class, String.class);
        m.setAccessible(true);
        return (Class<?>) m.invoke(null, loader, className, resource);
    }

    @Test
    void allLoadedRequiresEveryClass() throws Exception {
        ClassLoader selfLoader = Intrinsic.class.getClassLoader();
        String loaded = Intrinsic.class.getName();
        String alsoLoaded = AuditFixes7RegressionTest.class.getName();
        String missing = "intrinsic.does.not.ExistForAudit7";

        assertTrue(invokeIsLoaded(selfLoader, loaded));
        assertFalse(invokeIsLoaded(selfLoader, missing));

        assertTrue(invokeAllLoaded(selfLoader, new String[]{loaded, alsoLoaded}));
        assertFalse(invokeAllLoaded(selfLoader, new String[]{loaded, missing}));
        assertFalse(invokeAllLoaded(selfLoader, new String[]{missing, loaded}));
    }

    @Test
    void partialPreloadResolvesExistingClassWithoutDuplicateDefinition() throws Exception {
        ClassLoader selfLoader = Intrinsic.class.getClassLoader();
        String className = Intrinsic.class.getName();
        // Resource is intentionally unused when the class is already loaded
        Class<?> resolved = invokeDefineOrResolveBootstrapClass(selfLoader, className, "/no/such/resource.class");
        assertSame(Intrinsic.class, resolved);
    }

    @Test
    void bootstrapUnsafePopulatesModuleWhenUnsafeAlreadyLoaded() throws Exception {
        Field f = Intrinsic.class.getDeclaredField("bootstrapUnsafeModule");
        f.setAccessible(true);
        Module original = (Module) f.get(null);
        try {
            f.set(null, null);
            Intrinsic.bootstrapUnsafe();
            Module populated = (Module) f.get(null);
            assertNotNull(populated, "bootstrapUnsafe should populate module when Unsafe is already loaded");

            Class<?> unsafeClass = Class.forName("intrinsic.internal.misc.Unsafe", false, Intrinsic.class.getClassLoader());
            assertEquals(unsafeClass.getModule(), populated);
        } finally {
            if (original != null) {
                f.set(null, original);
            }
        }
    }
}
