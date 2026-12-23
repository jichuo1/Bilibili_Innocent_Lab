// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.MAX_CANDIDATES
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.INT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.BOOL
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.isConcreteInstance
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.isInstanceMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.follow.FollowFeedHostAccess
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import org.json.JSONObject
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** 只保存成员描述；读取时仍须用当前宿主 ClassLoader 验证全部必需契约。 */
data class FollowFeedPoints(
    val painterOwnerClass: String, val painterMethod: String, val moduleClass: String,
    val itemClass: String, val homeDecorationClass: String, val modelFamily: String,
    val personalDecorationClass: String? = null, val personalSeparatorClass: String? = null,
    val headerMethod: String? = null
) {
    fun toJson() = JSONObject().apply {
        put("painter_owner", painterOwnerClass); put("painter_method", painterMethod)
        put("module", moduleClass); put("item", itemClass)
        put("home_decoration", homeDecorationClass); put("model_family", modelFamily)
        personalDecorationClass?.let { put("personal_decoration", it) }
        personalSeparatorClass?.let { put("personal_separator", it) }
        headerMethod?.let { put("header", it) }
    }

    companion object {
        fun fromJson(value: JSONObject): FollowFeedPoints? = runCatching {
            FollowFeedPoints(
                value.getString("painter_owner"), value.getString("painter_method"),
                value.getString("module"), value.getString("item"), value.getString("home_decoration"),
                value.getString("model_family"), value.optString("personal_decoration").takeIf(String::isNotEmpty),
                value.optString("personal_separator").takeIf(String::isNotEmpty),
                value.optString("header").takeIf(String::isNotEmpty)
            ).takeIf {
                listOf(it.painterOwnerClass, it.painterMethod, it.moduleClass, it.itemClass, it.homeDecorationClass).all(String::isNotEmpty) &&
                    it.modelFamily in setOf("legacy", "current")
            }
        }.getOrNull()
    }
}

/** 常规定位只读取已核对家族，DEX 后备只接收由方法体语义查询得到的唯一 owner。 */
internal object FollowFeedAdapter {
    val queries = setOf(DexAssistQuery.FOLLOW_FEED_STYLE, DexAssistQuery.FOLLOW_FEED_DECORATION_CONSTRUCTORS)
    const val DIAGNOSTIC = "dex.assist.follow_feed_style"
    const val DECORATION_SOURCE = "DynamicVideoCardDecoration.kt"
    const val OFFSETS_MARK = " getItemOffsets: "
    const val FRAGMENT = "com.bilibili.bplus.followinglist.home.mediator.MediatorFragment"
    private const val RECYCLER = "androidx.recyclerview.widget.RecyclerView"
    private const val DECORATION = "$RECYCLER\$ItemDecoration"
    private const val STATE = "$RECYCLER\$State"
    private const val HOME = "com.bilibili.bplus.followinglist.home."
    internal const val HOME_PAGE = HOME + "DynamicHomeTabFragment"
    private const val PERSONAL = "com.bilibili.bplus.followinglist.quick.consume."
    private const val OPUS = "com.bilibili.bplus.followinglist.opus."
    private const val OPUS_PAGE = "com.bilibili.bplus.followinglist.page.opus.OpusDetailFragment"
    internal const val PERSONAL_PAGE = PERSONAL + "VideoQuickConsumeFragment"
    private const val CURRENT_PAINTER = "rU.d"

