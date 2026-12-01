#include <jni.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>

#include "onnxruntime_c_api.h"

#define LABEL_COUNT 107
#define MIN_SAMPLES 16000
#define MAX_SAMPLES 160000

typedef struct {
    const OrtApi *api;
    OrtEnv *environment;
    OrtSession *session;
    OrtMemoryInfo *memory;
} Detector;

static void fail(JNIEnv *jni, const char *message) {
    jclass failure = (*jni)->FindClass(jni, "java/lang/IllegalStateException");
    if (failure != NULL) (*jni)->ThrowNew(jni, failure, message);
}

static int check(JNIEnv *jni, const OrtApi *api, OrtStatus *status, const char *message) {
    if (status == NULL) return 1;
    api->ReleaseStatus(status);
    fail(jni, message);
    return 0;
}

static void release(Detector *detector) {
    if (detector == NULL) return;
    if (detector->memory != NULL) detector->api->ReleaseMemoryInfo(detector->memory);
    if (detector->session != NULL) detector->api->ReleaseSession(detector->session);
    if (detector->environment != NULL) detector->api->ReleaseEnv(detector->environment);
    free(detector);
}

JNIEXPORT jlong JNICALL Java_cz_localvoice_app_VoxLinguaDetector_openNative(
        JNIEnv *jni, jobject instance, jstring path, jint threads) {
    (void)instance;
    const OrtApi *api = OrtGetApiBase()->GetApi(ORT_API_VERSION);
    if (api == NULL) {
        fail(jni, "Unsupported ONNX Runtime API");
        return 0;
    }
    Detector *detector = calloc(1, sizeof(*detector));
    if (detector == NULL) {
        fail(jni, "Could not allocate language detector");
        return 0;
    }
    detector->api = api;
    const char *model = (*jni)->GetStringUTFChars(jni, path, NULL);
    OrtSessionOptions *options = NULL;
    const char *message = "Could not open VoxLingua model";
    int ready = model != NULL &&
            check(jni, api, api->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "SeliaVoxLingua", &detector->environment), message) &&
            check(jni, api, api->CreateSessionOptions(&options), message) &&
            check(jni, api, api->SetIntraOpNumThreads(options, threads), message) &&
            check(jni, api, api->SetInterOpNumThreads(options, 1), message) &&
            // These short-lived sessions used less CPU with blocking workers on Huawei.
            check(jni, api, api->AddSessionConfigEntry(options, "session.intra_op.allow_spinning", "0"), message) &&
            check(jni, api, api->CreateSession(detector->environment, model, options, &detector->session), message) &&
            check(jni, api, api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &detector->memory), message);
    if (options != NULL) api->ReleaseSessionOptions(options);
    if (model != NULL) (*jni)->ReleaseStringUTFChars(jni, path, model);
    if (ready) return (jlong)(intptr_t)detector;
    release(detector);
    return 0;
}

JNIEXPORT jint JNICALL Java_cz_localvoice_app_VoxLinguaDetector_detectNative(
        JNIEnv *jni, jobject instance, jlong handle, jfloatArray pcm, jfloatArray diagnostic_scores) {
    (void)instance;
    Detector *detector = (Detector *)(intptr_t)handle;
    jsize count = (*jni)->GetArrayLength(jni, pcm);
    if (detector == NULL || count < MIN_SAMPLES || count > MAX_SAMPLES) {
        fail(jni, "Invalid language detection input");
        return -1;
    }
    jfloat *samples = (*jni)->GetFloatArrayElements(jni, pcm, NULL);
    if (samples == NULL) return -1;

    const OrtApi *api = detector->api;
    OrtValue *input = NULL;
    OrtValue *output = NULL;
    OrtTensorTypeAndShapeInfo *info = NULL;
    jint best = -1;
    const int64_t shape[] = {1, count};
    const char *input_names[] = {"wav"};
    const char *output_names[] = {"logp"};
    const char *message = "VoxLingua inference failed";
    if (!check(jni, api, api->CreateTensorWithDataAsOrtValue(detector->memory, samples,
            (size_t)count * sizeof(jfloat), shape, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &input), message)) goto done;
    const OrtValue *inputs[] = {input};
    if (!check(jni, api, api->Run(detector->session, NULL, input_names, inputs, 1, output_names, 1, &output), message) ||
        !check(jni, api, api->GetTensorTypeAndShape(output, &info), message)) goto done;

    size_t rank = 0;
    int64_t dimensions[2];
    ONNXTensorElementDataType type;
    if (!check(jni, api, api->GetTensorElementType(info, &type), message) ||
        !check(jni, api, api->GetDimensionsCount(info, &rank), message)) goto done;
    if (type != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT || rank != 2) {
        fail(jni, "Unexpected VoxLingua output type");
        goto done;
    }
    if (!check(jni, api, api->GetDimensions(info, dimensions, 2), message)) goto done;
    if (dimensions[0] != 1 || dimensions[1] != LABEL_COUNT) {
        fail(jni, "Unexpected VoxLingua output shape");
        goto done;
    }
    void *data = NULL;
    if (!check(jni, api, api->GetTensorMutableData(output, &data), message)) goto done;
    const float *scores = data;
    for (int i = 0; i < LABEL_COUNT; i++) {
        if (!isfinite(scores[i])) {
            fail(jni, "Invalid VoxLingua score");
            goto done;
        }
        if (best == -1 || scores[i] > scores[best]) best = i;
    }
    if (diagnostic_scores != NULL) {
        (*jni)->SetFloatArrayRegion(jni, diagnostic_scores, 0, LABEL_COUNT, scores);
    }

done:
    if (info != NULL) api->ReleaseTensorTypeAndShapeInfo(info);
    if (output != NULL) api->ReleaseValue(output);
    if (input != NULL) api->ReleaseValue(input);
    (*jni)->ReleaseFloatArrayElements(jni, pcm, samples, JNI_ABORT);
    return best;
}

JNIEXPORT void JNICALL Java_cz_localvoice_app_VoxLinguaDetector_closeNative(
        JNIEnv *jni, jobject instance, jlong handle) {
    (void)jni;
    (void)instance;
    release((Detector *)(intptr_t)handle);
}
