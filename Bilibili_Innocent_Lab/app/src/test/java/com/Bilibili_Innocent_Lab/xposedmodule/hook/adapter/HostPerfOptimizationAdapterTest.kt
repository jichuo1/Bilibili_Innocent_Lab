// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import android.content.Context
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapterTest
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.HostPerfOptimizationAdapter.Family
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistEngine
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.testsupport.TestRenamingClassLoader
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

@Suppress("unused", "UNUSED_PARAMETER")
class HostPerfOptimizationAdapterTest {

    // --- Template stubs renamed into realistic host classes (both package-scoped and R8 root-flattened) ---

    interface StubIDownloader
    interface StubGameDownloadService
    interface StubGAdDownload
    open class StubBaseRecord
    interface StubAdReportInfo
    class StubExtraParams
    class StubMotion
    class StubAdAlarmEvent
    interface StubReportPreset
    class StubFastJsonObject
    class StubExecutor
    class StubObfCallback
    class StubQueueInternal

    class StubKDownloaderProvider1 {
        companion object {
            @JvmStatic
            fun provideIDownloader(primary: StubIDownloader): StubIDownloader = primary
        }
    }

    class StubKDownloaderProvider2 {
        companion object {
            @JvmStatic
            fun provideIDownloader(primary: StubIDownloader, fallback: StubIDownloader): StubIDownloader = primary
        }
    }

    class StubGameDownloadClient : StubGameDownloadService {
        fun actionAutoResumeDownload(context: Context) {}
        fun isServiceBound(): Boolean = false
    }

    class StubGameDownloadWrong {
        fun actionAutoResumeDownload(context: Context) {}
        fun isServiceBound(): Boolean = false
    }

    class StubAdApkDownloadHelper : StubGAdDownload {
        fun updateMaxTask(context: Context) {}
        fun init(context: Context, apk: Any?, extra: Any?) {}
        companion object {
            @JvmStatic
            fun c(context: Context) {}
        }
    }

    class StubFeeMmaProcessorModern {
        fun d(record: StubBaseRecord, cb: StubObfCallback) {}
    }

    class StubFeeMmaProcessorLegacy {
        private fun q(record: StubBaseRecord, cb: StubObfCallback) {}
        private fun r(record: StubBaseRecord, cb: StubObfCallback) {}
    }

    abstract class StubFeeMmaBaseReporter {
        fun b(event: StubAdAlarmEvent, code: Int, msg: String, record: StubBaseRecord) {}
        fun j(record: StubBaseRecord, cb: StubObfCallback) {}
        fun h(maxCount: Int) {}
        abstract fun doReport(record: StubBaseRecord)
    }

    class StubFeeMmaFacadeStatic {
        companion object {
            @JvmStatic
            fun i(info: StubAdReportInfo, extra: StubExtraParams): Boolean = false

            @JvmStatic
            fun e(info: StubAdReportInfo, motion: StubMotion, urls: List<*>, tag: String) {}
        }
    }

    class StubFeeMmaFacadeInstance {
        private fun w(info: StubAdReportInfo, extra: StubExtraParams): Boolean = false
        private fun l(info: StubAdReportInfo, motion: StubMotion, urls: List<*>, tag: String) {}
    }

    class StubAdUiDispatcher {
        companion object {
            @JvmStatic
            fun e(event: String, preset: StubReportPreset, creator: Function1<Any?, Any?>) {}

            @JvmStatic
            fun c(event: String, preset: StubReportPreset, extra: StubExtraParams) {}

            @JvmStatic
            fun `e$default`(
                event: String,
                preset: StubReportPreset,
                creator: Function1<Any?, Any?>,
                mask: Int,
                marker: Any?
            ) {}
        }
    }

    object StubAdUiQueueValid {
        @JvmField
        val flushing: AtomicBoolean = AtomicBoolean(false)

        @JvmField
        var maxBatch: Int = 10

        @JvmField
        val store: StubQueueInternal = StubQueueInternal()

        @JvmStatic
        fun d(payload: StubFastJsonObject) {}

        @JvmStatic
        fun f(force: Boolean) {}
    }

    object StubAdUiQueueInvalidDecoy {
        @JvmField
        val flag: AtomicBoolean = AtomicBoolean(false)

        @JvmStatic
        fun d(payload: StubFastJsonObject) {}

        @JvmStatic
        fun f(force: Boolean) {}
    }

