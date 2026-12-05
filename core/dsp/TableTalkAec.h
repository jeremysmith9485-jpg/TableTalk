#pragma once

#include <cstdint>

namespace tabletalk {

/**
 * Zero-allocation Partitioned Block Frequency-Domain Adaptive Filter (PBFDAF)
 * acoustic echo canceller for tabletop speakerphone calls:
 * - 256-pt FFT / 128-sample hop (2.67 ms @ 48 kHz), 48 partitions = 128 ms echo tail.
 * - Dual Main + Shadow adaptive filters with double-talk detection (DTD) and safe
 *   gentle residual echo suppression that never chops simultaneous near-end speech.
 * - Uses fixed pre-allocated buffers (safe on real-time audio threads with zero heap allocs).
 */
class TableTalkAec {
public:
    static constexpr int kFftSize = 256;
    static constexpr int kHopSize = 128;
    static constexpr int kBins = kFftSize / 2 + 1;
    static constexpr int kPartitions = 48;

    TableTalkAec();

    void reset();
    void configure(int32_t sampleRate);

    void processBlock(
        const float* farEndMono,
        const float* nearMicMono,
        float* outCleanedMono,
        int32_t frameCount,
        int32_t sampleRate,
        bool enabled
    );

    float getErleDb() const { return mErleDb; }
    bool isDoubleTalk() const { return mDoubleTalkActive; }

private:
    void initTables();
    void processHop();
    void fftInPlace(bool inverse);
    void fftReal(const float* timeIn, float* outRe, float* outIm);
    void ifftReal(const float* inRe, const float* inIm, float* outTime);
    void constrainPartition(float* wRe, float* wIm);

    int32_t mConfiguredRate = 48000;
    bool mTablesReady = false;
    bool mWasEnabled = false;

    float mCosTable[kFftSize / 2]{};
    float mSinTable[kFftSize / 2]{};
    int32_t mBitRev[kFftSize]{};

    float mFarPrev[kHopSize]{};
    float mFarAccum[kHopSize]{};
    float mMicAccum[kHopSize]{};
    float mOutFifo[kHopSize]{};
    int32_t mBlockPos = 0;

    int32_t mHead = 0;
    int32_t mConstrainCursor = 0;
    int32_t mShadowBeatStreak = 0;
    int32_t mDtHangover = 0;
    int32_t mWarmupHops = 0;
    bool mConverged = false;
    bool mDoubleTalkActive = false;

    float mResGain = 1.0f;
    double mSmoothMicEng = 1e-8;
    double mSmoothErrEng = 1e-8;
    float mErleDb = 0.0f;

    float mXRe[kPartitions][kBins]{};
    float mXIm[kPartitions][kBins]{};
    float mWMainRe[kPartitions][kBins]{};
    float mWMainIm[kPartitions][kBins]{};
    float mWShadRe[kPartitions][kBins]{};
    float mWShadIm[kPartitions][kBins]{};
    float mBinPower[kBins]{};

    float mFftRe[kFftSize]{};
    float mFftIm[kFftSize]{};
};

} // namespace tabletalk
