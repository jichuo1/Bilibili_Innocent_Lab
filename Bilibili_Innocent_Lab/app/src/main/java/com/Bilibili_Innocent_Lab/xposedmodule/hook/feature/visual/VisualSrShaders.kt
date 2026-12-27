// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later AND MIT
//
// Portions derived from MWSR (MoonlightWeb Super Resolution), MIT License,
// Copyright (c) 2026 Bruno Martin <brunoocto@gmail.com> (https://github.com/linckosz/moonlight-web),
// modified for GLES 3.00 es soft-tuning, highp gradient math, and normalized 1x sharpening.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleResourceLoader
import java.lang.ref.SoftReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.ln

/**
 * Per-frame precomputed MWSR (MoonlightWeb Super Resolution) coefficients.
 *
 * Soft-tuned defaults (`kgScale = 0.80f`, `klScale = 0.65f`) relax dark-stone/low-bitrate undershoot
 * observed on Bilibili 720p/1080p live-action streams while preserving crisp fine texture and
 * increasing VMAF-NEG / PSNR with lower temporal flicker.
 */
internal data class VisualSrMwsrParams(
    val kc: Float,
    val kg: Float,
    val kl: Float,
    val kwc: Float,
    val acrossX: Float,
    val acrossY: Float,
    val scaleX: Float,
    val scaleY: Float
) {
    companion object {
        const val SOFT_KG_SCALE = 0.80f
        const val SOFT_KL_SCALE = 0.65f
        const val SHARPEN_1X_GAIN = 0.30f

        fun compute(
            srcWidth: Int,
            srcHeight: Int,
            outWidth: Int,
            outHeight: Int,
            kgScale: Float = SOFT_KG_SCALE,
            klScale: Float = SOFT_KL_SCALE
        ): VisualSrMwsrParams {
            val scaleX = outWidth.toFloat() / srcWidth.toFloat()
            val scaleY = outHeight.toFloat() / srcHeight.toFloat()
            val smin = minOf(scaleX, scaleY)
            val sl = smin.coerceIn(1.07f, 4.0f)
            val x = ln(sl.toDouble())
            val base = 1.15
            val ramp = (ln(sl.toDouble() / (4.0 / 3.0)) / ln(2.0 / (4.0 / 3.0))).coerceIn(0.0, 1.0)
            val force = base + (1.35 - base) * ramp
            val strength = ((smin - 1.0f) / 0.07f).coerceIn(0.0f, 1.0f).toDouble()
            val kc = 0.6353583202388096 + x * (0.021845681633595574 + x * 0.12781268100437676)
            val kg = (-0.1288413863403059 + x * (2.5844683855070816 + x * -1.260092021482419)) *
                force * strength * kgScale.toDouble()
            val kr = 1.0071546009267338 + x * (-1.0209066704914191 + x * 0.5699605831985769)
            val kl = (0.33416994543071277 + x * (-0.2962022126856069 + x * 0.08628272130287401)) *
                force * klScale.toDouble()
            val kwc = 0.1 * strength
            return VisualSrMwsrParams(
                kc = kc.toFloat(),
                kg = kg.toFloat(),
                kl = kl.toFloat(),
                kwc = kwc.toFloat(),
                acrossX = (kr / srcWidth.toDouble()).toFloat(),
                acrossY = (kr / srcHeight.toDouble()).toFloat(),
                scaleX = scaleX,
                scaleY = scaleY
            )
        }
    }
}

/**
 * Core GLES 3.00 es shaders (plus ESSL 1.00 OES fallback) for zero-copy video super-resolution v1.2
 * and temporal anti-flicker. Kept compact (~5.5 KB) in DEX for zero-I/O startup while heavy
 * lazily-compiled anime CNN shaders live compressed in `bil_sr/anime_shaders.bin.gz`.
 *
 * Luma weights follow each upstream algorithm's native definition and must not be mixed across passes:
 * - MWSR: `vec3(0.25, 0.625, 0.125)` (upstream MoonlightWeb)
 * - Anime4K Clamp_Highlights: BT.601 `vec3(0.299, 0.587, 0.114)` (upstream Anime4K)
 * - CuNNy / ArtCNN / T1-Fast: BT.709 `vec3(0.2126, 0.7152, 0.0722)`
 *
 * Third-party license:
 * - MWSR (MoonlightWeb Super Resolution): MIT License, Copyright (c) 2026 Bruno Martin <brunoocto@gmail.com>
 *   (https://github.com/linckosz/moonlight-web).
 */
internal object VisualSrShaders {
    /** Fullscreen triangle vertex shader using `gl_VertexID` (requires zero VBO uploads). */
    const val FULLSCREEN_VERT = """#version 300 es
precision highp float;
out highp vec2 v_uv;
void main() {
    vec2 pos = vec2((gl_VertexID == 1) ? 3.0 : -1.0, (gl_VertexID == 2) ? 3.0 : -1.0);
    v_uv = pos * 0.5 + 0.5;
    gl_Position = vec4(pos, 0.0, 1.0);
}
"""

