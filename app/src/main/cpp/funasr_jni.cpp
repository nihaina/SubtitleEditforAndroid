// Fun-ASR-Nano v1.1.0 CPU execution. Only sessions are shared between lanes.
#define ORT_API_MANUAL_INIT
#include <onnxruntime_cxx_api.h>
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <limits>
#include <memory>
#include <cstdint>
#include <mutex>
#include <numeric>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
using Clock = std::chrono::steady_clock;
using Tensor = Ort::Value;
constexpr int hidden = 1024, kvCount = 56, vocab = 151936, eos = 151645;
constexpr int classes = 60515, blank = classes - 1;
constexpr float negInf = -std::numeric_limits<float>::infinity();

void require(bool ok, const char* message) {
    if (!ok) throw std::runtime_error(message);
}

void initOrt() {
    static std::once_flag once;
    std::call_once(once, [] {
        // The API table remains in use for the lifetime of the process.
        static void* library = dlopen("libonnxruntime.so", RTLD_NOW | RTLD_LOCAL);
        require(library, "ONNX Runtime unavailable");
        auto base = reinterpret_cast<decltype(&OrtGetApiBase)>(dlsym(library, "OrtGetApiBase"));
        require(base, "Missing OrtGetApiBase");
        const auto* api = base()->GetApi(ORT_API_VERSION);
        require(api, "Unsupported ONNX Runtime API");
        Ort::InitApi(api);
    });
}

template<class Return, class F>
Return guard(JNIEnv* env, F fn) {
    try {
        return fn();
    } catch (const std::exception& e) {
        // In particular, never replace a pending CancellationException.
        if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
    }
    return Return{};
}

struct Cancel {
    JNIEnv* env;
    jobject callback;
    jmethodID check;
    Cancel(JNIEnv* e, jobject o) : env(e), callback(o),
        check(e->GetMethodID(e->GetObjectClass(o), "check", "()V")) {
        require(check, "Cancellation callback unavailable");
    }
    void operator()() const {
        env->CallVoidMethod(callback, check);
        require(!env->ExceptionCheck(), "Cancelled");
    }
};

jintArray toJava(JNIEnv* env, const std::vector<jint>& ids) {
    auto a = env->NewIntArray(static_cast<jsize>(ids.size()));
    if (a && !ids.empty()) env->SetIntArrayRegion(a, 0, ids.size(), ids.data());
    return a;
}

template<class T>
T& handle(jlong address) {
    require(address != 0, "Fun-ASR-Nano closed");
    return *reinterpret_cast<T*>(address);
}

template<class T>
Tensor view(T* data, size_t count, std::initializer_list<int64_t> shape) {
    static const auto cpu = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
    return Tensor::CreateTensor<T>(cpu, data, count, shape.begin(), shape.size());
}

const float* floats(const Tensor& tensor, size_t count) {
    auto info = tensor.GetTensorTypeAndShapeInfo();
    require(info.GetElementType() == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT &&
            info.GetElementCount() == count, "Unexpected Fun-ASR-Nano tensor");
    return tensor.GetTensorData<float>();
}

Tensor runOne(Ort::Session& session, const char* input, const Tensor& tensor, const char* output) {
    Tensor result(nullptr);
    session.Run(Ort::RunOptions{nullptr}, &input, &tensor, 1, &output, &result, 1);
    return result;
}

// The small ABI adapter is packaged only in the arm64 QNN flavor.
class HtpEncoder {
    using Open = void* (*)(void*, size_t, char*, size_t);
    using Run = bool (*)(void*, const float*, int, float, float*);
    using Close = void (*)(void*);
    Run run_ = nullptr;
    Close close_ = nullptr;
    void* state_ = nullptr;
    const float pad_;
public:
    HtpEncoder(void* buffer, size_t length, float pad) : pad_(pad) {
        static void* library = dlopen("libsubtitleedit_funasr_qnn.so", RTLD_NOW | RTLD_LOCAL);
        require(library, "Missing FunASR QNN runtime");
        auto create = reinterpret_cast<Open>(dlsym(library, "funasr_qnn_open"));
        run_ = reinterpret_cast<Run>(dlsym(library, "funasr_qnn_run"));
        close_ = reinterpret_cast<Close>(dlsym(library, "funasr_qnn_close"));
        require(create && run_ && close_, "Invalid FunASR QNN runtime");
        char error[256]{};
        state_ = create(buffer, length, error, sizeof(error));
        require(state_, error);
    }
    ~HtpEncoder() { if (state_) close_(state_); }
    bool run(const float* input, int rows, float* output) {
        return run_(state_, input, rows, pad_, output);
    }
};

