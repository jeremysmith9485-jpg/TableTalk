#pragma once

#include "TableTalkAec.h"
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
    static constexpr int kAncIrTaps = 32;
    int32_t captureSource = 0;       // 0=PHONE_MIC, 1=TEST_ROOM_SIM, 2=REMOTE_TABLE
    int32_t processingMode = 1;      // 0=UNPROCESSED, 1=LOW_LATENCY, 2=DEEP_DENOISE, 3=KARAOKE, 4=NEURAL_FOCUS
    int32_t fidelityMode = 0;        // 0=SPEECH_FAST, 1=HIFI_STEREO
    int32_t micCaptureProfile = 0;   // 0=TABLETOP_PURE, 1=VOICE_CALL_AEC
    float micGainDb = 12.0f;
    float voiceGainDb = 10.0f;
    int32_t noiseReductionPercent = 65;
    int32_t compressorPercent = 40;
    bool wdrcEnabled = false;        // 5-band Wide Dynamic Range Compression soft-consonant lift
    int32_t stereoBalancePercent = 0;
    float eqGains[6] = {-8.0f, -2.0f, -4.0f, 4.0f, 7.0f, 3.0f};
    bool perEarEqEnabled = false;    // Independent Left / Right 6-band audiogram EQ
    float rightEqGains[6] = {-8.0f, -2.0f, -4.0f, 4.0f, 7.0f, 3.0f};
    bool btKeepAwakeCarrier = false;
    bool zeroBacklogDrain = true;
    bool feedbackGuardActive = false;
    bool scoMode = false;
    bool ancEnabled = false;
    int32_t ancMode = 0;             // 0=PREDICTIVE, 1=DIRECT, 2=HYBRID
    int32_t ancStrengthPercent = 60; // 0..100 (50 = 1.0x unity match)
    float ancDelayMs = 8.0f;         // 0.0..25.0 ms lookahead (PREDICTIVE/HYBRID) or delay (DIRECT)
    float ancPhaseDeg = 0.0f;        // -180..+180 deg quadrature phase trim
    float ancCutoffHz = 260.0f;      // 80..600 Hz low-pass ceiling
    bool ancMuteVoice = false;       // Pure ANC Quiet Mode (mutes forward voice monitor)
    bool ancCalibrated = false;      // True when 32-tap sub-rate secondary path IR is active
    float ancSecondaryIr[kAncIrTaps] = {1.0f}; // Sub-rate (~3 kHz) earbud secondary-path FIR estimate
    bool neuralVoiceLock = true;     // Lock primary foreground speaker F0* pitch comb in NEURAL_FOCUS
    bool beamformingEnabled = true;  // Broadside Griffiths-Jim stereo mic beamformer when 2ch capture available
    bool voipActive = false;         // Full-duplex VoIP call active (captures clean near-end TX + mixes far-end RX)
    bool speakerphoneAecEnabled = false; // Route-aware C++17 AEC active on speakerphone (bypassed on headphones)
    float voipMixGainDb = 0.0f;      // Far-end VoIP playback trim (-12..+12 dB)
    bool voipLocalMonitorEnabled = false; // Mix denoised local voice monitor when wearing headphones during VoIP
    int32_t bufferProfile = 0;       // 0=ULTRA_1X, 1=FAST_2X, 2=STABLE_4X
    int32_t manualBufferFrames = 0;  // 0=Auto (scale from hardware burst)
    bool lockMinimumBuffer = false;  // Force minimum endpoint render & ring cushion
};

