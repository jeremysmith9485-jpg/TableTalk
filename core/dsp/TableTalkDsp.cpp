#include "TableTalkDsp.h"
#include "TableTalkSimd.h"
#include <algorithm>
#include <cmath>
#include <cstring>

namespace tabletalk {

namespace {
constexpr double kPi = 3.14159265358979323846;

constexpr float kEqFreqs[6] = {125.0f, 250.0f, 500.0f, 1000.0f, 2500.0f, 5000.0f};
constexpr double kEqQs[6] = {0.71, 1.10, 1.20, 1.20, 1.30, 0.71};
constexpr FilterType kEqTypes[6] = {
    FilterType::LOWSHELF,
    FilterType::PEAKING,
    FilterType::PEAKING,
    FilterType::PEAKING,
    FilterType::PEAKING,
    FilterType::HIGHSHELF,
};

inline float clampf(float v, float lo, float hi) {
    if (!std::isfinite(v)) return lo;
    return (v < lo) ? lo : ((v > hi) ? hi : v);
}
} // namespace

void Biquad::reset() {
    mZ1 = 0.0;
    mZ2 = 0.0;
}

float Biquad::process(float input) {
    if (!enabled) return input;
    const double x = std::isfinite(input) ? static_cast<double>(input) : 0.0;
    const double y = mB0 * x + mZ1;
    mZ1 = mB1 * x - mA1 * y + mZ2;
    mZ2 = mB2 * x - mA2 * y;

    if (std::abs(mZ1) < 1e-20) mZ1 = 0.0;
    if (std::abs(mZ2) < 1e-20) mZ2 = 0.0;

    if (!std::isfinite(y) || !std::isfinite(mZ1) || !std::isfinite(mZ2)) {
        reset();
        return 0.0f;
    }
    return static_cast<float>(y);
}

void Biquad::configure(FilterType type, double freqHz, double sampleRate, double q, double gainDb) {
    const double safeRate = std::max(8000.0, sampleRate);
    const double clampedFreq = std::max(10.0, std::min(freqHz, safeRate * 0.46));
    const double safeQ = std::max(0.1, q);
    const double omega = 2.0 * kPi * clampedFreq / safeRate;
    const double sinW = std::sin(omega);
    const double cosW = std::cos(omega);
    const double alpha = sinW / (2.0 * safeQ);

    double rawB0 = 1.0, rawB1 = 0.0, rawB2 = 0.0;
    double rawA0 = 1.0, rawA1 = 0.0, rawA2 = 0.0;

    switch (type) {
        case FilterType::LOWPASS:
            rawB0 = (1.0 - cosW) * 0.5;
            rawB1 = 1.0 - cosW;
            rawB2 = (1.0 - cosW) * 0.5;
            rawA0 = 1.0 + alpha;
            rawA1 = -2.0 * cosW;
            rawA2 = 1.0 - alpha;
            break;
        case FilterType::HIGHPASS:
            rawB0 = (1.0 + cosW) * 0.5;
            rawB1 = -(1.0 + cosW);
            rawB2 = (1.0 + cosW) * 0.5;
            rawA0 = 1.0 + alpha;
            rawA1 = -2.0 * cosW;
            rawA2 = 1.0 - alpha;
            break;
        case FilterType::BANDPASS:
            rawB0 = alpha;
            rawB1 = 0.0;
            rawB2 = -alpha;
            rawA0 = 1.0 + alpha;
            rawA1 = -2.0 * cosW;
            rawA2 = 1.0 - alpha;
            break;
        case FilterType::PEAKING: {
            const double amp = std::pow(10.0, gainDb / 40.0);
            rawB0 = 1.0 + alpha * amp;
            rawB1 = -2.0 * cosW;
            rawB2 = 1.0 - alpha * amp;
            rawA0 = 1.0 + alpha / amp;
            rawA1 = -2.0 * cosW;
            rawA2 = 1.0 - alpha / amp;
            break;
        }
        case FilterType::LOWSHELF: {
            const double amp = std::pow(10.0, gainDb / 40.0);
            const double radicand = std::max(0.0, (amp + 1.0 / amp) * (1.0 / safeQ - 1.0) + 2.0);
            const double shelfAlpha = sinW * 0.5 * std::sqrt(radicand);
            const double twoSqrtAAlpha = 2.0 * std::sqrt(amp) * shelfAlpha;
            rawB0 = amp * ((amp + 1.0) - (amp - 1.0) * cosW + twoSqrtAAlpha);
            rawB1 = 2.0 * amp * ((amp - 1.0) - (amp + 1.0) * cosW);
            rawB2 = amp * ((amp + 1.0) - (amp - 1.0) * cosW - twoSqrtAAlpha);
            rawA0 = (amp + 1.0) + (amp - 1.0) * cosW + twoSqrtAAlpha;
            rawA1 = -2.0 * ((amp - 1.0) + (amp + 1.0) * cosW);
            rawA2 = (amp + 1.0) + (amp - 1.0) * cosW - twoSqrtAAlpha;
            break;
        }
        case FilterType::HIGHSHELF: {
            const double amp = std::pow(10.0, gainDb / 40.0);
            const double radicand = std::max(0.0, (amp + 1.0 / amp) * (1.0 / safeQ - 1.0) + 2.0);
            const double shelfAlpha = sinW * 0.5 * std::sqrt(radicand);
            const double twoSqrtAAlpha = 2.0 * std::sqrt(amp) * shelfAlpha;
            rawB0 = amp * ((amp + 1.0) + (amp - 1.0) * cosW + twoSqrtAAlpha);
            rawB1 = -2.0 * amp * ((amp - 1.0) + (amp + 1.0) * cosW);
            rawB2 = amp * ((amp + 1.0) + (amp - 1.0) * cosW - twoSqrtAAlpha);
            rawA0 = (amp + 1.0) - (amp - 1.0) * cosW + twoSqrtAAlpha;
            rawA1 = 2.0 * ((amp - 1.0) - (amp + 1.0) * cosW);
            rawA2 = (amp + 1.0) - (amp - 1.0) * cosW - twoSqrtAAlpha;
            break;
        }
        case FilterType::ALLPASS:
            rawB0 = 1.0 - alpha;
            rawB1 = -2.0 * cosW;
            rawB2 = 1.0 + alpha;
            rawA0 = 1.0 + alpha;
            rawA1 = -2.0 * cosW;
            rawA2 = 1.0 - alpha;
            break;
    }

    if (std::abs(rawA0) < 1e-12 || !std::isfinite(rawA0)) {
        mB0 = 1.0; mB1 = 0.0; mB2 = 0.0; mA1 = 0.0; mA2 = 0.0;
        reset();
        return;
    }

    mB0 = rawB0 / rawA0;
    mB1 = rawB1 / rawA0;
    mB2 = rawB2 / rawA0;
    mA1 = rawA1 / rawA0;
    mA2 = rawA2 / rawA0;
}

void TableTalkFilterChain::reset() {
    mPrimaryHpf.reset();
    mSecondaryHpf.reset();
    mHissLpf.reset();
    for (auto& band : mEqBands) {
        band.reset();
    }
    for (auto& band : mRightEqBands) {
        band.reset();
    }
}

void TableTalkFilterChain::configure(const DspParams& params, int32_t sampleRate) {
    const double sr = static_cast<double>(sampleRate);
    const bool rateChanged = (sampleRate != mLastConfiguredRate);
    mLastConfiguredRate = sampleRate;

    const bool wasBypassed = mBypassed;
    mBypassed = (params.processingMode == 0);
    mPerEarEqEnabled = params.perEarEqEnabled;
    if (mBypassed) {
        mPrimaryHpf.enabled = false;
        mSecondaryHpf.enabled = false;
        mHissLpf.enabled = false;
        for (auto& band : mEqBands) band.enabled = false;
        for (auto& band : mRightEqBands) band.enabled = false;
        return;
    }

    if (wasBypassed || rateChanged) {
        reset();
    }

    const bool isLowLatency = (params.processingMode == 1);
    const bool isDeepNoise = (params.processingMode == 2);
    const bool isKaraoke = (params.processingMode == 3);
    const bool isSpeechFast = (params.fidelityMode == 0);
    const double nr = static_cast<double>(params.noiseReductionPercent);

    double hpfFreq = 60.0;
    if (!isKaraoke) {
        const double baseHpf = (nr == 0.0)
            ? 45.0
            : (isLowLatency ? (75.0 + (nr / 100.0) * 45.0) : (70.0 + (nr / 100.0) * 30.0));
        hpfFreq = isSpeechFast ? std::max(110.0, baseHpf) : baseHpf;
    }

    if (!mPrimaryHpf.enabled) mPrimaryHpf.reset();
    mPrimaryHpf.enabled = true;
    mPrimaryHpf.configure(FilterType::HIGHPASS, hpfFreq, sr, 0.707);

    const bool wantSec = isDeepNoise && nr > 0.0;
    if (wantSec && !mSecondaryHpf.enabled) mSecondaryHpf.reset();
    mSecondaryHpf.enabled = wantSec;
    if (wantSec) {
        mSecondaryHpf.configure(FilterType::HIGHPASS, hpfFreq, sr, 0.707);
    }

    const bool lpfEnabled = isKaraoke
        ? params.scoMode
        : ((nr > 0.0) || isSpeechFast || params.scoMode);
    if (lpfEnabled && !mHissLpf.enabled) mHissLpf.reset();
    mHissLpf.enabled = lpfEnabled;
    if (lpfEnabled) {
        double lpfFreq = 5500.0;
        if (!isKaraoke) {
            const double baseLpf = (nr == 0.0)
                ? (params.scoMode ? 5500.0 : 14000.0)
                : (isLowLatency ? (9600.0 - nr * 18.0) : (8200.0 - nr * 16.0));
            lpfFreq = isSpeechFast ? std::min(7200.0, baseLpf) : baseLpf;
            if (params.scoMode) {
                lpfFreq = std::min(lpfFreq, 5500.0);
            }
        }
        mHissLpf.configure(FilterType::LOWPASS, lpfFreq, sr, 0.707);
    }

    for (int i = 0; i < 6; ++i) {
        const double g = (params.scoMode && i == 5 && params.eqGains[i] > 0.0f)
            ? 0.0
            : static_cast<double>(params.eqGains[i]);
        if (std::abs(g) < 0.1) {
            mEqBands[i].enabled = false;
        } else {
            if (!mEqBands[i].enabled) mEqBands[i].reset();
            mEqBands[i].enabled = true;
            mEqBands[i].configure(kEqTypes[i], static_cast<double>(kEqFreqs[i]), sr, kEqQs[i], g);
        }

        if (mPerEarEqEnabled) {
            const double gr = (params.scoMode && i == 5 && params.rightEqGains[i] > 0.0f)
                ? 0.0
                : static_cast<double>(params.rightEqGains[i]);
            if (std::abs(gr) < 0.1) {
                mRightEqBands[i].enabled = false;
            } else {
                if (!mRightEqBands[i].enabled) mRightEqBands[i].reset();
                mRightEqBands[i].enabled = true;
                mRightEqBands[i].configure(kEqTypes[i], static_cast<double>(kEqFreqs[i]), sr, kEqQs[i], gr);
            }
        } else {
            mRightEqBands[i].enabled = false;
        }
    }
}

float TableTalkFilterChain::processPreFilters(float sample) {
    if (mBypassed) return sample;
    float y = mPrimaryHpf.process(sample);
    y = mSecondaryHpf.process(y);
    return mHissLpf.process(y);
}

float TableTalkFilterChain::processEq(float sample) {
    if (mBypassed) return sample;
    float y = sample;
    for (auto& band : mEqBands) {
        y = band.process(y);
    }
    return y;
}

float TableTalkFilterChain::processRightEq(float sample) {
    if (mBypassed) return sample;
    if (!mPerEarEqEnabled) return processEq(sample);
    float y = sample;
    for (auto& band : mRightEqBands) {
        y = band.process(y);
    }
    return y;
}

float TableTalkFilterChain::processSample(float sample) {
    return processEq(processPreFilters(sample));
}

void MultibandNoiseSuppressor::reset() {
    mLp1600a.reset(); mLp1600b.reset(); mHp1600a.reset(); mHp1600b.reset();
    mAp3800Low.reset(); mAp650High.reset(); mAp240High.reset(); mAp240Mid.reset();
    mLp650a.reset(); mLp650b.reset(); mHp650a.reset(); mHp650b.reset();
    mLp240a.reset(); mLp240b.reset(); mHp240a.reset(); mHp240b.reset();
    mLp3800a.reset(); mLp3800b.reset(); mHp3800a.reset(); mHp3800b.reset();

    for (int i = 0; i < kNumBands; ++i) {
        mFastPower[i] = 1e-8f;
        mSlowPower[i] = 1e-8f;
        mModPeak[i] = 1e-4f;
        mModValley[i] = 1e-4f;
        mNoiseFloorDb[i] = -62.0f;
        mPrevWienerGain[i] = 1.0f;
        mSmoothGain[i] = 1.0f;
        mBandCompFastEnv[i] = 0.0f;
        mBandCompSlowEnv[i] = 0.0f;
        mBandWdrcGain[i] = 1.0f;
        mCurWinPowSum[i] = 0.0;
        for (int w = 0; w < kMinWindows; ++w) {
            mMinWinDb[i][w] = -62.0f;
        }
    }
    mMinWinIdx = 0;
    mMinWinSampleCount = 0;
    mWarmupSamples = 0;
    mMinInitDone = false;
    mTnrFastEnv[0] = 0.0f; mTnrFastEnv[1] = 0.0f;
    mTnrBaseEnv[0] = 1e-4f; mTnrBaseEnv[1] = 1e-4f;
    mTnrGain[0] = 1.0f; mTnrGain[1] = 1.0f;
}

void MultibandNoiseSuppressor::configure(int32_t sampleRate) {
    const int32_t safeRate = std::max(8000, sampleRate);
    if (safeRate == mConfiguredRate) return;
    mConfiguredRate = safeRate;
    reset();

    const double sr = static_cast<double>(safeRate);
    constexpr double kLrQ = 0.7071067811865476;
    const double f0 = std::min(240.0, sr * 0.10);
    const double f1 = std::min(650.0, sr * 0.18);
    const double f2 = std::min(1600.0, sr * 0.28);
    const double f3 = std::min(3800.0, sr * 0.38);

    mLp1600a.configure(FilterType::LOWPASS, f2, sr, kLrQ);
    mLp1600b.configure(FilterType::LOWPASS, f2, sr, kLrQ);
    mHp1600a.configure(FilterType::HIGHPASS, f2, sr, kLrQ);
    mHp1600b.configure(FilterType::HIGHPASS, f2, sr, kLrQ);

    mAp3800Low.configure(FilterType::ALLPASS, f3, sr, kLrQ);
    mAp650High.configure(FilterType::ALLPASS, f1, sr, kLrQ);
    mAp240High.configure(FilterType::ALLPASS, f0, sr, kLrQ);
    mAp240Mid.configure(FilterType::ALLPASS, f0, sr, kLrQ);

    mLp650a.configure(FilterType::LOWPASS, f1, sr, kLrQ);
    mLp650b.configure(FilterType::LOWPASS, f1, sr, kLrQ);
    mHp650a.configure(FilterType::HIGHPASS, f1, sr, kLrQ);
    mHp650b.configure(FilterType::HIGHPASS, f1, sr, kLrQ);

    mLp240a.configure(FilterType::LOWPASS, f0, sr, kLrQ);
    mLp240b.configure(FilterType::LOWPASS, f0, sr, kLrQ);
    mHp240a.configure(FilterType::HIGHPASS, f0, sr, kLrQ);
    mHp240b.configure(FilterType::HIGHPASS, f0, sr, kLrQ);

    mLp3800a.configure(FilterType::LOWPASS, f3, sr, kLrQ);
    mLp3800b.configure(FilterType::LOWPASS, f3, sr, kLrQ);
    mHp3800a.configure(FilterType::HIGHPASS, f3, sr, kLrQ);
    mHp3800b.configure(FilterType::HIGHPASS, f3, sr, kLrQ);

    const float srf = static_cast<float>(safeRate);
    mMinWinLenSamples = std::max(1, static_cast<int32_t>(0.150f * srf));
    mWarmupTargetSamples = std::max(64, static_cast<int32_t>(0.040f * srf));
    mPowAtk = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.003f * srf));
    mPowRel = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.026f * srf));
    mSlowPowCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.025f * srf));
    mModFastCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.006f * srf));
    mModSlowCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.130f * srf));
    mNoiseDownCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.280f * srf));
    mNoiseUpStatStepDb = 16.0f / srf; // Fast tracking for steady & fluctuating crowd floors
    mNoiseUpModStepDb = 5.5f / srf;   // Sliding-minimum tracking up to crowd floor
    mNoiseToneStepDb = 0.15f / srf;   // Sustained pure-tone safety guard
    mGainAtk = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.0025f * srf));
    mGainRelLow = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.044f * srf));
    mGainRelDeep = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.042f * srf));
    mTnrFastAtk = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.00025f * srf));
    mTnrFastRel = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.006f * srf));
    mTnrBaseCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.045f * srf));
    mTnrGainAtk = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.0003f * srf));
    mTnrGainRel = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.028f * srf));
    mCompFastAtk = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.00005f * srf));
    mCompFastRel = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.016f * srf));
    mCompSlowAtk = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.085f * srf));
    mCompSlowRel = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.140f * srf));
    mWdrcAtk = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.008f * srf));
    mWdrcRel = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.025f * srf));
}

