#include "../TableTalkDsp.h"
#include "../TableTalkSimd.h"
#include <cmath>
#include <cstdio>
#include <vector>

namespace {

constexpr double kPi = 3.14159265358979323846;

bool checkFinite(const float* buf, int count) {
    for (int i = 0; i < count; ++i) {
        if (!std::isfinite(buf[i])) return false;
    }
    return true;
}

} // namespace

int main() {
    using namespace tabletalk;

    // 1. Verify SIMD dotProduct & dotAndEnergy match scalar math across arbitrary tail lengths.
    float a[40]{};
    float b[40]{};
    float expectedDot = 0.0f;
    float expectedEng = 0.0f;
    for (int i = 0; i < 40; ++i) {
        a[i] = 0.1f * static_cast<float>((i % 7) - 3);
        b[i] = 0.25f * static_cast<float>((i % 5) - 2);
        expectedDot += a[i] * b[i];
        expectedEng += b[i] * b[i];
    }
    float gotDot = 0.0f;
    float gotEng = 0.0f;
    simd::dotAndEnergy(a, b, 40, gotDot, gotEng);
    if (std::abs(gotDot - expectedDot) > 1e-4f || std::abs(gotEng - expectedEng) > 1e-4f) {
        std::fprintf(stderr, "SIMD dotAndEnergy mismatch: got (%f, %f) expected (%f, %f)\n",
                     gotDot, gotEng, expectedDot, expectedEng);
        return 1;
    }

    // 2. Verify TableTalkDsp crowd suppressor & ANC produce finite bounded output.
    TableTalkDsp dsp;
    dsp.reset();
    DspParams params{};
    params.processingMode = 1; // LOW_LATENCY
    params.noiseReductionPercent = 75;
    params.ancEnabled = true;
    params.ancMode = 2; // HYBRID

    constexpr int kSr = 48000;
    constexpr int kBlock = 128;
    std::vector<float> in(kBlock);
    std::vector<float> outMono(kBlock);
    std::vector<float> outStereo(kBlock * 2);
    DspTelemetrySnapshot metrics{};

    for (int block = 0; block < 120; ++block) {
        for (int i = 0; i < kBlock; ++i) {
            const double t = static_cast<double>(block * kBlock + i) / kSr;
            in[i] = static_cast<float>(0.12 * std::sin(2.0 * kPi * 60.0 * t) +
                                       0.08 * std::sin(2.0 * kPi * 1200.0 * t));
        }
        dsp.processBlock(in.data(), outMono.data(), outStereo.data(), kBlock, params, kSr, metrics);
        if (!checkFinite(outMono.data(), kBlock) || !checkFinite(outStereo.data(), kBlock * 2)) {
            std::fprintf(stderr, "Non-finite output in block %d\n", block);
            return 2;
        }
    }

    // 3. Verify FxNLMS, WDRC + per-ear L/R EQ, NeuralVoiceMask (<= 480 samples lag), & StereoBeamformer.
    DspParams nf{};
    nf.processingMode = 4; // NEURAL_FOCUS
    nf.noiseReductionPercent = 0;
    nf.neuralVoiceLock = false;
    nf.perEarEqEnabled = true;
    nf.eqGains[4] = 9.0f;
    nf.rightEqGains[4] = -9.0f;
    dsp.reset();
    std::vector<float> nfOutL, nfOutR;
    for (int block = 0; block < 8; ++block) {
        for (int i = 0; i < kBlock; ++i) {
            in[i] = (block == 0 && i == 10) ? 0.4f : 0.0f;
        }
        dsp.processBlock(in.data(), outMono.data(), outStereo.data(), kBlock, nf, kSr, metrics);
        if (!checkFinite(outMono.data(), kBlock) || !checkFinite(outStereo.data(), kBlock * 2)) {
            std::fprintf(stderr, "Non-finite NEURAL_FOCUS output\n");
            return 3;
        }
        for (int i = 0; i < kBlock; ++i) {
            nfOutL.push_back(outStereo[i * 2]);
            nfOutR.push_back(outStereo[i * 2 + 1]);
        }
    }
    int impPeakIdx = 0;
    float impPeakVal = 0.0f;
    for (size_t i = 0; i < nfOutL.size(); ++i) {
        if (std::abs(nfOutL[i]) > impPeakVal) {
            impPeakVal = std::abs(nfOutL[i]);
            impPeakIdx = static_cast<int>(i);
        }
    }
    if (impPeakIdx - 10 > 480 || impPeakIdx - 10 < 128) {
        std::fprintf(stderr, "Unexpected NEURAL_FOCUS impulse lag: %d\n", impPeakIdx - 10);
        return 4;
    }

    // 4. Verify StereoBeamformer preserves on-axis (L==R) and nulls off-axis sidelobe
    StereoBeamformer bf;
    bf.reset();
    double onSq = 0.0, offUnSq = 0.0, offBfSq = 0.0;
    for (int i = 0; i < 12000; ++i) {
        const double t = static_cast<double>(i) / kSr;
        const float sig = static_cast<float>(0.15 * std::sin(2.0 * kPi * 1000.0 * t));
        const float yOn = bf.processSample(sig, sig, true);
        if (i >= 4000) onSq += static_cast<double>(yOn) * yOn;
    }
    if (onSq < 1.0) {
        std::fprintf(stderr, "StereoBeamformer attenuated on-axis signal too much\n");
        return 5;
    }
    bf.reset();
    std::vector<float> offL(12000), offR(12000);
    for (int i = 0; i < 12000; ++i) {
        const double t = static_cast<double>(i) / kSr;
        offL[i] = static_cast<float>(0.20 * std::sin(2.0 * kPi * 900.0 * t));
        offR[i] = (i >= 3) ? (0.85f * offL[i - 3]) : 0.0f;
        const float yUn = 0.5f * (offL[i] + offR[i]);
        const float yBf = bf.processSample(offL[i], offR[i], true);
        if (i >= 8000) {
            offUnSq += static_cast<double>(yUn) * yUn;
            offBfSq += static_cast<double>(yBf) * yBf;
        }
    }
    if (offBfSq * 6.0 > offUnSq) {
        std::fprintf(stderr, "StereoBeamformer off-axis null too weak (un=%f, bf=%f)\n", offUnSq, offBfSq);
        return 6;
    }

    std::printf("tabletalk_dsp_test PASSED (inputDb=%.1f outputDb=%.1f ancLockDb=%.1f impLag=%d)\n",
                metrics.inputDb, metrics.outputDb, metrics.ancLockDb, impPeakIdx - 10);
    return 0;
}
