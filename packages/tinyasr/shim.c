// Thin JNI shim between libtinyasr.a (tinyasr + tinylid) and com.spizganed.mtty.platform.TinyAsrNative.
#define _GNU_SOURCE
#include <jni.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "tinyasr.h"
#include "tinylid.h"

static jstring utf8_to_jstring(JNIEnv *e, const char *s) {
    if (!s || !s[0]) return NULL;
    size_t len = strlen(s);
    jbyteArray arr = (*e)->NewByteArray(e, (jsize)len);
    if (!arr) return NULL;
    (*e)->SetByteArrayRegion(e, arr, 0, (jsize)len, (const jbyte *)s);
    jclass cls = (*e)->FindClass(e, "java/lang/String");
    jmethodID ctor = (*e)->GetMethodID(e, cls, "<init>", "([BLjava/lang/String;)V");
    jstring utf8 = (*e)->NewStringUTF(e, "UTF-8");
    jstring out = (jstring)(*e)->NewObject(e, cls, ctor, arr, utf8);
    (*e)->DeleteLocalRef(e, arr);
    (*e)->DeleteLocalRef(e, utf8);
    (*e)->DeleteLocalRef(e, cls);
    return out;
}

static void throw_err(JNIEnv *e, const char *msg) {
    jclass cls = (*e)->FindClass(e, "java/lang/RuntimeException");
    if (cls) {
        (*e)->ThrowNew(e, cls, msg && msg[0] ? msg : "tinyasr error");
        (*e)->DeleteLocalRef(e, cls);
    }
}

static int count_big_cores(int pin) {
    int cap[CPU_SETSIZE], n = 0, low = 0, high = 0, big = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (!f) break;
        if (fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        fclose(f);
        if (!n || cap[n] < low) low = cap[n];
        if (cap[n] > high) high = cap[n];
    }
    /* Each thread gets an equal part of the work, so the slowest core sets the pace: take the cores where (their number) x (the
     * slowest of them) is the highest. A chip with one prime core then gives its middle cores too, not one thread. Never the slowest group: the app and the system run there. */
    int least = 0; long best = 0;
    for (int i = 0; i < n; i++) {
        long k = 0;
        for (int j = 0; j < n; j++) k += cap[j] >= cap[i];
        if (k * cap[i] > best && (cap[i] > low || low == high)) { best = k * cap[i]; least = cap[i]; }
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++) {
        if (least > 0 && cap[i] >= least) {
            CPU_SET(i, &set);
            big++;
        }
    }
    if (pin && big > 0) sched_setaffinity(0, sizeof set, &set);
    return big;
}

static uint8_t *read_file(const char *path, size_t *out_len) {
    FILE *f = fopen(path, "rb");
    if (!f) return NULL;
    if (fseek(f, 0, SEEK_END) != 0) { fclose(f); return NULL; }
    long sz = ftell(f);
    if (sz <= 0) { fclose(f); return NULL; }
    fseek(f, 0, SEEK_SET);
    uint8_t *buf = (uint8_t *)malloc((size_t)sz);
    if (!buf) { fclose(f); return NULL; }
    size_t got = fread(buf, 1, (size_t)sz, f);
    fclose(f);
    if (got != (size_t)sz) { free(buf); return NULL; }
    *out_len = got;
    return buf;
}

JNIEXPORT jint JNICALL Java_com_spizganed_mtty_platform_TinyAsrNative_pinBigCores(JNIEnv *e, jclass c) {
    (void)e; (void)c;
    return (jint)count_big_cores(1);
}

JNIEXPORT jlong JNICALL Java_com_spizganed_mtty_platform_TinyAsrNative_loadModel(
    JNIEnv *e, jclass c, jstring jAsr, jstring jVad
) {
    (void)c;
    const char *asr = (*e)->GetStringUTFChars(e, jAsr, NULL);
    const char *vad = (*e)->GetStringUTFChars(e, jVad, NULL);
    char err[512] = "";
    tinyasr_models *m = tinyasr_load_file(asr, vad, err, sizeof err);
    (*e)->ReleaseStringUTFChars(e, jAsr, asr);
    (*e)->ReleaseStringUTFChars(e, jVad, vad);
    if (!m) { throw_err(e, err); return 0; }
    int big = count_big_cores(0);
    tinyasr_set_threads(m, (uint32_t)(big > 0 ? big : 2));
    return (jlong)(uintptr_t)m;
}

JNIEXPORT void JNICALL Java_com_spizganed_mtty_platform_TinyAsrNative_freeModel(JNIEnv *e, jclass c, jlong ptr) {
    (void)e; (void)c;
    tinyasr_free((tinyasr_models *)(uintptr_t)ptr);
}