void MultibandNoiseSuppressor::splitBands(float input, float outBands[kNumBands]) {
    const float lp2 = mLp1600b.process(mLp1600a.process(input));
    const float hp2 = mHp1600b.process(mHp1600a.process(input));

    const float lowMid = mAp3800Low.process(lp2);
    const float subLow = mLp650b.process(mLp650a.process(lowMid));
    const float band2Raw = mHp650b.process(mHp650a.process(lowMid));

    outBands[0] = mLp240b.process(mLp240a.process(subLow));
    outBands[1] = mHp240b.process(mHp240a.process(subLow));
    outBands[2] = mAp240Mid.process(band2Raw);

    const float high = mAp240High.process(mAp650High.process(hp2));
    outBands[3] = mLp3800b.process(mLp3800a.process(high));
    outBands[4] = mHp3800b.process(mHp3800a.process(high));
}

float MultibandNoiseSuppressor::processSample(
    float input,
    bool enableSuppression,
    float nrFrac,
    bool isDeepNoise,
    int32_t compressorPercent,
    bool wdrcEnabled,
    float preGainLin,
    float& outAvgAttenLinear,
    float& outMaxCompRedDb
) {
    static constexpr float kNoiseCeilDb[kNumBands] = {-8.0f, -10.0f, -10.0f, -12.0f, -10.0f};
    static constexpr float kMinGainLowDb[kNumBands] = {-24.0f, -20.0f, -18.0f, -16.0f, -22.0f};
    static constexpr float kMinGainDeepDb[kNumBands] = {-32.0f, -28.0f, -26.0f, -24.0f, -30.0f};
    static constexpr float kBaseBeta[kNumBands] = {2.25f, 1.60f, 1.40f, 1.25f, 2.00f};

    float bands[kNumBands]{};
    splitBands(input, bands);

    float modDepth[kNumBands]{};
    float bandDb[kNumBands]{};
    float slowDb[kNumBands]{};
    float snrPost[kNumBands]{};
    float sumBandDb = 0.0f;

    for (int k = 0; k < kNumBands; ++k) {
        const float b = bands[k];
        const float pInst = b * b + 1e-12f;
        if (!std::isfinite(mFastPower[k])) mFastPower[k] = 1e-8f;
        if (!std::isfinite(mSlowPower[k])) mSlowPower[k] = 1e-8f;
        mFastPower[k] += ((pInst > mFastPower[k]) ? mPowAtk : mPowRel) * (pInst - mFastPower[k]);
        mSlowPower[k] += mSlowPowCoeff * (pInst - mSlowPower[k]);

        const float env = std::sqrt(mFastPower[k]);
        if (!std::isfinite(mModPeak[k])) mModPeak[k] = 1e-4f;
        if (!std::isfinite(mModValley[k])) mModValley[k] = 1e-4f;
        mModPeak[k] += ((env > mModPeak[k]) ? mModFastCoeff : mModSlowCoeff) * (env - mModPeak[k]);
        mModValley[k] += ((env < mModValley[k]) ? mModFastCoeff : mModSlowCoeff) * (env - mModValley[k]);

        const float modRaw = (mModPeak[k] - mModValley[k]) / (mModPeak[k] + 1e-6f);
        modDepth[k] = clampf(modRaw, 0.0f, 1.0f);

        bandDb[k] = clampf(10.0f * std::log10(std::max(1e-10f, mFastPower[k])), -88.0f, 0.0f);
        slowDb[k] = clampf(10.0f * std::log10(std::max(1e-10f, mSlowPower[k])), -88.0f, 0.0f);
        sumBandDb += bandDb[k];
        if (mMinInitDone) {
            mCurWinPowSum[k] += static_cast<double>(pInst);
        }
    }

    if (!mMinInitDone) {
        ++mWarmupSamples;
        if (mWarmupSamples >= mWarmupTargetSamples) {
            mMinInitDone = true;
            for (int k = 0; k < kNumBands; ++k) {
                mCurWinPowSum[k] = 0.0;
                for (int w = 0; w < kMinWindows; ++w) {
                    mMinWinDb[k][w] = slowDb[k];
                }
            }
            mMinWinSampleCount = 0;
        }
    } else {
        ++mMinWinSampleCount;
        if (mMinWinSampleCount >= mMinWinLenSamples) {
            mMinWinSampleCount = 0;
            mMinWinIdx = (mMinWinIdx + 1) % kMinWindows;
            for (int k = 0; k < kNumBands; ++k) {
                const double meanPow = std::max(1e-10, mCurWinPowSum[k] / static_cast<double>(mMinWinLenSamples));
                mMinWinDb[k][mMinWinIdx] = clampf(static_cast<float>(10.0 * std::log10(meanPow)), -88.0f, 0.0f);
                mCurWinPowSum[k] = 0.0;
            }
        }
    }

    for (int k = 0; k < kNumBands; ++k) {
        if (!std::isfinite(mNoiseFloorDb[k])) mNoiseFloorDb[k] = -62.0f;

        float minStatDb = slowDb[k];
        if (mMinInitDone) {
            // 2nd-smallest block-mean value across the 8 sub-windows (~18th percentile)
            float m0 = 1e9f, m1 = 1e9f;
            for (int w = 0; w < kMinWindows; ++w) {
                const float v = mMinWinDb[k][w];
                if (v < m0) {
                    m1 = m0; m0 = v;
                } else if (v < m1) {
                    m1 = v;
                }
            }
            minStatDb = m1;
        }

        float maxOtherBandDb = -88.0f;
        for (int j = 0; j < kNumBands; ++j) {
            if (j != k && bandDb[j] > maxOtherBandDb) {
                maxOtherBandDb = bandDb[j];
            }
        }
        const bool isSustainedTone = (bandDb[k] > -48.0f) &&
            (((bandDb[k] - maxOtherBandDb) > 11.5f) || ((k >= 1 && k <= 3) && (modDepth[k] < 0.06f)));
        const float modFactor = 1.0f - clampf(modDepth[k] / 0.58f, 0.0f, 1.0f);
        const float biasDb = isDeepNoise ? (2.9f + 1.2f * modFactor) : (2.2f + 1.2f * modFactor);

        if (bandDb[k] < mNoiseFloorDb[k]) {
            mNoiseFloorDb[k] += mNoiseDownCoeff * (bandDb[k] - mNoiseFloorDb[k]);
        } else if (isSustainedTone) {
            const float step = (modDepth[k] < 0.22f) ? mNoiseToneStepDb : mNoiseUpModStepDb * 0.03f;
            mNoiseFloorDb[k] = std::min(bandDb[k], mNoiseFloorDb[k] + step);
        } else {
            const float targetFloor = std::min(bandDb[k], minStatDb + biasDb);
            if (targetFloor > mNoiseFloorDb[k]) {
                const float step = (modDepth[k] < 0.50f) ? mNoiseUpStatStepDb : mNoiseUpModStepDb;
                mNoiseFloorDb[k] = std::min(targetFloor, mNoiseFloorDb[k] + step);
            } else if (modDepth[k] < 0.42f) {
                mNoiseFloorDb[k] = std::min(bandDb[k], mNoiseFloorDb[k] + mNoiseUpStatStepDb * 0.35f);
            }
        }
        mNoiseFloorDb[k] = clampf(mNoiseFloorDb[k], -82.0f, kNoiseCeilDb[k]);

        const float noiseLin = std::pow(10.0f, mNoiseFloorDb[k] * 0.1f);
        snrPost[k] = std::max(0.0f, mFastPower[k] / std::max(1e-10f, noiseLin));
    }

    float g[kNumBands]{1.0f, 1.0f, 1.0f, 1.0f, 1.0f};
    if (enableSuppression) {
        // Cross-band vocal speech cue from fundamental & formant core protects foreground speech
        const float mod0 = clampf(modDepth[0] / 0.35f, 0.0f, 1.0f);
        const float coreSnrLin =
            0.15f * snrPost[0] * mod0 +
            0.35f * snrPost[1] +
            0.30f * snrPost[2] +
            0.20f * snrPost[3];
        const float coreSnrDb = 10.0f * std::log10(std::max(1.0f, coreSnrLin));
        const float coreMod = std::max(modDepth[1], std::max(modDepth[2], modDepth[3]));
        const float voicePresence = clampf(
            (coreSnrDb - 2.6f) / 7.0f * (0.30f + 0.70f * clampf(coreMod / 0.35f, 0.0f, 1.0f)),
            0.0f,
            1.0f
        );

        const float modeBetaScale = isDeepNoise ? 1.38f : 1.0f;
        const float gainRel = isDeepNoise ? mGainRelDeep : mGainRelLow;

        for (int k = 0; k < kNumBands; ++k) {
            const float gamma = std::max(0.0f, snrPost[k] - 1.0f);
            const float xi = 0.85f * (mPrevWienerGain[k] * mPrevWienerGain[k]) * std::max(0.0f, snrPost[k] - 0.5f) +
                             0.15f * gamma;

            const float bandSnrDb = 10.0f * std::log10(std::max(1.0f, snrPost[k]));
            const float bandSpp = clampf(
                clampf((bandSnrDb - 2.4f) / 6.5f, 0.0f, 1.0f) * 0.65f + 0.35f * voicePresence,
                0.0f,
                1.0f
            );
            float modRelief = 1.0f - 0.52f * modDepth[k];
            if (k == 1 || k == 4) {
                modRelief *= (1.0f - 0.28f * voicePresence);
            }
            const float babbleBoost = isDeepNoise ? (1.0f + 1.75f * (1.0f - bandSpp)) : (1.0f + 1.25f * (1.0f - bandSpp));
            const float beta = std::max(0.05f, kBaseBeta[k] * nrFrac * modeBetaScale * modRelief * babbleBoost);
            const float wiener = (xi > 1e-6f) ? (xi / (xi + beta)) : 0.0f;

            const float maxCutDb = (isDeepNoise ? kMinGainDeepDb[k] : kMinGainLowDb[k]) * nrFrac;
            const float minGainLin = std::pow(10.0f, maxCutDb / 20.0f);
            const float targetGain = minGainLin + (1.0f - minGainLin) * wiener;
            mPrevWienerGain[k] = clampf(targetGain, minGainLin, 1.0f);

            if (!std::isfinite(mSmoothGain[k])) mSmoothGain[k] = 1.0f;
            const float coeff = (targetGain > mSmoothGain[k]) ? mGainAtk : gainRel;
            mSmoothGain[k] += coeff * (targetGain - mSmoothGain[k]);
        }

        // Parallel Zero-Delay Transient Noise Reduction (silverware, dishes, chair scrapes) on Bands 3 & 4
        const float coreEnv = std::sqrt(mFastPower[2]);
        for (int t = 0; t < 2; ++t) {
            const int bandIdx = t + 3;
            const float absB = std::abs(bands[bandIdx]);
            if (!std::isfinite(mTnrFastEnv[t])) mTnrFastEnv[t] = 0.0f;
            if (!std::isfinite(mTnrBaseEnv[t])) mTnrBaseEnv[t] = 1e-4f;
            mTnrFastEnv[t] += ((absB > mTnrFastEnv[t]) ? mTnrFastAtk : mTnrFastRel) * (absB - mTnrFastEnv[t]);
            mTnrBaseEnv[t] += mTnrBaseCoeff * (absB - mTnrBaseEnv[t]);

            const float ratio = mTnrFastEnv[t] / std::max(1e-4f, mTnrBaseEnv[t]);
            const float thresh = (t == 1) ? 4.2f : 5.5f;
            float tnrTarget = 1.0f;
            if (ratio > thresh && mTnrFastEnv[t] > 0.025f) {
                const float sharpExcess = clampf((ratio - thresh) / thresh, 0.0f, 1.0f);
                const float hfDominance = (t == 1)
                    ? clampf(mTnrFastEnv[1] / (coreEnv * 0.6f + 0.01f), 0.35f, 1.0f)
                    : 0.75f;
                const float maxClatterCutDb = (isDeepNoise ? -16.0f : -10.0f) * nrFrac * sharpExcess * hfDominance;
                tnrTarget = std::pow(10.0f, maxClatterCutDb / 20.0f);
            }
            if (!std::isfinite(mTnrGain[t])) mTnrGain[t] = 1.0f;
            const float tnrCoeff = (tnrTarget < mTnrGain[t]) ? mTnrGainAtk : mTnrGainRel;
            mTnrGain[t] += tnrCoeff * (tnrTarget - mTnrGain[t]);
        }

        g[0] = mSmoothGain[0];
        g[1] = mSmoothGain[1];
        g[2] = mSmoothGain[2];
        g[3] = mSmoothGain[3] * mTnrGain[0];
        g[4] = mSmoothGain[4] * mTnrGain[1];

        const double num =
            static_cast<double>(mFastPower[0]) * g[0] +
            static_cast<double>(mFastPower[1]) * g[1] +
            static_cast<double>(mFastPower[2]) * g[2] +
            static_cast<double>(mFastPower[3]) * g[3] +
            static_cast<double>(mFastPower[4]) * g[4];
        const double den =
            static_cast<double>(mFastPower[0]) +
            static_cast<double>(mFastPower[1]) +
            static_cast<double>(mFastPower[2]) +
            static_cast<double>(mFastPower[3]) +
            static_cast<double>(mFastPower[4]) + 1e-12;
        outAvgAttenLinear = clampf(static_cast<float>(num / den), 1e-3f, 1.0f);
    } else {
        outAvgAttenLinear = 1.0f;
    }

    const int32_t compPct = std::max(0, std::min(100, compressorPercent));
    const float compFrac = static_cast<float>(compPct) / 100.0f;
    const float compThreshDb = -6.2f - 11.6f * compFrac;
    const float compRatio = 2.0f + 18.0f * compFrac;
    const float compSlope = 1.0f - (1.0f / compRatio);
    const float gainDbOffset = 20.0f * std::log10(std::max(1e-3f, preGainLin));

    float yBandArr[kNumBands]{};
    for (int k = 0; k < kNumBands; ++k) {
        float yBand = bands[k] * g[k];

        if (wdrcEnabled) {
            const float envDb = bandDb[k] + gainDbOffset;
            const bool active = !enableSuppression
                ? (envDb > -62.0f && (modDepth[k] > 0.08f || envDb > -52.0f))
                : (snrPost[k] > 1.8f);
            float targetWdrc = 1.0f;
            if (k >= 1 && active && envDb > -62.0f && envDb < -22.0f) {
                const float liftFrac = clampf((-22.0f - envDb) / 24.0f, 0.0f, 1.0f);
                const float maxLiftDb = (k >= 3) ? 6.5f : 4.2f;
                targetWdrc = std::pow(10.0f, (maxLiftDb * liftFrac) / 20.0f);
            }
            if (!std::isfinite(mBandWdrcGain[k])) mBandWdrcGain[k] = 1.0f;
            const float wCoeff = (targetWdrc > mBandWdrcGain[k]) ? mWdrcRel : mWdrcAtk;
            mBandWdrcGain[k] += wCoeff * (targetWdrc - mBandWdrcGain[k]);
            yBand *= mBandWdrcGain[k];
        } else {
            mBandWdrcGain[k] += mWdrcAtk * (1.0f - mBandWdrcGain[k]);
        }

        if (compPct > 0) {
            const float absB = std::abs(yBand) * preGainLin;
            if (!std::isfinite(mBandCompSlowEnv[k])) mBandCompSlowEnv[k] = 0.0f;
            if (!std::isfinite(mBandCompFastEnv[k])) mBandCompFastEnv[k] = 0.0f;
            const float slowIn = std::min(absB, mBandCompSlowEnv[k] * 2.5f + 0.04f);
            mBandCompSlowEnv[k] += ((slowIn > mBandCompSlowEnv[k]) ? mCompSlowAtk : mCompSlowRel) * (slowIn - mBandCompSlowEnv[k]);
            const float fastTarget = std::max(absB, mBandCompSlowEnv[k]);
            mBandCompFastEnv[k] += ((fastTarget > mBandCompFastEnv[k]) ? mCompFastAtk : mCompFastRel) * (fastTarget - mBandCompFastEnv[k]);
        } else {
            mBandCompSlowEnv[k] = 0.0f;
            mBandCompFastEnv[k] = 0.0f;
        }
        yBandArr[k] = yBand;
    }

    float ySum = 0.0f;
    if (compPct > 0) {
        const float threshLin = std::pow(10.0f, compThreshDb / 20.0f);
        for (int k = 0; k < kNumBands; ++k) {
            const float leftEnv = (k > 0) ? mBandCompFastEnv[k - 1] : 0.0f;
            const float rightEnv = (k < kNumBands - 1) ? mBandCompFastEnv[k + 1] : 0.0f;
            const float coupledNeighbor = std::max(0.58f * leftEnv, 0.30f * rightEnv);
            const float effEnv = (mBandCompFastEnv[k] > threshLin * 0.70f)
                ? std::max(mBandCompFastEnv[k], coupledNeighbor)
                : mBandCompFastEnv[k];
            const float envDb = 20.0f * std::log10(std::max(1e-6f, effEnv));
            const float overDb = envDb - compThreshDb;
            float redDb = 0.0f;
            if (overDb > -1.0f) {
                if (overDb < 1.0f) {
                    const float knee = overDb + 1.0f;
                    redDb = compSlope * 2.10f * (knee * knee) * 0.25f;
                } else {
                    redDb = std::min(24.0f, compSlope * 2.10f * overDb);
                }
            }
            if (redDb > 0.0f) {
                if (redDb > outMaxCompRedDb) outMaxCompRedDb = redDb;
                yBandArr[k] *= std::pow(10.0f, -redDb / 20.0f);
            }
            ySum += yBandArr[k];
        }
    } else {
        for (int k = 0; k < kNumBands; ++k) {
            ySum += yBandArr[k];
        }
    }
    return ySum;
}

