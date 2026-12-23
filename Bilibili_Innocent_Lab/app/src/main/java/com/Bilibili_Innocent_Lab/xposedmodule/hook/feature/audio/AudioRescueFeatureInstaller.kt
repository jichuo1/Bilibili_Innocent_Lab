// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio

import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.StartupTrace
import java.nio.ByteBuffer
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import java.io.File

/** The main process and :ijkservice each process eligible AudioTrack PCM locally.
 * Android 10+ uses audio usage and offload eligibility; older releases use STREAM_MUSIC.
 * The native hook coordinator runs interpolation clock compensation before rescue on shared writes.
 * Session values keep DSP state without retaining their weak AudioTrack keys.
 */
internal class AudioRescueFeatureInstaller(
    private val config: AudioRescueConfig,
    private val debugTrace: Boolean = false,
    private val moduleApk: File? = null,
    private val hostCodeCache: File? = null,
    private val remoteFile: ((String) -> java.io.InputStream?)? = null
) : FeatureInstaller {
    override val id = "player_audio_rescue"
    internal class Session private constructor(
        val rate: Int,
        val channels: Int,
        val encoding: Int,
        val config: AudioRescueConfig
    ) {
        val lifetime = AudioWriteLifetime { AudioRescueModel.release(this) }
        val generation = AtomicInteger()
        var appliedGeneration = 0
        var speechReady = false
        private fun processor(): AudioRescueProcessor {
            val model = if ((config.noiseReduction || config.voiceFocus) && rate >= 16000) {
                AudioRescueModel.acquire(this)
            } else null
            return try {
                val speech = if (model != null) {
                    AudioSpeechEnhancer(rate, channels, model, if (config.voiceFocus) AudioSpeechEnhancer.VOICE_WET else AudioSpeechEnhancer.NOISE_WET, preserveTreble = config.voiceFocus)
                } else null
                if (speech == null) AudioRescueModel.release(this)
                speechReady = speech != null
                AudioRescueProcessor(rate, channels, config, speech)
            } catch (failure: Throwable) {
                runCatching { AudioRescueModel.release(this) }
                throw failure
            }
        }
        var writer: AudioRescueWrite? = null
        var evidenceCaptured = false
        @Volatile var faulted = false
        val released: Boolean get() = lifetime.retired
        fun reset() {
            writer = try {
                AudioRescueWrite(processor(), encoding)
            } catch (failure: Throwable) {
                runCatching { AudioRescueModel.release(this) }
                throw failure
            }
        }

        companion object {
            fun create(
                rate: Int,
                channels: Int,
                encoding: Int,
                config: AudioRescueConfig,
                onInitFailure: (Throwable) -> Unit = {}
            ): Session {
                val session = Session(rate, channels, encoding, config)
                try {
                    session.reset()
                } catch (failure: Throwable) {
                    session.faulted = true
                    runCatching { AudioRescueModel.release(session) }
                    onInitFailure(failure)
                }
                return session
            }
        }
    }
    private data class InFlight(val session: Session, val writer: AudioRescueWrite, val pending: AudioRescueWrite.Pending, val generation: Int, val entry: Int)
    private val tracks = Collections.synchronizedMap(WeakHashMap<AudioTrack, Session>())
    // Overloads may delegate to each other; nested writes must not process the buffer twice.
    private val inWrite = ThreadLocal<Boolean>()
    private val ready = AtomicBoolean(false)
    private val modelListenerRegistered = AtomicBoolean(false)
    private val firstNeuralPcm = AtomicBoolean(false)
    @Volatile private var infoLogger: ((String, String) -> Unit)? = null
    @Volatile private var errorLogger: ((String, String) -> Unit)? = null

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!config.enabled) return FeatureInstallResult.Skipped("disabled")
        if (environment.processName != MAIN_PROCESS && environment.processName != PLAYER_PROCESS)
            return FeatureInstallResult.Skipped("non-main-process")
        infoLogger = environment.logInfo
        errorLogger = environment.logError
        ModuleNativeLoader.registerModuleApk(moduleApk?.path)
        if ((config.noiseReduction || config.voiceFocus) && modelListenerRegistered.compareAndSet(false, true)) {
            AudioSpeechProviderBridge.addListener { provider ->
                val cache = hostCodeCache
                val log = infoLogger
                if (provider != null && provider === AudioSpeechProviderBridge.activeProvider() && cache != null && log != null) {
                    val playbackDemand = synchronized(tracks) {
                        tracks.values.any { it.rate >= 16_000 && !it.released && !it.faulted }
                    }
                    AudioRescueModel.prepare(cache, log, playbackDemand = playbackDemand)
                }
            }
            if (hostCodeCache != null) {
                AudioRescueModel.prepare(hostCodeCache, environment.logInfo, playbackDemand = false)
            }
        }
        val int = Int::class.javaPrimitiveType!!
        val long = Long::class.javaPrimitiveType!!
        // Every public PCM write entry of AudioTrack. The timestamped ByteBuffer overload that
        // media3 ExoPlayer calls directly only exists on newer Android versions, so it is
        // best-effort: requiring it would disable the whole feature below the API level that
        // introduced it, while hosts on those levels write through the required forms instead.
        val requiredSignatures = listOf(
            arrayOf(ByteArray::class.java, int, int), arrayOf(ByteArray::class.java, int, int, int),
            arrayOf(ShortArray::class.java, int, int), arrayOf(ShortArray::class.java, int, int, int),
            arrayOf(FloatArray::class.java, int, int, int), arrayOf(ByteBuffer::class.java, int, int)
        )
        val optionalSignatures = listOf(
            arrayOf(ByteBuffer::class.java, int, int, long)
        )
        var installed = 0
        var requiredInstalled = 0
        for ((index, signature) in (requiredSignatures + optionalSignatures).withIndex()) {
            val required = index < requiredSignatures.size
            runCatching {
                environment.registrar.exact("$id.write.$index", AudioTrack::class.java, "write", *signature) {
                    before {
                        if (!ready.get() || inWrite.get() == true) return@before
                        val track = instance as? AudioTrack ?: return@before
                        val session = session(track) ?: return@before
                        // Flush/stop must not wait for a blocking writer: they invalidate its
                        // generation, so state is discarded after that write returns.
                        if (!session.lifetime.beginWrite()) return@before
                        try {
                            if (session.faulted) return@before
                            val generation = session.generation.get()
                            val pending = try {
                                if (session.appliedGeneration != generation || (!session.speechReady && session.rate >= 16000 &&
                                        (config.noiseReduction || config.voiceFocus) && AudioRescueModel.current() != null)) {
                                    session.reset()
                                    session.appliedGeneration = generation
                                }
                                val buffer = argOrNull(0) is ByteBuffer
                                val count = argOrNull(if (buffer) 1 else 2) as? Int ?: return@before
                                val offset = if (buffer) 0 else argOrNull(1) as? Int ?: return@before
                                val writer = session.writer ?: return@before
                                writer.prepare(argOrNull(0), offset, count)
                            } catch (failure: Throwable) {
                                session.faulted = true
                                runCatching { AudioRescueModel.release(session) }
                                environment.logError("$id.write.failed", "[BIL] 音频拯救单轨已隔离，写入预处理失败: $failure")
                                null
                            } ?: return@before
                            val buffer = argOrNull(0) is ByteBuffer
                            val writer = session.writer ?: return@before
                            setObjectExtra(TRANSACTION, InFlight(session, writer, pending, generation, index))
                            args[0] = pending.data
                            if (!buffer) args[1] = 0
                            inWrite.set(true)
                        } finally {
                            if (getObjectExtra(TRANSACTION) == null) {
                                session.lifetime.endWrite()
                            }
                        }
                    }
                    after {
                        val transaction = getObjectExtra(TRANSACTION) as? InFlight ?: return@after
                        try {
                            val accepted = if (hasThrowable) -1 else (result as? Int ?: -1)
                            val evidence = if (debugTrace && !transaction.session.evidenceCaptured)
                                runCatching { transaction.writer.metrics(transaction.pending, accepted) }.getOrNull() else null
                            transaction.writer.finish(transaction.pending, accepted)
                            if (StartupTrace.enabled && !firstNeuralPcm.get() &&
                                transaction.session.speechReady && !transaction.session.released &&
                                transaction.session.generation.get() == transaction.generation &&
                                accepted in 1..transaction.pending.count &&
                                accepted * transaction.pending.samplesPerUnit >= transaction.session.channels &&
                                firstNeuralPcm.compareAndSet(false, true)
                            ) {
                                StartupTrace.mark("plugin.effect.audio_neural_pcm")
                            }
                            if (evidence != null && evidence.inputPeak >= .01 && evidence.outputPeak >= .01) {
                                transaction.session.evidenceCaptured = true
                                // One aggregate per process via logInfo's existing once-key; no waveform,
                                // content identifier or PCM buffer is recorded. Diagnostics cannot fail a write.
                                runCatching { environment.logInfo("$id.pcm", "[BIL] audio_rescue PCM " +
                                    "entry=${transaction.entry} rate=${transaction.session.rate} channels=${transaction.session.channels} encoding=${transaction.session.encoding} frames=${evidence.frames} neural=${transaction.session.speechReady} " +
                                    "inPeakPpm=${(evidence.inputPeak * 1_000_000).toInt()} outPeakPpm=${(evidence.outputPeak * 1_000_000).toInt()} " +
                                    "inStereoPpm=${(evidence.inputStereoDifference * 1_000_000).toInt()} outStereoPpm=${(evidence.outputStereoDifference * 1_000_000).toInt()} " +
                                    "inRmsPpm=${(evidence.inputRms * 1_000_000).toInt()} outRmsPpm=${(evidence.outputRms * 1_000_000).toInt()}") }
                            }
                            val currentGeneration = transaction.session.generation.get()
                            if (!transaction.session.released && transaction.generation != currentGeneration) {
                                transaction.session.reset()
                                transaction.session.appliedGeneration = currentGeneration
                            }
                        } catch (failure: Throwable) {
                            transaction.session.faulted = true
                            runCatching { AudioRescueModel.release(transaction.session) }
                            environment.logError("$id.write.failed", "[BIL] 音频拯救单轨已隔离，写入状态恢复失败: $failure")
                        } finally {
                            inWrite.remove()
                            transaction.session.lifetime.endWrite()
                        }
                    }
                }
                installed++
                if (required) requiredInstalled++
            }.onFailure { environment.logError("$id.register.$index", "[BIL] 音频拯救写入入口注册失败: $it") }
        }
        for (name in listOf("flush", "stop", "release")) {
            runCatching {
                environment.registrar.exact("$id.$name", AudioTrack::class.java, name) {
                    after {
                        if (hasThrowable) return@after
                        val track = instance as? AudioTrack ?: return@after
                        tracks[track]?.generation?.incrementAndGet()
                        if (name == "release") {
                            tracks.remove(track)?.lifetime?.retire()
                        }
                    }
                }
                installed++
                requiredInstalled++
            }.onFailure { environment.logError("$id.register.$name", "[BIL] 音频拯救生命周期入口注册失败: $it") }
        }
        // A partially registered required set cannot safely preserve stream state after
        // seeks/flushes. Already registered callbacks stay inert until it is complete.
        ready.set(requiredInstalled == requiredSignatures.size + 3)
        if (debugTrace) runCatching { environment.logInfo("$id.ready", "[BIL] audio_rescue hooks=$installed ready=${ready.get()} process=${environment.processName}") }
        environment.reportStatus("audio_rescue", "installed:$installed;runtime-unverified")
        return if (!ready.get()) FeatureInstallResult.Skipped("registration-failed")
        else FeatureInstallResult.Installed(installed)
    }

    private fun session(track: AudioTrack): Session? = synchronized(tracks) {
        tracks[track]?.let { return@synchronized if (it.faulted) null else it }
        // Compressed passthrough, surround and unknown formats are never interpreted as PCM.
        if (track.state != AudioTrack.STATE_INITIALIZED || !isEligibleMediaTrack(track) ||
            track.audioFormat !in setOf(2, 3, 4) || track.channelCount !in 1..2 || track.sampleRate !in 8000..192000) return@synchronized null
        if (AudioRescueModel.current() == null && (config.noiseReduction || config.voiceFocus) && hostCodeCache != null) {
            infoLogger?.let { AudioRescueModel.prepare(hostCodeCache, it) }
        }
        val created = Session.create(track.sampleRate, track.channelCount, track.audioFormat, config) { failure ->
            errorLogger?.invoke("$id.session.init_failed", "[BIL] 音频拯救单轨初始化失败已隔离: $failure")
        }
        tracks[track] = created
        if (created.faulted) null else created
    }

    private fun isEligibleMediaTrack(track: AudioTrack): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (track.isOffloadedPlayback) return false
            val usage = runCatching { track.audioAttributes.usage }.getOrNull()
            return usage == AudioAttributes.USAGE_MEDIA || usage == AudioAttributes.USAGE_UNKNOWN
        }
        @Suppress("DEPRECATION")
        return track.streamType == AudioManager.STREAM_MUSIC
    }

    companion object {
        const val MAIN_PROCESS = "tv.danmaku.bili"
        const val PLAYER_PROCESS = "tv.danmaku.bili:ijkservice"
        private const val TRANSACTION = "bil.audio.rescue.write"
    }
}

/** A track release cannot wait for a blocking AudioTrack.write or close the model underneath it. */
internal class AudioWriteLifetime(private val releaseModel: () -> Unit) {
    private val lock = ReentrantLock()
    @Volatile var retired = false
        private set
    private var claimedRelease = false

    fun beginWrite(): Boolean {
        lock.lock()
        if (!retired) return true
        endWrite()
        return false
    }

    fun endWrite() {
        lock.unlock()
        // Check after unlocking: a concurrent retire either acquires the lock or is seen here.
        if (retired) releaseIfIdle()
    }

    fun retire() {
        retired = true
        releaseIfIdle()
    }

    private fun releaseIfIdle() {
        if (lock.isHeldByCurrentThread || !lock.tryLock()) return
        try {
            if (claimedRelease) return
            claimedRelease = true
        } finally {
            lock.unlock()
        }
        releaseModel()
    }
}
