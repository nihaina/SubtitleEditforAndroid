#include "speech_ort.h"
#include "kaldi-native-fbank/csrc/feature-fbank.h"
#include <array>
#include <cstring>
#include <dlfcn.h>
#include <fstream>
#include <sstream>
#include <mutex>

namespace speech {
namespace {
constexpr int classes = 25055;
constexpr int channels = 560;
constexpr int control = 4;
struct Sense final : Engine {
    int32_t language;
    int32_t itn = 14;
    Session session;
    std::array<float, 18 * channels> frontend{};
    void* htp = nullptr;
    int limit = 0;
    using Open = void* (*)(void*, size_t, int, char*, size_t);
    using Run = bool (*)(void*, const float*, int, float, float*);
    using Close = void (*)(void*);
    Run execute = nullptr;
    Close dispose = nullptr;
    std::mutex mutex;
    vector<float> htpScores;

    Sense(const string& path, const string& aux, int lang, int workers, int seconds, void* binary,
          size_t bytes)
        : language(lang) {
        check(lang >= 0 && lang < 16, "Invalid language");
        if (seconds) {
            limit = seconds == 5 ? 87 : seconds == 8 ? 137 : seconds == 10 ? 171 : 0;
            check(limit && binary, "Invalid SenseVoice window");
            std::ifstream in(aux, std::ios::binary);
            check(bool(in.read(reinterpret_cast<char*>(frontend.data()), sizeof(frontend))),
                  "Missing SenseVoice frontend");
            static void* lib = dlopen("libsubtitleedit_funasr_qnn.so", RTLD_NOW | RTLD_LOCAL);
            check(lib, "Missing QNN runtime");
            auto create = reinterpret_cast<Open>(dlsym(lib, "sensevoice_qnn_open"));
            execute = reinterpret_cast<Run>(dlsym(lib, "funasr_qnn_run"));
            dispose = reinterpret_cast<Close>(dlsym(lib, "funasr_qnn_close"));
            check(create && execute && dispose, "Invalid speech HTP bridge");
            htpScores.resize(limit * classes);
            char message[260]{};
            htp = create(binary, bytes, seconds, message, sizeof(message));
            check(htp, message);
        } else {
            session = open(path, workers);
            auto md = session->GetModelMetadata();
            Ort::AllocatorWithDefaultOptions allocator;
            auto read = [&](const char* key, int off) {
                auto field = md.LookupCustomMetadataMapAllocated(key, allocator);
                check(bool(field), "Missing SenseVoice CMVN");
                std::istringstream src(field.get());
                string item;
                for (int i = 0; i < channels; ++i) {
                    check(bool(std::getline(src, item, ',')), "Incomplete CMVN");
                    frontend[off + i] = std::stof(item);
                }
            };
            read("neg_mean", 0);
            read("inv_stddev", channels);
        }
    }
    ~Sense() override {
        if (htp)
            dispose(htp);
    }

    Result recognize(vector<float>& pcm, const Cancellation& cancel) override {
        if (pcm.size() < 400)
            return {};
        for (float& v : pcm)
            v *= 32768.f;
        knf::FbankOptions cfg;
        auto& frame = cfg.frame_opts;
        frame.dither = 0;
        frame.snip_edges = true;
        frame.samp_freq = 16000;
        frame.window_type = "hamming";
        cfg.mel_opts.num_bins = 80;
        cfg.mel_opts.low_freq = 20;
        cfg.mel_opts.high_freq = 0;
        const int n = knf::NumFrames(pcm.size(), frame);
        if (n <= 0)
            return {};
        int32_t rows = (n + 5) / 6;
        check(!htp || rows + control <= limit, "SenseVoice HTP input too long");
        knf::FbankComputer fbank(cfg);
        knf::FeatureWindowFunction window(frame);
        vector<float> features(n * 80), w;
        for (int i = 0; i < n; ++i) {
            std::fill(w.begin(), w.end(), 0.f); // FFT mutates the zero-padded tail.
            knf::ExtractWindow(0, pcm, i, frame, window, &w);
            fbank.Compute(0, 1, &w, features.data() + 80 * i);
        }
        vector<float> x((rows + (htp ? control : 0)) * channels);
        int offset = 0;
        if (htp) {
            for (int prompt : {language, 1, 2, itn}) {
                std::copy_n(frontend.data() + (2 + prompt) * channels, channels, x.data() + offset);
                offset += channels;
            }
        }
        for (int r = 0; r < rows; ++r) {
            for (int j = 0; j < 7; ++j) {
                auto* mel = features.data() + 80 * std::clamp(6 * r + j - 3, 0, n - 1);
                for (int b = 0; b < 80; ++b) {
                    int i = 80 * j + b;
                    x[offset++] = (mel[b] + frontend[i]) * frontend[channels + i];
                }
            }
        }
        cancel();
        const int count = rows + control;
        if (htp) {
            std::lock_guard<std::mutex> guard(mutex);
            check(execute(htp, x.data(), count, -120.f, htpScores.data()), "SenseVoice HTP execution failed");
            return greedy(htpScores.data(), count, classes, 0);
        }
        Value inputs[] = {tensor(x.data(), x.size(), {1, rows, channels}), tensor(&rows, 1, {1}),
                          tensor(&language, 1, {1}), tensor(&itn, 1, {1})};
        const char* names[] = {"x", "x_length", "language", "text_norm"};
        const char* outputs[] = {"logits"};
        auto r = session->Run(Ort::RunOptions{nullptr}, names, inputs, 4, outputs, 1);
        return greedy(floats(r[0], size_t(count) * classes), count, classes, 0);
    }
};
} // namespace
Engine* openSense(const string& model, const string& frontend, int language, int workers, int seconds,
                  void* binary, size_t size) {
    return new Sense(model, frontend, language, workers, seconds, binary, size);
}
} // namespace speech
