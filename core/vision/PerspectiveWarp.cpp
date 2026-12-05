#include "PerspectiveWarp.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstring>

namespace tabletalk::vision {
namespace {

bool invert3x3(const std::array<double, 9>& m, std::array<double, 9>& out) {
    const double a00 = m[0], a01 = m[1], a02 = m[2];
    const double a10 = m[3], a11 = m[4], a12 = m[5];
    const double a20 = m[6], a21 = m[7], a22 = m[8];

    const double c00 = a11 * a22 - a12 * a21;
    const double c01 = -(a10 * a22 - a12 * a20);
    const double c02 = a10 * a21 - a11 * a20;
    const double c10 = -(a01 * a22 - a02 * a21);
    const double c11 = a00 * a22 - a02 * a20;
    const double c12 = -(a00 * a21 - a01 * a20);
    const double c20 = a01 * a12 - a02 * a11;
    const double c21 = -(a00 * a12 - a02 * a10);
    const double c22 = a00 * a11 - a01 * a10;

    const double det = a00 * c00 + a01 * c01 + a02 * c02;
    if (!std::isfinite(det) || std::abs(det) < 1e-12) {
        return false;
    }

    const double invDet = 1.0 / det;
    out = {
        c00 * invDet, c10 * invDet, c20 * invDet,
        c01 * invDet, c11 * invDet, c21 * invDet,
        c02 * invDet, c12 * invDet, c22 * invDet,
    };
    return true;
}

std::array<double, 9> multiply3x3(const std::array<double, 9>& a, const std::array<double, 9>& b) {
    std::array<double, 9> out{};
    for (int r = 0; r < 3; ++r) {
        const int r3 = r * 3;
        for (int c = 0; c < 3; ++c) {
            out[r3 + c] =
                a[r3 + 0] * b[0 + c] +
                a[r3 + 1] * b[3 + c] +
                a[r3 + 2] * b[6 + c];
        }
    }
    return out;
}

bool normalizePoints4(
    const Point2f pts[4],
    double outNorm[4][2],
    std::array<double, 9>& outT
) {
    double cx = 0.0;
    double cy = 0.0;
    for (int i = 0; i < 4; ++i) {
        cx += pts[i].x;
        cy += pts[i].y;
    }
    cx *= 0.25;
    cy *= 0.25;

    double meanDist = 0.0;
    for (int i = 0; i < 4; ++i) {
        meanDist += std::hypot(static_cast<double>(pts[i].x) - cx, static_cast<double>(pts[i].y) - cy);
    }
    meanDist *= 0.25;
    if (!std::isfinite(meanDist) || meanDist < 1e-9) {
        return false;
    }

    const double scale = 1.4142135623730950488 / meanDist;
    for (int i = 0; i < 4; ++i) {
        outNorm[i][0] = (static_cast<double>(pts[i].x) - cx) * scale;
        outNorm[i][1] = (static_cast<double>(pts[i].y) - cy) * scale;
    }
    outT = {
        scale, 0.0, -scale * cx,
        0.0, scale, -scale * cy,
        0.0, 0.0, 1.0,
    };
    return true;
}

bool solveLinearSystem8x8(double m[8][9], double outH[8]) {
    for (int col = 0; col < 8; ++col) {
        int pivotRow = col;
        double maxVal = std::abs(m[col][col]);
        for (int r = col + 1; r < 8; ++r) {
            const double v = std::abs(m[r][col]);
            if (v > maxVal) {
                maxVal = v;
                pivotRow = r;
            }
        }
        if (maxVal < 1e-12) {
            return false;
        }
        if (pivotRow != col) {
            for (int c = 0; c <= 8; ++c) {
                std::swap(m[col][c], m[pivotRow][c]);
            }
        }

        const double diag = m[col][col];
        for (int c = col; c <= 8; ++c) {
            m[col][c] /= diag;
        }
        for (int r = 0; r < 8; ++r) {
            if (r == col) continue;
            const double factor = m[r][col];
            if (std::abs(factor) < 1e-18) continue;
            for (int c = col; c <= 8; ++c) {
                m[r][c] -= factor * m[col][c];
            }
        }
    }
    for (int r = 0; r < 8; ++r) {
        outH[r] = m[r][8];
    }
    return true;
}

inline uint8_t clampU8(int32_t v) {
    return static_cast<uint8_t>(std::max(0, std::min(255, v)));
}

inline void sampleBilinearClamped(
    const uint8_t* srcBase,
    int32_t srcW,
    int32_t srcH,
    int32_t srcStrideBytes,
    float sx,
    float sy,
    uint8_t* dstPixel
) {
    const float clampedX = std::max(0.0f, std::min(static_cast<float>(srcW - 1), sx));
    const float clampedY = std::max(0.0f, std::min(static_cast<float>(srcH - 1), sy));
    const int32_t ix0 = static_cast<int32_t>(clampedX);
    const int32_t iy0 = static_cast<int32_t>(clampedY);
    const int32_t ix1 = std::min(ix0 + 1, srcW - 1);
    const int32_t iy1 = std::min(iy0 + 1, srcH - 1);

    const uint32_t fx = static_cast<uint32_t>((clampedX - static_cast<float>(ix0)) * 256.0f + 0.5f);
    const uint32_t fy = static_cast<uint32_t>((clampedY - static_cast<float>(iy0)) * 256.0f + 0.5f);
    const uint32_t wx0 = 256u - std::min(fx, 256u);
    const uint32_t wy0 = 256u - std::min(fy, 256u);
    const uint32_t wx1 = std::min(fx, 256u);
    const uint32_t wy1 = std::min(fy, 256u);

    const uint32_t w00 = wx0 * wy0;
    const uint32_t w10 = wx1 * wy0;
    const uint32_t w01 = wx0 * wy1;
    const uint32_t w11 = wx1 * wy1;

    const uint8_t* r0 = srcBase + iy0 * srcStrideBytes;
    const uint8_t* r1 = srcBase + iy1 * srcStrideBytes;
    const uint8_t* p00 = r0 + ix0 * 4;
    const uint8_t* p10 = r0 + ix1 * 4;
    const uint8_t* p01 = r1 + ix0 * 4;
    const uint8_t* p11 = r1 + ix1 * 4;

    dstPixel[0] = static_cast<uint8_t>((p00[0] * w00 + p10[0] * w10 + p01[0] * w01 + p11[0] * w11 + 32768u) >> 16);
    dstPixel[1] = static_cast<uint8_t>((p00[1] * w00 + p10[1] * w10 + p01[1] * w01 + p11[1] * w11 + 32768u) >> 16);
    dstPixel[2] = static_cast<uint8_t>((p00[2] * w00 + p10[2] * w10 + p01[2] * w01 + p11[2] * w11 + 32768u) >> 16);
    dstPixel[3] = static_cast<uint8_t>((p00[3] * w00 + p10[3] * w10 + p01[3] * w01 + p11[3] * w11 + 32768u) >> 16);
}

} // namespace

bool solveHomography8Dof(const Point2f src[4], const Point2f dst[4], float outH9[9]) {
    if (!src || !dst || !outH9) return false;

    double srcNorm[4][2]{};
    double dstNorm[4][2]{};
    std::array<double, 9> tSrc{};
    std::array<double, 9> tDst{};
    if (!normalizePoints4(src, srcNorm, tSrc) || !normalizePoints4(dst, dstNorm, tDst)) {
        return false;
    }

    double a[8][9]{};
    for (int i = 0; i < 4; ++i) {
        const double x = srcNorm[i][0];
        const double y = srcNorm[i][1];
        const double u = dstNorm[i][0];
        const double v = dstNorm[i][1];

        const int r0 = i * 2;
        a[r0][0] = x;
        a[r0][1] = y;
        a[r0][2] = 1.0;
        a[r0][6] = -u * x;
        a[r0][7] = -u * y;
        a[r0][8] = u;

        const int r1 = r0 + 1;
        a[r1][3] = x;
        a[r1][4] = y;
        a[r1][5] = 1.0;
        a[r1][6] = -v * x;
        a[r1][7] = -v * y;
        a[r1][8] = v;
    }

    double hVec[8]{};
    if (!solveLinearSystem8x8(a, hVec)) {
        return false;
    }

    const std::array<double, 9> hNorm = {
        hVec[0], hVec[1], hVec[2],
        hVec[3], hVec[4], hVec[5],
        hVec[6], hVec[7], 1.0,
    };
    std::array<double, 9> tDstInv{};
    if (!invert3x3(tDst, tDstInv)) {
        return false;
    }
    std::array<double, 9> h = multiply3x3(multiply3x3(tDstInv, hNorm), tSrc);
    const double norm = h[8];
    if (!std::isfinite(norm) || std::abs(norm) < 1e-12) {
        return false;
    }
    for (int i = 0; i < 9; ++i) {
        outH9[i] = static_cast<float>(h[i] / norm);
    }
    return true;
}

bool computeRectificationMatrix(
    const Point2f srcPx[4],
    int32_t dstWidth,
    int32_t dstHeight,
    int32_t quarterTurns,
    float outDstToSrc9[9]
) {
    if (!srcPx || !outDstToSrc9 || dstWidth < 2 || dstHeight < 2) return false;
    const Point2f base[4] = {
        {0.0f, 0.0f},
        {static_cast<float>(dstWidth - 1), 0.0f},
        {static_cast<float>(dstWidth - 1), static_cast<float>(dstHeight - 1)},
        {0.0f, static_cast<float>(dstHeight - 1)},
    };
    const int steps = ((quarterTurns % 4) + 4) % 4;
    Point2f rotatedDst[4]{};
    for (int i = 0; i < 4; ++i) {
        rotatedDst[i] = base[(i + steps) % 4];
    }
    return solveHomography8Dof(rotatedDst, srcPx, outDstToSrc9);
}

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
) {
    if (!srcRgba || !dstRgba || !dstToSrc || srcW < 2 || srcH < 2 || dstW <= 0 || dstH <= 0) {
        return;
    }

    const double h0 = dstToSrc[0], h1 = dstToSrc[1], h2 = dstToSrc[2];
    const double h3 = dstToSrc[3], h4 = dstToSrc[4], h5 = dstToSrc[5];
    const double h6 = dstToSrc[6], h7 = dstToSrc[7], h8 = dstToSrc[8];
    const float maxX = static_cast<float>(srcW - 1);
    const float maxY = static_cast<float>(srcH - 1);

    for (int32_t y = 0; y < dstH; ++y) {
        uint8_t* dstRow = dstRgba + y * dstStrideBytes;
        double u = h1 * y + h2;
        double v = h4 * y + h5;
        double w = h7 * y + h8;
        for (int32_t x = 0; x < dstW; ++x) {
            uint8_t* outPx = dstRow + x * 4;
            if (std::abs(w) > 1e-8) {
                const float invW = 1.0f / static_cast<float>(w);
                const float sx = static_cast<float>(u) * invW;
                const float sy = static_cast<float>(v) * invW;
                if (sx >= 0.0f && sx <= maxX && sy >= 0.0f && sy <= maxY) {
                    sampleBilinearClamped(srcRgba, srcW, srcH, srcStrideBytes, sx, sy, outPx);
                } else {
                    outPx[0] = 0;
                    outPx[1] = 0;
                    outPx[2] = 0;
                    outPx[3] = 255;
                }
            } else {
                outPx[0] = 0;
                outPx[1] = 0;
                outPx[2] = 0;
                outPx[3] = 255;
            }
            u += h0;
            v += h3;
            w += h6;
        }
    }
}

