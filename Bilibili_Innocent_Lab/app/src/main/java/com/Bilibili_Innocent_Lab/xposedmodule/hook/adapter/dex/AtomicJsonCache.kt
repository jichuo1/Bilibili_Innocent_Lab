// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex

import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** 同目录临时文件校验成功后再替换正式缓存，避免中断写入留下半截 JSON。 */
internal object AtomicJsonCache {

    fun write(target: File, payload: String, validator: (String) -> Boolean): Boolean {
        val parent = target.parentFile ?: return false
        if ((!parent.exists() && !parent.mkdirs()) || !parent.isDirectory) return false
        val temp = File(
            parent,
            ".${target.name}.tmp-${System.identityHashCode(Thread.currentThread())}-${System.nanoTime()}"
        )
        return try {
            FileOutputStream(temp).use { output ->
                output.write(payload.toByteArray(Charsets.UTF_8))
                output.flush()
                output.fd.sync()
            }
            if (!validator(temp.readText(Charsets.UTF_8))) return false
            try {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            true
        } catch (_: Exception) {
            false
        } finally {
            runCatching { if (temp.exists()) temp.delete() }
        }
    }
}