struct Engine {
    std::unique_ptr<HtpEncoder> htp;
    std::mutex htpMutex;
    const bool htpSerial;
    Ort::Env env{ORT_LOGGING_LEVEL_WARNING, "FunASR"};
    enum Component { AudioEncoder, AudioAdaptor, CtcDecoder, Embedding, Prefill, Decode, Count };
    using Paths = std::array<std::string, Count>;
    Paths paths;
    Ort::SessionOptions options;
    Ort::Session encoder{nullptr}, adaptor{nullptr}, embedding{nullptr}, prefill{nullptr},
        decode{nullptr}, ctc{nullptr};
    std::once_flag ctcOnce;
    bool patched = false;
    std::array<std::string, kvCount * 2> names;
    std::array<const char*, 3 + kvCount> inputs{"inputs_embeds", "attention_mask", "position_ids"};
    std::array<const char*, 1 + kvCount> first{"next_token_logits"}, next{"next_token_logits"};

    Ort::Session open(Component component) {
        return Ort::Session(env, paths[component].c_str(), options);
    }

    Engine(Paths files, int threads, const std::vector<jbyte>& graph,
           void* binary, size_t length, float pad) : htpSerial(binary != nullptr), paths(std::move(files)) {
        options.SetIntraOpNumThreads(threads).SetInterOpNumThreads(1);
        if (binary) htp = std::make_unique<HtpEncoder>(binary, length, pad);
        else encoder = open(AudioEncoder);
        adaptor = open(AudioAdaptor);
        embedding = open(Embedding);
        if (!graph.empty()) {
            try {
                auto opt = options.Clone();
                auto dir = paths[Prefill].substr(0, paths[Prefill].rfind('/'));
                opt.AddConfigEntry("session.model_external_initializers_file_folder_path", dir.c_str());
                prefill = Ort::Session(env, graph.data(), graph.size(), opt);
                patched = true;
            } catch (const Ort::Exception& e) {
                __android_log_print(ANDROID_LOG_WARN, "FunASR", "Original prefill: %s", e.what());
            }
        }
        if (!patched) prefill = open(Prefill);
        decode = open(Decode);
        for (int i = 0; i < kvCount; ++i) {
            auto suffix = (i % 2 ? "value_" : "key_") + std::to_string(i / 2);
            names[i] = "past_" + suffix;
            names[i + kvCount] = "present_" + suffix;
            inputs[3 + i] = first[1 + i] = names[i].c_str();
            next[1 + i] = names[i + kvCount].c_str();
        }
    }
};

// One contiguous allocation per bank. Only the active prefix of each view is
// visible to ORT. Concat needs distinct input/output storage at every step.
struct Bank {
    size_t capacity = 0;
    std::unique_ptr<float[]> data;
    void bind(std::vector<Tensor>& outputs, int length) {
        if (capacity < static_cast<size_t>(length)) {
            size_t rounded = (length + 15) / 16 * 16;
            data.reset(new float[rounded * kvCount * hidden]);
            capacity = rounded;
        }
        size_t stride = static_cast<size_t>(length) * hidden;
        for (int i = 0; i < kvCount; ++i)
            outputs[1+i] = view(data.get() + i * stride, stride, {1, 8, length, 128});
    }
};

struct Lane {
    Engine& engine;
    bool reuse;
    Bank banks[2];
    std::vector<float> attention, mask, features;
    std::vector<float> logits = std::vector<float>(vocab);
    std::vector<int64_t> positions, ids;
    std::vector<double> scores, nextScores;
    std::vector<uint8_t> back;
    std::vector<Tensor> inputs, outputs;
    Lane(Engine& e, bool cache) : engine(e), reuse(cache) {
        for (int i = 0; i < 3 + kvCount; ++i) inputs.emplace_back(nullptr);
        for (int i = 0; i < 1 + kvCount; ++i) outputs.emplace_back(nullptr);
    }

    void resetViews() {
        for (auto& t : inputs) t = Tensor{nullptr};
        for (auto& t : outputs) t = Tensor{nullptr};
    }

    int step(bool first, int length) {
        auto& session = first ? engine.prefill : engine.decode;
        auto& names = first ? engine.first : engine.next;
        auto run = [&] {
            session.Run(Ort::RunOptions{nullptr}, engine.inputs.data(), inputs.data(),
                        first ? 3 : inputs.size(), names.data(), outputs.data(), outputs.size());
        };
        outputs[0] = view(logits.data(), logits.size(), {1, vocab});
        if (reuse) {
            try {
                banks[length % 2].bind(outputs, length);
                run();
            } catch (const std::exception& e) {
                // The previous bank still owns the inputs. Retry only this step.
                for (int i = 1; i <= kvCount; ++i) outputs[i] = Tensor{nullptr};
                banks[length % 2] = Bank{};
                reuse = false;
                __android_log_print(ANDROID_LOG_WARN, "FunASR", "ORT allocated KV: %s", e.what());
            }
        }
        if (!reuse) run();
        int bestId = 0;
        float best = negInf;
        for (int i = 0; i < vocab; ++i) {
            if (logits[i] > best) { best = logits[i]; bestId = i; }
        }
        return bestId;
    }
};