float MultibandNoiseSuppressor::getSpeechNoiseFloorDb() const {
    return 0.5f * (mNoiseFloorDb[2] + mNoiseFloorDb[3]);
}

void RoomSimSynth::ensureConfigured(int32_t sampleRate) {
    if (mConfiguredRate == sampleRate) return;
    mConfiguredRate = sampleRate;
    mRumbleFilter.reset();
    mMurmurFilter.reset();
    mFormant1.reset();
    mFormant2.reset();
    mRumbleFilter.configure(FilterType::LOWPASS, 140.0, static_cast<double>(sampleRate), 0.707);
    mMurmurFilter.configure(FilterType::BANDPASS, 460.0, static_cast<double>(sampleRate), 1.4);
    updateFormants(sampleRate);
}

void RoomSimSynth::updateFormants(int32_t sampleRate) {
    static constexpr double kSteps[8][4] = {
        {154.0, 560.0, 2200.0, 1.0},
        {166.0, 680.0, 2480.0, 1.0},
        {178.0, 520.0, 2650.0, 1.0},
        {160.0, 620.0, 2300.0, 0.0},
        {172.0, 740.0, 2550.0, 1.0},
        {182.0, 500.0, 2760.0, 1.0},
        {162.0, 640.0, 2150.0, 1.0},
        {150.0, 580.0, 2260.0, 0.0},
    };
    const double* step = kSteps[mSyllableIndex];
    mFormant1.configure(FilterType::BANDPASS, step[1], static_cast<double>(sampleRate), 4.5);
    mFormant2.configure(FilterType::BANDPASS, step[2], static_cast<double>(sampleRate), 5.5);
}