    private data class DecorationProfile(val home: String, val personal: String, val separator: String, val opus: String)
    private val decorationProfiles = mapOf(
        "sU.d" to listOf(
            DecorationProfile(HOME + "U", PERSONAL + "E", PERSONAL + "U", OPUS + "p"),
            DecorationProfile(HOME + "Y", PERSONAL + "G", PERSONAL + "U", OPUS + "o"),
            DecorationProfile(HOME + "b0", PERSONAL + "H", PERSONAL + "W", OPUS + "r")
        ),
        "ey80" to listOf(DecorationProfile("w1o0", "sov1", "nuh2", "nnl1"))
    )
    private val painterOwners = decorationProfiles.keys + listOf(CURRENT_PAINTER, "mU.d", "gv1.c", "iU.d")
    private val homeDecorations = listOf(HOME + "U", HOME + "z0", HOME + "T", HOME + "Q")
    private val personalDecorations = listOf(PERSONAL + "D", PERSONAL + "I", PERSONAL + "F", PERSONAL + "E")
    private val personalSeparators = listOf(PERSONAL + "W", PERSONAL + "y0", PERSONAL + "U", PERSONAL + "S")
    private val currentHomeDecorations = listOf(HOME + "X", HOME + "a0")
    private val currentSeparators = listOf(PERSONAL + "P", PERSONAL + "T")

    internal data class DiscoveredDecorations(val home: Set<Class<*>> = emptySet(), val personalPage: Set<Class<*>> = emptySet())
    data class Resolved(
        val points: FollowFeedPoints, val host: FollowFeedHostAccess, val paint: Method,
        val homeDecoration: Class<*>, val personalDecoration: Class<*>?, val separator: Method?, val header: Method?
    )

    fun needsQuery(loader: ClassLoader, cached: FollowFeedPoints?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && !ready(loader, direct(loader)) && !ready(loader, resolve(loader, cached)?.points)

    private fun ready(loader: ClassLoader, points: FollowFeedPoints?): Boolean = points != null &&
        (points.personalDecorationClass != null && points.personalSeparatorClass != null || loader.cls(PERSONAL_PAGE) == null)

    fun locate(
        loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: FollowFeedPoints?, planned: Boolean
    ): FollowFeedPoints? {
        if (!enabled) return cached
        val direct = direct(loader)
        if (ready(loader, direct)) return direct
        val restored = resolve(loader, cached)?.points
        if (ready(loader, restored)) return restored
        val fallback = direct ?: restored
        if (!planned) return fallback
        val style = session?.result(DexAssistQuery.FOLLOW_FEED_STYLE) as? DexAssistResult.Candidates
        val constructors = session?.result(DexAssistQuery.FOLLOW_FEED_DECORATION_CONSTRUCTORS) as? DexAssistResult.Candidates
        return assisted(loader, style?.methods.orEmpty(), discovered(constructors)) ?: fallback
    }

    internal fun discovered(constructors: DexAssistResult.Candidates?): DiscoveredDecorations {
        if (constructors == null || constructors.methods.size > MAX_CANDIDATES) return DiscoveredDecorations()
        val home = linkedSetOf<Class<*>>()
        val personalPage = linkedSetOf<Class<*>>()
        for ((caller, constructed) in constructors.relatedClasses) when (caller.declaringClass.name) {
            FRAGMENT, HOME_PAGE -> home += constructed
            PERSONAL_PAGE -> personalPage += constructed
        }
        return DiscoveredDecorations(home, personalPage)
    }

    private fun profile(painter: String, home: String) = decorationProfiles[painter]?.singleOrNull { it.home == home }
    private fun homeCandidates(painter: String) = decorationProfiles[painter]?.map { it.home }
        ?: if (painter == CURRENT_PAINTER) currentHomeDecorations + homeDecorations else homeDecorations
    private fun personalCandidates(profile: DecorationProfile?) = profile?.let { listOf(it.personal) } ?: personalDecorations
    private fun separatorCandidates(painter: String, profile: DecorationProfile?) = profile?.let { listOf(it.separator) }
        ?: if (painter == CURRENT_PAINTER) currentSeparators + personalSeparators else personalSeparators

    internal fun opusDecorationCandidates(points: FollowFeedPoints): List<String> =
        profile(points.painterOwnerClass, points.homeDecorationClass)?.let { listOf(it.opus) }
            ?: listOf(OPUS + "p", OPUS + "t", OPUS + "k")

    internal fun heldOpusDecorations(loader: ClassLoader, painter: Class<*>): List<Class<*>> =
        loader.cls(OPUS_PAGE)?.let { page ->
            Lookup.declaredFields(page) {
                !it.isSynthetic && !Modifier.isStatic(it.modifiers) && it.type != painter && painter.isAssignableFrom(it.type)
            }.map { it.type }.distinct()
        }.orEmpty()

    fun direct(loader: ClassLoader): FollowFeedPoints? =
        painterOwners.mapNotNull { loader.cls(it)?.let { owner -> fromOwner(loader, owner) } }.distinct().singleOrNull()

    fun assisted(loader: ClassLoader, candidates: Collection<Method>): FollowFeedPoints? =
        assisted(loader, candidates, DiscoveredDecorations())

    internal fun assisted(loader: ClassLoader, candidates: Collection<Method>, discovered: DiscoveredDecorations): FollowFeedPoints? {
        if (candidates.size > MAX_CANDIDATES) return null
        val recycler = loader.cls(RECYCLER) ?: return null
        val state = loader.cls(STATE) ?: return null
        val owner = candidates.filter {
            !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers) && it.returnType == Void.TYPE &&
                it.parameterTypes.contentEquals(arrayOf(Rect::class.java, View::class.java, recycler, state))
        }.map(Method::getDeclaringClass).distinct().singleOrNull() ?: return null
        return fromOwner(loader, owner, discovered)
    }

