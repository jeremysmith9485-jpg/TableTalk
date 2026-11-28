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
    const bool isSpeechFast = (params.fidelityMode == 0);
    const double nr = static_cast<double>(params.noiseReductionPercent);

    const double baseHpf = (nr == 0.0)
        ? 45.0
        : 75.0 + (nr / 100.0) * (isLowLatency ? 45.0 : 70.0);
    const double hpfFreq = isSpeechFast ? std::max(110.0, baseHpf) : baseHpf;

    if (!mPrimaryHpf.enabled) mPrimaryHpf.reset();
    mPrimaryHpf.enabled = true;
    mPrimaryHpf.configure(FilterType::HIGHPASS, hpfFreq, sr, 0.707);

    const bool wantSec = isDeepNoise && nr > 0.0;
    if (wantSec && !mSecondaryHpf.enabled) mSecondaryHpf.reset();
    mSecondaryHpf.enabled = wantSec;
    if (wantSec) {
        mSecondaryHpf.configure(FilterType::HIGHPASS, hpfFreq, sr, 0.707);
    }

    const bool lpfEnabled = (nr > 0.0) || isSpeechFast || params.scoMode;
    if (lpfEnabled && !mHissLpf.enabled) mHissLpf.reset();
    mHissLpf.enabled = lpfEnabled;
    if (lpfEnabled) {
        const double baseLpf = (nr == 0.0)
            ? (params.scoMode ? 5500.0 : 14000.0)
            : (isLowLatency ? (9600.0 - nr * 18.0) : (8200.0 - nr * 20.0));
        double lpfFreq = isSpeechFast ? std::min(7200.0, baseLpf) : baseLpf;
        if (params.scoMode) {
            lpfFreq = std::min(lpfFreq, 5500.0);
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
        mCurWinMinDb[i] = -62.0f;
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
    mMinWinLenSamples = std::max(1, static_cast<int32_t>(0.180f * srf));
    mWarmupTargetSamples = std::max(64, static_cast<int32_t>(0.040f * srf));
    mPowAtk = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.003f * srf));
    mPowRel = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.032f * srf));
    mSlowPowCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.025f * srf));
    mModFastCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.006f * srf));
    mModSlowCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.130f * srf));
    mNoiseDownCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.110f * srf));
    mNoiseUpStatStepDb = 14.0f / srf; // Fast tracking for steady & fluctuating crowd floors
    mNoiseUpModStepDb = 5.0f / srf;   // Sliding-minimum tracking up to crowd floor
    mNoiseToneStepDb = 0.15f / srf;   // Narrowband pure-tone safety guard
    mGainAtk = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.0025f * srf));
    mGainRelLow = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.055f * srf));
    mGainRelDeep = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.055f * srf));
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
    static constexpr float kMinGainLowDb[kNumBands] = {-24.0f, -19.0f, -17.0f, -16.0f, -22.0f};
    static constexpr float kMinGainDeepDb[kNumBands] = {-32.0f, -26.0f, -24.0f, -22.0f, -30.0f};
    static constexpr float kBaseBeta[kNumBands] = {2.25f, 1.55f, 1.30f, 1.25f, 1.95f};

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
    }

    if (!mMinInitDone) {
        ++mWarmupSamples;
        if (mWarmupSamples >= mWarmupTargetSamples) {
            mMinInitDone = true;
            for (int k = 0; k < kNumBands; ++k) {
                mCurWinMinDb[k] = slowDb[k];
                for (int w = 0; w < kMinWindows; ++w) {
                    mMinWinDb[k][w] = slowDb[k];
                }
            }
        }
    } else {
        for (int k = 0; k < kNumBands; ++k) {
            mCurWinMinDb[k] = std::min(mCurWinMinDb[k], slowDb[k]);
        }
    }

    ++mMinWinSampleCount;
    if (mMinWinSampleCount >= mMinWinLenSamples) {
        mMinWinSampleCount = 0;
        if (mMinInitDone) {
            mMinWinIdx = (mMinWinIdx + 1) % kMinWindows;
            for (int k = 0; k < kNumBands; ++k) {
                mMinWinDb[k][mMinWinIdx] = mCurWinMinDb[k];
                mCurWinMinDb[k] = slowDb[k];
            }
        }
    }

    for (int k = 0; k < kNumBands; ++k) {
        if (!std::isfinite(mNoiseFloorDb[k])) mNoiseFloorDb[k] = -62.0f;

        float minStatDb = slowDb[k];
        if (mMinInitDone) {
            // 3rd-smallest value across the 8 sub-windows (~25-37th percentile) avoids lulls dragging floor down
            float m0 = 1e9f, m1 = 1e9f, m2 = 1e9f;
            for (int w = 0; w < kMinWindows; ++w) {
                const float v = mMinWinDb[k][w];
                if (v < m0) {
                    m2 = m1; m1 = m0; m0 = v;
                } else if (v < m1) {
                    m2 = m1; m1 = v;
                } else if (v < m2) {
                    m2 = v;
                }
            }
            minStatDb = std::min(m2, std::max(m0, mCurWinMinDb[k]));
        }

        float maxOtherBandDb = -88.0f;
        for (int j = 0; j < kNumBands; ++j) {
            if (j != k && bandDb[j] > maxOtherBandDb) {
                maxOtherBandDb = bandDb[j];
            }
        }
        const bool isNarrowbandTone = (bandDb[k] - maxOtherBandDb) > 18.0f;
        const float biasDb = 2.4f + 1.8f * (1.0f - clampf(modDepth[k] / 0.55f, 0.0f, 1.0f));

        if (bandDb[k] < mNoiseFloorDb[k]) {
            mNoiseFloorDb[k] += mNoiseDownCoeff * (bandDb[k] - mNoiseFloorDb[k]);
        } else if (isNarrowbandTone) {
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

    // Cross-band vocal speech cue from formant core (Bands 1, 2 & 3) protects foreground speech
    const float coreSnrLin = 0.35f * snrPost[1] + 0.40f * snrPost[2] + 0.25f * snrPost[3];
    const float coreSnrDb = 10.0f * std::log10(std::max(1.0f, coreSnrLin));
    const float coreMod = std::max(modDepth[1], std::max(modDepth[2], modDepth[3]));
    const float voicePresence = clampf(
        (coreSnrDb - 2.6f) / 7.5f * (0.30f + 0.70f * clampf(coreMod / 0.35f, 0.0f, 1.0f)),
        0.0f,
        1.0f
    );

    const float modeBetaScale = isDeepNoise ? 1.28f : 1.0f;
    const float gainRel = isDeepNoise ? mGainRelDeep : mGainRelLow;

    for (int k = 0; k < kNumBands; ++k) {
        const float gamma = std::max(0.0f, snrPost[k] - 1.0f);
        const float xi = 0.85f * (mPrevWienerGain[k] * mPrevWienerGain[k]) * std::max(0.0f, snrPost[k] - 0.5f) +
                         0.15f * gamma;

        const float bandSnrDb = 10.0f * std::log10(std::max(1.0f, snrPost[k]));
        const float bandSpp = clampf(
            clampf((bandSnrDb - 2.4f) / 7.0f, 0.0f, 1.0f) * 0.60f + 0.40f * voicePresence,
            0.0f,
            1.0f
        );
        float modRelief = 1.0f - 0.48f * modDepth[k];
        if (k == 1 || k == 4) {
            modRelief *= (1.0f - 0.28f * voicePresence);
        }
        const float babbleBoost = 1.0f + 0.90f * (1.0f - bandSpp);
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

void SpectralCrowdSuppressor::reset() {
    std::memset(mInRing, 0, sizeof(mInRing));
    mInWritePos = 0;
    std::memset(mOutOverlap, 0, sizeof(mOutOverlap));
    mOutHopPos = 0;
    for (int k = 0; k < kMaxBins; ++k) {
        mFramePow[k] = 0.0f;
        mFastPsd[k] = 1e-10f;
        mSlowPsd[k] = 1e-10f;
        mNoisePsd[k] = 1e-7f;
        mCurWinMin[k] = 1e-7f;
        for (int w = 0; w < kMinWindows; ++w) {
            mMinWin[k][w] = 1e-7f;
        }
        mPrevGain[k] = 1.0f;
        mPrevGamma[k] = 1.0f;
        mRawGain[k] = 1.0f;
    }
    mMinWinIdx = 0;
    mMinWinFrameCount = 0;
    mWarmupFrames = 0;
    mPsdInitDone = false;
    mLastAvgAttenLinear = 1.0f;
    mLastSpeechNoiseFloorDb = -62.0f;

    mTnrHpf.reset();
    mTnrFastEnv = 0.0f;
    mTnrBaseEnv = 1e-4f;
    mTnrGain = 1.0f;
}

void SpectralCrowdSuppressor::configure(int32_t sampleRate) {
    const int32_t safeRate = std::max(8000, sampleRate);
    if (safeRate == mConfiguredRate) return;
    mConfiguredRate = safeRate;
    reset();

    mFftSize = (safeRate > 24000) ? 512 : 256;
    mNumBins = mFftSize / 2 + 1;
    const int log2N = (mFftSize == 512) ? 9 : 8;

    for (int32_t i = 0; i < mFftSize; ++i) {
        int32_t rev = 0;
        int32_t x = i;
        for (int b = 0; b < log2N; ++b) {
            rev = (rev << 1) | (x & 1);
            x >>= 1;
        }
        mBitRev[i] = rev;
    }
    for (int32_t i = 0; i < mFftSize / 2; ++i) {
        const double angle = -2.0 * kPi * static_cast<double>(i) / static_cast<double>(mFftSize);
        mTwiddleRe[i] = static_cast<float>(std::cos(angle));
        mTwiddleIm[i] = static_cast<float>(std::sin(angle));
    }

    const int32_t riseLen = mFftSize - kHop;
    double sumW = 0.0;
    for (int32_t m = 0; m < mFftSize; ++m) {
        const double w = (m < riseLen)
            ? std::sin(kPi * (static_cast<double>(m) + 0.5) / (2.0 * static_cast<double>(riseLen)))
            : std::sin(kPi * (static_cast<double>(mFftSize - m) - 0.5) / (2.0 * static_cast<double>(kHop)));
        mAnaWin[m] = static_cast<float>(w);
        sumW += w;
    }
    for (int32_t r = 0; r < kSynLen; ++r) {
        const double s = std::sin(kPi * (static_cast<double>(r) + 0.5) / static_cast<double>(kSynLen));
        const double h = s * s;
        const double a = std::max(1e-6, static_cast<double>(mAnaWin[mFftSize - kSynLen + r]));
        mSynWin[r] = static_cast<float>(h / a);
    }

    mPowNorm = static_cast<float>(4.0 / std::max(1.0, sumW * sumW));

    const double hzPerBin = static_cast<double>(safeRate) / static_cast<double>(mFftSize);
    mVocalBinLo = std::max(1, static_cast<int32_t>(180.0 / hzPerBin));
    mVocalBinHi = std::min(mNumBins - 2, static_cast<int32_t>(3800.0 / hzPerBin));

    for (int32_t k = 0; k < mNumBins; ++k) {
        const double freq = static_cast<double>(k) * hzPerBin;
        if (freq < 240.0) {
            mGMinBin[k] = -28.0f;
        } else if (freq < 1600.0) {
            mGMinBin[k] = -22.0f;
        } else if (freq <= 3800.0) {
            mGMinBin[k] = -18.0f;
        } else {
            mGMinBin[k] = -26.0f;
        }
    }

    const float frameRate = static_cast<float>(safeRate) / static_cast<float>(kHop);
    mMinWinLenFrames = std::max(1, static_cast<int32_t>(0.175f * frameRate));
    mFastPsdCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.005f * frameRate));
    mSlowPsdCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.028f * frameRate));
    mNoiseDownCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.045f * frameRate));
    mNoiseUpBaseCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.220f * frameRate));
    mMinPullCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.300f * frameRate));
    mXiAlpha = std::exp(-1.0f / std::max(1.0f, 0.045f * frameRate));

    const float srf = static_cast<float>(safeRate);
    mTnrHpf.configure(FilterType::HIGHPASS, std::min(2800.0, static_cast<double>(safeRate) * 0.35), static_cast<double>(safeRate), 0.707);
    mTnrFastAtk = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.00025f * srf));
    mTnrFastRel = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.006f * srf));
    mTnrBaseCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.045f * srf));
    mTnrGainAtk = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.0003f * srf));
    mTnrGainRel = 1.0f - std::exp(-1.0f / std::max(1.0f, 0.028f * srf));
}