    /** ESSL 1.00 fullscreen triangle vertex shader paired with [OES_TO_2D_FRAG_ESSL1] on legacy GPUs. */
    const val FULLSCREEN_VERT_ESSL1 = """#version 100
precision highp float;
attribute vec2 a_pos;
varying highp vec2 v_uv;
void main() {
    v_uv = a_pos * 0.5 + 0.5;
    gl_Position = vec4(a_pos, 0.0, 1.0);
}
"""

    /** Converts decoder `samplerExternalOES` frame into an upright, crop-corrected 2D `RGBA8` texture. */
    const val OES_TO_2D_FRAG = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
in highp vec2 v_uv;
out vec4 fragColor;
uniform samplerExternalOES u_oes;
uniform highp mat4 u_tex_matrix;
void main() {
    highp vec2 tc = (u_tex_matrix * vec4(v_uv, 0.0, 1.0)).xy;
    fragColor = vec4(texture(u_oes, tc).rgb, 1.0);
}
"""

    /** ESSL 1.00 OES->2D fallback for GLES 3.0 drivers that expose only `GL_OES_EGL_image_external`. */
    const val OES_TO_2D_FRAG_ESSL1 = """#version 100
#extension GL_OES_EGL_image_external : require
precision mediump float;
varying highp vec2 v_uv;
uniform samplerExternalOES u_oes;
uniform highp mat4 u_tex_matrix;
void main() {
    highp vec2 tc = (u_tex_matrix * vec4(v_uv, 0.0, 1.0)).xy;
    gl_FragColor = vec4(texture2D(u_oes, tc).rgb, 1.0);
}
"""

    /** Clean bilinear passthrough blit when source resolution does not require upscaling. */
    const val BLIT_2D_FRAG = """#version 300 es
precision mediump float;
in highp vec2 v_uv;
out vec4 fragColor;
uniform sampler2D u_src;
void main() {
    fragColor = vec4(texture(u_src, v_uv).rgb, 1.0);
}
"""

    /**
     * Soft-tuned 1-Pass MWSR (MoonlightWeb Super Resolution) directional upscaler (MIT).
     * Includes flat-area 1-tap early exit and `highp` luma/gradient normalization to prevent FP16 flush-to-zero.
     */
    const val MWSR_UP_FRAG = """#version 300 es
precision mediump float;
in highp vec2 v_uv;
out vec4 fragColor;
uniform sampler2D u_src;
uniform highp vec2 u_src_size;
uniform highp vec2 u_src_pt;
uniform highp vec2 u_scale;
uniform highp vec4 u_mwsr_k0;
uniform highp vec2 u_mwsr_across;

const highp vec3 MWSR_LUMA = vec3(0.25, 0.625, 0.125);

vec3 mwsrS(highp vec2 uv) {
    return textureLod(u_src, uv, 0.0).rgb;
}

void main() {
    highp float kc = u_mwsr_k0.x;
    float kg = u_mwsr_k0.y;
    float kl = u_mwsr_k0.z;
    float kwc = u_mwsr_k0.w;

    highp vec2 uv = v_uv;
    highp vec2 sp = uv * u_src_size;
    highp vec2 f0 = floor(sp - 0.5);
    highp vec2 t = sp - 0.5 - f0;
    highp vec2 s = 1.0 - t;
    highp vec2 ku = kc * t * s;
    highp vec2 w12 = 1.0 + ku;
    highp vec2 p12 = (f0 + 0.5 + (t * t * (3.0 - 2.0 * t) + ku * s) / w12) * u_src_pt;
    vec3 rM = mwsrS(p12);

    highp vec2 dir = sign(vec2(dFdx(uv.x), dFdy(uv.y))) * u_scale;
    highp vec3 rMh = rM;
    highp float lM = dot(rMh, MWSR_LUMA);
    highp vec2 gM = vec2(dFdx(lM), dFdy(lM)) * dir;
    highp float g2 = dot(gM, gM);
    if (abs(gM.x) + abs(gM.y) < 0.005 || g2 < 1e-10) {
        fragColor = vec4(rM, 1.0);
        return;
    }

    highp vec2 p0 = (f0 - 0.5) * u_src_pt;
    highp vec2 p3 = (f0 + 2.5) * u_src_pt;
    vec3 rT = mwsrS(vec2(p12.x, p0.y));
    vec3 rL = mwsrS(vec2(p0.x, p12.y));
    vec3 rR = mwsrS(vec2(p3.x, p12.y));
    vec3 rB = mwsrS(vec2(p12.x, p3.y));
    highp vec2 dn = gM * inversesqrt(g2) * u_mwsr_across;
    vec3 ra = mwsrS(uv - dn);
    vec3 rb = mwsrS(uv + dn);

    vec2 kuM = vec2(ku);
    vec2 w12M = vec2(w12);
    vec2 sM = vec2(s);
    vec2 tM = vec2(t);
    vec3 K = (w12M.x * (w12M.y * rM - kuM.y * (sM.y * rT + tM.y * rB)) -
              w12M.y * kuM.x * (sM.x * rL + tM.x * rR)) / max(1.0 - kuM.x * kuM.y, 1e-4);
    vec3 D = K - 0.5 * (ra + rb);
    vec3 R = K + kg * D + kwc * (D - vec3(dot(D, MWSR_LUMA)));
    vec3 mn = min(rM, min(ra, rb));
    vec3 mx = max(rM, max(ra, rb));
    vec3 mg = (mx - mn) * kl;
    fragColor = vec4(clamp(R, max(mn - mg, vec3(0.0)), min(mx + mg, vec3(1.0))), 1.0);
}
"""

    /**
     * Single-pass 5-tap cross clamped MWSR sharpener (MIT) for 1x native 1080p live-action enhancement.
     * Uses normalized `v_uv` + `u_src_pt` so both exact 1:1 (`1920x1080->1920x1080`) and near-1:1
     * windows (`0.95 <= scale < 1.10`, e.g. cutout/split-screen surfaces) stay spatially aligned
     * with zero border smearing, cropping, or T1-Fast motion-gate drift.
     */
    const val MWSR_SHARPEN_1X_FRAG = """#version 300 es
precision mediump float;
in highp vec2 v_uv;
out vec4 fragColor;
uniform sampler2D u_src;
uniform highp vec2 u_src_pt;
uniform float u_gain;

void main() {
    vec3 b = texture(u_src, v_uv + vec2(0.0, -u_src_pt.y)).rgb;
    vec3 d = texture(u_src, v_uv + vec2(-u_src_pt.x, 0.0)).rgb;
    vec3 c = texture(u_src, v_uv).rgb;
    vec3 f = texture(u_src, v_uv + vec2(u_src_pt.x, 0.0)).rgb;
    vec3 h = texture(u_src, v_uv + vec2(0.0, u_src_pt.y)).rgb;
    vec3 mean = 0.25 * (b + d + f + h);
    vec3 lo = min(c, min(min(b, d), min(f, h)));
    vec3 hi = max(c, max(max(b, d), max(f, h)));
    fragColor = vec4(clamp(c + u_gain * (c - mean), lo, hi), 1.0);
}
"""

    /**
     * T1-Fast Temporal Anti-Flicker Stabilizer (1.26 ms @ 1080p on Adreno 650):
     * 5-tap cross YCoCg variance clipping + low-res source motion gate.
     * Eliminates 10-20% static/slow shimmer on compressed video with zero perceptible motion ghosting.
     */
    const val T1_FAST_ANTI_FLICKER_FRAG = """#version 300 es
precision mediump float;
in highp vec2 v_uv;
out vec4 fragColor;
uniform sampler2D u_curr;
uniform highp vec2 u_curr_pt;
uniform sampler2D u_prev;
uniform sampler2D u_lr_curr;
uniform sampler2D u_lr_prev;
uniform float u_alpha_max;
uniform float u_gamma;
uniform float u_sigma_m;

vec3 rgb2ycocg(vec3 c) {
    float co = c.r - c.b;
    float t  = c.b + 0.5 * co;
    float cg = c.g - t;
    return vec3(t + 0.5 * cg, co, cg);
}

vec3 ycocg2rgb(vec3 ycc) {
    float t = ycc.x - 0.5 * ycc.z;
    float g = ycc.z + t;
    float b = t - 0.5 * ycc.y;
    return clamp(vec3(b + ycc.y, g, b), 0.0, 1.0);
}

float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

void main() {
    vec3 c0 = rgb2ycocg(texture(u_curr, v_uv).rgb);
    vec3 c1 = rgb2ycocg(texture(u_curr, v_uv + vec2(-u_curr_pt.x, 0.0)).rgb);
    vec3 c2 = rgb2ycocg(texture(u_curr, v_uv + vec2( u_curr_pt.x, 0.0)).rgb);
    vec3 c3 = rgb2ycocg(texture(u_curr, v_uv + vec2(0.0, -u_curr_pt.y)).rgb);
    vec3 c4 = rgb2ycocg(texture(u_curr, v_uv + vec2(0.0,  u_curr_pt.y)).rgb);
    vec3 mean = (c0 + c1 + c2 + c3 + c4) * 0.2;
    vec3 m2 = (c0 * c0 + c1 * c1 + c2 * c2 + c3 * c3 + c4 * c4) * 0.2;
    vec3 stdv = sqrt(max(m2 - mean * mean, vec3(0.0)));

    vec3 hist = rgb2ycocg(texture(u_prev, v_uv).rgb);
    vec3 histClip = clamp(hist, mean - u_gamma * stdv, mean + u_gamma * stdv);

    float diff = abs(luma(texture(u_lr_curr, v_uv).rgb) - luma(texture(u_lr_prev, v_uv).rgb));
    float ratio = diff / max(u_sigma_m, 1e-4);
    float alpha = u_alpha_max * exp(-0.5 * ratio * ratio);

    fragColor = vec4(ycocg2rgb(mix(c0, histClip, alpha)), 1.0);
}
"""
}

/**
 * Lazy, integrity-verified loader for the gzip-compressed anime CNN shader bundle packaged at
 * `bil_sr/anime_shaders.bin.gz` (moving ~291 KB of GLSL string literals out of DEX).
 *
 * Uses [ModuleResourceLoader.readGzipBytes] (safe under JVM, LSPosed, and `InMemoryDexClassLoader`)
 * and caches parsed sources behind a [SoftReference] so Java heap can be reclaimed after GL program
 * compilation completes.
 */
internal object VisualSrAnimeShaderBundle {
    const val RESOURCE_PATH = "bil_sr/anime_shaders.bin.gz"
    const val MAX_DECOMPRESSED_BYTES = 512 * 1024
    const val EXPECTED_ENTRY_COUNT = 24
    const val EXPECTED_RAW_SHA256 = "78db9a48ed9d1a2306826d7dc32d5b95920e6c2377561527320255586b7c1903"

    private const val MAGIC = 0x31485342 // "BSH1" little-endian
    private const val VERSION = 1

    private val lock = Any()
    private var cached: SoftReference<Map<String, String>>? = null

    fun loadAllOrNull(
        classLoader: ClassLoader? = VisualSrAnimeShaderBundle::class.java.classLoader
    ): Map<String, String>? {
        synchronized(lock) {
            cached?.get()?.let { return it }
            val parsed = runCatching {
                val raw = ModuleResourceLoader.readGzipBytes(
                    entryPath = RESOURCE_PATH,
                    maxDecompressedBytes = MAX_DECOMPRESSED_BYTES,
                    fallbackClassLoader = classLoader
                ) ?: return null
                parseAndVerify(raw)
            }.getOrNull() ?: return null
            cached = SoftReference(parsed)
            return parsed
        }
    }

    fun getOrNull(key: String): String? = loadAllOrNull()?.get(key)

    fun require(key: String): String =
        checkNotNull(getOrNull(key)) { "Missing bundled SR shader entry: $key ($RESOURCE_PATH)" }

    fun loadGroupOrNull(keys: Array<String>): Array<String>? {
        val map = loadAllOrNull() ?: return null
        val out = Array(keys.size) { idx -> map[keys[idx]] ?: return null }
        return out
    }

    internal fun parseAndVerify(raw: ByteArray): Map<String, String> {
        require(raw.size in 8..MAX_DECOMPRESSED_BYTES) { "Invalid shader bundle size: ${raw.size}" }
        val actualSha256 = sha256Hex(raw)
        require(actualSha256 == EXPECTED_RAW_SHA256) {
            "Shader bundle SHA-256 mismatch: $actualSha256"
        }
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val magic = bb.int
        require(magic == MAGIC) { "Invalid shader bundle magic" }
        val version = bb.short.toInt() and 0xFFFF
        require(version == VERSION) { "Unsupported shader bundle version: $version" }
        val count = bb.short.toInt() and 0xFFFF
        require(count == EXPECTED_ENTRY_COUNT) { "Unexpected shader bundle entry count: $count" }
        val entries = LinkedHashMap<String, String>(count)
        for (i in 0 until count) {
            require(bb.remaining() >= 6) { "Truncated shader entry header at $i" }
            val keyLen = bb.short.toInt() and 0xFFFF
            val bodyLen = bb.int
            require(keyLen in 1..256 && bodyLen in 1..MAX_DECOMPRESSED_BYTES) {
                "Invalid shader entry lengths at $i: key=$keyLen body=$bodyLen"
            }
            require(bb.remaining() >= keyLen + bodyLen) { "Truncated shader entry body at $i" }
            val keyBytes = ByteArray(keyLen).also { bb.get(it) }
            val bodyBytes = ByteArray(bodyLen).also { bb.get(it) }
            val key = String(keyBytes, Charsets.UTF_8)
            val body = String(bodyBytes, Charsets.UTF_8)
            require(entries.put(key, body) == null) { "Duplicate shader bundle key: $key" }
        }
        require(!bb.hasRemaining()) { "Trailing bytes in shader bundle: ${bb.remaining()}" }
        return entries
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v ushr 4])
            sb.append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    private val HEX = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')
}