    fun resolve(loader: ClassLoader, points: FollowFeedPoints?): Resolved? = points?.let { cached ->
        runCatching {
            val recycler = loader.cls(RECYCLER) ?: return@runCatching null
            val owner = loader.cls(cached.painterOwnerClass)?.takeIf { it.superclass?.name == DECORATION } ?: return@runCatching null
            val module = loader.cls(cached.moduleClass) ?: return@runCatching null
            val item = loader.cls(cached.itemClass) ?: return@runCatching null
            val host = FollowFeedHostAccess.resolve(module, item, cached.modelFamily) ?: return@runCatching null
            val paint = owner.uniqueDeclaredMethod { it.name == cached.painterMethod && paintAbi(it, recycler, module) } ?: return@runCatching null
            val home = loader.cls(cached.homeDecorationClass)?.takeIf { it.superclass == owner } ?: return@runCatching null
            val profile = profile(owner.name, home.name)
            val personal = cached.personalDecorationClass?.let { loader.cls(it) }
                ?.takeIf { it.superclass == owner || (it == owner && legacyPersonal(loader, owner) != null) }
                ?: personal(loader, owner, personalCandidates(profile))
                ?: heldPainterTypes(loader.cls(PERSONAL_PAGE), owner).singleOrNull()
            val separator = cached.personalSeparatorClass?.let { separator(loader, it) }
                ?: separatorCandidates(owner.name, profile).mapNotNull { separator(loader, it) }.singleOrNull()
            val header = cached.headerMethod?.let { name -> header(loader)?.takeIf { it.name == name } }
            val refreshed = cached.copy(personalDecorationClass = personal?.name, personalSeparatorClass = separator?.declaringClass?.name)
            Resolved(refreshed, host, paint, home, personal, separator, header)
        }.getOrNull()
    }

    private fun fromOwner(loader: ClassLoader, owner: Class<*>): FollowFeedPoints? = fromOwner(loader, owner, DiscoveredDecorations())

