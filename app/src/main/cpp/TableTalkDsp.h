#pragma once

#include <atomic>
#include <cstdint>
#include <array>

namespace tabletalk {

enum class FilterType : int32_t {
    LOWPASS = 0,
    HIGHPASS = 1,
    BANDPASS = 2,
    LOWSHELF = 3,
    HIGHSHELF = 4,
    PEAKING = 5,
    ALLPASS = 6,
};

struct DspParams {
    int32_t captureSource = 0;       // 0=PHONE_MIC, 1=TEST_ROOM_SIM, 2=REMOTE_TABLE
    int32_t processingMode = 1;      // 0=UNPROCESSED, 1=LOW_LATENCY, 2=DEEP_DENOISE
    int32_t fidelityMode = 0;        // 0=SPEECH_FAST, 1=HIFI_STEREO
    int32_t micCaptureProfile = 0;   // 0=TABLETOP_PURE, 1=VOICE_CALL_AEC
    float voiceGainDb = 10.0f;
    int32_t noiseReductionPercent = 65;
    int32_t stereoBalancePercent = 0;
    float eqGains[6] = {-8.0f, -2.0f, -4.0f, 4.0f, 7.0f, 3.0f};
    bool btKeepAwakeCarrier = false;
    bool zeroBacklogDrain = true;
    bool feedbackGuardActive = false;
    bool scoMode = false;
};

struct DspTelemetrySnapshot {
    float inputDb = -85.0f;
    float outputDb = -85.0f;
    float gateAttenuationDb = 0.0f;
    float noiseFloorDb = -62.0f;
    bool isClipping = false;
    bool feedbackGuardClamped = false;
};

/**
 * Single-producer / single-consumer lock-free ring buffer for audio frames.
 */
template <uint32_t Capacity>
class LockFreeFloatRing {
    static_assert((Capacity & (Capacity - 1)) == 0, "Capacity must be power of two");

public:
    void clear() {
        mReadIdx.store(0, std::memory_order_relaxed);
        mWriteIdx.store(0, std::memory_order_release);
    }

    uint32_t available() const {
        const uint32_t w = mWriteIdx.load(std::memory_order_acquire);
        const uint32_t r = mReadIdx.load(std::memory_order_acquire);
        return w - r;
    }

    uint32_t push(const float* src, uint32_t count) {
        const uint32_t r = mReadIdx.load(std::memory_order_acquire);
        const uint32_t w = mWriteIdx.load(std::memory_order_relaxed);
        const uint32_t freeSpace = Capacity - (w - r);
        const uint32_t toWrite = (count < freeSpace) ? count : freeSpace;
        for (uint32_t i = 0; i < toWrite; ++i) {
            mData[(w + i) & (Capacity - 1)] = src[i];
        }
        mWriteIdx.store(w + toWrite, std::memory_order_release);
        return toWrite;
    }

    uint32_t pop(float* dst, uint32_t count) {
        const uint32_t w = mWriteIdx.load(std::memory_order_acquire);
        const uint32_t r = mReadIdx.load(std::memory_order_relaxed);
        const uint32_t avail = w - r;
        const uint32_t toRead = (count < avail) ? count : avail;
        for (uint32_t i = 0; i < toRead; ++i) {
            dst[i] = mData[(r + i) & (Capacity - 1)];
        }
        mReadIdx.store(r + toRead, std::memory_order_release);
        return toRead;
    }

