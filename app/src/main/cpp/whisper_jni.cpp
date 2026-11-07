#include <jni.h>
#include <whisper.h>
#include <algorithm>
#include <memory>
#include <string>
#include <vector>

struct Cancellation {
    JavaVM *vm;
    jobject flag;
    jmethodID get;
};
static bool is_cancelled(void *data) {
    auto *state = static_cast<Cancellation *>(data);
    JNIEnv *env = nullptr;
    bool attached = state->vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) == JNI_EDETACHED;
    if (attached && state->vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return true;
    bool result = env->CallBooleanMethod(state->flag, state->get);
    if (attached) state->vm->DetachCurrentThread();
    return result;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_locusable_cuip_speech_WhisperNative_transcribe(
        JNIEnv *env, jobject, jstring path, jfloatArray audio, jint threads, jobject cancelled) {
    const char *model = env->GetStringUTFChars(path, nullptr);
    if (!model) return nullptr;
    auto context_params = whisper_context_default_params();
    context_params.use_gpu = false;
    std::unique_ptr<whisper_context, decltype(&whisper_free)> context(
        whisper_init_from_file_with_params(model, context_params), whisper_free);
    env->ReleaseStringUTFChars(path, model);
    if (!context) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "无法加载语音模型，请重新下载");
        return nullptr;
    }
    const auto count = env->GetArrayLength(audio);
    std::vector<float> samples(count);
    env->GetFloatArrayRegion(audio, 0, count, samples.data());
    if (env->ExceptionCheck()) return nullptr;
    auto params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    JavaVM *vm;
    env->GetJavaVM(&vm);
    jobject flag = env->NewGlobalRef(cancelled);
    Cancellation cancellation{vm, flag, env->GetMethodID(env->GetObjectClass(cancelled), "get", "()Z")};
    params.abort_callback = is_cancelled;
    params.abort_callback_user_data = &cancellation;
    params.n_threads = std::clamp(static_cast<int>(threads), 1, 4);
    params.language = "zh";
    params.translate = false;
    params.no_context = true;
    params.no_timestamps = true;
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.initial_prompt = "以下是普通话语音，请使用简体中文记录。";
    int status = whisper_full(context.get(), params, samples.data(), count);
    env->DeleteGlobalRef(flag);
    if (status != 0) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "语音转写失败，请重试");
        return nullptr;
    }
    std::string result;
    for (int i = 0; i < whisper_full_n_segments(context.get()); ++i) {
        result += whisper_full_get_segment_text(context.get(), i);
    }
    auto bytes = env->NewByteArray(result.size());
    if (bytes) env->SetByteArrayRegion(bytes, 0, result.size(), reinterpret_cast<const jbyte *>(result.data()));
    return bytes;
}
