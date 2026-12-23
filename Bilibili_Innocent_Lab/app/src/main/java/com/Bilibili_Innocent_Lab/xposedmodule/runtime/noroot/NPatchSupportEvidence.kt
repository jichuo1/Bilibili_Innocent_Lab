// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot

import org.json.JSONArray
import org.json.JSONObject

internal data class NPatchCrashEvidence(val at: Long, val kind: String, val moduleFrame: Boolean, val frames: List<String>)
internal data class NPatchExitEvidence(
    val at: Long,
    val reason: String,
    val status: Int,
    val importance: Int,
    val pssMb: Int,
    val rssMb: Int,
    val role: String = "CURRENT"
)
internal data class NPatchSupportEvidence(
    val crashState: String = "NOT_QUERIED",
    val crashes: List<NPatchCrashEvidence> = emptyList(),
    val mediaState: String = "NOT_QUERIED",
    val mediaLines: List<String> = emptyList(),
    val exitState: String = "NOT_QUERIED",
    val exits: List<NPatchExitEvidence> = emptyList()
)

/** No exception messages, thread names, filenames, URLs, exit descriptions or raw log lines cross this boundary. */
internal object NPatchSupportCodec {
    const val MAX_EXITS = 5
    private const val MAX_EXIT_STATUS = 256
    private const val MAX_EXIT_IMPORTANCE = 1000
    private const val MAX_EXIT_MB = 131_072
    val states = setOf("NOT_QUERIED", "AVAILABLE", "EMPTY", "UNAVAILABLE", "INVALID")
    private val kinds = setOf("NULL", "STATE", "ARGUMENT", "IO", "REFLECTION", "MEMORY", "OTHER")
    private val exitRoles = setOf("CURRENT", "IJK_SERVICE", "WEB", "DOWNLOAD", "OTHER")
    private val exitReasons = setOf(
        "UNKNOWN",
        "EXIT_SELF",
        "SIGNALED",
        "LOW_MEMORY",
        "CRASH",
        "CRASH_NATIVE",
        "ANR",
        "INITIALIZATION_FAILURE",
        "PERMISSION_CHANGE",
        "EXCESSIVE_RESOURCE_USAGE",
        "USER_REQUESTED",
        "USER_STOPPED",
        "DEPENDENCY_DIED",
        "OTHER",
        "FREEZER",
        "PACKAGE_STATE_CHANGE",
        "PACKAGE_UPDATED"
    )
    private val frame = Regex("(?:com\\.Bilibili_Innocent_Lab\\.|com\\.bilibili\\.|tv\\.danmaku\\.|android\\.|java\\.|kotlin\\.|top\\.nkbe\\.|org\\.matrix\\.|io\\.github\\.libxposed\\.)[A-Za-z0-9_.$]{1,150}:[-0-9]{1,8}")
    private val event = setOf("JAVA_CRASH", "BOOTSTRAP_COMPLETED", "MODULE_EVENT", "FRAMEWORK_EVENT")

    fun exitReason(code: Int): String = when (code) {
        1 -> "EXIT_SELF"
        2 -> "SIGNALED"
        3 -> "LOW_MEMORY"
        4 -> "CRASH"
        5 -> "CRASH_NATIVE"
        6 -> "ANR"
        7 -> "INITIALIZATION_FAILURE"
        8 -> "PERMISSION_CHANGE"
        9 -> "EXCESSIVE_RESOURCE_USAGE"
        10 -> "USER_REQUESTED"
        11 -> "USER_STOPPED"
        12 -> "DEPENDENCY_DIED"
        13 -> "OTHER"
        14 -> "FREEZER"
        15 -> "PACKAGE_STATE_CHANGE"
        16 -> "PACKAGE_UPDATED"
        else -> "UNKNOWN"
    }

