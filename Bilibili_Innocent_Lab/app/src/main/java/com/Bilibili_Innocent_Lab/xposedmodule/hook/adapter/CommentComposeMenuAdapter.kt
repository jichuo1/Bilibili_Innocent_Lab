// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentComposeMenuPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isConcreteMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.resolveHookMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.isValidComposeMenuEntryClass
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.Method

/** Resolves the host's Compose comment more-menu entrypoints and item model across builds. */
internal object CommentComposeMenuAdapter {
    const val BUBBLE_OWNER = "kntr.common.comment.common.ui.moremenu.MoreMenuBubbleKt"
    const val MOREMENU_PACKAGE = "kntr.common.comment.common.ui.moremenu"
    const val LEGACY_PACKAGE = "kntr.common.comment.page.ui"
    const val COMMENT_MODEL = "kntr.common.comment.card.model.comment.CommentModel"
    const val BUBBLE_TRACE_MARK = "kntr.common.comment.common.ui.moremenu.MoreMenuIconGrid ("
    const val GROUPED_TRACE_MARK = "kntr.common.comment.common.ui.moremenu.MoreMenuGroupedList ("
    const val GROUPED_ITEM_TRACE_MARK = "kntr.common.comment.common.ui.moremenu.MoreMenuItem ("
    const val LEGACY_TRACE_MARK = "kntr.common.comment.page.ui.MoreMenuItem ("
    const val DIAGNOSTIC = "dex.assist.comment_compose_menu"
    val query = DexAssistQuery.COMMENT_COMPOSE_MORE_MENU

    data class Resolved(val bubbleRow: Method? = null, val groupedRow: Method? = null, val groupedItem: Method? = null, val legacyRow: Method? = null) {
        fun isComplete(): Boolean = (bubbleRow != null && groupedRow != null) || (bubbleRow == null && groupedRow == null && legacyRow != null)
        fun toPoints(): CommentComposeMenuPoints? = CommentComposeMenuPoints(
            bubbleRow?.toHookPoint(), groupedRow?.toHookPoint(), groupedItem?.toHookPoint(), legacyRow?.toHookPoint()
        ).takeUnless { it.isEmpty() }
    }

    private val bubbleParamNames = listOf("java.util.List", "kotlin.jvm.functions.Function1", "androidx.compose.runtime.Composer", "int")
    private val groupedParamNames = listOf(
        "java.util.List", "kotlin.jvm.functions.Function1", "androidx.compose.ui.Modifier",
        "androidx.compose.foundation.layout.PaddingValues", "androidx.compose.runtime.Composer", "int", "int"
    )
    private val groupedItemTailNames = listOf("androidx.compose.foundation.layout.PaddingValues", "boolean", "androidx.compose.ui.Modifier", "androidx.compose.runtime.Composer", "int")
    private val legacyMiddleNames = listOf("java.lang.String", "androidx.compose.ui.graphics.painter.Painter", "androidx.compose.ui.Modifier", "androidx.compose.ui.graphics.painter.Painter")
    private val legacyTailNames = listOf("androidx.compose.runtime.Composer", "int", "int")
    private val shortLeafSuffixes = ('a'..'z').map(Char::toString) + ('A'..'Z').map(Char::toString) + ('a'..'z').map { "${it}0" } + ('A'..'Z').map { "${it}0" }
    private val groupedOwnerCandidates = (listOf("MoreMenuSheetKt", "MoreMenuPanelKt") + shortLeafSuffixes).map { "$MOREMENU_PACKAGE.$it" }
    private val legacyOwnerCandidates = (listOf("CommentMoreMenuKt") + shortLeafSuffixes).map { "$LEGACY_PACKAGE.$it" }

    fun applicable(loader: ClassLoader): Boolean = Lookup.hasClass(loader, COMMENT_MODEL)
    private fun isStaticVoid(m: Method) = m.isConcreteMethod(static = true) && m.returnType == Void.TYPE

    fun isBubbleRow(method: Method): Boolean = isStaticVoid(method) && method.parameterTypes.map(Class<*>::getName) == bubbleParamNames
    fun isGroupedRow(method: Method): Boolean = isStaticVoid(method) && method.parameterTypes.map(Class<*>::getName) == groupedParamNames
    fun isGroupedItem(method: Method): Boolean {
        if (!isStaticVoid(method) || method.parameterCount != 6) return false
        val p = method.parameterTypes
        return p.drop(1).map(Class<*>::getName) == groupedItemTailNames &&
            (p[0].name.startsWith("$MOREMENU_PACKAGE.") || isValidComposeMenuEntryClass(p[0]))
    }
    fun isLegacyRow(method: Method): Boolean {
        if (!isStaticVoid(method)) return false
        val t = method.parameterTypes.map(Class<*>::getName)
        return t.size in 8..9 && t[0].startsWith("kntr.common.bilitheme.compose.bottomsheet.") &&
            t.subList(1, 5) == legacyMiddleNames && t.takeLast(3) == legacyTailNames && (t.size == 8 || t[5] == "boolean")
    }