    void trimToMax(uint32_t maxKeep) {
        const uint32_t w = mWriteIdx.load(std::memory_order_acquire);
        const uint32_t r = mReadIdx.load(std::memory_order_relaxed);
        const uint32_t avail = w - r;
        if (avail > maxKeep) {
            mReadIdx.store(w - maxKeep, std::memory_order_release);
        }
    }

private:
    float mData[Capacity]{};
    std::atomic<uint32_t> mWriteIdx{0};
    std::atomic<uint32_t> mReadIdx{0};
};

/**
 * Adaptive SPSC ring buffer with fractional clock-drift resampling and soft crossfading
 * to bridge asynchronous microphone and Bluetooth SCO clocks without 50 Hz zero-gap buzzing.
 */
template <uint32_t Capacity>
class AdaptiveAudioRing {
    static_assert((Capacity & (Capacity - 1)) == 0, "Capacity must be power of two");

public:
    void reset(uint32_t targetFillSamples) {
        mReadIdx.store(0, std::memory_order_relaxed);
        mWriteIdx.store(0, std::memory_order_release);
        mTargetFill = (targetFillSamples < 64u) ? 64u
            : ((targetFillSamples > Capacity / 2u) ? (Capacity / 2u) : targetFillSamples);
        mPrimed = false;
        mStarved = false;
        mFracPos = 0.0;
        mSmoothedFill = static_cast<float>(mTargetFill);
        mLastSample = 0.0f;
        mFadeOldSample = 0.0f;
        mCrossfadeRemaining = 0;
    }

    uint32_t push(const float* src, uint32_t count) {
        const uint32_t r = mReadIdx.load(std::memory_order_acquire);
        const uint32_t w = mWriteIdx.load(std::memory_order_relaxed);
        const uint32_t freeSpace = Capacity - (w - r);
        const uint32_t toWrite = (count < freeSpace) ? count : freeSpace;
        for (uint32_t i = 0; i < toWrite; ++i) {
            mData[(w + i) & (Capacity - 1)] = src[i];
        }
        mWriteIdx.store(w + toWrite, std::memory_order_release);
        return toWrite;
    }

    void popAdaptive(float* dst, uint32_t count) {
        if (count == 0) return;

        const uint32_t w = mWriteIdx.load(std::memory_order_acquire);
        uint32_t r = mReadIdx.load(std::memory_order_relaxed);
        uint32_t avail = w - r;

        if (!mPrimed) {
            if (avail < mTargetFill) {
                for (uint32_t i = 0; i < count; ++i) dst[i] = 0.0f;
                mSmoothedFill = static_cast<float>(avail);
                return;
            }
            if (avail > mTargetFill * 3u) {
                r = w - mTargetFill;
                mReadIdx.store(r, std::memory_order_release);
                avail = mTargetFill;
            }
            mPrimed = true;
            mStarved = false;
            mFracPos = 0.0;
            mSmoothedFill = static_cast<float>(avail);
            mLastSample = mData[r & (Capacity - 1)];
            mCrossfadeRemaining = 0;
        }

        const uint32_t maxHealthyFill = mTargetFill * 4u + count * 2u;
        if (avail > maxHealthyFill) {
            mFadeOldSample = mLastSample;
            mCrossfadeRemaining = 64;
            r = w - mTargetFill;
            mReadIdx.store(r, std::memory_order_release);
            avail = w - r;
            mFracPos = 0.0;
            mSmoothedFill = static_cast<float>(avail);
        }

        if (avail <= 4u) {
            mStarved = true;
            float s = mLastSample;
            for (uint32_t i = 0; i < count; ++i) {
                s *= 0.96f;
                dst[i] = s;
            }
            mLastSample = s;
            mSmoothedFill *= 0.9f;
            return;
        }

        if (mStarved) {
            mStarved = false;
            mFadeOldSample = mLastSample;
            mCrossfadeRemaining = 48;
            mFracPos = 0.0;
        }

        mSmoothedFill += 0.03f * (static_cast<float>(avail) - mSmoothedFill);
        const float denom = static_cast<float>(mTargetFill > 64u ? mTargetFill : 64u);
        const float err = (mSmoothedFill - static_cast<float>(mTargetFill)) / denom;
        double rate = 1.0 + static_cast<double>(err) * 0.006;
        if (rate > 1.008) rate = 1.008;
        if (rate < 0.992) rate = 0.992;

        for (uint32_t i = 0; i < count; ++i) {
            const uint32_t idx = static_cast<uint32_t>(mFracPos);
            float sample;
            if (idx + 1u < avail) {
                const float frac = static_cast<float>(mFracPos - static_cast<double>(idx));
                const float s0 = mData[(r + idx) & (Capacity - 1)];
                const float s1 = mData[(r + idx + 1u) & (Capacity - 1)];
                sample = s0 + frac * (s1 - s0);
                mFracPos += rate;
            } else if (idx < avail) {
                sample = mData[(r + idx) & (Capacity - 1)];
                mFracPos += rate;
            } else {
                mStarved = true;
                mLastSample *= 0.985f;
                sample = mLastSample;
            }

            if (mCrossfadeRemaining > 0) {
                const float alpha = 1.0f - (static_cast<float>(mCrossfadeRemaining) / 64.0f);
                sample = mFadeOldSample + alpha * (sample - mFadeOldSample);
                --mCrossfadeRemaining;
            }

            mLastSample = sample;
            dst[i] = sample;
        }

        uint32_t consumed = static_cast<uint32_t>(mFracPos);
        if (consumed > avail) consumed = avail;
        mFracPos -= static_cast<double>(consumed);
        if (mFracPos < 0.0 || mFracPos >= 1.0) mFracPos = 0.0;
        mReadIdx.store(r + consumed, std::memory_order_release);
    }

private:
    float mData[Capacity]{};
    std::atomic<uint32_t> mWriteIdx{0};
    std::atomic<uint32_t> mReadIdx{0};