    fun exitProcessRole(exitProcessName: String?, packageName: String, queriedProcessName: String): String = when {
        exitProcessName == queriedProcessName -> "CURRENT"
        exitProcessName == "$packageName:ijkservice" -> "IJK_SERVICE"
        exitProcessName == "$packageName:web" -> "WEB"
        exitProcessName == "$packageName:download" -> "DOWNLOAD"
        else -> "OTHER"
    }

    fun encode(value: NPatchSupportEvidence): JSONObject {
        require(value.crashState in states && value.mediaState in states && value.exitState in states)
        require(value.crashes.size <= 3 && value.mediaLines.size <= 40 && value.exits.size <= MAX_EXITS)
        require(value.crashes.isEmpty() || value.crashState == "AVAILABLE")
        require(value.mediaLines.isEmpty() || value.mediaState == "AVAILABLE")
        require(value.exits.isEmpty() || value.exitState == "AVAILABLE")
        val json = JSONObject().put("schema", 1).put("crashState", value.crashState).put("mediaState", value.mediaState)
            .put("crashes", JSONArray().apply { value.crashes.forEach { crash ->
                require(crash.at > 0 && crash.kind in kinds && crash.frames.size <= 8 && crash.frames.all(::validFrame))
                put(JSONObject().put("at", crash.at).put("kind", crash.kind).put("moduleFrame", crash.moduleFrame)
                    .put("frames", JSONArray(crash.frames)))
            } }).put("media", JSONArray(value.mediaLines.onEach { require(it in event || validFrame(it)) }))
        // Keep the legacy 5-key shape when exit history was not queried so existing payloads/fixtures remain byte-compatible.
        if (value.exitState != "NOT_QUERIED" || value.exits.isNotEmpty()) {
            json.put("exitState", value.exitState)
            json.put("exits", JSONArray().apply { value.exits.forEach { exit ->
                require(exit.at > 0 && exit.reason in exitReasons &&
                    exit.role in exitRoles &&
                    exit.status in 0..MAX_EXIT_STATUS &&
                    exit.importance in 0..MAX_EXIT_IMPORTANCE &&
                    exit.pssMb in 0..MAX_EXIT_MB &&
                    exit.rssMb in 0..MAX_EXIT_MB)
                val row = JSONObject().put("at", exit.at).put("reason", exit.reason)
                    .put("status", exit.status).put("importance", exit.importance)
                    .put("pssMb", exit.pssMb).put("rssMb", exit.rssMb)
                if (exit.role != "CURRENT") row.put("role", exit.role)
                put(row)
            } })
        }
        return json
    }

    fun decode(value: JSONObject): NPatchSupportEvidence {
        val hasExits = value.has("exitState") || value.has("exits")
        val expectedLength = if (hasExits) 7 else 5
        require(value.length() == expectedLength && value.strictLong("schema") == 1L)
        val crashes = value.getJSONArray("crashes")
        val media = value.getJSONArray("media")
        require(crashes.length() <= 3 && media.length() <= 40)
        val exitState = if (hasExits) value.get("exitState") as String else "NOT_QUERIED"
        val exits = if (hasExits) {
            val array = value.getJSONArray("exits")
            require(array.length() <= MAX_EXITS)
            List(array.length()) { index ->
                val row = array.getJSONObject(index)
                val hasRole = row.has("role")
                require(row.length() == if (hasRole) 7 else 6)
                val role = if (hasRole) row.get("role") as String else "CURRENT"
                require(role in exitRoles && (!hasRole || role != "CURRENT"))
                NPatchExitEvidence(
                    at = row.strictLong("at"),
                    reason = row.get("reason") as String,
                    status = row.strictLong("status").also { require(it in 0..MAX_EXIT_STATUS) }.toInt(),
                    importance = row.strictLong("importance").also { require(it in 0..MAX_EXIT_IMPORTANCE) }.toInt(),
                    pssMb = row.strictLong("pssMb").also { require(it in 0..MAX_EXIT_MB) }.toInt(),
                    rssMb = row.strictLong("rssMb").also { require(it in 0..MAX_EXIT_MB) }.toInt(),
                    role = role
                )
            }
        } else {
            emptyList()
        }
        return NPatchSupportEvidence(
            crashState = value.get("crashState") as String,
            crashes = List(crashes.length()) { index ->
                val row = crashes.getJSONObject(index)
                require(row.length() == 4)
                val frames = row.getJSONArray("frames")
                require(frames.length() <= 8)
                NPatchCrashEvidence(row.strictLong("at"), row.get("kind") as String, row.get("moduleFrame") as Boolean,
                    List(frames.length()) { frames.get(it) as String })
            },
            mediaState = value.get("mediaState") as String,
            mediaLines = List(media.length()) { media.get(it) as String },
            exitState = exitState,
            exits = exits
        ).also { encode(it) }
    }