    private fun directFromOwners(loader: ClassLoader, owners: List<String>, predicate: (Method) -> Boolean): Method? =
        owners.mapNotNull { Lookup.classOrNull(loader, it) }
            .flatMap { Lookup.declaredMethods(it, makeAccessible = true, predicate = predicate) }
            .distinctBy(Method::toGenericString).singleOrNull()

    fun directBubbleRow(loader: ClassLoader): Method? = directFromOwners(loader, listOf(BUBBLE_OWNER), ::isBubbleRow)
    fun directGroupedRow(loader: ClassLoader): Method? = directFromOwners(loader, groupedOwnerCandidates, ::isGroupedRow)
    fun directGroupedItem(loader: ClassLoader, groupedOwner: Class<*>?): Method? = groupedOwner?.let {
        Lookup.declaredMethods(it, makeAccessible = true, predicate = ::isGroupedItem).distinctBy(Method::toGenericString).singleOrNull()
    }
    fun directLegacyRow(loader: ClassLoader): Method? = directFromOwners(loader, legacyOwnerCandidates, ::isLegacyRow)

    fun direct(loader: ClassLoader): Resolved {
        val bubble = directBubbleRow(loader); val grouped = directGroupedRow(loader)
        return Resolved(bubble, grouped, directGroupedItem(loader, grouped?.declaringClass), if (bubble == null && grouped == null) directLegacyRow(loader) else null)
    }

    private fun resolveSized(loader: ClassLoader, point: HookPoint?, size: Int, pred: (Method) -> Boolean): Method? =
        if (point?.paramClassNames?.size != size) null else resolveHookMethod(loader, point, verify = pred)

    fun resolveBubbleRow(loader: ClassLoader, point: HookPoint?): Method? = resolveSized(loader, point, bubbleParamNames.size, ::isBubbleRow)
    fun resolveGroupedRow(loader: ClassLoader, point: HookPoint?): Method? = resolveSized(loader, point, groupedParamNames.size, ::isGroupedRow)
    fun resolveGroupedItem(loader: ClassLoader, point: HookPoint?): Method? = resolveSized(loader, point, 6, ::isGroupedItem)
    fun resolveLegacyRow(loader: ClassLoader, point: HookPoint?): Method? =
        point?.paramClassNames?.size?.takeIf { it in 8..9 }?.let { resolveSized(loader, point, it, ::isLegacyRow) }

    fun resolve(loader: ClassLoader, cached: CommentComposeMenuPoints?): Resolved {
        if (cached != null && cached.bubbleRow == null && cached.groupedRow == null) {
            resolveLegacyRow(loader, cached.legacyRow)?.let { return Resolved(legacyRow = it) }
        }
        val bubble = resolveBubbleRow(loader, cached?.bubbleRow) ?: directBubbleRow(loader)
        val grouped = resolveGroupedRow(loader, cached?.groupedRow) ?: directGroupedRow(loader)
        val item = resolveGroupedItem(loader, cached?.groupedItem) ?: directGroupedItem(loader, grouped?.declaringClass)
        val legacy = if (bubble == null && grouped == null) resolveLegacyRow(loader, cached?.legacyRow) ?: directLegacyRow(loader) else null
        return Resolved(bubble, grouped, item, legacy)
    }

    fun needsQuery(loader: ClassLoader, cached: CommentComposeMenuPoints?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && applicable(loader) && !resolve(loader, cached).isComplete()

    fun locate(loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: CommentComposeMenuPoints?, planned: Boolean): CommentComposeMenuPoints? {
        if (!enabled) return cached
        if (!applicable(loader)) return null
        val base = resolve(loader, cached)
        if (base.isComplete()) return base.toPoints()
        if (!planned) return base.toPoints() ?: cached
        val cands = (session?.result(query) as? DexAssistResult.Candidates)?.methods.orEmpty()
        fun pick(pred: (Method) -> Boolean) = cands.filter(pred).distinctBy(Method::toGenericString).singleOrNull()
        val bubble = base.bubbleRow ?: pick(::isBubbleRow)
        val grouped = base.groupedRow ?: pick(::isGroupedRow)
        val item = base.groupedItem ?: directGroupedItem(loader, grouped?.declaringClass) ?: pick(::isGroupedItem)
        val legacy = if (bubble == null && grouped == null) base.legacyRow ?: pick(::isLegacyRow) else null
        return Resolved(bubble, grouped, item, legacy).toPoints()
    }

    fun merge(live: CommentComposeMenuPoints?, cached: CommentComposeMenuPoints?): CommentComposeMenuPoints? {
        if (live == null) return cached
        if (cached == null) return live
        return CommentComposeMenuPoints(
            live.bubbleRow ?: cached.bubbleRow, live.groupedRow ?: cached.groupedRow,
            live.groupedItem ?: cached.groupedItem, live.legacyRow ?: cached.legacyRow
        ).takeUnless { it.isEmpty() }
    }
}
