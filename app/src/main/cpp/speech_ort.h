#pragma once
#define ORT_API_MANUAL_INIT
#include <onnxruntime_cxx_api.h>
#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <limits>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

namespace speech {
using std::string;
using std::vector;
using Value = Ort::Value;
using Session = std::unique_ptr<Ort::Session>;
using Shape = vector<int64_t>;
using Result = vector<jint>;
inline void check(bool condition, const char* reason) {
    if (!condition)
        throw std::runtime_error(reason);
}
struct Cancellation {
    JNIEnv* env;
    jobject callback;
    jmethodID method;
    void operator()() const {
        env->CallVoidMethod(callback, method);
        if (env->ExceptionCheck())
            throw std::runtime_error("Cancelled");
    }
};

struct Engine {
    virtual ~Engine() = default;
    virtual Result recognize(vector<float>& pcm, const Cancellation& cancel) = 0;
};

Session open(const string& path, int workers);
const float* floats(const Value& v, size_t count);

template <class T> Value tensor(T* data, size_t count, const Shape& dims) {
    static const auto mem = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
    return Value::CreateTensor<T>(mem, data, count, dims.data(), dims.size());
}
inline int best(const float* values, int n) {
    int id = int(std::max_element(values, values + n) - values);
    check(std::isfinite(values[id]), "Invalid speech logits");
    return id;
}

// Encoded as a flat sequence of (vocabulary ID, first frame, duration in frames).
inline Result greedy(const float* logits, int frames, int classes, int blank) {
    Result r;
    int prev = blank;
    for (int t = 0; t < frames; ++t) {
        int id = best(logits + size_t(t) * classes, classes);
        if (id != blank) {
            if (id == prev)
                ++r.back();
            else
                r.insert(r.end(), {id, t, 1});
        }
        prev = id;
    }
    return r;
}

Engine* openSense(const string& model, const string& frontend, int language, int workers, int seconds,
                  void* binary, size_t size);
Engine* openNemo(const string& enc, const string& dec, const string& join, int mode, int workers,
                  const Result& words, float score);
Engine* openQwen(const string& frontend, const string& encoder, const string& decoder, int workers,
                  const Result& prefix, const Result& suffix, int maxTokens,
                 int maxLength);
} // namespace speech
