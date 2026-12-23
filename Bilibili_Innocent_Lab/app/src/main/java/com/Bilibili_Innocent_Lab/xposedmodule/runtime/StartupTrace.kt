// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.runtime

import android.os.Build
import android.os.SystemClock
import android.os.Trace
import android.util.Log
import com.Bilibili_Innocent_Lab.xposedmodule.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** DEBUG opt-in only. Fixed logical IDs; no host members, preferences or grant material. */
internal object StartupTrace {
    val enabled = BuildConfig.DEBUG && BuildConfig.STARTUP_TRACE
    private val markerIds by lazy {
        setOf(
            "plugin.risk.payload_integrity", "plugin.risk.capability_missing", "plugin.risk.circuit_open",
            "plugin.risk.revoked", "plugin.effect.audio_neural_pcm", "plugin.effect.frame_submit"
        )
    }
    internal val roots by lazy {
        setOf(
            "entry", "authorization", "install.authorized", "application.ready", "plugin.bootstrap",
            "plugin.prewarm.audio", "plugin.prewarm.rife", "plugin.prewarm.qcom", "plugin.prewarm.payload"
        ) + markerIds
    }
    internal val recorder by lazy { StartupTraceRecorder(roots = roots, reservedIds = markerIds) }
    private const val MAX_PLATFORM_SECTIONS = 256
    private const val MARKER_LOG_TAG = "BILStartupTrace"
    private val platformSections by lazy { AtomicInteger() }
    private val emittedMarkers by lazy { ConcurrentHashMap.newKeySet<String>() }

    fun attempt() { if (enabled) recorder.attempt() }

    /** The first actual effect or risk transition has a zero-duration row and a system trace timestamp. */
    internal fun mark(id: String) {
        if (!enabled || id !in markerIds || !emittedMarkers.add(id)) return
        runCatching {
            val elapsedRealtimeNs = SystemClock.elapsedRealtimeNanos()
            Log.i(MARKER_LOG_TAG, "marker=$id elapsedRealtimeNs=$elapsedRealtimeNs")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                if (Trace.isEnabled()) Trace.setCounter("bil.startup.$id", 1L)
            }
        }
        recorder.mark(id)
    }

    internal inline fun <T> measure(id: String, action: () -> T): T {
        val span = if (enabled) recorder.beginSpan(id) else null
        val platform = span != null && beginPlatformSection(id)
        var failed = false
        try {
            return action()
        } catch (failure: Throwable) {
            if (span != null) failed = true
            throw failure
        } finally {
            if (platform) endPlatformSection()
            if (span != null) recorder.endSpan(span, failed)
        }
    }
    fun json(): String = if (enabled) recorder.json() else ""

    /** Only a bounded selection of code-owned phase names is emitted to Perfetto. */
    internal fun beginPlatformSection(id: String): Boolean {
        val name = platformSectionName(id) ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return runCatching {
            if (!Trace.isEnabled()) return false
            if (platformSections.getAndUpdate { count ->
                    if (count < MAX_PLATFORM_SECTIONS) count + 1 else count
                } >= MAX_PLATFORM_SECTIONS
            ) return false
            Trace.beginSection(name)
            true
        }.getOrDefault(false)
    }

    internal fun endPlatformSection() {
        runCatching { Trace.endSection() }
    }

    internal fun platformSectionName(id: String): String? = when (id) {
        "entry", "authorization", "authorization.config", "admission", "install.authorized",
        "install", "install.subprocess", "adapter.cache", "adapter.quick", "adapter.merge", "adapter.ensure",
        "application.ready", "application.diagnostics", "plugin.bootstrap", "plugin.index.fetch", "plugin.index.verify",
        "plugin.settings.fetch", "plugin.package.fetch", "plugin.package.verify", "plugin.package.sha", "plugin.package.elf",
        "plugin.adapt.resolve", "plugin.activate.tierb", "plugin.activate.tierc", "plugin.media.bind",
        "plugin.prewarm.audio", "plugin.prewarm.rife", "plugin.prewarm.qcom", "plugin.prewarm.payload" -> "bil.startup.$id"
        else -> null
    }
}

