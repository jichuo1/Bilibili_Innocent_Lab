// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

// Standalone C++17 + ARM NEON conv kernels for AutoSrSceneClassifier (mv3s_full_224_int8).
// Built as independent libinnocent_visual_sr_cls.so (decoupled from Rust danmaku-wire).
// Uses GetFloatArrayRegion/SetFloatArrayRegion (zero ART GCLocker stall, zero __restrict aliasing
// against JVM heap pointers) with overflow-safe validation and pure-Kotlin fallback on rejection.
#include <jni.h>
#include <algorithm>
#include <climits>
#include <cstddef>
#include <cstdint>
#include <new>

#if defined(__ARM_NEON) || defined(__aarch64__)
#include <arm_neon.h>
#define BIL_HAVE_NEON 1
#else
#define BIL_HAVE_NEON 0
#endif

namespace {

constexpr jint kAutoClsAbiVersion = 1;
constexpr jint kMaxKernel = 15;
constexpr jint kMaxStride = 16;
// 16M floats = 64 MiB per tensor (matches AutoSrSceneClassifier.MAX_TENSOR_ELEMENTS); strictly < INT32_MAX elements and < UINT32_MAX bytes on 32-bit.
constexpr int64_t kMaxTensorElements = 16LL * 1024LL * 1024LL;
constexpr size_t kStackFloats = 1024;
constexpr float kInv6 = 1.0f / 6.0f;

static inline void clearPending(JNIEnv* env) {
    if (env->ExceptionCheck()) env->ExceptionClear();
}

static inline bool checked_mul_i64(int64_t a, int64_t b, int64_t limit, int64_t* out) {
    if (a <= 0 || b <= 0 || limit <= 0) return false;
    if (a > limit / b) return false;
    *out = a * b;
    return true;
}

static inline bool checked_mul3_i64(int64_t a, int64_t b, int64_t c, int64_t limit, int64_t* out) {
    int64_t tmp = 0;
    return checked_mul_i64(a, b, limit, &tmp) && checked_mul_i64(tmp, c, limit, out);
}

static inline bool checked_mul4_i64(
    int64_t a, int64_t b, int64_t c, int64_t d, int64_t limit, int64_t* out
) {
    int64_t tmp = 0;
    return checked_mul3_i64(a, b, c, limit, &tmp) && checked_mul_i64(tmp, d, limit, out);
}

static inline bool valid_act(jint act) {
    return act >= 0 && act <= 3;
}

static inline bool valid_spatial_params(
    jint inH, jint inW, jint k, jint stride, jint outH, jint outW
) {
    if (inH <= 0 || inW <= 0 || outH <= 0 || outW <= 0) return false;
    if (k <= 0 || k > kMaxKernel || (k & 1) == 0) return false;
    if (stride <= 0 || stride > kMaxStride) return false;
    const int64_t expH = (static_cast<int64_t>(inH) + stride - 1) / stride;
    const int64_t expW = (static_cast<int64_t>(inW) + stride - 1) / stride;
    return static_cast<int64_t>(outH) == expH && static_cast<int64_t>(outW) == expW;
}

static inline bool has_len(JNIEnv* env, jfloatArray arr, int64_t required) {
    if (arr == nullptr || required <= 0 || required > kMaxTensorElements) return false;
    const jsize len = env->GetArrayLength(arr);
    if (env->ExceptionCheck()) {
        clearPending(env);
        return false;
    }
    return static_cast<int64_t>(len) >= required;
}

static inline bool no_dst_alias(
    JNIEnv* env, jfloatArray dstArr, jfloatArray srcArr, jfloatArray wArr, jfloatArray bArr
) {
    return !env->IsSameObject(dstArr, srcArr) &&
           !env->IsSameObject(dstArr, wArr) &&
           !env->IsSameObject(dstArr, bArr);
}

struct NativeFloatBuf {
    float stack[kStackFloats];
    float* heap = nullptr;
    float* ptr = nullptr;

    explicit NativeFloatBuf(size_t count) {
        if (count <= kStackFloats) {
            ptr = stack;
        } else {
            heap = new (std::nothrow) float[count];
            ptr = heap;
        }
    }

    ~NativeFloatBuf() {
        delete[] heap;
    }

    NativeFloatBuf(const NativeFloatBuf&) = delete;
    NativeFloatBuf& operator=(const NativeFloatBuf&) = delete;

