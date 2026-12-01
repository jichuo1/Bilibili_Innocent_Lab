package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.conflict.FeatureSuppressionRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.ContentFilterPipeline
import com.bilab.plugin.api.spi.DanmakuBatchFilter
import com.bilab.plugin.api.spi.DanmakuBatchView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginCapabilitySnapshotTest {
    @Test
    fun suppressionStaysPublishedUntilTheLastOwnerReleases() {
        val registry = FeatureSuppressionRegistry()
        val feature = "free_copy.comment"
        val first = requireNotNull(registry.suppress(feature, "plugin.first"))
        val second = requireNotNull(registry.suppress(feature, "plugin.second"))
        requireNotNull(registry.suppress("free_copy.description", "plugin.second"))

        assertTrue(registry.releaseLease(first.leaseId))
        assertTrue(registry.isSuppressed(feature))
        assertEquals(setOf("plugin.second"), registry.activeOwners(feature))
        assertFalse(registry.releaseLease(first.leaseId))
        assertTrue(registry.releaseLease(second.leaseId))
        assertFalse(registry.isSuppressed(feature))
        assertTrue(registry.isSuppressed("free_copy.description"))
        registry.clear()
        assertFalse(registry.isSuppressed("free_copy.description"))

        requireNotNull(registry.suppress(feature, "plugin.first"))
        requireNotNull(registry.suppress(feature, "plugin.second"))
        assertEquals(1, registry.releaseAllForPlugin("plugin.first"))
        assertTrue(registry.isSuppressed(feature))
        assertEquals(1, registry.releaseAllForPlugin("plugin.second"))
        assertFalse(registry.isSuppressed(feature))
    }

    @Test
    fun publishedDanmakuFiltersKeepOrderAcrossRegistrationAndUnregistration() {
        val pipeline = ContentFilterPipeline()
        val first = recolor(1)
        val second = recolor(2)
        val last = recolor(3)
        val firstHandle = pipeline.registerDanmakuBatchFilter("plugin.first", first)
        pipeline.registerDanmakuBatchFilter("plugin.second", second)
        pipeline.registerDanmakuBatchFilter("plugin.first", last)
        val previous = pipeline.danmakuFiltersSnapshot()
        val actions = ByteArray(1)
        val colors = IntArray(1)

        assertTrue(pipeline.applyDanmakuBatchFilters(oneDanmaku, actions, colors))
        assertEquals(3, colors.single())
        pipeline.unregisterPlugin("plugin.first")
        firstHandle.close()
        assertEquals(listOf(first, second, last), previous)
        assertEquals(listOf(second), pipeline.danmakuFiltersSnapshot())
        assertTrue(pipeline.applyDanmakuBatchFilters(oneDanmaku, actions, colors))
        assertEquals(2, colors.single())
        pipeline.clear()
        assertFalse(pipeline.hasDanmakuFilters())
        assertTrue(pipeline.danmakuFiltersSnapshot().isEmpty())
    }

    private fun recolor(color: Int) = object : DanmakuBatchFilter {
        override fun filterBatch(view: DanmakuBatchView, actionsOut: ByteArray, colorsOut: IntArray): Boolean {
            actionsOut[0] = DanmakuBatchFilter.ACTION_RECOLOR
            colorsOut[0] = color
            return true
        }
    }

    private val oneDanmaku = object : DanmakuBatchView {
        override val count = 1
        override fun weightAt(index: Int) = 0
        override fun hasWeightAt(index: Int) = false
        override fun colorAt(index: Int) = 0
        override fun isColorfulAt(index: Int) = false
        override fun contentAt(index: Int) = ""
        override fun senderHashAt(index: Int) = ""
    }
}