double RoomSimSynth::nextWhiteNoise() {
    mLcgState = (mLcgState * 25214903917ULL + 11ULL) & ((1ULL << 48) - 1ULL);
    const double u = static_cast<double>(mLcgState >> 16) / 4294967296.0;
    return u * 2.0 - 1.0;
}

void RoomSimSynth::fillBlock(float* output, int32_t frameCount, int32_t sampleRate) {
    static constexpr double kSteps[8][4] = {
        {154.0, 560.0, 2200.0, 1.0},
        {166.0, 680.0, 2480.0, 1.0},
        {178.0, 520.0, 2650.0, 1.0},
        {160.0, 620.0, 2300.0, 0.0},
        {172.0, 740.0, 2550.0, 1.0},
        {182.0, 500.0, 2760.0, 1.0},
        {162.0, 640.0, 2150.0, 1.0},
        {150.0, 580.0, 2260.0, 0.0},
    };
    ensureConfigured(sampleRate);
    const int32_t stepSamples = std::max(1, static_cast<int32_t>(sampleRate * 0.32));

    for (int32_t i = 0; i < frameCount; ++i) {
        if (mSyllableSamples >= stepSamples) {
            mSyllableSamples = 0;
            mSyllableIndex = (mSyllableIndex + 1) % 8;
            updateFormants(sampleRate);
        }
        ++mSyllableSamples;

        const double* step = kSteps[mSyllableIndex];
        mSpeechEnv += 0.0025 * (step[3] - mSpeechEnv);

        const double white = nextWhiteNoise();
        mPinkB0 = 0.99765 * mPinkB0 + white * 0.0990460;
        mPinkB1 = 0.96300 * mPinkB1 + white * 0.2965164;
        mPinkB2 = 0.57000 * mPinkB2 + white * 1.0526913;
        const float pink = static_cast<float>((mPinkB0 + mPinkB1 + mPinkB2 + white * 0.1848) * 0.12);

        const float rumble = mRumbleFilter.process(pink) * 0.55f;
        const float murmur = mMurmurFilter.process(pink) * 0.22f;

        mSawPhase += step[0] / static_cast<double>(sampleRate);
        if (mSawPhase >= 1.0) mSawPhase -= 1.0;
        const float saw = static_cast<float>(2.0 * mSawPhase - 1.0);
        const float f1 = mFormant1.process(saw);
        const float f2 = mFormant2.process(saw);
        const float voice = (f1 * 0.52f + f2 * 0.36f) * static_cast<float>(mSpeechEnv) * 0.38f;

        output[i] = clampf(rumble + murmur + voice, -0.95f, 0.95f);
    }
}

void ChimeSynth::trigger() {
    mCursor.store(0, std::memory_order_release);
}

void ChimeSynth::mixInto(float* monoBuffer, int32_t frameCount, int32_t sampleRate) {
    int32_t cursor = mCursor.load(std::memory_order_acquire);
    if (cursor < 0) return;

    static constexpr float kNoteFreqs[4] = {523.25f, 659.25f, 783.99f, 1046.50f};
    const int32_t totalSamples = static_cast<int32_t>(sampleRate * 1.25f);
    const int32_t noteInterval = std::max(1, static_cast<int32_t>(sampleRate * 0.30f));
    const int32_t noteLen = std::max(1, static_cast<int32_t>(sampleRate * 0.35f));

    for (int32_t i = 0; i < frameCount; ++i) {
        if (cursor >= totalSamples) {
            mCursor.store(-1, std::memory_order_release);
            return;
        }
        float sum = 0.0f;
        for (int n = 0; n < 4; ++n) {
            const int32_t local = cursor - n * noteInterval;
            if (local >= 0 && local < noteLen) {
                const float t = static_cast<float>(local) / static_cast<float>(sampleRate);
                const float env = (t < 0.01f) ? (t / 0.01f) : std::exp(-9.0f * (t - 0.01f));
                const double phase = 2.0 * kPi * kNoteFreqs[n] * t;
                sum += (static_cast<float>(std::sin(phase)) * 0.85f +
                        static_cast<float>(std::sin(phase * 2.0)) * 0.12f) * env * 0.18f;
            }
        }
        monoBuffer[i] = clampf(monoBuffer[i] + sum, -0.98f, 0.98f);
        ++cursor;
    }
    mCursor.store(cursor, std::memory_order_release);
}

void FeedbackHowlGuard::reset() {
    mHpf1600.reset();
    mLpf1200.reset();
    mNotch.reset();
    mHoldSamples = 0;
    mHalfPeriodSamples = 0;
    mReconfigCooldown = 0;
    mWasHowlActive = false;
    mPrevHf = 0.0f;
    mAvgHalfPeriod = 12.0f;
    mNotchFreqHz = 4000.0;
    mHfEnv = 0.0f;
    mMidEnv = 0.0f;
    mHfPeak = 1e-4f;
    mHfValley = 1e-4f;
    mNotchMix = 0.0f;
}

void FeedbackHowlGuard::configure(int32_t sampleRate) {
    const int32_t safeRate = std::max(8000, sampleRate);
    if (safeRate == mConfiguredRate) return;
    mConfiguredRate = safeRate;
    reset();

    const double sr = static_cast<double>(safeRate);
    mHpf1600.configure(FilterType::HIGHPASS, std::min(1600.0, sr * 0.30), sr, 0.707);
    mLpf1200.configure(FilterType::LOWPASS, std::min(1200.0, sr * 0.22), sr, 0.707);
    mNotch.configure(FilterType::PEAKING, std::min(4000.0, sr * 0.42), sr, 3.5, -20.0);

    const float srf = static_cast<float>(safeRate);
    mHoldThreshSamples = std::max(64, static_cast<int32_t>(0.055f * srf));
    mEnvAtk = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.004f * srf));
    mEnvRel = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.025f * srf));
    mModFast = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.006f * srf));
    mModSlowPeak = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.090f * srf));
    mModSlowValley = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.035f * srf));
    mMixAtk = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.015f * srf));
    mMixRel = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.500f * srf));
}

float FeedbackHowlGuard::processSample(float input) {
    const float safeIn = std::isfinite(input) ? input : 0.0f;
    const float hf = mHpf1600.process(safeIn);
    const float mid = mLpf1200.process(safeIn);

    const float absHf = std::abs(hf);
    const float absMid = std::abs(mid);
    if (!std::isfinite(mHfEnv)) mHfEnv = 0.0f;
    if (!std::isfinite(mMidEnv)) mMidEnv = 0.0f;
    mHfEnv += ((absHf > mHfEnv) ? mEnvAtk : mEnvRel) * (absHf - mHfEnv);
    mMidEnv += ((absMid > mMidEnv) ? mEnvAtk : mEnvRel) * (absMid - mMidEnv);

    if (!std::isfinite(mHfPeak)) mHfPeak = 1e-4f;
    if (!std::isfinite(mHfValley)) mHfValley = 1e-4f;
    mHfPeak += ((mHfEnv > mHfPeak) ? mModFast : mModSlowPeak) * (mHfEnv - mHfPeak);
    mHfValley += ((mHfEnv < mHfValley) ? mModFast : mModSlowValley) * (mHfEnv - mHfValley);
    const float hfMod = clampf((mHfPeak - mHfValley) / (mHfPeak + 1e-6f), 0.0f, 1.0f);

    const int32_t maxHalf = std::max(4, mConfiguredRate / 1800);
    mHalfPeriodSamples = std::min(mConfiguredRate, mHalfPeriodSamples + 1);
    if ((mPrevHf <= 0.0f && hf > 0.0f) || (mPrevHf >= 0.0f && hf < 0.0f)) {
        if (mHalfPeriodSamples >= 2 && mHalfPeriodSamples <= maxHalf) {
            mAvgHalfPeriod += 0.12f * (static_cast<float>(mHalfPeriodSamples) - mAvgHalfPeriod);
        }
        mHalfPeriodSamples = 0;
    }
    mPrevHf = hf;

    const bool instantTrigger = (mHfEnv > 0.10f) && (mHfEnv > mMidEnv * 1.8f) && (hfMod < 0.10f);
    if (instantTrigger) {
        mHoldSamples = std::min(mHoldThreshSamples + mConfiguredRate, mHoldSamples + 1);
    } else if ((mHfEnv < 0.06f) || (hfMod > 0.18f) || (mHfEnv < mMidEnv * 1.25f)) {
        mHoldSamples = std::max(0, mHoldSamples - 2);
    }

    const bool howlActive = (mHoldSamples >= mHoldThreshSamples);
    if (mReconfigCooldown > 0) --mReconfigCooldown;

    const double sr = static_cast<double>(std::max(8000, mConfiguredRate));
    const double maxNotchHz = std::min(8000.0, sr * 0.42);
    const double estFreq = std::max(1800.0, std::min(maxNotchHz, sr / (2.0 * std::max(2.0f, mAvgHalfPeriod))));

    if (howlActive) {
        if (!mWasHowlActive || (mReconfigCooldown <= 0 && std::abs(estFreq - mNotchFreqHz) > mNotchFreqHz * 0.08)) {
            mNotchFreqHz = estFreq;
            mNotch.configure(FilterType::PEAKING, mNotchFreqHz, sr, 3.5, -20.0);
            mReconfigCooldown = std::max(64, static_cast<int32_t>(0.025f * static_cast<float>(mConfiguredRate)));
        }
    }
    mWasHowlActive = howlActive;

    const float mixTarget = howlActive ? 1.0f : 0.0f;
    mNotchMix += ((mixTarget > mNotchMix) ? mMixAtk : mMixRel) * (mixTarget - mNotchMix);
    mNotchMix = clampf(mNotchMix, 0.0f, 1.0f);

    if (mNotchMix <= 1e-4f) {
        return safeIn;
    }
    const float notched = mNotch.process(safeIn);
    return safeIn + mNotchMix * (notched * 0.55f - safeIn);
}

