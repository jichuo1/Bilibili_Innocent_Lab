// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook

import android.content.res.Resources
import android.widget.TextView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.HomeRecommendEarlyLoadAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PlayerBufferLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PlayerSpeedSessionLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexMeguvizAssistEngine
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexMeguvizQueries
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PegasusLoadMoreShape
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.TitleFreeCopyPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.freecopy.FreeCopyFeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.matchesDetailPromotionRenderMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.matchesDetailRelateAdRenderMethod
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import io.github.jichuo1.dexmeguviz.RuntimeMemberBinder
import java.io.File
import java.lang.reflect.Modifier
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser

/** Host members outside the initial registrar plan. This fixture never creates a player or executes a callback. */
internal object HostDirectFeatureAudit {
    private data class Profile(
        val core: String,
        val preparedListener: String,
        val earlyLoadListener: String,
        val detailProvider: String
    )

    private const val PEGASUS_WIDGET = "com.bilibili.pegasus.widget."
    private const val RECYCLER = "androidx.recyclerview.widget.RecyclerView"
    private const val AD_DETAIL = "com.bilibili.gripper.api.ad.biz.videodetail."
    private const val AD_UNDER = AD_DETAIL + "underplayer."
    private const val DECORATED_CORE =
        "com.bilibili.ship.theseus.united.player.oldway.playercontainer." +
            "TheseusPlayerContainerProvider\$providePlayerContainer\$playerContainer\$1\$1\$1"
    private val profiles = mapOf(
        9180100 to Profile("sz1.A", "sz1.u", PEGASUS_WIDGET + "h", "Q10.u"),
        9180200 to Profile("rz1.G", "rz1.B", PEGASUS_WIDGET + "i", "Q10.s"),
        9180300 to Profile("sz1.C", "sz1.x", PEGASUS_WIDGET + "h", "Q10.s"),
        9190200 to Profile("rwq1", "mwq1", "d571", "dgt0"),
        9190400 to Profile("rwq1", "mwq1", "d571", "dgt0")
    )

    /** Bind every candidate from a complete DEX query before narrowing it by its ART roles. */
    private fun discoverOwners(apk: File, loader: ClassLoader): Map<String, Result<List<Class<*>>>> =
        DexMeguvizAssistEngine.withArchiveSnapshot(apk.path) { snapshot ->
            val generation = Any()
            val identity = snapshot.info().snapshotId
            mapOf(
                "onPrepared" to "(Ltv/danmaku/ijk/media/player/IMediaPlayer;)V",
                "getUnderPlayer" to "()Lcom/bilibili/gripper/api/ad/biz/videodetail/underplayer/IAdUnderPlayer;"
            ).mapValues { (name, prototype) -> runCatching {
                // Offline owner inventory can exceed the narrower production per-feature candidate budget.
                val rule = JSONObject(String(DexMeguvizQueries.methodByNameAndPrototype(name, prototype), Charsets.UTF_8))
                    .put("max_results", 129)
                val rows = snapshot.queryMethods(rule.toString().toByteArray(Charsets.UTF_8))
                check(rows.snapshotId == identity && rows.executionStatus == 0 && rows.reason != 4 &&
                    rows.unknownRows == 0L && rows.visitedMethods == rows.totalMethods && rows.candidateCount() <= 128) {
                    "incomplete candidate query: $name"
                }
                (0 until rows.candidateCount()).map { rows.candidate(it).owner }.distinct().map { owner ->
                    val bound = RuntimeMemberBinder.bindOwnerDescriptor(loader, generation, owner)
                    check(bound.status == RuntimeMemberBinder.Status.OWNER_ONLY) { "unbound candidate: $name" }
                    requireNotNull(bound.declaringClass)
                }
            } }
        }