void SpectralCrowdSuppressor::fftInPlace(bool inverse) {
    const int32_t n = mFftSize;
    for (int32_t i = 0; i < n; ++i) {
        const int32_t j = mBitRev[i];
        if (i < j) {
            std::swap(mFftRe[i], mFftRe[j]);
            std::swap(mFftIm[i], mFftIm[j]);
        }
    }
    for (int32_t len = 2; len <= n; len <<= 1) {
        const int32_t half = len >> 1;
        const int32_t step = n / len;
        for (int32_t i = 0; i < n; i += len) {
            int32_t twIdx = 0;
            for (int32_t j = 0; j < half; ++j) {
                const float wr = mTwiddleRe[twIdx];
                const float wi = inverse ? -mTwiddleIm[twIdx] : mTwiddleIm[twIdx];
                const float uRe = mFftRe[i + j];
                const float uIm = mFftIm[i + j];
                const float vRe = mFftRe[i + j + half] * wr - mFftIm[i + j + half] * wi;
                const float vIm = mFftRe[i + j + half] * wi + mFftIm[i + j + half] * wr;
                mFftRe[i + j] = uRe + vRe;
                mFftIm[i + j] = uIm + vIm;
                mFftRe[i + j + half] = uRe - vRe;
                mFftIm[i + j + half] = uIm - vIm;
                twIdx += step;
            }
        }
    }
    if (inverse) {
        const float invN = 1.0f / static_cast<float>(n);
        for (int32_t i = 0; i < n; ++i) {
            mFftRe[i] *= invN;
            mFftIm[i] *= invN;
        }
    }
}

