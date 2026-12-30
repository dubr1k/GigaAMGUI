/* JNI-обёртка над TinyASR (C-API из dkaraush/tinyasr, Apache-2.0).
 *
 * Слой намеренно тонкий: вся работа остаётся в статической библиотеке,
 * здесь только перевод Java-типов в C и обратно. Указатели на модели и на
 * файл живут в Kotlin как jlong — это честный handle, а не адрес объекта.
 *
 * Почему C, а не Rust: статическая библиотека tinyasr приносит свою копию
 * std (или свой аллокатор в no_std-сборке), и linked cdylib на Rust падает
 * на дублирующихся __rust_alloc. C-слой этих символов не тянет.
 */
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "tinyasr.h"
#include "tinylid.h"

extern const uint8_t lid_start[], lid_end[];

/* Текст последней ошибки: C-API отдаёт NULL без причины, причина — в буфере. */
static char last_error[512];

static void set_error(const char *message) {
    if (message == NULL) {
        last_error[0] = '\0';
        return;
    }
    strncpy(last_error, message, sizeof last_error - 1);
    last_error[sizeof last_error - 1] = '\0';
}

/* Скопировать jbyteArray в память, которую освободит вызывающий. */
static uint8_t *bytes(JNIEnv *env, jbyteArray array, jsize *length) {
    *length = (*env)->GetArrayLength(env, array);
    uint8_t *data = (uint8_t *) malloc((size_t) *length);
    if (data == NULL) return NULL;
    (*env)->GetByteArrayRegion(env, array, 0, *length, (jbyte *) data);
    return data;
}

JNIEXPORT jint JNICALL
Java_dev_dubr1k_gigaam_core_tinyasr_TinyAsrNative_version(JNIEnv *env, jclass cls) {
    (void) env;
    (void) cls;
    return (jint) tinyasr_version();
}

JNIEXPORT jstring JNICALL
Java_dev_dubr1k_gigaam_core_tinyasr_TinyAsrNative_lastError(JNIEnv *env, jclass cls) {
    (void) cls;
    return (*env)->NewStringUTF(env, last_error);
}

JNIEXPORT jlong JNICALL
Java_dev_dubr1k_gigaam_core_tinyasr_TinyAsrNative_load(
    JNIEnv *env, jclass cls, jbyteArray asr, jbyteArray vad) {
    (void) cls;
    jsize asr_length = 0, vad_length = 0;
    uint8_t *asr_bytes = bytes(env, asr, &asr_length);
    uint8_t *vad_bytes = bytes(env, vad, &vad_length);
    if (asr_bytes == NULL || vad_bytes == NULL) {
        free(asr_bytes);
        free(vad_bytes);
        set_error("Не хватило памяти под модель");
        return 0;
    }

    char error[512] = {0};
    tinyasr_models *models = tinyasr_load(
        asr_bytes, (size_t) asr_length, vad_bytes, (size_t) vad_length, error, sizeof error);
    free(asr_bytes);
    free(vad_bytes);

    if (models == NULL) {
        set_error(error[0] != '\0' ? error : "TinyASR не загрузился");
        return 0;
    }
    set_error(NULL);
    return (jlong) (intptr_t) models;
}

JNIEXPORT void JNICALL
Java_dev_dubr1k_gigaam_core_tinyasr_TinyAsrNative_setThreads(
    JNIEnv *env, jclass cls, jlong models, jint threads) {
    (void) env;
    (void) cls;
    if (models == 0) return;
    tinyasr_set_threads((tinyasr_models *) (intptr_t) models, (uint32_t) (threads > 0 ? threads : 1));
}

