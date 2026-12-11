// Auto captions: speech -> words with start / end times, using whisper.cpp on the phone.
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <stdatomic.h>
#include <android/log.h>
#include "whisper.h"

#define TAG "ReelCutWhisper"

static atomic_int g_progress = 0;
static atomic_bool g_cancel = false;

static void on_progress(struct whisper_context *ctx, struct whisper_state *st, int p, void *u) {
    (void) ctx; (void) st; (void) u;
    atomic_store(&g_progress, p);
}

static bool on_abort(void *u) {
    (void) u;
    return atomic_load(&g_cancel);
}

JNIEXPORT jlong JNICALL
Java_com_srisomesh_reelcut_engine_Whisper_nInit(JNIEnv *env, jclass cls, jstring path) {
    (void) cls;
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    struct whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    struct whisper_context *ctx = whisper_init_from_file_with_params(p, cp);
    (*env)->ReleaseStringUTFChars(env, path, p);
    if (!ctx) __android_log_print(ANDROID_LOG_ERROR, TAG, "model failed to load");
    return (jlong) ctx;
}

JNIEXPORT void JNICALL
Java_com_srisomesh_reelcut_engine_Whisper_nFree(JNIEnv *env, jclass cls, jlong h) {
    (void) env; (void) cls;
    if (h) whisper_free((struct whisper_context *) h);
}

JNIEXPORT jint JNICALL
Java_com_srisomesh_reelcut_engine_Whisper_nProgress(JNIEnv *env, jclass cls) {
    (void) env; (void) cls;
    return atomic_load(&g_progress);
}

JNIEXPORT void JNICALL
Java_com_srisomesh_reelcut_engine_Whisper_nCancel(JNIEnv *env, jclass cls) {
    (void) env; (void) cls;
    atomic_store(&g_cancel, true);
}

/**
 * Runs speech-to-text on 16 kHz mono samples. One segment per word (max_len 1, split on word).
 * Returns the number of words, or -1 on failure / cancel.
 */
JNIEXPORT jint JNICALL
Java_com_srisomesh_reelcut_engine_Whisper_nRun(JNIEnv *env, jclass cls, jlong h, jfloatArray samples,
                                                jstring lang, jint threads) {
    (void) cls;
    struct whisper_context *ctx = (struct whisper_context *) h;
    if (!ctx) return -1;
    atomic_store(&g_progress, 0);
    atomic_store(&g_cancel, false);

    const char *lg = (*env)->GetStringUTFChars(env, lang, NULL);
    char lang_copy[8];
    strncpy(lang_copy, lg, sizeof(lang_copy) - 1);
    lang_copy[sizeof(lang_copy) - 1] = 0;
    (*env)->ReleaseStringUTFChars(env, lang, lg);

    struct whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = threads;
    p.language = lang_copy;
    p.translate = false;
    p.no_context = true;
    p.print_progress = false;
    p.print_realtime = false;
    p.print_special = false;
    p.print_timestamps = false;
    p.token_timestamps = true;
    p.max_len = 1;
    p.split_on_word = true;
    p.suppress_blank = true;
    p.suppress_nst = true;
    p.progress_callback = on_progress;
    p.abort_callback = on_abort;

    jsize n = (*env)->GetArrayLength(env, samples);
    jfloat *data = (*env)->GetFloatArrayElements(env, samples, NULL);
    int rc = whisper_full(ctx, p, data, n);
    (*env)->ReleaseFloatArrayElements(env, samples, data, JNI_ABORT);
    if (rc != 0 || atomic_load(&g_cancel)) return -1;
    atomic_store(&g_progress, 100);
    return whisper_full_n_segments(ctx);
}

/** Text of word i as UTF-8 bytes (Telugu and Hindi are decoded in Kotlin). */
JNIEXPORT jbyteArray JNICALL
Java_com_srisomesh_reelcut_engine_Whisper_nText(JNIEnv *env, jclass cls, jlong h, jint i) {
    (void) cls;
    const char *t = whisper_full_get_segment_text((struct whisper_context *) h, i);
    jsize len = t ? (jsize) strlen(t) : 0;
    jbyteArray out = (*env)->NewByteArray(env, len);
    if (len) (*env)->SetByteArrayRegion(env, out, 0, len, (const jbyte *) t);
    return out;
}

/** Start and end of word i, in hundredths of a second. */
JNIEXPORT jlong JNICALL
Java_com_srisomesh_reelcut_engine_Whisper_nT0(JNIEnv *env, jclass cls, jlong h, jint i) {
    (void) env; (void) cls;
    return whisper_full_get_segment_t0((struct whisper_context *) h, i);
}

JNIEXPORT jlong JNICALL
Java_com_srisomesh_reelcut_engine_Whisper_nT1(JNIEnv *env, jclass cls, jlong h, jint i) {
    (void) env; (void) cls;
    return whisper_full_get_segment_t1((struct whisper_context *) h, i);
}