void AdaptiveAncCanceller::reset() {
    mBandLpf.reset();
    mDecimCount = 0;
    mDecimAccum = 0.0f;
    mDcPrevX = 0.0;
    mDcPrevY = 0.0;
    mApPrevX = 0.0;
    mApPrevY = 0.0;
    mReconState = 0.0f;
    mSubBassState = 0.0f;
    mCurGain = 0.0f;
    mGainInitialized = false;
    mPrevPredSub = 0.0f;
    mCurrPredSub = 0.0f;
    mRefPow = 1e-6f;
    mSmoothInPow = 1e-8f;
    mSmoothErrPow = 1e-8f;
    mLockGainDb = 0.0f;
    mHistWrite = 0;
    std::memset(mHist, 0, sizeof(mHist));
    std::memset(mFxHist, 0, sizeof(mFxHist));
    std::memset(mWeights, 0, sizeof(mWeights));
    mDirectWrite = 0;
    std::memset(mDirectDelay, 0, sizeof(mDirectDelay));
}

void AdaptiveAncCanceller::setSecondaryPath(bool calibrated, const float* ir32) {
    if (!calibrated || ir32 == nullptr) {
        if (mUseSecondaryIr) {
            mUseSecondaryIr = false;
            std::memset(mSecondaryIr, 0, sizeof(mSecondaryIr));
            mSecondaryIr[0] = 1.0f;
            std::memset(mFxHist, 0, sizeof(mFxHist));
            std::memset(mWeights, 0, sizeof(mWeights));
        }
        return;
    }

    bool changed = !mUseSecondaryIr;
    for (int i = 0; i < kIrTaps; ++i) {
        const float v = std::isfinite(ir32[i]) ? clampf(ir32[i], -4.0f, 4.0f) : 0.0f;
        if (std::abs(v - mSecondaryIr[i]) > 1e-5f) {
            changed = true;
        }
        mSecondaryIr[i] = v;
    }
    mUseSecondaryIr = true;
    if (changed) {
        std::memset(mFxHist, 0, sizeof(mFxHist));
        std::memset(mWeights, 0, sizeof(mWeights));
    }
}

void AdaptiveAncCanceller::configure(int32_t sampleRate, float cutoffHz) {
    const int32_t safeRate = std::max(8000, sampleRate);
    const float clampedCutoff = clampf(cutoffHz, 80.0f, 600.0f);
    const double sr = static_cast<double>(safeRate);
    const float srf = static_cast<float>(safeRate);

    if (safeRate != mConfiguredRate) {
        reset();
        mConfiguredRate = safeRate;
        mDecimFactor = std::max(1, (safeRate + 1500) / 3000);
        mDcR = std::exp(-2.0 * kPi * 5.0 / sr);
        mReconAlpha = 1.0f - std::exp(-2.0f * static_cast<float>(kPi) * 900.0f / srf);
        mSubBassAlpha = 1.0f - std::exp(-2.0f * static_cast<float>(kPi) * 110.0f / srf);
        mGainSmoothCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.012f * srf));
        mConfiguredCutoff = -1.0f;
    }

    if (std::abs(clampedCutoff - mConfiguredCutoff) > 0.5f) {
        mConfiguredCutoff = clampedCutoff;
        mBandLpf.configure(FilterType::LOWPASS, static_cast<double>(clampedCutoff), sr, 0.70710678);
        const double fc = std::sqrt(55.0 * static_cast<double>(clampedCutoff));
        const double t = std::tan(kPi * std::min(fc, sr * 0.40) / sr);
        mAllpassC = (t - 1.0) / (t + 1.0);
        const float tauLpf = 1.41421356f / (2.0f * static_cast<float>(kPi) * clampedCutoff);
        const float tauRecon = (1.5f * static_cast<float>(mDecimFactor - 1)) / srf +
            (1.0f / (2.0f * static_cast<float>(kPi) * 900.0f));
        mPipelineLagSec = tauLpf + tauRecon;
    }
}

float AdaptiveAncCanceller::processSample(
    float input,
    bool enabled,
    int32_t mode,
    float targetGain,
    float delayMs,
    float cosPhi,
    float sinPhi
) {
    if (!enabled && mCurGain < 1e-5f) {
        mGainInitialized = false;
        mLockGainDb = 0.0f;
        return 0.0f;
    }

    if (!mGainInitialized || !std::isfinite(mCurGain)) {
        mCurGain = targetGain;
        mGainInitialized = true;
    }

    const double x = std::isfinite(input) ? static_cast<double>(input) : 0.0;
    double dc = x - mDcPrevX + mDcR * mDcPrevY;
    if (!std::isfinite(dc)) dc = 0.0;
    mDcPrevX = x;
    mDcPrevY = dc;

    const float bandLimited = mBandLpf.process(static_cast<float>(dc));

    mDecimAccum += bandLimited;
    ++mDecimCount;
    if (mDecimCount >= mDecimFactor) {
        const float subSample = mDecimAccum / static_cast<float>(mDecimFactor);
        mDecimAccum = 0.0f;
        mDecimCount = 0;

        constexpr int kHistMask = kHistSize - 1;
        mHist[mHistWrite & kHistMask] = subSample;

        const float subRate = static_cast<float>(mConfiguredRate) / static_cast<float>(mDecimFactor);
        const float totalLeadSec = clampf(delayMs, 0.0f, 25.0f) * 0.001f + mPipelineLagSec;
        const float lagSub = clampf(totalLeadSec * subRate, 1.0f, 120.0f);
        const int32_t dInt = static_cast<int32_t>(lagSub);
        const float frac = lagSub - static_cast<float>(dInt);

        float u[kTapCount]{};
        if (mUseSecondaryIr) {
            // Filtered-X path: x_f[n] = sum_m s_hat[m] * x[n - d - m]
            float uDel[kIrTaps]{};
            for (int m = 0; m < kIrTaps; ++m) {
                const int32_t baseIdx = mHistWrite - dInt - m;
                uDel[m] = (1.0f - frac) * mHist[baseIdx & kHistMask] +
                    frac * mHist[(baseIdx - 1) & kHistMask];
            }
            const float xfNow = clampf(simd::dotProduct(mSecondaryIr, uDel, kIrTaps), -4.0f, 4.0f);
            mFxHist[mHistWrite & kHistMask] = xfNow;
            for (int k = 0; k < kTapCount; ++k) {
                u[k] = mFxHist[(mHistWrite - k) & kHistMask];
            }
        } else {
            for (int k = 0; k < kTapCount; ++k) {
                const int32_t baseIdx = mHistWrite - dInt - k;
                u[k] = (1.0f - frac) * mHist[baseIdx & kHistMask] +
                    frac * mHist[(baseIdx - 1) & kHistMask];
            }
        }
        float predNow = 0.0f;
        float energy = 0.0f;
        simd::dotAndEnergy(mWeights, u, kTapCount, predNow, energy);
        const float norm = 1e-5f + energy;

        const float err = subSample - predNow;
        const float pSub = subSample * subSample;
        mRefPow += 0.02f * (pSub - mRefPow);

        if (pSub <= 8.0f * mRefPow + 1e-4f) {
            const float mu = (mUseSecondaryIr ? 0.14f : 0.12f) / norm;
            const float wClamp = mUseSecondaryIr ? 4.0f : 2.0f;
            simd::leakyLmsUpdate(mWeights, u, kTapCount, 0.99985f, mu * err, wClamp);
        }

        float rawRecent[kTapCount]{};
        for (int k = 0; k < kTapCount; ++k) {
            rawRecent[k] = mHist[(mHistWrite - k) & kHistMask];
        }
        float predFuture = simd::dotProduct(mWeights, rawRecent, kTapCount);
        predFuture = clampf(predFuture, -1.5f, 1.5f);

        mSmoothInPow += 0.05f * (pSub - mSmoothInPow);
        mSmoothErrPow += 0.05f * ((err * err) - mSmoothErrPow);
        mLockGainDb = (mSmoothInPow > 1e-7f)
            ? clampf(10.0f * std::log10(std::max(1e-9f, mSmoothInPow) / std::max(1e-9f, mSmoothErrPow)), 0.0f, 26.0f)
            : 0.0f;

        mPrevPredSub = mCurrPredSub;
        mCurrPredSub = predFuture;
        ++mHistWrite;
    }

    const float interpFrac = static_cast<float>(mDecimCount + 1) / static_cast<float>(mDecimFactor);
    const float interpSample = mPrevPredSub + interpFrac * (mCurrPredSub - mPrevPredSub);
    mReconState += mReconAlpha * (interpSample - mReconState);
    if (!std::isfinite(mReconState)) mReconState = 0.0f;

    constexpr int kDelayMask = kDirectDelaySize - 1;
    mDirectDelay[mDirectWrite & kDelayMask] = bandLimited;
    const float delaySamples = clampf(delayMs, 0.0f, 25.0f) * 0.001f * static_cast<float>(mConfiguredRate);
    const int32_t d0 = static_cast<int32_t>(delaySamples);
    const float dFrac = delaySamples - static_cast<float>(d0);
    const float directWave = mDirectDelay[(mDirectWrite - d0) & kDelayMask] * (1.0f - dFrac) +
        mDirectDelay[(mDirectWrite - d0 - 1) & kDelayMask] * dFrac;
    ++mDirectWrite;

    mSubBassState += mSubBassAlpha * (bandLimited - mSubBassState);
    if (!std::isfinite(mSubBassState)) mSubBassState = 0.0f;

    const float targetWave = (mode == 1)
        ? directWave
        : ((mode == 2) ? (0.72f * mReconState + 0.28f * mSubBassState) : mReconState);

    const double tw = static_cast<double>(targetWave);
    double q = mAllpassC * tw + mApPrevX - mAllpassC * mApPrevY;
    if (!std::isfinite(q)) q = 0.0;
    if (std::abs(q) < 1e-20) q = 0.0;
    mApPrevX = tw;
    mApPrevY = q;

    const float phaseAligned = targetWave * cosPhi + static_cast<float>(q) * sinPhi;

    mCurGain += mGainSmoothCoeff * (targetGain - mCurGain);
    float anti = -phaseAligned * mCurGain;
    const float absA = std::abs(anti);
    if (absA > 0.45f) {
        const float sgn = (anti >= 0.0f) ? 1.0f : -1.0f;
        anti = sgn * (0.45f + 0.20f * std::tanh((absA - 0.45f) / 0.20f));
    }
    return std::isfinite(anti) ? anti : 0.0f;
}

