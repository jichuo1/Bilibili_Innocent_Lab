// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * 插帧模型的唯一规格：RIFE v4.22 Lite（ncnn 转换版），按固定大小与 SHA-256 校验。
 * 用户在模块设置中主动下载权重，
 * 来源固定为 nihui/rife-ncnn-vulkan 的指定提交，下载后写入 LSPosed 远程文件，宿主进程再复制到自身私有目录。
 */
internal object FrameModelSpec {
    const val NAME = "rife-v4.22-lite"
    const val SOURCE_COMMIT = "ad851b02847f180dc63b0c04dc1ac381196f7736"
    private const val SOURCE_BASE =
        "https://raw.githubusercontent.com/nihui/rife-ncnn-vulkan/$SOURCE_COMMIT/models/rife-v4.22-lite/"

    data class Part(val fileName: String, val size: Int, val sha256: String) {
        /** LSPosed 远程文件名：扁平、带模型名，避免与其他远程文件冲突。 */
        val remoteName: String get() = "frame_model_${NAME.replace('.', '_').replace('-', '_')}_$fileName"
        val sourceUrl: String get() = SOURCE_BASE + fileName
    }

    val PARAM = Part("flownet.param", 28_965, "091119e19a5891a5477de8f90b3c9e979baece5ee57c27d4e4138a6cc2552cc3")
    val WEIGHTS = Part("flownet.bin", 9_759_728, "792da5d62937199886bf8bb781ab8e0eddf663854d57e4a43cd7b32e4e81b29b")
    val PARTS = listOf(PARAM, WEIGHTS)

    // 仅用于识别旧版已安装插件（rife-v4.6）并引导升级以及清理遗留本地缓存，永不下载或加载。
    const val LEGACY_V46_NAME = "rife-v4.6"
    private const val LEGACY_V46_PARAM_SIZE = 16_532L
    private const val LEGACY_V46_PARAM_SHA256 = "724569596bcd1e7b9fa50455c604777ebed99746d2ef40aa86e31b5725f1053c"
    private const val LEGACY_V46_WEIGHTS_SIZE = 10_614_320L
    private const val LEGACY_V46_WEIGHTS_SHA256 = "f334ed2260149ce0188a6dcf049844e8b0cdd912e01cbcfb63553157d2508958"
    val LEGACY_CACHE_DIR_NAMES: Set<String> = setOf(LEGACY_V46_NAME)

    fun isLegacyV46ModelEntry(size: Long, sha256: String): Boolean {
        val normalized = sha256.lowercase()
        return (size == LEGACY_V46_PARAM_SIZE && normalized == LEGACY_V46_PARAM_SHA256) ||
            (size == LEGACY_V46_WEIGHTS_SIZE && normalized == LEGACY_V46_WEIGHTS_SHA256)
    }

    fun matchesLegacyV46File(file: File): Boolean {
        if (!file.isFile) return false
        val size = file.length()
        if (size != LEGACY_V46_PARAM_SIZE && size != LEGACY_V46_WEIGHTS_SIZE) return false
        val expectedSha = if (size == LEGACY_V46_PARAM_SIZE) LEGACY_V46_PARAM_SHA256 else LEGACY_V46_WEIGHTS_SHA256
        return runCatching {
            file.inputStream().buffered().use { input ->
                matches(Part(file.name, size.toInt(), expectedSha), input)
            }
        }.getOrDefault(false)
    }

    /** 流式读取并校验大小与哈希；超出声明大小立即失败。 */
    fun matches(part: Part, input: InputStream, sink: ((ByteArray, Int) -> Unit)? = null): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val chunk = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val count = input.read(chunk)
            if (count < 0) break
            total += count
            if (total > part.size) return false
            digest.update(chunk, 0, count)
            sink?.invoke(chunk, count)
        }
        return total == part.size.toLong() && hex(digest.digest()) == part.sha256
    }

    fun matches(part: Part, file: File): Boolean =
        file.isFile && file.length() == part.size.toLong() && runCatching { file.inputStream().buffered().use { matches(part, it) } }.getOrDefault(false)

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
