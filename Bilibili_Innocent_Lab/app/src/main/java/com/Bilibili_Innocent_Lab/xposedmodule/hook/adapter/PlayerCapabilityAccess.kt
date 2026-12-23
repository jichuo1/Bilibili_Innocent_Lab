// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.BOOL
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.INT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerCapability
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.ProtobufBuilderPlan
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.ProtobufCachePlan
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isSubclassOf
import java.lang.reflect.Method

/** 所有反射在安装期完成；protobuf builder 复制保留无关字段，绝不修改默认实例。 */
internal class PlayerCapabilityAccess private constructor(
    val replyClass: Class<*>, private val defaultReply: Any, private val hasVideo: Method,
    private val readContainer: Method, private val writeContainer: Method?,
    private val replyPlan: ProtobufBuilderPlan?, private val cachePlan: ProtobufCachePlan?,
    private val builderWriteContainer: Method?, private val containerCopy: BuilderCopy,
    private val arcCopy: BuilderCopy, private val defaultArc: Any,
    private val disabled: Method, private val supported: Method,
    private val setDisabled: Method, private val setSupported: Method,
    private val readMap: Method?, private val putMap: Method?, private val slots: List<Slot>
) {
    val capabilityCount: Int get() = slots.size
    val capabilities: List<PlayerCapability> = slots.map { it.capability }
    val canMutateInPlace: Boolean get() = writeContainer != null
    val canCopy: Boolean get() = replyPlan != null && builderWriteContainer != null
    private data class Slot(val capability: PlayerCapability, val getter: Method?, val setter: Method?)
    private data class BuilderCopy(val newBuilder: Method, val build: Method) {
        fun copy(value: Any): Any = checkNotNull(newBuilder.invoke(null, value))
        fun finish(builder: Any): Any = checkNotNull(build.invoke(builder))
    }

    fun apply(reply: Any, onObserved: ((PlayerCapability) -> Unit)? = null, onApplied: ((PlayerCapability) -> Unit)? = null): Int {
        val writer = writeContainer ?: return 0
        val (updated, changed) = buildUpdatedContainer(reply, onObserved) ?: return 0
        writer.invoke(reply, updated)
        cachePlan?.invalidate(reply)
        return confirmApplied(reply, changed, onApplied)
    }

    fun applyCopy(reply: Any, onObserved: ((PlayerCapability) -> Unit)? = null, onApplied: ((PlayerCapability) -> Unit)? = null): Any {
        val plan = replyPlan ?: return reply
        val setter = builderWriteContainer ?: return reply
        val (updated, changed) = buildUpdatedContainer(reply, onObserved) ?: return reply
        val copied = plan.edit(reply) { setter.invoke(it, updated) }
        return if (copied !== reply && confirmApplied(copied, changed, onApplied) > 0) copied else reply
    }

    private fun buildUpdatedContainer(reply: Any, onObserved: ((PlayerCapability) -> Unit)?): Pair<Any, List<Slot>>? {
        if (!replyClass.isInstance(reply) || reply === defaultReply || hasVideo.invoke(reply) != true) return null
        val origContainer = readContainer.invoke(reply) ?: return null
        val origMap = readMap?.invoke(origContainer) as? Map<*, *>
        if (readMap != null && origMap == null) return null
        var builder: Any? = null
        val changed = ArrayList<Slot>(slots.size)
        for (slot in slots) {
            runCatching { onObserved?.invoke(slot.capability) }
            val origArc = if (readMap != null) origMap?.get(slot.capability.wireId) ?: defaultArc else slot.getter?.invoke(origContainer) ?: continue
            if (disabled.invoke(origArc) == false && supported.invoke(origArc) == true) continue
            val arcBuilder = arcCopy.copy(origArc)
            setDisabled.invoke(arcBuilder, false); setSupported.invoke(arcBuilder, true)
            val updatedArc = arcCopy.finish(arcBuilder)
            check(updatedArc !== origArc && updatedArc !== defaultArc && disabled.invoke(updatedArc) == false && supported.invoke(updatedArc) == true)
            val targetBuilder = builder ?: containerCopy.copy(origContainer).also { builder = it }
            if (putMap != null) putMap.invoke(targetBuilder, slot.capability.wireId, updatedArc) else slot.setter?.invoke(targetBuilder, updatedArc)
            changed += slot
        }
        val updated = builder?.let(containerCopy::finish) ?: return null
        check(updated !== origContainer)
        return updated to changed
    }

    private fun confirmApplied(reply: Any, changed: List<Slot>, onApplied: ((PlayerCapability) -> Unit)?): Int {
        val actual = readContainer.invoke(reply) ?: return 0
        val actualMap = readMap?.invoke(actual) as? Map<*, *>
        return changed.count { slot ->
            val arc = if (readMap != null) actualMap?.get(slot.capability.wireId) else slot.getter?.invoke(actual)
            val ok = arc != null && disabled.invoke(arc) == false && supported.invoke(arc) == true
            if (ok) runCatching { onApplied?.invoke(slot.capability) }
            ok
        }
    }

    companion object {
        fun resolve(loader: ClassLoader, replyName: String, shared: Boolean, enabled: List<PlayerCapability>): PlayerCapabilityAccess? = runCatching {
            val reply = loader.cls(replyName) ?: return null
            val prefix = if (shared) "com.bapis.bilibili.playershared." else "com.bapis.bilibili.app.playurl.v1."
            val container = loader.cls(prefix + "PlayArcConf") ?: return null
            val arc = loader.cls(prefix + "ArcConf") ?: return null
            val containerCopy = copyPlan(container) ?: return null
            val arcCopy = copyPlan(arc) ?: return null
            val readContainer = method(reply, if (shared) "getPlayArcConf" else "getPlayArc")?.takeIf { it.returnType == container } ?: return null
            val writeContainer = method(reply, if (shared) "setPlayArcConf" else "setPlayArc", container)?.takeIf { it.returnType == Void.TYPE }
            val replyPlan = ProtobufBuilderPlan.resolve(reply)
            val cachePlan = ProtobufCachePlan.resolve(reply)
            val builderWrite = replyPlan?.method(if (shared) "setPlayArcConf" else "setPlayArc", container)
            if (writeContainer == null && (replyPlan == null || builderWrite == null)) return null
            val hasVideo = method(reply, if (shared) "hasVodInfo" else "hasVideoInfo")?.takeIf { it.returnType == BOOL } ?: return null
            val disabled = method(arc, "getDisabled")?.takeIf { it.returnType == BOOL } ?: return null
            val supported = method(arc, "getIsSupport")?.takeIf { it.returnType == BOOL } ?: return null
            val setDisabled = method(arcCopy.newBuilder.returnType, "setDisabled", BOOL) ?: return null
            val setSupported = method(arcCopy.newBuilder.returnType, "setIsSupport", BOOL) ?: return null
            val readMap = if (shared) method(container, "getArcConfsMap")?.takeIf { it.returnType isSubclassOf Map::class.java } ?: return null else null
            val putMap = if (shared) method(containerCopy.newBuilder.returnType, "putArcConfs", INT, arc) ?: return null else null
            val slots = enabled.mapNotNull { cap ->
                if (shared) Slot(cap, null, null) else Slot(
                    cap,
                    method(container, "get${cap.legacySuffix}")?.takeIf { it.returnType == arc } ?: return@mapNotNull null,
                    method(containerCopy.newBuilder.returnType, "set${cap.legacySuffix}", arc) ?: return@mapNotNull null
                )
            }.ifEmpty { return null }
            PlayerCapabilityAccess(
                reply, defaultInstance(reply) ?: return null, hasVideo, readContainer, writeContainer, replyPlan, cachePlan, builderWrite,
                containerCopy, arcCopy, defaultInstance(arc) ?: return null, disabled, supported, setDisabled, setSupported, readMap, putMap, slots
            )
        }.getOrNull()

        private fun method(owner: Class<*>, name: String, vararg ps: Class<*>) = Lookup.methodOrNull(owner, name, *ps)?.takeIf { !it.isStatic }
        private fun defaultInstance(owner: Class<*>) = Lookup.methodOrNull(owner, "getDefaultInstance")?.takeIf { it.isStatic && it.returnType == owner }?.invoke(null)
        private fun copyPlan(owner: Class<*>): BuilderCopy? {
            val creator = Lookup.methodOrNull(owner, "newBuilder", owner)?.takeIf { it.isStatic } ?: return null
            val build = Lookup.inheritedMethodOrNull(creator.returnType, "build")?.takeIf { !it.isStatic } ?: return null
            return BuilderCopy(creator, build)
        }
    }
}
