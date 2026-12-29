// Thin JNI shim between libptts_ffi.a (Phonon by Gradium) and com.spizganed.mtty.platform.PhononNative.
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "ptts.h"

/* 3 threads on the big cores make about twice the speed of one here; the default is one for each core, and that is slower. */
#define THREADS "3"

static void throw_err(JNIEnv *e, const char *msg) {
    if ((*e)->ExceptionCheck(e)) return;
    jclass cls = (*e)->FindClass(e, "java/lang/RuntimeException");
    if (cls) (*e)->ThrowNew(e, cls, msg && msg[0] ? msg : "Phonon failed");
}

/* A Java string as real UTF-8: GetStringUTFChars has a form of its own for emoji, and Rust refuses it. */
static char *utf8(JNIEnv *e, jstring s) {
    jclass cls = (*e)->GetObjectClass(e, s);
    jmethodID get = (*e)->GetMethodID(e, cls, "getBytes", "(Ljava/lang/String;)[B");
    jstring name = (*e)->NewStringUTF(e, "UTF-8");
    jbyteArray b = name ? (jbyteArray)(*e)->CallObjectMethod(e, s, get, name) : NULL;
    if (!b) return NULL;
    jsize n = (*e)->GetArrayLength(e, b);
    char *out = malloc((size_t)n + 1);
    if (out) { (*e)->GetByteArrayRegion(e, b, 0, n, (jbyte *)out); out[n] = 0; }
    (*e)->DeleteLocalRef(e, b); (*e)->DeleteLocalRef(e, name); (*e)->DeleteLocalRef(e, cls);
    return out;
}

JNIEXPORT jlong JNICALL Java_com_spizganed_mtty_platform_PhononNative_load(JNIEnv *e, jclass c, jstring jDir, jstring jLang) {
    (void)c;
    setenv("RAYON_NUM_THREADS", THREADS, 1);
    char *dir = utf8(e, jDir), *lang = utf8(e, jLang);
    PttsHandle *h = dir && lang ? ptts_new(dir, PTTS_UNIT_CPU, lang) : NULL;
    free(dir); free(lang);
    if (!h) throw_err(e, ptts_last_error(NULL));
    return (jlong)(uintptr_t)h;
}

JNIEXPORT void JNICALL Java_com_spizganed_mtty_platform_PhononNative_voice(JNIEnv *e, jclass c, jlong ptr, jstring jName, jstring jPath) {
    (void)c;
    PttsHandle *h = (PttsHandle *)(uintptr_t)ptr;
    char *name = utf8(e, jName), *path = utf8(e, jPath);
    if (!name || !path || !ptts_add_voice(h, name, path) || !ptts_set_voice(h, name)) throw_err(e, ptts_last_error(h));
    free(name); free(path);
}

typedef struct { JNIEnv *e; jobject out; jmethodID on; jshortArray buf; jsize size; } Sink;

static bool on_frame(const float *pcm, size_t n, void *user) {
    Sink *s = user;
    JNIEnv *e = s->e;
    while (n > 0) {
        jsize take = n > (size_t)s->size ? s->size : (jsize)n;
        jshort *p = (*e)->GetPrimitiveArrayCritical(e, s->buf, NULL);
        if (!p) return false;
        for (jsize i = 0; i < take; i++) {
            float v = pcm[i] * 32767.0f;
            p[i] = (jshort)(v > 32767.0f ? 32767.0f : v < -32768.0f ? -32768.0f : v);
        }
        (*e)->ReleasePrimitiveArrayCritical(e, s->buf, p, 0);
        jboolean go = (*e)->CallBooleanMethod(e, s->out, s->on, s->buf, take);
        if ((*e)->ExceptionCheck(e) || !go) return false;
        pcm += take; n -= (size_t)take;
    }
    return true;
}

/* Calls out.on(buf, n) for each piece of sound, on this thread, until it says false. */
JNIEXPORT void JNICALL Java_com_spizganed_mtty_platform_PhononNative_speak(JNIEnv *e, jclass c, jlong ptr, jstring jText, jshortArray buf, jobject out) {
    (void)c;
    PttsHandle *h = (PttsHandle *)(uintptr_t)ptr;
    jclass cls = (*e)->GetObjectClass(e, out);
    Sink s = { e, out, (*e)->GetMethodID(e, cls, "on", "([SI)Z"), buf, (*e)->GetArrayLength(e, buf) };
    if (!s.on) return;
    char *text = utf8(e, jText);
    PttsResult r;
    if (!text || !ptts_speak(h, text, on_frame, &s, &r)) throw_err(e, ptts_last_error(h));
    free(text);
}

JNIEXPORT void JNICALL Java_com_spizganed_mtty_platform_PhononNative_free(JNIEnv *e, jclass c, jlong ptr) {
    (void)e; (void)c;
    ptts_free((PttsHandle *)(uintptr_t)ptr);
}
