#include "PerspectiveWarp.h"

#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <vector>

using namespace tabletalk::vision;

namespace {

int assertTrue(bool cond, const char* msg) {
    if (!cond) {
        std::fprintf(stderr, "FAIL: %s\n", msg);
        return 1;
    }
    return 0;
}

inline void projectPoint(const float h[9], float x, float y, float& outX, float& outY) {
    const double w = h[6] * x + h[7] * y + h[8];
    outX = static_cast<float>((h[0] * x + h[1] * y + h[2]) / w);
    outY = static_cast<float>((h[3] * x + h[4] * y + h[5]) / w);
}

int testTiltedTrapezoidRectificationAccuracy() {
    const int32_t outW = 1280;
    const int32_t outH = 720;
    const Point2f tiltedSrc[4] = {
        {280.0f, 95.0f},
        {995.0f, 130.0f},
        {1165.0f, 655.0f},
        {135.0f, 620.0f},
    };
    const Point2f dstRect[4] = {
        {0.0f, 0.0f},
        {static_cast<float>(outW - 1), 0.0f},
        {static_cast<float>(outW - 1), static_cast<float>(outH - 1)},
        {0.0f, static_cast<float>(outH - 1)},
    };

    float hForward[9]{};
    float hInv[9]{};
    if (assertTrue(solveHomography8Dof(tiltedSrc, dstRect, hForward), "solveHomography8Dof forward")) return 1;
    if (assertTrue(computeRectificationMatrix(tiltedSrc, outW, outH, 0, hInv), "computeRectificationMatrix")) return 1;

    // Verify 9x9 interior grid reprojection RMSE < 0.5 px.
    double sqSum = 0.0;
    int count = 0;
    for (int gy = 1; gy <= 9; ++gy) {
        for (int gx = 1; gx <= 9; ++gx) {
            const float rx = gx * (outW / 10.0f);
            const float ry = gy * (outH / 10.0f);
            float sx = 0.0f, sy = 0.0f;
            projectPoint(hInv, rx, ry, sx, sy);
            float bx = 0.0f, by = 0.0f;
            projectPoint(hForward, sx, sy, bx, by);
            const double dx = bx - rx;
            const double dy = by - ry;
            sqSum += dx * dx + dy * dy;
            ++count;
        }
    }
    const double rmse = std::sqrt(sqSum / count);
    std::printf("vision_test: rectification_rmse=%.6f px\n", rmse);
    if (assertTrue(rmse < 0.5, "Rectification RMSE must be < 0.5 px")) return 1;

    // Render known tilted checkerboard pattern into 1280x720 source image and warp back.
    const int32_t srcW = 1280;
    const int32_t srcH = 720;
    std::vector<uint8_t> srcImg(static_cast<size_t>(srcW) * srcH * 4, 255u);
    std::vector<uint8_t> dstImg(static_cast<size_t>(outW) * outH * 4, 0u);
    for (int32_t y = 0; y < srcH; ++y) {
        for (int32_t x = 0; x < srcW; ++x) {
            float u = 0.0f, v = 0.0f;
            projectPoint(hForward, static_cast<float>(x), static_cast<float>(y), u, v);
            const bool inside = (u >= 0.0f && u < outW && v >= 0.0f && v < outH);
            const int cell = inside ? (((static_cast<int>(u) / 80) + (static_cast<int>(v) / 80)) & 1) : 0;
            const uint8_t c = inside ? (cell ? 235 : 25) : 120;
            uint8_t* p = srcImg.data() + (static_cast<size_t>(y) * srcW + x) * 4;
            p[0] = c;
            p[1] = c;
            p[2] = c;
            p[3] = 255;
        }
    }

    warpRgbaDirect(srcImg.data(), srcW, srcH, srcW * 4, dstImg.data(), outW, outH, outW * 4, hInv);

    // Sample centers of every 80x80 grid square away from edges and check expected parity.
    int mismatches = 0;
    for (int cy = 0; cy < outH / 80; ++cy) {
        for (int cx = 0; cx < outW / 80; ++cx) {
            const int px = cx * 80 + 40;
            const int py = cy * 80 + 40;
            const uint8_t luma = dstImg[(static_cast<size_t>(py) * outW + px) * 4];
            const bool expectLight = ((cx + cy) & 1) == 1;
            if ((expectLight && luma < 180) || (!expectLight && luma > 75)) {
                ++mismatches;
            }
        }
    }
    if (assertTrue(mismatches == 0, "All rectified checkerboard tile centers must match parity")) return 1;
    return 0;
}

int test720pLutWarpBenchmarkAndParity() {
    const int32_t srcW = 1280;
    const int32_t srcH = 720;
    const int32_t dstW = 1280;
    const int32_t dstH = 720;
    const Point2f srcQuad[4] = {
        {190.0f, 80.0f},
        {1090.0f, 105.0f},
        {1210.0f, 660.0f},
        {90.0f, 635.0f},
    };
    float dstToSrc[9]{};
    if (assertTrue(computeRectificationMatrix(srcQuad, dstW, dstH, 0, dstToSrc), "prepare dstToSrc")) return 1;

    std::vector<uint8_t> src(static_cast<size_t>(srcW) * srcH * 4);
    for (size_t i = 0; i < src.size(); i += 4) {
        src[i + 0] = static_cast<uint8_t>((i * 3) & 255);
        src[i + 1] = static_cast<uint8_t>((i * 5) & 255);
        src[i + 2] = static_cast<uint8_t>((i * 7) & 255);
        src[i + 3] = 255;
    }

    std::vector<uint8_t> dstDirect(static_cast<size_t>(dstW) * dstH * 4);
    std::vector<uint8_t> dstLut(static_cast<size_t>(dstW) * dstH * 4);

    PerspectiveWarper warper;
    if (assertTrue(warper.prepareLut(srcW, srcH, srcW * 4, dstW, dstH, dstToSrc), "prepareLut")) return 1;

    warpRgbaDirect(src.data(), srcW, srcH, srcW * 4, dstDirect.data(), dstW, dstH, dstW * 4, dstToSrc);
    warper.warpRgba(src.data(), dstLut.data(), dstW * 4);

    int maxDiff = 0;
    for (size_t i = 0; i < dstDirect.size(); ++i) {
        const int diff = std::abs(static_cast<int>(dstDirect[i]) - static_cast<int>(dstLut[i]));
        if (diff > maxDiff) maxDiff = diff;
    }
    if (assertTrue(maxDiff <= 3, "LUT warp must closely match direct bilinear warp")) return 1;

    // Warm caches briefly before measuring 12 frames average time for cached LUT warp.
    for (int warm = 0; warm < 2; ++warm) {
        warper.warpRgba(src.data(), dstLut.data(), dstW * 4);
    }
    const auto t0 = std::chrono::steady_clock::now();
    for (int iter = 0; iter < 12; ++iter) {
        warper.warpRgba(src.data(), dstLut.data(), dstW * 4);
    }
    const auto t1 = std::chrono::steady_clock::now();
    const double avgMs =
        std::chrono::duration_cast<std::chrono::microseconds>(t1 - t0).count() / (12.0 * 1000.0);

    std::printf("vision_test: warp_1280x720_lut_avg_ms=%.3f\n", avgMs);
    if (assertTrue(avgMs < 15.0, "1280x720 CPU LUT warp must complete within 15 ms CI budget")) return 1;
    return 0;
}

int testDocumentEnhanceShadowRemoval() {
    const int32_t w = 640;
    const int32_t h = 480;
    std::vector<uint8_t> img(static_cast<size_t>(w) * h * 4, 255u);
    for (int32_t y = 0; y < h; ++y) {
        for (int32_t x = 0; x < w; ++x) {
            // Left-to-right uneven shadow gradient from 85 to 220 across paper.
            const float bg = 85.0f + (135.0f * static_cast<float>(x)) / static_cast<float>(w - 1);
            const bool isInk = ((x % 60) < 3) || ((y % 60) < 3);
            const uint8_t val = static_cast<uint8_t>(isInk ? bg * 0.25f : bg);
            uint8_t* p = img.data() + (static_cast<size_t>(y) * w + x) * 4;
            p[0] = val;
            p[1] = static_cast<uint8_t>(std::max(0, static_cast<int>(val) - 8));
            p[2] = static_cast<uint8_t>(std::max(0, static_cast<int>(val) - 16));
            p[3] = 255;
        }
    }

    std::vector<uint8_t> clean = img;
    applyDocumentEnhanceRgba(clean.data(), w, h, w * 4, DocumentEnhanceMode::CleanPaper);
    const int leftPaper = clean[(200 * w + 40) * 4];
    const int rightPaper = clean[(200 * w + 580) * 4];
    const int leftInk = clean[(200 * w + 61) * 4];
    std::printf("vision_test: clean_paper left=%d right=%d ink=%d\n", leftPaper, rightPaper, leftInk);
    if (assertTrue(leftPaper > 220 && rightPaper > 220, "CleanPaper lifts shadowed & lit paper")) return 1;
    if (assertTrue(std::abs(leftPaper - rightPaper) < 20, "CleanPaper normalizes shadow gradient")) return 1;
    if (assertTrue(leftPaper - leftInk > 110, "CleanPaper preserves dark printed ink contrast")) return 1;

    std::vector<uint8_t> bw = img;
    applyDocumentEnhanceRgba(bw.data(), w, h, w * 4, DocumentEnhanceMode::HighContrastBw);
    const int bwPaper = bw[(200 * w + 40) * 4];
    const int bwInk = bw[(200 * w + 61) * 4];
    std::printf("vision_test: high_contrast_bw paper=%d ink=%d\n", bwPaper, bwInk);
    if (assertTrue(bwPaper >= 245 && bwInk <= 32, "HighContrastBw crisp white paper & black ink")) return 1;
    return 0;
}

int testQuarterTurnRotationsAndDegenerateQuadGuard() {
    const int32_t outW = 1000;
    const int32_t outH = 600;
    const Point2f tiltedSrc[4] = {
        {160.0f, 80.0f},
        {980.0f, 110.0f},
        {1110.0f, 640.0f},
        {90.0f, 590.0f},
    };
    const Point2f dstCorners[4] = {
        {0.0f, 0.0f},
        {static_cast<float>(outW - 1), 0.0f},
        {static_cast<float>(outW - 1), static_cast<float>(outH - 1)},
        {0.0f, static_cast<float>(outH - 1)},
    };

    for (int32_t q = 1; q <= 3; ++q) {
        float hInv[9]{};
        if (assertTrue(computeRectificationMatrix(tiltedSrc, outW, outH, q, hInv),
                       "computeRectificationMatrix for quarter turn")) {
            return 1;
        }
        for (int i = 0; i < 4; ++i) {
            float sx = 0.0f, sy = 0.0f;
            projectPoint(hInv, dstCorners[i].x, dstCorners[i].y, sx, sy);
            const Point2f expected = tiltedSrc[(i + 4 - q) & 3];
            const double err = std::hypot(sx - expected.x, sy - expected.y);
            if (assertTrue(err < 0.5, "Rotated corner reprojection must match expected source corner within 0.5 px")) {
                return 1;
            }
        }
    }

    const Point2f collinear[4] = {
        {10.0f, 10.0f},
        {20.0f, 20.0f},
        {30.0f, 30.0f},
        {40.0f, 40.0f},
    };
    float badH[9]{};
    if (assertTrue(!solveHomography8Dof(collinear, dstCorners, badH), "Collinear quad must fail solveHomography8Dof cleanly")) {
        return 1;
    }
    if (assertTrue(!computeRectificationMatrix(collinear, outW, outH, 0, badH), "Collinear quad must fail computeRectificationMatrix cleanly")) {
        return 1;
    }
    return 0;
}

} // namespace

int main() {
    int fail = 0;
    fail |= testTiltedTrapezoidRectificationAccuracy();
    fail |= test720pLutWarpBenchmarkAndParity();
    fail |= testDocumentEnhanceShadowRemoval();
    fail |= testQuarterTurnRotationsAndDegenerateQuadGuard();
    if (fail == 0) {
        std::printf("ALL VISION CORE TESTS PASSED\n");
    }
    return fail;
}