bool PerspectiveWarper::prepareLut(
    int32_t srcW,
    int32_t srcH,
    int32_t srcStrideBytes,
    int32_t dstW,
    int32_t dstH,
    const float dstToSrc[9]
) {
    if (!dstToSrc || srcW < 2 || srcH < 2 || srcStrideBytes < srcW * 4 || dstW <= 0 || dstH <= 0) {
        return false;
    }

    mSrcW = srcW;
    mSrcH = srcH;
    mSrcStrideBytes = srcStrideBytes;
    mDstW = dstW;
    mDstH = dstH;
    mLut.resize(static_cast<size_t>(dstW) * static_cast<size_t>(dstH));

    const double h0 = dstToSrc[0], h1 = dstToSrc[1], h2 = dstToSrc[2];
    const double h3 = dstToSrc[3], h4 = dstToSrc[4], h5 = dstToSrc[5];
    const double h6 = dstToSrc[6], h7 = dstToSrc[7], h8 = dstToSrc[8];
    const float maxX = static_cast<float>(srcW - 1);
    const float maxY = static_cast<float>(srcH - 1);

    for (int32_t y = 0; y < dstH; ++y) {
        double u = h1 * y + h2;
        double v = h4 * y + h5;
        double w = h7 * y + h8;
        LutEntry* rowLut = mLut.data() + static_cast<size_t>(y) * static_cast<size_t>(dstW);

        for (int32_t x = 0; x < dstW; ++x) {
            LutEntry entry{};
            if (std::abs(w) > 1e-8) {
                const float invW = 1.0f / static_cast<float>(w);
                const float sx = static_cast<float>(u) * invW;
                const float sy = static_cast<float>(v) * invW;
                if (sx >= 0.0f && sx <= maxX && sy >= 0.0f && sy <= maxY) {
                    int32_t ix = static_cast<int32_t>(sx);
                    int32_t iy = static_cast<int32_t>(sy);
                    int32_t fxInt = static_cast<int32_t>((sx - static_cast<float>(ix)) * 256.0f + 0.5f);
                    int32_t fyInt = static_cast<int32_t>((sy - static_cast<float>(iy)) * 256.0f + 0.5f);

                    if (ix >= srcW - 1) {
                        ix = srcW - 2;
                        fxInt = 255;
                    }
                    if (iy >= srcH - 1) {
                        iy = srcH - 2;
                        fyInt = 255;
                    }
                    entry.srcOffset = static_cast<uint32_t>(iy * srcStrideBytes + ix * 4);
                    entry.fx = static_cast<uint8_t>(std::max(0, std::min(255, fxInt)));
                    entry.fy = static_cast<uint8_t>(std::max(0, std::min(255, fyInt)));
                    entry.mode = 1;
                }
            }
            rowLut[x] = entry;
            u += h0;
            v += h3;
            w += h6;
        }
    }
    return true;
}