void NeuralVoiceMask::reset() {
    std::memset(mPrevInHalf, 0, sizeof(mPrevInHalf));
    std::memset(mInHop, 0, sizeof(mInHop));
    std::memset(mOverlapOut, 0, sizeof(mOverlapOut));
    std::memset(mOutRing, 0, sizeof(mOutRing));
    std::memset(mFftRe, 0, sizeof(mFftRe));
    std::memset(mFftIm, 0, sizeof(mFftIm));
    std::fill(mErbFloor, mErbFloor + kErbBands, 1e-6f);
    std::memset(mGruHidden1, 0, sizeof(mGruHidden1));
    std::memset(mGruHidden2, 0, sizeof(mGruHidden2));
    std::fill(mSmoothBinGain, mSmoothBinGain + kMaxBins, 1.0f);
    mHopPos = 0;
    mCandF0Hz = 0.0f;
    mCandPeriod = 0.0f;
    mCandStreak = 0;
    mPitchLocked = false;
    mLockedF0Hz = 0.0f;
    mLockedPeriod = 0.0f;
    mSilenceHops = 0;
    std::memset(mPitchBuf, 0, sizeof(mPitchBuf));
    mPitchWrite = 0;
    std::memset(mCombRing, 0, sizeof(mCombRing));
    mCombWrite = 0;
}

void NeuralVoiceMask::configure(int32_t sampleRate) {
    const int32_t safeRate = std::max(8000, sampleRate);
    if (safeRate == mConfiguredRate) return;
    mConfiguredRate = safeRate;
    mFftSize = 128;
    mHopSize = 64;
    reset();

    for (int i = 0; i < mFftSize; ++i) {
        mWindow[i] = static_cast<float>(std::sin(kPi * (i + 0.5) / static_cast<double>(mFftSize)));
    }
    int bits = 0;
    while ((1 << bits) < mFftSize) ++bits;
    for (int i = 0; i < mFftSize; ++i) {
        int rev = 0;
        for (int b = 0; b < bits; ++b) {
            if ((i & (1 << b)) != 0) rev |= (1 << (bits - 1 - b));
        }
        mBitRev[i] = rev;
    }
    for (int i = 0; i < mFftSize / 2; ++i) {
        const double ang = -2.0 * kPi * static_cast<double>(i) / static_cast<double>(mFftSize);
        mCosTable[i] = static_cast<float>(std::cos(ang));
        mSinTable[i] = static_cast<float>(std::sin(ang));
    }

    const int32_t halfBins = mFftSize / 2;
    const double maxFreq = std::min(8000.0, static_cast<double>(safeRate) * 0.48);
    auto hzToErb = [](double f) { return 21.4 * std::log10(1.0 + 0.00437 * f); };
    auto erbToHz = [](double e) { return (std::pow(10.0, e / 21.4) - 1.0) / 0.00437; };
    const double eMin = hzToErb(80.0);
    const double eMax = hzToErb(maxFreq);
    for (int b = 0; b < kErbBands; ++b) {
        const double f0 = erbToHz(eMin + (eMax - eMin) * static_cast<double>(b) / kErbBands);
        const double f1 = erbToHz(eMin + (eMax - eMin) * static_cast<double>(b + 1) / kErbBands);
        int32_t b0 = std::max(1, std::min(halfBins, static_cast<int32_t>(std::floor(f0 * mFftSize / safeRate))));
        int32_t b1 = std::max(b0, std::min(halfBins, static_cast<int32_t>(std::ceil(f1 * mFftSize / safeRate))));
        mErbStartBin[b] = b0;
        mErbEndBin[b] = b1;
    }
    std::fill(mBinToBand, mBinToBand + kMaxBins, 0);
    for (int k = 1; k <= halfBins; ++k) {
        int assigned = kErbBands - 1;
        for (int b = 0; b < kErbBands; ++b) {
            if (k <= mErbEndBin[b]) {
                assigned = b;
                break;
            }
        }
        mBinToBand[k] = assigned;
    }
}

void NeuralVoiceMask::fftInPlace(bool inverse) {
    const int n = mFftSize;
    for (int i = 0; i < n; ++i) {
        const int j = mBitRev[i];
        if (i < j) {
            std::swap(mFftRe[i], mFftRe[j]);
            std::swap(mFftIm[i], mFftIm[j]);
        }
    }
    for (int len = 2; len <= n; len <<= 1) {
        const int half = len >> 1;
        const int step = n / len;
        for (int i = 0; i < n; i += len) {
            for (int k = 0; k < half; ++k) {
                const int tw = k * step;
                const float wr = mCosTable[tw];
                const float wi = inverse ? -mSinTable[tw] : mSinTable[tw];
                const int i1 = i + k;
                const int i2 = i1 + half;
                const float tr = wr * mFftRe[i2] - wi * mFftIm[i2];
                const float ti = wr * mFftIm[i2] + wi * mFftRe[i2];
                mFftRe[i2] = mFftRe[i1] - tr;
                mFftIm[i2] = mFftIm[i1] - ti;
                mFftRe[i1] += tr;
                mFftIm[i1] += ti;
            }
        }
    }
    if (inverse) {
        const float invN = 1.0f / static_cast<float>(n);
        for (int i = 0; i < n; ++i) {
            mFftRe[i] *= invN;
            mFftIm[i] *= invN;
        }
    }
}

void NeuralVoiceMask::runHop(float nrFrac, bool voiceLock) {
    const int n = mFftSize;
    const int h = mHopSize;
    const int halfBins = n / 2;

    for (int i = 0; i < h; ++i) {
        mFftRe[i] = mPrevInHalf[i] * mWindow[i];
        mFftIm[i] = 0.0f;
        mFftRe[i + h] = mInHop[i] * mWindow[i + h];
        mFftIm[i + h] = 0.0f;
    }
    std::memcpy(mPrevInHalf, mInHop, static_cast<size_t>(h) * sizeof(float));

    fftInPlace(false);

    float binPow[kMaxBins]{};
    double totalPow = 0.0;
    for (int k = 0; k <= halfBins; ++k) {
        const float p = mFftRe[k] * mFftRe[k] + mFftIm[k] * mFftIm[k];
        binPow[k] = p;
        totalPow += static_cast<double>(p);
    }

    // Bypass shaping completely on pure nrFrac == 0 with no pitch lock so impulses reconstruct untouched
    if (nrFrac <= 0.001f && !voiceLock) {
        fftInPlace(true);
        for (int i = 0; i < h; ++i) {
            const float outLo = mFftRe[i] * mWindow[i] + mOverlapOut[i];
            mOutRing[i] = std::isfinite(outLo) ? outLo : 0.0f;
            mOverlapOut[i] = mFftRe[i + h] * mWindow[i + h];
        }
        return;
    }

    // 1. 24-Band ERB power & floor tracking
    float erbPow[kErbBands]{};
    float erbSnr[kErbBands]{};
    const float binHz = static_cast<float>(mConfiguredRate) / static_cast<float>(n);
    for (int b = 0; b < kErbBands; ++b) {
        float sum = 0.0f;
        int cnt = 0;
        for (int k = mErbStartBin[b]; k <= mErbEndBin[b]; ++k) {
            sum += binPow[k];
            ++cnt;
        }
        erbPow[b] = sum / static_cast<float>(std::max(1, cnt));
        if (erbPow[b] < mErbFloor[b]) {
            mErbFloor[b] += 0.08f * (erbPow[b] - mErbFloor[b]);
        } else {
            mErbFloor[b] += 0.004f * (erbPow[b] - mErbFloor[b]);
        }
        mErbFloor[b] = std::max(1e-9f, mErbFloor[b]);
        erbSnr[b] = erbPow[b] / mErbFloor[b];
    }

    // 2. Causal Time-Domain Normalized Autocorrelation (NACF) Pitch Estimator (< 0.1 Hz precision)
    const int32_t winLen = 512;
    const int32_t minLag = std::max(16, mConfiguredRate / 330);
    const int32_t maxLag = std::min(700, mConfiguredRate / 80);
    double e0 = 0.0;
    for (int32_t i = 0; i < winLen; i += 2) {
        const float x = mPitchBuf[(mPitchWrite - winLen + i) & (kPitchBufSize - 1)];
        e0 += static_cast<double>(x) * static_cast<double>(x);
    }
    const float pitchRms = static_cast<float>(std::sqrt(e0 / static_cast<double>(winLen / 2)));

    float bestPeriod = 0.0f;
    float bestNacf = 0.0f;
    if (pitchRms > 0.008f && e0 > 1e-8) {
        auto evalNacf = [&](int32_t lag) -> float {
            double r = 0.0;
            double eLag = 0.0;
            for (int32_t i = 0; i < winLen; i += 2) {
                const float x = mPitchBuf[(mPitchWrite - winLen + i) & (kPitchBufSize - 1)];
                const float y = mPitchBuf[(mPitchWrite - winLen + i - lag) & (kPitchBufSize - 1)];
                r += static_cast<double>(x) * static_cast<double>(y);
                eLag += static_cast<double>(y) * static_cast<double>(y);
            }
            return static_cast<float>(r / std::sqrt(e0 * eLag + 1e-12));
        };

        int32_t coarseBest = minLag;
        float coarseBestScore = -1.0f;
        for (int32_t lag = minLag; lag <= maxLag; lag += 2) {
            const float raw = evalNacf(lag);
            const float score = raw * (1.0f - 0.00015f * static_cast<float>(lag));
            if (score > coarseBestScore) {
                coarseBestScore = score;
                coarseBest = lag;
            }
        }

        int32_t fineBest = coarseBest;
        bestNacf = -1.0f;
        for (int32_t lag = std::max(minLag, coarseBest - 2); lag <= std::min(maxLag, coarseBest + 2); ++lag) {
            const float v = evalNacf(lag);
            if (v > bestNacf) {
                bestNacf = v;
                fineBest = lag;
            }
        }
        const float ym = evalNacf(std::max(minLag, fineBest - 1));
        const float y0 = evalNacf(fineBest);
        const float yp = evalNacf(std::min(maxLag, fineBest + 1));
        const float denom = 2.0f * (ym - 2.0f * y0 + yp);
        const float delta = (std::abs(denom) > 1e-6f) ? clampf((ym - yp) / denom, -0.5f, 0.5f) : 0.0f;
        bestPeriod = static_cast<float>(fineBest) + delta;
        bestNacf = y0;
    }

    const bool stronglyVoiced = (pitchRms > 0.008f) && (bestNacf > 0.68f) && (bestPeriod >= 16.0f);
    if (voiceLock) {
        if (!mPitchLocked) {
            if (stronglyVoiced) {
                if (mCandStreak == 0 || std::abs(bestPeriod - mCandPeriod) > 0.10f * mCandPeriod) {
                    mCandPeriod = bestPeriod;
                    mCandStreak = 1;
                } else {
                    mCandPeriod = 0.5f * (mCandPeriod + bestPeriod);
                    ++mCandStreak;
                    if (mCandStreak >= 3) {
                        mPitchLocked = true;
                        mLockedPeriod = mCandPeriod;
                        mLockedF0Hz = static_cast<float>(mConfiguredRate) / std::max(16.0f, mLockedPeriod);
                        mSilenceHops = 0;
                    }
                }
            } else {
                mCandStreak = 0;
            }
        } else {
            if (pitchRms < 0.002f) {
                ++mSilenceHops;
                if (mSilenceHops > (mConfiguredRate * 3) / (2 * h)) {
                    mPitchLocked = false;
                    mCandStreak = 0;
                    mLockedPeriod = 0.0f;
                    mLockedF0Hz = 0.0f;
                }
            } else {
                mSilenceHops = 0;
                if (stronglyVoiced && bestNacf > 0.80f && std::abs(bestPeriod - mLockedPeriod) <= 0.12f * mLockedPeriod) {
                    mLockedPeriod += 0.06f * (bestPeriod - mLockedPeriod);
                    mLockedF0Hz = static_cast<float>(mConfiguredRate) / std::max(16.0f, mLockedPeriod);
                }
            }
        }
    } else {
        mPitchLocked = false;
        mCandStreak = 0;
        mLockedPeriod = 0.0f;
        mLockedF0Hz = 0.0f;
    }

    // 3. Embedded 2-layer GRU-lite recurrent ERB mask refiner
    float erbMask[kErbBands]{};
    const float harmBonus = stronglyVoiced ? 0.35f : 0.0f;
    static constexpr float kGruW[4] = {0.55f, 0.20f, 0.20f, 0.45f};
    for (int b = 0; b < kErbBands; ++b) {
        const float snrDb = 10.0f * std::log10(std::max(1.0f, erbSnr[b]));
        const float xCur = clampf((snrDb - 2.0f) / 14.0f + harmBonus, 0.0f, 1.0f);
        const float xPrev = (b > 0) ? clampf((10.0f * std::log10(std::max(1.0f, erbSnr[b - 1])) - 2.0f) / 14.0f, 0.0f, 1.0f) : xCur;
        const float xNext = (b < kErbBands - 1) ? clampf((10.0f * std::log10(std::max(1.0f, erbSnr[b + 1])) - 2.0f) / 14.0f, 0.0f, 1.0f) : xCur;
        float feat[4] = {xCur, xPrev, xNext, mGruHidden1[b]};
        const float z1 = 1.0f / (1.0f + std::exp(-simd::dotProduct(kGruW, feat, 4) * 1.4f + 0.55f));
        mGruHidden1[b] = 0.35f * mGruHidden1[b] + 0.65f * z1;
        float feat2[4] = {mGruHidden1[b], (b > 0 ? mGruHidden1[b - 1] : mGruHidden1[b]), (b < kErbBands - 1 ? mGruHidden1[b + 1] : mGruHidden1[b]), mGruHidden2[b]};
        const float z2 = 1.0f / (1.0f + std::exp(-simd::dotProduct(kGruW, feat2, 4) * 1.6f + 0.60f));
        mGruHidden2[b] = 0.25f * mGruHidden2[b] + 0.75f * z2;
        erbMask[b] = clampf(mGruHidden2[b], 0.08f, 1.0f);
    }

    for (int k = 0; k <= halfBins; ++k) {
        const int b = mBinToBand[k];
        float mask = 1.0f - nrFrac * 0.65f * (1.0f - erbMask[b]);
        mask = clampf(mask, 0.12f, 1.0f);
        mSmoothBinGain[k] = 0.25f * mSmoothBinGain[k] + 0.75f * mask;

        mFftRe[k] *= mSmoothBinGain[k];
        mFftIm[k] *= mSmoothBinGain[k];
        if (k > 0 && k < halfBins) {
            const int mk = n - k;
            mFftRe[mk] = mFftRe[k];
            mFftIm[mk] = -mFftIm[k];
        }
    }

    fftInPlace(true);
    for (int i = 0; i < h; ++i) {
        const float outLo = mFftRe[i] * mWindow[i] + mOverlapOut[i];
        mOutRing[i] = std::isfinite(outLo) ? outLo : 0.0f;
        mOverlapOut[i] = mFftRe[i + h] * mWindow[i + h];
    }
}