    private fun buildHostLoader(extraTemplates: Map<String, Class<*>> = emptyMap()): TestRenamingClassLoader {
        val baseTemplates = mapOf(
            HostPerfOptimizationAdapter.KDOWNLOADER_INTERFACE to StubIDownloader::class.java,
            HostPerfOptimizationAdapter.GAME_DOWNLOAD_SERVICE_INTERFACE to StubGameDownloadService::class.java,
            HostPerfOptimizationAdapter.GAD_DOWNLOAD_INTERFACE to StubGAdDownload::class.java,
            HostPerfOptimizationAdapter.FEE_MMA_BASE_RECORD to StubBaseRecord::class.java,
            HostPerfOptimizationAdapter.AD_REPORT_INFO to StubAdReportInfo::class.java,
            HostPerfOptimizationAdapter.AD_EXTRA_PARAMS to StubExtraParams::class.java,
            HostPerfOptimizationAdapter.AD_MOTION to StubMotion::class.java,
            HostPerfOptimizationAdapter.AD_ALARM_EVENT to StubAdAlarmEvent::class.java,
            HostPerfOptimizationAdapter.AD_REPORT_PRESET to StubReportPreset::class.java,
            HostPerfOptimizationAdapter.FASTJSON_OBJECT to StubFastJsonObject::class.java,
            HostPerfOptimizationAdapter.AD_EXECUTOR to StubExecutor::class.java,
            "te.d" to StubObfCallback::class.java,
            "ue.a" to StubQueueInternal::class.java
        )
        val allTemplates = baseTemplates + extraTemplates
        val replacements = allTemplates.entries.associate { (target, template) ->
            template.name.replace('.', '/') to target.replace('.', '/')
        }
        return TestRenamingClassLoader(
            parent = javaClass.classLoader!!,
            templates = allTemplates,
            replacements = replacements
        )
    }

    @Test
    fun pointsJsonRoundTripValidationAndMerge() {
        val full = HostPerfOptimizationPoints(
            kdownloaderProvider = "z811",
            gameDownloadClient = "ira0",
            adApkDownloadHelper = "kx9",
            feeMmaProcessor = "com.bilibili.ad.core.report.fee_mma.k",
            feeMmaFacade = "com.bilibili.ad.core.report.fee_mma.b",
            feeMmaBaseReporter = "com.bilibili.ad.core.report.fee_mma.a",
            adUiEventDispatcher = "rcz2",
            adUiEventQueue = "qdz2"
        )
        assertFalse(full.isEmpty())
        assertTrue(full.isStructurallyValid())
        assertEquals(full, HostPerfOptimizationPoints.fromJson(JSONObject(full.toJson().toString())))

        val partial = HostPerfOptimizationPoints(kdownloaderProvider = "kntr.base.downloader.u")
        assertEquals(partial, HostPerfOptimizationPoints.fromJson(JSONObject(partial.toJson().toString())))
        assertNull(HostPerfOptimizationPoints.fromJson(JSONObject()))

        // Strict JSON rejection on null, non-string, foreign non-root package, system class, or anonymous class
        assertNull(HostPerfOptimizationPoints.fromJson(full.toJson().put(Family.KDOWNLOADER_PROVIDER.jsonKey, JSONObject.NULL)))
        assertNull(HostPerfOptimizationPoints.fromJson(full.toJson().put(Family.KDOWNLOADER_PROVIDER.jsonKey, 123)))
        assertNull(HostPerfOptimizationPoints.fromJson(full.toJson().put(Family.KDOWNLOADER_PROVIDER.jsonKey, "com.evil.Fake")))
        assertNull(HostPerfOptimizationPoints.fromJson(full.toJson().put(Family.FEE_MMA_PROCESSOR.jsonKey, "java.lang.String")))
        assertNull(HostPerfOptimizationPoints.fromJson(full.toJson().put(Family.AD_UI_EVENT_DISPATCHER.jsonKey, "te.g\$1")))

        // Allowed owner boundaries: package-scoped + R8 root-flattened accepted, foreign/system/anonymous rejected
        assertTrue(HostPerfOptimizationAdapter.allowedOwnerName(Family.KDOWNLOADER_PROVIDER, "kntr.base.downloader.u"))
        assertTrue(HostPerfOptimizationAdapter.allowedOwnerName(Family.KDOWNLOADER_PROVIDER, "z811"))
        assertFalse(HostPerfOptimizationAdapter.allowedOwnerName(Family.KDOWNLOADER_PROVIDER, "com.other.u"))
        assertTrue(HostPerfOptimizationAdapter.allowedOwnerName(Family.GAME_DOWNLOAD_CLIENT, "com.bilibili.game.a"))
        assertTrue(HostPerfOptimizationAdapter.allowedOwnerName(Family.GAME_DOWNLOAD_CLIENT, "ira0"))
        assertFalse(HostPerfOptimizationAdapter.allowedOwnerName(Family.GAME_DOWNLOAD_CLIENT, "android.app.Activity"))
        assertTrue(HostPerfOptimizationAdapter.allowedOwnerName(Family.AD_APK_DOWNLOAD_HELPER, "com.bilibili.ad.core.apkdownload.s"))
        assertTrue(HostPerfOptimizationAdapter.allowedOwnerName(Family.AD_APK_DOWNLOAD_HELPER, "kx9"))
        assertTrue(HostPerfOptimizationAdapter.allowedOwnerName(Family.AD_UI_EVENT_QUEUE, "ue.b"))
        assertTrue(HostPerfOptimizationAdapter.allowedOwnerName(Family.AD_UI_EVENT_QUEUE, "qdz2"))
        assertFalse(HostPerfOptimizationAdapter.allowedOwnerName(Family.AD_UI_EVENT_QUEUE, "ue.b\$1"))
        assertFalse(HostPerfOptimizationAdapter.allowedOwnerName(Family.AD_UI_EVENT_QUEUE, "kotlin.Unit"))

        // AdaptResult JSON round-trip and legacy cache backward compatibility
        val base = VersionAdapterTest().result()
        val withPerf = base.copy(hostPerfOpt = full)
        val restored = requireNotNull(AdaptResult.fromJson(JSONObject(withPerf.toJson().toString())))
        assertEquals(full, restored.hostPerfOpt)

        val legacyJson = JSONObject(withPerf.toJson().toString()).apply { remove("host_perf_opt") }
        val legacyRestored = requireNotNull(AdaptResult.fromJson(legacyJson))
        assertNull(legacyRestored.hostPerfOpt)

        // Merge preserves cached fields when live only refreshed a subset
        val merged = requireNotNull(
            HostPerfOptimizationAdapter.merge(
                live = HostPerfOptimizationPoints(kdownloaderProvider = "waz0"),
                cached = full
            )
        )
        assertEquals("waz0", merged.kdownloaderProvider)
        assertEquals("ira0", merged.gameDownloadClient)
        assertEquals("qdz2", merged.adUiEventQueue)
    }