    fun validFrame(value: String): Boolean = value.length <= 180 && frame.matches(value)

    private val r8MapId = Regex("r8-map-id-[a-f0-9]{64}")
    fun r8MapSource(fileName: String?): String? = fileName?.takeIf(r8MapId::matches)

    fun crash(throwable: Throwable, at: Long, moduleMapSource: String? = null): NPatchCrashEvidence {
        val traces = ArrayList<StackTraceElement>()
        val seen = java.util.IdentityHashMap<Throwable, Boolean>()
        var current: Throwable? = throwable
        repeat(8) {
            val error = current ?: return@repeat
            if (seen.put(error, true) != null) { current = null; return@repeat }
            traces += error.stackTrace.take(64)
            current = error.cause
        }
        val module = traces.any {
            it.className.startsWith("com.Bilibili_Innocent_Lab.xposedmodule.") ||
                (moduleMapSource != null && moduleMapSource == it.fileName)
        }
        // Preserve module frames when a deep cause contains them; absence is not proof of fault ownership.
        val frames = traces.sortedByDescending { it.className.startsWith("com.Bilibili_Innocent_Lab.xposedmodule.") }
            .map { "${it.className}.${it.methodName}:${it.lineNumber.coerceIn(-1, 1_000_000)}" }
            .filter(::validFrame).distinct().take(8)
        return NPatchCrashEvidence(at, when (throwable) {
            is NullPointerException -> "NULL"
            is IllegalStateException -> "STATE"
            is IllegalArgumentException -> "ARGUMENT"
            is java.io.IOException -> "IO"
            is ReflectiveOperationException -> "REFLECTION"
            is OutOfMemoryError -> "MEMORY"
            else -> "OTHER"
        }, module, frames)
    }

    /** Allowlist extraction, not regex redaction of arbitrary business messages. */
    fun media(raw: String): List<String> = raw.lineSequence().takeLastBounded(200).mapNotNull { line ->
        val trimmed = line.trim()
        if (trimmed.startsWith("at ")) {
            val position = trimmed.removePrefix("at ").substringBefore('(')
            val number = Regex(":([0-9]{1,7})\\)").find(trimmed)?.groupValues?.get(1) ?: "-1"
            "$position:$number".takeIf(::validFrame)
        } else when {
            !Regex("\\[[VDIWE]/(?:NPatch[^]\\s]*|LSPosed[^]\\s]*|Vector[^]\\s]*)] ").containsMatchIn(line) -> null
            line.contains("Uncaught exception in ") -> "JAVA_CRASH"
            line.endsWith("NPatch bootstrap completed") -> "BOOTSTRAP_COMPLETED"
            line.contains("[BIL]") -> "MODULE_EVENT"
            else -> "FRAMEWORK_EVENT"
        }
    }.toList().takeLast(40)

    private fun Sequence<String>.takeLastBounded(count: Int): List<String> {
        val queue = java.util.ArrayDeque<String>(count)
        for (line in this) { if (queue.size == count) queue.removeFirst(); queue.addLast(line) }
        return queue.toList()
    }
}
