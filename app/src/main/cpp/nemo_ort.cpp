#include "speech_ort.h"

namespace speech {
namespace {
constexpr int hidden = 640;
enum Mode { CtcJa = 0, TdtV3, Haas, HybridJa };

// Find the best monotonic CTC path for the separate Japanese TDT transcript.
// When a cut leaves too few frames, retain the transducer's own durations.
void align(Result& r, const float* logits, int frames, int blank, const Cancellation& cancel) {
    const int n = int(r.size() / 3);
    int need = n;
    for (int i = 1; i < n; ++i)
        if (r[3 * i] == r[3 * i - 3])
            ++need;
    if (!n || need > frames)
        return;
    const int width = 2 * n + 1;
    vector<int> labels(width, blank);
    for (int i = 0; i < n; ++i)
        labels[2 * i + 1] = r[3 * i];
    const double neg = -std::numeric_limits<double>::infinity();
    vector<double> scores(width, neg), next(width);
    vector<uint8_t> back(size_t(width) * frames);
    scores[0] = 0;
    for (int t = 0; t < frames; ++t) {
        if (t % 16 == 0)
            cancel();
        for (int j = 0; j < width; ++j) {
            int at = j;
            if (j && scores[j - 1] > scores[at])
                at = j - 1;
            if (j >= 2 && (j & 1) && labels[j] != labels[j - 2] && scores[j - 2] > scores[at])
                at = j - 2;
            next[j] = scores[at] + logits[size_t(t) * (blank + 1) + labels[j]];
            back[t * width + j] = uint8_t(j - at);
        }
        next.swap(scores);
    }
    int j = width - 1;
    if (scores[j - 1] > scores[j])
        --j;
    if (!std::isfinite(scores[j]))
        return;
    for (int i = 0; i < n; ++i)
        r[3 * i + 2] = 0;
    for (int t = frames - 1; t >= 0; --t) {
        if (j & 1) {
            const int i = 3 * (j / 2);
            r[i + 1] = t;
            ++r[i + 2];
        }
        j -= back[t * width + j];
    }
}

struct Nemo final : Engine {
    Session encoder, predictor, joiner;
    int mode, blank;
    Shape shapeA, shapeB;
    vector<Result> hotwords;
    float bonus;

    Nemo(const string& enc, const string& dec, const string& join, int kind, int threads,
         const Result& phrases, float boost)
        : encoder(open(enc, threads)), mode(kind), blank(kind == TdtV3 ? 8192 : 3072),
          bonus(std::clamp(boost, 0.f, 10.f)) {
        check(kind >= CtcJa && kind <= HybridJa, "Invalid NeMo mode");
        if (mode == CtcJa)
            return;
        // Single-token prediction and joining have small matrices, use a single CPU thread.
        predictor = open(dec, 1);
        joiner = open(join, 1);
        if (mode == Haas) {
            shapeA = {2, 5, 64, 64};
            shapeB = {2, 3, 320, 4};
        } else
            shapeA = shapeB = {2, 1, hidden};
        Result word;
        for (int id : phrases) {
            if (id == -1) {
                if (!word.empty())
                    hotwords.push_back(std::move(word));
                word.clear();
            } else {
                check(id >= 0 && id < blank, "Hotword token out of range");
                word.push_back(id);
            }
        }
    }

    int choose(const float* scores, const Result& r) const {
        int id = best(scores, blank + 1);
        if (id == blank || hotwords.empty())
            return id;
        float maxScore = scores[id];
        for (const auto& w : hotwords) {
            int k = std::min(int(r.size() / 3), int(w.size()) - 1);
            for (; k > 0; --k) {
                int j = 0;
                for (; j < k && r[r.size() - 3 * (k - j)] == w[j]; ++j) {
                }
                if (j == k)
                    break;
            }
            float adjusted = scores[w[k]] + bonus;
            if (adjusted > maxScore) {
                id = w[k];
                maxScore = adjusted;
            }
        }
        return id;
    }

    Result recognize(vector<float>& pcm, const Cancellation& cancel) override {
        if (pcm.size() < 512)
            pcm.resize(512);
        auto options = Ort::RunOptions{nullptr};
        Value audio = tensor(pcm.data(), pcm.size(), {1, 1, int64_t(pcm.size())});
        const char* input[] = {"audio"};
        const char* names[] = {"encoded", "ctc_logits"};
        auto features = encoder->Run(options, input, &audio, 1, names + (mode == CtcJa ? 1 : 0),
                                     mode == HybridJa ? 2 : 1);
        cancel();
        const int frames = (int(pcm.size()) / 160 + 7) / 8;
        if (mode == CtcJa)
            return greedy(floats(features[0], size_t(frames) * (blank + 1)), frames, blank + 1, blank);
        const float* data = floats(features[0], size_t(frames) * hidden);
        vector<float> a(mode == Haas ? 2 * 5 * 64 * 64 : 2 * hidden, 0.f);
        vector<float> b(mode == Haas ? 2 * 3 * 320 * 4 : 2 * hidden, 0.f);
        int64_t token = blank;
        const char* decIn[] = {"token", "s0", "s1"};
        const char* decOut[] = {"prediction", "next0", "next1"};
        const char* joinIn[] = {"encoder", "prediction"};
        const char* joinOut[] = {"scores"};
        Value step[] = {tensor(&token, 1, {1}), tensor(a.data(), a.size(), shapeA),
                        tensor(b.data(), b.size(), shapeB)};
        auto predict = [&]() {
            auto values = predictor->Run(options, decIn, step, 3, decOut, 3);
            step[1] = std::move(values[1]);
            step[2] = std::move(values[2]);
            return std::move(values[0]);
        };
        Result r;
        Value joint[] = {Value{nullptr}, predict()};
        int t = 0, repeated = 0;
        while (t < frames) {
            cancel();
            joint[0] = tensor(const_cast<float*>(data) + t * hidden, hidden, {1, hidden});
            auto scores = joiner->Run(options, joinIn, joint, 2, joinOut, 1);
            auto* values = floats(scores[0], blank + 6);
            token = choose(values, r);
            int advance = best(values + blank + 1, 5);
            if (token != blank) {
                r.insert(r.end(), {int(token), t, std::min(std::max(advance, 1), frames - t)});
                joint[1] = predict();
                ++repeated;
            }
            if (!advance && (token == blank || repeated >= 10))
                advance = 1;
            if (advance) {
                t += advance;
                repeated = 0;
            }
        }
        if (mode == HybridJa)
            align(r, floats(features[1], size_t(frames) * (blank + 1)), frames, blank, cancel);
        return r;
    }
};
} // namespace
Engine* openNemo(const string& enc, const string& dec, const string& join, int mode, int workers,
                  const Result& phrases, float score) {
    return new Nemo(enc, dec, join, mode, workers, phrases, score);
}
} // namespace speech