float SpectralCrowdSuppressor::e1Approx(float v) {
    if (v < 1e-4f) return 8.63f;
    if (v < 1.0f) {
        return -std::log(v) - 0.57721566f + v - 0.25f * v * v + (1.0f / 18.0f) * v * v * v;
    }
    const float num = v * v + 2.334733f * v + 0.250621f;
    const float den = v * v + 3.330657f * v + 1.681534f;
    return (std::exp(-v) / v) * (num / den);
}

void SpectralCrowdSuppressor::processFrame(float nrFrac) {
    const int32_t n = mFftSize;
    for (int32_t m = 0; m < n; ++m) {
        const int32_t idx = (mInWritePos + m) & (n - 1);
        mFftRe[m] = mInRing[idx] * mAnaWin[m];
        mFftIm[m] = 0.0f;
    }
    fftInPlace(false);

    float totalNonDcPow = 1e-12f;
    float max1Pow = 0.0f, max2Pow = 0.0f, max3Pow = 0.0f, max4Pow = 0.0f;
    double logVocalSum = 0.0;
    double linVocalSum = 0.0;
    int32_t vocalCount = 0;
    double totalInEnergy = 1e-12;

    for (int32_t k = 0; k < mNumBins; ++k) {
        const float re = mFftRe[k];
        const float im = mFftIm[k];
        const float p = (re * re + im * im) * mPowNorm + 1e-12f;
        mFramePow[k] = p;
        totalInEnergy += static_cast<double>(p);

        if (!mPsdInitDone) {
            mFastPsd[k] = p;
            mSlowPsd[k] = p;
            mNoisePsd[k] = 1e-7f;
            mCurWinMin[k] = 1e-7f;
            for (int w = 0; w < kMinWindows; ++w) {
                mMinWin[k][w] = 1e-7f;
            }
        } else {
            mFastPsd[k] += mFastPsdCoeff * (p - mFastPsd[k]);
            mSlowPsd[k] += mSlowPsdCoeff * (p - mSlowPsd[k]);
        }

        if (k >= 1) {
            totalNonDcPow += p;
            if (p > max1Pow) {
                max4Pow = max3Pow; max3Pow = max2Pow; max2Pow = max1Pow; max1Pow = p;
            } else if (p > max2Pow) {
                max4Pow = max3Pow; max3Pow = max2Pow; max2Pow = p;
            } else if (p > max3Pow) {
                max4Pow = max3Pow; max3Pow = p;
            } else if (p > max4Pow) {
                max4Pow = p;
            }
        }
        if (k >= mVocalBinLo && k <= mVocalBinHi) {
            logVocalSum += std::log(static_cast<double>(p));
            linVocalSum += static_cast<double>(p);
            ++vocalCount;
        }
    }
    mPsdInitDone = true;

    const float top4Ratio = (max1Pow + max2Pow + max3Pow + max4Pow) / totalNonDcPow;
    const bool isNarrowbandTone = (top4Ratio > 0.72f);

    if (!isNarrowbandTone) {
        if (mWarmupFrames < 20) {
            ++mWarmupFrames;
            if (mWarmupFrames == 20) {
                for (int32_t k = 0; k < mNumBins; ++k) {
                    mCurWinMin[k] = mSlowPsd[k];
                    for (int w = 0; w < kMinWindows; ++w) {
                        mMinWin[k][w] = mSlowPsd[k];
                    }
                }
            }
        } else {
            for (int32_t k = 0; k < mNumBins; ++k) {
                mCurWinMin[k] = std::min(mCurWinMin[k], mSlowPsd[k]);
            }
        }
    }

    ++mMinWinFrameCount;
    if (mMinWinFrameCount >= mMinWinLenFrames) {
        mMinWinFrameCount = 0;
        if (mWarmupFrames >= 20 && !isNarrowbandTone) {
            mMinWinIdx = (mMinWinIdx + 1) % kMinWindows;
            for (int32_t k = 0; k < mNumBins; ++k) {
                mMinWin[k][mMinWinIdx] = mCurWinMin[k];
                mCurWinMin[k] = mSlowPsd[k];
            }
        }
    }

    const double meanVocal = linVocalSum / std::max(1, vocalCount);
    const double geomMean = std::exp(logVocalSum / std::max(1, vocalCount));
    const float sfm = clampf(static_cast<float>(geomMean / std::max(1e-12, meanVocal)), 0.0f, 1.0f);

    int32_t peakBins = 0;
    float vocalFastSum = 1e-12f;
    float vocalNoiseSum = 1e-12f;
    for (int32_t k = mVocalBinLo; k <= mVocalBinHi; ++k) {
        const int32_t lo = std::max(1, k - 6);
        const int32_t hi = std::min(mNumBins - 1, k + 6);
        float locSum = 0.0f;
        for (int32_t j = lo; j <= hi; ++j) locSum += mFramePow[j];
        const float locMean = locSum / static_cast<float>(hi - lo + 1);
        if (mFramePow[k] > locMean * 2.2f) ++peakBins;
        vocalFastSum += mFastPsd[k];
        vocalNoiseSum += mNoisePsd[k];
    }
    const float peakFrac = static_cast<float>(peakBins) / static_cast<float>(std::max(1, vocalCount));
    const float frameSnrDb = 10.0f * std::log10(std::max(1.0f, vocalFastSum / vocalNoiseSum));

    const float tonalCue = clampf((0.28f - sfm) / 0.22f, 0.0f, 1.0f);
    const float contrastCue = clampf((peakFrac - 0.10f) / 0.20f, 0.0f, 1.0f);
    const float snrCue = clampf((frameSnrDb - 1.8f) / 6.5f, 0.0f, 1.0f);
    const float fgVoiceProb = clampf(snrCue * (0.40f * tonalCue + 0.45f * contrastCue + 0.30f * snrCue), 0.0f, 1.0f);

    float speechNoiseSum = 0.0f;
    int32_t speechNoiseCount = 0;
    double attenEnergyNum = 0.0;

    for (int32_t k = 0; k < mNumBins; ++k) {
        float m0 = 1e30f, m1 = 1e30f, m2 = 1e30f;
        for (int w = 0; w < kMinWindows; ++w) {
            const float v = mMinWin[k][w];
            if (v < m0) {
                m2 = m1; m1 = m0; m0 = v;
            } else if (v < m1) {
                m2 = m1; m1 = v;
            } else if (v < m2) {
                m2 = v;
            }
        }
        const float pctStat = std::min(m2, std::max(m0, mCurWinMin[k]));

        const float prevBin = mFramePow[std::max(0, k - 1)];
        const float nextBin = mFramePow[std::min(mNumBins - 1, k + 1)];
        const float localPow = 0.25f * prevBin + 0.50f * mFramePow[k] + 0.25f * nextBin;
        const float gl = localPow / std::max(1e-12f, mNoisePsd[k]);

        const float snrDirect = clampf((gl - 2.0f) / 3.5f, 0.0f, 1.0f);
        const float snrMarginal = clampf((gl - 1.25f) / 2.2f, 0.0f, 1.0f);
        const float binPeakRatio = mFramePow[k] / std::max(1e-12f, localPow);
        const float harmonicBoost = (binPeakRatio > 1.20f) ? 0.22f : 0.0f;
        const float pBin = clampf(std::max(snrDirect, snrMarginal * (0.35f + 0.65f * fgVoiceProb + harmonicBoost)), 0.02f, 0.99f);

        if (isNarrowbandTone) {
            if (mSlowPsd[k] < mNoisePsd[k]) {
                mNoisePsd[k] += mNoiseDownCoeff * (mSlowPsd[k] - mNoisePsd[k]);
            }
        } else {
            const float speechFreeze = (1.0f - pBin) * (1.0f - pBin);
            const float upCoeff = mNoiseUpBaseCoeff * speechFreeze;
            const float minTarget = (mWarmupFrames >= 20) ? (pctStat * 1.45f) : mSlowPsd[k];
            if (mSlowPsd[k] < mNoisePsd[k]) {
                mNoisePsd[k] += mNoiseDownCoeff * (mSlowPsd[k] - mNoisePsd[k]);
            } else {
                mNoisePsd[k] += upCoeff * (mSlowPsd[k] - mNoisePsd[k]);
                if (mNoisePsd[k] < minTarget) {
                    mNoisePsd[k] += mMinPullCoeff * (minTarget - mNoisePsd[k]);
                }
            }
            mNoisePsd[k] = clampf(mNoisePsd[k], 1e-10f, 0.12f);
        }

        if (k >= mVocalBinLo && k <= mVocalBinHi) {
            speechNoiseSum += mNoisePsd[k];
            ++speechNoiseCount;
        }

        const float gamma = std::min(45.0f, mFramePow[k] / std::max(1e-12f, mNoisePsd[k]));
        const float xi = mXiAlpha * (mPrevGain[k] * mPrevGain[k]) * mPrevGamma[k] + (1.0f - mXiAlpha) * std::max(gamma - 1.0f, 0.0f);
        mPrevGamma[k] = gamma;

        const float gMin = std::pow(10.0f, mGMinBin[k] * nrFrac / 20.0f);
        const float v = clampf((xi / (1.0f + xi)) * gamma, 1e-4f, 12.0f);
        const float gLsa = clampf((xi / (1.0f + xi)) * std::exp(0.5f * e1Approx(v)), gMin, 1.0f);
        const float gOm = std::pow(gLsa, pBin) * std::pow(gMin, 1.0f - pBin);
        mRawGain[k] = clampf(gOm, gMin, 1.0f);
    }

    if (speechNoiseCount > 0) {
        const float avgBinNoise = speechNoiseSum / static_cast<float>(speechNoiseCount);
        const float estBandPow = avgBinNoise * static_cast<float>(speechNoiseCount) * 0.5f;
        mLastSpeechNoiseFloorDb = clampf(10.0f * std::log10(std::max(1e-10f, estBandPow)), -82.0f, -14.0f);
    }

    for (int32_t k = 0; k < mNumBins; ++k) {
        const float gL = mRawGain[std::max(0, k - 1)];
        const float gC = mRawGain[k];
        const float gR = mRawGain[std::min(mNumBins - 1, k + 1)];
        const float g = (nrFrac <= 0.001f) ? 1.0f : clampf(0.15f * gL + 0.70f * gC + 0.15f * gR, 0.01f, 1.0f);
        mPrevGain[k] = g;
        attenEnergyNum += static_cast<double>(mFramePow[k]) * static_cast<double>(g);

        mFftRe[k] *= g;
        mFftIm[k] *= g;
        if (k >= 1 && k < n / 2) {
            const int32_t mirror = n - k;
            mFftRe[mirror] *= g;
            mFftIm[mirror] *= g;
        }
    }
    mLastAvgAttenLinear = clampf(static_cast<float>(attenEnergyNum / totalInEnergy), 1e-3f, 1.0f);

    fftInPlace(true);

    const int32_t tailOffset = n - kSynLen;
    for (int32_t r = 0; r < kSynLen; ++r) {
        mOutOverlap[r] += mFftRe[tailOffset + r] * mSynWin[r];
    }
}