    @Test
    fun runtimeAbiVerificationAcrossLegacyModernAndR8RootFlattenedShapes() {
        val loader = buildHostLoader(
            mapOf(
                "kntr.base.downloader.u" to StubKDownloaderProvider1::class.java,
                "z811" to StubKDownloaderProvider2::class.java,
                "ira0" to StubGameDownloadClient::class.java,
                "com.bilibili.game.wrong" to StubGameDownloadWrong::class.java,
                "kx9" to StubAdApkDownloadHelper::class.java,
                "com.bilibili.ad.core.report.fee_mma.m" to StubFeeMmaProcessorModern::class.java,
                "com.bilibili.ad.core.report.fee_mma.n" to StubFeeMmaProcessorLegacy::class.java,
                "com.bilibili.ad.core.report.fee_mma.a" to StubFeeMmaBaseReporter::class.java,
                "com.bilibili.ad.core.report.fee_mma.d" to StubFeeMmaFacadeStatic::class.java,
                "com.bilibili.ad.core.report.fee_mma.legacy" to StubFeeMmaFacadeInstance::class.java,
                "rcz2" to StubAdUiDispatcher::class.java,
                "qdz2" to StubAdUiQueueValid::class.java,
                "ue.decoy" to StubAdUiQueueInvalidDecoy::class.java
            )
        )

        for (family in Family.entries) {
            assertTrue("Expected $family applicable", HostPerfOptimizationAdapter.applicable(loader, family))
        }

        // 1-param and 2-param provideIDownloader (both package-scoped and R8 root-flattened)
        val kdl1 = loader.loadClass("kntr.base.downloader.u")
        val kdl2 = loader.loadClass("z811")
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.KDOWNLOADER_PROVIDER, kdl1))
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.KDOWNLOADER_PROVIDER, kdl2))
        val iDownloader = loader.loadClass(HostPerfOptimizationAdapter.KDOWNLOADER_INTERFACE)
        assertEquals(1, HostPerfOptimizationAdapter.findProvideIDownloaderMethod(kdl1, iDownloader)?.parameterCount)
        assertEquals(2, HostPerfOptimizationAdapter.findProvideIDownloaderMethod(kdl2, iDownloader)?.parameterCount)

        // Game download client requires IDownloadService implementation
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.GAME_DOWNLOAD_CLIENT, loader.loadClass("ira0")))
        assertFalse(HostPerfOptimizationAdapter.verify(loader, Family.GAME_DOWNLOAD_CLIENT, loader.loadClass("com.bilibili.game.wrong")))

        // Ad APK download helper (R8 root-flattened)
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.AD_APK_DOWNLOAD_HELPER, loader.loadClass("kx9")))

        // Fee MMA processor accepts both 8.97-9.25 (single d) and 8.84-8.94 (private q/r) while rejecting BaseReporter
        val procModern = loader.loadClass("com.bilibili.ad.core.report.fee_mma.m")
        val procLegacy = loader.loadClass("com.bilibili.ad.core.report.fee_mma.n")
        val baseReporter = loader.loadClass("com.bilibili.ad.core.report.fee_mma.a")
        val baseRecord = loader.loadClass(HostPerfOptimizationAdapter.FEE_MMA_BASE_RECORD)
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.FEE_MMA_PROCESSOR, procModern))
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.FEE_MMA_PROCESSOR, procLegacy))
        assertFalse(HostPerfOptimizationAdapter.verify(loader, Family.FEE_MMA_PROCESSOR, baseReporter))
        assertEquals(1, HostPerfOptimizationAdapter.findFeeMmaDispatchMethods(procModern, baseRecord).size)
        assertEquals(2, HostPerfOptimizationAdapter.findFeeMmaDispatchMethods(procLegacy, baseRecord).size)

        // Abstract BaseReporter passes FEE_MMA_BASE_REPORTER verification
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.FEE_MMA_BASE_REPORTER, baseReporter))

        // Facade passes both static (8.97-9.25) and non-static private (8.84-8.94) shapes
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.FEE_MMA_FACADE, loader.loadClass("com.bilibili.ad.core.report.fee_mma.d")))
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.FEE_MMA_FACADE, loader.loadClass("com.bilibili.ad.core.report.fee_mma.legacy")))

        // Ad UI event dispatcher verifies and filters out Kotlin $default bridge
        val dispatcher = loader.loadClass("rcz2")
        val preset = loader.loadClass(HostPerfOptimizationAdapter.AD_REPORT_PRESET)
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.AD_UI_EVENT_DISPATCHER, dispatcher))
        val dispatchMethods = HostPerfOptimizationAdapter.findAdUiDispatcherMethods(dispatcher, preset)
        assertEquals(setOf("e", "c"), dispatchMethods.map { it.name }.toSet())

        // Ad UI event queue accepts valid 4-field structure and rejects decoy with missing fields
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.AD_UI_EVENT_QUEUE, loader.loadClass("qdz2")))
        assertFalse(HostPerfOptimizationAdapter.verify(loader, Family.AD_UI_EVENT_QUEUE, loader.loadClass("ue.decoy")))

        // locate() selects unique verified owner and rejects ambiguous multi-owner candidates
        val session = DexAssistSession(
            DexAssistEngine { req ->
                when (req.query) {
                    Family.FEE_MMA_PROCESSOR.query -> DexAssistResult.Candidates(
                        methods = emptyList(),
                        classes = listOf(baseReporter, procModern)
                    )
                    Family.AD_UI_EVENT_QUEUE.query -> DexAssistResult.Candidates(
                        methods = emptyList(),
                        classes = listOf(loader.loadClass("ue.decoy"), loader.loadClass("qdz2"))
                    )
                    Family.KDOWNLOADER_PROVIDER.query -> DexAssistResult.Candidates(
                        methods = emptyList(),
                        classes = listOf(kdl1, kdl2) // two distinct valid owners -> ambiguous, must reject
                    )
                    else -> DexAssistResult.Unavailable(DexAssistResult.Reason.NO_MATCH)
                }
            },
            listOf("/base.apk"),
            loader,
            setOf(Family.FEE_MMA_PROCESSOR.query, Family.AD_UI_EVENT_QUEUE.query, Family.KDOWNLOADER_PROVIDER.query)
        )
        val located = requireNotNull(
            HostPerfOptimizationAdapter.locate(
                loader = loader,
                session = session,
                enabled = true,
                cached = null,
                planned = setOf(Family.FEE_MMA_PROCESSOR, Family.AD_UI_EVENT_QUEUE, Family.KDOWNLOADER_PROVIDER)
            )
        )
        assertEquals("com.bilibili.ad.core.report.fee_mma.m", located.feeMmaProcessor)
        assertEquals("qdz2", located.adUiEventQueue)
        assertNull("Ambiguous dual valid providers must not be guessed", located.kdownloaderProvider)
        assertNotNull(HostPerfOptimizationAdapter.resolveClass(loader, Family.FEE_MMA_PROCESSOR, located))
        assertNotNull(HostPerfOptimizationAdapter.resolveClass(loader, Family.AD_UI_EVENT_QUEUE, located))
        assertTrue(
            Family.FEE_MMA_PROCESSOR !in HostPerfOptimizationAdapter.planned(
                loader,
                located,
                attemptedMissing = emptySet(),
                enabled = true
            )
        )
    }
}