struct DspTelemetrySnapshot {
    float inputDb = -85.0f;
    float outputDb = -85.0f;
    float gateAttenuationDb = 0.0f;
    float noiseFloorDb = -62.0f;
    float ancLockDb = 0.0f;
    float compGainReductionDb = 0.0f;
    bool isClipping = false;
    bool feedbackGuardClamped = false;
    float aecErleDb = 0.0f;
    bool aecDoubleTalk = false;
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
    void reset(uint32_t targetFillSamples, uint32_t primeThresholdSamples = 0) {
        mReadIdx.store(0, std::memory_order_relaxed);
        mWriteIdx.store(0, std::memory_order_release);
        setTargetFill(targetFillSamples, primeThresholdSamples);
        mPrimed = false;
        mStarved = false;
        mFracPos = 0.0;
        mSmoothedFill = static_cast<float>(mTargetFill);
        mLastSample = 0.0f;
        mFadeOldSample = 0.0f;
        mCrossfadeRemaining = 0;
        mCrossfadeTotal = 64;
    }

    uint32_t available() const {
        const uint32_t w = mWriteIdx.load(std::memory_order_acquire);
        const uint32_t r = mReadIdx.load(std::memory_order_acquire);
        return w - r;
    }

    void setTargetFill(uint32_t targetFillSamples, uint32_t primeThresholdSamples = 0) {
        mTargetFill = (targetFillSamples < 64u) ? 64u
            : ((targetFillSamples > Capacity / 2u) ? (Capacity / 2u) : targetFillSamples);
        mPrimeThreshold = (primeThresholdSamples >= mTargetFill)
            ? ((primeThresholdSamples > Capacity / 2u) ? (Capacity / 2u) : primeThresholdSamples)
            : mTargetFill;
    }

