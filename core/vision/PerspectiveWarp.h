#pragma once

#include <cstdint>
#include <vector>

namespace tabletalk::vision {

struct Point2f {
    float x = 0.0f;
    float y = 0.0f;
};

enum class DocumentEnhanceMode : int32_t {
    Original = 0,
    CleanPaper = 1,
    HighContrastBw = 2,
};

/**
 * Solves an 8-DOF planar projective homography `H` (`dst ~ H * src`) from 4 point
 * correspondences using Hartley isotropic normalization and partial-pivoting Gaussian
 * elimination, writing row-major normalized coefficients (`outH9[8] == 1.0f`).
 */
bool solveHomography8Dof(const Point2f src[4], const Point2f dst[4], float outH9[9]);

/**
 * Computes inverse rectification matrix `dstToSrc` mapping target rectangle pixels
 * `[0..dstWidth-1] x [0..dstHeight-1]` (rotated clockwise by `quarterTurns * 90 deg`)
 * back into source image pixel coordinates `srcPx[0..3]`.
 */
bool computeRectificationMatrix(
    const Point2f srcPx[4],
    int32_t dstWidth,
    int32_t dstHeight,
    int32_t quarterTurns,
    float outDstToSrc9[9]
);

/**
 * Zero-allocation direct scanline perspective warp with Q8 fixed-point bilinear filtering.
 * Out-of-bounds pixels are filled with opaque black `(0, 0, 0, 255)`.
 */
void warpRgbaDirect(
    const uint8_t* srcRgba,
    int32_t srcW,
    int32_t srcH,
    int32_t srcStrideBytes,
    uint8_t* dstRgba,
    int32_t dstW,
    int32_t dstH,
    int32_t dstStrideBytes,
    const float dstToSrc[9]
);

/**
 * Adaptive O(W*H) integral-image local illumination normalization & contrast enhancement
 * for scanned character sheets and tabletop documents.
 */
void applyDocumentEnhanceRgba(
    uint8_t* rgba,
    int32_t width,
    int32_t height,
    int32_t strideBytes,
    DocumentEnhanceMode mode
);

/**
 * Reusable cached-LUT CPU perspective warper for high-throughput 720p/1080p video frames.
 */
class PerspectiveWarper {
public:
    bool prepareLut(
        int32_t srcW,
        int32_t srcH,
        int32_t srcStrideBytes,
        int32_t dstW,
        int32_t dstH,
        const float dstToSrc[9]
    );

    void warpRgba(
        const uint8_t* srcRgba,
        uint8_t* dstRgba,
        int32_t dstStrideBytes
    ) const;

    int32_t dstWidth() const { return mDstW; }
    int32_t dstHeight() const { return mDstH; }

private:
    struct LutEntry {
        uint32_t srcOffset;
        uint8_t fx;
        uint8_t fy;
        uint8_t mode; // 0 = OOB black, 1 = fast 2x2 interior, 2 = clamped edge
        uint8_t reserved;
    };

    int32_t mSrcW = 0;
    int32_t mSrcH = 0;
    int32_t mSrcStrideBytes = 0;
    int32_t mDstW = 0;
    int32_t mDstH = 0;
    std::vector<LutEntry> mLut;
};

} // namespace tabletalk::vision