JNIEXPORT jlong JNICALL Java_com_spizganed_mtty_platform_TinyAsrNative_sessionNew(
    JNIEnv *e, jclass c, jlong modelPtr, jstring jLang, jstring jHints
) {
    (void)c;
    const char *lang = (*e)->GetStringUTFChars(e, jLang, NULL);
    char err[512] = "";
    /* low_cpu=1: greedy (beam 1) for mid-sentence refreshes, full beam 4 on sentence-end and finish. */
    tinyasr_session *s = tinyasr_session_new((const tinyasr_models *)(uintptr_t)modelPtr, lang, NULL, 0, 1, err, sizeof err);
    (*e)->ReleaseStringUTFChars(e, jLang, lang);
    if (!s) { throw_err(e, err); return 0; }
    const char *hints = (*e)->GetStringUTFChars(e, jHints, NULL);
    if (hints) {
        tinyasr_session_set_context(s, hints, NULL, NULL, 0);
        (*e)->ReleaseStringUTFChars(e, jHints, hints);
    }
    return (jlong)(uintptr_t)s;
}

JNIEXPORT jstring JNICALL Java_com_spizganed_mtty_platform_TinyAsrNative_sessionPush(
    JNIEnv *e, jclass c, jlong sessionPtr, jfloatArray jPcm, jint len
) {
    (void)c;
    if (sessionPtr == 0 || !jPcm || len <= 0) return NULL;
    jfloat *pcm = (*e)->GetFloatArrayElements(e, jPcm, NULL);
    if (!pcm) return NULL;
    const char *json = tinyasr_session_push((tinyasr_session *)(uintptr_t)sessionPtr, pcm, (size_t)len);
    (*e)->ReleaseFloatArrayElements(e, jPcm, pcm, JNI_ABORT);
    if (!json || strcmp(json, "[]") == 0) return NULL;
    return utf8_to_jstring(e, json);
}

JNIEXPORT jstring JNICALL Java_com_spizganed_mtty_platform_TinyAsrNative_sessionFinish(
    JNIEnv *e, jclass c, jlong sessionPtr
) {
    (void)c;
    if (sessionPtr == 0) return NULL;
    const char *json = tinyasr_session_finish((tinyasr_session *)(uintptr_t)sessionPtr);
    if (!json || strcmp(json, "[]") == 0) return NULL;
    return utf8_to_jstring(e, json);
}

JNIEXPORT void JNICALL Java_com_spizganed_mtty_platform_TinyAsrNative_sessionFree(JNIEnv *e, jclass c, jlong sessionPtr) {
    (void)e; (void)c;
    tinyasr_session_free((tinyasr_session *)(uintptr_t)sessionPtr);
}

JNIEXPORT jlong JNICALL Java_com_spizganed_mtty_platform_TinyAsrNative_loadLid(
    JNIEnv *e, jclass c, jstring jLid, jstring jVad
) {
    (void)c;
    const char *lidPath = (*e)->GetStringUTFChars(e, jLid, NULL);
    const char *vadPath = (*e)->GetStringUTFChars(e, jVad, NULL);
    size_t lidLen = 0, vadLen = 0;
    uint8_t *lidBuf = read_file(lidPath, &lidLen);
    uint8_t *vadBuf = read_file(vadPath, &vadLen);
    (*e)->ReleaseStringUTFChars(e, jLid, lidPath);
    (*e)->ReleaseStringUTFChars(e, jVad, vadPath);
    if (!lidBuf) { free(vadBuf); throw_err(e, "could not read tinylid.bin"); return 0; }
    TinylidModel *m = tinylid_load(lidBuf, lidLen);
    free(lidBuf);
    if (!m) { free(vadBuf); throw_err(e, "invalid tinylid.bin"); return 0; }
    if (vadBuf) {
        tinylid_set_vad(m, vadBuf, vadLen);
        free(vadBuf);
    }
    int big = count_big_cores(0);
    tinylid_set_threads(m, (uint32_t)(big > 0 ? big : 2));
    return (jlong)(uintptr_t)m;
}

JNIEXPORT void JNICALL Java_com_spizganed_mtty_platform_TinyAsrNative_freeLid(JNIEnv *e, jclass c, jlong ptr) {
    (void)e; (void)c;
    tinylid_free((TinylidModel *)(uintptr_t)ptr);
}

JNIEXPORT jstring JNICALL Java_com_spizganed_mtty_platform_TinyAsrNative_lidDetect(
    JNIEnv *e, jclass c, jlong lidPtr, jfloatArray jPcm, jint len, jstring jCandidates
) {
    (void)c;
    if (lidPtr == 0 || !jPcm || len <= 0) return NULL;
    jfloat *pcm = (*e)->GetFloatArrayElements(e, jPcm, NULL);
    if (!pcm) return NULL;
    const char *cand = jCandidates ? (*e)->GetStringUTFChars(e, jCandidates, NULL) : NULL;
    char out[32] = "";
    float prob = 0.0f;
    int32_t r = tinylid_detect((const TinylidModel *)(uintptr_t)lidPtr, pcm, (size_t)len, cand, out, sizeof out, &prob);
    if (cand) (*e)->ReleaseStringUTFChars(e, jCandidates, cand);
    (*e)->ReleaseFloatArrayElements(e, jPcm, pcm, JNI_ABORT);
    if (r != 1 || !out[0]) return NULL;
    return utf8_to_jstring(e, out);
}
