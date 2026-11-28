#include "TableTalkDsp.h"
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
}

void TableTalkFilterChain::configure(const DspParams& params, int32_t sampleRate) {
    const double sr = static_cast<double>(sampleRate);
    const bool rateChanged = (sampleRate != mLastConfiguredRate);
    mLastConfiguredRate = sampleRate;

    const bool wasBypassed = mBypassed;
    mBypassed = (params.processingMode == 0);
    if (mBypassed) {
        mPrimaryHpf.enabled = false;
        mSecondaryHpf.enabled = false;
        mHissLpf.enabled = false;
        for (auto& band : mEqBands) band.enabled = false;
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
    float nrFrac,
    bool isDeepNoise,
    float& outAvgAttenLinear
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

    const float g0 = mSmoothGain[0];
    const float g1 = mSmoothGain[1];
    const float g2 = mSmoothGain[2];
    const float g3 = mSmoothGain[3] * mTnrGain[0];
    const float g4 = mSmoothGain[4] * mTnrGain[1];

    const double num =
        static_cast<double>(mFastPower[0]) * g0 +
        static_cast<double>(mFastPower[1]) * g1 +
        static_cast<double>(mFastPower[2]) * g2 +
        static_cast<double>(mFastPower[3]) * g3 +
        static_cast<double>(mFastPower[4]) * g4;
    const double den =
        static_cast<double>(mFastPower[0]) +
        static_cast<double>(mFastPower[1]) +
        static_cast<double>(mFastPower[2]) +
        static_cast<double>(mFastPower[3]) +
        static_cast<double>(mFastPower[4]) + 1e-12;
    outAvgAttenLinear = clampf(static_cast<float>(num / den), 1e-3f, 1.0f);
    return bands[0] * g0 + bands[1] * g1 + bands[2] * g2 + bands[3] * g3 + bands[4] * g4;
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
    std::memset(mWeights, 0, sizeof(mWeights));
    mDirectWrite = 0;
    std::memset(mDirectDelay, 0, sizeof(mDirectDelay));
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
        float predNow = 0.0f;
        float norm = 1e-5f;
        for (int k = 0; k < kTapCount; ++k) {
            const int32_t baseIdx = mHistWrite - dInt - k;
            const float uk = (1.0f - frac) * mHist[baseIdx & kHistMask] +
                frac * mHist[(baseIdx - 1) & kHistMask];
            u[k] = uk;
            predNow += mWeights[k] * uk;
            norm += uk * uk;
        }

        const float err = subSample - predNow;
        const float pSub = subSample * subSample;
        mRefPow += 0.02f * (pSub - mRefPow);

        if (pSub <= 8.0f * mRefPow + 1e-4f) {
            const float mu = 0.12f / norm;
            for (int k = 0; k < kTapCount; ++k) {
                mWeights[k] = clampf(mWeights[k] * 0.99985f + mu * err * u[k], -2.0f, 2.0f);
            }
        }

        float predFuture = 0.0f;
        for (int k = 0; k < kTapCount; ++k) {
            predFuture += mWeights[k] * mHist[(mHistWrite - k) & kHistMask];
        }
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

void TableTalkDsp::reset() {
    mFilters.reset();
    mSuppressor.reset();
    mHowlGuard.reset();
    mAnc.reset();
    mCurInputGain = 1.0f;
    mInputGainInitialized = false;
    mCurOutGain = 1.0f;
    mCompEnv = 0.0f;
    mLimEnv = 0.0f;
    mClipHoldSamples = 0;
    mPilotPhase = 0.0;
    mLastRate = 0;
    mLastProcMode = -1;
    mLastScoMode = false;
}

void TableTalkDsp::processBlock(
    const float* inputMono,
    float* outputMonoOut,
    float* outputStereoInterleaved,
    int32_t frameCount,
    const DspParams& params,
    int32_t sampleRate,
    DspTelemetrySnapshot& outMetrics
) {
    const int32_t safeRate = std::max(8000, sampleRate);
    bool needsConfig = (safeRate != mLastRate) ||
                       (params.processingMode != mLastProcMode) ||
                       (params.fidelityMode != mLastFidelity) ||
                       (params.noiseReductionPercent != mLastNr) ||
                       (params.scoMode != mLastScoMode);
    if (!needsConfig) {
        for (int i = 0; i < 6; ++i) {
            if (std::abs(params.eqGains[i] - mLastEq[i]) > 1e-4f) {
                needsConfig = true;
                break;
            }
        }
    }
    if (needsConfig) {
        if (params.processingMode != mLastProcMode) {
            mSuppressor.reset();
        }
        mFilters.configure(params, safeRate);
        mSuppressor.configure(safeRate);
        mHowlGuard.configure(safeRate);
        mLastRate = safeRate;
        mLastProcMode = params.processingMode;
        mLastFidelity = params.fidelityMode;
        mLastNr = params.noiseReductionPercent;
        mLastScoMode = params.scoMode;
        std::memcpy(mLastEq, params.eqGains, sizeof(mLastEq));
    }

    mAnc.configure(safeRate, params.ancCutoffHz);

    const bool isUnprocessed = (params.processingMode == 0);
    const bool isDeepNoise = (params.processingMode == 2);
    const bool isKaraoke = (params.processingMode == 3);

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
    const bool runSuppressor = (!isUnprocessed && !isKaraoke && params.noiseReductionPercent > 0);

    const float effectiveGainDb = voiceGuardClamped ? 6.0f : clampf(params.voiceGainDb, 0.0f, 24.0f);
    const float targetOutGain = std::pow(10.0f, effectiveGainDb / 20.0f);

    const float srFloat = static_cast<float>(safeRate);
    const float outGainCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.012f * srFloat));

    const float compAttack = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.003f * srFloat));
    const float compRelease = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.140f * srFloat));
    const float limAttack = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.001f * srFloat));
    const float limRelease = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.060f * srFloat));
    constexpr float kCompThresh = 0.06309573f; // -24 dBFS
    constexpr float kLimThresh = 0.7943282f;   // -2 dBFS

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
    const bool ancActive = params.ancEnabled && !params.feedbackGuardActive && (ancPct > 0);
    const float targetAncGain = ancActive ? rawAncGain : 0.0f;
    const float ancPhiRad = clampf(params.ancPhaseDeg, -180.0f, 180.0f) * static_cast<float>(kPi / 180.0);
    const float ancCosPhi = std::cos(ancPhiRad);
    const float ancSinPhi = std::sin(ancPhiRad);

    if (!mInputGainInitialized || !std::isfinite(mCurInputGain)) {
        mCurInputGain = targetInputGain;
        mInputGainInitialized = true;
    }
    if (!std::isfinite(mCurOutGain)) mCurOutGain = 1.0f;
    if (!std::isfinite(mCompEnv)) mCompEnv = 0.0f;
    if (!std::isfinite(mLimEnv)) mLimEnv = 0.0f;

    double outSumSq = 0.0;
    double attenSum = 0.0;
    float blockPeakAbs = 0.0f;

    for (int32_t i = 0; i < frameCount; ++i) {
        const float rawSample = std::isfinite(inputMono[i]) ? inputMono[i] : 0.0f;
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

        float sampleAtten = 1.0f;
        const float denoised = runSuppressor
            ? mSuppressor.processSample(preFiltered, nrFrac, isDeepNoise, sampleAtten)
            : preFiltered;
        attenSum += static_cast<double>(sampleAtten);

        const float howlSafe = (isUnprocessed || isKaraoke) ? denoised : mHowlGuard.processSample(denoised);
        const float eqOut = mFilters.processEq(howlSafe);

        mCurOutGain += outGainCoeff * (targetOutGain - mCurOutGain);
        float y = eqOut * mCurOutGain;

        const float peakCeil = params.scoMode ? 0.72f : 0.98f;
        if (params.processingMode == 0) {
            y = clampf(y, -peakCeil, peakCeil);
        } else if (params.processingMode == 1) {
            const float absY = std::abs(y);
            if (params.scoMode) {
                if (absY > 0.45f) {
                    const float excess = absY - 0.45f;
                    const float sign = (y >= 0.0f) ? 1.0f : -1.0f;
                    y = sign * (0.45f + 0.27f * std::tanh(excess / 0.27f));
                }
                y = clampf(y, -0.72f, 0.72f);
            } else if (absY > 0.55f) {
                const float excess = absY - 0.55f;
                const float sign = (y >= 0.0f) ? 1.0f : -1.0f;
                y = sign * (0.55f + 0.43f * std::tanh(excess / 0.43f));
            }
        } else if (params.processingMode == 3) {
            const float absY = std::abs(y);
            const float knee = params.scoMode ? 0.50f : 0.78f;
            const float headroom = peakCeil - knee;
            if (absY > knee) {
                const float excess = absY - knee;
                const float sign = (y >= 0.0f) ? 1.0f : -1.0f;
                y = sign * (knee + headroom * std::tanh(excess / headroom));
            }
            y = clampf(y, -peakCeil, peakCeil);
        } else {
            const float absY = std::abs(y);
            mCompEnv += ((absY > mCompEnv) ? compAttack : compRelease) * (absY - mCompEnv);
            float compGain = 1.0f;
            if (mCompEnv > kCompThresh) {
                const float overDb = 20.0f * std::log10(mCompEnv / kCompThresh);
                const float redDb = overDb * (1.0f - 1.0f / 3.2f);
                compGain = std::pow(10.0f, -redDb / 20.0f);
            }
            const float compressed = y * compGain;
            const float absC = std::abs(compressed);
            mLimEnv += ((absC > mLimEnv) ? limAttack : limRelease) * (absC - mLimEnv);
            float limGain = 1.0f;
            if (mLimEnv > kLimThresh) {
                const float overLimDb = 20.0f * std::log10(mLimEnv / kLimThresh);
                const float redLimDb = overLimDb * (1.0f - 1.0f / 20.0f);
                limGain = std::pow(10.0f, -redLimDb / 20.0f);
            }
            y = clampf(compressed * limGain, -peakCeil, peakCeil);
        }

        if (params.btKeepAwakeCarrier && !params.scoMode) {
            y = clampf(y + static_cast<float>(0.000125 * std::sin(mPilotPhase)), -peakCeil, peakCeil);
            mPilotPhase += pilotInc;
            if (mPilotPhase >= 2.0 * kPi) mPilotPhase -= 2.0 * kPi;
        }

        if (params.ancEnabled && params.ancMuteVoice) {
            y = 0.0f;
        }
        y = clampf(y + antiNoise, -peakCeil, peakCeil);

        if (!std::isfinite(y)) y = 0.0f;

        outputMonoOut[i] = y;
        const float absOut = std::abs(y);
        if (absOut > blockPeakAbs) blockPeakAbs = absOut;
        outSumSq += static_cast<double>(y) * static_cast<double>(y);

        outputStereoInterleaved[i * 2] = y * leftGain;
        outputStereoInterleaved[i * 2 + 1] = y * rightGain;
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
    outMetrics.isClipping = (mClipHoldSamples > 0);
    outMetrics.feedbackGuardClamped = guardClamped;
}

} // namespace tabletalk
