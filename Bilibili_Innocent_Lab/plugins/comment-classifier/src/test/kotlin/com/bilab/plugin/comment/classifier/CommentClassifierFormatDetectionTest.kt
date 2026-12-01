package com.bilab.plugin.comment.classifier

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CommentClassifierFormatDetectionTest {

    @Test
    fun `detectFormat distinguishes OjinjinNet, MeguvizCAC v03 loop, and v02`() {
        val root = Files.createTempDirectory("fmt_detect").toFile()
        try {
            val oj = File(root, "oj").apply { mkdirs() }
            File(oj, "model_int8.onnx").writeBytes(byteArrayOf(1))
            File(oj, "manifest.json").writeText("""{"name":"OjinjinNet","max_len":192}""")
            assertEquals(CommentModelFormat.OJINJIN, UnifiedCommentOrtClassifier.detectFormat(oj))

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
                    "meguvizcac_v0_4_0_test" to v03,
                    "custom_local" to v02
                )
            )
            assertEquals(
                setOf("nano", "pro", "cascade", "ojinjin_nano", "ojinjin_pro", "ojinjinnet_v1_4_0_pro", "meguvizcac_v0_4_0_test", "custom_local"),
                classifier.availableModes()
            )
        } finally {
            root.deleteRecursively()
        }
    }
}
