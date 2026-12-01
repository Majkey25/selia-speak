#include <jni.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>

#include "onnxruntime_c_api.h"

enum { MAX_TOKENS = 512, LABELS = 18 };

typedef struct {
    const OrtApi *api;
    OrtEnv *env;
    OrtSession *session;
    OrtMemoryInfo *memory;
} Formatter;

static void fail(JNIEnv *jni, const char *reason) {
    jclass error = (*jni)->FindClass(jni, "java/lang/IllegalStateException");
    if (error != NULL) (*jni)->ThrowNew(jni, error, reason);
}

static int success(JNIEnv *jni, const OrtApi *api, OrtStatus *status) {
    if (status == NULL) return 1;
    fail(jni, api->GetErrorMessage(status));
    api->ReleaseStatus(status);
    return 0;
}

static void release(Formatter *formatter) {
    const OrtApi *api = formatter->api;
    if (formatter->memory != NULL) api->ReleaseMemoryInfo(formatter->memory);
    if (formatter->session != NULL) api->ReleaseSession(formatter->session);
    if (formatter->env != NULL) api->ReleaseEnv(formatter->env);
    free(formatter);
}

JNIEXPORT jlong JNICALL Java_cz_localvoice_app_DictationFormatter_open(JNIEnv *jni, jclass type,
        jstring model, jint threads) {
    (void)type;
    const OrtApi *api = OrtGetApiBase()->GetApi(ORT_API_VERSION);
    if (api == NULL) { fail(jni, "Unsupported runtime"); return 0; }
    Formatter *formatter = calloc(1, sizeof(*formatter));
    if (formatter == NULL) { fail(jni, "Formatter allocation failed"); return 0; }
    formatter->api = api;
    const char *path = (*jni)->GetStringUTFChars(jni, model, NULL);
    OrtSessionOptions *opts = NULL;
    int ready = path != NULL &&
        success(jni, api, api->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "SeliaFormatter", &formatter->env)) &&
        success(jni, api, api->CreateSessionOptions(&opts)) &&
        success(jni, api, api->SetIntraOpNumThreads(opts, threads)) &&
        success(jni, api, api->SetInterOpNumThreads(opts, 1)) &&
        success(jni, api, api->AddSessionConfigEntry(opts, "session.intra_op.allow_spinning", "0")) &&
        success(jni, api, api->CreateSession(formatter->env, path, opts, &formatter->session)) &&
        success(jni, api, api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &formatter->memory));
    if (opts != NULL) api->ReleaseSessionOptions(opts);
    if (path != NULL) (*jni)->ReleaseStringUTFChars(jni, model, path);
    if (ready) return (jlong)(intptr_t)formatter;
    release(formatter);
    return 0;
}

JNIEXPORT jintArray JNICALL Java_cz_localvoice_app_DictationFormatter_classify(JNIEnv *jni, jclass type,
        jlong handle, jintArray tokens) {
    (void)type;
    Formatter *formatter = (Formatter *)(intptr_t)handle;
    jsize count = (*jni)->GetArrayLength(jni, tokens);
    if (formatter == NULL || count < 2 || count > MAX_TOKENS) { fail(jni, "Invalid token count"); return NULL; }
    const OrtApi *api = formatter->api;
    int64_t ids[MAX_TOKENS], mask[MAX_TOKENS];
    jint input[MAX_TOKENS];
    (*jni)->GetIntArrayRegion(jni, tokens, 0, count, input);
    if ((*jni)->ExceptionCheck(jni)) return NULL;
    for (jsize i = 0; i < count; i++) { ids[i] = input[i]; mask[i] = 1; }
    const int64_t shape[] = {1, count};
    const char *names[] = {"input_ids", "attention_mask"};
    const char *outputs[] = {"logits"};
    OrtValue *id_tensor = NULL, *mask_tensor = NULL, *out = NULL;
    OrtTensorTypeAndShapeInfo *shape_info = NULL;
    jintArray result = NULL;
    const size_t size = (size_t)count * sizeof(int64_t);
    if (!success(jni, api, api->CreateTensorWithDataAsOrtValue(formatter->memory, ids, size, shape, 2,
            ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &id_tensor)) ||
        !success(jni, api, api->CreateTensorWithDataAsOrtValue(formatter->memory, mask, size, shape, 2,
            ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &mask_tensor))) goto done;
    const OrtValue *inputs[] = {id_tensor, mask_tensor};
    if (!success(jni, api, api->Run(formatter->session, NULL, names, inputs, 2, outputs, 1, &out)) ||
        !success(jni, api, api->GetTensorTypeAndShape(out, &shape_info))) goto done;
    size_t rank;
    ONNXTensorElementDataType element;
    if (!success(jni, api, api->GetDimensionsCount(shape_info, &rank)) ||
        !success(jni, api, api->GetTensorElementType(shape_info, &element))) goto done;
    if (rank != 3 || element != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) { fail(jni, "Invalid label tensor"); goto done; }
    int64_t dimensions[3];
    if (!success(jni, api, api->GetDimensions(shape_info, dimensions, 3))) goto done;
    if (dimensions[0] != 1 || dimensions[1] != count || dimensions[2] != LABELS) {
        fail(jni, "Incorrect label shape"); goto done;
    }
    void *data = NULL;
    if (!success(jni, api, api->GetTensorMutableData(out, &data))) goto done;
    const float *scores = data;
    for (jsize token = 0; token < count; token++) {
        const float *row = scores + (size_t)token * LABELS;
        jint best = 0;
        for (jint label = 0; label < LABELS; label++) {
            if (!isfinite(row[label])) { fail(jni, "Invalid label score"); goto done; }
            if (row[label] > row[best]) best = label;
        }
        input[token] = best;
    }
    result = (*jni)->NewIntArray(jni, count);
    if (result != NULL) (*jni)->SetIntArrayRegion(jni, result, 0, count, input);

done:
    if (shape_info != NULL) api->ReleaseTensorTypeAndShapeInfo(shape_info);
    if (out != NULL) api->ReleaseValue(out);
    if (mask_tensor != NULL) api->ReleaseValue(mask_tensor);
    if (id_tensor != NULL) api->ReleaseValue(id_tensor);
    return result;
}

JNIEXPORT void JNICALL Java_cz_localvoice_app_DictationFormatter_close(JNIEnv *jni, jclass type, jlong session) {
    (void)jni;
    (void)type;
    release((Formatter *)(intptr_t)session);
}
