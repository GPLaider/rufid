#include <stdint.h>
#include <string.h>
#include <jni.h>

/*
 * Compare bounded byte slices only. No Android USB or storage APIs.
 * -1 is an exact match. Any invalid input or inconsistent result is -2
 * and must cause an exception in Kotlin. Never perform I/O, block or log
 * in the critical regions. The only nested JNI call is a second array pin.
 */
static jint first(const uint8_t *a, const uint8_t *b, jint length) {
    if (memcmp(a,b,(size_t)length)==0) return -1;
    jint p = 0;
    while (length - p >= 4096 && memcmp(a+p,b+p,4096)==0) p += 4096;
    while (p < length && a[p] == b[p]) ++p;
    return p == length ? -2 : p;
}

JNIEXPORT jint JNICALL Java_io_github_gplaider_libusboid_NativeReadback_direct(
    JNIEnv *env, jobject self, jbyteArray a, jint x, jobject b, jint y, jint n) {
    (void)self;
    if (!a || !b || x < 0 || y < 0 || n < 0 || n > 8388608 ||
        (*env)->GetArrayLength(env,a)-x < n || (*env)->GetDirectBufferCapacity(env,b)-y < n) return -2;
    if (n == 0) return -1;
    const uint8_t *right = (*env)->GetDirectBufferAddress(env,b);
    if (!right) return -2;
    const uint8_t *left = (*env)->GetPrimitiveArrayCritical(env,a,NULL);
    if (!left) return -2;
    jint result = first(left+x, right+y, n);
    (*env)->ReleasePrimitiveArrayCritical(env,a,(void*)left,JNI_ABORT);
    return result;
}

JNIEXPORT jint JNICALL Java_io_github_gplaider_libusboid_NativeReadback_arrays(
    JNIEnv *env, jobject self, jbyteArray a, jint x, jbyteArray b, jint y, jint n) {
    (void)self;
    if (!a || !b || x < 0 || y < 0 || n < 0 || n > 8388608 ||
        (*env)->GetArrayLength(env,a)-x < n || (*env)->GetArrayLength(env,b)-y < n) return -2;
    if (n == 0) return -1;
    int same = (*env)->IsSameObject(env,a,b);
    const uint8_t *left = (*env)->GetPrimitiveArrayCritical(env,a,NULL);
    if (!left) return -2;
    const uint8_t *right = same ? left : (*env)->GetPrimitiveArrayCritical(env,b,NULL);
    jint result = -2;
    if (right) {
        result = first(left+x,right+y,n);
        if (!same) (*env)->ReleasePrimitiveArrayCritical(env,b,(void*)right,JNI_ABORT);
    }
    (*env)->ReleasePrimitiveArrayCritical(env,a,(void*)left,JNI_ABORT);
    return result;
}
