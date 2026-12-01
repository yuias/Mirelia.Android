// C ABI over r8brain-free-src's CDSPResampler24, one instance per channel.
//
// Every function is noexcept and catches everything: a C++ exception unwinding into
// Rust is undefined behaviour. r8brain's own assertions are compiled out, so the
// arguments it would assert on are checked here instead.

#include <cmath>
#include <new>

#include "CDSPResampler.h"

namespace {

struct Channel {
    Channel(double in_rate, double out_rate, int max_in_len, double trans_band)
        : resampler(in_rate, out_rate, max_in_len, trans_band), max_in_len(max_in_len) {}

    r8b::CDSPResampler24 resampler;
    int max_in_len;
};

}  // namespace

extern "C" {

void* mr8b_new(double in_rate, double out_rate, int max_in_len, double trans_band) noexcept {
    try {
        // Equal rates are rejected because r8brain then returns the caller's input
        // pointer instead of its own buffer, which the Rust side cannot allow for.
        if (!std::isfinite(in_rate) || in_rate <= 0.0 || !std::isfinite(out_rate) ||
            out_rate <= 0.0 || in_rate == out_rate || max_in_len <= 0 || !std::isfinite(trans_band) ||
            trans_band < r8b::CDSPFIRFilter::getLPMinTransBand() ||
            trans_band > r8b::CDSPFIRFilter::getLPMaxTransBand()) {
            return nullptr;
        }
        return new (std::nothrow) Channel(in_rate, out_rate, max_in_len, trans_band);
    } catch (...) {
        return nullptr;
    }
}

int mr8b_process(void* r, double* in, int len, double** out) noexcept {
    try {
        if (r == nullptr || in == nullptr || out == nullptr) {
            return -1;
        }
        Channel* channel = static_cast<Channel*>(r);
        if (len < 0 || len > channel->max_in_len) {
            return -1;
        }
        double* produced = nullptr;
        int written = channel->resampler.process(in, len, produced);
        if (written < 0 || (written > 0 && produced == nullptr)) {
            return -1;
        }
        *out = produced;
        return written;
    } catch (...) {
        return -1;
    }
}

int mr8b_clear(void* r) noexcept {
    try {
        if (r == nullptr) {
            return -1;
        }
        static_cast<Channel*>(r)->resampler.clear();
        return 0;
    } catch (...) {
        return -1;
    }
}

void mr8b_delete(void* r) noexcept {
    try {
        delete static_cast<Channel*>(r);
    } catch (...) {
    }
}

}  // extern "C"