JNIEXPORT jlong JNICALL
Java_dev_dubr1k_gigaam_core_tinyasr_TinyAsrNative_fileNew(
    JNIEnv *env, jclass cls, jlong models, jfloatArray pcm, jstring languages, jint beam) {
    (void) cls;
    if (models == 0) return 0;

    jsize samples = (*env)->GetArrayLength(env, pcm);
    float *audio = (float *) malloc(sizeof(float) * (size_t) (samples > 0 ? samples : 1));
    if (audio == NULL) {
        set_error("Не хватило памяти под звук");
        return 0;
    }
    (*env)->GetFloatArrayRegion(env, pcm, 0, samples, audio);

    const char *language_list = NULL;
    if (languages != NULL) {
        language_list = (*env)->GetStringUTFChars(env, languages, NULL);
    }

    char detected[32] = {0}, error[512] = {0};
    if (languages != NULL && language_list == NULL) {
        free(audio);
        return 0;
    }
    if (language_list == NULL) {
        TinylidModel *lid = tinylid_load(lid_start, (uintptr_t) lid_end - (uintptr_t) lid_start);
        int status = tinylid_detect(lid, audio, (size_t) samples, "ru,en,uk", detected, sizeof detected, NULL);
        tinylid_free(lid);
        if (status < 0) {
            free(audio);
            set_error("TinyLID не смог определить язык");
            return 0;
        }
        if (status == 0) strcpy(detected, "ru");
    }
    tinyasr_file *file = tinyasr_file_new(
        (const tinyasr_models *) (intptr_t) models, language_list ? language_list : detected,
        (uint32_t) (beam > 0 ? beam : 0), error, sizeof error);
    if (file != NULL) {
        tinyasr_file_push(file, audio, (size_t) samples);
        tinyasr_file_finish(file);
    }

    if (language_list != NULL) {
        (*env)->ReleaseStringUTFChars(env, languages, language_list);
    }
    free(audio);

    if (file == NULL) {
        set_error(error[0] ? error : "TinyASR не смог начать разбор файла");
        return 0;
    }
    return (jlong) (intptr_t) file;
}

JNIEXPORT jstring JNICALL
Java_dev_dubr1k_gigaam_core_tinyasr_TinyAsrNative_fileNext(
    JNIEnv *env, jclass cls, jlong file) {
    (void) cls;
    if (file == 0) return NULL;
    const char *chunk = tinyasr_file_next((tinyasr_file *) (intptr_t) file);
    if (chunk == NULL) return NULL;
    return (*env)->NewStringUTF(env, chunk);
}

JNIEXPORT jfloat JNICALL
Java_dev_dubr1k_gigaam_core_tinyasr_TinyAsrNative_fileProgress(
    JNIEnv *env, jclass cls, jlong file) {
    (void) env;
    (void) cls;
    if (file == 0) return 0.0f;
    return (jfloat) tinyasr_file_progress((const tinyasr_file *) (intptr_t) file);
}

JNIEXPORT jstring JNICALL
Java_dev_dubr1k_gigaam_core_tinyasr_TinyAsrNative_fileLang(
    JNIEnv *env, jclass cls, jlong file) {
    (void) cls;
    if (file == 0) return NULL;
    const char *language = tinyasr_file_lang((const tinyasr_file *) (intptr_t) file);
    if (language == NULL) return NULL;
    return (*env)->NewStringUTF(env, language);
}

JNIEXPORT void JNICALL
Java_dev_dubr1k_gigaam_core_tinyasr_TinyAsrNative_fileFree(
    JNIEnv *env, jclass cls, jlong file) {
    (void) env;
    (void) cls;
    if (file != 0) tinyasr_file_free((tinyasr_file *) (intptr_t) file);
}

JNIEXPORT void JNICALL
Java_dev_dubr1k_gigaam_core_tinyasr_TinyAsrNative_free(
    JNIEnv *env, jclass cls, jlong models) {
    (void) env;
    (void) cls;
    if (models != 0) tinyasr_free((tinyasr_models *) (intptr_t) models);
}

JNIEXPORT jboolean JNICALL
Java_dev_dubr1k_gigaam_core_tinyasr_TinyAsrNative_isAvailable(
    JNIEnv *env, jclass cls) {
    (void) env;
    (void) cls;
    return tinyasr_version() == 10 ? JNI_TRUE : JNI_FALSE;
}