    internal fun fromOwner(loader: ClassLoader, owner: Class<*>, discovered: DiscoveredDecorations): FollowFeedPoints? = runCatching {
        if (owner.superclass?.name != DECORATION) return@runCatching null
        val recycler = loader.cls(RECYCLER) ?: return@runCatching null
        val (paint, item, family) = Lookup.declaredMethods(owner, true) { m ->
            val p = m.parameterTypes
            p.size == 4 && p[0] == Canvas::class.java && p[1] == recycler && p[2] == View::class.java &&
                !p[3].isPrimitive && paintAbi(m, recycler, p[3])
        }.mapNotNull { m ->
            val module = m.parameterTypes[3]
            val itemCandidates = Lookup.declaredMethods(module, true) { it.isConcreteInstance() && it.parameterCount == 0 && !it.returnType.isPrimitive }
            fun resolveFamily(c: Class<*>) = listOf("legacy", "current").singleOrNull { FollowFeedHostAccess.resolve(module, c, it) != null }?.let { c to it }
            val resolved = itemCandidates.singleOrNull { it.name == "M" }?.returnType?.let(::resolveFamily)
                ?: itemCandidates.map { it.returnType }.distinct().mapNotNull(::resolveFamily).singleOrNull()
            resolved?.let { (it, fam) -> Triple(m, it, fam) }
        }.singleOrNull() ?: return@runCatching null
        val home = (homeCandidates(owner.name).mapNotNull { loader.cls(it) } + discovered.home).distinct()
            .filter { it.superclass == owner }.ifEmpty { heldPainterTypes(loader.cls(HOME_PAGE), owner) }.singleOrNull() ?: return@runCatching null
        val profile = profile(owner.name, home.name)
        val personal = (listOfNotNull(personal(loader, owner, personalCandidates(profile))) +
            discovered.personalPage.filter { it.superclass == owner }).distinct()
            .ifEmpty { heldPainterTypes(loader.cls(PERSONAL_PAGE), owner) }.singleOrNull()
        val separator = (separatorCandidates(owner.name, profile).mapNotNull { separator(loader, it) } +
            discovered.personalPage.mapNotNull { separator(loader, it.name) }).distinct().singleOrNull()
        FollowFeedPoints(owner.name, paint.name, paint.parameterTypes[3].name, item.name, home.name, family,
            personal?.name, separator?.declaringClass?.name, header(loader)?.name)
    }.getOrNull()

    internal fun heldPainterTypes(page: Class<*>?, painter: Class<*>): List<Class<*>> = page?.let {
        Lookup.declaredFields(it) { f -> !f.isSynthetic && !Modifier.isStatic(f.modifiers) && f.type.superclass == painter }
            .map { f -> f.type }.distinct()
    }.orEmpty()

    private fun personal(loader: ClassLoader, owner: Class<*>, candidates: List<String>): Class<*>? =
        (candidates.mapNotNull { loader.cls(it) }.filter { it.superclass == owner } + listOfNotNull(legacyPersonal(loader, owner))).distinct().singleOrNull()

    private fun legacyPersonal(loader: ClassLoader, owner: Class<*>): Class<*>? {
        if (owner.name != "gv1.c" || loader.cls(PERSONAL_PAGE + "\$cardBgPainter\$1") == null) return null
        val page = loader.cls(PERSONAL_PAGE) ?: return null
        return owner.takeIf { Lookup.declaredFields(page) { !Modifier.isStatic(it.modifiers) && it.type == owner }.size == 1 }
    }

    private fun paintAbi(method: Method, recycler: Class<*>, module: Class<*>) =
        method.isConcreteInstance() && method.returnType == Void.TYPE &&
            method.parameterTypes.contentEquals(arrayOf(Canvas::class.java, recycler, View::class.java, module))

    private fun header(loader: ClassLoader): Method? = loader.cls(FRAGMENT)?.uniqueDeclaredMethod {
        it.isInstanceMethod() && it.parameterTypes.contentEquals(arrayOf(INT)) && it.returnType == BOOL
    }

    private fun separator(loader: ClassLoader, name: String): Method? {
        val owner = loader.cls(name)?.takeIf { it.superclass?.name == DECORATION } ?: return null
        val recycler = loader.cls(RECYCLER) ?: return null
        val state = loader.cls(STATE) ?: return null
        return owner.uniqueDeclaredMethod {
            it.name == "onDrawOver" && !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers) &&
                it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(Canvas::class.java, recycler, state))
        }
    }
}