    bool trimExcess(uint32_t maxAllowedSamples, uint32_t trimToSamples) {
        const uint32_t w = mWriteIdx.load(std::memory_order_acquire);
        const uint32_t r = mReadIdx.load(std::memory_order_relaxed);
        const uint32_t avail = w - r;
        if (mPrimed && avail > maxAllowedSamples && trimToSamples >= 64u && trimToSamples < avail) {
            mFadeOldSample = mLastSample;
            mCrossfadeTotal = 48;
            mCrossfadeRemaining = 48;
            mReadIdx.store(w - trimToSamples, std::memory_order_release);
            mFracPos = 0.0;
            mSmoothedFill = static_cast<float>(trimToSamples);
            return true;
        }
        return false;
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
            if (avail < mPrimeThreshold) {
                for (uint32_t i = 0; i < count; ++i) dst[i] = 0.0f;
                mSmoothedFill = static_cast<float>(avail);
                return;
            }
            if (avail > mPrimeThreshold) {
                r = w - mPrimeThreshold;
                mReadIdx.store(r, std::memory_order_release);
                avail = mPrimeThreshold;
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
            mCrossfadeTotal = 64;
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
            mCrossfadeTotal = 48;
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
                const float denomFade = static_cast<float>(mCrossfadeTotal > 1 ? mCrossfadeTotal : 64);
                const float alpha = 1.0f - (static_cast<float>(mCrossfadeRemaining) / denomFade);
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
    uint32_t mPrimeThreshold = 256;
    bool mPrimed = false;
    bool mStarved = false;
    double mFracPos = 0.0;
    float mSmoothedFill = 256.0f;
    float mLastSample = 0.0f;
    float mFadeOldSample = 0.0f;
    int32_t mCrossfadeRemaining = 0;
    int32_t mCrossfadeTotal = 64;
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
    float processRightEq(float sample);
    float processSample(float sample);

private:
    Biquad mPrimaryHpf;
    Biquad mSecondaryHpf;
    Biquad mHissLpf;
    std::array<Biquad, 6> mEqBands{};
    std::array<Biquad, 6> mRightEqBands{};
    bool mPerEarEqEnabled = false;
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
    float processSample(
        float input,
        bool enableSuppression,
        float nrFrac,
        bool isDeepNoise,
        int32_t compressorPercent,
        bool wdrcEnabled,
        float preGainLin,
        float& outAvgAttenLinear,
        float& outMaxCompRedDb
    );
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
    double mCurWinPowSum[kNumBands]{};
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

    float mBandCompFastEnv[kNumBands]{};
    float mBandCompSlowEnv[kNumBands]{};
    float mBandWdrcGain[kNumBands]{1.0f, 1.0f, 1.0f, 1.0f, 1.0f};
    float mCompFastAtk = 0.0f;
    float mCompFastRel = 0.0f;
    float mCompSlowAtk = 0.0f;
    float mCompSlowRel = 0.0f;
    float mWdrcAtk = 0.0f;
    float mWdrcRel = 0.0f;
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

/**
 * Tunable headphone active noise canceller (ANC) for standard non-ANC headphones:
 * - Pre-HPF low-frequency reference tap (5 Hz DC blocker + tunable 80–600 Hz Butterworth LPF).
 * - Sub-rate ~3 kHz 40-tap Leaky NLMS forward predictor (compensates real headphone latency on periodic hum),
 *   direct zero-lag broadband feedforward delay line, or hybrid blend.
 * - First-order bilinear all-pass quadrature phase rotator (-180..+180 deg) and independent soft-limited anti-noise sum.
 */
class AdaptiveAncCanceller {
public:
    static constexpr int kTapCount = 40;
    static constexpr int kIrTaps = 32;
    static constexpr int kHistSize = 256;
    static constexpr int kDirectDelaySize = 2048;

    void reset();
    void configure(int32_t sampleRate, float cutoffHz);
    void setSecondaryPath(bool calibrated, const float* ir32);
    float processSample(
        float input,
        bool enabled,
        int32_t mode,
        float targetGain,
        float delayMs,
        float cosPhi,
        float sinPhi
    );
    float getLockGainDb() const { return mLockGainDb; }

private:
    Biquad mBandLpf;
    int32_t mConfiguredRate = 0;
    float mConfiguredCutoff = 0.0f;
    int32_t mDecimFactor = 16;
    int32_t mDecimCount = 0;
    float mDecimAccum = 0.0f;

    double mDcR = 0.999;
    double mDcPrevX = 0.0;
    double mDcPrevY = 0.0;

    double mAllpassC = 0.0;
    double mApPrevX = 0.0;
    double mApPrevY = 0.0;

    float mReconAlpha = 0.1f;
    float mReconState = 0.0f;
    float mSubBassAlpha = 0.01f;
    float mSubBassState = 0.0f;
    float mGainSmoothCoeff = 0.002f;
    float mCurGain = 0.0f;
    bool mGainInitialized = false;
    float mPipelineLagSec = 0.001f;

    float mPrevPredSub = 0.0f;
    float mCurrPredSub = 0.0f;
    float mRefPow = 1e-6f;
    float mSmoothInPow = 1e-8f;
    float mSmoothErrPow = 1e-8f;
    float mLockGainDb = 0.0f;

    bool mUseSecondaryIr = false;
    float mSecondaryIr[kIrTaps]{1.0f};
    int32_t mHistWrite = 0;
    float mHist[kHistSize]{};
    float mFxHist[kHistSize]{};
    float mWeights[kTapCount]{};

    int32_t mDirectWrite = 0;
    float mDirectDelay[kDirectDelaySize]{};
};

/**
 * Optional 5.33 ms streaming STFT (512-pt, 256-hop sine COLA window) + 24-band ERB GRU-lite
 * spectral mask and foreground pitch-comb lock (F0* in 85..320 Hz). Zero heap allocations.
 * Only active when ProcessingMode == NEURAL_FOCUS (4).
 */
class NeuralVoiceMask {
public:
    static constexpr int kMaxFft = 512;
    static constexpr int kMaxBins = kMaxFft / 2 + 1;
    static constexpr int kErbBands = 24;
    static constexpr int kPitchBufSize = 2048;
    static constexpr int kCombBufSize = 1024;

    void reset();
    void configure(int32_t sampleRate);
    float processSample(float input, float nrFrac, bool voiceLock);
    int32_t latencySamples() const { return mHopSize; }
    float lockedF0Hz() const { return mPitchLocked ? mLockedF0Hz : 0.0f; }

private:
    void runHop(float nrFrac, bool voiceLock);
    void fftInPlace(bool inverse);

    int32_t mConfiguredRate = 0;
    int32_t mFftSize = 512;
    int32_t mHopSize = 256;
    int32_t mHopPos = 0;

    float mWindow[kMaxFft]{};
    float mCosTable[kMaxFft / 2]{};
    float mSinTable[kMaxFft / 2]{};
    int32_t mBitRev[kMaxFft]{};
    int32_t mErbStartBin[kErbBands]{};
    int32_t mErbEndBin[kErbBands]{};
    int32_t mBinToBand[kMaxBins]{};

    float mPrevInHalf[kMaxFft / 2]{};
    float mInHop[kMaxFft / 2]{};
    float mOverlapOut[kMaxFft / 2]{};
    float mOutRing[kMaxFft / 2]{};
    float mFftRe[kMaxFft]{};
    float mFftIm[kMaxFft]{};

    float mErbFloor[kErbBands]{};
    float mGruHidden1[kErbBands]{};
    float mGruHidden2[kErbBands]{};
    float mSmoothBinGain[kMaxBins]{};

    float mCandF0Hz = 0.0f;
    float mCandPeriod = 0.0f;
    int32_t mCandStreak = 0;
    bool mPitchLocked = false;
    float mLockedF0Hz = 0.0f;
    float mLockedPeriod = 0.0f;
    int32_t mSilenceHops = 0;

    float mPitchBuf[kPitchBufSize]{};
    int32_t mPitchWrite = 0;
    float mCombRing[kCombBufSize]{};
    int32_t mCombWrite = 0;
};

/**
 * 2-channel broadside delay-and-sum + 24-tap leaky Griffiths-Jim NLMS sidelobe canceller.
 */
class StereoBeamformer {
public:
    static constexpr int kTaps = 24;

    void reset();
    float processSample(float left, float right, bool enabled);
    void processBlock(const float* left, const float* right, float* outMono, int32_t frames, bool enabled);

private:
    float mDiffHist[kTaps]{};
    float mWeights[kTaps]{};
    float mSumPow = 1e-6f;
    float mDiffPow = 1e-6f;
};

class TableTalkDsp {
public:
    void reset();
    void processStereoInputToMono(
        const float* left,
        const float* right,
        float* outMono,
        int32_t frameCount,
        bool beamformingEnabled
    );
    void processBlock(
        const float* inputMono,
        float* outputMonoOut,
        float* outputStereoInterleaved,
        int32_t frameCount,
        const DspParams& params,
        int32_t sampleRate,
        DspTelemetrySnapshot& outMetrics,
        const float* voipFarEndMono = nullptr,
        float* voipNearEndTxOut = nullptr
    );

private:
    TableTalkFilterChain mFilters;
    MultibandNoiseSuppressor mSuppressor;
    FeedbackHowlGuard mHowlGuard;
    AdaptiveAncCanceller mAnc;
    NeuralVoiceMask mNeuralMask;
    StereoBeamformer mBeamformer;
    TableTalkAec mAec;
    float mAecScratch[2048]{};
    float mCurInputGain = 1.0f;
    bool mInputGainInitialized = false;
    float mCurOutGain = 1.0f;
    float mCompEnv = 0.0f;
    float mCompSlowEnv = 0.0f;
    float mDeepCompEnv = 0.0f;
    float mRightDeepCompEnv = 0.0f;
    float mLimEnv = 0.0f;
    float mRightLimEnv = 0.0f;
    int32_t mClipHoldSamples = 0;
    double mPilotPhase = 0.0;

    int32_t mLastRate = 0;
    int32_t mLastProcMode = -1;
    int32_t mLastFidelity = -1;
    int32_t mLastNr = -1;
    bool mLastScoMode = false;
    bool mLastPerEarEq = false;
    float mLastEq[6]{};
    float mLastRightEq[6]{};
};

} // namespace tabletalk
