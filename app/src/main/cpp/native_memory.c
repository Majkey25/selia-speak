#include <jni.h>
#include <malloc.h>

// Freed model weights stay mapped in the C allocator until it is asked to return them.
JNIEXPORT void JNICALL Java_cz_localvoice_app_NativeMemory_purge(JNIEnv *jni, jobject self) {
    (void)jni;
    (void)self;
    mallopt(M_PURGE, 0);
}