    explicit operator bool() const { return ptr != nullptr; }
};

static inline bool copy_in(JNIEnv* env, jfloatArray arr, int64_t count, float* dst) {
    if (count <= 0 || count > INT32_MAX || dst == nullptr) return false;
    env->GetFloatArrayRegion(arr, 0, static_cast<jsize>(count), dst);
    if (env->ExceptionCheck()) {
        clearPending(env);
        return false;
    }
    return true;
}

static inline bool copy_out(JNIEnv* env, jfloatArray arr, int64_t count, const float* src) {
    if (count <= 0 || count > INT32_MAX || src == nullptr) return false;
    env->SetFloatArrayRegion(arr, 0, static_cast<jsize>(count), src);
    if (env->ExceptionCheck()) {
        clearPending(env);
        return false;
    }
    return true;
}

static inline float apply_act_scalar(float v, int act) {
    if (act == 1) return v > 0.0f ? v : 0.0f;
    if (act == 2) return v <= 0.0f ? 0.0f : (v >= 6.0f ? 6.0f : v);
    if (act == 3) {
        const float h = v + 3.0f;
        return h <= 0.0f ? 0.0f : (h >= 6.0f ? v : v * h * kInv6);
    }
    return v;
}

#if BIL_HAVE_NEON
static inline float32x4_t fma_n(float32x4_t acc, float32x4_t v, float s) {
#if defined(__aarch64__)
    return vfmaq_n_f32(acc, v, s);
#else
    return vmlaq_n_f32(acc, v, s);
#endif
}

static inline float32x4_t apply_act_neon(float32x4_t v, int act) {
    if (act == 0) return v;
    const float32x4_t zero = vdupq_n_f32(0.0f);
    if (act == 1) {
        return vbslq_f32(vcgtq_f32(v, zero), v, zero);
    }
    const float32x4_t six = vdupq_n_f32(6.0f);
    if (act == 2) {
        const uint32x4_t le0 = vcleq_f32(v, zero);
        const uint32x4_t ge6 = vcgeq_f32(v, six);
        return vbslq_f32(le0, zero, vbslq_f32(ge6, six, v));
    }
    if (act == 3) {
        const float32x4_t three = vdupq_n_f32(3.0f);
        const float32x4_t h = vaddq_f32(v, three);
        const float32x4_t scaled = vmulq_f32(vmulq_f32(v, h), vdupq_n_f32(kInv6));
        const uint32x4_t le0 = vcleq_f32(h, zero);
        const uint32x4_t ge6 = vcgeq_f32(h, six);
        return vbslq_f32(le0, zero, vbslq_f32(ge6, v, scaled));
    }
    return v;
}
#endif

static void conv1x1_impl(
    const float* __restrict src,
    size_t inC,
    size_t outC,
    size_t plane,
    const float* __restrict w,
    const float* __restrict b,
    int act,
    float* __restrict dst
) {
    constexpr size_t kTileP = 64;
    for (size_t pBlock = 0; pBlock < plane; ) {
        const size_t tileLen = std::min(kTileP, plane - pBlock);
        const size_t pEnd = pBlock + tileLen;
        size_t oc = 0;
        for (; oc + 4 <= outC; oc += 4) {
            const float* w0 = w + oc * inC;
            const float* w1 = w0 + inC;
            const float* w2 = w1 + inC;
            const float* w3 = w2 + inC;
            float* d0 = dst + oc * plane;
            float* d1 = d0 + plane;
            float* d2 = d1 + plane;
            float* d3 = d2 + plane;
            const float b0 = b[oc];
            const float b1 = b[oc + 1];
            const float b2 = b[oc + 2];
            const float b3 = b[oc + 3];

            size_t p = pBlock;
#if BIL_HAVE_NEON
            for (; p + 8 <= pEnd; p += 8) {
                float32x4_t a00 = vdupq_n_f32(b0), a01 = vdupq_n_f32(b0);
                float32x4_t a10 = vdupq_n_f32(b1), a11 = vdupq_n_f32(b1);
                float32x4_t a20 = vdupq_n_f32(b2), a21 = vdupq_n_f32(b2);
                float32x4_t a30 = vdupq_n_f32(b3), a31 = vdupq_n_f32(b3);
                const float* sp = src + p;
                for (size_t ic = 0; ic < inC; ++ic) {
                    const float32x4_t s0 = vld1q_f32(sp);
                    const float32x4_t s1 = vld1q_f32(sp + 4);
                    const float c0 = w0[ic], c1 = w1[ic], c2 = w2[ic], c3 = w3[ic];
                    a00 = fma_n(a00, s0, c0); a01 = fma_n(a01, s1, c0);
                    a10 = fma_n(a10, s0, c1); a11 = fma_n(a11, s1, c1);
                    a20 = fma_n(a20, s0, c2); a21 = fma_n(a21, s1, c2);
                    a30 = fma_n(a30, s0, c3); a31 = fma_n(a31, s1, c3);
                    sp += plane;
                }
                vst1q_f32(d0 + p, apply_act_neon(a00, act));
                vst1q_f32(d0 + p + 4, apply_act_neon(a01, act));
                vst1q_f32(d1 + p, apply_act_neon(a10, act));
                vst1q_f32(d1 + p + 4, apply_act_neon(a11, act));
                vst1q_f32(d2 + p, apply_act_neon(a20, act));
                vst1q_f32(d2 + p + 4, apply_act_neon(a21, act));
                vst1q_f32(d3 + p, apply_act_neon(a30, act));
                vst1q_f32(d3 + p + 4, apply_act_neon(a31, act));
            }
            for (; p + 4 <= pEnd; p += 4) {
                float32x4_t a0 = vdupq_n_f32(b0);
                float32x4_t a1 = vdupq_n_f32(b1);
                float32x4_t a2 = vdupq_n_f32(b2);
                float32x4_t a3 = vdupq_n_f32(b3);
                const float* sp = src + p;
                for (size_t ic = 0; ic < inC; ++ic) {
                    const float32x4_t s0 = vld1q_f32(sp);
                    a0 = fma_n(a0, s0, w0[ic]);
                    a1 = fma_n(a1, s0, w1[ic]);
                    a2 = fma_n(a2, s0, w2[ic]);
                    a3 = fma_n(a3, s0, w3[ic]);
                    sp += plane;
                }
                vst1q_f32(d0 + p, apply_act_neon(a0, act));
                vst1q_f32(d1 + p, apply_act_neon(a1, act));
                vst1q_f32(d2 + p, apply_act_neon(a2, act));
                vst1q_f32(d3 + p, apply_act_neon(a3, act));
            }
#endif
            for (; p < pEnd; ++p) {
                float s0 = b0, s1 = b1, s2 = b2, s3 = b3;
                const float* sp = src + p;
                for (size_t ic = 0; ic < inC; ++ic) {
                    const float sv = *sp;
                    s0 += sv * w0[ic];
                    s1 += sv * w1[ic];
                    s2 += sv * w2[ic];
                    s3 += sv * w3[ic];
                    sp += plane;
                }
                d0[p] = apply_act_scalar(s0, act);
                d1[p] = apply_act_scalar(s1, act);
                d2[p] = apply_act_scalar(s2, act);
                d3[p] = apply_act_scalar(s3, act);
            }
        }
        for (; oc < outC; ++oc) {
            const float* w0 = w + oc * inC;
            float* d0 = dst + oc * plane;
            const float b0 = b[oc];
            size_t p = pBlock;
#if BIL_HAVE_NEON
            for (; p + 8 <= pEnd; p += 8) {
                float32x4_t a00 = vdupq_n_f32(b0), a01 = vdupq_n_f32(b0);
                const float* sp = src + p;
                for (size_t ic = 0; ic < inC; ++ic) {
                    const float c0 = w0[ic];
                    a00 = fma_n(a00, vld1q_f32(sp), c0);
                    a01 = fma_n(a01, vld1q_f32(sp + 4), c0);
                    sp += plane;
                }
                vst1q_f32(d0 + p, apply_act_neon(a00, act));
                vst1q_f32(d0 + p + 4, apply_act_neon(a01, act));
            }
            for (; p + 4 <= pEnd; p += 4) {
                float32x4_t a0 = vdupq_n_f32(b0);
                const float* sp = src + p;
                for (size_t ic = 0; ic < inC; ++ic) {
                    a0 = fma_n(a0, vld1q_f32(sp), w0[ic]);
                    sp += plane;
                }
                vst1q_f32(d0 + p, apply_act_neon(a0, act));
            }
#endif
            for (; p < pEnd; ++p) {
                float s0 = b0;
                const float* sp = src + p;
                for (size_t ic = 0; ic < inC; ++ic) {
                    s0 += (*sp) * w0[ic];
                    sp += plane;
                }
                d0[p] = apply_act_scalar(s0, act);
            }
        }
        pBlock = pEnd;
    }
}

static void dw_conv_impl(
    const float* __restrict src,
    size_t inH,
    size_t inW,
    size_t channels,
    size_t k,
    size_t stride,
    const float* __restrict w,
    const float* __restrict b,
    int act,
    float* __restrict dst,
    size_t outH,
    size_t outW
) {
    const size_t inPlane = inH * inW;
    const size_t outPlane = outH * outW;
    const int64_t pad = static_cast<int64_t>(k / 2);
    const size_t kk = k * k;

    if (k == 3 && stride == 1 && outH >= 3 && outW >= 3 && inH >= outH && inW >= outW) {
        const size_t yEnd = outH - 1;
        const size_t xEnd = outW - 1;
        for (size_t c = 0; c < channels; ++c) {
            const float* inC = src + c * inPlane;
            float* outC = dst + c * outPlane;
            const float* wc = w + c * 9;
            const float k0 = wc[0], k1 = wc[1], k2 = wc[2];
            const float k3 = wc[3], k4 = wc[4], k5 = wc[5];
            const float k6 = wc[6], k7 = wc[7], k8 = wc[8];
            const float bv = b[c];

            for (size_t oy = 1; oy < yEnd; ++oy) {
                const float* r0 = inC + (oy - 1) * inW;
                const float* r1 = r0 + inW;
                const float* r2 = r1 + inW;
                float* outRow = outC + oy * outW;
                size_t ox = 1;
#if BIL_HAVE_NEON
                for (; ox + 4 <= xEnd; ox += 4) {
                    float32x4_t acc = vdupq_n_f32(bv);
                    acc = fma_n(acc, vld1q_f32(r0 + ox - 1), k0);
                    acc = fma_n(acc, vld1q_f32(r0 + ox), k1);
                    acc = fma_n(acc, vld1q_f32(r0 + ox + 1), k2);
                    acc = fma_n(acc, vld1q_f32(r1 + ox - 1), k3);
                    acc = fma_n(acc, vld1q_f32(r1 + ox), k4);
                    acc = fma_n(acc, vld1q_f32(r1 + ox + 1), k5);
                    acc = fma_n(acc, vld1q_f32(r2 + ox - 1), k6);
                    acc = fma_n(acc, vld1q_f32(r2 + ox), k7);
                    acc = fma_n(acc, vld1q_f32(r2 + ox + 1), k8);
                    vst1q_f32(outRow + ox, apply_act_neon(acc, act));
                }
#endif
                for (; ox < xEnd; ++ox) {
                    const float acc = bv +
                        r0[ox - 1] * k0 + r0[ox] * k1 + r0[ox + 1] * k2 +
                        r1[ox - 1] * k3 + r1[ox] * k4 + r1[ox + 1] * k5 +
                        r2[ox - 1] * k6 + r2[ox] * k7 + r2[ox + 1] * k8;
                    outRow[ox] = apply_act_scalar(acc, act);
                }
            }
            for (size_t by = 0; by < outH; ++by) {
                const bool innerY = (by >= 1 && by < yEnd);
                float* outRow = outC + by * outW;
                for (size_t bx = 0; bx < outW; ++bx) {
                    if (innerY && bx >= 1 && bx < xEnd) continue;
                    float acc = bv;
                    for (size_t ky = 0; ky < 3; ++ky) {
                        const int64_t iy = static_cast<int64_t>(by) + static_cast<int64_t>(ky) - 1;
                        if (iy < 0 || static_cast<size_t>(iy) >= inH) continue;
                        const float* inRow = inC + static_cast<size_t>(iy) * inW;
                        const float* wRow = wc + ky * 3;
                        for (size_t kx = 0; kx < 3; ++kx) {
                            const int64_t ix = static_cast<int64_t>(bx) + static_cast<int64_t>(kx) - 1;
                            if (ix < 0 || static_cast<size_t>(ix) >= inW) continue;
                            acc += inRow[static_cast<size_t>(ix)] * wRow[kx];
                        }
                    }
                    outRow[bx] = apply_act_scalar(acc, act);
                }
            }
        }
        return;
    }

    if (k == 3 && stride == 2 && inH >= 3 && inW >= 3 && outH >= 2 && outW >= 2) {
        const size_t yEnd = std::min(outH, inH / 2);
        const size_t xEnd = std::min(outW, inW / 2);
        for (size_t c = 0; c < channels; ++c) {
            const float* inC = src + c * inPlane;
            float* outC = dst + c * outPlane;
            const float* wc = w + c * 9;
            const float k0 = wc[0], k1 = wc[1], k2 = wc[2];
            const float k3 = wc[3], k4 = wc[4], k5 = wc[5];
            const float k6 = wc[6], k7 = wc[7], k8 = wc[8];
            const float bv = b[c];

            for (size_t oy = 1; oy < yEnd; ++oy) {
                const size_t iy = oy * 2;
                const float* r0 = inC + (iy - 1) * inW;
                const float* r1 = r0 + inW;
                const float* r2 = r1 + inW;
                float* outRow = outC + oy * outW;
                size_t ox = 1;
                size_t ix = 2;
#if BIL_HAVE_NEON
                for (; ox + 4 <= xEnd && ix + 9 <= inW; ox += 4, ix += 8) {
                    const float32x4x2_t a0 = vld2q_f32(r0 + ix - 1);
                    const float32x4x2_t a1 = vld2q_f32(r0 + ix + 1);
                    const float32x4x2_t b0 = vld2q_f32(r1 + ix - 1);
                    const float32x4x2_t b1 = vld2q_f32(r1 + ix + 1);
                    const float32x4x2_t c0 = vld2q_f32(r2 + ix - 1);
                    const float32x4x2_t c1 = vld2q_f32(r2 + ix + 1);
                    float32x4_t acc = vdupq_n_f32(bv);
                    acc = fma_n(acc, a0.val[0], k0);
                    acc = fma_n(acc, a0.val[1], k1);
                    acc = fma_n(acc, a1.val[0], k2);
                    acc = fma_n(acc, b0.val[0], k3);
                    acc = fma_n(acc, b0.val[1], k4);
                    acc = fma_n(acc, b1.val[0], k5);
                    acc = fma_n(acc, c0.val[0], k6);
                    acc = fma_n(acc, c0.val[1], k7);
                    acc = fma_n(acc, c1.val[0], k8);
                    vst1q_f32(outRow + ox, apply_act_neon(acc, act));
                }
#endif
                for (; ox < xEnd; ++ox, ix += 2) {
                    const float acc = bv +
                        r0[ix - 1] * k0 + r0[ix] * k1 + r0[ix + 1] * k2 +
                        r1[ix - 1] * k3 + r1[ix] * k4 + r1[ix + 1] * k5 +
                        r2[ix - 1] * k6 + r2[ix] * k7 + r2[ix + 1] * k8;
                    outRow[ox] = apply_act_scalar(acc, act);
                }
            }
            for (size_t by = 0; by < outH; ++by) {
                const bool innerY = (by >= 1 && by < yEnd);
                const int64_t iyBase = static_cast<int64_t>(by) * 2 - 1;
                float* outRow = outC + by * outW;
                for (size_t bx = 0; bx < outW; ++bx) {
                    if (innerY && bx >= 1 && bx < xEnd) continue;
                    const int64_t ixBase = static_cast<int64_t>(bx) * 2 - 1;
                    float acc = bv;
                    for (size_t ky = 0; ky < 3; ++ky) {
                        const int64_t iy = iyBase + static_cast<int64_t>(ky);
                        if (iy < 0 || static_cast<size_t>(iy) >= inH) continue;
                        const float* inRow = inC + static_cast<size_t>(iy) * inW;
                        const float* wRow = wc + ky * 3;
                        for (size_t kx = 0; kx < 3; ++kx) {
                            const int64_t ix = ixBase + static_cast<int64_t>(kx);
                            if (ix < 0 || static_cast<size_t>(ix) >= inW) continue;
                            acc += inRow[static_cast<size_t>(ix)] * wRow[kx];
                        }
                    }
                    outRow[bx] = apply_act_scalar(acc, act);
                }
            }
        }
        return;
    }

    if (k == 5 && stride == 1 && outH >= 5 && outW >= 5 && inH >= outH && inW >= outW) {
        const size_t yEnd = outH - 2;
        const size_t xEnd = outW - 2;
        for (size_t c = 0; c < channels; ++c) {
            const float* inC = src + c * inPlane;
            float* outC = dst + c * outPlane;
            const float* wc = w + c * 25;
            const float bv = b[c];

            for (size_t oy = 2; oy < yEnd; ++oy) {
                const float* r0 = inC + (oy - 2) * inW;
                const float* r1 = r0 + inW;
                const float* r2 = r1 + inW;
                const float* r3 = r2 + inW;
                const float* r4 = r3 + inW;
                float* outRow = outC + oy * outW;
                size_t ox = 2;
#if BIL_HAVE_NEON
                for (; ox + 4 <= xEnd; ox += 4) {
                    float32x4_t acc = vdupq_n_f32(bv);
                    for (int kx = -2; kx <= 2; ++kx) {
                        const size_t wIdx = static_cast<size_t>(kx + 2);
                        acc = fma_n(acc, vld1q_f32(r0 + ox + kx), wc[wIdx]);
                        acc = fma_n(acc, vld1q_f32(r1 + ox + kx), wc[5 + wIdx]);
                        acc = fma_n(acc, vld1q_f32(r2 + ox + kx), wc[10 + wIdx]);
                        acc = fma_n(acc, vld1q_f32(r3 + ox + kx), wc[15 + wIdx]);
                        acc = fma_n(acc, vld1q_f32(r4 + ox + kx), wc[20 + wIdx]);
                    }
                    vst1q_f32(outRow + ox, apply_act_neon(acc, act));
                }
#endif
                for (; ox < xEnd; ++ox) {
                    float acc = bv;
                    for (int kx = -2; kx <= 2; ++kx) {
                        const size_t wIdx = static_cast<size_t>(kx + 2);
                        acc += r0[ox + kx] * wc[wIdx] +
                               r1[ox + kx] * wc[5 + wIdx] +
                               r2[ox + kx] * wc[10 + wIdx] +
                               r3[ox + kx] * wc[15 + wIdx] +
                               r4[ox + kx] * wc[20 + wIdx];
                    }
                    outRow[ox] = apply_act_scalar(acc, act);
                }
            }
            for (size_t by = 0; by < outH; ++by) {
                const bool innerY = (by >= 2 && by < yEnd);
                float* outRow = outC + by * outW;
                for (size_t bx = 0; bx < outW; ++bx) {
                    if (innerY && bx >= 2 && bx < xEnd) continue;
                    float acc = bv;
                    for (size_t ky = 0; ky < 5; ++ky) {
                        const int64_t iy = static_cast<int64_t>(by) + static_cast<int64_t>(ky) - 2;
                        if (iy < 0 || static_cast<size_t>(iy) >= inH) continue;
                        const float* inRow = inC + static_cast<size_t>(iy) * inW;
                        const float* wRow = wc + ky * 5;
                        for (size_t kx = 0; kx < 5; ++kx) {
                            const int64_t ix = static_cast<int64_t>(bx) + static_cast<int64_t>(kx) - 2;
                            if (ix < 0 || static_cast<size_t>(ix) >= inW) continue;
                            acc += inRow[static_cast<size_t>(ix)] * wRow[kx];
                        }
                    }
                    outRow[bx] = apply_act_scalar(acc, act);
                }
            }
        }
        return;
    }

    if (k == 5 && stride == 2 && inH >= 5 && inW >= 5 && outH >= 2 && outW >= 2) {
        const size_t yEnd = std::min(outH, (inH - 1) / 2);
        const size_t xEnd = std::min(outW, (inW - 1) / 2);
        for (size_t c = 0; c < channels; ++c) {
            const float* inC = src + c * inPlane;
            float* outC = dst + c * outPlane;
            const float* wc = w + c * 25;
            const float bv = b[c];

            for (size_t oy = 1; oy < yEnd; ++oy) {
                const size_t iy = oy * 2;
                const float* rows[5] = {
                    inC + (iy - 2) * inW,
                    inC + (iy - 1) * inW,
                    inC + iy * inW,
                    inC + (iy + 1) * inW,
                    inC + (iy + 2) * inW
                };
                float* outRow = outC + oy * outW;
                size_t ox = 1;
                size_t ix = 2;
#if BIL_HAVE_NEON
                for (; ox + 4 <= xEnd && ix + 10 <= inW; ox += 4, ix += 8) {
                    float32x4_t acc = vdupq_n_f32(bv);
                    for (size_t ky = 0; ky < 5; ++ky) {
                        const float* r = rows[ky];
                        const float* wr = wc + ky * 5;
                        const float32x4x2_t p0 = vld2q_f32(r + ix - 2);
                        const float32x4x2_t p1 = vld2q_f32(r + ix);
                        const float32x4x2_t p2 = vld2q_f32(r + ix + 2);
                        acc = fma_n(acc, p0.val[0], wr[0]);
                        acc = fma_n(acc, p0.val[1], wr[1]);
                        acc = fma_n(acc, p1.val[0], wr[2]);
                        acc = fma_n(acc, p1.val[1], wr[3]);
                        acc = fma_n(acc, p2.val[0], wr[4]);
                    }
                    vst1q_f32(outRow + ox, apply_act_neon(acc, act));
                }
#endif
                for (; ox < xEnd; ++ox, ix += 2) {
                    float acc = bv;
                    for (size_t ky = 0; ky < 5; ++ky) {
                        const float* r = rows[ky];
                        const float* wr = wc + ky * 5;
                        acc += r[ix - 2] * wr[0] + r[ix - 1] * wr[1] + r[ix] * wr[2] +
                               r[ix + 1] * wr[3] + r[ix + 2] * wr[4];
                    }
                    outRow[ox] = apply_act_scalar(acc, act);
                }
            }
            for (size_t by = 0; by < outH; ++by) {
                const bool innerY = (by >= 1 && by < yEnd);
                const int64_t iyBase = static_cast<int64_t>(by) * 2 - 2;
                float* outRow = outC + by * outW;
                for (size_t bx = 0; bx < outW; ++bx) {
                    if (innerY && bx >= 1 && bx < xEnd) continue;
                    const int64_t ixBase = static_cast<int64_t>(bx) * 2 - 2;
                    float acc = bv;
                    for (size_t ky = 0; ky < 5; ++ky) {
                        const int64_t iy = iyBase + static_cast<int64_t>(ky);
                        if (iy < 0 || static_cast<size_t>(iy) >= inH) continue;
                        const float* inRow = inC + static_cast<size_t>(iy) * inW;
                        const float* wRow = wc + ky * 5;
                        for (size_t kx = 0; kx < 5; ++kx) {
                            const int64_t ix = ixBase + static_cast<int64_t>(kx);
                            if (ix < 0 || static_cast<size_t>(ix) >= inW) continue;
                            acc += inRow[static_cast<size_t>(ix)] * wRow[kx];
                        }
                    }
                    outRow[bx] = apply_act_scalar(acc, act);
                }
            }
        }
        return;
    }

    for (size_t c = 0; c < channels; ++c) {
        const float* inC = src + c * inPlane;
        float* outC = dst + c * outPlane;
        const float* wc = w + c * kk;
        const float bv = b[c];
        for (size_t oy = 0; oy < outH; ++oy) {
            const int64_t iyBase = static_cast<int64_t>(oy) * static_cast<int64_t>(stride) - pad;
            float* outRow = outC + oy * outW;
            for (size_t ox = 0; ox < outW; ++ox) {
                const int64_t ixBase = static_cast<int64_t>(ox) * static_cast<int64_t>(stride) - pad;
                float acc = bv;
                for (size_t ky = 0; ky < k; ++ky) {
                    const int64_t iy = iyBase + static_cast<int64_t>(ky);
                    if (iy < 0 || static_cast<size_t>(iy) >= inH) continue;
                    const float* inRow = inC + static_cast<size_t>(iy) * inW;
                    const float* wRow = wc + ky * k;
                    for (size_t kx = 0; kx < k; ++kx) {
                        const int64_t ix = ixBase + static_cast<int64_t>(kx);
                        if (ix < 0 || static_cast<size_t>(ix) >= inW) continue;
                        acc += inRow[static_cast<size_t>(ix)] * wRow[kx];
                    }
                }
                outRow[ox] = apply_act_scalar(acc, act);
            }
        }
    }
}

static void std_conv_impl(
    const float* __restrict src,
    size_t inH,
    size_t inW,
    size_t inC,
    size_t outC,
    size_t k,
    size_t stride,
    const float* __restrict w,
    const float* __restrict b,
    int act,
    float* __restrict dst,
    size_t outH,
    size_t outW
) {
    const size_t inPlane = inH * inW;
    const size_t outPlane = outH * outW;
    const int64_t pad = static_cast<int64_t>(k / 2);
    const size_t kk = k * k;

    if (inC == 3 && k == 3 && stride == 2 && inH >= 3 && inW >= 3 && outH >= 2 && outW >= 2) {
        const size_t yEnd = std::min(outH, inH / 2);
        const size_t xEnd = std::min(outW, inW / 2);
        for (size_t oc = 0; oc < outC; ++oc) {
            float* outPtr = dst + oc * outPlane;
            const float* wOc = w + oc * 27;
            const float bv = b[oc];

            for (size_t oy = 1; oy < yEnd; ++oy) {
                const size_t iy = oy * 2;
                float* outRow = outPtr + oy * outW;
                size_t ox = 1;
                size_t ix = 2;
#if BIL_HAVE_NEON
                for (; ox + 4 <= xEnd && ix + 9 <= inW; ox += 4, ix += 8) {
                    float32x4_t acc = vdupq_n_f32(bv);
                    for (size_t ic = 0; ic < 3; ++ic) {
                        const float* inCh = src + ic * inPlane;
                        const float* wc = wOc + ic * 9;
                        const float* r0 = inCh + (iy - 1) * inW;
                        const float* r1 = r0 + inW;
                        const float* r2 = r1 + inW;
                        const float32x4x2_t a0 = vld2q_f32(r0 + ix - 1);
                        const float32x4x2_t a1 = vld2q_f32(r0 + ix + 1);
                        const float32x4x2_t b0 = vld2q_f32(r1 + ix - 1);
                        const float32x4x2_t b1 = vld2q_f32(r1 + ix + 1);
                        const float32x4x2_t c0 = vld2q_f32(r2 + ix - 1);
                        const float32x4x2_t c1 = vld2q_f32(r2 + ix + 1);
                        acc = fma_n(acc, a0.val[0], wc[0]);
                        acc = fma_n(acc, a0.val[1], wc[1]);
                        acc = fma_n(acc, a1.val[0], wc[2]);
                        acc = fma_n(acc, b0.val[0], wc[3]);
                        acc = fma_n(acc, b0.val[1], wc[4]);
                        acc = fma_n(acc, b1.val[0], wc[5]);
                        acc = fma_n(acc, c0.val[0], wc[6]);
                        acc = fma_n(acc, c0.val[1], wc[7]);
                        acc = fma_n(acc, c1.val[0], wc[8]);
                    }
                    vst1q_f32(outRow + ox, apply_act_neon(acc, act));
                }
#endif
                for (; ox < xEnd; ++ox, ix += 2) {
                    float acc = bv;
                    for (size_t ic = 0; ic < 3; ++ic) {
                        const float* inCh = src + ic * inPlane;
                        const float* wc = wOc + ic * 9;
                        const float* r0 = inCh + (iy - 1) * inW;
                        const float* r1 = r0 + inW;
                        const float* r2 = r1 + inW;
                        acc += r0[ix - 1] * wc[0] + r0[ix] * wc[1] + r0[ix + 1] * wc[2] +
                               r1[ix - 1] * wc[3] + r1[ix] * wc[4] + r1[ix + 1] * wc[5] +
                               r2[ix - 1] * wc[6] + r2[ix] * wc[7] + r2[ix + 1] * wc[8];
                    }
                    outRow[ox] = apply_act_scalar(acc, act);
                }
            }
            for (size_t by = 0; by < outH; ++by) {
                const bool innerY = (by >= 1 && by < yEnd);
                const int64_t iyBase = static_cast<int64_t>(by) * 2 - 1;
                float* outRow = outPtr + by * outW;
                for (size_t bx = 0; bx < outW; ++bx) {
                    if (innerY && bx >= 1 && bx < xEnd) continue;
                    const int64_t ixBase = static_cast<int64_t>(bx) * 2 - 1;
                    float acc = bv;
                    for (size_t ic = 0; ic < 3; ++ic) {
                        const float* inCh = src + ic * inPlane;
                        const float* wc = wOc + ic * 9;
                        for (size_t ky = 0; ky < 3; ++ky) {
                            const int64_t iy = iyBase + static_cast<int64_t>(ky);
                            if (iy < 0 || static_cast<size_t>(iy) >= inH) continue;
                            const float* inRow = inCh + static_cast<size_t>(iy) * inW;
                            const float* wRow = wc + ky * 3;
                            for (size_t kx = 0; kx < 3; ++kx) {
                                const int64_t ix = ixBase + static_cast<int64_t>(kx);
                                if (ix < 0 || static_cast<size_t>(ix) >= inW) continue;
                                acc += inRow[static_cast<size_t>(ix)] * wRow[kx];
                            }
                        }
                    }
                    outRow[bx] = apply_act_scalar(acc, act);
                }
            }
        }
        return;
    }

    for (size_t oc = 0; oc < outC; ++oc) {
        float* outPtr = dst + oc * outPlane;
        const float* wOc = w + oc * inC * kk;
        const float bv = b[oc];
        for (size_t oy = 0; oy < outH; ++oy) {
            const int64_t iyBase = static_cast<int64_t>(oy) * static_cast<int64_t>(stride) - pad;
            float* outRow = outPtr + oy * outW;
            const bool innerY = (iyBase >= 0 && iyBase + static_cast<int64_t>(k) <= static_cast<int64_t>(inH));
            for (size_t ox = 0; ox < outW; ++ox) {
                const int64_t ixBase = static_cast<int64_t>(ox) * static_cast<int64_t>(stride) - pad;
                float acc = bv;
                if (innerY && ixBase >= 0 && ixBase + static_cast<int64_t>(k) <= static_cast<int64_t>(inW)) {
                    for (size_t ic = 0; ic < inC; ++ic) {
                        const float* inCh = src + ic * inPlane;
                        const float* wCh = wOc + ic * kk;
                        for (size_t ky = 0; ky < k; ++ky) {
                            const float* inRow = inCh + (static_cast<size_t>(iyBase) + ky) * inW + static_cast<size_t>(ixBase);
                            const float* wRow = wCh + ky * k;
                            for (size_t kx = 0; kx < k; ++kx) {
                                acc += inRow[kx] * wRow[kx];
                            }
                        }
                    }
                } else {
                    for (size_t ic = 0; ic < inC; ++ic) {
                        const float* inCh = src + ic * inPlane;
                        const float* wCh = wOc + ic * kk;
                        for (size_t ky = 0; ky < k; ++ky) {
                            const int64_t iy = iyBase + static_cast<int64_t>(ky);
                            if (iy < 0 || static_cast<size_t>(iy) >= inH) continue;
                            const float* inRow = inCh + static_cast<size_t>(iy) * inW;
                            const float* wRow = wCh + ky * k;
                            for (size_t kx = 0; kx < k; ++kx) {
                                const int64_t ix = ixBase + static_cast<int64_t>(kx);
                                if (ix < 0 || static_cast<size_t>(ix) >= inW) continue;
                                acc += inRow[static_cast<size_t>(ix)] * wRow[kx];
                            }
                        }
                    }
                }
                outRow[ox] = apply_act_scalar(acc, act);
            }
        }
    }
}

} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_Bilibili_1Innocent_1Lab_xposedmodule_hook_feature_visual_AutoSrClsNative_nativeAbiVersion(
    JNIEnv*, jclass) {
    return kAutoClsAbiVersion;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_Bilibili_1Innocent_1Lab_xposedmodule_hook_feature_visual_AutoSrClsNative_nativeConv1x1(
    JNIEnv* env, jclass,
    jfloatArray srcArr, jint inC, jint outC, jint plane,
    jfloatArray wArr, jfloatArray bArr, jint act, jfloatArray dstArr) {
    if (inC <= 0 || outC <= 0 || plane <= 0 || !valid_act(act)) return JNI_FALSE;
    int64_t srcNeed = 0, wNeed = 0, dstNeed = 0;
    if (!checked_mul_i64(inC, plane, kMaxTensorElements, &srcNeed) ||
        !checked_mul_i64(outC, inC, kMaxTensorElements, &wNeed) ||
        !checked_mul_i64(outC, plane, kMaxTensorElements, &dstNeed)) {
        return JNI_FALSE;
    }
    if (!has_len(env, srcArr, srcNeed) || !has_len(env, wArr, wNeed) ||
        !has_len(env, bArr, outC) || !has_len(env, dstArr, dstNeed) ||
        !no_dst_alias(env, dstArr, srcArr, wArr, bArr)) {
        return JNI_FALSE;
    }

    NativeFloatBuf src(static_cast<size_t>(srcNeed));
    NativeFloatBuf w(static_cast<size_t>(wNeed));
    NativeFloatBuf b(static_cast<size_t>(outC));
    NativeFloatBuf dst(static_cast<size_t>(dstNeed));
    if (!src || !w || !b || !dst) return JNI_FALSE;
    if (!copy_in(env, srcArr, srcNeed, src.ptr) ||
        !copy_in(env, wArr, wNeed, w.ptr) ||
        !copy_in(env, bArr, outC, b.ptr)) {
        return JNI_FALSE;
    }

    conv1x1_impl(
        src.ptr,
        static_cast<size_t>(inC),
        static_cast<size_t>(outC),
        static_cast<size_t>(plane),
        w.ptr,
        b.ptr,
        act,
        dst.ptr
    );
    return copy_out(env, dstArr, dstNeed, dst.ptr) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_Bilibili_1Innocent_1Lab_xposedmodule_hook_feature_visual_AutoSrClsNative_nativeDwConv(
    JNIEnv* env, jclass,
    jfloatArray srcArr, jint inH, jint inW, jint channels, jint k, jint stride,
    jfloatArray wArr, jfloatArray bArr, jint act,
    jfloatArray dstArr, jint outH, jint outW) {
    if (channels <= 0 || !valid_act(act) || !valid_spatial_params(inH, inW, k, stride, outH, outW)) {
        return JNI_FALSE;
    }
    int64_t srcNeed = 0, wNeed = 0, dstNeed = 0;
    if (!checked_mul3_i64(channels, inH, inW, kMaxTensorElements, &srcNeed) ||
        !checked_mul3_i64(channels, k, k, kMaxTensorElements, &wNeed) ||
        !checked_mul3_i64(channels, outH, outW, kMaxTensorElements, &dstNeed)) {
        return JNI_FALSE;
    }
    if (!has_len(env, srcArr, srcNeed) || !has_len(env, wArr, wNeed) ||
        !has_len(env, bArr, channels) || !has_len(env, dstArr, dstNeed) ||
        !no_dst_alias(env, dstArr, srcArr, wArr, bArr)) {
        return JNI_FALSE;
    }

    NativeFloatBuf src(static_cast<size_t>(srcNeed));
    NativeFloatBuf w(static_cast<size_t>(wNeed));
    NativeFloatBuf b(static_cast<size_t>(channels));
    NativeFloatBuf dst(static_cast<size_t>(dstNeed));
    if (!src || !w || !b || !dst) return JNI_FALSE;
    if (!copy_in(env, srcArr, srcNeed, src.ptr) ||
        !copy_in(env, wArr, wNeed, w.ptr) ||
        !copy_in(env, bArr, channels, b.ptr)) {
        return JNI_FALSE;
    }

    dw_conv_impl(
        src.ptr,
        static_cast<size_t>(inH),
        static_cast<size_t>(inW),
        static_cast<size_t>(channels),
        static_cast<size_t>(k),
        static_cast<size_t>(stride),
        w.ptr,
        b.ptr,
        act,
        dst.ptr,
        static_cast<size_t>(outH),
        static_cast<size_t>(outW)
    );
    return copy_out(env, dstArr, dstNeed, dst.ptr) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_Bilibili_1Innocent_1Lab_xposedmodule_hook_feature_visual_AutoSrClsNative_nativeStdConv(
    JNIEnv* env, jclass,
    jfloatArray srcArr, jint inH, jint inW, jint inC, jint outC, jint k, jint stride,
    jfloatArray wArr, jfloatArray bArr, jint act,
    jfloatArray dstArr, jint outH, jint outW) {
    if (inC <= 0 || outC <= 0 || !valid_act(act) || !valid_spatial_params(inH, inW, k, stride, outH, outW)) {
        return JNI_FALSE;
    }
    int64_t srcNeed = 0, wNeed = 0, dstNeed = 0;
    if (!checked_mul3_i64(inC, inH, inW, kMaxTensorElements, &srcNeed) ||
        !checked_mul4_i64(outC, inC, k, k, kMaxTensorElements, &wNeed) ||
        !checked_mul3_i64(outC, outH, outW, kMaxTensorElements, &dstNeed)) {
        return JNI_FALSE;
    }
    if (!has_len(env, srcArr, srcNeed) || !has_len(env, wArr, wNeed) ||
        !has_len(env, bArr, outC) || !has_len(env, dstArr, dstNeed) ||
        !no_dst_alias(env, dstArr, srcArr, wArr, bArr)) {
        return JNI_FALSE;
    }

    NativeFloatBuf src(static_cast<size_t>(srcNeed));
    NativeFloatBuf w(static_cast<size_t>(wNeed));
    NativeFloatBuf b(static_cast<size_t>(outC));
    NativeFloatBuf dst(static_cast<size_t>(dstNeed));
    if (!src || !w || !b || !dst) return JNI_FALSE;
    if (!copy_in(env, srcArr, srcNeed, src.ptr) ||
        !copy_in(env, wArr, wNeed, w.ptr) ||
        !copy_in(env, bArr, outC, b.ptr)) {
        return JNI_FALSE;
    }

    std_conv_impl(
        src.ptr,
        static_cast<size_t>(inH),
        static_cast<size_t>(inW),
        static_cast<size_t>(inC),
        static_cast<size_t>(outC),
        static_cast<size_t>(k),
        static_cast<size_t>(stride),
        w.ptr,
        b.ptr,
        act,
        dst.ptr,
        static_cast<size_t>(outH),
        static_cast<size_t>(outW)
    );
    return copy_out(env, dstArr, dstNeed, dst.ptr) ? JNI_TRUE : JNI_FALSE;
}
