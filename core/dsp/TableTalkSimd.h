#pragma once

#include <algorithm>
#include <cstdint>

#if defined(__AVX2__) || defined(__x86_64__) || defined(_M_X64) || defined(__i386__) || defined(_M_IX86)
#if defined(_MSC_VER)
#include <intrin.h>
#endif
#include <immintrin.h>
#endif

#if defined(__aarch64__)
#include <arm_neon.h>
#endif

namespace tabletalk::simd {

/**
 * Enables hardware flush-to-zero (FTZ) and denormals-are-zero (DAZ) on x86/x64
 * and AArch64 so quiet audio IIR tails never incur subnormal CPU stalls.
 */
inline void enableFlushToZero() {
#if defined(__x86_64__) || defined(_M_X64) || defined(__i386__) || defined(_M_IX86)
    _MM_SET_FLUSH_ZERO_MODE(_MM_FLUSH_ZERO_ON);
    _MM_SET_DENORMALS_ZERO_MODE(_MM_DENORMALS_ZERO_ON);
#elif defined(__aarch64__) && (defined(__GNUC__) || defined(__clang__))
    uint64_t fpcr = 0;
    __asm__ __volatile__("mrs %0, fpcr" : "=r"(fpcr));
    fpcr |= (1ULL << 24); // FZ bit
    __asm__ __volatile__("msr fpcr, %0" : : "r"(fpcr));
#endif
}

/**
 * Vectorized inner product sum(a[i] * b[i]) with AVX2+FMA / AArch64 NEON / scalar paths.
 */
inline float dotProduct(const float* a, const float* b, int count) {
    float sum = 0.0f;
    int k = 0;

#if defined(__AVX2__)
    __m256 acc = _mm256_setzero_ps();
    for (; k + 8 <= count; k += 8) {
        const __m256 va = _mm256_loadu_ps(a + k);
        const __m256 vb = _mm256_loadu_ps(b + k);
#if defined(__FMA__)
        acc = _mm256_fmadd_ps(va, vb, acc);
#else
        acc = _mm256_add_ps(acc, _mm256_mul_ps(va, vb));
#endif
    }
    const __m128 hi = _mm256_extractf128_ps(acc, 1);
    const __m128 lo = _mm256_castps256_ps128(acc);
    __m128 r = _mm_add_ps(lo, hi);
    r = _mm_hadd_ps(r, r);
    r = _mm_hadd_ps(r, r);
    sum = _mm_cvtss_f32(r);
#elif defined(__aarch64__)
    float32x4_t acc = vdupq_n_f32(0.0f);
    for (; k + 4 <= count; k += 4) {
        const float32x4_t va = vld1q_f32(a + k);
        const float32x4_t vb = vld1q_f32(b + k);
        acc = vfmaq_f32(acc, va, vb);
    }
    sum = vaddvq_f32(acc);
#endif

    for (; k < count; ++k) {
        sum += a[k] * b[k];
    }
    return sum;
}

/**
 * Single-pass computation of outDot = sum(w[i] * x[i]) and outEnergy = sum(x[i]^2).
 */
inline void dotAndEnergy(
    const float* w,
    const float* x,
    int count,
    float& outDot,
    float& outEnergy
) {
    float dot = 0.0f;
    float energy = 0.0f;
    int k = 0;

#if defined(__AVX2__)
    __m256 vDot = _mm256_setzero_ps();
    __m256 vEng = _mm256_setzero_ps();
    for (; k + 8 <= count; k += 8) {
        const __m256 vw = _mm256_loadu_ps(w + k);
        const __m256 vx = _mm256_loadu_ps(x + k);
#if defined(__FMA__)
        vDot = _mm256_fmadd_ps(vw, vx, vDot);
        vEng = _mm256_fmadd_ps(vx, vx, vEng);
#else
        vDot = _mm256_add_ps(vDot, _mm256_mul_ps(vw, vx));
        vEng = _mm256_add_ps(vEng, _mm256_mul_ps(vx, vx));
#endif
    }
    auto hsum8 = [](const __m256 v) -> float {
        const __m128 hi = _mm256_extractf128_ps(v, 1);
        const __m128 lo = _mm256_castps256_ps128(v);
        __m128 r = _mm_add_ps(lo, hi);
        r = _mm_hadd_ps(r, r);
        r = _mm_hadd_ps(r, r);
        return _mm_cvtss_f32(r);
    };
    dot = hsum8(vDot);
    energy = hsum8(vEng);
#elif defined(__aarch64__)
    float32x4_t vDot = vdupq_n_f32(0.0f);
    float32x4_t vEng = vdupq_n_f32(0.0f);
    for (; k + 4 <= count; k += 4) {
        const float32x4_t vw = vld1q_f32(w + k);
        const float32x4_t vx = vld1q_f32(x + k);
        vDot = vfmaq_f32(vDot, vw, vx);
        vEng = vfmaq_f32(vEng, vx, vx);
    }
    dot = vaddvq_f32(vDot);
    energy = vaddvq_f32(vEng);
#endif

    for (; k < count; ++k) {
        const float xk = x[k];
        dot += w[k] * xk;
        energy += xk * xk;
    }
    outDot = dot;
    outEnergy = energy;
}

/**
 * Vectorized leaky NLMS coefficient update with symmetric weight clamp.
 */
inline void leakyLmsUpdate(
    float* w,
    const float* x,
    int count,
    float leak,
    float muErr,
    float clampAbs
) {
    int k = 0;

#if defined(__AVX2__)
    const __m256 vLeak = _mm256_set1_ps(leak);
    const __m256 vMuErr = _mm256_set1_ps(muErr);
    const __m256 vMin = _mm256_set1_ps(-clampAbs);
    const __m256 vMax = _mm256_set1_ps(clampAbs);
    for (; k + 8 <= count; k += 8) {
        const __m256 vw = _mm256_loadu_ps(w + k);
        const __m256 vx = _mm256_loadu_ps(x + k);
#if defined(__FMA__)
        __m256 next = _mm256_fmadd_ps(vMuErr, vx, _mm256_mul_ps(vw, vLeak));
#else
        __m256 next = _mm256_add_ps(_mm256_mul_ps(vw, vLeak), _mm256_mul_ps(vMuErr, vx));
#endif
        next = _mm256_max_ps(vMin, _mm256_min_ps(vMax, next));
        _mm256_storeu_ps(w + k, next);
    }
#elif defined(__aarch64__)
    const float32x4_t vLeak = vdupq_n_f32(leak);
    const float32x4_t vMuErr = vdupq_n_f32(muErr);
    const float32x4_t vMin = vdupq_n_f32(-clampAbs);
    const float32x4_t vMax = vdupq_n_f32(clampAbs);
    for (; k + 4 <= count; k += 4) {
        const float32x4_t vw = vld1q_f32(w + k);
        const float32x4_t vx = vld1q_f32(x + k);
        float32x4_t next = vfmaq_f32(vmulq_f32(vw, vLeak), vMuErr, vx);
        next = vmaxq_f32(vMin, vminq_f32(vMax, next));
        vst1q_f32(w + k, next);
    }
#endif

    for (; k < count; ++k) {
        const float v = w[k] * leak + muErr * x[k];
        w[k] = std::max(-clampAbs, std::min(clampAbs, v));
    }
}

} // namespace tabletalk::simd
