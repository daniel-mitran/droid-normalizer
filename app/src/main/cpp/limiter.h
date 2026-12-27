#pragma once
#include <algorithm>
#include <cmath>
#include <deque>
#include <vector>

// Look-ahead, stereo-linked true-peak limiter. Peaks are detected on a 4x
// oversampled signal. Output is delayed by latency() frames.
class Limiter {
public:
    Limiter(int channels, int rate, double ceiling)
        : ch_(channels), ceiling_(ceiling),
          win_(std::max(16, rate * 5 / 1000)),
          release_(1.0 - std::exp(-1.0 / (0.150 * rate))),
          hist_(channels, std::vector<float>(kTaps, 0.f)),
          box_(win_, 1.0), boxSum_(win_),
          delay_((size_t)latency() * channels, 0.f) {
        for (int p = 1; p < 4; ++p) {
            double sum = 0;
            for (int t = 0; t < kTaps; ++t) {
                double x = t - (kTaps / 2 - 1) - p / 4.0;
                double w = 0.5 + 0.5 * std::cos(M_PI * x / (kTaps / 2 + 0.25));
                coef_[p - 1][t] = (float)(std::sin(M_PI * x) / (M_PI * x) * w);
                sum += coef_[p - 1][t];
            }
            for (float &c : coef_[p - 1]) c = (float)(c / sum);
        }
    }

    int latency() const { return kTaps / 2 + 1 + win_ - 1; }

    void process(float *pcm, size_t frames) {
        for (size_t i = 0; i < frames; ++i) {
            float *s = pcm + i * ch_;
            // Peak around the interval [n, n+1], n = kTaps/2 frames ago.
            float peak = 0;
            for (int c = 0; c < ch_; ++c) {
                float *h = hist_[c].data();
                h[pos_] = s[c];
                float x[kTaps];
                for (int t = 0; t < kTaps; ++t) x[t] = h[(pos_ + 1 + t) % kTaps];
                peak = std::max({peak, std::fabs(x[kTaps / 2 - 1]), std::fabs(x[kTaps / 2])});
                for (auto &k : coef_) {
                    float a = 0;
                    for (int t = 0; t < kTaps; ++t) a += k[t] * x[t];
                    peak = std::max(peak, std::fabs(a));
                }
            }
            pos_ = (pos_ + 1) % kTaps;

            double need = peak > ceiling_ ? ceiling_ / peak : 1.0;
            // The interval touches two samples: hold for one frame more.
            double req = std::min(need, prevNeed_);
            prevNeed_ = need;

            // Sliding minimum, slow release, then a box average for a smooth attack.
            while (!mins_.empty() && mins_.back().second >= req) mins_.pop_back();
            mins_.emplace_back(n_, req);
            while (mins_.front().first <= n_ - win_) mins_.pop_front();
            env_ = std::min(mins_.front().second, env_ + (1.0 - env_) * release_);
            size_t bi = (size_t)(n_ % win_);
            boxSum_ += env_ - box_[bi];
            box_[bi] = env_;
            if (bi == 0) { boxSum_ = 0; for (double b : box_) boxSum_ += b; }
            ++n_;
            float g = (float)std::min(1.0, boxSum_ / win_);

            for (int c = 0; c < ch_; ++c) {
                float &d = delay_[dpos_ * ch_ + c];
                float out = d * g;
                d = s[c];
                s[c] = out;
            }
            dpos_ = (dpos_ + 1) % (size_t)latency();
        }
    }

private:
    static constexpr int kTaps = 24;
    int ch_;
    double ceiling_;
    int win_;
    double release_;
    std::vector<std::vector<float>> hist_;
    std::vector<double> box_;
    double boxSum_;
    std::vector<float> delay_;
    std::deque<std::pair<long long, double>> mins_;
    float coef_[3][kTaps];
    double env_ = 1.0, prevNeed_ = 1.0;
    long long n_ = 0;
    int pos_ = 0;
    size_t dpos_ = 0;
};