float SpectralCrowdSuppressor::processSample(float input, float nrFrac, float& outAvgAttenLinear) {
    const int32_t n = mFftSize;
    mInRing[mInWritePos] = std::isfinite(input) ? input : 0.0f;
    mInWritePos = (mInWritePos + 1) & (n - 1);

    const float ySpec = mOutOverlap[mOutHopPos];
    ++mOutHopPos;
    if (mOutHopPos >= kHop) {
        mOutHopPos = 0;
        for (int32_t r = 0; r < kSynLen - kHop; ++r) {
            mOutOverlap[r] = mOutOverlap[r + kHop];
        }
        for (int32_t r = kSynLen - kHop; r < kSynLen; ++r) {
            mOutOverlap[r] = 0.0f;
        }
        processFrame(nrFrac);
    }

    const float hf = mTnrHpf.process(ySpec);
    const float absHf = std::abs(hf);
    if (!std::isfinite(mTnrFastEnv)) mTnrFastEnv = 0.0f;
    if (!std::isfinite(mTnrBaseEnv)) mTnrBaseEnv = 1e-4f;
    mTnrFastEnv += ((absHf > mTnrFastEnv) ? mTnrFastAtk : mTnrFastRel) * (absHf - mTnrFastEnv);
    mTnrBaseEnv += mTnrBaseCoeff * (absHf - mTnrBaseEnv);
    const float ratio = mTnrFastEnv / std::max(1e-4f, mTnrBaseEnv);
    float tnrTarget = 1.0f;
    if (ratio > 4.0f && mTnrFastEnv > 0.020f) {
        const float sharpExcess = clampf((ratio - 4.0f) / 4.0f, 0.0f, 1.0f);
        const float cutDb = -16.0f * nrFrac * sharpExcess;
        tnrTarget = std::pow(10.0f, cutDb / 20.0f);
    }
    if (!std::isfinite(mTnrGain)) mTnrGain = 1.0f;
    const float tc = (tnrTarget < mTnrGain) ? mTnrGainAtk : mTnrGainRel;
    mTnrGain += tc * (tnrTarget - mTnrGain);

    outAvgAttenLinear = clampf(mLastAvgAttenLinear * mTnrGain, 1e-3f, 1.0f);
    const float lowBand = ySpec - hf;
    return lowBand + hf * mTnrGain;
}