/** Aggregates repeated spans so registration count cannot grow memory with Hook count. */
internal class StartupTraceRecorder(
    private val clock: () -> Long = System::nanoTime,
    private val mainThread: () -> Boolean = { Thread.currentThread().name == "main" },
    private val roots: Set<String>? = null,
    private val reservedIds: Set<String> = emptySet()
) {
    private data class Key(val attempt: Int, val id: String, val main: Boolean)
    private data class Totals(var calls: Int = 0, var failures: Int = 0, var ns: Long = 0, var own: Long = 0,
        val parents: MutableSet<String> = linkedSetOf())
    private class Frame(val id: String, val start: Long, val key: Key, val parent: String, var children: Long = 0)
    private val frames = ThreadLocal.withInitial { ArrayDeque<Frame>() }
    private val totals = linkedMapOf<Key, Totals>()
    private val session = UUID.randomUUID().toString()
    private var attempt = 0
    private var dropped = 0

    @Synchronized fun attempt() { attempt = (attempt + 1).coerceAtMost(2) }

    internal inline fun <T> measure(id: String, action: () -> T): T {
        val span = beginSpan(id)
        var failed = false
        try {
            return action()
        } catch (failure: Throwable) {
            if (span != null) failed = true
            throw failure
        } finally {
            if (span != null) endSpan(span, failed)
        }
    }

    internal fun beginSpan(id: String): Any? {
        // IDs are code-owned. A malformed diagnostic must never prevent the original action.
        if (!validId(id)) return null
        val stack = checkNotNull(frames.get()) // withInitial always supplies a non-null deque.
        // Shared lookup helpers also run in business callbacks. Only explicit startup roots collect.
        if (stack.isEmpty() && roots != null && id !in roots) return null
        val key = synchronized(this) { Key(attempt, id, mainThread()) }
        val parent = stack.lastOrNull()?.id ?: "root"
        val frame = Frame(id, clock(), key, parent)
        stack.addLast(frame)
        return frame
    }

    internal fun endSpan(span: Any, failed: Boolean) {
        val frame = span as? Frame ?: return
        val ns = (clock() - frame.start).coerceIn(0, MAX_NS)
        val stack = checkNotNull(frames.get())
        stack.removeLast()
        stack.lastOrNull()?.let { it.children = (it.children + ns).coerceAtMost(MAX_NS) }
        record(frame.key, frame.parent, ns, (ns - frame.children).coerceAtLeast(0), failed)
    }

    internal fun mark(id: String) {
        if (!validId(id)) return
        val current = checkNotNull(frames.get()).lastOrNull()
        if (current == null && roots != null && id !in roots) return
        val key = synchronized(this) { Key(attempt, id, mainThread()) }
        record(key, current?.id ?: "root", 0L, 0L, failed = false)
    }

    private fun record(key: Key, parent: String, ns: Long, ownNs: Long, failed: Boolean) {
        synchronized(this) {
            val aggregate = totals[key] ?: run {
                val reserved = key.id in reservedIds
                val limit = if (reserved) MAX_ROWS else MAX_ROWS - reservedIds.size
                val count = totals.keys.count { it.attempt == key.attempt && (reserved || it.id !in reservedIds) }
                if (count < limit) Totals().also { totals[key] = it } else null
            }
            if (aggregate == null) dropped = (dropped + 1).coerceAtMost(MAX_COUNT)
            else {
                aggregate.calls = (aggregate.calls + 1).coerceAtMost(MAX_COUNT)
                if (failed) aggregate.failures = (aggregate.failures + 1).coerceAtMost(MAX_COUNT)
                aggregate.ns = (aggregate.ns + ns).coerceAtMost(MAX_NS)
                aggregate.own = (aggregate.own + ownNs).coerceAtMost(MAX_NS)
                if (aggregate.parents.size < MAX_ROWS) aggregate.parents += parent
            }
        }
    }

    @Synchronized fun json(): String = JSONObject().put("schema", 1).put("session", session)
        .put("dropped", dropped).put("rows", JSONArray().apply {
            totals.forEach { (key, total) -> put(JSONObject().put("attempt", key.attempt).put("id", key.id)
                .put("main", key.main).put("calls", total.calls).put("failures", total.failures)
                .put("ns", total.ns).put("ownNs", total.own).put("parents", JSONArray(total.parents.toList()))) }
        }).toString()

    companion object {
        const val MAX_ROWS = 256
        const val MAX_COUNT = 1_000_000
        const val MAX_NS = 3_600_000_000_000L
        private val idPattern = Regex("[a-z][a-z0-9_.-]{0,79}")
        private fun validId(id: String) = idPattern.matches(id)

        /** Strict DEBUG snapshot validator, separate from all production diagnostic schemas. */
        fun validate(raw: String): JSONObject {
            require(raw.length <= 128 * 1024)
            val parser = JSONTokener(raw)
            val root = parser.nextValue() as JSONObject
            require(parser.nextClean() == '\u0000')
            require(root.length() == 4 && root.get("schema") == 1)
            require(UUID.fromString(root.get("session") as String).toString() == root.getString("session"))
            require(root.integer("dropped") in 0..MAX_COUNT.toLong())
            val rows = root.getJSONArray("rows")
            require(rows.length() <= 3 * MAX_ROWS)
            val keys = hashSetOf<String>()
            val sizes = mutableMapOf<Long, Int>()
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                require(row.length() == 8)
                val attempt = row.integer("attempt").also { require(it in 0..2) }
                require(validId(row.get("id") as String) && row.get("main") is Boolean)
                require(keys.add("$attempt/${row.getString("id")}/${row.getBoolean("main")}"))
                sizes[attempt] = (sizes[attempt] ?: 0) + 1
                require(sizes.getValue(attempt) <= MAX_ROWS)
                val calls = row.integer("calls").also { require(it in 1..MAX_COUNT.toLong()) }
                require(row.integer("failures") in 0..calls)
                val ns = row.integer("ns").also { require(it in 0..MAX_NS) }
                require(row.integer("ownNs") in 0..ns)
                val parents = row.getJSONArray("parents")
                require(parents.length() in 1..MAX_ROWS)
                val parentIds = (0 until parents.length()).map { parents.get(it) as String }
                require(parentIds.all(::validId) && parentIds.distinct().size == parentIds.size)
            }
            return root
        }

        private fun JSONObject.integer(key: String): Long = when (val value = get(key)) {
            is Int -> value.toLong()
            is Long -> value
            else -> error("invalid_integer")
        }
    }
}
