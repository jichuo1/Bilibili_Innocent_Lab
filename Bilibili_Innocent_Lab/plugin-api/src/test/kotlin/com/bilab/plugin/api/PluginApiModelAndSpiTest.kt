// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.api

import com.bilab.plugin.api.model.AdaptPatchEntry
import com.bilab.plugin.api.model.AdaptPatchTable
import com.bilab.plugin.api.model.CapabilityAcquireResult
import com.bilab.plugin.api.model.CapabilityPrepareResult
import com.bilab.plugin.api.model.CapabilityVersionRange
import com.bilab.plugin.api.model.DeclarativeFilterRules
import com.bilab.plugin.api.model.DexQuerySpec
import com.bilab.plugin.api.model.FilterRuleEntry
import com.bilab.plugin.api.model.FilterSurface
import com.bilab.plugin.api.model.HostAppInfo
import com.bilab.plugin.api.model.HostThemeSnapshot
import com.bilab.plugin.api.model.PluginApiVersion
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginCapabilityDecl
import com.bilab.plugin.api.model.PluginCapabilityFailureReason
import com.bilab.plugin.api.model.PluginCapabilityRequestTiming
import com.bilab.plugin.api.model.PluginCapabilityRequirement
import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginSettingExportPolicy
import com.bilab.plugin.api.model.PluginSettingField
import com.bilab.plugin.api.model.PluginSettingSchema
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.model.SemanticTemplateRule
import com.bilab.plugin.api.model.ThemeRecipe
import com.bilab.plugin.api.spi.AgentToolExtension
import com.bilab.plugin.api.spi.CommentView
import com.bilab.plugin.api.spi.ContentFilterExtension
import com.bilab.plugin.api.spi.DanmakuBatchFilter
import com.bilab.plugin.api.spi.DanmakuBatchView
import com.bilab.plugin.api.spi.FeedCardView
import com.bilab.plugin.api.spi.FilterDecision
import com.bilab.plugin.api.spi.HookCallbackContext
import com.bilab.plugin.api.spi.HookHandle
import com.bilab.plugin.api.spi.PluginAgentToolDescriptor
import com.bilab.plugin.api.spi.PluginAgentToolResult
import com.bilab.plugin.api.spi.PluginAhbWindowRequest
import com.bilab.plugin.api.spi.PluginAudioSpeechFactory
import com.bilab.plugin.api.spi.PluginCapabilityClient
import com.bilab.plugin.api.spi.PluginCommentBatchScore
import com.bilab.plugin.api.spi.PluginCommentClassifier
import com.bilab.plugin.api.spi.PluginCommentClassifierFactory
import com.bilab.plugin.api.spi.PluginFrameQcomFactory
import com.bilab.plugin.api.spi.PluginFrameReceipt
import com.bilab.plugin.api.spi.PluginFrameRifeEngine
import com.bilab.plugin.api.spi.PluginFrameRifeFactory
import com.bilab.plugin.api.spi.PluginFrameRifeOpenResult
import com.bilab.plugin.api.spi.PluginFrameWindowBackend
import com.bilab.plugin.api.spi.PluginHookCallback
import com.bilab.plugin.api.spi.PluginHookErrorPolicy
import com.bilab.plugin.api.spi.PluginHookRegistrar
import com.bilab.plugin.api.spi.PluginSpeechModel
import com.bilab.plugin.api.spi.PluginSponsorBlockClient
import com.bilab.plugin.api.spi.PluginSponsorBlockFactory
import com.bilab.plugin.api.spi.PluginSponsorCancellation
import com.bilab.plugin.api.spi.PluginSponsorFetchResult
import com.bilab.plugin.api.spi.PluginSponsorParseSummary
import com.bilab.plugin.api.spi.PluginSponsorSegment
import com.bilab.plugin.api.spi.PluginSrSceneClassifier
import com.bilab.plugin.api.spi.PluginSrSceneClassifierFactory
import com.bilab.plugin.api.spi.PluginSrSceneClassifierOpenResult
import com.bilab.plugin.api.spi.PluginSrScenePrediction
import com.bilab.plugin.api.spi.PluginWindowBackpressureException
import com.bilab.plugin.api.spi.PluginWindowRetirementPendingException
import com.bilab.plugin.api.spi.ResolvedFieldRef
import com.bilab.plugin.api.spi.ResolvedMemberRef
import com.bilab.plugin.api.spi.WireDirection
import com.bilab.plugin.api.spi.WireExtension
import com.bilab.plugin.api.spi.WirePacketInfo
import com.bilab.plugin.api.spi.WireTransformResult
import java.io.Closeable
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginApiModelAndSpiTest {

    @Test
    fun `api version and enums satisfy baseline contract`() {
        assertEquals(2, PluginApiVersion.CURRENT_API_LEVEL)
        assertTrue(PluginApiVersion.isCompatible(1, 1))
        assertTrue(PluginApiVersion.isCompatible(2, 2))
        assertFalse(PluginApiVersion.supportsRange(2, 2, hostApiLevel = 1))
        assertFalse(PluginApiVersion.isCompatible(3, 3))
        assertFalse(PluginApiVersion.isCompatible(2, 1))

        assertEquals(0, PluginPermission.L0_DATA_ONLY.level)
        assertEquals(1, PluginPermission.L1_CONTENT_FILTER.level)
        assertEquals(2, PluginPermission.L2_ADAPT_AND_HOOK.level)
        assertEquals(3, PluginPermission.L3_NATIVE_OR_PRIVILEGED.level)
        assertTrue(PluginPermission.L2_ADAPT_AND_HOOK.includes(PluginPermission.L1_CONTENT_FILTER))
        assertFalse(PluginPermission.L1_CONTENT_FILTER.includes(PluginPermission.L2_ADAPT_AND_HOOK))

        assertEquals(
            setOf(
                "INVALID_PACKAGE",
                "SIGNATURE_MISMATCH",
                "PERMISSION_DENIED",
                "HOST_VERSION_INCOMPATIBLE",
                "API_LEVEL_INCOMPATIBLE",
                "ELF_ALIGNMENT_INVALID",
                "BOOT_CRASH_LOOP",
                "CALLBACK_FAULT_STORM"
            ),
            PluginQuarantineReason.entries.map { it.name }.toSet()
        )
    }

    @Test
    fun `manifest validation enforces id capability limit and tier consistency`() {
        val validDeclarative = PluginManifest(
            id = "com.bilab.filter-pack",
            versionCode = 1,
            versionName = "1.0.0",
            displayName = "Filter Pack",
            tier = PluginTier.DECLARATIVE_BUNDLE,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER),
            capabilities = listOf(
                PluginCapabilityDecl("feed", "Feed Filter", PluginPermission.L1_CONTENT_FILTER)
            ),
            entryClass = null
        )
        assertEquals(emptyList<String>(), validDeclarative.validate())
        assertTrue(validDeclarative.isCompatibleWith(hostVersionCode = 9161100L))

        val validSigned = validDeclarative.copy(
            tier = PluginTier.SIGNED_CODE,
            permissions = setOf(PluginPermission.L3_NATIVE_OR_PRIVILEGED),
            capabilities = listOf(
                PluginCapabilityDecl("wire", "Wire Ext", PluginPermission.L3_NATIVE_OR_PRIVILEGED)
            ),
            entryClass = "com.example.plugin.Entry"
        )
        assertEquals(emptyList<String>(), validSigned.validate())

        assertTrue(validDeclarative.copy(id = "ab").validate().isNotEmpty())
        assertTrue(validDeclarative.copy(id = "BadId").validate().isNotEmpty())
        assertTrue(validDeclarative.copy(id = "bad..id").validate().isNotEmpty())

        val tooManyCaps = (1..9).map {
            PluginCapabilityDecl("cap_$it", "Cap $it", PluginPermission.L1_CONTENT_FILTER)
        }
        assertTrue(validDeclarative.copy(capabilities = tooManyCaps).validate().isNotEmpty())

        assertTrue(
            validDeclarative.copy(
                permissions = setOf(PluginPermission.L3_NATIVE_OR_PRIVILEGED)
            ).validate().isNotEmpty()
        )
        assertTrue(
            validDeclarative.copy(entryClass = "com.example.Unexpected").validate().isNotEmpty()
        )
        assertTrue(
            validSigned.copy(entryClass = null).validate().isNotEmpty()
        )
    }

    @Test
    fun `setting schema validates plugin prefix and field constraints`() {
        val schema = PluginSettingSchema(
            pluginId = "com.bilab.demo",
            fields = listOf(
                PluginSettingField.BoolField("plg.com.bilab.demo.enabled", "Enabled", true),
                PluginSettingField.IntField("plg.com.bilab.demo.threshold", "Threshold", 50, min = 0, max = 100),
                PluginSettingField.TextField("plg.com.bilab.demo.keywords", "Keywords", "", maxLength = 512),
                PluginSettingField.EnumField("plg.com.bilab.demo.mode", "Mode", listOf("auto", "strict"), "auto")
            )
        )
        assertEquals(emptyList<String>(), schema.validate())
        schema.requireValid()

        val badPrefix = schema.copy(
            fields = listOf(PluginSettingField.BoolField("ads.pause.hidden", "Foreign"))
        )
        assertTrue(badPrefix.validate().isNotEmpty())

        val emptyLocalKey = schema.copy(
            fields = listOf(PluginSettingField.BoolField("plg.com.bilab.demo.", "EmptyLocal"))
        )
        assertTrue(emptyLocalKey.validate().isNotEmpty())
    }

    @Test
    fun `dex query spec and payload models preserve bounds and defaults`() {
        assertEquals(8, DexQuerySpec.MAX_QUERIES_PER_PLUGIN)
        assertEquals(32, DexQuerySpec.MAX_TOTAL_PLUGIN_QUERIES)

        val validQuery = DexQuerySpec(
            queryId = "comment_binder",
            withinPackages = listOf("com.bilibili.app.comment3"),
            methodName = "bind"
        )
        assertTrue(validQuery.uniqueOnly)
        assertEquals(emptyList<String>(), validQuery.validate())
        assertTrue(DexQuerySpec(queryId = "empty_anchors").validate().isNotEmpty())

        val theme = HostThemeSnapshot(
            isDark = true,
            surfaceColor = 0xFF121212.toInt(),
            accentColor = 0xFFFB7299.toInt(),
            textPrimaryColor = 0xFFFFFFFF.toInt(),
            textSecondaryColor = 0xFFAAAAAA.toInt(),
            density = 3.0f
        )
        assertEquals(16f, theme.cornerRadiusDp)

        val rules = DeclarativeFilterRules(
            rulesetId = "rs1",
            rules = listOf(FilterRuleEntry("r1", FilterSurface.FEED, keywords = listOf("ad")))
        )
        val patches = AdaptPatchTable(
            tableId = "pt1",
            entries = listOf(AdaptPatchEntry("k1", "a.b.C", "foo", "()V"))
        )
        val semantic = SemanticTemplateRule("t1", FilterSurface.COMMENT, "Spam", "Classify: {{text}}")
        val recipe = ThemeRecipe("rec1", "Pink", preferDark = false)
        val appInfo = HostAppInfo("tv.danmaku.bili", 9161100L, "9.16.1", "tv.danmaku.bili", "arm64-v8a")

        assertEquals(1, rules.rules.size)
        assertEquals(1, patches.entries.size)
        assertEquals(FilterSurface.COMMENT, semantic.surface)
        assertEquals(16f, recipe.cornerRadiusDp)
        assertEquals("arm64-v8a", appInfo.abi)
    }

    @Test
    fun `spi extensions operate cleanly without boxing or unsafe error propagation`() {
        val registrar = object : PluginHookRegistrar {
            override fun register(
                hookId: String,
                member: ResolvedMemberRef,
                callback: PluginHookCallback
            ): HookHandle = object : HookHandle {
                override val hookId: String = hookId
                override val isActive: Boolean = true
                override fun close() = Unit
            }

            override fun registerReplaceConstant(
                hookId: String,
                member: ResolvedMemberRef,
                constantResult: Any?
            ): HookHandle = object : HookHandle {
                override val hookId: String = hookId
                override val isActive: Boolean = true
                override fun close() = Unit
            }
        }
        assertEquals(PluginHookErrorPolicy.PROTECT_HOST, registrar.errorPolicy)

        val batchView = object : DanmakuBatchView {
            override val count: Int = 3
            override fun weightAt(index: Int): Int = listOf(2, 8, 5)[index]
            override fun hasWeightAt(index: Int): Boolean = true
            override fun colorAt(index: Int): Int = 0xFFFFFF
            override fun isColorfulAt(index: Int): Boolean = index == 2
            override fun contentAt(index: Int): String = "msg$index"
            override fun senderHashAt(index: Int): String = "u$index"
        }
        val batchFilter = object : DanmakuBatchFilter {
            override fun filterBatch(
                view: DanmakuBatchView,
                actionsOut: ByteArray,
                colorsOut: IntArray
            ): Boolean {
                var changed = false
                for (i in 0 until view.count) {
                    if (view.weightAt(i) < 4) {
                        actionsOut[i] = DanmakuBatchFilter.ACTION_DROP
                        changed = true
                    } else if (view.isColorfulAt(i)) {
                        actionsOut[i] = DanmakuBatchFilter.ACTION_RECOLOR
                        colorsOut[i] = 0xFF00FF00.toInt()
                        changed = true
                    } else {
                        actionsOut[i] = DanmakuBatchFilter.ACTION_KEEP
                    }
                }
                return changed
            }
        }
        val actions = ByteArray(3)
        val colors = IntArray(3)
        assertTrue(batchFilter.filterBatch(batchView, actions, colors))
        assertArrayEquals(
            byteArrayOf(
                DanmakuBatchFilter.ACTION_DROP,
                DanmakuBatchFilter.ACTION_KEEP,
                DanmakuBatchFilter.ACTION_RECOLOR
            ),
            actions
        )
        assertEquals(0xFF00FF00.toInt(), colors[2])

        val contentFilter = object : ContentFilterExtension {
            override fun filterFeedCard(card: FeedCardView): FilterDecision =
                if (card.isAd) FilterDecision.DROP else FilterDecision.KEEP
        }
        assertEquals(
            FilterDecision.DROP,
            contentFilter.filterFeedCard(object : FeedCardView {
                override val cardType: String = "ad"
                override val title: String = "Promo"
                override val authorName: String = "Sponsor"
                override val authorId: Long = 1L
                override val durationSeconds: Int = 30
                override val playCount: Long = 100L
                override val tid: Int = 1
                override val reasonText: String = ""
                override val isAd: Boolean = true
                override val isAiDeclared: Boolean = false
            })
        )
        assertEquals(
            FilterDecision.KEEP,
            contentFilter.filterComment(object : CommentView {
                override val commentId: Long = 1L
                override val authorName: String = "User"
                override val authorId: Long = 2L
                override val authorLevel: Int = 5
                override val message: String = "Hello"
                override val isPinned: Boolean = false
                override val hasImage: Boolean = false
            })
        )

        val wire = object : WireExtension {
            override val supportedPaths: Set<String> = setOf("/dm/seg")
            override fun onPacket(packet: WirePacketInfo): WireTransformResult =
                WireTransformResult.Replace(byteArrayOf(1, 2, 3))
        }
        val packet = WirePacketInfo("/dm/seg", WireDirection.INBOUND, byteArrayOf(9))
        assertEquals(WireTransformResult.Replace(byteArrayOf(1, 2, 3)), wire.onPacket(packet))

        val tool = object : AgentToolExtension {
            override val tools = listOf(PluginAgentToolDescriptor("echo", "Echo input"))
            override fun invoke(toolName: String, arguments: Map<String, String>): PluginAgentToolResult =
                PluginAgentToolResult.Success(arguments["text"].orEmpty())
        }
        assertEquals(PluginAgentToolResult.Success("ok"), tool.invoke("echo", mapOf("text" to "ok")))

        val member = object : ResolvedMemberRef {
            override val ownerClassName: String = "a.b.C"
            override val memberName: String = "m"
            override val descriptor: String = "()V"
        }
        val field = object : ResolvedFieldRef {
            override val ownerClassName: String = "a.b.C"
            override val fieldName: String = "f"
            override val fieldTypeName: String = "int"
        }
        val cbCtx: HookCallbackContext? = null
        assertEquals("a.b.C", member.ownerClassName)
        assertEquals("int", field.fieldTypeName)
        assertEquals(null, cbCtx)
    }

    @Test
    fun `bidirectional capability requirements and host api compatibility enforce bounds`() {
        assertTrue(PluginApiVersion.isHostApiCompatible(minApiLevel = 1, maxApiLevel = null, targetApiLevel = 1, hostApiLevel = 1))
        assertTrue(PluginApiVersion.isHostApiCompatible(minApiLevel = 1, maxApiLevel = 2, targetApiLevel = 2, hostApiLevel = 2))
        assertFalse(PluginApiVersion.isHostApiCompatible(minApiLevel = 2, maxApiLevel = 3, targetApiLevel = 2, hostApiLevel = 1))
        assertFalse(PluginApiVersion.isHostApiCompatible(minApiLevel = 1, maxApiLevel = 1, targetApiLevel = 1, hostApiLevel = 2))

        val range = CapabilityVersionRange(minVersion = 1, maxVersion = 2)
        assertTrue(1 in range)
        assertFalse(3 in range)
        assertEquals(emptyList<String>(), range.validate())
        assertTrue(CapabilityVersionRange(minVersion = 3, maxVersion = 2).validate().isNotEmpty())

        val req = PluginCapabilityRequirement(
            capabilityId = "host.comment.observe",
            versionRange = CapabilityVersionRange(1, 2),
            accessMode = PluginCapabilityAccessMode.OBSERVE,
            optional = false,
            processes = setOf(PluginProcessScope.MAIN),
            requestTiming = PluginCapabilityRequestTiming.INSTALL_TIME
        )
        assertEquals(emptyList<String>(), req.validate())

        val manifest = PluginManifest(
            id = "com.bilab.cap-test",
            versionCode = 1,
            versionName = "1.0.0",
            displayName = "Cap Test",
            tier = PluginTier.DECLARATIVE_BUNDLE,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER),
            capabilities = listOf(PluginCapabilityDecl("feed_filter", "Feed Filter", PluginPermission.L1_CONTENT_FILTER)),
            requires = listOf(req),
            targetProcesses = setOf(PluginProcessScope.MAIN)
        )
        assertEquals(emptyList<String>(), manifest.validate())
        assertEquals(manifest.capabilities, manifest.provides)
        assertTrue(manifest.copy(requires = listOf(req, req)).validate().isNotEmpty())
        assertTrue(manifest.copy(targetProcesses = emptySet()).validate().isNotEmpty())

        assertEquals(10, PluginCapabilityFailureReason.entries.size)
        assertTrue(PluginCapabilityClient.NO_OP.prepare(req.capabilityId) is CapabilityPrepareResult.Failed)
        assertTrue(PluginCapabilityClient.NO_OP.acquire(req.capabilityId) is CapabilityAcquireResult.Failed)
    }

    @Test
    fun `media spi value types and exceptions preserve contracts in pure jvm module`() {
        val reqA = PluginAhbWindowRequest(
            sourceWidth = 1920,
            sourceHeight = 1080,
            outputWidth = 1920,
            outputHeight = 1080,
            sourceFps = 30f,
            targetFps = 60,
            primaries = 1,
            matrix = 1,
            pixelBudgets = longArrayOf(2073600L, 921600L),
            flowTiers = intArrayOf(4, 6, 8),
            capabilityLimitMs = 20.0,
            bypassFrameBudget = false
        )
        val reqB = reqA.copy(
            pixelBudgets = longArrayOf(2073600L, 921600L),
            flowTiers = intArrayOf(4, 6, 8)
        )
        assertEquals(reqA, reqB)
        assertEquals(reqA.hashCode(), reqB.hashCode())

        val receipt = PluginFrameReceipt(jobId = 7L, status = 0, frameKind = 2, frame = "f", workDurationNs = 5000L)
        assertEquals(7L, receipt.jobId)

        val openResult = PluginFrameRifeOpenResult(statusCode = 0, engine = null)
        assertEquals(0, openResult.statusCode)

        val pressure = PluginWindowBackpressureException(-9)
        assertEquals(-9, pressure.status)

        var retired = false
        val retirementPending = PluginWindowRetirementPendingException(
            AutoCloseable { retired = true },
            IllegalStateException("pending")
        )
        retirementPending.retirement.close()
        assertTrue(retired)

        val speechFactoryType = PluginAudioSpeechFactory::class.java
        val speechModelType = PluginSpeechModel::class.java
        val windowBackendType = PluginFrameWindowBackend::class.java
        val qcomFactoryType = PluginFrameQcomFactory::class.java
        val rifeEngineType = PluginFrameRifeEngine::class.java
        val rifeFactoryType = PluginFrameRifeFactory::class.java
        assertTrue(speechFactoryType.isInterface && speechModelType.isInterface)
        assertTrue(windowBackendType.isInterface && qcomFactoryType.isInterface)
        assertTrue(rifeEngineType.isInterface && rifeFactoryType.isInterface)
        assertTrue(PluginCommentClassifier::class.java.isInterface && PluginCommentClassifierFactory::class.java.isInterface)

        val scoreA = PluginCommentBatchScore(
            floatArrayOf(1.2f, -0.5f),
            arrayOf("nano", "pro"),
            escalatedCount = 1,
            calibratedProbs = floatArrayOf(0.88f, 0.31f)
        )
        val scoreB = PluginCommentBatchScore(
            floatArrayOf(1.2f, -0.5f),
            arrayOf("nano", "pro"),
            escalatedCount = 1,
            calibratedProbs = floatArrayOf(0.88f, 0.31f)
        )
        assertEquals(scoreA, scoreB)
        assertEquals(scoreA.hashCode(), scoreB.hashCode())

        assertTrue(PluginSponsorBlockClient::class.java.isInterface)
        assertTrue(PluginSponsorBlockFactory::class.java.isInterface)
        assertTrue(PluginSponsorCancellation::class.java.isInterface)
        val segment = PluginSponsorSegment("uuid-1", 10_000L, 20_000L, 100_000L)
        val summary = PluginSponsorParseSummary(total = 2, category = 1, action = 0, cid = 0, invalid = 0)
        val available = PluginSponsorFetchResult.Available(listOf(segment), summary)
        val availableNoSummary = PluginSponsorFetchResult.Available(listOf(segment))
        assertEquals(listOf(segment), available.segments)
        assertEquals(summary, available.summary)
        assertEquals(null, availableNoSummary.summary)
        val unavailable = PluginSponsorFetchResult.Unavailable("timeout", 2_000L)
        val unavailableDefault = PluginSponsorFetchResult.Unavailable("cancelled")
        assertEquals("timeout", unavailable.reason)
        assertEquals(2_000L, unavailable.retryAfterMs)
        assertEquals(0L, unavailableDefault.retryAfterMs)
    }

    @Test
    fun `settings schema rejects normalized key alias collisions across dot and percent`() {
        val colliding = PluginSettingSchema(
            pluginId = "com.bilab.alias",
            fields = listOf(
                PluginSettingField.TextField(
                    key = "plg.com.bilab.alias.api.token",
                    title = "Secret Token",
                    defaultValue = "",
                    exportPolicy = PluginSettingExportPolicy.EXPORT_NEVER
                ),
                PluginSettingField.TextField(
                    key = "plg.com.bilab.alias.api%token",
                    title = "Aliased Token",
                    defaultValue = "",
                    exportPolicy = PluginSettingExportPolicy.EXPORTABLE
                )
            )
        )
        val errors = colliding.validate()
        assertTrue(errors.any { it.contains("Duplicate normalized setting key") })
    }

    @Test
    fun `sr scene classifier spi preserves binary descriptors constants and lifecycle contract`() {
        assertEquals(2, PluginApiVersion.CURRENT_API_LEVEL)

        // Exact locked numeric constants
        assertEquals(0, PluginSrScenePrediction.STATUS_OK)
        assertEquals(1, PluginSrScenePrediction.STATUS_TRANSITION)
        assertEquals(2, PluginSrScenePrediction.STATUS_INVALID_INPUT)
        assertEquals(3, PluginSrScenePrediction.STATUS_CLOSED)
        assertEquals(4, PluginSrScenePrediction.STATUS_INFERENCE_ERROR)
        assertEquals(0, PluginSrScenePrediction.ERROR_NONE)
        assertEquals(1, PluginSrScenePrediction.ERROR_INVALID_DIMENSIONS)
        assertEquals(2, PluginSrScenePrediction.ERROR_BUFFER_TOO_SMALL)
        assertEquals(3, PluginSrScenePrediction.ERROR_SESSION_CLOSED)
        assertEquals(4, PluginSrScenePrediction.ERROR_NATIVE_FAILURE)
        assertEquals(5, PluginSrScenePrediction.ERROR_RUNTIME_FAILURE)

        assertEquals(0, PluginSrSceneClassifier.BACKEND_UNKNOWN)
        assertEquals(1, PluginSrSceneClassifier.BACKEND_KOTLIN)
        assertEquals(2, PluginSrSceneClassifier.BACKEND_NEON)

        assertEquals(0, PluginSrSceneClassifierOpenResult.STATUS_OK)
        assertEquals(1, PluginSrSceneClassifierOpenResult.STATUS_NATIVE_UNAVAILABLE)
        assertEquals(2, PluginSrSceneClassifierOpenResult.STATUS_WEIGHTS_INVALID)
        assertEquals(3, PluginSrSceneClassifierOpenResult.STATUS_WEIGHTS_HASH_MISMATCH)
        assertEquals(4, PluginSrSceneClassifierOpenResult.STATUS_UNSUPPORTED_FORMAT)
        assertEquals(5, PluginSrSceneClassifierOpenResult.STATUS_FAILED)
        assertEquals(0, PluginSrSceneClassifierOpenResult.ERROR_NONE)
        assertEquals(1, PluginSrSceneClassifierOpenResult.ERROR_MISSING_NATIVE_DIR)
        assertEquals(2, PluginSrSceneClassifierOpenResult.ERROR_MISSING_WEIGHTS_FILE)
        assertEquals(3, PluginSrSceneClassifierOpenResult.ERROR_WEIGHTS_SIZE_MISMATCH)
        assertEquals(4, PluginSrSceneClassifierOpenResult.ERROR_WEIGHTS_SHA256_MISMATCH)
        assertEquals(5, PluginSrSceneClassifierOpenResult.ERROR_MODEL_PARSE_FAILED)
        assertEquals(6, PluginSrSceneClassifierOpenResult.ERROR_RUNTIME_FAILURE)

        // Strict binary-ABI shape: no DefaultConstructorMarker, no DefaultImpls, exact JVM members
        val predClass = PluginSrScenePrediction::class.java
        assertEquals(1, predClass.declaredConstructors.size)
        assertArrayEquals(
            arrayOf(
                Int::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            ),
            predClass.declaredConstructors.single().parameterTypes
        )
        assertEquals(Int::class.javaPrimitiveType, predClass.getDeclaredMethod("getStatusCode").returnType)
        assertEquals(Float::class.javaPrimitiveType, predClass.getDeclaredMethod("getAnimeProb").returnType)
        assertEquals(Float::class.javaPrimitiveType, predClass.getDeclaredMethod("getLiveProb").returnType)
        assertEquals(Float::class.javaPrimitiveType, predClass.getDeclaredMethod("getUiProb").returnType)
        assertEquals(Boolean::class.javaPrimitiveType, predClass.getDeclaredMethod("isTransition").returnType)
        assertEquals(Int::class.javaPrimitiveType, predClass.getDeclaredMethod("getErrorCode").returnType)

        val classifierClass = PluginSrSceneClassifier::class.java
        assertTrue(classifierClass.isInterface)
        assertTrue(Closeable::class.java.isAssignableFrom(classifierClass))
        assertFalse(classifierClass.declaredClasses.any { it.simpleName == "DefaultImpls" })
        assertEquals(Int::class.javaPrimitiveType, classifierClass.getDeclaredMethod("getInputSize").returnType)
        assertEquals(Float::class.javaPrimitiveType, classifierClass.getDeclaredMethod("getEnterAnimeThreshold").returnType)
        assertEquals(Float::class.javaPrimitiveType, classifierClass.getDeclaredMethod("getExitAnimeThreshold").returnType)
        assertEquals(Boolean::class.javaPrimitiveType, classifierClass.getDeclaredMethod("isAvailable").returnType)
        assertEquals(Boolean::class.javaPrimitiveType, classifierClass.getDeclaredMethod("isNativeLoaded").returnType)
        assertEquals(Int::class.javaPrimitiveType, classifierClass.getDeclaredMethod("getBackendCode").returnType)
        assertEquals(
            predClass,
            classifierClass.getDeclaredMethod(
                "classifyRgba",
                ByteArray::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType
            ).returnType
        )
        assertEquals(Void.TYPE, classifierClass.getDeclaredMethod("close").returnType)

        val openResultClass = PluginSrSceneClassifierOpenResult::class.java
        assertEquals(1, openResultClass.declaredConstructors.size)
        assertArrayEquals(
            arrayOf(
                Int::class.javaPrimitiveType,
                classifierClass,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            ),
            openResultClass.declaredConstructors.single().parameterTypes
        )
        assertEquals(Int::class.javaPrimitiveType, openResultClass.getDeclaredMethod("getStatusCode").returnType)
        assertEquals(classifierClass, openResultClass.getDeclaredMethod("getClassifier").returnType)
        assertEquals(Int::class.javaPrimitiveType, openResultClass.getDeclaredMethod("getBackendCode").returnType)
        assertEquals(Int::class.javaPrimitiveType, openResultClass.getDeclaredMethod("getErrorCode").returnType)

        val factoryClass = PluginSrSceneClassifierFactory::class.java
        assertTrue(factoryClass.isInterface)
        assertFalse(factoryClass.declaredClasses.any { it.simpleName == "DefaultImpls" })
        assertEquals(Int::class.javaPrimitiveType, factoryClass.getDeclaredMethod("getFactoryApiVersion").returnType)
        assertEquals(
            openResultClass,
            factoryClass.getDeclaredMethod(
                "open",
                File::class.java,
                File::class.java,
                Long::class.javaPrimitiveType,
                String::class.java
            ).returnType
        )

        // Value equality & hashCode
        val predA = PluginSrScenePrediction(
            statusCode = PluginSrScenePrediction.STATUS_OK,
            animeProb = 0.91f,
            liveProb = 0.06f,
            uiProb = 0.03f,
            isTransition = false,
            errorCode = PluginSrScenePrediction.ERROR_NONE
        )
        val predB = PluginSrScenePrediction(
            statusCode = PluginSrScenePrediction.STATUS_OK,
            animeProb = 0.91f,
            liveProb = 0.06f,
            uiProb = 0.03f,
            isTransition = false,
            errorCode = PluginSrScenePrediction.ERROR_NONE
        )
        val predDiff = PluginSrScenePrediction(
            statusCode = PluginSrScenePrediction.STATUS_TRANSITION,
            animeProb = 0.0f,
            liveProb = 1.0f,
            uiProb = 0.0f,
            isTransition = true,
            errorCode = PluginSrScenePrediction.ERROR_NONE
        )
        assertEquals(predA, predB)
        assertEquals(predA.hashCode(), predB.hashCode())
        assertNotEquals(predA, predDiff)
        assertTrue(predA.toString().contains("statusCode=0"))

        // End-to-end pure-JVM lifecycle check (open -> classify -> close -> post-close rejection)
        val factory = object : PluginSrSceneClassifierFactory {
            override val factoryApiVersion: Int = 1

            override fun open(
                nativeDir: File,
                weightsFile: File,
                expectedSize: Long,
                expectedSha256: String
            ): PluginSrSceneClassifierOpenResult {
                if (expectedSize <= 0L) {
                    return PluginSrSceneClassifierOpenResult(
                        statusCode = PluginSrSceneClassifierOpenResult.STATUS_WEIGHTS_INVALID,
                        classifier = null,
                        backendCode = PluginSrSceneClassifier.BACKEND_UNKNOWN,
                        errorCode = PluginSrSceneClassifierOpenResult.ERROR_WEIGHTS_SIZE_MISMATCH
                    )
                }
                val session = object : PluginSrSceneClassifier {
                    private var closed = false
                    override val inputSize: Int = 224
                    override val enterAnimeThreshold: Float = 0.84f
                    override val exitAnimeThreshold: Float = 0.52f
                    override val isAvailable: Boolean get() = !closed
                    override val isNativeLoaded: Boolean = true
                    override val backendCode: Int = PluginSrSceneClassifier.BACKEND_NEON

                    override fun classifyRgba(
                        rgba: ByteArray,
                        width: Int,
                        height: Int,
                        flipVertical: Boolean
                    ): PluginSrScenePrediction {
                        if (closed) {
                            return PluginSrScenePrediction(
                                statusCode = PluginSrScenePrediction.STATUS_CLOSED,
                                animeProb = 0f,
                                liveProb = 0f,
                                uiProb = 0f,
                                isTransition = false,
                                errorCode = PluginSrScenePrediction.ERROR_SESSION_CLOSED
                            )
                        }
                        if (width <= 0 || height <= 0) {
                            return PluginSrScenePrediction(
                                statusCode = PluginSrScenePrediction.STATUS_INVALID_INPUT,
                                animeProb = 0f,
                                liveProb = 0f,
                                uiProb = 0f,
                                isTransition = false,
                                errorCode = PluginSrScenePrediction.ERROR_INVALID_DIMENSIONS
                            )
                        }
                        if (rgba.size < width * height * 4) {
                            return PluginSrScenePrediction(
                                statusCode = PluginSrScenePrediction.STATUS_INVALID_INPUT,
                                animeProb = 0f,
                                liveProb = 0f,
                                uiProb = 0f,
                                isTransition = false,
                                errorCode = PluginSrScenePrediction.ERROR_BUFFER_TOO_SMALL
                            )
                        }
                        return predA
                    }

                    override fun close() {
                        closed = true
                    }
                }
                return PluginSrSceneClassifierOpenResult(
                    statusCode = PluginSrSceneClassifierOpenResult.STATUS_OK,
                    classifier = session,
                    backendCode = session.backendCode,
                    errorCode = PluginSrSceneClassifierOpenResult.ERROR_NONE
                )
            }
        }

        val badOpen = factory.open(File("native"), File("weights.bin"), 0L, "")
        assertEquals(PluginSrSceneClassifierOpenResult.STATUS_WEIGHTS_INVALID, badOpen.statusCode)
        assertNull(badOpen.classifier)
        assertEquals(PluginSrSceneClassifierOpenResult.ERROR_WEIGHTS_SIZE_MISMATCH, badOpen.errorCode)
        assertEquals(
            badOpen,
            PluginSrSceneClassifierOpenResult(
                PluginSrSceneClassifierOpenResult.STATUS_WEIGHTS_INVALID,
                null,
                PluginSrSceneClassifier.BACKEND_UNKNOWN,
                PluginSrSceneClassifierOpenResult.ERROR_WEIGHTS_SIZE_MISMATCH
            )
        )

        val opened = factory.open(File("native"), File("weights.bin"), 985_733L, "d5c1c629")
        assertEquals(PluginSrSceneClassifierOpenResult.STATUS_OK, opened.statusCode)
        assertEquals(PluginSrSceneClassifier.BACKEND_NEON, opened.backendCode)
        val classifier = requireNotNull(opened.classifier)
        assertSame(classifier, opened.classifier)
        assertEquals(1, factory.factoryApiVersion)
        assertEquals(224, classifier.inputSize)
        assertEquals(0.84f, classifier.enterAnimeThreshold, 1e-6f)
        assertEquals(0.52f, classifier.exitAnimeThreshold, 1e-6f)
        assertTrue(classifier.isAvailable)
        assertTrue(classifier.isNativeLoaded)
        assertEquals(predA, classifier.classifyRgba(ByteArray(16), 2, 2, true))
        assertEquals(
            PluginSrScenePrediction.ERROR_INVALID_DIMENSIONS,
            classifier.classifyRgba(ByteArray(16), 0, 2, false).errorCode
        )
        assertEquals(
            PluginSrScenePrediction.ERROR_BUFFER_TOO_SMALL,
            classifier.classifyRgba(ByteArray(4), 2, 2, false).errorCode
        )

        classifier.close()
        classifier.close() // idempotent
        assertFalse(classifier.isAvailable)
        val closedPred = classifier.classifyRgba(ByteArray(16), 2, 2, true)
        assertEquals(PluginSrScenePrediction.STATUS_CLOSED, closedPred.statusCode)
        assertEquals(PluginSrScenePrediction.ERROR_SESSION_CLOSED, closedPred.errorCode)
    }
}
