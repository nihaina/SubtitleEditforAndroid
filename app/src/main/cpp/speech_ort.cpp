#include "speech_ort.h"
#include <cstdlib>
#include <dlfcn.h>
#include <mutex>

namespace speech {
void prepareOrt() {
    static std::once_flag once;
    std::call_once(once, [] {
        void* lib = dlopen("libonnxruntime.so", RTLD_NOW | RTLD_LOCAL);
        check(lib, "Cannot load ONNX Runtime");
        auto getApi = reinterpret_cast<decltype(&OrtGetApiBase)>(dlsym(lib, "OrtGetApiBase"));
        check(getApi, "Missing ONNX Runtime entry point");
        auto api = getApi()->GetApi(ORT_API_VERSION);
        check(api, "Incompatible ONNX Runtime");
        Ort::InitApi(api);
    });
}

Session open(const string& path, int workers) {
    static Ort::Env env(ORT_LOGGING_LEVEL_WARNING, "Speech");
    Ort::SessionOptions opts;
    opts.SetIntraOpNumThreads(std::clamp(workers, 1, 8));
    opts.SetInterOpNumThreads(1);
    return std::make_unique<Ort::Session>(env, path.c_str(), opts);
}

const float* floats(const Value& v, size_t count) {
    auto t = v.GetTensorTypeAndShapeInfo();
    check(t.GetElementType() == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT && t.GetElementCount() == count,
          "Unexpected speech tensor");
    return v.GetTensorData<float>();
}

template <class R, class F> R safe(JNIEnv* env, F fn) {
    try {
        return fn();
    } catch (const std::exception& ex) {
        if (!env->ExceptionCheck())
            env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), ex.what());
        return R{};
    }
}

string path(JNIEnv* env, jbyteArray input) {
    if (!input)
        return {};
    string out(env->GetArrayLength(input), '\0');
    env->GetByteArrayRegion(input, 0, out.size(), reinterpret_cast<jbyte*>(out.data()));
    check(!env->ExceptionCheck() && out.find('\0') == string::npos, "Invalid model path");
    return out;
}

Result ints(JNIEnv* env, jintArray input) {
    if (!input)
        return {};
    Result out(env->GetArrayLength(input));
    if (!out.empty())
        env->GetIntArrayRegion(input, 0, out.size(), out.data());
    check(!env->ExceptionCheck(), "Invalid token array");
    return out;
}

#define API(type, method)                                                                                    \
    extern "C" JNIEXPORT type JNICALL Java_com_subtitleedit_util_asr_SpeechNative_##method
API(jlong, sense)
(JNIEnv* e, jobject, jbyteArray file, jbyteArray aux, jint lang, jint workers, jint seconds, jobject binary) {
    return safe<jlong>(e, [&] {
        prepareOrt();
        void* ptr = binary ? e->GetDirectBufferAddress(binary) : nullptr;
        jlong n = binary ? e->GetDirectBufferCapacity(binary) : 0;
        check(!seconds || (ptr && n > 0 && n <= INT32_MAX), "Missing HTP binary");
        return reinterpret_cast<jlong>(
            openSense(path(e, file), path(e, aux), lang, workers, seconds, ptr, n));
    });
}
API(jlong, nemo)
(JNIEnv* e, jobject, jbyteArray enc, jbyteArray dec, jbyteArray join, jint mode, jint workers,
 jintArray phrases, jfloat score) {
    return safe<jlong>(e, [&] {
        prepareOrt();
        return reinterpret_cast<jlong>(
            openNemo(path(e, enc), path(e, dec), path(e, join), mode, workers, ints(e, phrases), score));
    });
}
API(jlong, qwen)
(JNIEnv* e, jobject, jbyteArray front, jbyteArray enc, jbyteArray dec, jint workers, jintArray prefix,
 jintArray suffix, jint maxTokens, jint maxLength) {
    return safe<jlong>(e, [&] {
        prepareOrt();
        return reinterpret_cast<jlong>(
            openQwen(path(e, front), path(e, enc), path(e, dec), workers, ints(e, prefix), ints(e, suffix),
                     maxTokens, maxLength));
    });
}
API(jintArray, run)(JNIEnv* e, jobject, jlong handle, jfloatArray audio, jobject callback) {
    return safe<jintArray>(e, [&]() -> jintArray {
        check(handle && audio && callback, "Speech decoder is closed");
        int n = e->GetArrayLength(audio);
        check(n > 0 && n <= 16000 * 120, "Unsupported input length");
        vector<float> pcm(n);
        e->GetFloatArrayRegion(audio, 0, n, pcm.data());
        check(!e->ExceptionCheck(), "Cannot access PCM");
        Cancellation cancel{e, callback, e->GetMethodID(e->GetObjectClass(callback), "check", "()V")};
        check(cancel.method, "Cancellation callback missing");
        cancel();
        Result r = reinterpret_cast<Engine*>(handle)->recognize(pcm, cancel);
        cancel();
        auto out = e->NewIntArray(r.size());
        if (out && !r.empty())
            e->SetIntArrayRegion(out, 0, r.size(), r.data());
        return out;
    });
}
API(void, close)(JNIEnv*, jobject, jlong handle) { delete reinterpret_cast<Engine*>(handle); }

API(void, addAdspDirectory)(JNIEnv* e, jobject, jbyteArray dir) {
    safe<int>(e, [&] {
        static std::mutex lock;
        std::lock_guard<std::mutex> guard(lock);
        string value = path(e, dir);
        check(!value.empty() && value.front() == '/' && value.find(';') == string::npos,
              "Invalid ADSP directory");
        const char* current = std::getenv("ADSP_LIBRARY_PATH");
        if (current && *current) {
            if ((";" + string(current) + ";").find(";" + value + ";") != string::npos)
                return 0;
            value += ";";
            value += current;
        }
        check(setenv("ADSP_LIBRARY_PATH", value.c_str(), 1) == 0, "Cannot configure ADSP path");
        return 0;
    });
}
} // namespace speech
