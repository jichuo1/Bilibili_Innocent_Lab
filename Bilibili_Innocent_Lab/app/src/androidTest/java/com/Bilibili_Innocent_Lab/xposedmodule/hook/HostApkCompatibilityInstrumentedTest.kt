// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook

import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexFeatureFlags
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexSourceFingerprint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PageBoundaryAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HostVideoCardDividerHooks
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.StoryQualityHostAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.StoryQualityResourceAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PlayerBufferLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PlayerSpeedLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.SearchHomeRecommendLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerEndPageAdLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.LiveRoomElement
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.LiveRoomControlTargets
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.LiveRoomElementsViewFilter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.DynamicAvatarHeaderEdit
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.DynamicAvatarPage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.KotlinMossBridgeMembers
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.ProtobufBuilderPlan
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerEndPageRecommendLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.cards.HostOgvCardAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PgcAutoActivityPopupLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.BrandSplashDecoderAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.CommentClassicStyleLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.FollowFeedAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.KotlinDefaultWordsLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PlayerPopupPromotionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PlayerSpeedMenuAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.SponsorPlayerLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.StoryQualityPreferenceAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.StoryQualityLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexMeguvizAssistEngine
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PgcAutoActivityPopupPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import dalvik.system.DexClassLoader
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.lang.reflect.Modifier
import java.security.MessageDigest

/**
 * 手动宿主接入验证：把经签名检查的 APK 以只读文件放到模块 cache/host-compat/ 下，
 * 用 hostApk / hostSha256 / hostVersionCode / updateOwner / qualityOwner 参数显式运行。
 * 未提供 APK 时跳过，不把宿主打进测试包。宿主与模块的 AndroidX/Kotlin ClassLoader 隔离。
 *
 * 直接使用生产定位器和 PGC 安装期描述符校验，不安装 Hook、不写偏好、不启动宿主页面。
 * 结果只证明实际 Android 类解析和模型契约，不证明 LSPosed 注册、服务端下发或展示效果。
 */
@RunWith(AndroidJUnit4::class)
class HostApkCompatibilityInstrumentedTest {
    @Test
    fun verifyHostApkContracts() = verifyHostApk(fullContracts = true)

    /** 旧宿主不必具备新版全部协议，但新混淆 owner 与旧无关类同名时仍必须安全回退。 */
    @Test
    fun verifyVersionAnchors() = verifyHostApk(fullContracts = false)

    private data class HostFixture(
        val context: Context,
        val apk: File,
        val versionCode: Int,
        val versionName: String?,
        val sha: String,
        val loader: ClassLoader
    )

    private fun readHostFixture(): HostFixture {
        val arguments = InstrumentationRegistry.getArguments()
        val apkPath = arguments.getString("hostApk")
        assumeTrue("Requires an explicitly supplied host APK fixture", !apkPath.isNullOrBlank())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "host-compat").canonicalFile
        val apk = File(requireNotNull(apkPath)).canonicalFile
        assertEquals("Fixture must stay in the dedicated private cache directory", directory, apk.parentFile)
        assertTrue("Host fixture is missing", apk.isFile)
        assertFalse("ART requires read-only dynamically loaded code", apk.canWrite())
        val expectedVersion = requireNotNull(arguments.getString("hostVersionCode")).toInt()
        val expectedSha = requireNotNull(arguments.getString("hostSha256")).lowercase()
        val digest = MessageDigest.getInstance("SHA-256")
        apk.inputStream().use { stream ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        assertEquals("Host fixture content changed", expectedSha, sha)
        @Suppress("DEPRECATION")
        val identity = requireNotNull(context.packageManager.getPackageArchiveInfo(apk.path, 0))
        assertEquals("tv.danmaku.bili", identity.packageName)
        @Suppress("DEPRECATION")
        assertEquals(expectedVersion, identity.versionCode)

        val loader = DexClassLoader(
            apk.path, context.codeCacheDir.path, null, ClassLoader.getSystemClassLoader()
        )
        return HostFixture(context, apk, expectedVersion, identity.versionName, sha, loader)
    }

    /** Verify this single install registration against a hash-pinned APK, without launching its player. */
    @Test fun verifyEndPageAdContracts() {
        val (_, apk, version, versionName, sha, loader) = readHostFixture()
        val expected = requireNotNull(InstrumentationRegistry.getArguments().getString("endPageAdExpected"))
            .toBooleanStrict()
        val access = PlayerEndPageAdLocator.access(loader)
        val plan = HostFeaturePlanAudit.recordEndPageAdPlan(loader)
        val report = JSONObject()
            .put("evidence", "android-end-page-ad-members-and-synthetic-models")
            .put("version_code", version).put("version_name", versionName).put("sha256", sha)
            .put("expected_predicate", expected).put("plan", plan)
        val file = File(apk.parentFile, "$version-end-page-ad.json")
        file.writeText(report.toString(2))
        assertTrue("Installation plan failed: $plan", plan.optString("error").isEmpty())
        val result = plan.getJSONObject("result")
        val members = plan.getJSONArray("members")
        assertEquals("CM transformer presence differs from the audited sample", expected, access != null)
        if (access == null) {
            assertEquals("skipped", result.getString("state"))
            assertEquals("missing-end-page-ad-predicate", result.getString("reason"))
            assertEquals(0, members.length())
        } else {
            val gate = access.predicate
            assertEquals("members_resolved", result.getString("state"))
            assertTrue(result.getBoolean("complete"))
            assertEquals(1, result.getInt("planned_hooks"))
            assertEquals(1, members.length())
            assertEquals(gate.toGenericString(), members.getString(0))
            assertTrue("End-page predicate must implement a transformer interface method", gate.declaringClass.interfaces.any { contract ->
                contract.methods.any { method -> method.name == gate.name && method.returnType == gate.returnType &&
                    method.parameterTypes.contentEquals(gate.parameterTypes) }
            })
            val card = gate.parameterTypes.first()
            val getter = card.getMethod("getRelateCardType")
            val types = getter.returnType.enumConstants.associateBy { (it as Enum<*>).name }
            val classifications = JSONObject()
            for (name in listOf("AV", "CM")) {
                val builder = card.getMethod("newBuilder").invoke(null)!!
                builder.javaClass.getMethod("setRelateCardType", getter.returnType).invoke(builder, types.getValue(name))
                val instance = builder.javaClass.getMethod("build").invoke(builder)
                assertSame(types.getValue(name), getter.invoke(instance))
                val classifiedAsAd = access.isAd(instance)
                assertEquals("Unexpected production filter decision for $name", name == "CM", classifiedAsAd)
                classifications.put(name, classifiedAsAd)
            }
            report.put("synthetic_card_is_ad", classifications)
        }
        file.writeText(report.put("passed", true).toString(2))
    }

