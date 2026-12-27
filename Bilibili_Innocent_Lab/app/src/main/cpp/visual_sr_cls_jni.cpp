// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

// Native C++17 + ARM NEON conv kernels for AutoSrSceneClassifier (mv3s_full_224_int8).
// Linked into libinnocent_danmaku_wire.so so zero extra .so files are added to the APK.
// Uses GetPrimitiveArrayCritical (zero-copy pinned access in ART) with strict bounds
// validation before entry and pure-Kotlin fallback on any rejection.
#include <jni.h>
#include <algorithm>
#include <cstddef>
#include <cstdint>

#if defined(__ARM_NEON) || defined(__aarch64__)
#include <arm_neon.h>
#define BIL_HAVE_NEON 1
#else
#define BIL_HAVE_NEON 0
#endif

namespace {

constexpr jint kAutoClsAbiVersion = 1;
constexpr float kInv6 = 1.0f / 6.0f;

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
    if (act == 1) return vmaxq_f32(v, zero);
    const float32x4_t six = vdupq_n_f32(6.0f);
    if (act == 2) return vminq_f32(vmaxq_f32(v, zero), six);
    if (act == 3) {
        const float32x4_t three = vdupq_n_f32(3.0f);
        const float32x4_t h = vminq_f32(vmaxq_f32(vaddq_f32(v, three), zero), six);
        return vmulq_f32(vmulq_f32(v, h), vdupq_n_f32(kInv6));
    }
    return v;
}
#endif

