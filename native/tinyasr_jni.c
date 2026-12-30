#define _GNU_SOURCE
#include <jni.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "tinyasr.h"

static double niobi_monotonic_sec(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) {
        return 0.0;
    }
    return (double)ts.tv_sec + (double)ts.tv_nsec * 1e-9;
}

static int niobi_pin_to_big_cores(void) {
    int cap[CPU_SETSIZE];
    int n = 0;
    int max_cap = 0;
    int big = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) break;
        if (fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        fclose(f);
        if (cap[n] > max_cap) max_cap = cap[n];
    }
    if (max_cap <= 0 || n <= 0) return 0;
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++) {
        if (cap[i] * 10 >= max_cap * 9) {
            CPU_SET(i, &set);
            big++;
        }
    }
    if (big > 0) {
        sched_setaffinity(0, sizeof(set), &set);
    }
    return big;
}

static void put_err_out(JNIEnv *env, jobjectArray errOut, const char *msg) {
    if (errOut == NULL || msg == NULL) return;
    if ((*env)->GetArrayLength(env, errOut) <= 0) return;
    jstring jmsg = (*env)->NewStringUTF(env, msg);
    if (jmsg != NULL) {
        (*env)->SetObjectArrayElement(env, errOut, 0, jmsg);
        (*env)->DeleteLocalRef(env, jmsg);
    }
}

static jbyteArray cstr_to_byte_array(JNIEnv *env, const char *str) {
    if (str == NULL || str[0] == '\0') return NULL;
    size_t len = strlen(str);
    if (len == 0) return NULL;
    jbyteArray arr = (*env)->NewByteArray(env, (jsize)len);
    if (arr == NULL) return NULL;
    (*env)->SetByteArrayRegion(env, arr, 0, (jsize)len, (const jbyte *)str);
    return arr;
}

JNIEXPORT jint JNICALL
Java_com_boogie_agent_TinyAsrNative_nativeVersion(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)tinyasr_version();
}

JNIEXPORT jint JNICALL
Java_com_boogie_agent_TinyAsrNative_nativePinBigCores(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)niobi_pin_to_big_cores();
}

JNIEXPORT jlong JNICALL
Java_com_boogie_agent_TinyAsrNative_nativeLoadModels(
    JNIEnv *env,
    jclass clazz,
    jstring jAsrPath,
    jstring jVadPath,
    jint threads,
    jobjectArray errOut
) {
    (void)clazz;
    if (jAsrPath == NULL || jVadPath == NULL) {
        put_err_out(env, errOut, "Missing model paths");
        return 0;
    }
    const char *asrPath = (*env)->GetStringUTFChars(env, jAsrPath, NULL);
    const char *vadPath = (*env)->GetStringUTFChars(env, jVadPath, NULL);
    if (asrPath == NULL || vadPath == NULL) {
        if (asrPath != NULL) (*env)->ReleaseStringUTFChars(env, jAsrPath, asrPath);
        if (vadPath != NULL) (*env)->ReleaseStringUTFChars(env, jVadPath, vadPath);
        put_err_out(env, errOut, "Out of memory reading paths");
        return 0;
    }

    char errBuf[512];
    errBuf[0] = '\0';
    tinyasr_models *models = tinyasr_load_file(asrPath, vadPath, errBuf, sizeof(errBuf));
    (*env)->ReleaseStringUTFChars(env, jAsrPath, asrPath);
    (*env)->ReleaseStringUTFChars(env, jVadPath, vadPath);

    if (models == NULL) {
        put_err_out(env, errOut, errBuf[0] ? errBuf : "tinyasr_load_file failed");
        return 0;
    }
    if (threads > 1) {
        tinyasr_set_threads(models, (uint32_t)threads);
    }
    return (jlong)(uintptr_t)models;
}

JNIEXPORT void JNICALL
Java_com_boogie_agent_TinyAsrNative_nativeFreeModels(JNIEnv *env, jclass clazz, jlong modelsPtr) {
    (void)env;
    (void)clazz;
    if (modelsPtr != 0) {
        tinyasr_free((tinyasr_models *)(uintptr_t)modelsPtr);
    }
}

JNIEXPORT jlong JNICALL
Java_com_boogie_agent_TinyAsrNative_nativeSessionNew(
    JNIEnv *env,
    jclass clazz,
    jlong modelsPtr,
    jstring jLang,
    jint beam,
    jint lowCpu,
    jobjectArray errOut
) {
    (void)clazz;
    if (modelsPtr == 0 || jLang == NULL) {
        put_err_out(env, errOut, "Invalid models handle or language");
        return 0;
    }
    const char *lang = (*env)->GetStringUTFChars(env, jLang, NULL);
    if (lang == NULL) {
        put_err_out(env, errOut, "Out of memory reading language");
        return 0;
    }
    char errBuf[512];
    errBuf[0] = '\0';
    tinyasr_session *sess = tinyasr_session_new(
        (const tinyasr_models *)(uintptr_t)modelsPtr,
        lang,
        niobi_monotonic_sec,
        (uint32_t)(beam >= 0 ? beam : 0),
        lowCpu != 0 ? 1 : 0,
        errBuf,
        sizeof(errBuf)
    );
    (*env)->ReleaseStringUTFChars(env, jLang, lang);

    if (sess == NULL) {
        put_err_out(env, errOut, errBuf[0] ? errBuf : "tinyasr_session_new failed");
        return 0;
    }
    return (jlong)(uintptr_t)sess;
}

JNIEXPORT jbyteArray JNICALL
Java_com_boogie_agent_TinyAsrNative_nativeSessionPush(
    JNIEnv *env,
    jclass clazz,
    jlong sessionPtr,
    jfloatArray jPcm,
    jint count
) {
    (void)clazz;
    if (sessionPtr == 0 || jPcm == NULL || count <= 0) {
        return NULL;
    }
    jsize arrLen = (*env)->GetArrayLength(env, jPcm);
    if (count > arrLen) count = arrLen;
    if (count <= 0) return NULL;

    jfloat *elems = (*env)->GetFloatArrayElements(env, jPcm, NULL);
    if (elems == NULL) return NULL;

    const char *json = tinyasr_session_push(
        (tinyasr_session *)(uintptr_t)sessionPtr,
        (const float *)elems,
        (size_t)count
    );
    (*env)->ReleaseFloatArrayElements(env, jPcm, elems, JNI_ABORT);

    return cstr_to_byte_array(env, json);
}

JNIEXPORT jbyteArray JNICALL
Java_com_boogie_agent_TinyAsrNative_nativeSessionFinish(
    JNIEnv *env,
    jclass clazz,
    jlong sessionPtr
) {
    (void)clazz;
    if (sessionPtr == 0) return NULL;
    const char *json = tinyasr_session_finish((tinyasr_session *)(uintptr_t)sessionPtr);
    return cstr_to_byte_array(env, json);
}

JNIEXPORT void JNICALL
Java_com_boogie_agent_TinyAsrNative_nativeSessionFree(JNIEnv *env, jclass clazz, jlong sessionPtr) {
    (void)env;
    (void)clazz;
    if (sessionPtr != 0) {
        tinyasr_session_free((tinyasr_session *)(uintptr_t)sessionPtr);
    }
}
