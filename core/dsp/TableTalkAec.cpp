#include "TableTalkAec.h"
#include "TableTalkSimd.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace tabletalk {

namespace {
constexpr double kPi = 3.14159265358979323846;

inline float clampf(float x, float lo, float hi) {
    return (x < lo) ? lo : ((x > hi) ? hi : x);
}
} // namespace

TableTalkAec::TableTalkAec() {
    initTables();
    reset();
}

void TableTalkAec::initTables() {
    if (mTablesReady) return;
    int bits = 0;
    while ((1 << bits) < kFftSize) ++bits;
    for (int i = 0; i < kFftSize; ++i) {
        int r = 0;
        for (int b = 0; b < bits; ++b) {
            if ((i >> b) & 1) r |= (1 << (bits - 1 - b));
        }
        mBitRev[i] = r;
    }
    for (int k = 0; k < kFftSize / 2; ++k) {
        const double ang = 2.0 * kPi * static_cast<double>(k) / static_cast<double>(kFftSize);
        mCosTable[k] = static_cast<float>(std::cos(ang));
        mSinTable[k] = static_cast<float>(std::sin(ang));
    }
    mTablesReady = true;
}

void TableTalkAec::reset() {
    std::memset(mFarPrev, 0, sizeof(mFarPrev));
    std::memset(mFarAccum, 0, sizeof(mFarAccum));
    std::memset(mMicAccum, 0, sizeof(mMicAccum));
    std::memset(mOutFifo, 0, sizeof(mOutFifo));
    mBlockPos = 0;
    mHead = 0;
    mConstrainCursor = 0;
    mShadowBeatStreak = 0;
    mDtHangover = 0;
    mWarmupHops = 0;
    mConverged = false;
    mDoubleTalkActive = false;
    mResGain = 1.0f;
    mSmoothMicEng = 1e-8;
    mSmoothErrEng = 1e-8;
    mErleDb = 0.0f;

    std::memset(mXRe, 0, sizeof(mXRe));
    std::memset(mXIm, 0, sizeof(mXIm));
    std::memset(mWMainRe, 0, sizeof(mWMainRe));
    std::memset(mWMainIm, 0, sizeof(mWMainIm));
    std::memset(mWShadRe, 0, sizeof(mWShadRe));
    std::memset(mWShadIm, 0, sizeof(mWShadIm));
    std::fill(mBinPower, mBinPower + kBins, 0.05f);
    std::memset(mFftRe, 0, sizeof(mFftRe));
    std::memset(mFftIm, 0, sizeof(mFftIm));
}

void TableTalkAec::configure(int32_t sampleRate) {
    if (!mTablesReady) initTables();
    const int32_t safeRate = std::max(8000, sampleRate);
    if (safeRate != mConfiguredRate) {
        mConfiguredRate = safeRate;
        reset();
    }
}

void TableTalkAec::fftInPlace(bool inverse) {
    for (int i = 0; i < kFftSize; ++i) {
        const int j = mBitRev[i];
        if (i < j) {
            std::swap(mFftRe[i], mFftRe[j]);
            std::swap(mFftIm[i], mFftIm[j]);
        }
    }
    const float sinSign = inverse ? 1.0f : -1.0f;
    for (int len = 2; len <= kFftSize; len <<= 1) {
        const int half = len >> 1;
        const int step = kFftSize / len;
        for (int i = 0; i < kFftSize; i += len) {
            for (int j = 0; j < half; ++j) {
                const int twIdx = j * step;
                const float wRe = mCosTable[twIdx];
                const float wIm = sinSign * mSinTable[twIdx];
                const int idx1 = i + j;
                const int idx2 = idx1 + half;
                const float tRe = mFftRe[idx2] * wRe - mFftIm[idx2] * wIm;
                const float tIm = mFftRe[idx2] * wIm + mFftIm[idx2] * wRe;
                mFftRe[idx2] = mFftRe[idx1] - tRe;
                mFftIm[idx2] = mFftIm[idx1] - tIm;
                mFftRe[idx1] += tRe;
                mFftIm[idx1] += tIm;
            }
        }
    }
    if (inverse) {
        constexpr float invN = 1.0f / static_cast<float>(kFftSize);
        for (int i = 0; i < kFftSize; ++i) {
            mFftRe[i] *= invN;
            mFftIm[i] *= invN;
        }
    }
}

void TableTalkAec::fftReal(const float* timeIn, float* outRe, float* outIm) {
    for (int i = 0; i < kFftSize; ++i) {
        mFftRe[i] = timeIn[i];
        mFftIm[i] = 0.0f;
    }
    fftInPlace(false);
    std::memcpy(outRe, mFftRe, static_cast<size_t>(kBins) * sizeof(float));
    std::memcpy(outIm, mFftIm, static_cast<size_t>(kBins) * sizeof(float));
}