    uint32_t mTargetFill = 256;
    bool mPrimed = false;
    bool mStarved = false;
    double mFracPos = 0.0;
    float mSmoothedFill = 256.0f;
    float mLastSample = 0.0f;
    float mFadeOldSample = 0.0f;
    int32_t mCrossfadeRemaining = 0;
};

class Biquad {
public:
    bool enabled = true;

    void reset();
    void configure(FilterType type, double freqHz, double sampleRate, double q = 0.707, double gainDb = 0.0);
    float process(float input);

private:
    double mB0 = 1.0, mB1 = 0.0, mB2 = 0.0;
    double mA1 = 0.0, mA2 = 0.0;
    double mZ1 = 0.0, mZ2 = 0.0;
};

class TableTalkFilterChain {
public:
    void reset();
    void configure(const DspParams& params, int32_t sampleRate);
    float processPreFilters(float sample);
    float processEq(float sample);
    float processSample(float sample);

private:
    Biquad mPrimaryHpf;
    Biquad mSecondaryHpf;
    Biquad mHissLpf;
    std::array<Biquad, 6> mEqBands{};
    bool mBypassed = false;
    int32_t mLastConfiguredRate = 0;
};

/**
 * Zero-lookahead 5-band phase-coherent LR4 crossover + IMCRA modulation-gated Wiener
 * background noise suppressor and parallel transient clatter guard (TNR).
 */
class MultibandNoiseSuppressor {
public:
    static constexpr int kNumBands = 5;
    static constexpr int kMinWindows = 8;

    void reset();
    void configure(int32_t sampleRate);
    void splitBands(float input, float outBands[kNumBands]);
    float processSample(float input, float nrFrac, bool isDeepNoise, float& outAvgAttenLinear);
    float getSpeechNoiseFloorDb() const;

private:
    Biquad mLp1600a, mLp1600b, mHp1600a, mHp1600b;
    Biquad mAp3800Low, mAp650High, mAp240High, mAp240Mid;
    Biquad mLp650a, mLp650b, mHp650a, mHp650b;
    Biquad mLp240a, mLp240b, mHp240a, mHp240b;
    Biquad mLp3800a, mLp3800b, mHp3800a, mHp3800b;

    int32_t mConfiguredRate = 0;

    float mFastPower[kNumBands]{};
    float mSlowPower[kNumBands]{};
    float mModPeak[kNumBands]{};
    float mModValley[kNumBands]{};
    float mNoiseFloorDb[kNumBands]{};
    float mPrevWienerGain[kNumBands]{};
    float mSmoothGain[kNumBands]{};