    /** Use real registration targets and host protobufs, without fetching any user's avatar list. */
    @Test fun dynamicAvatarSupplementFiltersOnlySelectedRows() {
        val (_, apk, version, versionName, sha, loader) = readHostFixture()
        val report = JSONObject().put("version_code", version).put("version_name", versionName).put("sha256", sha)
        val file = File(apk.parentFile, "$version-dynamic-avatar.json")
        fun checkRole(name: String, ok: Boolean) {
            report.put(name, ok)
            file.writeText(report.toString())
            assertTrue(name, ok)
        }
        val plan = HostFeaturePlanAudit.recordDynamicAvatarPlan(apk, loader)
        val methods = plan.getJSONArray("members").let { rows -> (0 until rows.length()).map(rows::getString) }
        val pkg = "com.bapis.bilibili.app.dynamic.v2."
        checkRole("java_sync", methods.any { it.contains("${pkg}DynamicMoss.executeQuickConsumeMoreAvatarList(") })
        checkRole("java_async", methods.any { it.contains("${pkg}DynamicMoss.${DynamicAvatarPage.RPC}(") })
        val kmoss = loader.loadClass(pkg + "KDynamicMoss")
        val callback = KotlinMossBridgeMembers.callbackEntry(kmoss, DynamicAvatarPage.RPC)
        val reply = loader.loadClass(DynamicAvatarPage.REPLY)
        val codec = requireNotNull(KotlinMossBridgeMembers.JavaReplyCodec.resolve(reply))
        val wireEntry = plan.optString("wire_entry")
        checkRole("kotlin_entry", callback != null && (callback.toGenericString() in methods ||
            (wireEntry.isNotEmpty() && wireEntry in methods)))
        val item = loader.loadClass(pkg + "UpListItem")
        val default = requireNotNull(reply.getMethod("getDefaultInstance").invoke(null))
        val replyBuilder = requireNotNull(ProtobufBuilderPlan.resolve(reply))
        val page = requireNotNull(DynamicAvatarPage.resolve(reply, replyBuilder))
        val itemBuilder = requireNotNull(ProtobufBuilderPlan.resolve(item))
        val state = requireNotNull(itemBuilder.method("setLiveStateValue", Integer.TYPE))
        val position = requireNotNull(itemBuilder.method("setPos", java.lang.Long.TYPE))
        val itemDefault = requireNotNull(item.getMethod("getDefaultInstance").invoke(null))
        fun row(live: Int, pos: Long) = itemBuilder.edit(itemDefault) {
            state.invoke(it, live)
            position.invoke(it, pos)
        }
        val upList = requireNotNull(replyBuilder.method("addAllUpList", Iterable::class.java))
        val offset = requireNotNull(replyBuilder.method("setOffset", String::class.java))
        val more = requireNotNull(replyBuilder.method("setHasMore", java.lang.Boolean.TYPE))
        fun pageOf(items: List<Any>): Any = replyBuilder.edit(default) {
            upList.invoke(it, items)
            offset.invoke(it, "fixture-offset")
            more.invoke(it, true)
        }
        fun rows(value: Any) = reply.getMethod("getUpListList").invoke(value) as List<*>
        val ordinary = row(0, 31)
        val unknown = row(127, 32)
        val payload = codec.parse(codec.serialize(pageOf(listOf(row(1, 30), ordinary, unknown, row(2, 33)))))
        val original = rows(payload)
        val filtered = page.filter(payload, false)
        val whole = page.filter(payload, true)
        val visible = rows(filtered)
        checkRole("whole_empty", rows(whole).isEmpty() && original.size == 4)
        checkRole("live_only", visible == listOf(original[1], original[2]) && rows(payload).size == 4)
        checkRole("ordinary_identity", visible[0] === original[1] && visible[1] === original[2])
        checkRole("pagination", listOf(filtered, whole).all {
            reply.getMethod("getOffset").invoke(it) == "fixture-offset" && reply.getMethod("getHasMore").invoke(it) == true
        })
        val plain = pageOf(listOf(ordinary, unknown))
        checkRole("unchanged_no_live", page.filter(plain, false) === plain)
        checkRole("default_untouched", page.filter(default, true) === default && page.filter(default, false) === default)
        val header = loader.loadClass(pkg + "CardVideoUpList")
        val headerPlan = requireNotNull(ProtobufBuilderPlan.resolve(header))
        val advertised = headerPlan.edit(requireNotNull(header.getMethod("getDefaultInstance").invoke(null))) {
            requireNotNull(headerPlan.method("setShowLiveNum", Integer.TYPE)).invoke(it, 2)
        }
        val cleaned = requireNotNull(DynamicAvatarHeaderEdit(header, headerPlan).edit(advertised))
        val getCount = header.getMethod("getShowLiveNum")
        checkRole("initial_count", getCount.invoke(advertised) == 2 && getCount.invoke(cleaned) == 0)
        file.writeText(report.put("passed", true).toString())
    }