void TableTalkAec::ifftReal(const float* inRe, const float* inIm, float* outTime) {
    for (int k = 0; k < kBins; ++k) {
        mFftRe[k] = inRe[k];
        mFftIm[k] = (k == 0 || k == kBins - 1) ? 0.0f : inIm[k];
    }
    for (int k = 1; k < kBins - 1; ++k) {
        mFftRe[kFftSize - k] = mFftRe[k];
        mFftIm[kFftSize - k] = -mFftIm[k];
    }
    fftInPlace(true);
    std::memcpy(outTime, mFftRe, static_cast<size_t>(kFftSize) * sizeof(float));
}

void TableTalkAec::constrainPartition(float* wRe, float* wIm) {
    float timeW[kFftSize]{};
    ifftReal(wRe, wIm, timeW);
    std::memset(timeW + kHopSize, 0, static_cast<size_t>(kHopSize) * sizeof(float));
    fftReal(timeW, wRe, wIm);
}

void TableTalkAec::processHop() {
    float xFrame[kFftSize]{};
    std::memcpy(xFrame, mFarPrev, static_cast<size_t>(kHopSize) * sizeof(float));
    std::memcpy(xFrame + kHopSize, mFarAccum, static_cast<size_t>(kHopSize) * sizeof(float));
    std::memcpy(mFarPrev, mFarAccum, static_cast<size_t>(kHopSize) * sizeof(float));

    // Advance circular partition history backward so index (mHead + p) % kPartitions holds lag p
    mHead = (mHead + kPartitions - 1) % kPartitions;
    fftReal(xFrame, mXRe[mHead], mXIm[mHead]);

    float yMainRe[kBins]{};
    float yMainIm[kBins]{};
    float yShadRe[kBins]{};
    float yShadIm[kBins]{};

    for (int p = 0; p < kPartitions; ++p) {
        const int xIdx = (mHead + p) % kPartitions;
        const float* xr = mXRe[xIdx];
        const float* xi = mXIm[xIdx];
        const float* wmr = mWMainRe[p];
        const float* wmi = mWMainIm[p];
        const float* wsr = mWShadRe[p];
        const float* wsi = mWShadIm[p];
        for (int k = 0; k < kBins; ++k) {
            const float xrk = xr[k];
            const float xik = xi[k];
            yMainRe[k] += wmr[k] * xrk - wmi[k] * xik;
            yMainIm[k] += wmr[k] * xik + wmi[k] * xrk;
            yShadRe[k] += wsr[k] * xrk - wsi[k] * xik;
            yShadIm[k] += wsr[k] * xik + wsi[k] * xrk;
        }
    }

    float yMainTime[kFftSize]{};
    float yShadTime[kFftSize]{};
    ifftReal(yMainRe, yMainIm, yMainTime);
    ifftReal(yShadRe, yShadIm, yShadTime);

    float eMain[kHopSize]{};
    float eShad[kHopSize]{};
    for (int i = 0; i < kHopSize; ++i) {
        const float m = mMicAccum[i];
        eMain[i] = clampf(m - yMainTime[kHopSize + i], -1.5f, 1.5f);
        eShad[i] = clampf(m - yShadTime[kHopSize + i], -1.5f, 1.5f);
    }

    const float farEng = simd::dotProduct(mFarAccum, mFarAccum, kHopSize);
    const float micEng = simd::dotProduct(mMicAccum, mMicAccum, kHopSize);
    const float eMainEng = simd::dotProduct(eMain, eMain, kHopSize);
    const float eShadEng = simd::dotProduct(eShad, eShad, kHopSize);
    const float* yMainHop = yMainTime + kHopSize;
    const float yMainEng = simd::dotProduct(yMainHop, yMainHop, kHopSize);
    const float micYDot = simd::dotProduct(mMicAccum, yMainHop, kHopSize);
    const float rho = (micEng > 1e-10f && yMainEng > 1e-10f)
        ? (micYDot / std::sqrt(micEng * yMainEng + 1e-12f))
        : 0.0f;

    const float* xNewestRe = mXRe[mHead];
    const float* xNewestIm = mXIm[mHead];
    for (int k = 0; k < kBins; ++k) {
        const float instP = xNewestRe[k] * xNewestRe[k] + xNewestIm[k] * xNewestIm[k];
        mBinPower[k] = 0.85f * mBinPower[k] + 0.15f * instP;
        if (!std::isfinite(mBinPower[k]) || mBinPower[k] < 1e-4f) {
            mBinPower[k] = 1e-4f;
        }
    }

    const bool farActive = farEng > 2e-6f;
    ++mWarmupHops;
    if (farActive && !mConverged && mWarmupHops > 16 && eMainEng < 0.25f * (micEng + 1e-9f)) {
        mConverged = true;
    }

    bool instantDoubleTalk = false;
    if (farActive && mConverged) {
        if (eMainEng > 0.22f * (micEng + 1e-9f) &&
            (micEng > 1.45f * (yMainEng + 1e-7f) || rho < 0.82f)) {
            instantDoubleTalk = true;
        }
    } else if (farActive && yMainEng > 0.20f * (micEng + 1e-9f)) {
        if (eMainEng > 0.50f * (micEng + 1e-9f) && rho < 0.45f) {
            instantDoubleTalk = true;
        }
    } else if (!farActive && micEng > 2e-6f) {
        instantDoubleTalk = true;
    }

    if (instantDoubleTalk) {
        mDtHangover = 4;
    } else if (mDtHangover > 0) {
        --mDtHangover;
    }
    mDoubleTalkActive = (mDtHangover > 0);

    if (farActive) {
        // Compute error FFT frames: [0..127]=0, [128..255]=e
        float ePad[kFftSize]{};
        float eMainRe[kBins]{}, eMainIm[kBins]{};
        float eShadRe[kBins]{}, eShadIm[kBins]{};

        std::memcpy(ePad + kHopSize, eShad, static_cast<size_t>(kHopSize) * sizeof(float));
        fftReal(ePad, eShadRe, eShadIm);

        const bool adaptMain = !mDoubleTalkActive;
        if (adaptMain) {
            std::memset(ePad, 0, static_cast<size_t>(kHopSize) * sizeof(float));
            std::memcpy(ePad + kHopSize, eMain, static_cast<size_t>(kHopSize) * sizeof(float));
            fftReal(ePad, eMainRe, eMainIm);
        }

        constexpr float kMuShadow = 0.75f;
        constexpr float kMuMain = 0.55f;
        constexpr float kLeak = 0.99995f;
        constexpr float kReg = 1e-2f;

        float stepShadow[kBins]{};
        float stepMain[kBins]{};
        for (int k = 0; k < kBins; ++k) {
            const float instP = xNewestRe[k] * xNewestRe[k] + xNewestIm[k] * xNewestIm[k];
            const float psd = 0.70f * mBinPower[k] + 0.30f * instP;
            const float denom = static_cast<float>(kPartitions) * psd + kReg;
            stepShadow[k] = kMuShadow / denom;
            stepMain[k] = adaptMain ? (kMuMain / denom) : 0.0f;
        }

        for (int p = 0; p < kPartitions; ++p) {
            const int xIdx = (mHead + p) % kPartitions;
            const float* xr = mXRe[xIdx];
            const float* xi = mXIm[xIdx];
            float* wsr = mWShadRe[p];
            float* wsi = mWShadIm[p];
            float* wmr = mWMainRe[p];
            float* wmi = mWMainIm[p];
            for (int k = 0; k < kBins; ++k) {
                const float xrk = xr[k];
                const float xik = xi[k];
                const float ss = stepShadow[k];
                // e * conj(x) = (er*xr + ei*xi) + j*(ei*xr - er*xi)
                const float gsr = eShadRe[k] * xrk + eShadIm[k] * xik;
                const float gsi = eShadIm[k] * xrk - eShadRe[k] * xik;
                wsr[k] = clampf(wsr[k] * kLeak + ss * gsr, -32.0f, 32.0f);
                wsi[k] = clampf(wsi[k] * kLeak + ss * gsi, -32.0f, 32.0f);

                if (adaptMain) {
                    const float sm = stepMain[k];
                    const float gmr = eMainRe[k] * xrk + eMainIm[k] * xik;
                    const float gmi = eMainIm[k] * xrk - eMainRe[k] * xik;
                    wmr[k] = clampf(wmr[k] * kLeak + sm * gmr, -32.0f, 32.0f);
                    wmi[k] = clampf(wmi[k] * kLeak + sm * gmi, -32.0f, 32.0f);
                }
            }
        }

        // Constrain 24 partitions per hop (full 48-partition overlap-save projection every 2 hops = 5.3 ms)
        for (int s = 0; s < 24; ++s) {
            const int p = (mConstrainCursor + s) % kPartitions;
            constrainPartition(mWShadRe[p], mWShadIm[p]);
            if (adaptMain) {
                constrainPartition(mWMainRe[p], mWMainIm[p]);
            }
        }
        mConstrainCursor = (mConstrainCursor + 24) % kPartitions;

        // Dual-filter copy logic (handles room changes & prevents double-talk divergence)
        const bool shadowSafeImprove = !mDoubleTalkActive &&
            eShadEng < 0.85f * eMainEng &&
            eShadEng < 0.88f * (micEng + 1e-9f);
        const bool shadowEchoPathChange =
            eShadEng < 0.40f * eMainEng &&
            eShadEng < 0.35f * (micEng + 1e-9f);
        if (shadowSafeImprove || shadowEchoPathChange) {
            ++mShadowBeatStreak;
        } else {
            mShadowBeatStreak = 0;
        }

        if (mShadowBeatStreak >= 2) {
            std::memcpy(mWMainRe, mWShadRe, sizeof(mWMainRe));
            std::memcpy(mWMainIm, mWShadIm, sizeof(mWMainIm));
            std::memcpy(eMain, eShad, sizeof(eMain));
            mShadowBeatStreak = 0;
            mConverged = true;
            if (shadowEchoPathChange) {
                mDtHangover = 0;
                mDoubleTalkActive = false;
            }
        } else if (eShadEng > 1.6f * (eMainEng + 1e-7f) && !mDoubleTalkActive) {
            std::memcpy(mWShadRe, mWMainRe, sizeof(mWShadRe));
            std::memcpy(mWShadIm, mWMainIm, sizeof(mWShadIm));
        }
    }

    const float finalErrEng = simd::dotProduct(eMain, eMain, kHopSize);

    // Gentle double-talk-safe residual echo suppressor
    float targetResGain = 1.0f;
    if (farActive && !mDoubleTalkActive && mConverged && finalErrEng < 0.08f * (micEng + 1e-9f)) {
        const float ratio = clampf(std::sqrt(finalErrEng / (yMainEng + 1e-8f)), 0.0f, 1.0f);
        targetResGain = clampf(0.28f + 0.55f * ratio, 0.25f, 0.90f);
    }
    const float resAlpha = mDoubleTalkActive ? 0.90f : ((targetResGain > mResGain) ? 0.65f : 0.20f);
    mResGain += resAlpha * (targetResGain - mResGain);

    for (int i = 0; i < kHopSize; ++i) {
        const float cleaned = eMain[i] * mResGain;
        mOutFifo[i] = std::isfinite(cleaned) ? clampf(cleaned, -1.0f, 1.0f) : 0.0f;
    }

    const float postErrEng = simd::dotProduct(mOutFifo, mOutFifo, kHopSize);
    if (farActive && !mDoubleTalkActive && micEng > 2e-6f) {
        mSmoothMicEng += 0.12 * (static_cast<double>(micEng) - mSmoothMicEng);
        mSmoothErrEng += 0.12 * (static_cast<double>(postErrEng) - mSmoothErrEng);
        const double ratio = (mSmoothMicEng + 1e-9) / (mSmoothErrEng + 1e-9);
        mErleDb = clampf(static_cast<float>(10.0 * std::log10(std::max(1.0, ratio))), 0.0f, 45.0f);
    }
}