float NeuralVoiceMask::processSample(float input, float nrFrac, bool voiceLock) {
    if (mConfiguredRate == 0) configure(48000);
    const float safeIn = std::isfinite(input) ? input : 0.0f;
    mPitchBuf[mPitchWrite] = safeIn;
    mPitchWrite = (mPitchWrite + 1) & (kPitchBufSize - 1);

    const float stftOut = mOutRing[mHopPos];
    mInHop[mHopPos] = safeIn;
    ++mHopPos;
    if (mHopPos >= mHopSize) {
        mHopPos = 0;
        runHop(nrFrac, voiceLock);
    }

    float y = stftOut;
    if (voiceLock && mPitchLocked && mLockedPeriod >= 20.0f && nrFrac > 0.001f) {
        const float g = 0.74f * clampf(nrFrac, 0.0f, 1.0f);
        const int32_t dInt = static_cast<int32_t>(mLockedPeriod);
        const float frac = mLockedPeriod - static_cast<float>(dInt);
        const float s0 = mCombRing[(mCombWrite - dInt) & (kCombBufSize - 1)];
        const float s1 = mCombRing[(mCombWrite - dInt - 1) & (kCombBufSize - 1)];
        const float delayed = s0 * (1.0f - frac) + s1 * frac;
        y = (1.0f - g) * stftOut + g * delayed;
        if (!std::isfinite(y)) y = 0.0f;
    }
    mCombRing[mCombWrite] = y;
    mCombWrite = (mCombWrite + 1) & (kCombBufSize - 1);
    return y;
}

void StereoBeamformer::reset() {
    std::memset(mDiffHist, 0, sizeof(mDiffHist));
    std::memset(mWeights, 0, sizeof(mWeights));
    mSumPow = 1e-6f;
    mDiffPow = 1e-6f;
}

float StereoBeamformer::processSample(float left, float right, bool enabled) {
    const float safeL = std::isfinite(left) ? left : 0.0f;
    const float safeR = std::isfinite(right) ? right : 0.0f;
    const float sum = 0.5f * (safeL + safeR);
    if (!enabled) return sum;
    const float diff = 0.5f * (safeL - safeR);

    for (int k = kTaps - 1; k > 0; --k) {
        mDiffHist[k] = mDiffHist[k - 1];
    }
    mDiffHist[0] = diff;

    float cancel = 0.0f;
    float diffEng = 0.0f;
    simd::dotAndEnergy(mWeights, mDiffHist, kTaps, cancel, diffEng);
    const float out = sum - cancel;

    mSumPow += 0.008f * (sum * sum - mSumPow);
    mDiffPow += 0.008f * (diff * diff - mDiffPow);

    const bool onAxisDominant = (mSumPow > 60.0f * mDiffPow + 1e-8f);
    if (!onAxisDominant && diffEng > 1e-8f) {
        const float step = 0.35f * clampf(out, -0.5f, 0.5f) / (diffEng + 1e-4f);
        simd::leakyLmsUpdate(mWeights, mDiffHist, kTaps, 0.9998f, step, 4.0f);
    }
    return std::isfinite(out) ? out : sum;
}

void StereoBeamformer::processBlock(const float* left, const float* right, float* outMono, int32_t frames, bool enabled) {
    for (int32_t i = 0; i < frames; ++i) {
        outMono[i] = processSample(left[i], right[i], enabled);
    }
}

void TableTalkDsp::reset() {
    mFilters.reset();
    mSuppressor.reset();
    mHowlGuard.reset();
    mAnc.reset();
    mNeuralMask.reset();
    mBeamformer.reset();
    mAec.reset();
    mCurInputGain = 1.0f;
    mInputGainInitialized = false;
    mCurOutGain = 1.0f;
    mCompEnv = 0.0f;
    mCompSlowEnv = 0.0f;
    mDeepCompEnv = 0.0f;
    mRightDeepCompEnv = 0.0f;
    mLimEnv = 0.0f;
    mRightLimEnv = 0.0f;
    mClipHoldSamples = 0;
    mPilotPhase = 0.0;
    mLastRate = 0;
    mLastProcMode = -1;
    mLastScoMode = false;
    mLastPerEarEq = false;
}

void TableTalkDsp::processStereoInputToMono(
    const float* left,
    const float* right,
    float* outMono,
    int32_t frameCount,
    bool beamformingEnabled
) {
    mBeamformer.processBlock(left, right, outMono, frameCount, beamformingEnabled);
}