float SpectralCrowdSuppressor::getSpeechNoiseFloorDb() const {
    return mLastSpeechNoiseFloorDb;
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

void TableTalkDsp::reset() {
    mFilters.reset();
    mSuppressor.reset();
    mSpectralSuppressor.reset();
    mHowlGuard.reset();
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
            mSpectralSuppressor.reset();
        }
        mFilters.configure(params, safeRate);
        mSuppressor.configure(safeRate);
        mSpectralSuppressor.configure(safeRate);
        mHowlGuard.configure(safeRate);
        mLastRate = safeRate;
        mLastProcMode = params.processingMode;
        mLastFidelity = params.fidelityMode;
        mLastNr = params.noiseReductionPercent;
        mLastScoMode = params.scoMode;
        std::memcpy(mLastEq, params.eqGains, sizeof(mLastEq));
    }

    const bool isUnprocessed = (params.processingMode == 0);
    const bool isDeepNoise = (params.processingMode == 2);
    const float preamp = (params.captureSource == 0 && params.micCaptureProfile == 0)
        ? 3.9810718f  // +12 dB pure tabletop mic
        : 1.2589254f; // +2 dB AEC / simulated / remote

    double inSumSq = 0.0;
    for (int32_t i = 0; i < frameCount; ++i) {
        const float s = (std::isfinite(inputMono[i]) ? inputMono[i] : 0.0f) * preamp;
        inSumSq += static_cast<double>(s) * static_cast<double>(s);
    }
    const float inRms = static_cast<float>(std::sqrt(inSumSq / std::max(1, frameCount)));
    const float rawInDb = clampf(20.0f * std::log10(std::max(1e-5f, inRms)), -85.0f, 0.0f);

    const float nrFrac = clampf(static_cast<float>(params.noiseReductionPercent) / 100.0f, 0.0f, 1.0f);
    const bool runSuppressor = (!isUnprocessed && params.noiseReductionPercent > 0);

    const bool guardClamped = params.feedbackGuardActive && (params.voiceGainDb > 6.0f);
    const float effectiveGainDb = guardClamped ? 6.0f : clampf(params.voiceGainDb, 0.0f, 24.0f);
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

    if (!std::isfinite(mCurOutGain)) mCurOutGain = 1.0f;
    if (!std::isfinite(mCompEnv)) mCompEnv = 0.0f;
    if (!std::isfinite(mLimEnv)) mLimEnv = 0.0f;

    double outSumSq = 0.0;
    double attenSum = 0.0;
    float blockPeakAbs = 0.0f;

    for (int32_t i = 0; i < frameCount; ++i) {
        const float rawSample = std::isfinite(inputMono[i]) ? inputMono[i] : 0.0f;
        const float preamped = rawSample * preamp;
        const float preFiltered = mFilters.processPreFilters(preamped);

        float sampleAtten = 1.0f;
        const float denoised = runSuppressor
            ? (isDeepNoise
                ? mSpectralSuppressor.processSample(preFiltered, nrFrac, sampleAtten)
                : mSuppressor.processSample(preFiltered, nrFrac, false, sampleAtten))
            : preFiltered;
        attenSum += static_cast<double>(sampleAtten);

        const float howlSafe = isUnprocessed ? denoised : mHowlGuard.processSample(denoised);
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
    outMetrics.noiseFloorDb = (isDeepNoise && runSuppressor)
        ? mSpectralSuppressor.getSpeechNoiseFloorDb()
        : mSuppressor.getSpeechNoiseFloorDb();
    outMetrics.isClipping = (mClipHoldSamples > 0);
    outMetrics.feedbackGuardClamped = guardClamped;
}

} // namespace tabletalk