void TableTalkAec::processBlock(
    const float* farEndMono,
    const float* nearMicMono,
    float* outCleanedMono,
    int32_t frameCount,
    int32_t sampleRate,
    bool enabled
) {
    if (!nearMicMono || !outCleanedMono || frameCount <= 0) return;
    simd::enableFlushToZero();

    if (!enabled || !farEndMono) {
        if (mWasEnabled) {
            reset();
            mWasEnabled = false;
        }
        std::memcpy(outCleanedMono, nearMicMono, static_cast<size_t>(frameCount) * sizeof(float));
        return;
    }

    if (!mWasEnabled) {
        configure(sampleRate);
        mWasEnabled = true;
    } else if (std::max(8000, sampleRate) != mConfiguredRate) {
        configure(sampleRate);
    }

    for (int32_t i = 0; i < frameCount; ++i) {
        const float far = std::isfinite(farEndMono[i]) ? farEndMono[i] : 0.0f;
        const float mic = std::isfinite(nearMicMono[i]) ? nearMicMono[i] : 0.0f;

        outCleanedMono[i] = mOutFifo[mBlockPos];
        mFarAccum[mBlockPos] = far;
        mMicAccum[mBlockPos] = mic;
        ++mBlockPos;

        if (mBlockPos >= kHopSize) {
            processHop();
            mBlockPos = 0;
        }
    }
}

} // namespace tabletalk