static void conv1x1_impl(
    const float* __restrict src,
    int inC,
    int outC,
    int plane,
    const float* __restrict w,
    const float* __restrict b,
    int act,
    float* __restrict dst
) {
    constexpr int kTileP = 64;
    for (int pBlock = 0; pBlock < plane; pBlock += kTileP) {
        const int pEnd = std::min(pBlock + kTileP, plane);
        int oc = 0;
        for (; oc + 4 <= outC; oc += 4) {
            const float* w0 = w + static_cast<size_t>(oc) * inC;
            const float* w1 = w0 + inC;
            const float* w2 = w1 + inC;
            const float* w3 = w2 + inC;
            float* d0 = dst + static_cast<size_t>(oc) * plane;
            float* d1 = d0 + plane;
            float* d2 = d1 + plane;
            float* d3 = d2 + plane;
            const float b0 = b[oc];
            const float b1 = b[oc + 1];
            const float b2 = b[oc + 2];
            const float b3 = b[oc + 3];

            int p = pBlock;
#if BIL_HAVE_NEON
            for (; p + 8 <= pEnd; p += 8) {
                float32x4_t a00 = vdupq_n_f32(b0), a01 = vdupq_n_f32(b0);
                float32x4_t a10 = vdupq_n_f32(b1), a11 = vdupq_n_f32(b1);
                float32x4_t a20 = vdupq_n_f32(b2), a21 = vdupq_n_f32(b2);
                float32x4_t a30 = vdupq_n_f32(b3), a31 = vdupq_n_f32(b3);
                const float* sp = src + p;
                for (int ic = 0; ic < inC; ++ic) {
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
                for (int ic = 0; ic < inC; ++ic) {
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
                for (int ic = 0; ic < inC; ++ic) {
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
            const float* w0 = w + static_cast<size_t>(oc) * inC;
            float* d0 = dst + static_cast<size_t>(oc) * plane;
            const float b0 = b[oc];
            int p = pBlock;
#if BIL_HAVE_NEON
            for (; p + 8 <= pEnd; p += 8) {
                float32x4_t a00 = vdupq_n_f32(b0), a01 = vdupq_n_f32(b0);
                const float* sp = src + p;
                for (int ic = 0; ic < inC; ++ic) {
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
                for (int ic = 0; ic < inC; ++ic) {
                    a0 = fma_n(a0, vld1q_f32(sp), w0[ic]);
                    sp += plane;
                }
                vst1q_f32(d0 + p, apply_act_neon(a0, act));
            }
#endif
            for (; p < pEnd; ++p) {
                float s0 = b0;
                const float* sp = src + p;
                for (int ic = 0; ic < inC; ++ic) {
                    s0 += (*sp) * w0[ic];
                    sp += plane;
                }
                d0[p] = apply_act_scalar(s0, act);
            }
        }
    }
}

static void dw_conv_impl(
    const float* __restrict src,
    int inH,
    int inW,
    int channels,
    int k,
    int stride,
    const float* __restrict w,
    const float* __restrict b,
    int act,
    float* __restrict dst,
    int outH,
    int outW
) {
    const size_t inPlane = static_cast<size_t>(inH) * inW;
    const size_t outPlane = static_cast<size_t>(outH) * outW;
    const int pad = k / 2;
    const int kk = k * k;

    if (k == 3 && stride == 1 && outH >= 3 && outW >= 3 && inH >= outH && inW >= outW) {
        const int yEnd = outH - 1;
        const int xEnd = outW - 1;
        for (int c = 0; c < channels; ++c) {
            const float* inC = src + static_cast<size_t>(c) * inPlane;
            float* outC = dst + static_cast<size_t>(c) * outPlane;
            const float* wc = w + static_cast<size_t>(c) * 9;
            const float k0 = wc[0], k1 = wc[1], k2 = wc[2];
            const float k3 = wc[3], k4 = wc[4], k5 = wc[5];
            const float k6 = wc[6], k7 = wc[7], k8 = wc[8];
            const float bv = b[c];

            for (int oy = 1; oy < yEnd; ++oy) {
                const float* r0 = inC + static_cast<size_t>(oy - 1) * inW;
                const float* r1 = r0 + inW;
                const float* r2 = r1 + inW;
                float* outRow = outC + static_cast<size_t>(oy) * outW;
                int ox = 1;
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
            for (int by = 0; by < outH; ++by) {
                const bool innerY = (by >= 1 && by < yEnd);
                float* outRow = outC + static_cast<size_t>(by) * outW;
                for (int bx = 0; bx < outW; ++bx) {
                    if (innerY && bx >= 1 && bx < xEnd) continue;
                    float acc = bv;
                    for (int ky = 0; ky < 3; ++ky) {
                        const int iy = by + ky - 1;
                        if (iy < 0 || iy >= inH) continue;
                        const float* inRow = inC + static_cast<size_t>(iy) * inW;
                        const float* wRow = wc + ky * 3;
                        for (int kx = 0; kx < 3; ++kx) {
                            const int ix = bx + kx - 1;
                            if (ix < 0 || ix >= inW) continue;
                            acc += inRow[ix] * wRow[kx];
                        }
                    }
                    outRow[bx] = apply_act_scalar(acc, act);
                }
            }
        }
        return;
    }

    if (k == 5 && stride == 1 && outH >= 5 && outW >= 5 && inH >= outH && inW >= outW) {
        const int yEnd = outH - 2;
        const int xEnd = outW - 2;
        for (int c = 0; c < channels; ++c) {
            const float* inC = src + static_cast<size_t>(c) * inPlane;
            float* outC = dst + static_cast<size_t>(c) * outPlane;
            const float* wc = w + static_cast<size_t>(c) * 25;
            const float bv = b[c];

            for (int oy = 2; oy < yEnd; ++oy) {
                const float* r0 = inC + static_cast<size_t>(oy - 2) * inW;
                const float* r1 = r0 + inW;
                const float* r2 = r1 + inW;
                const float* r3 = r2 + inW;
                const float* r4 = r3 + inW;
                float* outRow = outC + static_cast<size_t>(oy) * outW;
                int ox = 2;
#if BIL_HAVE_NEON
                for (; ox + 4 <= xEnd; ox += 4) {
                    float32x4_t acc = vdupq_n_f32(bv);
                    for (int kx = -2; kx <= 2; ++kx) {
                        acc = fma_n(acc, vld1q_f32(r0 + ox + kx), wc[kx + 2]);
                        acc = fma_n(acc, vld1q_f32(r1 + ox + kx), wc[5 + kx + 2]);
                        acc = fma_n(acc, vld1q_f32(r2 + ox + kx), wc[10 + kx + 2]);
                        acc = fma_n(acc, vld1q_f32(r3 + ox + kx), wc[15 + kx + 2]);
                        acc = fma_n(acc, vld1q_f32(r4 + ox + kx), wc[20 + kx + 2]);
                    }
                    vst1q_f32(outRow + ox, apply_act_neon(acc, act));
                }
#endif
                for (; ox < xEnd; ++ox) {
                    float acc = bv;
                    for (int kx = -2; kx <= 2; ++kx) {
                        acc += r0[ox + kx] * wc[kx + 2] +
                               r1[ox + kx] * wc[5 + kx + 2] +
                               r2[ox + kx] * wc[10 + kx + 2] +
                               r3[ox + kx] * wc[15 + kx + 2] +
                               r4[ox + kx] * wc[20 + kx + 2];
                    }
                    outRow[ox] = apply_act_scalar(acc, act);
                }
            }
            for (int by = 0; by < outH; ++by) {
                const bool innerY = (by >= 2 && by < yEnd);
                float* outRow = outC + static_cast<size_t>(by) * outW;
                for (int bx = 0; bx < outW; ++bx) {
                    if (innerY && bx >= 2 && bx < xEnd) continue;
                    float acc = bv;
                    for (int ky = 0; ky < 5; ++ky) {
                        const int iy = by + ky - 2;
                        if (iy < 0 || iy >= inH) continue;
                        const float* inRow = inC + static_cast<size_t>(iy) * inW;
                        const float* wRow = wc + ky * 5;
                        for (int kx = 0; kx < 5; ++kx) {
                            const int ix = bx + kx - 2;
                            if (ix < 0 || ix >= inW) continue;
                            acc += inRow[ix] * wRow[kx];
                        }
                    }
                    outRow[bx] = apply_act_scalar(acc, act);
                }
            }
        }
        return;
    }

    for (int c = 0; c < channels; ++c) {
        const float* inC = src + static_cast<size_t>(c) * inPlane;
        float* outC = dst + static_cast<size_t>(c) * outPlane;
        const float* wc = w + static_cast<size_t>(c) * kk;
        const float bv = b[c];
        for (int oy = 0; oy < outH; ++oy) {
            const int iyBase = oy * stride - pad;
            float* outRow = outC + static_cast<size_t>(oy) * outW;
            for (int ox = 0; ox < outW; ++ox) {
                const int ixBase = ox * stride - pad;
                float acc = bv;
                for (int ky = 0; ky < k; ++ky) {
                    const int iy = iyBase + ky;
                    if (iy < 0 || iy >= inH) continue;
                    const float* inRow = inC + static_cast<size_t>(iy) * inW;
                    const float* wRow = wc + ky * k;
                    for (int kx = 0; kx < k; ++kx) {
                        const int ix = ixBase + kx;
                        if (ix < 0 || ix >= inW) continue;
                        acc += inRow[ix] * wRow[kx];
                    }
                }
                outRow[ox] = apply_act_scalar(acc, act);
            }
        }
    }
}

static void std_conv_impl(
    const float* __restrict src,
    int inH,
    int inW,
    int inC,
    int outC,
    int k,
    int stride,
    const float* __restrict w,
    const float* __restrict b,
    int act,
    float* __restrict dst,
    int outH,
    int outW
) {
    const size_t inPlane = static_cast<size_t>(inH) * inW;
    const size_t outPlane = static_cast<size_t>(outH) * outW;
    const int pad = k / 2;
    const int kk = k * k;

    for (int oc = 0; oc < outC; ++oc) {
        float* outPtr = dst + static_cast<size_t>(oc) * outPlane;
        const float* wOc = w + static_cast<size_t>(oc) * inC * kk;
        const float bv = b[oc];
        for (int oy = 0; oy < outH; ++oy) {
            const int iyBase = oy * stride - pad;
            float* outRow = outPtr + static_cast<size_t>(oy) * outW;
            const bool innerY = (iyBase >= 0 && iyBase + k <= inH);
            for (int ox = 0; ox < outW; ++ox) {
                const int ixBase = ox * stride - pad;
                float acc = bv;
                if (innerY && ixBase >= 0 && ixBase + k <= inW) {
                    for (int ic = 0; ic < inC; ++ic) {
                        const float* inCh = src + static_cast<size_t>(ic) * inPlane;
                        const float* wCh = wOc + static_cast<size_t>(ic) * kk;
                        for (int ky = 0; ky < k; ++ky) {
                            const float* inRow = inCh + static_cast<size_t>(iyBase + ky) * inW + ixBase;
                            const float* wRow = wCh + ky * k;
                            for (int kx = 0; kx < k; ++kx) {
                                acc += inRow[kx] * wRow[kx];
                            }
                        }
                    }
                } else {
                    for (int ic = 0; ic < inC; ++ic) {
                        const float* inCh = src + static_cast<size_t>(ic) * inPlane;
                        const float* wCh = wOc + static_cast<size_t>(ic) * kk;
                        for (int ky = 0; ky < k; ++ky) {
                            const int iy = iyBase + ky;
                            if (iy < 0 || iy >= inH) continue;
                            const float* inRow = inCh + static_cast<size_t>(iy) * inW;
                            const float* wRow = wCh + ky * k;
                            for (int kx = 0; kx < k; ++kx) {
                                const int ix = ixBase + kx;
                                if (ix < 0 || ix >= inW) continue;
                                acc += inRow[ix] * wRow[kx];
                            }
                        }
                    }
                }
                outRow[ox] = apply_act_scalar(acc, act);
            }
        }
    }
}

static inline bool has_len(JNIEnv* env, jfloatArray arr, int64_t required) {
    if (arr == nullptr || required < 0) return false;
    return static_cast<int64_t>(env->GetArrayLength(arr)) >= required;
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
    if (inC <= 0 || outC <= 0 || plane <= 0) return JNI_FALSE;
    const int64_t srcNeed = static_cast<int64_t>(inC) * plane;
    const int64_t wNeed = static_cast<int64_t>(outC) * inC;
    const int64_t dstNeed = static_cast<int64_t>(outC) * plane;
    if (!has_len(env, srcArr, srcNeed) || !has_len(env, wArr, wNeed) ||
        !has_len(env, bArr, outC) || !has_len(env, dstArr, dstNeed)) {
        return JNI_FALSE;
    }

    auto* src = static_cast<const float*>(env->GetPrimitiveArrayCritical(srcArr, nullptr));
    auto* w = src ? static_cast<const float*>(env->GetPrimitiveArrayCritical(wArr, nullptr)) : nullptr;
    auto* b = w ? static_cast<const float*>(env->GetPrimitiveArrayCritical(bArr, nullptr)) : nullptr;
    auto* dst = b ? static_cast<float*>(env->GetPrimitiveArrayCritical(dstArr, nullptr)) : nullptr;

    jboolean ok = JNI_FALSE;
    if (src && w && b && dst) {
        conv1x1_impl(src, inC, outC, plane, w, b, act, dst);
        ok = JNI_TRUE;
    }

    if (dst) env->ReleasePrimitiveArrayCritical(dstArr, dst, 0);
    if (b) env->ReleasePrimitiveArrayCritical(bArr, const_cast<float*>(b), JNI_ABORT);
    if (w) env->ReleasePrimitiveArrayCritical(wArr, const_cast<float*>(w), JNI_ABORT);
    if (src) env->ReleasePrimitiveArrayCritical(srcArr, const_cast<float*>(src), JNI_ABORT);
    return ok;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_Bilibili_1Innocent_1Lab_xposedmodule_hook_feature_visual_AutoSrClsNative_nativeDwConv(
    JNIEnv* env, jclass,
    jfloatArray srcArr, jint inH, jint inW, jint channels, jint k, jint stride,
    jfloatArray wArr, jfloatArray bArr, jint act,
    jfloatArray dstArr, jint outH, jint outW) {
    if (inH <= 0 || inW <= 0 || channels <= 0 || k <= 0 || stride <= 0 || outH <= 0 || outW <= 0) {
        return JNI_FALSE;
    }
    const int64_t srcNeed = static_cast<int64_t>(channels) * inH * inW;
    const int64_t wNeed = static_cast<int64_t>(channels) * k * k;
    const int64_t dstNeed = static_cast<int64_t>(channels) * outH * outW;
    if (!has_len(env, srcArr, srcNeed) || !has_len(env, wArr, wNeed) ||
        !has_len(env, bArr, channels) || !has_len(env, dstArr, dstNeed)) {
        return JNI_FALSE;
    }

    auto* src = static_cast<const float*>(env->GetPrimitiveArrayCritical(srcArr, nullptr));
    auto* w = src ? static_cast<const float*>(env->GetPrimitiveArrayCritical(wArr, nullptr)) : nullptr;
    auto* b = w ? static_cast<const float*>(env->GetPrimitiveArrayCritical(bArr, nullptr)) : nullptr;
    auto* dst = b ? static_cast<float*>(env->GetPrimitiveArrayCritical(dstArr, nullptr)) : nullptr;

    jboolean ok = JNI_FALSE;
    if (src && w && b && dst) {
        dw_conv_impl(src, inH, inW, channels, k, stride, w, b, act, dst, outH, outW);
        ok = JNI_TRUE;
    }

    if (dst) env->ReleasePrimitiveArrayCritical(dstArr, dst, 0);
    if (b) env->ReleasePrimitiveArrayCritical(bArr, const_cast<float*>(b), JNI_ABORT);
    if (w) env->ReleasePrimitiveArrayCritical(wArr, const_cast<float*>(w), JNI_ABORT);
    if (src) env->ReleasePrimitiveArrayCritical(srcArr, const_cast<float*>(src), JNI_ABORT);
    return ok;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_Bilibili_1Innocent_1Lab_xposedmodule_hook_feature_visual_AutoSrClsNative_nativeStdConv(
    JNIEnv* env, jclass,
    jfloatArray srcArr, jint inH, jint inW, jint inC, jint outC, jint k, jint stride,
    jfloatArray wArr, jfloatArray bArr, jint act,
    jfloatArray dstArr, jint outH, jint outW) {
    if (inH <= 0 || inW <= 0 || inC <= 0 || outC <= 0 || k <= 0 || stride <= 0 || outH <= 0 || outW <= 0) {
        return JNI_FALSE;
    }
    const int64_t srcNeed = static_cast<int64_t>(inC) * inH * inW;
    const int64_t wNeed = static_cast<int64_t>(outC) * inC * k * k;
    const int64_t dstNeed = static_cast<int64_t>(outC) * outH * outW;
    if (!has_len(env, srcArr, srcNeed) || !has_len(env, wArr, wNeed) ||
        !has_len(env, bArr, outC) || !has_len(env, dstArr, dstNeed)) {
        return JNI_FALSE;
    }

    auto* src = static_cast<const float*>(env->GetPrimitiveArrayCritical(srcArr, nullptr));
    auto* w = src ? static_cast<const float*>(env->GetPrimitiveArrayCritical(wArr, nullptr)) : nullptr;
    auto* b = w ? static_cast<const float*>(env->GetPrimitiveArrayCritical(bArr, nullptr)) : nullptr;
    auto* dst = b ? static_cast<float*>(env->GetPrimitiveArrayCritical(dstArr, nullptr)) : nullptr;

    jboolean ok = JNI_FALSE;
    if (src && w && b && dst) {
        std_conv_impl(src, inH, inW, inC, outC, k, stride, w, b, act, dst, outH, outW);
        ok = JNI_TRUE;
    }

    if (dst) env->ReleasePrimitiveArrayCritical(dstArr, dst, 0);
    if (b) env->ReleasePrimitiveArrayCritical(bArr, const_cast<float*>(b), JNI_ABORT);
    if (w) env->ReleasePrimitiveArrayCritical(wArr, const_cast<float*>(w), JNI_ABORT);
    if (src) env->ReleasePrimitiveArrayCritical(srcArr, const_cast<float*>(src), JNI_ABORT);
    return ok;
}
