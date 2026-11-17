#include <jni.h>
#include <dlfcn.h>
#include <cmath>
#include <memory>
#include <mutex>
#include <sys/stat.h>
#include <stdexcept>
#include <string>
#include <vector>
#include "onnxruntime/onnxruntime_c_api.h"
#include "sentencepiece_processor.h"

namespace {
const OrtApi* api() {
    static const OrtApi* value = [] {
        void* lib = dlopen("libonnxruntime.so", RTLD_NOW | RTLD_LOCAL);
        if (!lib) throw std::runtime_error("ONNX Runtime unavailable");
        auto base = reinterpret_cast<const OrtApiBase* (*)()>(dlsym(lib, "OrtGetApiBase"));
        if (!base) throw std::runtime_error("ONNX Runtime API unavailable");
        const OrtApi* result = base()->GetApi(ORT_API_VERSION);
        if (!result) throw std::runtime_error("ONNX Runtime version unsupported");
        return result;
    }();
    return value;
}
void check(OrtStatus* status) {
    if (!status) return;
    std::string message = api()->GetErrorMessage(status);
    api()->ReleaseStatus(status);
    throw std::runtime_error(message);
}
std::string utf8(JNIEnv* env, jbyteArray value) {
    const jsize length = env->GetArrayLength(value);
    std::string text(length, '\0');
    env->GetByteArrayRegion(value, 0, length, reinterpret_cast<jbyte*>(text.data()));
    return text;
}
struct Session {
    OrtEnv* environment = nullptr;
    OrtSessionOptions* options = nullptr;
    OrtSession* session = nullptr;
    OrtMemoryInfo* memory = nullptr;
    ~Session() {
        if (memory) api()->ReleaseMemoryInfo(memory);
        if (session) api()->ReleaseSession(session);
        if (options) api()->ReleaseSessionOptions(options);
        if (environment) api()->ReleaseEnv(environment);
    }
};
struct CachedModel {
    Session state;
    sentencepiece::SentencePieceProcessor tokenizer;
    std::string identity;
};
std::mutex modelMutex;
std::unique_ptr<CachedModel> cachedModel;
std::string fileIdentity(const std::string& path) {
    struct stat info {};
    if (stat(path.c_str(), &info) != 0) throw std::runtime_error("Model file unavailable");
    return path + ":" + std::to_string(info.st_ino) + ":" + std::to_string(info.st_size) +
        ":" + std::to_string(info.st_mtim.tv_sec) + ":" + std::to_string(info.st_mtim.tv_nsec);
}
struct Tensors {

    std::vector<OrtValue*> inputs;
    OrtValue* output = nullptr;
    OrtTensorTypeAndShapeInfo* shape = nullptr;
    ~Tensors() {
        if (shape) api()->ReleaseTensorTypeAndShapeInfo(shape);
        if (output) api()->ReleaseValue(output);
        for (auto value : inputs) api()->ReleaseValue(value);
    }
};
}