    float mMinWinDb[kNumBands][kMinWindows]{};
    float mCurWinMinDb[kNumBands]{};
    int32_t mMinWinIdx = 0;
    int32_t mMinWinSampleCount = 0;
    int32_t mMinWinLenSamples = 8640;
    int32_t mWarmupSamples = 0;
    int32_t mWarmupTargetSamples = 1920;
    bool mMinInitDone = false;

    float mTnrFastEnv[2]{};
    float mTnrBaseEnv[2]{};
    float mTnrGain[2]{1.0f, 1.0f};

    // Sample-rate-dependent time constants (precomputed in configure)
    float mPowAtk = 0.0f;
    float mPowRel = 0.0f;
    float mSlowPowCoeff = 0.0f;
    float mModFastCoeff = 0.0f;
    float mModSlowCoeff = 0.0f;
    float mNoiseDownCoeff = 0.0f;
    float mNoiseUpStatStepDb = 0.0f;
    float mNoiseUpModStepDb = 0.0f;
    float mNoiseToneStepDb = 0.0f;
    float mGainAtk = 0.0f;
    float mGainRelLow = 0.0f;
    float mGainRelDeep = 0.0f;
    float mTnrFastAtk = 0.0f;
    float mTnrFastRel = 0.0f;
    float mTnrBaseCoeff = 0.0f;
    float mTnrGainAtk = 0.0f;
    float mTnrGainRel = 0.0f;
};

/**
 * Low-delay (95 samples = 1.98 ms @ 48 kHz) zero-padded linear-convolution STFT spectral crowd-noise
 * suppressor (96-sample symmetric sqrt(Hann) window, 32-sample hop, 256-pt FFT -> 129 bins) using
 * 8-window percentile Minimum Statistics + Conditional IMCRA + Spectral-Contrast/Flatness foreground
 * detection + OM-LSA gain + parallel 0-ms high-band TNR clatter guard.
 */
class SpectralCrowdSuppressor {
public:
    static constexpr int kFftSize = 256;
    static constexpr int kNumBins = kFftSize / 2 + 1;
    static constexpr int kWinLen = 96;
    static constexpr int kHop = 32;
    static constexpr int kMinWindows = 8;

    void reset();
    void configure(int32_t sampleRate);
    float processSample(float input, float nrFrac, float& outAvgAttenLinear);
    float getSpeechNoiseFloorDb() const;

private:
    void fftInPlace(bool inverse);
    void processFrame(float nrFrac);
    static float e1Approx(float v);

    int32_t mConfiguredRate = 0;

    float mAnaWin[kWinLen]{};
    float mSynWin[kWinLen]{};
    float mGMinBin[kNumBins]{};

    int32_t mBitRev[kFftSize]{};
    float mTwiddleRe[kFftSize / 2]{};
    float mTwiddleIm[kFftSize / 2]{};

    float mInRing[kWinLen]{};
    int32_t mInWritePos = 0;
    float mOutOverlap[kWinLen]{};
    int32_t mHopCounter = 0;

    float mFftRe[kFftSize]{};
    float mFftIm[kFftSize]{};
    float mFramePow[kNumBins]{};
    float mFastPsd[kNumBins]{};
    float mSlowPsd[kNumBins]{};
    float mNoisePsd[kNumBins]{};
    float mCurWinMin[kNumBins]{};
    float mMinWin[kNumBins][kMinWindows]{};
    float mPrevGain[kNumBins]{};
    float mPrevGamma[kNumBins]{};
    float mRawGain[kNumBins]{};

    int32_t mMinWinIdx = 0;
    int32_t mMinWinFrameCount = 0;
    int32_t mMinWinLenFrames = 262;
    int32_t mWarmupFrames = 0;
    bool mPsdInitDone = false;

    float mPowNorm = 1e-4f;
    float mFastPsdCoeff = 0.15f;
    float mSlowPsdCoeff = 0.03f;
    float mNoiseDownCoeff = 0.10f;
    float mNoiseUpBaseCoeff = 0.004f;
    float mMinPullCoeff = 0.003f;
    float mXiAlpha = 0.980f;
    int32_t mVocalBinLo = 1;
    int32_t mVocalBinHi = 22;
    float mLastAvgAttenLinear = 1.0f;
    float mLastSpeechNoiseFloorDb = -62.0f;

