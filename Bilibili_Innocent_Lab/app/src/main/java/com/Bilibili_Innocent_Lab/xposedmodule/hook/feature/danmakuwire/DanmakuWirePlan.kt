// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.danmakuwire

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.KotlinMossBridgeMembers
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.ProtobufBuilderPlan
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Method

/**
 * 弹幕 wire 快路径的安装期准备：**字段号探针 + 端到端自检**，一步到位。
 *
 * 探针不硬编码任何字段号：在真实宿主类上构造"只设置单个字段"的合成消息并序列化，
 * 从 wire 字节反推字段号（protobuf-lite 生成代码不暴露字段号 API，序列化反推是唯一
 * 可信来源）。任何一步解析失败、候选不唯一、字段号互异校验不过，都返回 null——
 * 安装器退回既有反射路径，绝不猜。
 *
 * 自检在安装期（Hook 注册之前）做三件事：
 * 1. JVM 基准扫描合成 reply，逐值核对（含 content 偏移切回原文）；
 * 2. 若 native 库可用，对同一输入做**差分**：scan 拆平结果与 JVM 基准逐元素相等、
 *    rewrite 输出逐字节相等；任何不一致都把 native 标记为不可信（本进程回退 JVM 层）；
 * 3. 改写结果经宿主 `parseFrom` 回读并核对列表条数——"实际核改写结果"红线在 wire
 *    路径上的落点：改写产物真的被宿主解析器接受并产生预期条数。
 *
 * 全程只持有 Class/Method 与一次性合成实例，不缓存任何宿主业务实例。
 */
