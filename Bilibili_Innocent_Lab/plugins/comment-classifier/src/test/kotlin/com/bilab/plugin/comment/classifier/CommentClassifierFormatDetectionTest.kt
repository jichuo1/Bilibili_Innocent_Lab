// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.comment.classifier

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CommentClassifierFormatDetectionTest {

    @Test
    fun `detectFormat distinguishes OjinjinNet, MeguvizCAC v25 mgvz12, v03 loop, and v02`() {
        val root = Files.createTempDirectory("fmt_detect").toFile()
        try {
            val oj = File(root, "oj").apply { mkdirs() }
            File(oj, "model_int8.onnx").writeBytes(byteArrayOf(1))
            File(oj, "manifest.json").writeText("""{"name":"OjinjinNet","max_len":192}""")
            assertEquals(CommentModelFormat.OJINJIN, UnifiedCommentOrtClassifier.detectFormat(oj))

            val v25 = File(root, "v25").apply { mkdirs() }
            File(v25, "bundle_v12_prism_hybrid.mgvz").writeBytes(byteArrayOf(1))
            File(v25, "v230_r0_fp32.skel.onnx").writeBytes(byteArrayOf(1))
            File(v25, "v230_deep_fp32.skel.onnx").writeBytes(byteArrayOf(1))
            File(v25, "bili_zero_unk_wp_v210.json").writeText("{}")
            File(v25, "v212_meta_v22_fusion.onnx").writeBytes(byteArrayOf(1))
            File(v25, "manifest.json").writeText("""{"version":"v2.5.0-ApexPrism-Zenith","arch":"prism_electra_hybrid_tok12_engram_r0seam_12l_256_v240"}""")
            assertEquals(CommentModelFormat.CAC_V25_MGVZ12, UnifiedCommentOrtClassifier.detectFormat(v25))

            // Future v3.x MGVZ12 layout with custom/renamed bundle & skeleton filenames.
            val v30 = File(root, "v30").apply { mkdirs() }
            File(v30, "bundle_v30_prism.mgvz").writeBytes(byteArrayOf(1))
            File(v30, "v300_r0_fp32.skel.onnx").writeBytes(byteArrayOf(1))
            File(v30, "v300_deep_fp32.skel.onnx").writeBytes(byteArrayOf(1))
            File(v30, "tokenizer.json").writeText("{}")
            File(v30, "manifest.json").writeText("""{"version":"v3.0.0"}""")
            assertEquals(CommentModelFormat.CAC_V25_MGVZ12, UnifiedCommentOrtClassifier.detectFormat(v30))

            // Plugin manifest metadata bumped to 1.1.3 (versionCode = 6).
            val entryManifest = CommentClassifierPluginEntry().manifest
            assertEquals(6, entryManifest.versionCode)
            assertEquals("1.1.3", entryManifest.versionName)

            val v03 = File(root, "v03").apply { mkdirs() }
            File(v03, "prelude.onnx").writeBytes(byteArrayOf(1))
            File(v03, "core_step.onnx").writeBytes(byteArrayOf(1))
            File(v03, "manifest.json").writeText("""{"name":"MeguvizCAC","prelude_file":"prelude.onnx","core_file":"core_step.onnx"}""")
            assertEquals(CommentModelFormat.CAC_V03_LOOP, UnifiedCommentOrtClassifier.detectFormat(v03))

            val v02 = File(root, "v02").apply { mkdirs() }
            File(v02, "meguvizcac-v0.2-int8.onnx").writeBytes(byteArrayOf(1))
            File(v02, "manifest.json").writeText("""{"name":"MeguvizCAC","onnx_file":"meguvizcac-v0.2-int8.onnx"}""")
            assertEquals(CommentModelFormat.CAC_V02, UnifiedCommentOrtClassifier.detectFormat(v02))

            val classifier = UnifiedCommentOrtClassifier(
                mapOf(
                    "ojinjin_nano" to oj,
                    "ojinjin_pro" to oj,
                    "ojinjinnet_v1_4_0_pro" to oj,
                    "meguvizcac_v2_5_0_apexprism_zenith_bootable_v12" to v25,
                    "meguvizcac_v0_4_0_test" to v03,
                    "custom_local" to v02
                )
            )
            assertEquals(
                setOf(
                    "nano", "pro", "cascade", "ojinjin_nano", "ojinjin_pro", "ojinjinnet_v1_4_0_pro",
                    "meguvizcac_v2_5_0_apexprism_zenith_bootable_v12", "meguvizcac_v0_4_0_test", "custom_local"
                ),
                classifier.availableModes()
            )
        } finally {
            root.deleteRecursively()
        }
    }
}
