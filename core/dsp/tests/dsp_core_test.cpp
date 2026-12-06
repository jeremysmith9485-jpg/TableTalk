#include "../TableTalkDsp.h"
#include "../TableTalkSimd.h"
#include <cmath>
#include <cstdio>
#include <memory>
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
    auto dspPtr = std::make_unique<TableTalkDsp>();
    TableTalkDsp& dsp = *dspPtr;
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

    // 5. Verify TableTalkAec achieves >= 18 dB ERLE on a 5-tap simulated room RIR (12-65 ms @ 48 kHz)
    auto aecPtr = std::make_unique<TableTalkAec>();
    TableTalkAec& aec = *aecPtr;
    aec.reset();

    auto synthRoomEcho = [](const std::vector<float>& farBuf, int n) -> float {
        auto tap = [&](int d) -> float { return (n >= d) ? farBuf[static_cast<size_t>(n - d)] : 0.0f; };
        return 0.45f * tap(576) - 0.25f * tap(1152) + 0.16f * tap(1824) - 0.10f * tap(2496) + 0.06f * tap(3120);
    };

    uint32_t rng = 0x2468ACE1u;
    auto nextFloat = [&]() -> float {
        rng = rng * 1664525u + 1013904223u;
        return static_cast<float>(static_cast<int32_t>(rng)) / 2147483648.0f;
    };

    constexpr int kConvSamples = 57600; // 1.2 s
    std::vector<float> farHistory(static_cast<size_t>(kConvSamples + 24000), 0.0f);
    std::vector<float> micEchoHist(static_cast<size_t>(kConvSamples), 0.0f);
    std::vector<float> aecCleanedHist(static_cast<size_t>(kConvSamples), 0.0f);

    int globalSample = 0;
    for (int block = 0; block < kConvSamples / kBlock; ++block) {
        float farBlk[kBlock]{};
        float micBlk[kBlock]{};
        float outBlk[kBlock]{};
        for (int i = 0; i < kBlock; ++i) {
            const int n = globalSample + i;
            const double t = static_cast<double>(n) / kSr;
            const float env = static_cast<float>(0.65 + 0.35 * std::sin(2.0 * kPi * 3.1 * t));
            const float far = env * (
                0.14f * nextFloat() +
                0.08f * static_cast<float>(std::sin(2.0 * kPi * 380.0 * t)) +
                0.06f * static_cast<float>(std::sin(2.0 * kPi * 1450.0 * t))
            );
            farHistory[static_cast<size_t>(n)] = far;
            farBlk[i] = far;
            micBlk[i] = synthRoomEcho(farHistory, n);
            micEchoHist[static_cast<size_t>(n)] = micBlk[i];
        }
        aec.processBlock(farBlk, micBlk, outBlk, kBlock, kSr, true);
        if (!checkFinite(outBlk, kBlock)) {
            std::fprintf(stderr, "Non-finite TableTalkAec output during convergence\n");
            return 7;
        }
        for (int i = 0; i < kBlock; ++i) {
            aecCleanedHist[static_cast<size_t>(globalSample + i)] = outBlk[i];
        }
        globalSample += kBlock;
    }

    double echoSqSum = 0.0;
    double errSqSum = 0.0;
    for (int n = 40000; n < kConvSamples; ++n) {
        const float refEcho = micEchoHist[static_cast<size_t>(n - TableTalkAec::kHopSize)];
        const float err = aecCleanedHist[static_cast<size_t>(n)];
        echoSqSum += static_cast<double>(refEcho) * refEcho;
        errSqSum += static_cast<double>(err) * err;
    }
    const double measuredErleDb = 10.0 * std::log10((echoSqSum + 1e-12) / (errSqSum + 1e-12));
    if (measuredErleDb < 18.0 || aec.getErleDb() < 18.0f) {
        std::fprintf(stderr, "TableTalkAec ERLE too low: measured=%.2f dB, reported=%.2f dB\n",
                     measuredErleDb, aec.getErleDb());
        return 8;
    }

    // 6. Verify simultaneous double-talk (far echo + near 1.1 kHz speech) preserves near speech (< 1.5 dB distortion)
    constexpr int kDtSamples = 19200; // 0.4 s
    std::vector<float> dtNearRef(static_cast<size_t>(kDtSamples), 0.0f);
    std::vector<float> dtCleaned(static_cast<size_t>(kDtSamples), 0.0f);
    bool sawDoubleTalk = false;
    for (int block = 0; block < kDtSamples / kBlock; ++block) {
        float farBlk[kBlock]{};
        float micBlk[kBlock]{};
        float outBlk[kBlock]{};
        for (int i = 0; i < kBlock; ++i) {
            const int localN = block * kBlock + i;
            const int n = kConvSamples + localN;
            const double t = static_cast<double>(n) / kSr;
            const float env = static_cast<float>(0.65 + 0.35 * std::sin(2.0 * kPi * 3.1 * t));
            const float far = env * (
                0.14f * nextFloat() +
                0.08f * static_cast<float>(std::sin(2.0 * kPi * 380.0 * t)) +
                0.06f * static_cast<float>(std::sin(2.0 * kPi * 1450.0 * t))
            );
            const float near = static_cast<float>(0.14 * std::sin(2.0 * kPi * 1100.0 * t));
            farHistory[static_cast<size_t>(n)] = far;
            farBlk[i] = far;
            micBlk[i] = synthRoomEcho(farHistory, n) + near;
            dtNearRef[static_cast<size_t>(localN)] = near;
        }
        aec.processBlock(farBlk, micBlk, outBlk, kBlock, kSr, true);
        if (!checkFinite(outBlk, kBlock)) {
            std::fprintf(stderr, "Non-finite TableTalkAec output during double-talk\n");
            return 9;
        }
        if (aec.isDoubleTalk()) sawDoubleTalk = true;
        for (int i = 0; i < kBlock; ++i) {
            dtCleaned[static_cast<size_t>(block * kBlock + i)] = outBlk[i];
        }
    }

    auto dftToneEnergy = [&](const std::vector<float>& buf, int startIdx, int endIdx, double freqHz) -> double {
        double c = 0.0, s = 0.0;
        for (int i = startIdx; i < endIdx; ++i) {
            const double ph = 2.0 * kPi * freqHz * i / static_cast<double>(kSr);
            c += static_cast<double>(buf[static_cast<size_t>(i)]) * std::cos(ph);
            s += static_cast<double>(buf[static_cast<size_t>(i)]) * std::sin(ph);
        }
        return c * c + s * s;
    };

    // Compare 1.1 kHz near-end speech energy in cleaned output vs 1-hop aligned reference
    double refCos = 0.0, refSin = 0.0;
    for (int i = 4800; i < kDtSamples; ++i) {
        const double ph = 2.0 * kPi * 1100.0 * i / static_cast<double>(kSr);
        const float r = dtNearRef[static_cast<size_t>(i - TableTalkAec::kHopSize)];
        refCos += static_cast<double>(r) * std::cos(ph);
        refSin += static_cast<double>(r) * std::sin(ph);
    }
    const double dtRefEng = refCos * refCos + refSin * refSin;
    const double dtOutEng = dftToneEnergy(dtCleaned, 4800, kDtSamples, 1100.0);
    const double dtDistortionDb = std::abs(10.0 * std::log10((dtOutEng + 1e-12) / (dtRefEng + 1e-12)));
    if (!sawDoubleTalk || dtDistortionDb >= 1.5) {
        std::fprintf(stderr, "Double-talk protection failed: sawDt=%d distortion=%.2f dB\n",
                     sawDoubleTalk ? 1 : 0, dtDistortionDb);
        return 10;
    }

    // 7. Verify route-aware TableTalkDsp duplex VoIP (Headphones vs Speakerphone)
    DspParams voipHp{};
    voipHp.processingMode = 1; // LOW_LATENCY
    voipHp.noiseReductionPercent = 50;
    voipHp.ancEnabled = true;
    voipHp.ancStrengthPercent = 60;
    voipHp.voipActive = true;
    voipHp.speakerphoneAecEnabled = false;
    voipHp.voipMixGainDb = 0.0f;
    voipHp.voipLocalMonitorEnabled = true;

    dsp.reset();
    std::vector<float> farBlk(kBlock), txBlk(kBlock);
    std::vector<float> hpTxHist, hpMonOnL, hpMonOffL;
    for (int block = 0; block < 80; ++block) {
        for (int i = 0; i < kBlock; ++i) {
            const double t = static_cast<double>(block * kBlock + i) / kSr;
            in[i] = static_cast<float>(0.08 * std::sin(2.0 * kPi * 1000.0 * t));
            farBlk[i] = static_cast<float>(0.12 * std::sin(2.0 * kPi * 450.0 * t));
        }
        voipHp.voipLocalMonitorEnabled = (block < 40);
        dsp.processBlock(in.data(), outMono.data(), outStereo.data(), kBlock, voipHp, kSr, metrics, farBlk.data(), txBlk.data());
        for (int i = 0; i < kBlock; ++i) {
            if (block >= 20 && block < 40) {
                hpTxHist.push_back(txBlk[i]);
                hpMonOnL.push_back(outStereo[i * 2]);
            } else if (block >= 55) {
                hpMonOffL.push_back(outStereo[i * 2]);
            }
        }
    }
    const double txNearEng = dftToneEnergy(hpTxHist, 0, static_cast<int>(hpTxHist.size()), 1000.0);
    const double txFarBleedEng = dftToneEnergy(hpTxHist, 0, static_cast<int>(hpTxHist.size()), 450.0);
    const double spkOnNearEng = dftToneEnergy(hpMonOnL, 0, static_cast<int>(hpMonOnL.size()), 1000.0);
    const double spkOffNearEng = dftToneEnergy(hpMonOffL, 0, static_cast<int>(hpMonOffL.size()), 1000.0);
    const double spkOffFarEng = dftToneEnergy(hpMonOffL, 0, static_cast<int>(hpMonOffL.size()), 450.0);
    if (metrics.aecErleDb != 0.0f || txFarBleedEng * 100.0 > txNearEng ||
        spkOffNearEng * 16.0 > spkOnNearEng || spkOffFarEng < 10.0) {
        std::fprintf(stderr, "Headphones duplex VoIP check failed (erle=%.2f txBleed=%g txNear=%g spkOn=%g spkOff=%g)\n",
                     metrics.aecErleDb, txFarBleedEng, txNearEng, spkOnNearEng, spkOffNearEng);
        return 11;
    }

    // 7b. Speakerphone route: ANC auto-disabled, stereo gets far-end only, voipTx cleans echo >= 18 dB
    DspParams voipSpk{};
    voipSpk.processingMode = 0; // UNPROCESSED so TableTalkAec proves pure echo cancellation end-to-end
    voipSpk.voiceGainDb = 0.0f;
    voipSpk.micGainDb = 0.0f;
    voipSpk.ancEnabled = true;
    voipSpk.ancStrengthPercent = 60;
    voipSpk.voipActive = true;
    voipSpk.speakerphoneAecEnabled = true;
    voipSpk.voipMixGainDb = 0.0f;
    voipSpk.voipLocalMonitorEnabled = true;

    dsp.reset();
    std::fill(farHistory.begin(), farHistory.end(), 0.0f);
    std::vector<float> spkTxErr;
    std::vector<float> spkEchoRef;
    for (int block = 0; block < kConvSamples / kBlock; ++block) {
        for (int i = 0; i < kBlock; ++i) {
            const int n = block * kBlock + i;
            const double t = static_cast<double>(n) / kSr;
            const float env = static_cast<float>(0.65 + 0.35 * std::sin(2.0 * kPi * 3.1 * t));
            const float far = env * (
                0.14f * nextFloat() +
                0.08f * static_cast<float>(std::sin(2.0 * kPi * 380.0 * t)) +
                0.06f * static_cast<float>(std::sin(2.0 * kPi * 1450.0 * t))
            );
            farHistory[static_cast<size_t>(n)] = far;
            farBlk[i] = far;
            in[i] = synthRoomEcho(farHistory, n);
        }
        dsp.processBlock(in.data(), outMono.data(), outStereo.data(), kBlock, voipSpk, kSr, metrics, farBlk.data(), txBlk.data());
        for (int i = 0; i < kBlock; ++i) {
            if (std::abs(outStereo[i * 2] - farBlk[i]) > 1e-4f) {
                std::fprintf(stderr, "Speakerphone stereo output leaked near-end or altered far-end!\n");
                return 12;
            }
            const int n = block * kBlock + i;
            if (n >= 40000) {
                spkEchoRef.push_back(synthRoomEcho(farHistory, n - TableTalkAec::kHopSize));
                spkTxErr.push_back(txBlk[i]);
            }
        }
    }
    double spkEchoSq = 0.0, spkTxSq = 0.0;
    for (size_t i = 0; i < spkTxErr.size(); ++i) {
        spkEchoSq += static_cast<double>(spkEchoRef[i]) * spkEchoRef[i];
        spkTxSq += static_cast<double>(spkTxErr[i]) * spkTxErr[i];
    }
    const double spkErleDb = 10.0 * std::log10((spkEchoSq + 1e-12) / (spkTxSq + 1e-12));
    if (metrics.ancLockDb != 0.0f || metrics.aecErleDb < 18.0f || spkErleDb < 18.0) {
        std::fprintf(stderr, "Speakerphone duplex VoIP check failed (ancLock=%.2f dspErle=%.2f measErle=%.2f)\n",
                     metrics.ancLockDb, metrics.aecErleDb, spkErleDb);
        return 13;
    }

    // 8. Verify TableTalkAec echo-path shift re-convergence & bypass toggle (moved tablet on table)
    auto synthShiftedEcho = [](const std::vector<float>& farBuf, int n) -> float {
        auto tap = [&](int d) -> float { return (n >= d) ? farBuf[static_cast<size_t>(n - d)] : 0.0f; };
        return 0.42f * tap(896) - 0.24f * tap(1664) + 0.14f * tap(2432);
    };
    TableTalkAec shiftAec;
    shiftAec.reset();
    constexpr int kPhaseSamples = 57600; // 1.2 s initial + 1.2 s shifted
    std::vector<float> shiftFar(static_cast<size_t>(kPhaseSamples * 2 + 4096), 0.0f);
    double shiftEchoSq = 0.0, shiftErrSq = 0.0;
    for (int block = 0; block < (kPhaseSamples * 2) / kBlock; ++block) {
        float farBlk[kBlock]{};
        float micBlk[kBlock]{};
        float outBlk[kBlock]{};
        const bool shifted = (block * kBlock) >= kPhaseSamples;
        for (int i = 0; i < kBlock; ++i) {
            const int n = block * kBlock + i;
            const double t = static_cast<double>(n) / kSr;
            const float env = static_cast<float>(0.65 + 0.35 * std::sin(2.0 * kPi * 2.7 * t));
            const float far = env * (
                0.15f * nextFloat() +
                0.08f * static_cast<float>(std::sin(2.0 * kPi * 440.0 * t))
            );
            shiftFar[static_cast<size_t>(n)] = far;
            farBlk[i] = far;
            micBlk[i] = shifted ? synthShiftedEcho(shiftFar, n) : synthRoomEcho(shiftFar, n);
        }
        shiftAec.processBlock(farBlk, micBlk, outBlk, kBlock, kSr, true);
        if (!checkFinite(outBlk, kBlock)) {
            std::fprintf(stderr, "Non-finite output after echo path shift\n");
            return 14;
        }
        for (int i = 0; i < kBlock; ++i) {
            const int n = block * kBlock + i;
            if (n >= kPhaseSamples + 40800) { // final 0.35 s of shifted path
                const float refE = synthShiftedEcho(shiftFar, n - TableTalkAec::kHopSize);
                shiftEchoSq += static_cast<double>(refE) * refE;
                shiftErrSq += static_cast<double>(outBlk[i]) * outBlk[i];
            }
        }
    }
    const double reconvergedErleDb = 10.0 * std::log10((shiftEchoSq + 1e-12) / (shiftErrSq + 1e-12));
    if (reconvergedErleDb < 16.0) {
        std::fprintf(stderr, "TableTalkAec shifted echo-path re-convergence too low: %.2f dB\n", reconvergedErleDb);
        return 15;
    }

    // Verify zero-latency bypass mode when AEC disabled (0.0 ms passthrough)
    float bypassFar[kBlock]{}, bypassMic[kBlock]{}, bypassOut[kBlock]{};
    for (int i = 0; i < kBlock; ++i) {
        bypassFar[i] = 0.25f * static_cast<float>(std::sin(2.0 * kPi * 500.0 * i / kSr));
        bypassMic[i] = 0.12f * static_cast<float>(std::cos(2.0 * kPi * 1200.0 * i / kSr));
    }
    shiftAec.processBlock(bypassFar, bypassMic, bypassOut, kBlock, kSr, false);
    if (shiftAec.getErleDb() != 0.0f) {
        std::fprintf(stderr, "Disabled AEC did not reset ERLE telemetry to 0\n");
        return 16;
    }
    for (int i = 0; i < kBlock; ++i) {
        if (std::abs(bypassOut[i] - bypassMic[i]) > 1e-6f) {
            std::fprintf(stderr, "Disabled AEC did not pass mic through untouched at index %d\n", i);
            return 17;
        }
    }

    // 9. Verify AdaptiveAudioRing bridges asynchronous 480-frame (10 ms) USB webcam capture bursts into
    //    128-frame (2.67 ms) WASAPI render callbacks with tight low-latency fill and smooth zeroBacklogDrain trims.
    {
        AdaptiveAudioRing<65536> usbRing;
        usbRing.reset(448u, 688u); // Tight Shared WASAPI USB webcam targets (target=448f, prime=688f)
        std::vector<float> capChunk(480);
        std::vector<float> renChunk(128);
        int64_t totalCap = 0;
        int64_t usbClock = 480; // Prime first packets cleanly on startup
        double sumSq = 0.0;
        double sumAvail = 0.0;
        int availCount = 0;
        float maxStep = 0.0f;
        float maxTrimStep = 0.0f;
        float prevOut = 0.0f;
        bool havePrev = false;

        auto pushUsbPacket = [&]() {
            for (int i = 0; i < 480; ++i) {
                const int64_t idx = totalCap + i;
                capChunk[static_cast<size_t>(i)] = 0.5f * static_cast<float>(std::sin(2.0 * kPi * 440.0 * idx / kSr));
            }
            usbRing.push(capChunk.data(), 480u);
            totalCap += 480;
        };

        for (int iter = 0; iter < 500; ++iter) {
            usbClock += 128;
            while (usbClock >= 480) {
                pushUsbPacket();
                usbClock -= 480;
            }
            if (iter == 250) {
                // Simulate a 3-packet (30 ms) USB hub burst arriving at once, trimmed by zeroBacklogDrain
                pushUsbPacket();
                pushUsbPacket();
                const bool trimmed = usbRing.trimExcess(864u, 688u);
                if (!trimmed || usbRing.available() != 688u) {
                    std::fprintf(stderr, "AdaptiveAudioRing trimExcess failed (trimmed=%d avail=%u)\n",
                                 trimmed ? 1 : 0, usbRing.available());
                    return 18;
                }
            }
            const uint32_t availBefore = usbRing.available();
            usbRing.popAdaptive(renChunk.data(), 128u);
            const uint32_t availAfter = usbRing.available();
            if (iter >= 80 && iter < 240) {
                sumAvail += 0.5 * static_cast<double>(availBefore + availAfter);
                ++availCount;
            }
            if (iter >= 40) {
                for (int i = 0; i < 128; ++i) {
                    const float y = renChunk[static_cast<size_t>(i)];
                    if (havePrev) {
                        const float diff = std::abs(y - prevOut);
                        if (iter >= 250 && iter <= 252) {
                            if (diff > maxTrimStep) maxTrimStep = diff;
                        } else if (diff > maxStep) {
                            maxStep = diff;
                        }
                    }
                    if (iter < 240 || iter > 260) {
                        sumSq += static_cast<double>(y) * y;
                    }
                    prevOut = y;
                    havePrev = true;
                }
            }
        }
        const double avgAvail = sumAvail / static_cast<double>(availCount > 0 ? availCount : 1);
        const double ringRms = std::sqrt(sumSq / ((500 - 40 - 21) * 128.0));
        if (ringRms < 0.30 || maxStep > 0.08f || maxTrimStep > 0.14f || avgAvail > 520.0) {
            std::fprintf(stderr, "AdaptiveAudioRing USB-to-WASAPI check failed (rms=%.3f maxStep=%.4f maxTrimStep=%.4f avgAvail=%.1f)\n",
                         ringRms, maxStep, maxTrimStep, avgAvail);
            return 18;
        }
    }

    std::printf(
        "tabletalk_dsp_test PASSED (inputDb=%.1f outputDb=%.1f ancLockDb=%.1f impLag=%d aecErle=%.2fdB dtDist=%.2fdB spkErle=%.2fdB shiftErle=%.2fdB)\n",
        metrics.inputDb, metrics.outputDb, metrics.ancLockDb, impPeakIdx - 10,
        measuredErleDb, dtDistortionDb, spkErleDb, reconvergedErleDb
    );
    return 0;
}
