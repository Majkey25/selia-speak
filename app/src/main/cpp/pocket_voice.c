#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "onnxruntime_c_api.h"

// Contract of the two digest-pinned Pocket graphs. The prompt cache survives
// between sentences. Only one 80 ms frame crosses JNI per decoding step.
enum {
    PROFILE = 252, TEXT = 50, FRAMES = 256, WIDTH = 1024, FRAME = 1920,
    FLOW = 6 * 2 * 16 * 64, CONTEXT = PROFILE + TEXT + FRAMES,
    MIMI = 2 * 2 * 8 * 64, CONV = 14720,
};

typedef struct {
    const OrtApi *api;
    OrtEnv *env;
    OrtSession *session;
    OrtMemoryInfo *memory;
    int english;
    int64_t profile, position, offset;
    float history[CONTEXT][FLOW];
    // Append the 16 new rows outside the 266-row input before sliding.
    float kv[266 + 16][MIMI], conv[CONV], latent[PROFILE][32];
    float conditioning[PROFILE][WIDTH], noise[32], bos[PROFILE];
    int64_t tokens[PROFILE];
} Pocket;

static void error(JNIEnv *jni, const char *why) {
    jclass failure = (*jni)->FindClass(jni, "java/lang/IllegalStateException");
    if (failure) (*jni)->ThrowNew(jni, failure, why);
}

static int ok(JNIEnv *jni, Pocket *p, OrtStatus *status) {
    if (!status) return 1;
    p->api->ReleaseStatus(status);
    error(jni, "Pocket inference failed");
    return 0;
}

static void destroy(Pocket *p) {
    if (!p) return;
    if (p->memory) p->api->ReleaseMemoryInfo(p->memory);
    if (p->session) p->api->ReleaseSession(p->session);
    if (p->env) p->api->ReleaseEnv(p->env);
    free(p);
}

enum Gate { TEXT_INPUT, FRAME_INPUT, SPEAKER_INPUT };

static int run(JNIEnv *jni, Pocket *p, enum Gate gate, int64_t length,
               float *pcm, float *eos) {
    if (length < 1 || length > PROFILE || p->position + length > CONTEXT) {
        error(jni, "Pocket context is full");
        return 0;
    }
    const OrtApi *api = p->api;
    float gates[3] = {0}, steps = gate == FRAME_INPUT ? 4 : 2, lora = 0;
    gates[gate] = 1;
    float next_latent[32], next_conv[CONV];
    int64_t next_offset;
    enum { INPUTS = 13, OUTPUTS = 7 };
    const char *names[INPUTS + OUTPUTS] = {
        "tokens", "latent", "is_bos", "cond", "gates", "noise", "flow_kv", "flow_offset",
        "mimi_kv", "mimi_offset", "mimi_conv", "decode_steps", "lora",
        "flow_kv_new", "next_latent", "eos_logit", "mimi_kv_new", "mimi_offset_out", "mimi_conv_out", "audio"
    };
    OrtValue *values[INPUTS + OUTPUTS] = {0};
    typedef struct {
        void *data;
        size_t rank;
        int64_t dims[6];
        int integer;
    } Binding;
    Binding bindings[] = {
        {p->tokens, 2, {1, length}, 1},
        {p->latent, 3, {1, length, 32}, 0},
        {p->bos, 3, {1, length, 1}, 0},
        {p->conditioning, 3, {1, length, WIDTH}, 0},
        {gates, 1, {3}, 0},
        {p->noise, 2, {1, 32}, 0},
        {p->history, 6, {p->position, 6, 2, 1, 16, 64}, 0},
        {&p->position, 0, {0}, 1},
        {p->kv, 6, {266, 2, 2, 1, 8, 64}, 0},
        {&p->offset, 0, {0}, 1},
        {p->conv, 1, {CONV}, 0},
        {&steps, 0, {0}, 0},
        {&lora, 0, {0}, 0},
        {p->history[p->position], 6, {length, 6, 2, 1, 16, 64}, 0},
        {next_latent, 3, {1, 1, 32}, 0},
        {eos, 2, {1, 1}, 0},
        {p->kv[266], 6, {16, 2, 2, 1, 8, 64}, 0},
        {&next_offset, 0, {0}, 1},
        {next_conv, 1, {CONV}, 0},
        {pcm, 3, {1, 1, FRAME}, 0},
    };
    const size_t count = gate == FRAME_INPUT ? OUTPUTS : 1;
    int success = 0;
    for (size_t i = 0; i < INPUTS + count; ++i) {
        if (i == INPUTS - 1 && !p->english) continue;
        Binding *b = &bindings[i];
        size_t bytes = b->integer ? sizeof(int64_t) : sizeof(float);
        for (size_t j = 0; j < b->rank; ++j) bytes *= b->dims[j];
        if (!ok(jni, p, api->CreateTensorWithDataAsOrtValue(
                p->memory, b->data, bytes, b->dims, b->rank,
                b->integer ? ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64 : ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT,
                &values[i]))) goto cleanup;
    }
    if (!ok(jni, p, api->Run(p->session, NULL, names, (const OrtValue *const *)values,
                            p->english ? INPUTS : INPUTS - 1, names + INPUTS, count,
                            values + INPUTS))) goto cleanup;
    p->position += length;
    if (gate == FRAME_INPUT) {
        memcpy(p->latent, next_latent, sizeof(next_latent));
        memmove(p->kv, p->kv[16], 266 * sizeof(p->kv[0]));
        memcpy(p->conv, next_conv, sizeof(next_conv));
        p->offset = next_offset;
        p->bos[0] = 0;
    }
    success = 1;
cleanup:
    for (size_t i = 0; i < INPUTS + count; ++i) {
        if (values[i]) api->ReleaseValue(values[i]);
    }
    return success;
}