void TableTalkDsp::processBlock(
    const float* inputMono,
    float* outputMonoOut,
    float* outputStereoInterleaved,
    int32_t frameCount,
    const DspParams& params,
    int32_t sampleRate,
    DspTelemetrySnapshot& outMetrics,
    const float* voipFarEndMono,
    float* voipNearEndTxOut
) {
    simd::enableFlushToZero();
    const int32_t safeRate = std::max(8000, sampleRate);
    bool needsConfig = (safeRate != mLastRate) ||
                       (params.processingMode != mLastProcMode) ||
                       (params.fidelityMode != mLastFidelity) ||
                       (params.noiseReductionPercent != mLastNr) ||
                       (params.scoMode != mLastScoMode) ||
                       (params.perEarEqEnabled != mLastPerEarEq);
    if (!needsConfig) {
        for (int i = 0; i < 6; ++i) {
            if (std::abs(params.eqGains[i] - mLastEq[i]) > 1e-4f ||
                (params.perEarEqEnabled && std::abs(params.rightEqGains[i] - mLastRightEq[i]) > 1e-4f)) {
                needsConfig = true;
                break;
            }
        }
    }
    if (needsConfig) {
        if (params.processingMode != mLastProcMode) {
            mSuppressor.reset();
            mNeuralMask.reset();
        }
        mFilters.configure(params, safeRate);
        mSuppressor.configure(safeRate);
        mHowlGuard.configure(safeRate);
        mNeuralMask.configure(safeRate);
        mLastRate = safeRate;
        mLastProcMode = params.processingMode;
        mLastFidelity = params.fidelityMode;
        mLastNr = params.noiseReductionPercent;
        mLastScoMode = params.scoMode;
        mLastPerEarEq = params.perEarEqEnabled;
        std::memcpy(mLastEq, params.eqGains, sizeof(mLastEq));
        std::memcpy(mLastRightEq, params.rightEqGains, sizeof(mLastRightEq));
    }

    mAnc.configure(safeRate, params.ancCutoffHz);
    mAnc.setSecondaryPath(params.ancCalibrated, params.ancSecondaryIr);

    const bool isUnprocessed = (params.processingMode == 0);
    const bool isDeepNoise = (params.processingMode == 2);
    const bool isKaraoke = (params.processingMode == 3);
    const bool isNeuralFocus = (params.processingMode == 4);

    const float rawMicDb = clampf(params.micGainDb, -12.0f, 18.0f);
    const bool directMicScale = isKaraoke || (params.captureSource == 0 && params.micCaptureProfile == 0);
    const float baseMicDb = directMicScale ? rawMicDb : clampf(rawMicDb - 10.0f, -12.0f, 18.0f);
    const bool micGuardClamped = params.feedbackGuardActive && (baseMicDb > 12.0f);
    const bool voiceGuardClamped = params.feedbackGuardActive && (params.voiceGainDb > 6.0f);
    const bool guardClamped = micGuardClamped || voiceGuardClamped;
    const float effectiveMicGainDb = micGuardClamped ? 12.0f : baseMicDb;
    const float targetInputGain = std::pow(10.0f, effectiveMicGainDb / 20.0f);

    double inSumSq = 0.0;
    for (int32_t i = 0; i < frameCount; ++i) {
        const float s = (std::isfinite(inputMono[i]) ? inputMono[i] : 0.0f) * targetInputGain;
        inSumSq += static_cast<double>(s) * static_cast<double>(s);
    }
    const float inRms = static_cast<float>(std::sqrt(inSumSq / std::max(1, frameCount)));
    const float rawInDb = clampf(20.0f * std::log10(std::max(1e-5f, inRms)), -85.0f, 0.0f);

    const float nrFrac = clampf(static_cast<float>(params.noiseReductionPercent) / 100.0f, 0.0f, 1.0f);
    const bool runSuppressor = (!isUnprocessed && !isKaraoke && !isNeuralFocus && params.noiseReductionPercent > 0);

    const float effectiveGainDb = voiceGuardClamped ? 6.0f : clampf(params.voiceGainDb, 0.0f, 24.0f);
    const float targetOutGain = std::pow(10.0f, effectiveGainDb / 20.0f);

    const float srFloat = static_cast<float>(safeRate);
    const float outGainCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.012f * srFloat));

    const int32_t compPct = std::max(0, std::min(100, params.compressorPercent));
    const bool runMultibandBlock = (!isUnprocessed && (runSuppressor || compPct > 0 || params.wdrcEnabled));
    const bool perEarActive = !isUnprocessed && params.perEarEqEnabled;

    const float deepCompAtk = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.003f * srFloat));
    const float deepCompRel = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.140f * srFloat));
    constexpr float kDeepCompThresh = 0.06309573f; // -24 dBFS
    const float limAttack = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.001f * srFloat));
    const float limRelease = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.060f * srFloat));
    constexpr float kLimThresh = 0.7943282f;   // -2 dBFS
    const float peakCeil = params.scoMode ? 0.72f : 0.98f;

    const double pilotFreq = std::min(19200.0, static_cast<double>(safeRate) * 0.42);
    const double pilotInc = 2.0 * kPi * pilotFreq / static_cast<double>(safeRate);

    const float bal = clampf(static_cast<float>(params.stereoBalancePercent) / 100.0f, -1.0f, 1.0f);
    const float leftGain = (bal > 0.0f) ? (1.0f - bal) : 1.0f;
    const float rightGain = (bal < 0.0f) ? (1.0f + bal) : 1.0f;

    const int32_t ancPct = std::max(0, std::min(100, params.ancStrengthPercent));
    const float rawAncGain = (ancPct <= 0)
        ? 0.0f
        : ((ancPct <= 50)
            ? (static_cast<float>(ancPct) / 50.0f)
            : (1.0f + 2.0f * (static_cast<float>(ancPct - 50) / 50.0f)));
    const bool ancActive = params.ancEnabled &&
                           !params.feedbackGuardActive &&
                           !(params.voipActive && params.speakerphoneAecEnabled) &&
                           (ancPct > 0);
    const float targetAncGain = ancActive ? rawAncGain : 0.0f;
    const float ancPhiRad = clampf(params.ancPhaseDeg, -180.0f, 180.0f) * static_cast<float>(kPi / 180.0);
    const float ancCosPhi = std::cos(ancPhiRad);
    const float ancSinPhi = std::sin(ancPhiRad);
    const bool aecActive = params.voipActive && params.speakerphoneAecEnabled && (voipFarEndMono != nullptr);
    const float voipMixGainLin = std::pow(10.0f, clampf(params.voipMixGainDb, -12.0f, 12.0f) / 20.0f);
    if (!aecActive) {
        float dummy = 0.0f;
        mAec.processBlock(nullptr, &dummy, &dummy, 1, safeRate, false);
    }

    if (!mInputGainInitialized || !std::isfinite(mCurInputGain)) {
        mCurInputGain = targetInputGain;
        mInputGainInitialized = true;
    }
    if (!std::isfinite(mCurOutGain)) mCurOutGain = 1.0f;
    if (!std::isfinite(mCompEnv)) mCompEnv = 0.0f;
    if (!std::isfinite(mCompSlowEnv)) mCompSlowEnv = 0.0f;
    if (!std::isfinite(mDeepCompEnv)) mDeepCompEnv = 0.0f;
    if (!std::isfinite(mRightDeepCompEnv)) mRightDeepCompEnv = 0.0f;
    if (!std::isfinite(mLimEnv)) mLimEnv = 0.0f;
    if (!std::isfinite(mRightLimEnv)) mRightLimEnv = 0.0f;

    double outSumSq = 0.0;
    double attenSum = 0.0;
    float blockPeakAbs = 0.0f;
    float maxCompRedDb = 0.0f;

    auto shapeChannel = [&](float x, float& deepEnv, float& limEnv) -> float {
        const float absY = std::abs(x);
        if (params.processingMode == 0) {
            return clampf(x, -peakCeil, peakCeil);
        } else if (params.processingMode == 1 || params.processingMode == 4) {
            if (params.scoMode) {
                if (absY > 0.45f) {
                    const float excess = absY - 0.45f;
                    const float sign = (x >= 0.0f) ? 1.0f : -1.0f;
                    return clampf(sign * (0.45f + 0.27f * std::tanh(excess / 0.27f)), -0.72f, 0.72f);
                }
                return clampf(x, -0.72f, 0.72f);
            } else if (absY > 0.55f) {
                const float excess = absY - 0.55f;
                const float sign = (x >= 0.0f) ? 1.0f : -1.0f;
                return sign * (0.55f + 0.43f * std::tanh(excess / 0.43f));
            }
            return x;
        } else if (params.processingMode == 3) {
            const float knee = params.scoMode ? 0.50f : 0.78f;
            const float headroom = peakCeil - knee;
            if (absY > knee) {
                const float excess = absY - knee;
                const float sign = (x >= 0.0f) ? 1.0f : -1.0f;
                return clampf(sign * (knee + headroom * std::tanh(excess / headroom)), -peakCeil, peakCeil);
            }
            return clampf(x, -peakCeil, peakCeil);
        } else {
            deepEnv += ((absY > deepEnv) ? deepCompAtk : deepCompRel) * (absY - deepEnv);
            float deepGain = 1.0f;
            if (deepEnv > kDeepCompThresh) {
                const float overDb = 20.0f * std::log10(deepEnv / kDeepCompThresh);
                const float redDb = overDb * (1.0f - 1.0f / 3.2f);
                deepGain = std::pow(10.0f, -redDb / 20.0f);
            }
            const float compressed = x * deepGain;
            const float absC = std::abs(compressed);
            limEnv += ((absC > limEnv) ? limAttack : limRelease) * (absC - limEnv);
            float limGain = 1.0f;
            if (limEnv > kLimThresh) {
                const float overLimDb = 20.0f * std::log10(limEnv / kLimThresh);
                const float redLimDb = overLimDb * (1.0f - 1.0f / 20.0f);
                limGain = std::pow(10.0f, -redLimDb / 20.0f);
            }
            return clampf(compressed * limGain, -peakCeil, peakCeil);
        }
    };

    for (int32_t i = 0; i < frameCount; ++i) {
        const int32_t localIdx = i & 2047;
        if (aecActive && localIdx == 0) {
            const int32_t sub = std::min<int32_t>(2048, frameCount - i);
            mAec.processBlock(voipFarEndMono + i, inputMono + i, mAecScratch, sub, safeRate, true);
        }
        const float micSample = aecActive ? mAecScratch[localIdx] : inputMono[i];
        const float rawSample = std::isfinite(micSample) ? micSample : 0.0f;
        mCurInputGain += outGainCoeff * (targetInputGain - mCurInputGain);
        const float preamped = rawSample * mCurInputGain;
        const float antiNoise = mAnc.processSample(
            preamped,
            ancActive,
            params.ancMode,
            targetAncGain,
            params.ancDelayMs,
            ancCosPhi,
            ancSinPhi
        );
        const float preFiltered = mFilters.processPreFilters(preamped);
        const float focused = isNeuralFocus
            ? mNeuralMask.processSample(preFiltered, nrFrac, params.neuralVoiceLock)
            : preFiltered;

        float sampleAtten = 1.0f;
        const float denoised = runMultibandBlock
            ? mSuppressor.processSample(
                focused,
                runSuppressor,
                nrFrac,
                isDeepNoise,
                compPct,
                params.wdrcEnabled,
                targetOutGain,
                sampleAtten,
                maxCompRedDb
            )
            : focused;
        attenSum += static_cast<double>(sampleAtten);

        const float howlSafe = (isUnprocessed || isKaraoke) ? denoised : mHowlGuard.processSample(denoised);
        const float eqOutL = mFilters.processEq(howlSafe);
        const float eqOutR = perEarActive ? mFilters.processRightEq(howlSafe) : eqOutL;

        mCurOutGain += outGainCoeff * (targetOutGain - mCurOutGain);
        float yL = eqOutL * mCurOutGain;
        float yR = eqOutR * mCurOutGain;

        yL = shapeChannel(yL, mDeepCompEnv, mLimEnv);
        if (perEarActive) {
            yR = shapeChannel(yR, mRightDeepCompEnv, mRightLimEnv);
        } else {
            yR = yL;
        }

        if (params.btKeepAwakeCarrier && !params.scoMode) {
            const float pilot = static_cast<float>(0.000125 * std::sin(mPilotPhase));
            yL = clampf(yL + pilot, -peakCeil, peakCeil);
            yR = clampf(yR + pilot, -peakCeil, peakCeil);
            mPilotPhase += pilotInc;
            if (mPilotPhase >= 2.0 * kPi) mPilotPhase -= 2.0 * kPi;
        }

        if (!std::isfinite(yL)) yL = 0.0f;
        if (!std::isfinite(yR)) yR = 0.0f;
        const float txMono = perEarActive ? (0.5f * (yL + yR)) : yL;
        if (voipNearEndTxOut != nullptr) {
            voipNearEndTxOut[i] = clampf(txMono, -peakCeil, peakCeil);
        }

        if (params.ancEnabled && params.ancMuteVoice) {
            yL = 0.0f;
            yR = 0.0f;
        }
        // Anti-noise sum applied after VoIP near-end TX tap & far-end mixing below

        if (params.voipActive) {
            const float farSample = (voipFarEndMono != nullptr && std::isfinite(voipFarEndMono[i]))
                ? (voipFarEndMono[i] * voipMixGainLin)
                : 0.0f;
            if (params.speakerphoneAecEnabled) {
                yL = farSample;
                yR = farSample;
            } else {
                const float monL = params.voipLocalMonitorEnabled ? yL : 0.0f;
                const float monR = params.voipLocalMonitorEnabled ? yR : 0.0f;
                yL = monL + farSample;
                yR = monR + farSample;
            }
        }

        yL = clampf(yL + antiNoise, -peakCeil, peakCeil);
        yR = clampf(yR + antiNoise, -peakCeil, peakCeil);

        if (!std::isfinite(yL)) yL = 0.0f;
        if (!std::isfinite(yR)) yR = 0.0f;
        const float y = perEarActive ? (0.5f * (yL + yR)) : yL;

        outputMonoOut[i] = y;
        const float absOut = std::max(std::abs(yL), std::abs(yR));
        if (absOut > blockPeakAbs) blockPeakAbs = absOut;
        outSumSq += static_cast<double>(y) * static_cast<double>(y);

        outputStereoInterleaved[i * 2] = yL * leftGain;
        outputStereoInterleaved[i * 2 + 1] = yR * rightGain;
    }

    if (blockPeakAbs >= 0.965f) {
        mClipHoldSamples = static_cast<int32_t>(srFloat * 1.2f);
    } else if (mClipHoldSamples > 0) {
        mClipHoldSamples = std::max(0, mClipHoldSamples - frameCount);
    }

    const float avgAttenLin = static_cast<float>(attenSum / std::max(1, frameCount));
    const float outRms = static_cast<float>(std::sqrt(outSumSq / std::max(1, frameCount)));
    outMetrics.inputDb = rawInDb;
    outMetrics.outputDb = clampf(20.0f * std::log10(std::max(1e-5f, outRms)), -85.0f, 0.0f);
    outMetrics.gateAttenuationDb = std::max(0.0f, -20.0f * std::log10(std::max(1e-3f, avgAttenLin)));
    outMetrics.noiseFloorDb = mSuppressor.getSpeechNoiseFloorDb();
    outMetrics.ancLockDb = ancActive ? mAnc.getLockGainDb() : 0.0f;
    outMetrics.compGainReductionDb = maxCompRedDb;
    outMetrics.isClipping = (mClipHoldSamples > 0);
    outMetrics.feedbackGuardClamped = guardClamped;
    outMetrics.aecErleDb = aecActive ? mAec.getErleDb() : 0.0f;
    outMetrics.aecDoubleTalk = aecActive ? mAec.isDoubleTalk() : false;
}

} // namespace tabletalk
