#include <jni.h>

JNIEXPORT jobject JNICALL Java_intrinsic_NativeBootstrap_getImplLookup(JNIEnv *env, jclass cls) {
    jclass lookupClass;
    jfieldID fid;
    jobject value;

    (void)cls;

    lookupClass = (*env)->FindClass(env, "java/lang/invoke/MethodHandles$Lookup");
    if (lookupClass == NULL || (*env)->ExceptionCheck(env)) {
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
        }
        return NULL;
    }

    fid = (*env)->GetStaticFieldID(env, lookupClass, "IMPL_LOOKUP", "Ljava/lang/invoke/MethodHandles$Lookup;");
    if (fid == NULL || (*env)->ExceptionCheck(env)) {
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
        }
        return NULL;
    }

    value = (*env)->GetStaticObjectField(env, lookupClass, fid);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return NULL;
    }

    return value;
}
