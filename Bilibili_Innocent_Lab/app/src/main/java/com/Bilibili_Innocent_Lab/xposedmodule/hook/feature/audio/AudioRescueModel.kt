package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Neural speech model lifecycle owner in host process.
 * Strictly delegates to [AudioSpeechProviderBridge]; core APK bundles zero ORT code or weights.
 */
internal object AudioRescueModel {
    private val started = AtomicBoolean()
    @Volatile
    private var state = "not_installed"

    fun current(): AudioSpeechModel? =
        AudioSpeechProviderBridge.activeProvider()?.currentModel()

    fun status(): String =
        AudioSpeechProviderBridge.status(state)

    fun acquire(holder: Any): AudioSpeechModel? =
        AudioSpeechProviderBridge.activeProvider()?.acquire(holder)

    fun release(holder: Any) {
        AudioSpeechProviderBridge.activeProvider()?.release(holder)
    }

    /** Closes and drops the idle plugin ORT session when no active track holder retains it. */
    fun releaseIfIdle(): Boolean {
        val released = AudioSpeechProviderBridge.activeProvider()?.releaseIfIdle() ?: false
        if (released) {
            started.set(false)
            state = AudioSpeechProviderBridge.status("not_installed")
        }
        return released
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
        log: (String, String) -> Unit
    ) {
        val pluginProvider = AudioSpeechProviderBridge.activeProvider()
        if (pluginProvider == null) {
            state = "not_installed"
            return
        }
        if (pluginProvider.currentModel() != null &&
            pluginProvider.state == AudioOrtProviderState.READY
        ) {
            state = "ready"
            return
        }
        if (!started.compareAndSet(false, true)) return
        val worker = ScheduledThreadPoolExecutor(1) { Thread(it, "bil-audio-model").apply { isDaemon = true } }
            .apply { removeOnCancelPolicy = true }
        worker.execute {
            try {
                pluginProvider.prepare(hostCodeCache, ModuleNativeLoader.runtimeAbi(), log)
                state = AudioSpeechProviderBridge.status(state)
            } finally {
                if (state != "ready" && state != "restart_required") {
                    started.set(false)
                }
                worker.shutdown()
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