void PerspectiveWarper::warpRgba(
    const uint8_t* srcRgba,
    uint8_t* dstRgba,
    int32_t dstStrideBytes
) const {
    if (!srcRgba || !dstRgba || mDstW <= 0 || mDstH <= 0 || mLut.empty()) {
        return;
    }

    const int32_t srcStride = mSrcStrideBytes;
    for (int32_t y = 0; y < mDstH; ++y) {
        const LutEntry* rowLut = mLut.data() + static_cast<size_t>(y) * static_cast<size_t>(mDstW);
        uint8_t* dstRow = dstRgba + y * dstStrideBytes;
        for (int32_t x = 0; x < mDstW; ++x) {
            const LutEntry e = rowLut[x];
            uint8_t* outPx = dstRow + x * 4;
            if (e.mode == 0) {
                outPx[0] = 0;
                outPx[1] = 0;
                outPx[2] = 0;
                outPx[3] = 255;
                continue;
            }

            const uint32_t fx = e.fx;
            const uint32_t fy = e.fy;
            const uint32_t wx0 = 256u - fx;
            const uint32_t wy0 = 256u - fy;

            const uint8_t* p00 = srcRgba + e.srcOffset;
            const uint8_t* p01 = p00 + srcStride;
            uint32_t c00 = 0;
            uint32_t c10 = 0;
            uint32_t c01 = 0;
            uint32_t c11 = 0;
            std::memcpy(&c00, p00, 4);
            std::memcpy(&c10, p00 + 4, 4);
            std::memcpy(&c01, p01, 4);
            std::memcpy(&c11, p01 + 4, 4);

            const uint32_t rb0 = (((c00 & 0x00FF00FFu) * wx0 + (c10 & 0x00FF00FFu) * fx + 0x00800080u) >> 8) & 0x00FF00FFu;
            const uint32_t ga0 = ((((c00 >> 8) & 0x00FF00FFu) * wx0 + ((c10 >> 8) & 0x00FF00FFu) * fx + 0x00800080u) >> 8) & 0x00FF00FFu;
            const uint32_t rb1 = (((c01 & 0x00FF00FFu) * wx0 + (c11 & 0x00FF00FFu) * fx + 0x00800080u) >> 8) & 0x00FF00FFu;
            const uint32_t ga1 = ((((c01 >> 8) & 0x00FF00FFu) * wx0 + ((c11 >> 8) & 0x00FF00FFu) * fx + 0x00800080u) >> 8) & 0x00FF00FFu;

            const uint32_t rb = ((rb0 * wy0 + rb1 * fy + 0x00800080u) >> 8) & 0x00FF00FFu;
            const uint32_t ga = (ga0 * wy0 + ga1 * fy + 0x00800080u) & 0xFF00FF00u;
            const uint32_t out = rb | ga;
            std::memcpy(outPx, &out, 4);
        }
    }
}