    /** Inspect the captured room registration and the compiled host layouts without running a stream. */
    @Test fun verifyLiveRoomElementsContracts() {
        val (context, apk, version, versionName, sha, loader) = readHostFixture()
        @Suppress("DEPRECATION")
        val info = requireNotNull(context.packageManager.getPackageArchiveInfo(apk.path, 0)?.applicationInfo)
        info.sourceDir = apk.path
        info.publicSourceDir = apk.path
        val resources = context.packageManager.getResourcesForApplication(info)
        val plan = HostFeaturePlanAudit.recordLiveRoomElementsPlan(loader, resources)
        assertTrue("Live room registration failed: $plan", plan.optString("error").isEmpty())
        val members = plan.getJSONArray("members")
        assertTrue("The room Activity must own the hook: $members", (0 until members.length()).any {
            members.getString(it).contains("com.bilibili.bililive.room.ui.roomv3.LiveRoomActivityV3.onCreate(android.os.Bundle)")
        })
        val layouts = mapOf(
            "bili_ad_live_room_game_big_card_view" to listOf("live_game_card_top", "live_game_card_root_view",
                "live_game_card_auth", "live_game_card_policy", "live_game_card_btn"),
            "live_room_landscape_input_danmu" to listOf("live_audio_to_text_btn", "live_send_danmaku"),
            "live_room_landscape_lock_orientation" to listOf("orientation_lock")
        )
        val checked = JSONObject()
        for ((layout, anchors) in layouts) {
            val id = resources.getIdentifier(layout, "layout", info.packageName)
            assertTrue("Missing host layout $layout", id != 0)
            val children = mutableSetOf<String>()
            resources.getLayout(id).use { xml ->
                while (xml.next() != XmlPullParser.END_DOCUMENT) {
                    if (xml.eventType != XmlPullParser.START_TAG) continue
                    val child = xml.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "id", 0)
                    if (child != 0) children.add(resources.getResourceEntryName(child))
                }
            }
            assertTrue("$layout missing ${anchors - children}", children.containsAll(anchors))
            checked.put(layout, JSONArray(anchors))
        }
        // Replay the host layout's actual IDs and parent-child relationships with inert Views.
        // Host image loaders, WebViews and room services are deliberately never instantiated.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val archiveResources = resources
            val archiveContext = object : ContextWrapper(context) {
                private val archiveTheme = archiveResources.newTheme()
                override fun getResources() = archiveResources
                override fun getTheme() = archiveTheme
            }
            val shareIcon = resources.getIdentifier("ic_live_menu_share", "drawable", info.packageName)
            assertTrue(shareIcon != 0)
            val share = LiveRoomControlTargets.landscape.single { it.element == LiveRoomElement.SHARE }
            val image = ImageView(archiveContext)
            image.setImageResource(shareIcon)
            assertTrue("Host share drawable is recognized after setImageResource", share.mayHide(image))
            image.setImageDrawable(null)
            assertFalse(share.mayHide(image))
            val screen = FrameLayout(context)
            val chat = View(context)
            screen.addView(chat)
            val stack = ArrayDeque<ViewGroup>().apply { addLast(screen) }
            val layout = resources.getIdentifier("bili_ad_live_room_game_big_card_view", "layout", info.packageName)
            resources.getLayout(layout).use { xml ->
                while (xml.next() != XmlPullParser.END_DOCUMENT) {
                    when (xml.eventType) {
                        XmlPullParser.START_TAG -> {
                            val node = if (xml.name == "LinearLayout") LinearLayout(context) else FrameLayout(context)
                            node.id = xml.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "id", View.NO_ID)
                            stack.last().addView(node)
                            stack.addLast(node)
                        }
                        XmlPullParser.END_TAG -> stack.removeLast()
                    }
                }
            }
            val filter = LiveRoomElementsViewFilter(setOf(LiveRoomElement.GAME_PROMOTION),
                { resources.getIdentifier(it, "id", info.packageName) }, emptyList(), emptyList(), emptyList(),
                emptySet()) { assertEquals(LiveRoomElement.GAME_PROMOTION, it) }
            filter.apply(screen, landscape = false)
            assertEquals("Game promo layout must collapse as a unit", View.GONE, screen.getChildAt(1).visibility)
            assertEquals("Unselected room content remains visible", View.VISIBLE, chat.visibility)
            filter.release()
            assertEquals(View.VISIBLE, screen.getChildAt(1).visibility)
        }
        File(apk.parentFile, "$version-live-room.json").writeText(JSONObject()
            .put("version_code", version).put("version_name", versionName).put("sha256", sha)
            .put("plan", plan).put("verified_layouts", checked).put("portrait_game_layout_replay", true)
            .put("passed", true).toString(2))
    }

    private fun verifyHostApk(fullContracts: Boolean) {
        val (context, apk, expectedVersion, versionName, sha, loader) = readHostFixture()
        val directory = requireNotNull(apk.parentFile)
        val arguments = InstrumentationRegistry.getArguments()
        val archiveRefresh = fullContracts && arguments.getString("archiveRefresh") == "true"
        val expectedUpdateOwner = arguments.getString("updateOwner")
        val expectedQualityOwner = arguments.getString("qualityOwner")
        if (!archiveRefresh) {
            requireNotNull(expectedUpdateOwner)
            requireNotNull(expectedQualityOwner)
        }
        val started = SystemClock.elapsedRealtime()
        val quick = requireNotNull(VersionAdapter.quickLocate(loader,
            com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptPlan.full(), hostVersionCode = expectedVersion))
        val elapsed = SystemClock.elapsedRealtime() - started
        val refreshStarted = SystemClock.elapsedRealtime()
        var mineEvidence: JSONObject? = null
        val result = if (archiveRefresh) {
            val source = requireNotNull(DexSourceFingerprint.inspectCodePaths(listOf(apk.path)))
            val fixtureCache = java.nio.file.Files.createTempDirectory(directory.toPath(), "$expectedVersion-cold-").toFile()
            val fixtureContext = object : ContextWrapper(context) {
                override fun getCacheDir() = fixtureCache
            }
            requireNotNull(VersionAdapter.locateArchiveContracts(fixtureContext, loader, source, expectedVersion,
                VersionAdapter.buildHostFingerprint(expectedVersion.toLong(), versionName.orEmpty(), apk.length(), apk.lastModified()),
                archiveFeatureFlags()) { planned, query ->
                mineEvidence = runCatching { archiveMineEvidence(loader, planned, query) }
                    .getOrElse { JSONObject().put("query_planned", planned).put("query_state", "UNREADABLE_MEMBERS") }
            })
        } else quick
        val refreshElapsed = SystemClock.elapsedRealtime() - refreshStarted
        val snapshot = result.toJson()
        val pgcRuntime = result.pgcAutoActivityPopup?.let {
            PgcAutoActivityPopupLocator.resolveRuntime(loader, it)
        }
        val evidence = if (fullContracts) "android-apk-contracts-only" else "android-version-anchors-only"
        val report = JSONObject()
            .put("evidence", evidence)
            .put("version_name", versionName)
            .put("version_code", expectedVersion)
            .put("sha256", sha)
            .put("cold_locate_ms", elapsed)
            .put("pgc_runtime_descriptor_valid", pgcRuntime != null)
            .put("adaptation", snapshot)
        if (archiveRefresh) {
            val registry = HookPointRegistry(loader)
            report.put("direct_adaptation", quick.toJson())
                .put("archive_mine_entry", requireNotNull(mineEvidence).put("cached_model", result.mineAccountMine != null)
                    .put("cached_builder_count", result.mineAccountMine?.buildMethods?.size ?: 0))
                .put("archive_refresh_ms", refreshElapsed)
                .put("archive_anchor_descriptors", JSONObject()
                    .put("update_network", archiveAnchorDescriptor(registry, "update", result.blockUpdate))
                    .put("default_quality", archiveAnchorDescriptor(registry, "quality", result.playerQuality?.defaultQualityMethod)))
                .put("anchor_expectations", JSONObject()
                    .put("update_owner_supplied", expectedUpdateOwner != null)
                    .put("quality_owner_supplied", expectedQualityOwner != null))
        }
        // 先留完整快照，即使后续断言失败也能定位到实际缺失的载体/字段。
        val suffix = if (fullContracts) "contracts" else "anchors"
        val label = arguments.getString("reportLabel")?.also {
            require(it.matches(Regex("[a-z0-9-]{1,40}"))) { "Invalid fixture report label" }
        }
        val reportFile = File(directory, "$expectedVersion-$suffix${label?.let { "-$it" }.orEmpty()}.json")
        reportFile.writeText(report.toString(2))
        if (archiveRefresh) {
            report.put("quality_refresh_plan", runCatching { HostFeaturePlanAudit.qualityRefreshPlan(loader, quick, result) }
                .getOrElse { JSONObject().put("verified", false).put("error", it.javaClass.simpleName) })
            reportFile.writeText(report.toString(2))
        }

        assertTrue("Invalid adaptation cache contract", result.isUsableWith(result.hostFingerprint))
        assertEquals(result, VersionAdapter.AdaptResult.fromJson(snapshot))
        val update = requireNotNull(result.blockUpdate) { "Update entry unresolved" }
        val quality = requireNotNull(result.playerQuality?.defaultQualityMethod) { "Quality entry unresolved" }
        expectedUpdateOwner?.let { assertEquals(it, update.className) }
        expectedQualityOwner?.let { assertEquals(it, quality.className) }
        if (!fullContracts) {
            // 该报告只验新旧入口选择，不可当成旧宿主全功能或页面验收。
            report.put("passed", true)
            reportFile.writeText(report.toString(2))
            return
        }
        val moduleOnlyMineEntry = if (expectedVersion == 9190200 || expectedVersion == 9190400) {
            assertNull("The 9.19 BIL-only instance must not enter the old roaming contract", result.mineEntry)
            requireNotNull(VersionAdapter.locateMineEntry(loader, allowModuleInstance = true)).also { entry ->
                val build = entry.buildMethods.single()
                assertEquals("ug", build.methodName)
                assertEquals(listOf("tv.danmaku.bili.ui.main2.api.AccountMine"), build.paramClassNames)
                assertEquals("a1", entry.groupListField)
                assertEquals("Z0", entry.adapterField)
                assertEquals("tv.danmaku.bili.ui.main2.mine.HomeUserCenterFragment\$e", entry.clickMethod.className)
                assertEquals("c", entry.clickMethod.methodName)
                report.put("npatch_module_only_mine_entry", entry.toJson())
                reportFile.writeText(report.toString(2))
            }
        } else if (archiveRefresh && result.mineEntry == null) {
            VersionAdapter.locateMineEntry(loader, allowModuleInstance = true,
                verifiedModuleBuild = result.mineAccountMine?.buildMethods?.singleOrNull())?.also { entry ->
                report.put("npatch_module_only_mine_entry", entry.toJson())
                reportFile.writeText(report.toString(2))
            }
        } else null
        if (arguments.getString("featurePlans") == "true") {
            HostFeaturePlanAudit.collect(context, apk, loader, result, report, reportFile, expectedVersion, archiveRefresh)
        }
        if (arguments.getString("optionalAdapters") == "true") {
            verifyOptionalAdapters(apk, loader, report, reportFile)
        }
        assertEquals(
            setOf("stream_quality", "vip_entitlement", "codec"),
            result.playerQuality?.capabilitySignals?.toSet()
        )
        assertNotNull("Modern comment Handler", result.commentHigh)
        // HookEntry 独立注册高低两条评论路径。9.10/9.11 保留 t0 类但已无旧绑定方法，
        // 只有 high 已解析时才允许 low 缺失；原始诊断仍完整保留在报告里。
        val missing = result.diagnostics.filter {
            it.state == VersionAdapter.AdaptState.MISSING &&
                !(it.id == "comment.low" && result.commentHigh != null) &&
                !(it.id == "mine.entry" && moduleOnlyMineEntry != null)
        }
        report.put("unresolved_contract_ids", JSONArray(missing.map { it.id }))
            .put("module_only_mine_entry_resolved", moduleOnlyMineEntry != null)
        reportFile.writeText(report.toString(2))
        assertTrue("Unresolved host contracts: $missing", missing.isEmpty())
        assertNotNull("Home component Fragment boundary", result.homeComponents)
        assertNotNull("AccountMine.sectionListV2 data boundary", result.mineAccountMine)
        assertNotNull("PGC play_half_container descriptor order/type/nullability", pgcRuntime)
        assertNotNull("Home vertical route intent sanitizer", result.homeRecommendFeed?.intentHandlerOnCreate)
        assertNotNull("Related-video response writeback service", result.videoRelate?.detailRelateService)

        val interactive = requireNotNull(result.playerInteractiveOverlays)
        val families = interactive.families.associateBy { it.replyClassName }
        VersionAdapter.PLAYER_INTERACTIVE_MOSS_FAMILIES.forEach { spec ->
            val family = requireNotNull(families[spec.replyClassName])
            assertEquals(spec.clearNames.toSet(), family.guideClears.map { it.methodName }.toSet())
            assertNotNull("Guide default-instance guard", family.guideDefault)
            assertEquals(spec.dmClearNames.toSet(), family.dmClears.map { it.methodName }.toSet())
            if (spec.dmClassName != null) {
                assertNotNull("Secondary DM carrier", family.dmGetter)
                assertNotNull("DM default-instance guard", family.dmDefault)
            }
            assertFalse(family.guideClears.any {
                it.methodName == VersionAdapter.PLAYER_INTERACTIVE_PRESERVED_VIDEO_POINT_CLEAR
            })
        }
        assertEquals(3, interactive.mossExecutes.size)
        assertNotNull("Command DM carrier", interactive.commandClear)
        assertNotNull("Command default-instance guard", interactive.commandDefault)
        assertNotNull("TV promotion image metadata carrier", interactive.commandActivityMetaClear)

        verifyPgcModelFilter(requireNotNull(pgcRuntime), requireNotNull(result.pgcAutoActivityPopup))
        report.put("pgc_model_filter_verified", true)
        val resolvedMembers = verifyMembers(snapshot, loader)
        assertTrue("Empty member coverage", resolvedMembers > 0)
        report.put("resolved_members", resolvedMembers)
        report.optJSONObject("direct_member_contracts")?.let { checks ->
            val unresolved = checks.keys().asSequence().filterNot { checks.getJSONObject(it).getBoolean("resolved") }.toList()
            assertTrue("Unresolved direct or deferred member contracts: $unresolved", unresolved.isEmpty())
        }
        if (archiveRefresh) assertTrue("Quality refresh registration mismatch",
            report.getJSONObject("quality_refresh_plan").getBoolean("verified"))
        report.put("passed", true)
        reportFile.writeText(report.toString(2))
    }

    private fun archiveMineEvidence(loader: ClassLoader, planned: Boolean, query: DexAssistResult?): JSONObject {
        val fragmentName = "tv.danmaku.bili.ui.main2.mine.HomeUserCenterFragment"
        val fragment = KavaMemberLookup.classOrNull(loader, fragmentName)
        val item = KavaMemberLookup.classOrNull(loader, "com.bilibili.lib.homepage.mine.MenuGroup\$Item")
        val account = KavaMemberLookup.classOrNull(loader, "tv.danmaku.bili.ui.main2.api.AccountMine")
        val fields = fragment?.let { KavaMemberLookup.declaredFields(it) }.orEmpty()
        val members = fragment?.let { KavaMemberLookup.declaredMethods(it) }.orEmpty()
        val clickOwners = (fragment?.declaredClasses.orEmpty().map { it.name } +
            listOf("$fragmentName\$e", "$fragmentName\$i")).distinct().mapNotNull { KavaMemberLookup.classOrNull(loader, it) }
        val candidates = (query as? DexAssistResult.Candidates)?.methods.orEmpty().map {
            VersionAdapter.HookPoint(it.declaringClass.name, it.name, it.parameterTypes.map { type -> type.name })
        }
        fun candidateCount(params: List<Class<*>?>) = members.count {
            java.lang.reflect.Modifier.isPublic(it.modifiers) && java.lang.reflect.Modifier.isFinal(it.modifiers) &&
                !java.lang.reflect.Modifier.isStatic(it.modifiers) && !it.isSynthetic && it.returnType == Void.TYPE &&
                it.parameterTypes.toList() == params
        }
        return JSONObject().put("query_planned", planned).put("query_state", when (query) {
            is DexAssistResult.Candidates -> "CANDIDATES"
            is DexAssistResult.Unavailable -> query.reason.name
            null -> if (planned) "NO_DEX_SOURCE" else "NOT_REQUESTED"
        }).put("candidate_count", candidates.size)
            .put("fragment_present", fragment != null).put("model_types_present", item != null && account != null)
            .put("one_argument_builders", candidateCount(listOf(account)))
            .put("two_argument_builders", candidateCount(listOf(account, Boolean::class.javaPrimitiveType)))
            .put("group_list_fields", fields.count { !java.lang.reflect.Modifier.isStatic(it.modifiers) && List::class.java.isAssignableFrom(it.type) })
            .put("click_owners", clickOwners.count { owner -> KavaMemberLookup.declaredMethods(owner) { method ->
                java.lang.reflect.Modifier.isPublic(method.modifiers) && java.lang.reflect.Modifier.isFinal(method.modifiers) &&
                    !java.lang.reflect.Modifier.isStatic(method.modifiers) && !method.isSynthetic &&
                    method.returnType == Void.TYPE && method.parameterTypes.toList() == listOf(item)
            }.size == 1 })
            .put("bound_module_entries", candidates.count { VersionAdapter.locateMineEntry(loader, true, it) != null })
    }

    private fun archiveAnchorDescriptor(
        registry: HookPointRegistry, id: String, point: VersionAdapter.HookPoint?
    ): JSONObject {
        if (point == null) return JSONObject().put("status", "missing_point")
        val member = registry.resolveAdapted("audit.anchor.$id", point.className, point.methodName, point.paramClassNames)
            ?: return JSONObject().put("status", "unresolved_member")
        return methodFingerprint(member)
    }

    private fun methodFingerprint(member: java.lang.reflect.Method): JSONObject {
        val prototype = java.lang.invoke.MethodType.methodType(member.returnType, member.parameterTypes.toList())
            .toMethodDescriptorString()
        val descriptor = "L${member.declaringClass.name.replace('.', '/')};->${member.name}$prototype"
        val digest = MessageDigest.getInstance("SHA-256").digest(descriptor.toByteArray(Charsets.UTF_8))
        return JSONObject().put("status", "resolved").put("modifiers", member.modifiers)
            .put("sha256", digest.joinToString("") { "%02x".format(it.toInt() and 0xff) })
    }

    // Process-, account- and separate-module contracts retain their own environment requirements.
    private fun archiveFeatureFlags() = DexFeatureFlags(
        kotlinDefaultWordsEnabled = true, sponsorBlockEnabled = true, commentClassicStyleEnabled = true,
        playerPopupPromotionEnabled = true, brandSplashCustomEnabled = true, followFeedStyleEnabled = true,
        playerQualityEnabled = true, playerSpeedMenuEnabled = true, playerSpeedSessionEnabled = true,
        playerSpeedCalculatorEnabled = true, searchHomeRecommendEnabled = true, playerEndPageRecommendEnabled = true,
        homeChromeEnabled = true, homeChromeIconOnly = true, homeTopTabCenteringEnabled = true,
        blockUpdateEnabled = true, commentTopologyEnabled = true, kmpGrpcWireEnabled = true,
        detailSpecialTagEnabled = true, commentReplyButtonEnabled = true, homeRecommendEarlyLoadEnabled = true,
        commentQuickReplyEnabled = true, pausedAdEnabled = true, brandSplashSkipEnabled = true,
        aiDeclaredVideoEnabled = true, followUpRecommendEnabled = true, detailRelateGameEnabled = true,
        storyDanmakuToggleHidden = true, playerSpeedLongPressEnabled = true, splashAutoNightEnabled = true
    )

    /** 显式 opt-in：关闭中的功能也复核其真实成员，全部查询共享一次原生 DEX 会话。 */
    private fun verifyOptionalAdapters(apk: File, loader: ClassLoader, report: JSONObject, file: File) {
        val storyPlan = StoryQualityLocator.planned(loader, null, true, false)
        val popupPlan = PlayerPopupPromotionAdapter.planned(loader, null, emptySet(), true)
        val classicPlan = CommentClassicStyleLocator.missing(loader)
        val brandPlanned = BrandSplashDecoderAdapter.needsQuery(loader, null, true, false)
        val speedPlanned = PlayerSpeedMenuAdapter.needsQuery(loader, null, true, false)
        val followPlanned = FollowFeedAdapter.needsQuery(loader, null, true, false)
        val words = KotlinDefaultWordsLocator.direct(loader)
        val sponsor = SponsorPlayerLocator.direct(loader)
        val pagePlan = PageBoundaryAdapter.planned(loader, null, true, true, emptySet(), styleEnabled = true)
        val queries = buildSet {
            addAll(pagePlan)
            addAll(storyPlan)
            addAll(popupPlan.map { it.query })
            addAll(classicPlan.map { it.query })
            if (brandPlanned) add(BrandSplashDecoderAdapter.query)
            if (speedPlanned) add(PlayerSpeedMenuAdapter.query)
            if (followPlanned) addAll(FollowFeedAdapter.queries)
            if (words == null && KotlinDefaultWordsLocator.applicable(loader)) add(DexAssistQuery.SEARCH_DEFAULT_WORDS_KOTLIN)
            if (sponsor == null && SponsorPlayerLocator.applicable(loader)) addAll(SponsorPlayerLocator.queries)
        }
        val session = DexAssistSession(DexMeguvizAssistEngine, listOf(apk.path), loader, queries)
        val pagePoints = PageBoundaryAdapter.locate(loader, null, session, pagePlan)
        report.put("page_boundaries", pagePoints?.toJson())
        val entries = JSONObject()
        val missing = ArrayList<String>()
        fun check(id: String, test: () -> Boolean) {
            val result = runCatching(test)
            val passed = result.getOrDefault(false)
            entries.put(id, JSONObject().put("passed", passed).put("error", result.exceptionOrNull()?.toString()))
            if (!passed) missing += id
        }
        check("search.kotlin_default_words") {
            val point = words ?: KotlinDefaultWordsLocator.select(
                (session.result(DexAssistQuery.SEARCH_DEFAULT_WORDS_KOTLIN) as? DexAssistResult.Candidates)?.methods.orEmpty())
            point != null
        }
        check("player.sponsor") { sponsor != null || SponsorPlayerLocator.assisted(loader, session) != null }
        check("player.sponsor.story") {
            com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.SponsorStoryAccess.resolve(loader) != null
        }
        check("comment.classic_style") {
            val points = CommentClassicStyleLocator.locate(loader, session, true)
            CommentClassicStyleLocator.missing(loader, points).isEmpty()
        }
        check("player.popup_promotion") {
            val points = PlayerPopupPromotionAdapter.locate(loader, session, true, null, popupPlan)
            PlayerPopupPromotionAdapter.missing(loader, points).isEmpty()
        }
        check("brand_splash.decoder") {
            val point = BrandSplashDecoderAdapter.locate(loader, session, true, null, brandPlanned)
            BrandSplashDecoderAdapter.resolve(loader, point) != null
        }
        check("dynamic.follow_feed") {
            val point = FollowFeedAdapter.locate(loader, session, true, null, followPlanned)
            val access = FollowFeedAdapter.resolve(loader, point)
            report.put("follow_feed_core", access != null)
                .put("follow_feed_personal", access?.personalDecoration != null)
                .put("follow_feed_separator", access?.separator != null)
            access != null && access.personalDecoration != null && access.separator != null
        }
        check("player.story_quality") {
            report.put("story_query_states", JSONObject().apply {
                for (query in storyPlan) {
                    when (val result = session.result(query)) {
                        is DexAssistResult.Candidates -> put(query.name, "CANDIDATES")
                        is DexAssistResult.Unavailable -> put(query.name, result.reason.name)
                    }
                }
            })
            val points = StoryQualityLocator.locate(loader, session, null, storyPlan)
            report.put("story_points", points?.toJson())
            val preference = points?.preferenceClassName?.let { KavaMemberLookup.classOrNull(loader, it) }
            report.put("story_preference_valid", preference?.let { StoryQualityPreferenceAccess.resolve(loader, it) } != null)
                .put("story_points_valid", StoryQualityLocator.validated(loader, points) != null)
            report.put("story_preference_shape", JSONArray(listOfNotNull(preference).flatMap { listOf(it) + it.declaredClasses }.map { type ->
                JSONObject().put("class", type.name).put("modifiers", type.modifiers)
                    .put("fields", JSONArray(type.declaredFields.map { it.toGenericString() }))
                    .put("constructors", JSONArray(type.declaredConstructors.map { it.toGenericString() }))
            }))
            val setting = KavaMemberLookup.classOrNull(loader, StoryQualityLocator.SETTING_COMPANION)
            report.put("story_setting_readers", JSONArray(setting?.declaredMethods?.filter { it.name == "getInt" }?.map { it.toGenericString() }.orEmpty()))
            StoryQualityLocator.resolve(loader, points) != null && points?.policyMethod != null &&
                points.resourceSelectionMethod != null && points.matchPreferenceMethod != null
        }
        check("player.speed_menu") {
            val points = PlayerSpeedMenuAdapter.locate(loader, session, null, true, speedPlanned)
            PlayerSpeedMenuAdapter.complete(loader, PlayerSpeedMenuAdapter.resolve(loader, points))
        }
        // 安装期运行访问器也必须接通；描述符或语义角色存在不等于整个对象关系可用。
        check("player.story_runtime") {
            val points = StoryQualityLocator.locate(loader, session, null, storyPlan)
            val roles = StoryQualityLocator.resolve(loader, points)
            val access = roles?.let { StoryQualityHostAccess.resolve(loader, it) }
            report.put("story_reparse_ready", access?.reparseReady == true)
            access != null && access.reparseReady
        }
        check("player.story_resource") { StoryQualityResourceAccess.resolve(loader) != null }
        check("player.buffer_runtime") { PlayerBufferLocator.resolve(loader) != null }
        check("player.long_press") { PlayerSpeedLocator.longPress(loader) != null }
        check("player.long_press_speed") { PlayerSpeedLocator.longPressSpeed(loader) != null }
        check("player.default_speed") { PlayerSpeedLocator.defaultSpeed(loader) != null }
        check("search.home_recommend") {
            val points = SearchHomeRecommendLocator.locate(loader, pagePoints)
            report.put("search_home_delivery_candidates", points?.deliveryCandidateCount)
            points != null && points.delivery != null && (!points.stateExpected || points.state != null)
        }
        check("player.end_page_recommend") {
            val points = PlayerEndPageRecommendLocator.resolve(loader, pagePoints?.endPageMerger)
            points != null && points.canCopy && points.sync != null && points.async != null && points.mergedList != null
        }
        check("appearance.ogv_cards") {
            val resolution = HostOgvCardAdapter.resolve(loader, pagePoints?.cardSurfaces.orEmpty())
            resolution.families.singleOrNull { it.id == "double" }?.points?.singleOrNull()?.let { card ->
                report.put("ogv_double_binding", methodFingerprint(card.method)
                    .put("modifier_index", card.modifierIndex).put("composer_index", card.composerIndex)
                    .put("changed_index", card.changedIndex).put("has_defaults", card.defaultsIndex != null))
            }
            report.put("ogv_families", JSONArray(resolution.families.map { family ->
                JSONObject().put("id", family.id).put("applicable", family.applicable)
                    .put("points", family.points.size).put("reason", family.reason)
            }))
            resolution.families.filter { it.applicable }.all { it.points.isNotEmpty() }
        }
        check("appearance.pegasus_divider") {
            HostVideoCardDividerHooks.pegasusBoundary(loader, pagePoints?.cardSurfaces?.get("pegasus_divider")) != null
        }
        val dexResults = JSONObject()
        queries.forEach { query ->
            dexResults.put(query.name, when (val result = session.result(query)) {
                is DexAssistResult.Candidates -> JSONObject().put("methods", JSONArray(result.methods.map { it.toGenericString() }))
                is DexAssistResult.Unavailable -> JSONObject().put("unavailable", result.reason.name)
            })
        }
        report.put("optional_adapters", entries).put("dex_queries", JSONArray(queries.map { it.name }))
            .put("dex_results", dexResults)
        file.writeText(report.toString(2))
        assertTrue("Unresolved opt-in host adapters: $missing", missing.isEmpty())
    }

    /** 用真实模型和描述器重建，而非模块测试桩，验证半屏置空与其余字段保留。 */
    private fun verifyPgcModelFilter(
        runtime: PgcAutoActivityPopupLocator.RuntimePoint,
        points: VersionAdapter.PgcAutoActivityPopupPoints
    ) {
        val popup = requireNotNull(KavaMemberLookup.constructorOrNull(
            runtime.popupType, String::class.java, String::class.java
        )).newInstance("host-compat-fixture", "about:blank")
        val values = Array<Any?>(runtime.parameterCount) { index ->
            when (points.constructorParameters[index]) {
                "int" -> 17
                "java.util.List" -> arrayListOf<Any>()
                else -> null
            }
        }
        values[runtime.popupIndex] = popup
        val descriptor = requireNotNull(KavaMemberLookup.constructorOrNull(
            runtime.construct.declaringClass
        )).newInstance()
        val originalModel = runtime.construct.invoke(descriptor, values as Any)
        assertTrue(runtime.modelType.isInstance(originalModel))
        assertSame(popup, runtime.popupField.get(originalModel))
        val filtered = PgcAutoActivityPopupPolicy.filter(
            values, runtime.parameterCount, runtime.popupIndex, runtime.popupType
        ) as PgcAutoActivityPopupPolicy.Decision.Filtered
        assertSame("Original input must remain intact", popup, values[runtime.popupIndex])
        val filteredModel = runtime.construct.invoke(descriptor, filtered.values as Any)
        assertTrue(runtime.modelType.isInstance(filteredModel))
        assertNull(runtime.popupField.get(filteredModel))
        KavaMemberLookup.fields(runtime.modelType, includeSuperclasses = false, makeAccessible = true) {
            !Modifier.isStatic(it.modifiers) && it != runtime.popupField
        }.forEach { field ->
            if (field.type.isPrimitive) {
                assertEquals(field.name, field.get(originalModel), field.get(filteredModel))
            } else {
                assertSame(field.name, field.get(originalModel), field.get(filteredModel))
            }
        }
    }

    /** 重解完整签名，避免离线审计与运行时定位器各自命中不同重载而给出假通过。 */
    private fun verifyMembers(value: Any?, loader: ClassLoader): Int = when (value) {
        is JSONObject -> {
            var count = 0
            if (value.has("cls") && value.has("params")) {
                val owner = requireNotNull(KavaMemberLookup.classOrNull(loader, value.getString("cls")))
                val parameters = value.getJSONArray("params")
                val types = Array(parameters.length()) { index ->
                    val name = parameters.getString(index)
                    primitiveTypes[name] ?: Class.forName(name, false, loader)
                }
                if (value.has("m")) {
                    val method = value.getString("m")
                    val member = if (method == "<init>") {
                        KavaMemberLookup.constructorOrNull(owner, *types)
                    } else KavaMemberLookup.methodOrNull(owner, method, *types)
                    assertNotNull("${owner.name}#$method", member)
                    count++
                } else if (value.has("list_index")) {
                    assertNotNull("${owner.name} constructor", KavaMemberLookup.constructorOrNull(owner, *types))
                    count++
                }
            }
            value.keys().forEach { count += verifyMembers(value.opt(it), loader) }
            count
        }
        is JSONArray -> (0 until value.length()).sumOf { verifyMembers(value.opt(it), loader) }
        else -> 0
    }

    private val primitiveTypes = mapOf(
        "boolean" to Boolean::class.javaPrimitiveType,
        "byte" to Byte::class.javaPrimitiveType,
        "char" to Char::class.javaPrimitiveType,
        "short" to Short::class.javaPrimitiveType,
        "int" to Int::class.javaPrimitiveType,
        "long" to Long::class.javaPrimitiveType,
        "float" to Float::class.javaPrimitiveType,
        "double" to Double::class.javaPrimitiveType
    )
}
