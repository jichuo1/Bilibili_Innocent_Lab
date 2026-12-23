// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.MediaPreparationQueue
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostReceiptWire
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.StartupTrace
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.WeakHashMap

/**
 * Neural speech model lifecycle owner in host process.
 * Strictly delegates to [AudioSpeechProviderBridge]; core APK bundles zero ORT code or weights.
 */
internal object AudioRescueModel {
    private val worker = HostReceiptWire.executor("bil-audio-model")
    private val preparation = MediaPreparationQueue<AudioSpeechPluginProvider>(worker)
    private val holders = WeakHashMap<Any, AudioSpeechPluginProvider>()

    fun current(): AudioSpeechModel? =
        AudioSpeechProviderBridge.activeProvider()?.currentModel()

    fun status(): String =
        AudioSpeechProviderBridge.status("not_installed")

    fun acquire(holder: Any): AudioSpeechModel? {
        val provider = AudioSpeechProviderBridge.activeProvider()
        val model = provider?.acquire(holder)
        val current = provider != null && provider === AudioSpeechProviderBridge.activeProvider()
        val retained = if (model != null && current) provider else null
        val previous = synchronized(holders) {
            if (retained == null) holders.remove(holder) else holders.put(holder, retained)
        }
        if (previous !== retained) previous?.let { releaseFrom(it, holder) }
        if (model != null && provider !== retained && provider !== previous) releaseFrom(checkNotNull(provider), holder)
        return model.takeIf { retained != null }
    }

    fun release(holder: Any) {
        val owner = synchronized(holders) { holders.remove(holder) } ?: return
        releaseFrom(owner, holder)
    }

    private fun releaseFrom(provider: AudioSpeechPluginProvider, holder: Any) {
        provider.release(holder)
        if (provider !== AudioSpeechProviderBridge.activeProvider()) {
            runCatching { worker.execute(HostThreadGuard.runnable("audio.model.release") {
                if (provider !== AudioSpeechProviderBridge.activeProvider()) provider.releaseIfIdle()
            }) }
        }
    }

    /** Closes and drops the idle plugin ORT session when no active track holder retains it. */
    fun releaseIfIdle(): Boolean {
        preparation.cancelOptional()
        return AudioSpeechProviderBridge.activeProvider()?.releaseIfIdle() ?: false
    }

    internal fun selectModelAbi(runtimeAbi: String?): String? = when (runtimeAbi) {
        "arm64-v8a", "armeabi-v7a" -> runtimeAbi
        else -> null
    }

    internal fun <T> withVerifiedThenLoad(
        verify: ((ByteBuffer) -> Unit) -> Unit,
        markLoading: () -> Unit,
        load: (ByteBuffer) -> T
    ): T {
        var loaded: T? = null
        verify { bytes ->
            markLoading()
            loaded = load(bytes)
        }
        @Suppress("UNCHECKED_CAST")
        return loaded as T
    }

    fun prepare(
        hostCodeCache: File,
        log: (String, String) -> Unit,
        playbackDemand: Boolean = true
    ) {
        val pluginProvider = AudioSpeechProviderBridge.activeProvider() ?: return
        if (pluginProvider.currentModel() != null || pluginProvider.state == AudioOrtProviderState.RESTART_REQUIRED) return
        preparation.submit(pluginProvider, playbackDemand) { shouldKeep ->
            fun current() = pluginProvider === AudioSpeechProviderBridge.activeProvider() && shouldKeep()
            if (!current()) return@submit
            HostThreadGuard.run("audio.model.prepare") {
                try {
                    StartupTrace.measure("plugin.prewarm.audio") {
                        pluginProvider.prepare(hostCodeCache, ModuleNativeLoader.runtimeAbi(), log)
                    }
                } finally {
                    if (!current()) pluginProvider.releaseIfIdle()
                }
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun prepare(
        moduleApk: File,
        hostCodeCache: File,
        openRemote: ((String) -> InputStream?)?,
        log: (String, String) -> Unit
    ) {
        prepare(hostCodeCache, log)
    }
}