    Biquad mTnrHpf;
    float mTnrFastEnv = 0.0f;
    float mTnrBaseEnv = 1e-4f;
    float mTnrGain = 1.0f;
    float mTnrFastAtk = 0.0f;
    float mTnrFastRel = 0.0f;
    float mTnrBaseCoeff = 0.0f;
    float mTnrGainAtk = 0.0f;
    float mTnrGainRel = 0.0f;
};

/**
 * Zero-lookahead narrowband acoustic feedback / howl guard for sustained (> 65 ms)
 * unmodulated tones above 1.8 kHz (e.g., USB-C headset feedback or ground crosstalk squeak).
 */
class FeedbackHowlGuard {
public:
    void reset();
    void configure(int32_t sampleRate);
    float processSample(float input);

private:
    Biquad mHpf1600;
    Biquad mLpf1200;
    Biquad mNotch;

    int32_t mConfiguredRate = 0;
    int32_t mHoldThreshSamples = 3120;
    int32_t mHoldSamples = 0;
    int32_t mHalfPeriodSamples = 0;
    int32_t mReconfigCooldown = 0;
    bool mWasHowlActive = false;

    float mPrevHf = 0.0f;
    float mAvgHalfPeriod = 12.0f;
    double mNotchFreqHz = 4000.0;

    float mHfEnv = 0.0f;
    float mMidEnv = 0.0f;
    float mHfPeak = 1e-4f;
    float mHfValley = 1e-4f;
    float mNotchMix = 0.0f;

    float mEnvAtk = 0.0f;
    float mEnvRel = 0.0f;
    float mModFast = 0.0f;
    float mModSlowPeak = 0.0f;
    float mModSlowValley = 0.0f;
    float mMixAtk = 0.0f;
    float mMixRel = 0.0f;
};

class RoomSimSynth {
public:
    void fillBlock(float* output, int32_t frameCount, int32_t sampleRate);

private:
    void ensureConfigured(int32_t sampleRate);
    void updateFormants(int32_t sampleRate);
    double nextWhiteNoise();

    uint64_t mLcgState = 0x5DEECE66DULL;
    double mPinkB0 = 0.0, mPinkB1 = 0.0, mPinkB2 = 0.0;
    Biquad mRumbleFilter;
    Biquad mMurmurFilter;
    Biquad mFormant1;
    Biquad mFormant2;
    int32_t mConfiguredRate = 0;
    double mSawPhase = 0.0;
    int32_t mSyllableSamples = 0;
    int32_t mSyllableIndex = 0;
    double mSpeechEnv = 0.0;
};

class ChimeSynth {
public:
    void trigger();
    void mixInto(float* monoBuffer, int32_t frameCount, int32_t sampleRate);

private:
    std::atomic<int32_t> mCursor{-1};
};

class TableTalkDsp {
public:
    void reset();
    void processBlock(
        const float* inputMono,
        float* outputMonoOut,
        float* outputStereoInterleaved,
        int32_t frameCount,
        const DspParams& params,
        int32_t sampleRate,
        DspTelemetrySnapshot& outMetrics
    );

private:
    TableTalkFilterChain mFilters;
    MultibandNoiseSuppressor mSuppressor;
    SpectralCrowdSuppressor mSpectralSuppressor;
    FeedbackHowlGuard mHowlGuard;
    float mCurOutGain = 1.0f;
    float mCompEnv = 0.0f;
    float mLimEnv = 0.0f;
    int32_t mClipHoldSamples = 0;
    double mPilotPhase = 0.0;

    int32_t mLastRate = 0;
    int32_t mLastProcMode = -1;
    int32_t mLastFidelity = -1;
    int32_t mLastNr = -1;
    bool mLastScoMode = false;
    float mLastEq[6]{};
};

} // namespace tabletalk