// An outer segment survives the optional padded retry on the same lane.
// No lane-local tensor view is held across a return to Kotlin.
struct Segment {
    Lane& lane;
    std::vector<float> htpOutput;
    Tensor encoder{nullptr}, audio{nullptr}, ctc{nullptr};
    int audioTokens, frames = 0;

    Segment(Lane& l, int rows, const Cancel& cancel) : lane(l), audioTokens((rows + 7) / 8) {
        auto fbank = view(lane.features.data(), lane.features.size(), {1, rows, 560});
        auto& engine = lane.engine;
        if (engine.htp) {
            require(rows <= 133, "FunASR QNN segment exceeds 8 seconds");
            htpOutput.resize(133 * 512);
            if (engine.htp->run(lane.features.data(), rows, htpOutput.data())) {
                encoder = view(htpOutput.data(), rows * 512, {1, rows, 512});
            } else {
                __android_log_print(ANDROID_LOG_WARN, "FunASR", "HTP execution failed, switching to CPU");
                engine.encoder = engine.open(Engine::AudioEncoder);
                engine.htp.reset();
            }
        }
        if (!encoder) encoder = runOne(engine.encoder, "fbank", fbank, "encoder_out");
        cancel();
        audio = runOne(lane.engine.adaptor, "encoder_out", encoder, "audio_embeddings");
    }

    std::vector<jint> generate(int offset, const Cancel& cancel, jlongArray times) {
        auto& l = lane;
        auto& e = l.engine;
        const int n = static_cast<int>(l.ids.size());
        require(n > 0 && n <= 4096 && offset >= 0 && offset <= n - audioTokens, "Invalid prompt");
        const auto start = Clock::now();
        struct Cleanup {
            Lane& lane;
            ~Cleanup() { lane.resetViews(); }
        } cleanup{l};
        auto ids = view(l.ids.data(), n, {1, n});
        auto input = runOne(e.embedding, "input_ids", ids, "inputs_embeds");
        floats(input, size_t(n) * hidden);
        auto info = audio.GetTensorTypeAndShapeInfo();
        require(info.GetElementType() == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT &&
                info.GetElementCount() >= size_t(audioTokens) * hidden, "Invalid audio embeddings");
        std::copy_n(audio.GetTensorData<float>(), audioTokens * hidden,
                    input.GetTensorMutableData<float>() + offset * hidden);
        l.attention.resize(n * n);
        for (int row = 0; row < n; ++row) {
            float* p = l.attention.data() + row * n;
            std::fill(p, p + row + 1, 0.f);
            std::fill(p + row + 1, p + n, -std::numeric_limits<float>::max());
        }
        l.positions.resize(n);
        std::iota(l.positions.begin(), l.positions.end(), int64_t{0});
        l.inputs[0] = std::move(input);
        l.inputs[1] = view(l.attention.data(), n * n, {1, 1, n, n});
        l.inputs[2] = view(l.positions.data(), n, {1, n});
        int64_t id = l.step(true, n);
        const auto split = Clock::now();
        std::vector<jint> result;
        l.mask.resize(n + 512, 0.f);
        auto token = view(&id, 1, {1, 1});
        int64_t pos = n;
        l.inputs[2] = view(&pos, 1, {1, 1});
        for (int step = 0; step < 512; ++step, ++pos) {
            cancel();
            if (id == eos) break;
            result.push_back(static_cast<jint>(id));
            l.inputs[0] = runOne(e.embedding, "input_ids", token, "inputs_embeds");
            l.inputs[1] = view(l.mask.data(), pos + 1, {1, 1, 1, pos + 1});
            for (int i = 0; i < kvCount; ++i) l.inputs[3+i] = std::move(l.outputs[1+i]);
            id = l.step(false, static_cast<int>(pos + 1));
        }
        if (times) {
            using Ns = std::chrono::nanoseconds;
            jlong values[] = {std::chrono::duration_cast<Ns>(split-start).count(),
                              std::chrono::duration_cast<Ns>(Clock::now()-split).count()};
            cancel.env->SetLongArrayRegion(times, 0, 2, values);
        }
        return result;
    }