static jfloatArray encode(
    JNIEnv* env, jbyteArray modelPath, jbyteArray tokenizerPath, jobjectArray texts, bool fullContent) {
    try {
        std::lock_guard<std::mutex> guard(modelMutex);
        const auto identity = fileIdentity(utf8(env, modelPath)) + fileIdentity(utf8(env, tokenizerPath));
        if (!cachedModel || cachedModel->identity != identity) {
        auto model = std::make_unique<CachedModel>();
        auto& tokenizer = model->tokenizer;
        if (!tokenizer.Load(utf8(env, tokenizerPath)).ok()) throw std::runtime_error("Invalid tokenizer");
        auto& state = model->state;
        check(api()->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "cuip-symbols", &state.environment));
        check(api()->CreateSessionOptions(&state.options));
        check(api()->SetIntraOpNumThreads(state.options, 1));
        check(api()->SetInterOpNumThreads(state.options, 1));
        check(api()->SetSessionExecutionMode(state.options, ORT_SEQUENTIAL));
        check(api()->DisableCpuMemArena(state.options));
        check(api()->DisableMemPattern(state.options));
        check(api()->SetSessionGraphOptimizationLevel(state.options, ORT_ENABLE_BASIC));
        check(api()->CreateSession(state.environment, utf8(env, modelPath).c_str(), state.options, &state.session));
        check(api()->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &state.memory));

            model->identity = identity;
            cachedModel = std::move(model);
        }
        auto& state = cachedModel->state;
        auto& tokenizer = cachedModel->tokenizer;
        const int count = env->GetArrayLength(texts);
        if (count < 1 || count > 20) throw std::runtime_error("Invalid batch size");
        std::vector<float> result(count * 384);
        size_t inputCount;
        check(api()->SessionGetInputCount(state.session, &inputCount));
        if (inputCount != 2 && inputCount != 3) throw std::runtime_error("Invalid model inputs");
        for (int row = 0; row < count; ++row) {
            auto bytes = static_cast<jbyteArray>(env->GetObjectArrayElement(texts, row));
            std::string text = utf8(env, bytes);
            env->DeleteLocalRef(bytes);
            std::vector<int> pieces;
            if (!tokenizer.Encode(text, &pieces).ok()) throw std::runtime_error("Tokenization failed");
            const size_t length = fullContent ? std::max(size_t(1), pieces.size()) : size_t(1);
            float* pooled = result.data() + row * 384;
            for (size_t offset = 0; offset < length; offset += 62) {
            std::vector<int64_t> ids{0};
            for (size_t p = offset; p < pieces.size(); ++p) {
                const int piece = pieces[p];
                if (ids.size() >= 63) break;
                ids.push_back(piece == 0 ? 3 : piece + 1);
            }
            ids.push_back(2);
            std::vector<int64_t> masks(ids.size(), 1), types(ids.size(), 0);
            const int64_t dims[] = {1, static_cast<int64_t>(ids.size())};
            Tensors tensors;
            for (auto* data : {&ids, &masks, &types}) {
                if (tensors.inputs.size() == inputCount) break;
                OrtValue* value = nullptr;
                check(api()->CreateTensorWithDataAsOrtValue(state.memory, data->data(),
                    data->size() * sizeof(int64_t), dims, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &value));
                tensors.inputs.push_back(value);
            }
            const char* names[] = {"input_ids", "attention_mask", "token_type_ids"};
            const char* outputNames[] = {"last_hidden_state"};
            check(api()->Run(state.session, nullptr, names, tensors.inputs.data(), inputCount,
                outputNames, 1, &tensors.output));
            check(api()->GetTensorTypeAndShape(tensors.output, &tensors.shape));
            size_t rank;
            check(api()->GetDimensionsCount(tensors.shape, &rank));
            if (rank != 3) throw std::runtime_error("Invalid embedding rank");
            int64_t shape[3];
            check(api()->GetDimensions(tensors.shape, shape, 3));
            if (shape[0] != 1 || shape[1] != static_cast<int64_t>(ids.size()) || shape[2] != 384)
                throw std::runtime_error("Invalid embedding dimensions");
            float* output;
            check(api()->GetTensorMutableData(tensors.output, reinterpret_cast<void**>(&output)));
            float vector[384] = {};
            double norm = 0;
            for (int d = 0; d < 384; ++d) {
                for (size_t t = 0; t < ids.size(); ++t) vector[d] += output[t * 384 + d] / ids.size();
                norm += vector[d] * vector[d];
            }
            if (!std::isfinite(norm) || norm < 1e-12) throw std::runtime_error("Invalid embedding values");
            for (int d = 0; d < 384; ++d) pooled[d] += vector[d] / std::sqrt(norm) * (fullContent ? ids.size() - 2 : 1);
            }
            double pooledNorm = 0;
            for (int d = 0; d < 384; ++d) pooledNorm += pooled[d] * pooled[d];
            if (!std::isfinite(pooledNorm) || pooledNorm < 1e-12) throw std::runtime_error("Invalid pooled embedding");
            for (int d = 0; d < 384; ++d) pooled[d] /= std::sqrt(pooledNorm);
        }
        auto array = env->NewFloatArray(result.size());
        if (array) env->SetFloatArrayRegion(array, 0, result.size(), result.data());
        return array;
    } catch (const std::exception& error) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
        return nullptr;
    }
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_locusable_admh_symbols_EmbeddingNative_encode(
    JNIEnv* env, jobject, jbyteArray model, jbyteArray tokenizer, jobjectArray texts) {
    return encode(env, model, tokenizer, texts, false);
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_locusable_admh_symbols_EmbeddingNative_encodeContent(
    JNIEnv* env, jobject, jbyteArray model, jbyteArray tokenizer, jobjectArray texts) {
    return encode(env, model, tokenizer, texts, true);
}

extern "C" JNIEXPORT void JNICALL
Java_com_locusable_admh_symbols_EmbeddingNative_release(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> guard(modelMutex);
    cachedModel.reset();
}