    fun collect(loader: ClassLoader, direct: VersionAdapter.AdaptResult, version: Int, archive: File?,
        hostResources: () -> Resources): JSONObject {
        val profile = profiles[version]
        if (profile == null && archive == null) return JSONObject()
        val owners by lazy { discoverOwners(requireNotNull(archive), loader) }
        val prepared by lazy {
            val point = requireNotNull(PlayerSpeedSessionLocator.prepared(loader))
            val candidates = if (profile == null) owners.getValue("onPrepared").getOrThrow()
                else listOf(requireNotNull(Lookup.classOrNull(loader, profile.preparedListener)))
            candidates.filter { point.listener.isAssignableFrom(it) && !Modifier.isAbstract(it.modifiers) }
                .mapNotNull { listener ->
                    val field = Lookup.declaredFields(listener) {
                        !Modifier.isStatic(it.modifiers) && point.core.isAssignableFrom(it.type) &&
                            !Modifier.isAbstract(it.type.modifiers)
                    }.singleOrNull() ?: return@mapNotNull null
                    listener to field.type
                }.single().also { (_, core) -> if (profile != null) check(core.name == profile.core) }
        }
        val results = JSONObject()
        val registry = HookPointRegistry(loader)
        fun checkMembers(id: String, scope: String, resolve: () -> List<String>) {
            val outcome = runCatching { resolve().also { check(it.isNotEmpty()) { "no members resolved" } } }
            results.put(id, JSONObject().put("scope", scope)
                .put("resolved", outcome.isSuccess)
                .put("members", JSONArray(outcome.getOrDefault(emptyList())))
                .put("error", outcome.exceptionOrNull()?.message))
        }

        checkMembers("free_copy_comment_enabled", "direct-hook-member") {
            listOfNotNull(direct.commentHigh, direct.commentLow).mapNotNull { point ->
                registry.resolveAdapted("audit.free_copy.comment", point.className, point.methodName,
                    point.paramClassNames)?.toGenericString()
            }
        }
        val titleProof = JSONObject().apply {
            for (step in listOf("layout", "title_id", "arrow_id", "title_node", "arrow_node",
                "same_parent", "widget_class", "text_setter")) put(step, false)
        }
        checkMembers("free_copy_title_enabled", "archived-title-layout-and-text-member") {
            val resources = hostResources()
            val pkg = "tv.danmaku.bili"
            val layout = resources.getIdentifier("theseus_module_ugc_headline_layout", "layout", pkg)
            val title = resources.getIdentifier(TitleFreeCopyPolicy.VIEW_ID_NAME, "id", pkg)
            val arrow = resources.getIdentifier(TitleFreeCopyPolicy.ARROW_ID_NAME, "id", pkg)
            titleProof.put("layout", layout != 0).put("title_id", title != 0).put("arrow_id", arrow != 0)
            check(layout != 0 && title != 0 && arrow != 0)
            val parents = mutableMapOf<Int, Int>()
            val arrows = mutableSetOf<Int>()
            val titles = mutableListOf<Pair<Int, String>>()
            resources.getLayout(layout).use { xml ->
                var sequence = 0
                while (xml.next() != XmlPullParser.END_DOCUMENT) {
                    if (xml.eventType != XmlPullParser.START_TAG) continue
                    val parent = parents[xml.depth - 1] ?: 0
                    parents[xml.depth] = ++sequence
                    when (xml.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "id", 0)) {
                        title -> titles += parent to (xml.getAttributeValue(null, "class") ?: xml.name)
                        arrow -> arrows += parent
                    }
                }
            }
            titleProof.put("title_node", titles.size == 1).put("arrow_node", arrows.isNotEmpty())
            val (parent, widgetName) = titles.single()
            titleProof.put("same_parent", parent in arrows)
            val widget = requireNotNull(Lookup.classOrNull(loader, widgetName))
            val chain = generateSequence(widget) { it.superclass }.toList()
            titleProof.put("widget_class", TextView::class.java.isAssignableFrom(widget) &&
                chain.any { it.name in TitleFreeCopyPolicy.WIDGET_CLASS_NAMES })
            check(TitleFreeCopyPolicy.isTitleWidget(true, chain.map { it.name }, parent in arrows))
            val owner = chain.first { it.name in TitleFreeCopyPolicy.WIDGET_CLASS_NAMES }
            val setter = requireNotNull(registry.resolveExact("audit.free_copy.title.text", owner, "setText",
                CharSequence::class.java, TextView.BufferType::class.java))
            check(setter.returnType == Void.TYPE && !Modifier.isStatic(setter.modifiers))
            titleProof.put("text_setter", true)
            listOf(setter.toGenericString())
        }
        results.getJSONObject("free_copy_title_enabled").put("proof", titleProof)
        checkMembers("free_copy_description_enabled", "direct-hook-members") {
            val view = requireNotNull(Lookup.classOrNull(loader,
                "tv.danmaku.bili.videopage.common.widget.view.ExpandableTextView"))
            val copies = FreeCopyFeatureInstaller.descriptionCopyMethods(loader)
            check(copies.isNotEmpty()) { "missing-introduction-copy-callback" }
            (listOf(requireNotNull(registry.resolveExact("audit.free_copy.description.text", view, "setText",
                CharSequence::class.java, TextView.BufferType::class.java))) + copies).map { method ->
                check(method.returnType == Void.TYPE && !Modifier.isStatic(method.modifiers))
                method.toGenericString()
            }
        }
        checkMembers("home_recommend_early_load", "actual-pegasus-watcher-shape") {
            val watcher = requireNotNull(if (profile == null)
                HomeRecommendEarlyLoadAdapter.resolve(loader, direct.homeRecommendEarlyLoadListener)
                else Lookup.classOrNull(loader, profile.earlyLoadListener))
            val scroll = requireNotNull(Lookup.classOrNull(loader, "$RECYCLER\$OnScrollListener"))
            val attach = requireNotNull(Lookup.classOrNull(loader, "$RECYCLER\$OnChildAttachStateChangeListener"))
            val function = requireNotNull(Lookup.classOrNull(loader, "kotlin.jvm.functions.Function0"))
            val relocated = PegasusLoadMoreShape.resolveRelocatedListener(loader, scroll, attach, function)
                ?: watcher.takeIf { it.name == direct.homeRecommendEarlyLoadListener &&
                    HomeRecommendEarlyLoadAdapter.verify(loader, it) }
            val shape = requireNotNull(PegasusLoadMoreShape.of(watcher, scroll, attach, function, relocated))
            listOf(shape.callback.toGenericString(), shape.enabled.toGenericString())
        }
        checkMembers("player_default_speed_percent", "deferred-prepared-members") {
            val point = requireNotNull(PlayerSpeedSessionLocator.prepared(loader))
            val (listener, core) = prepared
            check(point.listener.isAssignableFrom(listener) && point.core.isAssignableFrom(core))
            val field = Lookup.declaredFields(listener) {
                !Modifier.isStatic(it.modifiers) && point.core.isAssignableFrom(it.type)
            }.single()
            check(field.type == core)
            val callback = requireNotNull(Lookup.methodOrNull(listener, "onPrepared", point.player))
            val setter = requireNotNull(Lookup.inheritedMethodOrNull(core, "setPlaySpeed",
                Float::class.javaPrimitiveType!!))
            listOf(callback, setter).map { method ->
                check(method.returnType == Void.TYPE && !Modifier.isStatic(method.modifiers) &&
                    !Modifier.isAbstract(method.modifiers))
                method.toGenericString()
            }
        }
        checkMembers("player_buffer_strategy", "deferred-default-and-decorated-creator-members") {
            val point = requireNotNull(PlayerBufferLocator.resolve(loader))
            check(point.creatorCount == 3)
            listOf(prepared.second, requireNotNull(Lookup.classOrNull(loader, DECORATED_CORE))).flatMap { core ->
                val methods = PlayerBufferLocator.currentCreationMethods(core, point)
                check(methods.map { it.autoStartIndex } == listOf(null, 1, 2)) { "unresolved creator: ${core.name}" }
                methods.map { it.method.toGenericString() }
            }
        }
        results.put("player_buffer_preload", results.getJSONObject("player_buffer_strategy"))