    void loadCtc() {
        auto& e = lane.engine;
        std::call_once(e.ctcOnce, [&] { e.ctc = e.open(Engine::CtcDecoder); });
        ctc = runOne(e.ctc, "encoder_out", encoder, "ctc_logits");
        auto shape = ctc.GetTensorTypeAndShapeInfo().GetShape();
        require(shape.size() == 3 && shape[0] == 1 && shape[1] > 0 && shape[1] <= 4096 &&
                shape[2] == classes, "Fun-ASR-Nano CTC 输出维度无效");
        frames = static_cast<int>(shape[1]);
        floats(ctc, size_t(frames) * classes);
    }
};

std::vector<jint> greedy(const float* logits, int frames, const Cancel& cancel) {
    std::vector<jint> ids;
    int previous = blank;
    for (int f = 0; f < frames; ++f, logits += classes) {
        cancel();
        int best = 0;
        for (int i = 1; i < classes; ++i) if (logits[i] > logits[best]) best = i;
        if (best != blank && best != previous) ids.push_back(best);
        previous = best;
    }
    return ids;
}

// As in FunAsrNanoCtcAlignment, ties prefer staying, then moving one state.
// Only the predecessor distance (0..2) needs to survive each frame.
std::vector<jint> align(Lane& lane, const float* logits, int frames,
                        const std::vector<jint>& ids, const Cancel& cancel) {
    const int n = static_cast<int>(ids.size());
    require(n > 0 && n <= frames, "音频过短，无法对齐识别文本");
    const int count = 2 * n + 1;
    std::vector<int> states(count, blank);
    int minimum = n;
    for (int i = 0; i < n; ++i) {
        require(ids[i] >= 0 && ids[i] < classes, "Invalid CTC token");
        states[2*i+1] = ids[i];
        if (i && ids[i] == ids[i-1]) ++minimum;
    }
    require(minimum <= frames, "音频过短，无法对齐识别文本");
    auto& scores = lane.scores;
    auto& next = lane.nextScores;
    auto& back = lane.back;
    scores.assign(count, negInf);
    next.resize(count);
    back.resize(size_t(frames) * count);
    scores[0] = logits[blank];
    scores[1] = logits[states[1]];
    for (int f = 1; f < frames; ++f) {
        cancel();
        for (int s = 0; s < count; ++s) {
            double best = scores[s];
            uint8_t distance = 0;
            if (s > 0 && scores[s-1] > best) { best = scores[s-1]; distance = 1; }
            if (s > 1 && states[s] != blank && states[s] != states[s-2] && scores[s-2] > best) {
                best = scores[s-2];
                distance = 2;
            }
            next[s] = std::isfinite(best) ? best + logits[f * classes + states[s]] : negInf;
            back[f * count + s] = distance;
        }
        scores.swap(next);
    }
    int s = scores[count-2] > scores[count-1] ? count-2 : count-1;
    require(std::isfinite(scores[s]), "无法对齐识别文本");
    std::vector<jint> bounds(2*n, -1);
    for (int f = frames-1; f >= 0; --f) {
        cancel();
        if (s % 2) {
            bounds[s-1] = f;
            if (bounds[s] < 0) bounds[s] = f + 1;
        }
        if (f) s -= back[f * count + s];
    }
    require(std::find(bounds.begin(), bounds.end(), -1) == bounds.end(), "CTC 未为每个 token 分配帧");
    return bounds;
}
} // namespace

#define FUN_JNI(type, name) extern "C" JNIEXPORT type JNICALL Java_com_subtitleedit_util_FunAsrNative_##name

FUN_JNI(jlong, open)(JNIEnv* env, jobject, jobjectArray paths, jint threads, jbyteArray patch, jobject binary, jfloat pad) {
    return guard<jlong>(env, [&] {
        initOrt();
        require(paths && env->GetArrayLength(paths) == Engine::Count, "Missing FunASR components");
        Engine::Paths files;
        for (size_t i = 0; i < files.size(); ++i) {
            auto path = static_cast<jbyteArray>(env->GetObjectArrayElement(paths, i));
            require(path && !env->ExceptionCheck(), "Missing FunASR graph");
            auto& name = files[i];
            name.resize(env->GetArrayLength(path));
            env->GetByteArrayRegion(path, 0, name.size(), reinterpret_cast<jbyte*>(name.data()));
            env->DeleteLocalRef(path);
            require(!env->ExceptionCheck() && !name.empty() && name.find('\0') == std::string::npos,
                    "Invalid FunASR graph path");
        }
        std::vector<jbyte> graph(patch ? env->GetArrayLength(patch) : 0);
        if (patch) env->GetByteArrayRegion(patch, 0, graph.size(), graph.data());
        require(!env->ExceptionCheck(), "Invalid model path");
        auto* data = binary ? env->GetDirectBufferAddress(binary) : nullptr;
        const auto size = binary ? env->GetDirectBufferCapacity(binary) : 0;
        require(!binary || (data && size > 0), "Invalid QNN model buffer");
        return reinterpret_cast<jlong>(new Engine(std::move(files), threads, graph, data, size, pad));
    });
}