JNIEXPORT jlong JNICALL Java_cz_localvoice_app_PocketNative_open(
        JNIEnv *jni, jobject self, jstring path, jboolean english, jfloatArray speaker) {
    (void)self;
    const OrtApi *api = OrtGetApiBase()->GetApi(ORT_API_VERSION);
    jsize n = (*jni)->GetArrayLength(jni, speaker);
    if (!api || n < WIDTH || n > PROFILE * WIDTH || n % WIDTH) {
        error(jni, "Invalid Pocket configuration");
        return 0;
    }
    Pocket *p = calloc(1, sizeof(*p));
    if (!p) {
        error(jni, "Could not allocate Pocket session");
        return 0;
    }
    p->api = api;
    p->english = english;
    OrtSessionOptions *opts = NULL;
    const char *file = (*jni)->GetStringUTFChars(jni, path, NULL);
    int ready = file && ok(jni, p, api->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "SeliaVoice", &p->env)) &&
        ok(jni, p, api->CreateSessionOptions(&opts)) &&
        ok(jni, p, api->SetIntraOpNumThreads(opts, 3)) &&
        ok(jni, p, api->SetInterOpNumThreads(opts, 1)) &&
        ok(jni, p, api->AddSessionConfigEntry(opts, "session.intra_op.allow_spinning", "0")) &&
        ok(jni, p, api->CreateSession(p->env, file, opts, &p->session)) &&
        ok(jni, p, api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &p->memory));
    if (file) (*jni)->ReleaseStringUTFChars(jni, path, file);
    if (opts) api->ReleaseSessionOptions(opts);
    if (ready) {
        (*jni)->GetFloatArrayRegion(jni, speaker, 0, n, p->conditioning[0]);
        ready = !(*jni)->ExceptionCheck(jni) && run(jni, p, SPEAKER_INPUT, n / WIDTH, NULL, NULL);
    }
    if (!ready) {
        destroy(p);
        return 0;
    }
    memset(p->conditioning, 0, sizeof(p->conditioning));
    p->profile = p->position;
    return (jlong)(intptr_t)p;
}

JNIEXPORT void JNICALL Java_cz_localvoice_app_PocketNative_begin(
        JNIEnv *jni, jobject self, jlong handle, jintArray ids) {
    (void)self;
    Pocket *p = (Pocket *)(intptr_t)handle;
    jsize n = (*jni)->GetArrayLength(jni, ids);
    if (!p || n < 1 || n > TEXT) {
        error(jni, "Invalid Pocket prompt");
        return;
    }
    jint tokens[TEXT];
    (*jni)->GetIntArrayRegion(jni, ids, 0, n, tokens);
    if ((*jni)->ExceptionCheck(jni)) return;
    for (jsize i = 0; i < n; ++i) {
        if (tokens[i] < 0 || tokens[i] >= (p->english ? 4000 : 3999)) {
            error(jni, "Invalid Pocket token");
            return;
        }
        p->tokens[i] = tokens[i];
    }
    p->position = p->profile;
    p->offset = 0;
    memset(p->kv, 0, sizeof(p->kv));
    memset(p->conv, 0, sizeof(p->conv));
    memset(p->latent, 0, sizeof(p->latent));
    memset(p->noise, 0, sizeof(p->noise));
    p->bos[0] = 0;
    if (run(jni, p, TEXT_INPUT, n, NULL, NULL)) p->bos[0] = 1;
    p->tokens[0] = 0;
}

JNIEXPORT jfloat JNICALL Java_cz_localvoice_app_PocketNative_frame(
        JNIEnv *jni, jobject self, jlong handle, jfloatArray noise, jfloatArray pcm, jint start) {
    (void)self;
    Pocket *p = (Pocket *)(intptr_t)handle;
    if (!p || (*jni)->GetArrayLength(jni, noise) != 32 || start < 0 ||
            start > (*jni)->GetArrayLength(jni, pcm) - FRAME) {
        error(jni, "Invalid Pocket frame");
        return 0;
    }
    (*jni)->GetFloatArrayRegion(jni, noise, 0, 32, p->noise);
    float samples[FRAME], eos = 0;
    if (!(*jni)->ExceptionCheck(jni) && run(jni, p, FRAME_INPUT, 1, samples, &eos)) {
        (*jni)->SetFloatArrayRegion(jni, pcm, start, FRAME, samples);
    }
    return eos;
}

JNIEXPORT void JNICALL Java_cz_localvoice_app_PocketNative_close(JNIEnv *jni, jobject self, jlong handle) {
    (void)jni;
    (void)self;
    destroy((Pocket *)(intptr_t)handle);
}