        val provider by lazy {
            val contract = requireNotNull(Lookup.classOrNull(loader, "com.bilibili.gripper.api.ad.biz.GAdVideoDetail"))
            val candidates = if (profile == null) owners.getValue("getUnderPlayer").getOrThrow()
                else listOf(requireNotNull(Lookup.classOrNull(loader, profile.detailProvider)))
            candidates.single { contract.isAssignableFrom(it) && !Modifier.isAbstract(it.modifiers) }
        }
        fun rendererFor(api: Class<*>): Class<*> {
            val types = Lookup.declaredFields(provider) {
                !Modifier.isStatic(it.modifiers) && api.isAssignableFrom(it.type) && !Modifier.isAbstract(it.type.modifiers)
            }.map { it.type }.distinct()
            if (types.isNotEmpty()) return types.single()
            return provider.declaredClasses.single { api.isAssignableFrom(it) && !Modifier.isAbstract(it.modifiers) }
        }
        val promotionMembers by lazy {
            val api = requireNotNull(Lookup.classOrNull(loader, AD_UNDER + "IAdUnderPlayer"))
            val callback = requireNotNull(Lookup.classOrNull(loader, AD_UNDER + "IAdUnderPlayerCallback"))
            val bridge = requireNotNull(Lookup.classOrNull(loader, AD_UNDER + "AdUpperBridge"))
            val config = requireNotNull(Lookup.classOrNull(loader, AD_UNDER + "AdUpperConfig"))
            val getter = requireNotNull(Lookup.methodOrNull(provider, "getUnderPlayer"))
            check(getter.returnType == api && !Modifier.isStatic(getter.modifiers))
            val renderer = rendererFor(api)
            getter to Lookup.declaredMethods(renderer) {
                !Modifier.isAbstract(it.modifiers) && !Modifier.isStatic(it.modifiers) &&
                    matchesDetailPromotionRenderMethod(it, callback, bridge, config)
            }
        }
        for ((id, name) in listOf(
            "detail_promotion_nest" to "getUpperNestView",
            "detail_promotion_list" to "getUpperAdView",
            "detail_promotion_hd" to "getUpperHDView"
        )) {
            checkMembers(id, "deferred-video-detail-facade-members") {
                val (getter, renders) = promotionMembers
                val method = renders.single { it.name == name }
                listOf(getter.toGenericString(), method.toGenericString())
            }
        }
        checkMembers("detail_promotion_related_ad", "deferred-video-detail-facade-members") {
            val api = requireNotNull(Lookup.classOrNull(loader, AD_DETAIL + "relate.IAdVideoRelate"))
            val getter = requireNotNull(Lookup.methodOrNull(provider, "getRelate"))
            check(getter.returnType == api && !Modifier.isStatic(getter.modifiers))
            val renderer = rendererFor(api)
            val method = Lookup.declaredMethods(renderer, predicate = ::matchesDetailRelateAdRenderMethod).single()
            listOf(getter.toGenericString(), method.toGenericString())
        }
        return results
    }
}