FUN_JNI(jboolean, patched)(JNIEnv* env, jobject, jlong engine) {
    return guard<jboolean>(env, [&] { return handle<Engine>(engine).patched; });
}
FUN_JNI(jlong, lane)(JNIEnv* env, jobject, jlong engine, jboolean reuse) {
    return guard<jlong>(env, [&] { return reinterpret_cast<jlong>(new Lane(handle<Engine>(engine), reuse)); });
}
FUN_JNI(jboolean, reusing)(JNIEnv* env, jobject, jlong lane) {
    return guard<jboolean>(env, [&] { return handle<Lane>(lane).reuse; });
}
FUN_JNI(jlong, encode)(JNIEnv* env, jobject, jlong address, jfloatArray features, jobject callback) {
    return guard<jlong>(env, [&] {
        auto& lane = handle<Lane>(address);
        // A nested retry may use lane 0 while the next window is being prepared.
        // Only the feature scratch space and HTP context need serialization.
        std::unique_lock<std::mutex> lock(lane.engine.htpMutex, std::defer_lock);
        if (lane.engine.htpSerial) lock.lock();
        int size = env->GetArrayLength(features);
        require(size > 0 && size % 560 == 0, "Invalid fbank size");
        lane.features.resize(size);
        env->GetFloatArrayRegion(features, 0, size, lane.features.data());
        return reinterpret_cast<jlong>(new Segment(lane, size / 560, Cancel(env, callback)));
    });
}
FUN_JNI(jintArray, generate)(JNIEnv* env, jobject, jlong address, jlongArray ids,
                             jint offset, jobject callback, jlongArray times) {
    return guard<jintArray>(env, [&] {
        auto& segment = handle<Segment>(address);
        auto& values = segment.lane.ids;
        values.resize(env->GetArrayLength(ids));
        static_assert(sizeof(jlong) == sizeof(int64_t));
        env->GetLongArrayRegion(ids, 0, values.size(), reinterpret_cast<jlong*>(values.data()));
        return toJava(env, segment.generate(offset, Cancel(env, callback), times));
    });
}
FUN_JNI(jint, ctc)(JNIEnv* env, jobject, jlong address) {
    return guard<jint>(env, [&] {
        auto& s = handle<Segment>(address);
        s.loadCtc();
        return s.frames;
    });
}
FUN_JNI(jfloatArray, copyCtc)(JNIEnv* env, jobject, jlong address) {
    return guard<jfloatArray>(env, [&] {
        auto& s = handle<Segment>(address);
        require(s.frames > 0, "Missing CTC");
        auto out = env->NewFloatArray(s.frames * classes);
        if (out) env->SetFloatArrayRegion(out, 0, s.frames * classes, s.ctc.GetTensorData<float>());
        return out;
    });
}
FUN_JNI(jintArray, greedy)(JNIEnv* env, jobject, jlong address, jobject callback) {
    return guard<jintArray>(env, [&] {
        auto& s = handle<Segment>(address);
        require(s.frames > 0, "Missing CTC");
        return toJava(env, greedy(s.ctc.GetTensorData<float>(), s.frames, Cancel(env, callback)));
    });
}
FUN_JNI(jintArray, align)(JNIEnv* env, jobject, jlong address, jintArray targets, jobject callback) {
    return guard<jintArray>(env, [&] {
        auto& s = handle<Segment>(address);
        std::vector<jint> ids(env->GetArrayLength(targets));
        env->GetIntArrayRegion(targets, 0, ids.size(), ids.data());
        require(s.frames > 0, "Missing CTC");
        return toJava(env, align(s.lane, s.ctc.GetTensorData<float>(), s.frames, ids, Cancel(env, callback)));
    });
}
FUN_JNI(void, end)(JNIEnv*, jobject, jlong segment) { delete reinterpret_cast<Segment*>(segment); }
FUN_JNI(void, releaseLane)(JNIEnv*, jobject, jlong lane) { delete reinterpret_cast<Lane*>(lane); }
FUN_JNI(void, close)(JNIEnv*, jobject, jlong engine) { delete reinterpret_cast<Engine*>(engine); }