internal class DanmakuWirePlan private constructor(
    val fields: DanmakuWireFields,
    private val codec: KotlinMossBridgeMembers.JavaReplyCodec,
    val supportsColorful: Boolean = true,
    val supportsWeight: Boolean = true,
    val supportsContent: Boolean = true,
    val elemColorField: Int? = null,
) {
    fun serialize(reply: Any): ByteArray? =
        runCatching { codec.serialize(reply) }.getOrNull()

    fun parse(bytes: ByteArray): Any? =
        runCatching { codec.parse(bytes) }.getOrNull()

    internal companion object {
        /** 探针值只要非默认就会被 protobuf 序列化；文本特意含多字节 UTF-8。 */
        private const val PROBE_WEIGHT = 7
        private const val PROBE_COLOR = 0x123456
        private const val PROBE_TEXT = "探针甲"
        private const val SENTINEL_MAX = 536_870_911

        fun resolve(
            replyClass: Class<*>,
            elemClass: Class<*>,
            colorfulClass: Class<*>? = null,
            replyBuilder: ProtobufBuilderPlan,
            elemBuilder: ProtobufBuilderPlan,
            vipValue: Int,
            listCountOf: (Any) -> Int?,
            logError: (String, String) -> Unit,
            requireColorful: Boolean = false,
        ): DanmakuWirePlan? = runCatching {
            val codec = KotlinMossBridgeMembers.JavaReplyCodec.resolve(replyClass) ?: return null
            val elemToBytes = toByteArrayOf(elemClass) ?: return null
            val emptyElem = defaultInstance(elemClass) ?: return null
            val emptyReply = defaultInstance(replyClass) ?: return null
            val addAllElems = replyBuilder.method("addAllElems", classOf<Iterable<*>>()) ?: return null

            val setWeight = elemBuilder.method("setWeight", classOf<Int>())
            val setContent = elemBuilder.method("setContent", classOf<String>())
                ?: elemBuilder.method("setContent", classOf<CharSequence>())
            val setColor = elemBuilder.method("setColor", classOf<Int>())

            val elemWeightBytes = setWeight?.let { setter ->
                serializeElem(elemToBytes, elemBuilder, emptyElem) { setter.invoke(it, PROBE_WEIGHT) }
            }
            val realWeightField = elemWeightBytes?.let { DanmakuWire.singleVarintField(it, PROBE_WEIGHT.toLong()) }

            val textBytes = PROBE_TEXT.toByteArray(Charsets.UTF_8)
            val elemTextBytes = setContent?.let { setter ->
                serializeElem(elemToBytes, elemBuilder, emptyElem) { setter.invoke(it, PROBE_TEXT) }
            }
            val realContentField = elemTextBytes?.let { DanmakuWire.singleDelimitedField(it, textBytes) }

            val elemColorBytes = setColor?.let { setter ->
                serializeElem(elemToBytes, elemBuilder, emptyElem) { setter.invoke(it, PROBE_COLOR) }
            }
            val realElemColorField = elemColorBytes?.let { DanmakuWire.singleVarintField(it, PROBE_COLOR.toLong()) }

            // 彩字字段与结构解耦：缺失或变动时仅降级 supportsColorful = false，不连累权重/正文/插件快路径。
            val colorfulToBytes = colorfulClass?.let(::toByteArrayOf)
            val emptyColorful = colorfulClass?.let(::defaultInstance)
            val setColorful = elemBuilder.method("setColorfulValue", classOf<Int>())
            val colorfulBuilder = colorfulClass?.let(ProtobufBuilderPlan::resolve)
            val setTypeValue = colorfulBuilder?.method("setTypeValue", classOf<Int>())
            val addAllColorfulSrc = replyBuilder.method("addAllColorfulSrc", classOf<Iterable<*>>())

            val elemColorfulBytes = if (setColorful != null) {
                serializeElem(elemToBytes, elemBuilder, emptyElem) { setColorful.invoke(it, vipValue) }
            } else null
            val realColorfulField = elemColorfulBytes?.let { DanmakuWire.singleVarintField(it, vipValue.toLong()) }

            val probeTuple: Pair<Any, ByteArray>? = when {
                setWeight != null && elemWeightBytes != null ->
                    elemBuilder.edit(emptyElem) { setWeight.invoke(it, PROBE_WEIGHT) } to elemWeightBytes
                setContent != null && elemTextBytes != null ->
                    elemBuilder.edit(emptyElem) { setContent.invoke(it, PROBE_TEXT) } to elemTextBytes
                setColorful != null && elemColorfulBytes != null ->
                    elemBuilder.edit(emptyElem) { setColorful.invoke(it, vipValue) } to elemColorfulBytes
                else -> null
            }
            val (probeElem, probeElemBytes) = probeTuple ?: return null
            val replyElemsBytes = replyBuilder.edit(emptyReply) {
                addAllElems.invoke(it, listOf(probeElem))
            }.let(codec::serialize) ?: return null
            val elemsMatches = DanmakuWire.delimitedFieldsWithPayload(replyElemsBytes, probeElemBytes)
            if (elemsMatches.size != 1) return null
            val elemsField = elemsMatches[0]

            var realColorfulTypeField: Int? = null
            var realColorfulSrcField: Int? = null
            var colorfulVipObj: Any? = null
            if (colorfulToBytes != null && emptyColorful != null && colorfulBuilder != null &&
                setTypeValue != null && addAllColorfulSrc != null && realColorfulField != null
            ) {
                val vip = colorfulBuilder.edit(emptyColorful) { setTypeValue.invoke(it, vipValue) }
                val vipBytes = runCatching { colorfulToBytes.invoke(vip) as? ByteArray }.getOrNull()
                val typeField = vipBytes?.let { DanmakuWire.singleVarintField(it, vipValue.toLong()) }
                val srcMatches = if (vipBytes != null && typeField != null) {
                    val replySrcBytes = replyBuilder.edit(emptyReply) {
                        addAllColorfulSrc.invoke(it, listOf(vip))
                    }.let(codec::serialize)
                    replySrcBytes?.let { DanmakuWire.delimitedFieldsWithPayload(it, vipBytes) } ?: IntArray(0)
                } else IntArray(0)
                if (typeField != null && srcMatches.size == 1) {
                    realColorfulTypeField = typeField
                    realColorfulSrcField = srcMatches[0]
                    colorfulVipObj = vip
                }
            }
            val supportsColorful = realColorfulField != null && realColorfulTypeField != null && realColorfulSrcField != null
            if (requireColorful && !supportsColorful) return null
            val supportsWeight = realWeightField != null
            val supportsContent = realContentField != null
            if (!supportsWeight && !supportsContent && !supportsColorful) return null

            val usedElemFields = hashSetOf<Int>().apply {
                realWeightField?.let(::add)
                realColorfulField?.let(::add)
                realContentField?.let(::add)
                realElemColorField?.let(::add)
            }
            fun nextUnusedSentinel(used: MutableSet<Int>): Int {
                var candidate = SENTINEL_MAX
                while (candidate in used) candidate--
                used += candidate
                return candidate
            }
            val weightField = realWeightField ?: nextUnusedSentinel(usedElemFields)
            val colorfulField = if (supportsColorful) realColorfulField!! else nextUnusedSentinel(usedElemFields)
            val contentField = realContentField ?: nextUnusedSentinel(usedElemFields)
            val usedReplyFields = hashSetOf(elemsField)
            val colorfulSrcField = if (supportsColorful) realColorfulSrcField!! else nextUnusedSentinel(usedReplyFields)
            val colorfulTypeField = if (supportsColorful) realColorfulTypeField!! else SENTINEL_MAX

            val fields = DanmakuWireFields(
                elemsField = elemsField,
                weightField = weightField,
                colorfulField = colorfulField,
                contentField = contentField,
                colorfulSrcField = colorfulSrcField,
                colorfulTypeField = colorfulTypeField,
            )
            if (!fields.isValid()) return null

            val plan = DanmakuWirePlan(
                fields = fields,
                codec = codec,
                supportsColorful = supportsColorful,
                supportsWeight = supportsWeight,
                supportsContent = supportsContent,
                elemColorField = realElemColorField,
            )
            val selfTestOk = selfTest(
                plan = plan,
                replyBuilder = replyBuilder,
                elemBuilder = elemBuilder,
                colorfulBuilder = colorfulBuilder,
                emptyReply = emptyReply,
                emptyElem = emptyElem,
                emptyColorful = emptyColorful,
                setWeight = setWeight,
                setContent = setContent,
                setColorful = setColorful,
                setColor = setColor,
                setTypeValue = setTypeValue,
                addAllElems = addAllElems,
                addAllColorfulSrc = addAllColorfulSrc,
                colorfulVipSample = colorfulVipObj,
                vipValue = vipValue,
                listCountOf = listCountOf,
                logError = logError,
            )
            if (!selfTestOk) return null
            plan
        }.getOrNull()

        /** `toByteArray` 声明在 AbstractMessageLite，必须走含继承与接口的公开查找（真机教训）。 */
        private fun toByteArrayOf(owner: Class<*>): Method? =
            KavaMemberLookup.publicMethodOrNull(owner, "toByteArray")
                ?.takeIf { !it.isStatic && it.returnType == classOf<ByteArray>() }

        /** 单字段探针消息：edit + 自定义变更 + 序列化，一步到位。 */
        private fun serializeElem(
            toBytes: Method,
            plan: ProtobufBuilderPlan,
            empty: Any,
            change: (Any) -> Unit,
        ): ByteArray? = runCatching {
            toBytes.invoke(plan.edit(empty, change)) as? ByteArray
        }.getOrNull()

        private fun defaultInstance(owner: Class<*>): Any? {
            val getter = KavaMemberLookup.methodOrNull(owner, "getDefaultInstance")
                ?.takeIf { it.isStatic && it.parameterCount == 0 } ?: return null
            return runCatching { getter.invoke(null) }.getOrNull()
        }

        private fun selfTest(
            plan: DanmakuWirePlan,
            replyBuilder: ProtobufBuilderPlan,
            elemBuilder: ProtobufBuilderPlan,
            colorfulBuilder: ProtobufBuilderPlan?,
            emptyReply: Any,
            emptyElem: Any,
            emptyColorful: Any?,
            setWeight: Method?,
            setContent: Method?,
            setColorful: Method?,
            setColor: Method?,
            setTypeValue: Method?,
            addAllElems: Method,
            addAllColorfulSrc: Method?,
            colorfulVipSample: Any?,
            vipValue: Int,
            listCountOf: (Any) -> Int?,
            logError: (String, String) -> Unit,
        ): Boolean {
            if (plan.supportsColorful && plan.supportsWeight && plan.supportsContent &&
                colorfulBuilder != null && emptyColorful != null && setWeight != null &&
                setContent != null && setColorful != null && setTypeValue != null &&
                addAllColorfulSrc != null
            ) {
                // 三条弹幕：高权重普通 / 低权重彩字（将被删）/ 中权重彩字带正文（保留+改色）。
                val elemA = elemBuilder.edit(emptyElem) {
                    setWeight.invoke(it, 9)
                    if (plan.elemColorField != null && setColor != null) setColor.invoke(it, PROBE_COLOR)
                }
                val elemB = elemBuilder.edit(emptyElem) {
                    setWeight.invoke(it, 1)
                    setColorful.invoke(it, vipValue)
                }
                val elemC = elemBuilder.edit(emptyElem) {
                    setWeight.invoke(it, 5)
                    setColorful.invoke(it, vipValue)
                    setContent.invoke(it, PROBE_TEXT)
                }
                val srcVip = colorfulVipSample ?: colorfulBuilder.edit(emptyColorful) { setTypeValue.invoke(it, vipValue) }
                val synthetic = replyBuilder.edit(emptyReply) {
                    addAllElems.invoke(it, listOf(elemA, elemB, elemC))
                    addAllColorfulSrc.invoke(it, listOf(srcVip, emptyColorful))
                }
                val bytes = plan.serialize(synthetic) ?: return false
                val oracle = DanmakuWire.scan(bytes, plan.fields) ?: return false
                if (oracle.elems.size != 3 || oracle.srcKinds.size != 2) return false
                if (oracle.elems[0].weight != 9 || oracle.elems[1].colorful != vipValue) return false
                val content = oracle.elems[2]
                if (!content.hasContent || content.contentLen != PROBE_TEXT.toByteArray(Charsets.UTF_8).size) return false
                if (String(bytes, content.contentStart, content.contentLen, Charsets.UTF_8) != PROBE_TEXT) return false
                if (oracle.srcKinds[0] != vipValue || oracle.srcKinds[1] != null) return false
                if (plan.elemColorField != null) {
                    val scannedColors = DanmakuWire.scanElemVarintField(bytes, plan.fields.elemsField, plan.elemColorField, 3)
                    if (scannedColors == null || scannedColors[0] != PROBE_COLOR) return false
                }

                val keepElem = booleanArrayOf(true, false, true)
                val recolorElem = booleanArrayOf(false, false, true)
                val keepSrc = booleanArrayOf(false, true)
                val jvmRewritten = DanmakuWire.rewrite(bytes, plan.fields, keepElem, recolorElem, keepSrc)
                    ?: return false
                var chosen = jvmRewritten
                if (DanmakuWireNative.isAvailable) {
                    val nativeScan = DanmakuWireNative.scan(bytes, plan.fields)
                    if (nativeScan == null || !nativeScan.contentEquals(DanmakuWire.flatten(oracle))) {
                        DanmakuWireNative.markUntrusted()
                        logError(
                            "danmaku_wire_native_mismatch",
                            "[BIL] 弹幕 wire 自检：native 扫描与 JVM 基准不一致，本进程回退 JVM 扫描"
                        )
                    } else {
                        val nativeRewritten =
                            DanmakuWireNative.rewrite(bytes, plan.fields, keepElem, recolorElem, keepSrc)
                        if (nativeRewritten == null || !nativeRewritten.contentEquals(jvmRewritten)) {
                            DanmakuWireNative.markUntrusted()
                            logError(
                                "danmaku_wire_native_mismatch",
                                "[BIL] 弹幕 wire 自检：native 改写与 JVM 基准不一致，本进程回退 JVM 扫描"
                            )
                        } else {
                            chosen = nativeRewritten
                        }
                    }
                }
                val rescan = DanmakuWire.scan(chosen, plan.fields) ?: return false
                if (rescan.elems.size != 2 || rescan.srcKinds.size != 1) return false
                if (rescan.elems[0].weight != 9 || rescan.elems[1].colorful != 0) return false
                if (!rescan.elems[1].hasContent) return false
                val parsed = plan.parse(chosen) ?: return false
                return listCountOf(parsed) == 2
            }

            // 降级无彩字/部分字段能力时的最小自检：两条弹幕保留一条。
            val elemA = elemBuilder.edit(emptyElem) {
                if (plan.supportsWeight && setWeight != null) setWeight.invoke(it, 9)
                if (plan.supportsContent && setContent != null) setContent.invoke(it, PROBE_TEXT)
                if (plan.supportsColorful && setColorful != null) setColorful.invoke(it, vipValue)
                if (plan.elemColorField != null && setColor != null) setColor.invoke(it, PROBE_COLOR)
            }
            val elemB = elemBuilder.edit(emptyElem) {
                if (plan.supportsWeight && setWeight != null) setWeight.invoke(it, 1)
                if (plan.supportsContent && setContent != null) setContent.invoke(it, "drop")
            }
            val synthetic = replyBuilder.edit(emptyReply) {
                addAllElems.invoke(it, listOf(elemA, elemB))
            }
            val bytes = plan.serialize(synthetic) ?: return false
            val oracle = DanmakuWire.scan(bytes, plan.fields) ?: return false
            if (oracle.elems.size != 2) return false
            if (plan.supportsWeight && oracle.elems[0].weight != 9) return false
            if (plan.supportsContent) {
                val c = oracle.elems[0]
                if (!c.hasContent || String(bytes, c.contentStart, c.contentLen, Charsets.UTF_8) != PROBE_TEXT) return false
            }
            if (plan.elemColorField != null) {
                val scannedColors = DanmakuWire.scanElemVarintField(bytes, plan.fields.elemsField, plan.elemColorField, 2)
                if (scannedColors == null || scannedColors[0] != PROBE_COLOR) return false
            }
            val keepElem = booleanArrayOf(true, false)
            val recolorElem = booleanArrayOf(false, false)
            val keepSrc = BooleanArray(oracle.srcCount) { true }
            val jvmRewritten = DanmakuWire.rewrite(bytes, plan.fields, keepElem, recolorElem, keepSrc) ?: return false
            var chosen = jvmRewritten
            if (DanmakuWireNative.isAvailable) {
                val nativeScan = DanmakuWireNative.scan(bytes, plan.fields)
                val nativeRewritten = if (nativeScan != null && nativeScan.contentEquals(DanmakuWire.flatten(oracle))) {
                    DanmakuWireNative.rewrite(bytes, plan.fields, keepElem, recolorElem, keepSrc)
                } else null
                if (nativeRewritten != null && nativeRewritten.contentEquals(jvmRewritten)) {
                    chosen = nativeRewritten
                } else {
                    DanmakuWireNative.markUntrusted()
                    logError(
                        "danmaku_wire_native_mismatch",
                        "[BIL] 弹幕 wire 自检：native 与 JVM 基准不一致，本进程回退 JVM 扫描"
                    )
                }
            }
            val rescan = DanmakuWire.scan(chosen, plan.fields) ?: return false
            if (rescan.elems.size != 1) return false
            val parsed = plan.parse(chosen) ?: return false
            return listCountOf(parsed) == 1
        }
    }
}
