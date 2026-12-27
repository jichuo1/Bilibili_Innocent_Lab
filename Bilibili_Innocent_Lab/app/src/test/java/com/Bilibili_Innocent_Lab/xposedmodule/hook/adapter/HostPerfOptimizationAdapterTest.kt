// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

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
    open class StubBaseRecord
    interface StubAdReportInfo
    class StubExtraParams
    class StubMotion
    class StubAdAlarmEvent
    interface StubReportPreset
    class StubFastJsonObject
    class StubExecutor {
        fun post(type: Int, task: Runnable) {}
    }
    class StubExecutorWithoutPost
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

    class StubFeeMmaProcessorModern {
        fun d(record: StubBaseRecord, cb: StubObfCallback) {}
        fun b(
            flag: Boolean,
            url: String,
            p2: Any?,
            p3: Any?,
            p4: Any?,
            p5: Any?,
            p6: Any?,
            p7: Any?,
            p8: Any?
        ) {}
    }

    class StubFeeMmaProcessorLegacy {
        private fun q(record: StubBaseRecord, cb: StubObfCallback) {}
        private fun r(record: StubBaseRecord, cb: StubObfCallback) {}
        private fun a(
            flag: Boolean,
            url: String,
            p2: Any?,
            p3: Any?,
            p4: Any?,
            p5: Any?,
            p6: Any?,
            p7: Any?,
            p8: Any?
        ) {}
    }

    class StubFeeMmaProcessorWithoutContentBuilder {
        fun d(record: StubBaseRecord, cb: StubObfCallback) {}
    }

    abstract class StubFeeMmaBaseReporter {
        fun b(event: StubAdAlarmEvent, code: Int, msg: String, record: StubBaseRecord) {}
        fun j(record: StubBaseRecord, cb: StubObfCallback) {}
        fun h(maxCount: Int) {}
        abstract fun doReport(record: StubBaseRecord)
    }

    class StubFeeMmaBaseReporterConcreteSubclass : StubFeeMmaBaseReporter() {
        fun k(record: StubBaseRecord, cb: StubObfCallback) {}
        fun b(
            flag: Boolean,
            url: String,
            p2: Any?,
            p3: Any?,
            p4: Any?,
            p5: Any?,
            p6: Any?,
            p7: Any?,
            p8: Any?
        ) {}
        override fun doReport(record: StubBaseRecord) {}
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
            fun g(event: String, preset: StubReportPreset, immediate: Boolean, creator: Function1<Any?, Any?>) {}

            @JvmStatic
            fun unrelated(event: String, preset: StubReportPreset, arbitrary: Any) {}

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

    object StubAdUiQueueExpandedFields {
        @JvmField
        val flushing: AtomicBoolean = AtomicBoolean(false)

        @JvmField
        var maxBatch: Int = 10

        @JvmField
        var flushWindowSec: Int = 30

        @JvmField
        var retryCount: Int = 3

        @JvmField
        val store: StubQueueInternal = StubQueueInternal()

        @JvmField
        var tag: String = "ad_ui"

        @JvmField
        var enabled: Boolean = true

        @JvmStatic
        fun d(payload: StubFastJsonObject) {}

        @JvmStatic
        fun f(force: Boolean) {}
    }

    object StubAdUiQueueNonAdDecoy {
        @JvmField
        val flushing: AtomicBoolean = AtomicBoolean(false)

        @JvmField
        var maxBatch: Int = 20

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

    private fun buildHostLoader(
        extraTemplates: Map<String, Class<*>> = emptyMap(),
        executorTemplate: Class<*> = StubExecutor::class.java
    ): TestRenamingClassLoader {
        val baseTemplates = mapOf(
            HostPerfOptimizationAdapter.KDOWNLOADER_INTERFACE to StubIDownloader::class.java,
            HostPerfOptimizationAdapter.FEE_MMA_BASE_RECORD to StubBaseRecord::class.java,
            HostPerfOptimizationAdapter.AD_REPORT_INFO to StubAdReportInfo::class.java,
            HostPerfOptimizationAdapter.AD_EXTRA_PARAMS to StubExtraParams::class.java,
            HostPerfOptimizationAdapter.AD_MOTION to StubMotion::class.java,
            HostPerfOptimizationAdapter.AD_ALARM_EVENT to StubAdAlarmEvent::class.java,
            HostPerfOptimizationAdapter.AD_REPORT_PRESET to StubReportPreset::class.java,
            HostPerfOptimizationAdapter.FASTJSON_OBJECT to StubFastJsonObject::class.java,
            HostPerfOptimizationAdapter.AD_EXECUTOR to executorTemplate,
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
        assertEquals(6, Family.entries.size)
        val full = HostPerfOptimizationPoints(
            kdownloaderProvider = "z811",
            feeMmaProcessor = "com.bilibili.ad.core.report.fee_mma.k",
            feeMmaFacade = "com.bilibili.ad.core.report.fee_mma.b",
            feeMmaBaseReporter = "com.bilibili.ad.core.report.fee_mma.a",
            adUiEventDispatcher = "rcz2",
            adUiEventQueue = "qdz2"
        )
        assertFalse(full.isEmpty())
        assertTrue(full.isStructurallyValid())
        assertEquals(full, HostPerfOptimizationPoints.fromJson(JSONObject(full.toJson().toString())))

        // Legacy cache JSON containing retired keys must gracefully ignore them
        val withRetiredKeys = JSONObject(full.toJson().toString())
            .put("game_download_client", "ira0")
            .put("ad_apk_download_helper", "kx9")
        assertEquals(full, HostPerfOptimizationPoints.fromJson(withRetiredKeys))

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
        assertTrue(HostPerfOptimizationAdapter.allowedOwnerName(Family.AD_UI_EVENT_DISPATCHER, "te.g"))
        assertTrue(HostPerfOptimizationAdapter.allowedOwnerName(Family.AD_UI_EVENT_DISPATCHER, "rcz2"))
        assertFalse(HostPerfOptimizationAdapter.allowedOwnerName(Family.AD_UI_EVENT_DISPATCHER, "te.g\$1"))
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
        assertEquals("com.bilibili.ad.core.report.fee_mma.k", merged.feeMmaProcessor)
        assertEquals("qdz2", merged.adUiEventQueue)

        // Conclusive vs retryable failure classification
        assertTrue(HostPerfOptimizationAdapter.conclusive(DexAssistResult.Unavailable(DexAssistResult.Reason.NO_MATCH)))
        assertTrue(HostPerfOptimizationAdapter.conclusive(DexAssistResult.Unavailable(DexAssistResult.Reason.TOO_MANY_MATCHES)))
        assertFalse(HostPerfOptimizationAdapter.conclusive(DexAssistResult.Unavailable(DexAssistResult.Reason.QUERY_FAILED)))
        assertFalse(HostPerfOptimizationAdapter.conclusive(null))
    }

    @Test
    fun runtimeAbiVerificationAcrossLegacyModernAndR8RootFlattenedShapes() {
        val loader = buildHostLoader(
            mapOf(
                "kntr.base.downloader.u" to StubKDownloaderProvider1::class.java,
                "z811" to StubKDownloaderProvider2::class.java,
                "com.bilibili.ad.core.report.fee_mma.m" to StubFeeMmaProcessorModern::class.java,
                "com.bilibili.ad.core.report.fee_mma.n" to StubFeeMmaProcessorLegacy::class.java,
                "com.bilibili.ad.core.report.fee_mma.weak" to StubFeeMmaProcessorWithoutContentBuilder::class.java,
                "com.bilibili.ad.core.report.fee_mma.a" to StubFeeMmaBaseReporter::class.java,
                "com.bilibili.ad.core.report.fee_mma.sub" to StubFeeMmaBaseReporterConcreteSubclass::class.java,
                "com.bilibili.ad.core.report.fee_mma.d" to StubFeeMmaFacadeStatic::class.java,
                "com.bilibili.ad.core.report.fee_mma.legacy" to StubFeeMmaFacadeInstance::class.java,
                "rcz2" to StubAdUiDispatcher::class.java,
                "qdz2" to StubAdUiQueueValid::class.java,
                "qdz8" to StubAdUiQueueExpandedFields::class.java,
                "other.NonAdQueue" to StubAdUiQueueNonAdDecoy::class.java,
                "ue.decoy" to StubAdUiQueueInvalidDecoy::class.java
            )
        )

        for (family in Family.entries) {
            assertTrue("Expected $family applicable", HostPerfOptimizationAdapter.applicable(loader, family))
        }
        assertTrue(HostPerfOptimizationAdapter.hasAdExecutorPostMethod(loader))

        // 1-param and 2-param provideIDownloader (both package-scoped and R8 root-flattened)
        val kdl1 = loader.loadClass("kntr.base.downloader.u")
        val kdl2 = loader.loadClass("z811")
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.KDOWNLOADER_PROVIDER, kdl1))
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.KDOWNLOADER_PROVIDER, kdl2))
        val iDownloader = loader.loadClass(HostPerfOptimizationAdapter.KDOWNLOADER_INTERFACE)
        assertEquals(1, HostPerfOptimizationAdapter.findProvideIDownloaderMethod(kdl1, iDownloader)?.parameterCount)
        assertEquals(2, HostPerfOptimizationAdapter.findProvideIDownloaderMethod(kdl2, iDownloader)?.parameterCount)

        // Fee MMA processor accepts 8.97-9.25 (single d) and 8.84-8.94 (private q/r), rejects BaseReporter, its concrete subclass, and weak decoys
        val procModern = loader.loadClass("com.bilibili.ad.core.report.fee_mma.m")
        val procLegacy = loader.loadClass("com.bilibili.ad.core.report.fee_mma.n")
        val procWeak = loader.loadClass("com.bilibili.ad.core.report.fee_mma.weak")
        val baseReporter = loader.loadClass("com.bilibili.ad.core.report.fee_mma.a")
        val baseReporterSub = loader.loadClass("com.bilibili.ad.core.report.fee_mma.sub")
        val baseRecord = loader.loadClass(HostPerfOptimizationAdapter.FEE_MMA_BASE_RECORD)
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.FEE_MMA_PROCESSOR, procModern))
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.FEE_MMA_PROCESSOR, procLegacy))
        assertFalse(HostPerfOptimizationAdapter.verify(loader, Family.FEE_MMA_PROCESSOR, procWeak))
        assertFalse(HostPerfOptimizationAdapter.verify(loader, Family.FEE_MMA_PROCESSOR, baseReporter))
        assertFalse(
            "Concrete BaseReporter subclass inheriting alarm method must be excluded",
            HostPerfOptimizationAdapter.verify(loader, Family.FEE_MMA_PROCESSOR, baseReporterSub)
        )
        assertEquals(1, HostPerfOptimizationAdapter.findFeeMmaDispatchMethods(procModern, baseRecord).size)
        assertEquals(2, HostPerfOptimizationAdapter.findFeeMmaDispatchMethods(procLegacy, baseRecord).size)
        assertEquals(1, HostPerfOptimizationAdapter.findFeeMmaContentBuilderMethods(procModern).size)

        // Abstract BaseReporter passes FEE_MMA_BASE_REPORTER verification
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.FEE_MMA_BASE_REPORTER, baseReporter))

        // Facade passes both static (8.97-9.25) and non-static private (8.84-8.94) shapes
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.FEE_MMA_FACADE, loader.loadClass("com.bilibili.ad.core.report.fee_mma.d")))
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.FEE_MMA_FACADE, loader.loadClass("com.bilibili.ad.core.report.fee_mma.legacy")))

        // Ad UI event dispatcher verifies Executor.post, keeps known payload overloads, and rejects $default & arbitrary methods
        val dispatcher = loader.loadClass("rcz2")
        val preset = loader.loadClass(HostPerfOptimizationAdapter.AD_REPORT_PRESET)
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.AD_UI_EVENT_DISPATCHER, dispatcher))
        val dispatchMethods = HostPerfOptimizationAdapter.findAdUiDispatcherMethods(dispatcher, preset)
        assertEquals(setOf("e", "c", "g"), dispatchMethods.map { it.name }.toSet())

        // Ad UI event queue accepts both 4-field and >6-field structures (no fragile 4..6 cap) and rejects decoy missing fields
        val queueValid = loader.loadClass("qdz2")
        val queueExpanded = loader.loadClass("qdz8")
        val queueNonAdDecoy = loader.loadClass("other.NonAdQueue")
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.AD_UI_EVENT_QUEUE, queueValid))
        assertTrue(HostPerfOptimizationAdapter.verify(loader, Family.AD_UI_EVENT_QUEUE, queueExpanded))
        assertFalse(HostPerfOptimizationAdapter.verify(loader, Family.AD_UI_EVENT_QUEUE, loader.loadClass("ue.decoy")))

        // Host lacking Executor.post(int, Runnable) must fail-closed on AD_UI_EVENT_DISPATCHER and AD_UI_EVENT_QUEUE
        val brokenExecLoader = buildHostLoader(
            extraTemplates = mapOf(
                "rcz2" to StubAdUiDispatcher::class.java,
                "qdz2" to StubAdUiQueueValid::class.java
            ),
            executorTemplate = StubExecutorWithoutPost::class.java
        )
        assertFalse(HostPerfOptimizationAdapter.hasAdExecutorPostMethod(brokenExecLoader))
        assertFalse(HostPerfOptimizationAdapter.verify(brokenExecLoader, Family.AD_UI_EVENT_DISPATCHER, brokenExecLoader.loadClass("rcz2")))
        assertFalse(HostPerfOptimizationAdapter.verify(brokenExecLoader, Family.AD_UI_EVENT_QUEUE, brokenExecLoader.loadClass("qdz2")))

        // locate() selects unique verified owner, disambiguates AdUiQueue via ad call-edge anchor, and rejects ambiguous multi-owner candidates
        val enqueueValid = requireNotNull(HostPerfOptimizationAdapter.findAdUiQueueEnqueueMethod(loader, queueValid))
        val adExecutor = loader.loadClass(HostPerfOptimizationAdapter.AD_EXECUTOR)
        val session = DexAssistSession(
            DexAssistEngine { req ->
                when (req.query) {
                    Family.FEE_MMA_PROCESSOR.query -> DexAssistResult.Candidates(
                        methods = emptyList(),
                        classes = listOf(baseReporter, baseReporterSub, procWeak, procModern)
                    )
                    Family.AD_UI_EVENT_QUEUE.query -> DexAssistResult.Candidates(
                        methods = listOf(enqueueValid),
                        classes = listOf(loader.loadClass("ue.decoy"), queueNonAdDecoy, queueValid),
                        relatedClasses = mapOf(enqueueValid to listOf(adExecutor))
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

        // Without ad call-edge anchor, even a single structurally valid non-ad FastJSON queue must fail closed
        val unanchoredSingleDecoySession = DexAssistSession(
            DexAssistEngine { req ->
                when (req.query) {
                    Family.AD_UI_EVENT_QUEUE.query -> DexAssistResult.Candidates(
                        methods = emptyList(),
                        classes = listOf(queueNonAdDecoy)
                    )
                    else -> DexAssistResult.Unavailable(DexAssistResult.Reason.NO_MATCH)
                }
            },
            listOf("/base.apk"),
            loader,
            setOf(Family.AD_UI_EVENT_QUEUE.query)
        )
        assertNull(
            "Unanchored single non-ad FastJSON queue must fail closed without AD_EXECUTOR call edge",
            HostPerfOptimizationAdapter.locate(
                loader = loader,
                session = unanchoredSingleDecoySession,
                enabled = true,
                cached = null,
                planned = setOf(Family.AD_UI_EVENT_QUEUE)
            )
        )

        // Without ad call-edge anchor, two structurally valid FastJSON queues must also fail closed
        val ambiguousQueueSession = DexAssistSession(
            DexAssistEngine { req ->
                when (req.query) {
                    Family.AD_UI_EVENT_QUEUE.query -> DexAssistResult.Candidates(
                        methods = emptyList(),
                        classes = listOf(queueNonAdDecoy, queueValid)
                    )
                    else -> DexAssistResult.Unavailable(DexAssistResult.Reason.NO_MATCH)
                }
            },
            listOf("/base.apk"),
            loader,
            setOf(Family.AD_UI_EVENT_QUEUE.query)
        )
        assertNull(
            HostPerfOptimizationAdapter.locate(
                loader = loader,
                session = ambiguousQueueSession,
                enabled = true,
                cached = null,
                planned = setOf(Family.AD_UI_EVENT_QUEUE)
            )
        )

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
