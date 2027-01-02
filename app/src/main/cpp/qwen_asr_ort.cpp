#include "speech_ort.h"
#include "kaldi-native-fbank/csrc/rfft.h"
#include <array>

namespace speech {
namespace {
constexpr int mel = 128;
constexpr int layers = 28;
constexpr int cacheCount = layers * 2;
constexpr int vocab = 151936;

// 400-point centered STFT with Slaney mel filters, matching the Qwen processor.
struct Frontend {
    std::array<float, 400> window{};
    std::array<vector<std::pair<int, float>>, mel> filters{};
    Frontend() {
        for (int i = 0; i < 400; ++i)
            window[i] = float(.5 - .5 * std::cos(2 * std::acos(-1.) * i / 400.));
        auto hz = [](int i) {
            double z = i * (15. + std::log(8.) * 27 / std::log(6.4)) / (mel + 1);
            return z < 15 ? z * 200. / 3 : 1000 * std::exp((z - 15) * std::log(6.4) / 27);
        };
        for (int j = 0; j < mel; ++j) {
            double l = hz(j), m = hz(j + 1), r = hz(j + 2);
            for (int i = 0; i <= 200; ++i) {
                double f = i * 40.;
                double a = std::min((f - l) / (m - l), (r - f) / (r - m));
                if (a > 0)
                    filters[j].emplace_back(i, float(a * 2 / (r - l)));
            }
        }
    }
    vector<float> extract(const vector<float>& x, int n, int width, int chunks) const {
        knf::Rfft fft(400);
        float frame[400], power[201];
        float high = -10.f;
        vector<float> out(size_t(chunks) * mel * width);
        for (int t = 0; t < n; ++t) {
            for (int i = 0; i < 400; ++i) {
                int j = std::abs(160 * t + i - 200);
                if (j >= int(x.size()))
                    j = 2 * int(x.size()) - 2 - j;
                frame[i] = x[j] * window[i];
            }
            fft.Compute(frame);
            power[0] = frame[0] * frame[0];
            power[200] = frame[1] * frame[1];
            for (int i = 1; i < 200; ++i)
                power[i] = frame[2 * i] * frame[2 * i] + frame[2 * i + 1] * frame[2 * i + 1];
            for (int j = 0; j < mel; ++j) {
                float total = 0.f;
                for (auto [i, w] : filters[j])
                    total += w * power[i];
                float value = std::log10(std::max(1e-10f, total));
                high = std::max(high, value);
                out[(t / 100 * mel + j) * width + t % 100] = value;
            }
        }
        for (int t = 0; t < n; ++t)
            for (int j = 0; j < mel; ++j) {
                auto& v = out[(t / 100 * mel + j) * width + t % 100];
                v = (std::max(v, high - 8.f) + 4.f) * .25f;
            }
        return out;
    }
};

struct Qwen final : Engine {
    Session front, enc, dec;
    Result prefix, suffix;
    int generated, context;
    Frontend melBank;
    vector<string> names;
    vector<const char*> in, out;
    Qwen(const string& frontend, const string& encoder, const string& decoder, int workers,
         const Result& before, const Result& after, int maximum, int limit)
        : front(open(frontend, workers)), enc(open(encoder, workers)), dec(open(decoder, workers)),
           prefix(before), suffix(after), generated(maximum),
          context(limit) {
        check(dec->GetInputCount() == 3 + cacheCount && dec->GetOutputCount() == 1 + cacheCount,
              "Invalid Qwen3-ASR decoder");
        check(maximum > 0 && maximum <= 512 && limit <= 2048 && limit >= 128 && !before.empty() &&
                  !after.empty(),
              "Invalid Qwen3-ASR context");
        for (int i = 0; i < layers; ++i) {
            names.push_back("key_" + std::to_string(i));
            names.push_back("value_" + std::to_string(i));
        }
        for (int j = 0; j < cacheCount; ++j)
            names.push_back("next_" + names[j]);
        in = {"input_ids", "audio", "indexes"};
        out = {"logits"};
        for (int j = 0; j < cacheCount; ++j) {
            in.push_back(names[j].c_str());
            out.push_back(names[cacheCount + j].c_str());
        }
    }

    Result recognize(vector<float>& pcm, const Cancellation& cancel) override {
        if (pcm.size() < 512)
            pcm.resize(512);
        int n = int(pcm.size() / 160);
        int width = std::min(100, n), chunks = (n + 99) / 100;
        int64_t m = n / 100 * 13 + (n % 100 + 7) / 8;
        const int prompt = int(prefix.size() + suffix.size() + m);
        check(prompt + generated <= context, "Input exceeds Qwen3-ASR context budget");
        vector<float> features = melBank.extract(pcm, n, width, chunks);
        Value inputs[] = {tensor(features.data(), features.size(), {chunks, 1, mel, width}),
                          tensor(&m, 1, {1})};
        const char* namesIn[] = {"chunks", "length"};
        const char* featuresOut[] = {"features"};
        const char* audioOut[] = {"audio"};
        auto options = Ort::RunOptions{nullptr};
        auto f = front->Run(options, namesIn, inputs, 2, featuresOut, 1);
        cancel();
        auto audio = enc->Run(options, featuresOut, f.data(), 1, audioOut, 1);
        auto shape = audio[0].GetTensorTypeAndShapeInfo().GetShape();
        check(shape.size() == 2 && shape[0] == m && (shape[1] == 1024 || shape[1] == 2048),
              "Invalid audio projection");
        vector<int64_t> ids(prefix.begin(), prefix.end());
        vector<int64_t> positions(m);
        for (int i = 0; i < m; ++i)
            positions[i] = int64_t(prefix.size()) + i;
        ids.insert(ids.end(), m, 151676);
        ids.insert(ids.end(), suffix.begin(), suffix.end());
        vector<Value> args;
        args.reserve(in.size());
        args.push_back(tensor(ids.data(), ids.size(), {prompt}));
        args.push_back(std::move(audio[0]));
        args.push_back(tensor(positions.data(), m, {m, 1}));
        float empty = 0;
        for (int j = 0; j < cacheCount; ++j)
            args.push_back(tensor(&empty, 0, {8, 0, 128}));
        Result result;
        for (int i = 0; i < generated; ++i) {
            cancel();
            auto values = dec->Run(options, in.data(), args.data(), args.size(), out.data(), out.size());
            const int id = best(floats(values[0], vocab), vocab);
            if (id == 151645 || id == 151643)
                break;
            result.push_back(id);
            args.clear();
            ids[0] = id;
            args.push_back(tensor(ids.data(), 1, {1}));
            args.push_back(tensor(&empty, 0, {0, shape[1]}));
            args.push_back(tensor(positions.data(), 0, {0, 1}));
            for (int j = 0; j < cacheCount; ++j)
                args.push_back(std::move(values[j + 1]));
        }
        return result;
    }
};
} // namespace
Engine* openQwen(const string& frontend, const string& encoder, const string& decoder, int workers,
                  const Result& pre, const Result& post, int limit,
                 int context) {
    return new Qwen(frontend, encoder, decoder, workers, pre, post, limit, context);
}
} // namespace speech
