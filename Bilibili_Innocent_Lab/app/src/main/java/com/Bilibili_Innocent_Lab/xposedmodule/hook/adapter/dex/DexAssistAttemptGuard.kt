// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** DexMeguviz 查询的未完成闸门：进程在低内存查询中被杀时记录重试上限，防止重启死循环。 */
internal class DexAssistAttemptGuard(
    private val marker: File,
    private val key: String,
    private val delegate: DexAssistEngine,
    private val maxAttempts: Int = 1,
    private val isLowMemory: () -> Boolean = { false }
) : DexAssistEngine {
    constructor(marker: File, key: String, delegate: DexAssistEngine) : this(marker, key, delegate, 1, { false })

    private val attemptsFile: File get() = File(marker.parentFile, "${marker.name}.attempts")

    override fun resolve(request: DexAssistRequest): DexAssistResult =
        resolveAll(setOf(request.query), request.codePaths, request.classLoader).getValue(request.query)

    override fun resolveAll(queries: Set<DexAssistQuery>, codePaths: List<String>, classLoader: ClassLoader): Map<DexAssistQuery, DexAssistResult> {
        if (queries.isEmpty()) return emptyMap()
        val limit = maxAttempts.coerceAtLeast(1)
        val hasPending = runCatching { marker.isFile && marker.readText() == key }.getOrDefault(false)
        val prevAttempts = if (hasPending) readRecordedAttempts(if (limit == 1) 1 else limit) else 0
        if (hasPending && prevAttempts >= limit) {
            return queries.associateWith { DexAssistResult.Unavailable(DexAssistResult.Reason.PREVIOUS_ATTEMPT_UNFINISHED) }
        }
        writeMarkerAtomically(marker, key)
        if (limit > 1) writeMarkerAtomically(attemptsFile, "$key\n${prevAttempts + 1}")
        val allowTier2 = prevAttempts == 0 && !isLowMemory()
        return try {
            if (delegate is TieredDexAssistEngine) delegate.resolveAll(queries, codePaths, classLoader, allowTier2 = allowTier2)
            else delegate.resolveAll(queries, codePaths, classLoader)
        } finally {
            runCatching { marker.delete() }
            runCatching { attemptsFile.delete() }
        }
    }

    private fun readRecordedAttempts(fallback: Int): Int = runCatching {
        val lines = attemptsFile.takeIf { it.isFile }?.readLines() ?: return@runCatching fallback
        if (lines.size >= 2 && lines[0] == key) lines[1].toIntOrNull()?.coerceAtLeast(1) ?: fallback else fallback
    }.getOrDefault(fallback)

    private fun writeMarkerAtomically(target: File, content: String) {
        runCatching {
            val parent = target.parentFile
            if (parent != null && !parent.isDirectory && !parent.mkdirs()) return@runCatching
            val tmp = File.createTempFile("${target.name}.", ".tmp", parent)
            try {
                tmp.writeText(content)
                try {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                } catch (_: UnsupportedOperationException) {
                    if (!tmp.renameTo(target)) target.writeText(content)
                } catch (_: IOException) {
                    if (!tmp.renameTo(target)) target.writeText(content)
                }
            } finally { tmp.delete() }
        }
    }

    companion object { const val TIERED_MAX_ATTEMPTS = 2 }
}