void applyDocumentEnhanceRgba(
    uint8_t* rgba,
    int32_t width,
    int32_t height,
    int32_t strideBytes,
    DocumentEnhanceMode mode
) {
    if (!rgba || width <= 0 || height <= 0 || strideBytes < width * 4 || mode == DocumentEnhanceMode::Original) {
        return;
    }

    const int32_t satStride = width + 1;
    std::vector<uint32_t> integral(static_cast<size_t>(satStride) * static_cast<size_t>(height + 1), 0u);
    std::vector<uint8_t> lum(static_cast<size_t>(width) * static_cast<size_t>(height), 0u);

    for (int32_t y = 0; y < height; ++y) {
        const uint8_t* row = rgba + y * strideBytes;
        uint8_t* lumRow = lum.data() + static_cast<size_t>(y) * static_cast<size_t>(width);
        uint32_t* intPrev = integral.data() + static_cast<size_t>(y) * static_cast<size_t>(satStride);
        uint32_t* intCur = intPrev + satStride;
        uint32_t rowSum = 0;
        for (int32_t x = 0; x < width; ++x) {
            const uint8_t* px = row + x * 4;
            const uint32_t l = (77u * px[0] + 150u * px[1] + 29u * px[2] + 128u) >> 8;
            lumRow[x] = static_cast<uint8_t>(l);
            rowSum += l;
            intCur[x + 1] = intPrev[x + 1] + rowSum;
        }
    }

    const int32_t radius = std::max(8, std::min(40, std::min(width, height) / 20));
    for (int32_t y = 0; y < height; ++y) {
        const int32_t y0 = std::max(0, y - radius);
        const int32_t y1 = std::min(height - 1, y + radius);
        const uint32_t* topRow = integral.data() + static_cast<size_t>(y0) * static_cast<size_t>(satStride);
        const uint32_t* botRow = integral.data() + static_cast<size_t>(y1 + 1) * static_cast<size_t>(satStride);
        uint8_t* row = rgba + y * strideBytes;
        const uint8_t* lumRow = lum.data() + static_cast<size_t>(y) * static_cast<size_t>(width);

        for (int32_t x = 0; x < width; ++x) {
            const int32_t x0 = std::max(0, x - radius);
            const int32_t x1 = std::min(width - 1, x + radius);
            const uint32_t area = static_cast<uint32_t>((x1 - x0 + 1) * (y1 - y0 + 1));
            const uint32_t sum = botRow[x1 + 1] - botRow[x0] - topRow[x1 + 1] + topRow[x0];
            const float bg = std::max(28.0f, static_cast<float>(sum) / static_cast<float>(area));
            uint8_t* px = row + x * 4;

            if (mode == DocumentEnhanceMode::CleanPaper) {
                const float scale = 250.0f / bg;
                for (int c = 0; c < 3; ++c) {
                    const float norm = static_cast<float>(px[c]) * scale;
                    // Gently lift near-paper tones toward crisp white while preserving dark ink.
                    const float lifted = (norm > 188.0f)
                        ? 188.0f + (norm - 188.0f) * 1.15f
                        : norm * 0.94f;
                    px[c] = clampU8(static_cast<int32_t>(std::lround(lifted)));
                }
                px[3] = 255;
            } else {
                const float ratio = static_cast<float>(lumRow[x]) / bg;
                uint8_t v = 255;
                if (ratio <= 0.74f) {
                    v = 16;
                } else if (ratio < 0.89f) {
                    const float t = (ratio - 0.74f) / 0.15f;
                    v = clampU8(static_cast<int32_t>(std::lround(16.0f + t * 239.0f)));
                }
                px[0] = v;
                px[1] = v;
                px[2] = v;
                px[3] = 255;
            }
        }
    }
}

} // namespace tabletalk::vision
